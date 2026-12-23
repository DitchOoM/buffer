#!/usr/bin/env bash
#
# ByteLoopCheck: its own planted and clean cases pass, a new byte loop in a scratch repository fails (and a listed one
# passes), a stale list entry fails, and the real repository is clean against scripts/byte-loop-allowlist.txt.
set -uo pipefail

root="$(cd "$(dirname "$0")/../../.." && pwd)"
check="$root/scripts/ByteLoopCheck.java"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail=0
expect() { # <name> <got> <want>
  if [ "$2" != "$3" ]; then echo "FAIL: $1: got '$2', want '$3'"; fail=1; fi
}

java "$check" --selftest >/dev/null 2>&1
expect "selftest" "$?" 0

mkdir -p "$tmp/m/src/jvmMain/kotlin" "$tmp/scripts"
printf 'plugins { id("com.vanniktech.maven.publish") }\n' >"$tmp/m/build.gradle.kts"
printf 'fun f(b: ReadBuffer, n: Int) {\n    for (i in 0 until n) sink(b.readByte())\n}\n' >"$tmp/m/src/jvmMain/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a byte loop in production source fails" "$?" 1

printf 'm/src/jvmMain/kotlin/T.kt|1|a reason\n' >"$tmp/scripts/byte-loop-allowlist.txt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a listed file with its reason passes" "$?" 0

printf 'm/src/jvmMain/kotlin/T.kt|2|a reason\n' >"$tmp/scripts/byte-loop-allowlist.txt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a list entry above the real count is stale and fails" "$?" 1

printf 'm/src/jvmMain/kotlin/T.kt|1|\n' >"$tmp/scripts/byte-loop-allowlist.txt"
java "$check" "$tmp" >/dev/null 2>&1
expect "an entry without a reason fails" "$?" 1

rm "$tmp/scripts/byte-loop-allowlist.txt"
printf 'fun f(b: ReadBuffer, n: Int) {\n    // per-byte: a state machine\n    for (i in 0 until n) sink(b.readByte())\n}\n' >"$tmp/m/src/jvmMain/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a line that says why passes" "$?" 0

mkdir -p "$tmp/m/src/jvmTest/kotlin"
printf 'fun f(b: ReadBuffer, n: Int) {\n    for (i in 0 until n) sink(b.readByte())\n}\n' >"$tmp/m/src/jvmTest/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "test source is not read" "$?" 0

java "$check" "$root" >/dev/null 2>&1
expect "the repository is clean" "$?" 0

[ "$fail" -eq 0 ] && echo "byte-loop-check.test.sh: passed"
exit "$fail"
