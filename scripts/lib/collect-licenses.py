# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
"""Collect the license texts of everything the browser client and the multiplayer server are built
from (vendor/ trees at their pinned versions) into ignition-module/gateway/src/main/resources/licenses/, served by the module at
/system/cstrike/licenses. The game code's texts (cs16-client, ReGameDLL_CS, the menu and what's built
into them) go to gamecode/licenses/ instead, into the game code (scripts/lib/game-code.py):
the module doesn't carry the game code. Run after scripts/get-toolchain.sh and scripts/build-client.sh (SDL's
text is in Emscripten's port cache, vendor/em-cache); rerun when a pinned version changes.

The folder ends up holding exactly what this script writes and the texts kept by hand (KEPT): any
other file there is removed, so the module never serves a text for something it doesn't carry.
The licenses page lists the same files (Pages.LICENSES), and the gateway's test fails when one is
missing or unlisted.

Usage: python -I scripts/lib/collect-licenses.py
Environment: EMSDK, the Emscripten SDK the client was built with (default vendor/emsdk), as
build-client.sh.
"""
import glob, os, re, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
V = os.path.join(ROOT, "vendor")
OUT = os.path.join(ROOT, "ignition-module", "gateway", "src", "main", "resources", "licenses")
GAME_OUT = os.path.join(ROOT, "gamecode", "licenses")
FWGS = os.path.join(V, "xash3d-fwgs-src")
T = os.path.join(FWGS, "3rdparty")
CS16 = os.path.join(V, "cs16-client-src")
MAINUI = os.path.join(CS16, "3rdparty", "mainui_cpp")
REGAMEDLL = os.path.join(CS16, "3rdparty", "ReGameDLL_CS")
EM = os.path.join(os.environ.get("EMSDK") or os.path.join(V, "emsdk"), "upstream", "emscripten")
# Kept by hand: none is in a vendor tree (Chicory and ASM come from Maven; wasi-sdk's release has
# no license texts)
KEPT = {"chicory.txt", "asm.txt", "wasi-libc.txt"}

for need in (FWGS, CS16, EM):
    if not os.path.isdir(need):
        sys.exit("Missing " + need + ": run scripts/get-toolchain.sh (or set EMSDK)")

written = set()
game_written = set()


def read(*p):
    return open(os.path.join(*p), encoding="utf-8", errors="replace").read().strip().replace("\r\n", "\n") + "\n"


def write(name, text, game=False):
    out = GAME_OUT if game else OUT
    os.makedirs(out, exist_ok=True)
    open(os.path.join(out, name), "w", encoding="utf-8", newline="\n").write(text)
    (game_written if game else written).add(name)
    print(f"{'gamecode/licenses/' if game else ''}{name}: {len(text)} chars")


def section(title, body):
    return "\n" + "=" * 78 + "\n" + title + "\n" + "=" * 78 + "\n\n" + body


def gpl2():
    """GPL v2's text, from mbedtls's dual-license file (mainui_cpp ships none)."""
    t = read(T, "mbedtls", "mbedtls", "LICENSE")
    i = t.index("GNU GENERAL PUBLIC LICENSE")
    j = t.find("END OF TERMS AND CONDITIONS", i)
    return t[i:j + len("END OF TERMS AND CONDITIONS")] + "\n"


write("xash3d-fwgs.txt",
      "Xash3D FWGS (https://github.com/FWGS/xash3d-fwgs): the engine of the browser client, and of the\n"
      "multiplayer server on the gateway (its dedicated server, built for WASI).\n"
      "Copyright (C) 2007-2026 Uncle Mike and Xash3D FWGS contributors.\n\n"
      "Licensed under the GNU General Public License, version 3 or (at your option) any later\n"
      "version: the same text as this project's LICENSE (/system/cstrike/licenses/LICENSE).\n"
      "Built from the pinned commit with this project's patches (engine/patches/).\n\n"
      "Valve's material in the engine: it includes the Half-Life SDK's interface headers (common/,\n"
      "engine/ and pm_shared/ in its tree), which carry Valve's copyright notice, and parts of its model\n"
      "code (ref/gl/gl_studio.c, ref/gl/gl_alias.c, ref/soft/r_studio.c, engine/common/mod_studio.c)\n"
      "are adapted from the SDK's StudioModelRenderer.cpp, Valve's comments included. Xash3D FWGS publishes all of it under the\n"
      "GPL; Valve hasn't said whether it agrees. This project uses it as the engine comes, for\n"
      "personal, non-commercial use only.\n")
