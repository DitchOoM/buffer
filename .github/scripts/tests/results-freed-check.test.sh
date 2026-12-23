#!/usr/bin/env bash
#
# ResultsFreedCheck: its own planted and clean cases pass, a free by cast and a sample that keeps its buffer fail in a scratch repository, and
# the real repository is clean (no list of exceptions: every hit is fixed).
set -uo pipefail

root="$(cd "$(dirname "$0")/../../.." && pwd)"
check="$root/scripts/ResultsFreedCheck.java"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail=0
expect() { # <name> <got> <want>
  if [ "$2" != "$3" ]; then echo "FAIL: $1: got '$2', want '$3'"; fail=1; fi
}

java "$check" --selftest >/dev/null 2>&1
expect "selftest" "$?" 0

mkdir -p "$tmp/m/src/commonMain/kotlin" "$tmp/docs/docs"
printf 'fun f(v: ReadBuffer) {\n    (v as? PlatformBuffer)?.freeNativeMemory()\n}\n' >"$tmp/m/src/commonMain/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "a free by cast in production source fails" "$?" 1

printf 'fun f(v: ReadBuffer) = v.freeIfNeeded()\n' >"$tmp/m/src/commonMain/kotlin/T.kt"
java "$check" "$tmp" >/dev/null 2>&1
expect "freeIfNeeded passes" "$?" 0

printf '```kotlin\nval p = stream.readBuffer(4)\n```\n' >"$tmp/docs/docs/page.md"
java "$check" "$tmp" >/dev/null 2>&1
expect "a sample that keeps its buffer fails" "$?" 1

rm "$tmp/docs/docs/page.md"
java "$check" "$root"
expect "the repository is clean" "$?" 0

[ "$fail" -eq 0 ] && echo "results-freed-check.test.sh: passed"
exit "$fail"
