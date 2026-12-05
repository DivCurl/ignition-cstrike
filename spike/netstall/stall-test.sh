#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# What a stalled internet link does to a match: N headless browsers (CsCheck) join one match
# through stall-proxy.py, which freezes each match socket both ways on a schedule (TCP holds the
# bytes, as a real stalled line does, so the gateway's send queue fills). Each browser's last line
# says how its page ended (still playing, reconnected, "Connection lost", "Game closed") and its
# match numbers; the proxy's log has each socket's stalls and closes.
#
# Usage: spike/netstall/stall-test.sh GATEWAY [PLAYERS] [SECONDS] [SCHEDULE] [ONLY]
#   GATEWAY: a local port, or HOST:PORT (a gateway elsewhere). STALL_DIRECT=1: no proxy, the
#   browsers go straight to the gateway (a baseline). HL_NAME: the players' name prefix (Stall).
#   JOINWAIT: seconds from opening the page to choosing a team (25; longer where the first join
#   downloads over the internet). PROFILES=DIR: each browser's log and console go to DIR/p<n>
#   (its Chrome profile is a new temp one every run: a first-time player, downloading the data).
#   PLAYPW_FILE=FILE: the gateway's play password, read from FILE; the browsers get the pass cookie
#   it earns, never the password.
#   MAXPLAYERS (16) and BOTS (0): the match's size and its bots. KEEP_MATCH=1: the match isn't
#   ended at the end (a test of what the gateway does on its own).
#   e.g. spike/netstall/stall-test.sh 18092 2 180 40:12,100:25
#   SCHEDULE and ONLY as stall-proxy.py's. The proxy listens on 18143.
# Output: runs/<tag>/ (proxy.log, each browser's log and console)
set -u
cd "$(dirname "$0")"
GWPORT="$1"; N="${2:-2}"; SECS="${3:-180}"; SCHED="${4:-40:12,100:25}"; ONLY="${5:-1}"
PORT=18143
case "$GWPORT" in *:*) TARGET="$GWPORT" ;; *) TARGET="127.0.0.1:$GWPORT" ;; esac
GW="http://127.0.0.1:$PORT"
[ "${STALL_DIRECT:-}" = 1 ] && GW="http://${TARGET%:80}"
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/stall-$N-${SCHED//[:,]/_}${HL_TAG:+-$HL_TAG}"
rm -rf "$OUT"; mkdir -p "$OUT"
if [ "${STALL_DIRECT:-}" = 1 ]; then
  sleep 60 & PROXY=$!; echo "direct to $GW, no proxy" > "$OUT/proxy.log"
else
  python -I stall-proxy.py "$PORT" "$TARGET" "$SCHED" "$ONLY" > "$OUT/proxy.log" 2>&1 &
  PROXY=$!
fi
trap 'kill $PROXY 2>/dev/null' EXIT
sleep 1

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
R=$($C -H "Origin: $GW" -d "map=de_dust2&maxPlayers=${MAXPLAYERS:-16}&bots=${BOTS:-0}&fragLimit=0&timeLimit=0" "$GW/system/cstrike/mp/create")
ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
echo "match $ID, $N players for $SECS s through the proxy, stalls $SCHED"

END='JSON.stringify({p:P,clientState:Module._Host_EmscriptenClientState(),inLevel:!!match.inLevel,phase:load.phase,ended:load.endedTitle||null,quit:!!hl.quit,closed:match.closed,errors:report.errors,match:summary().match})'
for p in $(seq 1 "$N"); do
  turn=$([ $((p % 2)) -eq 0 ] && echo "+left" || echo "+right")
  HL_WINDOW=800,600 java ../browser-client/tools/CsCheck.java "$CHROME" \
    "$GW/system/cstrike/" "${PROFILES:-$OUT}/p$p" wait:1 "eval:$PASS_JS" "eval:localStorage.setItem('cs.matchName','${HL_NAME:-Stall}$p'),'named'" \
    "go:/system/cstrike/play?match=$ID&named=1" wait:"${JOINWAIT:-25}" \
    "cmd:jointeam $((p % 2 + 1))" wait:2 key:5:100 wait:3 \
    "cmd:cl_yawspeed $((40 + p * 10)); +forward; +attack; $turn" wait:"$SECS" \
    "eval:${END//P/$p}" > "$OUT/p$p.log" 2>&1 &
  sleep 2
done
wait $(jobs -p | grep -v "^$PROXY$") 2>/dev/null
for p in $(seq 1 "$N"); do echo "p$p: $(grep -o ' = {"p":.*' "$OUT/p$p.log" | tail -1 | cut -c4-)"; done
# The match goes now, not 10 minutes after its last player (this cookie jar is its host)
if [ "${KEEP_MATCH:-}" = 1 ]; then echo "match kept: $ID (end it with the cookie jar $JAR)"
else echo "match ended: $($C -H "Origin: $GW" -d "id=$ID" "$GW/system/cstrike/mp/end")"; fi
echo "--- proxy"; cat "$OUT/proxy.log"
