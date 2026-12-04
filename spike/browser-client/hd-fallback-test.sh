#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# HD models in the browser's store, then a gateway without them, in headless Chrome:
#   bash spike/browser-client/hd-fallback-test.sh CONTAINER [BASE] [OUTDIR]
# 1. The start page of a new browser gets the core with the HD pack quietly; choosing Original
#    removes the HD pack from the browser's store.
# 2. cstrike_hd is removed from the gateway's data (the packs are rebuilt without the hd pack): the
#    start page's HD option is disabled and Original shows, and a play page asked for HD
#    (models=hd) quietly plays the original models.
set -u
NAME="${1:?container}"
B="${2:-http://127.0.0.1:18141/system/cstrike}"
OUT="${3:-$(mktemp -d)}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
export HL_CHROME_GPU=1 HL_CALL_TIMEOUT=300 HL_WINDOW="${HL_WINDOW:-1280,800}"
mkdir -p "$OUT"
J="java $ROOT/spike/browser-client/tools/CsCheck.java"
SELECT='JSON.stringify({value:document.getElementById("csModels").value,hdDisabled:document.getElementById("csModels").options[1].disabled,title:document.getElementById("csModels").title,stored:localStorage.getItem("cs.models")})'
HELD='CsPacks.held().then(h=>JSON.stringify({hd:CsPacks.info("hd")?CsPacks.packState(h,"hd"):"no hd pack",core:CsPacks.packState(h,"core").done,line:document.getElementById("csData").innerText.replace(/\s+/g," ").slice(0,160)}))'
READY='new Promise(res=>{const t=setInterval(()=>{const l=document.getElementById("csData").innerText;if(/ready in this browser|stopped/.test(l)){clearInterval(t);res(l.replace(/\s+/g," ").slice(0,160))}},500)})'

echo "== 1. the HD pack in the store, then Original"
$J "$CHROME" "$B/" "$OUT/store" \
  "wait:2" "eval:$SELECT" "eval:$READY" "eval:$HELD" "shot:start-page" \
  "go:/system/cstrike/data" "wait:4" "shot:game-data" \
  'eval:[...document.querySelectorAll("tr")].map(r=>r.innerText.replace(/\s+/g," ")).filter(t=>/^(Core|Shared|HD)/.test(t)).join(" | ")' \
  "go:/system/cstrike/" "wait:3" \
  'eval:(()=>{const s=document.getElementById("csModels");s.value="original";s.dispatchEvent(new Event("change"));return "chose original"})()' \
  "wait:3" "eval:$READY" "eval:$HELD" 2>&1 | tee "$OUT/store.log" | grep -E "eval|rror" | sed -E 's/^(\[[^]]*\]) eval .* = /\1 /' | cut -c1-300

echo "== 2. no cstrike_hd on the gateway"
fp0=$(curl -s "$B/health" | grep -o '"fingerprint":"[0-9a-f]*"')
docker exec -u root "$NAME" sh -c "rm -rf /usr/local/bin/ignition/user-lib/cstrike/cstrike_hd"
for i in $(seq 1 60); do
  h=$(curl -s "$B/health")
  echo "$h" | grep -q '"status":"ready"' && [ "$(echo "$h" | grep -o '"fingerprint":"[0-9a-f]*"')" != "$fp0" ] && break
  sleep 5
done
echo "$h" | cut -c1-200
INMAP='new Promise(res=>{const t=setInterval(()=>{if(window.hl&&hl.map&&load.phase==="playing"){clearInterval(t);res(JSON.stringify({models:report.models,hdFile:FS.analyzePath("/rwdir/cstrike_hd/pak_hd.pk3").exists,vfs:new TextDecoder().decode(FS.readFile("/rwdir/cstrike/vfs.cfg")).trim()}))}},200)})'
CREATE='(async()=>{for(let i=0;i<60;i++){const r=await fetch("/system/cstrike/mp/create",{method:"POST",body:new URLSearchParams({map:"de_dust2",timeLimit:"10",name:"Host"})});const j=await r.json();if(j.id){localStorage.setItem("mt",j.id);return j.id}if(!/getting ready/.test(j.error||""))return JSON.stringify(j);await new Promise(s=>setTimeout(s,1000))}return "no match"})()'
$J "$CHROME" "$B/" "$OUT/fallback" \
  "wait:3" "eval:$SELECT" "shot:player-bar" 'eval:localStorage.setItem("cs.matchName","NoHd"),"named"' "eval:$CREATE" \
  'eval:location.href="/system/cstrike/play?match="+localStorage.getItem("mt")+"&named=1&models=hd","to the match, asking for HD"' "wait:2" \
  "eval:$INMAP" "cmd:fs_path" "wait:1" 2>&1 | tee "$OUT/fallback.log" | grep -E "eval|rror|_hd" | sed -E 's/^(\[[^]]*\]) eval .* = /\1 /' | cut -c1-300
echo "out: $OUT"
