#!/usr/bin/env bash
# Install the module on one or more Ignition versions in Docker and smoke-test each one: the
# gateway is commissioned headlessly through its own API, DOOM1.WAD goes in, and a real game is
# started and has to draw a frame and load its sound list. Prints a PASS/FAIL table; exits 1 if
# any failed.
#
# Usage: scripts/test-ignition-versions.sh [options] [version...]   (Windows: Git Bash, or
#        scripts\test-ignition-versions.ps1)
#
#   e.g.  scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2
#
#   version         an inductiveautomation/ignition image tag (default: 8.3.0 8.3.1)
#   --modl FILE     module to test (default: the newest unsigned build for each version's line:
#                   the -ign2027.modl for 2027.x tags, the 8.3 build for the others). A signed
#                   module is installed without allowing unsigned modules, so signing is tested too.
#   --min-version V TEST ONLY: install a copy whose requiredIgnitionVersion is V, to probe whether
#                   older releases would work (unsigned modules only)
#   --pull          pull the images again even if present (e.g. to refresh a floating tag such as "8.3")
#   --keep          keep every gateway running afterwards
#   --keep-passing  keep only the gateways that pass (failed ones are removed)
#   --heap MB       gateway Java heap (default 2048; enough to play on the kept gateways)
#   --jvm ARG       extra JVM or wrapper argument for the gateways (repeatable),
#                   e.g. --jvm "-Xlog:gc:file=/usr/local/bin/ignition/logs/gc.log"
#   --port N        first host port (default 18130; one port per version)
#
# Each version runs in its own container, doom-test-<version>, one after another; an existing
# container of that name is replaced. Each run has its own random gateway admin password, shown
# for the gateways kept. Needs docker, curl and unzip (and the JDK's jar for --min-version).
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

IMAGE=inductiveautomation/ignition
ADMIN_PW="doomtest-$(od -An -tx1 -N6 /dev/urandom | tr -d ' \n')"   # used by create_gateway
MODL_ARG=""; MIN_VERSION=""; PULL=false; KEEP=false; KEEP_PASSING=false; HEAP=2048; PORT=18130
VERSIONS=(); EXTRA_JVM=()
while [ $# -gt 0 ]; do
    case "$1" in
        --modl|--min-version|--heap|--jvm|--port) [ $# -ge 2 ] || die "$1 needs a value" ;;
    esac
    case "$1" in
        --modl)         MODL_ARG="$2"; shift ;;
        --min-version)  MIN_VERSION="$2"; shift ;;
        --pull)         PULL=true ;;
        --keep)         KEEP=true ;;
        --keep-passing) KEEP_PASSING=true ;;
        --heap)         HEAP="$2"; shift ;;
        --jvm)          EXTRA_JVM+=("$2"); shift ;;
        --port)         PORT="$2"; shift ;;
        -h|--help)      sed -n '2,28p' "$0"; exit 0 ;;
        -*)             die "unknown option $1" ;;
        *)              VERSIONS+=("$1") ;;
    esac
    shift
done
[ ${#VERSIONS[@]} -gt 0 ] || VERSIONS=(8.3.0 8.3.1)

for tool in docker curl unzip; do
    command -v $tool >/dev/null || die "$tool not found"
done
require_docker
[ -f "$ROOT/assets/iwads/DOOM1.WAD" ] || die "assets/iwads/DOOM1.WAD is missing (scripts/get-assets.sh)"
[ -z "$MODL_ARG" ] || [ -f "$MODL_ARG" ] || die "--modl file not found: $MODL_ARG"
[ -z "$MIN_VERSION" ] || command -v jar >/dev/null || die "--min-version needs the JDK's jar tool"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# Which build a version gets: --modl if given, else the newest unsigned build for its Ignition
# line (2027.x tags: the -ign2027.modl; all others: the 8.3 build).
pick_modl() {
    if [ -n "$MODL_ARG" ]; then echo "$MODL_ARG"; return; fi
    case "$1" in
        2027*) (find_modl "" false 2027) 2>/dev/null || true ;;
        *)     (find_modl "" false) 2>/dev/null || true ;;
    esac
}

