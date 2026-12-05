# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# The burn-in test's view of the browsers from outside: every 30 s, each test browser's processes
# (its temp profile, hlspike-chrome-N) summed by type (browser, gpu-process, renderer, utility...):
# how many, their CPU time so far, working set and private memory. CSV, for burnin-summary.py.
#   powershell -ExecutionPolicy Bypass -File burnin-procs.ps1 OUT.csv SECONDS
param([string]$Out, [int]$Seconds)
$end = (Get-Date).AddSeconds($Seconds)
"time,profile,type,count,cpuSec,workingSetMB,privateMB" | Out-File -FilePath $Out -Encoding utf8
while ((Get-Date) -lt $end) {
    $t = Get-Date -Format 'HH:mm:ss'
    $rows = @{}
    foreach ($c in (Get-CimInstance Win32_Process -Filter "Name='chrome.exe'")) {
        if ($c.CommandLine -notmatch 'hlspike-chrome-(\d+)') { continue }
        $profile = $Matches[1]
        $type = 'browser'
        if ($c.CommandLine -match '--type=(\S+)') { $type = $Matches[1] }
        $p = Get-Process -Id $c.ProcessId -ErrorAction SilentlyContinue
        if (-not $p) { continue }
        $key = "$profile,$type"
        if (-not $rows.ContainsKey($key)) { $rows[$key] = @(0, 0.0, 0.0, 0.0) }
        $r = $rows[$key]
        $r[0] += 1
        $r[1] += [double]$p.CPU
        $r[2] += $p.WorkingSet64 / 1MB
        $r[3] += $p.PrivateMemorySize64 / 1MB
        $rows[$key] = $r
    }
    $lines = foreach ($k in $rows.Keys) {
        $r = $rows[$k]
        '{0},{1},{2},{3:F1},{4:F0},{5:F0}' -f $t, $k, $r[0], $r[1], $r[2], $r[3]
    }
    if ($lines) { $lines | Out-File -FilePath $Out -Encoding utf8 -Append }
    Start-Sleep -Seconds 30
}
