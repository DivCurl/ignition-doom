# deploy-module.ps1
# Install a new build of the module into a running test gateway, restart it, and wait until the
# module answers. Nothing is rebuilt: run the packaging script first (docs\building.md).
# Windows PowerShell 5.1 or PowerShell 7; same behavior as deploy-module.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\deploy-module.ps1 <container-name> [-Modl FILE] [-Signed] [-Target 8.3|2027]
#
#   -Modl FILE     module to install (default: newest ignition-module\build\doom-perspective-v*.modl)
#   -Signed        the newest -signed.modl instead
#   -Target 2027   the newest -ign2027 build, for Ignition 2027.x (default: 2027 when the
#                  container's image tag starts with 2027, else 8.3)
#
# The new file goes in under the name the gateway first installed: the gateway tracks modules by
# file name, and would otherwise see two of them.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [string]$Modl,
    [switch]$Signed,
    [ValidateSet('', '8.3', '2027')][string]$Target = ''
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
Assert-Running $Name
if (-not $Target) {
    # The image's tag, e.g. inductiveautomation/ignition:2027.2.0-beta2 -> 2027.2.0-beta2
    $image = [string](Get-DockerOutput inspect -f '{{.Config.Image}}' $Name | Select-Object -First 1)
    $tag = ($image -split '/')[-1]
    if ($tag.Contains(':')) { $tag = $tag.Substring($tag.IndexOf(':') + 1) }
    if ($tag -like '2027*') { $Target = '2027' } else { $Target = '8.3' }
}
$file = Find-Modl $Modl ([bool]$Signed) $Target
$port = Get-ContainerPort $Name
if (-not $port) { Stop-WithError "container '$Name' doesn't publish the gateway port" }
$installed = Get-InstalledModl $Name
if ((Invoke-DockerQuiet cp $file "${Name}:$script:Ign/user-lib/modules/$installed") -ne 0) { Stop-WithError "could not copy $file into $Name" }
$since = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
Invoke-Docker restart $Name | Out-Null
Write-Host "Module: $(Split-Path $file -Leaf) (as $installed); restarting..."
Wait-Ready $port
$code = Get-SetupCode $Name $since
if ($code) { Write-Host "Setup code: $code" }
