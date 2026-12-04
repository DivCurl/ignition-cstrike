#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Install the module on one or more Ignition versions in Docker and play a match on each one: a new
# gateway with the game data (its packs built), the start page in headless Chrome, Host and Play on
# de_dust2, a second Chrome joining by the match's link, both picking a team and spawning, then both
# clicking Leave. Prints a summary table for the README's compatibility section.
#
# Usage: scripts/test-ignition-versions.sh <version>... [options]   (Windows: Git Bash)
#
#   e.g.  scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2
#
# Options:
#   --port PORT     host port for the test gateways (default 18140)
#   --map MAP       the match's map (default de_dust2)
#   --seconds N     how long to give a page to join its match (default 40)
#   --keep          keep each gateway running afterwards (default: delete it)
#   --signed        test the newest -signed.modl (-ign2027-signed.modl for 2027.x)
#   --chrome PATH   Google Chrome (default: its usual place on Windows, macOS, or google-chrome)
#   --profile P     under a test bed profile (average, low, full): the gateway held to its CPU and
#                   memory (setup-ignition-container --profile) and both browsers run through the
#                   test bed (CS_TESTBED; docs/building.md, "Testing on an average machine")
#
# Each version runs in its own container, cstrike-test-<version>, one after another; an existing
# container of that name is deleted. Images not yet on this machine are downloaded (about 1.5 GB
# each). The game data comes from assets/cstrike-data (scripts/import-game-data.sh) and the bots'
# navigation files from assets/cstrike-navs. Needs Java 17 or later on the PATH and Google Chrome
# (spike/browser-client/tools/CsCheck.java, which lets Chrome pick its DevTools ports). Screenshots
# and logs go to spike/browser-client/runs/versions-<version>/.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

VERSIONS=()
PORT=18140
MAP=de_dust2
WAIT=40
KEEP=false
SIGNED=false
CHROME=""
PROFILE=""
while [ $# -gt 0 ]; do
    case "$1" in
        --port)    PORT="$2"; shift ;;
        --map)     MAP="$2"; shift ;;
        --seconds) WAIT="$2"; shift ;;
        --keep)    KEEP=true ;;
        --signed)  SIGNED=true ;;
        --chrome)  CHROME="$2"; shift ;;
        --profile) PROFILE="$2"; shift ;;
        -*) die "unknown option $1" ;;
        *)  VERSIONS+=("$1") ;;
    esac
    shift
done
[ ${#VERSIONS[@]} -gt 0 ] || { sed -n '5,30p' "$0"; exit 1; }

require_docker
command -v java >/dev/null 2>&1 || die "java not found on the PATH (needed for the browser test)"
if [ -z "$CHROME" ]; then
    for c in "/c/Program Files/Google/Chrome/Application/chrome.exe" \
             "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" google-chrome; do
        if [ -x "$c" ] || command -v "$c" >/dev/null 2>&1; then CHROME="$c"; break; fi
    done
fi
[ -n "$CHROME" ] || die "Google Chrome not found (use --chrome)"
chrome="$CHROME"; [ -x "$CHROME" ] && chrome="$(hostpath "$CHROME")"
CHECK="$(hostpath "$ROOT/spike/browser-client/tools/CsCheck.java")"
export HL_WINDOW="${HL_WINDOW:-1280,800}"
# Under a profile the browsers go through the test bed, which sets their viewport as well
[ -z "$PROFILE" ] || export CS_TESTBED="$PROFILE"

# The module for a version: the 2027.x build for 2027.x gateways (which refuse 8.3-declared modules)
modl_for() {
    local v="$1" pattern f
    case "$v" in
        2027*)
            pattern='cstrike-perspective-v*-ign2027.modl'
            $SIGNED && pattern='cstrike-perspective-v*-ign2027-signed.modl'
            f=$(ls -t "$ROOT"/ignition-module/build/$pattern 2>/dev/null | head -1 || true)
            [ -n "$f" ] || die "no -ign2027 module for $v (ignition-module/package-cstrike-modl.ps1 -Target 2027)"
            echo "$f" ;;
        *) find_modl "" "$SIGNED" ;;
    esac
}

