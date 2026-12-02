# deploy-assets.ps1
# Copy the IWADs, PWADs, soundfonts and optional start page logos into a running test gateway's
# user-lib/doom/. Windows PowerShell 5.1 or PowerShell 7; same behavior as deploy-assets.sh.
#
#   powershell -ExecutionPolicy Bypass -File scripts\deploy-assets.ps1 <container-name> [options]
#
# Options (without -Wads, -Pwads, -Sounds or -Branding, all four):
#   -Wads          the IWADs (iwads\*.wad)
#   -Pwads         the PWADs and mods (pwads\*.wad, *.pk3, *.pk7)
#   -Sounds        the soundfonts the music plays with (soundfonts\)
#   -Branding      the optional start page logos (branding\; up to 3 .png/.jpg/.jpeg/.svg)
#   -All           all four
#   -Clean         empty those folders on the gateway first (otherwise files are added or replaced)
#   -Data DIR      the asset folders (default assets\, laid out as user-lib/doom/; scripts\get-assets.ps1
#                  and scripts\import-game-data.ps1 fill it)
#
# user-lib/doom/ ends up owned by the gateway's 'ignition' user: the module writes its own folders
# there (each game's saves, the players).

param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Name,
    [switch]$Wads,
    [switch]$Pwads,
    [switch]$Sounds,
    [switch]$Branding,
    [switch]$All,
    [switch]$Clean,
    [string]$Data
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'lib\Gateway.ps1')
if (-not $Data) { $Data = Join-Path $script:RepoRoot 'assets' }
if ($All -or -not ($Wads -or $Pwads -or $Sounds -or $Branding)) { $Wads = $Pwads = $Sounds = $Branding = [switch]$true }
if (-not (Test-Path -LiteralPath $Data -PathType Container)) { Stop-WithError "not a folder: $Data" }
$Data = (Resolve-Path -LiteralPath $Data).Path

Assert-Docker
Assert-Running $Name

function Invoke-RootExec([string]$Command) { Invoke-Docker exec -u root $Name sh -c $Command }
Invoke-RootExec "mkdir -p '$script:DoomDir' && chown ignition:ignition '$script:DoomDir'"

# Files in $Data\<folder> whose extension is one of $Extensions (any case), by name.
function Get-AssetFiles([string]$Folder, [string[]]$Extensions) {
    $dir = Join-Path $Data $Folder
    if (-not (Test-Path -LiteralPath $dir -PathType Container)) { return @() }
    return @(Get-ChildItem -LiteralPath $dir -File | Where-Object { $Extensions -contains $_.Extension.ToLowerInvariant() } |
        Sort-Object Name)
}

# Copies the files into user-lib/doom/<folder>/ (emptied first with -Clean), one docker cp each,
# and prints "<label>: <names>". $None is printed when there are none.
function Copy-Assets([string]$Folder, [string]$Label, [string]$None, [object[]]$Files) {
    if ($Clean) { Invoke-RootExec "rm -rf '$script:DoomDir/$Folder'" }
    Invoke-RootExec "mkdir -p '$script:DoomDir/$Folder'"
    foreach ($f in $Files) {
        if ((Invoke-DockerQuiet cp $f.FullName "${Name}:$script:DoomDir/$Folder/") -ne 0) { Stop-WithError "could not copy $($f.FullName) into $Name" }
    }
    Invoke-RootExec "chown -R ignition:ignition '$script:DoomDir/$Folder'"
    if ($Files.Count -eq 0) { Write-Host "${Label}: none ($None)" }
    elseif ($Files.Count -le 8) { Write-Host "${Label}: $(($Files | ForEach-Object Name) -join ' ')" }
    else { Write-Host "${Label}: $($Files.Count) files" }
}

if ($Wads) {
    Copy-Assets 'iwads' 'IWADs' "put them in $Data\iwads: scripts\get-assets.ps1 for DOOM1.WAD, scripts\import-game-data.ps1 for yours" (Get-AssetFiles 'iwads' '.wad')
}
if ($Pwads) {
    Copy-Assets 'pwads' 'PWADs' "optional; put them in $Data\pwads" (Get-AssetFiles 'pwads' '.wad', '.pk3', '.pk7')
}
if ($Sounds) {
    # Many small files: one docker cp of the whole folder
    $fonts = Get-AssetFiles 'soundfonts' '.js'
    if ($Clean) { Invoke-RootExec "rm -rf '$script:DoomDir/soundfonts'" }
    Invoke-RootExec "mkdir -p '$script:DoomDir/soundfonts'"
    if ($fonts.Count -gt 0) {
        if ((Invoke-DockerQuiet cp "$(Join-Path $Data 'soundfonts')\." "${Name}:$script:DoomDir/soundfonts/") -ne 0) { Stop-WithError "could not copy $Data\soundfonts into $Name" }
        Invoke-RootExec "rm -f '$script:DoomDir/soundfonts/.gitkeep'"
        Write-Host "Soundfonts: $($fonts.Count) files"
    } else {
        Write-Host 'Soundfonts: none (the music stays silent; scripts\get-assets.ps1 fetches them)'
    }
    Invoke-RootExec "chown -R ignition:ignition '$script:DoomDir/soundfonts'"
}
if ($Branding) {
    $logos = Get-AssetFiles 'branding' '.png', '.jpg', '.jpeg', '.svg'
    Copy-Assets 'branding' 'Branding' "optional; put up to 3 logos in $Data\branding" $logos
    if ($logos.Count -gt 3) { Write-Host '  (the start page shows the first 3 by name)' }
}
