#!/usr/bin/env bash
#
# scripts/AarJniRulesCheck.java: its selftest builds AARs with and without a native library and with and without the rule that keeps its
# functions; a repository directory is read end to end: red with an AAR that has the library and no rule (named), green once it has the
# rule; a repository without any AAR is red, so a path that changed cannot make the check pass by looking at nothing.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
check="$root/scripts/AarJniRulesCheck.java"

out="$(java "$check" --selftest 2>&1)" || { echo "FAIL: selftest"; echo "$out"; exit 1; }
grep -q "selftest ok" <<<"$out" || { echo "FAIL: selftest did not say ok"; echo "$out"; exit 1; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
if java "$check" --repo "$work" >/dev/null 2>&1; then echo "FAIL: green on a repository with no AAR"; exit 1; fi
mk() { # <dir> <rules or empty>
  mkdir -p "$1/meta/jni/arm64-v8a"
  echo x > "$1/meta/jni/arm64-v8a/libx.so"
  echo '<manifest/>' > "$1/meta/AndroidManifest.xml"
  [ -z "$2" ] || printf '%s\n' "$2" > "$1/meta/proguard.txt"
  (cd "$1/meta" && jar cfM "../$(basename "$1")-1.aar" .)
  rm -rf "$1/meta"
}
mkdir -p "$work/com/x/bare/1"
mk "$work/com/x/bare/1/bare" ""
if java "$check" --repo "$work" >/dev/null 2>&1; then echo "FAIL: stayed green with a native library and no rule"; exit 1; fi
red="$(java "$check" --repo "$work" 2>&1)"
grep -q "bare-1.aar: has a native library" <<<"$red" || { echo "FAIL: the AAR was not named"; echo "$red"; exit 1; }
rm -f "$work/com/x/bare/1/bare-1.aar"
mk "$work/com/x/bare/1/bare" "-keepclasseswithmembernames class * { native <methods>; }"
java "$check" --repo "$work" >/dev/null 2>&1 || { echo "FAIL: red with the rule in place"; java "$check" --repo "$work"; exit 1; }
echo "PASS aar-jni-rules"
