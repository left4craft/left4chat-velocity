package me.sisko.left4chat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The parts of {@link PatronSync} that need neither the proxy nor LuckPerms. */
final class PatronRules {

  /**
   * One row from the site. A null {@code until} means forever.
   *
   * @param paidUntil {@code until} without the extra days for late payments, for display
   */
  record Patron(UUID uuid, String name, Instant until, Instant paidUntil, boolean gift) {

    boolean active(Instant now) {
      return until == null || until.isAfter(now);
    }
  }

  /** How far a player's paid rank has been announced. Stored in LuckPerms. */
  enum State {
    /** No paid rank, and nothing left to say about it. */
    NONE,
    /** Has a paid rank, already announced. */
    ACTIVE,
    /** As ACTIVE, but it was a gift and the player has not been told yet. */
    GIFTED,
    /** The paid rank ended and the player has not been told yet. */
    ENDED
  }

  record Outcome(State state, boolean announce, boolean tellEnded, boolean tellGift) {
  }

  /**
   * @param active whether the site says the rank is running
   * @param gift whether someone else paid for it
   * @param nowForever whether it has just become permanent
   * @param state what was stored after the previous change
   * @param online whether the player can read a message right now
   * @param otherPatron whether the player is still a Patron some other way
   */
  static Outcome decide(boolean active, boolean gift, boolean nowForever, State state,
      boolean online, boolean otherPatron) {
    if (active) {
      boolean announced = state == State.ACTIVE || state == State.GIFTED;
      boolean gifted = state == State.GIFTED || (gift && (!announced || nowForever));
      return new Outcome(gifted && !online ? State.GIFTED : State.ACTIVE,
          !announced, false, gifted && online);
    }
    if (state == State.NONE || otherPatron) {
      return new Outcome(State.NONE, false, false, false);
    }
    return online
        ? new Outcome(State.NONE, false, true, false)
        : new Outcome(State.ENDED, false, false, false);
  }

  /**
   * Parses the whole response before anything is applied.
   *
   * @throws RuntimeException if any part of it is malformed. In particular a
   *     missing {@code until} is an error, not forever.
   */
  static List<Patron> parse(String body) {
    List<Patron> out = new ArrayList<>();
    for (JsonElement element : JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("patrons")) {
      JsonObject row = element.getAsJsonObject();
      Instant until = instant(row.get("until"));
      out.add(new Patron(
          UUID.fromString(row.get("uuid").getAsString()),
          row.get("name").getAsString(),
          until,
          row.has("paid_until") ? instant(row.get("paid_until")) : until,
          row.has("gift") && bool(row.get("gift"))));
    }
    return out;
  }

  private static boolean bool(JsonElement value) {
    // getAsBoolean() reads anything else as false.
    if (!value.getAsJsonPrimitive().isBoolean()) {
      throw new IllegalArgumentException("Not a boolean: " + value);
    }
    return value.getAsBoolean();
  }

  private static Instant instant(JsonElement value) {
    return value.isJsonNull() ? null : Instant.parse(value.getAsString());
  }

  private PatronRules() {
  }
}
