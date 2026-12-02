#!/usr/bin/env bash
# Turn a test gateway's "allow unsigned modules" setting on or off, or show it.
#
# Usage: scripts/set-unsigned-modules.sh <container-name> on|off|status [--no-restart]
#        (Windows: Git Bash, or scripts\set-unsigned-modules.ps1)
#
#   on, off        change it in the gateway's ignition.conf, then restart the container
#   status         show it
#   --no-restart   don't restart; the change applies at the next start
#
# A container made by setup-ignition-container without --signed allows unsigned modules from its
# command line, which this can't change: recreate it with --signed instead. Signed modules install
# with the setting off.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

usage() { sed -n '2,13p' "$0"; exit 1; }
[ $# -ge 2 ] && [ "${1#-}" = "$1" ] || usage
NAME="$1"; ACTION="$2"; shift 2
case "$ACTION" in on|off|status) ;; *) usage ;; esac
RESTART=true
while [ $# -gt 0 ]; do
    case "$1" in
        --no-restart) RESTART=false ;;
        *) die "unknown option $1" ;;
    esac
    shift
done

require_docker
require_running "$NAME"
from_args=false
[[ "$(docker inspect -f '{{json .Args}}' "$NAME")" == *-Dignition.allowunsignedmodules=true* ]] && from_args=true
if $from_args; then
    [ "$ACTION" = off ] && die "'$NAME' allows unsigned modules from its command line (setup-ignition-container without --signed); recreate it with --signed"
    echo "Unsigned modules: on (from the container's command line)"
    exit 0
fi

# The ignition.conf logic is in lib/unsigned-modules.sh, run inside the container
result=$(tr -d '\r' < "$ROOT/scripts/lib/unsigned-modules.sh" | docker exec -i "$NAME" bash -s -- "$ACTION") ||
    die "could not update ignition.conf: $result"
echo "Unsigned modules: $result"
[ "$ACTION" != status ] || exit 0
case "$result" in already*) exit 0 ;; esac
if $RESTART; then
    docker restart "$NAME" >/dev/null
    echo "Restarted $NAME."
else
    echo "Restart the container for the change to take effect."
fi
