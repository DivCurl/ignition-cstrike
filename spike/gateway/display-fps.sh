#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# What the picture's size costs: the frame rate in a bot match on de_dust2 on a 4K screen at 200%
# (a 1920x1080 page at devicePixelRatio 2), with the Player bar's Resolution at Native (3840x2090,
# one game pixel per screen pixel) and at Half (1920x1045), on a GPU. The frame rate cap is off
# (Frame Rate: Display), so the game runs at headless Chrome's own rate (120 Hz) where the GPU and
# CPU keep up: a size that costs too much shows as fewer frames. (Switching off Chrome's frame limit
# and VSync as well gave about 53 fps at either size on either GPU, whatever the game's own limits:
# headless Chrome's pacing, not the GPU, so that's no measure.) Three 10 s samples standing at the
# spawn, then three while turning. Leaves and ends its match after each.
#
# Usage: spike/gateway/display-fps.sh GPU [PORT] [OUT]
#   GPU: 5090 (the default adapter, unthrottled: the test bed's "full") or radeon (the integrated
#   Radeon under the test bed's average v2 CPU throttle, 1.5x, Chrome on the frequency CCD; the
#   adapter's LUID, low part, in RADEON_LUID: it changes at every boot). PORT default 18144, OUT
#   spike/gateway/runs/display-fps. The average profile's 60 Hz display isn't applied: the point is
#   the cost, not whether a 60 Hz display is filled.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
GPU="${1:?GPU: 5090 or radeon}"
PORT="${2:-18144}"
OUT="${3:-$ROOT/spike/gateway/runs/display-fps}"
BASE="http://127.0.0.1:$PORT/system/cstrike/"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
CHECK="$ROOT/spike/browser-client/tools/CsCheck.java"
export HL_CHROME_GPU=1 HL_WINDOW=1942,1178
ARGS="--force-device-scale-factor=2"
CPU=1
if [ "$GPU" = radeon ]; then
    [ -n "${RADEON_LUID:-}" ] || { echo "RADEON_LUID: the integrated Radeon's adapter LUID (low part)"; exit 1; }
    ARGS="$ARGS --use-adapter-luid=0,$RADEON_LUID"
    CPU=1.5
fi
export HL_CHROME_ARGS="$ARGS"
FPS="eval:new Promise(r=>{const f=hl.frames,t=performance.now();setTimeout(()=>r(((hl.frames-f)*1000/(performance.now()-t)).toFixed(1)+' fps at '+document.getElementById('canvas').width+'x'+document.getElementById('canvas').height),10000)})"
for res in native half; do
    dir="$OUT/$GPU-$res"
    rm -rf "$dir"; mkdir -p "$dir"
    echo "== $GPU $res ($ARGS, cpu x$CPU)"
    run=(java "$CHECK" "$CHROME" "$BASE" "$dir" wait:4 \
        "eval:localStorage.setItem('cs.fps','display');document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null;document.getElementById('csRes').value='$res';document.getElementById('mpMap').value='de_dust2';document.getElementById('mpName').value='FpsCheck';document.getElementById('mpBotFill').value='8';document.getElementById('mpHost').click();'clicked'" \
        wait:45 "cmd:jointeam 2" wait:2 key:5:100 wait:6 "cpu:$CPU" \
        "$FPS" "$FPS" "$FPS" shot:standing \
        "cmd:+right" "$FPS" "$FPS" "$FPS" "cmd:-right" shot:turned "cpu:1" \
        "eval:document.getElementById('btnLeave').click();'left'" wait:5 \
        "eval:fetch('mp/matches').then(r=>r.json()).then(j=>Promise.all(j.matches.filter(m=>!m.ended).map(m=>fetch('mp/end',{method:'POST',body:new URLSearchParams({id:m.id})}).then(r=>r.status)))).then(a=>'ended '+a)")
    if [ "$GPU" = radeon ]; then
        # Chrome on the frequency CCD (logical CPUs 16-31), as the test bed runs it
        # (this shell's own affinity first: Java and Chrome inherit it)
        ( read -r wp < /proc/$BASHPID/winpid
          powershell.exe -NoProfile -Command "(Get-Process -Id $wp).ProcessorAffinity = [IntPtr]4294901760" \
            && "${run[@]}" ) > "$dir/run.log" 2>&1
    else
        "${run[@]}" > "$dir/run.log" 2>&1
    fi
    grep -E "fps at|TIMEOUT|rror" "$dir/run.log" | sed 's/^/  /'
done
