#!/usr/bin/env bash
# Gather a release's downloads into release/vX.Y.Z/ (gitignored): the signed modules (8.3 and the
# experimental 2027), a setup zip for gateway admins (the install guide and the scripts that fetch
# the free assets and import your IWADs), a source zip (this repository at the release's tag, which
# the GPL asks to accompany the modules), SHA256SUMS.txt and draft release notes. With --publish,
# create a draft GitHub release from them, for you to review and publish on GitHub.
#
# Usage: scripts/package-release.sh [options]   (Windows: Git Bash, or scripts\package-release.ps1)
#
#   --publish          create the draft GitHub release vX.Y.Z (needs the GitHub CLI, gh, signed in,
#                      and the tag pushed)
#   --repo OWNER/NAME  the GitHub repository (default: the origin remote's)
#   --prerelease       mark the release a pre-release (default: versions below 1.0.0 are)
#
# The version is module.xml's. Before a release: bump the version, build and package every target,
# sign, run the version test, commit, and tag vX.Y.Z (docs/building.md). Without --publish, what
# would stop a release (uncommitted changes, no vX.Y.Z tag at HEAD, unsigned modules) is only a
# warning, and HEAD and unsigned modules stand in, so the files can be tried; --publish refuses
# them. Needs git, tar, and zip (or bsdtar, or Python) for the zips; openssl for a signed module's
# certificate.
set -euo pipefail

# --- This port's settings (another port changes these) ---
PRODUCT=ignition-doom
TITLE="Ignition DOOM"
MODULE_PREFIX=doom-perspective
TARGET_SUFFIXES=("" "-ign2027")
TARGET_NAMES=("Ignition 8.3.0 or later" "Ignition 2027.x (experimental)")
SETUP_FILES=(LICENSE CREDITS.md scripts/import-game-data.ps1 scripts/import-game-data.sh
    scripts/get-assets.ps1 scripts/get-assets.sh)
INSTALL_GUIDE=docs/install.md
SUMMARY="DOOM in Ignition: Mocha DOOM runs in the gateway's JVM and streams each game to the player's browser. Bring your own IWADs; the shareware DOOM1.WAD is free."

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PUBLISH=false
REPO=""
PRE=false
while [ $# -gt 0 ]; do
    case "$1" in
        --publish)    PUBLISH=true ;;
        --repo)       [ $# -ge 2 ] || { sed -n '2,20p' "$0"; exit 1; }; REPO="$2"; shift ;;
        --prerelease) PRE=true ;;
        *) sed -n '2,20p' "$0"; exit 1 ;;
    esac
    shift
done

die() { echo "ERROR: $*" >&2; exit 1; }
command -v git >/dev/null || die "git not found"
[ -f "$ROOT/$INSTALL_GUIDE" ] || die "$INSTALL_GUIDE is missing: the setup zip's INSTALL.md is made from it (write it first)"
for f in "${SETUP_FILES[@]}"; do [ -f "$ROOT/$f" ] || die "$f is missing"; done

# A Python that runs (Windows' python3 may be a store stub), or nothing
PYTHON=""
for p in python3 python; do
    if command -v "$p" >/dev/null && "$p" -c 'import zipfile' >/dev/null 2>&1; then PYTHON="$p"; break; fi
done

# A zip of folder $3 (as its top folder) inside $2
make_zip() {
    local zip="$1" parent="$2" name="$3" wintar=/c/Windows/System32/tar.exe
    rm -f "$zip"
    if command -v zip >/dev/null; then
        (cd "$parent" && zip -qr "$zip" "$name")
    elif tar --version 2>/dev/null | grep -q bsdtar; then
        tar -a -c -f "$zip" -C "$parent" "$name"
    elif [ -x "$wintar" ] && command -v cygpath >/dev/null; then
        "$wintar" -a -c -f "$(cygpath -w "$zip")" -C "$(cygpath -w "$parent")" "$name"
    elif [ -n "$PYTHON" ]; then
        (cd "$parent" && "$PYTHON" -m zipfile -c "$zip" "$name")
    else
        die "no zip, bsdtar or Python to make $zip"
    fi
}

# One file from a zip, to stdout
unzip_file() {
    if command -v unzip >/dev/null; then unzip -p "$1" "$2"
    elif [ -n "$PYTHON" ]; then "$PYTHON" -c 'import sys, zipfile; sys.stdout.buffer.write(zipfile.ZipFile(sys.argv[1]).read(sys.argv[2]))' "$1" "$2"
    else die "no unzip or Python to read $1"; fi
}

sha256() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

