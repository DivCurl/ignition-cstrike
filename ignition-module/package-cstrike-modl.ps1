# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# package-cstrike-modl.ps1
# Packages the Counter-Strike Perspective Ignition module into deployable .modl files.
#
# Run from PowerShell (ExecutionPolicy Bypass if needed):
#   powershell -ExecutionPolicy Bypass -File ignition-module\package-cstrike-modl.ps1 [options]
#
# What it builds (each from the jar Maven made, as it is):
#   (no option)        the 8.3 release:   cstrike-perspective-vX.Y.Z.modl
#   -Target 2027       the 2027 release:  cstrike-perspective-vX.Y.Z-ign2027.modl
#   -Target all        the 8.3 and 2027 releases
#   -All               everything: the 8.3 and 2027 releases
#   -NoSign            no signing
#
# Modules come from gateway\target\gateway.jar (mvn clean package). The jar is checked first: its
# browser client and match server must be exactly the client and server builds.
#
# Target lines: 8.3 requires Ignition 8.3.0+ (module.xml); 2027 declares Ignition 2027.2.0+ (2027.x
# gateways refuse 8.3-declared modules), the same compiled code (8.3 SDK), smoke-tested on
# 2027.2.0-beta2 (scripts\test-ignition-versions), not compiled against the 2027 SDK.
#
# Signing: if signing\cstrike-signing.p12 (or $env:CSTRIKE_SIGNING_KEYSTORE) exists, each module is
# also signed (signing\sign-modl.ps1), as ...-signed.modl. The keystore password is asked once for
# the whole run, unless $env:CSTRIKE_SIGNING_PASSWORD is set. Create a keystore once with
# signing\new-signing-cert.ps1.

param(
    [switch]$NoSign,
    [ValidateSet('8.3', '2027', 'all')][string]$Target = '8.3',
    [switch]$All
)

# Declared minimum Ignition version for the 2027.x build.
$Ign2027MinVersion = '2027.2.0'

$scriptDir = $PSScriptRoot                              # <repo>/ignition-module/
$src       = Split-Path $scriptDir -Parent              # <repo>/
$out       = Join-Path $scriptDir 'build'               # <repo>/ignition-module/build/

$targets = if ($Target -eq 'all') { @('8.3', '2027') } else { @($Target) }
$kinds   = @('release')
if ($All) { $targets = @('8.3', '2027') }

# Read version from module.xml (used for .modl filename and display)
[xml]$xml = Get-Content (Join-Path $scriptDir 'module.xml')
$ver = $xml.modules.module.version

Write-Host ""
Write-Host "============================================================"
Write-Host "  Counter-Strike Perspective Module Packager  v$ver"
Write-Host "============================================================"
Write-Host "  Targets: $($targets -join ' ')   Kinds: $($kinds -join ' ')"
Write-Host "  Source:  $src"
Write-Host "  Output:  $out"
Write-Host "============================================================"
Write-Host ""

function Get-JarDir([string]$Kind) {
    Join-Path $scriptDir 'gateway\target'
}

# Every jar checked before anything is packaged: a bad jar must not leave half the set built
foreach ($kind in $kinds) {
    $jarDir = Get-JarDir $kind
    $buildCmd = 'mvn clean package'
    foreach ($jar in $xml.modules.module.jar) {
        $name = $jar.'#text'
        $path = if ($name -eq 'gateway.jar') { Join-Path $jarDir 'gateway.jar' } else { Join-Path $jarDir "lib\$name" }
        if (-not (Test-Path $path)) {
            Write-Host -ForegroundColor Red "ERROR: missing $path - build it first (scripts/build-client.sh, scripts/build-server.sh, then $buildCmd in ignition-module\)"
            exit 1
        }
    }
    $gatewayJar = Join-Path $jarDir 'gateway.jar'
    & python -I (Join-Path $scriptDir '..\scripts\lib\check-jar-client.py') $gatewayJar (Join-Path $scriptDir '..\client\build\web') (Join-Path $scriptDir '..\server\build') (Join-Path $scriptDir '..\build\gamecode')
    if ($LASTEXITCODE -ne 0) { exit 1 }
}

