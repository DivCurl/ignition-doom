# set-unsigned-modules.ps1
# Turn a test gateway's "allow unsigned modules" setting on or off, or show it.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as set-unsigned-modules.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\set-unsigned-modules.ps1 <container-name> on|off|status [-NoRestart]
#
#   on, off        change it in the gateway's ignition.conf, then restart the container
#   status         show it
#   -NoRestart     don't restart; the change applies at the next start
#
# A container made by setup-ignition-container without -Signed allows unsigned modules from its
# command line, which this can't change: recreate it with -Signed instead. Signed modules install
# with the setting off.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [Parameter(Mandatory = $true, Position = 1)][ValidateSet('on', 'off', 'status')][string]$Action,
    [switch]$NoRestart
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')

Assert-Docker
Assert-Running $Name
if ((Get-DockerOutput inspect -f '{{json .Args}}' $Name) -match '-Dignition\.allowunsignedmodules=true') {
    if ($Action -eq 'off') { Stop-WithError "'$Name' allows unsigned modules from its command line (setup-ignition-container without -Signed); recreate it with -Signed" }
    Write-Host 'Unsigned modules: on (from the container''s command line)'
    exit 0
}

# The ignition.conf logic is in lib\unsigned-modules.sh, run inside the container. It goes in as a
# file with LF line endings: piped from Windows PowerShell, bash would get CRLFs.
$tmp = Join-Path $env:TEMP "doom-unsigned-modules-$PID.sh"
$text = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'lib\unsigned-modules.sh')) -replace "`r`n", "`n"
[IO.File]::WriteAllText($tmp, $text, [Text.UTF8Encoding]::new($false))
try {
    if ((Invoke-DockerQuiet cp $tmp "${Name}:/tmp/unsigned-modules.sh") -ne 0) { Stop-WithError "could not copy the script into $Name" }
} finally { Remove-Item -LiteralPath $tmp -Force }
$out = Get-DockerOutput exec $Name bash /tmp/unsigned-modules.sh $Action
$rc = $LASTEXITCODE
[void](Invoke-DockerQuiet exec -u root $Name rm -f /tmp/unsigned-modules.sh)
$result = ($out | Select-Object -Last 1)
if ($rc -ne 0) { Stop-WithError "could not update ignition.conf: $($out -join ' ')" }
Write-Host "Unsigned modules: $result"
if ($Action -eq 'status' -or $result -like 'already*') { exit 0 }
if ($NoRestart) {
    Write-Host 'Restart the container for the change to take effect.'
} else {
    Invoke-Docker restart $Name | Out-Null
    Write-Host "Restarted $Name."
}
