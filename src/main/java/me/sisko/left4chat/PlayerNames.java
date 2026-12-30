package me.sisko.left4chat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.luckperms.api.LuckPermsProvider;

/** Finds out who a name on a vote belongs to. Blocks. */
final class PlayerNames {

  /** @param exact whether the name is spelled as Mojang has it */
  record Found(UUID uuid, String name, boolean exact) {
  }

  private static final String MOJANG = "https://api.minecraftservices.com/minecraft/profile/lookup/name/";
  private static final int TIMEOUT_SECONDS = 10;

  private final ProxyServer proxy;
  private final HttpClient http = HttpClient.newHttpClient();

  PlayerNames(ProxyServer proxy) {
    this.proxy = proxy;
  }

  /**
   * @param name a valid username
   * @param askMojang whether to ask Mojang about a name we have never seen
   * @return empty if no Java account has it
   * @throws IOException if we could not find out
   */
  Optional<Found> find(String name, boolean askMojang) throws IOException {
    Player online = proxy.getPlayer(name).orElse(null);
    if (online != null) {
      return Optional.of(new Found(online.getUniqueId(), online.getUsername(), true));
    }
    UUID known = get(LuckPermsProvider.get().getUserManager().lookupUniqueId(name));
    if (known != null) {
      return Optional.of(new Found(known, name, false));
    }
    if (!askMojang) {
      throw new IOException("Mojang was not asked");
    }
    return askMojang(name);
  }

  private Optional<Found> askMojang(String name) throws IOException {
    HttpResponse<String> response = get(http.sendAsync(
        HttpRequest.newBuilder(URI.create(MOJANG + name)).build(), HttpResponse.BodyHandlers.ofString()));
    if (response.statusCode() == 404) {
      return Optional.empty();
    }
    if (response.statusCode() != 200) {
      throw new IOException("HTTP " + response.statusCode());
    }
    return Optional.of(parse(response.body()));
  }

  static Found parse(String body) throws IOException {
    try {
      JsonObject profile = JsonParser.parseString(body).getAsJsonObject();
      String id = profile.get("id").getAsString();
      return new Found(
          UUID.fromString(id.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5")),
          profile.get("name").getAsString(), true);
    } catch (RuntimeException e) {
      throw new IOException("Unexpected answer from Mojang", e);
    }
  }

  private static <T> T get(CompletableFuture<T> pending) throws IOException {
    try {
      return pending.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    } catch (Exception e) {
      throw new IOException(e);
    } finally {
      pending.cancel(true);
    }
  }
}
