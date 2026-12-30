package me.sisko.left4chat;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import me.sisko.left4chat.PatronRules.Outcome;
import me.sisko.left4chat.PatronRules.Patron;
import me.sisko.left4chat.PatronRules.State;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.types.InheritanceNode;
import net.luckperms.api.node.types.MetaNode;
import net.luckperms.api.query.QueryOptions;
import org.slf4j.Logger;

/**
 * Copies the site's list of paid Patrons into the LuckPerms group
 * {@code patron-paid}, and announces the changes.
 *
 * <p>What has been announced is kept in a LuckPerms meta node next to the group,
 * saved in the same write, so neither a restart nor a renewal announces twice.
 *
 * <p>Constructed only when LuckPerms is actually present -- its API classes come
 * from its jar, so doing so without it would fail to load this class.
 */
final class PatronSync {

  private static final Duration INTERVAL = Duration.ofSeconds(60);
  private static final int TIMEOUT_SECONDS = 10;
  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH).withZone(ZoneOffset.UTC);

  /** The rank itself. Only ever read. */
  private static final String RANK = "patron";
  /** The group this class owns, and the key of its meta node. */
  private static final String PAID = "patron-paid";

  private static final Predicate<Node> PAID_GROUP =
      NodeType.INHERITANCE.predicate(node -> node.getGroupName().equals(PAID));
  private static final Predicate<Node> PAID_STATE =
      NodeType.META.predicate(node -> node.getMetaKey().equals(PAID));
  private static final Predicate<Node> OURS = PAID_GROUP.or(PAID_STATE);

  /**
   * Held from loading a player until they are saved, as loading them again in
   * between drops the change. StreakGrants changes the same players.
   */
  static final ReentrantLock USERS = new ReentrantLock();

  private record Seen(Patron patron, boolean active) {
  }

  private final Left4Chat plugin;
  private final ProxyServer proxy;
  private final RedisBridge redis;
  private final Left4ChatConfig.Patrons config;
  private final Logger logger;
  private final LuckPerms luckPerms = LuckPermsProvider.get();
  private final HttpClient http = HttpClient.newHttpClient();

  /** Rows already applied, so an unchanged list costs no database reads. */
  private final Map<UUID, Seen> seen = new HashMap<>();
  /** Gifted or ended while the player was offline. */
  private final Map<UUID, Patron> untold = new HashMap<>();

  PatronSync(Left4Chat plugin, ProxyServer proxy, RedisBridge redis,
      Left4ChatConfig.Patrons config, Logger logger) {
    this.plugin = plugin;
    this.proxy = proxy;
    this.redis = redis;
    this.config = config;
    this.logger = logger;
  }

  void start() {
    proxy.getScheduler().buildTask(plugin, this::poll).repeat(INTERVAL).schedule();
  }

  @Subscribe
  public void onServerPostConnect(ServerPostConnectEvent event) {
    UUID uuid = event.getPlayer().getUniqueId();
    // Not on the event thread, as it waits for an update that is running and may read the database.
    proxy.getScheduler().buildTask(plugin, () -> tell(uuid)).schedule();
  }

  private void poll() {
    List<Patron> patrons;
    try {
      patrons = PatronRules.parse(fetch());
    } catch (Exception e) {
      logger.warn("Could not read the Patron list: {}", e.toString());
      return;
    }
    if (luckPerms.getGroupManager().getGroup(PAID) == null) {
      logger.warn("Not syncing Patrons: LuckPerms has no group {}", PAID);
      return;
    }
    apply(patrons);
  }

  private String fetch() throws Exception {
    HttpRequest request = HttpRequest.newBuilder(URI.create(config.url() + "/api/patrons"))
        .header("Authorization", "Bearer " + config.secret())
        .build();
    CompletableFuture<HttpResponse<String>> pending =
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    try {
      // HttpRequest's own timeout stops at the headers; this covers the body too.
      HttpResponse<String> response = pending.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      if (response.statusCode() != 200) {
        throw new IOException("HTTP " + response.statusCode());
      }
      return response.body();
    } finally {
      pending.cancel(true);
    }
  }

  private synchronized void apply(List<Patron> patrons) {
    Instant now = Instant.now();
    for (Patron patron : patrons) {
      Seen current = new Seen(patron, patron.active(now));
      if (current.equals(seen.get(patron.uuid()))) {
        continue;
      }
      try {
        update(patron, current.active());
        seen.put(patron.uuid(), current);
      } catch (Exception e) {
        // Not remembered, so the next poll tries again.
        logger.warn("Could not update Patron {}", patron.name(), e);
      }
    }
  }

  private synchronized void tell(UUID uuid) {
    Patron patron = untold.get(uuid);
    if (patron == null) {
      return;
    }
    try {
      update(patron, patron.active(Instant.now()));
    } catch (Exception e) {
      seen.remove(uuid); // so the next poll tries again
      logger.warn("Could not update Patron {}", patron.name(), e);
    }
  }

  private void update(Patron patron, boolean active) {
    USERS.lock();
    try {
      updateLocked(patron, active);
    } finally {
      USERS.unlock();
    }
  }

  private void updateLocked(Patron patron, boolean active) {
    User user = luckPerms.getUserManager().loadUser(patron.uuid()).join();
    Set<Node> before = user.data().toCollection().stream().filter(OURS).collect(Collectors.toSet());
    // Before the first backend connection a message would be lost.
    Player player = proxy.getPlayer(patron.uuid())
        .filter(online -> online.getCurrentServer().isPresent())
        .orElse(null);

    if (!active) {
      // First, so that what is left shows whether they are a Patron another way.
      user.data().clear(PAID_GROUP);
    }
    // Monthly can be upgraded while it is active.
    boolean nowForever = active && patron.until() == null
        && before.stream().filter(PAID_GROUP).allMatch(Node::hasExpiry);
    Outcome outcome = PatronRules.decide(active, patron.gift(), nowForever, state(before),
        player != null, !active && inheritsRank(user));

    Set<Node> after = new HashSet<>();
    if (active) {
      InheritanceNode.Builder group = InheritanceNode.builder(PAID);
      after.add(patron.until() == null ? group.build() : group.expiry(patron.until()).build());
    }
    if (outcome.state() != State.NONE) {
      after.add(MetaNode.builder(PAID, outcome.state().name()).build());
    }
    if (!after.equals(before)) {
      user.data().clear(OURS);
      after.forEach(user.data()::add);
      luckPerms.getUserManager().saveUser(user).join();
      // Saving does not tell the other servers; this does.
      luckPerms.getMessagingService().ifPresent(messaging -> messaging.pushUserUpdate(user));
      logger.info("Patron {}: {}", patron.name(),
          !active ? "ended" : patron.until() == null ? "forever" : "until " + patron.until());
    }

    if (outcome.state() == State.ENDED || outcome.state() == State.GIFTED) {
      untold.put(patron.uuid(), patron);
    } else {
      untold.remove(patron.uuid());
    }
    if (outcome.announce()) {
      proxy.sendMessage(Component.text(patron.name() + " is now a Patron.", NamedTextColor.GOLD));
      redis.announce(RedisBridge.literal(patron.name()) + " is now a Patron.");
    }
    if (outcome.tellGift()) {
      player.sendMessage(Component.text("You have been gifted Patron"
          + (patron.until() == null ? ", forever." : " until " + DATE.format(patron.paidUntil()) + "."),
          NamedTextColor.GOLD));
    } else if (nowForever && player != null) {
      player.sendMessage(Component.text("You’re a Patron, forever.", NamedTextColor.GOLD));
    }
    if (outcome.tellEnded()) {
      player.sendMessage(Component.text("Your Patron ended. ", NamedTextColor.GOLD)
          .append(Component.text("[Renew]", NamedTextColor.RED)
              .clickEvent(ClickEvent.openUrl(config.url() + "/shop"))));
    }
  }

  private static boolean inheritsRank(User user) {
    return user.getInheritedGroups(QueryOptions.nonContextual()).stream()
        .anyMatch(group -> group.getName().equals(RANK));
  }

  private static State state(Set<Node> nodes) {
    return nodes.stream()
        .filter(PAID_STATE)
        .map(node -> State.valueOf(NodeType.META.cast(node).getMetaValue()))
        .findFirst()
        .orElse(State.NONE);
  }
}
