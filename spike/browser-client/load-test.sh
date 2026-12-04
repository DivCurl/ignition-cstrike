#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Multiplayer load test: N headless browsers (tools/CsCheck.java) join one match on a gateway and
# keep moving, turning and firing; the match's frame times and traffic are sampled from
# mp/matches every 10 s. Each browser is a full client (its own GPU or SwiftShader rendering), so
# this machine's load is the browsers', not the gateway's: read the gateway's numbers.
#
# Usage: spike/browser-client/load-test.sh GATEWAY_URL [PLAYERS] [SECONDS] [MAP]
#   e.g. spike/browser-client/load-test.sh http://127.0.0.1:18092 6 90 de_dust2 (the default map)
#   Two at once: HL_TAG=b (another output folder; each browser's DevTools port is a free one of
#   Chrome's choosing, or HL_CDP_BASE+N when set)
#   Console commands for each browser first: HL_CMDS="cl_updaterate 60; cl_cmdrate 60"
#   Internet-like links: HL_LAG=RTT[,JITTER[,SPIKES[,SPIKEMS]]] (the play page's lag=, e.g. 150,30,5,400);
#   HL_DIRECT=1 keeps player 1 on the direct link, as the others' baseline. Each browser's last line
#   has the engine's prediction corrections and interpolation clamps (match.net)
#   Under the test bed: CS_TESTBED=average (or low, full) runs every browser through it, at the
#   profile's viewport rather than 800x600; hold the gateway to the profile as well with
#   scripts/setup-ignition-container.sh --profile (docs/building.md, "Testing on an average machine")
# Output: runs/load-N/ (each browser's console and a screenshot, samples.txt)
set -u
cd "$(dirname "$0")"
GW="$1"; N="${2:-6}"; SECS="${3:-90}"; MAP="${4:-de_dust2}"
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/load-$N${HL_TAG:+-$HL_TAG}"
rm -rf "$OUT"; mkdir -p "$OUT"
JAR="$OUT/cookies.txt"
C="curl -s -c $JAR -b $JAR"

$C -o /dev/null "$GW/system/cstrike/"
ID=""
for i in $(seq 1 60); do
  R=$($C -H "Origin: $GW" -d "map=$MAP&maxPlayers=16&fragLimit=0&timeLimit=0" "$GW/system/cstrike/mp/create")
  ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
  [ -n "$ID" ] && break
  sleep 1
done
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
echo "match $ID on $MAP, $N players for $SECS s${HL_LAG:+, lag=$HL_LAG}${CS_TESTBED:+, test bed $CS_TESTBED}"

for p in $(seq 1 "$N"); do
  # each a little different: turning left or right, now and then jumping; the teams alternate
  # (Terrorists 1, Counter-Terrorists 2), each with the class menu's auto-select (5)
  turn=$([ $((p % 2)) -eq 0 ] && echo "+left" || echo "+right")
  lag="${HL_LAG:-}"
  [ "${HL_DIRECT:-}" = 1 ] && [ "$p" = 1 ] && lag=""
  # DevTools ports: each browser a free one of Chrome's choosing, unless HL_CDP_BASE fixes them
  env ${HL_CDP_BASE:+HL_CDP_PORT=$((${HL_CDP_BASE:-0} + p))} HL_WINDOW=800,600 java tools/CsCheck.java "$CHROME" \
    "$GW/system/cstrike/" "$OUT/p$p" wait:1 "eval:localStorage.setItem('cs.matchName','Bot$p'),'named'" \
    "go:/system/cstrike/play?match=$ID&named=1${lag:+&lag=$lag}" wait:25 \
    "cmd:jointeam $((p % 2 + 1))" wait:2 key:5:100 wait:3 \
    "cmd:${HL_CMDS:+$HL_CMDS; }cl_yawspeed $((40 + p * 10)); +forward; +attack; $turn" wait:$((SECS / 2)) "cmd:+jump" wait:1 "cmd:-jump" \
    wait:$((SECS / 2)) "cmd:+showscores" wait:1 shot:end \
    "eval:JSON.stringify({p:$p,fps:Math.round(hl.fps),stalls:Module.csdiag?Module.csdiag.stalls.count:-1,closed:match.closed,match:summary().match,fpsSummary:summary().fps})" > "$OUT/p$p.log" 2>&1 &
  sleep 2
done

for t in $(seq 10 10 $((SECS + 30))); do
  sleep 10
  $C "$GW/system/cstrike/mp/matches" | python -I -c "
import sys, json
d = json.load(sys.stdin)
for m in d['matches']:
    if m['id'] == '$ID':
        up = sum(l['bytesUp'] for l in m['links']); down = sum(l['bytesDown'] for l in m['links'])
        print('$t s: players %d, frame %.2f ms avg, %.2f max, CPU %.0f%%, garbage %.1f MB/s, %d MB; up %d KB, down %d KB; JVM GCs %s, %s ms' % (m['players'], m['frameMs'], m['frameMaxMs'], m['cpuPercent'], m.get('allocMBps', -1), m['memoryMB'], up >> 10, down >> 10, d.get('gcCount', '?'), d.get('gcMs', '?')))
" | tee -a "$OUT/samples.txt"
done
wait
grep -h "eval" "$OUT"/p*.log | sed 's/.*= //'
$C -H "Origin: $GW" -d "id=$ID" "$GW/system/cstrike/mp/end" > /dev/null
