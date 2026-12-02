#!/usr/bin/env bash
# Fetch the free assets the module uses: DOOM1.WAD, the shareware episode (id Software's, free to
# share), and the FluidR3_GM soundfonts the music plays with (CC BY 3.0 and MIT, about 99 MB).
#
# Usage: scripts/get-assets.sh [destination]   (Windows: Git Bash, or scripts\get-assets.ps1)
#
# The destination (default assets/, gitignored but for DOOM1.WAD) gets them as a gateway's
# user-lib/doom/ folder has them: iwads/DOOM1.WAD and soundfonts/*-mp3.js. Files already there are
# skipped. DOOM1.WAD ships with this repository: it is copied or restored from there, and downloaded
# from the repository on GitHub when this script runs on its own (from the release's setup zip).
# Needs curl or wget.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${1:-}"
[ $# -le 1 ] && [ "$DEST" = "${DEST#-}" ] || { sed -n '2,11p' "$0"; exit 1; }
DEST="${DEST:-$ROOT/assets}"

DOOM1_MD5=f0cefca49926d00903cf57551d901abe   # DOOM1.WAD 1.9, 4,196,020 bytes
# Pinned: DOOM1.WAD at a release tag, the soundfonts at the commits tested with
DOOM1_URL=https://raw.githubusercontent.com/DivCurl/ignition-doom/v1.1.0.2026112716-stable/assets/iwads/DOOM1.WAD
SF_BASE=https://cdn.jsdelivr.net/gh/gleitz/midi-js-soundfonts@044fab8e1456bfafc5776e86dfd6bb8697149aef/FluidR3_GM
# gleitz's set has no percussion; paulrosen's fork does
PERC_URL=https://raw.githubusercontent.com/paulrosen/midi-js-soundfonts/cbd6b6f6d1af89ebfb69402860741288f08ff8b7/FluidR3_GM/percussion-mp3.js
# The instruments the music of DOOM1, DOOM2, TNT and PLUTONIA uses (from MusInstrumentScanner)
INSTRUMENTS="
acoustic_grand_piano electric_piano_1 harpsichord vibraphone tubular_bells
rock_organ church_organ acoustic_guitar_nylon electric_guitar_clean
electric_guitar_muted overdriven_guitar distortion_guitar guitar_harmonics
acoustic_bass electric_bass_finger electric_bass_pick slap_bass_1 slap_bass_2
synth_bass_1 synth_bass_2 string_ensemble_1 string_ensemble_2
violin cello orchestral_harp pizzicato_strings tremolo_strings dulcimer
synth_strings_1 synth_strings_2 choir_aahs trumpet trombone tuba
french_horn brass_section synth_brass_1 synth_brass_2 flute
lead_1_square lead_2_sawtooth pad_2_warm pad_7_halo fx_7_echoes
timpani melodic_tom synth_drum reverse_cymbal guitar_fret_noise
"

if command -v curl >/dev/null 2>&1; then
    download() { curl -fsSL -m 120 "$1" -o "$2"; }
elif command -v wget >/dev/null 2>&1; then
    download() { wget -q -T 120 "$1" -O "$2"; }
else
    echo "ERROR: neither curl nor wget found" >&2; exit 1
fi
md5() { if command -v md5sum >/dev/null; then md5sum "$1" | cut -d' ' -f1; else command md5 -q "$1"; fi; }

mkdir -p "$DEST/iwads" "$DEST/soundfonts"
failed=0

# DOOM1.WAD: this repository's copy (restored from git if it's missing), else GitHub's
wad="$DEST/iwads/DOOM1.WAD"
repo_wad="$ROOT/assets/iwads/DOOM1.WAD"
if [ -n "$(find "$DEST/iwads" -maxdepth 1 -iname doom1.wad 2>/dev/null | head -1)" ]; then
    echo "DOOM1.WAD: already there"
else
    from=""
    if [ ! -f "$repo_wad" ] && git -C "$ROOT" rev-parse --git-dir >/dev/null 2>&1; then
        git -C "$ROOT" checkout -- assets/iwads/DOOM1.WAD 2>/dev/null && from="restored from git"
    fi
    if [ -f "$repo_wad" ] && [ "$(md5 "$repo_wad")" = "$DOOM1_MD5" ]; then
        [ "$repo_wad" -ef "$wad" ] || cp -f "$repo_wad" "$wad"
        from="${from:-copied from this repository}"
    elif download "$DOOM1_URL" "$wad.part" && [ "$(md5 "$wad.part")" = "$DOOM1_MD5" ]; then
        mv -f "$wad.part" "$wad"
        from="downloaded from GitHub"
    fi
    rm -f "$wad.part"
    if [ -n "$from" ] && [ -f "$wad" ]; then
        echo "DOOM1.WAD: $from"
    else
        echo "DOOM1.WAD: FAILED (download $DOOM1_URL into $DEST/iwads/)"
        failed=1
    fi
fi

# The soundfonts
got=0; had=0; bad=""
for name in $INSTRUMENTS percussion; do
    f="$DEST/soundfonts/$name-mp3.js"
    if [ -s "$f" ]; then had=$((had + 1)); continue; fi
    url="$SF_BASE/$name-mp3.js"
    [ "$name" = percussion ] && url="$PERC_URL"
    if download "$url" "$f.part"; then
        mv -f "$f.part" "$f"; got=$((got + 1))
    else
        rm -f "$f.part"; bad="$bad $name"
    fi
done
if [ -n "$bad" ]; then
    echo "Soundfonts: $got downloaded, $had already there, FAILED:$bad"
    failed=1
else
    echo "Soundfonts: $got downloaded, $had already there"
fi

if [ $failed -ne 0 ]; then
    echo "Some downloads failed; run this again to retry them." >&2
    exit 1
fi
echo "Assets in $DEST"
