#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# How the game answers fast-twitch play over connections from very good to very poor: one match,
# a headless browser (CsCheck) per player, each with its own connection (the play page's lag=:
# RTT,JITTER,SPIKES,SPIKEMS added to the real one; "0" for none), playing twitch.js (strafes, jumps,
# crouches, aim flicks, fire bursts, weapon switches: several hundred actions a minute) for SECONDS
# once in. Each browser's last line has its match numbers: the round trip, the game's response
# (the time from a command to the server's answer to it: median, p95, p99) and its prediction
# corrections by size (over 8, 32, 64 units: a nudge, a jump back, a snap), drops and silences;
# its stats line has the frame rate and the longest frame.
#
# Usage: spike/netstall/latency-test.sh GATEWAY SECONDS LAG [LAG...]
#   GATEWAY: a local port, or HOST:PORT. One LAG per player, e.g. 0 0 80,10,1,150 120,20,2,250
#   Environment: HL_TAG (the run's name), PLAYPW_FILE (the play password, as stall-test.sh),
#   MAXPLAYERS (16), BOTS (0), JOINWAIT (30), MAP (de_dust2), KEEP_MATCH=1, EXTRA_CMD (console
#   commands each player runs once in, e.g. "cl_updaterate 100; cl_cmdrate 100": a setting tried),
#   EXTRA_Q (more of the play page's URL, e.g. "interp=fixed": no adaptive interpolation).
#   ALT_PLAYERS ("3 4 7 8"), ALT_CMD and ALT_Q: those players run ALT_CMD and ALT_Q in place of
#   EXTRA_CMD and EXTRA_Q, so two settings are compared in one match (the same bots, map and time);
#   arms.txt in the output says which player had which.
#   The test bed: BED=PROFILE (average, low) puts the players in BED_PLAYERS (default "1") on that
#   profile's machine (CsCheck's CS_TESTBED: its CPU throttle, the integrated Radeon, a 60 Hz
#   display), the rest on the RTX 5090 (HL_CHROME_GPU=1 as given) as load. With BED, the profile's
#   players run on CPUs 16-31 (the CCD the profiles were measured on; the test bed does that) and
#   the rest on 0-15, so the load doesn't share their cores; AFFINITY=none leaves it to Windows.
#   LOAD_AFFINITY (a mask, e.g. 0000FFFF): without BED, every player's CPUs (to keep a run off the
#   cores of a test bed player in another test running meanwhile).
#   LOAD_FPS (default 60): the Frame Rate setting of the players not on the test bed.
#   Each run samples the host's CPUs and the GPU (host-cpu.csv, gpu.csv) and, for a gateway on this
#   machine, its container (gateway.txt; GW_CONTAINER, default the container publishing the port).
# Output: runs/lat-<tag>/ (each browser's log and console, the samples)
set -u
cd "$(dirname "$0")"
GWARG="$1"; SECS="$2"; shift 2
LAGS=("$@")
N=${#LAGS[@]}
case "$GWARG" in http://*|https://*) GW="${GWARG%/}" ;; *:*) GW="http://${GWARG%:80}" ;; *) GW="http://127.0.0.1:$GWARG" ;; esac
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/lat-${HL_TAG:-run}"
rm -rf "$OUT"
mkdir -p "$OUT"
# twitch.js as one line (no comments) for the eval step
TWITCH=$(sed -e 's|^[[:space:]]*//.*$||' -e 's|[[:space:]]//[[:space:]].*$||' twitch.js | tr '\n' ' ')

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
R=$($C -H "Origin: $GW" -d "map=${MAP:-de_dust2}&maxPlayers=${MAXPLAYERS:-16}&bots=${BOTS:-0}&fragLimit=0&timeLimit=0" "$GW/system/cstrike/mp/create")
ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
echo "match $ID, $N players for $SECS s, lag: ${LAGS[*]}${BED:+, test bed $BED for players ${BED_PLAYERS:-1}}"

# What else the machine is doing meanwhile: every logical CPU and the GPU each 2 s, and the gateway
SAMPLES=$(( (${JOINWAIT:-30} + SECS + 2 * N + 30) / 2 ))
typeperf "\\Processor(*)\\% Processor Time" -si 2 -sc "$SAMPLES" -y -o "$OUT/host-cpu.csv" > /dev/null 2>&1 &
TYPEPERF=$!
GPUMON=
if command -v nvidia-smi > /dev/null; then
  nvidia-smi --query-gpu=timestamp,utilization.gpu,clocks.gr,power.draw --format=csv -l 2 > "$OUT/gpu.csv" 2>&1 &
  GPUMON=$!
fi
GWMON=
case "$GWARG" in *:*) ;; *)
  CONT="${GW_CONTAINER:-$(docker ps --filter "publish=$GWARG" --format '{{.Names}}' 2> /dev/null | head -1)}"
  if [ -n "$CONT" ]; then
    ( while :; do echo "$(date +%T) $(docker stats --no-stream --format '{{.CPUPerc}} {{.MemUsage}}' "$CONT")"; sleep 3; done ) > "$OUT/gateway.txt" 2>&1 &
    GWMON=$!
  fi ;;
