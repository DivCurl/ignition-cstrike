# import-game-data.ps1
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Copy Counter-Strike game data from an install into the standard layout the module reads.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as import-game-data.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 <your Half-Life folder> [destination]
#
# <your Half-Life folder> holds cstrike\ and valve\ (e.g. Steam's steamapps\common\Half-Life). The
# destination (default assets\cstrike-data, gitignored) gets what belongs in a gateway's
# user-lib\cstrike\:
#
#   cstrike\    Counter-Strike's data: maps, models, sounds, sprites, WADs, overviews, configs
#   valve\      the Half-Life data it builds on, less Half-Life's own maps
#   cstrike_hd\ the HD models, when the install has them (a default Steam install does): the HD
#               versions of Counter-Strike's own files only (the same name in cstrike\), less the
#               two teams Counter-Strike 1.6 doesn't have (militia, spetsnaz). The Player bar's
#               Models: HD; without it, players get the original models
#
# Names are lower-cased (the gateway may run on Linux, where names are case-sensitive). Left out:
# the game's own Windows, Linux and macOS libraries and programs (the browser runs its own
# builds), valve\maps\ (Half-Life's campaign, 218 MB that Counter-Strike never opens) and
# valve\overviews\ (Half-Life deathmatch's map overviews). The Steam release with
# cstrike\steam.inf PatchVersion 1.1.2.7 is the one tested.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Source,
    [Parameter(Position = 1)][string]$Destination
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
    Write-Host -ForegroundColor Red "ERROR: not a folder: $Source"
    exit 1
}
$Source = (Resolve-Path -LiteralPath $Source).Path
if (-not $Destination) { $Destination = Join-Path (Split-Path $PSScriptRoot -Parent) 'assets\cstrike-data' }

$skipExt = @('.dll', '.so', '.dylib', '.exe', '.icns')

# One game folder, lower-cased, without binaries and the top-level folders named in $SkipDirs
function Copy-Game([string]$Game, [string[]]$SkipDirs) {
    $src = Get-ChildItem -LiteralPath $Source -Directory | Where-Object { $_.Name.ToLowerInvariant() -eq $Game } | Select-Object -First 1
    if (-not $src) { Write-Host -ForegroundColor Red "ERROR: no $Game folder under $Source"; exit 1 }
    if (-not (Test-Path -LiteralPath (Join-Path $src.FullName 'liblist.gam'))) {
        Write-Host -ForegroundColor Red "ERROR: $($src.FullName) has no liblist.gam (not a game folder?)"
        exit 1
    }
    $dest = Join-Path $Destination $Game
    if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    $n = 0
    foreach ($f in Get-ChildItem -LiteralPath $src.FullName -Recurse -File) {
        $rel = $f.FullName.Substring($src.FullName.Length + 1).ToLowerInvariant()
        if ($skipExt -contains $f.Extension.ToLowerInvariant()) { continue }
        if ($SkipDirs -contains $rel.Split('\')[0] -and $rel.Contains('\')) { continue }
        $target = Join-Path $dest $rel
        New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null
        Copy-Item -LiteralPath $f.FullName -Destination $target -Force
        $n++
    }
    $maps = @(Get-ChildItem -LiteralPath (Join-Path $dest 'maps') -Filter '*.bsp' -File -ErrorAction SilentlyContinue).Count
    $size = [math]::Round(((Get-ChildItem -LiteralPath $dest -Recurse -File | Measure-Object Length -Sum).Sum) / 1MB)
    $ver = ''
    $inf = Join-Path $dest 'steam.inf'
    if (Test-Path -LiteralPath $inf) { $m = Select-String -LiteralPath $inf -Pattern '^PatchVersion=(.*)$'; if ($m) { $ver = ", version $($m.Matches[0].Groups[1].Value.Trim())" } }
    Write-Host "${Game}: $n files, $maps maps, $size MB$ver -> $Destination"
}

Copy-Game 'cstrike' @()
Copy-Game 'valve' @('maps', 'overviews')
if (-not (Test-Path -LiteralPath (Join-Path $Destination 'cstrike\maps\de_dust2.bsp'))) { Write-Host -ForegroundColor Yellow 'WARNING: no cstrike\maps\de_dust2.bsp (incomplete install?)' }
if (-not (Test-Path -LiteralPath (Join-Path $Destination 'valve\halflife.wad'))) { Write-Host -ForegroundColor Yellow 'WARNING: no valve\halflife.wad (incomplete install?)' }

# The HD models: each file that replaces one of cstrike\'s, lower-cased the same way
$destHd = Join-Path $Destination 'cstrike_hd'
if (Test-Path -LiteralPath $destHd) { Remove-Item -LiteralPath $destHd -Recurse -Force }
$hd = Get-ChildItem -LiteralPath $Source -Directory | Where-Object { $_.Name.ToLowerInvariant() -eq 'cstrike_hd' } | Select-Object -First 1
if ($hd) {
    $h = 0
    $skipped = 0
    foreach ($f in Get-ChildItem -LiteralPath $hd.FullName -Recurse -File) {
        $rel = $f.FullName.Substring($hd.FullName.Length + 1).ToLowerInvariant()
        $fwd = $rel.Replace('\', '/')
        if ($fwd.StartsWith('models/player/militia/') -or $fwd.StartsWith('models/player/spetsnaz/') -or
            $fwd -eq 'gfx/vgui/militia.tga' -or $fwd -eq 'gfx/vgui/spetsnaz.tga' -or
            -not (Test-Path -LiteralPath (Join-Path (Join-Path $Destination 'cstrike') $rel) -PathType Leaf)) {
            $skipped++
            continue
        }
        $target = Join-Path $destHd $rel
        New-Item -ItemType Directory -Force -Path (Split-Path $target -Parent) | Out-Null
        Copy-Item -LiteralPath $f.FullName -Destination $target -Force
        $h++
    }
    $hdSize = [math]::Round(((Get-ChildItem -LiteralPath $destHd -Recurse -File | Measure-Object Length -Sum).Sum) / 1MB)
    Write-Host "cstrike_hd: $h files, $hdSize MB (HD models; $skipped files that aren't Counter-Strike's own left out)"
} else {
    Write-Host "cstrike_hd: not in this install (the HD models are optional; players get the original ones)"
}
