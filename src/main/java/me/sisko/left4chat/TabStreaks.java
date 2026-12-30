package me.sisko.left4chat;

import java.util.Objects;
import java.util.UUID;
import me.neznamy.tab.api.TabAPI;
import me.neznamy.tab.api.TabPlayer;
import me.neznamy.tab.api.tablist.TabListFormatManager;

/**
 * Shows streaks beside the names in the player list.
 *
 * <p>Constructed only when TAB is actually present -- its API classes come from
 * its jar.
 */
final class TabStreaks {

  void show(UUID uuid, int streak) {
    TabListFormatManager names = TabAPI.getInstance().getTabListFormatManager();
    TabPlayer player = TabAPI.getInstance().getPlayer(uuid);
    if (names == null || player == null || !player.isLoaded()) {
      return;
    }
    String suffix = streak > 0 ? " &6🔥" + streak : null;
    if (!Objects.equals(suffix, names.getCustomSuffix(player))) {
      names.setSuffix(player, suffix);
    }
  }
}
