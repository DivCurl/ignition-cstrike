#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Copy the game data (the cstrike and valve folders) and the bots' navigation files
# (assets/cstrike-navs, from spike/browser-client/analyze-maps.sh) into a running test gateway's user-lib/cstrike/.
#
# Usage: scripts/deploy-assets.sh <container-name> [--data DIR]
#        (Windows: Git Bash, or scripts\deploy-assets.ps1)
#
#   --data DIR      game data in the standard layout (default assets/cstrike-data; create it with
#                   scripts/import-game-data.sh)
#
# The module notices the data, waits until the copy has finished and builds the browsers' packs;
# new or changed data gets new packs without a restart.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '5,14p' "$0"; exit 1; }
NAME="$1"; shift
DATA="$ROOT/assets/cstrike-data"
while [ $# -gt 0 ]; do
    case "$1" in
        --data) DATA="$2"; shift ;;
        *) die "unknown option $1" ;;
    esac
    shift
done

require_docker
require_container "$NAME"
copy_data "$NAME" "$DATA" "$ROOT/assets/cstrike-navs"
