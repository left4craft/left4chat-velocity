package me.sisko.left4chat;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;

/** /streak and /vote, which are the same. */
final class StreakCommands implements SimpleCommand {

  private static final String SET = "left4chat.streak.set";

  private final ProxyServer proxy;
  private final Streaks streaks;

  StreakCommands(ProxyServer proxy, Streaks streaks) {
    this.proxy = proxy;
    this.streaks = streaks;
  }

  void register(Object plugin) {
    CommandManager commands = proxy.getCommandManager();
    commands.register(commands.metaBuilder("streak").aliases("vote").plugin(plugin).build(), this);
  }

  @Override
  public void execute(Invocation invocation) {
    String[] args = invocation.arguments();
    String first = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
    if (first.equals("set") && invocation.source().hasPermission(SET)) {
      if (args.length == 3 && args[1].matches(VoteListener.USERNAME) && args[2].matches("\\d{1,4}")) {
        streaks.set(args[1], Integer.parseInt(args[2]), invocation.source());
      } else {
        invocation.source().sendMessage(StreakText.SET_USAGE);
      }
    } else if (first.equals("leaderboard")) {
      invocation.source().sendMessage(streaks.leaderboard());
    } else if (!(invocation.source() instanceof Player player)) {
      invocation.source().sendMessage(Component.text("Only players can use this command."));
    } else if (first.equals("perks")) {
      player.sendMessage(streaks.perks(player));
    } else if (first.equals("reminders")) {
      streaks.toggleReminders(player);
    } else {
      player.sendMessage(streaks.screen(player));
    }
  }

  @Override
  public List<String> suggest(Invocation invocation) {
    String[] args = invocation.arguments();
    boolean staff = invocation.source().hasPermission(SET);
    if (args.length <= 1) {
      List<String> words = new ArrayList<>(List.of("perks", "leaderboard", "reminders"));
      if (staff) {
        words.add("set");
      }
      return matching(words.stream(), args.length == 0 ? "" : args[0]);
    }
    return staff && args.length == 2 && args[0].equalsIgnoreCase("set")
        ? matching(proxy.getAllPlayers().stream().map(Player::getUsername), args[1]) : List.of();
  }

  private static List<String> matching(Stream<String> words, String typed) {
    return words.filter(word -> word.regionMatches(true, 0, typed, 0, typed.length())).toList();
  }
}
