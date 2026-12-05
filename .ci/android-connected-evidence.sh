#!/bin/sh
# Runs the connected tests; on failure keeps the evidence the runner would otherwise lose:
# the failing tests' messages and stack traces in the job log, plus the device logcat and the
# test-result XML in android-connected-evidence/ for the upload step.
api="$1"
./gradlew connectedAndroidTestCompatible -PdeviceApiLevel="$api" && exit 0
rc=$?
out=android-connected-evidence
mkdir -p "$out"
adb logcat -d > "$out/logcat.txt" 2>&1 || true
for f in $(find . -path '*/build/outputs/androidTest-results/connected/*' -name '*.xml' 2>/dev/null); do
  if grep -q '<failure' "$f"; then
    echo "::group::failures in $f"
    grep -A40 '<failure' "$f" | head -120
    echo "::endgroup::"
  fi
  mkdir -p "$out/$(dirname "$f")"
  cp "$f" "$out/$f"
done
echo "::group::logcat: exceptions"
grep -E 'Exception|Error|FATAL' "$out/logcat.txt" | head -80
echo "::endgroup::"
exit $rc
