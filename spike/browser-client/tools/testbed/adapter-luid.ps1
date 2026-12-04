# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
<#
.SYNOPSIS
  Prints the Chrome switch that puts Chrome on the integrated GPU: --use-adapter-luid=HIGH,LOW.

.DESCRIPTION
  Windows gives each graphics adapter a LUID at every boot, so the switch changes from one boot to
  the next. The LUIDs are under HKLM\SOFTWARE\Microsoft\DirectX\{...} (AdapterLuid, a QWORD), one
  key per adapter with its Description and VendorId. This finds the adapter whose description
  matches -Match (default: a Ryzen's own "AMD Radeon(TM) Graphics") and prints the switch. The test
  bed (Testbed.java) runs it for the profiles' "integrated" GPU.

  The switch only affects the Chrome it is given to: the machine's own Chrome is unchanged.

.PARAMETER Match
  A regular expression for the adapter's Description. Default '^AMD Radeon\(TM\) Graphics$'.
.PARAMETER List
  List every adapter (description, vendor, LUID, dedicated memory) instead.
.PARAMETER Low
  Print only the LUID's low part (the number), not the whole switch.

.EXAMPLE
  .\adapter-luid.ps1            # --use-adapter-luid=0,89928
  .\adapter-luid.ps1 -List
#>
param(
    [string]$Match = '^AMD Radeon\(TM\) Graphics$',
    [switch]$List,
    [switch]$Low
)
$ErrorActionPreference = 'Stop'

$adapters = foreach ($key in Get-ChildItem 'HKLM:\SOFTWARE\Microsoft\DirectX') {
    $p = Get-ItemProperty $key.PSPath
    if ($null -eq $p.AdapterLuid) { continue }
    $luid = [uint64]$p.AdapterLuid
    [pscustomobject]@{
        Description = $p.Description
        VendorId    = '0x{0:X4}' -f [int]$p.VendorId
        High        = [uint32]($luid -shr 32)
        Low         = [uint32]($luid -band 0xFFFFFFFF)
        DedicatedMB = [math]::Round([double]$p.DedicatedVideoMemory / 1MB)
    }
}

if ($List) {
    $adapters | Format-Table -AutoSize | Out-String -Width 200 | Write-Output
    exit 0
}

$found = @($adapters | Where-Object { $_.Description -match $Match })
if ($found.Count -eq 0) {
    [Console]::Error.WriteLine("No adapter matches '$Match'. Adapters: $(($adapters | ForEach-Object Description) -join '; ')")
    exit 1
}
if ($found.Count -gt 1) {
    Write-Warning "More than one adapter matches '$Match'; using the first ($($found[0].Description))."
}
$a = $found[0]
if ($Low) { Write-Output $a.Low } else { Write-Output ("--use-adapter-luid={0},{1}" -f $a.High, $a.Low) }
