package me.sisko.left4chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Random;
import me.sisko.left4chat.StreakRule.News;
import me.sisko.left4chat.StreakRule.Voted;
import org.junit.jupiter.api.Test;

class StreakRuleTest {

  private static final int D = 20_000;

  private final StreakRule rule = new StreakRule();

  /** Votes on this many sites on each of these days. */
  private Voted votes(int sites, int from, int days) {
    Voted last = null;
    for (int day = from; day < from + days; day++) {
      for (int site = 0; site < sites; site++) {
        last = rule.vote("site" + site, day);
      }
    }
    return last;
  }

  @Test
  void dayChangesAtEightUtc() {
    int day = StreakRule.day(Instant.parse("2027-01-02T07:59:59Z"));
    assertEquals(day + 1, StreakRule.day(Instant.parse("2027-01-02T08:00:00Z")));
    assertEquals(Instant.parse("2027-01-01T08:00:00Z"), StreakRule.start(day));
  }

  @Test
  void threeSitesMakeADay() {
    assertEquals(new Voted(1, false, false, List.of()), rule.vote("a", D));
    assertEquals(new Voted(0, false, false, List.of()), rule.vote("a", D));
    assertEquals(new Voted(2, false, false, List.of()), rule.vote("b", D));
    assertEquals(0, rule.streak);
    assertEquals(new Voted(3, false, false, List.of()), rule.vote("c", D));
    assertEquals(1, rule.streak);
    assertEquals(new Voted(4, false, false, List.of()), rule.vote("d", D));
    assertEquals(1, rule.streak);
  }

  @Test
  void oneVoteKeepsTheStreak() {
    votes(3, D, 10);
    votes(1, D + 10, 20);
    assertEquals(10, rule.streak);
    assertEquals(2, rule.freezes);
  }

  @Test
  void missedDaysUseFreezesThenTheStreakEnds() {
    votes(3, D, 4);
    rule.settle(D + 5);
    assertEquals(4, rule.streak);
    assertEquals(1, rule.freezes);
    assertEquals(News.FROZEN, rule.news());
    rule.settle(D + 6);
    assertEquals(0, rule.freezes);
    assertEquals(2, rule.newFrozen);
    assertEquals(News.ENDING, rule.news(), "not safe without a vote today");
    rule.told();
    assertEquals(0, rule.newFrozen);
    rule.settle(D + 7);
    assertEquals(0, rule.streak);
    assertEquals(News.LOST, rule.news());
    assertEquals(4, rule.newLost);
    assertEquals(0, rule.lost, "too short to win back");
    assertEquals(0, rule.newFrozen);
    assertEquals(2, rule.freezes, "a new streak starts with two");
    rule.told();
    assertEquals(News.NONE, rule.news());
  }

  @Test
  void freezeEveryFiveDaysUpToTwo() {
    votes(3, D, 4);
    rule.settle(D + 6); // both used
    assertTrue(votes(3, D + 6, 1).freeze());
    assertEquals(1, rule.freezes);
    assertTrue(votes(3, D + 7, 5).freeze());
    assertEquals(2, rule.freezes);
    assertFalse(votes(3, D + 12, 5).freeze());
    assertEquals(2, rule.freezes);
  }

  @Test
  void aFullDayAfterALossIsNotReportedAsTheLoss() {
    votes(3, D, 47);
    votes(3, D + 52, 1);
    assertEquals(47, rule.lost);
    assertEquals(News.NONE, rule.at(D + 52).news());
    assertEquals(News.NONE, rule.at(D + 53).news());
  }

  @Test
  void unlocksAreKeptUntilTheyAreToldOrLost() {
    votes(3, D, 14);
    assertEquals(List.of(StreakPerk.CRAFT, StreakPerk.HOMES), rule.newUnlocked);
    assertEquals(rule.newUnlocked, rule.at(D + 14).newUnlocked);
    assertEquals(List.of(), rule.at(D + 20).newUnlocked);
    rule.told();
    assertEquals(List.of(), rule.newUnlocked);
  }

  @Test
  void sevenDaysWinTheLostStreakBack() {
    votes(3, D, 47);
    int back = D + 47 + 10;
    votes(3, back, 6);
    assertEquals(47, rule.lost);
    assertEquals(D + 49 + StreakRule.WINDOW, rule.lostUntil);
    Voted seventh = votes(3, back + 6, 1);
    assertEquals(new Voted(3, false, true, List.of()), seventh);
    assertEquals(54, rule.streak);
    assertEquals(54, rule.best);
    assertEquals(0, rule.lost);
    assertEquals(News.NONE, rule.news(), "nothing is lost any more");
    // The next multiple of five is the next chance for a freeze.
    rule.settle(back + 8);
    assertTrue(votes(3, back + 8, 1).freeze());
  }

