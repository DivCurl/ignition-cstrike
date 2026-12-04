#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The Metrics page and the connection log on a test gateway, end to end:
#   1. admin only: every page and route answers 403 without the admin's cookie;
#   2. the admin's login (the setup code from the gateway's log), then the same routes answer;
#   3. X-Forwarded-For from a trusted proxy (the address the gateway sees from here) is believed,
#      from an untrusted one ignored;
#   4. a real match (spike/gateway/match-e2e.sh: a host and a guest in headless Chrome), ended by
#      the admin; then the history (players, games, frame rates, the map, sessions) and the log
#      (both players' connections, their names, browsers, the match and map);
#   5. screenshots of the pages at 1920 and 1280 (the mockups' widths);
#   6. retention: a day file older than the setting is deleted; Off records nothing and deletes
#      nothing, and drops the start page's notice; Delete All Now empties the folder.
#
# Usage: spike/metrics/gateway-check.sh [CONTAINER] [PORT] [OUT]
#   CONTAINER default cstrike-test-metrics, PORT 18144, OUT spike/metrics/runs/gateway.
# Environment: as CsCheck (HL_CHROME_GPU=1). Chrome picks its DevTools ports.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && (pwd -W 2>/dev/null || pwd))"   # a path Windows programs read too
NAME="${1:-cstrike-test-metrics}"
PORT="${2:-18144}"
OUT="${3:-$ROOT/spike/metrics/runs/gateway}"
BASE="http://127.0.0.1:$PORT/system/cstrike/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
PW="metrics-check-pw"
JAR="$OUT/admin.cookies"
LOGDIR=/usr/local/bin/ignition/user-lib/cstrike/connections
rm -rf "$OUT"; mkdir -p "$OUT"
FAILS=0
ok() { echo "  ok   $*"; }
bad() { echo "  FAIL $*"; FAILS=$((FAILS + 1)); }
expect() { if [ "$1" = "$2" ]; then ok "$3 ($1)"; else bad "$3: $1, expected $2"; fi; }
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
adm() { curl -s -b "$JAR" -c "$JAR" "$@"; }
py() { python -I -c "$1"; }

echo "1. Admin only (no cookie)"
for p in metrics "metrics/history?range=24h" connections connections/list connections/csv connections/state; do
    expect "$(code "$BASE$p")" 403 "GET $p"
done
for p in connections/settings connections/delete; do
    expect "$(code -X POST -d keepDays=0 "$BASE$p")" 403 "POST $p"
done
curl -s "${BASE}metrics" | grep -q 'id="adminDialog"' && ok "the 403 page offers the admin login" || bad "no login on the 403 page"

echo "2. The admin's login"
setup=$(MSYS_NO_PATHCONV=1 docker logs "$NAME" 2>&1 | grep -o 'setup code for the master password[^:]*: [A-Z0-9-]*' | tail -1 | sed 's/.*: //')
adm -o /dev/null "$BASE"   # a browser id
r=$(adm -X POST --data-urlencode "code=$setup" --data-urlencode "password=$PW" "${BASE}admin/setup")
echo "$r" | grep -q '"ok":true' && ok "master password set" || { r=$(adm -X POST --data-urlencode "password=$PW" "${BASE}admin/login"); echo "$r" | grep -q '"ok":true' && ok "logged in" || bad "login: $r"; }
for p in metrics "metrics/history?range=24h" connections connections/list connections/state; do
    expect "$(code -b "$JAR" "$BASE$p")" 200 "GET $p as the admin"
done
curl -s -b "$JAR" "$BASE" | grep -q '/metrics">\[Metrics\]' && ok "start page: [Metrics] in the stats bar for the admin" || bad "no [Metrics] link"
curl -s "$BASE" | grep -q '\[Metrics\]' && bad "[Metrics] shown to a player" || ok "no [Metrics] link for a player"
curl -s "$BASE" | grep -q 'This gateway records connections (address, time, name) for its admin.' && ok "footer notice while recording" || bad "no footer notice"
adm "${BASE}connections/state" > "$OUT/state.json"
YOU=$(py "import json; print(json.load(open(r'$OUT/state.json'))['you'])")
echo "  the gateway sees this machine as $YOU"

