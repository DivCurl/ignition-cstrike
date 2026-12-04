# Credits

[← Back to the README](README.md)

Every component built into the module or into its game code, with its license. The module's
license texts are in the module and served at `/system/cstrike/licenses`; the game code's are in
its `licenses/` folder (`gamecode/licenses/` here), which the licenses page also lists once it's
installed.

- [This project](#this-project)
- [In the module](#in-the-module)
- [In the game code](#in-the-game-code)
- [Not in the module](#not-in-the-module)
- [Tools](#tools)
- [Artwork](#artwork)
- [Game data](#game-data)

---

## This project

Ignition Counter-Strike, by Mike Dillmann (DivCurl): GNU General Public License, version 3 or
later ([LICENSE](LICENSE)), with an additional permission (GPLv3 section 7,
[LICENSE-EXCEPTION](LICENSE-EXCEPTION)) to link or combine it with game libraries built from the
Half-Life 1 SDK or code derived from it; the GPL applies in all respects to everything else. The
permission covers the gateway module (but the Chicory classes it carries changed, which keep
Chicory's license), the pages and their scripts, the match server's platform layer
(`server/wasi/`), the scripts in `scripts/`, and the author's own changes in the engine patches
(`engine/patches/`) to Xash3D FWGS and mainui_cpp. The author's own changes in the patches to
cs16-client's and ReGameDLL_CS's files are under the MIT License instead (its text is in
LICENSE-EXCEPTION), so they can go wherever those files go. The third-party code the patches change
keeps its own license (below).

Counter-Strike's game code isn't part of the module, and it isn't released: each gateway's admin
builds it from this source and installs it beside the game data ([In the game code](#in-the-game-code)).

---

## In the module

The browser client, and the match server the gateway runs:

| Component | What | License |
|---|---|---|
| [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs) | The engine: the browser client's, and the match server's dedicated server (pinned commit, our patches) | GPL v3 or later. It also holds Valve's material: the Half-Life SDK interface headers it compiles (33 files in `common/`, `engine/` and `pm_shared/`) carry Valve's SDK notice, and parts of its model code (`ref/gl/gl_studio.c`, `ref/gl/gl_alias.c`, `ref/soft/r_studio.c`, `engine/common/mod_studio.c`) are adapted from the SDK's `StudioModelRenderer.cpp`, Valve's comments included. Xash3D FWGS publishes it all under the GPL; Valve hasn't said whether it agrees |
| [Opus](https://opus-codec.org), [Ogg](https://xiph.org/ogg/), [Vorbis](https://xiph.org/vorbis/), [opusfile](https://github.com/xiph/opusfile) | Audio codecs in the engine | BSD 3-Clause |
| [mpg123](https://mpg123.org) | MP3 decoding | GNU LGPL 2.1 |
| [bzip2](https://sourceware.org/bzip2/) | Compression in the engine | bzip2 license (BSD-style) |
| [Mbed TLS](https://www.trustedfirmware.org/projects/mbed-tls/) | TLS in the engine | Apache License 2.0 |
| [miniz](https://github.com/richgel999/miniz) | Zip reading | MIT (its original parts also public domain) |
| library_suffix | Build helpers | Public domain (Unlicense) |
| [MultiEmulator](https://github.com/FWGS/MultiEmulator) | In the engine's protocol code | MIT |
| ipv6text, from Valve's [GameNetworkingSockets](https://github.com/ValveSoftware/GameNetworkingSockets) | IPv6 address text in the engine | BSD 3-Clause |
| [whereami](https://github.com/gpakosz/whereami) | The engine's own path | MIT or WTFPL v2 |
| [SDL 2](https://libsdl.org) | Emscripten's port: window, input, sound | zlib |
| [Emscripten](https://emscripten.org) | Toolchain and the JavaScript runtime | MIT / University of Illinois |
| [musl](https://musl.libc.org) | Emscripten's C library | MIT |
| [LLVM libc++, libc++abi, compiler-rt](https://llvm.org) | The C++ and compiler runtime | Apache License 2.0 with LLVM Exceptions |
| [Chicory](https://github.com/dylibso/chicory) | The WebAssembly runtime the match server runs on in the gateway (three classes changed, see the files) | Apache License 2.0 |
| [ASM](https://asm.ow2.io) 9.9.1 | The bytecode library Chicory's compiler uses, inside gateway.jar (relocated to `com.cstrike.shaded.asm`) | BSD 3-Clause |
| [wasi-libc](https://github.com/WebAssembly/wasi-libc) (wasi-sdk 34) | The match server's C library | MIT (one of three); parts BSD 2-/3-Clause, CC0 |

The versions are the ones `scripts/get-toolchain.sh` pins (Xash3D FWGS `5d406526`, cs16-client
`4120cba6`, Emscripten 7.0.1) with the submodules those commits name. `scripts/lib/collect-licenses.py`
writes the texts from those trees, and the build fails if a text the licenses page lists is
missing. The bots' personalities (`BotProfile.db`) are this project's own.

---

## In the game code

Counter-Strike's game libraries and the menu, built here from source (`build/gamecode/`) and
installed in `user-lib/cstrike/gamecode/` on the gateway, with their license texts in its
`licenses/` folder. They aren't released:

| Component | What | License |
|---|---|---|
| [cs16-client](https://github.com/FWGS/cs16-client) | Counter-Strike's client game code (`client_emscripten_wasm32.wasm`, run in each player's browser) | GPL v2 or later with a linking exception; the parts that come from the Half-Life SDK (120 of its files in `cl_dll/` and `dlls/` carry Valve's notice) under Valve's Half Life 1 SDK License |
| [ReGameDLL_CS](https://github.com/rehlds/ReGameDLL_CS), from the [Vladislav4KZ fork](https://github.com/Vladislav4KZ/ReGameDLL_CS) cs16-client pins | Counter-Strike's server game code and the game's own bots (`cs.so`, the match server's): reverse-engineered from Counter-Strike, which Valve built on the Half-Life SDK, so much of it is the SDK's code (about 60 of its game files share the SDK's comments) | Its LICENSE says MIT (GPL v3 until July 2025), but 226 of its source files carry GPL v2-or-later headers with an exception for linking with Valve's engine and games, and 13 carry Valve's notice (the Half-Life SDK's, and Source's `public/tier0/`) |
| [mainui_cpp](https://github.com/FWGS/mainui_cpp), as cs16-client carries it | The game's menu, with the team and buy menus (`menu_emscripten_wasm32.wasm`; parts are id Software's code). It's game code because it compiles the Half-Life SDK's `common/interface.cpp` and headers | GPL v3 or later (93 files), parts GPL v2 or later (51); the SDK parts under Valve's notice |
| [MiniUTL](https://github.com/FWGS/MiniUTL), as cs16-client and mainui_cpp carry it | Containers and string tools in the client and the menu | BSD 3-Clause |
| [stb_truetype](https://github.com/nothings/stb) | Font rendering in the menu | MIT or public domain |
| [LLVM libc++, compiler-rt](https://llvm.org) | Compiled into the libraries | Apache License 2.0 with LLVM Exceptions |

The game code is kept apart from the module because it's built from code under Valve's Half Life 1
SDK License, and Valve has said that license and the GPL "are not compatible in terms of
licensing" ([Valve's notice of 2025-10-17](https://github.com/github/dmca/blob/master/2025/10/2025-10-17-valve.md)). The two are
combined only on the gateway of the admin who builds and installs both. Valve's license allows its
code to be used and shared only for free, for non-commercial enhancements to Valve's products, so
the game code is for personal, non-commercial use only, and it isn't passed on. Its `licenses/`
folder carries Valve's license as cs16-client publishes it.

---

## Not in the module

In the upstream trees but not built or shipped:

| Component | Why not | License |
|---|---|---|
| [YaPB](https://github.com/yapb/yapb) | cs16-client's bots: configured, not built (the game's own bots are used) | Unlicense |
| cs16-client's extras (`3rdparty/cs16client-extras`, packed as `extras.pk3`) | The bots' profiles and chatter (Turtle Rock Studios' files), maps, menu images, sounds, touch layouts: packed by configure, never served (the module has its own `BotProfile.db`), and left out of the release's source zip | Not stated separately |
| ReGameDLL_CS's `regamedll/extra` | Test maps, tools and bot files: not built, and left out of the release's source zip | Not stated separately |
| strlcpy and strlcat (cs16-client's `public/`, from OpenBSD) | The C libraries have their own, so the client's build leaves them out | ISC |
| ReGameDLL_CS's browser build (`cs_emscripten_wasm32`) | Built for the engine's export list, used in neither the module nor the game code: a browser always joins a match on the gateway | As ReGameDLL_CS, above |

---

## Tools

Built with Emscripten (above), [CMake](https://cmake.org) and [Ninja](https://ninja-build.org)
(cs16-client), [wasi-sdk](https://github.com/WebAssembly/wasi-sdk) 34 (the match server's modules),
Maven, JUnit and the Ignition SDK; tested with Docker images of Ignition, headless Chrome and
nginx. None of these tools are shipped.

---

## Artwork

| Artwork | Where | Rights |
|---|---|---|
| The pages' emblem (`static/cstrike-emblem.png`, 220 px, and `cstrike-emblem-44.png`) | The start page's header, the play bar, the tab icon | A crosshair drawn for this project (its source is `media/emblem.svg`), GNU GPL v3 or later like the rest of it. No Valve artwork is used on the pages |

---

## Game data

None is included. Each gateway uses its owner's copy of Counter-Strike; the module turns it into
packs for that gateway's browsers.
