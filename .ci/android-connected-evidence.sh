#!/bin/bash
# Runs the connected tests; on failure keeps the evidence the runner would otherwise lose:
# the failing tests' messages and stack traces in the job log, plus the device logcat and the
# test-result XML in android-connected-evidence/ for the upload step.
# Result file names contain spaces ("TEST-test(AVD) - 5.0.2-...xml"), so every path is
# NUL-delimited and quoted; an unquoted "-" once made grep read stdin and hang the job.
api="$1"
out=android-connected-evidence
mkdir -p "$out"
# Gradle prints nothing while the device runs, so a hung lane is silent until the job timeout kills it with no evidence.
# Stream the runner's per-test progress to the job log, and bound the run below the job's timeout so a stall ends in the
# failure path (logcat + thread dump of the instrumentation process) instead of a cancel.
adb logcat -c || true
adb logcat -v time -s TestRunner:I &
progress=$!
# The benchmark classes measure nothing on an emulator (androidx.benchmark.suppressErrors=EMULATOR) and their time is the
# runner's noise: androidx.benchmark warms each one up until it converges, 6 s a test on a phone and 32-40 s a test on the
# x86 runner (ChainTextAndroidBenchmark: 72 tests, 1851 s of the 2100 s), which took the lane past its job timeout. They
# are compiled by the first step of this job and run on a phone (connectedBenchmarkAndroidTest).
bench=com.ditchoom.buffer.AndroidBufferBenchmark,com.ditchoom.buffer.ChainTextAndroidBenchmark
timeout -k 30 "${CONNECTED_TEST_BUDGET:-2100}" ./gradlew connectedAndroidTestCompatible -PdeviceApiLevel="$api" \
  -Pandroid.testInstrumentationRunnerArguments.notClass="$bench"
rc=$?
kill "$progress" 2>/dev/null || true
[ "$rc" -eq 0 ] && exit 0
if [ "$rc" -eq 124 ]; then
  echo "::error::connected tests exceeded ${CONNECTED_TEST_BUDGET:-2100}s; last started test and thread dump follow"
  adb logcat -d -v time -s TestRunner:I | tail -3
  adb root >/dev/null 2>&1 || true
  for pid in $(adb shell pidof com.ditchoom.buffer.test 2>/dev/null); do adb shell kill -3 "$pid" || true; done
  sleep 5
  adb shell 'cat /data/anr/* 2>/dev/null' > "$out/anr-traces.txt" 2>&1 || true
fi
timeout 60 adb logcat -d > "$out/logcat.txt" 2>&1 || true
while IFS= read -r -d '' f; do
  mkdir -p "$out/$(dirname "$f")"
  cp "$f" "$out/$f"
  if grep -q '<failure' "$f"; then
    echo "::group::failures in $f"
    grep -A40 '<failure' "$f" | head -120
    echo "::endgroup::"
  fi
done < <(find . -path '*/build/outputs/androidTest-results/connected/*' -name '*.xml' -print0 2>/dev/null)
echo "::group::logcat: exceptions"
grep -E 'Exception|Error|FATAL' "$out/logcat.txt" | head -80
echo "::endgroup::"
exit $rc
