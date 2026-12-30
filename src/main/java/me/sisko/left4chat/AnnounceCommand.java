package me.sisko.left4chat;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.RawCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/** /announce: a line for everybody in the game and on Discord. The updater uses it before a restart. */
final class AnnounceCommand implements RawCommand {

  private final ProxyServer proxy;
  private final RedisBridge redis;

  AnnounceCommand(ProxyServer proxy, RedisBridge redis) {
    this.proxy = proxy;
    this.redis = redis;
  }

  void register(Object plugin) {
    CommandManager commands = proxy.getCommandManager();
    commands.register(commands.metaBuilder("announce").plugin(plugin).build(), this);
  }

  @Override
  public void execute(Invocation invocation) {
    if (invocation.arguments().isBlank()) {
      invocation.source().sendMessage(Component.text("/announce <message>"));
      return;
    }
    Component line = LegacyComponentSerializer.legacyAmpersand().deserialize(invocation.arguments());
    proxy.sendMessage(line);
    redis.announce(PlainTextComponentSerializer.plainText().serialize(line));
  }

  @Override
  public boolean hasPermission(Invocation invocation) {
    return invocation.source() instanceof ConsoleCommandSource;
  }
}