  @Test
  void winningBackWorksOnTheLastDayOnly() {
    votes(3, D, 20);
    int until = D + 22 + StreakRule.WINDOW;
    votes(3, until - 6, 7);
    assertEquals(27, rule.streak);

    StreakRule late = new StreakRule();
    for (int day = D; day < D + 20; day++) {
      for (String site : List.of("a", "b", "c")) {
        late.vote(site, day);
      }
    }
    for (int day = until - 5; day < until + 2; day++) {
      for (String site : List.of("a", "b", "c")) {
        late.vote(site, day);
      }
    }
    assertEquals(7, late.streak);
    assertEquals(20, late.best);
  }

  @Test
  void theOfferEndsOnceTooFewDaysAreLeft() {
    votes(3, D, 20);
    int until = D + 22 + StreakRule.WINDOW;
    assertEquals(20, rule.at(until - 6).lost);
    assertEquals(0, rule.at(until - 5).lost);
    votes(3, until - 6, 3);
    assertEquals(20, rule.at(until - 4).lost, "today is done");
    assertEquals(20, rule.at(until - 3).lost);
    assertEquals(0, rule.at(until - 2).lost, "a day without votes");
  }

  @Test
  void aSecondLossKeepsTheBetterOffer() {
    votes(3, D, 40);
    int until = D + 42 + StreakRule.WINDOW;
    votes(3, D + 43, 5);
    rule.settle(D + 51);
    assertEquals(0, rule.streak);
    assertEquals(40, rule.lost);
    assertEquals(until, rule.lostUntil);
    votes(3, D + 51, 7);
    assertEquals(47, rule.streak);
  }

  @Test
  void onlyAWeekOrMoreCanBeWonBack() {
    votes(3, D, 6);
    rule.settle(D + 9);
    assertEquals(0, rule.lost);
    votes(3, D + 9, 7);
    assertEquals(7, rule.streak);
    rule.settle(D + 19);
    assertEquals(7, rule.lost);
  }

  @Test
  void anExpiredOfferMakesRoomForAWorseOne() {
    votes(3, D, 40);
    votes(3, D + 100, 8);
    rule.settle(D + 111);
    assertEquals(8, rule.lost);
    assertEquals(D + 110 + StreakRule.WINDOW, rule.lostUntil);
    assertEquals(40, rule.best);
  }

  @Test
  void aLongAbsence() {
    votes(3, D, 60);
    rule.settle(D + 5_000);
    assertEquals(0, rule.streak);
    assertEquals(0, rule.lost);
    assertEquals(D + 5_000, rule.day);
    assertEquals(60, rule.best);
  }

  @Test
  void unlocksEachPerkOnce() {
    for (int day = 1; day <= 60; day++) {
      Voted voted = votes(3, D + day, 1);
      int streak = day;
      assertEquals(List.of(StreakPerk.values()).stream().filter(perk -> perk.days == streak).toList(),
          voted.unlocked());
    }
  }

  @Test
  void winningBackUnlocksOnlyWhatIsNew() {
    votes(3, D, 10);
    assertEquals(List.of(StreakPerk.HOMES), votes(3, D + 20, 7).unlocked());
    assertEquals(17, rule.streak);
  }

  @Test
  void aVoteOfAClosedDayCountsForTheOpenOne() {
    votes(3, D, 2);
    rule.vote("late", D - 1);
    assertEquals(D + 1, rule.day);
    assertEquals(4, rule.sites.size());
  }

  @Test
  void setByHand() {
    votes(3, D, 12);
    rule.settle(D + 20);
    rule.set(47);
    assertEquals(47, rule.streak);
    assertEquals(47, rule.best);
    assertEquals(0, rule.lost);
    assertEquals(News.NONE, rule.news());
    rule.set(4);
    assertEquals(4, rule.best, "the wrong record goes with it");
  }

  /** However rarely it is settled, the outcome is the same, and it ends exactly at until(). */
  @Test
  void randomPlayers() {
    Random random = new Random(7);
    for (int run = 0; run < 3_000; run++) {
      StreakRule lazy = new StreakRule();
      StreakRule eager = new StreakRule();
      int best = 0;
      double keen = random.nextDouble();
      for (int day = D; day < D + 150; day++) {
        eager.settle(day);
        int sites = random.nextDouble() < keen ? 3 : random.nextInt(4);
        for (int site = 0; site < sites; site++) {
          assertEquals(lazy.vote("s" + site, day), eager.vote("s" + site, day));
        }
        if (sites > 0) {
          assertEquals(state(eager), state(lazy));
        }
        assertEquals(state(eager), state(lazy.at(day)));
        best = Math.max(best, eager.streak);
        assertEquals(best, eager.best);
        if (eager.streak > 0) {
          int end = StreakRule.day(eager.until());
          assertEquals(eager.streak, eager.at(end - 1).streak);
          assertEquals(0, eager.at(end).streak);
          assertEquals(eager.until(), eager.at(end - 1).until());
        }
      }
    }
  }

  private static List<Object> state(StreakRule rule) {
    return List.of(rule.streak, rule.best, rule.freezes, rule.lost, rule.lostUntil, rule.day, rule.sites,
        rule.newFrozen, rule.newLost);
  }
}
