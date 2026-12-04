#!/usr/bin/env bash
# Shared by setup-ignition-container.sh, deploy-module.sh, deploy-assets.sh,
# set-unsigned-modules.sh and test-ignition-versions.sh (sourced, not run).

export MSYS_NO_PATHCONV=1   # Git Bash: don't rewrite container paths

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
IGN=/usr/local/bin/ignition
DOOM_DIR="$IGN/user-lib/doom"
ADMIN_PW="${DOOM_TEST_ADMIN_PASSWORD:-doom-test-pw}"

die() { echo "ERROR: $*" >&2; exit 1; }

# Host paths for docker cp: Docker on Windows needs C:\... rather than Git Bash's /c/...
hostpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }

require_docker() { docker info >/dev/null 2>&1 || die "Docker is not running."; }

require_container() {
    docker inspect "$1" >/dev/null 2>&1 || die "no container '$1' (run scripts/setup-ignition-container.sh $1 first)"
}

require_running() {
    require_container "$1"
    [ "$(docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null)" = true ] || die "container '$1' is not running (docker start $1)"
}

# Host port the container publishes the gateway on (8088 inside), or empty.
container_port() { docker port "$1" 8088/tcp 2>/dev/null | head -1 | sed 's/.*://' || true; }

# Newest built module, or $1 if given; a -signed.modl when $2 is true; the -ign2027 build when $3
# is 2027.
find_modl() {
    local modl="$1" signed="$2" target="${3:-8.3}" demo="${4:-false}" suffix="" f
    if [ -n "$modl" ]; then
        [ -f "$modl" ] || die "not found: $modl"
        echo "$modl"
        return
    fi
    [ "$target" = 2027 ] && suffix="-ign2027"
    [ "$demo" = true ] && suffix="$suffix-showcase"
    [ "$signed" = true ] && suffix="$suffix-signed"
    if [ "$demo" = true ]; then
        f=$(ls -t "$ROOT"/ignition-module/build/doom-perspective-v*"$suffix".modl 2>/dev/null |
            grep -E "/doom-perspective-v[0-9.]+$suffix\.modl\$" | head -1 || true)
        [ -n "$f" ] || die "no doom-perspective-v*$suffix.modl in ignition-module/build/ (mvn -Pdemo clean package, then package-doom-modl --demo; see docs/building.md)"
        echo "$f"
        return
    fi
    f=$(ls -t "$ROOT"/ignition-module/build/doom-perspective-v*"$suffix".modl 2>/dev/null |
        grep -E "/doom-perspective-v[0-9.]+$suffix\.modl\$" | head -1 || true)
    if [ -z "$f" ]; then
        [ "$target" = 2027 ] && die "no doom-perspective-v*$suffix.modl in ignition-module/build/ (bash ignition-module/package-doom-modl.sh --target 2027)"
        die "no doom-perspective-v*$suffix.modl in ignition-module/build/ (see docs/building.md)"
    fi
    echo "$f"
}

# The Doom module's file in a running gateway's user-lib/modules/. The gateway tracks modules by
# file name, so a new build has to go in under this name.
installed_modl() {
    local files n
    files=$(docker exec "$1" sh -c "ls $IGN/user-lib/modules" 2>/dev/null | tr -d '\r' | grep -i 'doom.*\.modl$' || true)
    n=$(printf '%s\n' "$files" | grep -c . || true)
    [ "$n" -gt 0 ] || die "no Doom module in $1's user-lib/modules/ (install it first: scripts/setup-ignition-container.sh, or Config > Modules)"
    [ "$n" -eq 1 ] || die "more than one Doom module file in $1's user-lib/modules/ ($(echo $files)); remove the extra ones first"
    echo "$files"
}

