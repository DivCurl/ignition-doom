# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
#
# Summarizes InputLag.java's JSON lines: one row a run, then each build's samples pooled
# (the label up to " r<round>").
#
# Usage: python spike/input-lag/summary.py RESULTS.jsonl [...]
import json
import re
import sys


def pct(a, p):
    b = sorted(a)
    return b[min(len(b) - 1, int(len(b) * p))] if b else float('nan')


runs = []
for path in sys.argv[1:]:
    for line in open(path, encoding='utf-8'):
        line = line.strip()
        if line.startswith('{'):
            runs.append(json.loads(line))

print(f"{'run':24} {'host CPU':>8} {'wire med/p95':>14} {'shown med/p95':>14} {'wire->shown':>11} {'tic gap p95':>11} {'miss':>4}")
for d in runs:
    r = d['result']
    if 'wire' not in r:
        print(f"{d['label']:24} {d['hostCpu']:7}%  error: {r.get('error', '?')[:60]}")
        continue
    print(f"{d['label']:24} {d['hostCpu']:7}% {r['wire']['median']:6} / {r['wire']['p95']:5} {r['shown']['median']:6} / {r['shown']['p95']:5}"
          f" {r['wireToShown']['median']:11} {r['pacing']['gap']['p95']:11} {r['misses']:4}")

pooled = {}
for d in runs:
    r = d['result']
    if 'raw' not in r:
        continue
    k = re.sub(r' r\d+$', '', d['label'])
    p = pooled.setdefault(k, {'wire': [], 'shown': [], 'cpu': []})
    p['wire'] += r['raw']['wire']
    p['shown'] += r['raw']['shown']
    p['cpu'].append(d['hostCpu'])
print()
print(f"{'build (pooled)':24} {'runs':>4} {'samples':>7} {'host CPU':>8} {'wire med/p95':>14} {'shown med/p95':>14}")
for k, p in pooled.items():
    cpu = sum(p['cpu']) / len(p['cpu'])
    print(f"{k:24} {len(p['cpu']):4} {len(p['shown']):7} {cpu:7.1f}% {pct(p['wire'], .5):6} / {pct(p['wire'], .95):5} {pct(p['shown'], .5):6} / {pct(p['shown'], .95):5}")
