# package-release.ps1
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Gather a release's downloads into release\vX.Y.Z\: runs scripts/package-release.sh with Git for
# Windows' bash (the same options: -Publish, -Repo OWNER/NAME, -Prerelease), so both make the same
# files. Building the module already needs Git Bash (docs/building.md).
#
#   powershell -ExecutionPolicy Bypass -File scripts\package-release.ps1 [-Publish] [-Repo OWNER/NAME] [-Prerelease]

param(
    [switch]$Publish,
    [string]$Repo,
    [switch]$Prerelease
)
$ErrorActionPreference = 'Stop'
$bash = $null
foreach ($c in @("$env:ProgramFiles\Git\bin\bash.exe", "${env:ProgramFiles(x86)}\Git\bin\bash.exe")) {
    if ($c -and (Test-Path $c)) { $bash = $c; break }
}
if (-not $bash) {
    $git = Get-Command git -ErrorAction SilentlyContinue
    if ($git) {
        $c = Join-Path (Split-Path (Split-Path $git.Source -Parent) -Parent) 'bin\bash.exe'
        if (Test-Path $c) { $bash = $c }
    }
}
if (-not $bash) {
    Write-Host -ForegroundColor Red 'ERROR: Git for Windows'' bash not found (https://git-scm.com)'
    exit 1
}
$opts = @()
if ($Publish) { $opts += '--publish' }
if ($Repo) { $opts += @('--repo', $Repo) }
if ($Prerelease) { $opts += '--prerelease' }
$script = (Join-Path $PSScriptRoot 'package-release.sh') -replace '\\', '/'
& $bash $script @opts
exit $LASTEXITCODE