echo "3. Trusted proxies"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode "proxies=$YOU" "${BASE}connections/settings")" 200 "trust $YOU"
curl -s -o /dev/null -H 'X-Forwarded-For: 192.168.40.12' -A 'Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0' -b csplayer=4012401240124012401240124012aaaa "${BASE}admin/state"   # a visit opens at the start page's own first request
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode 'proxies=10.99.99.99' "${BASE}connections/settings")" 200 "trust only 10.99.99.99"
curl -s -o /dev/null -H 'X-Forwarded-For: 192.168.40.13' -A 'curl/8.9.1' -b csplayer=4013401340134013401340134013aaaa "${BASE}admin/state"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode 'proxies=proxy.example.com' "${BASE}connections/settings")" 400 "a name refused"
adm -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings" > /dev/null
adm "${BASE}connections/list" > "$OUT/list-proxies.json"
py "
import json
rows = json.load(open(r'$OUT/list-proxies.json'))['rows']
t = [r for r in rows if r['addr'] == '192.168.40.12']
u = [r for r in rows if r['ua'].startswith('Other (curl')]
print('  ok   trusted: 192.168.40.12 via ' + t[0]['via'] + ', ' + t[0]['ua'] if t and t[0]['via'] == '$YOU' else '  FAIL trusted proxy row: ' + str(t))
print('  ok   untrusted: the header ignored, ' + u[0]['addr'] + ' (' + u[0]['ua'] + ')' if u and u[0]['addr'] == '$YOU' and not u[0]['via'] and not any(r['addr'] == '192.168.40.13' for r in rows) else '  FAIL untrusted row: ' + str(u))
" | tee -a "$OUT/py.txt"

echo "4. A real match"
# match-e2e.sh joins the first match listed: none may be running before it
for m in $(curl -s "${BASE}mp/matches" | py "import json,sys; print(' '.join(x['id'] for x in json.load(sys.stdin)['matches']))"); do
    adm -o /dev/null -X POST -d "id=$m" "${BASE}mp/end"
