package me.sisko.left4chat;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import me.sisko.left4chat.KnownAddresses.Known;
import me.sisko.left4chat.VoteQueue.Pending;
import me.sisko.left4chat.VoteStore.Row;
import me.sisko.left4chat.VoteStore.Saved;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/**
 * Voting streaks: saves votes, keeps the streaks, grants what they unlock and
 * tells the player. The rules are in {@link StreakRule}, the words in
 * {@link StreakText}.
 *
 * <p>All work happens in order on one thread. What players ask for comes from
 * memory: nothing else writes streaks, so {@code rows} is the whole table.
 *
 * <p>Constructed only when LuckPerms is actually present, as {@link StreakGrants} needs it.
 */
final class Streaks implements AutoCloseable {

  /** Survival pays when it hears from this channel. */
  private static final String PAY_CHANNEL = "minecraft.votes";

  private final ProxyServer proxy;
  private final RedisBridge redis;
  private final Logger logger;
  private final StreakGrants grants;
  private final PlayerNames names;
  private final KnownAddresses addresses;
  /** Null without TAB. */
  private final TabStreaks tab;
  private final VoteQueue queue;
  private final VoteStore store;
  private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
      task -> Thread.ofPlatform().daemon().name("left4chat-streaks").unstarted(task));

  private final Map<UUID, Row> rows = new ConcurrentHashMap<>();
  private volatile boolean loaded;
  /** Whether Discord reminders are on for players online. Nobody is in it while we can't tell. */
  private final Map<UUID, Boolean> reminders = new ConcurrentHashMap<>();

  // Only used by the worker.
  private final Set<UUID> ungranted = new HashSet<>();
  private boolean databaseUp = true;
  private boolean tabWorks = true;
  /** Who turned reminders on in game and is waiting for the bot's first DM. */
  private final Set<UUID> asked = new HashSet<>();
  private boolean remindersWork = true;

  Streaks(ProxyServer proxy, RedisBridge redis, Left4ChatConfig.Database database, Path dataDirectory,
      TabStreaks tab, Logger logger) {
    this.proxy = proxy;
    this.redis = redis;
    this.logger = logger;
    this.tab = tab;
    this.grants = new StreakGrants(logger);
    this.names = new PlayerNames(proxy);
    this.addresses = new KnownAddresses(redis, dataDirectory.resolve("address-salt"), logger);
    this.queue = new VoteQueue(dataDirectory.resolve("votes.pending"), logger);
    this.store = new VoteStore(database);
  }

  void start() {
    worker.scheduleWithFixedDelay(() -> guarded(this::tick), 0, 1, TimeUnit.MINUTES);
  }

  /** Lets what has begun finish. */
  @Override
  public void close() {
    worker.shutdown();
    try {
      worker.awaitTermination(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    queue.flush();
    store.close();
  }

  void vote(String name, String service) {
    String site = service == null ? "" : service.replaceAll("\\p{Cntrl}", "").strip().toLowerCase(Locale.ROOT);
    // Kept before the worker gets to it, as it may be busy waiting for the database.
    queue.add(new Pending(name, site, Instant.now()));
    run(() -> {
      if (databaseUp) {
        saveVotes();
      }
    });
  }

  @Subscribe
  public void onServerPostConnect(ServerPostConnectEvent event) {
    if (event.getPreviousServer() == null) {
      // After the greeting, and once TAB knows them.
      worker.schedule(() -> guarded(() -> joined(event.getPlayer())), 3, TimeUnit.SECONDS);
    }
  }

  /** They may have become a Patron since they joined. */
  @Subscribe
  public void onDisconnect(DisconnectEvent event) {
    Player player = event.getPlayer();
    InetAddress address = player.getRemoteAddress().getAddress();
    run(() -> {
      Known last = addresses.find(address);
      if (last != null && last.uuid().equals(player.getUniqueId())) {
        remember(address, player.getUniqueId());
      }
    });
  }

  Component screen(Player player) {
    return loaded && !hasVotesWaiting(player)
        ? StreakText.screen(rule(player.getUniqueId()), grants.onlinePatron(player.getUniqueId()),
            reminders.get(player.getUniqueId()), Instant.now())
        : StreakText.DOWN;
  }

  Component perks(Player player) {
    if (!loaded) {
      return StreakText.DOWN;
    }
    UUID uuid = player.getUniqueId();
    int streak = rule(uuid).streak;
    boolean patron = grants.onlinePatron(uuid);
    Row row = rows.get(uuid);
    return StreakText.perks(streak, patron, patron || streak >= StreakPerk.PATRON.days
        || row != null && StreakGrants.backUntil(row).isAfter(Instant.now()));
  }

  Component leaderboard() {
    int today = today();
    return loaded
        ? StreakText.leaderboard(rows.values().stream()
            .map(row -> new StreakText.Entry(row.name(), row.rule().at(today).streak, row.rule().best)).toList())
        : StreakText.DOWN;
  }

  /** The second line in the server list, or null for the usual one. */
  String serverList(InetAddress address) {
    Known known = loaded ? addresses.find(address) : null;
    return known == null ? null : StreakText.serverList(rule(known.uuid()), known.patron());
  }

  /** Does what the button in /streak said, even if they changed it on Discord just now. */
  void toggleReminders(Player player) {
    UUID uuid = player.getUniqueId();
    run(() -> {
      if (databaseUp && remindersWork && !reminders.containsKey(uuid)) {
        readReminders(List.of(uuid));
      }
      if (!databaseUp || !remindersWork) {
        player.sendMessage(StreakText.DOWN);
        return;
      }
      boolean on = !reminders.get(uuid);
      try {
        if (!on) {
          store.stopReminders(uuid);
          asked.remove(uuid);
        } else if (store.askReminders(uuid)) {
          asked.add(uuid);
        } else {
          player.sendMessage(StreakText.LINK_FIRST);
          return;
        }
        reminders.put(uuid, on);
        player.sendMessage(StreakText.reminders(on));
      } catch (SQLException e) {
        remindersFailed(e);
        player.sendMessage(StreakText.DOWN);
      }
    });
  }

  /** For staff. */
  void set(String name, int days, CommandSource staff) {
    run(() -> {
      try {
        Optional<PlayerNames.Found> player = names.find(name, true);
        if (player.isEmpty()) {
          staff.sendMessage(StreakText.UNKNOWN);
          return;
        }
        Row old = rows.get(player.get().uuid());
        Row row = store.change(player.get().uuid(),
            old != null && !player.get().exact() ? old.name() : player.get().name(), today(), rule -> rule.set(days));
        changed(row);
        logger.info("Streak of {} set to {}", row.name(), days);
        staff.sendMessage(StreakText.set(row.name(), days));
      } catch (IOException | SQLException e) {
        logger.warn("Could not set the streak of {}: {}", name, e.toString());
        staff.sendMessage(StreakText.DOWN);
      }
    });
  }

  private void tick() {
    queue.flush();
    if (!loaded) {
      try {
        store.all().forEach(row -> rows.put(row.uuid(), row));
        loaded = true;
        databaseWorks();
      } catch (SQLException e) {
        databaseFailed(e);
      }
    }
    if (loaded) {
      saveVotes();
    }
    List<UUID> online = proxy.getAllPlayers().stream().map(Player::getUniqueId).toList();
    reminders.keySet().retainAll(online);
    asked.retainAll(online);
    if (loaded && databaseUp) {
      readReminders(online);
    }
    for (UUID uuid : List.copyOf(ungranted)) {
      grant(rows.get(uuid));
    }
    addresses.refresh(today());
    for (UUID uuid : online) {
      showInTab(uuid); // it may have ended, or TAB was reloaded
    }
  }

  /** Empties the queue as far as it can. A player's votes stay in order. */
  private void saveVotes() {
    Set<String> waiting = new HashSet<>();
    for (Pending vote : queue.all()) {
      String key = vote.name().toLowerCase(Locale.ROOT);
      if (waiting.contains(key)) {
        continue;
      }
      try {
        Optional<PlayerNames.Found> player = names.find(vote.name(), waiting.isEmpty());
        if (player.isEmpty()) {
          logger.warn("Dropped a vote: no Java account is called {}", vote.name());
          queue.remove(vote);
        } else {
          save(player.get(), vote);
        }
      } catch (IOException e) {
        if (waiting.isEmpty()) {
          logger.warn("Could not look up who {} is, so their votes wait: {}", vote.name(), e.toString());
        }
        waiting.add(key);
      } catch (SQLException e) {
        databaseFailed(e);
        return;
      }
    }
  }

  private void save(PlayerNames.Found found, Pending vote) throws SQLException {
    UUID uuid = found.uuid();
    // Before the first backend connection a message would be lost. For a vote of an earlier day it would be wrong.
    Player player = StreakRule.day(vote.at()) == today()
        ? proxy.getPlayer(uuid).filter(online -> online.getCurrentServer().isPresent()).orElse(null) : null;
    Saved saved = store.vote(uuid, found.name(), found.exact(), vote.site(), vote.at(), player != null);
    queue.remove(vote);
    databaseWorks();
    Row row = saved.row();
    redis.publish(PAY_CHANNEL, uuid.toString());
    changed(row);
    if (saved.voted().sites() == 0) {
      return;
    }
    if (player != null) {
      StreakText.voted(saved.voted(), row.rule(), grants.onlinePatron(uuid)).forEach(player::sendMessage);
    }
    // Yesterday's news would only repeat today's.
    if (saved.voted().fullDay() && StreakRule.day(vote.at()) == today()) {
      proxy.sendMessage(StreakText.grew(row.name(), row.rule().streak));
      redis.announce(StreakText.grewOnDiscord(row.name(), row.rule().streak));
    }
  }

  private void joined(Player player) {
    UUID uuid = player.getUniqueId();
    if (!player.isActive()) {
      return;
    }
    showInTab(uuid);
    boolean patron = remember(player.getRemoteAddress().getAddress(), uuid);
    if (loaded && databaseUp && remindersWork) {
      readReminders(List.of(uuid));
    }
    Row row = rows.get(uuid);
    // With votes of theirs waiting we don't know yet how their streak stands.
    if (row == null || hasVotesWaiting(player)) {
      return;
    }
    try {
      if (!row.name().equals(player.getUsername())) {
        row = store.change(uuid, player.getUsername(), today(), rule -> { });
      }
      grant(row);
      rows.put(uuid, row);
      StreakRule rule = rule(uuid);
      if (rule.newLost > 0 || rule.newFrozen > 0 || !rule.newUnlocked.isEmpty()) {
        rows.put(uuid, store.change(uuid, row.name(), today(), StreakRule::told));
      }
      if (!patron) {
        rule.newUnlocked.forEach(perk -> player.sendMessage(StreakText.unlocked(perk)));
      }
      Component line = patron ? null : StreakText.news(rule, Instant.now());
      if (line != null) {
        player.sendMessage(line);
      }
    } catch (SQLException e) {
      // Not databaseFailed: that holds votes back until a waiting one is saved, and none may be waiting.
      logger.warn("Could not update the streak of {}: {}", player.getUsername(), e.toString());
    }
  }

  private boolean hasVotesWaiting(Player player) {
    return queue.all().stream().anyMatch(vote -> vote.name().equalsIgnoreCase(player.getUsername()));
  }

  private void readReminders(List<UUID> players) {
    try {
      Map<UUID, String> states = store.reminders(players);
      for (UUID uuid : players) {
        String state = states.getOrDefault(uuid, "none");
        reminders.put(uuid, state.equals("asked") || state.equals("on"));
        if (!state.equals("asked") && asked.remove(uuid) && state.equals("failed")) {
          proxy.getPlayer(uuid).ifPresent(player -> player.sendMessage(StreakText.NO_DM));
        }
      }
      if (!remindersWork) {
        remindersWork = true;
        logger.info("Discord reminders work again");
      }
    } catch (SQLException e) {
      remindersFailed(e);
    }
  }

  /** Not databaseFailed: only the table for reminders may be missing. */
  private void remindersFailed(SQLException e) {
    reminders.clear();
    if (remindersWork) {
      remindersWork = false;
      logger.warn("Discord reminders don't work. Trying again every minute: {}", e.getMessage());
    }
  }

  /** @return whether they are a Patron by more than their streak */
  private boolean remember(InetAddress address, UUID uuid) {
    boolean patron = grants.otherPatron(uuid);
    addresses.remember(address, new Known(uuid, today(), patron));
    return patron;
  }

  private void changed(Row row) {
    rows.put(row.uuid(), row);
    grant(row);
    showInTab(row.uuid());
  }

  private void grant(Row row) {
    try {
      grants.apply(row, Instant.now());
      ungranted.remove(row.uuid());
    } catch (RuntimeException | LinkageError e) {
      ungranted.add(row.uuid()); // the next tick tries again
      logger.warn("Could not write the perks of {} to LuckPerms: {}", row.name(), e.toString());
    }
  }

  private void showInTab(UUID uuid) {
    if (tab == null) {
      return;
    }
    try {
      tab.show(uuid, rule(uuid).streak);
      tabWorks = true;
    } catch (RuntimeException | LinkageError e) {
      if (tabWorks) {
        tabWorks = false;
        logger.warn("Could not show streaks in the player list: {}", e.toString());
      }
    }
  }

  /** As it stands now. */
  private StreakRule rule(UUID uuid) {
    Row row = rows.get(uuid);
    return (row == null ? new StreakRule() : row.rule()).at(today());
  }

  private static int today() {
    return StreakRule.day(Instant.now());
  }

  private void databaseWorks() {
    if (!databaseUp) {
      databaseUp = true;
      logger.info("The vote database is back");
    }
  }

  private void databaseFailed(SQLException e) {
    if (databaseUp) {
      databaseUp = false;
      reminders.clear();
      logger.warn("The vote database doesn't work, so votes wait until it does: {}", e.getMessage());
    }
  }

  private void run(Runnable task) {
    if (!worker.isShutdown()) {
      worker.execute(() -> guarded(task));
    }
  }

  private void guarded(Runnable task) {
    try {
      task.run();
    } catch (CompletionException e) { // thrown by StreakGrants while LuckPerms' database is down
      logger.warn("Voting streaks: LuckPerms doesn't answer: {}", e.getMessage());
    } catch (RuntimeException | LinkageError e) { // anything that escapes ends the tick for good
      logger.error("Voting streaks: something went wrong", e);
    }
  }
}
