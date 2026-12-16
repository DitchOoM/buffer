#!/usr/bin/env bash
#
# SurrogateLiteralCheck: its own planted and clean cases pass, a new hit in a scratch repository fails, and the real repository is
# clean (no baseline: every hit is fixed).
set -uo pipefail

root="$(cd "$(dirname "$0")/../../.." && pwd)"
check="$root/scripts/SurrogateLiteralCheck.java"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail=0
expect() { # <name> <got> <want>
  if [ "$2" != "$3" ]; then echo "FAIL: $1: got '$2', want '$3'"; fail=1; fi
}

java "$check" --selftest >/dev/null 2>&1
expect "selftest" "$?" 0

mkdir -p "$tmp/m/src/commonTest/kotlin"
printf 'val s = "a\\uD800b"\n' >"$tmp/m/src/commonTest/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "an unpaired surrogate literal fails" "$?" 1

printf 'val s = "a" + 0xD800.toChar()\n' >"$tmp/m/src/commonTest/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a foldable concatenation fails" "$?" 1

printf 'val s = charArrayOf(%s, Char(0xD800)).concatToString()\n' "'a'" >"$tmp/m/src/commonTest/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "the run-time form passes" "$?" 0

java "$check" "$root" >/dev/null 2>&1
expect "the repository is clean" "$?" 0

[ "$fail" -eq 0 ] && echo "surrogate-check.test.sh: passed"
exit "$fail"
