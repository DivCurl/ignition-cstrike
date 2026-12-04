#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Players, passwords and the gateway's limits, against a test gateway over HTTP:
#   1. the browser's cookie (csplayer): made on the first page, kept, a bad one replaced
#   2. sign-in: a new pair asks first, create, sign out, sign in again from another browser (the
#      name's case ignored), wrong passwords counted until the address is locked out, per address
#   3. new players: five every 5 minutes from one address
#   4. the name in matches: a ticket's name, the signed-in player's name over a typed one
#   5. stats: stats/me, the leaderboard and its opt-in
#   6. a signed-in player's settings on the gateway (store/), and anonymous browsers refused
#   7. the play password: what it guards, its lockout per address
#   8. cross-site requests: POSTs, PUTs and the WebSocket from another site's page, hosting and
#      joining without an Origin
#   9. the per-address limits: one match per browser, half the match cap per address, 10 tickets
#      waiting per browser, 50 per address
#  10. the admin login and its lockout per address
# Players' addresses: the script lists this machine as a trusted proxy and sends each made-up
# player's address in X-Forwarded-For (10.77.R.n, R new each run), so lockouts are per player as
# behind a real proxy; the setting is cleared at the end.
#
# Usage: bash spike/players-test.sh [BASE] [CONTAINER]
#   BASE default http://127.0.0.1:18144/system/cstrike, CONTAINER cstrike-test-fix (for the admin's
#   setup code in its log; afterwards the script logs in with the password it set).
# Run it last in a session, on a test gateway only: it creates players, sets the master password,
# and its lockouts hold for 5 minutes. Starts a few matches (the server's warm-up may take a minute)
# and ends them.
set -u
B="${1:-http://127.0.0.1:18144/system/cstrike}"
NAME="${2:-cstrike-test-fix}"
ORIGIN="$(echo "$B" | sed -E 's#^(https?://[^/]+).*#\1#')"
WS="$(echo "$ORIGIN" | sed 's#^http#ws#')/system/cstrike-ws"
MASTER="players-test-pw"
PLAYPW="players-play-pw"
T="$(mktemp -d)"
pass=0; fail=0
check() {   # name, expected, actual
  if [ "$2" = "$3" ]; then pass=$((pass+1)); echo "ok   $1"; else fail=$((fail+1)); echo "FAIL $1: expected [$2] got [$3]"; fi
}
has() {     # name, pattern: the last body has it
  if grep -q -- "$2" "$T/body"; then pass=$((pass+1)); echo "ok   $1"; else fail=$((fail+1)); echo "FAIL $1: no [$2] in $(head -c 200 "$T/body")"; fi
}
code() { curl -s -o "$T/body" -w '%{http_code}' "$@"; }
hex() { head -c16 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
setcookie() { tr -d '\r' < "$T/head" | sed -n "s/^[Ss]et-[Cc]ookie: $1=\([^;]*\).*/\1/p" | tail -1; }
R=$((RANDOM % 250 + 1))
at() { echo "X-Forwarded-For: 10.77.$R.$1"; }   # a made-up player's address
ADM=""

# 0. The admin: the setup code from the gateway's log on a fresh gateway, else the password set before
if curl -s "$B/admin/state" | grep -q '"setupRequired":true'; then
  setup=$(MSYS_NO_PATHCONV=1 docker logs "$NAME" 2>&1 | grep -o 'setup code for the master password[^:]*: [A-Z0-9-]*' | tail -1 | sed 's/.*: //')
  curl -s -D "$T/head" -o /dev/null -X POST --data-urlencode "code=$setup" --data-urlencode "password=$MASTER" "$B/admin/setup"
  ADM=$(setcookie csadmin)
else
  curl -s -D "$T/head" -o /dev/null -X POST --data-urlencode "password=$MASTER" "$B/admin/login"
  ADM=$(setcookie csadmin)
fi
[ -n "$ADM" ] || { echo "Couldn't set or log in with the master password ($MASTER): not a fresh test gateway?"; exit 1; }
A="Cookie: csadmin=$ADM"
code -H "$A" "$B/connections/state" > /dev/null
ME=$(sed -n 's/.*"you":"\([^"]*\)".*/\1/p' "$T/body")
DAYS=$(sed -n 's/.*"keepDays":\([0-9]*\).*/\1/p' "$T/body")
check "admin: this machine trusted as a proxy ($ME)" 200 "$(code -H "$A" -X POST --data "keepDays=${DAYS:-30}&proxies=$ME" "$B/connections/settings")"
code -H "$A" -H "$(at 1)" "$B/connections/state" > /dev/null
has "X-Forwarded-For believed from it" "\"you\":\"10.77.$R.1\""
code -H "$A" "$B/admin/state" > /dev/null
STORE=$(sed -n 's/.*"storeMb":\([0-9]*\).*/\1/p' "$T/body"); TOTAL=$(sed -n 's/.*"totalMb":\([0-9]*\).*/\1/p' "$T/body")

# 1. The browser's cookie
curl -s -D "$T/head" -o "$T/start.html" "$B/"
P1=$(setcookie csplayer)
check "first page: a browser id" 1 "$(echo "$P1" | grep -cE '^[0-9a-f]{32}$')"
tr -d '\r' < "$T/head" | grep -i '^set-cookie: csplayer=' > "$T/line"
check "the cookie: HttpOnly, SameSite=Lax, the module's path" 111 "$(grep -c HttpOnly "$T/line")$(grep -c 'SameSite=Lax' "$T/line")$(grep -c 'Path=/system/cstrike' "$T/line")"
grep -q 'class="who">Anonymous' "$T/start.html"; check "start page: anonymous" 0 $?
curl -s -D "$T/head" -o /dev/null -H "Cookie: csplayer=$P1" "$B/"
check "the cookie kept" "" "$(setcookie csplayer)"
curl -s -D "$T/head" -o /dev/null -H "Cookie: csplayer=not-an-id" "$B/"
check "a bad cookie replaced" 1 "$(setcookie csplayer | grep -cE '^[0-9a-f]{32}$')"

# 2. Sign-in (from player address 2; another browser at address 3)
N="t$(hex | head -c8)"; PW="secret-$(hex | head -c6)"
C="Cookie: csplayer=$P1"; X2="$(at 2)"
check "a bad name" 400 "$(code -H "$C" -H "$X2" -X POST --data "name=a<b&password=$PW" "$B/player/signin")"
check "a short password" 400 "$(code -H "$C" -H "$X2" -X POST --data "name=$N&password=123" "$B/player/signin")"
check "a new pair asks first (1st guess)" 200 "$(code -H "$C" -H "$X2" -X POST --data "name=$N&password=$PW" "$B/player/signin")"
has "  new: true" '"new":true'
check "create (2nd)" 200 "$(code -D "$T/head" -H "$C" -H "$X2" -X POST --data "name=$N&password=$PW&create=1" "$B/player/signin")"
has "  created: true" '"created":true'
S1=$(setcookie cssignin)
check "  the sign-in's cookie" 1 "$(echo "$S1" | grep -c .)"
curl -s -o "$T/start.html" -H "Cookie: csplayer=$P1; cssignin=$S1" "$B/"
grep -q "class=\"who signed\">$N<" "$T/start.html"; check "start page: signed in" 0 $?
check "sign out" 200 "$(code -D "$T/head" -H "Cookie: csplayer=$P1; cssignin=$S1" -X POST "$B/player/signout")"
check "  the cookie cleared" "" "$(setcookie cssignin)"
P2=$(hex)
NU=$(echo "$N" | tr a-z A-Z)
check "sign in from another browser, the name in capitals" 200 "$(code -D "$T/head" -H "Cookie: csplayer=$P2" -H "$(at 3)" -X POST --data "name=$NU&password=$PW" "$B/player/signin")"
has "  the same player" '"created":false'
S2=$(setcookie cssignin)
check "a wrong password asks to create (3rd)" 200 "$(code -H "$C" -H "$X2" -X POST --data "name=$N&password=wrong-guess-1" "$B/player/signin")"
has "  new: true" '"new":true'
code -H "$C" -H "$X2" -X POST --data "name=$N&password=wrong-guess-2" "$B/player/signin" > /dev/null
code -H "$C" -H "$X2" -X POST --data "name=$N&password=wrong-guess-3" "$B/player/signin" > /dev/null
check "a sixth guess locked out" 429 "$(code -H "$C" -H "$X2" -X POST --data "name=$N&password=wrong-guess-4" "$B/player/signin")"
check "the right password locked out too" 429 "$(code -H "$C" -H "$X2" -X POST --data "name=$N&password=$PW" "$B/player/signin")"
check "another address signs in" 200 "$(code -H "Cookie: csplayer=$P2" -H "$(at 3)" -X POST --data "name=$N&password=$PW" "$B/player/signin")"

# 3. New players: five every 5 minutes from an address (address 4)
X4="$(at 4)"; got=""
for i in 1 2 3 4 5; do
  got="$got$(code -H "$C" -H "$X4" -X POST --data "name=n$(hex | head -c6)&password=$PW&create=1" "$B/player/signin")"
done
check "five new players from one address" 200200200200200 "$got"
check "a sixth refused" 429 "$(code -H "$C" -H "$X4" -X POST --data "name=n$(hex | head -c6)&password=$PW&create=1" "$B/player/signin")"
has "  as too many new players" 'new players'

# 4. The name in matches (a match hosted from address 5)
X5="$(at 5)"; H1=$(hex)
host() {   # browser, address header: the HTTP code (retries while the server gets ready)
  local c
  for _ in $(seq 1 60); do
    c=$(code -H "Cookie: csplayer=$1" -H "$2" -H "Origin: $ORIGIN" -X POST --data "map=de_dust2&bots=0&name=Host" "$B/mp/create")
    grep -q 'getting ready' "$T/body" || { echo "$c"; return; }
    sleep 2
  done
  echo timeout
}
check "host a match" 200 "$(host "$H1" "$X5")"
M1=$(sed -n 's/.*"id":"\([^"]*\)".*/\1/p' "$T/body")
J1=$(hex)
check "a ticket with a name" 200 "$(code -H "Cookie: csplayer=$J1" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=$M1&name=Tester" "$B/mp/ticket")"
has "  under that name" '"name":"Tester"'
check "a ticket without a name" 400 "$(code -H "Cookie: csplayer=$J1" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=$M1" "$B/mp/ticket")"
check "a ticket with a bad name" 400 "$(code -H "Cookie: csplayer=$J1" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=$M1&name=%3Cb%3E" "$B/mp/ticket")"
check "a signed-in player's ticket" 200 "$(code -H "Cookie: csplayer=$P2; cssignin=$S2" -H "$(at 3)" -H "Origin: $ORIGIN" -X POST --data "id=$M1&name=Other" "$B/mp/ticket")"
has "  under the sign-in name" "\"name\":\"$N\""
check "a ticket for no match" 404 "$(code -H "Cookie: csplayer=$J1" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=nomatch&name=Tester" "$B/mp/ticket")"

