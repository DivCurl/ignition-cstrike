#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The metrics history's thinning, bounds and restarts on a synthetic clock, and the connection
# log's address handling (spike/metrics/HistoryCheck.java), against the gateway's compiled classes.
# Usage: spike/metrics/history-check.sh   (after mvn -o -pl gateway -am compile)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd -W 2>/dev/null || pwd)"
CLASSES="$ROOT/ignition-module/gateway/target/classes"
M2="$(cygpath -m "$HOME/.m2/repository" 2>/dev/null || echo "$HOME/.m2/repository")"
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";" ;; *) SEP=":" ;; esac
CP="$CLASSES$SEP$M2/org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar$SEP$M2/jakarta/servlet/jakarta.servlet-api/5.0.0/jakarta.servlet-api-5.0.0.jar"
OUT="$ROOT/spike/metrics/runs/history-check"
mkdir -p "$OUT/classes"
javac -nowarn -d "$OUT/classes" -cp "$CP" "$ROOT/spike/metrics/HistoryCheck.java"
java -cp "$OUT/classes$SEP$CP" com.cstrike.gateway.HistoryCheck "$OUT"
