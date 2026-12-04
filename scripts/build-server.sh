#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Build the match server the gateway runs: Xash3D FWGS's dedicated server and its filesystem
# library, and Counter-Strike's server game code (ReGameDLL_CS, as cs16-client carries it, with the
# game's own bots), for WASI (wasi-sdk), each a separate position-independent WebAssembly module
# (wasm-ld -shared). The gateway links them at run time (ignition-module/server: one memory and
# function table for all), as an operating system would. The game code stays a module of its own,
# loaded by the engine as on any system.
#
# server/wasi/ is the platform layer: the network, the console, library loading and the main loop
# go through the gateway (host imports).
#
# Output: server/build/: xash.so, filesystem_stdio.so, cs.so and the runtime libraries they import
# from (wasi-libc, libc++)
# Usage: scripts/build-server.sh            (Windows: run from Git Bash)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VENDOR="$ROOT/vendor"
F="$VENDOR/xash3d-fwgs-src"
CS16="$VENDOR/cs16-client-src"
R="$CS16/3rdparty/ReGameDLL_CS/regamedll"
SDK="$VENDOR/wasi-sdk-34.0-x86_64-windows"
OUT="$ROOT/server/build"
OBJ="$OUT/obj"
W="$ROOT/server/wasi"
[ -d "$SDK" ] || { echo "No wasi-sdk in vendor/: run scripts/get-toolchain.sh --wasi" >&2; exit 1; }
[ -d "$R" ] || { echo "No cs16-client in vendor/: run scripts/get-toolchain.sh" >&2; exit 1; }
mkdir -p "$OBJ"
FWGS="$F"
# shellcheck disable=SC1091
. "$ROOT/scripts/lib/engine-patches.sh"
apply_engine_patches
apply_game_patches

SYSROOT="$SDK/share/wasi-sysroot"
CC="$SDK/bin/clang.exe --target=wasm32-wasip1 --sysroot=$SYSROOT"
CXX="$SDK/bin/clang++.exe --target=wasm32-wasip1 --sysroot=$SYSROOT"
# -fvisibility=default: clang hides WebAssembly symbols by default, and the modules find each
# other's by name. The emulated POSIX bits wasi-libc offers (signals, mman, process clocks, getpid).
# -fno-inline-functions: large functions stay small enough for the JVM to compile them.
COMMON="-O2 -fno-inline-functions -g0 -fPIC -fvisibility=default -fno-exceptions
  -D_WASI_EMULATED_SIGNAL -D_WASI_EMULATED_MMAN -D_WASI_EMULATED_PROCESS_CLOCKS -D_WASI_EMULATED_GETPID
  -Wno-implicit-function-declaration -DALLOCA_H=<alloca.h> -DXASH_MINIZ=1 -DMINIZ_NO_ARCHIVE_APIS
  -D_GNU_SOURCE -DHAVE_STRCASECMP=1 -DHAVE_STRNCASECMP=1 -DHAVE_STRCASESTR=1 -DHAVE_STRCHRNUL=1
  -DHAVE_STRNLEN=1 -DHAVE_STRLCPY=1 -DHAVE_STRLCAT=1 -DHAVE_DUP=1 -DHAVE_TGMATH_H=1 -DHAVE_DIRENT_D_TYPE=1"
ENGINE_DEFS="-DXASH_DEDICATED=1 -DENGINE_DLL=1 -DXASH_HOSTED_LOOP=1
  -DXASH_BUILD_COMMIT=\"$(git -C "$F" rev-parse --short HEAD)\" -DXASH_BUILD_BRANCH=\"ignition\"
  -DXASH_BUILD_COMMIT_DATE=\"$(git -C "$F" log -1 --format=%cs)\" -DXASH_LOW_MEMORY=0"
ENGINE_INC="-I$W/include -I$F/engine -I$F/engine/common -I$F/engine/server -I$F/engine/client
  -I$F/engine/client/vgui -I$F/engine/common/soundlib -I$F/engine/common/imagelib -I$F/engine/platform
  -I$F/common -I$F/public -I$F/pm_shared -I$F/filesystem -I$F/3rdparty/library_suffix/include
  -I$F/3rdparty/miniz"

