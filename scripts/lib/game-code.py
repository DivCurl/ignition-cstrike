# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
"""Assembles the game code: Counter-Strike's game libraries, which the module doesn't carry (they're
built from code under Valve's Half Life 1 SDK License, which doesn't mix with the GPL engine in one
package). It isn't released: whoever installs the module builds it from this repository's source
and copies it to user-lib/cstrike/gamecode/ on their gateway.

  build/gamecode/              the folder the gateway uses (user-lib/cstrike/gamecode/)
      client_emscripten_wasm32.wasm   from client/build/gamecode/ (scripts/build-client.sh)
      menu_emscripten_wasm32.wasm     the same (the menu compiles the SDK's common/interface.cpp)
      cs.so                           from server/build/gamecode/ (scripts/build-server.sh)
      gamecode.properties             the list below, so a module built elsewhere can check it
      README.txt, licenses/           from gamecode/ in this repository
  build/gamecode.properties    the module's list of those libraries (size and SHA-256 each) and
                               of the source they were built from (source=, a SHA-256 over the
                               files that decide them: SOURCE), packaged into gateway.jar. The
                               module uses installed game code that matches the list, or that was
                               built from the same source (two machines' builds differ in bytes)

Both build scripts run this at their end; it does nothing until both builds are there.

Usage: python -I scripts/lib/game-code.py
"""
import hashlib, os, re, shutil, sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
PARTS = {   # file -> the build folder it comes from
    "client_emscripten_wasm32.wasm": os.path.join(ROOT, "client", "build", "gamecode"),
    "menu_emscripten_wasm32.wasm": os.path.join(ROOT, "client", "build", "gamecode"),
    "cs.so": os.path.join(ROOT, "server", "build", "gamecode"),
}
SRC = os.path.join(ROOT, "gamecode")
OUT = os.path.join(ROOT, "build", "gamecode")
LIST = os.path.join(ROOT, "build", "gamecode.properties")
# What decides the game code and how it links with the engine: the pinned upstream commits and
# toolchain (get-toolchain.sh), the patches, the WASI shims and the build scripts
SOURCE = ["engine/patches", "server/wasi", "scripts/get-toolchain.sh", "scripts/build-client.sh",
          "scripts/build-server.sh", "scripts/lib/engine-patches.sh", "scripts/lib/wasm-imports.py"]


def source_hash():
    files = []
    for s in SOURCE:
        p = os.path.join(ROOT, *s.split("/"))
        if os.path.isdir(p):
            for d, _, names in os.walk(p):
                files += [os.path.relpath(os.path.join(d, n), ROOT).replace(os.sep, "/") for n in names]
        elif os.path.isfile(p):
            files.append(s)
        else:
            sys.exit("game code: " + s + " is missing")
    h = hashlib.sha256()
    for f in sorted(files):
        # Line ends as Git stores them, so a Windows checkout's hash is a Linux one's
        body = open(os.path.join(ROOT, f), "rb").read().replace(b"\r\n", b"\n")
        h.update(f.encode() + b"\0" + body + b"\0")
    return h.hexdigest()


missing = [f for f, d in PARTS.items() if not os.path.isfile(os.path.join(d, f))]
if missing:
    print("game code: not assembled yet (no " + ", ".join(missing) + "; build-client.sh and build-server.sh make them)")
    sys.exit(0)
lic = os.path.join(SRC, "licenses")
if not os.path.isdir(lic) or not os.listdir(lic):
    sys.exit("game code: no license texts in gamecode/licenses/ (python -I scripts/lib/collect-licenses.py)")

version = re.search(r"<version>([^<]+)</version>", open(os.path.join(ROOT, "ignition-module", "module.xml"), encoding="utf-8").read()).group(1)
release = ".".join(version.split(".")[:3])

shutil.rmtree(OUT, ignore_errors=True)
os.makedirs(os.path.join(OUT, "licenses"))
lines = []
for f, d in PARTS.items():
    shutil.copyfile(os.path.join(d, f), os.path.join(OUT, f))
    b = open(os.path.join(OUT, f), "rb").read()
    lines.append(f"{f}={len(b)} {hashlib.sha256(b).hexdigest()}")
for f in sorted(os.listdir(lic)):
    shutil.copyfile(os.path.join(lic, f), os.path.join(OUT, "licenses", f))
lines.append("source=" + source_hash())
listing = ("# The game code this module's engine was built with (scripts/lib/game-code.py): file=size sha256,\n"
           "# and source=, the hash of the source it was built from\n" + "\n".join(lines) + "\n")
open(os.path.join(OUT, "gamecode.properties"), "w", encoding="utf-8", newline="\n").write(listing)
readme = open(os.path.join(SRC, "README.txt"), encoding="utf-8").read().replace("@VERSION@", release)
open(os.path.join(OUT, "README.txt"), "w", encoding="utf-8", newline="\r\n").write(readme)
open(LIST, "w", encoding="utf-8", newline="\n").write(listing)
size = sum(os.path.getsize(os.path.join(OUT, f)) for f in PARTS)
print(f"game code: build/gamecode/ ({len(PARTS)} libraries, {size / 1e6:.1f} MB) and build/gamecode.properties")
