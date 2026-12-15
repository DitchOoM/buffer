#!/usr/bin/env bash
#
# TestSpeedCheck: its own planted and clean cases pass, a new hit in a scratch repository fails, a stale baseline entry fails,
# and the real repository is clean against scripts/test-speed-baseline.txt.
set -uo pipefail

root="$(cd "$(dirname "$0")/../../.." && pwd)"
check="$root/scripts/TestSpeedCheck.java"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail=0
expect() { # <name> <got> <want>
  if [ "$2" != "$3" ]; then echo "FAIL: $1: got '$2', want '$3'"; fail=1; fi
}

java "$check" --selftest >/dev/null 2>&1
expect "selftest" "$?" 0

mkdir -p "$tmp/m/src/commonTest/kotlin" "$tmp/scripts"
printf 'class T {\n  fun a() {\n    assertTrue(mark.elapsedNow() < 50.milliseconds)\n  }\n}\n' >"$tmp/m/src/commonTest/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a new hit fails" "$?" 1

printf 'm/src/commonTest/kotlin/T.kt|assertTrue(mark.elapsedNow() < 50.milliseconds)\n' >"$tmp/scripts/test-speed-baseline.txt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a baselined hit passes" "$?" 0

printf 'class T\n' >"$tmp/m/src/commonTest/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a stale baseline entry fails" "$?" 1

java "$check" "$root" >/dev/null 2>&1
expect "the repository is clean against its baseline" "$?" 0

[ "$fail" -eq 0 ] && echo "test-speed-check.test.sh: passed"
exit "$fail"
