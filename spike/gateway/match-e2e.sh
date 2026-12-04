#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# A match through the gateway's pages, end to end, in two headless Chromes: the host opens the
# start page, picks a map and clicks Host and Play; once the match is listed, a guest opens its
# shared link (join?match=ID), gives a name and joins. Both pick a team and a class, play a while,
# and the script records the Matches list (mp/matches, and the start page's Matches and Players
# cards: teams and score from the match's log); then the guest and the host click Leave, and the
# list is recorded again.
#
# Usage: spike/gateway/match-e2e.sh [BASE] [MAP] [OUT]
#   BASE default http://127.0.0.1:18092/system/cstrike/ (the cstrike-test gateway), MAP de_dust2,
#   OUT spike/gateway/runs/e2e. Tabs: window.open is stubbed out, so each game plays in the start
#   page's own tab (the pages' fallback when a browser blocks the game's tab) and the driver keeps it.
# Environment: as CsCheck (HL_CHROME_GPU=1, HL_WINDOW=W,H). Chrome picks its DevTools ports.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BASE="${1:-http://127.0.0.1:18092/system/cstrike/}"
MAP="${2:-de_dust2}"
OUT="${3:-$ROOT/spike/gateway/runs/e2e}"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_WINDOW="${HL_WINDOW:-1280,800}"
rm -rf "$OUT"; mkdir -p "$OUT"
matches() { curl -s "${BASE}mp/matches"; }
# mp/matches as NAME.json, the start page's cards as NAME.txt
record() { matches > "$OUT/$1.json"; curl -s "$BASE" | python -I "$ROOT/spike/gateway/matches-card.py" > "$OUT/$1.txt"; }

# The host: Host and Play from the start page (the map picked, a name typed), then the team menu
# (2: Counter-Terrorists) and the class menu (5: auto-select), then Leave after the guest has gone
java "$CHECK" "$CHROME" "$BASE" "$OUT/host" wait:4 shot:start \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('mpName').value='Host1';document.getElementById('mpMap').value='$MAP';document.getElementById('mpHost').click();'clicked'" \
    wait:20 shot:after-host "eval:location.href" \
    wait:30 shot:connected "cmd:jointeam 2" wait:2 key:5:100 wait:8 shot:in-team \
    wait:60 shot:playing "eval:document.getElementById('where').textContent+' | '+document.getElementById('status').textContent" \
    wait:25 "eval:document.getElementById('btnLeave').click();'left'" wait:6 shot:left "eval:location.href" \
    > "$OUT/host.log" 2>&1 &
HOST=$!

# The match's id, once the host has made it
id=""
for i in $(seq 1 120); do
    id=$(matches | python -c "import json,sys; m=json.load(sys.stdin).get('matches',[]); print(m[0]['id'] if m else '')" 2>/dev/null)
    [ -n "$id" ] && break
    sleep 1
done
echo "match: ${id:-none}"
[ -n "$id" ] || { wait $HOST; exit 1; }
record matches-0-created

# The guest: the shared link, the name dialog, then T (1) and auto-select (5), and Leave
sleep 20
java "$CHECK" "$CHROME" "${BASE}join?match=$id" "$OUT/guest" wait:4 shot:link \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('nameAsk').value='Guest2';document.getElementById('nameOk').click();'joined'" \
    wait:5 "eval:location.href" \
    wait:30 shot:connected "cmd:jointeam 1" wait:2 key:5:100 wait:8 shot:in-team \
    wait:30 shot:playing key:escape:100 wait:2 shot:menu key:escape:100 wait:1 \
    "eval:document.getElementById('btnLeave').click();'left'" wait:6 shot:left "eval:location.href" \
    > "$OUT/guest.log" 2>&1 &
GUEST=$!

# The Matches list while both play, after the guest leaves, after the host leaves
sleep 65; record matches-1-both
wait $GUEST; sleep 3; record matches-2-guest-left
wait $HOST; sleep 3; record matches-3-host-left
for f in "$OUT"/matches-*.txt; do echo "$(basename "$f"): $(cat "$f")"; done
