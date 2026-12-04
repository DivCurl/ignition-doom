# Gateway.ps1
# Shared by setup-ignition-container.ps1, deploy-module.ps1, deploy-assets.ps1,
# set-unsigned-modules.ps1 and test-ignition-versions.ps1 (dot-sourced).
# Windows PowerShell 5.1 or PowerShell 7.

$script:RepoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$script:Ign = '/usr/local/bin/ignition'
$script:DoomDir = "$script:Ign/user-lib/doom"
$script:AdminPw = if ($env:DOOM_TEST_ADMIN_PASSWORD) { $env:DOOM_TEST_ADMIN_PASSWORD } else { 'doom-test-pw' }

function Stop-WithError([string]$Message) {
    Write-Host -ForegroundColor Red "ERROR: $Message"
    exit 1
}

# Runs docker; stops with an error when it fails.
function Invoke-Docker {
    & docker @args
    if ($LASTEXITCODE -ne 0) { Stop-WithError "docker $($args -join ' ') failed" }
}

# Runs docker with all output discarded and returns its exit code. Error output is expected here
# (a container that doesn't exist yet), and Windows PowerShell 5.1 turns redirected error output
# into a terminating error when $ErrorActionPreference is 'Stop', so it is relaxed for this call.
function Invoke-DockerQuiet {
    $ErrorActionPreference = 'Continue'
    & docker @args *> $null
    return $LASTEXITCODE
}

# Runs docker and returns its output lines (error output included) as strings.
function Get-DockerOutput {
    $ErrorActionPreference = 'Continue'
    return @(& docker @args 2>&1 | ForEach-Object { "$_" })
}

function Assert-Docker {
    if ((Invoke-DockerQuiet info) -ne 0) { Stop-WithError 'Docker is not running.' }
}

function Test-Container([string]$Name) {
    return (Invoke-DockerQuiet inspect $Name) -eq 0
}

function Assert-Container([string]$Name) {
    if (-not (Test-Container $Name)) { Stop-WithError "no container '$Name' (run scripts\setup-ignition-container.ps1 $Name first)" }
}

function Assert-Running([string]$Name) {
    Assert-Container $Name
    if ((Get-DockerOutput inspect -f '{{.State.Running}}' $Name | Select-Object -First 1) -ne 'true') {
        Stop-WithError "container '$Name' is not running (docker start $Name)"
    }
}

# Host port the container publishes the gateway on (8088 inside), or $null.
function Get-ContainerPort([string]$Name) {
    $line = Get-DockerOutput port $Name 8088/tcp | Select-Object -First 1
    if ($line -match ':(\d+)\s*$') { return [int]$Matches[1] }
    return $null
}

function Get-Text([string]$Url, [int]$Timeout = 5) {
    try { return (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec $Timeout).Content } catch { return '' }
}

function Send-Json([string]$Url, [string]$Json) {
    try { Invoke-WebRequest -Uri $Url -Method Post -ContentType 'application/json' -Body $Json -UseBasicParsing -TimeoutSec 10 | Out-Null; return $true }
    catch { return $false }
}

# Newest built module, or $Modl if given; a -signed.modl when $Signed; the -ign2027 build when
# $Target is 2027.
function Find-Modl([string]$Modl, [bool]$Signed, [string]$Target = '8.3', [bool]$Demo = $false) {
    if ($Modl) {
        if (-not (Test-Path -LiteralPath $Modl)) { Stop-WithError "not found: $Modl" }
        return (Resolve-Path -LiteralPath $Modl).Path
    }
    $suffix = ''
    if ($Target -eq '2027') { $suffix = '-ign2027' }
    if ($Demo) { $suffix += '-showcase' }
    if ($Signed) { $suffix += '-signed' }
    $pattern = '^doom-perspective-v[0-9.]+' + [regex]::Escape($suffix) + '\.modl$'
    $files = @(Get-ChildItem -Path (Join-Path $script:RepoRoot 'ignition-module\build') -Filter 'doom-perspective-v*.modl' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match $pattern } | Sort-Object LastWriteTime -Descending)
    if ($files.Count -eq 0) {
        if ($Demo) { Stop-WithError "no doom-perspective-v*$suffix.modl in ignition-module\build\ (mvn -Pdemo clean package, then ignition-module\package-doom-modl.ps1 -Demo; see docs\building.md)" }
        if ($Target -eq '2027') { Stop-WithError "no doom-perspective-v*$suffix.modl in ignition-module\build\ (ignition-module\package-doom-modl.ps1 -Target 2027)" }
        Stop-WithError "no doom-perspective-v*$suffix.modl in ignition-module\build\ (see docs\building.md)"
    }
    return $files[0].FullName
}

# The Doom module's file in a running gateway's user-lib/modules/. The gateway tracks modules by
# file name, so a new build has to go in under this name.
function Get-InstalledModl([string]$Name) {
    $files = @(Get-DockerOutput exec $Name sh -c "ls $script:Ign/user-lib/modules" | Where-Object { $_ -match '(?i)doom.*\.modl$' })
    if ($files.Count -eq 0) { Stop-WithError "no Doom module in $Name's user-lib/modules/ (install it first: scripts\setup-ignition-container.ps1, or Config > Modules)" }
    if ($files.Count -gt 1) { Stop-WithError "more than one Doom module file in $Name's user-lib/modules/ ($($files -join ' ')); remove the extra ones first" }
    return $files[0].Trim()
}

