#!/bin/bash
# The text matrix on an Android device through androidx benchmark (AndroidTextMatrixBenchmark).
# usage: android.sh <adb-serial> [instrumentation-arg=value ...]   e.g. android.sh 66231JEA304171 chars=8,64 buffer=heap
# ANDROID_SERIAL pins Gradle to one device, so a second attached phone is never used.
# Gradle needs JAVA_HOME set to a JDK 21 home. Results: buffer/build/outputs/connected_android_test_additional_output.
set -euo pipefail
serial=${1:?adb serial}; shift
root=$(cd "$(dirname "$0")/../.." && pwd)
args=(-Pandroid.testInstrumentationRunnerArguments.class=com.ditchoom.buffer.AndroidTextMatrixBenchmark)
for kv in "$@"; do args+=("-Pandroid.testInstrumentationRunnerArguments.$kv"); done
cd "$root"
ANDROID_SERIAL=$serial ./gradlew --no-daemon --no-scan :buffer:connectedAndroidTest "${args[@]}"
