package me.sisko.left4chat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * One player's voting streak. Pure rules: no clock, no database, no LuckPerms.
 * Days are vote days, numbered by {@link #day}.
 */
final class StreakRule {

  /** Different sites in one day that make the streak grow. */
  static final int SITES = 3;
  /** How many freezes a streak starts with, and the most it can hold. */
  static final int FREEZES = 2;
  /** Streak days per earned freeze. */
  static final int EVERY = 5;
  /** Days a new streak needs to win the lost one back, and days there are to do it. Shorter ones are just lost. */
  static final int BACK = 7;
  static final int WINDOW = 30;

  private static final long SHIFT = 8 * 3600; // a vote day starts at 08:00 UTC
  private static final long DAY = 86400;

  int streak;
  int best;
  int freezes = FREEZES;
  /** The streak on offer, and the last day it can be won back. */
  int lost;
  int lostUntil;
  /** The day {@code sites} belongs to. Every day before it is settled. */
  int day;
  TreeSet<String> sites = new TreeSet<>();
  /** What the player has not been told yet. */
  int newFrozen;
  int newLost;
  List<StreakPerk> newUnlocked = new ArrayList<>();

  /**
   * What one vote did.
   *
   * @param sites sites done that day, or 0 if this one already counted
   * @param freeze whether it earned a freeze
   * @param restored whether it won the lost streak back
   * @param unlocked perks they have not had in either streak
   */
  record Voted(int sites, boolean freeze, boolean restored, List<StreakPerk> unlocked) {

    /** Whether it made the streak grow. */
    boolean fullDay() {
      return sites == SITES;
    }
  }

  enum News { LOST, FROZEN, ENDING, NONE }

  static int day(Instant time) {
    return (int) Math.floorDiv(time.getEpochSecond() - SHIFT, DAY);
  }

  static Instant start(int day) {
    return Instant.ofEpochSecond(day * DAY + SHIFT);
  }

  /** A settled copy, for reading. */
  StreakRule at(int today) {
    StreakRule copy = new StreakRule();
    copy.streak = streak;
    copy.best = best;
    copy.freezes = freezes;
    copy.lost = lost;
    copy.lostUntil = lostUntil;
    copy.day = day;
    copy.sites.addAll(sites);
    copy.newFrozen = newFrozen;
    copy.newLost = newLost;
    copy.newUnlocked.addAll(newUnlocked);
    copy.settle(today);
    return copy;
  }

  /** Closes every finished day. */
  void settle(int today) {
    for (; day < today; day++, sites.clear()) {
      if (!sites.isEmpty()) {
        continue;
      }
      if (streak == 0) {
        day = today - 1; // nothing to lose until then
      } else if (freezes > 0) {
        freezes--;
        newFrozen++;
      } else {
        if (streak >= BACK && (streak > lost || day > lostUntil)) {
          lost = streak;
          lostUntil = day + WINDOW;
        }
        newLost = Math.max(newLost, streak);
        newFrozen = 0;
        newUnlocked.clear();
        streak = 0;
        freezes = FREEZES;
      }
    }
    // Each day adds one at most, so the offer also ends once too few are left.
    int missing = BACK - streak + (sites.size() >= SITES ? 1 : 0);
    if (day + missing - 1 > lostUntil) {
      lost = 0;
    }
  }

  /** Counts a vote. One from before {@code day} counts for that day, as the earlier ones are closed. */
  Voted vote(String site, int voteDay) {
    settle(voteDay);
    if (!sites.add(site)) {
      return new Voted(0, false, false, List.of());
    }
    if (sites.size() != SITES) {
      return new Voted(sites.size(), false, false, List.of());
    }
    newLost = 0; // they are at it again
    int had = streak++;
    boolean freeze = streak % EVERY == 0 && freezes < FREEZES;
    if (freeze) {
      freezes++;
    }
    boolean restored = lost > 0 && streak >= BACK;
    if (restored) {
      had = Math.max(had, lost);
      streak += lost;
      lost = 0;
    }
    best = Math.max(best, streak);
    List<StreakPerk> unlocked = new ArrayList<>();
    for (StreakPerk perk : StreakPerk.values()) {
      if (had < perk.days && perk.days <= streak) {
        unlocked.add(perk);
      }
    }
    newUnlocked.addAll(unlocked);
    return new Voted(SITES, freeze, restored, unlocked);
  }

  /** Puts the streak at a number by hand. Undoes a wrong record too, if that came from the streak it replaces. */
  void set(int days) {
    if (best == streak) {
      best = 0;
    }
    streak = days;
    best = Math.max(best, days);
    lost = 0;
    newLost = 0;
    newFrozen = 0;
    newUnlocked.clear();
  }

  void told() {
    newLost = 0;
    newFrozen = 0;
    newUnlocked.clear();
  }

  /** When the streak, and with it every perk, ends if no more votes come. */
  Instant until() {
    return start(day + 1 + freezes + (sites.isEmpty() ? 0 : 1));
  }

  /** The one thing to say when they join. Nothing that today's votes have already dealt with. */
  News news() {
    if (newLost > 0) {
      return News.LOST;
    }
    if (streak > 0 && freezes == 0 && sites.isEmpty()) {
      return News.ENDING; // also when the last freeze was just used, as the streak isn't safe then
    }
    return newFrozen > 0 && sites.isEmpty() ? News.FROZEN : News.NONE;
  }
}