# The game code's version line (its CMake build generates this; the same fields here)
GEN="$OUT/gen"
mkdir -p "$GEN/version"
RSHA="$(git -C "$R/.." rev-parse --short=7 HEAD)"
APPV="$(printf '#ifndef __APPVERSION_H__\n#define __APPVERSION_H__\n#define APP_VERSION "%s"\n#define APP_COMMIT_DATE "%s"\n#define APP_COMMIT_TIME "%s"\n#define APP_COMMIT_SHA "%s"\n#define APP_COMMIT_URL "https://github.com/Vladislav4KZ/ReGameDLL_CS/commit/"\n#endif\n' \
  "$(sed -n 's/^#define VERSION_MAJOR[[:space:]]*//p' "$R/version/version.h").$(sed -n 's/^#define VERSION_MINOR[[:space:]]*//p' "$R/version/version.h").$(sed -n 's/^#define VERSION_MAINTENANCE[[:space:]]*//p' "$R/version/version.h")-ignition" \
  "$(git -C "$R/.." log -1 --format=%cd --date=format:'%b %d %Y')" "$(git -C "$R/.." log -1 --format=%cd --date=format:'%H:%M:%S')" "$RSHA")"
[ "$(cat "$GEN/version/appversion.h" 2>/dev/null)" = "$APPV" ] || echo "$APPV" > "$GEN/version/appversion.h"

# The game code (ReGameDLL_CS): the defines and warnings its CMake build sets for Linux; -frtti
# (one dynamic_cast); C++14. server/wasi/include gives it linux/limits.h (and an empty elf.h and
# link.h); WASI has no parent process (its debugger check reads /proc, which isn't there either).
GAME_FLAGS="-O2 -fno-inline-functions -g0 -fPIC -fvisibility=default -fvisibility-inlines-hidden -fno-exceptions -fno-builtin -std=c++14 -Dgetppid=getpid
  -D_WASI_EMULATED_SIGNAL -D_WASI_EMULATED_MMAN -D_WASI_EMULATED_PROCESS_CLOCKS -D_WASI_EMULATED_GETPID
  -w -U_FORTIFY_SOURCE -fno-strict-vtable-pointers -fno-sized-deallocation
  -DREGAMEDLL_FIXES -DREGAMEDLL_API -DREGAMEDLL_ADD -DUNICODE_FIXES -DBUILD_LATEST -DCLIENT_WEAPONS
  -DUSE_QSTRING -DNDEBUG -D_LINUX -DLINUX -D_GLIBCXX_USE_CXX11_ABI=0 -D_stricmp=strcasecmp
  -D_strnicmp=strncasecmp -D_strdup=strdup -D_unlink=unlink -D_snprintf=snprintf -D_vsnprintf=vsnprintf
  -D_write=write -D_close=close -D_access=access -D_vsnwprintf=vswprintf
  -I$W/include -I$GEN -I$R -I$R/engine -I$R/common -I$R/dlls -I$R/game_shared -I$R/pm_shared
  -I$R/regamedll -I$R/unittests -I$R/public -I$R/public/regamedll"

# Objects are rebuilt when their source changes, or all of the engine's or the game's when their
# flags do
STAMP="$(echo "$COMMON $ENGINE_DEFS $ENGINE_INC" | md5sum | cut -c1-12)"
[ "$(cat "$OBJ/flags" 2>/dev/null)" = "$STAMP" ] || { rm -f "$OBJ"/engine_*.o "$OBJ"/wasi_*.o "$OBJ"/fs_*.o; echo "$STAMP" > "$OBJ/flags"; }
GSTAMP="$(echo "$GAME_FLAGS" | md5sum | cut -c1-12)"
[ "$(cat "$OBJ/game-flags" 2>/dev/null)" = "$GSTAMP" ] || { rm -f "$OBJ"/game_*.o; echo "$GSTAMP" > "$OBJ/game-flags"; }

fail=0
compile() {   # compile OBJNAME SOURCE FLAGS...
  local o="$OBJ/$1" src="$2"; shift 2
  if [ ! -f "$o" ] || [ "$src" -nt "$o" ]; then
    case "$src" in *.cpp) $CXX "$@" -c "$src" -o "$o" 2> "$o.err" ;; *) $CC "$@" -c "$src" -o "$o" 2> "$o.err" ;; esac \
      || { fail=$((fail+1)); echo "FAILED $src"; grep -m 4 "error" "$o.err" | sed 's/^/    /'; rm -f "$o"; }
  fi
}

# Engine sources as engine/wscript lists them for a dedicated server on a POSIX system, without
# the POSIX system layer, terminal console, crash handlers and executable lookup (server/wasi has
# the gateway's versions)
cd "$F"
ENGINE_SRC="$(ls engine/common/*.c engine/common/imagelib/*.c engine/common/soundlib/*.c engine/server/*.c \
  engine/common/http/*.c public/*.c 3rdparty/miniz/miniz.c \
  engine/platform/posix/id_posix.c engine/platform/posix/lib_posix.c 3rdparty/library_suffix/src/library_suffix.c   | grep -v whereami.c)"
