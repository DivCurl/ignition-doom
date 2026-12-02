#!/usr/bin/env bash
# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Interleaved input lag runs: runs InputLag.java against each gateway in turn (A, B, A, B, ...),
# so the host's load falls on every build alike. Appends one JSON line a run to OUT, then prints
# a table of all of OUT's runs (spike/input-lag/summary.py).
#
# Usage: spike/input-lag/ab.sh OUT ROUNDS SAMPLES LABEL URL [--console-warp] [-- LABEL URL [...]]...
#   e.g. spike/input-lag/ab.sh spike/input-lag/results.jsonl 4 60 \
#            1.1.0 http://127.0.0.1:18131 --console-warp -- 1.2.0 http://127.0.0.1:18132
set -uo pipefail
cd "$(dirname "$0")/../.."
OUT="$1"; ROUNDS="$2"; SAMPLES="$3"; shift 3
builds=()   # each "label|url|extra args"
cur=()
for x in "$@"; do
    if [ "$x" = "--" ]; then builds+=("$(IFS='|'; echo "${cur[*]}")"); cur=(); else cur+=("$x"); fi
done
[ ${#cur[@]} -gt 0 ] && builds+=("$(IFS='|'; echo "${cur[*]}")")
for r in $(seq 1 "$ROUNDS"); do
    for b in "${builds[@]}"; do
        IFS='|' read -r -a p <<< "$b"
        java spike/input-lag/InputLag.java "${p[1]}" --samples "$SAMPLES" --label "${p[0]}${LABEL_SUFFIX:-} r$r" "${p[@]:2}" >> "$OUT" \
            || echo "run failed: ${p[0]} r$r" >&2
    done
done
python spike/input-lag/summary.py "$OUT"
