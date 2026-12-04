# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# test-ignition-versions.ps1
# Install the module on one or more Ignition versions in Docker and play a match on each one: a new
# gateway with the game data (its packs built), the start page in headless Chrome, Host and Play on
# de_dust2, a second Chrome joining by the match's link, both picking a team and spawning, then both
# clicking Leave. Prints a summary table for the README's compatibility section. Windows PowerShell
# 5.1 or PowerShell 7; same behavior as test-ignition-versions.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\test-ignition-versions.ps1 <version>... [options]
#
#   e.g.  scripts\test-ignition-versions.ps1 8.3.0 8.3.1 2027.2.0-beta2
#
# Options:
#   -Port PORT      host port for the test gateways (default 18140)
#   -Map MAP        the match's map (default de_dust2)
#   -Seconds N      how long to give a page to join its match (default 40)
#   -Keep           keep each gateway running afterwards (default: delete it)
#   -Signed         test the newest -signed.modl (-ign2027-signed.modl for 2027.x)
#   -Chrome PATH    Google Chrome (default: its usual place)
#   -Profile P      under a test bed profile (average, low, full): the gateway held to its CPU and
#                   memory (setup-ignition-container -Profile) and both browsers run through the
#                   test bed (CS_TESTBED; docs\building.md, "Testing on an average machine")
#
# Each version runs in its own container, cstrike-test-<version>, one after another; an existing
# container of that name is deleted. Images not yet on this machine are downloaded (about 1.5 GB
# each). The game data comes from assets\cstrike-data (scripts\import-game-data.ps1) and the bots'
# navigation files from assets\cstrike-navs. Needs Java 17 or later on the PATH and Google Chrome
# (spike\browser-client\tools\CsCheck.java, which lets Chrome pick its DevTools ports). Screenshots
# and logs go to spike\browser-client\runs\versions-<version>\.

param(
    [Parameter(Mandatory = $true, Position = 0, ValueFromRemainingArguments = $true)][string[]]$Versions,
    [int]$Port = 18140,
    [string]$Map = 'de_dust2',
    [int]$Seconds = 40,
    [switch]$Keep,
    [switch]$Signed,
    [string]$Chrome = 'C:\Program Files\Google\Chrome\Application\chrome.exe',
    [Alias('Profile')][string]$BedProfile
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { Stop-WithError 'java not found on the PATH (needed for the browser test)' }
if (-not (Test-Path -LiteralPath $Chrome)) { Stop-WithError "Google Chrome not found at $Chrome (use -Chrome)" }
$root = Split-Path $PSScriptRoot -Parent
$csCheck = Join-Path $root 'spike\browser-client\tools\CsCheck.java'
$cardsPy = Join-Path $root 'spike\gateway\matches-card.py'
$setup = Join-Path $PSScriptRoot 'setup-ignition-container.ps1'
if (-not $env:HL_WINDOW) { $env:HL_WINDOW = '1280,800' }
# Under a profile the browsers go through the test bed, which sets their viewport as well
if ($BedProfile) { [void](Get-TestbedProfile $BedProfile); $env:CS_TESTBED = $BedProfile }

# The module for a version: the 2027.x build for 2027.x gateways (which refuse 8.3-declared modules)
function Get-ModlFor([string]$Version) {
    if ($Version -like '2027*') {
        $pattern = if ($Signed) { 'cstrike-perspective-v*-ign2027-signed.modl' } else { 'cstrike-perspective-v*-ign2027.modl' }
        $f = Get-ChildItem -Path (Join-Path $root 'ignition-module\build') -Filter $pattern -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $f) { Stop-WithError "no -ign2027 module for $Version (ignition-module\package-cstrike-modl.ps1 -Target 2027)" }
        return $f.FullName
    }
    return Find-Modl '' $Signed.IsPresent
}

# The page's view of its game: map, client state (2: in the level), page phase, bar
function Get-StateJs([string]$Key) {
    "JSON.stringify({k:'$Key',map:hl.map,cs:Module._Host_EmscriptenClientState?Module._Host_EmscriptenClientState():-1,phase:load.phase,where:document.getElementById('where').textContent})"
}
# The start page loaded: its title, Host and Play enabled, the maps offered
$pageJs = "JSON.stringify({k:'page',title:document.title,host:!!document.getElementById('mpHost')&&!document.getElementById('mpHost').disabled,maps:document.getElementById('mpMap')?document.getElementById('mpMap').options.length:0})"
# Dismiss the first visit's master-password dialog (Not Now); keep the game in this tab
$notNow = "document.querySelectorAll('#adminBox .d-link').forEach(b=>b.click());window.open=()=>null"
$backJs = "JSON.stringify({k:'back',url:location.pathname})"

