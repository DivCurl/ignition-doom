# setup-ignition-container.ps1
# Create a throwaway Ignition gateway in Docker with the DOOM module and your assets, commission
# it, and wait until the module answers. Deletes an existing container of that name.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as setup-ignition-container.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\setup-ignition-container.ps1 <container-name> [options]
#
# Options:
#   -Port PORT      host port for the gateway (default 18089)
#   -Image TAG      Ignition image tag (default 8.3.1)
#   -Data DIR       the asset folders (default assets\: iwads\, pwads\, soundfonts\, branding\, laid
#                   out as user-lib/doom/; scripts\get-assets.ps1 and scripts\import-game-data.ps1 fill it)
#   -Modl FILE      module to install (default: newest ignition-module\build\doom-perspective-v*.modl;
#                   a -signed.modl when -Signed is given)
#   -Signed         install the signed build; the gateway keeps refusing unsigned modules
#   -Heap MB        gateway Java heap (default 3072; a stock Ignition install has 1024)
#   -Demo           the newest showcase module (-showcase.modl) and the demo's Perspective project
#                   (demo\project\DoomShowcase), then prints the dashboard to open (docs\deployment.md,
#                   "The live data demo")
#   -Yes            don't ask before deleting an existing container
#
# The gateway admin login is admin / $env:DOOM_TEST_ADMIN_PASSWORD (default doom-test-pw). The
# module file keeps its name (deploy-module replaces it under that name).
# Afterwards: scripts\deploy-module.ps1 <name> for a new build, scripts\deploy-assets.ps1 <name>
# for new assets, docker rm -f <name> to remove it.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [int]$Port = 18089,
    [string]$Image = '8.3.1',
    [string]$Data,
    [string]$Modl,
    [switch]$Signed,
    [int]$Heap = 3072,
    [switch]$Demo,
    [switch]$Yes
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
if (-not $Data) { $Data = Join-Path $script:RepoRoot 'assets' }

$iwads = Join-Path $Data 'iwads'
if (-not (Get-ChildItem -LiteralPath $iwads -File -Filter '*.wad' -ErrorAction SilentlyContinue)) {
    Stop-WithError "no IWADs in ${iwads}: run scripts\get-assets.ps1 (the shareware DOOM1.WAD), or scripts\import-game-data.ps1 <your Doom folder>"
}
Assert-Docker
$file = Find-Modl $Modl ([bool]$Signed) '8.3' ([bool]$Demo)
$project = Join-Path $script:RepoRoot 'demo\project\DoomShowcase'
if ($Demo -and -not (Test-Path (Join-Path $project 'project.json'))) { Stop-WithError "no demo project in $project (python demo\make-project.py)" }
if ((Test-Container $Name) -and -not $Yes) {
    Write-Host "Container '$Name' exists. It will be DELETED and recreated, with all its gateway data."
    if ((Read-Host 'Type the container name to continue') -ne $Name) { Stop-WithError 'aborted (use -Yes to skip this prompt)' }
}
$start = Get-Date
if (-not (New-Gateway $Name $Port $Image $file ([bool]$Signed) $Heap)) { Stop-WithError 'could not create the container (docker create or docker cp failed)' }
# The demo's project, as files, before the first start: the gateway finds it there (Ignition 8.3
# keeps projects as plain files under data/projects/), as a tar owned by the gateway's user (2003,
# the image's ignition): a folder docker cp makes is root's, and the gateway couldn't write beside it.
# Windows' tar.exe (bsdtar) sets the owner.
if ($Demo) {
    $stage = Join-Path $env:TEMP "doom-demo-project-$PID"
    if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
    New-Item -ItemType Directory -Force (Join-Path $stage 'projects') | Out-Null
    Copy-Item $project (Join-Path $stage 'projects') -Recurse
    $tarFile = Join-Path $stage 'projects.tar'
    & (Join-Path $env:SystemRoot 'System32\tar.exe') --uid 2003 --gid 2003 -cf $tarFile -C $stage projects
    if ($LASTEXITCODE -ne 0) { Stop-WithError "couldn't pack the demo project" }
    $ErrorActionPreference = 'Continue'
    cmd /c "docker cp -a - ${Name}:$script:Ign/data/ < `"$tarFile`"" *> $null
    $ok = $LASTEXITCODE -eq 0
    $ErrorActionPreference = 'Stop'
    Remove-Item $stage -Recurse -Force
    if (-not $ok) { Stop-WithError "couldn't copy the demo project into the container" }
}
Invoke-Docker start $Name | Out-Null
Write-Host "Module: $(Split-Path $file -Leaf)"
& (Join-Path $PSScriptRoot 'deploy-assets.ps1') $Name -Data $Data
if ($LASTEXITCODE -ne 0) { Stop-WithError 'deploy-assets failed' }
Write-Host 'Commissioning...'
$why = Invoke-Commissioning $Name $Port
if ($why) { Stop-WithError "$why (docker logs $Name)" }
Write-Host "Ready after $([int]((Get-Date) - $start).TotalSeconds)s: http://127.0.0.1:$Port/system/doom"
Write-Host "Gateway login: admin / $script:AdminPw"
$code = Get-SetupCode $Name
if ($code) { Write-Host "Setup code: $code (sets the module's master password on the first visit to the start page)" }
if ($Demo) {
    $base = "http://127.0.0.1:$Port"
    $mode = Get-Text "$base/system/doom/demo/mode" 5
    if ($mode -notmatch '"on":true') { Write-Host -ForegroundColor Yellow "WARNING: demo mode is off: $mode" }
    Write-Host "The demo, in one window: $base/data/perspective/client/DoomShowcase/overview"
    $trial = Get-Text "$base/data/api/v1/trial" 5
    if ($trial -match '"trialSecondsLeft":\s*(\d+)') { Write-Host "Ignition trial: $([int]($Matches[1] / 60)) minutes left (Reset Trial on the gateway's home page gives 2 hours more)." }
}
