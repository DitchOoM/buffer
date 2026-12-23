#!/usr/bin/env bash
#
# scripts/ClassLinkCheck.java: its selftest compiles programs whose superclass was changed after the subclass was compiled, and asks this
# JVM as well as the check which of them load. A classpath without any class is red, so a path that moved cannot pass by looking at nothing.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
check="$root/scripts/ClassLinkCheck.java"

out="$(java "$check" --selftest 2>&1)" || { echo "FAIL: selftest"; echo "$out"; exit 1; }
grep -q "selftest ok" <<<"$out" || { echo "FAIL: selftest did not say ok"; echo "$out"; exit 1; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
if java "$check" "$work" >/dev/null 2>&1; then echo "FAIL: green on a directory with no class"; exit 1; fi
if java "$check" --repo "$work" >/dev/null 2>&1; then echo "FAIL: green on a repository with no archive"; exit 1; fi
echo "PASS class-link"