# cs16-client's LICENSE holds both of its licenses, each under its own heading: the GPL v2 or later
# with Flying With Gauss's exception, and Valve's Half Life 1 SDK License for the code that comes
# from the SDK
write("cs16-client.txt",
      "cs16-client (https://github.com/FWGS/cs16-client): Counter-Strike's client game code,\n"
      "client_emscripten_wasm32.wasm. Its own code is licensed under the GNU General Public License,\n"
      "version 2 or (at your option) any later version, with the exception below (the GPL v2 text\n"
      "is in gpl-2.0.txt); the parts that come from Valve's Half Life 1 SDK are under the Half Life 1\n"
      "SDK License, also below. cs16-client's LICENSE file, as published:\n\n"
      + read(CS16, "LICENSE"), game=True)
write("regamedll.txt",
      "ReGameDLL_CS (https://github.com/rehlds/ReGameDLL_CS), as cs16-client carries it (from the\n"
      "fork https://github.com/Vladislav4KZ/ReGameDLL_CS): Counter-Strike's server game code and the\n"
      "game's own bots, cs.so (the match server's). It's reverse-engineered from Counter-Strike, which\n"
      "Valve built on the Half-Life SDK, so much of it is the SDK's code. Most of its source files carry the GNU General Public License, version 2 or\n"
      "(at your option) any later version, in their headers, with an exception for linking with\n"
      "Valve's engine and games (the GPL v2 text is in gpl-2.0.txt); some carry Valve's notice (the\n"
      "Half-Life SDK's, and Source's public/tier0/). Its LICENSE file, as published (its\n"
      "LICENSE-TRANSITION.md records the move from GPL v3 to MIT in 2025):\n\n"
      + read(REGAMEDLL, "LICENSE"), game=True)
write("gpl-2.0.txt", "The GNU General Public License, version 2 (cs16-client's license).\n\n" + gpl2(), game=True)
stb = read(MAINUI, "font", "stb_truetype.h")
m = re.search(r"This software is available under 2 licenses.*?SOFTWARE\.\s*-{10,}.*?SOFTWARE\.", stb, re.S)
if not m:
    sys.exit("stb_truetype.h: license block not found")
write("third-party.txt",
      "Libraries built into the game code.\n"
      + section("MiniUTL (https://github.com/FWGS/MiniUTL, in the client and the menu; BSD 3-Clause)",
                read(MAINUI, "miniutl", "LICENSE"))
      + section("stb_truetype (in the menu; MIT or public domain)", m.group(0) + "\n")
      + section("LLVM's libc++ and compiler-rt (compiled into the libraries; Apache License 2.0 with LLVM Exceptions)",
                read(EM, "system", "lib", "libcxx", "LICENSE.TXT")), game=True)
write("mainui.txt",
      "mainui_cpp (https://github.com/FWGS/mainui_cpp), as cs16-client carries it: the game's menu,\n"
      "with the team and buy menus, menu_emscripten_wasm32.wasm. Most of its sources are licensed\n"
      "under the GNU General Public License, version 3 or (at your option) any later version, the\n"
      "rest under version 2 or any later version (see each file's header; parts are id Software's\n"
      "code). It's built with the Half-Life SDK's common/interface.cpp and the SDK's headers, which\n"
      "carry Valve's notice and are under the Half Life 1 SDK License (cs16-client.txt), so it's part\n"
      "of the game code. Version 3's text is in the module (/system/cstrike/licenses/LICENSE), version\n"
      "2's in gpl-2.0.txt. Libraries built into it: MiniUTL and stb_truetype (third-party.txt).\n", game=True)
write("emscripten.txt", "Emscripten (https://emscripten.org), the browser client's toolchain and runtime.\n\n" + read(EM, "LICENSE"))
sdls = sorted(glob.glob(os.path.join(V, "em-cache", "ports", "sdl2", "SDL-*", "LICENSE.txt")))
if not sdls:
    sys.exit("No SDL 2 port in vendor/em-cache: run scripts/build-client.sh first")
