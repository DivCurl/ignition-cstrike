# Deploying and Running Ignition Counter-Strike

[← Back to the README](../README.md)

How to install the module, where things go, who can get in, what it costs the gateway, and how to
test it in Docker. Building it yourself is in [Building](building.md).

- [Requirements](#requirements)
- [Install on a gateway](#install-on-a-gateway)
- [Matches](#matches)
- [Game data](#game-data)
- [Deployment file locations](#deployment-file-locations)
- [Key URLs](#key-urls)
- [Access](#access)
- [Stats and the leaderboard](#stats-and-the-leaderboard)
- [Game events as tags](#game-events-as-tags)
- [Metrics and the connection log](#metrics-and-the-connection-log)
- [Resource requirements](#resource-requirements)
- [Test gateway in Docker](#test-gateway-in-docker)
- [Testing Ignition versions](#testing-ignition-versions)

---

## Requirements

- Ignition 8.3 (tested on 8.3.0, 8.3.1, 8.3.10 and 8.3.11-rc1), or 2027.2 with the `-ign2027`
  build (tested on 2027.2.0-beta2). See [Compatibility](../README.md#compatibility).
- The signed `.modl`. For development, a gateway that allows unsigned modules
  (`-Dignition.allowunsignedmodules=true`) works too.
- Your own Counter-Strike 1.6: the `cstrike` and `valve` folders of the Steam install (app 10), and
  `cstrike_hd` for the HD models. `scripts/import-game-data` copies what's needed.
- The game code: `build/gamecode/` from your own build. The module doesn't carry it and it isn't
  released ([Game code](#game-code)).
- Nothing more for bots: the gateway makes their navigation files itself ([below](#matches)).
- Browsers with WebGL and WebAssembly, and about 150 MB of browser storage for every map's data
  (40 to 60 MB for one map).

---

## Install on a gateway

Got a release download? Follow [install.md](install.md) instead, since the setup zip has the
scripts it needs. From the source:

1. Use the `-signed.modl` build. For development only, you can allow unsigned modules instead: add
   `wrapper.java.additional.N=-Dignition.allowunsignedmodules=true` to
   `<ignition-install>/data/ignition.conf`, with `N` the next unused number, and restart the
   gateway.
2. Copy the game data. Run `scripts\import-game-data.ps1` (Windows) or
   `scripts/import-game-data.sh` with your Half-Life folder, then copy the contents of
   `assets/cstrike-data/` to `<ignition-install>/user-lib/cstrike/` (`scripts/deploy-assets` does
   that for a Docker gateway).
3. Copy the game code: `build/gamecode/` (made by the builds) to
   `<ignition-install>/user-lib/cstrike/gamecode/`. `scripts/deploy-module` and
   `scripts/setup-ignition-container` copy it into a Docker gateway with the module.
4. Install the module: **Gateway Config → Modules → Install or Upgrade Module**, pick the `.modl`.
   A self-signed module asks you to review and accept its certificate.
5. Open `http://<gateway>:8088/system/cstrike`. The first visit asks for a master password, set with
   a code from the gateway log (see [Access](#access)).

The module notices the data, waits until the copy has finished, and builds the browsers' packs
(about 11 seconds on a fast desktop). The stats bar says "Game Data: Ready" when they're done and
the game code matches the module ("No game code" until then), and `/system/cstrike/health` says
`"status":"ready"`. Then it compiles the match server and plays a
throwaway match for up to 20 seconds, so the first real match starts warm. New or changed data gets
new packs without a restart.

---

## Matches

Everything is a match: Counter-Strike here has no single player and no saved games. **Host a
Match** on the start page takes the map, Max Players (12 by default), friendly fire, the time per
map and per round, the win limit, and under [More Settings] the freeze time, buy time, starting
money, footsteps and death camera, each clamped to the game's own range. **Host and Play** starts
the match and opens it in a game tab; **Start Server Only** starts it for others. Players join from
the Matches list, a shared link (`/system/cstrike/join?match=ID`) or an ID typed on the Join card,
and pick their team and class in the game. The play bar's [Leave] frees the place and goes back to
the start page.

| Limit | Value | Notes |
|---|---|---|
| Matches at once | 4 | All players together; **Matches at Once** in Admin Settings (1 to 16) |
| Players in a match | 32 | Bots included |
| Bots | 16 at most | "Fill With Bots To" fills the empty places up to that many players, and bots leave as people join. "No bots" by default |
| Matches per browser, per address | 1, and half the match cap (2) | An IPv6 address counts by its /64 |
| Join tickets waiting | 10 per browser, 50 per address, 1000 in all | A ticket is what a play page joins with |
| An empty match | Ends after 10 minutes | Only players in the game count, not a page that just holds the socket open. An admin's **Keep Running When Empty** match stays until it's ended |

The match's host or a logged-in admin can end a match. Hosting and joining want an `Origin` header
naming the gateway, which a browser always sends, so another site can't start matches.

**Bots.** The game's own bots, run by the match's server on the gateway, Easy to Expert. They find
their way with a navigation file per map, which Steam's Counter-Strike doesn't ship. Left to
themselves, the bots map a level the first time they play it and the match freezes meanwhile (six
minutes for de_dust2 on a test gateway). So the gateway makes the files itself, once per map, and
keeps them:

| What | How it goes |
|---|---|
| A bot match on a map without its file | The match starts at once, without bots, and the start page says "Bots join once the gateway has learned this map". That map is made right away, at full speed (de_dust2 took about three minutes), then the bots join. People can play meanwhile |
| In the background | Only with **Learn maps for bots in the background** on in Admin Settings ([Access](#access); off by default). Then the gateway makes every missing map's file ahead of time, one map at a time on a low-priority thread, the stock maps first (de_dust2 first). It takes about half a core while it works, and doesn't start a new map while people are in a match. All 25 stock maps take five or six hours on a test gateway, longer on slower cores ([Resource requirements](#resource-requirements)) |
| Kept | In `user-lib/cstrike/navs/`, the module's own folder, never in your game data. A map that changes gets a new file; a module restart keeps them. Delete the folder to make them all again |
| Your own | A file you put in the game data's `cstrike/maps/MAP.nav` is used as it is, and that map is skipped |

The files are made on your gateway from your own maps, so they're yours like the game data: the
module never ships one and never sends one anywhere. Bots cost the gateway's processor; people
barely do (see [Resource requirements](#resource-requirements)).

---

## Game data

`scripts/import-game-data.sh <your Half-Life folder>` (or `scripts\import-game-data.ps1`) copies
the `cstrike` and `valve` folders from a Counter-Strike install, for example Steam's
`steamapps/common/Half-Life`, into `assets/cstrike-data/`. Names are lower-cased. It leaves out the
game's own programs and libraries, and from `valve` Half-Life's maps and map overviews, which
Counter-Strike never opens. About 250 MB of each folder remains. When the install has
`cstrike_hd` (a default Steam install does), it copies that too, for the HD models: only the files
that replace one of `cstrike`'s, so 46 of its 90 files, 19 MB. The rest belongs to Condition Zero
(its two extra teams and its buy presets' pictures) and stays out.

On the gateway the folders go in `user-lib/cstrike/`; `scripts/deploy-assets.sh <container>` copies
them into a test gateway, with any navigation files from `assets/cstrike-navs/`. The module builds
the browsers' packs from it in `user-lib/cstrike/packs/` (about 270 MB for the 25 maps), and again
whenever the data changes.

The packs never hold the install's own settings and server files (`config.cfg`, `server.cfg`,
`listenserver.cfg`, `banned.cfg` and the like, which can hold rcon and server passwords), its
saves, logs and downloads, or its game libraries. Players download about 50 MB before their first
match (the client, core and the map's packs; 42 to 61 MB depending on the map, 12 MB more with the
HD models) and keep it in the browser for next time.

### HD models

With `cstrike_hd` on the gateway, the Player bar's **Models** is HD by default: sharper player
models and buy and team menu pictures, from an optional 12 MB pack that comes with the core. A
player can pick Original instead, and that browser keeps the choice (and drops the HD pack from its
storage). A change applies to the next match. Without `cstrike_hd` the HD option is disabled and
everyone plays the original models; nothing else changes. The match servers always run the original
models, and a match mixes HD and Original players freely: the hitboxes are the same.

| | Original | HD |
|---|---|---|
| A first visit to a de_dust2 match, 20 Mbit/s | 51 MB of packs, in the map after 26 s | 63 MB, 31 s |

### Game data in the browser

The start page gets the core game data every map needs (39.5 MB) into the browser quietly as soon
as it opens, and says so in a line under the Player bar. After that a map's first match waits only
for that map's packs (3 to 26 MB). The **Game Data** page, `/system/cstrike/data` ([Manage] on that
line), downloads every map ahead of time (150 MB in all), shows what each browser holds, and removes
it. None of it is needed to play: a private window, or a browser that refuses to keep the data,
downloads what each match needs, every time.

| Setting or fact | What to know |
|---|---|
| HTTPS | Browsers report free space and keep data for good (Ask to Keep) only on HTTPS. Over plain HTTP the data is kept as best effort: the browser may clear it when its disk runs low, and games download it again then |
| Keep downloading while this page is open | A checkbox on the Game Data page, kept per browser: for a display left on that page, it gets whatever is missing and checks the gateway's data every 10 minutes. Press Ask to Keep there too |
| Data changes | Adding or changing game data on the gateway costs browsers only the packs that changed. The Game Data page marks older copies Stale and Update replaces them |
| Save-Data | A browser asking to save data (Chrome's Lite mode) doesn't download the core quietly: the line offers Get It Now instead |
| How long browsers keep it | Maps no game in that browser has used for 30 days are removed the next time any page of the game opens there (not with Keep downloading on). A browser that never comes back keeps the data until it clears it itself (low disk, or the player clearing the site's data) |

### Game code

Counter-Strike's game libraries aren't in the module: cs16-client's client and the menu (run in
each browser) and ReGameDLL_CS's server (run by the match servers) are built with code under
Valve's Half Life 1 SDK License ([why](../README.md#license)). They aren't released either: you
build them from the source of the module's version ([The game code](building.md#the-game-code)) and
copy them in. Personal, non-commercial use only, and don't pass them on: your own gateway (not an
employer's or a customer's), on a private network, no demos to clients. The gateway sends the
game code to your players' browsers, so serve it only to your own players, at your own
responsibility ([what personal use means](../README.md#license)).

| Setting or fact | What to know |
|---|---|
| Where | `user-lib/cstrike/gamecode/`: copy `build/gamecode/` from your build there. On Linux the gateway's user must be able to read it |
| Which version | The module lists the files its engine was built with (size and SHA-256) and a hash of the source they came from. It uses game code that matches those files, or that was built from the same source: the folder's own `gamecode.properties` has the same source hash and its files match it. So a signed module takes game code you built from its version's source |
| Until it's there | The packs build anyway. The stats bar says "Game Data: No game code" with what's wrong (none there, incomplete, from another version, or a file that doesn't match its own list), `/health` says `"status":"no game code"`, and nobody can host or join. The module looks again every 10 seconds, so no restart is needed |
| Once it matches | The module keeps those files in memory until it restarts, so the browsers and the match servers always run one version. Replacing the files takes effect at the next restart |
| Licenses | The licenses page lists the installed game code's license texts, from its `licenses/` folder, at `/system/cstrike/licenses/gamecode/<name>` |
| Upgrading | Install the new module, build its version's game code and copy it over the old one, in either order |

---

## Deployment file locations

All under `<ignition-install>/`.

| Path | Contents |
|---|---|
| `user-lib/modules/` | Module files (a Docker gateway installs from here at first start) |
| `user-lib/cstrike/cstrike/`, `valve/` | The game data (with any navigation files of your own in `cstrike/maps/`). Only ever read |
| `user-lib/cstrike/cstrike_hd/` | Optional: the HD models |
| `user-lib/cstrike/gamecode/` | The game code (your build's `build/gamecode/`), with its `gamecode.properties`, `README.txt` and `licenses/`. Only ever read, and only when it matches the module ([Game code](#game-code)) |
| `user-lib/cstrike/packs/` | Made by the module: the game data packed for browsers, a folder per version of the data |
| `user-lib/cstrike/matches/` | The running matches' work folders, deleted when each ends |
| `user-lib/cstrike/navs/` | Made by the module: the bots' navigation files (`MAP.nav`, about 13 MB for the 25 maps) and `navs.properties` (each map's size when its file was made, and how long that took) |
| `user-lib/cstrike/players/` | A folder per signed-in player (see [Access](#access)) |
| `user-lib/cstrike/metrics/` | The browsers' reports; `history/`, the Metrics page's history (4 MB at most) |
| `user-lib/cstrike/connections/` | The connection log, a file a day |
| `user-lib/cstrike/connection-log.properties`, `game-tags.properties` | The connection log's and the game tags' settings |
| `user-lib/cstrike-settings.properties` | Admin settings and keys (see below) |

**Player folders** are named with 32 hex digits, a hash of the player's id, which is itself a hash
of the name and password, so the folder name signs no one in. Each holds `player.properties` (the
name, created and last played), the game's config files (keys, mouse, video) and `stats.properties`.
Delete a folder to delete that player.

**The settings file** holds the master password (a salted hash), the play password and the key that
signs play passes, the key player ids are derived with, and the other settings. Don't lose it:
without it, names and passwords no longer find the players' folders.

**In the browser:** the game data in IndexedDB, and an anonymous player's name and game settings
and the Player bar in local storage. Cookies: `csplayer` (a random id that tells this browser's
pages apart), `cssignin` (the signed-in player's id), `cspass` (the play pass when the play password
is on, 30 days) and `csadmin` (the admin login, 12 hours).

---

## Key URLs

| URL | What it is |
|---|---|
| `/system/cstrike` | Start page |
| `/system/cstrike/play` | Play page, opened by the start page for a match |
| `/system/cstrike/join?match=ID` | Shared match link: the start page, which asks a name and joins |
| `/system/cstrike/data` | The Game Data page: what this browser keeps |
| `/system/cstrike/controls` | Controls Help |
| `/system/cstrike/licenses` | Licenses of the module and what it includes |
| `/system/cstrike/health` | JSON: the module's status, packs, maps, players (and more for the admin) |
| `/system/cstrike/mp/matches` | JSON: the running matches |
| `/system/cstrike-ws?ticket=T` | A match's WebSocket |
| `/system/cstrike/metrics` | The Metrics page (admin only) |
| `/system/cstrike/connections` | The connection log (admin only); `connections/csv` for the CSV |

---

## Access

**Master password.** The first visit asks for one. Setting it takes the setup code from the
gateway log, so only someone who can read the log can take charge:

```
docker logs <container> 2>&1 | grep "setup code"
```

On an installed gateway, search the logs (web interface, or `logs/wrapper.log`) for "setup code".
The code changes at every module start. A forgotten master password is reset the same way. It's
stored as a salted PBKDF2 hash and needs 8 characters or more. Five wrong passwords or codes from
one address lock it out for 5 minutes, and at most two passwords are checked at once. Admin logins
last 12 hours, and changing the master password ends all the others.

**Admin Settings** (on the start page, with the master password):

| Setting | Default | Notes |
|---|---|---|
| Play Password | Off | A shared password, entered once per browser and kept 30 days. Needed to open the play page and download the game data; a match already joined plays on. Case, spaces and dashes are ignored; it needs 6 letters or digits. **Generate** makes an easy-to-read one |
| Matches at Once | 4 | 1 to 16, for all players together; one address may host half. Each match takes up to a third of a CPU core and 140 to 250 MB of the gateway's memory with bots, so give the gateway the memory first. Lowering it leaves running matches alone |
| Learn maps for bots in the background | Off | Off: a map's bot navigation file is made the first time a bot match plays it, which keeps that match's bots out for a few minutes. On: the gateway makes them all ahead of time at about half a core, five or six hours for the 25 stock maps ([Matches](#matches)). Takes effect at once; turned off, it finishes the map it's on. Files already made are used either way |
| Storage Per Player | 16 MB | Game settings kept on the gateway for each signed-in player (16 to 4096 MB) |
| Storage For All Players | 1024 MB | Room for `user-lib/cstrike/players/`; Admin Settings shows the space used and the player count. When full, new players are refused. Delete folders there to make room |
| Keep Connections, Trusted Proxies | 30 days, none | The connection log ([below](#metrics-and-the-connection-log)) |
| Game Events as Tags | Off | The `[GameCStrike]` tag provider ([below](#game-events-as-tags)) |
| Master Password | | **Change Master Password** asks for the current one and the new one twice |

Everything above is saved by the one **Save Changes** at the foot of the dialog. The gateway checks
every value before it saves any, and a refused one is marked beside its field. Until then the
dialog says there are unsaved changes, and **Close** wants a second click to throw them away.
[Delete All Now] is an action, not a setting, so it goes at once (after its own second click).

A logged-in admin never needs the play password, can end any match from the Matches list, and can
host a match that keeps running when empty.

**Players.** Anonymous by default: the name and game settings stay in the browser, and nothing is
kept on the gateway. Signed in, the gateway keeps the player's keys, settings and stats for any
browser they sign in from, and other players see the sign-in name. A player's id is a slow salted
hash (PBKDF2, with a key of the gateway's own) of their name and password, so the password is
stored nowhere, and two players may share a name. Five failed sign-ins from one address lock it out
for 5 minutes, and an address can create at most five players every 5 minutes. Players should
still use a password just for this gateway.

**Who gets in.** The play password decides who can play. Ignition's own network settings, or a
reverse proxy, decide who can reach the gateway at all. Behind a proxy, list it under Trusted
Proxies, or the lockouts and limits see one address for everyone
([Behind a reverse proxy](#behind-a-reverse-proxy)).

---

## Stats and the leaderboard

Signed-in players get stats, kept across matches: kills, deaths, K/D and headshots against people,
bot kills on their own (so a night against bots doesn't make anyone a legend), rounds won, bombs
planted and defused, and matches played. They show as one line in the Player bar of the start
page, with a [Leaderboard] button. Anonymous players keep nothing.

| What | Details |
|---|---|
| Where | `user-lib/cstrike/players/<folder>/stats.properties`, a couple of KB per player with the last 20 matches. Deleting a player's folder deletes the stats with it |
| When it's written | At the end of each round, when the player leaves, and when the match ends. A match that fails loses a round at most |
| Who counts | Only matches on the gateway, and only players who were signed in when they joined. A player is known by their browser's connection, never by the name typed in the game's console |
| What counts | A kill of a teammate is a team kill, not a kill. Kills of and deaths to bots are counted apart and don't touch K/D |
| Leaderboard | Off for everyone until each player turns it on in the Leaderboard dialog. It lists the top 10 by kills, under the sign-in name |

Nothing to set up. The numbers are only as honest as the match: the server decides every hit, but
two accounts of one person can farm each other in a private match. They're casual numbers.

---

## Game events as tags

The matches' events can show up as Ignition tags, in a tag provider of the module's own,
`[GameCStrike]`, for a project's own alarms, scripts and screens. A scoreboard in the break room,
a message when the bomb goes off on de_dust2, that sort of thing. Off by default.

**Turning it on.** Admin Settings > Game Events as Tags > "Publish game events as tags in
[GameCStrike]", then Save Changes. The provider shows up among the gateway's tag providers
(and so in the Designer's Tag Browser) at once. A second box, "Include signed-in players' names in event texts", is off by default:
without it, events say "a player". With it on, anyone who can read the gateway's tags can see who
played and when. Anonymous players are never named. The settings live in
`user-lib/cstrike/game-tags.properties`.

**Turning it off** keeps the provider: every tag goes to Bad quality (`_Info/Enabled` false), and
anything a project put on the tags (alarms, tag event scripts) is kept. Off before it was ever on,
there's no provider at all.

**The tags.** Written at most once a second, each only when it changed, with the event's own time
as the timestamp. Counters start at 0 at each gateway start.

| Tag | Type | What |
|---|---|---|
| `_Info/About` | String | "Game data, not plant data", and what the provider is |
| `_Info/Enabled`, `_Info/PlayerNames` | Boolean | The two settings |
| `_Info/EventsLastSecond`, `_Info/DroppedEvents` | Int4, Int8 | Events in the last flush, events dropped past the queue's 2,000 |
| `Totals/MatchesRunning`, `PlayersOnline`, `BotsOnline` | Int4 | Right now |
| `Totals/MatchesStarted`, `MatchesEnded`, `Kills`, `Headshots`, `RoundsPlayed`, `BombsPlanted`, `BombsDefused`, `BombsExploded`, `HostagesRescued` | Int8 | Counters across all matches |
| `Totals/KillsLast10s` | Int4 | Kills in the last 10 seconds, all matches |
| `Totals/BombPlanted` | Boolean | A bomb is planted in some match right now |
| `Totals/LastEvent`, `LastEventTime`, `EventSeq` | String, DateTime, Int8 | The newest event, and a number that goes up with each one |
| `Totals/RecentEvents` | DataSet | The last 20 events: Time, Match, Type, Text |
| `Matches/<id>/...` | | One folder per running match (its id as on the start page): `Map`, `Players`, `Bots`, `Kills`, `Headshots`, `Suicides`, `TeamKills`, `KillsLast10s`, `RoundsPlayed`, `RoundsWonCT`, `RoundsWonT`, `LastRoundWinner` (CT or T), `LastRoundReason` (`Bomb_Defused`, `Target_Bombed`, `CTs_Win`...), `BombPlanted`, `BombsPlanted`, `BombsDefused`, `BombsExploded`, `HostagesRescued`, `MatchStarted`, `MatchEnded`, `LastEvent`, `LastEventTime`, `EventSeq`, `RecentEvents`. It goes a minute after the match ends |

Event types in `RecentEvents`: `kill`, `teamkill`, `suicide`, `round_start`, `round_end`,
`game_commencing`, `bomb_planted`, `bomb_defused`, `bomb_exploded`, `hostage_rescued`,
`match_started`, `match_ended`.

**Alarms.** Put them on `Totals/` (a match's folder changes name with every match), on states and
rates rather than counters: an alarm on `Kills` above 100 fires once and stays active until the
gateway restarts. Game alarms are real alarms: they count in `[System]Gateway/Alarming` and show in
any alarm table that doesn't filter them out. So:

- priority **Diagnostic**, ack mode **Auto**, a display path starting "Game (not plant):", no
  notification pipeline;
- filter the provider out of operators' alarm tables (a source filter excluding
  `prov:GameCStrike:*`), or keep game alarms on a screen of their own;
- nothing High or Critical, and no AnyChange alarm on `LastEvent` (it floods the journal and still
  misses events).

[`docs/game-tags-example.json`](game-tags-example.json) has two such alarms ("Game Bomb Planted" on
`Totals/BombPlanted`, "Game Kill Streak" on `Totals/KillsLast10s` above 5) and a tag event script on
`Totals/RoundsPlayed` that logs each round's result. The Designer's Import Tags doesn't work on a
module's own provider; add them in the Designer's tag editor, or from the Script Console:

```python
system.tag.configure("[GameCStrike]", system.file.readFileAsString("C:/path/game-tags-example.json"), "m")
```

(The tags were tested through the same gateway call the Designer's tag editor saves with; the
Script Console line itself is untested.)

**A gateway tag change script** (a project's Gateway Events > Tag Change, on
`[GameCStrike]Totals/RoundsPlayed`), for "once per round" work such as a row in your own database
or a chat message:

```python
if not initialChange:
    last = system.tag.readBlocking(["[GameCStrike]Totals/LastEvent"])[0].value
    system.util.getLogger("GameCStrike").info("Round over: %s" % last)
```

Tag event scripts and tag change scripts can miss changes in a burst (Ignition coalesces them), so
read the counters and `RecentEvents` rather than counting changes.

**Uninstalling the module.** The gateway keeps the provider for two more gateway starts, then
deletes it on the third, and the alarms and tag event scripts on its tags go with it; installing the
module again doesn't bring them back. Keep an export of what you added. Project scripts (gateway tag
change scripts, message handlers) aren't affected.

**Who can see it.** Anyone the gateway lets browse tags (Designer users, Perspective sessions). The
module writes nothing but its own provider and registers no write handler on it, so the tags are
meant to be read only (a write from outside wasn't tried).

---

## Metrics and the connection log

Two admin-only pages. Both need the Admin Settings login; anyone else gets a 403 and the login
dialog. While you're logged in, the start page's stats bar has a [Metrics] link, and Admin
Settings links to both.

**Metrics** (`/system/cstrike/metrics`) shows usage over time: players and games at once, the
players' frame rates, stalls on the match servers, what the gateway process and the match servers
cost in CPU, heap and garbage collection, maps played and session lengths, for the last 24 hours,
7 days, 30 days or year. It's on by default and has no settings.

| What | Details |
|---|---|
| Where | `user-lib/cstrike/metrics/history/`: `minutes.jsonl`, `quarters.jsonl`, `days.jsonl` and `today.json` |
| Kept | 48 hours by the minute, 30 days by the quarter hour, 2 years by the day. About 1 MB for two full years (measured on two years of made-up readings, not a real gateway), never more than 4 MB (past it, the oldest rows go first) |
| What's in it | Counts only: how many players and games, frame rate histograms, CPU, heap, stalls, each map's games and minutes, session lengths in buckets. No names, no addresses, no per-player rows |
| Data route | `/system/cstrike/metrics/history?range=24h` (or `7d`, `30d`, `1y`), JSON, admin only |

**The connection log** (`/system/cstrike/connections`) lists each game (a play page's connection
to a match, open to close) and each start page visit without a game, newest first: the time and
duration, the name (the sign-in name, or the one typed to join a match; "Anonymous" otherwise), the
address, the browser and OS (shortened from the User-Agent, "Chrome 142 · Windows"), the game and
the map. Bots aren't logged. Filters by name, address and date (the last 7 days at first), and
[Download CSV] with the same filters.

| Setting (Admin Settings, Connection Log) | Default | What it does |
|---|---|---|
| Keep Connections | 30 days | 7, 30, 90 or 365 days: older days are deleted (checked every 15 seconds). **Off** records nothing new and keeps what's there; the start page's notice goes away |
| [Delete All Now] | | Deletes every recorded connection at once (a second click within 4 seconds confirms) |
| Trusted Proxies | None | Reverse proxies in front of the gateway, by their own addresses (`10.20.0.5, 10.20.0.6`), or a range holding nothing but proxies. Only from these is `X-Forwarded-For` believed, read from the right past any other trusted proxy; the row then says "via proxy". Anyone else's header is ignored, since anyone can send one. Addresses only, never names, and never everyone (`0.0.0.0/0`, `::/0`). The same address also counts password and sign-in attempts and the per-address limits (see [Behind a reverse proxy](#behind-a-reverse-proxy), and its warning) |

The files are JSON lines, one a day, in `user-lib/cstrike/connections/` (`2026-12-02.jsonl`, the
gateway's days), a line when a connection opens and another when it ends. The settings are in
`user-lib/cstrike/connection-log.properties`. Nothing from the log goes into the metrics, the tags
or the gateway's log. A start page visit counts as connected until 5 minutes pass without a request
from that browser; a play page that reconnects within a minute stays one connection.

The log can't grow without bound: at most 500 new start page visits and 500 games a day from one
address (an IPv6 address by its /64), 20,000 of each a day in all (about 4 MB each), and 256 MB in
the folder, the oldest days deleted first. Visits and games have caps of their own, so a script
loading the start page over and over can't crowd the games out of the log. Connections past a cap
are counted, not recorded, and the Connections page says how many.

**This is personal data.** Addresses with names and times identify people in many jurisdictions
(the GDPR and similar laws), and a workplace's log of who played when is the admin's to justify,
keep no longer than needed, and disclose. The module says so on the start page's footer while it
records ("This gateway records connections (address, time, name) for its admin."), but whether that
notice is enough where you are is your call. Turn it Off in Admin Settings, or delete the folder,
if you don't need it.

### Behind a reverse proxy

Behind a reverse proxy (nginx, HAProxy, IIS, a load balancer), every request reaches the gateway
from the proxy's address. List the proxy under **Trusted Proxies** (Admin Settings, Connection
Log), or the module can't tell players apart:

| What | Without Trusted Proxies | With the proxy listed |
|---|---|---|
| Lockouts (play password, admin login, sign-in, new players) | Five wrong guesses from anyone lock everyone out for 5 minutes | Counted per player's address |
| Per-address limits (matches hosted, joins waiting) | Everyone shares one address's share | Per player's address |
| The connection log | Every row has the proxy's address | The player's address, "via proxy" |

The proxy must send the client's address in `X-Forwarded-For`, appending to any it got (nginx:
`proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;`, HAProxy: `option forwardfor`).
The module joins every `X-Forwarded-For` line and reads the list from the right, so a client's own
forged entry is never believed.

The pages' POSTs (hosting, joining, sign-in, settings) and the match WebSocket must come from the
gateway's own pages: their `Origin` has to match the host and port the browser asked for, or they
get 403. The WebSocket at `/system/cstrike-ws` also needs the proxy to pass the upgrade through.
This nginx setup works, with the proxy listed or not (tested with nginx 1.27 in front of a
gateway, a match played through it by two browsers):

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}
server {
    listen 80;
    location / {
        proxy_pass http://gateway-host:8088;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $connection_upgrade;
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-Host $http_host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 300s;
    }
}
```

| nginx's Host | Same-origin POSTs and the WebSocket |
|---|---|
| `$http_host` (above) | Work, listed or not |
| `$host` | `$host` drops the port: works only when the browser uses the default port (tested on 80). On any other port it's 403, listed or not, since a page on another port of the same name is another site |
| Left alone (nginx rewrites it to the gateway's address) | 403, unless the proxy is listed and sends `X-Forwarded-Host` |

Have the proxy set `X-Forwarded-Host` itself, as above, rather than pass on one a client sent.

**List only the proxies themselves.** Anyone who reaches the gateway from a listed address or
range can say who they are in `X-Forwarded-For`, and the lockouts, the per-address limits and the
log believe it. So never list a range that also holds players (an office subnet with the proxy in
it) or addresses you don't control. `0.0.0.0/0` and `::/0` are refused.

---

## Resource requirements

Short version: the browsers draw the game, so the gateway runs only the matches' rules, and the
bots are what cost. Measured with the match server alone in Docker, held to 2 CPUs, on a fast desktop
CPU (a Ryzen 9 7950X3D); an ordinary gateway's cores are slower, so expect more there. The method and
the full numbers are in [Server benchmark](building.md#server-benchmark).

| One match (browsers + bots), Java 17 | Match thread | Memory |
|---|---|---|
| 10 players (4 + 6) | 15% of a core | 140 to 250 MB a match |
| 20 players (4 + 16) | 20% | |
| 32 players (4 + 28) | 36%, with stalls of a few hundred ms at round starts | |

What that means for a gateway:

- **Bots are the cost.** A browser's player is cheap; a bot thinks, looks and plans paths on the
  gateway. A full house of bots stalls now and then, mostly as rounds start.
- **Matches are capped at 4**, so the matches together take at most about 1.5 cores and 1 GB of
  heap at the measured rates.
- **Heap**: the test gateways run with 3 GB (`wrapper.java.maxmemory=3072` in
  `data/ignition.conf`). Ignition's default 1 GB is untested.
- **Disk**: the game data copied in is about 500 MB, and the packs the module makes from it about
  270 MB (19 MB more with the HD models).
- **One-time costs at each start**: building the packs when the data is new or changed (about
  11 seconds on a fast desktop), compiling the match server (the game code in about 2.5 seconds),
  and a warm-up match of up to 20 seconds.
- **Once per map**: the bots' navigation files ([Matches](#matches)). A bot match on a map
  without one makes it at a full core (de_dust2 took 3 minutes on a test gateway). With Learn
  maps for bots in the background on, they're all made ahead of time at half a core: five or six
  hours for the 25 stock maps on a test gateway (estimated from maps measured there; de_inferno
  took 23 minutes).
- **A gateway at Inductive Automation's minimum** (1 CPU, 4 GB, 2 GB heap; the test bed's low
  profile, [Testing on an average machine](building.md#testing-on-an-average-machine)): a de_dust2
  match of 12 browsers took about 4 ms of its 10 ms frames (40% of the core) and the container
  1.5 GB, with no stalls; one against 9 bots about 1 ms. One core carries one busy match, not two.
- **Traffic** between a browser and its match: about 4 KB/s up and 6 KB/s down per player in a
  12-player match (measured at the gateway).

**Game data to each browser.** About 50 MB before a browser's first match (the client, the core
and the map's packs: 42 to 61 MB depending on the map, 12 MB more with the HD models), and only
what's new after that. At 20 Mbit/s a first visit to a de_dust2 match was in the map after 26
seconds (31 with HD). See [Game data in the browser](#game-data-in-the-browser).

**In the browser.** The GPU draws the game. A desktop CPU's small integrated Radeon ran de_dust2
with nine bots at about 180 fps at 1080p, with no stalls (see
[Compatibility](../README.md#compatibility)).

---

## Test gateway in Docker

`scripts/setup-ignition-container.sh cstrike-test` (or `.ps1`) builds a throwaway gateway on port
18092 with the newest module in `ignition-module/build/`, its game code, and your data from
`assets/cstrike-data/` and `assets/cstrike-navs/` (`--no-navs` leaves those out, as a release gateway starts),
commissions it, and waits until the packs are built (under a minute here). Then the start page is
at `http://127.0.0.1:18092/system/cstrike`.

| Script | What it does |
|---|---|
| `scripts/setup-ignition-container.sh NAME` | A new gateway (deletes one of that name). `--port`, `--image` (default 8.3.1), `--data`, `--modl`, `--signed`, `--heap` (MB, default 3072), `--no-navs` |
| `scripts/deploy-module.sh NAME` | Installs a new build of the module with its game code and restarts it |
| `scripts/deploy-assets.sh NAME` | Copies the game data and navigation files in again |

The game code copied in is `$CS_GAMECODE` if set, else a `gamecode/` folder beside the module
(a release build keeps one there), else `build/gamecode/`. It must be the game code that module was
built with, or built from the same source, or the start page says "No game code".

The gateway's admin login is admin and `$CSTRIKE_TEST_ADMIN_PASSWORD` (default `cstrike-test-pw`).
The module asks for its own master password on the first visit (the setup code is in the
gateway's log: `docker logs cstrike-test | grep "setup code"`). The gateway listens on every
network interface, so set your own passwords on a shared network.

---

## Testing Ignition versions

`scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2` (or `.ps1`) plays a match on each
Ignition version listed, one after another. For each one it:

1. makes a new gateway in Docker, `cstrike-test-<version>` on port 18140, with the module and your
   game code and your game data, and waits until the packs are built;
2. opens the start page in headless Chrome, picks de_dust2 and clicks Host and Play;
3. opens the match's link in a second Chrome, which gives a name and joins;
4. puts the host on the Counter-Terrorists and the guest on the Terrorists, and checks that both are
   in the level and that the match's log has them on their teams with a round under way;
5. clicks Leave in both, checks that both pages are back on the start page and that the start page
   no longer lists them as playing;
6. looks for the module's errors in the gateway's log, and deletes the gateway.

It ends with a table for the README's compatibility section. 2027 gateways need the module
packaged for them (`ignition-module\package-cstrike-modl.ps1 -Target 2027`). Options: `--port`,
`--map`, `--seconds` (how long a page gets to join, default 40), `--keep` (keep each gateway),
`--signed`. Screenshots and logs go to `spike/browser-client/runs/versions-<version>/`. A version
takes about three minutes here (RTX 5090, full speed), most of it the gateway's start, the data
copy and the two browsers loading.