# The network sources' socket calls go to server/wasi/net_wasi.c
NET_SRC="engine/common/net_ws.c engine/common/http/net_http_tls.c engine/common/http/net_http_xash.c engine/common/xrcon.c"
FS_SRC="$(ls filesystem/*.c filesystem/*.cpp | grep -v android.c) public/crtlib.c public/xash3d_mathlib.c public/build.c 3rdparty/miniz/miniz.c
  3rdparty/library_suffix/src/library_suffix.c"

objs=()
for s in $ENGINE_SRC; do
  n="engine_${s//\//_}.o"
  case " $NET_SRC " in *" $s "*) extra="-include $W/net_redirect.h" ;; *) extra="" ;; esac
  compile "$n" "$s" $COMMON -std=gnu11 $ENGINE_DEFS $ENGINE_INC $extra; objs+=("$OBJ/$n")
done
for s in "$W"/*.c; do n="wasi_$(basename "$s").o"; compile "$n" "$s" $COMMON -std=gnu11 $ENGINE_DEFS $ENGINE_INC; objs+=("$OBJ/$n"); done
fsobjs=()
for s in $FS_SRC; do n="fs_${s//\//_}.o"; compile "$n" "$s" $COMMON $ENGINE_INC -DXASH_DEDICATED=1; fsobjs+=("$OBJ/$n"); done

# The game code's sources, as its CMakeLists.txt lists them for Linux (no unit tests, no Windows)
cd "$R"
GAME_SRC="$(grep -o '"[A-Za-z0-9_/+.-]*\.cpp"' CMakeLists.txt | tr -d '"' | grep -v 'unittests/\|assert_dialog\|platform_win32')"
gameobjs=()
for s in $GAME_SRC; do
  n="game_${s//\//_}.o"
  compile "$n" "$s" $GAME_FLAGS
  gameobjs+=("$OBJ/$n")
done
[ $fail -eq 0 ] || { echo "$fail files failed"; exit 1; }

# Shared modules; what they don't define (libc, each other, the gateway's imports) is imported.
# -Bsymbolic binds a module's references to its own definitions where the linker can. It can't for
# weak ones: an inline function the compiler didn't inline (-fno-inline-functions) stays an
# import of the module itself, each call a trip through the gateway's linker (an allocation, a
# lookup and an indirect call). In the game code that was 4135 of its 4220 imports, and bots spent
# most of a frame there; -fvisibility-inlines-hidden (GAME_FLAGS) keeps those calls direct.
LIB="$SYSROOT/lib/wasm32-wasip1"
LIBS="-L$LIB -lc -lwasi-emulated-signal -lwasi-emulated-mman -lwasi-emulated-process-clocks -lwasi-emulated-getpid"
CXXLIBS="-L$LIB/noeh -lc++ -lc++abi"   # without exceptions (the game code is built so too)
$CC -shared -Wl,--allow-undefined -Wl,-Bsymbolic -o "$OUT/xash.so" "${objs[@]}" $LIBS
$CC -shared -Wl,--allow-undefined -Wl,-Bsymbolic -o "$OUT/filesystem_stdio.so" "${fsobjs[@]}" $LIBS $CXXLIBS
# The game code goes to its own folder: the module doesn't carry it (scripts/lib/game-code.py)
mkdir -p "$OUT/gamecode"
$CXX -shared -Wl,--allow-undefined -Wl,-Bsymbolic -o "$OUT/gamecode/cs.so" "${gameobjs[@]}" $LIBS $CXXLIBS

# The runtime libraries the modules import from, beside them: the gateway loads the folder
RUNTIME="libc.so libwasi-emulated-signal.so libwasi-emulated-mman.so libwasi-emulated-process-clocks.so libwasi-emulated-getpid.so"
for l in $RUNTIME; do cp "$LIB/$l" "$OUT/"; done
cp "$LIB/noeh/libc++.so" "$LIB/noeh/libc++abi.so" "$OUT/"
rm -f "$OUT/hl.so" "$OUT/cs.so"   # an older build's game code, beside the engine's modules
for m in xash.so filesystem_stdio.so gamecode/cs.so; do echo "$m: $(stat -c %s "$OUT/$m") bytes"; done
(cd "$OUT" && python -I "$ROOT/scripts/lib/wasm-link-check.py" xash.so filesystem_stdio.so gamecode/cs.so $RUNTIME libc++.so libc++abi.so)

# The game code (build/gamecode/) and the module's list of it, once the client is built too
python -I "$ROOT/scripts/lib/game-code.py"
