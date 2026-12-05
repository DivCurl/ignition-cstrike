#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The burn-in test: a long match as players play it, to find what a short test can't (memory that
# grows, frames that slow, a browser that tires, a gateway that leaks). A few headless browsers in
# one match with the game's bots filling it, so there's fighting: each player plays twitch.js
# (strafes, jumps, aim flicks, fire bursts, weapon switches) and burnin-player.js (buys at each
# round's start, picks its team again after a change of map), dies and respawns with the rounds,
# over a rotation of maps. Player 1 runs on the test bed's average machine (BED) and the rest on
# this machine's GPU as load, as latency-test.sh does.
#
# Measured every 30 s: inside each page (burnin-sampler.js: the game's frame times, long tasks, the
# JavaScript heap, the game's memory, the page's elements, storage, the match's numbers), each
# browser's processes from outside (burnin-procs.ps1: CPU, working set, private memory by process
# type), the machine's CPUs and GPU, and the gateway's container. burnin-summary.py sums it up.
#
# Usage: spike/netstall/burnin.sh GATEWAY MINUTES
#   Environment: PLAYERS (4), BED (average; empty: every player on this machine's GPU), BOTS (12:
#   the count bots fill the match to), MAXPLAYERS (14), MAP (de_dust2), ROTATION (de_inferno,
#   cs_office,de_nuke), MAPMIN (15: minutes a map), ROUNDMIN (2: minutes a round), LAG1 (player 1's
#   lag=, default 40,5), LAGN (the others', default 70,10,0.5,150), EXTRA_Q (more of the play
#   page's URL), PLAYPW_FILE, HL_TAG, LOAD_FPS (60), JOINWAIT (30)
# Output: runs/burn-<tag>/ (each browser's log and console, its samples in pN/samples.json; the machine, process and
# gateway samples; the gateway's log for the match)
set -u
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}"   # the load players draw on the RTX 5090, never SwiftShader (the test bed player has its own GPU)
cd "$(dirname "$0")"
GWARG="$1"; MINUTES="$2"
SECS=$((MINUTES * 60))
N=${PLAYERS:-4}
case "$GWARG" in http://*|https://*) GW="${GWARG%/}" ;; *:*) GW="http://${GWARG%:80}" ;; *) GW="http://127.0.0.1:$GWARG" ;; esac
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/burn-${HL_TAG:-run}"
rm -rf "$OUT"
mkdir -p "$OUT"
flat() {   # a script as one line (no comments) for an eval step
  sed -e 's|^[[:space:]]*//.*$||' -e 's|[[:space:]]//[[:space:]].*$||' "$1" | tr '\n' ' '
}
TWITCH=$(flat twitch.js)
SAMPLER=$(flat burnin-sampler.js)
PLAYER=$(flat burnin-player.js)

JAR="$OUT/cookies.txt"
C="curl -s -c $JAR -b $JAR"
$C -o /dev/null "$GW/system/cstrike/"
PASS_JS="'none'"
if [ -n "${PLAYPW_FILE:-}" ]; then
  $C -o /dev/null -H "Origin: $GW" --data-urlencode "password@$PLAYPW_FILE" "$GW/system/cstrike/auth"
  PASS=$(awk '$6 == "cspass" {print $7}' "$JAR")
  [ -n "$PASS" ] || { echo "the play password was refused"; exit 1; }
  PASS_JS="document.cookie='cspass=$PASS; path=/system/cstrike','pass'"
fi
R=$($C -H "Origin: $GW" --data-urlencode "map=${MAP:-de_dust2}" --data-urlencode "rotation=${ROTATION:-de_inferno,cs_office,de_nuke}" \
  -d "maxPlayers=${MAXPLAYERS:-14}&bots=${BOTS:-12}&botDifficulty=1&fragLimit=0&timeLimit=${MAPMIN:-15}&roundTime=${ROUNDMIN:-2}" \
  "$GW/system/cstrike/mp/create")
ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
BEDNAME="${BED-average}"
echo "match $ID: $N players and bots to ${BOTS:-12} for $MINUTES min${BEDNAME:+, player 1 on the test bed $BEDNAME}, started $(date +%T)"

