#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Build the browser client with Emscripten: Xash3D FWGS (engine, menu, filesystem, renderers) and
# cs16-client (Counter-Strike's client library, its server library from ReGameDLL_CS and its menu),
# each a separate WebAssembly module, into client/build/engine and client/build/cs16. Applies
# engine/patches/ to the vendor trees first (scripts/get-toolchain.sh fetches them).
#
# Usage: scripts/build-client.sh            (Windows: run from Git Bash)
# Environment: EMSDK, an Emscripten SDK 7.0.1 to use instead of vendor/emsdk. Its compiled system
#   libraries are kept in vendor/em-cache either way, so another SDK's own cache is never written.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/vendor"
FWGS="$VENDOR/xash3d-fwgs-src"
CS16="$VENDOR/cs16-client-src"
OUT="$ROOT/client/build"

# shellcheck disable=SC1091
. "$ROOT/scripts/lib/engine-patches.sh"
apply_engine_patches
apply_game_patches

EMSDK_DIR="${EMSDK:-$VENDOR/emsdk}"
# shellcheck disable=SC1091
source "$EMSDK_DIR/emsdk_env.sh" > /dev/null 2>&1
# after emsdk_env.sh, which clears it
mkdir -p "$VENDOR/em-cache"
EM_CACHE="$(cd "$VENDOR/em-cache" && pwd -W 2>/dev/null || pwd)"
export EM_CACHE
# CMake and Ninja for cs16-client (get-toolchain.sh puts them in vendor/buildtools)
for d in "$VENDOR/buildtools/Scripts" "$VENDOR/buildtools/bin"; do [ -d "$d" ] && PATH="$d:$PATH"; done
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    # Waf on Windows can't run the extensionless tool names: give it the .exe paths
    E="$(cygpath -w "$EMSDK_DIR/upstream/emscripten")"
    export CC="$E\\emcc.exe" CXX="$E\\em++.exe" AR="$E\\emar.exe" STRIP="$E\\emstrip.exe"
    OUTW="$(cygpath -m "$OUT")"
    TOOLCHAIN="$(cygpath -m "$EMSDK_DIR/upstream/emscripten/cmake/Modules/Platform/Emscripten.cmake")" ;;
  *) OUTW="$OUT"; TOOLCHAIN="$EMSDK_DIR/upstream/emscripten/cmake/Modules/Platform/Emscripten.cmake" ;;
esac

# MAX_WEBGL_VERSION=2 allows WebGL 2 (the renderer asks for it with -gles3); FULL_ES3 emulates
# client-side vertex and index arrays, which WebGL lacks (some of the renderer's drawElements pass
# indices in memory; without it those draws fail with GL_INVALID_OPERATION and geometry is missing);
# --profiling-funcs keeps function names in stack traces (error reports and the stall diagnostics)
export LINKFLAGS="-sMAX_WEBGL_VERSION=2 -sFULL_ES3=1 --profiling-funcs"

mkdir -p "$OUT"
# configure and build in one Waf run each: Waf compares the source path's spelling with the one
# recorded at configure time, and Git Bash and Windows spell drive letters differently
build_engine() {
  (cd "$FWGS" && python waf configure --emscripten -T release \
      --disable-gl --enable-gles3compat --enable-soft --enable-bundled-deps --enable-stbtt \
      --out="$OUTW/engine" > "$OUT/engine-configure.log" 2>&1 \
    && python waf build -j"$(nproc)" > "$OUT/engine-build.log" 2>&1) \
    || { echo "engine build failed: see $OUT/engine-configure.log and engine-build.log" >&2; exit 1; }
}
# Pass 1: the engine exports everything (MAIN_MODULE=1)
unset XASH_EM_MAIN_LINKFLAGS
build_engine
echo "engine:$(ls -1 "$OUT"/engine/engine/xash.wasm "$OUT"/engine/ref/*/*.wasm "$OUT"/engine/3rdparty/mainui/*.wasm "$OUT"/engine/filesystem/*.wasm | wc -l) modules"

# cs16-client with its own CMake and Emscripten's toolchain file: the client (cl_dll), the server
# (ReGameDLL_CS) and the menu (mainui_cpp, which holds the team and buy menus), each a side module
# (-sSIDE_MODULE=1, position-independent). YaPB is configured with the rest but not built: the
# server's own bots are used. Configure runs once (it downloads YaPB's waypoint files and packs
# cs16-client's extras.pk3); delete client/build/cs16 to configure again.
if [ ! -f "$OUT/cs16/CMakeCache.txt" ]; then
  cmake -S "$CS16" -B "$OUTW/cs16" -G Ninja -Wno-deprecated \
      -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_POSITION_INDEPENDENT_CODE=ON "-DCMAKE_SHARED_LINKER_FLAGS=-sSIDE_MODULE=1 -Wl,-Bsymbolic --profiling-funcs" \
      -DMAINUI_USE_STB=ON -DPython_EXECUTABLE="$(command -v python)" \
      > "$OUT/cs16-configure.log" 2>&1 \
    || { echo "cs16-client configure failed: see $OUT/cs16-configure.log" >&2; exit 1; }
fi
cmake --build "$OUTW/cs16" --target client regamedll menu > "$OUT/cs16-build.log" 2>&1 \
  || { echo "cs16-client build failed: see $OUT/cs16-build.log" >&2; exit 1; }