# The page's view of its game: map, client state (2: in the level), page phase, bar
STATE="JSON.stringify({k:'%s',map:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,phase:load.phase,where:document.getElementById('where').textContent})"
# The start page loaded: its title, Host and Play enabled, the maps offered, the game data's status
PAGE="JSON.stringify({k:'page',title:document.title,host:!!document.getElementById('mpHost')&&!document.getElementById('mpHost').disabled,maps:document.getElementById('mpMap')?document.getElementById('mpMap').options.length:0})"
# Dismiss the first visit's master-password dialog (Not Now); keep the game in this tab
NOTNOW="document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
# A field of the last {k:KEY,...} result in a CsCheck log
field() { grep "\"k\":\"$2\"" "$1" 2>/dev/null | tail -1 | sed 's/.* = //' | sed -n "s/.*\"$3\":\"\{0,1\}\([^\",}]*\).*/\1/p"; }
# The start page's Matches and Players cards, as text
cards() { curl -s "$1" | python -I "$(hostpath "$ROOT/spike/gateway/matches-card.py")"; }

rows=()
failed=0
for v in "${VERSIONS[@]}"; do
    name="cstrike-test-${v//[^A-Za-z0-9]/-}"
    modl=$(modl_for "$v")
    base="http://127.0.0.1:$PORT/system/cstrike/"
    runs="$ROOT/spike/browser-client/runs/versions-$v"
    echo
    echo "=== Ignition $v ($name, port $PORT, $(basename "$modl")) ==="
    busy=$(docker ps --filter "publish=$PORT" --format '{{.Names}}' | grep -vx "$name" || true)
    [ -z "$busy" ] || die "port $PORT is in use by container '$busy' (docker rm -f $busy, or use --port)"
    t0=$SECONDS
    setup_opts=(--image "$v" --port "$PORT" --modl "$modl" -y)
    $SIGNED && setup_opts+=(--signed)
    [ -n "$PROFILE" ] && setup_opts+=(--profile "$PROFILE")
    if ! "$ROOT/scripts/setup-ignition-container.sh" "$name" "${setup_opts[@]}"; then
        rows+=("| Ignition $v | Fail | Module did not start or its packs weren't built (docker logs $name) |")
        failed=$((failed + 1))
        $KEEP || docker rm -f "$name" >/dev/null 2>&1 || true
        continue
    fi
    ready=$((SECONDS - t0))
    jre=$(docker exec "$name" sh -c "$IGN/lib/runtime/jre-nix/bin/java -version 2>&1" | head -1 | sed -E 's/.*version "([^"]+)".*/\1/' || true)
    health=$(curl -s "${base}health" || true)
    echo "  health: $health"
    rm -rf "$runs"; mkdir -p "$runs"

    # The host: the start page, a name, the map, Host and Play; Counter-Terrorists (2) and the class
    # menu's auto-select (5); Leave once the guest has gone
    set +e
    java "$CHECK" "$chrome" "$base" "$(hostpath "$runs/host")" wait:4 "eval:$PAGE" shot:start \
        "eval:$NOTNOW;document.getElementById('mpName').value='Host1';document.getElementById('mpMap').value='$MAP';document.getElementById('mpHost').click();'clicked'" \
        "wait:$WAIT" "cmd:jointeam 2" wait:2 key:5:100 wait:10 shot:host "eval:$(printf "$STATE" host)" \
        wait:40 "eval:document.getElementById('btnLeave').click();'left'" wait:6 "eval:JSON.stringify({k:'back',url:location.pathname})" \
        > "$runs/host.log" 2>&1 &
    hostpid=$!
    id=""
    for i in $(seq 1 90); do
        id=$(curl -s "${base}mp/matches" | python -c "import json,sys; m=json.load(sys.stdin).get('matches',[]); print(m[0]['id'] if m else '')" 2>/dev/null || true)
        [ -n "$id" ] && break
        sleep 1
    done
    echo "  match: ${id:-none}"
    if [ -n "$id" ]; then
        # The guest: the shared link, the name dialog, Terrorists (1) and auto-select, Leave
        sleep 10
        java "$CHECK" "$chrome" "${base}join?match=$id" "$(hostpath "$runs/guest")" wait:4 \
            "eval:$NOTNOW;document.getElementById('nameAsk').value='Guest2';document.getElementById('nameOk').click();'joined'" \
            "wait:$WAIT" "cmd:jointeam 1" wait:2 key:5:100 wait:10 shot:guest "eval:$(printf "$STATE" guest)" \
            wait:20 "eval:document.getElementById('btnLeave').click();'left'" wait:6 "eval:JSON.stringify({k:'back',url:location.pathname})" \
            > "$runs/guest.log" 2>&1 &
        guestpid=$!
        sleep $((WAIT + 24)); both=$(cards "$base"); echo "  while both play: $both"
        wait $guestpid
    fi
    wait $hostpid
    sleep 3; after=$(cards "$base"); echo "  after both left: $after"
    set -e

    for who in host guest; do grep -E '"k":|TIMED|EXCEPTION [^W]' "$runs/$who.log" 2>/dev/null | cut -c1-240 | sed "s/^/  $who /"; done
    errlines=$(docker logs "$name" 2>&1 | grep -E 'CStrike' | grep -E '\| E \[|Exception' || true)
    errors=$(printf '%s' "$errlines" | grep -c . || true)
    echo "  module errors in the gateway log: $errors"
    [ -z "$errlines" ] || printf '%s\n' "$errlines" | head -5 | cut -c1-300 | sed 's/^/    /'

    checks=()
    [[ "$health" == *'"status":"ready"'* ]] || checks+=("packs not ready")
    [ "$(field "$runs/host.log" page host)" = "true" ] && [ "$(field "$runs/host.log" page maps)" -gt 0 ] 2>/dev/null || checks+=("start page")
    [ -n "$id" ] || checks+=("no match made")
    for who in host guest; do
        [ "$(field "$runs/$who.log" "$who" map)" = "$MAP" ] && [ "$(field "$runs/$who.log" "$who" cs)" = "2" ] || checks+=("$who not in the level")
        [ "$(field "$runs/$who.log" back url)" = "/system/cstrike/" ] || checks+=("$who's Leave")
    done
    # Both on their teams in the match's own log, and a round under way (each spawned with it)
    tight="${both// /}"   # the card's text, spaces left out ("CT 1 : Host1")
    [[ "$tight" == *"CT1:Host1"* && "$tight" == *"T1:Guest2"* && "$both" == *"Round "* ]] || checks+=("teams not in the match's log")
    rest="${after//Playing For/}"
    [[ "$after" == *"0 / "* && "$rest" != *"Playing"* && "$rest" != *"Loading"* ]] || checks+=("still listed as playing after Leave")
    [ "${errors:-0}" -eq 0 ] || checks+=("$errors module errors logged")

    gw="Ignition $v gateway (Docker, Linux, Java ${jre:-?})"
    if [ ${#checks[@]} -eq 0 ]; then
        rows+=("| $gw | Tested | A $MAP match hosted from the start page and joined by a second browser by its link; both on a team and spawned, then both left. Packs ready ${ready} s after the container was made |")
        echo "  PASS"
    else
        rows+=("| $gw | Fail | $(IFS=';'; echo "${checks[*]}" | sed 's/;/, /g') (spike/browser-client/runs/versions-$v) |")
        failed=$((failed + 1))
        echo "  FAIL: ${checks[*]}"
    fi
    echo "  took $((SECONDS - t0))s"
    if $KEEP; then
        echo "  kept: ${base} (docker rm -f $name to remove)"
        PORT=$((PORT + 1))
    else
        docker rm -f "$name" >/dev/null
    fi
done

echo
[ -z "$PROFILE" ] || { echo "Under test bed profile $(profile_field "$PROFILE" label): the browsers and the gateway."; echo; }
echo "| Gateway | Status | Notes |"
echo "|---|---|---|"
printf '%s\n' "${rows[@]}"
[ "$failed" -eq 0 ] || { echo; echo "$failed version(s) failed."; exit 1; }