# Creates a gateway container with the module in user-lib/modules/ under its own file name, without
# starting it. Modules must be in place before the first start, or the gateway ignores them.
#   create_gateway NAME PORT IMAGE-TAG MODL SIGNED HEAP-MB [JVM-ARG...]
# Without SIGNED, the gateway accepts unsigned modules (a JVM argument, fixed for the container).
create_gateway() {
    local name="$1" port="$2" tag="$3" modl="$4" signed="$5" heap="$6"
    shift 6
    local jvm=(-- "wrapper.java.maxmemory=$heap")
    [ "$signed" = true ] || jvm+=(-Dignition.allowunsignedmodules=true)
    [ $# -eq 0 ] || jvm+=("$@")
    docker rm -f "$name" >/dev/null 2>&1 || true
    docker create --name "$name" -p "$port:8088" \
        -e ACCEPT_IGNITION_EULA=Y -e GATEWAY_ADMIN_USERNAME=admin -e GATEWAY_ADMIN_PASSWORD="$ADMIN_PW" \
        -e IGNITION_EDITION=standard "inductiveautomation/ignition:$tag" "${jvm[@]}" >/dev/null || return 1
    docker cp "$(hostpath "$modl")" "$name:$IGN/user-lib/modules/$(basename "$modl")" >/dev/null 2>&1 || return 1
}

# True when the module answers on http://127.0.0.1:<port>/system/doom/health. Only its own JSON
# counts: while the gateway commissions, every path serves the commissioning page.
health_ok() {
    local h
    h=$(curl -s -m 3 "http://127.0.0.1:$1/system/doom/health" || true)
    [[ "$h" =~ \"status\":\"(ok|ready)\" ]]
}

# Commissions a new gateway headlessly through its commissioning API: accepts the module's
# certificate, then finishes and starts the gateway. Returns once the module answers, or 1 with
# COMMISSION_ERR set when the gateway refuses the module or 6 minutes pass.
commission() {
    local name="$1" port="$2" base="http://127.0.0.1:$2" accepted=false finished=false empty=0 start=$SECONDS b
    COMMISSION_ERR=""
    while [ $((SECONDS - start)) -lt 360 ]; do
        health_ok "$port" && return 0
        b=$(curl -s -m 3 "$base/bootstrap" || true)
        if [[ "$b" == *'"modules"'* ]] && ! $accepted; then
            if [[ "$(curl -s -m 5 "$base/get-step?step=modules" || true)" == *com.doom.perspective* ]]; then
                curl -s -o /dev/null -m 10 -X POST -H 'Content-Type: application/json' \
                    -d '{"id":"modules","step":"modules","data":{"acceptedLicenses":[],"acceptedCertificates":["com.doom.perspective"]}}' \
                    "$base/post-step" && accepted=true
            fi
        elif [[ "$b" == *'"steps":{}'* ]] && ! $finished; then
            # Nothing left to commission: start the gateway. Without a module step, wait for a few
            # empty answers first, so an early-boot one can't skip it.
            empty=$((empty + 1))
            if $accepted || [ $empty -ge 3 ]; then
                curl -s -o /dev/null -m 10 -X POST -H 'Content-Type: application/json' \
                    -d '{"id":"finished","step":"finished","data":{"startGateway":true}}' "$base/post-step" && finished=true
            fi
        fi
        COMMISSION_ERR=$(docker logs "$name" 2>&1 | grep -iE 'quarantine|incompatible|requires.*(ignition|platform|framework)' |
            grep -iE 'doom|com\.doom' | tail -1 | sed 's/^.*\]: //' || true)
        [ -z "$COMMISSION_ERR" ] || return 1
        sleep 4
    done
    COMMISSION_ERR=$(docker logs "$name" 2>&1 | grep -iE 'com\.doom|D\.[A-Z]' | grep -E ' E \[| W \[' | tail -1 | sed 's/^.*\]: //' || true)
    COMMISSION_ERR="the module did not answer at /system/doom/health within 6 minutes${COMMISSION_ERR:+: $COMMISSION_ERR}"
    return 1
}

# Waits until the module answers on http://127.0.0.1:<port> (after a restart).
wait_ready() {
    local start=$SECONDS
    until health_ok "$1"; do
        [ $((SECONDS - start)) -gt 300 ] && die "the module did not answer after 5 minutes (docker logs <container>)"
        sleep 3
    done
    echo "Ready after $((SECONDS - start))s: http://127.0.0.1:$1/system/doom"
}

# The setup code the module logged at its last start (it sets the module's master password on the
# first visit to the start page), or empty. $2: only log lines since then (Unix seconds).
setup_code() {
    docker logs ${2:+--since "$2"} "$1" 2>&1 | grep -i 'setup code' | tail -1 | grep -oE '[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}' | tail -1 || true
}