esac

PIDS=()
END='JSON.stringify({p:PNUM,lag:LAGX,apm:window.twitch?window.twitch.perMinute():0,clientState:Module._Host_EmscriptenClientState(),inLevel:!!match.inLevel,ended:load.endedTitle||null,errors:report.errors,pace:Module.cspace?{cap:Module.cspace.cap,refreshHz:Module.cspace.refreshHz,every:Module.cspace.every}:null,match:summary().match})'
# The frame rate cap of the players on this machine's own GPU (the load): headless Chrome's display
# frames come 182 or 240 a second here, with the host's display rather than any load, so "Up to
# 120" gave them 91 or 120 fps from run to run. "Up to 60" is 60 either way. LOAD_FPS=120 or
# display for the page's default or no cap. A test bed player has the profile's 60 Hz display.
LOAD_FPS_JS="localStorage.setItem('cs.fps','${LOAD_FPS:-60}'),'fps ${LOAD_FPS:-60}'"
for p in $(seq 1 "$N"); do
  lag="${LAGS[$((p - 1))]}"
  q=""; [ "$lag" != 0 ] && q="&lag=$lag"
  end="${END//PNUM/$p}"; end="${end//LAGX/\'$lag\'}"
  # The test bed pins its own Chrome (CS_TESTBED_AFFINITY, default CPUs 16-31); the load, the rest
  bed=; aff="${LOAD_AFFINITY:-}"; fps="$LOAD_FPS_JS"
  xcmd="${EXTRA_CMD:-echo}"; xq="${EXTRA_Q:-}"; arm=main
  case " ${ALT_PLAYERS:-} " in *" $p "*) xcmd="${ALT_CMD:-echo}"; xq="${ALT_Q:-}"; arm=alt ;; esac
  echo "p$p $arm" >> "$OUT/arms.txt"
  if [ -n "${BED:-}" ]; then
    case " ${BED_PLAYERS:-1} " in *" $p "*) bed="$BED"; aff=; fps="'page default'" ;; *) aff=0000FFFF ;; esac
    [ "${AFFINITY:-}" = none ] && aff=
  fi
  CS_TESTBED="$bed" CS_TESTBED_AFFINITY="${AFFINITY:-}" HL_AFFINITY="$aff" HL_WINDOW=800,600 java ../browser-client/tools/CsCheck.java "$CHROME" \
    "$GW/system/cstrike/" "$OUT/p$p" wait:1 "eval:$PASS_JS" "eval:localStorage.setItem('cs.matchName','Lag$p'),'named'" "eval:$fps" \
    "go:/system/cstrike/play?match=$ID&named=1$q${xq:+&$xq}" wait:"${JOINWAIT:-30}" \
    "cmd:jointeam $((p % 2 + 1))" wait:2 key:5:100 wait:3 "cmd:$xcmd" \
    "eval:$TWITCH" wait:"$SECS" "eval:window.twitch&&window.twitch.stop(),'stopped'" \
    "eval:$end" > "$OUT/p$p.log" 2>&1 &
  PIDS+=($!)
  sleep 2
done
wait "${PIDS[@]}"
kill $TYPEPERF $GPUMON $GWMON 2> /dev/null
wait 2> /dev/null
for p in $(seq 1 "$N"); do
  echo "p$p: $(grep -o ' = {"p":.*' "$OUT/p$p.log" | tail -1 | cut -c4-)"
  echo "p$p stats: $(grep -o 'stats {.*' "$OUT/p$p.log" | tail -1 | grep -o '"fps":[0-9.]*,"longFrameMs":[0-9.]*')"
done
if [ "${KEEP_MATCH:-}" = 1 ]; then echo "match kept: $ID (end it with the cookie jar $JAR)"
else echo "match ended: $($C -H "Origin: $GW" -d "id=$ID" "$GW/system/cstrike/mp/end")"; fi