done
sleep 12   # the next reading sees them gone
since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
HL_CHROME_GPU="${HL_CHROME_GPU:-1}" bash "$ROOT/spike/gateway/match-e2e.sh" "$BASE" de_dust2 "$OUT/match" > "$OUT/match.log" 2>&1
tail -4 "$OUT/match.log"
id=$(py "import json; m=json.load(open(r'$OUT/match/matches-1-both.json'))['matches']; print(m[0]['id'] if m else '')" 2>/dev/null)
echo "  match $id"
adm -o /dev/null -w '  ended by the admin: %{http_code}\n' -X POST -d "id=$id" "${BASE}mp/end"
echo "  waiting 90 s: the minute's row, the match's end, the connections' minute of grace"
sleep 90
adm "${BASE}metrics/history?range=24h" > "$OUT/history-24h.json"
adm "${BASE}metrics/history?range=7d" > "$OUT/history-7d.json"
adm "${BASE}connections/list" > "$OUT/list-match.json"
py "
import json
h = json.load(open(r'$OUT/history-24h.json')); s = h['summary']
def chk(ok, what): print(('  ok   ' if ok else '  FAIL ') + what)
chk(len(h['t']) == 1440, '24h: %d points' % len(h['t']))
chk(s['peak'] >= 2, 'peak players %s (host and guest)' % s['peak'])
chk(max(v or 0 for v in h['games']) >= 1, 'games at once %s' % max(v or 0 for v in h['games']))
chk(sum(s['games'].values()) >= 1, 'games ended %s' % s['games'])
chk(any(m['map'] == 'de_dust2' and m['title'] == 'Dust II' for m in h['maps']), 'maps %s' % h['maps'])
chk(s['sessionCount'] >= 2, 'sessions %s, median %s min' % (s['sessionCount'], s['sessionMedian']))
chk(s['fps50'] is not None and s['fps50'] > 10, 'frame rate median %s, slowest 5%% %s' % (s['fps50'], s['fps5']))
chk(s['playMinutes'] >= 1, 'play time %s min' % s['playMinutes'])
chk(max(v or 0 for v in h['servers']) > 0, 'match servers CPU up to %s%%' % max(v or 0 for v in h['servers']))
chk(h['store']['bytes'] > 0, 'store %d bytes' % h['store']['bytes'])
print('  stalls %s, heap %s/%s MB, gc %s%%' % (s['stalls'], s['heapMB'], s['heapMaxMB'], s['gcPercent']))
rows = json.load(open(r'$OUT/list-match.json'))['rows']
g = [r for r in rows if r['game'] == 'match' and r['match'] == '$id']   # this match's (earlier runs' rows may be there)
names = sorted(r['name'] for r in g)
chk(names == ['Guest2', 'Host1'], 'match connections: %s' % names)
for r in g:
    chk(r['t1'] is not None and not r['open'] and r['map'] == 'de_dust2' and r['match'] == '$id' and r['ua'].startswith('Chrome'),
        '%s: %s s, %s, %s, %s, %s' % (r['name'], (r['t1'] - r['t0']) // 1000 if r['t1'] else '?', r['addr'], r['ua'], r['mode'], r['map']))
" | tee -a "$OUT/py.txt"
MSYS_NO_PATHCONV=1 docker logs --since "$since" "$NAME" > "$OUT/gateway.log" 2>&1
n=$(grep -c "192\.168\.40\." "$OUT/gateway.log")
expect "$n" 0 "the forwarded addresses in the gateway's log"
grep -i "exception\|error" "$OUT/gateway.log" | grep -i "history\|connection\|metric" | head -5

echo "5. Screenshots"
login="eval:fetch('/system/cstrike/admin/login',{method:'POST',body:new URLSearchParams({password:'$PW'})}).then(r=>r.status);'login'"
hover="eval:(()=>{const s=document.querySelector('#mxPlayers svg');const r=s.querySelector('rect[fill=transparent]');const b=r.getBoundingClientRect();const d=window.__d;let i=0,m=-1;d.players.forEach((v,k)=>{if(v!=null&&v>=m){m=v;i=k}});const x=b.left+b.width*(d.t[i]-d.t[0])/(d.t[d.t.length-1]-d.t[0]);r.dispatchEvent(new MouseEvent('mousemove',{clientX:x,clientY:b.top+20,bubbles:true}));return 'hover '+i})()"
grab="eval:fetch('/system/cstrike/metrics/history?range=24h').then(r=>r.json()).then(j=>{window.__d=j});'data'"
for W in 1920 1280; do
    H=$([ $W = 1920 ] && echo 1500 || echo 1400)
    HL_WINDOW="$W,$H" java "$CHECK" "$CHROME" "$BASE" "$OUT/shots-$W" wait:3 "$login" wait:2 \
        "eval:location.href='/system/cstrike/metrics';1" wait:5 "$grab" wait:2 "$hover" wait:1 shot:metrics-24h \
        "eval:document.querySelector('[data-range=\"7d\"]').click();1" wait:3 shot:metrics-7d \
        "eval:document.getElementById('mxTable').click();1" wait:2 shot:metrics-table \
        "eval:location.href='/system/cstrike/connections';1" wait:4 shot:connections \
        "eval:location.href='/system/cstrike/';1" wait:4 "eval:window.scrollTo(0,document.body.scrollHeight);1" wait:1 shot:start-footer \
        "eval:window.scrollTo(0,0);window.openAdminSettings();1" wait:3 \
        "eval:document.getElementById('sConn').scrollIntoView({block:'center'});1" wait:1 shot:admin-settings \
        > "$OUT/shots-$W.log" 2>&1
    grep -c "screenshot" "$OUT/shots-$W.log" | sed "s/^/  $W: screenshots: /"
done

echo "6. Retention, Off, Delete All Now"
old=$(date -d '-40 days' +%Y-%m-%d)
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "echo '{\"id\":\"old\",\"t0\":1}' > $LOGDIR/$old.jsonl"
adm -o /dev/null -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings"
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "test -f $LOGDIR/$old.jsonl" && bad "30 days: the 40-day-old file is still there" || ok "30 days: the 40-day-old file deleted"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=0 -d proxies= "${BASE}connections/settings")" 200 "Off"
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "echo '{\"id\":\"old\",\"t0\":1}' > $LOGDIR/$old.jsonl"
before=$(adm "${BASE}connections/state" | py "import json,sys; print(json.load(sys.stdin)['count'])")
curl -s -o /dev/null "$BASE"
curl -s "$BASE" | grep -q 'records connections' && bad "Off: the notice is still on the start page" || ok "Off: no notice on the start page"
sleep 20
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "test -f $LOGDIR/$old.jsonl" && ok "Off: nothing deleted" || bad "Off: the old file was deleted"
after=$(adm "${BASE}connections/state" | py "import json,sys; print(json.load(sys.stdin)['count'])")
expect "$after" "$before" "Off: a new visit isn't recorded (connections)"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST "${BASE}connections/delete")" 200 "Delete All Now"
n=$(MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "ls $LOGDIR | wc -l")
expect "$n" 0 "the connections folder is empty"
adm -o /dev/null -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings"
MSYS_NO_PATHCONV=1 docker exec "$NAME" sh -c "ls -la /usr/local/bin/ignition/user-lib/cstrike/metrics/history/" | sed 's/^/  /'

echo
F=$((FAILS + $(cat "$OUT/py.txt" 2>/dev/null | grep -c FAIL)))
[ -s "$OUT/py.txt" ] || F=$((F + 1))
[ "$F" = 0 ] && echo PASS || echo "FAIL: $F"
