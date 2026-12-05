#!/bin/bash
# The FULL text matrix on this checkout, unattended: builds the benchmark, snapshots it, runs every cell of
# Utf8TextMatrixBenchmark (content x length x heap/native x fresh/polluted profile x encode/decode/size).
# usage: full.sh <java> <out-dir> [rounds] [jobs]
#   <java>  the JDK to run on (25 is the headline). Gradle itself needs JAVA_HOME set to a JDK 21 home.
# Narrow with TEXT_MATRIX_GROUPS / TEXT_MATRIX_PARAMS (see run.sh); with neither set it is the whole matrix.
# Compare two revisions with summarize.py <out-dir> <base-name> <new-name> after running this on each.
set -euo pipefail
java=${1:?java}; out=${2:?out-dir}; rounds=${3:-1}; jobs=${4:-1}
root=$(cd "$(dirname "$0")/../.." && pwd)
name=$(git -C "$root" rev-parse --short HEAD)
(cd "$root" && ./gradlew --no-daemon --no-scan :buffer:jvmBenchmarkBenchmarkJar :buffer:compileJava21KotlinJvm :buffer:compileJava11KotlinJvm)
snap=$out/snapshots/$name
rm -rf "$snap"
"$root/scripts/text-matrix/snapshot.sh" "$snap"
"$root/scripts/text-matrix/run.sh" "$java" "$out" "$rounds" "$jobs" "$snap"
echo "matrix: $out/$name.r*.g*.csv"
