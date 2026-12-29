#!/bin/bash
# Snapshots the benchmark classpath of the current checkout, so two revisions can be run side by side.
# usage: snapshot.sh <out-dir>/<name>   (run after: ./gradlew :buffer:jvmBenchmarkBenchmarkJar
#                                        :buffer:compileJava21KotlinJvm :buffer:compileJava11KotlinJvm)
set -euo pipefail
dest=${1:?usage: snapshot.sh <dir>}
root=$(cd "$(dirname "$0")/../.." && pwd)
mkdir -p "$dest"
cp -R "$root/buffer/build/classes/kotlin/jvm/java21" "$dest/java21"
cp -R "$root/buffer/build/classes/kotlin/jvm/java11" "$dest/java11"
cp "$root"/buffer/build/benchmarks/jvmBenchmark/jars/*-JMH.jar "$dest/jmh.jar"
