# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Gateway.ps1
# Shared by setup-ignition-container.ps1, deploy-assets.ps1 and deploy-module.ps1 (dot-sourced).
# Windows PowerShell 5.1 or PowerShell 7.

$script:RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$script:Ign = '/usr/local/bin/ignition'

function Stop-WithError([string]$Message) {
    Write-Host -ForegroundColor Red "ERROR: $Message"
    exit 1
}

# Runs docker; stops with an error when it fails.
function Invoke-Docker {
    & docker @args
    if ($LASTEXITCODE -ne 0) { Stop-WithError "docker $($args -join ' ') failed" }
}

# Runs docker with all output discarded and returns its exit code. Error output is expected here
# (a container that doesn't exist yet), and Windows PowerShell 5.1 turns redirected error output
# into a terminating error when $ErrorActionPreference is 'Stop', so it is relaxed for this call.
function Invoke-DockerQuiet {
    $ErrorActionPreference = 'Continue'
    & docker @args *> $null
    return $LASTEXITCODE
}

function Assert-Docker {
    if ((Invoke-DockerQuiet info) -ne 0) { Stop-WithError 'Docker is not running.' }
}

function Test-Container([string]$Name) {
    return (Invoke-DockerQuiet inspect $Name) -eq 0
}

function Assert-Container([string]$Name) {
    if (-not (Test-Container $Name)) { Stop-WithError "no container '$Name' (run scripts\setup-ignition-container.ps1 $Name first)" }
}

# Host port the container publishes the gateway on (8088 inside), or $null.
function Get-ContainerPort([string]$Name) {
    $ErrorActionPreference = 'Continue'
    $line = & docker port $Name 8088/tcp 2>$null | Select-Object -First 1
    if ($line -match ':(\d+)\s*$') { return [int]$Matches[1] }
    return $null
}

function Get-Text([string]$Url, [int]$Timeout = 5) {
    try { return (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec $Timeout).Content } catch { return '' }
}

function Send-Json([string]$Url, [string]$Json) {
    try { Invoke-WebRequest -Uri $Url -Method Post -ContentType 'application/json' -Body $Json -UseBasicParsing -TimeoutSec 10 | Out-Null; return $true }
    catch { return $false }
}

# Newest built module, or $Modl if given; a -signed.modl when $Signed.
function Find-Modl([string]$Modl, [bool]$Signed) {
    if ($Modl) {
        if (-not (Test-Path -LiteralPath $Modl)) { Stop-WithError "not found: $Modl" }
        return (Resolve-Path -LiteralPath $Modl).Path
    }
    $files = Get-ChildItem -Path (Join-Path $script:RepoRoot 'ignition-module\build') -Filter 'cstrike-perspective-v*.modl' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch '-ign2027' -and (($_.Name -match '-signed\.modl$') -eq $Signed) } |
        Sort-Object LastWriteTime -Descending
    if (-not $files) { Stop-WithError 'no built module in ignition-module\build\ (see docs\building.md)' }
    return $files[0].FullName
}

# Copies the game code (the libraries the module doesn't carry) to user-lib/cstrike/gamecode/, in
# place of what's there: $env:CS_GAMECODE if set, else a gamecode\ folder beside the module (a
# release build's), else this checkout's build\gamecode\ (scripts/lib/game-code.py). It must be the
# game code the module was built with, or the module won't use it.
function Copy-GameCode([string]$Name, [string]$Modl) {
    $gc = $env:CS_GAMECODE
    if (-not $gc) {
        $beside = Join-Path (Split-Path -Parent $Modl) 'gamecode'
        $gc = if (Test-Path -LiteralPath (Join-Path $beside 'cs.so')) { $beside } else { Join-Path $script:RepoRoot 'build\gamecode' }
    }
    if (-not (Test-Path -LiteralPath (Join-Path $gc 'cs.so'))) {
        Stop-WithError "no game code in $gc (scripts/build-client.sh and scripts/build-server.sh assemble build\gamecode\)"
    }
    [void](Invoke-DockerQuiet exec -u root $Name rm -rf "$script:Ign/user-lib/cstrike/gamecode")
    Invoke-Docker exec -u root $Name mkdir -p "$script:Ign/user-lib/cstrike"
    Invoke-Docker cp (Resolve-Path -LiteralPath $gc).Path "${Name}:$script:Ign/user-lib/cstrike/gamecode"
    [void](Invoke-DockerQuiet exec -u root $Name chown -R ignition:ignition "$script:Ign/user-lib/cstrike/gamecode")
    Write-Host "Game code: $gc"
}

