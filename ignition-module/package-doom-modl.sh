#!/bin/bash
# package-doom-modl.sh
# Packages the DOOM Perspective Ignition module into deployable .modl files.
#
# Run from the repo root or the ignition-module directory:
#   bash ignition-module/package-doom-modl.sh [options]
#
# What it builds (each from the jars Maven made, as they are):
#   (no option)        the 8.3 release:   doom-perspective-vX.Y.Z.modl
#   --target 2027      the 2027 release:  doom-perspective-vX.Y.Z-ign2027.modl
#   --target all       the 8.3 and 2027 releases
#   --demo             the showcase module(s) only, for the chosen target(s):
#                      doom-perspective-vX.Y.Z-showcase.modl (-ign2027-showcase.modl for 2027);
#                      --demo --target all makes both
#   --all              everything: 8.3 and 2027, release and demo
#   --no-sign          no signing
#
# Release modules take gateway/target/gateway.jar (mvn clean package), demo modules
# gateway/target-demo/gateway.jar (mvn -Pdemo clean package); both take common.jar and
# headless-renderer.jar from the same build. Each gateway.jar is checked first: a release jar must
# hold none of the demo's code (scripts/lib/check-jar-demo.py), a demo jar all of it.
#
# Target lines: 8.3 requires Ignition 8.3.0+ (module.xml). 2027 is EXPERIMENTAL: it declares
# Ignition 2027.2.0+ (2027.x gateways refuse 8.3-declared modules), the same compiled code (8.3
# SDK), verified to run on 2027.2.0-beta2 but not compiled against the 2027 SDK.
#
# A showcase module has the same module id as the release (installing one replaces the other)
# and is named "Ignition DOOM Showcase". Showcase modules are kept locally; they are not
# released.
#
# Signing: if signing/doom-signing.p12 (or $DOOM_SIGNING_KEYSTORE) exists, each module is also
# signed (signing/sign-modl.sh), as ...-signed.modl. The keystore password is asked once for the
# whole run, unless $DOOM_SIGNING_PASSWORD is set. Create a keystore once with
# signing/new-signing-cert.sh.
#
# Staging is done in a temporary folder to avoid file-lock conflicts with open editors. Without zip
# (Git Bash has none), Python's zipfile packs the module; xmllint is used if present.

set -e

# Declared minimum Ignition version for the experimental 2027.x build.
IGN2027_MIN_VERSION="2027.2.0"

NO_SIGN=0
TARGET="8.3"
DEMO=0
ALL=0
while [ $# -gt 0 ]; do
    case "$1" in
        --no-sign) NO_SIGN=1 ;;
        --target)  TARGET="${2:-}"; shift ;;
        --demo)    DEMO=1 ;;
        --all)     ALL=1 ;;
        *) echo "ERROR: unknown option $1 (use --no-sign, --target 8.3|2027|all, --demo, --all)" >&2; exit 1 ;;
    esac
    shift
done
case "$TARGET" in 8.3|2027|all) ;; *) echo "ERROR: --target must be 8.3, 2027 or all" >&2; exit 1 ;; esac

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # <repo>/ignition-module/
SRC="$(dirname "$SCRIPT_DIR")"                                # <repo>/
OUT="$SCRIPT_DIR/build"                                       # <repo>/ignition-module/build/
TMP="${TMPDIR:-${TEMP:-/tmp}}"

# The modules to build: target and kind (release or demo)
TARGETS=("$TARGET"); [ "$TARGET" = "all" ] && TARGETS=(8.3 2027)
KINDS=(release); [ $DEMO -eq 1 ] && KINDS=(demo)
if [ $ALL -eq 1 ]; then TARGETS=(8.3 2027); KINDS=(release demo); fi

# Read version from module.xml
if command -v xmllint &>/dev/null; then
    VER=$(xmllint --xpath 'string(/modules/module/version)' "$SCRIPT_DIR/module.xml")
else
    VER=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
fi
# headless-renderer JAR version comes from its own pom.xml (may differ from the module version)
HR_VER=$(sed -n 's:^    <version>\(.*\)</version>.*:\1:p' "$SRC/headless-renderer/pom.xml" | head -1)
COMMON_JAR="$SCRIPT_DIR/common/target/common.jar"
HR_JAR="$SRC/headless-renderer/target/headless-renderer-$HR_VER.jar"

echo ""
echo "============================================================"
echo "  DOOM Perspective Module Packager  v$VER"
echo "============================================================"
echo "  Targets: ${TARGETS[*]}   Kinds: ${KINDS[*]}"
echo "  Source:  $SRC"
echo "  Output:  $OUT"
echo "============================================================"
case " ${TARGETS[*]} " in *" 2027 "*)
    echo "  EXPERIMENTAL: the 2027.x build is the same code as the 8.3 build with the declared"
    echo "  version changed; runs on 2027.2.0-beta2 but is not compile-validated against the 2027 SDK." ;;
