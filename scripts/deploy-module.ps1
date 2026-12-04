# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# deploy-module.ps1
# Install a new build of the module into a running test gateway, restart it (accepting a new
# signing certificate when the gateway asks), and wait until its games are ready. Windows
# PowerShell 5.1 or PowerShell 7; same behavior as deploy-module.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\deploy-module.ps1 <container-name> [-Modl FILE] [-Signed]
#
#   -Modl FILE   module to install (default: newest ignition-module\build\cstrike-perspective-v*.modl)
#   -Signed      the newest -signed.modl instead
#
# The file keeps the name the gateway first installed, or the gateway reports the module missing.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [string]$Modl,
    [switch]$Signed
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
Assert-Container $Name
$file = Find-Modl $Modl ([bool]$Signed)
$port = Get-ContainerPort $Name
if (-not $port) { Stop-WithError "container '$Name' doesn't publish the gateway port" }
Invoke-Docker cp $file "${Name}:$script:Ign/user-lib/modules/cstrike-perspective.modl"
Copy-GameCode $Name $file   # the game code the module was built with
Invoke-Docker restart $Name | Out-Null
Write-Host "Module: $(Split-Path $file -Leaf); restarting..."
Complete-Commissioning $port   # a newly signed module needs its certificate accepted
Wait-Ready $port
