#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# The start and play pages' game flows, in headless Chrome against a test gateway:
#   bash spike/browser-client/game-flows-test.sh [BASE] [OUTDIR]
# 1. A match's shared link (/join?match=ID) opens the start page, which asks an anonymous player
#    for a name in the Join Match dialog (prefilled), keeps it, and joins (headless Chrome blocks the
#    game's tab as a pop-up, so the page itself goes to the game).
# 2. Single-player, anonymous: [End Game] (confirmed) quits; "Game closed"; the game has ended on
#    the gateway (its store answers 410).
# 3. A match: the game's own Disconnect is noticed: "Left the match", and the match frees the
#    player's place at once (no players left).
# 4. A match: [Leave] goes back to the start page; the place is freed again.
set -u
B="${1:-http://127.0.0.1:18092/system/cstrike}"
OUT="${2:-$(mktemp -d)}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CHROME="${CHROME:-C:/Program Files/Google/Chrome/Application/chrome.exe}"
mkdir -p "$OUT"
G=$(head -c16 /dev/urandom | od -An -tx1 | tr -d ' \n')

CREATE='(async()=>{for(let i=0;i<40;i++){const r=await fetch("/system/cstrike/mp/create",{method:"POST",body:new URLSearchParams({map:"crossfire",timeLimit:"5",name:"Host"})});const j=await r.json();if(j.id){localStorage.setItem("mt",j.id);return j.id}if(!/getting ready/.test(j.error||""))return JSON.stringify(j);await new Promise(s=>setTimeout(s,1000))}return "no match"})()'
PLAYERS='fetch("/system/cstrike/mp/matches").then(r=>r.json()).then(j=>{const m=(j.matches||[]).find(x=>x.id===localStorage.getItem("mt"));return m?"players "+m.players:"match gone"})'
OVERLAY='document.getElementById("overlay").innerText.replace(/\s+/g," ").slice(0,140)'

java "$ROOT/spike/browser-client/tools/CsCheck.java" "$CHROME" "$B/" "$OUT" \
  "wait:2" "eval:localStorage.setItem(\"cs.matchName\",\"Linky\"),\"named\"" "eval:$CREATE" \
  'eval:location.href="/system/cstrike/join?match="+localStorage.getItem("mt"),"link"' "wait:3" \
  'eval:JSON.stringify({search:location.search,dialog:document.getElementById("nameDialog").className,title:document.getElementById("nameTitle").textContent,prefill:document.getElementById("nameAsk").value,picked:!!document.querySelector("tr.picked")})' \
  "shot:join-dialog" \
  'eval:document.getElementById("nameAsk").value="Linker",document.getElementById("nameOk").click(),"joined"' "wait:1" \
  'eval:JSON.stringify({kept:localStorage.getItem("cs.matchName"),at:location.pathname})' \
  "go:/system/cstrike/play?map=c0a0&skill=2&game=$G" "wait:40" \
  'eval:JSON.stringify({map:hl.map,end:document.getElementById("btnEnd").textContent,disabled:document.getElementById("btnEnd").disabled})' \
  'eval:window.confirm=()=>true,document.getElementById("btnEnd").click(),"end game"' "wait:4" \
  "eval:$OVERLAY" "shot:end-game" \
  "eval:fetch(\"/system/cstrike/store/?game=$G\").then(r=>\"the anonymous game's store: \"+r.status)" \
  'eval:location.href="/system/cstrike/play?match="+localStorage.getItem("mt")+"&named=1","to the match"' "wait:40" \
  'eval:JSON.stringify({map:hl.map,end:document.getElementById("btnEnd").textContent,save:getComputedStyle(document.getElementById("btnSave")).display})' \
  "eval:$PLAYERS" \
  'eval:hl.cmd("disconnect"),"disconnect"' "wait:10" \
  "eval:$OVERLAY" "eval:$PLAYERS" "shot:disconnect" \
  'eval:location.reload(),"rejoin"' "wait:35" "eval:$PLAYERS" \
  'eval:document.getElementById("btnEnd").click(),"leave"' "wait:4" \
  'eval:location.pathname+location.search' "eval:$PLAYERS" 2>&1 \
  | tee "$OUT/raw.log" | grep -E "eval|rror" | sed -E 's/^(\[[^]]*\]) eval .* = /\1 /' | cut -c1-300
echo "out: $OUT"
