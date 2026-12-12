#!/bin/bash
# Runs the connected tests; on failure keeps the evidence the runner would otherwise lose:
# the failing tests' messages and stack traces in the job log, plus the device logcat and the
# test-result XML in android-connected-evidence/ for the upload step.
# Result file names contain spaces ("TEST-test(AVD) - 5.0.2-...xml"), so every path is
# NUL-delimited and quoted; an unquoted "-" once made grep read stdin and hang the job.
api="$1"
# DIAGNOSTIC: stream the instrumentation progress and crashes into the job log
(adb logcat -v time TestRunner:I AndroidRuntime:E DEBUG:I libc:F ActivityManager:W *:S 2>&1 | sed "s/^/LOGCAT /") &
./gradlew connectedAndroidTestCompatible -PdeviceApiLevel="$api" && exit 0
rc=$?
out=android-connected-evidence
mkdir -p "$out"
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
