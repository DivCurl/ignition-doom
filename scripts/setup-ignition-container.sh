#!/usr/bin/env bash
# Create a throwaway Ignition gateway in Docker with the DOOM module and your assets, commission
# it, and wait until the module answers. Deletes an existing container of that name.
#
# Usage: scripts/setup-ignition-container.sh <container-name> [options]   (Windows: Git Bash,
#        or scripts\setup-ignition-container.ps1)
#
# Options:
#   --port PORT     host port for the gateway (default 18089)
#   --image TAG     Ignition image tag (default 8.3.1)
#   --data DIR      the asset folders (default assets/: iwads/, pwads/, soundfonts/, branding/, laid
#                   out as user-lib/doom/; scripts/get-assets.sh and scripts/import-game-data.sh fill it)
#   --modl FILE     module to install (default: newest ignition-module/build/doom-perspective-v*.modl;
#                   a -signed.modl when --signed is given)
#   --signed        install the signed build; the gateway keeps refusing unsigned modules
#   --heap MB       gateway Java heap (default 3072; a stock Ignition install has 1024)
#   --demo          the newest showcase module (-showcase.modl) and the demo's Perspective project
#                   (demo/project/DoomShowcase), then prints the dashboard to open (docs/deployment.md,
#                   "The live data demo")
#   -y              don't ask before deleting an existing container
#
# The gateway admin login is admin / $DOOM_TEST_ADMIN_PASSWORD (default doom-test-pw). The module
# file keeps its name (deploy-module replaces it under that name).
# Afterwards: scripts/deploy-module.sh <name> for a new build, scripts/deploy-assets.sh <name>
# for new assets, docker rm -f <name> to remove it.
set -euo pipefail
. "$(dirname "$0")/lib/gateway.sh"

[ $# -ge 1 ] && [ "${1#-}" = "$1" ] || { sed -n '2,25p' "$0"; exit 1; }
NAME="$1"; shift
PORT=18089
TAG=8.3.1
DATA="$ROOT/assets"
MODL=""
SIGNED=false
HEAP=3072
YES=false
DEMO=false
while [ $# -gt 0 ]; do
    case "$1" in
        --port|--image|--data|--modl|--heap) [ $# -ge 2 ] || die "$1 needs a value" ;;
    esac
    case "$1" in
        --port)   PORT="$2"; shift ;;
        --image)  TAG="$2"; shift ;;
        --data)   DATA="$2"; shift ;;
        --modl)   MODL="$2"; shift ;;
        --signed) SIGNED=true ;;
        --heap)   HEAP="$2"; shift ;;
        --demo)   DEMO=true ;;
        -y)       YES=true ;;
        *) die "unknown option $1" ;;
    esac
    shift
done

[ -n "$(find "$DATA/iwads" -maxdepth 1 -type f -iname '*.wad' 2>/dev/null | head -1)" ] ||
    die "no IWADs in $DATA/iwads: run scripts/get-assets.sh (the shareware DOOM1.WAD), or scripts/import-game-data.sh <your Doom folder>"
require_docker
modl=$(find_modl "$MODL" "$SIGNED" 8.3 "$DEMO")
PROJECT="$ROOT/demo/project/DoomShowcase"
$DEMO && { [ -f "$PROJECT/project.json" ] || die "no demo project in $PROJECT (python demo/make-project.py)"; }
if docker inspect "$NAME" >/dev/null 2>&1 && ! $YES; then
    echo "Container '$NAME' exists. It will be DELETED and recreated, with all its gateway data."
    confirm=""
    read -rp "Type the container name to continue: " confirm || true
    [ "$confirm" = "$NAME" ] || die "aborted (use -y to skip this prompt)"
fi
start=$SECONDS
create_gateway "$NAME" "$PORT" "$TAG" "$modl" "$SIGNED" "$HEAP" || die "could not create the container (docker create or docker cp failed)"
# The demo's project, as files, before the first start: the gateway finds it there (Ignition 8.3
# keeps projects as plain files under data/projects/), as a tar owned by the gateway's user (2003,
# the image's ignition): a folder docker cp makes is root's, and the gateway couldn't write beside it
if $DEMO; then
    stage=$(mktemp -d)
    mkdir -p "$stage/projects" && cp -r "$PROJECT" "$stage/projects/"
    tar --owner=2003 --group=2003 -cf - -C "$stage" projects | docker cp -a - "$NAME:$IGN/data/" \
        || die "couldn't copy the demo project into the container"
    rm -rf "${stage:?}"
fi
docker start "$NAME" >/dev/null
echo "Module: $(basename "$modl")"
bash "$ROOT/scripts/deploy-assets.sh" "$NAME" --data "$DATA"
echo "Commissioning..."
commission "$NAME" "$PORT" || die "$COMMISSION_ERR (docker logs $NAME)"
echo "Ready after $((SECONDS - start))s: http://127.0.0.1:$PORT/system/doom"
echo "Gateway login: admin / $ADMIN_PW"
code=$(setup_code "$NAME")
[ -z "$code" ] || echo "Setup code: $code (sets the module's master password on the first visit to the start page)"
if $DEMO; then
    BASE="http://127.0.0.1:$PORT"
    mode=$(curl -s -m 5 "$BASE/system/doom/demo/mode" || true)
    [[ "$mode" == *'"on":true'* ]] || echo "WARNING: demo mode is off: $mode"
    echo "The demo, in one window: $BASE/data/perspective/client/DoomShowcase/overview"
    left=$(curl -s -m 5 "$BASE/data/api/v1/trial" | sed -n 's/.*"trialSecondsLeft": *\([0-9]*\).*/\1/p' | head -1)
    [ -n "$left" ] && echo "Ignition trial: $((left / 60)) minutes left (Reset Trial on the gateway's home page gives 2 hours more)."
fi
