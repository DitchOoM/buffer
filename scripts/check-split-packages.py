#!/usr/bin/env python3
"""Fails if two modules declare the same package in main source sets (one module owns one package, JPMS-ready).

  scripts/check-split-packages.py    list every main package that more than one module declares; exit 1 if any

Adapted from socket's scripts/reorg/align-modules.py --check. Only package lines decide, never file names.
Test source sets are skipped (a test may sit in the package it tests).
"""
import re, subprocess, sys
from collections import defaultdict

ROOT = subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip()
SRC = re.compile(r"^(?P<module>[^/]+)/src/(?P<set>[^/]+)/kotlin/(?P<rest>.*\.kt)$")
# Modules that deliberately share a package; each entry needs a reason.
SHARED = {}


def main_set(name):
    return "test" not in name.lower() and name not in ("androidInstrumented", "androidInstrumentedTest")


def main():
    owners = defaultdict(set)
    for p in subprocess.check_output(["git", "ls-files", "*.kt"], cwd=ROOT, text=True).split("\n"):
        m = SRC.match(p)
        if not m or not main_set(m.group("set")) or m.group("module") in SHARED:
            continue
        with open(f"{ROOT}/{p}", encoding="utf-8") as f:
            pk = re.search(r"^package\s+([\w.]+)", f.read(), re.M)
        if pk:
            owners[pk.group(1)].add(m.group("module"))
    split = {pk: ms for pk, ms in owners.items() if len(ms) > 1}
    for pk, ms in sorted(split.items()):
        print(f"split: {pk} in {', '.join(sorted(ms))}")
    return 1 if split else 0


sys.exit(main())
