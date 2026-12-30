package me.sisko.left4chat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import me.sisko.left4chat.StreakRule.Voted;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;

/** Every line about voting streaks. The rules handed in are settled up to {@code now}. */
final class StreakText {

  static final Component DOWN = line("Voting streaks are down right now. Try again soon.");
  static final Component UNKNOWN = line("No Java account with that name.");
  static final Component SET_USAGE = line("/streak set <player> <days>");
  static final Component LINK_FIRST = line("Link Discord first. ")
      .append(button("[Link]", ClickEvent.openUrl("https://l4c.link/discord")));
  static final Component NO_DM = line("Couldn't DM you on Discord.");

  private static final Component VOTE = button("[Vote]", ClickEvent.openUrl("https://l4c.link/vote"));

  /**
   * What the player sees in chat after a vote.
   *
   * @param patron whether they are one by more than their streak, so they have every perk already
   */
  static List<Component> voted(Voted voted, StreakRule rule, boolean patron) {
    List<Component> out = new ArrayList<>();
    boolean hasBack = patron || rule.streak >= StreakPerk.PATRON.days;
    out.add(line(today(voted.sites()) + " +$100"
        + (voted.sites() == 1 && !hasBack ? ", and /back on death for " + StreakGrants.BACK_HOURS + "h." : "")));
    if (voted.freeze()) {
      out.add(line("+1 freeze (" + freezes(rule) + ")"));
    }
    if (voted.fullDay() && rule.lost > 0) {
      out.add(line(restoring(rule)));
    }
    if (voted.restored()) {
      out.add(line(streak(rule.streak) + " restored"));
    }
    if (!patron) {
      voted.unlocked().forEach(perk -> out.add(unlocked(perk)));
    }
    return out;
  }

  static Component unlocked(StreakPerk perk) {
    return line("Unlocked: " + perk.text);
  }

  /** For everyone, once a day for each player whose streak grew. */
  static Component grew(String name, int days) {
    return vote(name + " hit " + a(days) + streak(days) + ".");
  }

  /** The same for Discord. The angle brackets keep it from showing a preview of the page. */
  static String grewOnDiscord(String name, int days) {
    return RedisBridge.literal(name) + " hit " + a(days) + streak(days) + ". [Vote](<https://l4c.link/vote>)";
  }

  /** What they are told when they join, or null. */
  static Component news(StreakRule rule, Instant now) {
    return switch (rule.news()) {
      case LOST -> vote(rule.lost > 0
          ? "Last chance to restore your " + streak(rule.lost) + "!"
          : "You lost your " + streak(rule.newLost) + ".");
      case FROZEN -> vote("Freeze used. Vote to keep your " + streak(rule.streak) + ".");
      case ENDING -> vote("Your " + streak(rule.streak) + " ends in " + left(now, rule.until()) + ".");
      case NONE -> null;
    };
  }

  /**
   * The /streak screen.
   *
   * @param reminders whether they get reminders on Discord, or null to leave the button out
   */
  static Component screen(StreakRule rule, boolean patron, Boolean reminders, Instant now) {
    List<Component> out = new ArrayList<>();
    if (rule.lost > 0) {
      out.add(line(restoring(rule)));
    } else if (rule.streak > 0) {
      out.add(line(streak(rule.streak) + ". Best: " + rule.best + ". Freezes: " + freezes(rule)));
    } else {
      String none = "No voting streak. Vote on " + StreakRule.SITES + " sites to start.";
      out.add(rule.sites.isEmpty() ? vote(none) : line(none));
    }
    if (rule.sites.size() >= StreakRule.SITES) {
      out.add(vote(today(rule.sites.size())));
    } else if (rule.streak > 0 || rule.lost > 0 || !rule.sites.isEmpty()) {
      out.add(vote(today(rule.sites.size()) + " Resets in " + left(now, StreakRule.start(rule.day + 1)) + "."));
    }
    out.add(line(next(rule.streak, patron)));
    Component buttons = button("[Perks]", ClickEvent.runCommand("/streak perks")).append(Component.space())
        .append(button("[Leaderboard]", ClickEvent.runCommand("/streak leaderboard")));
    if (reminders != null) {
      buttons = buttons.append(Component.space()).append(button("[Discord reminders: " + onOff(reminders) + "]",
          ClickEvent.runCommand("/streak reminders")));
    }
    out.add(buttons);
    return lines(out);
  }

