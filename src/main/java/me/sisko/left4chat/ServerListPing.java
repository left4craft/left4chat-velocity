package me.sisko.left4chat;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.util.Favicon;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/**
 * What the server list shows: our two lines and icon. Answering a ping waits for
 * nothing but memory. The player count is Velocity's own.
 */
final class ServerListPing {

  // Paper calls itself "Paper 26.3" when it is pinged.
  private static final Pattern PAPER = Pattern.compile("Paper (\\d+(?:\\.\\d+)+)");

  private final ProxyServer proxy;
  private final Path file;
  private final Logger logger;
  private final Favicon icon = loadIcon();

  private volatile Left4ChatConfig.ServerList lines;
  private FileTime read;
  private volatile String version = "";
  private volatile Component description;
  private volatile Function<InetAddress, String> second = address -> null;

  ServerListPing(
      ProxyServer proxy, Path file, Left4ChatConfig.ServerList lines, Logger logger) {
    this.proxy = proxy;
    this.file = file;
    this.lines = lines;
    this.logger = logger;
    this.read = modified();
    this.description = lines.render(version);
  }

  void start(Object plugin) {
    proxy.getScheduler().buildTask(plugin, this::reload).repeat(Duration.ofSeconds(5)).schedule();
    proxy.getScheduler().buildTask(plugin, this::askVersion).repeat(Duration.ofMinutes(1)).schedule();
  }

  /**
   * @param second the second line for whoever is behind an address, or null for the one in config.yml. A ping
   *     waits for it.
   */
  void personalize(Function<InetAddress, String> second) {
    this.second = second;
  }

  @Subscribe
  public void onPing(ProxyPingEvent event) {
    String theirs = second.apply(event.getConnection().getRemoteAddress().getAddress());
    Component shown = theirs == null ? description : lines.withSecond(theirs).render(version);
    event.setPing(event.getPing().asBuilder().description(shown).favicon(icon).build());
  }

  /** Takes over new lines from config.yml. With a mistake in it, the old ones stay. */
  synchronized void reload() {
    FileTime now = modified();
    if (Objects.equals(now, read)) {
      return;
    }
    read = now;
    try {
      lines = Left4ChatConfig.read(file).serverList();
      description = lines.render(version);
      logger.info("Took over the server list lines from config.yml");
    } catch (Exception e) {
      logger.warn("Could not read {}, so the server list stays as it is: {}", file, e.getMessage());
    }
  }

  private void askVersion() {
    for (RegisteredServer server : proxy.getAllServers()) {
      server.ping().thenAccept(ping -> found(ping.getVersion().getName())).exceptionally(down -> null);
    }
  }

  /** All Paper servers run the same version. One that doesn't answer changes nothing. */
  synchronized void found(String name) {
    Matcher paper = PAPER.matcher(name);
    if (paper.find() && !paper.group(1).equals(version)) {
      version = paper.group(1);
      description = lines.render(version);
    }
  }

  Component description() {
    return description;
  }

  private FileTime modified() {
    try {
      return Files.getLastModifiedTime(file);
    } catch (IOException e) {
      return read; // gone, or being replaced right now
    }
  }

  private static Favicon loadIcon() {
    try (InputStream png = ServerListPing.class.getResourceAsStream("/server-icon.png")) {
      return new Favicon(
          "data:image/png;base64," + Base64.getEncoder().encodeToString(png.readAllBytes()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
