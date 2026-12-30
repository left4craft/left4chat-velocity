package me.sisko.left4chat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import me.sisko.left4chat.StreakRule.Voted;

/**
 * The tables {@code votes}, {@code streaks} and {@code streak_reminders}. The
 * site's migrations create them, and nothing else writes streaks. The bot also
 * writes reminders. Everything here blocks.
 */
final class VoteStore implements AutoCloseable {

  /** @param lastVote null if a streak was only ever set by hand */
  record Row(UUID uuid, String name, StreakRule rule, Instant lastVote) {
  }

  record Saved(Row row, Voted voted) {
  }

  private static final String SELECT = """
      SELECT uuid, name, streak, best, freezes, lost, lost_until, day, sites, new_frozen, new_lost, new_unlocked,
        (SELECT max(voted_at) FROM votes WHERE votes.uuid = streaks.uuid)
      FROM streaks""";

  private final HikariDataSource pool;

  /** Nothing connects until the first query. */
  VoteStore(Left4ChatConfig.Database settings) {
    HikariConfig config = new HikariConfig();
    config.setPoolName("left4chat-postgres");
    config.setJdbcUrl("jdbc:postgresql://" + settings.host() + ":" + settings.port() + "/" + settings.database());
    config.setDriverClassName(org.postgresql.Driver.class.getName());
    config.setUsername(settings.user());
    config.setPassword(settings.password());
    config.setMaximumPoolSize(1); // one thread uses it
    config.setConnectionTimeout(5_000L);
    // Start without the database if need be; the pool keeps trying.
    config.setInitializationFailTimeout(-1L);
    config.addDataSourceProperty("connectTimeout", "5");
    config.addDataSourceProperty("socketTimeout", "10");
    config.addDataSourceProperty("sslmode", settings.sslMode());
    // The driver can't read the system's certificates, so it uses Java's.
    config.addDataSourceProperty("sslfactory", org.postgresql.ssl.DefaultJavaSSLFactory.class.getName());
    // The pooled endpoint is PgBouncer in transaction mode, where named statements don't survive.
    config.addDataSourceProperty("prepareThreshold", "0");
    config.addDataSourceProperty("ApplicationName", "Left4Chat proxy");
    this.pool = new HikariDataSource(config);
  }

  List<Row> all() throws SQLException {
    try (Connection connection = pool.getConnection();
        PreparedStatement select = connection.prepareStatement(SELECT);
        ResultSet found = select.executeQuery()) {
      List<Row> rows = new ArrayList<>();
      while (found.next()) {
        rows.add(row(found));
      }
      return rows;
    }
  }

  /**
   * Saves a vote and what it does to the streak, both or neither.
   *
   * @param exact whether the name is spelled as Mojang has it. If not, a name we have stays.
   * @param told whether the player is about to read what this vote did
   * @return 0 sites if this one was already saved for that day
   */
  Saved vote(UUID uuid, String name, boolean exact, String site, Instant at, boolean told) throws SQLException {
    return transaction(connection -> {
      int day = StreakRule.day(at);
      try (PreparedStatement insert = connection.prepareStatement("""
          INSERT INTO votes (uuid, site, day, voted_at, told) VALUES (?, ?, ?, ?, ?)
          ON CONFLICT (uuid, site, day) DO NOTHING""")) {
        insert.setObject(1, uuid);
        insert.setString(2, site);
        insert.setInt(3, day);
        insert.setObject(4, at.atOffset(ZoneOffset.UTC));
        insert.setBoolean(5, told);
        if (insert.executeUpdate() == 0) {
          return new Saved(find(connection, uuid, name), new Voted(0, false, false, List.of()));
        }
      }
      Row before = find(connection, uuid, name);
      Voted voted = before.rule().vote(site, day);
      if (told) {
        before.rule().newUnlocked.clear();
      }
      // Not settled any further: more votes of that day may be waiting.
      Row after = new Row(uuid, exact ? name : before.name(), before.rule(), before.lastVote());
      save(connection, after);
      return new Saved(after, voted);
    });
  }

  /** Changes a streak some other way than by a vote. */
  Row change(UUID uuid, String name, int today, Consumer<StreakRule> change) throws SQLException {
    return transaction(connection -> {
      Row before = find(connection, uuid, name);
      before.rule().settle(today);
      change.accept(before.rule());
      Row after = new Row(uuid, name, before.rule(), before.lastVote());
      save(connection, after);
      return after;
    });
  }

  /**
   * @return off, failed, asked or on for each of these players who has linked Discord and ever asked. Failed is
   *     off because the bot couldn't DM them.
   */
  Map<UUID, String> reminders(Collection<UUID> players) throws SQLException {
    try (Connection connection = pool.getConnection();
        PreparedStatement select = connection.prepareStatement("""
            SELECT uuid, CASE WHEN state = 'off' AND asked_at = 'epoch' THEN 'failed' ELSE state END
            FROM discord_users JOIN streak_reminders ON discord_id = discordID
            WHERE uuid = ANY (?)""")) {
      select.setArray(1, connection.createArrayOf("uuid", players.toArray()));
      try (ResultSet found = select.executeQuery()) {
        Map<UUID, String> states = new HashMap<>();
        while (found.next()) {
          states.put(found.getObject(1, UUID.class), found.getString(2));
        }
        return states;
      }
    }
  }

