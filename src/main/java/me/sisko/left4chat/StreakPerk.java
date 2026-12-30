package me.sisko.left4chat;

import java.util.List;

/** What a voting streak unlocks, in order. */
enum StreakPerk {
  CRAFT(7, "1 week", "/craft and /enderchest", "survival",
      "essentials.workbench", "essentials.enderchest"),
  HOMES(14, "2 weeks", "10 homes", "survival", "essentials.sethome.multiple.patron"),
  // Not nicky.color: that one also holds hex, rainbow and bold, which are for Patrons.
  NICK(28, "4 weeks", "Monotone /nick", null, "nicky.set", "nicky.del", "nicky.color.normal"),
  PLOTS(42, "6 weeks", "16 Creative plots", "creative", "plots.plot.16"),
  PATRON(56, "8 weeks", "Patron", null, "group.patron-streak");

  final int days;
  final String time;
  final String text;
  /** The only server the nodes count on, or null for all. */
  final String server;
  final List<String> nodes;

  StreakPerk(int days, String time, String text, String server, String... nodes) {
    this.days = days;
    this.time = time;
    this.text = text;
    this.server = server;
    this.nodes = List.of(nodes);
  }
}
