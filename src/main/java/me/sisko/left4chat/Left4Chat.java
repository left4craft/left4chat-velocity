package me.sisko.left4chat;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.nio.file.Path;
import java.util.UUID;
import litebans.api.Database;
import org.slf4j.Logger;

/**
 * Velocity port of the original BungeeCord Left4Chat proxy plugin.
 *
 * <p>Announces joins, leaves and server switches network-wide, mirrors those
 * events onto Redis for the Discord bot, and keeps a Redis key holding the
 * current player list.
 */
@Plugin(
    id = "left4chat",
    name = "Left4Chat",
    version = Left4Chat.VERSION,
    description = "Network join/leave/switch announcements, server alias commands, voting streaks, Patron sync, and the Redis presence bridge",
    authors = {"sisko"},
    dependencies = {
        @Dependency(id = "litebans", optional = true),
        @Dependency(id = "nuvotifier", optional = true),
        @Dependency(id = "luckperms", optional = true),
        @Dependency(id = "tab", optional = true)
    }
)
public final class Left4Chat {

  static final String VERSION = "2.5.0";

  private final ProxyServer proxy;
  private final Logger logger;
  private final Path dataDirectory;

  private Left4ChatConfig config;
  private RedisBridge redis;
  private PlayerListPublisher playerList;
  /** Null while voting streaks are off. */
  private Streaks streaks;

  @Inject
  public Left4Chat(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
    this.proxy = proxy;
    this.logger = logger;
    this.dataDirectory = dataDirectory;
  }

  @Subscribe
  public void onProxyInitialize(ProxyInitializeEvent event) {
    this.config = Left4ChatConfig.load(dataDirectory, logger);
    // First, so that nothing below can cost us our place in the server list.
    ServerListPing serverList = new ServerListPing(
        proxy, dataDirectory.resolve("config.yml"), config.serverList(), logger);
    proxy.getEventManager().register(this, serverList);
    serverList.start(this);
    proxy.getEventManager().register(this, new PauseLinks());
    this.redis = new RedisBridge(config.redis(), logger);
    this.playerList = new PlayerListPublisher(this, proxy, redis, config.playerList(), logger);
    this.playerList.start();
    new AnnounceCommand(proxy, redis).register(this);
    new ServerAliasCommands(this, proxy, config.aliases(), config.messages(), logger).register();
    if (config.lastServer().enabled()) {
      proxy.getEventManager().register(this,
          new LastServerTracker(this, proxy, redis, config.lastServer(), logger));
      logger.info("Reconnecting players to their last server (excluded: {})",
          config.lastServer().excludedServers().isEmpty()
              ? "none" : String.join(", ", config.lastServer().excludedServers()));
    }
    if (config.votes().enabled()) {
      // VoteListener's event signature comes out of NuVotifier's jar, so the
      // class must not even be loaded unless the plugin is actually there.
      if (proxy.getPluginManager().getPlugin("nuvotifier").isPresent()) {
        startStreaks(serverList);
        proxy.getEventManager().register(this,
            new VoteListener(this, proxy, redis, config.votes(), streaks, logger));
        if (streaks == null) {
          logger.info("Vote rewards enabled (commands on: {})",
              String.join(", ", config.votes().commands().keySet()));
        }
      } else {
        logger.warn("Vote rewards are enabled in config.yml but NuVotifier is not installed");
      }
    }
    if (config.patrons().enabled()) {
      // As above: PatronSync is built on classes out of LuckPerms' jar.
      if (config.patrons().secret().isEmpty()) {
        logger.warn("Patron sync is enabled in config.yml but patrons.secret is blank");
      } else if (!config.patrons().secret().matches("\\p{Print}+")) {
        // Java's error for a bad header quotes it, which would log the secret.
        logger.warn("Patron sync is off: patrons.secret may only contain plain ASCII characters");
      } else if (proxy.getPluginManager().getPlugin("luckperms").isPresent()) {
        PatronSync patrons = new PatronSync(this, proxy, redis, config.patrons(), logger);
        proxy.getEventManager().register(this, patrons);
        patrons.start();
        logger.info("Patron sync enabled ({})", config.patrons().url());
      } else {
        logger.warn("Patron sync is enabled in config.yml but LuckPerms is not installed");
      }
    }
    logger.info("Left4Chat {} enabled (redis {}:{})",
        VERSION, config.redis().host(), config.redis().port());
  }

