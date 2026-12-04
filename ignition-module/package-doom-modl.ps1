# package-doom-modl.ps1
# Packages the DOOM Perspective Ignition module into deployable .modl files.
#
# Run from PowerShell (ExecutionPolicy Bypass if needed):
#   powershell -ExecutionPolicy Bypass -File ignition-module\package-doom-modl.ps1 [options]
#
# What it builds (each from the jars Maven made, as they are):
#   (no option)        the 8.3 release:   doom-perspective-vX.Y.Z.modl
#   -Target 2027       the 2027 release:  doom-perspective-vX.Y.Z-ign2027.modl
#   -Target all        the 8.3 and 2027 releases
#   -Demo              the showcase module(s) only, for the chosen target(s):
#                      doom-perspective-vX.Y.Z-showcase.modl (-ign2027-showcase.modl for 2027);
#                      -Demo -Target all makes both
#   -All               everything: 8.3 and 2027, release and demo
#   -NoSign            no signing
#
# Release modules take gateway\target\gateway.jar (mvn clean package), demo modules
# gateway\target-demo\gateway.jar (mvn -Pdemo clean package); both take common.jar and
# headless-renderer.jar from the same build. Each gateway.jar is checked first: a release jar must
# hold none of the demo's code (scripts\lib\check-jar-demo.py), a demo jar all of it.
#
# Target lines: 8.3 requires Ignition 8.3.0+ (module.xml). 2027 is EXPERIMENTAL: it declares
# Ignition 2027.2.0+ (2027.x gateways refuse 8.3-declared modules), the same compiled code (8.3
# SDK), verified to run on 2027.2.0-beta2 but not compiled against the 2027 SDK.
#
# A showcase module has the same module id as the release (installing one replaces the other)
# and is named "Ignition DOOM Showcase". Showcase modules are kept locally; they are not
# released.
#
# Signing: if signing\doom-signing.p12 (or $env:DOOM_SIGNING_KEYSTORE) exists, each module is also
# signed (signing\sign-modl.ps1), as ...-signed.modl. The keystore password is asked once for the
# whole run, unless $env:DOOM_SIGNING_PASSWORD is set. Create a keystore once with
# signing\new-signing-cert.ps1.
#
# Staging is done in %TEMP% to avoid file-lock conflicts with open editors.

param(
    [switch]$NoSign,
    [ValidateSet('8.3', '2027', 'all')][string]$Target = '8.3',
    [switch]$Demo,
    [switch]$All
)

# Declared minimum Ignition version for the experimental 2027.x build.
$Ign2027MinVersion = '2027.2.0'

$scriptDir = $PSScriptRoot                              # <repo>/ignition-module/
$src       = Split-Path $scriptDir -Parent              # <repo>/
$out       = Join-Path $scriptDir 'build'               # <repo>/ignition-module/build/

$targets = if ($Target -eq 'all') { @('8.3', '2027') } else { @($Target) }
$kinds   = if ($Demo) { @('demo') } else { @('release') }
if ($All) { $targets = @('8.3', '2027'); $kinds = @('release', 'demo') }

# Read version from module.xml (used for .modl filename and display)
[xml]$xml = Get-Content (Join-Path $scriptDir 'module.xml')
$ver = $xml.modules.module.version

# Read headless-renderer JAR version from its own pom.xml (may differ from module version)
[xml]$hrPom = Get-Content (Join-Path $src 'headless-renderer\pom.xml')
$hrVer = $hrPom.project.version

Write-Host ""
Write-Host "============================================================"
Write-Host "  DOOM Perspective Module Packager  v$ver"
Write-Host "============================================================"
Write-Host "  Targets: $($targets -join ' ')   Kinds: $($kinds -join ' ')"
Write-Host "  Source:  $src"
Write-Host "  Output:  $out"
Write-Host "============================================================"
if ($targets -contains '2027') {
    Write-Host -ForegroundColor Yellow "  EXPERIMENTAL: the 2027.x build is the same code as the 8.3 build with the declared"
    Write-Host -ForegroundColor Yellow "  version changed; runs on 2027.2.0-beta2 but is not compile-validated against the 2027 SDK."
}
Write-Host ""

function Get-GatewayJar([string]$Kind) {
    if ($Kind -eq 'demo') { Join-Path $scriptDir 'gateway\target-demo\gateway.jar' } else { Join-Path $scriptDir 'gateway\target\gateway.jar' }
}