sdl = sdls[-1]
write("sdl2.txt", "SDL 2 (Emscripten's port, " + os.path.basename(os.path.dirname(sdl)) + ").\n\n" + read(sdl))
write("musl.txt", "musl libc, Emscripten's C library.\n\n" + read(EM, "system", "lib", "libc", "musl", "COPYRIGHT"))
write("llvm-runtime.txt",
      "LLVM's libc++, libc++abi and compiler-rt: the C++ and compiler runtime Emscripten compiles into the\n"
      "client's modules, and libc++ and libc++abi from wasi-sdk 34 in the multiplayer server's (Apache\n"
      "License 2.0 with LLVM Exceptions). libc++'s text; libc++abi's and compiler-rt's carry the same license.\n\n" + read(EM, "system", "lib", "libcxx", "LICENSE.TXT"))

parts = [
    ("Opus", ("opus", "opus", "COPYING")), ("Ogg", ("libogg", "libogg", "COPYING")),
    ("Vorbis", ("vorbis", "vorbis-src", "COPYING")), ("opusfile", ("opusfile", "opusfile", "COPYING")),
    ("bzip2", ("bzip2", "bzip2", "COPYING")), ("mpg123 (GNU Lesser General Public License 2.1)", ("mpg123", "mpg123", "COPYING")),
    ("Mbed TLS (Apache License 2.0; the file also holds GPL v2 as its alternative)", ("mbedtls", "mbedtls", "LICENSE")),
    ("MultiEmulator", ("MultiEmulator", "LICENSE")),
]
text = ("Libraries compiled into the engine. Xash3D FWGS's bundled dependencies, at the versions its\n"
        "pinned commit uses: all of them in the browser client's engine; miniz, library_suffix and\n"
        "ipv6text in the multiplayer server's too. (The menu's libraries are with the game code's texts.)\n")
for title, p in parts:
    text += section(title, read(T, *p))
# miniz.c carries two notices: the MIT License over the whole (RAD Game Tools, Valve and Rich
# Geldreich), and the public domain dedication of its original parts
miniz = read(T, "miniz", "miniz.c")
mit = re.search(r"Copyright 2013-2014 RAD Game Tools.*?THE SOFTWARE\.", miniz, re.S)
pd = re.search(r"This is free and unencumbered software.*?<http://unlicense.org/>", miniz, re.S)
if not mit or not pd:
    sys.exit("miniz.c: license blocks not found")
text += section("miniz (MIT; its original parts also public domain)",
                re.sub(r"(?m)^ \* ?", "", mit.group(0)) + "\n\n" + re.sub(r"(?m)^  ", "", pd.group(0)) + "\n")
ls = read(T, "library_suffix", "src", "library_suffix.c")
m = re.search(r"This is free and unencumbered software.*?(?:<https?://unlicense.org/?>|\*/)", ls, re.S)
if not m:
    sys.exit("library_suffix.c: license block not found")
text += section("library_suffix (public domain)", m.group(0).rstrip("*/").strip() + "\n")
# Two files in the engine's own tree that carry no license file there: the texts as published
# upstream (GameNetworkingSockets' LICENSE; whereami's LICENSE.MIT)
text += section("ipv6text (engine/common/ipv6text.c, from Valve's GameNetworkingSockets; BSD 3-Clause)", """\
Copyright (c) 2018, Valve Corporation
All rights reserved.

Redistribution and use in source and binary forms, with or without modification,
are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice,
this list of conditions and the following disclaimer in the documentation and/or
other materials provided with the distribution.

3. Neither the name of the copyright holder nor the names of its contributors
may be used to endorse or promote products derived from this software without
specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
(INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
""")
text += section("whereami (engine/common/whereami.c; MIT, or WTFPL v2)", """\
Copyright Gregory Pakosz

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
""")
write("third-party.txt", text)

# Nothing else: a text left from an earlier build (a component no longer built in) is removed
for name in sorted(os.listdir(OUT)):
    if name not in written and name not in KEPT:
        os.remove(os.path.join(OUT, name))
        print(f"{name}: removed (not written by this script, nor kept by hand)")
for name in sorted(os.listdir(GAME_OUT)):
    if name not in game_written:
        os.remove(os.path.join(GAME_OUT, name))
        print(f"gamecode/licenses/{name}: removed (not written by this script)")
for name in sorted(KEPT):
    if not os.path.isfile(os.path.join(OUT, name)):
        sys.exit(f"{name} is missing: it is kept by hand (see the comment on KEPT)")