  /** Without them, votes are rewarded the way config.yml says. */
  private void startStreaks(ServerListPing serverList) {
    if (config.database().password().isEmpty()) {
      logger.info("Voting streaks are off: config.yml has no database password");
      return;
    }
    // As with NuVotifier, nothing built on LuckPerms' or TAB's classes may load without them.
    if (proxy.getPluginManager().getPlugin("luckperms").isEmpty()) {
      logger.warn("Voting streaks are off: LuckPerms is not installed");
      return;
    }
    try {
      Streaks started = new Streaks(proxy, redis, config.database(), dataDirectory,
          proxy.getPluginManager().getPlugin("tab").isPresent() ? new TabStreaks() : null, logger);
      proxy.getEventManager().register(this, started);
      new StreakCommands(proxy, started).register(this);
      serverList.personalize(started::serverList);
      started.start();
      streaks = started;
      logger.info("Voting streaks enabled");
    } catch (RuntimeException | LinkageError e) {
      logger.error("Voting streaks are off: they could not start", e);
    }
  }

  @Subscribe
  public void onProxyShutdown(ProxyShutdownEvent event) {
    if (playerList != null) {
      // Players are already gone by now, so this clears the presence key rather
      // than leaving the Discord bot showing a full server forever.
      playerList.publishNow();
    }
    if (streaks != null) {
      streaks.close();
    }
    if (redis != null) {
      redis.close();
    }
  }

  @Subscribe
  public void onJoin(PostLoginEvent event) {
    Player player = event.getPlayer();
    // The LiteBans lookup is a SQL round trip and the Redis publish is a socket
    // write. Neither belongs inline in the login sequence -- the original ran
    // both on the Bungee event thread, which was tolerable only because the
    // database was on the LAN.
    proxy.getScheduler().buildTask(this, () -> {
      if (isBanned(player)) {
        return;
      }
      redis.publishPresence("join", player.getUsername());
      proxy.sendMessage(config.messages().join(player.getUsername()));
      playerList.schedulePublish();
    }).schedule();
  }

  @Subscribe
  public void onLeave(DisconnectEvent event) {
    Player player = event.getPlayer();
    proxy.getScheduler().buildTask(this, () -> {
      if (isBanned(player)) {
        return;
      }
      redis.publishPresence("leave", player.getUsername());
      proxy.sendMessage(config.messages().leave(player.getUsername()));
      playerList.schedulePublish();
    }).schedule();
  }

  @Subscribe
  public void onServerConnected(ServerConnectedEvent event) {
    playerList.schedulePublish();

    // Bungee's ServerSwitchEvent#getFrom() was null on the first connection;
    // getPreviousServer() being empty is the exact equivalent.
    RegisteredServer from = event.getPreviousServer().orElse(null);
    if (from == null) {
      return;
    }

    Player player = event.getPlayer();
    RegisteredServer to = event.getServer();

    for (Player other : from.getPlayersConnected()) {
      if (!other.getUniqueId().equals(player.getUniqueId())) {
        other.sendMessage(
            config.messages().switchedTo(player.getUsername(), to.getServerInfo().getName()));
      }
    }
    for (Player other : to.getPlayersConnected()) {
      if (!other.getUniqueId().equals(player.getUniqueId())) {
        other.sendMessage(
            config.messages().switchedFrom(player.getUsername(), from.getServerInfo().getName()));
      }
    }
  }

  @Subscribe
  public void onServerPostConnect(ServerPostConnectEvent event) {
    // Only on the first backend connection, which is where the original's
    // "one second after login" guess was really aiming.
    if (event.getPreviousServer() != null || !config.motd().enabled()) {
      return;
    }
    Player player = event.getPlayer();
    var task = proxy.getScheduler()
        .buildTask(this, () -> player.sendMessage(config.motd().render(player.getUsername())));
    if (!config.motd().delay().isZero()) {
      task.delay(config.motd().delay());
    }
    task.schedule();
  }

  /**
   * Suppresses announcements for players LiteBans is about to kick. Returns
   * {@code false} if LiteBans is unavailable, so a LiteBans outage costs us
   * announcements rather than silencing the network.
   */
  private boolean isBanned(Player player) {
    UUID uuid = player.getUniqueId();
    try {
      return Database.get().isPlayerBanned(uuid, null);
    } catch (Exception | NoClassDefFoundError e) { // the error is LiteBans not being installed
      logger.warn("LiteBans ban lookup failed for {}, announcing anyway", uuid, e);
      return false;
    }
  }
}
