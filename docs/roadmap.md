# Roadmap

[← Back to the README](../README.md)

How Counter-Strike is meant to end up inside an industrial automation server, one milestone at a
time. The README has the short version.

Statuses: **Done**, **In progress**, **Next**, **Planned**, **Idea**, **On hold**.

- [Milestones](#milestones)
- [Setup](#setup)
- [M0 — Counter-Strike in the browser](#m0--counter-strike-in-the-browser)
- [M1 — Server on the gateway](#m1--server-on-the-gateway)
- [M2 — Playable module](#m2--playable-module)
- [M3 — Gateway operation](#m3--gateway-operation)
- [M4 — Release 1.0.0](#m4--release-100)
- [M5 — Release 1.0.1: bad connections](#m5--release-101-bad-connections)
- [Later](#later)
- [Decisions](#decisions)

---

## Milestones

| Milestone | Goal | Status |
|---|---|---|
| [Setup](#setup) | The repository, the engine and module to start from, and the docs | Done (2026-12-01) |
| [M0 — Counter-Strike in the browser](#m0--counter-strike-in-the-browser) | cs16-client on Xash3D FWGS in a browser tab, playing my own copy against bots | Done (2026-12-02) |
| [M1 — Server on the gateway](#m1--server-on-the-gateway) | The match server in the gateway's JVM, fast enough for a full match | Done (2026-12-02) |
| [M2 — Playable module](#m2--playable-module) | Install a module, open a page, host a match, play | Done (2026-12-03) |
| [M3 — Gateway operation](#m3--gateway-operation) | Passwords, settings, players and testing on every Ignition version | Done (2026-12-03) |
| [M4 — Release 1.0.0](#m4--release-100) | Signed, tested, documented, out the door | Done (2026-12-03) |
| [M5 — Release 1.0.1: bad connections](#m5--release-101-bad-connections) | Matches that survive the internet: slow links, stalls and outages | Done (2026-12-05) |

---

## Setup

| Deliverable | Status | Notes |
|---|---|---|
| Repository and layout | Done | Local only until release, like any prototype |
| Engine, module and tools to start from | Done | Xash3D FWGS with its patches for the browser and for WASI, the gateway module, the match server on Chicory, packaging, signing and test tools. Named for Counter-Strike; nothing in them knows the game yet |
| Docs | Done | This roadmap and stubs for the rest |
| Game code survey | Done | cs16-client and its parts read: build, platforms, licenses ([Architecture](architecture.md#game-code)) |

## M0 — Counter-Strike in the browser

The question M0 answers: does cs16-client build for the browser on our engine, and does it play
well enough to be worth the rest?

| Deliverable | Status | Notes |
|---|---|---|
| cs16-client and ReGameDLL_CS at pinned commits | Done | Fetched by `scripts/get-toolchain.sh`, with CMake and Ninja |
| Client, server and menu built with Emscripten | Done | cs16-client's own CMake, one small patch, three side modules ([Building](building.md#the-browser-client)) |
| Game data import | Done | `scripts/import-game-data` copying `cstrike` and `valve` from a Steam install |
| Plays against bots | Done | A full round on de_dust2, nine bots and me, in headless Chrome |
| The buy, team and scoreboard menus with a mouse | Done | Team, class and buy menus clicked through at 1080p, and the scoreboard on Tab |
| Benchmark | Done | Holds its frame cap with no stalls at 1080p on a desktop CPU's little built-in Radeon, even with the CPU slowed four times |
| Go/no-go | Done | Go (2026-12-02) |

## M1 — Server on the gateway

| Deliverable | Status | Notes |
|---|---|---|
| ReGameDLL_CS for WASI | Done | Compiled file by file with the engine's dedicated server; one small patch ([Building](building.md#the-match-server)) |
| Match server on Chicory | Done | de_dust2 with headless browsers joining over a WebSocket and bots playing full rounds. The game code compiles in 2.5 s, not 50, with a fix to one Chicory class |
| Bots without Condition Zero's files | Done | The game's own bots with a personalities file of our own, no chatter, and navigation files made ahead of time (on the gateway a map's takes minutes) |
| Frame times | Done | 10, 20 and 32 players on Java 17 and 25, two cores: 1.5, 2 and 4.3 ms a frame on Java 17, nearly all of it bots ([Server benchmark](building.md#server-benchmark)) |
| Soak | Done | 15 minutes on each Java: 20 players settle at 2 to 3 ms a frame, 32 at about 3.5 ms with a stall every 10 s or so; memory flat |
| Go/no-go | Done | Go (2026-12-02). Matches of people are cheap; bots cost, and a full house of them stalls now and then. M2 and M3 went ahead on it, and the bots are settled (see [Decisions](#decisions)) |

## M2 — Playable module

| Deliverable | Status | Notes |
|---|---|---|
| Page mockups | Done | Start page, play page and Controls Help, reviewed and approved |
| Start page for matches | Done | Host a Match with the game's own server settings, Join by link or ID, the Matches list with teams and score read from the match's log. The version test plays it through on every Ignition version: Host and Play, a second player joining by the link, both on teams, then Leave |
| Play page | Done | The bar with the map's name and [Leave], the cards when a game ends (Game closed, Connection lost, Graphics reset), settings kept on the gateway when signed in or in the browser. The game's own menu shows only what a match uses, and both players of a test match rode through the map's change at the time limit. The HUD scales with the screen, as cs16-client's own Auto scale HUD does, and was checked at 1080p and 4K. On a scaled display (Windows' 150% or 200%) Native draws one game pixel per screen pixel, and follows a resize or a move to another screen |
| Controls Help | Done | Counter-Strike 1.6's own default keys, and what the browser changes (Ctrl+W, Fullscreen) |
| Packs for Counter-Strike's maps | Done | Every map was started in a browser and the engine reported what it used; the gateway builds the packs from that list. Texture WADs go to browsers with only the textures the maps use, and Half-Life's own menu backgrounds stay on the gateway, so a map's first start is about 48 MB instead of 74 ([Building](building.md#the-packs-on-the-gateway)) |
| Bots' navigation files | Done | Made in the build for all 25 maps, a head start for test gateways (a release gateway makes its own, see M4). Made from the owner's maps, so never committed |
| Docker test gateway | Done | `cstrike-test`, with the module, the game data and the packs ([Deployment](deployment.md#test-gateway-in-docker)) |
| Game data in the browser | Done | The start page gets the core quietly; a Game Data page downloads the rest ahead of time; a game started mid-download goes on where it stopped; packs keyed by content, so a data change costs only what changed; the next map in a match's rotation comes during the match ([Deployment](deployment.md#game-data-in-the-browser)) |
| Bot fill under Max Players | Done | The host card's "Fill With Bots To" stops at the match's places and says how many bots that means (12 places and "to 16" quietly gave 11) |
| A rotation on the host card | Idea | The match's server and the play page handle one (the next map comes ahead of time); the card has no control for it yet, to be mocked up first |

## M3 — Gateway operation

| Deliverable | Status | Notes |
|---|---|---|
| Admin Settings | Done | A master password set with a code from the gateway log, an optional play password, matches at once, player storage, the connection log and the game tags, all saved with one Save Changes ([Deployment](deployment.md#access)) |
| Players | Done | Anonymous, or signed in with a name and password: the name in matches, keys, settings and stats kept on the gateway. Lockouts and a new-player limit per address |
| Per-address limits | Done | One match per browser, half the match cap per address, waiting tickets capped, and a match ends when nobody's really in it, so a script can't hog the gateway ([Deployment](deployment.md#matches)) |
| Reverse proxies | Done | Trusted proxies for `X-Forwarded-For`, so lockouts, limits and the log see each player. A match played through nginx ([Deployment](deployment.md#behind-a-reverse-proxy)) |
| Stats for signed-in players | Done | Kills, deaths, K/D and headshots against people, bot kills apart, rounds, bombs, matches: a line in the Player bar and an opt-in leaderboard. Read from the match's own log, players known by their connection, never their typed name ([Deployment](deployment.md#stats-and-the-leaderboard)) |
| Game events as tags | Done | Rounds, bombs, kills and players in a `[GameCStrike]` tag provider, off by default, for a project's own alarms and scripts. Written once a second at most; an example alarm fired on a real match ([Deployment](deployment.md#game-events-as-tags)) |
| Metrics page | Done | Usage over time for the admin: players and games, frame rates, stalls, the gateway's CPU, maps played, session lengths. Counts only, 2 years in about 1 MB ([Deployment](deployment.md#metrics-and-the-connection-log)) |
| Connection log | Done | Who connected, from where, when and for how long, for the admin: 30 days by default, or Off, with a notice on the start page while it records ([Deployment](deployment.md#metrics-and-the-connection-log)) |
| Version test | Done | Two headless Chromes host and join a de_dust2 match on each Ignition version, from 8.3.0 to 2027.2.0-beta2: all pass ([Deployment](deployment.md#testing-ignition-versions)) |
| HD models | Done | Steam's `cstrike_hd` as the Player bar's Models: HD by default, Original kept per browser, the HD option off when the gateway lacks the folder. An optional 12 MB pack with the core, Counter-Strike 1.6's files only. A match took an HD and an Original player side by side ([Deployment](deployment.md#hd-models)) |
| Load test | Done | Up to 12 players in one de_dust2 match under the test bed's low and average gateway profiles: a 12-player match takes about 40% of one CPU, with no stalls or reconnects ([Building](building.md#testing-on-an-average-machine)) |
| Recommended minimum specs | Done | A budget laptop with integrated graphics at 1366x768 holds 60 fps; a 1-core, 4 GB gateway carries a 12-player match, both measured under the test bed's low profile ([README](../README.md#recommended-minimum-specs)) |

## M4 — Release 1.0.0

| Deliverable | Status | Notes |
|---|---|---|
| The game code question | Done | The game code isn't in the module and isn't released: each admin builds it from source, the menu included. A signed module takes game code built from its version's source; see [Decisions](#decisions) |
| Install guide and release script | Done | [install.md](install.md) goes in the setup zip; `scripts/package-release` gathers the downloads ([Building](building.md#releases)) |
| Bots' navigation files on a downloaded release | Done | The gateway makes each map's file itself, once, and keeps it. A bot match on a map not done yet starts without bots and they join when it is, rather than the match freezing for six minutes. Learning every map ahead of time (five or six hours) is an Admin Settings option, off by default ([Deployment](deployment.md#matches)) |
| Play test, reviews, signed packages | Done | My play test passed: controls, performance, sound and picture. The signed release build, with game code built from its source, passed the version test on all five Ignition versions |

---

## M5 — Release 1.0.1: bad connections

The first match over the real internet, four players on home connections, found the game too
touchy: a link that stalled for a few seconds could close the game's tab.

| Deliverable | Status | Notes |
|---|---|---|
| Stalled connections | Done | The gateway drops packets for a connection that stops taking them, as the game's own UDP would lose them, instead of closing it. Stalls of 12 and 25 s cost a reconnect, not the match |
| Rejoin after a drop | Done | A player the match dropped (an outage past the 60 s timeout) goes back in by themselves once the link returns, instead of the game quitting. Patch 29 tells a drop from the player's own Disconnect |
| Joining through an outage | Done | A page that can't reach the gateway keeps trying for two minutes instead of giving up after ten seconds |
| Joining a full match | Done | A player the match turns away asks again for a minute, then says so, instead of sitting at the game's menu. Bots filling a match leave a place only once a newcomer is in, so friends joining together used to find it full |
| Kicks stay kicks | Done | A player the server kicks (the game's idle kick) sees why at once and rejoins with a button. The engine's server never got the disconnect to a kicked player, who waited a minute in a dead match; it's patched to send it as the original server does |
| 100 updates a second | Done | Players get up to 100 updates a second and send 100 commands, the server's own rate, instead of the engine's cap of 60. The game answers input 5-7 ms sooner, on good lines and bad |
| Interpolation to the line | Done | The page shows the other players 50 ms sooner once a line has stayed steady for 30 s, and goes back to the safe setting at the first sign of trouble |
| Players table | Done | Lists who's playing and who left in the last 10 minutes; older pages are only counted. An hour of rows read as sessions still open |
| Max Players from 4 | Done | The engine's server takes at least 4 players, so the start page no longer offers 2. The bots' hint counts the place the game keeps free |
| Game data expires in browsers | Done | Maps no game in a browser has used for 30 days are removed from it, and the pages no longer ask the browser to keep the data for good |
| Response and latency tests | Done | The engine keeps its response time and prediction corrections by size (patch 30); fast-twitch play over connections from very good to very poor ([building.md](building.md)) |
| Release | Done | v1.0.1, signed, tested on every Ignition version, and played over the internet first |

---

## Later

| Item | Status | Notes |
|---|---|---|
| YaPB bots | Idea | A second choice to the game's own bots: one more module to build, and a waypoint file per map |
| Condition Zero | Idea | Out of scope unless asked for |

---

## Decisions

The calls that shaped the project, newest last.

| Date | Decision |
|---|---|
| 2026-12-01 | A separate project; the source stands on its own, with no references to other projects |
| 2026-12-01 | Start from Xash3D FWGS with the browser and WASI patches, the gateway module and the tools; cs16-client with ReGameDLL_CS as the game code to try first |
| 2026-12-01 | Open: whether released modules carry the game code, support it from source only, or wait. cs16-client and ReGameDLL_CS were rebuilt from Valve's binaries, and an earlier browser build of cs16-client was withdrawn for reasons not given. Decided before M4 |
| 2026-12-02 | HD models are part of the build, deferred within M3: an option as the original game offers, Counter-Strike 1.6's models only |
| 2026-12-02 | Counter-Strike is multiplayer only: no saved games anywhere and no single-player campaign |
| 2026-12-02 | Counter-Strike 1.6 only: nothing for Condition Zero |
| 2026-12-02 | The pages' accent is steel blue (`#5b8fc7`); the emblem is Counter-Strike's wordmark at its own shape, from an image I supply (a plain placeholder until then) |
| 2026-12-02 | Sign-in stays, for a player's name, keys and settings only |
| 2026-12-02 | Duck stays on Ctrl, as in the game; Controls Help and the play page point to Fullscreen, which keeps Ctrl+W in the game |
| 2026-12-02 | The play bar has [Leave] in a match (it frees the player's place and goes back to the start page), with no [Back] beside it; the Join card stays, for pasted links and IDs read out |
| 2026-12-02 | Bots stay on the host card as a proposal, marked so they can go: decided after M1 |
| 2026-12-02 | Bots default to "No bots" on the host card; the host chooses to fill with bots |
| 2026-12-02 | Go on M1, the match server on the gateway |
| 2026-12-02 | Bots (provisional, the owner may revisit): the game's own bot code with only a bot profile written for this project and nav files made from the owner's maps, no Condition Zero files; "No bots" stays the default; at most 16 bots a match |
| 2026-12-02 | A Metrics page for the admin only, on by default, counts only, with fixed retention (48 hours by the minute, 30 days by the quarter hour, 2 years by the day) in a private store, not the Tag Historian |
| 2026-12-02 | A connection log for the admin only: on by default with a notice on the start page, kept 30 days (7, 30, 90, 365 or Off), with trusted proxies for `X-Forwarded-For` |
| 2026-12-02 | Patch 14 keeps the engine to `cstrike` and `valve` (no `cstrike_hd` or `valve_hd`) until the deferred HD models work in M3, which mounts HD in the browser only, without Condition Zero's two models |
| 2026-12-02 | Game data in the browser: the start page gets the core quietly in one line; maps download per match; a separate Game Data page for everything else; never a gate; packs keyed by content; the play page fetches only its map, the rest pack a file at a time; starting mid-download loses nothing; the next map in the rotation during a match, kept only if it costs no frame time |
| 2026-12-02 | Stats (provisional, the owner may revisit): signed-in players only, anonymous players keep nothing; K/D against people, bot kills counted apart; the leaderboard is each player's choice, off by default |
| 2026-12-02 | Game events as tags (provisional): a provider named `[GameCStrike]`, off by default; no player names unless a second setting is on; turned off, the provider stays with its tags at Bad quality; matches only; tags only (no message handlers yet); docs with an example tags JSON |
| 2026-12-02 | Released modules carry the game code: cs16-client and ReGameDLL_CS, built from source as now, with their license texts in the module. That settles the open question above |
| 2026-12-02 | HD models, when they come (M3, deferred): HD by default, Original a per-browser choice. I may revisit this |
| 2026-12-02 | The emblem is the soldier from Counter-Strike's logo, square: 110 px in the header, 22 px in the play bar (in place of the wordmark planned above) |
| 2026-12-02 | Bots are kept, settled: the host card loses its "Proposed" tag; "No bots" by default, at most 16 a match |
| 2026-12-03 | The game code ships apart from the module, as the release's game code zip, which the admin unzips beside the game data. It's built from Valve's Half Life 1 SDK code, and Valve says that license isn't compatible with the GPL ([notice](https://github.com/github/dmca/blob/master/2025/10/2025-10-17-valve.md)), so the two are combined only on the admin's own gateway. Personal, non-commercial use only, and it will never be released for commercial use. This replaces the 2026-12-02 call to carry it in the module |
| 2026-12-03 | Game code build-from-source only: no game code zip in releases, so each admin builds their own and doesn't pass it on. The menu moves into it, as it compiles the Half-Life SDK's `interface.cpp`. The module takes game code built from its version's source (a source hash), so a signed module works with it. The engine's Valve material is disclosed in its license text, the pages say this isn't affiliated with Valve, and the source zip leaves out the game content the upstream trees carry. The repository stays private for now. This replaces the game code zip above |
| 2026-12-03 | The emblem is a crosshair drawn for this project in the accent, under its license (`media/emblem.svg`), in place of the soldier from Counter-Strike's logo: no Valve artwork on the pages |
| 2026-12-05 | Bad connections, settled: a dropped player still waits out the 60 s timeout before the match lets them go; 100 updates a second for everyone; interpolation follows the line. Same-match tests showed no harm to slow or thin lines, and a player who must be dropped is told why rather than cut off |
