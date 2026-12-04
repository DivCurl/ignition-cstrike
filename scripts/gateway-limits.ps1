# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# gateway-limits.ps1
# Holds a test gateway's container to a test bed profile's CPU and memory, and takes the limits
# off again. Windows PowerShell 5.1 or PowerShell 7; same behavior as gateway-limits.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\gateway-limits.ps1 apply|undo|show <container-name> [-Profile P]
#
#   apply    docker update: the profile's CPUs as a CPU-time quota (the same as --cpus, but one
#            Docker can take off again) and its memory, with no swap. -Profile average (default),
#            low or full (no limits). Restart the gateway afterwards (docker restart) so its JVM
#            sizes its thread pools to the limits; setup-ignition-container -Profile does all this
#   undo     no limits again (as setup-ignition-container made the container). Docker can't take a
#            memory limit off, so it becomes all of Docker's memory, which is the same thing
#   show     the container's limits and heap
#
# A quota caps CPU time, not a core's speed: one busy thread still runs at this machine's full speed
# until the quota runs out, then waits. The heap is fixed when the container is created
# (setup-ignition-container -Heap, or -Profile, which takes the profile's). Only for your own test
# gateways.

param(
    [Parameter(Mandatory = $true, Position = 0)][ValidateSet('apply', 'undo', 'show')][string]$Action,
    [Parameter(Mandatory = $true, Position = 1)][string]$Container,
    [Alias('Profile')][string]$BedProfile = 'average'
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
Assert-Docker
Assert-Container $Container

function Get-Limits {
    $h = (& docker inspect $Container --format '{{json .HostConfig}}') | ConvertFrom-Json
    [ordered]@{ NanoCpus = [int64]$h.NanoCpus; CpuQuota = [int64]$h.CpuQuota; CpuPeriod = [int64]$h.CpuPeriod; Memory = [int64]$h.Memory }
}

# setup-ignition-container passes "wrapper.java.maxmemory=MB" after "--" in the container's command
function Get-Heap {
    $cargs = (& docker inspect $Container --format '{{json .Args}}') | ConvertFrom-Json
    foreach ($a in $cargs) { if ($a -match '^wrapper\.java\.maxmemory=(\d+)$') { return [int]$Matches[1] } }
    return 1024   # the image's own default
}

function Show-Limits {
    $l = Get-Limits
    $cpus = if ($l.NanoCpus -gt 0) { '{0:0.##}' -f ($l.NanoCpus / 1e9) } elseif ($l.CpuQuota -gt 0) { '{0:0.##} (a quota of {1} us per {2} us)' -f ($l.CpuQuota / $l.CpuPeriod), $l.CpuQuota, $l.CpuPeriod } else { 'no limit' }
    $total = [int64](& docker info --format '{{.MemTotal}}')
    $mem = if ($l.Memory -gt 0 -and $l.Memory -lt $total) { '{0:0.#} GB' -f ($l.Memory / 1GB) } else { 'no limit' }
    Write-Host "${Container}: CPUs $cpus, memory $mem, heap $(Get-Heap) MB"
}

function ConvertTo-Bytes([string]$m) {
    if ($m -match '^(\d+(?:\.\d+)?)([kmg]?)$') {
        $n = [double]$Matches[1]
        switch ($Matches[2]) { 'k' { $n *= 1KB } 'm' { $n *= 1MB } 'g' { $n *= 1GB } }
        return [int64]$n
    }
    Stop-WithError "bad memory size '$m'"
}

switch ($Action) {
    'show' { Show-Limits }
    'apply' {
        $p = Get-TestbedProfile $BedProfile
        $g = $p.gateway
        $u = @()
        if ($g.cpus -gt 0) {
            # Someone set --cpus before: Docker then refuses a period and quota, so stay with it
            if ((Get-Limits).NanoCpus -gt 0) { $u += '--cpus', $g.cpus }
            else { $u += '--cpu-period', 100000, '--cpu-quota', [int64]($g.cpus * 100000) }
        }
        if ($g.memory -ne '0') {
            $u += '--memory', $g.memory, '--memory-swap', $g.memory
            $heap = Get-Heap
            if ($heap -ge (ConvertTo-Bytes $g.memory) / 1MB - 1024) {
                Write-Warning "The gateway's heap ($heap MB) leaves under 1 GB of $($g.memory) for everything else: it may be killed for memory. The profile's heap is $($g.heapMB) MB (setup-ignition-container -Profile $BedProfile)."
            }
        }
        if ($u.Count -eq 0) { Write-Host "Profile $($p.label) sets no gateway limits."; break }
        Invoke-Docker update @u $Container | Out-Null
        Write-Host "Applied $($p.label): docker update $($u -join ' ') $Container"
        Show-Limits
    }
    'undo' {
        $total = [int64](& docker info --format '{{.MemTotal}}')
        $u = @('--cpu-period', 100000, '--cpu-quota', -1)
        if ((Get-Limits).NanoCpus -gt 0) {
            # Docker can't take --cpus off a container (0 is ignored): recreate it for none
            Write-Warning "$Container was given --cpus, which Docker can't take off: its CPUs stay as they are."
            $u = @()
        }
        # A swap limit first, then none: Docker refuses "no swap limit" while a smaller one stands
        Invoke-Docker update @u --memory $total --memory-swap (2 * $total) $Container | Out-Null
        Invoke-Docker update --memory $total --memory-swap -1 $Container | Out-Null
        Write-Host 'Limits off (restart the gateway for its JVM to see all the CPUs again).'
        Show-Limits
    }
}
