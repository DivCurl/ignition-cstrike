#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The game's HUD at 1080p and 4K: a bot match on de_dust2 from the start page of a test gateway, in
# headless Chrome on the GPU, once per screen: 1920x1080 at devicePixelRatio 1, 3840x2160 at 1, and
# 3840x2160 at 2 (a 1920x1080 window at 2x). For each, screenshots of the HUD (health, armor, money,
# ammo, radar), the buy menu, the scoreboard, a chat line with the chat input open, and the HUD again
# once the bots have fought a while (the kill notices). Leaves and ends its match after each.
#
# (Headless Chrome's window holds a frame: the window sizes below leave a 1920x1080 or 3840x2160 page.)
#
# Usage: spike/gateway/hud-check.sh [PORT] [OUT] [PROFILES]
#   PORT default 18144, OUT spike/gateway/runs/hud, PROFILES default "1080p 4k 4k-dpr2".
# Environment: HUD_SCALE, a hud_scale to set once in the game (the comparison with another value;
# unset, the play page's own); CHROME. The profiles run one at a time (each hosts its own match).
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT="${1:-18144}"
OUT="${2:-$ROOT/spike/gateway/runs/hud}"
PROFILES="${3:-1080p 4k 4k-dpr2}"
BASE="http://127.0.0.1:$PORT/system/cstrike/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_CHROME_GPU=1

for prof in $PROFILES; do
    case "$prof" in
        1080p)   export HL_WINDOW=1942,1178 HL_CHROME_ARGS="--force-device-scale-factor=1" ;;
        4k)      export HL_WINDOW=3862,2258 HL_CHROME_ARGS="--force-device-scale-factor=1" ;;
        4k-dpr2) export HL_WINDOW=1942,1178 HL_CHROME_ARGS="--force-device-scale-factor=2" ;;
        *) echo "unknown profile $prof"; exit 1 ;;
    esac
    scale=()
    [ -n "${HUD_SCALE:-}" ] && scale=("cmd:hud_scale $HUD_SCALE")
    dir="$OUT/$prof"
    rm -rf "$dir"; mkdir -p "$dir"
    echo "== $prof ($HL_WINDOW, $HL_CHROME_ARGS)"
    java "$CHECK" "$CHROME" "$BASE" "$dir" wait:4 \
        "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('mpMap').value='de_dust2';document.getElementById('mpName').value='HudCheck';document.getElementById('mpBotFill').value='10';document.getElementById('mpHost').click();'clicked'" \
        wait:45 \
        "cmd:jointeam 2" wait:2 key:5:100 wait:4 "${scale[@]}" \
        "eval:[innerWidth,innerHeight,devicePixelRatio,hl.width,hl.height,document.getElementById('canvas').width].join(' ')" \
        "cmd:hud_scale" "log:3" \
        wait:3 shot:1-hud \
        key:b:100 wait:2 shot:2-buymenu key:0:100 wait:1 \
        keydown:tab wait:1.5 shot:3-scoreboard keyup:tab wait:1 \
        "cmd:say Checking the HUD at this size" wait:1 key:y:100 wait:1 "type:a message being typed" wait:1 shot:4-chat key:enter:100 \
        wait:40 shot:5-hud-later \
        "eval:document.getElementById('btnLeave').click();'left'" wait:5 \
        "eval:fetch('mp/matches').then(r=>r.json()).then(j=>Promise.all(j.matches.filter(m=>!m.ended).map(m=>fetch('mp/end',{method:'POST',body:new URLSearchParams({id:m.id})}).then(r=>r.status)))).then(a=>'ended '+a)" \
        > "$dir/run.log" 2>&1
    grep -E "eval \[|hud_scale|screenshot|TIMEOUT" "$dir/run.log" | sed 's/^/  /'
done
