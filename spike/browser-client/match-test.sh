#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# M1: headless browsers playing in one match on the stand-in gateway. tools/MatchBridge.java runs
# the match (the module's own server classes) with its WebSocket; serve.py serves the test site
# with web/match.html. Each browser joins (+connect over the bridge's socket), picks a team
# (alternating) and a class (5, auto-select, on the class menu), then runs, turns, strafes and
# fires for the time given. The match's frame times and CPU are the bridge's REPORT lines.
#
# Usage: spike/browser-client/match-test.sh BROWSERS SECONDS [RUN NAME]
#   CS_SITE   the site (default http://127.0.0.1:18143, serve.py on build/site)
#   CS_BRIDGE the bridge's socket (default ws://127.0.0.1:18144/)
#   CS_CHROME Chrome (default Google Chrome's usual place); HL_CHROME_GPU=1 draws with the GPU
# Screenshots and each browser's console go to spike/browser-client/runs/RUN NAME/pN/.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
N="${1:?browsers}"; SECONDS_TOTAL="${2:?seconds}"; RUN="${3:-m1-match}"
SITE="${CS_SITE:-http://127.0.0.1:18143}"
BRIDGE="${CS_BRIDGE:-ws://127.0.0.1:18144/}"
CHROME="${CS_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
mkdir -p "$ROOT/spike/browser-client/runs/$RUN"
cp "$ROOT/spike/browser-client/web/match.html" "$ROOT/spike/browser-client/web/match.js" "$ROOT/spike/browser-client/build/site/"

pids=()
for i in $(seq 1 "$N"); do
  team=$(( (i % 2) + 1 ))
  # Play: match.js's hl.autoplay, console commands that move the player whatever menu is open
  play=$(( SECONDS_TOTAL > 40 ? SECONDS_TOTAL - 30 : 10 ))
  steps=(wait:25 shot:joined "cmd:jointeam $team" wait:2 key:5:100 wait:3 shot:ingame "eval:hl.autoplay($play)" "wait:$play"
         shot:end "eval:JSON.stringify({up: hl.match.up, down: hl.match.down, rtt: hl.match.rtt, closed: hl.match.closed})" stats)
  out="$ROOT/spike/browser-client/runs/$RUN/p$i"
  url="$SITE/match.html?match=$(python -c "import sys,urllib.parse;print(urllib.parse.quote(sys.argv[1]+'?name=P$i',safe=''))" "$BRIDGE")&args=%2Bname%20P$i"
  HL_WINDOW="${HL_WINDOW:-800,600}" java "$ROOT/spike/browser-client/tools/CsCheck.java" "$CHROME" "$url" "$out" "${steps[@]}" \
    > "$ROOT/spike/browser-client/runs/$RUN-p$i.log" 2>&1 &
  pids+=($!)
  sleep 2
done
fail=0
for p in "${pids[@]}"; do wait "$p" || fail=$((fail + 1)); done
echo "$N browsers done, $fail failed; logs in spike/browser-client/runs/$RUN-p*.log"
