package me.sisko.left4chat;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

/**
 * Everything the original plugin hardcoded: the Redis endpoint and credentials,
 * the four announcement prefixes and the MOTD body.
 */
public record Left4ChatConfig(
    Redis redis, PlayerList playerList, ServerList serverList, Motd motd, Messages messages,
    List<Alias> aliases, LastServer lastServer, Votes votes, Patrons patrons, Database database) {

  private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

  /** A chat command that connects the player to a server, e.g. /hub. */
  public record Alias(String command, String server, String permission) {
  }

  /** Reconnect-to-last-server behaviour (the old proxy's reconnect_yaml). */
  public record LastServer(boolean enabled, String key, List<String> excludedServers) {
  }

  /**
   * Vote rewards. When NuVotifier hands the proxy a vote, {@code broadcast} is
   * announced network-wide and each server in {@code commands} gets its console
   * commands published on the Paper-side Left4Chat's console relay channel.
   */
  public record Votes(
      boolean enabled,
      String broadcast,
      String consoleChannelFormat,
      Map<String, List<String>> commands) {

    public Component broadcast(String player, String service) {
      return LEGACY.deserialize(substitute(broadcast, player, service));
    }

    /** The Redis channel the given server's console relay listens on. */
    public String consoleChannel(String server) {
      return consoleChannelFormat.replace("{server}", server);
    }

    public static String substitute(String template, String player, String service) {
      return template.replace("{player}", player).replace("{service}", service);
    }
  }

  /** Paid ranks, read from the site at {@code url}. See {@link PatronSync}. */
  public record Patrons(boolean enabled, String url, String secret) {
  }

  /** Postgres, for voting streaks. A blank password turns them off. */
  public record Database(
      String host, int port, String database, String user, String password, String sslMode) {
  }

  // The old proxy's BungeeAliases config, verbatim.
  private static final List<Alias> DEFAULT_ALIASES = List.of(
      new Alias("hub", "hub", null),
      new Alias("lobby", "hub", null),
      new Alias("survival", "survival", null),
      new Alias("creative", "creative", null),
      new Alias("partygames", "partygames", null),
      new Alias("build", "build", "left4craft.build"));

  public record Redis(
      String host,
      int port,
      String password,
      String username,
      int database,
      Duration timeout,
      int maxConnections,
      String chatChannel,
      String playerListKey) {
  }

  public record PlayerList(Duration publishDelay, Duration refreshInterval) {
  }

  /** The two lines in the server list. */
  public record ServerList(List<String> lines) {

    /** version is empty until a Paper server has said which one it runs. */
    public Component render(String version) {
      return LEGACY.deserialize(String.join("\n", lines).replace("{version}", version));
    }

    ServerList withSecond(String line) {
      return new ServerList(List.of(lines.get(0), line));
    }
  }

  public record Motd(boolean enabled, Duration delay, List<String> lines) {

    public Component render(String playerName) {
      return LEGACY.deserialize(String.join("\n", lines).replace("{player}", playerName));
    }
  }

  public record Messages(
      String join,
      String leave,
      String switchedTo,
      String switchedFrom,
      String aliasConnecting,
      String aliasAlreadyConnected,
      String aliasNoPermission,
      String aliasUnknownServer) {

    public Component join(String player) {
      return format(join, player, null);
    }

    public Component leave(String player) {
      return format(leave, player, null);
    }

    public Component switchedTo(String player, String server) {
      return format(switchedTo, player, server);
    }

    public Component switchedFrom(String player, String server) {
      return format(switchedFrom, player, server);
    }

    public Component aliasConnecting(String server) {
      return format(aliasConnecting, null, server);
    }

    public Component aliasAlreadyConnected(String server) {
      return format(aliasAlreadyConnected, null, server);
    }

    public Component aliasNoPermission(String server) {
      return format(aliasNoPermission, null, server);
    }

    public Component aliasUnknownServer(String server) {
      return format(aliasUnknownServer, null, server);
    }

    public Component playersOnly() {
      return Component.text("Only players can use this command.");
    }

    private static Component format(String template, String player, String server) {
      String out = template;
      if (player != null) {
        out = out.replace("{player}", player);
      }
      if (server != null) {
        out = out.replace("{server}", server);
      }
      return LEGACY.deserialize(out);
    }
  }

  /**
   * Reads {@code plugins/left4chat/config.yml}, writing the bundled defaults out
   * first if it does not exist yet. Any unreadable or malformed file falls back
   * to the defaults rather than aborting startup.
   */
  public static Left4ChatConfig load(Path dataDirectory, Logger logger) {
    Path file = dataDirectory.resolve("config.yml");
    try {
      if (Files.notExists(file)) {
        Files.createDirectories(dataDirectory);
        try (InputStream defaults = Left4ChatConfig.class.getResourceAsStream("/config.yml")) {
          if (defaults == null) {
            throw new IOException("bundled config.yml is missing from the jar");
          }
          Files.copy(defaults, file);
        }
        logger.info("Wrote default configuration to {}", file);
      }
      return read(file);
    } catch (Exception e) {
      logger.error("Could not read {}, falling back to built-in defaults", file, e);
      return from(Map.of());
    }
  }

  static Left4ChatConfig read(Path file) throws IOException {
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      Object loaded = new Yaml().load(reader);
      return from(asMap(loaded));
    }
  }

  private static Left4ChatConfig from(Map<String, Object> root) {
    Map<String, Object> redis = section(root, "redis");
    Map<String, Object> playerList = section(root, "player-list");
    Map<String, Object> motd = section(root, "motd");
    Map<String, Object> messages = section(root, "messages");
    Map<String, Object> database = section(root, "database");

    return new Left4ChatConfig(
        new Redis(
            string(redis, "host", "127.0.0.1"),
            integer(redis, "port", 6379),
            string(redis, "password", ""),
            string(redis, "username", ""),
            integer(redis, "database", 0),
            Duration.ofMillis(integer(redis, "timeout-millis", 2000)),
            integer(redis, "max-connections", 8),
            string(redis, "chat-channel", "minecraft.chat"),
            string(redis, "player-list-key", "minecraft.players")),
        new PlayerList(
            Duration.ofMillis(integer(playerList, "publish-delay-millis", 1000)),
            Duration.ofSeconds(integer(playerList, "refresh-interval-seconds", 0))),
        new ServerList(strings(section(root, "server-list"), "lines", List.of(
            "Left&44&6Craft &a{version}",
            "&bSurvival &a| &bCreative &a| &bPartyGames"))),
        new Motd(
            bool(motd, "enabled", true),
            Duration.ofMillis(integer(motd, "delay-millis", 0)),
            strings(motd, "lines", List.of(
                "&3&m-<----------------------------------->-",
                "&6Welcome back, &c{player}&6.",
                "",
                "&6Type &c/help &6to view the help menu.",
                "",
                "&6To switch server, type &c/game&6.",
                "&3&m-<----------------------------------->-"))),
        new Messages(
            string(messages, "join", "&8[&2+&8] &7{player} joined"),
            string(messages, "leave", "&8[&4-&8] &7{player} left"),
            string(messages, "switched-to", "&8[&3<&8] &7{player} switched to {server}"),
            string(messages, "switched-from", "&8[&3>&8] &7{player} switched from {server}"),
            string(messages, "alias-connecting", "&6Switching to &c{server}&6."),
            string(messages, "alias-already-connected", "&6You are already connected to &c{server}&6."),
            string(messages, "alias-no-permission", "&cYou do not have permission to connect to {server}"),
            string(messages, "alias-unknown-server", "&c{server} is not available right now.")),
        aliases(root),
        lastServer(section(root, "last-server")),
        votes(section(root, "votes")),
        patrons(section(root, "patrons")),
        new Database(
            string(database, "host", "localhost"),
            integer(database, "port", 5432),
            string(database, "database", "postgres"),
            string(database, "user", "postgres"),
            string(database, "password", ""),
            string(database, "ssl-mode", "verify-full")));
  }

  private static Patrons patrons(Map<String, Object> section) {
    return new Patrons(
        bool(section, "enabled", false),
        string(section, "url", "https://www.left4craft.com").strip().replaceFirst("/+$", ""),
        string(section, "secret", "").strip());
  }

  private static Votes votes(Map<String, Object> section) {
    return new Votes(
        bool(section, "enabled", true),
        string(section, "broadcast",
            "&d{player} &avoted on &d{service} &aand got &2$100 &ain game!"),
        string(section, "console-channel-format", "minecraft.console.{server}.in"),
        voteCommands(section.get("commands")));
  }

  /**
   * Parses the {@code votes.commands} section: a mapping of server name to a
   * command or list of commands to run on that server's console.
   */
  private static Map<String, List<String>> voteCommands(Object value) {
    if (!(value instanceof Map<?, ?> section) || section.isEmpty()) {
      return Map.of("survival", List.of("eco give {player} 100"));
    }
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : section.entrySet()) {
      String server = String.valueOf(entry.getKey());
      if (entry.getValue() instanceof List<?> list) {
        List<String> commands = new ArrayList<>(list.size());
        for (Object command : list) {
          if (command != null) {
            commands.add(String.valueOf(command));
          }
        }
        out.put(server, List.copyOf(commands));
      } else if (entry.getValue() != null) {
        out.put(server, List.of(String.valueOf(entry.getValue())));
      }
    }
    return Map.copyOf(out);
  }

  private static LastServer lastServer(Map<String, Object> section) {
    return new LastServer(
        bool(section, "enabled", true),
        string(section, "redis-key", "minecraft.lastserver"),
        strings(section, "excluded-servers", List.of()));
  }

  /**
   * Parses the {@code aliases} section: a mapping of command name to either a
   * plain server name or a {@code {server, permission}} block. A missing or
   * malformed section falls back to the old proxy's BungeeAliases setup.
   */
  private static List<Alias> aliases(Map<String, Object> root) {
    Object value = root.get("aliases");
    if (!(value instanceof Map<?, ?> section) || section.isEmpty()) {
      return DEFAULT_ALIASES;
    }
    List<Alias> out = new ArrayList<>(section.size());
    for (Map.Entry<?, ?> entry : section.entrySet()) {
      String command = String.valueOf(entry.getKey()).toLowerCase().replaceFirst("^/", "");
      if (entry.getValue() instanceof Map<?, ?>) {
        Map<String, Object> block = asMap(entry.getValue());
        String permission = string(block, "permission", "");
        out.add(new Alias(
            command,
            string(block, "server", command),
            permission.isEmpty() ? null : permission));
      } else {
        out.add(new Alias(command, String.valueOf(entry.getValue()), null));
      }
    }
    return List.copyOf(out);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    return value instanceof Map<?, ?> map ? (Map<String, Object>) map : new LinkedHashMap<>();
  }

  private static Map<String, Object> section(Map<String, Object> parent, String key) {
    return asMap(parent.get(key));
  }

  private static String string(Map<String, Object> map, String key, String fallback) {
    Object value = map.get(key);
    return value == null ? fallback : String.valueOf(value);
  }

  private static int integer(Map<String, Object> map, String key, int fallback) {
    Object value = map.get(key);
    if (value instanceof Number number) {
      return number.intValue();
    }
    if (value != null) {
      try {
        return Integer.parseInt(value.toString().trim());
      } catch (NumberFormatException ignored) {
        // fall through to the default
      }
    }
    return fallback;
  }

  private static boolean bool(Map<String, Object> map, String key, boolean fallback) {
    Object value = map.get(key);
    return value instanceof Boolean b ? b : fallback;
  }

  private static List<String> strings(Map<String, Object> map, String key, List<String> fallback) {
    Object value = map.get(key);
    if (!(value instanceof List<?> list) || list.isEmpty()) {
      return fallback;
    }
    List<String> out = new ArrayList<>(list.size());
    for (Object element : list) {
      out.add(element == null ? "" : String.valueOf(element));
    }
    return List.copyOf(out);
  }
}
