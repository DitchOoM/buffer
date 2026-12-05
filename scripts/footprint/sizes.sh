#!/bin/bash
# Per-artifact sizes of a published buffer checkout: jvm jar, android aar (+ .so), js klib, iosArm64 klib.
# usage: sizes.sh <maven-repo-dir> <version> [artifact...]   (default: the five modules the 7.0 split is sized on)
# (a klib column is "-" when this host did not publish that target.)
# One line per artifact: name|version|jar=..|jvmClasses=..|aar=..|aarClasses=..|aarSo=..|jsKlib=..|iosKlib=..|macosArm64Klib=..
set -euo pipefail
repo=${1:?maven repo dir}; v=${2:?version}; shift 2
artifacts=("$@"); [ ${#artifacts[@]} -gt 0 ] || artifacts=(buffer buffer-flow buffer-codec buffer-compression buffer-crypto)
base=$repo/com/ditchoom
first() { ls "$1"/*."$2" 2>/dev/null | grep -v -- '-sources\|-javadoc\|cinterop' | head -1 || true; }
sz() { [ -n "${1:-}" ] && [ -f "$1" ] && stat -f %z "$1" || echo -; }
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
for a in "${artifacts[@]}"; do
  d=$base
  jar=$(first $d/$a-jvm/$v jar); aar=$(first $d/$a-android/$v aar)
  js=$(first $d/$a-js/$v klib); ios=$(first $d/$a-iosarm64/$v klib); mac=$(first $d/$a-macosarm64/$v klib)
  jc=-; [ -n "$jar" ] && jc=$(unzip -l "$jar" | grep -c '\.class$')
  ac=-; so=-
  if [ -n "$aar" ]; then
    rm -rf "$tmp/x"; mkdir "$tmp/x"; unzip -qo "$aar" -d "$tmp/x"
    ac=$(unzip -l "$tmp/x/classes.jar" | grep -c '\.class$')
    so=$({ find "$tmp/x/jni" -name '*.so' 2>/dev/null | xargs -I{} stat -f %z {} 2>/dev/null; } | awk '{s+=$1}END{print s+0}') || true
  fi
  echo "$a|$v|jar=$(sz "$jar")|jvmClasses=$jc|aar=$(sz "$aar")|aarClasses=$ac|aarSo=$so|jsKlib=$(sz "$js")|iosKlib=$(sz "$ios")|macosArm64Klib=$(sz "$mac")"
done