if command -v xmllint >/dev/null; then
    FULL=$(xmllint --xpath 'string(/modules/module/version)' "$ROOT/ignition-module/module.xml")
else
    FULL=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$ROOT/ignition-module/module.xml" | head -1)
fi
VER=$(echo "$FULL" | cut -d. -f1-3)
TAG="v$VER"
case "$VER" in 0.*) PRE=true ;; esac
OUT="$ROOT/release/$TAG"

echo
echo "=== $TITLE $VER ($TAG, module $FULL)$([ "$PRE" = true ] && echo ', pre-release') ==="

# --- What would stop a release ---
problems=()
[ -z "$(git -C "$ROOT" status --porcelain)" ] || problems+=("uncommitted changes (git status)")
HEAD=$(git -C "$ROOT" rev-parse HEAD)
tag_commit=$(git -C "$ROOT" rev-parse -q --verify "refs/tags/$TAG^{commit}" || true)
SRC_REF="$TAG"
if [ -z "$tag_commit" ]; then problems+=("no tag $TAG (git tag -a $TAG)"); SRC_REF=HEAD
elif [ "$tag_commit" != "$HEAD" ]; then problems+=("tag $TAG is not at HEAD"); fi

BUILD="$ROOT/ignition-module/build"
MOD_FILES=(); MOD_FOR=(); MOD_SIGNED=()
for i in "${!TARGET_SUFFIXES[@]}"; do
    s="${TARGET_SUFFIXES[$i]}"
    signed="$BUILD/$MODULE_PREFIX-v$FULL$s-signed.modl"
    plain="$BUILD/$MODULE_PREFIX-v$FULL$s.modl"
    if [ -f "$signed" ]; then
        MOD_FILES+=("$signed"); MOD_SIGNED+=(true)
    elif [ -f "$plain" ]; then
        problems+=("$(basename "$plain") is not signed")
        MOD_FILES+=("$plain"); MOD_SIGNED+=(false)
    else
        target=""; [ -z "$s" ] || target=" --target 2027"
        die "no module for ${TARGET_NAMES[$i]}: $(basename "$signed") (bash ignition-module/package-doom-modl.sh$target)"
    fi
    MOD_FOR+=("${TARGET_NAMES[$i]}")
done

if [ -z "$REPO" ]; then
    url=$(git -C "$ROOT" remote get-url origin 2>/dev/null || true)
    REPO=$(echo "$url" | sed -n 's#.*github\.com[:/]\([^/]*/[^/]*\)$#\1#p' | sed 's#\.git$##')
fi
if [ "$PUBLISH" = true ]; then
    [ -n "$REPO" ] || problems+=("no GitHub repository (an origin remote, or --repo OWNER/NAME)")
    command -v gh >/dev/null || problems+=("the GitHub CLI (gh) is not installed (https://cli.github.com, then gh auth login)")