  /** @param back whether /back takes them to a death right now */
  static Component perks(int streak, boolean patron, boolean back) {
    List<Component> out = new ArrayList<>();
    out.add(perk("Any vote: /back on death for " + StreakGrants.BACK_HOURS + "h", back));
    for (StreakPerk perk : StreakPerk.values()) {
      out.add(perk(perk.time + ": " + perk.text, patron || streak >= perk.days));
    }
    return lines(out);
  }

  private static Component perk(String text, boolean has) {
    return line(text).color(has ? NamedTextColor.GREEN : NamedTextColor.GOLD);
  }

  record Entry(String name, int streak, int best) {
  }

  static Component leaderboard(List<Entry> entries) {
    if (entries.stream().noneMatch(entry -> entry.best() > 0)) {
      return vote("No streaks yet.");
    }
    List<Component> out = new ArrayList<>();
    out.add(line("Streaks"));
    entries.stream()
        .filter(entry -> entry.streak() > 0)
        .sorted((a, b) -> a.streak() == b.streak() ? a.name().compareToIgnoreCase(b.name()) : b.streak() - a.streak())
        .limit(10)
        .forEach(entry -> out.add(line(out.size() + ". " + entry.name() + ": " + entry.streak())));
    entries.stream()
        .filter(entry -> entry.best() > 0)
        .min((a, b) -> a.best() == b.best() ? a.name().compareToIgnoreCase(b.name()) : b.best() - a.best())
        .ifPresent(entry -> out.add(line("Record: " + entry.name() + ", " + entry.best()
            + (entry.best() == 1 ? " day" : " days"))));
    return lines(out);
  }

  static Component reminders(boolean on) {
    return line("Voting streak reminders " + onOff(on) + ".");
  }

  static Component set(String name, int days) {
    return line(name + ": " + streak(days) + ".");
  }

  /** The second line in the server list of somebody we know, or null for the usual one. */
  static String serverList(StreakRule rule, boolean patron) {
    if (rule.sites.size() >= StreakRule.SITES) {
      return "&bThanks for voting!";
    }
    if (rule.streak > 0) {
      return "&bKeep your &a" + rule.streak + "-day &bvote streak at &al4c.link/vote";
    }
    return patron ? null : "&bStart a vote streak at &al4c.link/vote";
  }

  private static String onOff(boolean on) {
    return on ? "on" : "off";
  }

  private static String next(int streak, boolean patron) {
    if (!patron) {
      for (StreakPerk perk : StreakPerk.values()) {
        if (streak < perk.days) {
          return perk.days + " days: " + perk.text;
        }
      }
    }
    return "All perks unlocked.";
  }

  private static String today(int sites) {
    return sites + "/" + StreakRule.SITES + " votes today.";
  }

  private static String restoring(StreakRule rule) {
    return "Day " + rule.streak + "/" + StreakRule.BACK + " to restore your " + streak(rule.lost) + ".";
  }

  private static String a(int days) {
    return days == 11 || days == 18 || Integer.toString(days).startsWith("8") ? "an " : "a ";
  }

  private static String streak(int days) {
    return days + "-day voting streak";
  }

  private static String freezes(StreakRule rule) {
    return rule.freezes + "/" + StreakRule.FREEZES;
  }

  /** Rounded down, so nobody is promised time they don't have. */
  static String left(Instant now, Instant end) {
    Duration left = Duration.between(now, end);
    return left.toHours() > 0 ? left.toHours() + "h" : Math.max(1, left.toMinutes()) + "m";
  }

  private static TextComponent line(String text) {
    return Component.text(text, NamedTextColor.GOLD);
  }

  private static Component vote(String text) {
    return line(text + " ").append(VOTE);
  }

  private static Component button(String label, ClickEvent<?> click) {
    return Component.text(label, NamedTextColor.RED).clickEvent(click);
  }

  private static Component lines(List<Component> lines) {
    return Component.join(JoinConfiguration.newlines(), lines);
  }

  private StreakText() {
  }
}
