#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# A real player keeps a match past the 10-minute idle check: headless Chrome hosts a match from the
# start page with two bots, joins a team and stays 11.5 minutes (stepping every minute, or the
# game kicks it as idle); the match must still be running,
# with the player linked (the idle check counts players in the game, not open sockets:
# limits-check.sh --idle-only shows a socket that never joins doesn't keep one).
#
# Usage: spike/metrics/stay-check.sh [BASE] [OUT]
#   BASE default http://127.0.0.1:18144/system/cstrike/, OUT spike/metrics/runs/stay.
# Environment: as CsCheck (HL_CHROME_GPU=1 by default here). Chrome picks its DevTools ports.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && (pwd -W 2>/dev/null || pwd))"
BASE="${1:-http://127.0.0.1:18144/system/cstrike/}"
OUT="${2:-$ROOT/spike/metrics/runs/stay}"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
rm -rf "$OUT"; mkdir -p "$OUT"
NOTNOW="document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
STATE="JSON.stringify({map:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,phase:load.phase})"
MATCHES="fetch('/system/cstrike/mp/matches').then(r=>r.json()).then(j=>JSON.stringify(j.matches.map(m=>({id:m.id,players:m.players,ended:m.ended}))))"
HL_CHROME_GPU="${HL_CHROME_GPU:-1}" java "$ROOT/spike/browser-client/tools/CsCheck.java" "$CHROME" "$BASE" "$OUT" wait:4 \
    "eval:$NOTNOW;document.getElementById('mpName').value='Stayer';document.getElementById('mpMap').value='de_dust2';const b=document.getElementById('mpBots');if(b)b.value='2';document.getElementById('mpHost').click();'hosted'" \
    wait:40 "cmd:jointeam 2" wait:2 key:5:100 wait:10 "eval:$STATE" shot:joined \
    $(for i in $(seq 1 11); do echo wait:58 key:w:400 key:s:400; done) "eval:$STATE" "eval:$MATCHES" shot:stayed \
    "eval:document.getElementById('btnLeave').click();'left'" wait:4 > "$OUT/stay.log" 2>&1
grep -E '"map"|"id"|hosted|left' "$OUT/stay.log" | tail -5
if grep -q '"players":[1-9]' "$OUT/stay.log" && ! grep -q '"ended":true' "$OUT/stay.log"; then
    echo "  ok   the match kept running with its player after 11.5 minutes"
    exit 0
fi
echo "  FAIL the match didn't keep its player"
exit 1
