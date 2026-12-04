#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# What the players see as a match's first round starts: a 1-on-1 through the pages (as
# match-e2e.sh), the host on CT first, then the guest on T, each with a screenshot a second from
# its class pick on (Game Commencing, the round restart, the freeze time's countdown), and each
# step's wall-clock time (eval:Date.now()) to line the two up. With BOTS=N (4, 6 ...) the host's
# match is filled with bots to N players and no guest joins (a player against bots).
#
# One run per gateway at a time: the guest joins the match that wasn't there before the host made
# it, so two runs at once can send both guests to one match and leave the other host alone.
#
# Usage: spike/gateway/round-start.sh [BASE] [OUT]
#   BASE default http://127.0.0.1:18092/system/cstrike/, OUT spike/gateway/runs/round-start.
# Environment: as CsCheck (HL_CHROME_GPU=1, HL_WINDOW=W,H); BOTS (default 0: no bots); SHOTS, the host's
# seconds of screenshots (default 100); GUEST_SHOTS (default 45); PRE, a console command both run once
# connected (e.g. "s_show 1": the sounds playing, the radio's among them, listed on the screen).
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
BASE="${1:-http://127.0.0.1:18092/system/cstrike/}"
OUT="${2:-$ROOT/spike/gateway/runs/round-start}"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
BOTS="${BOTS:-0}"
SHOTS="${SHOTS:-100}"
GUEST_SHOTS="${GUEST_SHOTS:-45}"
PRE="${PRE:-echo round-start}"
export HL_WINDOW="${HL_WINDOW:-1280,800}"
rm -rf "$OUT"; mkdir -p "$OUT"
matches() { curl -s "${BASE}mp/matches"; }
# N seconds of screenshots, PREFIX-SSS, each with the time
shots() { for i in $(seq -f "%03g" 0 "$2"); do printf 'wait:1 shot:%s-%s eval:Date.now() ' "$1" "$i"; done; }

OLD=$(matches | python -c "import json,sys; print(' '.join(m['id'] for m in json.load(sys.stdin).get('matches',[])))" 2>/dev/null)
BOTSET="document.getElementById('mpBotFill').value='$BOTS';document.getElementById('mpBotFill').dispatchEvent(new Event('change'));"
java "$CHECK" "$CHROME" "$BASE" "$OUT/host" wait:4 \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('mpName').value='Host1';document.getElementById('mpMap').value='de_dust2';${BOTSET}document.getElementById('mpHost').click();'clicked'" \
    wait:20 shot:after-host wait:30 shot:connected "cmd:$PRE" "eval:Date.now()" "cmd:jointeam 2" wait:2 shot:class-menu key:5:100 "eval:Date.now()" \
    $(shots h "$SHOTS") log:80 \
    > "$OUT/host.log" 2>&1 &
HOST=$!

if [ "$BOTS" = 0 ]; then
    id=""
    for i in $(seq 1 120); do
        id=$(matches | python -c "import json,sys; m=[x['id'] for x in json.load(sys.stdin).get('matches',[]) if x['id'] not in sys.argv[1].split()]; print(m[0] if m else '')" "$OLD" 2>/dev/null)
        [ -n "$id" ] && break
        sleep 1
    done
    echo "match: ${id:-none}"
    [ -n "$id" ] || { wait $HOST; exit 1; }
    sleep 20
    java "$CHECK" "$CHROME" "${BASE}join?match=$id" "$OUT/guest" wait:4 \
        "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('nameAsk').value='Guest2';document.getElementById('nameOk').click();'joined'" \
        wait:35 shot:connected "cmd:$PRE" "eval:Date.now()" "cmd:jointeam 1" wait:2 shot:class-menu key:5:100 "eval:Date.now()" \
        $(shots g "$GUEST_SHOTS") log:80 \
        > "$OUT/guest.log" 2>&1 &
    GUEST=$!
    wait $GUEST
fi
wait $HOST
echo "done: $OUT"
