# Architecture

[← Back to the README](../README.md)

How the pieces fit, where the game code comes from, and how matches, game data, stats and the
admin's tools work inside.

- [Overview](#overview)
- [Game code](#game-code)
- [Matches](#matches)
- [Stats and game events](#stats-and-game-events)
- [Metrics and the connection log](#metrics-and-the-connection-log)
- [Game data](#game-data)

---

## Overview

The game runs in each player's browser: Xash3D FWGS and the game code, compiled to WebAssembly
with Emscripten, drawing with WebGL. The gateway serves the game, its data packs and the pages, and
runs a server for each match: the same engine's dedicated server and the game's server code,
compiled for WASI and run on Chicory inside the gateway's JVM. Browsers reach a match over a
WebSocket on the gateway's own web port. A player hosts a match from the start page or joins one
by its link, and the play page fetches the packs the match's map needs before the engine joins.
The game code isn't in the module: the admin installs it beside the game data, and the module
serves it to browsers and loads it into the match servers from there ([Game code](#game-code)).

```mermaid
flowchart TB
    subgraph Browser["Each player's browser"]
        WebPages["Start, Game Data and play pages"]
        Store[("IndexedDB<br/>the game data packs")]
        Engine["Xash3D FWGS with cs16-client<br/>WebAssembly, drawn with WebGL"]
        WebPages <--> Store
        WebPages --> Engine
    end
    subgraph Gateway["Ignition gateway (JVM)"]
        subgraph Module["Counter-Strike module"]
            Routes["Pages and routes<br/>/system/cstrike"]
            Packs["Pack builder and pack server"]
            Socket["WebSocket<br/>/system/cstrike-ws"]
            subgraph Matches["Matches, up to 4"]
                Server["Dedicated server with ReGameDLL_CS<br/>WASI on Chicory"]
            end
            Events["Match log reader<br/>stats, tags, metrics"]
        end
        Data[("user-lib/cstrike<br/>the owner's game data")]
        Code[("user-lib/cstrike/gamecode<br/>the game code, built by the admin")]
        Tags[("[GameCStrike]<br/>tag provider")]
    end
    WebPages -- "host, join, sign in" --> Routes
    WebPages -- "packs" --> Packs
    Engine <== "game packets" ==> Socket
    Socket <==> Server
    Server --> Events
    Events --> Tags
    Data --> Packs
    Data --> Server
    Code -- "client game code and menu" --> Routes
    Code -- "server game code" --> Server
```

| Part | Where | What it does |
|---|---|---|
| Browser client | `client/web/`, `scripts/build-client.sh` | The play page and the engine, as WebAssembly; the client game code and the menu go into the game code |
| Game code | `scripts/lib/game-code.py`, `gamecode/` | cs16-client's client and menu and ReGameDLL_CS's server, never shipped: the admin builds them, and the module checks them before use |
| Match server | `server/wasi/`, `scripts/build-server.sh`, `ignition-module/server/` | The dedicated server for WASI, linked and run on Chicory |
| Gateway module | `ignition-module/gateway/` | Pages, game data packs, matches, players, settings, stats, tags, metrics and the connection log |
| Engine patches | `engine/patches/` | The browser's main loop, network over a WebSocket, the data gate, server limits ([Engine patches](building.md#engine-patches)) |

---

## Game code

Valve never released Counter-Strike's source. The game code that runs on Xash3D FWGS was rebuilt
from Valve's binaries by reverse engineering, on top of the Half-Life SDK's code (which
Counter-Strike was built on, so much of it is the SDK's, comments included), by the projects
below. cs16-client brings the others in as submodules.

| Part | Project | License | Notes |
|---|---|---|---|
| Client game code (`cl_dll`) and shared code | [cs16-client](https://github.com/FWGS/cs16-client) | GPL v2 or later, with an exception for linking with Valve's engine and game libraries; parts under Valve's Half Life 1 SDK License | CMake build; already knows Emscripten as a platform. Built for phones too, so its menus have touch layouts |
| Server game code (`mp`) and the game's own bots | [ReGameDLL_CS](https://github.com/rehlds/ReGameDLL_CS), in the fork cs16-client pins (Vladislav4KZ's) | Its LICENSE says MIT (GPL v3 until July 2025), but 226 of its source files carry GPL v2-or-later headers with an exception for linking with Valve's engine and game libraries, and 13 carry Valve's notice (`public/tier0` among them) | 166 C++ files; exceptions only in one small compatibility file, no threads |
| Bots | [YaPB](https://github.com/yapb/yapb) | Unlicense | Not built: the game's own bots do the job |
| Menu | [mainui_cpp](https://github.com/FWGS/mainui_cpp) | GPL v3 or later, parts v2 or later (parts are id Software's code) | The same menu library the engine uses, in cs16-client's copy, which adds the team and buy menus. It compiles the Half-Life SDK's `common/interface.cpp`, so it's game code |
| Containers | [MiniUTL](https://github.com/FWGS/MiniUTL) | BSD | Used by the client code |

The client, the menu and the server game code are built from source, but they don't ship in the
module and aren't released at all. The admin builds them from the module's version and copies
`build/gamecode/` to `user-lib/cstrike/gamecode/`, beside the game data
([Decisions](roadmap.md#decisions)).

| Step | What happens |
|---|---|
| The build | `scripts/lib/game-code.py` writes the game code's size and SHA-256 per file, and a hash of the source it was built from, into `build/gamecode.properties`. That goes into the jar, and a copy into `build/gamecode/` |
| The check | `GameCode` reads the installed files every 10 seconds until they match: either the jar's list, file for file, or their own list, if it has the jar's source hash. Until then the module's status is "no game code", with what's wrong (none, incomplete, another version, or files that don't match their own list). The packs build regardless |
| Serving | Once they match, the module keeps the bytes in memory until it restarts. `/system/cstrike/client/client_emscripten_wasm32.wasm` and the menu come from them, and the match servers load `cs.so` from them. So browsers and match servers always run one version, even if the files are replaced meanwhile |

A strict match is needed, not just politeness: the engine is linked to export only what its game
code imports, so another version's game code may not load. Two machines' builds of the same source
differ in their bytes, which is why the source hash counts too
([The game code](building.md#the-game-code)).

**Licensing boundary.** The engine is GPL code, while much of cs16-client, the SDK file the menu
compiles and parts of ReGameDLL_CS carry Valve's Half Life 1 SDK License, which Valve says isn't
compatible with the GPL
([Valve's notice of 2025-10-17](https://github.com/github/dmca/blob/master/2025/10/2025-10-17-valve.md)). Keeping the game code out
of the module, and out of releases, means the two are combined only on the gateway of the admin who
builds and installs both. This project's own code allows that combination
([LICENSE-EXCEPTION](../LICENSE-EXCEPTION)). The engine isn't free of Valve's code either: it
includes the SDK's interface headers (`common/`, `engine/` and `pm_shared/` in its tree), and parts
of its model code (`ref/gl/gl_studio.c`, `ref/gl/gl_alias.c`, `ref/soft/r_studio.c`,
`engine/common/mod_studio.c`) are
adapted from the SDK's `StudioModelRenderer.cpp`. Xash3D FWGS publishes them under the GPL; its
license text in the module says so. Everything here is for personal, non-commercial use only
([README](../README.md#license)).

---

## Matches

One server per match, inside the gateway's JVM: the engine's dedicated server and ReGameDLL_CS,
compiled for WASI and run on Chicory, on a thread of its own at 100 frames a second. Browsers join
over a WebSocket on the gateway's web port, one packet per message ([Building](building.md#the-match-server)).
Up to 32 players, bots included.

The cost is in the bots. A match of four players and six bots takes about a seventh of a core on a
fast desktop; 32 players, 28 of them bots, about a third, with stalls of a few hundred
milliseconds while the JVM is still compiling the bots' code and at round starts
([Server benchmark](building.md#server-benchmark)). A match uses 140 to 250 MB of memory.

The bots are the game's own (ReGameDLL_CS's), with our own personalities file and navigation
files the gateway makes from its own maps (`NavFiles`: a server of its own with one bot, a map at
a time, kept in `user-lib/cstrike/navs/` and copied into each match's work folder): each when a bot
match first needs it, or all ahead of time in the background when the admin turns that on. Nothing of Condition Zero's comes along.

A match ends 10 minutes after the last player left the game. "In the game" means the server is
sending that page the game, not just that its WebSocket is open: a page that links and never
joins, or a script pinging an open socket, doesn't keep a match (and its bots) running.

**Bad connections.** A WebSocket is TCP, so one lost segment holds up everything behind it until
it's resent. When a page's connection stops taking packets, the gateway queues about 2 s of them
and then drops the newer ones, as the game's own UDP would lose them: the socket stays open. A page
that hears nothing for 20 s opens a new socket, for up to a minute. If the engine was put out of
the match meanwhile (its 60 s timeout, or the server's 65 s), the page says so and rejoins in place
once the gateway answers again, three times in ten minutes on its own: it never closes the game.
A server that turns the engine away before it's in (a full match) is asked again every few seconds
for a minute before the page says it couldn't join: bots filling a match keep one place free and
give up another only once a newcomer is in, so friends joining at once find it full for a moment.
A kick isn't a drop: the server sends the kicked player its reason, then the disconnect (patched
to go out at once, as the original server sends it), and the page shows "Removed from the match"
with the reason and leaves rejoining to the player.

**Updates and interpolation.** Each player gets up to 100 updates a second and sends 100 commands,
the server's own frame rate (the engine caps updates at 60 unless the server raises
`sv_maxupdaterate`, which the match does). Against 60, the game answers a player's input 5-7 ms
sooner at every round trip tested, with no more prediction corrections per update and no harm to
slow or thin lines ([Building](building.md#tests-and-tools)). The game draws the other players
`ex_interp` seconds in the past, so a late update still has one after it to move toward. The play
page starts each game at the engine's 0.1, which rides over a gap of about 90 ms between updates,
and lowers it to 0.05 (the others shown 50 ms sooner) once the line has gone 30 s without a gap over
45 ms. Two such gaps within 30 s, or one over 100 ms, put it back to 0.1 for at least a minute, so a
borderline line settles at 0.1.

Hosting and joining are limited per browser and per address, so a script that makes up browser
ids can't take every match or every ticket: one match per browser, half the gateway's match cap
per address (an IPv6 address counts by its /64), and 10 tickets waiting per browser, 50 per
address, 1000 in all. Both routes, and the WebSocket, want an `Origin` header naming the gateway,
which a browser always sends. A page's heartbeat only puts it in a match it holds a ticket or a
place in.

**Known limit: the game data isn't read-only to the match server.** It's mounted at `/ro` with
Chicory's `withDirectory`, and Chicory 1.7.5's WASI has no read-only mount, so the engine could
write to `user-lib/cstrike/cstrike` and `valve`. Nothing a player sends is known to make it, and
the engine itself only writes under `/rw`, the match's work folder. A read-only wrapper over the
WASI file system would close it.

---

## Stats and game events

Both come from the match server's own log: the standard lines every Counter-Strike stats tool
reads (`"NAME<userid><authid><team>" killed "..." with "ak47"`, `Team "CT" triggered
"Bomb_Defused" (CT "3") (T "1")` and so on, from ReGameDLL_CS and the engine). The match runs with
`log on` and `mp_logecho 1`, so the lines arrive with the rest of its console, a line at a time,
and nothing is written to disk. `MatchEvents` reads them on the match's thread; the start page's
teams and score (`MatchLog`) come from the same lines.

**Who is who.** Never the name in the game, which players change in the console and the engine
renames when two match. Each browser has its own address in the match, and the WebSocket's ticket
says which signed-in player opened it (or that nobody did). The engine's `connected, address
"10.0.1.N:27005"` line ties that address to the player's userid, and every later line names the
player by userid. Bots (authid `BOT`) are never anyone.

**Lines nobody can fake.** Two patches make sure a player can't print a log line of their own:
patch 24 replaces quotes, angle brackets and control characters in player names (the engine only
checked the userinfo's own separators), and ends a client's command at its first line break (chat
text could otherwise carry a second line). Lines count only with the log's timestamp, and a player
block never has quotes or brackets inside. Patch 25 adds ` (headshot)` to a kill line when it was
one; the game knew, but only told the HUD.

| Part | What it does |
|---|---|
| `MatchEvents` | Parses the lines, tracks each match's players by userid, counts per signed-in player, posts events for the tags; once a second, ends the matches the gateway no longer runs and runs the tags' flush |
| `Stats` | Each signed-in player's `stats.properties`, written on a thread of its own at round ends, leaves and match ends (only what came since the last write); the leaderboard, read again at most every 30 s |
| `GameTags` | The `[GameCStrike]` managed tag provider: a bounded queue of events (2,000; past it they're dropped and counted), a flush once a second that writes each changed tag once |
| `StatsRoutes` | `stats/me`, `stats/leaderboard`, `gametags/state` and `gametags/save` |

The provider is made with `allowTagCustomization` on, so a project can add alarms and tag event
scripts; the gateway keeps those as overrides in its own config and puts them back on the tags the
module makes at each start (`persistTags` off). Turned off, the provider stays and its tags go to
Bad quality, because a deleted provider takes the project's overrides with it. The tags only say
"a player" unless the admin turns names on.

---

## Metrics and the connection log

**The history.** Every 10 seconds `History` takes a reading from `UsageSource`, which looks at what
the module already knows: the play pages' heartbeats (a page in a match that reported in the last
15 seconds is a player) and the running matches (browsers linked, CPU, the stall counter). The
larger of the two counts is "players at once". A match with someone in it is a game; one with bots
and never more than one player is bot practice. Frame rates come from the heartbeats themselves
(every 5 seconds from each page that's playing, not loading), into 5 fps bins. The readings fold
into a minute: peaks for players and games, sums for stalls, the average for the match servers'
share of the cores. The gateway process's CPU is its CPU time over the minute's wall time, and GC
is the collectors' time since the last minute.

A row a minute goes to `minutes.jsonl`. At each quarter hour the minute rows roll up into
`quarters.jsonl`, and after local midnight the day's quarters into `days.jsonl`. Peaks stay peaks,
CPU is averaged by minutes, the rest is summed, and the frame rate histograms are merged, so a
year's median frame rate is the real median and not a median of medians. A game's end (its map and
the minutes someone was in it) and a session's end (one page in one match, from its first
heartbeat to its last, in 13 length buckets) are counted in the quarter they happen in; until that
quarter is rolled up they wait in `today.json`, written every 5 minutes. Rows are UTC seconds; a
row older than the last is dropped, and a torn last line is cut off at start. A file is rewritten
(a temporary file moved over it) once it's 25% past its rows, so the gateway appends a line a
minute and rewrites a file a few times a day. The page's route answers with columns ready to draw
(`null` for a gap, so a restart stays a gap) and the summary worked out on the gateway.

**The page** is HTML from `MetricsRoutes` and `static/metrics.js`: plain SVG charts, no library,
hover tooltips, and a Table View with every step's numbers for screen readers.

**The connection log.** `ConnectionLog` opens a connection when a play page's WebSocket joins a
match (the address and User-Agent come from the upgrade request) and ends it when the socket
closes; a page that reconnects within a minute stays one connection. A start page load opens a
visit, which the start page's own requests (sign in, host, the matches list) keep open, and which
ends 5 minutes after the last of them. A browser's very first load, before it has the cookie
it's given, opens nothing: its first request of its own does, so a loop of cookie-less requests
writes no rows. Each connection is two lines in that day's file: its start with everything known,
then its end (and whether the match was bot practice). Reading back merges the two, streaming a
day's file at a time, so only that day's matching rows are in memory; the totals are counted as
the files grow. Old days are deleted by name, every 15 seconds.

The log is capped whatever the requests: 500 new start page visits and 500 games a day from one
address (an IPv6 address by its /64), 20,000 of each a day in all (about 4 MB each), and 256 MB in
the folder (the oldest days go first). Visits and games are counted apart, open ones too (5,000 of
each), so visits, which need no password, can't crowd out the games. A restart counts the day's
rows of each kind from its file. What's past a cap is counted, not written, as one
`{"skipped":N}` line in the day's file, and the Connections page shows the count.

| Part | What it does |
|---|---|
| `History` | The readings, the three files, rollups, compaction, the 4 MB cap, the page's JSON |
| `UsageSource` | Players, games by mode, stalls and the servers' CPU from the module; game and session ends |
| `ConnectionLog` | Connections from the WebSocket and the start page, the trusted proxies, retention, queries |
| `MetricsRoutes` | The two pages, `metrics/history`, `connections/list`, `connections/csv`, `connections/state`, `connections/settings`, `connections/delete` (all admin only) |

---

## Game data

The `cstrike` folder of a Steam install (app 10), with the `valve` folder it builds on, copied to
the gateway. No game data is included in this repository or the module.

The engine reads `.pk3` (zip) archives natively, so the packs are plain zips of the owner's files,
made on the gateway when it first sees the data (about 11 seconds) and again when the data changes.
Each pack is one archive per game folder, mounted in that folder, so Counter-Strike's files win
over Half-Life's as they do on disk. The browser keeps the packs it got (IndexedDB), so a second
visit, or another map, downloads only what's new.

| Pack | Content |
|---|---|
| core | Files opened before the menu, files at least half of the maps use (every weapon and player model, their sounds), the radio messages, and Counter-Strike's menu and HUD images for every screen size |
| shared | Files two or more maps use that aren't in core |
| one per map | What that map uses that no earlier pack has, with its overview and the bots' navigation file |
| wad_NAME | A texture WAD more than one map uses (Half-Life's own `halflife.wad` among them), cut down to the textures the maps take from it |
| rest | Files no map opened: never downloaded whole. The play page mounts it as an archive read a file at a time, each file fetched as the engine asks for it |
| music, backgrounds | Half-Life's soundtrack and its menu backgrounds, which Counter-Strike never uses: nothing fetches them |
| hd | The HD models (`cstrike_hd`), when the gateway has them: optional, fetched with the core by a browser set to HD, mounted before the engine starts (patch 27) |

A browser with an empty cache downloads 40 to 59 MB of packs before a map starts (de_dust2 45 MB,
mostly the core pack), plus 2 MB of client. With the core already in the browser (the start page
gets it, below), a map's first match waits for 3 to 26 MB.

Texture WADs are cut down for the browsers: Half-Life's `halflife.wad` alone is 27 MB compressed,
of which Counter-Strike's maps use a fifth. The gateway reads every map's file for the textures it
takes from WADs, and the browsers get each such WAD with only those (the match servers keep the
full files). With Half-Life's menu backgrounds left out of core too, a map's start is a median of
46 MB instead of 72.

The list of files each map needs came from the engine itself: each map was started in a browser
with bots playing, and the files it opened were recorded (see
[Building](building.md#the-pack-manifest)).

A match page starts the engine once the core pack and its map's packs are in. The engine asks the
page before it loads a map (patch 07) and, joining a server, before it checks the server's list of
resources (patch 22). Until the map's packs are mounted the client just waits, instead of asking
the server for the missing files or playing without them.

### In the browser

`client/web/packs.js` is the one loader the start page, the Game Data page and the play page share.
It keeps each archive in IndexedDB (`ignition-cstrike`, version 2) in 1 MB chunks as they arrive,
keyed by the archive's content hash, with a record of how far it got written in the same
transaction as each chunk. Whichever page asks next goes on from that point with a range request,
so starting a game while the start page is still downloading costs nothing: in a test, the start
page had 19.1 of core's 31.9 MB when Host and Play was clicked, and the game's tab asked for
`bytes=19089605-` and got the other 12.8 MB. Archives of earlier data are told apart from the
records alone, without reading the archives.

Nothing stays for good. Each record keeps when a game last used its archive (a download counts),
and every page of the game removes archives of earlier data and those no game has used for 30 days,
unless Keep Downloading is on (a display kept ready). The store is best effort: the pages don't ask
the browser to keep it (the Game Data page's Ask to Keep is the player's own choice), so a browser
short of disk may clear it too, and games download what they need again.

| Page | What it downloads |
|---|---|
| Start page | The core and shared packs (39.5 MB), quietly, at low priority, with one line under the Player bar ("This Browser") and its progress. Not while a game runs in this browser, not when the browser asks to save data, not before the play password is in |
| Game Data page | `/system/cstrike/data`: everything else on request. Download All (map by map, each with its textures), one map, Remove, Update after a data change, the browser's storage and Ask to Keep, and Keep Downloading for a display left on it |
| Play page | Only its own map's packs. The rest pack is mounted as an archive read a file at a time: its directory first, then each file's bytes as the engine opens it (a synchronous range request, as the engine's reads can't wait). The local headers the engine reads as it mounts an archive are made from the directory, so a match's start reads about 1.4 MB of it, not 77 MB. During a match it gets the next map in the server's rotation (below) |

Never a gate: a missing store (no IndexedDB), a refused write or any other trouble only means the
data isn't kept. The start page's line says so and games download what they need as before; a
download whose write is refused stops on the wire too.

The tabs talk on a `BroadcastChannel` (`ignition-cstrike-packs`): the game's tab says "playing"
every 2 seconds and "ended" when it's done, and the other pages stop their downloads while a game
runs (the start page also stops the moment Host and Play or Join is clicked) and go on after.

**The next map.** The match's server writes the rotation into `mapcycle.txt` when the match starts
(`GameServer.Options.rotation`; the host card makes none yet, so the next map is the same one),
and the gateway's match list gives each match's `next` map, its round's `phase` and how long it has
been on. The play page fetches the next map's packs at low priority and at most 1 MB a second,
holding off from a round's end until 10 seconds into the next round and whenever a frame took over
50 ms, with its store writes in idle moments. The packs are mounted as they come, so at the map
change the client only rescans: in a test the change to cs_havana waited 0 ms and fetched nothing.
Under the test bed's average profile (provisional: the integrated Radeon, a 60 Hz display, the CPU
slowed twice), 60-second windows with the 18 MB download in them and without it both ran at 60 fps,
the 99th percentile frame at 17.7 to 17.9 ms and no stalls, so it stays on.
