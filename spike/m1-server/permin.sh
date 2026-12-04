#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
# M1 server benchmark helper (spike/m1-server): see docs/building.md, Server benchmark.
# permin.sh LOG: per-3-minute averages of the bridge's REPORT lines
grep REPORT "$1" | awk '{t=$2; gsub(/\]/,"",t); b=int(t/180);
  match($0,/players [0-9]+/); p=substr($0,RSTART+8,RLENGTH-8);
  match($0,/frame [0-9.]+ ms mean, [0-9.]+ max/); split(substr($0,RSTART,RLENGTH),a," ");
  match($0,/thread [0-9.]+%/); c=substr($0,RSTART+7,RLENGTH-8);
  match($0,/memory [0-9]+ MB/); m=substr($0,RSTART+7,RLENGTH-10);
  match($0,/stalls [0-9]+/); st=substr($0,RSTART+7,RLENGTH-7);
  match($0,/gc [0-9]+ in [0-9]+ ms/); split(substr($0,RSTART,RLENGTH),g," ");
  n[b]++; f[b]+=a[2]; if (a[5]+0>mx[b]) mx[b]=a[5]+0; ct[b]+=c; mem[b]=m; s[b]=st; pl[b]=p; gn[b]+=g[2]; gm[b]+=g[4]}
  END {for (k=0;k in n;k++) printf "  %2d-%2d min: players %s, frame %.2f ms, longest %.0f ms, thread %.1f%%, gc %d (%d ms), memory %s MB, stalls so far %s\n", k*3, k*3+3, pl[k], f[k]/n[k], mx[k], ct[k]/n[k], gn[k], gm[k], mem[k], s[k]}'
