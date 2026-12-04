#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# One match, one browser with HD models and one with the original ones, in headless Chrome against
# a test gateway whose data has cstrike_hd/:
#   bash spike/browser-client/hd-match-test.sh [BASE] [OUTDIR]
# Browser A (HD) hosts de_dust2 with bots; browser B (Original) joins. Both pick a team and a class,
# watch a teammate from behind while dead (the player models), stay a minute or so (the server
# checks each client's player models against its bounds as it connects: an HD player it refused
# would be dropped), then open the buy menu in the next round (the weapons' pictures).
# Screenshots of each in OUTDIR/hd and OUTDIR/original; the match's player count at the end.
set -u
B="${1:-http://127.0.0.1:18141/system/cstrike}"
OUT="${2:-$(mktemp -d)}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
export HL_CHROME_GPU=1 HL_CALL_TIMEOUT=300 HL_WINDOW="${HL_WINDOW:-1280,800}"
mkdir -p "$OUT"
rm -f "$OUT/match-id"
J="java $ROOT/spike/browser-client/tools/CsCheck.java"

CREATE='(async()=>{for(let i=0;i<60;i++){const r=await fetch("/system/cstrike/mp/create",{method:"POST",body:new URLSearchParams({map:"de_dust2",timeLimit:"30",roundTime:"1",freezeTime:"0",buyTime:"1",bots:"8",name:"HDHost"})});const j=await r.json();if(j.id){localStorage.setItem("mt",j.id);return j.id}if(!/getting ready/.test(j.error||""))return JSON.stringify(j);await new Promise(s=>setTimeout(s,1000))}return "no match"})()'
INMAP='new Promise(res=>{const t=setInterval(()=>{if(window.hl&&hl.map&&load.phase==="playing"){clearInterval(t);res(JSON.stringify({inMapS:+(performance.now()/1000).toFixed(1),models:report.models,hdMounted:FS.analyzePath("/rwdir/cstrike_hd/pak_hd.pk3").exists}))}},200)})'
PLAYERS='fetch("/system/cstrike/mp/matches").then(r=>r.json()).then(j=>{const m=(j.matches||[]).find(x=>x.id===(new URLSearchParams(location.search)).get("match"));return m?"match players "+m.players:"match gone"})'
STILL='JSON.stringify({phase:load.phase,map:hl.map,overlay:(document.getElementById("overlay").innerText||"").replace(/\s+/g," ").slice(0,120)})'
# In the match: a team and a class, a teammate watched while dead, the buy menu in the next round
NOHINT='document.head.insertAdjacentHTML("beforeend","<style>#mouseHint{visibility:hidden!important}</style>"),"no mouse hint"'
PLAY=("eval:$INMAP" "eval:$NOHINT" "wait:6" "cmd:jointeam 2" "wait:2" "shot:class-menu" "key:5:100" "wait:4" "shot:chase"
  "wait:70" "cmd:buy" "wait:1.5" "shot:buy-menu" "key:4:100" "wait:1.5" "shot:buy-rifles" "key:escape:100" "wait:1" "key:escape:100"
  "wait:2" "shot:in-game" "eval:$STILL" "eval:$PLAYERS" "log:15")

# A: HD (a new browser's default), hosts
$J "$CHROME" "$B/" "$OUT/hd" \
  "wait:3" 'eval:localStorage.setItem("cs.matchName","HDPlayer"),"named"' "eval:$CREATE" \
  'evalsave:match-id:localStorage.getItem("mt")' \
  'eval:location.href="/system/cstrike/play?match="+localStorage.getItem("mt")+"&named=1&models=hd","to the match"' "wait:2" \
  "${PLAY[@]}" > "$OUT/hd.log" 2>&1 &
a=$!
for i in $(seq 1 60); do [ -s "$OUT/hd/match-id" ] && break; sleep 1; done
ID=$(tr -d '"' < "$OUT/hd/match-id")
echo "match $ID"
sleep 8
# B: Original, joins
$J "$CHROME" "$B/" "$OUT/original" \
  "wait:2" 'eval:localStorage.setItem("cs.matchName","OrigPlayer"),localStorage.setItem("cs.models","original"),"named"' \
  "go:/system/cstrike/play?match=$ID&named=1" "wait:2" \
  "${PLAY[@]}" > "$OUT/original.log" 2>&1
wait $a
for f in hd original; do
  echo "== $f"
  grep -E "eval|rror|kick|Bad file|dropped" "$OUT/$f.log" | grep -v 'eval (async\|eval localStorage' | sed -E 's/^(\[[^]]*\]) eval .* = /\1 /' | cut -c1-240
done
echo "out: $OUT"
