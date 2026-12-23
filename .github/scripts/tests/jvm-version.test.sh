#!/usr/bin/env bash
#
# scripts/check-jvm-version.py: its selftest gives it modules that say the right Java version, none, another one, one lower than their
# classes need, and an Android variant with one; and a repository without a module is red, so a changed path cannot pass by checking nothing.
set -uo pipefail

root="$(cd "$(dirname "$0")/../../.." && pwd)"
check="$root/scripts/check-jvm-version.py"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

out="$(python3 "$check" --selftest 2>&1)" || { echo "FAIL: selftest"; echo "$out"; exit 1; }
if python3 "$check" --repo "$work" --expect 17 >/dev/null 2>&1; then echo "FAIL: green on a repository with nothing in it"; exit 1; fi
grep -qE '^val minJavaOfJvmJars = [0-9]+$' "$root/build.gradle.kts" || { echo "FAIL: validate-artifacts reads the version from build.gradle.kts"; exit 1; }
echo "PASS jvm-version"
