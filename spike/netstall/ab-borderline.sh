#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The new network settings against the old on the borderline connections: the old are 60 updates
# and commands a second with interpolation fixed at 0.1 s, the new 100 a second with adaptive
# interpolation. latency-test.sh with the profiles of latency-matrix.sh, then ab-aggregate.py.
#
# MODE=same (the default): both in one match, half the players on each (two a team each), so they
# share the bots, the map and the minutes; a match's fighting differs a lot from the next one's,
# and a correction count follows it. REPS matches a profile (default 2), the halves swapping player
# slots each time. With BED, players 1 (new) and 3 (old) are on the test bed's machine.
# MODE=split: per profile one match on the old settings, then one on the new.
#
# Usage: spike/netstall/ab-borderline.sh GATEWAY TAG [SECONDS 150] [PLAYERS 8] [PROFILE...]
#   (default good typical fair poor thin512 thin256; "real" adds no lag: the path's own, for a
#   gateway across the internet). Environment as latency-test.sh's (BED, BOTS...).
set -u
export HL_CHROME_GPU="${HL_CHROME_GPU:-1}"   # the load players draw on the RTX 5090, never SwiftShader (the test bed player has its own GPU)
cd "$(dirname "$0")"
GW="$1"; TAG="$2"; SECS="${3:-150}"; N="${4:-8}"; shift $(( $# < 4 ? $# : 4 ))
OLD_CMD="cl_updaterate 60; cl_cmdrate 60; ex_interp 0.1"
OLD_Q="interp=fixed"
declare -A LAG=(
  [real]=0
  [good]=40,5
  [typical]=70,10,0.5,150
  [fair]=110,15,1,250
  [poor]=170,30,3,400
  [vpoor]=250,60,6,800
  [thin512]=110,15,1,250,512
  [thin256]=170,30,3,400,256
)
ORDER=(good typical fair poor thin512 thin256)
[ $# -gt 0 ] && ORDER=("$@")
runs=()
for prof in "${ORDER[@]}"; do
  lags=(); for i in $(seq 1 "$N"); do lags+=("${LAG[$prof]}"); done
  if [ "${MODE:-same}" = split ]; then
    echo "=== $prof old: ${lags[*]}"
    HL_TAG="$TAG-$prof-old" EXTRA_CMD="$OLD_CMD" EXTRA_Q="$OLD_Q" \
      bash latency-test.sh "$GW" "$SECS" "${lags[@]}" | grep -v '^p[0-9]*\(:\| stats\)'
    echo "=== $prof new"
    HL_TAG="$TAG-$prof-new" bash latency-test.sh "$GW" "$SECS" "${lags[@]}" | grep -v '^p[0-9]*\(:\| stats\)'
    runs+=("runs/lat-$TAG-$prof-old" "runs/lat-$TAG-$prof-new")
    continue
  fi
  for rep in $(seq 1 "${REPS:-2}"); do
    # Players p%2+1 pick teams (odd: 2, even: 1). The old half: two of each team, slots swapped each rep
    old=""
    for p in $(seq 1 "$N"); do
      half=$(( ((p - 1) / 2 + rep) % 2 ))
      [ "$half" = 0 ] && old="$old $p"
    done
    echo "=== $prof rep $rep, old settings for players$old: ${lags[*]}"
    HL_TAG="$TAG-$prof-$rep" ALT_PLAYERS="$old" ALT_CMD="$OLD_CMD" ALT_Q="$OLD_Q" BED_PLAYERS="${BED_PLAYERS:-1 3}" \
      bash latency-test.sh "$GW" "$SECS" "${lags[@]}" | grep -v '^p[0-9]*\(:\| stats\)'
    runs+=("runs/lat-$TAG-$prof-$rep")
  done
done
python -I ab-aggregate.py "$SECS" "${runs[@]}"
