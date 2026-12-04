# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# setup-ignition-container.ps1
# Create a throwaway Ignition gateway in Docker with the Counter-Strike module and your game data,
# commission it, and wait until its games are ready. Deletes an existing container of that name.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as setup-ignition-container.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 <container-name> [options]
#
# Options:
#   -Port PORT      host port for the gateway (default 18092)
#   -Image TAG      Ignition image tag (default 8.3.1)
#   -Data DIR       game data in the standard layout (default assets\cstrike-data; create it with
#                   scripts\import-game-data.ps1)
#   -Modl FILE      module to install (default: newest ignition-module\build\cstrike-perspective-v*.modl;
#                   a -signed.modl when -Signed is given)
#   -Signed         install the signed build; the gateway keeps refusing unsigned modules
#   -Heap MB        gateway Java heap (default 3072, or the profile's with -Profile; a stock
#                   Ignition install has 1024)
#   -Profile P      hold the gateway to a test bed profile's CPU and memory (average, low; full is
#                   none) once it's ready, then restart it under them (scripts\gateway-limits.ps1;
#                   docs\building.md, "Testing on an average machine")
#   -NoNavs         leave out assets\cstrike-navs: the gateway makes the bots' navigation files
#                   itself, as a downloaded release's does
#   -Yes            don't ask before deleting an existing container
#
# The gateway admin login is admin / $env:CSTRIKE_TEST_ADMIN_PASSWORD (default cstrike-test-pw).
# Afterwards: scripts\deploy-module.ps1 <name> for a new build, scripts\deploy-assets.ps1 <name>
# for new game data, docker rm -f <name> to remove it.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [int]$Port = 18092,
    [string]$Image = '8.3.1',
    [string]$Data,
    [string]$Modl,
    [switch]$Signed,
    [int]$Heap = 0,
    [Alias('Profile')][string]$BedProfile,
    [switch]$NoNavs,
    [switch]$Yes
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
if (-not $Data) { $Data = Join-Path $script:RepoRoot 'assets\cstrike-data' }
$adminPw = if ($env:CSTRIKE_TEST_ADMIN_PASSWORD) { $env:CSTRIKE_TEST_ADMIN_PASSWORD } else { 'cstrike-test-pw' }
$base = "http://127.0.0.1:$Port"

Assert-Docker
if ($Heap -le 0 -and $BedProfile) { $Heap = [int](Get-TestbedProfile $BedProfile).gateway.heapMB }
if ($Heap -le 0) { $Heap = 3072 }
$file = Find-Modl $Modl ([bool]$Signed)
if ((Test-Container $Name) -and -not $Yes) {
    Write-Host "Container '$Name' exists. It will be DELETED and recreated, with all its gateway data."
    if ((Read-Host 'Type the container name to continue') -ne $Name) { Stop-WithError 'aborted (use -Yes to skip this prompt)' }
}
[void](Invoke-DockerQuiet rm -f $Name)
$jvm = @('--', "wrapper.java.maxmemory=$Heap")
if (-not $Signed) { $jvm += '-Dignition.allowunsignedmodules=true' }
$createArgs = @('create', '--name', $Name, '-p', "${Port}:8088",
    '-e', 'ACCEPT_IGNITION_EULA=Y', '-e', 'GATEWAY_ADMIN_USERNAME=admin', '-e', "GATEWAY_ADMIN_PASSWORD=$adminPw",
    '-e', 'IGNITION_EDITION=standard', "inductiveautomation/ignition:$Image") + $jvm
& docker @createArgs | Out-Null
if ($LASTEXITCODE -ne 0) { Stop-WithError 'docker create failed' }
# Modules must be in place before the first start, or the gateway ignores them.
Invoke-Docker cp $file "${Name}:$script:Ign/user-lib/modules/cstrike-perspective.modl"
Invoke-Docker start $Name | Out-Null
Copy-GameData $Name $Data $(if ($NoNavs) { '' } else { Join-Path $script:RepoRoot 'assets\cstrike-navs' })
Copy-GameCode $Name $file
Write-Host "Module: $(Split-Path $file -Leaf); commissioning..."

Complete-Commissioning $Port
Wait-Ready $Port
if ($BedProfile) {
    # The limits after the first start (unpacking, commissioning and the packs' build run at full
    # speed), then a restart so the gateway's JVM sizes its thread pools to them
    $limits = (& (Join-Path $PSScriptRoot 'gateway-limits.ps1') apply $Name -Profile $BedProfile *>&1 | Out-String).Trim()
    Write-Host $limits
    if ($limits -match '^Applied') {
        Invoke-Docker restart $Name | Out-Null
        Write-Host 'Restarted under the limits...'
        Wait-Ready $Port
    }
}
Write-Host "Gateway login: admin / $adminPw"
