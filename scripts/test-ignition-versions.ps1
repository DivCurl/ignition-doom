# test-ignition-versions.ps1
# Install the module on one or more Ignition versions in Docker and smoke-test each one: the
# gateway is commissioned headlessly through its own API, DOOM1.WAD goes in, and a real game is
# started and has to draw a frame and load its sound list. Prints a PASS/FAIL table; exits 1 if
# any failed.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as test-ignition-versions.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\test-ignition-versions.ps1 [options] [version...]
#
#   e.g.  scripts\test-ignition-versions.ps1 8.3.0 8.3.1 2027.2.0-beta2
#
#   version          an inductiveautomation/ignition image tag (default: 8.3.0 8.3.1)
#   -Modl FILE       module to test (default: the newest unsigned build for each version's line:
#                    the -ign2027.modl for 2027.x tags, the 8.3 build for the others). A signed
#                    module is installed without allowing unsigned modules, so signing is tested too.
#   -MinVersion V    TEST ONLY: install a copy whose requiredIgnitionVersion is V, to probe whether
#                    older releases would work (unsigned modules only)
#   -Pull            pull the images again even if present (e.g. to refresh a floating tag such as "8.3")
#   -Keep            keep every gateway running afterwards
#   -KeepPassing     keep only the gateways that pass (failed ones are removed)
#   -Heap MB         gateway Java heap (default 2048; enough to play on the kept gateways)
#   -Jvm ARG,...     extra JVM or wrapper arguments for the gateways, e.g.
#                    -Jvm '-Xlog:gc:file=/usr/local/bin/ignition/logs/gc.log'. Under -File a comma list
#                    arrives as one string, so it is split at each comma followed by '-':
#                    -Jvm '-Xms2g,-Xlog:gc*,safepoint' gives -Xms2g and -Xlog:gc*,safepoint
#   -Port N          first host port (default 18130; one port per version)
#
# Each version runs in its own container, doom-test-<version>, one after another; an existing
# container of that name is replaced. Each run has its own random gateway admin password, shown
# for the gateways kept. Needs docker and Windows' curl.exe.

