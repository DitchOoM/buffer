#!/usr/bin/env bash
#
# scripts/AarMetadataCheck.java: its selftest builds AARs that say the expected minCompileSdk (green), another number or none (each
# named), and a repository directory is read end to end: red with an AAR of another number, green once it says the expected one;
# a repository without any AAR is red, so a path that changed cannot make the check pass by looking at nothing.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
check="$root/scripts/AarMetadataCheck.java"

out="$(java "$check" --selftest 2>&1)" || { echo "FAIL: selftest"; echo "$out"; exit 1; }
grep -q "selftest ok" <<<"$out" || { echo "FAIL: selftest did not say ok"; echo "$out"; exit 1; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
if java "$check" --repo "$work" --expect 36 >/dev/null 2>&1; then echo "FAIL: green on a repository with no AAR"; exit 1; fi
mk() { # <dir> <minCompileSdk>
  mkdir -p "$1/meta/META-INF/com/android/build/gradle"
  printf 'aarFormatVersion=1.0\nminCompileSdk=%s\n' "$2" > "$1/meta/META-INF/com/android/build/gradle/aar-metadata.properties"
  echo '<manifest/>' > "$1/meta/AndroidManifest.xml"
  (cd "$1/meta" && jar cfM "../$(basename "$1")-1.aar" .)
  rm -rf "$1/meta"
}
mkdir -p "$work/com/x/good/1" "$work/com/x/late/1"
mk "$work/com/x/good/1/good" 36
mk "$work/com/x/late/1/late" 37
if java "$check" --repo "$work" --expect 36 >/dev/null 2>&1; then echo "FAIL: stayed green with an AAR that says 37"; exit 1; fi
red="$(java "$check" --repo "$work" --expect 36 2>&1)"
grep -q "late-1.aar: minCompileSdk=37, expected 36" <<<"$red" || { echo "FAIL: the AAR was not named"; echo "$red"; exit 1; }
rm -f "$work/com/x/late/1/late-1.aar"
mk "$work/com/x/late/1/late" 36
java "$check" --repo "$work" --expect 36 >/dev/null 2>&1 || { echo "FAIL: red with every AAR at 36"; java "$check" --repo "$work" --expect 36; exit 1; }
echo "PASS aar-metadata"