# The last {k:KEY,...} result in a CsCheck log, as an object
function Get-Result([string]$Log, [string]$Key) {
    if (-not (Test-Path -LiteralPath $Log)) { return $null }
    $line = Get-Content -LiteralPath $Log | Where-Object { $_ -match "`"k`":`"$Key`"" } | Select-Object -Last 1
    if (-not $line) { return $null }
    try { return (($line -replace '^.* = ', '') | ConvertFrom-Json) } catch { return $null }
}
# The start page's Matches and Players cards, as text
function Get-Cards([string]$Base) {
    try { $html = (Invoke-WebRequest -UseBasicParsing -Uri $Base -TimeoutSec 20).Content } catch { return '' }
    $tmp = [System.IO.Path]::GetTempFileName()
    [System.IO.File]::WriteAllText($tmp, $html, (New-Object System.Text.UTF8Encoding $false))
    $text = (& cmd /c "python -I `"$cardsPy`" < `"$tmp`"") -join ' '
    Remove-Item -LiteralPath $tmp -ErrorAction SilentlyContinue
    return $text
}
# CsCheck in the background, its output in a log file
function Start-CsCheck([string]$Url, [string]$Out, [string]$Log, [string[]]$Steps) {
    $quoted = @($csCheck, $Chrome, $Url, $Out) + $Steps | ForEach-Object { '"' + ($_ -replace '"', '\"') + '"' }
    Start-Process -FilePath java -ArgumentList ($quoted -join ' ') -NoNewWindow -PassThru `
        -RedirectStandardOutput $Log -RedirectStandardError "$Log.err"
}

$rows = @()
$failed = 0
foreach ($v in $Versions) {
    $name = 'cstrike-test-' + ($v -replace '[^A-Za-z0-9]', '-')
    $modlFile = Get-ModlFor $v
    $base = "http://127.0.0.1:$Port/system/cstrike/"
    $runs = Join-Path $root "spike\browser-client\runs\versions-$v"
    Write-Host ''
    Write-Host "=== Ignition $v ($name, port $Port, $(Split-Path $modlFile -Leaf)) ==="
    $ErrorActionPreference = 'Continue'
    $busy = @(& docker ps --filter "publish=$Port" --format '{{.Names}}' 2>$null | Where-Object { $_ -and $_ -ne $name })
    $ErrorActionPreference = 'Stop'
    if ($busy.Count -gt 0) { Stop-WithError "port $Port is in use by container '$($busy[0])' (docker rm -f $($busy[0]), or use -Port)" }
    $t0 = Get-Date
    if ($BedProfile) { & $setup $name -Image $v -Port $Port -Modl $modlFile -Signed:$Signed -Profile $BedProfile -Yes }
    else { & $setup $name -Image $v -Port $Port -Modl $modlFile -Signed:$Signed -Yes }
    if ($LASTEXITCODE -ne 0) {
        $rows += "| Ignition $v | Fail | Module did not start or its packs weren't built (docker logs $name) |"
        $failed++
        if (-not $Keep) { Invoke-DockerQuiet rm -f $name | Out-Null }
        continue
    }
    $ready = [math]::Round(((Get-Date) - $t0).TotalSeconds)

    $ErrorActionPreference = 'Continue'
    $jreLine = & docker exec $name sh -c "$script:Ign/lib/runtime/jre-nix/bin/java -version 2>&1" | Select-Object -First 1
    $jre = if ("$jreLine" -match 'version "([^"]+)"') { $Matches[1] } else { '?' }
    $health = try { (Invoke-WebRequest -UseBasicParsing -Uri "${base}health" -TimeoutSec 20).Content } catch { '' }
    Write-Host "  health: $health"
    if (Test-Path -LiteralPath $runs) { Remove-Item -LiteralPath $runs -Recurse -Force }
    New-Item -ItemType Directory -Force $runs | Out-Null

    # The host: the start page, a name, the map, Host and Play; Counter-Terrorists (2) and the class
    # menu's auto-select (5); Leave once the guest has gone
    $hostLog = Join-Path $runs 'host.log'
    $hostProc = Start-CsCheck $base (Join-Path $runs 'host') $hostLog @('wait:4', "eval:$pageJs", 'shot:start',
        "eval:$notNow;document.getElementById('mpName').value='Host1';document.getElementById('mpMap').value='$Map';document.getElementById('mpHost').click();'clicked'",
        "wait:$Seconds", 'cmd:jointeam 2', 'wait:2', 'key:5:100', 'wait:10', 'shot:host', "eval:$(Get-StateJs 'host')",
        'wait:40', "eval:document.getElementById('btnLeave').click();'left'", 'wait:6', "eval:$backJs")
    $id = ''
    for ($i = 0; $i -lt 90 -and -not $id; $i++) {
        try {
            $m = (Invoke-WebRequest -UseBasicParsing -Uri "${base}mp/matches" -TimeoutSec 10).Content | ConvertFrom-Json
            if ($m.matches.Count -gt 0) { $id = $m.matches[0].id }
        } catch { }
        if (-not $id) { Start-Sleep -Seconds 1 }
    }
    Write-Host "  match: $(if ($id) { $id } else { 'none' })"
    $both = ''
    $guestLog = Join-Path $runs 'guest.log'
    if ($id) {
        # The guest: the shared link, the name dialog, Terrorists (1) and auto-select, Leave
        Start-Sleep -Seconds 10
        $guestProc = Start-CsCheck "${base}join?match=$id" (Join-Path $runs 'guest') $guestLog @('wait:4',
            "eval:$notNow;document.getElementById('nameAsk').value='Guest2';document.getElementById('nameOk').click();'joined'",
            "wait:$Seconds", 'cmd:jointeam 1', 'wait:2', 'key:5:100', 'wait:10', 'shot:guest', "eval:$(Get-StateJs 'guest')",
            'wait:20', "eval:document.getElementById('btnLeave').click();'left'", 'wait:6', "eval:$backJs")
        Start-Sleep -Seconds ($Seconds + 24)
        $both = Get-Cards $base
        Write-Host "  while both play: $both"
        $guestProc.WaitForExit()
    }
    $hostProc.WaitForExit()
    Start-Sleep -Seconds 3
    $after = Get-Cards $base
    Write-Host "  after both left: $after"

    foreach ($who in 'host', 'guest') {
        $log = Join-Path $runs "$who.log"
        if (Test-Path -LiteralPath $log) {
            Get-Content -LiteralPath $log | Where-Object { $_ -match '"k":|TIMED' } |
                ForEach-Object { Write-Host ("  $who " + $(if ($_.Length -gt 240) { $_.Substring(0, 240) } else { $_ })) }
        }
    }
    $errLines = @(& docker logs $name 2>&1 | ForEach-Object { "$_" } |
        Where-Object { $_ -match 'CStrike' -and $_ -match '\| E \[|Exception' })
    $errors = $errLines.Count
    $ErrorActionPreference = 'Stop'
    Write-Host "  module errors in the gateway log: $errors"
    $errLines | Select-Object -First 5 | ForEach-Object { Write-Host ("    " + $(if ($_.Length -gt 300) { $_.Substring(0, 300) } else { $_ })) }

    $checks = @()
    if ($health -notmatch '"status":"ready"') { $checks += 'packs not ready' }
    $page = Get-Result $hostLog 'page'
    if (-not ($page -and $page.host -eq $true -and $page.maps -gt 0)) { $checks += 'start page' }
    if (-not $id) { $checks += 'no match made' }
    foreach ($who in 'host', 'guest') {
        $log = Join-Path $runs "$who.log"
        $s = Get-Result $log $who
        if (-not ($s -and $s.map -eq $Map -and $s.cs -eq 2)) { $checks += "$who not in the level" }
        $b = Get-Result $log 'back'
        if (-not ($b -and $b.url -eq '/system/cstrike/')) { $checks += "$who's Leave" }
    }
    # Both on their teams in the match's own log, and a round under way (each spawned with it)
    $tight = $both -replace ' ', ''   # the card's text, spaces left out ("CT 1 : Host1")
    if (-not ($tight -like '*CT1:Host1*' -and $tight -like '*T1:Guest2*' -and $both -like '*Round *')) { $checks += "teams not in the match's log" }
    if (-not ($after -like '*0 / *' -and $after -notmatch '\b(Playing|Loading)\b(?! For)')) { $checks += 'still listed as playing after Leave' }
    if ($errors -gt 0) { $checks += "$errors module errors logged" }

    $gw = "Ignition $v gateway (Docker, Linux, Java $jre)"
    if ($checks.Count -eq 0) {
        $rows += "| $gw | Tested | A $Map match hosted from the start page and joined by a second browser by its link; both on a team and spawned, then both left. Packs ready $ready s after the container was made |"
        Write-Host '  PASS'
    } else {
        $rows += "| $gw | Fail | $($checks -join ', ') (spike\browser-client\runs\versions-$v) |"
        $failed++
        Write-Host "  FAIL: $($checks -join ', ')"
    }
    Write-Host ("  took {0:N0}s" -f ((Get-Date) - $t0).TotalSeconds)
    if ($Keep) {
        Write-Host "  kept: $base (docker rm -f $name to remove)"
        $Port++
    } else {
        Invoke-DockerQuiet rm -f $name | Out-Null
    }
}

Write-Host ''
if ($BedProfile) { Write-Host "Under test bed profile $((Get-TestbedProfile $BedProfile).label): the browsers and the gateway."; Write-Host '' }
Write-Host '| Gateway | Status | Notes |'
Write-Host '|---|---|---|'
$rows | ForEach-Object { Write-Host $_ }
if ($failed -gt 0) {
    Write-Host ''
    Write-Host -ForegroundColor Red "$failed version(s) failed."
    exit 1
}
