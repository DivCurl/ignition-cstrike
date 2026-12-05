#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# latency-test.sh over connections from very good to very poor: one match per profile, PLAYERS
# players on the same connection (and one "mixed" match, a player on each), SECONDS of fast-twitch
# play each. A profile's lag is added to the path's own round trip (about 1 ms to a gateway on this
# machine): RTT,JITTER,SPIKES,SPIKEMS[,KBPS], as the play page's lag= (SPIKES: the chance in percent, each
# second, of a stall of SPIKEMS, as TCP's resend of a lost packet holds up what's behind it; KBPS,
# the line's rate each way: thin512 is "fair" on a 512 kbit/s line, thin256 "poor" on 256).
# Then latency-summary.py over the runs.
#
# Usage: spike/netstall/latency-matrix.sh GATEWAY TAG [SECONDS 150] [PLAYERS 6] [PROFILE...]
#   (all profiles unless named). Environment as latency-test.sh's (EXTRA_CMD: a setting tried).
set -u
cd "$(dirname "$0")"
GW="$1"; TAG="$2"; SECS="${3:-150}"; N="${4:-6}"; shift $(( $# < 4 ? $# : 4 ))
declare -A LAG=(
  [lan]=0
  [vgood]=20,2
  [good]=40,5
  [typical]=70,10,0.5,150
  [fair]=110,15,1,250
  [poor]=170,30,3,400
  [vpoor]=250,60,6,800
  [awful]=400,120,12,1500
  [thin512]=110,15,1,250,512
  [thin256]=170,30,3,400,256
)
ORDER=(lan vgood good typical fair poor vpoor awful mixed)
[ $# -gt 0 ] && ORDER=("$@")
runs=()
for prof in "${ORDER[@]}"; do
  if [ "$prof" = mixed ]; then
    lags=("${LAG[lan]}" "${LAG[good]}" "${LAG[typical]}" "${LAG[fair]}" "${LAG[poor]}" "${LAG[vpoor]}")
    lags=("${lags[@]:0:$N}")
  else
    lags=(); for i in $(seq 1 "$N"); do lags+=("${LAG[$prof]}"); done
  fi
  echo "=== $prof: ${lags[*]}"
  HL_TAG="$TAG-$prof" bash latency-test.sh "$GW" "$SECS" "${lags[@]}" | grep -v '^p[0-9]*\(:\| stats\)'
  runs+=("runs/lat-$TAG-$prof")
done
python -I latency-summary.py "$SECS" "${runs[@]}"
