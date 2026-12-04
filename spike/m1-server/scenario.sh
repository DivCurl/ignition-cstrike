#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
# M1 server benchmark helper (spike/m1-server): see docs/building.md, Server benchmark.
# scenario.sh CONTAINER HOSTPORT BOTS SLOTS BROWSERS SECONDS NAME
set -u
C=$1; HP=$2; BOTS=$3; SLOTS=$4; NB=$5; SECS=$6; NAME=$7
R="$(cd "$(dirname "$0")/../.." && pwd)"
LOG=$R/server/run/bridge/$NAME.log
MSYS_NO_PATHCONV=1 docker exec $C pkill -f MatchBridge >/dev/null 2>&1
MSYS_NO_PATHCONV=1 docker exec -e CS_BIND=0.0.0.0 -e CS_BOTS=$BOTS -e CS_SLOTS=$SLOTS -e CS_NAVS=/m1/navs $C \
  /usr/local/bin/ignition/lib/runtime/jre/bin/java -Xms512m -Xmx2g -cp "/m1/classes:/m1/lib/*" MatchBridge /m1/modules /data /tmp/matches 18144 > $LOG 2>&1 &
BP=$!
until grep -q "WebSocket on\|Exception" $LOG; do sleep 1; done
if [ "$NB" -gt 0 ]; then
  cd $R && CS_BRIDGE=ws://127.0.0.1:$HP/ HL_CHROME_GPU=1 bash spike/browser-client/match-test.sh $NB $SECS $NAME
else
  sleep $SECS
fi
MSYS_NO_PATHCONV=1 docker exec $C pkill -f MatchBridge >/dev/null 2>&1
wait $BP 2>/dev/null
echo "$NAME: $(bash "$(dirname "$0")/summ.sh" $LOG 60)"
echo "$NAME: kills $(grep -c ' killed ' $LOG), by or of browsers $(grep ' killed ' $LOG | grep -c '"P[0-9]<'), rounds $(grep -c 'Round_End' $LOG), joined $(grep -c 'joined: ' $LOG), entered $(grep -c 'P[0-9]<[0-9]*><ID_LAN><>" entered' $LOG)"
