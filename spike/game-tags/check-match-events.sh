#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Compiles MatchEventsCheck.java into the gateway's package beside the built classes (after
# mvn -o -pl gateway -am package) and runs it: the stats a match's log lines should give.
# Usage: spike/game-tags/check-match-events.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
M2="$HOME/.m2/repository"
SEP=":"; W=echo; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";"; W="cygpath -w" ;; esac   # Windows Java wants Windows paths
jars=$($W "$(ls "$M2"/org/slf4j/slf4j-api/*/slf4j-api-*.jar | head -1)")
for j in ignitionsdk/ignition-common ignitionsdk/gateway-api; do
    jars="$jars$SEP$($W "$(ls "$M2"/com/inductiveautomation/$j/8.3.1/*.jar | head -1)")"
done
CP="$($W "$ROOT/ignition-module/gateway/target/classes")$SEP$($W "$ROOT/ignition-module/server/target/classes")$SEP$jars"
OUT="$ROOT/spike/game-tags/build/check"
rm -rf "$OUT"; mkdir -p "$OUT"
javac -d "$OUT" -cp "$CP" "$ROOT/spike/game-tags/MatchEventsCheck.java"
java -cp "$($W "$OUT")$SEP$CP" com.cstrike.gateway.MatchEventsCheck
