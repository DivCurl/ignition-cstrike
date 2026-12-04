#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The limits that keep requests with made-up browser ids from growing the gateway's state, on a test
# gateway over HTTP (the release audit's M1, M2, L1-L3 and L5):
#   1. the connection log: cookie-less start page loads write nothing; requests with a new browser
#      id each write at most the per-address cap a day, the rest counted as skipped; a big day file
#      (made up, copied into the container) is read back in a stream (the times of the reads);
#   2. hosting and joining: no Origin, no match or ticket; one address hosts at most half the
#      matches and holds at most 50 tickets; a WebSocket without an Origin is refused;
#   3. a heartbeat can't put a page in a match it has no ticket or place in;
#   4. behind a trusted proxy: X-Forwarded-For over several header lines, read from the right;
#      lockouts per player's address; the Origin against X-Forwarded-Host;
#   5. (with --idle) a socket that pings and never joins doesn't keep its match: it ends after
#      10 minutes (about 11 minutes of waiting).
#
# Usage: spike/metrics/limits-check.sh [CONTAINER] [PORT] [OUT] [--idle | --idle-only]
#   --idle-only runs 5 alone (1 caps this address's connections for the day: run it once a day).
#   CONTAINER default cstrike-test-fix, PORT 18144, OUT spike/metrics/runs/limits.
# Uses a fresh gateway's admin setup code (or logs in with the password it sets). Makes this
# address hit its daily cap in the connection log: run it on a test gateway only.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && (pwd -W 2>/dev/null || pwd))"
NAME="${1:-cstrike-test-fix}"
PORT="${2:-18144}"
OUT="${3:-$ROOT/spike/metrics/runs/limits}"
IDLE=false
ONLY=false
[ "${4:-}" = "--idle" ] && IDLE=true
[ "${4:-}" = "--idle-only" ] && IDLE=true && ONLY=true
HOST="127.0.0.1:$PORT"
BASE="http://$HOST/system/cstrike/"
ORIGIN="http://$HOST"
PW="limits-check-pw"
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
rid() { printf '%04x%04x%04x%04x%04x%04x%04x%04x' $RANDOM $RANDOM $RANDOM $RANDOM $RANDOM $RANDOM $RANDOM $RANDOM; }
jget() { py "import json,sys; d=json.load(open(r'$1')); print(d$2)"; }

echo "0. The admin's login"
setup=$(MSYS_NO_PATHCONV=1 docker logs "$NAME" 2>&1 | grep -o 'setup code for the master password[^:]*: [A-Z0-9-]*' | tail -1 | sed 's/.*: //')
adm -o /dev/null "$BASE"
r=$(adm -X POST --data-urlencode "code=$setup" --data-urlencode "password=$PW" "${BASE}admin/setup")
echo "$r" | grep -q '"ok":true' && ok "master password set" || { r=$(adm -X POST --data-urlencode "password=$PW" "${BASE}admin/login"); echo "$r" | grep -q '"ok":true' && ok "logged in" || bad "login: $r"; }
adm -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings" > /dev/null
adm "${BASE}connections/state" > "$OUT/state0.json"
YOU=$(jget "$OUT/state0.json" "['you']")
echo "  the gateway sees this machine as $YOU"
mine() { adm "${BASE}connections/list?address=$YOU&limit=1" > "$OUT/mine.json"; jget "$OUT/mine.json" "['total']"; }

host() {   # host COOKIE [ORIGIN]: the HTTP code (retries while the server warms up)
    local c r
    for _ in $(seq 1 60); do
        r=$(curl -s -w '\n%{http_code}' -b "csplayer=$1" ${2:+-H "Origin: $2"} -d map=de_dust2 -d bots=0 -d name=Limits "${BASE}mp/create")
        c=$(echo "$r" | tail -1)
        echo "$r" | head -1 | grep -q "getting ready" || { echo "$c $(echo "$r" | head -1)"; return; }
        sleep 2
    done
    echo "timeout"
}
ticket() { curl -s -w '\n%{http_code}' -b "csplayer=$1" ${3:+-H "Origin: $3"} -d "id=$2" -d name=Joiner "${BASE}mp/ticket"; }
M1=""; M2=""
if ! $ONLY; then
echo "1. The connection log"
before=$(mine)
for i in $(seq 1 300); do curl -s -o /dev/null "$BASE"; done
expect "$(mine)" "$before" "300 cookie-less start page loads write no rows"
curl -s -o /dev/null -b "csplayer=$(rid)" "${BASE}admin/state"
expect "$(mine)" "$((before + 1))" "a browser with its cookie opens a visit (admin/state)"
for i in $(seq 1 700); do curl -s -o /dev/null -b "csplayer=$(rid)" "${BASE}admin/state"; done
adm "${BASE}connections/state" > "$OUT/state1.json"
expect "$(mine)" 500 "700 more made-up browsers from one address: rows today"
sk=$(jget "$OUT/state1.json" "['skipped']")
[ "$sk" -ge 200 ] && ok "counted as skipped: $sk" || bad "skipped $sk, expected 200 or more"
# A big day file from before the caps (3 days ago: inside the list's default 7 days), copied in
day=$(py "import datetime; print(datetime.date.today() - datetime.timedelta(days=3))")
py "
import datetime
d = datetime.datetime.combine(datetime.date.fromisoformat('$day'), datetime.time(), datetime.timezone.utc)
t0 = int(d.timestamp() * 1000)
with open(r'$OUT/$day.jsonl', 'w', newline='\n') as f:
    for i in range(1_000_000):
        f.write('{\"id\":\"%016x\",\"t0\":%d,\"name\":\"Anonymous\",\"signed\":false,\"addr\":\"198.51.100.%d\",\"ua\":\"Other (curl 8.9)\",\"game\":\"start\"}\n' % (i, t0 + i * 50, i % 250))
        f.write('{\"id\":\"%016x\",\"t1\":%d}\n' % (i, t0 + i * 50 + 1000))