fi
if [ ${#problems[@]} -gt 0 ]; then
    for p in "${problems[@]}"; do echo "  ! $p"; done
    [ "$PUBLISH" = true ] && die "not publishing; fix the above first"
    echo "  (warnings only without --publish)"
fi

STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
rm -rf "$OUT"
mkdir -p "$OUT"

# --- The modules ---
for f in "${MOD_FILES[@]}"; do cp "$f" "$OUT/"; done

# --- The setup zip: the install guide (its links to the docs made absolute, at this tag) and the scripts ---
SETUP_NAME="$PRODUCT-$VER-setup"
SETUP="$STAGE/$SETUP_NAME"
mkdir -p "$SETUP/scripts"
for f in "${SETUP_FILES[@]}"; do cp "$ROOT/$f" "$SETUP/$f"; done
if [ -n "$REPO" ]; then
    base="https://github.com/$REPO/blob/$TAG"
    docs_dir=$(dirname "$INSTALL_GUIDE")
    sed -e "s#](\.\./\([^)]*\))#]($base/\1)#g" \
        -e "s#](\([A-Za-z0-9_-]*\.md\(\#[^)]*\)\{0,1\}\))#]($base/$docs_dir/\1)#g" \
        "$ROOT/$INSTALL_GUIDE" > "$SETUP/INSTALL.md"
else
    cp "$ROOT/$INSTALL_GUIDE" "$SETUP/INSTALL.md"
fi
make_zip "$OUT/$SETUP_NAME.zip" "$STAGE" "$SETUP_NAME"

# --- The source zip: this repository at the tag (HEAD when there's none yet) ---
SRC_NAME="$PRODUCT-$VER-source"
mkdir -p "$STAGE/$SRC_NAME"
# core.autocrlf off: the files as committed (LF), whichever machine makes the release
git -C "$ROOT" -c core.autocrlf=false archive --format=tar "$SRC_REF" | tar -x -C "$STAGE/$SRC_NAME"
make_zip "$OUT/$SRC_NAME.zip" "$STAGE" "$SRC_NAME"

# --- Checksums ---
: > "$STAGE/sums"
for f in $(cd "$OUT" && ls | LC_ALL=C sort -f); do
    echo "$(sha256 "$OUT/$f")  $f" >> "$STAGE/sums"
done
mv "$STAGE/sums" "$OUT/SHA256SUMS.txt"

# --- The modules' certificate, from the first signed module ---
cert_line=""
for i in "${!MOD_FILES[@]}"; do
    [ "${MOD_SIGNED[$i]}" = true ] || continue
    command -v openssl >/dev/null || die "openssl not found (it reads the signed module's certificate)"
    unzip_file "${MOD_FILES[$i]}" certificates.p7b > "$STAGE/cert.p7b"
    openssl pkcs7 -inform DER -in "$STAGE/cert.p7b" -print_certs 2>/dev/null > "$STAGE/cert.pem" \
        || openssl pkcs7 -in "$STAGE/cert.p7b" -print_certs > "$STAGE/cert.pem"
    subject=$(openssl x509 -in "$STAGE/cert.pem" -noout -subject -nameopt RFC2253 | sed -e 's/^subject=//' -e 's/\([^\]\),/\1, /g')
    fp=$(openssl x509 -in "$STAGE/cert.pem" -noout -fingerprint -sha256 | sed 's/^.*=//')
    cert_line="**Module certificate** (self-signed; the gateway asks you to accept it): \`$subject\`, SHA-256 fingerprint \`$fp\`."
    break
done

# --- Draft release notes (edited on the draft before publishing) ---
rows=""
for i in "${!MOD_FILES[@]}"; do
    note=""; [ "${MOD_SIGNED[$i]}" = true ] || note=" (UNSIGNED)"
    rows+="| \`$(basename "${MOD_FILES[$i]}")\` | The module, for ${MOD_FOR[$i]}$note |"$'\n'
done
install_link=""; [ -z "$REPO" ] || install_link=" ([on GitHub](https://github.com/$REPO/blob/$TAG/$INSTALL_GUIDE))"
NOTES="$OUT/release-notes.md"
{
    echo "$SUMMARY"
    echo
    echo "## What's new"
    echo
    echo "- (write this before publishing)"
    echo
    echo "## Downloads"
    echo
    echo "| File | What it is |"
    echo "|---|---|"
    printf '%s' "$rows"
    echo "| \`$SETUP_NAME.zip\` | \`INSTALL.md\` and the scripts that fetch DOOM1.WAD and the soundfonts and copy your IWADs from a DOOM install |"
    echo "| \`$SRC_NAME.zip\` | The complete source: this repository at \`$TAG\`, Mocha DOOM's engine included |"
    echo "| \`SHA256SUMS.txt\` | Checksums of the files above |"
    echo
    echo "To install, see \`INSTALL.md\` in the setup zip$install_link."
    [ -z "$cert_line" ] || { echo; echo "$cert_line"; }
} > "$NOTES"

echo
echo "Release files in $OUT"
(cd "$OUT" && for f in $(ls | LC_ALL=C sort -f); do
    printf '  %-62s %9s\n' "$f" "$(awk -v b="$(wc -c < "$f")" 'BEGIN { if (b >= 1048576) printf "%.1f MB", b / 1048576; else printf "%.1f KB", b / 1024 }')"
done)
echo "  (release-notes.md is the draft text; it is not attached)"

# --- The draft GitHub release ---
if [ "$PUBLISH" = true ]; then
    if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
        die "release $TAG already exists on $REPO (delete the draft on GitHub to make it again)"
    fi
    assets=()
    for f in $(cd "$OUT" && ls | LC_ALL=C sort -f); do [ "$f" = release-notes.md ] || assets+=("$OUT/$f"); done
    pre=(); [ "$PRE" = true ] && pre=(--prerelease)
    gh release create "$TAG" --repo "$REPO" --draft --verify-tag --title "$TITLE $VER" \
        --notes-file "$NOTES" ${pre[@]+"${pre[@]}"} "${assets[@]}" \
        || die "gh release create failed (is the tag pushed? git push origin $TAG)"
    echo
    echo "Draft release $TAG created on $REPO. Review it on GitHub (Releases), edit What's new, then Publish."
else
    echo
    echo "Not published. With --publish, these become a draft release $TAG on ${REPO:-GitHub (no origin remote yet)}."
fi
