#!/bin/bash
# Runs the lent-head codec benchmark one fresh JVM per fork, so a bimodal case (compile luck) shows both modes.
# usage: forks.sh <java> <out-dir> <forks> <only> [rounds] [warmup]
#   <only>  case-name filter, '_' stands for a space: walk, alias_16_B, alias_16_B_distinct, PUBACK ...
# Needs the benchmark directory: ./gradlew :buffer-codec-test:lentBenchDir  (build/lentbench).
# Writes <out-dir>/fork<k>.txt per fork; each run is isolated mode, so every case also has its own JVM.
set -euo pipefail
java=${1:?java}; out=${2:?out-dir}; forks=${3:?forks}; only=${4:?only}; rounds=${5:-31}; warm=${6:-60}
root=$(cd "$(dirname "$0")/../.." && pwd)
dir=$root/buffer-codec-test/build/lentbench
mkdir -p "$out"
for k in $(seq 1 "$forks"); do
  "$java" -cp "$dir/*:$dir/classes" com.ditchoom.buffer.codec.test.lent.bench.LentBenchKt \
    "only=$only" mode=isolated "rounds=$rounds" "warmup=$warm" > "$out/fork$k.txt" 2>&1
done
echo "forks=$forks only=$only -> $out"
