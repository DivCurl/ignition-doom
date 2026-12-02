# get-assets.ps1
# Fetch the free assets the module uses: DOOM1.WAD, the shareware episode (id Software's, free to
# share), and the FluidR3_GM soundfonts the music plays with (CC BY 3.0 and MIT, about 99 MB).
# Windows PowerShell 5.1 or PowerShell 7; same behavior as get-assets.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\get-assets.ps1 [destination]
#
# The destination (default assets\, gitignored but for DOOM1.WAD) gets them as a gateway's
# user-lib\doom\ folder has them: iwads\DOOM1.WAD and soundfonts\*-mp3.js. Files already there are
# skipped. DOOM1.WAD ships with this repository: it is copied or restored from there, and downloaded
# from the repository on GitHub when this script runs on its own (from the release's setup zip).

param(
    [Parameter(Position = 0)][string]$Destination
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Windows PowerShell 5.1 downloads far slower with it
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12

$root = Split-Path $PSScriptRoot -Parent
if (-not $Destination) { $Destination = Join-Path $root 'assets' }
$Destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)

$doom1Md5 = 'f0cefca49926d00903cf57551d901abe'   # DOOM1.WAD 1.9, 4,196,020 bytes
# Pinned: DOOM1.WAD at a release tag, the soundfonts at the commits tested with
$doom1Url = 'https://raw.githubusercontent.com/DivCurl/ignition-doom/v1.1.0.2026112716-stable/assets/iwads/DOOM1.WAD'
$sfBase = 'https://cdn.jsdelivr.net/gh/gleitz/midi-js-soundfonts@044fab8e1456bfafc5776e86dfd6bb8697149aef/FluidR3_GM'
# gleitz's set has no percussion; paulrosen's fork does
$percUrl = 'https://raw.githubusercontent.com/paulrosen/midi-js-soundfonts/cbd6b6f6d1af89ebfb69402860741288f08ff8b7/FluidR3_GM/percussion-mp3.js'
# The instruments the music of DOOM1, DOOM2, TNT and PLUTONIA uses (from MusInstrumentScanner)
$instruments = @(
    'acoustic_grand_piano', 'electric_piano_1', 'harpsichord', 'vibraphone', 'tubular_bells',
    'rock_organ', 'church_organ', 'acoustic_guitar_nylon', 'electric_guitar_clean',
    'electric_guitar_muted', 'overdriven_guitar', 'distortion_guitar', 'guitar_harmonics',
    'acoustic_bass', 'electric_bass_finger', 'electric_bass_pick', 'slap_bass_1', 'slap_bass_2',
    'synth_bass_1', 'synth_bass_2', 'string_ensemble_1', 'string_ensemble_2',
    'violin', 'cello', 'orchestral_harp', 'pizzicato_strings', 'tremolo_strings', 'dulcimer',
    'synth_strings_1', 'synth_strings_2', 'choir_aahs', 'trumpet', 'trombone', 'tuba',
    'french_horn', 'brass_section', 'synth_brass_1', 'synth_brass_2', 'flute',
    'lead_1_square', 'lead_2_sawtooth', 'pad_2_warm', 'pad_7_halo', 'fx_7_echoes',
    'timpani', 'melodic_tom', 'synth_drum', 'reverse_cymbal', 'guitar_fret_noise'
)

function Save-Url([string]$Url, [string]$File) {
    try { Invoke-WebRequest -Uri $Url -OutFile $File -UseBasicParsing -TimeoutSec 120; return $true }
    catch { return $false }
}
function Get-Md5([string]$File) { return (Get-FileHash -LiteralPath $File -Algorithm MD5).Hash.ToLowerInvariant() }

$iwads = Join-Path $Destination 'iwads'
$fonts = Join-Path $Destination 'soundfonts'
New-Item -ItemType Directory -Force -Path $iwads, $fonts | Out-Null
$failed = $false

# DOOM1.WAD: this repository's copy (restored from git if it's missing), else GitHub's
$wad = Join-Path $iwads 'DOOM1.WAD'
$repoWad = Join-Path $root 'assets\iwads\DOOM1.WAD'
if (Get-ChildItem -LiteralPath $iwads -File | Where-Object { $_.Name -ieq 'doom1.wad' }) {
    Write-Host 'DOOM1.WAD: already there'
} else {
    $from = ''
    if (-not (Test-Path -LiteralPath $repoWad) -and (Get-Command git -ErrorAction SilentlyContinue)) {
        $ErrorActionPreference = 'Continue'
        & git -C $root checkout -- assets/iwads/DOOM1.WAD *> $null
        if ($LASTEXITCODE -eq 0) { $from = 'restored from git' }
        $ErrorActionPreference = 'Stop'
    }
    if ((Test-Path -LiteralPath $repoWad) -and (Get-Md5 $repoWad) -eq $doom1Md5) {
        if ((Resolve-Path -LiteralPath $repoWad).Path -ne [IO.Path]::GetFullPath($wad)) { Copy-Item -LiteralPath $repoWad -Destination $wad -Force }
        if (-not $from) { $from = 'copied from this repository' }
    } elseif ((Save-Url $doom1Url "$wad.part") -and (Get-Md5 "$wad.part") -eq $doom1Md5) {
        Move-Item -LiteralPath "$wad.part" -Destination $wad -Force
        $from = 'downloaded from GitHub'
    }
    if (Test-Path -LiteralPath "$wad.part") { Remove-Item -LiteralPath "$wad.part" -Force }
    if ($from -and (Test-Path -LiteralPath $wad)) {
        Write-Host "DOOM1.WAD: $from"
    } else {
        Write-Host -ForegroundColor Red "DOOM1.WAD: FAILED (download $doom1Url into $iwads\)"
        $failed = $true
    }
}

# The soundfonts
$got = 0; $had = 0; $bad = @()
foreach ($name in $instruments + 'percussion') {
    $f = Join-Path $fonts "$name-mp3.js"
    if ((Test-Path -LiteralPath $f) -and (Get-Item -LiteralPath $f).Length -gt 0) { $had++; continue }
    $url = if ($name -eq 'percussion') { $percUrl } else { "$sfBase/$name-mp3.js" }
    if (Save-Url $url "$f.part") {
        Move-Item -LiteralPath "$f.part" -Destination $f -Force; $got++
    } else {
        if (Test-Path -LiteralPath "$f.part") { Remove-Item -LiteralPath "$f.part" -Force }
        $bad += $name
    }
}
if ($bad.Count -gt 0) {
    Write-Host -ForegroundColor Red "Soundfonts: $got downloaded, $had already there, FAILED: $($bad -join ' ')"
    $failed = $true
} else {
    Write-Host "Soundfonts: $got downloaded, $had already there"
}

if ($failed) {
    Write-Host -ForegroundColor Red 'Some downloads failed; run this again to retry them.'
    exit 1
}
Write-Host "Assets in $Destination"
