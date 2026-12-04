#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# M0: copy the browser build (client/build/web/) and the test page into
# spike/browser-client/build/site/, which serve.py serves, and make the test data zip from the
# imported game data (scripts/import-game-data) unless it's there already, with the bots' navigation
# files in assets/cstrike-navs/ (analyze-maps.sh makes them).
#
# Usage: spike/browser-client/stage.sh [map ...]    (default de_dust2; a new map list remakes the zip)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WEB="$ROOT/client/build/web"
SITE="$ROOT/spike/browser-client/build/site"
mkdir -p "$SITE"
cp "$WEB"/*.wasm "$WEB/xash.js" "$SITE/"
cp "$ROOT/spike/browser-client/web/index.html" "$ROOT/spike/browser-client/web/loader.js" "$SITE/"
if [ ! -f "$SITE/cstrike-m0.zip" ] || [ $# -gt 0 ]; then
  python -I "$ROOT/spike/browser-client/make-test-data.py" --navs "$ROOT/assets/cstrike-navs" "$ROOT/assets/cstrike-data" \
    "$ROOT/client/build/cs16/extras.pk3" "$SITE/cstrike-m0.zip" "$@"
fi
ls -la "$SITE" | awk 'NR>1 && $9 != "." && $9 != ".." {print $5, $9}'
