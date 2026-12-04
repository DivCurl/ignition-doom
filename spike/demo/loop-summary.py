# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Summarizes LoopWalk's loop-state.jsonl: TIC-101 once a second or so (mode, PV, SP, OUT, the PID's
# figure, WINDUP, the scores), then each windup's dip and the walk's highest PV.
#
#   python spike/demo/loop-summary.py spike/demo/runs/<run>/loop-state.jsonl
import json
import sys

rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    try:
        r = json.loads(line)
        rows.append((r["t"], r["s"]["mirror"], r["s"].get("alarm", {})))
    except (ValueError, KeyError, TypeError):
        pass
last = -9
for t, m, a in rows:
    if t - last >= 1.0 or m["windup"]:
        last = t
        print("%6.1f %-11s pv %5.1f sp %4.1f out %3d pid %3d %s iae %4d/%4d tol %3d/%3d %s" % (
            t, m["mode"], m["pv"], m["sp"], m["out"], m["pid"], "WU" if m["windup"] else "  ", m["iae"], m["iaePid"], m["inTol"],
            m["inTolPid"], a.get("displayPath", "") if a.get("high") else ""))
print()
i = 0
while i < len(rows):
    if rows[i][1]["windup"]:
        t0, sp = rows[i][0], rows[i][1]["sp"]
        j = i
        while j < len(rows) and rows[j][0] < t0 + 15:
            j += 1
        low = min(r[1]["pv"] for r in rows[i:j])
        k = i
        while k < len(rows) and rows[k][1]["windup"]:
            k += 1
        print("windup at %6.1f s for %.1f s: PV %+.1f from SP at its lowest in the next 15 s" % (t0, rows[k - 1][0] - t0, low - sp))
        i = k
    i += 1
top = max(rows, key=lambda r: r[1]["pv"])
print("highest: PV %.1f at SP %.1f, %.1f s in" % (top[1]["pv"], top[1]["sp"], top[0]))