# 5. Stats
code -H "Cookie: csplayer=$P1" "$B/stats/me" > /dev/null; has "stats/me: anonymous" '"signedIn":false'
code -H "Cookie: csplayer=$P2; cssignin=$S2" "$B/stats/me" > /dev/null; has "stats/me: signed in" "\"name\":\"$N\""
check "leaderboard opt-in: anonymous refused" 403 "$(code -H "Cookie: csplayer=$P1" -X POST --data "on=true" "$B/stats/leaderboard")"
check "leaderboard opt-in" 200 "$(code -H "Cookie: csplayer=$P2; cssignin=$S2" -X POST --data "on=true" "$B/stats/leaderboard")"
code -H "Cookie: csplayer=$P2; cssignin=$S2" "$B/stats/me" > /dev/null; has "  kept" '"leaderboard":true'
check "the leaderboard" 200 "$(code "$B/stats/leaderboard")"
has "  a list" '"rows":\['
check "leaderboard opt-in from another site" 403 "$(code -H "Cookie: csplayer=$P2; cssignin=$S2" -H "Origin: http://evil.example" -X POST --data "on=false" "$B/stats/leaderboard")"
check "gametags/state: admin only" 403 "$(code "$B/gametags/state")"

# 6. A signed-in player's settings on the gateway
SC="Cookie: csplayer=$P2; cssignin=$S2"
check "store: a file written" 204 "$(code -H "$SC" -X PUT --data-binary 'bind x "say hi"' "$B/store/test.cfg")"
code -H "$SC" "$B/store/test.cfg" > /dev/null; has "  and read back" 'say hi'
code -H "$SC" "$B/store" > /dev/null; has "  and listed" '"test.cfg"'
check "store: anonymous refused" 403 "$(code -H "Cookie: csplayer=$P1" "$B/store")"
check "store: no browser id refused" 403 "$(code -H "Cookie: cssignin=$S2" "$B/store")"
check "store: a bad file name" 400 "$(code -H "$SC" -X PUT --data-binary 'x' "$B/store/x.exe")"
head -c 1048577 /dev/zero > "$T/big"
check "store: over 1 MB" 413 "$(code -H "$SC" -X PUT --data-binary @"$T/big" "$B/store/big.cfg")"
check "store: deleted" 204 "$(code -H "$SC" -X DELETE "$B/store/test.cfg")"