"
mb=$(( $(stat -c %s "$OUT/$day.jsonl") >> 20 ))
MSYS_NO_PATHCONV=1 docker cp "$OUT/$day.jsonl" "$NAME:$LOGDIR/$day.jsonl" > /dev/null
MSYS_NO_PATHCONV=1 docker exec -u 0 "$NAME" chmod 644 "$LOGDIR/$day.jsonl"
t=$(curl -s -o "$OUT/state2.json" -w '%{time_total}' -b "$JAR" "${BASE}connections/state")
expect "$(jget "$OUT/state2.json" "['count']" )" "$(( $(jget "$OUT/state1.json" "['count']") + 1000000 ))" "a ${mb} MB day file counted (${t} s)"
t=$(curl -s -o /dev/null -w '%{time_total}' -b "$JAR" "${BASE}connections/state")
ok "counted again, only what was added (${t} s)"
t=$(curl -s -o "$OUT/list-big.json" -w '%{time_total}' -b "$JAR" "${BASE}connections/list?address=198.51.100.249")
expect "$(jget "$OUT/list-big.json" "['total']")" 4000 "the list, one address out of the big day (${t} s)"
t=$(curl -s -o "$OUT/list-all.json" -w '%{time_total}' -b "$JAR" "${BASE}connections/list?limit=50")
ok "the whole week, first page: $(jget "$OUT/list-all.json" "['total']") connections, $(jget "$OUT/list-all.json" "['addresses']") addresses (${t} s)"
t=$(curl -s -o "$OUT/all.csv" -w '%{time_total}' -b "$JAR" "${BASE}connections/csv")
ok "the week's CSV streamed: $(wc -l < "$OUT/all.csv") lines, $(( $(stat -c %s "$OUT/all.csv") >> 20 )) MB (${t} s)"
MSYS_NO_PATHCONV=1 docker exec -u 0 "$NAME" rm -f "$LOGDIR/$day.jsonl"
rm -f "$OUT/$day.jsonl" "$OUT/all.csv"

echo "2. Hosting and joining"
for m in $(curl -s "${BASE}mp/matches" | py "import json,sys; print(' '.join(x['id'] for x in json.load(sys.stdin)['matches']))"); do
    adm -o /dev/null -X POST -d "id=$m" "${BASE}mp/end"
done
expect "$(host "$(rid)" | cut -d' ' -f1)" 403 "mp/create without an Origin"
expect "$(host "$(rid)" "http://evil.example" | cut -d' ' -f1)" 403 "mp/create from another site"
r1=$(host "$(rid)" "$ORIGIN"); r2=$(host "$(rid)" "$ORIGIN"); r3=$(host "$(rid)" "$ORIGIN")
expect "${r1%% *} ${r2%% *}" "200 200" "two made-up browsers host a match each"
expect "${r3%% *}" 409 "a third from the same address ($(echo "$r3" | grep -o 'Your network[^"]*' | head -c 60)...)"
M1=$(echo "$r1" | grep -o '"id":"[0-9a-f]*"' | cut -d'"' -f4)
M2=$(echo "$r2" | grep -o '"id":"[0-9a-f]*"' | cut -d'"' -f4)
expect "$(ticket "$(rid)" "$M1" | tail -1)" 403 "mp/ticket without an Origin"
n200=0; n429=0
for i in $(seq 1 60); do
    c=$(ticket "$(rid)" "$M1" "$ORIGIN" | tail -1)
    [ "$c" = 200 ] && n200=$((n200 + 1)); [ "$c" = 429 ] && n429=$((n429 + 1))
