#!/usr/bin/env bash
# Copy the DOOM IWADs from an install into the folder layout the module uses.
#
# Usage: scripts/import-game-data.sh <your Doom folder> [destination]   (Windows: Git Bash, or
#        scripts\import-game-data.ps1)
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
# files under base/ (base/DOOM.WAD, base/doom2/DOOM2.WAD, base/tnt/TNT.WAD, ...) and the 2024
# re-release's own versions in rerelease/. Each IWAD is taken once: a classic copy over a
# re-release one (which is untested with this engine), a known version over an unknown one, then
# the one nearest the top. The others found are listed as skipped.
#
# The destination (default assets/, gitignored) is laid out as a gateway's user-lib/doom/ folder:
# the IWADs go in its iwads/ subfolder, under upper-case names. Give a gateway's user-lib/doom
# folder to copy them straight to it.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="${1:-}"
DEST="${2:-$ROOT/assets}"
[ -n "$SRC" ] && [ -d "$SRC" ] || { sed -n '2,23p' "$0"; exit 1; }
SRC="$(cd "$SRC" && pwd)"

md5() { if command -v md5sum >/dev/null; then md5sum "$1" | cut -d' ' -f1; else command md5 -q "$1"; fi; }
upper() { printf '%s' "$1" | tr '[:lower:]' '[:upper:]'; }
lower() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]'; }

# The version an IWAD's checksum names, or nothing
version() {
    case "$1" in
        c4fe9fd920207691a9f493668e0a2083) echo "The Ultimate Doom 1.9" ;;
        1cd63c5ddff1bf8ce844237f580e9cf3) echo "Doom 1.9, registered" ;;
        fb35c4a5a9fd49ec29ab6e900572c524) echo "The Ultimate Doom, BFG Edition" ;;
        25e1459ca71d321525f84628f45ca8cd) echo "Doom II 1.9" ;;
        c3bea40570c23e511a7ed3ebcd9865f7) echo "Doom II, BFG Edition" ;;
        4e158d9953c79ccf97bd0663244cc6b6) echo "TNT: Evilution, Final Doom" ;;
        1d39e405bf6ee3df69a8d2646c8d5c49) echo "TNT: Evilution, id Anthology" ;;
        75c8cf89566741fa9d22447604053bd7) echo "The Plutonia Experiment, Final Doom" ;;
        3493be7e1e2588bc9c8b31eab2587a04) echo "The Plutonia Experiment, id Anthology" ;;
        f0cefca49926d00903cf57551d901abe) echo "Doom shareware 1.9" ;;
    esac
}

# Every IWAD found, as "rerelease|unknown|depth|NAME|md5|path", best first for each name
found=""
while IFS= read -r -d '' f; do
    rel="${f#"$SRC"/}"
    rr=0
    case "/$(lower "$rel")" in */rerelease/*) rr=1 ;; esac
    sum=$(md5 "$f")
    unknown=1
    [ -z "$(version "$sum")" ] || unknown=0
    depth=$(printf '%s' "$rel" | tr -cd '/' | wc -c | tr -d ' ')
    found+="$rr|$unknown|$depth|$(upper "$(basename "$f")")|$sum|$rel"$'\n'
done < <(find "$SRC" -maxdepth 5 -type f \( -iname doom.wad -o -iname doom2.wad -o -iname tnt.wad \
    -o -iname plutonia.wad -o -iname doom1.wad \) -print0)
[ -n "$found" ] || { echo "ERROR: no IWADs (DOOM.WAD, DOOM2.WAD, TNT.WAD, PLUTONIA.WAD, DOOM1.WAD) under $SRC" >&2; exit 1; }

mkdir -p "$DEST/iwads"
taken_name=""; taken_sum=""; taken_rel=""; n=0; skipped=()
while IFS='|' read -r rr unknown depth name sum rel; do
    [ -n "$name" ] || continue
    if [ "$name" = "$taken_name" ]; then
        if [ "$sum" = "$taken_sum" ]; then why="the same file as $taken_rel"
        elif [ "$rr" = 1 ]; then why="the 2024 re-release's version"
        else why="another copy; $taken_rel was taken"; fi
        skipped+=("$rel ($why)")
        continue
    fi
    taken_name="$name"; taken_sum="$sum"; taken_rel="$rel"
    [ "$SRC/$rel" -ef "$DEST/iwads/$name" ] || cp -f "$SRC/$rel" "$DEST/iwads/$name"
    n=$((n + 1))
    v=$(version "$sum")
    if [ "$rr" = 1 ]; then v="the 2024 re-release's version, untested with this engine${v:+; $v}"
    elif [ -z "$v" ]; then v="unrecognized version; may still work"; fi
    printf '%-13s from %s (%s)\n' "$name" "$rel" "$v"
done < <(printf '%s' "$found" | LC_ALL=C sort -t'|' -k4,4 -k1,1n -k2,2n -k3,3n -k6,6)
for s in ${skipped[@]+"${skipped[@]}"}; do echo "Skipped $s"; done
echo "Imported $n IWAD(s) into $DEST/iwads"