# 7. The play password
check "play password on" 200 "$(code -H "$A" -X POST --data "storeMb=$STORE&totalMb=$TOTAL&playRequired=true&playPassword=$PLAYPW" "$B/admin/settings")"
code -H "Cookie: csplayer=$P1" "$B/admin/state" > /dev/null; has "  the page is told" '"playAllowed":false'
check "  game data needs it" 401 "$(code -H "Cookie: csplayer=$P1" "$B/packs/0000000000000000/index.json")"
check "  sign-in needs it" 401 "$(code -H "Cookie: csplayer=$P1" -H "$(at 6)" -X POST --data "name=$N&password=$PW" "$B/player/signin")"
check "  a match ticket needs it" 401 "$(code -H "Cookie: csplayer=$J1" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=$M1&name=Tester" "$B/mp/ticket")"
check "  the admin plays without it" 200 "$(code -H "Cookie: csplayer=$J1; csadmin=$ADM" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=$M1&name=Tester" "$B/mp/ticket")"
X7="$(at 7)"; got=""
for i in 1 2 3 4 5; do got="$got$(code -H "$X7" -X POST --data "password=wrong-play-$i" "$B/auth")"; done
check "five wrong play passwords" 401401401401401 "$got"
check "a sixth locked out" 429 "$(code -H "$X7" -X POST --data "password=$PLAYPW" "$B/auth")"
check "another address: the right one" 200 "$(code -D "$T/head" -H "$(at 8)" -X POST --data "password=$PLAYPW" "$B/auth")"
PASS=$(setcookie cspass)
check "  with its pass, sign-in works" 200 "$(code -H "Cookie: csplayer=$P1; cspass=$PASS" -H "$(at 8)" -X POST --data "name=$N&password=$PW" "$B/player/signin")"
check "play password off" 200 "$(code -H "$A" -X POST --data "storeMb=$STORE&totalMb=$TOTAL&playRequired=false&playPassword=" "$B/admin/settings")"

