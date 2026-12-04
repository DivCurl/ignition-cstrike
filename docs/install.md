# Installing Ignition Counter-Strike

[← Back to the README](../README.md)

Installing a release download on a gateway: the module, your game data, the game code you build, and
the first visit. Building the module from source too? See [building.md](building.md). Once it's
running, [deployment.md](deployment.md) has the rest.

- [What you need](#what-you-need)
- [1. Choose the module](#1-choose-the-module)
- [2. Copy your game data](#2-copy-your-game-data)
- [3. Build the game code](#3-build-the-game-code)
- [4. Install the module](#4-install-the-module)
- [5. Finish setup](#5-finish-setup)
- [More](#more)

---

## What you need

- An Ignition gateway, 8.3.0 or later or 2027.2 or later, and access to its Gateway Config pages
  (the tested versions are under Compatibility in the README)
- **Your own copy of Counter-Strike 1.6**: the Steam install's `cstrike` and `valve` folders. No
  game data is included. The `cstrike_hd` folder, which a default Steam install has, adds the HD
  models
- Counter-Strike's game libraries, which you build yourself from the release's source zip (or
  this repository at the release's tag). They're kept out of the module and never released
  ([why](../README.md#license)), and they're for personal, non-commercial use only: your own
  gateway, on a private network ([what that means](../README.md#license)). The build runs
  in Git Bash on Windows ([building.md](building.md#toolchain))
- A gateway heap of 3 GB is what it's tested with: `wrapper.java.maxmemory=3072` in the Ignition
  install folder's `data/ignition.conf`, then restart the gateway (see
  [Resource requirements](deployment.md#resource-requirements))
- Browsers with WebGL and WebAssembly, and room for 40 to 60 MB of game data per map (about 150 MB
  for all of them)

---

## 1. Choose the module

| Gateway | File |
|---|---|
| Ignition 8.3 | `cstrike-perspective-vX.Y.Z.BUILD-signed.modl` |
| Ignition 2027.2 or later | `cstrike-perspective-vX.Y.Z.BUILD-ign2027-signed.modl` |

To check a download against the release's `SHA256SUMS.txt`:

```powershell
Get-FileHash cstrike-perspective-*.modl -Algorithm SHA256   # Windows
```
```bash
sha256sum -c SHA256SUMS.txt --ignore-missing                    # Linux, macOS (shasum -a 256)
```

---

## 2. Copy your game data

The setup zip's `import-game-data` script copies what the module needs from your Half-Life folder
(the one holding `cstrike` and `valve`, for Steam `steamapps/common/Half-Life`) into the gateway's
`user-lib/cstrike/`. Unzip the setup zip on the gateway machine and run it from there (on Windows,
in a PowerShell run as administrator, since it writes under `C:\Program Files`):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 "C:\Program Files (x86)\Steam\steamapps\common\Half-Life" "C:\Program Files\Inductive Automation\Ignition\user-lib\cstrike"
```
```bash
bash scripts/import-game-data.sh ~/.steam/steam/steamapps/common/Half-Life /usr/local/bin/ignition/user-lib/cstrike
```

Swap in your own folders. Gateway on another machine? Leave out the second argument; the data lands
in `assets/cstrike-data/` next to the scripts, and you copy that folder's contents to the gateway's
`user-lib/cstrike/`.

Steps 2 to 4 can go in any order: the module waits for its data and its game code, and data added
or changed later gets new packs without a restart.

**Bots.** The bots need a navigation file per map, which the gateway makes from your maps. A bot
match on a map that isn't done yet starts without its bots, and they join once the gateway has
learned that map (a few minutes, once per map). To have every map learned ahead of time, turn on
**Learn maps for bots in the background** in Admin Settings (five or six hours for all 25). See
[Matches](deployment.md#matches).

---

## 3. Build the game code

Build it from the source of the same release as the module, on any machine with the toolchain
([building.md](building.md#toolchain)). From the source folder, in Git Bash on Windows:

```bash
scripts/get-toolchain.sh --wasi   # once: Emscripten, wasi-sdk and the pinned upstream trees, into vendor/
scripts/build-server.sh
scripts/build-client.sh
```

The game code lands in `build/gamecode/`. Copy that folder to the gateway's
`user-lib/cstrike/gamecode/`. On Linux, if the gateway runs as a user of its own, give it the files
(`chown -R` that user `user-lib/cstrike/gamecode`). Keep it to your own gateways: don't pass it on.
Its `README.txt` has the terms.

The module checks the files before it uses them. It takes the files it was built with, or files
built from the same version's source (`build/gamecode/gamecode.properties` records which), and won't
use another version's. Until it has a match, the stats bar says "Game Data: No game code" with
what's wrong, and it picks the files up within seconds of their arrival, without a restart. See
[Game code](deployment.md#game-code).

---

## 4. Install the module

1. **Gateway Config → Modules → Install or Upgrade Module**, and choose the `.modl`.
2. The module is signed with a self-signed certificate (I'm one person, not a certificate
   authority), so the gateway asks you to review and accept it. The release notes have its SHA-256
   fingerprint to compare.

Upgrading is the same: install the newer `.modl`, and build its release's game code and copy it over
the old one (step 3). Settings, signed-in players and the game data are kept. Running matches end with the
restart.

---

## 5. Finish setup

1. Open `http://<gateway>:8088/system/cstrike`.
2. The first visit asks you to set a master password, using a **setup code** from the gateway log
   (the gateway's web interface, or `logs/wrapper.log` in the Ignition folder; search for "setup
   code"). The master password opens Admin Settings: an optional play password, player storage,
   the connection log and game events as tags.
3. On its first start the module packs the game data for browsers, about 11 seconds on a fast
   gateway, then warms up the match server for up to 20 seconds. The stats bar says "Game Data:
   Ready" when it's done ("No game code" means step 3 is still to do).
4. Pick a map under **Host a Match** and press **Host and Play**. A browser's first match downloads
   about 50 MB; friends join from the Matches list or the match's link.

---

## More

- [deployment.md](deployment.md): matches and their limits, access and passwords, file locations,
  resource requirements, reverse proxies
- [Compatibility](../README.md#compatibility): the Ignition versions, browsers and GPUs tested
- `/system/cstrike/licenses` on the gateway: the licenses of the module and what it includes, and
  the installed game code's (from its `licenses/` folder)