# prepare_modl <tag> <name>: sets CUR_MODL and CUR_SIGNED, or returns 1 with CUR_ERR set.
prepare_modl() {
    CUR_MODL=$(pick_modl "$1"); CUR_SIGNED=false; CUR_ERR=""
    if [ ! -f "$CUR_MODL" ]; then
        case "$1" in
            2027*) CUR_ERR="no -ign2027 build found (package it: bash ignition-module/package-doom-modl.sh --target 2027)" ;;
            *)     CUR_ERR="no .modl found (build and package the module first, or use --modl)" ;;
        esac
        return 1
    fi
    if unzip -l "$CUR_MODL" | grep 'signatures.properties' >/dev/null; then CUR_SIGNED=true; fi
    if [ -n "$MIN_VERSION" ]; then
        $CUR_SIGNED && { CUR_ERR="--min-version needs an unsigned .modl (editing it breaks the signature)"; return 1; }
        # The copy keeps the module's file name, as the gateway would see it installed
        mkdir -p "$WORK/$2"
        cp "$CUR_MODL" "$WORK/$2/"
        unzip -p "$CUR_MODL" module.xml |
            sed "s:<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>:<requiredIgnitionVersion>$MIN_VERSION</requiredIgnitionVersion>:" \
            > "$WORK/module.xml"
        CUR_MODL="$2/$(basename "$CUR_MODL")"
        # Relative paths: jar is a Windows program under Git Bash
        (cd "$WORK" && jar uf "$CUR_MODL" module.xml) || { CUR_ERR="could not patch module.xml"; return 1; }
        CUR_MODL="$WORK/$CUR_MODL"
    fi
    return 0
}

# The shareware WAD, staged as user-lib/doom/iwads/ so one docker cp makes the folders
mkdir -p "$WORK/doom/iwads"
cp "$ROOT/assets/iwads/DOOM1.WAD" "$WORK/doom/iwads/"

uuid() {
    local h; h=$(od -An -tx1 -N16 /dev/urandom | tr -d ' \n')
    echo "${h:0:8}-${h:8:4}-4${h:13:3}-a${h:17:3}-${h:20:12}"
}

echo
echo "=== Ignition DOOM version test: ${VERSIONS[*]} ==="
echo "Module: ${MODL_ARG:-the 8.3 build, or the -ign2027 build for 2027.x tags}"
[ -z "$MIN_VERSION" ] || echo "NOTE: requiredIgnitionVersion overridden to $MIN_VERSION (test copy only)"

RESULTS=()
FAILED=0
# Each version's browser cookies (a game belongs to the browser that started it)
COOKIE_DIR="$WORK/cookies"
mkdir -p "$COOKIE_DIR"

step() { printf '  %-46s' "$1"; }
fail() { echo "FAIL"; echo "      $1"; RESULT="FAIL  $1"; }

