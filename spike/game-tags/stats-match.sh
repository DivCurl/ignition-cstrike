#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Stats and game event tags from a real match, end to end: two signed-in players (one hosts with
# bots, one joins by the shared link) play on opposite teams in two headless Chromes, while the
# script polls the [GameCStrike] tags and their alarms every 2 s through the tag check helper
# (build/cstrike-tagcheck.modl installed beside the module). Afterwards: each player's stats file
# on the gateway, the start page's stats line and the leaderboard.
#
# Usage: spike/game-tags/stats-match.sh [CONTAINER] [PORT] [SECONDS] [BOTS] [OUT]
#   defaults cstrike-test-stats, 18146, 240, 10, spike/game-tags/runs/match. Publishing must be on
#   (Admin Settings, or POST gametags/save) and the test alarms applied (apply?provider=GameCStrike).
# Environment: as CsCheck (HL_CHROME_GPU=1 draws with the machine's GPU). Chrome picks its ports.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
NAME="${1:-cstrike-test-stats}"
PORT="${2:-18146}"
SECS="${3:-240}"
BOTS="${4:-10}"
OUT="${5:-$ROOT/spike/game-tags/runs/match}"
BASE="http://127.0.0.1:$PORT/system/cstrike/"
TC="http://127.0.0.1:$PORT/system/cstrike-tagcheck"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_WINDOW="${HL_WINDOW:-1280,800}"
rm -rf "$OUT"; mkdir -p "$OUT"

# Signs in (making the player if new) from the start page, then reloads it
signin() {
    echo "eval:fetch('player/signin',{method:'POST',body:new URLSearchParams({name:'$1',password:'$2',create:'1'})}).then(r=>r.text()).then(t=>{setTimeout(()=>location.reload(),300);return t})"
}
# What the WebGL context draws with (the GPU, not SwiftShader)
GPU="eval:(()=>{const g=document.createElement('canvas').getContext('webgl');const e=g.getExtension('WEBGL_debug_renderer_info');return g.getParameter(e.UNMASKED_RENDERER_WEBGL)})()"
# Keeps moving and firing (the game kicks a player who stands still)
MOVE="eval:setInterval(()=>{hl.cmd('+attack');setTimeout(()=>hl.cmd('-attack'),400);hl.cmd('+forward');setTimeout(()=>hl.cmd('-forward'),1500);hl.cmd('+left');setTimeout(()=>hl.cmd('-left'),250)},2500);'moving'"

java "$CHECK" "$CHROME" "$BASE" "$OUT/host" wait:3 "$GPU" "$(signin Alice alice-pw-123)" wait:4 \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('mpMap').value='de_dust2';document.getElementById('mpBotFill').value='$BOTS';document.getElementById('mpHost').click();'clicked'" \
    wait:40 "cmd:jointeam 2" wait:2 key:5:100 wait:5 "$MOVE" wait:20 shot:playing \
    "wait:$((SECS - 20))" shot:end "eval:document.getElementById('btnLeave').click();'left'" wait:6 \
    "eval:fetch('stats/leaderboard',{method:'POST',body:new URLSearchParams({on:'true'})}).then(r=>r.text())" \
    "go:$BASE" wait:4 shot:start-stats "eval:document.getElementById('csStats').innerText" \
    "eval:document.getElementById('lbOpen').click();'board'" wait:2 shot:leaderboard \
    "eval:document.getElementById('lbRows').innerText" \
    > "$OUT/host.log" 2>&1 &
HOST=$!

id=""
for i in $(seq 1 120); do
    id=$(curl -s "${BASE}mp/matches" | python -c "import json,sys; m=[x for x in json.load(sys.stdin).get('matches',[]) if not x.get('ended')]; print(m[-1]['id'] if m else '')" 2>/dev/null)
    [ -n "$id" ] && break
    sleep 1
done
echo "match: ${id:-none}"
[ -n "$id" ] || { wait $HOST; exit 1; }

sleep 25
java "$CHECK" "$CHROME" "${BASE}" "$OUT/guest" wait:3 "$(signin Bob bob-pw-1234)" wait:4 \
    "go:${BASE}join?match=$id" wait:6 \
    "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());(document.getElementById('nameOk')||{click(){}}).click();location.href" \
    wait:30 "cmd:jointeam 1" wait:2 key:5:100 wait:5 "$MOVE" wait:20 shot:playing \
    "wait:$((SECS - 90))" "eval:document.getElementById('btnLeave').click();'left'" wait:6 \
    "go:$BASE" wait:4 shot:start-stats "eval:document.getElementById('csStats').innerText" \
    > "$OUT/guest.log" 2>&1 &
GUEST=$!

# The tags and alarms, every 2 s, while the match runs (and a while after)
F="%5BGameCStrike%5D"
end=$((SECONDS + SECS + 40))
while [ $SECONDS -lt $end ]; do
    t=$(curl -s -G "$TC/read" --data-urlencode "path=[GameCStrike]Totals/Kills" --data-urlencode "path=[GameCStrike]Totals/KillsLast10s" \
        --data-urlencode "path=[GameCStrike]Totals/Headshots" --data-urlencode "path=[GameCStrike]Totals/RoundsPlayed" \
        --data-urlencode "path=[GameCStrike]Totals/BombPlanted" --data-urlencode "path=[GameCStrike]Totals/PlayersOnline" \
        --data-urlencode "path=[GameCStrike]Totals/BotsOnline" --data-urlencode "path=[GameCStrike]Totals/LastEvent")
    a=$(curl -s "$TC/alarms")
    python -I -c "
import json, sys, time
t = json.loads(sys.argv[1]); a = json.loads(sys.argv[2])
v = lambda k: t.get('[GameCStrike]Totals/' + k, {}).get('value')
al = '; '.join('%s: %s' % (x['name'], x['state']) for x in a if 'GameCStrike' in x['source']) or 'no alarms'
print('%s Kills=%s Last10s=%s HS=%s Rounds=%s Bomb=%s People=%s Bots=%s | %s | %s' % (time.strftime('%H:%M:%S'), v('Kills'), v('KillsLast10s'),
      v('Headshots'), v('RoundsPlayed'), v('BombPlanted'), v('PlayersOnline'), v('BotsOnline'), v('LastEvent'), al))" "$t" "$a" >> "$OUT/timeline.txt" 2>&1
    sleep 2
done &
POLL=$!

sleep 60
curl -s "$TC/browse?path=$F" > "$OUT/browse-root.json"
curl -s "$TC/browse?path=${F}Matches" > "$OUT/browse-matches.json"
curl -s "$TC/browse?path=${F}Matches/$id" > "$OUT/browse-match.json"
wait $GUEST
wait $HOST
curl -s "$TC/browse?path=${F}Totals" > "$OUT/browse-totals.json"
curl -s "$TC/browse?path=${F}Matches/$id" > "$OUT/browse-match-ended.json"
wait $POLL
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c 'for f in /usr/local/bin/ignition/user-lib/cstrike/players/*/stats.properties; do echo "== $f"; cat "$f"; done' > "$OUT/stats-files.txt"
docker logs --since 15m "$NAME" 2>&1 | grep -a "\[match $id\]" > "$OUT/match-log.txt"
docker logs --since 15m "$NAME" 2>&1 | grep -a 'GameCStrike\|CStrike.Stats\|CStrike.GameTags\|CStrike.MatchEvents' > "$OUT/gateway-tags.log"
echo "timeline: $(wc -l < "$OUT/timeline.txt") polls"; tail -3 "$OUT/timeline.txt"
grep -h 'eval\|cmd' "$OUT/host.log" | tail -6
