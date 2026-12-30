package me.sisko.left4chat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.types.InheritanceNode;
import net.luckperms.api.query.QueryOptions;
import org.slf4j.Logger;

/**
 * Writes what a streak unlocks into LuckPerms, each with the time it ends, so
 * nothing has to take it away. Owns only expiring nodes with these keys. Blocks.
 */
final class StreakGrants {

  static final int BACK_HOURS = 36;

  /** For any vote: return to where you died. */
  private static final String BACK = "essentials.back.ondeath";
  private static final String RANK = "patron";
  private static final String STREAK_RANK = "patron-streak";

  private static final Set<String> KEYS = Stream.concat(Stream.of(BACK),
      Arrays.stream(StreakPerk.values()).flatMap(perk -> perk.nodes.stream())).collect(Collectors.toSet());

  private final LuckPerms luckPerms = LuckPermsProvider.get();
  private final Logger logger;
  private boolean warned;
  /** Saved, perhaps, but the other servers haven't been told. */
  private final Set<UUID> unpushed = new HashSet<>();

  StreakGrants(Logger logger) {
    this.logger = logger;
  }

  void apply(VoteStore.Row row, Instant now) {
    StreakRule rule = row.rule().at(StreakRule.day(now));
    Set<Node> after = new HashSet<>();
    if (backUntil(row).isAfter(now)) {
      after.add(node(BACK, "survival", backUntil(row)));
    }
    for (StreakPerk perk : StreakPerk.values()) {
      if (rule.streak >= perk.days && (perk != StreakPerk.PATRON || rankExists())) {
        perk.nodes.forEach(key -> after.add(node(key, perk.server, rule.until())));
      }
    }

    lock();
    try {
      User user = load(row.uuid());
      Set<Node> before = user.data().toCollection().stream().filter(StreakGrants::ours).collect(Collectors.toSet());
      if (!after.equals(before)) {
        user.data().clear(StreakGrants::ours);
        after.forEach(user.data()::add);
        unpushed.add(row.uuid());
        await(luckPerms.getUserManager().saveUser(user));
      } else if (!unpushed.contains(row.uuid())) {
        return;
      }
      // Saving does not tell the other servers; this does.
      luckPerms.getMessagingService().ifPresent(messaging -> messaging.pushUserUpdate(user));
      unpushed.remove(row.uuid());
    } finally {
      PatronSync.USERS.unlock();
    }
  }

  /** When the /back from their last vote ends. */
  static Instant backUntil(VoteStore.Row row) {
    return row.lastVote() == null ? Instant.EPOCH
        : row.lastVote().plus(Duration.ofHours(BACK_HOURS)).truncatedTo(ChronoUnit.SECONDS);
  }

  /** Whether they are a Patron by more than their streak. */
  boolean otherPatron(UUID uuid) {
    lock();
    try {
      return otherPatron(load(uuid));
    } finally {
      PatronSync.USERS.unlock();
    }
  }

  /** The same for somebody online, without waiting. */
  boolean onlinePatron(UUID uuid) {
    User user = luckPerms.getUserManager().getUser(uuid);
    return user != null && otherPatron(user);
  }

  private boolean otherPatron(User user) {
    return user.getNodes(NodeType.INHERITANCE).stream()
        .filter(node -> node.getValue() && !node.hasExpired() && !node.getGroupName().equals(STREAK_RANK))
        .map(InheritanceNode::getGroupName)
        .anyMatch(name -> name.equals(RANK) || inheritsRank(luckPerms.getGroupManager().getGroup(name)));
  }

  private static boolean inheritsRank(Group group) {
    return group != null && group.getInheritedGroups(QueryOptions.nonContextual()).stream()
        .anyMatch(parent -> parent.getName().equals(RANK));
  }

  private boolean rankExists() {
    boolean exists = luckPerms.getGroupManager().getGroup(STREAK_RANK) != null;
    if (!exists && !warned) {
      warned = true;
      logger.warn("LuckPerms has no group {}, so an 8-week streak doesn't give Patron", STREAK_RANK);
    }
    return exists;
  }

  /** PatronSync has no time limit, and votes mustn't wait for it. */
  private static void lock() {
    try {
      if (!PatronSync.USERS.tryLock(10, TimeUnit.SECONDS)) {
        throw new CompletionException(new TimeoutException("PatronSync is still busy"));
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CompletionException(e);
    }
  }

  private User load(UUID uuid) {
    return await(luckPerms.getUserManager().loadUser(uuid));
  }

  private static <T> T await(CompletableFuture<T> pending) {
    return pending.orTimeout(10, TimeUnit.SECONDS).join();
  }

  private static boolean ours(Node node) {
    return node.hasExpiry() && KEYS.contains(node.getKey());
  }

  private static Node node(String key, String server, Instant end) {
    var node = Node.builder(key).expiry(end);
    return server == null ? node.build() : node.withContext("server", server).build();
  }
}
