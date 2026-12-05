# Building

[← Back to the README](../README.md)

How to build the browser client, the match server and the Ignition module from source, how the
pieces work inside, and what we change in the upstream code. Built and tested on Windows, in Git
Bash and PowerShell.

- [Toolchain](#toolchain)
- [Ignition SDK (one-time setup)](#ignition-sdk-one-time-setup)
- [The browser client](#the-browser-client)
- [The match server](#the-match-server)
- [Engine patches](#engine-patches)
- [The module](#the-module)
- [Tests and tools](#tests-and-tools)
- [Testing on an average machine](#testing-on-an-average-machine)
- [Releases](#releases)

---

## Toolchain

`scripts/get-toolchain.sh` fetches everything into `vendor/` (gitignored). Run it with
`EMSDK_PYTHON` pointing at a real Python 3 if `python3` on your machine is Windows' Store alias.
If you already have an Emscripten SDK 7.0.1, set `EMSDK` to it and nothing is downloaded for it.
`build-client.sh` then uses it too, with its own cache of compiled system libraries in
`vendor/em-cache`, so the other SDK's folder is never written to.

| Item | Version | Used for |
|---|---|---|
| Emscripten SDK | 7.0.1 | The browser client |
| Xash3D FWGS | commit `5d406526`, with submodules | The engine |
| wasi-sdk | 34 | The match server (`--wasi`) |
| cs16-client | commit `4120cba6` (main, 2026-11-23), with submodules | The game code, with ReGameDLL_CS, YaPB, mainui_cpp and MiniUTL as submodules |
| CMake and Ninja | 4.5.1 and 1.13.2, from PyPI into `vendor/buildtools` | cs16-client's build |

Also needed: Python 3, a JDK 17 or newer and Maven, and Docker for the test gateway.

---

## Ignition SDK (one-time setup)

The module compiles against two Ignition 8.3.1 SDK jars, `ignition-common` and `gateway-api`, under
the Maven coordinates `com.inductiveautomation.ignitionsdk:<name>:8.3.1`. Inductive Automation's
public Maven repository publishes only a POM for those coordinates, so copy the jars out of an 8.3.1
gateway container once and install them into your local Maven repository:

```bash
docker run -d --name ign-sdk inductiveautomation/ignition:8.3.1
mkdir -p sdk
docker cp ign-sdk:/usr/local/bin/ignition/lib/core/common/common.jar sdk/ignition-common.jar
docker cp ign-sdk:/usr/local/bin/ignition/lib/core/gateway/gateway-api-8.3.1.jar sdk/gateway-api.jar
docker rm -f ign-sdk

mvn install:install-file -Dfile=sdk/ignition-common.jar -DgroupId=com.inductiveautomation.ignitionsdk \
    -DartifactId=ignition-common -Dversion=8.3.1 -Dpackaging=jar
mvn install:install-file -Dfile=sdk/gateway-api.jar -DgroupId=com.inductiveautomation.ignitionsdk \
    -DartifactId=gateway-api -Dversion=8.3.1 -Dpackaging=jar
```

On Windows, run these from Git Bash with `MSYS_NO_PATHCONV=1` set, so the container paths aren't
rewritten. After that, Maven builds offline (`-o`).

---

## The browser client

`scripts/build-client.sh` applies `engine/patches/` to the vendor trees (once; a patch that's in
already is skipped). Then it builds the engine with Waf, and the game code with cs16-client's own
CMake and Emscripten's toolchain file, into `client/build/`:

| Output | What |
|---|---|
| `engine/engine/xash.wasm`, `xash.js` | The engine (Emscripten main module), 3.4 MB |
| `engine/ref/gl/libref_gles3compat.wasm` | OpenGL renderer on WebGL (side module) |
| `engine/filesystem/filesystem_stdio.wasm` | The file system (side module) |
| `cs16/cl_dll/client_emscripten_wasm32.so` | Counter-Strike's client (side module), 0.7 MB |
| `cs16/3rdparty/ReGameDLL_CS/regamedll/cs_emscripten_wasm32.so` | The server game code with the game's own bots (side module), 2.6 MB |
| `cs16/3rdparty/mainui_cpp/menu_emscripten_wasm32.so` | cs16-client's menu, which also holds the team and buy menus (side module), 0.7 MB |
| `cs16/extras.pk3` | cs16-client's extras: the bots' profiles and chatter, menu images, touch layouts |
| `web/` | What the module serves, as `.wasm` files: the engine, the renderer and the file system, plus `client/web/play.html`, `play.js`, `packs.js` and `build.json` (every module's size, the game code's included) |
| `gamecode/client_emscripten_wasm32.wasm`, `gamecode/menu_emscripten_wasm32.wasm` | The client game code and the menu, kept out of `web/`: they go into the game code ([below](#the-game-code)). The menu is game code because it compiles the Half-Life SDK's `common/interface.cpp` |

The engine also builds its own menu and software renderer. Neither is served: cs16-client's menu
replaces the first, and the second doesn't run in the browser yet. ReGameDLL_CS's browser build is
linked only so the engine exports what it imports. It isn't served or shipped, since a browser always
joins a match on the gateway.

The game modules are linked with `-sSIDE_MODULE=1 -Wl,-Bsymbolic`. The client and the server share
a lot of code (the weapons, player movement), and Emscripten keeps one table of symbols for every
module it loads. Without `-Bsymbolic` the client ran the server's copy of the weapon code and
crashed on its first frame in a map. YaPB is configured along with the rest but not built, since
the game's own bots do the job. CMake's configure step downloads YaPB's waypoint files for
cs16-client's `extras.pk3`, so it only runs when `client/build/cs16` doesn't exist yet.

The engine is linked twice. The first pass exports every symbol (`MAIN_MODULE=1`). Then
`scripts/lib/wasm-imports.py` lists what each side module imports from it, and the second pass
exports only those (`MAIN_MODULE=2`): 154 names. A clean build takes about a minute.

---

## The match server

`scripts/build-server.sh` (Git Bash on Windows) builds the server the gateway runs for matches,
with wasi-sdk 34, into `server/build/`. It makes three position-independent WebAssembly shared
modules (`wasm-ld -shared`): Xash3D FWGS's dedicated server (`xash.so`), its file system library
(`filesystem_stdio.so`) and the game code (`gamecode/cs.so`, kept apart because the module doesn't
carry it): ReGameDLL_CS as cs16-client carries it, with the game's own bots. Beside them go the runtime libraries they import from, wasi-libc's `libc.so`
and its emulation libraries, `libc++.so` and `libc++abi.so`. At the end
`scripts/lib/wasm-link-check.py` checks that every import is defined by one of the modules or
provided by the gateway.

The game code is compiled file by file, from the source list in its own `CMakeLists.txt` and with
the defines its Linux build uses. It needs very little for WASI: patch 13 (where its platform
header picks how to export functions) and three stand-in headers in `server/wasi/include/`
(`linux/limits.h`, and an empty `elf.h` and `link.h` it includes but never uses). Two flags matter:

| Flag | Why |
|---|---|
| `-fno-inline-functions` | Keeps functions small enough for the JVM to compile them. A function too big for it stays in the JVM's interpreter, and frames stall |
| `-fvisibility-inlines-hidden` | An inline function the compiler didn't inline is otherwise an import of the game code's own module, so every call to it goes through the gateway's linker. 4135 of the game code's 4220 imports were like that, and with bots most of a frame went there. Hidden, they're plain calls: a 32-player match with bots went from 14.5 to about 5 ms a frame on Java 17 |

`server/wasi/` is the platform layer, in place of the engine's POSIX one:

| What | Where |
|---|---|
| The clock, and console input from the gateway | `sys_wasi.c` |
| UDP through the gateway | `net_wasi.c` (the engine's network sources include `net_redirect.h` first) |
| Library loading by the gateway | `include/dlfcn.h` |
| `setjmp` and `longjmp` without WebAssembly's exception handling: a `longjmp` unwinds to the gateway's call into the engine | `include/setjmp.h` |

Patch 05 adds the hosted main loop: `Host_Main` returns once the engine is up, and the gateway
calls `Host_HostedFrame` for each frame. Patch 14 keeps the engine to Counter-Strike and the
Half-Life folder it builds on: it never reads another game's folder beside them (Condition Zero's,
if Steam put one there), and never mounts the HD content folders (`cstrike_hd`, `valve_hd`). Patch 27
then lets the browser's engine mount `cstrike_hd` alone, when the play page asks for the HD models
(`fs_mount_hd 1` in `cstrike/vfs.cfg`); never `valve_hd`. The match servers are dedicated and never
mount it.

`ignition-module/server` runs the server on Chicory:

| Class | Does |
|---|---|
| `Linker` | A dynamic linker for the modules: one memory, table and stack; each module's own symbols first, then the global ones; calls between modules resolved on first use |
| `CStrikeServer` | One server: WASI with the game data read-only at `/ro` and a work folder at `/rw`, `-game cstrike`, the gateway's imports, frames |
| `GameServer`, `GameServers` | A match on a thread of its own, 100 frames a second, and the browsers' links to it; the matches of a gateway |
| `WarmUp` | Plays a throwaway server for up to 20 s once the modules are compiled, so the JVM has compiled the hot code before players come |
| `ServerMain`, `MatchSoak` | A server or several matches from the command line, for measuring |

Three Chicory classes are carried changed. `InterpreterMachine` and the compiler's `Shaded` handle
calls through the shared table into another module. `WasmAnalyzer` lists a module's imports once
instead of again for every function a virtual call might reach: the game code's compile took 50
seconds before, and 2.5 now. WASI's file status calls are replaced too (`PortableStat`), since
Chicory's read Unix attributes, which Windows lacks.

**Bots.** A match with bots gets three files in its work folder: `game_init.cfg` with `bot_enable 1`
(the game code reads it once, as it starts), the bots' personalities (`BotProfile.db`, our own, in
the server module's resources: 32 names at four difficulties, no voices) and the map's navigation
file, made by the gateway itself ([below](#the-bots-navigation-files)). Nothing of Condition
Zero's is used: no chatter, no voices, no training files. A match has at most 16 bots: the host
card offers no more and the gateway refuses more.

The server's warm-up (patch 10's fake players, who stay spectators) brings 8 bots along when its
map has a navigation file, so the bots' own code is compiled before the first bot match too. The
module compiles and warms the server as soon as its packs are ready, rather than when the first
player hosts: a host whose packs are already in the browser joined within seconds, which cut the
warm-up short before its map was even loaded. `-Dcstrike.warmupBots=0` leaves the bots out.

```
scripts/build-server.sh
cd ignition-module && mvn -o -q package -pl server
java -cp "ignition-module/server/target/classes;CHICORY AND ASM JARS" com.cstrike.server.ServerMain \
  server/build assets/cstrike-data server/run/work 30 +maxplayers 12 +map de_dust2
```

### The bots' navigation files

ReGameDLL_CS's bots find their way with a navigation mesh per map, `maps/MAP.nav`: the magic
number 0xFEEDFACE, version 5, the map's BSP size, then the areas, hiding spots and places
(`game_shared/bot/nav.h`, `nav_file.cpp`). Steam's Counter-Strike ships none. When a bot spawns on
a map without one (`CCSBot::SpawnBot`, `dlls/bot/cs_bot_init.cpp`), that bot builds it: the learn
step walks the map from the bot's spot, then two analysis passes, each server frame working for
half a second of real time (`updateTimesliceDuration`, `dlls/bot/cs_bot_learn.cpp`), and
`UpdateSaveProcess` writes `cstrike\maps\MAP.nav` under the server's writable folder (`/rw`, the
match's work folder). No other bot joins meanwhile. On the gateway that froze a de_dust2 match for
six minutes (582 frames of half a second), and the file went with the work folder. The console's
`bot_nav_analyze` only redoes the analysis of a mesh already loaded (`cs_bot_update.cpp`), and
there's no `nav_generate` (that's the Source engine's); `bot_nav_load` reads the file again.

So the gateway makes them itself (`NavFiles` in the server module):

- After the warm-up, with Admin Settings' "Learn maps for bots in the background" on (off by
  default; `bots.learnMaps` in the settings file), a server of its own (no network,
  `+maxplayers 2`, `bot_quota 1`) builds each map's file the same way, one map at a time on a
  thread at the lowest priority, the stock maps first (de_dust2 first, the longest last), then
  the admin's own. Turned off, the map under way is finished and no other started. Between frames it rests as long
  as the frame took, so it holds about half a core. It starts no new map while people are in a match.
- A file is checked (magic number, version) and kept in `user-lib/cstrike/navs/`, with the map's BSP
  size beside it in `navs.properties`: a changed map gets a new file. A file in the game data's
  `cstrike/maps/` counts too.
- A match copies the files of its rotation into its work folder, so it never writes a kept one.
  With bots on a map that has none yet, it starts with `bot_quota 0` (each map's
  `maps/MAP_load.cfg`, which the engine runs as the map loads, sets that map's count) and asks
  for the file: that map is made next, at full speed, whatever the setting (a map being made in
  the background is set aside for it, and starts over later). When it lands the match copies it in, runs
  `bot_nav_load` and sets the bot count; the bots join with one hitch of about half a second. The
  start page says "Bots join once the gateway has learned this map" meanwhile.
- A file the match's own bots make anyway (bots added from the console) is kept too.

Measured with `NavFiles`' own `main` (below), at full speed, four maps at once on the fast desktop,
Java 25, unthrottled ("full" profile):

| Map | s | KB | Map | s | KB | Map | s | KB |
|---|---|---|---|---|---|---|---|---|
| cs_backalley | 30 | 180 | de_dust2 | 112 | 411 | de_storm | 324 | 530 |
| de_prodigy | 31 | 208 | cs_office | 128 | 432 | de_airstrip | 335 | 491 |
| cs_assault | 35 | 197 | de_dust | 132 | 447 | cs_havana | 364 | 758 |
| as_oilrig | 51 | 300 | de_chateau | 150 | 514 | de_inferno | 419 | 1215 |
| cs_estate | 62 | 294 | cs_militia | 153 | 692 | de_torn | 548 | 883 |
| cs_italy | 63 | 495 | de_aztec | 155 | 408 | de_piranesi | 680 | 1132 |
| de_vertigo | 74 | 264 | de_nuke | 224 | 485 | de_survivor | 1312 | 1545 |
| de_train | 75 | 284 | de_cbble | 272 | 708 |  |  |  |
| cs_747 | 87 | 368 | cs_siege | 304 | 564 |  |  |  |

102 minutes and 13 MB for all 25.

On the test gateway (Docker, Java 17, the average v2 profile's 2 CPUs) the same work took longer:
de_dust2 189 s and cs_office 197 s at full speed (a match waiting for each), and de_inferno
1359 s paced (675 s of processor time: half a core). That's 1.6 to 1.7 times the desktop's
processor time, so all 25 maps at half a core come to five or six hours there (an estimate from
those three).

```
java -cp "ignition-module/server/target/classes;CHICORY AND ASM JARS" com.cstrike.server.NavFiles \
  server/build assets/cstrike-data NAVDIR WORKDIR [MAP...]
```

With no maps given it makes every missing one in the gateway's order; `-Dcstrike.navHurry=true`
runs at full speed, as for a waiting match.

### Server benchmark

**Measured on a fast desktop (Ryzen 9 7950X3D), not throttled per core.** Each server ran in a
Docker container held to 2 CPUs (`--cpus 2`, 4 GB): Java 17 from the Ignition 8.3.1 image and Java
25 from 2027.2.0-beta2, 2 GB heap. Four headless Chromes played in each match (running, turning,
firing), the rest were bots at normal difficulty, on de_dust2, 100 server frames a second. Each
run was about four minutes from a cold start, so it includes the JVM's own warm-up; the
numbers are the averages over the run after its first minute. An ordinary gateway's cores are
slower than this machine's, so expect more per frame there.

| Players (browsers + bots) | Java | Frame, mean | Match thread | Longest frame | Stalls (over 100 ms) |
|---|---|---|---|---|---|
| 10 (4 + 6) | 17 | 1.5 ms | 15% of a core | 63 ms | 1 |
| 10 (4 + 6) | 25 | 1.4 ms | 14% | 22 ms | 0 |
| 20 (4 + 16) | 17 | 2.0 ms | 20% | 84 ms | 3 |
| 20 (4 + 16) | 25 | 2.0 ms | 20% | 87 ms | 0 |
| 32 (4 + 28) | 17 | 4.3 ms | 36% | 280 ms | 38 |
| 32 (4 + 28) | 25 | 3.3 ms | 30% | 275 ms | 16 |

Bots are what cost: a browser's player is cheap, a bot thinks, looks and plans paths on the
server. The stalls come in the first minutes, while the JVM is still compiling the bots' code,
and at the start of a round, when every bot plans its route at once. A match uses 140 to 250 MB of
the gateway's memory. See [Server soak](#server-soak) for a longer run.

### Server soak

Two matches for 15 minutes each, side by side on the same machine, with the browsers running,
strafing and firing the whole time and the bots playing full rounds (7 to 8 rounds each, 90 and
165 kills). Java 17 held 20 players (6 browsers, 14 bots), Java 25 held 32 (4 browsers, 28 bots),
both on 2 CPUs as above.

| | 20 players, Java 17 | 32 players, Java 25 |
|---|---|---|
| Frame, mean (after the first 3 minutes) | 2.1 to 3.0 ms | 3.4 to 3.9 ms |
| Match thread | 21 to 29% of a core | 31 to 34% |
| Longest frame (after the first 3 minutes) | 117 ms | 342 ms |
| Stalls over 100 ms | 14 in the first 3 minutes, then about 1 every 3 minutes | 33 in the first 3 minutes, then 13 to 23 every 3 minutes |
| Memory | 184 to 185 MB, flat | 254 MB, flat |
| Garbage collection | about 12 young collections every 3 minutes, 25 to 35 ms in all | about 75 every 3 minutes, about 200 ms in all |

Nothing grew: the match's memory stayed where it started, and frame times settled after the
first few minutes. A full house of bots still stalls now and then, mostly as rounds start.

---

## Engine patches

`engine/patches/` changes Xash3D FWGS for the browser and for the gateway. Every patch is on the
engine side, so they apply to any game it runs.

| Patch | What it does |
|---|---|
| 01 | The Emscripten build: no Asyncify, game data optional at start |
| 02, 03 | The Emscripten library suffix, for the engine and the menu |
| 04 | cs16-client for Emscripten: platform detection in its menu and in ReGameDLL_CS, `dlfcn.h` where it's needed, no `--no-undefined` for side modules, and the server opening the engine's own file system module by name rather than a second copy from the working folder |
| 05 | The browser drives the main loop; the gateway drives the server's frames |
| 06 | An OpenGL ES 3.0 context (WebGL 2) |
| 07 | The data gate: a map waits for its packs instead of failing |
| 08 | A WebGL polygon offset fix |
| 09 | The network over the play page's WebSocket |
| 10 | The server's warm-up |
| 11 | Client state and network stats for the page |
| 12 | Limits on what a client's packets can make the server hold |
| 13 | ReGameDLL_CS for WASI: how its platform header exports functions |
| 14 | The engine reads only the game's folder and the one it builds on (`cstrike` and `valve`): never another game's folder beside them, never the HD content folders |
| 20 | cs16-client asked for the projection matrix with the wrong constant (`0x0BA1`, which is `GL_NORMALIZE`, not `0x0BA7`). Its particle system's frustum was built from an unset matrix, and WebGL refused the call every frame |
| 21 | WebGL refuses the renderer's query for fixed-function texture units. The error is taken where it happens, so it no longer turns up as a failed upload of whichever texture comes next (decals, mostly; they were fine all along) |
| 22 | A client joining a server waits for its map's data packs before it checks and precaches the server's resources, so files still on their way aren't asked of the server or skipped. The page answers through the same data gate as patch 07 and runs `cl_dataready` once the packs are in |
| 23 | cs16-client's main menu in the browser: no Training Room or Load Game (the browser only joins matches), no View Readme (it has nothing to show) or Previews (a web page), and no minimize and close buttons in the corner, whose pictures aren't in Steam's copy of the game (they showed as two white squares) |
| 24 | Player names can't hold quotes, angle brackets or control characters, and a client's command ends at its first line break, so neither a name nor a chat message can print a line that reads as the server's log, which the gateway reads for stats and tags ([Architecture](architecture.md#stats-and-game-events)) |
| 25 | ReGameDLL_CS's kill line in the log ends with ` (headshot)` when it was one |
| 27 | With `fs_mount_hd` on, the engine mounts the game's own HD folder (`cstrike_hd`) over `cstrike`, and never the base's (`valve_hd`). Only the play page turns it on, for the HD models |
| 28 | cs16-client's spectator picture-in-picture with a scaled HUD: its viewport was set in the HUD's smaller coordinates, so the inset was drawn in the wrong place and size, and a whole-number division made the top bar cover it |
| 29 | The client counts the times it was put out of a server it didn't choose to leave (the server dropped it, or the connection timed out), so the play page tells a drop from the game's own Disconnect |
| 30 | The client keeps how it answers its player: each update's time from a command to the server's answer to it, in 10 ms steps, and its prediction corrections by size (over 8, 32 and 64 units), for the play page's report and the latency tests |
| 31 | A player the server drops (a kick, an overflow) gets the disconnect at once: it goes as plain data as well, as the original server sends it, rather than only in the reliable stream, where it waited behind any message not yet acknowledged and was never sent |

---

## The module

`cd ignition-module && mvn clean package` builds `gateway/target/gateway.jar`, with the browser
client from `client/build/web/` (so run `build-client.sh` first: the play page itself comes from
there too), the match server's modules from `server/build/` (not its `gamecode/` folder), and the
list of the game code they were built with, `build/gamecode.properties`. Then
`ignition-module/package-cstrike-modl.ps1` (or `.sh`; without `zip`, as in Git Bash, it packs with
Python) packages it as `ignition-module/build/cstrike-perspective-v<version>.modl`, signed when a
keystore exists. The packaging scripts refuse a jar whose client or server doesn't match the
builds, whose game code list doesn't match `build/gamecode/`, or that holds any game code.

They don't check the builds against their sources, though, so the order matters: after a change
to `engine/patches/` or `client/web/`, run `build-server.sh` and `build-client.sh` again, then
`mvn clean package`. The game code's patches (25 and 26 among them) go into both builds, and the
play page's scripts reach the jar only through `build-client.sh`. A stale build packs fine and
quietly runs the old code.

| Packaging option (`.ps1` / `.sh`) | Builds |
|---|---|
| none | The 8.3 release, `cstrike-perspective-v<version>.modl` |
| `-Target 2027` / `--target 2027` | The 2027 release, `...-ign2027.modl` (the same code, declaring Ignition 2027.2.0) |
| `-Target all` / `--target all` | Both releases |
| `-All` / `--all` | Everything: the 8.3 and 2027 releases |
| `-NoSign` / `--no-sign` | No signing. Otherwise every module of the run is signed, with the keystore password asked once (or taken from `CSTRIKE_SIGNING_PASSWORD`) |

A summary of the files built ends the run.

The license texts the module serves (`gateway/src/main/resources/licenses/`) come from the vendor
trees: `python -I scripts/lib/collect-licenses.py` writes them, with `EMSDK` set as for
`build-client.sh`, and removes any it didn't write (but the three kept by hand: Chicory's, ASM's
and wasi-libc's). It writes the game code's texts (cs16-client's, ReGameDLL_CS's, the menu's, GPL
v2, and the libraries inside them) to `gamecode/licenses/` instead. Run it again when a pinned version changes.
The build's `LicensesTest` fails when a text the licenses page lists is missing, the folder holds
one it doesn't list, or a game code text is in the module rather than in `gamecode/licenses/`.

The module serves its pages at `/system/cstrike`: the start page, Controls Help, the Game Data
page and the licenses page are drawn by `Pages.java` (with the scripts in `static/`), the Metrics
and Connections pages by `MetricsRoutes.java`, and the play page is `client/web/play.html` and
`play.js`, which share `client/web/packs.js` with the start and Game Data pages. On a gateway, `scripts/setup-ignition-container` and `scripts/deploy-module` put it
on a test gateway in Docker ([Deployment](deployment.md#test-gateway-in-docker)).

### The game code

The module doesn't carry Counter-Strike's game libraries: they're built with code under Valve's
Half Life 1 SDK License, which Valve says doesn't mix with the GPL ([README](../README.md#license)).
They aren't released either. Whoever installs the module builds them from this source
(`get-toolchain.sh`, `build-client.sh`, `build-server.sh`) and copies them to their own gateway.
At the end of both builds, `scripts/lib/game-code.py` puts them together, once both builds are
there:

| Output | What |
|---|---|
| `build/gamecode/` | `client_emscripten_wasm32.wasm`, `menu_emscripten_wasm32.wasm` and `cs.so`, with `gamecode.properties` (the list below), `README.txt` (from `gamecode/README.txt`, with the version) and `licenses/` (from `gamecode/licenses/`): the folder a gateway uses as `user-lib/cstrike/gamecode/` |
| `build/gamecode.properties` | Each library's size and SHA-256, and `source=`, a hash of the source they were built from. Maven puts it in the jar |

The source hash is a SHA-256 over the files that decide the game code and how it links with the
engine: `engine/patches/`, `server/wasi/`, `scripts/get-toolchain.sh` (the pinned commits and
toolchain), `build-client.sh`, `build-server.sh`, `scripts/lib/engine-patches.sh` and
`scripts/lib/wasm-imports.py`, with line ends as Git stores them, so a Windows checkout's hash is a
Linux one's.

The module's `GameCode` class uses installed game code that matches its own list file for file.
Failing that, it takes game code whose own `gamecode.properties` has the same source hash and whose
files match that list: the same version built on another machine, whose bytes differ. That's how a
signed module runs with game code its admin built. Anything else is "another version", since the
engine exports only what its game code imports. `scripts/deploy-module` and
`scripts/setup-ignition-container` copy `build/gamecode/` into a test gateway along with the module.

### The packs on the gateway

The gateway builds the packs itself, from the admin's copy of the game and the manifest in the
module (`PackBuilder.java`), the first time it sees the data and again when the data changes. It
takes about 11 seconds on a fast desktop. Each pack becomes one archive per game folder,
`NAME.cstrike.pk3` and `NAME.valve.pk3`, with paths relative to that folder, which the play page
mounts as `/rodir/cstrike/pak_NAME.pk3` and `/rodir/valve/pak_NAME.pk3`. Texture WADs are stored
uncompressed (the engine seeks around in them), and an archive holding one also gets a gzipped
copy for the transfer. The bots' navigation files go in with their maps.

The HD models (`cstrike_hd/`, when the gateway has it) go into an optional pack of their own, `hd`,
one archive `hd.cstrike_hd.pk3` that the play page mounts as `/rwdir/cstrike_hd/pak_hd.pk3` (the
engine looks for `cstrike_hd` under its base folder, not the read-only one), writing
`fs_mount_hd "1"` into `cstrike/vfs.cfg` before the engine starts. It holds only the HD versions of
Counter-Strike's own files, a file of the same name in `cstrike/`: the nine teams' player models and
37 buy and team menu pictures, 19.4 MB, 11.8 MB compressed. Condition Zero's two teams (`militia`,
`spetsnaz`) and its buy presets' pictures are never packed. The pack is listed apart in `index.json`
(`optional`), outside the download order and every map's needs: only a page set to HD fetches it,
with the core, before the engine starts. Mounting it during a game would mix models.

`packs/<fingerprint>/index.json` tells the pages the packs, their archives' sizes and content
hashes (`sha`: the first 16 hex digits of each archive's SHA-256), the packs each map needs before
it starts, and three lists: `start` (core), `demand` (the rest pack: files no map opened, never
downloaded whole) and `idle` (Half-Life's music and menu backgrounds, never fetched). A match's page
fetches core and its map's packs, then the engine joins.

The builder writes each archive the same way every time (the manifest's order, each file's own
time), so a rebuild after a data change gives byte-identical archives for everything the change
didn't touch, with the same hash. Browsers key their copies by that hash, so they download only
the archives that changed: touching one map and one core file on a test gateway changed 2 of the
62 archives' hashes. The pack servlet answers byte ranges of an archive (`Range`, with its hash as
the `ETag` and `If-Range` validator; a range always gets the archive itself, never its gzipped
copy), which is how a download stopped part way goes on where it stopped, and how the play page
reads the rest pack a file at a time. When the match moves to another map, the client waits for that
map's packs before it checks the server's files (patch 22), so nothing is asked of the match
server or played without.

Texture WADs that the maps name are cut down for the browsers (`WadTrim.java`): each keeps only the
textures one of the gateway's maps takes from it, found by reading every map's file. That's 750 of
`halflife.wad`'s 3116 textures, 8 MB of its 38. The match servers keep reading the full files.
Measured from a test gateway with `spike/browser-client/pack-download.py` (bytes on the wire, an
empty browser cache, the client's 2 MB included):

| | Whole WADs | Cut-down WADs | And without Half-Life's menu backgrounds |
|---|---|---|---|
| A map's start, median | 74 MB | 51 MB | 48 MB |
| Largest (cs_havana) | 86 MB | 65 MB | 61 MB |
| de_dust2 | 73 MB | 51 MB | 47 MB |
| Every pack that's fetched | 259 MB | 219 MB | 215 MB |

What's left of a map's start is mostly the core pack (33 MB), which a browser keeps for every later
map. It's what every match needs at once: the game precaches every player model (9 of them, 14 MB
compressed), every weapon's view, world and player models (7 MB) and their sounds, and the client
loads them all as it joins, so none of it can wait for later in the game. Of its 862 files, only
2.4 MB were never opened in the analysis, mostly buy menu pictures and radio messages, kept
because a player can open that menu or hear the radio at any moment. Half-Life's own menu
backgrounds (117 pictures, 3.6 MB) sit in an idle pack instead: Counter-Strike's menu takes its own
backgrounds, found first in its game folder, and Half-Life's widescreen set is only shown for a game
that asks for it in its game info, which Counter-Strike's doesn't.

---

## Tests and tools

The test bench runs the game without the gateway, and the tests below it drive a test gateway
([Deployment](deployment.md#test-gateway-in-docker)) in headless Chrome:

| Tool | What it does |
|---|---|
| `scripts/import-game-data` (`.sh`, `.ps1`) | Copies `cstrike` and `valve` from a Steam install into `assets/cstrike-data/` |
| `spike/browser-client/stage.sh` | Copies the build and the test page (`web/index.html`, `loader.js`) into `build/site/`, and makes the test data zip: the game data with only the maps asked for (de_dust2 by default), cs16-client's `extras.pk3`, and the bots' navigation files from `assets/cstrike-navs/` |
| `spike/browser-client/serve.py` | A stand-in gateway: serves the site on 127.0.0.1 and keeps each player's settings |
| `spike/browser-client/tools/MatchBridge.java` | A stand-in gateway's match: the module's own match server with a WebSocket for the test page (`web/match.html`) to join, and a report of the match's frame time and CPU every 10 s |
| `spike/browser-client/match-test.sh` | Headless browsers joining that match, picking teams and running, turning and firing for a while |
| `spike/browser-client/tools/CsCheck.java` | Drives headless Chrome through a list of steps: console commands, keys, mouse clicks, screenshots, frame rates, CPU throttling. `HL_CHROME_GPU=1` draws with the GPU, and `HL_CHROME_ARGS="--use-adapter-luid=0,LOW"` picks which one; `CS_TESTBED=average` runs it under the test bed ([Testing on an average machine](#testing-on-an-average-machine)) |
| `spike/gateway/match-e2e.sh` | A match through a gateway's pages in two headless Chromes: Host and Play from the start page, a second player joining by the match's link, both picking teams, then Leave, with the Matches list saved at each step |
| `spike/gateway/map-change-e2e.sh` | The same with a short time limit: both players ride through the map's change at the time limit, pick teams again and play on |
| `spike/gateway/bot-match.sh` | A bot match from the start page on a test gateway, with the match server's stalls counted minute by minute from the gateway's log, and a check that the match got its map's navigation file |
| `spike/gateway/hud-check.sh`, `display-check.sh` | A bot match at 1080p and 4K (and a 4K screen at 150% and 200%): the HUD, buy menu, scoreboard and chat; the picture's size on the page and in the engine, the spectator's inset and the kill notices |
| `spike/browser-client/pack-download.py` | What a browser with an empty cache downloads from a gateway before each map starts |
| `spike/predownload/check.mjs` | The game data in the browser, in headless Chrome (Node 22 or later): the start page's buffering, a game started mid-download, no store or a refused one, Download All, a data change on the gateway, the next map during a match, and its cost under the test bed. Counts every pack request's bytes, decoded and on the wire, per tab |
| `spike/browser-client/wad-usage.py` | Which textures each map takes from which WAD, and how much of each WAD the maps use |
| `spike/browser-client/game-flows-test.sh`, `match-items-test.sh` | The pages' flows: a shared link asking a name, the game tab, a hidden tab, the watchdog |
| `spike/browser-client/hd-test.sh`, `hd-match-test.sh`, `hd-fallback-test.sh` | The HD models: the default, the choice kept, an HD and an Original player in one match, a gateway without them |
| `spike/players-test.sh` | Players, passwords and limits over HTTP: sign-in and lockouts per address, the new-player cap, the store, the play password, cross-site refusals, the per-address match and ticket limits |
| `spike/metrics/limits-check.sh`, `stay-check.sh` | The connection log's caps and the trusted proxies; an empty match ending, and a real player keeping one going |
| `spike/proxy/` | nginx (and HAProxy, `--haproxy`) in front of a test gateway, with clients at fixed addresses; `--long` sends long forged headers |
| `spike/netstall/stall-test.sh` | Players in one match through `stall-proxy.py`, which freezes the match's sockets on a schedule (or the whole link, `STALL_GLOBAL=1`), as a stalled line does: what a page does through stalls and outages (reconnects, rejoins in place) |
| `spike/netstall/latency-test.sh`, `latency-matrix.sh` | Fast-twitch play (`twitch.js`: strafes, jumps, crouches, aim flicks, fire bursts, weapon switches, several hundred actions a minute) over connections from very good to very poor (the play page's `lag=`: round trip, jitter and TCP-style stalls added), one match per profile and one with a player on each. `latency-summary.py` makes the table: round trip, the game's response (patch 30), prediction corrections by size, interpolation clamps, frame rate. `lag=` takes a fifth field, the line's rate in kbit/s each way (the `thin512` and `thin256` profiles). `EXTRA_CMD` tries a setting (`cl_updaterate 60`) and `EXTRA_Q` a page option (`interp=fixed`); `BED=average` puts player 1 on the test bed's average machine (the others are the load, on the other CPU complex), and each run records the machine's CPU, GPU and the gateway container's CPU |
| `spike/netstall/kick-test.sh` | One player standing still in a match with one-minute rounds: the server's idle kick should show "Removed from the match" with its reason at once and not rejoin |
| `spike/netstall/ab-borderline.sh` | The network settings against the previous ones (60 updates a second, fixed interpolation) on the borderline connections, a match of each side by side per profile |
| `spike/netstall/burnin.sh` | The burn-in: a long match (30-60 minutes) of a few players fighting the bots over a rotation of maps, buying each round. Every 30 s it records each browser from inside (frame times, long tasks, the JavaScript heap, the game's memory, storage, the match's numbers) and outside (each process type's memory and CPU), the machine and the gateway; `burnin-summary.py` shows the run in 5-minute pieces and each memory's growth an hour |

The gateway module's unit tests (`ConnectionLogTest`, `LicensesTest`) run with `mvn package`.

`scripts/test-ignition-versions` (`.sh`, `.ps1`) plays a match on each Ignition version
([Deployment](deployment.md#testing-ignition-versions)). `spike/browser-client/load-test.sh` (many
browsers in one match, de_dust2 by default, the teams alternating) hasn't been run yet.

### The map analysis and the bots' navigation files

`spike/browser-client/analyze-maps.sh` starts each of the 25 maps in a fresh headless Chrome page
against the test site, with the whole game data (`build/site/cstrike-all.zip`, made by
`make-test-data.py` with every map). For each map it:

1. records every game file the engine opened or looked up until the player is in the level
   (`opened-load.json`);
2. adds ten bots and joins a team, so the game generates the map's navigation file, and copies it
   to `assets/cstrike-navs/MAP.nav`;
3. lets the bots play for 45 seconds and records the files opened by then (`opened-play.json`:
   radio messages, footsteps, anything loaded when first used).

The navigation files are what the bots find their way with. In the browser the game made one in
5 seconds (de_prodigy) to almost 4 minutes (de_survivor), four maps at a time on a fast desktop,
11 MB for all 25. A gateway makes its own now (see
[The bots' navigation files](#the-bots-navigation-files)), so these are only a head start for test
gateways. They're made from the owner's own maps, so they're derived game data: kept in
`assets/cstrike-navs/` (gitignored, like the data itself), never committed.
`scripts/deploy-assets` copies them into the gateway's data as `cstrike/maps/MAP.nav`, where the
match servers use them as they are (`setup-ignition-container --no-navs` leaves them out).
`--load-only` redoes only the first step (for a new data version), keeping the navigation files.

One quirk: a navigation file records the size of its map file, and the game warns that it's out of
date when the sizes differ. The engine's size lookup fails on the game's Windows-style path
(`maps\de_dust2.bsp`), so ours record 4294967295 and compare fine against the same lookup.

### The pack manifest

`ignition-module/gateway/src/main/resources/pack-manifest.txt` says which game files go into which
pack. It holds file names only, no game data:

1. `spike/browser-client/analyze-maps.sh` records what each map uses (above).
2. `spike/browser-client/plan-packs.py assets/cstrike-data spike/browser-client/runs` plans the
   packs and lists the packs each map needs before it starts (`runs/packs.json`, `runs/needs.json`).
3. `scripts/lib/make-pack-manifest.py runs/packs.json <manifest> "<source>"` writes the manifest
   (`pack`, `map` and `needs` lines).

Paths keep their game folder (`cstrike/...`, `valve/...`). A pack is mounted as one archive per
game folder, so the engine finds Counter-Strike's files before Half-Life's, as it does on disk.
`spike/browser-client/make-pack-test.py` builds the packs that way for the test page, whose
`?packs=1` mode starts a map from its packs alone. Six maps started like that, with bots playing,
showed no missing files.

| Pack | From the gateway (compressed, WADs cut down) |
|---|---|
| core | 32.7 MB |
| shared (files two or more maps use) | 4.9 MB |
| one per map | 0.8 to 9.1 MB |
| wad_halflife, wad_chateau, wad_cs_bdog, wad_cstrike, wad_cs_dust | 5.5, 6.6, 2.9, 0.7, 0.8 MB |
| rest | 76.5 MB |
| music, backgrounds (Half-Life's, never fetched) | 54.3, 3.6 MB |

A map needs 40 to 59 MB of packs to start (median 46 MB; de_dust2 45 MB). With the WADs whole,
as the test page's packs have them, it was 44 to 84 MB (median 72 MB): Half-Life's `halflife.wad`
alone is 27 MB compressed, and 17 of the 25 maps take a few textures from it.

The engine opens every texture WAD when it starts, so the list of files a map opened can't say which
WADs it needs. Those come from the map file instead: the WADs its worldspawn names that hold a
texture the map doesn't carry itself.

---

## Testing on an average machine

The machine I build and test on is far faster than a player's laptop or a plant's gateway server,
so its raw numbers flatter the game. The test bed runs the same headless tests as if on an ordinary
machine: Chrome on the CPU's little integrated GPU with its main thread slowed, a 60 Hz display and
an ordinary screen's size, and the test gateway held to a small server's CPU and memory. The
profiles are in `spike/browser-client/tools/testbed/profiles.json`:

| Profile | Stands for | Browser | Gateway |
|---|---|---|---|
| `average` (average v2) | An office laptop of the last few years: a 15 W Core i5 or Ryzen 5, Intel Xe or UHD graphics, 1920x1080 at 60 Hz; and a small gateway VM (4 vCPUs, 8 GB) | CPU 1.5x slower, the integrated GPU, 60 Hz, 1920x1080 | 2 CPUs, 8 GB, heap 4096 MB |
| `low` (low v2) | A budget or older machine still common on plant floors: an Intel N100 or 8th-gen Core i5 at 1366x768; and Inductive Automation's minimum, a dual-core server with 4 GB | CPU 2.5x slower, the integrated GPU, 60 Hz, 1366x768 | 1 CPU, 4 GB, heap 2048 MB |
| `full` (full v2) | This machine at full speed: a baseline, not a player | No throttle, the default GPU, headless Chrome's own frame rate, 1920x1080 | No limits |

The CPU rates come from published single-thread and browser scores, with Chrome held to this
machine's faster cores (below). The network is a LAN, so nothing is emulated; `average:wifi`
(30 Mbit/s, 10 ms) or `average:vpn` (20 Mbit/s down, 5 up, 50 ms) slow page and game data loads.
Chrome's emulation delays WebSocket messages by rules of its own, so a match's latency goes through
the play page's `lag=` instead.

| Side | How |
|---|---|
| Browser | `CS_TESTBED=average` makes CsCheck start Chrome through `spike/browser-client/tools/Testbed.java`, which swaps its GPU and window switches for the profile's and sets every page up before its first script runs: the CPU throttle, the viewport, the network and the 60 Hz display (`testbed/display.js`). The integrated GPU is found by its adapter LUID at each run, as Windows changes it at every boot (`testbed/adapter-luid.ps1 -List` shows them; `CS_TESTBED_ADAPTER` picks another). On a Ryzen with an extra-cache core complex (7950X3D and the like), Chrome runs on the other, faster one, or its speed varies by up to 1.6x; `CS_TESTBED_AFFINITY` sets the mask. Under a profile, CsCheck's `cpu:` step is ignored, and `net:` too when the profile emulates a network |
| Gateway | `scripts/setup-ignition-container --profile average` makes the gateway with the profile's heap, then once it's ready holds the container to the profile's CPUs and memory and restarts it, so its JVM sizes itself to them. `scripts/gateway-limits` (`.sh`, `.ps1`) `apply`, `undo` and `show` do the same on a running test gateway |

```bash
scripts/setup-ignition-container.sh cstrike-test --profile average
CS_TESTBED=average java spike/browser-client/tools/CsCheck.java \
    "C:/Program Files/Google/Chrome/Application/chrome.exe" http://127.0.0.1:18092/system/cstrike/ runs/bed wait:10 bed
scripts/test-ignition-versions.sh 8.3.1 --profile average        # both sides
CS_TESTBED=low spike/browser-client/load-test.sh http://127.0.0.1:18092 6 90
```

CsCheck prints the profile's tag first ("average v2", from the first `[testbed]` line in
`chrome.log`), and its `bed` step (run at the end under a profile) what the page sees: the renderer,
the display's rate, the viewport and a fixed job's time. Results name the profile and its version,
and which side ran under it, in the form "de_dust2, 30 s: FPS, STALLS, under profile average v2
(browser and gateway)". A profile's numbers never change silently: new rates make a new version.

Measure on a quiet machine: the throttle slows Chrome relative to whatever else is running, and a
busy machine makes every number worse. What it can't do: the throttle slows the page's main thread,
not WebAssembly compiling or workers, so load times look better than a laptop's; a CPU quota caps a
gateway's CPU time, not its cores' speed (a server core is about 2.5 times slower than this one's,
so one busy thread runs fast, then waits); and the GPU is a whole adapter, nothing in between. It
finds what an ordinary machine would struggle with. It doesn't replace playing on one.

---

## Releases

A release's downloads go on a GitHub release of its version tag, never into Git.
`scripts/package-release.ps1` (or `.sh`) gathers them into `release/vX.Y.Z/` (gitignored), using
the version in `module.xml`:

| File | What it is |
|---|---|
| `cstrike-perspective-vX.Y.Z.BUILD-signed.modl`, `...-ign2027-signed.modl` | The modules for Ignition 8.3 and 2027.x |
| `ignition-cstrike-X.Y.Z-setup.zip` | For gateway admins: `INSTALL.md` ([install.md](install.md), its links pointing at the tag on GitHub), `import-game-data`, `LICENSE`, `LICENSE-EXCEPTION`, `CREDITS.md` |
| `ignition-cstrike-X.Y.Z-source.zip` | The complete source: the repository at HEAD and, under `upstream/`, Xash3D FWGS and cs16-client with their submodules at the commits `get-toolchain.sh` pins, with `SOURCES.md`. The GPL asks for the source to accompany the modules, and GitHub's own archive of the tag lacks the upstream code |
| `SHA256SUMS.txt` | The checksums of the files above |
| `release-notes.md` | The draft notes, not attached |

There's no game code download: admins build their own ([The game code](#the-game-code)). The source
zip leaves out the game content the upstream trees carry, which no build uses: cs16-client's
`3rdparty/cs16client-extras/` (sounds, maps, graphics and Turtle Rock's bot files) and ReGameDLL_CS's
`regamedll/extra/` (test maps, tools and bot files). It also leaves out artwork, screenshots and
prebuilt binaries no build uses: cs16-client's `android/` (its launcher icons are Valve's artwork),
ReGameDLL_CS's `regamedll/lib/` (prebuilt Linux libraries, glibc among them), `.github/media/`
(gameplay captures) and its icon, and Xash3D FWGS's prebuilt sanitizer libraries
(`android/app/src/asan/`), documentation screenshots and PS Vita start screen. `SOURCES.md` lists
them. YaPB stays, since cs16-client's configure step needs it.

A release, in order:

1. Bump the version: `module.xml` (with the day's build number), `GatewayHook`, the poms.
2. Build the server and the client, then `mvn clean package`, and package and sign both targets
   (`package-cstrike-modl.ps1 -Target all`).
3. Run the version test on every Ignition version with `-Signed`, and update the README's
   compatibility table.
4. Commit, tag (`git tag vX.Y.Z`), and push both.
5. `scripts\package-release.ps1 -Publish` (`--publish` in bash) creates a draft GitHub release
   with the files. It needs the GitHub CLI (`gh`, signed in).
6. On GitHub, review the draft, write "What's new", and press **Publish**.

The script refuses to publish with uncommitted changes, without the tag at HEAD, or with unsigned
modules. Without `-Publish` those are only warnings and unsigned modules stand in, so the files can
be tried at any time.