# Every input checked before anything is packaged: a missing or wrong jar must not leave half the set built
$shared = [ordered]@{
    'common.jar'            = Join-Path $scriptDir 'common\target\common.jar'
    'headless-renderer.jar' = Join-Path $src       "headless-renderer\target\headless-renderer-$hrVer.jar"
}
foreach ($kind in $kinds) {
    $buildCmd = if ($kind -eq 'demo') { 'mvn -Pdemo clean package' } else { 'mvn clean package' }
    $missing = @(@($shared.Values) + @(Get-GatewayJar $kind) | Where-Object { -not (Test-Path $_) })
    if ($missing) {
        Write-Host -ForegroundColor Red "ERROR: missing build output(s) - build it first ($buildCmd in ignition-module\, see docs/building.md):"
        $missing | ForEach-Object { Write-Host -ForegroundColor Red "  $_" }
        exit 1
    }
    & python -I (Join-Path $src 'scripts\lib\check-jar-demo.py') (Get-GatewayJar $kind) $kind
    if ($LASTEXITCODE -ne 0) { exit 1 }
}

# Signing: one keystore password for the whole run
$keystore = if ($env:DOOM_SIGNING_KEYSTORE) { $env:DOOM_SIGNING_KEYSTORE } else { Join-Path $scriptDir 'signing\doom-signing.p12' }
$sign = (-not $NoSign) -and (Test-Path $keystore)
$setPassword = $false
if ($sign -and -not $env:DOOM_SIGNING_PASSWORD) {
    $secure = Read-Host -AsSecureString "Password for $(Split-Path $keystore -Leaf)"
    $env:DOOM_SIGNING_PASSWORD = [Net.NetworkCredential]::new('', $secure).Password
    $setPassword = $true
}

if (-not (Test-Path $out)) { New-Item -ItemType Directory -Path $out | Out-Null }
$built = @()
try {
    foreach ($t in $targets) {
        foreach ($kind in $kinds) {
            if ($t -eq '2027') { $minIgn = $Ign2027MinVersion; $suffix = '-ign2027' }
            else               { $minIgn = $xml.modules.module.requiredIgnitionVersion; $suffix = '' }
            if ($kind -eq 'demo') { $suffix += '-showcase' }
            $stage = Join-Path $env:TEMP "doom-modl-stage$suffix"
            Write-Host "--- Ignition $t, $kind (requires $minIgn+)"
            if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
            New-Item -ItemType Directory -Path $stage | Out-Null
            Copy-Item (Join-Path $scriptDir 'module.xml') (Join-Path $stage 'module.xml') -ErrorAction Stop
            Copy-Item (Get-GatewayJar $kind) (Join-Path $stage 'gateway.jar') -ErrorAction Stop
            foreach ($name in $shared.Keys) { Copy-Item $shared[$name] (Join-Path $stage $name) -ErrorAction Stop }

            # Target line, and the demo's name, in the STAGED module.xml only
            $stagedXml = Join-Path $stage 'module.xml'
            $text = [IO.File]::ReadAllText($stagedXml)
            $text = $text -replace '<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>', "<requiredIgnitionVersion>$minIgn</requiredIgnitionVersion>"
            if ($kind -eq 'demo') { $text = $text -replace '<name>[^<]*</name>', '<name>Ignition DOOM Showcase</name>' }
            [IO.File]::WriteAllText($stagedXml, $text, [Text.UTF8Encoding]::new($false))

            $zip  = Join-Path $env:TEMP "doom-perspective-v$ver$suffix.zip"
            $modl = Join-Path $out      "doom-perspective-v$ver$suffix.modl"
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
    if ($setPassword) { Remove-Item Env:DOOM_SIGNING_PASSWORD -ErrorAction SilentlyContinue }
}

Write-Host ""
Write-Host "Built:"
foreach ($f in $built) { Write-Host ("  {0,-60} {1,6:N1} MB" -f (Split-Path $f -Leaf), ((Get-Item $f).Length / 1MB)) }
if ($NoSign) { Write-Host "Not signed (-NoSign)." }
elseif (-not $sign) { Write-Host "Not signed: no keystore at $keystore (create one with: signing\new-signing-cert.ps1)" }
