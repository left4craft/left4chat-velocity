package me.sisko.left4chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import me.sisko.left4chat.PatronRules.Outcome;
import me.sisko.left4chat.PatronRules.Patron;
import me.sisko.left4chat.PatronRules.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PatronRulesTest {

  private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");
  private static final Instant UNTIL = Instant.parse("2027-01-22T18:00:00Z");

  @Test
  void newPatronIsAnnouncedOnce() {
    assertEquals(new Outcome(State.ACTIVE, true, false, false),
        PatronRules.decide(true, false, false, State.NONE, true, false));
    // A renewal and a restart both look like this.
    assertEquals(new Outcome(State.ACTIVE, false, false, false),
        PatronRules.decide(true, false, false, State.ACTIVE, true, false));
  }

  @Test
  void endIsToldNowWhenOnline() {
    assertEquals(new Outcome(State.NONE, false, true, false),
        PatronRules.decide(false, false, false, State.ACTIVE, true, false));
    assertEquals(new Outcome(State.NONE, false, false, false),
        PatronRules.decide(false, false, false, State.NONE, true, false));
  }

  @Test
  void endWaitsForAnOfflinePlayer() {
    assertEquals(new Outcome(State.ENDED, false, false, false),
        PatronRules.decide(false, false, false, State.ACTIVE, false, false));
    assertEquals(new Outcome(State.ENDED, false, false, false),
        PatronRules.decide(false, false, false, State.ENDED, false, false));
    assertEquals(new Outcome(State.NONE, false, true, false),
        PatronRules.decide(false, false, false, State.ENDED, true, false));
  }

  @Test
  void endIsSilentForAPatronAnotherWay() {
    assertEquals(new Outcome(State.NONE, false, false, false),
        PatronRules.decide(false, false, false, State.ACTIVE, true, true));
    assertEquals(new Outcome(State.NONE, false, false, false),
        PatronRules.decide(false, false, false, State.ENDED, false, true));
  }

  @Test
  void buyingAgainAfterItEndedIsAnnounced() {
    assertEquals(new Outcome(State.ACTIVE, true, false, false),
        PatronRules.decide(true, false, false, State.ENDED, false, false));
  }

  @Test
  void giftIsToldOnce() {
    assertEquals(new Outcome(State.ACTIVE, true, false, true),
        PatronRules.decide(true, true, false, State.NONE, true, false));
    // A renewal of the gift.
    assertEquals(new Outcome(State.ACTIVE, false, false, false),
        PatronRules.decide(true, true, false, State.ACTIVE, true, false));
  }

  @Test
  void giftWaitsForAnOfflinePlayer() {
    assertEquals(new Outcome(State.GIFTED, true, false, false),
        PatronRules.decide(true, true, false, State.NONE, false, false));
    // Still waiting after a restart, without a second announcement.
    assertEquals(new Outcome(State.GIFTED, false, false, false),
        PatronRules.decide(true, true, false, State.GIFTED, false, false));
    assertEquals(new Outcome(State.ACTIVE, false, false, true),
        PatronRules.decide(true, true, false, State.GIFTED, true, false));
  }

  @Test
  void foreverGiftedToAMonthlyPatronIsTold() {
    assertEquals(new Outcome(State.ACTIVE, false, false, true),
        PatronRules.decide(true, true, true, State.ACTIVE, true, false));
    assertEquals(new Outcome(State.ACTIVE, false, false, false),
        PatronRules.decide(true, false, true, State.ACTIVE, true, false));
  }

  @Test
  void activeUntilTheDate() {
    Patron monthly = new Patron(ID, "Rosie", UNTIL, UNTIL, false);
    assertTrue(monthly.active(UNTIL.minusSeconds(1)));
    assertFalse(monthly.active(UNTIL));
    assertTrue(new Patron(ID, "Rosie", null, null, false).active(UNTIL));
  }

  @Test
  void parsesTheContract() {
    assertEquals(
        List.of(new Patron(ID, "Captain_Sisko", UNTIL, UNTIL, false), new Patron(ID, "Rosie", null, null, false)),
        PatronRules.parse("""
            {"patrons":[
              {"uuid":"00000000-0000-4000-8000-000000000001","name":"Captain_Sisko",
               "until":"2027-01-22T18:00:00.000Z","renews":true},
              {"uuid":"00000000-0000-4000-8000-000000000001","name":"Rosie",
               "until":null,"renews":false}]}"""));
    assertEquals(
        List.of(new Patron(ID, "Rosie", UNTIL, UNTIL.minusSeconds(259200), true)),
        PatronRules.parse("""
            {"patrons":[{"uuid":"00000000-0000-4000-8000-000000000001","name":"Rosie","gift":true,
              "until":"2027-01-22T18:00:00.000Z","paid_until":"2027-01-19T18:00:00.000Z"}]}"""));
    assertEquals(List.of(), PatronRules.parse("{\"patrons\":[]}"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "",
      "<!DOCTYPE html><html></html>",
      "[]",
      "{}",
      "{\"patrons\":null}",
      "{\"patrons\":[{\"uuid\":\"00000000-0000-4000-8000-000000000001\",\"name\":\"Rosie\"}]}",
      "{\"patrons\":[{\"uuid\":\"00000000-0000-4000-8000-000000000001\",\"until\":null}]}",
      "{\"patrons\":[{\"uuid\":\"Rosie\",\"name\":\"Rosie\",\"until\":null}]}",
      "{\"patrons\":[{\"uuid\":\"00000000-0000-4000-8000-000000000001\",\"name\":\"Rosie\",\"until\":\"soon\"}]}",
      "{\"patrons\":[{\"uuid\":\"00000000-0000-4000-8000-000000000001\",\"name\":\"Rosie\",\"until\":null,\"gift\":\"yes\"}]}",
      "{\"patrons\":[{\"uuid\":\"00000000-0000-4000-8000-000000000001\",\"name\":\"Rosie\",\"until\":null}"
  })
  void rejectsMalformedBodies(String body) {
    assertThrows(RuntimeException.class, () -> PatronRules.parse(body));
  }
}
