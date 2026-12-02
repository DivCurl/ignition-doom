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
$file = Find-Modl $Modl ([bool]$Signed)
if ((Test-Container $Name) -and -not $Yes) {
    Write-Host "Container '$Name' exists. It will be DELETED and recreated, with all its gateway data."
    if ((Read-Host 'Type the container name to continue') -ne $Name) { Stop-WithError 'aborted (use -Yes to skip this prompt)' }
}
$start = Get-Date
if (-not (New-Gateway $Name $Port $Image $file ([bool]$Signed) $Heap)) { Stop-WithError 'could not create the container (docker create or docker cp failed)' }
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
