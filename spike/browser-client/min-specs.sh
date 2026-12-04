#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The recommended minimum specs' measurement: one player's browser under a test bed profile
# (CS_TESTBED: the integrated GPU, the CPU throttle, the profile's screen at 60 Hz) plays a match on
# a gateway held to a profile, moving, turning and firing, and its frame rate is measured over a
# window once it's in the game (each second's rate, sampled in the page). The other side of the match runs at full speed on this machine's
# GPU (so it never shares the integrated GPU with the measured player): one opponent in a browser
# (1v1), or the game's bots (bots N, filling the match to N + 1 players).
#
# Usage: spike/browser-client/min-specs.sh GATEWAY_URL PROFILE SCENARIO [SECONDS] [MAP]
#   PROFILE  the measured browser's test bed profile: low, average or full
#   SCENARIO 1v1, or botsN (bots9: nine bots, a 10-player match)
#   SECONDS  the measured window (default 60), after 30 s in the game
#   e.g. spike/browser-client/min-specs.sh http://127.0.0.1:18141 low bots9
# Output: runs/specs-PROFILE-SCENARIO/ (each browser's log, console and screenshots); the last line
# is the measured player's JSON: fps over the window (avg, p5, min), stalls, the match's frames
set -u
cd "$(dirname "$0")"
GW="$1"; PROF="$2"; SCEN="$3"; SECS="${4:-60}"; MAP="${5:-de_dust2}"
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/specs-$PROF-$SCEN"
rm -rf "$OUT"; mkdir -p "$OUT"
JAR="$OUT/cookies.txt"
C="curl -s -c $JAR -b $JAR"
BOTS=0
case "$SCEN" in
  1v1) ;;
  bots[0-9]*) BOTS="${SCEN#bots}" ;;
  *) echo "scenario: 1v1 or botsN"; exit 1 ;;
esac

$C -o /dev/null "$GW/system/cstrike/"
R=$($C -H "Origin: $GW" -d "map=$MAP&maxPlayers=16&timeLimit=0&bots=$BOTS&botDifficulty=1" "$GW/system/cstrike/mp/create")
ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
echo "match $ID on $MAP: $SCEN, the player under profile $PROF, ${SECS} s measured"

STAY=$((30 + SECS + 20))
if [ "$SCEN" = 1v1 ]; then
  # The opponent: full speed, the RTX GPU, Terrorists, moving and firing
  HL_CHROME_GPU=1 HL_WINDOW=1280,720 java tools/CsCheck.java "$CHROME" "$GW/system/cstrike/" "$OUT/opponent" wait:1 \
    "eval:localStorage.setItem('cs.matchName','Opponent'),'named'" "go:/system/cstrike/play?match=$ID&named=1" wait:25 \
    "cmd:jointeam 1" wait:2 key:5:100 wait:3 "cmd:cl_yawspeed 50; +forward; +attack; +left" wait:$((STAY + 30)) \
    > "$OUT/opponent.log" 2>&1 &
  sleep 3
fi

# The measured player: Counter-Terrorists, the same moves; fps:N measures the window
CS_TESTBED="$PROF" java tools/CsCheck.java "$CHROME" "$GW/system/cstrike/" "$OUT/player" wait:1 \
  "eval:localStorage.setItem('cs.matchName','Player'),'named'" "go:/system/cstrike/play?match=$ID&named=1" wait:25 \
  "cmd:jointeam 2" wait:2 key:5:100 wait:3 "cmd:cl_yawspeed 60; +forward; +attack; +right" wait:30 \
  "eval:window.__s0=Module.csdiag?Module.csdiag.stalls.count:-1" \
  "eval:(()=>{const s=[],f0=hl.frames,t0=performance.now();const i=setInterval(()=>{s.push(hl.fps);if(s.length>=$SECS){clearInterval(i);const q=[...s].sort((x,y)=>x-y);window.__fps=JSON.stringify({seconds:s.length,avg:+((hl.frames-f0)*1000/(performance.now()-t0)).toFixed(1),p5:+q[Math.floor(q.length*.05)].toFixed(1),min:+q[0].toFixed(1)})}},1000);return 'measuring'})()" \
  wait:$((SECS + 3)) "eval:'FPS '+window.__fps" shot:end bed \
  "eval:JSON.stringify({profile:'$PROF',scenario:'$SCEN',stalls:Module.csdiag?Module.csdiag.stalls.count-window.__s0:-1,closed:match.closed,size:[innerWidth,innerHeight],fpsSession:summary().fps,rtt:summary().match.rtt})" \
  > "$OUT/player.log" 2>&1
wait
$C "$GW/system/cstrike/mp/matches" | python -I -c "
import sys, json
for m in json.load(sys.stdin)['matches']:
    if m['id'] == '$ID':
        print('match: players %d, frame %.2f ms avg, %.2f max, CPU %.0f%%, stalls %d' % (m['players'], m['frameMs'], m['frameMaxMs'], m['cpuPercent'], m['stalls']))
" | tee "$OUT/match.txt"
$C -H "Origin: $GW" -d "id=$ID" "$GW/system/cstrike/mp/end" > /dev/null
grep -h "= FPS \|\] bed \|testbed" "$OUT/player.log" | sed 's/.*= FPS /fps over the window: /' | cut -c1-400
grep -h "eval JSON" "$OUT/player.log" | sed 's/.*= //'
