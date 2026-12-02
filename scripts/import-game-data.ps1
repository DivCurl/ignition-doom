# import-game-data.ps1
# Copy the DOOM IWADs from an install into the folder layout the module uses.
# Windows PowerShell 5.1 or PowerShell 7; same behavior as import-game-data.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 <your Doom folder> [destination]
#
# Looks for the classic IWADs, in any case and up to five folders down:
#
#   DOOM.WAD       The Ultimate Doom (or the registered Doom)
#   DOOM2.WAD      Doom II
#   TNT.WAD        Final Doom: TNT: Evilution
#   PLUTONIA.WAD   Final Doom: The Plutonia Experiment
#   DOOM1.WAD      the shareware episode
#
# So Steam's and GOG's installs work as they are. Steam's Ultimate Doom and Doom II keep the classic
# files under base\ (base\DOOM.WAD, base\doom2\DOOM2.WAD, base\tnt\TNT.WAD, ...) and the 2024
# re-release's own versions in rerelease\. Each IWAD is taken once: a classic copy over a
# re-release one (which is untested with this engine), a known version over an unknown one, then
# the one nearest the top. The others found are listed as skipped.
#
# The destination (default assets\, gitignored) is laid out as a gateway's user-lib\doom\ folder:
# the IWADs go in its iwads\ subfolder, under upper-case names. Give a gateway's user-lib\doom
# folder to copy them straight to it.

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Source,
    [Parameter(Position = 1)][string]$Destination
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Source -PathType Container)) {
    Write-Host -ForegroundColor Red "ERROR: not a folder: $Source"
    exit 1
}
$Source = (Resolve-Path -LiteralPath $Source).Path.TrimEnd('\')
if (-not $Destination) { $Destination = Join-Path (Split-Path $PSScriptRoot -Parent) 'assets' }
$Destination = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)

# The version an IWAD's checksum names
$versions = @{
    'c4fe9fd920207691a9f493668e0a2083' = 'The Ultimate Doom 1.9'
    '1cd63c5ddff1bf8ce844237f580e9cf3' = 'Doom 1.9, registered'
    'fb35c4a5a9fd49ec29ab6e900572c524' = 'The Ultimate Doom, BFG Edition'
    '25e1459ca71d321525f84628f45ca8cd' = 'Doom II 1.9'
    'c3bea40570c23e511a7ed3ebcd9865f7' = 'Doom II, BFG Edition'
    '4e158d9953c79ccf97bd0663244cc6b6' = 'TNT: Evilution, Final Doom'
    '1d39e405bf6ee3df69a8d2646c8d5c49' = 'TNT: Evilution, id Anthology'
    '75c8cf89566741fa9d22447604053bd7' = 'The Plutonia Experiment, Final Doom'
    '3493be7e1e2588bc9c8b31eab2587a04' = 'The Plutonia Experiment, id Anthology'
    'f0cefca49926d00903cf57551d901abe' = 'Doom shareware 1.9'
}
$names = 'doom.wad', 'doom2.wad', 'tnt.wad', 'plutonia.wad', 'doom1.wad'

# Every IWAD found, best first for each name
$found = @(Get-ChildItem -LiteralPath $Source -Recurse -Depth 4 -File -ErrorAction SilentlyContinue |
    Where-Object { $names -contains $_.Name.ToLowerInvariant() } | ForEach-Object {
        $rel = $_.FullName.Substring($Source.Length).TrimStart('\').Replace('\', '/')
        $sum = (Get-FileHash -LiteralPath $_.FullName -Algorithm MD5).Hash.ToLowerInvariant()
        [pscustomobject]@{
            Name      = $_.Name.ToUpperInvariant()
            ReRelease = [int](('/' + $rel.ToLowerInvariant()) -like '*/rerelease/*')
            Unknown   = [int](-not $versions.ContainsKey($sum))
            Depth     = ($rel.ToCharArray() | Where-Object { $_ -eq '/' }).Count
            Sum       = $sum
            Rel       = $rel
            Full      = $_.FullName
        }
    } | Sort-Object Name, ReRelease, Unknown, Depth, Rel)
if ($found.Count -eq 0) {
    Write-Host -ForegroundColor Red "ERROR: no IWADs (DOOM.WAD, DOOM2.WAD, TNT.WAD, PLUTONIA.WAD, DOOM1.WAD) under $Source"
    exit 1
}

$iwads = Join-Path $Destination 'iwads'
New-Item -ItemType Directory -Force -Path $iwads | Out-Null
$taken = $null; $n = 0; $skipped = @()
foreach ($w in $found) {
    if ($taken -and $w.Name -eq $taken.Name) {
        $why = if ($w.Sum -eq $taken.Sum) { "the same file as $($taken.Rel)" }
               elseif ($w.ReRelease) { "the 2024 re-release's version" }
               else { "another copy; $($taken.Rel) was taken" }
        $skipped += "$($w.Rel) ($why)"
        continue
    }
    $taken = $w
    $target = Join-Path $iwads $w.Name
    if ([IO.Path]::GetFullPath($w.Full) -ne [IO.Path]::GetFullPath($target)) { Copy-Item -LiteralPath $w.Full -Destination $target -Force }
    $n++
    $v = $versions[$w.Sum]
    if ($w.ReRelease) { $v = "the 2024 re-release's version, untested with this engine$(if ($v) { "; $v" })" }
    elseif (-not $v) { $v = 'unrecognized version; may still work' }
    Write-Host ('{0,-13} from {1} ({2})' -f $w.Name, $w.Rel, $v)
}
foreach ($s in $skipped) { Write-Host "Skipped $s" }
Write-Host "Imported $n IWAD(s) into $iwads"
