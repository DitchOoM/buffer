#!/usr/bin/env bash
#
# scripts/JarModulesCheck.java: its selftest builds jars with one fault each (a package in two jars, no module name, a shared module
# name, a multi-release tier with a package of its own) and a clean pair, and each fault is named while the clean pair passes.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
check="$root/scripts/JarModulesCheck.java"

out="$(java "$check" --selftest 2>&1)" || { echo "FAIL: selftest"; echo "$out"; exit 1; }
grep -q "selftest ok" <<<"$out" || { echo "FAIL: selftest did not say ok"; echo "$out"; exit 1; }
echo "PASS jar-modules"
