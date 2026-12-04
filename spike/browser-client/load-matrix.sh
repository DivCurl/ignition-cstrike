#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The load test (load-test.sh) over gateway profiles and player counts: for each profile, makes a
# test gateway held to it (scripts/setup-ignition-container.sh --profile), waits for its game
# server, and runs each player count on de_dust2. The browsers are only the load: they draw on this
# machine's GPU at full speed (HL_CHROME_GPU=1), and the numbers that count are the gateway's.
# Measure on a quiet machine (no other gateways or builds).
#
# Usage: spike/browser-client/load-matrix.sh [--profiles "low average"] [--players "2 6 12"]
#        [--seconds 120] [--port 18141] [--name cstrike-test-load] [--modl FILE]
# Output: runs/load-matrix/<profile>-<players>/ (load-test.sh's files) and runs/load-matrix/summary.txt
set -u
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
HERE="$ROOT/spike/browser-client"
PROFILES="low average"; PLAYERS="2 6 12"; SECS=120; PORT=18141; NAME=cstrike-test-load; MODL=""
while [ $# -gt 0 ]; do
  case "$1" in
    --profiles) PROFILES="$2"; shift 2 ;;
    --players) PLAYERS="$2"; shift 2 ;;
    --seconds) SECS="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    --name) NAME="$2"; shift 2 ;;
    --modl) MODL="$2"; shift 2 ;;
    *) echo "unknown option $1" >&2; exit 1 ;;
  esac
done
GW="http://127.0.0.1:$PORT"
OUT="$HERE/runs/load-matrix"
mkdir -p "$OUT"
SUM="$OUT/summary.txt"
echo "== load matrix $(date '+%Y-%m-%d %H:%M'): profiles $PROFILES; players $PLAYERS; ${SECS} s each" | tee -a "$SUM"

# The game server compiles and warms up after the gateway is ready: wait for it
wait_server() {
  for i in $(seq 1 180); do
    s=$(curl -s "$GW/system/cstrike/mp/matches" | sed -n 's/.*"server":"\([a-z ]*\)".*/\1/p')
    [ "$s" = ready ] && return 0
    sleep 5
  done
  echo "the game server never got ready" | tee -a "$SUM"; return 1
}

for prof in $PROFILES; do
  echo "-- profile $prof: making $NAME" | tee -a "$SUM"
  bash "$ROOT/scripts/setup-ignition-container.sh" "$NAME" --port "$PORT" --profile "$prof" -y ${MODL:+--modl "$MODL"} \
    > "$OUT/setup-$prof.log" 2>&1 || { echo "setup failed: $OUT/setup-$prof.log" | tee -a "$SUM"; exit 1; }
  grep -E '^Applied|CPUs' "$OUT/setup-$prof.log" | tee -a "$SUM"
  wait_server || exit 1
  sleep 30   # past the warm-up's own load
  for n in $PLAYERS; do
    echo "-- $prof, $n players" | tee -a "$SUM"
    (cd "$HERE" && HL_CHROME_GPU=1 HL_TAG="m-$prof" bash load-test.sh "$GW" "$n" "$SECS") > "$OUT/$prof-$n.out" 2>&1
    rm -rf "$OUT/$prof-$n"; mv "$HERE/runs/load-$n-m-$prof" "$OUT/$prof-$n" 2>/dev/null
    sed 's/^/   /' "$OUT/$prof-$n/samples.txt" 2>/dev/null | tee -a "$SUM"
    grep -h '^{' "$OUT/$prof-$n.out" | sed 's/^/   /' | tee -a "$SUM"
    docker stats --no-stream --format '   container after: CPU {{.CPUPerc}}, memory {{.MemUsage}}' "$NAME" | tee -a "$SUM"
    sleep 20
  done
done
echo "== done $(date '+%H:%M')" | tee -a "$SUM"