done
expect "$n200 $n429" "50 10" "60 tickets from made-up browsers: 50 given, 10 refused"
ws() { curl -s -o /dev/null -w '%{http_code}' --max-time 3 -H "Connection: Upgrade" -H "Upgrade: websocket" -H "Sec-WebSocket-Version: 13" \
    -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" "$@" "http://$HOST/system/cstrike-ws?ticket=0"; }
expect "$(ws)" 403 "the WebSocket without an Origin"
expect "$(ws -H "Origin: http://evil.example")" 403 "the WebSocket from another site"
expect "$(ws -H "Origin: $ORIGIN")" 101 "the WebSocket from the gateway's page (then closed: no ticket)"

echo "3. Heartbeats"
playing() { curl -s "$BASE" | grep -o 'Players: [0-9]* playing' | grep -o '[0-9]*'; }
p0=$(playing)
FAKE=$(rid)
curl -s -o /dev/null -b "csplayer=$FAKE" -H "Origin: $ORIGIN" -H 'Content-Type: application/json' \
    -d "{\"match\":\"$M2\",\"status\":\"Playing\",\"name\":\"Fakey\",\"fps\":240,\"map\":\"de_dust2\"}" "${BASE}heartbeat"
expect "$(playing)" "$p0" "a page claiming a match it has no ticket in isn't playing"
curl -s "$BASE" | grep -q "Fakey" && ok "its report stays (listed, not in the match)" || ok "its report isn't listed"

echo "4. Behind a trusted proxy"
expect "$(adm -o /dev/null -w '%{http_code}' -X POST -d keepDays=30 --data-urlencode "proxies=$YOU" "${BASE}connections/settings")" 200 "trust $YOU"
curl -s -b "$JAR" -H 'X-Forwarded-For: 192.0.2.66' -H 'X-Forwarded-For: 203.0.113.9' "${BASE}connections/state" > "$OUT/xff.json"
expect "$(jget "$OUT/xff.json" "['you']")" 203.0.113.9 "two X-Forwarded-For lines: the proxy's own (the last) believed"
login() { curl -s -o /dev/null -w '%{http_code}' -H "X-Forwarded-For: $1" -d password=wrong-guess "${BASE}admin/login"; }
codes=""; for i in 1 2 3 4 5 6; do codes="$codes $(login 203.0.113.50)"; done
echo "  six wrong admin logins from 203.0.113.50:$codes"
expect "$(login 203.0.113.50)" 429 "203.0.113.50 locked out"
c=$(login 203.0.113.51)
[ "$c" != 429 ] && ok "203.0.113.51, behind the same proxy, isn't ($c)" || bad "203.0.113.51 locked out too"
same() { curl -s -o /dev/null -w '%{http_code}' -X POST -H "Host: gateway-internal:8088" -H "Origin: https://cs.example.com" "$@" "${BASE}player/signout"; }
expect "$(same -H 'X-Forwarded-Host: cs.example.com')" 200 "Host rewritten, X-Forwarded-Host from the trusted proxy"
expect "$(same)" 403 "Host rewritten, no X-Forwarded-Host"
adm -X POST -d keepDays=30 -d proxies= "${BASE}connections/settings" > /dev/null
expect "$(same -H 'X-Forwarded-Host: cs.example.com')" 403 "X-Forwarded-Host from anyone else"
fi

if $IDLE; then
    echo "5. A socket that pings and never joins (about 12 minutes)"
    [ -n "$M1" ] && adm -o /dev/null -X POST -d "id=$M1" "${BASE}mp/end"
    if [ -z "$M2" ]; then
        r=$(host "$(rid)" "$ORIGIN"); M2=$(echo "$r" | grep -o '"id":"[0-9a-f]*"' | cut -d'"' -f4)
        echo "  hosted match $M2"
    fi
    sleep 65   # 2's tickets from this address have expired
    T=$(ticket "$(rid)" "$M2" "$ORIGIN" | head -1 | grep -o '"ticket":"[0-9a-f]*"' | cut -d'"' -f4)
    [ -n "$T" ] && ok "a ticket into $M2" || bad "no ticket into $M2"
    java "$ROOT/spike/metrics/PingSocket.java" "ws://$HOST/system/cstrike-ws?ticket=$T" "$ORIGIN" 720 | tee "$OUT/ping.txt"
    grep -q "closed 4000" "$OUT/ping.txt" && ok "the match closed the socket" || bad "the socket stayed open"
    curl -s "${BASE}mp/matches" | grep -q "\"$M2\"" && bad "match $M2 still running" || ok "match $M2 ended"
    MSYS_NO_PATHCONV=1 docker logs "$NAME" 2>&1 | grep "\[match $M2\] ended" | tail -1
fi
for m in $M1 $M2; do adm -o /dev/null -X POST -d "id=$m" "${BASE}mp/end"; done

echo
[ "$FAILS" = 0 ] && echo "All checks passed" || echo "$FAILS checks failed"
exit "$FAILS"