esac
echo ""
mkdir -p "$OUT"

gateway_jar() {   # gateway_jar KIND
    if [ "$1" = "demo" ]; then echo "$SCRIPT_DIR/gateway/target-demo/gateway.jar"; else echo "$SCRIPT_DIR/gateway/target/gateway.jar"; fi
}

# Every input checked before anything is packaged: a missing or wrong jar must not leave half the set built
for KIND in "${KINDS[@]}"; do
    if [ "$KIND" = "demo" ]; then BUILD_CMD="mvn -Pdemo clean package"; else BUILD_CMD="mvn clean package"; fi
    for JAR in "$COMMON_JAR" "$HR_JAR" "$(gateway_jar "$KIND")"; do
        [ -f "$JAR" ] || { echo "ERROR: missing $JAR - build it first ($BUILD_CMD in ignition-module/, see docs/building.md)" >&2; exit 1; }
    done
    python -I "$SRC/scripts/lib/check-jar-demo.py" "$(gateway_jar "$KIND")" "$KIND" || exit 1
done

# Signing: one keystore password for the whole run
KEYSTORE="${DOOM_SIGNING_KEYSTORE:-$SCRIPT_DIR/signing/doom-signing.p12}"
SIGN=0
if [ $NO_SIGN -eq 0 ] && [ -f "$KEYSTORE" ]; then
    SIGN=1
    if [ -z "${DOOM_SIGNING_PASSWORD:-}" ]; then
        read -rsp "Password for $(basename "$KEYSTORE"): " DOOM_SIGNING_PASSWORD; echo
    fi
    export DOOM_SIGNING_PASSWORD
fi

# zip, or Python's zipfile where there is none (Git Bash)
pack() {   # pack ZIP DIR
    if command -v zip >/dev/null; then
        (cd "$2" && zip -q "$1" *)
    else
        python -I -c "import os, sys, zipfile
z = zipfile.ZipFile(sys.argv[1], 'w', zipfile.ZIP_DEFLATED)
for n in sorted(os.listdir(sys.argv[2])):
    z.write(os.path.join(sys.argv[2], n), n)
z.close()" "$1" "$2"
    fi
}

BUILT=()
for T in "${TARGETS[@]}"; do
    for KIND in "${KINDS[@]}"; do
        if [ "$T" = "2027" ]; then
            MIN_IGN="$IGN2027_MIN_VERSION"; SUFFIX="-ign2027"
        else
            MIN_IGN=$(sed -n 's:.*<requiredIgnitionVersion>\(.*\)</requiredIgnitionVersion>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
            SUFFIX=""
        fi
        [ "$KIND" = "demo" ] && SUFFIX="$SUFFIX-showcase"
        STAGE="$TMP/doom-modl-stage$SUFFIX"
        echo "--- Ignition $T, $KIND (requires $MIN_IGN+)"
        rm -rf "$STAGE"
        mkdir -p "$STAGE"
        cp "$SCRIPT_DIR/module.xml"  "$STAGE/module.xml"
        cp "$(gateway_jar "$KIND")"  "$STAGE/gateway.jar"
        cp "$COMMON_JAR"             "$STAGE/common.jar"
        cp "$HR_JAR"                 "$STAGE/headless-renderer.jar"
        # Target line, and the demo's name, in the STAGED module.xml only
        sed -i.bak "s:<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>:<requiredIgnitionVersion>$MIN_IGN</requiredIgnitionVersion>:" "$STAGE/module.xml"
        if [ "$KIND" = "demo" ]; then
            sed -i.bak "s:<name>[^<]*</name>:<name>Ignition DOOM Showcase</name>:" "$STAGE/module.xml"
        fi
        rm -f "$STAGE/module.xml.bak"
        ZIP="$TMP/doom-perspective-v$VER$SUFFIX.zip"
        MODL="$OUT/doom-perspective-v$VER$SUFFIX.modl"
        rm -f "$ZIP" "$MODL" "${MODL%.modl}-signed.modl"   # never leave a stale signed build behind
        pack "$ZIP" "$STAGE"
        cp "$ZIP" "$MODL"
        rm -f "$ZIP"
        BUILT+=("$MODL")
        if [ $SIGN -eq 1 ]; then
            bash "$SCRIPT_DIR/signing/sign-modl.sh" "$MODL" \
                || { echo "Signing failed; the unsigned module is still available: $MODL" >&2; exit 1; }
            BUILT+=("${MODL%.modl}-signed.modl")
        fi
    done
done

echo ""
echo "Built:"
for f in "${BUILT[@]}"; do
    printf "  %-60s %s\n" "$(basename "$f")" "$(du -h "$f" | cut -f1)"
done
if [ $NO_SIGN -eq 1 ]; then
    echo "Not signed (--no-sign)."
elif [ $SIGN -eq 0 ]; then
    echo "Not signed: no keystore at $KEYSTORE (create one with: bash ignition-module/signing/new-signing-cert.sh)"
fi
