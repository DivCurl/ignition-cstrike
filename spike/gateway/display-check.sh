#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The picture's size and the spectator's view at 1080p and 4K: a bot match on de_dust2 from the start
# page of a test gateway, in headless Chrome on the GPU, once per screen (the profiles of
# hud-check.sh, plus 4k-dpr1.5: a 2560x1440 window at 1.5x, Windows' 150% on a 4K screen). For each:
# the page's and the engine's sizes (CSS, canvas, drawing buffer, vid_width, hud_scale), then the
# player dies (kill) with the bots alive and spectates with the picture-in-picture inset showing
# (spec_pip_internal 1, the default; toggled off and on again with spec_pip t)
# (its own kill notice, a suicide, ends at the screen's right edge), and screenshots every few
# seconds while the bots fight (their kill notices). Leaves and ends its match after each.
#
# Usage: spike/gateway/display-check.sh [PORT] [OUT] [PROFILES]
#   PORT default 18144, OUT spike/gateway/runs/display, PROFILES default "1080p 4k 4k-dpr2 4k-dpr1.5".
# Environment: RES (the Player bar's Resolution: native, the default, or half); CHROME.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PORT="${1:-18144}"
OUT="${2:-$ROOT/spike/gateway/runs/display}"
PROFILES="${3:-1080p 4k 4k-dpr2 4k-dpr1.5}"
RES="${RES:-native}"
BASE="http://127.0.0.1:$PORT/system/cstrike/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_CHROME_GPU=1
SIZES="eval:(()=>{const c=document.getElementById('canvas');return ['css',innerWidth,innerHeight,'dpr',window.devicePixelRatio,'canvas css',c.style.width,c.style.height,'canvas',c.width,c.height,'buffer',GLctx.drawingBufferWidth,GLctx.drawingBufferHeight,'page',hl.width,hl.height].join(' ')})()"

for prof in $PROFILES; do
    case "$prof" in
        1080p)     export HL_WINDOW=1942,1178 HL_CHROME_ARGS="--force-device-scale-factor=1" ;;
        4k)        export HL_WINDOW=3862,2258 HL_CHROME_ARGS="--force-device-scale-factor=1" ;;
        4k-dpr2)   export HL_WINDOW=1942,1178 HL_CHROME_ARGS="--force-device-scale-factor=2" ;;
        4k-dpr1.5) export HL_WINDOW=2582,1538 HL_CHROME_ARGS="--force-device-scale-factor=1.5" ;;
        *) echo "unknown profile $prof"; exit 1 ;;
    esac
    dir="$OUT/$prof"
    rm -rf "$dir"; mkdir -p "$dir"
    echo "== $prof ($HL_WINDOW, $HL_CHROME_ARGS, $RES)"
    shots=()
    for i in 01 02 03 04 05 06 07 08 09 10 11 12; do shots+=(wait:4 "shot:notices-$i"); done
    java "$CHECK" "$CHROME" "$BASE" "$dir" wait:4 \
        "eval:document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('csRes').value='$RES';document.getElementById('mpMap').value='de_dust2';document.getElementById('mpName').value='DisplayCheck';document.getElementById('mpBotFill').value='12';document.getElementById('mpHost').click();'clicked'" \
        wait:45 \
        "cmd:jointeam 2" wait:2 key:5:100 wait:4 \
        "$SIZES" "cmd:vid_width; vid_height; hud_scale; con_fontscale; con_fontsize" "log:5" \
        shot:1-alive \
        "cmd:kill" wait:1 shot:2-notice-own wait:5 \
        "eval:hl.cmd('spec_pip_internal');'pip'" "log:1" \
        shot:2-spectator-pip \
        "cmd:spec_pip t" wait:2 shot:3-spectator-pip-toggled \
        "cmd:spec_pip t" wait:2 shot:4-spectator-pip-again \
        "${shots[@]}" \
        "eval:document.getElementById('btnLeave').click();'left'" wait:5 \
        "eval:fetch('mp/matches').then(r=>r.json()).then(j=>Promise.all(j.matches.filter(m=>!m.ended).map(m=>fetch('mp/end',{method:'POST',body:new URLSearchParams({id:m.id})}).then(r=>r.status)))).then(a=>'ended '+a)" \
        > "$dir/run.log" 2>&1
    grep -E "eval \(|\"(vid_|hud_scale|con_font|spec_pip)|TIMEOUT|rror" "$dir/run.log" | sed 's/^/  /'
done
