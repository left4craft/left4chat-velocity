package me.sisko.left4chat;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.util.ServerLink;
import java.util.List;
import net.kyori.adventure.text.minimessage.MiniMessage;

/** The links in the pause menu. */
final class PauseLinks {

  private static final List<ServerLink> LINKS = List.of(
      ServerLink.serverLink(ServerLink.Type.WEBSITE, "https://www.left4craft.com"),
      link("<gradient:#5865F2:#a4abf2:#5865F2>Discord</gradient>", "https://l4c.link/discord"),
      link("Wiki", "https://wiki.left4craft.com"),
      link("<gradient:gold:yellow>Shop</gradient>", "https://www.left4craft.com/shop"),
      link("<green><bold>Vote", "https://www.left4craft.com/vote"),
      ServerLink.serverLink(ServerLink.Type.COMMUNITY_GUIDELINES, "https://l4c.link/rules"),
      ServerLink.serverLink(ServerLink.Type.STATUS, "https://status.left4craft.com"),
      ServerLink.serverLink(ServerLink.Type.BUG_REPORT, "https://l4c.link/discord"));

  /** On every server, as a server may send links of its own. Last, so that ours stay. */
  @Subscribe(priority = Short.MIN_VALUE)
  public void onServerPostConnect(ServerPostConnectEvent event) {
    if (event.getPlayer().getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_21)) {
      event.getPlayer().setServerLinks(LINKS);
    }
  }

  private static ServerLink link(String label, String url) {
    return ServerLink.serverLink(MiniMessage.miniMessage().deserialize(label), url);
  }
}