# 8. Cross-site requests
E="Origin: http://evil.example"
check "a POST from another site" 403 "$(code -H "$C" -H "$E" -X POST --data "name=$N&password=$PW" "$B/player/signin")"
check "a PUT from another site" 403 "$(code -H "$SC" -H "$E" -X PUT --data-binary 'x' "$B/store/x.cfg")"
check "a DELETE from another site" 403 "$(code -H "$SC" -H "$E" -X DELETE "$B/store/x.cfg")"
check "hosting without an Origin" 403 "$(code -H "Cookie: csplayer=$(hex)" -H "$(at 9)" -X POST --data "map=de_dust2" "$B/mp/create")"
check "hosting from another site" 403 "$(code -H "Cookie: csplayer=$(hex)" -H "$(at 9)" -H "$E" -X POST --data "map=de_dust2" "$B/mp/create")"
check "a ticket without an Origin" 403 "$(code -H "Cookie: csplayer=$J1" -H "$X5" -X POST --data "id=$M1&name=Tester" "$B/mp/ticket")"
wsget() { curl -s -o /dev/null -w '%{http_code}' -m 3 --http1.1 -H "Connection: Upgrade" -H "Upgrade: websocket" \
  -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: $(head -c16 /dev/urandom | base64)" "$@"; }
check "the WebSocket from another site" 403 "$(wsget -H "$E" "$(echo "$WS" | sed 's#^ws#http#')?ticket=x")"
check "the WebSocket without an Origin" 403 "$(wsget "$(echo "$WS" | sed 's#^ws#http#')?ticket=x")"
code -H "Cookie: csplayer=$J1" -H "$X5" -H "Origin: $ORIGIN" -X POST --data "id=$M1&name=Tester" "$B/mp/ticket" > /dev/null
TK=$(sed -n 's/.*"ticket":"\([^"]*\)".*/\1/p' "$T/body")
check "the WebSocket from this gateway's page" 101 "$(wsget -H "Origin: $ORIGIN" "$(echo "$WS" | sed 's#^ws#http#')?ticket=$TK")"

# 9. Per-address limits (hosting from address 10)
X10="$(at 10)"; H2=$(hex); H3=$(hex); H4=$(hex)
CAP=$(curl -s "$B/" | sed -n 's/.*Matches: [0-9]* \/ \([0-9]*\).*/\1/p' | head -1)
PER=$(( ${CAP:-4} / 2 )); [ "$PER" -lt 1 ] && PER=1
check "host a match" 200 "$(host "$H2" "$X10")"
M2=$(sed -n 's/.*"id":"\([^"]*\)".*/\1/p' "$T/body")
check "a second from the same browser" 409 "$(host "$H2" "$X10")"
MS="$M2"; n=1
while [ "$n" -lt "$PER" ]; do
  H=$(hex); c=$(host "$H" "$X10"); n=$((n+1))
  check "another browser, the same address ($n of $PER)" 200 "$c"
  MS="$MS $(sed -n 's/.*"id":"\([^"]*\)".*/\1/p' "$T/body")"
done
check "one more from the address: over its share of $CAP" 409 "$(host "$H4" "$X10")"
has "  as its network's share" 'Your network'
got=""
for i in $(seq 1 10); do got="$got$(code -H "Cookie: csplayer=$H3" -H "$(at 11)" -H "Origin: $ORIGIN" -X POST --data "id=$M2&name=Joiner" "$B/mp/ticket")"; done
check "ten tickets for one browser" "$(printf '200%.0s' $(seq 1 10))" "$got"
check "  an eleventh refused" 429 "$(code -H "Cookie: csplayer=$H3" -H "$(at 11)" -H "Origin: $ORIGIN" -X POST --data "id=$M2&name=Joiner" "$B/mp/ticket")"
ok=0
for b in 1 2 3 4; do
  J=$(hex)
  for i in $(seq 1 10); do
    [ "$(code -H "Cookie: csplayer=$J" -H "$(at 11)" -H "Origin: $ORIGIN" -X POST --data "id=$M2&name=Joiner" "$B/mp/ticket")" = 200 ] && ok=$((ok+1))
  done
done
check "fifty tickets from one address (five browsers)" 40 "$ok"
check "  a fifty-first refused" 429 "$(code -H "Cookie: csplayer=$(hex)" -H "$(at 11)" -H "Origin: $ORIGIN" -X POST --data "id=$M2&name=Joiner" "$B/mp/ticket")"
check "  another address still gets one" 200 "$(code -H "Cookie: csplayer=$(hex)" -H "$(at 12)" -H "Origin: $ORIGIN" -X POST --data "id=$M2&name=Joiner" "$B/mp/ticket")"
for m in $M1 $MS; do code -H "Cookie: csplayer=$H1; csadmin=$ADM" -X POST --data "id=$m" "$B/mp/end" > /dev/null; done
code "$B/mp/matches" > /dev/null
check "the matches ended" 0 "$(grep -o '"ended":false' "$T/body" | wc -l | tr -d ' ')"

# 10. The admin login
X13="$(at 13)"; got=""
for i in 1 2 3 4 5; do got="$got$(code -H "$X13" -X POST --data "password=wrong-master-$i" "$B/admin/login")"; done
check "five wrong master passwords" 401401401401401 "$got"
check "the right one locked out" 429 "$(code -H "$X13" -X POST --data "password=$MASTER" "$B/admin/login")"
check "another address logs in" 200 "$(code -H "$(at 14)" -X POST --data "password=$MASTER" "$B/admin/login")"
check "admin pages: not without the login" 403 "$(code "$B/connections/state")"

check "trusted proxies cleared" 200 "$(code -H "$A" -X POST --data "keepDays=${DAYS:-30}&proxies=" "$B/connections/settings")"
echo "passed $pass, failed $fail"
rm -rf "$T"
[ "$fail" = 0 ]
