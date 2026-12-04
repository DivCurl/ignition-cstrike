#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# HD models, in headless Chrome against a test gateway whose data has cstrike_hd/:
#   bash spike/browser-client/hd-test.sh [BASE] [OUTDIR]
# 1. A new browser: the start page's Models is HD; a match's play page (no models= in its address)
#    mounts the hd pack at /rwdir/cstrike_hd/ and writes fs_mount_hd "1"; the engine's search paths
#    put cstrike_hd/pak_hd.pk3 over cstrike/. Download size and time to the map at 20 Mbit/s.
# 2. The same browser chooses Original: kept after a reload (the page's default is HD), the play
#    page mounts no hd pack, fs_mount_hd "0". Download size and time at 20 Mbit/s, a new browser.
# 3. A match with one HD and one Original player (both stay in it: the server's player model
#    bounds check), with screenshots of each: the class menu's pictures and a bot in chase view.
# Without cstrike_hd on the gateway (remove it, let the packs rebuild), run hd-fallback-test.sh.
set -u
B="${1:-http://127.0.0.1:18141/system/cstrike}"
OUT="${2:-$(mktemp -d)}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
export HL_CHROME_GPU=1 HL_CALL_TIMEOUT=300 HL_WINDOW="${HL_WINDOW:-1280,800}"
mkdir -p "$OUT"
J="java $ROOT/spike/browser-client/tools/CsCheck.java"

# A match on de_dust2 with bots, made from a page of the gateway (the id kept in localStorage "mt")
CREATE='(async()=>{for(let i=0;i<60;i++){const r=await fetch("/system/cstrike/mp/create",{method:"POST",body:new URLSearchParams({map:"de_dust2",timeLimit:"30",roundTime:"9",freezeTime:"0",bots:"6",name:"Host"})});const j=await r.json();if(j.id){localStorage.setItem("mt",j.id);return j.id}if(!/getting ready/.test(j.error||""))return JSON.stringify(j);await new Promise(s=>setTimeout(s,1000))}return "no match"})()'
# Waits until the engine is in the map; then what came, how long it took, and the HD facts
INMAP='new Promise(res=>{const t=setInterval(()=>{if(window.hl&&hl.map&&load.phase==="playing"){clearInterval(t);res(JSON.stringify({inMapS:+(performance.now()/1000).toFixed(1),receivedMB:+(CsPacks.stats.received/1e6).toFixed(1),fromStoreMB:+(CsPacks.stats.fromStore/1e6).toFixed(1),models:report.models,hdFile:FS.analyzePath("/rwdir/cstrike_hd/pak_hd.pk3").exists,vfs:new TextDecoder().decode(FS.readFile("/rwdir/cstrike/vfs.cfg")).trim()}))}},200)})'
PLAYERS='fetch("/system/cstrike/mp/matches").then(r=>r.json()).then(j=>{const m=(j.matches||[]).find(x=>x.id===localStorage.getItem("mt"));return m?"people "+m.people+", players "+m.players:"match gone"})'
SELECT='JSON.stringify({value:document.getElementById("csModels").value,hdDisabled:document.getElementById("csModels").options[1].disabled,title:document.getElementById("csModels").title,stored:localStorage.getItem("cs.models")})'

echo "== 1. a new browser: HD by default, 20 Mbit/s"
$J "$CHROME" "$B/" "$OUT/hd" \
  "wait:3" "eval:$SELECT" "eval:localStorage.setItem(\"cs.matchName\",\"HDPlayer\"),\"named\"" "eval:$CREATE" \
  "clear:indexeddb" "net:20" \
  'eval:location.href="/system/cstrike/play?match="+localStorage.getItem("mt")+"&named=1","to the match"' "wait:2" \
  "eval:$INMAP" "net:off" "cmd:fs_path" "wait:1" "log:40" \
  "cmd:jointeam 2" "wait:2" "shot:class-menu" "key:5:100" "wait:6" "shot:in-game" \
  "eval:$PLAYERS" 2>&1 | tee "$OUT/hd.log" | grep -E "eval|rror|cstrike_hd|search|Path|\.pk3|/$" | cut -c1-400

echo "== 2. Original kept; a new browser set to Original, 20 Mbit/s"
$J "$CHROME" "$B/" "$OUT/original" \
  "wait:3" 'eval:(()=>{const s=document.getElementById("csModels");s.value="original";s.dispatchEvent(new Event("change"));return "chose "+localStorage.getItem("cs.models")})()' \
  'eval:location.reload(),"reload"' "wait:3" "eval:$SELECT" \
  "eval:localStorage.setItem(\"cs.matchName\",\"OrigPlayer\"),\"named\"" "eval:$CREATE" \
  "clear:indexeddb" "net:20" \
  'eval:location.href="/system/cstrike/play?match="+localStorage.getItem("mt")+"&named=1","to the match"' "wait:2" \
  "eval:$INMAP" "net:off" "cmd:fs_path" "wait:1" "log:40" \
  "cmd:jointeam 2" "wait:2" "shot:class-menu" "key:5:100" "wait:6" "shot:in-game" \
  "eval:$PLAYERS" 2>&1 | tee "$OUT/original.log" | grep -E "eval|rror|cstrike_hd|search|Path|\.pk3|/$" | cut -c1-400
echo "out: $OUT"
