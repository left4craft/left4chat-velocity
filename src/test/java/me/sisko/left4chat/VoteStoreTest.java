package me.sisko.left4chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import me.sisko.left4chat.VoteStore.Row;
import me.sisko.left4chat.VoteStore.Saved;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Needs an empty Postgres on this machine with the password "test". The README has the command. */
@EnabledIfEnvironmentVariable(named = "TEST_POSTGRES_PORT", matches = "\\d+")
class VoteStoreTest {

  private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
  private static final Instant NOW = Instant.parse("2027-01-22T18:00:00Z");
  private static final int TODAY = StreakRule.day(NOW);

  private VoteStore store;
  private Connection sql;

  @BeforeEach
  void open() throws Exception {
    int port = Integer.parseInt(System.getenv("TEST_POSTGRES_PORT"));
    sql = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:" + port + "/postgres", "postgres", "test");
    run(new String(VoteStoreTest.class.getResourceAsStream("/votes.sql").readAllBytes()));
    store = new VoteStore(new Left4ChatConfig.Database("127.0.0.1", port, "postgres", "postgres", "test", "disable"));
  }

  @AfterEach
  void close() throws SQLException {
    store.close();
    sql.close();
  }

  private void run(String statement) throws SQLException {
    try (Statement run = sql.createStatement()) {
      run.execute(statement);
    }
  }

  private String ask(String query) throws SQLException {
    try (Statement run = sql.createStatement(); ResultSet found = run.executeQuery(query)) {
      found.next();
      return found.getString(1);
    }
  }

  @Test
  void savesVotesAndTheStreak() throws SQLException {
    assertEquals(1, store.vote(ID, "Rosie", true, "a", NOW, true).voted().sites());
    assertEquals(0, store.vote(ID, "Rosie", true, "a", NOW, true).voted().sites());
    store.vote(ID, "rosie", false, "b", NOW, false);
    Saved third = store.vote(ID, "rosie", false, "c", NOW.plusSeconds(1), false);
    assertEquals(3, third.voted().sites());
    assertEquals("Rosie", third.row().name());
    assertEquals(NOW.plusSeconds(1), third.row().lastVote());

    Row row = store.all().getFirst();
    assertEquals(1, row.rule().streak);
    assertEquals(Set.of("a", "b", "c"), row.rule().sites);
    assertEquals(NOW.plusSeconds(1), row.lastVote());
    assertEquals("3", ask("SELECT count(*) FROM votes"));
    assertEquals("1", ask("SELECT count(*) FROM votes WHERE told"));
    assertEquals("t", ask("SELECT until = '2027-01-26 08:00Z' FROM streaks"));
    assertEquals("t", ask("SELECT day = floor((extract(epoch FROM voted_at) - 8*3600) / 86400) FROM votes LIMIT 1"));
  }

  @Test
  void lateVotesCountForTheirOwnDay() throws SQLException {
    for (String site : List.of("a", "b", "c")) {
      store.vote(ID, "Rosie", true, site, NOW, false);
    }
    store.vote(ID, "Rosie", true, "a", NOW.plusSeconds(86_400), true);
    Row row = store.all().getFirst();
    assertEquals(1, row.rule().streak);
    assertEquals(TODAY + 1, row.rule().day);
    assertEquals(Set.of("a"), row.rule().sites);
    assertEquals("2", ask("SELECT count(DISTINCT day) FROM votes"));
  }

  @Test
  void savesNeitherWhenOneFails() throws SQLException {
    run("DROP TABLE streaks");
    assertThrows(SQLException.class, () -> store.vote(ID, "Rosie", true, "a", NOW, true));
    assertEquals("0", ask("SELECT count(*) FROM votes"));
  }

  @Test
  void remembersWhatAnOfflineVoteUnlocked() throws SQLException {
    for (boolean told : new boolean[] {false, true}) {
      store.change(ID, "Rosie", TODAY, rule -> rule.set(6));
      for (String site : List.of("a", "b", "c")) {
        store.vote(ID, "Rosie", true, site, NOW, told);
      }
      assertEquals(told ? List.of() : List.of(StreakPerk.CRAFT), store.all().getFirst().rule().newUnlocked);
      run("DELETE FROM votes");
      run("DELETE FROM streaks");
    }
  }

  @Test
  void changesAStreak() throws SQLException {
    Row row = store.change(ID, "Rosie", TODAY, rule -> rule.set(12));
    assertNull(row.lastVote());
    assertEquals(12, store.all().getFirst().rule().streak);
    assertEquals("t", ask("SELECT until = '2027-01-25 08:00Z' FROM streaks"));
    store.change(ID, "Rosie", TODAY + 3, rule -> { });
    assertEquals(12, store.all().getFirst().rule().newLost);
    store.change(ID, "Rosie", TODAY + 3, StreakRule::told);
    assertEquals(0, store.all().getFirst().rule().newLost);
    assertEquals(12, store.all().getFirst().rule().lost);
  }

  @Test
  void turnsRemindersOnAndOff() throws SQLException {
    UUID nicknameOnly = UUID.fromString("00000000-0000-4000-8000-000000000002");
    run("INSERT INTO discord_users VALUES ('" + ID + "', 'Rosie', 900000000000000001), ('" + nicknameOnly + "', 'Kira', NULL)");
    assertEquals(false, store.askReminders(nicknameOnly));
    assertEquals(false, store.askReminders(UUID.randomUUID()));
    assertEquals(Map.of(), store.reminders(List.of(ID, nicknameOnly)));
    store.stopReminders(ID);

    assertEquals(true, store.askReminders(ID));
    assertEquals(Map.of(ID, "asked"), store.reminders(List.of(ID, nicknameOnly)));
    assertEquals("900000000000000001", ask("SELECT discord_id FROM streak_reminders WHERE asked_at > now() - interval '1 minute'"));

    // Already on, so the bot has nothing to do.
    run("UPDATE streak_reminders SET state = 'on', reminded_for = 5");
    assertEquals(true, store.askReminders(ID));
    assertEquals(Map.of(ID, "on"), store.reminders(List.of(ID)));

    store.stopReminders(ID);
    assertEquals(Map.of(ID, "off"), store.reminders(List.of(ID)));
    assertEquals(true, store.askReminders(ID));
    assertEquals(Map.of(ID, "asked"), store.reminders(List.of(ID)));
    assertEquals("5", ask("SELECT reminded_for FROM streak_reminders"));

    // As the bot does when Discord refuses its DM.
    run("UPDATE streak_reminders SET state = 'off', asked_at = 'epoch'");
    assertEquals(Map.of(ID, "failed"), store.reminders(List.of(ID)));
    assertEquals(true, store.askReminders(ID));
    assertEquals(Map.of(ID, "asked"), store.reminders(List.of(ID)));
  }

  @Test
  void comesBackAfterADroppedConnection() throws SQLException {
    store.vote(ID, "Rosie", true, "a", NOW, true);
    run("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = 'Left4Chat proxy'");
    int tries = 0;
    while (true) {
      try {
        store.vote(ID, "Rosie", true, "b", NOW, true);
        break;
      } catch (SQLException e) {
        if (++tries == 3) {
          throw e;
        }
      }
    }
    assertEquals("2", ask("SELECT count(*) FROM votes"));
  }
}
