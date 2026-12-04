#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# What a stalled internet link does to a match: N headless browsers (CsCheck) join one match
# through stall-proxy.py, which freezes each match socket both ways on a schedule (TCP holds the
# bytes, as a real stalled line does, so the gateway's send queue fills). Each browser's last line
# says how its page ended (still playing, reconnected, "Connection lost", "Game closed") and its
# match numbers; the proxy's log has each socket's stalls and closes.
#
# Usage: spike/netstall/stall-test.sh GATEWAY_PORT [PLAYERS] [SECONDS] [SCHEDULE] [ONLY]
#   e.g. spike/netstall/stall-test.sh 18092 2 180 40:12,100:25
#   SCHEDULE and ONLY as stall-proxy.py's. The proxy listens on 18143.
# Output: runs/<tag>/ (proxy.log, each browser's log and console)
set -u
cd "$(dirname "$0")"
GWPORT="$1"; N="${2:-2}"; SECS="${3:-180}"; SCHED="${4:-40:12,100:25}"; ONLY="${5:-1}"
PORT=18143
GW="http://127.0.0.1:$PORT"
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/stall-$N-${SCHED//[:,]/_}${HL_TAG:+-$HL_TAG}"
rm -rf "$OUT"; mkdir -p "$OUT"
python -I stall-proxy.py "$PORT" "$GWPORT" "$SCHED" "$ONLY" > "$OUT/proxy.log" 2>&1 &
PROXY=$!
trap 'kill $PROXY 2>/dev/null' EXIT
sleep 1

JAR="$OUT/cookies.txt"
C="curl -s -c $JAR -b $JAR"
$C -o /dev/null "$GW/system/cstrike/"
R=$($C -H "Origin: $GW" -d "map=de_dust2&maxPlayers=16&fragLimit=0&timeLimit=0" "$GW/system/cstrike/mp/create")
ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
echo "match $ID, $N players for $SECS s through the proxy, stalls $SCHED"

END='JSON.stringify({p:P,clientState:Module._Host_EmscriptenClientState(),inLevel:!!match.inLevel,phase:load.phase,ended:load.endedTitle||null,quit:!!hl.quit,closed:match.closed,errors:report.errors,match:summary().match})'
for p in $(seq 1 "$N"); do
  turn=$([ $((p % 2)) -eq 0 ] && echo "+left" || echo "+right")
  HL_WINDOW=800,600 java ../browser-client/tools/CsCheck.java "$CHROME" \
    "$GW/system/cstrike/" "$OUT/p$p" wait:1 "eval:localStorage.setItem('cs.matchName','Stall$p'),'named'" \
    "go:/system/cstrike/play?match=$ID&named=1" wait:25 \
    "cmd:jointeam $((p % 2 + 1))" wait:2 key:5:100 wait:3 \
    "cmd:cl_yawspeed $((40 + p * 10)); +forward; +attack; $turn" wait:"$SECS" \
    "eval:${END//P/$p}" > "$OUT/p$p.log" 2>&1 &
  sleep 2
done
wait $(jobs -p | grep -v "^$PROXY$") 2>/dev/null
for p in $(seq 1 "$N"); do echo "p$p: $(grep -o ' = {"p":.*' "$OUT/p$p.log" | tail -1 | cut -c4-)"; done
echo "--- proxy"; cat "$OUT/proxy.log"
