package me.sisko.left4chat;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;

/**
 * Which player last joined from an address, so the server list can speak to
 * them. Redis holds only salted hashes, and the salt is not in Redis. Answers
 * come from memory.
 */
final class KnownAddresses {

  private static final String KEY = "minecraft.addresses";
  private static final int DAYS = 90;

  /** @param patron whether they were a Patron by more than their streak */
  record Known(UUID uuid, int day, boolean patron) {

    static Known parse(String stored) {
      String[] parts = stored.split(" ");
      return new Known(UUID.fromString(parts[0]), Integer.parseInt(parts[1]), Boolean.parseBoolean(parts[2]));
    }

    @Override
    public String toString() {
      return uuid + " " + day + " " + patron;
    }
  }

  private final RedisBridge redis;
  private final byte[] salt;
  private final Map<String, Known> known = new ConcurrentHashMap<>();
  /** What Redis didn't take yet. */
  private final Set<String> unsaved = ConcurrentHashMap.newKeySet();
  private boolean loaded;

  KnownAddresses(RedisBridge redis, Path saltFile, Logger logger) {
    this.redis = redis;
    this.salt = salt(saltFile, logger);
  }

  /** Reads what Redis has once it answers, and forgets what is too old. */
  void refresh(int today) {
    if (!loaded) {
      Map<String, String> stored = redis.hashGetAll(KEY);
      if (stored == null) {
        return;
      }
      loaded = true;
      stored.forEach((hash, value) -> {
        try {
          known.putIfAbsent(hash, Known.parse(value));
        } catch (RuntimeException e) {
          redis.hashDelete(KEY, hash); // not ours, or damaged
        }
      });
    }
    known.forEach((hash, player) -> {
      // Stays here until Redis has forgotten it too.
      if (player.day() < today - DAYS && redis.hashDelete(KEY, hash)) {
        known.remove(hash, player);
      }
    });
    unsaved.forEach(this::save);
  }

  void remember(InetAddress address, Known player) {
    String hash = hash(address);
    if (!player.equals(known.put(hash, player))) {
      save(hash);
    }
  }

  private void save(String hash) {
    Known player = known.get(hash);
    if (player == null || redis.hashSet(KEY, hash, player.toString())) {
      unsaved.remove(hash);
    } else {
      unsaved.add(hash);
    }
  }

  Known find(InetAddress address) {
    Known player = known.get(hash(address));
    return player == null || player.day() < StreakRule.day(Instant.now()) - DAYS ? null : player;
  }

  private String hash(InetAddress address) {
    byte[] bytes = address.getAddress();
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(salt);
      // The second half of an IPv6 address changes every day.
      digest.update(bytes.length == 16 ? Arrays.copyOf(bytes, 8) : bytes);
      return HexFormat.of().formatHex(digest.digest(), 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }

  private static byte[] salt(Path file, Logger logger) {
    byte[] salt = new byte[32];
    try {
      if (Files.exists(file)) {
        return Files.readAllBytes(file);
      }
      new SecureRandom().nextBytes(salt);
      Files.write(file, salt);
    } catch (IOException e) {
      logger.warn("Could not keep {}, so the server list forgets everybody on a restart: {}", file, e.toString());
      new SecureRandom().nextBytes(salt);
    }
    return salt;
  }
}