# Signing: one keystore password for the whole run
$keystore = if ($env:CSTRIKE_SIGNING_KEYSTORE) { $env:CSTRIKE_SIGNING_KEYSTORE } else { Join-Path $scriptDir 'signing\cstrike-signing.p12' }
$sign = (-not $NoSign) -and (Test-Path $keystore)
$setPassword = $false
if ($sign -and -not $env:CSTRIKE_SIGNING_PASSWORD -and -not (Test-Path ([IO.Path]::ChangeExtension($keystore, '.password')))) {
    $secure = Read-Host -AsSecureString "Password for $(Split-Path $keystore -Leaf)"
    $env:CSTRIKE_SIGNING_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
    $setPassword = $true
}

if (-not (Test-Path $out)) { New-Item -ItemType Directory -Path $out | Out-Null }
$built = @()
try {
    foreach ($t in $targets) {
        foreach ($kind in $kinds) {
            if ($t -eq '2027') { $minIgn = $Ign2027MinVersion; $suffix = '-ign2027' }
            else               { $minIgn = $xml.modules.module.requiredIgnitionVersion; $suffix = '' }
            $jarDir = Get-JarDir $kind
            $stage = Join-Path $env:TEMP "cstrike-modl-stage$suffix"
            Write-Host "--- Ignition $t, $kind (requires $minIgn+)"
            if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
            New-Item -ItemType Directory -Path $stage | Out-Null
            Copy-Item (Join-Path $scriptDir 'module.xml') (Join-Path $stage 'module.xml') -ErrorAction Stop
            foreach ($jar in $xml.modules.module.jar) {
                $name = $jar.'#text'
                $from = if ($name -eq 'gateway.jar') { Join-Path $jarDir 'gateway.jar' } else { Join-Path $jarDir "lib\$name" }
                Copy-Item $from (Join-Path $stage $name) -ErrorAction Stop
            }
            # Target line, in the STAGED module.xml only
            $stagedXml = Join-Path $stage 'module.xml'
            $text = [IO.File]::ReadAllText($stagedXml)
            $text = $text -replace '<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>', "<requiredIgnitionVersion>$minIgn</requiredIgnitionVersion>"
            [IO.File]::WriteAllText($stagedXml, $text, [Text.UTF8Encoding]::new($false))

            $zip  = Join-Path $env:TEMP "cstrike-perspective-v$ver$suffix.zip"
            $modl = Join-Path $out      "cstrike-perspective-v$ver$suffix.modl"
            if (Test-Path $zip)  { Remove-Item $zip  -Force }
            if (Test-Path $modl) { Remove-Item $modl -Force }
            $signedModl = $modl -replace '\.modl$', '-signed.modl'   # never leave a stale signed build behind
            if (Test-Path $signedModl) { Remove-Item $signedModl -Force }
            Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $zip -Force
            Copy-Item $zip $modl
            Remove-Item $zip -Force
            $built += $modl
            if ($sign) {
                & (Join-Path $scriptDir 'signing\sign-modl.ps1') -ModlIn $modl
                if ($LASTEXITCODE -ne 0) { Write-Host -ForegroundColor Red "Signing failed; the unsigned module is still available: $modl"; exit 1 }
                $built += $signedModl
            }
        }
    }
} finally {
    if ($setPassword) { Remove-Item Env:CSTRIKE_SIGNING_PASSWORD -ErrorAction SilentlyContinue }
}

Write-Host ""
Write-Host "Built:"
foreach ($f in $built) { Write-Host ("  {0,-60} {1,6:N1} MB" -f (Split-Path $f -Leaf), ((Get-Item $f).Length / 1MB)) }
if ($NoSign) { Write-Host "Not signed (-NoSign)." }
elseif (-not $sign) { Write-Host "Not signed: no keystore at $keystore (create one with: signing\new-signing-cert.ps1)" }
