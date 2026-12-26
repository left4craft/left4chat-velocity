package me.sisko.left4chat;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.util.Favicon;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Base64;
import net.kyori.adventure.text.Component;

/**
 * What the server list shows: our two lines and icon, replacing ServerListPlus.
 * Both are made once at startup, so answering a ping waits for nothing. The
 * player count is Velocity's own.
 */
final class ServerListPing {

  private final Component description;
  private final Favicon icon = loadIcon();

  ServerListPing(Component description) {
    this.description = description;
  }

  @Subscribe
  public void onPing(ProxyPingEvent event) {
    event.setPing(event.getPing().asBuilder().description(description).favicon(icon).build());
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
