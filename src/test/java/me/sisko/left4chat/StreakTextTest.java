package me.sisko.left4chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.List;
import me.sisko.left4chat.StreakRule.Voted;
import me.sisko.left4chat.StreakText.Entry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class StreakTextTest {

  private static final Instant NOW = Instant.parse("2026-12-23T02:10:00Z"); // 5h50m before the day changes
  private static final int TODAY = StreakRule.day(NOW);
  private static final String BUTTONS = "\n[Perks] [Leaderboard]";

  private static String plain(Component component) {
    return PlainTextComponentSerializer.plainText().serialize(component);
  }

  private static StreakRule rule(int streak, int best, int freezes, String... sites) {
    StreakRule rule = new StreakRule();
    rule.streak = streak;
    rule.best = best;
    rule.freezes = freezes;
    rule.day = TODAY;
    rule.sites.addAll(List.of(sites));
    return rule;
  }

  private static StreakRule losing(int streak, int lost, String... sites) {
    StreakRule rule = rule(streak, lost, 2, sites);
    rule.lost = lost;
    rule.lostUntil = (int) java.time.LocalDate.parse("2027-01-22").toEpochDay();
    return rule;
  }

  private static List<String> voted(Voted voted, StreakRule rule, boolean patron) {
    return StreakText.voted(voted, rule, patron).stream().map(StreakTextTest::plain).toList();
  }

  @Test
  void afterAVote() {
    assertEquals(List.of("1/3 votes today. +$100, and /back on death for 36h."),
        voted(new Voted(1, false, false, List.of()), rule(3, 3, 2, "a"), false));
    assertEquals(List.of("1/3 votes today. +$100"),
        voted(new Voted(1, false, false, List.of()), rule(3, 3, 2, "a"), true));
    assertEquals(List.of("1/3 votes today. +$100"),
        voted(new Voted(1, false, false, List.of()), rule(56, 56, 2, "a"), false));
    assertEquals(List.of("2/3 votes today. +$100"),
        voted(new Voted(2, false, false, List.of()), rule(3, 3, 2, "a", "b"), false));
    assertEquals(List.of("4/3 votes today. +$100"),
        voted(new Voted(4, false, false, List.of()), losing(3, 47, "a", "b", "c", "d"), false));
  }

  @Test
  void afterTheThirdVote() {
    assertEquals(List.of("3/3 votes today. +$100", "+1 freeze (2/2)"),
        voted(new Voted(3, true, false, List.of()), rule(15, 15, 2, "a", "b", "c"), false));
    assertEquals(List.of("3/3 votes today. +$100", "Unlocked: 10 homes"),
        voted(new Voted(3, false, false, List.of(StreakPerk.HOMES)), rule(14, 14, 2, "a", "b", "c"), false));
    assertEquals(List.of("3/3 votes today. +$100"),
        voted(new Voted(3, false, false, List.of(StreakPerk.HOMES)), rule(14, 14, 2, "a", "b", "c"), true));
    assertEquals(List.of("3/3 votes today. +$100", "Unlocked: Patron"),
        voted(new Voted(3, false, false, List.of(StreakPerk.PATRON)), rule(56, 56, 2, "a", "b", "c"), false));
    assertEquals(List.of("3/3 votes today. +$100", "Day 3/7 to restore your 47-day voting streak."),
        voted(new Voted(3, false, false, List.of()), losing(3, 47, "a", "b", "c"), false));
    assertEquals(List.of("3/3 votes today. +$100", "54-day voting streak restored", "Unlocked: 16 Creative plots"),
        voted(new Voted(3, false, true, List.of(StreakPerk.PLOTS)), rule(54, 54, 2, "a", "b", "c"), false));
    assertEquals("Captain_Sisko hit a 13-day voting streak. [Vote]", plain(StreakText.grew("Captain_Sisko", 13)));
    assertEquals("Captain\\_Sisko hit a 13-day voting streak. [Vote](<https://l4c.link/vote>)",
        StreakText.grewOnDiscord("Captain_Sisko", 13));
    for (int days : List.of(8, 11, 18, 80, 88)) {
      assertEquals("Odo hit an " + days + "-day voting streak. [Vote]", plain(StreakText.grew("Odo", days)));
    }
    for (int days : List.of(1, 7, 12, 28, 108)) {
      assertEquals("Odo hit a " + days + "-day voting streak. [Vote]", plain(StreakText.grew("Odo", days)));
    }
  }

  @Test
  void onJoining() {
    StreakRule lost = losing(0, 47);
    lost.newLost = 47;
    assertEquals("Last chance to restore your 47-day voting streak! [Vote]",
        plain(StreakText.news(lost, NOW)));
    lost.newLost = 3; // while they were restoring the 47
    assertEquals("Last chance to restore your 47-day voting streak! [Vote]", plain(StreakText.news(lost, NOW)));
    StreakRule small = rule(0, 3, 2);
    small.newLost = 3;
    assertEquals("You lost your 3-day voting streak. [Vote]", plain(StreakText.news(small, NOW)));
    StreakRule tooLate = rule(0, 47, 2);
    tooLate.newLost = 47;
    assertEquals("You lost your 47-day voting streak. [Vote]", plain(StreakText.news(tooLate, NOW)));
    StreakRule frozen = rule(12, 12, 1);
    frozen.newFrozen = 1;
    assertEquals("Freeze used. Vote to keep your 12-day voting streak. [Vote]", plain(StreakText.news(frozen, NOW)));
    frozen.sites.add("a");
    assertNull(StreakText.news(frozen, NOW));
    assertEquals("Your 12-day voting streak ends in 5h. [Vote]", plain(StreakText.news(rule(12, 12, 0), NOW)));
    StreakRule lastDay = rule(12, 12, 0);
    lastDay.newFrozen = 2;
    assertEquals("Your 12-day voting streak ends in 5h. [Vote]", plain(StreakText.news(lastDay, NOW)));
    assertNull(StreakText.news(rule(12, 12, 0, "a"), NOW));
    assertNull(StreakText.news(rule(12, 12, 1), NOW));
  }

  @Test
  void screen() {
    assertEquals("""
        34-day voting streak. Best: 47. Freezes: 2/2
        1/3 votes today. Resets in 5h. [Vote]
        42 days: 16 Creative plots""" + BUTTONS, plain(StreakText.screen(rule(34, 47, 2, "a"), false, null, NOW)));
    assertEquals("""
        60-day voting streak. Best: 60. Freezes: 1/2
        3/3 votes today. [Vote]
        All perks unlocked.""" + BUTTONS, plain(StreakText.screen(rule(60, 60, 1, "a", "b", "c"), false, null, NOW)));
    assertEquals("""
        No voting streak. Vote on 3 sites to start. [Vote]
        7 days: /craft and /enderchest""" + BUTTONS, plain(StreakText.screen(rule(0, 0, 2), false, null, NOW)));
    assertEquals("""
        No voting streak. Vote on 3 sites to start.
        2/3 votes today. Resets in 5h. [Vote]
        All perks unlocked.""" + BUTTONS, plain(StreakText.screen(rule(0, 0, 2, "a", "b"), true, null, NOW)));
    assertEquals("""
        Day 3/7 to restore your 47-day voting streak.
        0/3 votes today. Resets in 5h. [Vote]
        7 days: /craft and /enderchest""" + BUTTONS, plain(StreakText.screen(losing(3, 47), false, null, NOW)));
  }

  @Test
  void reminders() {
    for (boolean on : List.of(true, false)) {
      String word = on ? "on" : "off";
      Component screen = StreakText.screen(rule(12, 12, 2, "a", "b", "c"), false, on, NOW);
      assertEquals("12-day voting streak. Best: 12. Freezes: 2/2\n3/3 votes today. [Vote]\n14 days: 10 homes"
          + BUTTONS + " [Discord reminders: " + word + "]", plain(screen));
      assertEquals("Voting streak reminders " + word + ".", plain(StreakText.reminders(on)));
    }
    assertEquals("Link Discord first. [Link]", plain(StreakText.LINK_FIRST));
    assertEquals("Couldn't DM you on Discord.", plain(StreakText.NO_DM));
  }

  @Test
  void leaderboard() {
    assertEquals("""
        Streaks
        1. Odo: 40
        2. Kira: 12
        3. rosie: 12
        Record: Captain_Sisko, 112 days""", plain(StreakText.leaderboard(List.of(
            new Entry("rosie", 12, 12), new Entry("Captain_Sisko", 0, 112), new Entry("Odo", 40, 90),
            new Entry("Kira", 12, 20)))));
    assertEquals("Streaks\nRecord: Alex, 9 days", plain(StreakText.leaderboard(List.of(
        new Entry("Zed", 0, 9), new Entry("Alex", 0, 9), new Entry("Bo", 0, 9)))));
    assertEquals("No streaks yet. [Vote]", plain(StreakText.leaderboard(List.of())));
  }

  @Test
  void perks() {
    assertEquals("""
        Any vote: /back on death for 36h
        1 week: /craft and /enderchest
        2 weeks: 10 homes
        4 weeks: Monotone /nick
        6 weeks: 16 Creative plots
        8 weeks: Patron""", plain(StreakText.perks(0, false, false)));
  }

  @Test
  void serverList() {
    assertEquals("&bStart a vote streak at &al4c.link/vote", StreakText.serverList(rule(0, 0, 2, "a"), false));
    assertNull(StreakText.serverList(rule(0, 0, 2), true));
    assertEquals("&bKeep your &a12-day &bvote streak at &al4c.link/vote",
        StreakText.serverList(rule(12, 12, 2, "a", "b"), true));
    assertEquals("&bThanks for voting!", StreakText.serverList(rule(1, 1, 2, "a", "b", "c", "d"), false));
  }

  @Test
  void timeLeft() {
    assertEquals("23h", StreakText.left(NOW, NOW.plusSeconds(86_399)));
    assertEquals("59m", StreakText.left(NOW, NOW.plusSeconds(3_599)));
    assertEquals("1m", StreakText.left(NOW, NOW.plusSeconds(10)));
  }
}