# Creates a gateway container with the module in user-lib/modules/ under its own file name, without
# starting it. Modules must be in place before the first start, or the gateway ignores them.
# Without -Signed, the gateway accepts unsigned modules (a JVM argument, fixed for the container).
# Returns $false when docker fails.
function New-Gateway([string]$Name, [int]$Port, [string]$Image, [string]$Modl, [bool]$Signed, [int]$Heap, [string[]]$Jvm = @()) {
    [void](Invoke-DockerQuiet rm -f $Name)
    $extra = @('--', "wrapper.java.maxmemory=$Heap")
    if (-not $Signed) { $extra += '-Dignition.allowunsignedmodules=true' }
    if ($Jvm) { $extra += $Jvm }
    $createArgs = @('create', '--name', $Name, '-p', "${Port}:8088",
        '-e', 'ACCEPT_IGNITION_EULA=Y', '-e', 'GATEWAY_ADMIN_USERNAME=admin', '-e', "GATEWAY_ADMIN_PASSWORD=$script:AdminPw",
        '-e', 'IGNITION_EDITION=standard', "inductiveautomation/ignition:$Image") + $extra
    $ErrorActionPreference = 'Continue'
    & docker @createArgs *> $null
    if ($LASTEXITCODE -ne 0) { return $false }
    $leaf = Split-Path $Modl -Leaf
    return (Invoke-DockerQuiet cp $Modl "${Name}:$script:Ign/user-lib/modules/$leaf") -eq 0
}

# True when the module answers on http://127.0.0.1:<port>/system/doom/health. Only its own JSON
# counts: while the gateway commissions, every path serves the commissioning page.
function Test-Health([int]$Port) {
    return (Get-Text "http://127.0.0.1:$Port/system/doom/health" 3) -match '"status":"(ok|ready)"'
}

# Commissions a new gateway headlessly through its commissioning API: accepts the module's
# certificate, then finishes and starts the gateway. Returns '' once the module answers, or why
# not when the gateway refuses the module or 6 minutes pass.
function Invoke-Commissioning([string]$Name, [int]$Port) {
    $base = "http://127.0.0.1:$Port"   # 127.0.0.1, not localhost: avoids slow IPv6 attempts
    $accepted = $false; $finished = $false; $empty = 0; $start = Get-Date
    while (((Get-Date) - $start).TotalSeconds -lt 360) {
        if (Test-Health $Port) { return '' }
        $b = Get-Text "$base/bootstrap" 3
        if ($b -match '"modules"' -and -not $accepted) {
            if ((Get-Text "$base/get-step?step=modules") -match 'com\.doom\.perspective') {
                $accepted = Send-Json "$base/post-step" '{"id":"modules","step":"modules","data":{"acceptedLicenses":[],"acceptedCertificates":["com.doom.perspective"]}}'
            }
        } elseif ($b -match '"steps":\{\}' -and -not $finished) {
            # Nothing left to commission: start the gateway. Without a module step, wait for a few
            # empty answers first, so an early-boot one can't skip it.
            $empty++
            if ($accepted -or $empty -ge 3) {
                $finished = Send-Json "$base/post-step" '{"id":"finished","step":"finished","data":{"startGateway":true}}'
            }
        }
        $refused = Get-DockerOutput logs $Name |
            Where-Object { $_ -match '(?i)quarantine|incompatible|requires.*(ignition|platform|framework)' -and $_ -match '(?i)doom|com\.doom' } |
            Select-Object -Last 1
        if ($refused) { return ($refused -replace '^.*\]: ', '') }
        Start-Sleep -Seconds 4
    }
    $last = Get-DockerOutput logs $Name | Where-Object { $_ -match '(?i)com\.doom|D\.[A-Z]' -and $_ -match ' E \[| W \[' } | Select-Object -Last 1
    $why = 'the module did not answer at /system/doom/health within 6 minutes'
    if ($last) { $why += ': ' + ($last -replace '^.*\]: ', '') }
    return $why
}

# Waits until the module answers on http://127.0.0.1:<port> (after a restart).
function Wait-Ready([int]$Port) {
    $start = Get-Date
    while (-not (Test-Health $Port)) {
        if (((Get-Date) - $start).TotalSeconds -gt 300) { Stop-WithError 'the module did not answer after 5 minutes (docker logs <container>)' }
        Start-Sleep -Seconds 3
    }
    Write-Host "Ready after $([int]((Get-Date) - $start).TotalSeconds)s: http://127.0.0.1:$Port/system/doom"
}

# The setup code the module logged at its last start (it sets the module's master password on the
# first visit to the start page), or ''. $Since: only log lines since then (Unix seconds).
function Get-SetupCode([string]$Name, [long]$Since = 0) {
    $logArgs = @('logs', $Name)
    if ($Since) { $logArgs = @('logs', '--since', "$Since", $Name) }
    $line = Get-DockerOutput @logArgs | Where-Object { $_ -match '(?i)setup code' } | Select-Object -Last 1
    if ($line -match '([A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4})') { return $Matches[1] }
    return ''
}