# Copies the game data folder (standard layout, see import-game-data) to user-lib/cstrike/.
function Copy-GameData([string]$Name, [string]$Data, [string]$Navs = '') {
    if (-not ((Test-Path -LiteralPath (Join-Path $Data 'cstrike\liblist.gam')) -and (Test-Path -LiteralPath (Join-Path $Data 'valve\liblist.gam')))) {
        Stop-WithError "no cstrike\liblist.gam and valve\liblist.gam in ${Data}: run scripts\import-game-data.ps1 <your Steam Half-Life folder> first"
    }
    $full = (Resolve-Path -LiteralPath $Data).Path
    Invoke-Docker exec -u root $Name mkdir -p "$script:Ign/user-lib/cstrike"
    Invoke-Docker cp "$full\." "${Name}:$script:Ign/user-lib/cstrike/"
    # The bots' navigation files (made from the maps by spike/browser-client/analyze-maps.sh) go
    # where the game looks for them, so the packs and the match servers have them
    $nnav = 0
    if ($Navs -and (Test-Path -LiteralPath $Navs)) {
        $navFiles = @(Get-ChildItem -LiteralPath $Navs -Filter '*.nav' -File)
        if ($navFiles.Count -gt 0) {
            Invoke-Docker exec -u root $Name mkdir -p "$script:Ign/user-lib/cstrike/cstrike/maps"
            foreach ($f in $navFiles) { Invoke-Docker cp $f.FullName "${Name}:$script:Ign/user-lib/cstrike/cstrike/maps/"; $nnav++ }
        }
    }
    [void](Invoke-DockerQuiet exec -u root $Name chown -R ignition:ignition "$script:Ign/user-lib/cstrike")
    $maps = @(Get-ChildItem -LiteralPath (Join-Path $full 'cstrike\maps') -Filter '*.bsp' -File).Count
    $mb = [math]::Round(((Get-ChildItem -LiteralPath $full -Recurse -File | Measure-Object Length -Sum).Sum) / 1MB)
    Write-Host "Game data: cstrike and valve, $maps maps, $nnav navigation files, $mb MB"
}

# Gets a gateway through commissioning after a start with a module it hasn't seen signed by this
# certificate: accepts the module's certificate, then finishes commissioning and starts the gateway.
# Returns once the module answers on http://127.0.0.1:<port> (or after 6 minutes; Wait-Ready follows).
function Complete-Commissioning([int]$Port) {
    $base = "http://127.0.0.1:$Port"
    $accepted = $false; $finished = $false; $empty = 0; $start = Get-Date
    while (((Get-Date) - $start).TotalSeconds -lt 360) {
        # Only the module's own health JSON counts: while commissioning, other paths redirect
        if ((Get-Text "$base/system/cstrike/health" 3) -match '"status":') { return }
        $b = Get-Text "$base/bootstrap" 3
        if ($b -match '"modules"' -and -not $accepted) {
            if ((Get-Text "$base/get-step?step=modules") -match 'com\.cstrike\.perspective') {
                $accepted = Send-Json "$base/post-step" '{"id":"modules","step":"modules","data":{"acceptedLicenses":[],"acceptedCertificates":["com.cstrike.perspective"]}}'
                if ($accepted) { Write-Host "Accepted the module's certificate" }
            }
        } elseif ($b -match '"steps":\{\}' -and -not $finished) {
            $empty++
            if ($accepted -or $empty -ge 3) {
                $finished = Send-Json "$base/post-step" '{"id":"finished","step":"finished","data":{"startGateway":true}}'
            }
        }
        Start-Sleep -Seconds 4
    }
}

# Waits until the module reports its games ready on http://127.0.0.1:<port>. A first start (or new
# game data) builds the browsers' packs first, a few minutes on a small gateway.
function Wait-Ready([int]$Port) {
    $base = "http://127.0.0.1:$Port"   # 127.0.0.1, not localhost: avoids slow IPv6 attempts
    $start = Get-Date
    while (-not ((Get-Text "$base/system/cstrike/health" 3) -match '"status":"ready"')) {
        if (((Get-Date) - $start).TotalSeconds -gt 900) { Stop-WithError 'module not ready after 15 minutes (docker logs <container>)' }
        Start-Sleep -Seconds 4
    }
    Write-Host "Ready after $([int]((Get-Date) - $start).TotalSeconds)s: $base/system/cstrike"
}

# A test bed profile from spike\browser-client\tools\testbed\profiles.json (a NAME:NETWORK profile
# is NAME's): docs\building.md, "Testing on an average machine"
function Get-TestbedProfile([string]$Name) {
    $all = Get-Content -Raw (Join-Path $script:RepoRoot 'spike\browser-client\tools\testbed\profiles.json') | ConvertFrom-Json
    $p = $all.profiles.($Name.Split(':')[0])
    if (-not $p) { Stop-WithError "no test bed profile '$Name' (have $(($all.profiles.PSObject.Properties | ForEach-Object Name) -join ', '))" }
    return $p
}