CS_CLIENT="$OUT/cs16/cl_dll/client_emscripten_wasm32.so"
CS_SERVER="$OUT/cs16/3rdparty/ReGameDLL_CS/regamedll/cs_emscripten_wasm32.so"
CS_MENU="$OUT/cs16/3rdparty/mainui_cpp/menu_emscripten_wasm32.so"
echo "cs16-client: $(ls -1 "$CS_CLIENT" "$CS_SERVER" "$CS_MENU" | wc -l) modules"

# Pass 2: relink the engine exporting only what the side modules import (MAIN_MODULE=2), plus main
# Cbuf_AddText (the page runs console commands: host_writeconfig for settings sync) and
# Host_EmscriptenMapName, Host_EmscriptenInGame and Host_EmscriptenWantsMouse (patch 05: the map
# being played, whether the player is in it and whether the game wants the mouse, for the page) and
# Host_EmscriptenNetStat (patch 11: prediction corrections and interpolation clamps) and
# Host_EmscriptenDrops (patch 29: drops the player didn't choose). exit and
# __assert_fail are JavaScript library functions the side modules import, kept explicitly. Undefined
# exports only warn: configure's small test programs are linked with the same flags.
SIDE="$OUT/engine/ref/gl/libref_gles3compat.wasm $OUT/engine/ref/soft/libref_soft.wasm
  $OUT/engine/3rdparty/mainui/libmenu.wasm $OUT/engine/filesystem/filesystem_stdio.wasm
  $CS_CLIENT $CS_SERVER $CS_MENU"
# shellcheck disable=SC2086
{ echo _main; echo _Cbuf_AddText; echo _Host_EmscriptenMapName; echo _Host_EmscriptenInGame; echo _Host_EmscriptenWantsMouse; echo _Host_EmscriptenNetStat; echo _Host_EmscriptenDrops; echo _Host_EmscriptenClientState; echo _Host_EmscriptenResponse; python -I "$ROOT/scripts/lib/wasm-imports.py" --exports "$OUT/engine/engine/xash.wasm" $SIDE; } > "$OUT/engine-exports.txt"
EXPORTS="$(cd "$OUT" && pwd -W 2>/dev/null || pwd)/engine-exports.txt"
# csdiag.js (stalls and diagnostics) and cspace.js (the frame rate cap) go inside the engine's
# script: they need the main loop's hooks and timing (emscripten_set_main_loop_timing, kept explicitly)
WEBSRC="$(cd "$ROOT/client/web" && pwd -W 2>/dev/null || pwd)"
PREJS="--pre-js $WEBSRC/csdiag.js --pre-js $WEBSRC/cspace.js"
export XASH_EM_MAIN_LINKFLAGS="$PREJS -Wno-error=undefined -sMAIN_MODULE=2 -sEXPORTED_FUNCTIONS=@$EXPORTS -sDEFAULT_LIBRARY_FUNCS_TO_INCLUDE=[__assert_fail,exit,emscripten_set_main_loop_timing] -sEXPORTED_RUNTIME_METHODS=[FS,ENV,stringToNewUTF8,UTF8ToString]"
build_engine
echo "engine relinked with $(wc -l < "$OUT/engine-exports.txt") exports for the side modules"

# The web client the module serves (client/build/web/, packaged into gateway.jar): the play page
# and its script, the engine and its modules, and build.json (the files' sizes: the page's
# progress total, and a build id). The game's modules keep their library names, with .wasm.
# The game code goes to client/build/gamecode/ instead: the module doesn't carry it
# (scripts/lib/game-code.py). That's the client and the menu, which compiles the Half-Life SDK's
# common/interface.cpp. ReGameDLL's browser build (cs_emscripten_wasm32) is built for the engine's
# exports but not served: a browser only ever joins a match on the gateway
WEB="$OUT/web"
rm -rf "$WEB"
mkdir -p "$WEB"
cp "$ROOT/client/web/play.html" "$ROOT/client/web/play.js" "$ROOT/client/web/packs.js" "$WEB/"
cp "$OUT/engine/engine/xash.js" "$OUT/engine/engine/xash.wasm" "$WEB/"
cp "$OUT/engine/filesystem/filesystem_stdio.wasm" "$OUT/engine/ref/gl/libref_gles3compat.wasm" "$WEB/"   # libref_soft: built, not served (fails in the browser)
rm -rf "$OUT/gamecode"
mkdir -p "$OUT/gamecode"
cp "$CS_CLIENT" "$OUT/gamecode/client_emscripten_wasm32.wasm"
cp "$CS_MENU" "$OUT/gamecode/menu_emscripten_wasm32.wasm"
python -I - "$WEB" "$OUT/gamecode" <<'PY'
import json, os, sys, time
web, game = sys.argv[1], sys.argv[2]
files = {f: os.path.getsize(os.path.join(d, f)) for d in (web, game) for f in sorted(os.listdir(d)) if f.endswith(".wasm")}
json.dump({"build": time.strftime("%Y%m%d%H%M%S"), "files": files}, open(os.path.join(web, "build.json"), "w"))
print(f"web client: {len(files)} modules, {sum(files.values()) / 1e6:.1f} MB")
PY

# The game code (build/gamecode/) and the module's list of it, once the server is built too
python -I "$ROOT/scripts/lib/game-code.py"
