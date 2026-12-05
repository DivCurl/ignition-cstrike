#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# A kick stays a kick: one player joins a match with one-minute rounds (the idle limit is then two
# minutes) and two bots, picks a team and stands still. The server kicks them as idle; the play
# page should show "Removed from the match" with the server's reason, and not rejoin on its own.
# Passes when the page shows that overlay 20 s after the kick, out of the level, with no rejoin
# made or due.
#
# Usage: spike/netstall/kick-test.sh GATEWAY
#   Environment: PLAYPW_FILE (the play password, as stall-test.sh), HL_TAG (default kick).
# Output: runs/kick-<tag>/
set -u
cd "$(dirname "$0")"
GWARG="$1"
case "$GWARG" in http://*|https://*) GW="${GWARG%/}" ;; *:*) GW="http://${GWARG%:80}" ;; *) GW="http://127.0.0.1:$GWARG" ;; esac
CHROME="${HL_CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
OUT="runs/kick-${HL_TAG:-kick}"
rm -rf "$OUT"
mkdir -p "$OUT"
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
R=$($C -H "Origin: $GW" -d "map=de_dust2&maxPlayers=4&bots=2&roundTime=1&freezeTime=0&fragLimit=0&timeLimit=0" "$GW/system/cstrike/mp/create")
ID=$(echo "$R" | sed -n 's/.*"id":"\([0-9a-f]*\)".*/\1/p')
[ -n "$ID" ] || { echo "no match: $R"; exit 1; }
echo "match $ID: one player standing still, the idle kick due about two minutes after spawning"
END='JSON.stringify({inLevel:!!match.inLevel,rejoins:match.rejoins,drops:match.drops,rejoin:match.rejoin,errors:report.errors,overlay:(document.getElementById("overlay")||{}).innerText||null})'
HL_WINDOW=800,600 java ../browser-client/tools/CsCheck.java "$CHROME" \
  "$GW/system/cstrike/" "$OUT/p1" wait:1 "eval:$PASS_JS" "eval:localStorage.setItem('cs.matchName','Idle'),'named'" \
  "go:/system/cstrike/play?match=$ID&named=1" wait:30 "cmd:jointeam 1" wait:2 key:5:100 \
  "until:Kicked with message|kicked from the game:240" wait:20 "eval:$END" shot:after > "$OUT/p1.log" 2>&1
R=$(grep -o ' = {"inLevel".*' "$OUT/p1.log" | tail -1 | cut -c4-)
echo "result: $R"
echo "match ended: $($C -H "Origin: $GW" -d "id=$ID" "$GW/system/cstrike/mp/end")"
# (the overlay's title is uppercased by its style, so innerText reads it in capitals)
ok=1
for want in '"inLevel":false' '"rejoins":0' '"auto":false' '"kick":true' 'kicked from the match' 'REMOVED FROM THE MATCH' 'Player idle'; do
  case "$R" in *"$want"*) ;; *) echo "missing: $want"; ok=0 ;; esac
done
[ $ok = 1 ] && { echo PASS; exit 0; }
echo FAIL
exit 1