# The machine, the browsers' processes and the gateway, every 30 s (2 s for the CPUs and the GPU)
TOTAL=$(( ${JOINWAIT:-30} + SECS + 2 * N + 90 ))
typeperf "\\Processor(*)\\% Processor Time" -si 2 -sc $((TOTAL / 2)) -y -o "$OUT/host-cpu.csv" > /dev/null 2>&1 &
TYPEPERF=$!
nvidia-smi --query-gpu=timestamp,utilization.gpu,clocks.gr,power.draw,memory.used --format=csv -l 2 > "$OUT/gpu.csv" 2>&1 &
GPUMON=$!
powershell -NoProfile -ExecutionPolicy Bypass -File "$(cygpath -w "$PWD/burnin-procs.ps1")" "$(cygpath -w "$PWD/$OUT/procs.csv")" "$TOTAL" > /dev/null 2>&1 &
PROCMON=$!
GWMON=
case "$GWARG" in *:*) ;; *)
  CONT="${GW_CONTAINER:-$(docker ps --filter "publish=$GWARG" --format '{{.Names}}' 2> /dev/null | head -1)}"
  if [ -n "$CONT" ]; then
    ( while :; do echo "$(date +%T) $(docker stats --no-stream --format '{{.CPUPerc}} {{.MemUsage}}' "$CONT")"; sleep 10; done ) > "$OUT/gateway.txt" 2>&1 &
    GWMON=$!
  fi ;;
esac

PIDS=()
LOAD_FPS_JS="localStorage.setItem('cs.fps','${LOAD_FPS:-60}'),'fps ${LOAD_FPS:-60}'"
for p in $(seq 1 "$N"); do
  team=$((p % 2 + 1))
  if [ "$p" = 1 ]; then lag="${LAG1:-40,5}"; else lag="${LAGN:-70,10,0.5,150}"; fi
  q=""; [ "$lag" != 0 ] && q="&lag=$lag"
  bed=; aff=; fps="$LOAD_FPS_JS"
  if [ "${BED-average}" != "" ]; then
    if [ "$p" = 1 ]; then bed="${BED:-average}"; fps="'page default'"; else aff=0000FFFF; fi
  fi
  END="JSON.stringify({p:$p,lag:'$lag',inLevel:!!match.inLevel,ended:load.endedTitle||null,errors:report.errors,player:window.__burnPlayer?{buys:__burnPlayer.buys,rejoins:__burnPlayer.rejoins}:null,match:summary().match,samples:window.__burn?__burn.samples.length:0})"
  CS_TESTBED="$bed" HL_AFFINITY="$aff" HL_WINDOW=1280,720 java ../browser-client/tools/CsCheck.java "$CHROME" \
    "$GW/system/cstrike/" "$OUT/p$p" wait:1 "eval:$PASS_JS" "eval:localStorage.setItem('cs.matchName','Burn$p'),'named'" "eval:$fps" \
    "go:/system/cstrike/play?match=$ID&named=1$q${EXTRA_Q:+&$EXTRA_Q}" wait:"${JOINWAIT:-30}" \
    "cmd:jointeam $team" wait:2 key:5:100 wait:3 "eval:$SAMPLER" "eval:$TWITCH" "eval:var TEAM=$team; $PLAYER" \
    wait:"$SECS" "eval:window.twitch&&window.twitch.stop(),'stopped'" "evalsave:samples.json:JSON.stringify(window.__burn||{})" "eval:$END" > "$OUT/p$p.log" 2>&1 &
  PIDS+=($!)
  sleep 2
done
wait "${PIDS[@]}"
kill $TYPEPERF $GPUMON $PROCMON $GWMON 2> /dev/null
wait 2> /dev/null
[ -n "${CONT:-}" ] && docker logs --since "$((MINUTES + 10))m" "$CONT" 2>&1 | grep -a "$ID" > "$OUT/gateway-log.txt"
for p in $(seq 1 "$N"); do
  echo "p$p: $(grep -o ' = {"p":.*' "$OUT/p$p.log" | tail -1 | cut -c4-300)"
done
echo "match ended: $($C -H "Origin: $GW" -d "id=$ID" "$GW/system/cstrike/mp/end")"
python -I burnin-summary.py "$OUT"
