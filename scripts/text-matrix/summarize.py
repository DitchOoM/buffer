#!/usr/bin/env python3
"""Per-cell base-versus-new summary of a text-matrix run.

usage: summarize.py <out-dir> <base-name> <new-name> [tsv-out]

Prints median [min-max] ns/op and B/op per cell for both variants, the new/base time ratio, and FLAGS a
cell that got slower beyond noise: ratio above 1.05 with the new range clear of the base range.
"""
import csv, glob, statistics, sys
from collections import defaultdict

out, base, new = sys.argv[1:4]
tsv = sys.argv[4] if len(sys.argv) > 4 else None


def load(name):
    cells = defaultdict(lambda: {"ns": [], "b": []})
    for f in glob.glob(f"{out}/{name}.r*.csv"):
        with open(f) as fh:
            for row in csv.DictReader(fh):
                key = (row["Benchmark"].rsplit(".", 1)[1], row["Param: content"], int(row["Param: chars"]),
                       row["Param: buffer"], row["Param: profile"])
                if row["Benchmark"].endswith("gc.alloc.rate.norm"):
                    key = (row["Benchmark"].split(":")[0].rsplit(".", 1)[1],) + key[1:]
                    cells[key]["b"].append(float(row["Score"]))
                else:
                    cells[key]["ns"].append(float(row["Score"]))
    return cells


def fmt(xs):
    return f"{statistics.median(xs):.1f} [{min(xs):.1f}-{max(xs):.1f}]" if xs else "-"


b, n = load(base), load(new)
rows, flagged, faster, same = [], [], 0, 0
for key in sorted(set(b) & set(n)):
    bn, nn = b[key]["ns"], n[key]["ns"]
    if not bn or not nn:
        continue
    ratio = statistics.median(nn) / statistics.median(bn) if statistics.median(bn) else 1.0
    slower = ratio > 1.05 and min(nn) > max(bn)
    if slower:
        flagged.append(key)
    elif ratio < 0.95 and max(nn) < min(bn):
        faster += 1
    else:
        same += 1
    rows.append((*key, fmt(bn), fmt(nn), f"{ratio:.2f}", fmt(b[key]["b"]), fmt(n[key]["b"]), "SLOWER" if slower else ""))
head = ("op", "content", "chars", "buffer", "profile", f"{base} ns", f"{new} ns", "ratio", f"{base} B", f"{new} B", "flag")
lines = ["\t".join(head)] + ["\t".join(map(str, r)) for r in rows]
if tsv:
    open(tsv, "w").write("\n".join(lines) + "\n")
print("\n".join(lines))
print(f"\n{len(rows)} cells: {faster} faster beyond noise, {same} within noise, {len(flagged)} FLAGGED slower", file=sys.stderr)
for k in flagged:
    print("SLOWER:", *k, file=sys.stderr)
