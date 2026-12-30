# Left4Chat — Velocity port

Velocity 4 rewrite of the BungeeCord `left4chat-bungee-1.0-jar-with-dependencies.jar`
that ran on the old proxy. No source was available, so the original was decompiled
from the shipped jar and reimplemented against the Velocity API.

## What it does

Unchanged from the Bungee version:

- Broadcasts `[+] <player> joined` / `[-] <player> left` network-wide.
- Tells the old server `[<] <player> switched to <server>` and the new one
  `[>] <player> switched from <server>`.
- Publishes `{"type":"join|leave","name":"<player>"}` on the `minecraft.chat`
  Redis channel for the Discord bot.
- Keeps the `minecraft.players` Redis key holding a JSON array of
  `{username, uuid, server}` for everyone online.
- Sends the welcome MOTD on first connect.
- Suppresses all of the above for players LiteBans is about to kick.

Added since the port:

- `/announce <message>`, from the console only: a line for everybody in the game
  and on Discord. The updater uses it before a restart.
- Server alias commands (`/hub`, `/survival`, ...) — the old proxy's
  BungeeAliases plugin, folded in.
- Reconnects players to the server they were last on, via a Redis hash.
- The two lines and the icon in the server list, instead of ServerListPlus. To
  change the lines, set `server-list.lines` in `config.yml`. They are live a few
  seconds after saving, no restart needed. `{version}` is the Minecraft version
  of the Paper servers. Without the setting, the lines in the jar are used. The icon is `src/main/resources/server-icon.png`.
- The links in the pause menu, instead of AdvancedLinks. They are in
  `PauseLinks.java`.
- Voting streaks: see below.
- Vote rewards, while voting streaks are off: when NuVotifier (running on this
  proxy) receives a vote, a configurable message is broadcast network-wide and configurable console
  commands are published to `minecraft.console.<server>.in`, where the
  Paper-side Left4Chat's console relay runs them. By default the survival
  server runs `eco give <player> 100`. Requires NuVotifier on the proxy;
  without it the feature logs a warning and stays off.
- Patron sync: see below.

## Voting streaks

Off until `database.password` in `config.yml` is set. Existing files need the
`database` block added by hand. Needs NuVotifier and LuckPerms on the proxy, and
the tables `votes`, `streaks` and `streak_reminders` from the site's `migrations/006_votes.sql`. The
Paper-side Left4Chat on survival pays the $100 per vote from the same database.

Votes on 3 different sites in a day make the streak grow. 1 or 2 keep it. A day
without votes uses a freeze, and without a freeze the streak ends. The rules are
in `StreakRule.java`, what a streak unlocks in `StreakPerk.java` and every line
players see in `StreakText.java`. A vote day starts at 08:00 UTC.

- The group for 8 weeks has to exist: `lp creategroup patron-streak` and
  `lp group patron-streak parent set patron`. Without it the rest still works.
- Perks are LuckPerms nodes that expire when the streak would, so nothing has to
  take them away. The plugin replaces only expiring nodes with those keys.
- Everyone hears it once a day when a player's streak grows, also on Discord.
- `/streak` and `/vote` show the streak, `/streak perks` and
  `/streak leaderboard` the rest. Staff with `left4chat.streak.set` can use
  `/streak set <player> <days>`, which also corrects the perks.
- `/streak reminders` turns reminders on Discord on or off for players who linked
  it. The plugin only writes `streak_reminders`. The Discord bot sends them.
- Votes wait in `plugins/left4chat/votes.pending` while Postgres or Mojang's
  name lookup doesn't answer, and count for the day they arrived.
- With TAB on the proxy, the streak is beside the name in the player list.
- The second line in the server list is about the streak of whoever last joined
  from that address. Redis keeps this in `minecraft.addresses` for 90 days, as
  hashes. Their salt is `plugins/left4chat/address-salt`.
- The proxy is the only writer of `streaks` and keeps it in memory. After
  changing the table by hand, restart the proxy.

Redis: `minecraft.votes` gets the player's UUID after each saved vote, and
`minecraft.chat` a message of type `announcement` for each line that Discord shows too.

## Patron sync

Off by default. Set `patrons.enabled: true` and put the site's
`PATRON_SYNC_SECRET` in `patrons.secret`; a blank secret, or one with
anything but plain ASCII characters in it, keeps it off. Existing `config.yml`
files need the `patrons` block added by hand.

LuckPerms must be on the proxy, with its messaging service configured so that
the other servers see a change at once, and needs the group:

```
lp creategroup patron-paid
lp group patron-paid parent set patron
```

Every 60 seconds the proxy reads `<url>/api/patrons` and, for each player on it,
sets `group.patron-paid` permanently or until the paid date, or clears it once
that date has passed. It never touches `patron`, never removes a player who is
missing from the list, and does nothing if the request fails or any part of the
response is malformed.

- A new paid rank is announced to everyone, also on Discord. Renewals and restarts are silent.
- A player who gets Forever while online is also told privately, including when
  they upgrade from Monthly.
- A gift is told to the player instead, now or on their next connection. The
  announcement never says it was a gift.
- When it ends, the player is told once, now or on their next connection, unless
  they are still a Patron another way.

What has already been announced is kept per player as LuckPerms meta
`patron-paid` (`ACTIVE`, `GIFTED` or `ENDED`). Leave it alone: clearing `ACTIVE` announces
the player again after the next restart.

## Building

Needs JDK 25 — Velocity 4.0.0's class files are major version 69, so an older
compiler cannot read them.

```sh
./gradlew build
# -> build/libs/left4chat-velocity-2.5.0.jar
```

The tests of the vote database only run if there is one:

```sh
docker run -d --rm --name votes-test -e POSTGRES_PASSWORD=test -p 127.0.0.1:54329:5432 postgres:16-alpine
TEST_POSTGRES_PORT=54329 ./gradlew test
docker rm -f votes-test
```

Drop the jar in the proxy's `plugins/` directory. On first start it writes
`plugins/left4chat/config.yml`; the deployment copy for the OVH proxy is kept at
`../ovh-server/velocity/plugins/left4chat/config.yml`.

`libs/litebans-api-2.19.0.jar` is the `litebans.api` package lifted out of
LiteBans.jar, because LiteBans publishes no public Maven artifact. Regenerate it
when LiteBans is upgraded:

```sh
unzip -q LiteBans.jar 'litebans/api/*' -d /tmp/lb
(cd /tmp/lb && jar cf litebans-api-<version>.jar litebans)
```

`libs/nuvotifier-api-2.7.3.jar` is the `Vote` model and Velocity `VotifierEvent`
lifted out of the NuVotifier release jar, because NuVotifier's JitPack builds
are broken for every 2.7.x tag. Regenerate it when NuVotifier is upgraded:

```sh
curl -LO https://github.com/NuVotifier/NuVotifier/releases/download/v<version>/nuvotifier.jar
unzip -q nuvotifier.jar 'com/vexsoftware/votifier/velocity/event/*' \
    'com/vexsoftware/votifier/model/Vote.class' -d /tmp/nv
(cd /tmp/nv && jar cf nuvotifier-api-<version>.jar com)
```

`libs/tab-api-6.3.0.jar` is TAB's API lifted out of its release jar. It only has
to change when TAB changes the API:

```sh
unzip -q TAB.jar 'me/neznamy/tab/api/*' -d /tmp/tab
(cd /tmp/tab && jar cf tab-api-<version>.jar me)
```

## Decompiled original

`decompiled/me/sisko/left4chat/` holds the CFR output for `Main`,
`PlayerListUpdater` and `MOTDSender` — the entire original plugin, about 120
lines. Kept for reference when diffing behaviour.

## API mapping

| BungeeCord | Velocity 4 |
| --- | --- |
| `Plugin` subclass + `plugin.yml` | `@Plugin`-annotated class, descriptor generated by the API's annotation processor |
| `onEnable()` | `@Subscribe ProxyInitializeEvent` |
| `PostLoginEvent` | `PostLoginEvent` (`com.velocitypowered.api.event.connection`) |
| `PlayerDisconnectEvent` | `DisconnectEvent` |
| `ServerSwitchEvent`, `getFrom()` null on first join | `ServerConnectedEvent`, `getPreviousServer()` empty on first join |
| `ProxyServer.broadcast(BaseComponent[])` | `ProxyServer.sendMessage(Component)` — `ProxyServer` is an `Audience` |
| `ServerInfo.getPlayers()` | `RegisteredServer.getPlayersConnected()` |
| `ProxiedPlayer.getServer().getInfo().getName()` | `Player.getCurrentServer()` → `Optional<ServerConnection>` |
| `ProxiedPlayer.getDisplayName()` | `Player.getUsername()` — Velocity has no proxy-side display name |
| `ChatColor.translateAlternateColorCodes('&', s)` | `LegacyComponentSerializer.legacyAmpersand().deserialize(s)` |
| `getProxy().getScheduler().schedule(plugin, task, 1, SECONDS)` | `proxy.getScheduler().buildTask(plugin, task).delay(...).schedule()` |
| `litebans.api.Database` | unchanged — the LiteBans API is platform-neutral |

## Behavioural changes

Everything here is a deliberate departure from the decompiled original. Each one
can be reverted through config except where noted.

1. **Redis host, password, MOTD and the four message prefixes are now
   configuration.** They were compiled into the old jar, pointing at the dead
   `10.8.0.2` VPN address. That also means the old Redis password was shipped
   inside a distributed jar and should be treated as compromised.

2. **Connections are pooled.** The original constructed a `new Jedis(...)`,
   re-authenticated, issued one command and closed the socket — on every join,
   every leave and every player-list refresh. Now a single pooled `RedisClient`
   is held for the plugin's lifetime.

3. **Redis and LiteBans work happens off the event thread.** The original ran
   `Database.get().isPlayerBanned(...)` — a SQL round trip — inline in the Bungee
   login sequence. That was survivable against a LAN database; against
   PlanetScale it would add its latency to every login.

4. **Redis failures no longer propagate.** They are logged and swallowed, so a
   Redis outage costs announcements rather than breaking joins.

5. **The MOTD is sent on first `ServerPostConnectEvent`** instead of on a
   one-second timer after login. The original's delay was working around the
   player not being on a backend server yet; this waits for the actual event.
   `motd.delay-millis` adds a delay on top if something else clears chat on join.

6. **Player-list writes are coalesced.** Ten simultaneous joins scheduled ten
   identical Redis writes before; now overlapping requests collapse into one.

7. **A player with no current server no longer breaks the player list.** Bungee's
   `getServer()` returned `null` mid-handshake and the resulting NPE aborted the
   whole update, leaving the key stale. Their `server` field is now `null`.

8. **`refresh-interval-seconds`** optionally republishes the player list on a
   timer as a safety net. Off by default in the bundled config, set to 60 in the
   OVH deployment config. Set to 0 for the old behaviour.

9. **The player list key is cleared on proxy shutdown**, instead of leaving the
   Discord bot showing a full server until the proxy comes back.

10. **The switching player no longer receives their own "switched from"
    message.** The original excluded them from the old server's broadcast but not
    the new server's — asymmetric, and almost certainly unintended. Not
    configurable; revert in `Left4Chat#onServerConnected` if the old behaviour is
    wanted.

## Not carried over

Nothing. The original had no commands, no permissions and no other listeners.
