#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Install a new build of the module into a running test gateway, restart it (accepting a new
# signing certificate when the gateway asks), and wait until its games are ready.
#
# Usage: scripts/deploy-module.sh <container-name> [--modl FILE] [--signed]   (Windows: Git Bash,
#        or scripts\deploy-module.ps1)
#
#   --modl FILE   module to install (default: newest ignition-module/build/cstrike-perspective-v*.modl)
#   --signed      the newest -signed.modl instead
#
# The file keeps the name the gateway first installed, or the gateway reports the module missing.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '5,14p' "$0"; exit 1; }
NAME="$1"; shift
MODL=""
SIGNED=false
while [ $# -gt 0 ]; do
    case "$1" in
        --modl)   MODL="$2"; shift ;;
        --signed) SIGNED=true ;;
        *) die "unknown option $1" ;;
    esac
    shift
done

require_docker
require_container "$NAME"
modl=$(find_modl "$MODL" "$SIGNED")
port=$(container_port "$NAME")
[ -n "$port" ] || die "container '$NAME' doesn't publish the gateway port"
docker cp "$(hostpath "$modl")" "$NAME:$IGN/user-lib/modules/cstrike-perspective.modl"
copy_gamecode "$NAME" "$modl"   # the game code the module was built with
docker restart "$NAME" >/dev/null
echo "Module: $(basename "$modl"); restarting..."
commission "$port"   # a newly signed module needs its certificate accepted
wait_ready "$port"
