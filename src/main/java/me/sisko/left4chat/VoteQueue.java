package me.sisko.left4chat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;

/** Votes that are not in the database yet, in order. Also kept in a small file, so a restart loses none. */
final class VoteQueue {

  record Pending(String name, String site, Instant at) {
  }

  private final Path file;
  private final Logger logger;
  private final List<Pending> votes = new ArrayList<>();
  private boolean loaded;
  private boolean saved = true;

  VoteQueue(Path file, Logger logger) {
    this.file = file;
    this.logger = logger;
    load();
  }

  /** Puts what the file holds before what has come in since. */
  private void load() {
    List<Pending> stored = new ArrayList<>();
    try {
      for (String line : Files.readAllLines(file)) {
        try {
          JsonObject vote = JsonParser.parseString(line).getAsJsonObject();
          stored.add(new Pending(vote.get("name").getAsString(), vote.get("site").getAsString(),
              Instant.parse(vote.get("at").getAsString())));
        } catch (RuntimeException e) {
          logger.warn("Skipping an unreadable line in {}", file);
        }
      }
    } catch (NoSuchFileException e) {
      // Nothing is waiting.
    } catch (IOException e) {
      logger.error("Could not read {}", file, e);
      return;
    }
    votes.addAll(0, stored);
    loaded = true;
  }

  /** Tries again what the disk didn't take. */
  synchronized void flush() {
    if (!loaded || !saved) {
      save();
    }
  }

  synchronized List<Pending> all() {
    return List.copyOf(votes);
  }

  synchronized void add(Pending vote) {
    votes.add(vote);
    save();
  }

  synchronized void remove(Pending vote) {
    votes.remove(vote);
    save();
  }

  private void save() {
    saved = false;
    if (!loaded) {
      load();
    }
    if (!loaded) {
      return; // or the votes in it would be lost
    }
    List<String> lines = new ArrayList<>();
    for (Pending vote : votes) {
      JsonObject json = new JsonObject();
      json.addProperty("name", vote.name());
      json.addProperty("site", vote.site());
      json.addProperty("at", vote.at().toString());
      lines.add(json.toString());
    }
    try {
      Path next = file.resolveSibling(file.getFileName() + ".tmp");
      Files.write(next, lines);
      Files.move(next, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      saved = true;
    } catch (IOException e) {
      logger.error("Could not write {}", file, e);
    }
  }
}
