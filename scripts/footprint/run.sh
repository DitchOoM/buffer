#!/bin/bash
# The footprint measurement of a buffer checkout, unattended: publishes its modules to a throwaway repo,
# then prints per-artifact sizes and the R8 consumer-app sizes per module combination.
# usage: run.sh <out-dir> [version]    Needs JAVA_HOME = a JDK 21 home and ANDROID_HOME. Results: <out-dir>/sizes.txt, app.txt
set -euo pipefail
out=${1:?out-dir}; v=${2:-7.0.0-footprint}
root=$(cd "$(dirname "$0")/../.." && pwd)
mkdir -p "$out"; repo=$(cd "$out" && pwd)/m2
(cd "$root" && ./gradlew --no-daemon --no-scan -Dmaven.repo.local="$repo" -Pversion="$v" -x prePublishCheck \
  :buffer:publishToMavenLocal :buffer-flow:publishToMavenLocal :buffer-codec:publishToMavenLocal \
  :buffer-compression:publishToMavenLocal :buffer-crypto:publishToMavenLocal)
"$root/scripts/footprint/sizes.sh" "$repo" "$v" | tee "$out/sizes.txt"
"$root/scripts/footprint/app.sh" "$repo" "$v" | tee "$out/app.txt"
