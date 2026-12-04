#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Let the engine say what each map needs, and make the bots' navigation files. For every map in
# the test data, a fresh page starts it (+map) and:
#   1. saves the game files the engine opened up to the client being in the level (loader.js
#      hl.openedList(): the map, its textures, and everything the server precached, sounds included);
#   2. adds ten bots and joins the counter-terrorists (bots wait for a player on a team; a listen
#      server needs +maxplayers for room), which makes the game generate the map's navigation file
#      (none ships with the game), and copies it out of the page;
#   3. watches the bots play for a while and saves the files opened by then (radio, footsteps,
#      shells, anything loaded on first use).
# Also a "core" run: the files opened from start to the main menu.
#
# Usage: spike/browser-client/analyze-maps.sh [--port N] [--navs DIR] [--play S] [--load-only] [parallel] [map ...]
#   default port 18145, navs into assets/cstrike-navs/, 45 s of play, 4 at a time, every map in the data;
#   --load-only redoes step 1 alone (and the core run), keeping the navs and opened-play.json
# Needs: serve.py on 127.0.0.1:PORT with the test site staged and the all-maps data zip:
#   spike/browser-client/stage.sh
#   python -I spike/browser-client/make-test-data.py assets/cstrike-data client/build/cs16/extras.pk3 \
#     spike/browser-client/build/site/cstrike-all.zip <every map>
# Output: spike/browser-client/runs/maps/MAP/ (opened-load.json, opened-play.json, MAP.nav,
# console.txt, play.png), runs/maps/core/opened.json, and DIR/MAP.nav.
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
CHROME="C:/Program Files/Google/Chrome/Application/chrome.exe"
PORT=18145
NAVS="$ROOT/assets/cstrike-navs"
PLAY=45
LOAD_ONLY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --port) PORT="$2"; shift 2 ;;
    --navs) NAVS="$2"; shift 2 ;;
    --play) PLAY="$2"; shift 2 ;;
    --load-only) LOAD_ONLY=true; shift ;;
    *) break ;;
  esac
done
PAR="${1:-4}"; shift || true
MAPS=("$@")
if [ ${#MAPS[@]} -eq 0 ]; then
  mapfile -t MAPS < <(python -I -c "
import zipfile,sys
z=zipfile.ZipFile(sys.argv[1])
print('\n'.join(sorted({n[len('cstrike/maps/'):-4] for n in z.namelist() if n.startswith('cstrike/maps/') and n.endswith('.bsp') and n.count('/')==2})))" "$HERE/build/site/cstrike-all.zip" | tr -d '\r')
fi
echo "${#MAPS[@]} maps, $PAR at a time, gateway 127.0.0.1:$PORT, navs into $NAVS"
mkdir -p "$HERE/runs/maps" "$NAVS"
BASEURL="http://127.0.0.1:$PORT/index.html?data=cstrike-all"

run_core() {
  local out="$HERE/runs/maps/core"
  rm -rf "$out"
  HL_CHROME_GPU=1 HL_WINDOW=1280,720 timeout 300 java "$HERE/tools/CsCheck.java" "$CHROME" \
    "$BASEURL&player=analysis-core-0000&args=-dev%201" "$out" \
    "until:Time to first frame|ABORT:120" wait:8 "evalsave:opened.json:hl.openedList()" shot:menu > "$out.log" 2>&1
  echo "core: $(python -I -c "import json,sys;print(len(json.load(open(sys.argv[1]))))" "$out/opened.json" 2>/dev/null || echo FAILED) files"
}

run_map() {
  local map="$1" slot="$2" out="$HERE/runs/maps/$1"
  rm -rf "$out"
  # Nav generation takes a while on the big maps; 15 minutes is far more than any needed here
  HL_CHROME_GPU=1 HL_WINDOW=1280,720 HL_CALL_TIMEOUT=60 timeout 1200 \
    java "$HERE/tools/CsCheck.java" "$CHROME" \
    "$BASEURL&player=analysis-$(printf %04d "$slot")&args=-dev%201%20%2Bmaxplayers%2016%20%2Bmap%20$map" "$out" \
    "until:client connected|ABORT|EXCEPTION RuntimeError:240" wait:3 "evalsave:opened-load.json:hl.openedList()" \
    "cmd:bot_join_after_player 0" "eval:hl.navT0=performance.now()" "cmd:bot_quota 10" "cmd:jointeam 2" wait:2 key:5:100 \
    "until:Navigation file .* saved|ABORT:900" "eval:Math.round(performance.now()-hl.navT0)" \
    "save:/rwdir/cstrike/maps/$map.nav:$map.nav" \
    "wait:$PLAY" shot:play "evalsave:opened-play.json:hl.openedList()" > "$out.log" 2>&1
  local n=$(python -I -c "import json,sys;print(len(json.load(open(sys.argv[1]))))" "$out/opened-play.json" 2>/dev/null || echo 0)
  local ms=$(grep -o 'eval Math.round(performance.now()-hl.navT0) = [0-9]*' "$out.log" | grep -o '[0-9]*$')
  if [ -s "$out/$map.nav" ]; then
    cp "$out/$map.nav" "$NAVS/$map.nav"
    echo "$map: $n files, nav $(stat -c %s "$out/$map.nav") bytes in ${ms:-?} ms"
  else
    echo "$map: $n files, NO NAV (see $out.log)"
  fi
}

run_load() {
  local map="$1" slot="$2" out="$HERE/runs/maps/$1"
  rm -rf "$out/load"
  HL_CHROME_GPU=1 HL_WINDOW=1280,720 HL_CALL_TIMEOUT=60 timeout 300 \
    java "$HERE/tools/CsCheck.java" "$CHROME" \
    "$BASEURL&player=analysis-$(printf %04d "$slot")&args=-dev%201%20%2Bmaxplayers%2016%20%2Bmap%20$map" "$out/load" \
    "until:client connected|ABORT|EXCEPTION RuntimeError:240" wait:3 "evalsave:opened-load.json:hl.openedList()" > "$out/load.log" 2>&1
  if [ -s "$out/load/opened-load.json" ]; then
    cp "$out/load/opened-load.json" "$out/opened-load.json"
    echo "$map: $(python -I -c "import json,sys;print(len(json.load(open(sys.argv[1]))))" "$out/opened-load.json") files at load"
  else
    echo "$map: FAILED (see $out/load.log)"
  fi
}

run_core
i=0
for map in "${MAPS[@]}"; do
  if $LOAD_ONLY; then run_load "$map" $((i % PAR)) &
  else run_map "$map" $((i % PAR)) &
  fi
  i=$((i + 1))
  if [ $((i % PAR)) -eq 0 ]; then wait; fi
done
wait
