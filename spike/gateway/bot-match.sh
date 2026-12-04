#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# A bot match on a test gateway, for the first minutes of a cold gateway: the host fills the match
# with bots from the start page, joins the Counter-Terrorists and keeps moving (the game kicks a
# player who stands still), while the script counts the match server's stalls (frames of 100 ms or
# more, from the gateway's log) minute by minute. Also checks the match was given the map's
# navigation file (so its bots never make one, which holds a match up for minutes).
#
# Usage: spike/gateway/bot-match.sh [CONTAINER] [PORT] [BOTS] [SECONDS] [OUT]
#   CONTAINER default cstrike-test, PORT 18092, BOTS (fill to) 10, SECONDS 180,
#   OUT spike/gateway/runs/bot-match. Restart the module first (scripts/deploy-module.sh) for a
#   cold start: the gateway's log then has the server's warm-up line too.
# Environment: as CsCheck (HL_CHROME_GPU=1, HL_WINDOW=W,H). Chrome picks its DevTools ports.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
NAME="${1:-cstrike-test}"
PORT="${2:-18092}"
BOTS="${3:-10}"
SECS="${4:-180}"
OUT="${5:-$ROOT/spike/gateway/runs/bot-match}"
BASE="http://127.0.0.1:$PORT/system/cstrike/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_WINDOW="${HL_WINDOW:-1280,800}"
rm -rf "$OUT"; mkdir -p "$OUT"
since=$(date -u +%Y-%m-%dT%H:%M:%SZ)

java "$CHECK" "$CHROME" "$BASE" "$OUT/host" wait:4 \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('mpName').value='Host1';document.getElementById('mpBotFill').value='$BOTS';document.getElementById('mpHost').click();'clicked'" \
    wait:40 "cmd:jointeam 2" wait:2 key:5:100 wait:5 \
    "eval:setInterval(()=>{hl.cmd('+moveleft');setTimeout(()=>hl.cmd('-moveleft'),300);setTimeout(()=>{hl.cmd('+moveright');setTimeout(()=>hl.cmd('-moveright'),300)},5000)},10000);'moving'" \
    wait:20 shot:playing "wait:$((SECS - 20))" shot:end \
    "eval:document.getElementById('btnLeave').click();'left'" wait:5 \
    > "$OUT/host.log" 2>&1 &
HOST=$!
id=""
for i in $(seq 1 90); do
    id=$(curl -s "${BASE}mp/matches" | python -c "import json,sys; m=[x for x in json.load(sys.stdin).get('matches',[]) if x.get('host')=='Host1' and not x.get('ended')]; print(m[-1]['id'] if m else '')" 2>/dev/null)
    [ -n "$id" ] && break
    sleep 1
done
echo "match: ${id:-none}"
sleep 30
curl -s "$BASE" | python -I "$ROOT/spike/gateway/matches-card.py" > "$OUT/card.txt"
echo "nav given to the match: $(MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "ls /usr/local/bin/ignition/user-lib/cstrike/matches/$id/cstrike/maps/ 2>/dev/null" | tr '\n' ' ')"
wait $HOST
docker logs --since "$since" "$NAME" 2>&1 > "$OUT/gateway.log"
grep -h 'warm-up' "$OUT/gateway.log" | sed 's/.*Counter-Strike: //' | tail -2
start=$(grep -h "\[match $id\] started" "$OUT/gateway.log" | head -1 | sed -E 's/.*\[([0-9:]{8})\.[0-9]+\]: .*/\1/')
echo "started: $start; bots: $(grep -o 'Bots [0-9]*' "$OUT/card.txt" | head -1)"
python -I - "$OUT/gateway.log" "$id" "$start" <<'EOF'
import re, sys
log, mid, start = sys.argv[1], sys.argv[2], sys.argv[3]
def sec(t):
    h, m, s = map(int, t.split(':'))
    return h * 3600 + m * 60 + s
t0 = sec(start) if start else None
mins = {}
for line in open(log, encoding='utf-8', errors='replace'):
    m = re.search(r'\[(\d\d:\d\d:\d\d)\.\d+\]: Counter-Strike: \[match ' + mid + r'\] stall: (\d+) ms', line)
    if m and t0 is not None:
        k = (sec(m.group(1)) - t0) // 60
        c, mx = mins.get(k, (0, 0))
        mins[k] = (c + 1, max(mx, int(m.group(2))))
for k in sorted(mins):
    print(f"minute {k}: {mins[k][0]} stalls, longest {mins[k][1]} ms")
print(f"stalls in all: {sum(c for c, _ in mins.values())}")
EOF