  /**
   * Asks the bot to turn reminders on, unless they are.
   *
   * @return whether they have linked Discord
   */
  boolean askReminders(UUID uuid) throws SQLException {
    try (Connection connection = pool.getConnection();
        PreparedStatement upsert = connection.prepareStatement("""
            WITH link AS (SELECT discordID FROM discord_users WHERE uuid = ? AND discordID IS NOT NULL),
            asked AS (
              INSERT INTO streak_reminders (discord_id, state, asked_at) SELECT discordID, 'asked', now() FROM link
              ON CONFLICT (discord_id) DO UPDATE SET state = 'asked', asked_at = now()
                WHERE streak_reminders.state = 'off')
            SELECT FROM link""")) {
      upsert.setObject(1, uuid);
      try (ResultSet found = upsert.executeQuery()) {
        return found.next();
      }
    }
  }

  void stopReminders(UUID uuid) throws SQLException {
    try (Connection connection = pool.getConnection();
        PreparedStatement update = connection.prepareStatement("""
            UPDATE streak_reminders SET state = 'off'
            WHERE discord_id = (SELECT discordID FROM discord_users WHERE uuid = ?)""")) {
      update.setObject(1, uuid);
      update.executeUpdate();
    }
  }

  /** A new streak if they have none. */
  private static Row find(Connection connection, UUID uuid, String name) throws SQLException {
    try (PreparedStatement select = connection.prepareStatement(SELECT + " WHERE uuid = ?")) {
      select.setObject(1, uuid);
      try (ResultSet found = select.executeQuery()) {
        return found.next() ? row(found) : new Row(uuid, name, new StreakRule(), lastVote(connection, uuid));
      }
    }
  }

  private static Instant lastVote(Connection connection, UUID uuid) throws SQLException {
    try (PreparedStatement select = connection.prepareStatement("SELECT max(voted_at) FROM votes WHERE uuid = ?")) {
      select.setObject(1, uuid);
      try (ResultSet found = select.executeQuery()) {
        found.next();
        return instant(found, 1);
      }
    }
  }

  private static Row row(ResultSet found) throws SQLException {
    StreakRule rule = new StreakRule();
    rule.streak = found.getInt(3);
    rule.best = found.getInt(4);
    rule.freezes = found.getInt(5);
    rule.lost = found.getInt(6);
    rule.lostUntil = found.getInt(7);
    rule.day = found.getInt(8);
    rule.sites = new TreeSet<>(List.of((String[]) found.getArray(9).getArray()));
    rule.newFrozen = found.getInt(10);
    rule.newLost = found.getInt(11);
    for (Integer days : (Integer[]) found.getArray(12).getArray()) {
      Arrays.stream(StreakPerk.values()).filter(perk -> perk.days == days).forEach(rule.newUnlocked::add);
    }
    return new Row(found.getObject(1, UUID.class), found.getString(2), rule, instant(found, 13));
  }

  private static void save(Connection connection, Row row) throws SQLException {
    StreakRule rule = row.rule();
    try (PreparedStatement upsert = connection.prepareStatement("""
        INSERT INTO streaks (uuid, name, streak, best, freezes, lost, lost_until, day, sites, new_frozen, new_lost,
          new_unlocked, until)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (uuid) DO UPDATE SET (name, streak, best, freezes, lost, lost_until, day, sites, new_frozen,
          new_lost, new_unlocked, until) = (EXCLUDED.name, EXCLUDED.streak, EXCLUDED.best, EXCLUDED.freezes, EXCLUDED.lost,
          EXCLUDED.lost_until, EXCLUDED.day, EXCLUDED.sites, EXCLUDED.new_frozen, EXCLUDED.new_lost,
          EXCLUDED.new_unlocked, EXCLUDED.until)""")) {
      Array sites = connection.createArrayOf("text", rule.sites.toArray());
      upsert.setObject(1, row.uuid());
      upsert.setString(2, row.name());
      upsert.setInt(3, rule.streak);
      upsert.setInt(4, rule.best);
      upsert.setInt(5, rule.freezes);
      upsert.setInt(6, rule.lost);
      upsert.setInt(7, rule.lostUntil);
      upsert.setInt(8, rule.day);
      upsert.setArray(9, sites);
      upsert.setInt(10, rule.newFrozen);
      upsert.setInt(11, rule.newLost);
      upsert.setArray(12, connection.createArrayOf("integer",
          rule.newUnlocked.stream().map(perk -> perk.days).toArray()));
      upsert.setObject(13, rule.until().atOffset(ZoneOffset.UTC));
      upsert.executeUpdate();
    }
  }

  private static Instant instant(ResultSet found, int column) throws SQLException {
    OffsetDateTime time = found.getObject(column, OffsetDateTime.class);
    return time == null ? null : time.toInstant();
  }

  private interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  private <T> T transaction(Work<T> work) throws SQLException {
    try (Connection connection = pool.getConnection()) {
      connection.setAutoCommit(false);
      T result = work.run(connection);
      connection.commit(); // without it, closing the connection rolls back
      return result;
    }
  }

  @Override
  public void close() {
    pool.close();
  }
}
