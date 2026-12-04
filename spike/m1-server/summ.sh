#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
# M1 server benchmark helper (spike/m1-server): see docs/building.md, Server benchmark.
# summ.sh LOG [SKIP_SECONDS]: averages of the bridge's REPORT lines with players, after SKIP seconds
skip=${2:-60}
grep REPORT "$1" | awk -v skip="$skip" '{t=$2; gsub(/\]/,"",t); if (t+0 < skip) next;
  match($0,/players [0-9]+/); p=substr($0,RSTART+8,RLENGTH-8); if (p==0) next;
  match($0,/frame [0-9.]+ ms mean, [0-9.]+ max/); s=substr($0,RSTART,RLENGTH); split(s,a," "); fm+=a[2]; if (a[5]+0>mx) mx=a[5]+0;
  match($0,/thread [0-9.]+%/); c=substr($0,RSTART+7,RLENGTH-8); ct+=c; if (c+0>cmax) cmax=c+0;
  match($0,/process [0-9.]+%/); pr+=substr($0,RSTART+8,RLENGTH-9);
  match($0,/gc [0-9]+ in [0-9]+ ms/); split(substr($0,RSTART,RLENGTH),g," "); gn+=g[2]; gm+=g[4];
  match($0,/alloc [0-9.]+/); al+=substr($0,RSTART+6,RLENGTH-6);
  match($0,/stalls [0-9]+/); st=substr($0,RSTART+7,RLENGTH-7);
  n++} END {if (n) printf "samples %d (%d s): frame mean %.2f ms, longest %.1f ms | match thread %.1f%% of a core (peak %.1f) | process %.1f%% | gc %d (%d ms) | alloc %.0f MB/s | stalls total %s\n", n, n*10, fm/n, mx, ct/n, cmax, pr/n, gn, gm, al/n, st}'