# test_version <tag> <port> <name>: sets RESULT to "PASS ..." or "FAIL ..."
test_version() {
    local tag="$1" port="$2" name="$3"
    local base="http://127.0.0.1:$port" start=$SECONDS code
    RESULT=""

    echo
    echo "[$tag]  container $name, port $port"

    step "image"
    if $PULL || ! docker image inspect "$IMAGE:$tag" >/dev/null 2>&1; then
        docker pull -q "$IMAGE:$tag" >/dev/null 2>&1 || { fail "could not pull $IMAGE:$tag"; return; }
    fi
    echo "ok"

    step "module"
    prepare_modl "$tag" "$name" || { fail "$CUR_ERR"; return; }
    echo "$(basename "$CUR_MODL") ($($CUR_SIGNED && echo signed || echo unsigned))"

    step "create gateway + copy module and WAD"
    create_gateway "$name" "$port" "$tag" "$CUR_MODL" "$CUR_SIGNED" "$HEAP" ${EXTRA_JVM[@]+"${EXTRA_JVM[@]}"} \
        || { fail "could not create the container or copy the module in"; return; }
    docker cp "$(hostpath "$WORK/doom")" "$name:$IGN/user-lib/" >/dev/null 2>&1 \
        || { fail "could not copy DOOM1.WAD into the container"; return; }
    docker start "$name" >/dev/null 2>&1 || { fail "could not start the container"; return; }
    # The module writes its own folders in user-lib/doom/, so the gateway's user owns it
    docker exec -u root "$name" chown -R ignition:ignition "$DOOM_DIR" >/dev/null 2>&1 || true
    echo "ok"

    step "commission + start gateway (up to 6 min)"
    commission "$name" "$port" || { fail "module not running: $COMMISSION_ERR"; return; }
    echo "ok ($((SECONDS - start))s)"

    local gw; gw=$(curl -s -m 5 "$base/system/gwinfo" | grep -oE 'Version=[^;]+' | head -1 | cut -d= -f2 || true)

    step "health: status ok, DOOM1.WAD found"
    [[ "$(curl -s -m 5 "$base/system/doom/health" || true)" =~ \"status\":\"(ok|ready)\".*DOOM1\.WAD ]] \
        || { fail "health JSON missing status or WAD"; return; }
    echo "ok"

    step "start page + owner.js + owner state"
    [[ "$(curl -s -m 5 "$base/system/doom/" || true)" == *'<title>Ignition DOOM</title>'* ]] || { fail "start page not served"; return; }
    [ "$(curl -s -o /dev/null -w '%{http_code}' -m 5 "$base/system/doom/static/owner.js" || true)" = "200" ] || { fail "owner.js not served"; return; }
    [[ "$(curl -s -m 5 "$base/system/doom/owner/state" || true)" == *'"setupRequired":true'* ]] || { fail "owner state wrong"; return; }
    echo "ok"

    local sid; sid=$(uuid)
    # The game belongs to the browser that started it: keep its cookie, as a browser would
    local jar; jar=$(hostpath "$COOKIE_DIR/$tag.txt")   # curl is a Windows program in Git Bash
    step "start single-player game"
    code=$(curl -s -o /dev/null -w '%{http_code}' -m 30 -c "$jar" -b "$jar" "$base/system/doom/play?wad=DOOM1&session=$sid" || true)
    [ "$code" = "200" ] || { fail "/play returned $code"; return; }
    echo "ok"

    step "engine renders a frame (up to 60s)"
    local bytes=0 t0=$SECONDS
    while [ $((SECONDS - t0)) -lt 60 ]; do
        bytes=$(curl -s -o /dev/null -w '%{size_download}' -m 5 -b "$jar" "$base/system/doom/frame?session=$sid" || true)
        [ "${bytes:-0}" -gt 1000 ] && break
        sleep 2
    done
    [ "${bytes:-0}" -gt 1000 ] || { fail "no frame rendered"; return; }
    echo "ok ($bytes bytes)"

    step "sound list loads (up to 30s)"
    local snd="" t1=$SECONDS
    while [ $((SECONDS - t1)) -lt 30 ]; do
        snd=$(curl -s -m 5 -b "$jar" "$base/system/doom/sounds?session=$sid" || true)
        [[ "$snd" == *'"'* ]] && break
        sleep 2
    done
    [[ "$snd" == *'"'* ]] || { fail "sound list empty"; return; }
    echo "ok ($(echo "$snd" | grep -o '"[^"]*"' | wc -l | tr -d ' ') sounds)"

    step "another browser is refused the game"
    code=$(curl -s -o /dev/null -w '%{http_code}' -m 5 "$base/system/doom/frame?session=$sid" || true)
    [ "$code" = "403" ] || { fail "a frame without the game's cookie returned $code"; return; }
    echo "ok"

    local errs; errs=$(docker logs "$name" 2>&1 | grep -cE ' E \[D\.' || true)
    RESULT="PASS  gateway ${gw:-$tag}, $((SECONDS - start))s$([ "$errs" -eq 0 ] || echo ", $errs DOOM error log line(s) - check docker logs $name")"
}

i=0
for v in "${VERSIONS[@]}"; do
    name="doom-test-$(echo "$v" | tr -c 'A-Za-z0-9\n' '-')"
    p=$((PORT + i))
    # Another container on the port would stop this one starting (its own old container is replaced)
    busy=$(docker ps --filter "publish=$p" --format '{{.Names}}' | grep -vx "$name" || true)
    if [ -n "$busy" ]; then
        RESULT="FAIL  port $p is in use by container '$busy' (use --port)"
        echo; echo "[$v]  $RESULT"
    else
        test_version "$v" "$p" "$name"
    fi
    RESULTS+=("$(printf '%-18s %s' "$v" "$RESULT")")
    case "$RESULT" in PASS*) ;; *) FAILED=1 ;; esac
    if [ -n "$busy" ]; then
        :
    elif $KEEP || { $KEEP_PASSING && [ "${RESULT%% *}" = "PASS" ]; }; then
        echo "  kept: http://127.0.0.1:$p/system/doom (gateway login: admin / $ADMIN_PW)"
    else
        docker rm -f "$name" >/dev/null 2>&1 || true
    fi
    i=$((i + 1))
done

echo
echo "=== Results ==="
for r in "${RESULTS[@]}"; do echo "  $r"; done
exit $FAILED
