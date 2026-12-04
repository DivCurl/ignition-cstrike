#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# A match page's name, its hidden tab and its watchdog, in headless Chrome against a test gateway:
#   bash spike/browser-client/match-items-test.sh [BASE] [OUTDIR]
# 1. An anonymous player opens a match's link: the Join card asks a name; joined, the match lists it,
#    and the play bar has no Quick Save.
# 2. The tab "hidden" (document.hidden, no display frames, the page's own timers slowed to once a
#    second, as Chrome does): frames go on from the Worker's tick (about 20 a second), packets keep
#    going out, the sound is suspended. Visible again: one chain of display frames (the rate as before).
# 3. The match's packets dropped for 25 s: the watchdog closes the socket, a new one joins, play goes on.
# The match it starts ends with its time limit (2 minutes).
set -u
B="${1:-http://127.0.0.1:18092/system/cstrike}"
OUT="${2:-$(mktemp -d)}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
mkdir -p "$OUT"

CREATE="(async()=>{for(let i=0;i<40;i++){const r=await fetch('/system/cstrike/mp/create',{method:'POST',body:new URLSearchParams({map:'crossfire',timeLimit:'2',name:'Host'})});const j=await r.json();if(j.id){localStorage.setItem('mt',j.id);return j.id}await new Promise(s=>setTimeout(s,1000))}return 'no match'})()"
STATE="JSON.stringify({phase:load.phase,map:hl.map,fps:Math.round(hl.fps||0),frames:Module.cspace.frames,bg:Module.cspace.background,up:match.up,down:match.down,reconnects:match.reconnects,silences:match.silences,audio:[...audioContexts].map(c=>c.state).join(','),save:getComputedStyle(document.getElementById('btnSave')).display,overlay:document.getElementById('overlay').innerText.slice(0,80)})"
HIDE="(()=>{window.__raf=window.requestAnimationFrame;window.requestAnimationFrame=()=>0;window.__st=window.setTimeout;window.setTimeout=(f,ms,...a)=>window.__st(f,Math.max(ms||0,1000),...a);Object.defineProperty(document,'hidden',{configurable:true,get:()=>true});Object.defineProperty(document,'visibilityState',{configurable:true,get:()=>'hidden'});document.dispatchEvent(new Event('visibilitychange'));window.__f=[Module.cspace.frames,performance.now(),match.up];return 'hidden'})()"
RATE="(()=>{const s=(performance.now()-window.__f[1])/1000;return JSON.stringify({seconds:+s.toFixed(1),framesPerS:+((Module.cspace.frames-window.__f[0])/s).toFixed(1),upBytesPerS:Math.round((match.up-window.__f[2])/s),bg:Module.cspace.background,audio:[...audioContexts].map(c=>c.state).join(',')})})()"
SHOW="(()=>{window.requestAnimationFrame=window.__raf;window.setTimeout=window.__st;delete document.hidden;delete document.visibilityState;document.dispatchEvent(new Event('visibilitychange'));window.__f=[Module.cspace.frames,performance.now(),match.up];return 'visible '+document.hidden})()"
MARK="(()=>{window.__f=[Module.cspace.frames,performance.now(),match.up];return 'mark'})()"
CHAINS="new Promise(res=>{const raf=window.__raf||window.requestAnimationFrame;let last=Module.cspace.frames,max=0,n=0;const t0=performance.now();const f=()=>{const d=Module.cspace.frames-last;last=Module.cspace.frames;max=Math.max(max,d);n++;if(performance.now()-t0<3000)raf(f);else res('most frames in one display frame: '+max+' ('+n+' display frames)')};raf(f)})"
MUTE="(()=>{const ws=match.ws;ws.onmessage=()=>{};return 'dropping packets'})()"
PLAYERS="fetch('/system/cstrike/mp/matches').then(r=>r.json()).then(j=>JSON.stringify((j.matches||[]).find(m=>m.id===localStorage.getItem('mt'))||{}).slice(0,300))"

java "$ROOT/spike/browser-client/tools/CsCheck.java" "$CHROME" "$B/" "$OUT" \
  "wait:2" "eval:$CREATE" \
  "eval:location.href='/system/cstrike/play?match='+localStorage.getItem('mt'), 'opening the link'" \
  "wait:3" "eval:$STATE" "shot:join-card" \
  "eval:document.getElementById('nameIn').value='Tester One',document.getElementById('nameForm').requestSubmit(),'joined'" \
  "wait:40" "eval:$STATE" "eval:$PLAYERS" "shot:joined" \
  "eval:$MARK" "wait:10" "eval:$RATE" \
  "eval:$HIDE" "wait:15" "eval:$RATE" \
  "eval:$CHAINS" "eval:$SHOW" "wait:10" "eval:$RATE" "eval:$CHAINS" "eval:$STATE" \
  "eval:$MUTE" "wait:30" "eval:$STATE" "eval:$PLAYERS" "shot:after-watchdog" 2>&1 | tee "$OUT/raw.log" | grep -E "eval|rror" | sed -E 's/^(\[[^]]*\]) eval .{0,20}.* = / /' | cut -c1-600
echo "out: $OUT"
