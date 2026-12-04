#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# A map change inside a match on the gateway, in two headless Chromes. A gateway match stays on its
# map: at the time limit the game goes to intermission and starts the same map again (its
# mapcycle.txt holds that one map), and every browser has to reconnect, load the map and pick a team
# again. The host hosts with a short time limit, a guest joins by the match's link, both pick teams,
# both ride through the change (the map loaded a second time in each console), pick teams again
# and play on, then both Leave. The Matches and Players cards are saved at each step.
#
# Usage: spike/gateway/map-change-e2e.sh [BASE] [MAP] [MINUTES] [OUT]
#   BASE default http://127.0.0.1:18092/system/cstrike/ (the cstrike-test gateway), MAP de_dust2,
#   MINUTES the time limit (default 2), OUT spike/gateway/runs/map-change.
# Environment: as CsCheck (HL_CHROME_GPU=1, HL_WINDOW=W,H). Chrome picks its DevTools ports.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BASE="${1:-http://127.0.0.1:18092/system/cstrike/}"
MAP="${2:-de_dust2}"
MIN="${3:-2}"
OUT="${4:-$ROOT/spike/gateway/runs/map-change}"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_WINDOW="${HL_WINDOW:-1280,800}"
# The game changes the map once MIN minutes have passed since both teams had a player, after its
# intermission. Meanwhile each player steps back and forth every 15 s: the game kicks a player who
# stands still for two rounds (one-minute rounds here)
STEPS=$(( (MIN * 60 + 90) / 15 ))
walk() { for i in $(seq 1 "$STEPS"); do printf '%s ' key:w:200 wait:7 key:s:200 wait:7; done; }
rm -rf "$OUT"; mkdir -p "$OUT"
matches() { curl -s "${BASE}mp/matches"; }
ids() { matches | python -c "import json,sys; print(' '.join(m['id'] for m in json.load(sys.stdin).get('matches',[])))" 2>/dev/null; }
before=" $(ids) "   # matches already running (an earlier run's, until they end on their own)
record() { matches > "$OUT/$1.json"; curl -s "$BASE" | python -I "$ROOT/spike/gateway/matches-card.py" > "$OUT/$1.txt"; }
STATE="eval:JSON.stringify({map:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,phase:load.phase,where:document.getElementById('where').textContent,status:document.getElementById('status').textContent})"

# The host: a short time limit and short rounds, Host and Play, CT
java "$CHECK" "$CHROME" "$BASE" "$OUT/host" wait:4 \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('mpTime').value='$MIN';document.getElementById('mpRound').value='1';document.getElementById('mpName').value='Host1';document.getElementById('mpMap').value='$MAP';document.getElementById('mpHost').click();'clicked'" \
    wait:20 wait:25 "cmd:jointeam 2" wait:2 key:5:100 wait:8 shot:in-team "$STATE" \
    $(walk) wait:5 shot:after-change "$STATE" \
    "cmd:jointeam 2" wait:2 key:5:100 wait:8 shot:in-team-2 "$STATE" \
    wait:30 "eval:document.getElementById('btnLeave').click();'left'" wait:6 "eval:location.href" \
    > "$OUT/host.log" 2>&1 &
HOST=$!

id=""
for i in $(seq 1 120); do
    id=""
    for x in $(ids); do [[ "$before" == *" $x "* ]] || id="$x"; done
    [ -n "$id" ] && break
    sleep 1
done
echo "match: ${id:-none}"
[ -n "$id" ] || { wait $HOST; exit 1; }
record matches-0-created

# The guest: the link, a name, T; through the change; T again; the game's menu (Esc); Leave
sleep 20
java "$CHECK" "$CHROME" "${BASE}join?match=$id" "$OUT/guest" wait:4 \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('nameAsk').value='Guest2';document.getElementById('nameOk').click();'joined'" \
    wait:35 "cmd:jointeam 1" wait:2 key:5:100 wait:8 shot:in-team "$STATE" \
    $(walk) wait:5 shot:after-change "$STATE" \
    "cmd:jointeam 1" wait:2 key:5:100 wait:8 shot:in-team-2 "$STATE" \
    key:escape:100 wait:2 shot:menu key:escape:100 wait:1 \
    "eval:document.getElementById('btnLeave').click();'left'" wait:6 "eval:location.href" \
    > "$OUT/guest.log" 2>&1 &
GUEST=$!

sleep 70; record matches-1-both
wait $GUEST; sleep 2; record matches-2-guest-left
wait $HOST; sleep 2; record matches-3-host-left
for f in "$OUT"/matches-*.txt; do echo "$(basename "$f"): $(cat "$f")"; done
for who in host guest; do
    echo "--- $who"; grep -E 'eval JSON|EXCEPTION|TIMED' "$OUT/$who.log" | cut -c1-260
    echo "  'error loading dynamic library' lines: $(grep -c 'error loading dynamic library' "$OUT/$who/console.txt" 2>/dev/null)"
done
for who in host guest; do
    # The engine sets up its renderer once per map it loads: twice means it went through the change
    echo "--- $who: $(grep -c 'Setting up renderer' "$OUT/$who/console.txt" 2>/dev/null) map loads, kicks: $(grep -c -i 'kicked' "$OUT/$who/console.txt" 2>/dev/null)"
done
