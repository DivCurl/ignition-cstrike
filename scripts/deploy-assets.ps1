# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# deploy-assets.ps1
# Copy the game data (the valve folder) into a running test gateway's user-lib/cstrike/. Windows PowerShell 5.1 or PowerShell 7; same behavior as
# deploy-assets.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\deploy-assets.ps1 <container-name> [-Data DIR]
#
#   -Data DIR       game data in the standard layout (default assets\cstrike-data; create it with
#                   scripts\import-game-data.ps1)
#
# The module notices the data, waits until the copy has finished and builds the browsers' packs;
# new or changed data gets new packs without a restart.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [string]$Data
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
if (-not $Data) { $Data = Join-Path $script:RepoRoot 'assets\cstrike-data' }

Assert-Docker
Assert-Container $Name
Copy-GameData $Name $Data (Join-Path $script:RepoRoot 'assets\cstrike-navs')