param(
    [Parameter(Position = 0, ValueFromRemainingArguments = $true)][string[]]$Versions,
    [string]$Modl,
    [string]$MinVersion,
    [switch]$Pull,
    [switch]$Keep,
    [switch]$KeepPassing,
    [int]$Heap = 2048,
    [string[]]$Jvm = @(),
    [int]$Port = 18130
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem

$image = 'inductiveautomation/ignition'
$script:AdminPw = 'doomtest-' + [guid]::NewGuid().ToString('N').Substring(0, 12)   # used by New-Gateway
if (-not $Versions) { $Versions = @('8.3.0', '8.3.1') }
# Under powershell -File, -Jvm 'a,b' arrives as one string: split it at commas that start a new
# argument (followed by '-'), so an argument's own commas (-Xlog:gc*,safepoint) stay in it
$Jvm = @($Jvm | ForEach-Object { $_ -split ',(?=-)' } | Where-Object { $_ })

if (-not (Get-Command curl.exe -ErrorAction SilentlyContinue)) { Stop-WithError 'curl.exe not found' }
Assert-Docker
$doom1 = Join-Path $script:RepoRoot 'assets\iwads\DOOM1.WAD'
if (-not (Test-Path -LiteralPath $doom1)) { Stop-WithError 'assets\iwads\DOOM1.WAD is missing (scripts\get-assets.ps1)' }
if ($Modl -and -not (Test-Path -LiteralPath $Modl)) { Stop-WithError "-Modl file not found: $Modl" }

$work = Join-Path $env:TEMP ('doom-version-test-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $work | Out-Null

# Runs curl.exe and returns its output as one string ('' on failure).
function Invoke-Curl {
    $ErrorActionPreference = 'Continue'
    $out = & curl.exe -s @args 2>$null
    return ($out -join "`n")
}

# Which build a version gets: -Modl if given, else the newest unsigned build for its Ignition
# line (2027.x tags: the -ign2027.modl; all others: the 8.3 build). $null when there is none.
function Get-ModlFor([string]$Tag) {
    if ($Modl) { return (Resolve-Path -LiteralPath $Modl).Path }
    $suffix = if ($Tag -like '2027*') { '-ign2027' } else { '' }
    $pattern = '^doom-perspective-v[0-9.]+' + [regex]::Escape($suffix) + '\.modl$'
    $f = Get-ChildItem -Path (Join-Path $script:RepoRoot 'ignition-module\build') -Filter 'doom-perspective-v*.modl' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match $pattern } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($f) { return $f.FullName }
    return $null
}

# Sets $script:CurModl and $script:CurSigned, or returns why not.
function Initialize-Modl([string]$Tag, [string]$Name) {
    $script:CurModl = Get-ModlFor $Tag
    $script:CurSigned = $false
    if (-not $script:CurModl) {
        if ($Tag -like '2027*') { return 'no -ign2027 build found (package it: ignition-module\package-doom-modl.ps1 -Target 2027)' }
        return 'no .modl found (build and package the module first, or use -Modl)'
    }
    $zip = [IO.Compression.ZipFile]::OpenRead($script:CurModl)
    try { $script:CurSigned = [bool]($zip.Entries | Where-Object { $_.FullName -eq 'signatures.properties' }) } finally { $zip.Dispose() }
    if ($MinVersion) {
        if ($script:CurSigned) { return '-MinVersion needs an unsigned .modl (editing it breaks the signature)' }
        # The copy keeps the module's file name, as the gateway would see it installed
        $dir = Join-Path $work $Name
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        $copy = Join-Path $dir (Split-Path $script:CurModl -Leaf)
        Copy-Item -LiteralPath $script:CurModl -Destination $copy -Force
        $zip = [IO.Compression.ZipFile]::Open($copy, 'Update')
        try {
            $entry = $zip.GetEntry('module.xml')
            $reader = [IO.StreamReader]::new($entry.Open())
            $xml = $reader.ReadToEnd(); $reader.Dispose()
            $xml = $xml -replace '<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>', "<requiredIgnitionVersion>$MinVersion</requiredIgnitionVersion>"
            $entry.Delete()
            $writer = [IO.StreamWriter]::new($zip.CreateEntry('module.xml').Open(), [Text.UTF8Encoding]::new($false))
            $writer.Write($xml); $writer.Dispose()
        } catch { return 'could not patch module.xml' } finally { $zip.Dispose() }
        $script:CurModl = $copy
    }
    return ''
}

# The shareware WAD, staged as user-lib/doom/iwads/ so one docker cp makes the folders
$staged = Join-Path $work 'doom\iwads'
New-Item -ItemType Directory -Force -Path $staged | Out-Null
Copy-Item -LiteralPath $doom1 -Destination $staged
$cookies = Join-Path $work 'cookies'
New-Item -ItemType Directory -Force -Path $cookies | Out-Null

function Write-Step([string]$Text) { Write-Host -NoNewline ('  {0,-46}' -f $Text) }
function Get-Failure([string]$Why) { Write-Host 'FAIL'; Write-Host "      $Why"; return "FAIL  $Why" }

# Returns "PASS ..." or "FAIL ..."
function Test-Version([string]$Tag, [int]$P, [string]$Name) {
    $base = "http://127.0.0.1:$P"
    $start = Get-Date
    Write-Host ''
    Write-Host "[$Tag]  container $Name, port $P"

    Write-Step 'image'
    if ($Pull -or (Invoke-DockerQuiet image inspect "${image}:$Tag") -ne 0) {
        if ((Invoke-DockerQuiet pull -q "${image}:$Tag") -ne 0) { return (Get-Failure "could not pull ${image}:$Tag") }
    }
    Write-Host 'ok'

    Write-Step 'module'
    $why = Initialize-Modl $Tag $Name
    if ($why) { return (Get-Failure $why) }
    Write-Host "$(Split-Path $script:CurModl -Leaf) ($(if ($script:CurSigned) { 'signed' } else { 'unsigned' }))"

    Write-Step 'create gateway + copy module and WAD'
    if (-not (New-Gateway $Name $P $Tag $script:CurModl $script:CurSigned $Heap $Jvm)) { return (Get-Failure 'could not create the container or copy the module in') }
    if ((Invoke-DockerQuiet cp (Join-Path $work 'doom') "${Name}:$script:Ign/user-lib/") -ne 0) { return (Get-Failure 'could not copy DOOM1.WAD into the container') }
    if ((Invoke-DockerQuiet start $Name) -ne 0) { return (Get-Failure 'could not start the container') }
    # The module writes its own folders in user-lib/doom/, so the gateway's user owns it
    [void](Invoke-DockerQuiet exec -u root $Name chown -R ignition:ignition $script:DoomDir)
    Write-Host 'ok'

    Write-Step 'commission + start gateway (up to 6 min)'
    $why = Invoke-Commissioning $Name $P
    if ($why) { return (Get-Failure "module not running: $why") }
    Write-Host "ok ($([int]((Get-Date) - $start).TotalSeconds)s)"

    $gw = ''
    if ((Invoke-Curl -m 5 "$base/system/gwinfo") -match 'Version=([^;]+)') { $gw = $Matches[1] }

    Write-Step 'health: status ok, DOOM1.WAD found'
    if ((Invoke-Curl -m 5 "$base/system/doom/health") -notmatch '"status":"(ok|ready)".*DOOM1\.WAD') { return (Get-Failure 'health JSON missing status or WAD') }
    Write-Host 'ok'

    Write-Step 'start page + owner.js + owner state'
    if ((Invoke-Curl -m 5 "$base/system/doom/") -notmatch '<title>Ignition DOOM</title>') { return (Get-Failure 'start page not served') }
    if ((Invoke-Curl -o NUL -w '%{http_code}' -m 5 "$base/system/doom/static/owner.js") -ne '200') { return (Get-Failure 'owner.js not served') }
    if ((Invoke-Curl -m 5 "$base/system/doom/owner/state") -notmatch '"setupRequired":true') { return (Get-Failure 'owner state wrong') }
    Write-Host 'ok'

    $sid = [guid]::NewGuid().ToString()
    # The game belongs to the browser that started it: keep its cookie, as a browser would
    $jar = Join-Path $cookies "$Tag.txt"
    Write-Step 'start single-player game'
    $code = Invoke-Curl -o NUL -w '%{http_code}' -m 30 -c $jar -b $jar "$base/system/doom/play?wad=DOOM1&session=$sid"
    if ($code -ne '200') { return (Get-Failure "/play returned $code") }
    Write-Host 'ok'

    Write-Step 'engine renders a frame (up to 60s)'
    $bytes = 0; $t0 = Get-Date
    while (((Get-Date) - $t0).TotalSeconds -lt 60) {
        $bytes = [int](Invoke-Curl -o NUL -w '%{size_download}' -m 5 -b $jar "$base/system/doom/frame?session=$sid")
        if ($bytes -gt 1000) { break }
        Start-Sleep -Seconds 2
    }
    if ($bytes -le 1000) { return (Get-Failure 'no frame rendered') }
    Write-Host "ok ($bytes bytes)"

    Write-Step 'sound list loads (up to 30s)'
    $snd = ''; $t1 = Get-Date
    while (((Get-Date) - $t1).TotalSeconds -lt 30) {
        $snd = Invoke-Curl -m 5 -b $jar "$base/system/doom/sounds?session=$sid"
        if ($snd -match '"') { break }
        Start-Sleep -Seconds 2
    }
    if ($snd -notmatch '"') { return (Get-Failure 'sound list empty') }
    Write-Host "ok ($([regex]::Matches($snd, '"[^"]*"').Count) sounds)"

    Write-Step 'another browser is refused the game'
    $code = Invoke-Curl -o NUL -w '%{http_code}' -m 5 "$base/system/doom/frame?session=$sid"
    if ($code -ne '403') { return (Get-Failure "a frame without the game's cookie returned $code") }
    Write-Host 'ok'

    $errs = @(Get-DockerOutput logs $Name | Where-Object { $_ -match ' E \[D\.' }).Count
    $note = if ($errs -gt 0) { ", $errs DOOM error log line(s) - check docker logs $Name" } else { '' }
    $gwName = if ($gw) { $gw } else { $Tag }
    return "PASS  gateway $gwName, $([int]((Get-Date) - $start).TotalSeconds)s$note"
}

Write-Host ''
Write-Host "=== Ignition DOOM version test: $($Versions -join ' ') ==="
Write-Host "Module: $(if ($Modl) { $Modl } else { 'the 8.3 build, or the -ign2027 build for 2027.x tags' })"
if ($MinVersion) { Write-Host "NOTE: requiredIgnitionVersion overridden to $MinVersion (test copy only)" }

$results = @()
$failed = $false
try {
    $i = 0
    foreach ($v in $Versions) {
        $name = 'doom-test-' + ($v -replace '[^A-Za-z0-9]', '-')
        $p = $Port + $i
        # Another container on the port would stop this one starting (its own old container is replaced)
        $busy = @(Get-DockerOutput ps --filter "publish=$p" --format '{{.Names}}' | Where-Object { $_ -and $_ -ne $name })
        if ($busy.Count -gt 0) {
            $result = "FAIL  port $p is in use by container '$($busy[0])' (use -Port)"
            Write-Host ''; Write-Host "[$v]  $result"
        } else {
            # Test-Version writes its steps with Write-Host; its one output is the result line
            $result = @(Test-Version $v $p $name)[-1]
        }
        $results += ('{0,-18} {1}' -f $v, $result)
        if ($result -notlike 'PASS*') { $failed = $true }
        if ($busy.Count -gt 0) {
        } elseif ($Keep -or ($KeepPassing -and $result -like 'PASS*')) {
            Write-Host "  kept: http://127.0.0.1:$p/system/doom (gateway login: admin / $script:AdminPw)"
        } else {
            [void](Invoke-DockerQuiet rm -f $name)
        }
        $i++
    }
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host ''
Write-Host '=== Results ==='
$results | ForEach-Object { Write-Host "  $_" }
if ($failed) { exit 1 }
