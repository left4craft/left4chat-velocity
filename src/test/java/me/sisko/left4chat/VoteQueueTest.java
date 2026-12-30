package me.sisko.left4chat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import me.sisko.left4chat.VoteQueue.Pending;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

class VoteQueueTest {

  private static final Pending FIRST = new Pending("Rosie", "a \"quoted\" site", Instant.parse("2027-01-22T18:00:00.123456Z"));
  private static final Pending SECOND = new Pending("Rosie", "b", Instant.parse("2027-01-22T18:00:01Z"));

  @TempDir
  Path directory;

  private VoteQueue open() {
    return new VoteQueue(directory.resolve("votes.pending"), NOPLogger.NOP_LOGGER);
  }

  @Test
  void survivesARestartInOrder() throws Exception {
    VoteQueue queue = open();
    queue.add(FIRST);
    queue.add(SECOND);
    assertEquals(List.of(FIRST, SECOND), open().all());
    queue.remove(FIRST);
    assertEquals(List.of(SECOND), open().all());
    Files.writeString(directory.resolve("votes.pending"), "{\"name\":\"Ro", StandardOpenOption.APPEND);
    assertEquals(List.of(SECOND), open().all());
  }

  @Test
  void neverOverwritesAFileItCouldNotRead() throws Exception {
    open().add(FIRST);
    Path file = directory.resolve("votes.pending");
    Path away = directory.resolve("away");
    Files.move(file, away);
    Files.createDirectory(file); // can't be read as a file
    VoteQueue queue = open();
    queue.add(SECOND);
    assertEquals(List.of(SECOND), queue.all());
    Files.delete(file);
    Files.move(away, file);
    queue.flush();
    assertEquals(List.of(FIRST, SECOND), queue.all());
    assertEquals(List.of(FIRST, SECOND), open().all());
  }
}
