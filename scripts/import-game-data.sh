#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Copy your Counter-Strike game data into the standard layout the module reads, for a test gateway
# (scripts/setup-ignition-container.sh) or to copy into a gateway's user-lib/cstrike/ by hand.
#
# Usage: scripts/import-game-data.sh <your Half-Life folder> [destination]   (Windows: Git Bash,
#        or scripts\import-game-data.ps1)
#   <your Half-Life folder>  the one holding cstrike/ and valve/, e.g. Steam's steamapps/common/Half-Life
#   destination              default assets/cstrike-data
#
# Layout written:
#   cstrike/    Counter-Strike's data: maps, models, sounds, sprites, WADs, overviews, configs
#   valve/      the Half-Life data it builds on, less Half-Life's own maps
#   cstrike_hd/ the HD models, when the install has them (a default Steam install does): the HD
#               versions of Counter-Strike's own files only (the same name in cstrike/), less the
#               two teams Counter-Strike 1.6 doesn't have (militia, spetsnaz). The Player bar's
#               Models: HD; without it, players get the original models
#
# File and folder names are lower-cased (Steam's mix of cases; the gateway may run on Linux, where
# names are case-sensitive). Left out: the game's own Windows, Linux and macOS libraries and
# programs (the browser runs its own builds), valve/maps/ (Half-Life's campaign, 218 MB that
# Counter-Strike never opens) and valve/overviews/ (Half-Life deathmatch's map overviews).
# The Steam release with cstrike/steam.inf PatchVersion 1.1.2.7 is the one tested.
set -euo pipefail

[ $# -ge 1 ] || { sed -n '5,25p' "$0"; exit 1; }
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$1"
DEST="${2:-$ROOT/assets/cstrike-data}"

# The game folder named $1 (any case) under $SRC
game_dir() {
    local d
    for d in "$SRC"/*; do
        [ -d "$d" ] && [ "$(basename "$d" | tr '[:upper:]' '[:lower:]')" = "$1" ] && { echo "$d"; return; }
    done
}

# copy_game GAME [TOP-LEVEL FOLDER TO LEAVE OUT ...]: one game folder, lower-cased, without binaries
copy_game() {
    local game="$1" src n=0 f rel low top
    shift
    src="$(game_dir "$game")"
    [ -n "$src" ] || { echo "ERROR: no $game folder under $SRC" >&2; exit 1; }
    [ -f "$src/liblist.gam" ] || { echo "ERROR: $src has no liblist.gam (not a game folder?)" >&2; exit 1; }
    rm -rf "${DEST:?}/$game"
    mkdir -p "$DEST/$game"
    while IFS= read -r -d '' f; do
        rel="${f#"$src"/}"
        low="${rel,,}"
        case "$low" in
            *.dll|*.so|*.dylib|*.exe|*.icns) continue ;;
        esac
        top="${low%%/*}"
        [ "$top" != "$low" ] && [[ " $* " == *" $top "* ]] && continue
        [ "$top" != "$low" ] && mkdir -p "$DEST/$game/${low%/*}"
        cp -f "$f" "$DEST/$game/$low"
        n=$((n + 1))
    done < <(find "$src" -type f -print0)
    local maps=0 size ver
    [ -d "$DEST/$game/maps" ] && maps=$(find "$DEST/$game/maps" -maxdepth 1 -name '*.bsp' | wc -l | tr -d ' ')
    size=$(du -sm "$DEST/$game" | cut -f1)
    ver=$(sed -n 's/^PatchVersion=//p' "$DEST/$game/steam.inf" 2>/dev/null | tr -d '\r' || true)
    echo "$game: $n files, $maps maps, $size MB$([ -n "$ver" ] && echo ", version $ver") -> $DEST"
}

copy_game cstrike
copy_game valve maps overviews
[ -f "$DEST/cstrike/maps/de_dust2.bsp" ] || echo "WARNING: no cstrike/maps/de_dust2.bsp (incomplete install?)"
[ -f "$DEST/valve/halflife.wad" ] || echo "WARNING: no valve/halflife.wad (incomplete install?)"

# The HD models: each file that replaces one of cstrike/'s, lower-cased the same way
rm -rf "${DEST:?}/cstrike_hd"
hd="$(game_dir cstrike_hd)"
if [ -n "$hd" ]; then
    h=0; skipped=0
    while IFS= read -r -d '' f; do
        low="${f#"$hd"/}"
        low="${low,,}"
        case "$low" in
            models/player/militia/*|models/player/spetsnaz/*|gfx/vgui/militia.tga|gfx/vgui/spetsnaz.tga) skipped=$((skipped + 1)); continue ;;
        esac
        [ -f "$DEST/cstrike/$low" ] || { skipped=$((skipped + 1)); continue; }
        mkdir -p "$DEST/cstrike_hd/$(dirname "$low")"
        cp -f "$f" "$DEST/cstrike_hd/$low"
        h=$((h + 1))
    done < <(find "$hd" -type f -print0)
    echo "cstrike_hd: $h files, $(du -sm "$DEST/cstrike_hd" | cut -f1) MB (HD models; $skipped files that aren't Counter-Strike's own left out)"
else
    echo "cstrike_hd: not in this install (the HD models are optional; players get the original ones)"
fi
