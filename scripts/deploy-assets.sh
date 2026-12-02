#!/usr/bin/env bash
# Copy the IWADs, PWADs, soundfonts and optional start page logos into a running test gateway's
# user-lib/doom/.
#
# Usage: scripts/deploy-assets.sh <container-name> [options]   (Windows: Git Bash, or
#        scripts\deploy-assets.ps1)
#
# Options (without -w, -p, -s or -b, all four):
#   -w, --wads      the IWADs (iwads/*.wad)
#   -p, --pwads     the PWADs and mods (pwads/*.wad, *.pk3, *.pk7)
#   -s, --sounds    the soundfonts the music plays with (soundfonts/)
#   -b, --branding  the optional start page logos (branding/; up to 3 .png/.jpg/.jpeg/.svg)
#   -a, --all       all four
#   --clean         empty those folders on the gateway first (otherwise files are added or replaced)
#   --data DIR      the asset folders (default assets/, laid out as user-lib/doom/; scripts/get-assets.sh
#                   and scripts/import-game-data.sh fill it)
#
# user-lib/doom/ ends up owned by the gateway's 'ignition' user: the module writes its own folders
# there (each game's saves, the players).
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '2,19p' "$0"; exit 1; }
NAME="$1"; shift
DATA="$ROOT/assets"
WADS=false; PWADS=false; SOUNDS=false; BRANDING=false; CLEAN=false
while [ $# -gt 0 ]; do
    case "$1" in
        -w|--wads)     WADS=true ;;
        -p|--pwads)    PWADS=true ;;
        -s|--sounds)   SOUNDS=true ;;
        -b|--branding) BRANDING=true ;;
        -a|--all)      WADS=true; PWADS=true; SOUNDS=true; BRANDING=true ;;
        --clean)       CLEAN=true ;;
        --data)        [ $# -ge 2 ] || die "--data needs a folder"; DATA="$2"; shift ;;
        *) die "unknown option $1" ;;
    esac
    shift
done
$WADS || $PWADS || $SOUNDS || $BRANDING || { WADS=true; PWADS=true; SOUNDS=true; BRANDING=true; }
[ -d "$DATA" ] || die "not a folder: $DATA"

require_docker
require_running "$NAME"

root_exec() { docker exec -u root "$NAME" sh -c "$1"; }
root_exec "mkdir -p '$DOOM_DIR' && chown ignition:ignition '$DOOM_DIR'"

# Files in $DATA/<folder> matching the patterns (any case), one per line.
list_files() {
    local dir="$DATA/$1"; shift
    [ -d "$dir" ] || return 0
    local args=() p
    for p in "$@"; do args+=(-o -iname "$p"); done
    find "$dir" -maxdepth 1 -type f \( "${args[@]:1}" \) | LC_ALL=C sort
}

# Copies the listed files into user-lib/doom/<folder>/ (emptied first with --clean), one docker cp
# each, and prints "<label>: <names>". $3 is printed when there are none.
deploy() {
    local folder="$1" label="$2" none="$3" files f n=0 names=""
    files=$(cat)
    $CLEAN && root_exec "rm -rf '$DOOM_DIR/$folder'"
    root_exec "mkdir -p '$DOOM_DIR/$folder'"
    while IFS= read -r f; do
        [ -n "$f" ] || continue
        docker cp "$(hostpath "$f")" "$NAME:$DOOM_DIR/$folder/" >/dev/null 2>&1 || die "could not copy $f into $NAME"
        n=$((n + 1))
        [ $n -le 8 ] && names="$names $(basename "$f")"
    done <<< "$files"
    root_exec "chown -R ignition:ignition '$DOOM_DIR/$folder'"
    if [ $n -eq 0 ]; then
        echo "$label: none ($none)"
    elif [ $n -le 8 ]; then
        echo "$label:$names"
    else
        echo "$label: $n files"
    fi
}

if $WADS; then
    list_files iwads '*.wad' | deploy iwads IWADs \
        "put them in $DATA/iwads: scripts/get-assets.sh for DOOM1.WAD, scripts/import-game-data.sh for yours"
fi
if $PWADS; then
    list_files pwads '*.wad' '*.pk3' '*.pk7' | deploy pwads PWADs "optional; put them in $DATA/pwads"
fi
if $SOUNDS; then
    # Many small files: one docker cp of the whole folder
    n=0
    [ -d "$DATA/soundfonts" ] && n=$(find "$DATA/soundfonts" -maxdepth 1 -type f -iname '*.js' | wc -l | tr -d ' ')
    $CLEAN && root_exec "rm -rf '$DOOM_DIR/soundfonts'"
    root_exec "mkdir -p '$DOOM_DIR/soundfonts'"
    if [ "$n" -gt 0 ]; then
        docker cp "$(hostpath "$DATA/soundfonts")/." "$NAME:$DOOM_DIR/soundfonts/" >/dev/null 2>&1 \
            || die "could not copy $DATA/soundfonts into $NAME"
        root_exec "rm -f '$DOOM_DIR/soundfonts/.gitkeep'"
        echo "Soundfonts: $n files"
    else
        echo "Soundfonts: none (the music stays silent; scripts/get-assets.sh fetches them)"
    fi
    root_exec "chown -R ignition:ignition '$DOOM_DIR/soundfonts'"
fi
if $BRANDING; then
    logos=$(list_files branding '*.png' '*.jpg' '*.jpeg' '*.svg')
    printf '%s\n' "$logos" | deploy branding Branding "optional; put up to 3 logos in $DATA/branding"
    [ "$(printf '%s\n' "$logos" | grep -c . || true)" -le 3 ] || echo "  (the start page shows the first 3 by name)"
fi
