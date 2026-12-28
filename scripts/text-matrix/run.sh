#!/bin/bash
# Runs the text matrix (Utf8TextMatrixBenchmark) for several snapshots, interleaved round by round.
# One JMH fork per cell, so every cell has its own JVM and its own profile state.
# usage: run.sh <java> <out-dir> <rounds> <jobs> <snapshot-dir>...
#   <java>   the JDK to run on (25 is the headline, 21 a labelled check)
#   <jobs>   how many length groups run at once; the machine's load average belongs in the report
# Writes <out-dir>/<name>.r<round>.g<group>.csv, one row per cell with its gc.alloc.rate.norm.
set -euo pipefail
java=${1:?java}; out=${2:?out}; rounds=${3:?rounds}; jobs=${4:?jobs}; shift 4
mkdir -p "$out"
# The full matrix by default; TEXT_MATRIX_GROUPS / TEXT_MATRIX_PARAMS narrow it ("16,27" "256,1024").
IFS=';' read -r -a groups <<< "${TEXT_MATRIX_GROUPS:-0,1,7,8;15,16,27,64;255,256,257,1024;65536}"
extra=(${TEXT_MATRIX_PARAMS:-})
for r in $(seq 1 "$rounds"); do
  for snap in "$@"; do
    name=$(basename "$snap")
    g=0
    for lens in "${groups[@]}"; do
      "$java" -Djmh.ignoreLock=true -cp "$snap/java21:$snap/java11:$snap/jmh.jar" org.openjdk.jmh.Main Utf8TextMatrixBenchmark \
        -f 1 -prof gc -p chars="$lens" ${extra[@]+"${extra[@]}"} -rf csv -rff "$out/$name.r$r.g$g.csv" > "$out/$name.r$r.g$g.log" 2>&1 &
      g=$((g + 1))
      while [ "$(jobs -r | wc -l)" -ge "$jobs" ]; do sleep 2; done
    done
    wait
  done
done
