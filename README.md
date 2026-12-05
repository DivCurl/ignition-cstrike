# Counter-Strike for Ignition Perspective

Counter-Strike 1.6, served from an Inductive Automation Ignition gateway. The game runs in each
player's browser, on their own GPU. The gateway serves the game and its data, and runs the
servers for matches.

The engine is [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs), an open-source rebuild of the
GoldSrc engine, compiled to WebAssembly with Emscripten. The game code is
[cs16-client](https://github.com/FWGS/cs16-client), a rebuild of Counter-Strike 1.6's game code
for the same engine, with the server side from
[ReGameDLL_CS](https://github.com/rehlds/ReGameDLL_CS). For matches, the engine's dedicated server
runs inside the gateway's JVM on [Chicory](https://github.com/dylibso/chicory), a pure-Java
WebAssembly runtime, so there's no native code on the gateway.

Counter-Strike 1.6, the way it was played: the buy menu, bomb plants, and arguing over who rushed B,
in a browser tab next to the plant's screens. Terrorists win, and the line keeps running. Here's to
Minh Le and Jess Cliffe, who started it as a Half-Life mod in 1999, to Valve, and to the FWGS
developers and the ReHLDS team, who rebuilt the engine, the client and the server and keep them
running.

Provided as-is. Please read the [Disclaimer](#disclaimer) before installing.

---

## Contents

- [Features](#features) · [Roadmap](#roadmap) · [Quick Start](#quick-start) ·
  [Compatibility](#compatibility)
- [Documentation](#documentation): [Install](docs/install.md) · [Building](docs/building.md) ·
  [Deployment](docs/deployment.md) · [Architecture](docs/architecture.md) ·
  [Roadmap](docs/roadmap.md)
- [References](#references) · [Disclaimer](#disclaimer) · [License](#license) · [Credits](#credits)

---

## Features

- **Counter-Strike 1.6 in your browser.** The game's own menus, buy menu, HUD and sound, drawn with
  WebGL at the window's full size. Fullscreen keeps the browser's shortcuts (Ctrl+W) in the game.
- **Matches on the gateway.** Host one from the start page with the game's own server settings;
  friends join from the Matches list or a shared link. Everything goes through the gateway's own
  web port.
- **The game's own bots**, if you want them: fill the empty places with up to 16, Easy to Expert.
  They run in the match's server on the gateway.
- **Quick starts.** The start page fetches the core game data in the background; a map's first match
  then waits for 3 to 26 MB. The Game Data page downloads everything ahead of time.
- **HD models**, if your copy has them: Steam's sharper player models, on by default. Original is
  one click away.
- **Anonymous or signed in.** Sign in with a name and password to keep your keys, settings and
  match stats on the gateway, with an opt-in leaderboard.
- **Game events as Ignition tags.** Rounds, bombs and kills in a tag provider of their own, off by
  default, for a project's alarms and screens. A break room scoreboard, say.
- **Admin controls.** A master password, an optional play password, player storage, a Metrics page
  and a connection log, and support for a reverse proxy in front of the gateway.
- **Bring your own data.** The `cstrike` and `valve` folders of your Counter-Strike install
  (`cstrike_hd` too, for the HD models). No game data is included.
- **The game code comes separately.** Counter-Strike's game libraries aren't in the module and
  aren't released: you build them from this source and copy them next to the game data. The
  [License](#license) section says why.

## Roadmap

1.0.0 is the game in the browser (M0), its server on the gateway (M1) and the module around them
(M2, M3): the pages, matches with or without bots, players, the admin's settings and tools. The
game code is built from source by whoever installs the module, never shipped with it (see
[License](#license)). 1.0.1 keeps players in a match through bad connections: a stalled
link costs a reconnect, a dropped player goes back in by themselves, and a kicked one is told why.
It also sends 100 updates a second instead of 60, so the game answers a little sooner. What's left is a list of ideas. Details in [docs/roadmap.md](docs/roadmap.md).

---

## Quick Start

Installing a release download? Follow [docs/install.md](docs/install.md) (the game code is always
yours to build). To build everything from source:

1. **Get the toolchain** into `vendor/`: `scripts/get-toolchain.sh`. See
   [Toolchain](docs/building.md#toolchain).
2. **Install the Ignition SDK jars** into your local Maven repository, once. See
   [Ignition SDK](docs/building.md#ignition-sdk-one-time-setup).
3. **Import your game data**: `scripts\import-game-data.ps1` (or `.sh`) with your Half-Life folder,
   the one that holds `cstrike` and `valve`. (The bots' navigation files are made by the gateway
   itself; see [Matches](docs/deployment.md#matches).)
4. **Build**: `scripts/build-server.sh`, `scripts/build-client.sh`, `mvn clean package` in
   `ignition-module/`, then the packaging script. See [The module](docs/building.md#the-module).
5. **Install and play**: install the `.modl` (the `-ign2027` one for Ignition 2027), copy
   `assets/cstrike-data/` to `<gateway>/user-lib/cstrike/` and `build/gamecode/` (the game code
   the build made) to `<gateway>/user-lib/cstrike/gamecode/`, and open
   `http://<gateway>:8088/system/cstrike`. See [Install on a gateway](docs/deployment.md#install-on-a-gateway).

Rather not touch a real gateway? `scripts/setup-ignition-container.sh` builds a throwaway one in
Docker with the module and your data. See [Test gateway in Docker](docs/deployment.md#test-gateway-in-docker).

On Windows, the build scripts run in Git Bash (it comes with Git for Windows); the rest have
PowerShell versions.

---

## Compatibility

### Ignition versions

| Gateway | Status | Notes |
|---|---|---|
| Ignition 8.3.0 gateway (Docker, Linux, Java 17.0.16) | Tested | A de_dust2 match hosted from the start page and joined by a second browser by its link; both on a team and spawned, then both left |
| Ignition 8.3.1 gateway (Docker, Linux, Java 17.0.16) | Tested | The same |
| Ignition 8.3.10 gateway (Docker, Linux, Java 17.0.20.1) | Tested | The same |
| Ignition 8.3.11-rc1 gateway (Docker, Linux, Java 17.0.21.0.3) | Tested | The same |
| Ignition 2027.2.0-beta2 gateway (Docker, Linux, Java 25.0.4.1) | Tested | The same, with the module packaged for 2027 |

`scripts/test-ignition-versions` runs this test ([Deployment](docs/deployment.md#testing-ignition-versions)).

### Browsers

| Browser | Status | Notes |
|---|---|---|
| Chrome (Windows) | Tested | Headless Chrome hosts and joins matches, on the GPU and on a desktop CPU's integrated Radeon |
| Edge, Firefox, Safari | Untested | The game needs WebGL and WebAssembly, which they all have |

**Windows HDR displays:** with HDR on, Windows shows browser content with brighter dark tones, so
the game looks washed out. Turn HDR off while playing (Win+Alt+B), or install a
[profile](https://github.com/ledoge/win11hdr-srgb-to-gamma2.2-icm) that keeps the usual gamma 2.2 for SDR content.

### Recommended minimum specs

Measured on the test bed's "low" profile, which slows this project's test machine down to a budget
laptop and a small gateway VM ([how](docs/building.md#testing-on-an-average-machine)). It's an
emulation, not a real N100 laptop, so treat it as a good guess with numbers behind it.

| Side | Minimum | What it did there |
|---|---|---|
| Player | An Intel N100 or 8th-gen Core i5 class machine with integrated graphics, a 1366x768 screen at 60 Hz, Chrome | Held 60 fps on de_dust2 with no stalls, in a 1-on-1 and against 9 bots |
| Gateway | 1 CPU core and 4 GB of memory (2 GB heap): Inductive Automation's own minimum | A 12-player match took about 40% of the core, a 10-player match against bots about 10%. Give it a core per busy match |


| GPU | Status | Notes |
|---|---|---|
| AMD Radeon (a desktop CPU's integrated one, 2 compute units) | Tested | de_dust2 with 9 bots at 1080p: about 180 fps uncapped with no stalls, 124 with the CPU slowed four times (a quiet moment of a round, in headless Chrome) |
| NVIDIA, Intel, macOS, mobile | Untested | The integrated Radeon is a modest GPU, so most should do |

### Game data

| Data | Status | Notes |
|---|---|---|
| Counter-Strike 1.6, Steam (app 10) | Tested | The `cstrike` folder and the `valve` folder it builds on (`cstrike` PatchVersion 1.1.2.7) |
| HD models (`cstrike_hd`, in the same Steam install) | Tested | Optional. Counter-Strike 1.6's own models only |
| Condition Zero | Not supported | Counter-Strike 1.6 only |

---

## Documentation

| Document | What's in it |
|---|---|
| [Install](docs/install.md) | Installing a release download |
| [Deployment](docs/deployment.md) | Running it on a gateway: game data, access, settings, matches, resources, testing |
| [Building](docs/building.md) | Building from source, and what's changed in the upstream code |
| [Architecture](docs/architecture.md) | How the pieces fit |
| [Roadmap](docs/roadmap.md) | What's done, what's next, and the decisions |

---

## References

- [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs) · [mainui_cpp](https://github.com/FWGS/mainui_cpp):
  the engine and the menu
- [cs16-client](https://github.com/FWGS/cs16-client) · [ReGameDLL_CS](https://github.com/rehlds/ReGameDLL_CS):
  the game code, client and server, with the game's own bots
- [Emscripten](https://emscripten.org): the browser build's compiler
- [wasi-sdk](https://github.com/WebAssembly/wasi-sdk) and [Chicory](https://github.com/dylibso/chicory):
  the match server's toolchain and runtime
- [Ignition SDK documentation](https://www.sdk-docs.inductiveautomation.com/)

---

## Disclaimer

Ignition Counter-Strike is a hobby project, provided "as is", without warranty of any kind, as
set out in sections 15 and 16 of the GNU GPL. Its match servers run inside the gateway's own
Java process and share its CPU and memory with everything else the gateway does. Use it at your
own risk, and not on a gateway that runs production processes or safety systems. The author isn't
liable for downtime, data loss or any other damage arising from its use.

---

## License

GNU General Public License, version 3 or later ([LICENSE](LICENSE)), with an additional permission
to combine this project's code with game libraries built from the Half-Life 1 SDK and code derived
from it ([LICENSE-EXCEPTION](LICENSE-EXCEPTION)). Each component's license:
[CREDITS.md](CREDITS.md).

**The game code is yours to build.** Counter-Strike's game code (cs16-client's client, the menu,
and ReGameDLL_CS's server) is built with code under Valve's Half Life 1 SDK License, and Valve has
said that license and the GPL "are not compatible in terms of licensing"
([Valve's notice of 2025-10-17](https://github.com/github/dmca/blob/master/2025/10/2025-10-17-valve.md)).
So the module holds only the engine and this project's own code, and the game code isn't released
at all: you build it from this source and copy it to your gateway, where the two are combined. Don't
pass it on. Valve never released Counter-Strike's source: cs16-client and ReGameDLL_CS rebuilt it
by reverse engineering, on top of the Half-Life SDK's code, which Counter-Strike was built on and
which they carry.

**The engine carries some of Valve's code too.** Xash3D FWGS includes the Half-Life SDK's interface
headers, which carry Valve's notice, and parts of its model code are adapted from the SDK's
renderer. Xash3D FWGS publishes it all under the GPL; Valve hasn't said whether it agrees. The
engine's license text on the licenses page lists what's there.

**Personal, non-commercial use only.** This project won't ever be released for commercial use.
Valve's license allows its code to be used and shared only for free, for non-commercial
enhancements to Valve's products: don't sell it, charge for installing it, or bundle it into paid
work. You need your own copy of Counter-Strike, and you supply its game data yourself. If Valve
asks, the project comes down.

**What personal use means here.** Run it on your own gateway, not your employer's or a customer's.
Keep that gateway on a private network, not open to the internet. Don't use it for demos to
clients. The gateway sends the engine and the game code to each player's browser, so whoever runs it
is passing both on to their players: do that only among your own players, and at your own
responsibility.

Counter-Strike's game data isn't covered by the GPL and isn't included: each gateway uses its
owner's copy. The emblem on the pages is a crosshair drawn for this project, not Valve's artwork.
The module carries the license of every component it includes, shown at `/system/cstrike/licenses`,
and the game code carries its own in its `licenses/` folder (listed on that page once it's
installed). This project isn't affiliated with or endorsed by Inductive Automation, Valve or the
FWGS project. "Ignition" is a trademark of Inductive Automation, Inc. "Counter-Strike" and
"Half-Life" are trademarks of Valve Corporation.

**Rights holders:** if something here concerns you, contact DivCurl through GitHub
([github.com/DivCurl](https://github.com/DivCurl)) and it'll be dealt with promptly, taken down
first and discussed after.

---

## Credits

See [CREDITS.md](CREDITS.md) for third-party licenses and attribution.

**Development**: Mike Dillmann ([DivCurl](https://github.com/DivCurl))
