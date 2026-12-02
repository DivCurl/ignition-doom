#!/usr/bin/env bash
# Install a new build of the module into a running test gateway, restart it, and wait until the
# module answers. Nothing is rebuilt: run the packaging script first (docs/building.md).
#
# Usage: scripts/deploy-module.sh <container-name> [--modl FILE] [--signed] [--target 8.3|2027]
#        (Windows: Git Bash, or scripts\deploy-module.ps1)
#
#   --modl FILE     module to install (default: newest ignition-module/build/doom-perspective-v*.modl)
#   --signed        the newest -signed.modl instead
#   --target 2027   the newest -ign2027 build, for Ignition 2027.x (default: 2027 when the
#                   container's image tag starts with 2027, else 8.3)
#
# The new file goes in under the name the gateway first installed: the gateway tracks modules by
# file name, and would otherwise see two of them.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '2,14p' "$0"; exit 1; }
NAME="$1"; shift
MODL=""
SIGNED=false
TARGET=""
while [ $# -gt 0 ]; do
    case "$1" in
        --modl)   [ $# -ge 2 ] || die "--modl needs a file"; MODL="$2"; shift ;;
        --signed) SIGNED=true ;;
        --target) [ $# -ge 2 ] || die "--target needs 8.3 or 2027"; TARGET="$2"; shift ;;
        *) die "unknown option $1" ;;
    esac
    shift
done
case "$TARGET" in ""|8.3|2027) ;; *) die "--target must be 8.3 or 2027" ;; esac

require_docker
require_running "$NAME"
if [ -z "$TARGET" ]; then
    # The image's tag, e.g. inductiveautomation/ignition:2027.2.0-beta2 -> 2027.2.0-beta2
    image=$(docker inspect -f '{{.Config.Image}}' "$NAME" 2>/dev/null || true)
    tag="${image##*/}"; tag="${tag#*:}"
    case "$tag" in 2027*) TARGET=2027 ;; *) TARGET=8.3 ;; esac
fi
modl=$(find_modl "$MODL" "$SIGNED" "$TARGET")
port=$(container_port "$NAME")
[ -n "$port" ] || die "container '$NAME' doesn't publish the gateway port"
installed=$(installed_modl "$NAME")
docker cp "$(hostpath "$modl")" "$NAME:$IGN/user-lib/modules/$installed" >/dev/null 2>&1 || die "could not copy $modl into $NAME"
since=$(date +%s)
docker restart "$NAME" >/dev/null
echo "Module: $(basename "$modl") (as $installed); restarting..."
wait_ready "$port"
code=$(setup_code "$NAME" "$since")
[ -z "$code" ] || echo "Setup code: $code"
