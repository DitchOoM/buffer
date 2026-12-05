#!/bin/bash
# R8-shrunk size of a minimal consumer app (Android, full mode, minSdk 28, arm64-v8a) per module combination.
# usage: app.sh <maven-repo-dir> <version> [scenario...]
#   scenarios: base buffer bufferstr buffer+codec buffer+flow buffer+compression buffer+crypto all   (default: all of them)
# Needs JAVA_HOME = a JDK 21 home and ANDROID_HOME. One line per scenario: scenario|apk|dex|classes|methodRefs|so
set -euo pipefail
repo=$(cd "${1:?maven repo dir}" && pwd); v=${2:?version}; shift 2
scenarios=("$@"); [ ${#scenarios[@]} -gt 0 ] || scenarios=(base buffer bufferstr buffer+codec buffer+flow buffer+compression buffer+crypto all)
cd "$(dirname "$0")/app"
for sc in "${scenarios[@]}"; do
  ./gradlew -q --no-daemon --no-scan assembleRelease -Pscenario="$sc" -PbufferRepo="$repo" -PbufferVersion="$v" > "build-log-$sc.txt" 2>&1 \
    || { echo "$sc|FAILED|see $(pwd)/build-log-$sc.txt"; tail -8 "build-log-$sc.txt"; continue; }
  apk=build-$sc/outputs/apk/release/fpapp-release.apk
  python3 -I - "$sc" "$apk" <<'PY'
import sys, struct, os, zipfile, tempfile
sc, apk = sys.argv[1:]
dex = classes = methods = so = 0
with zipfile.ZipFile(apk) as z:
    for i in z.infolist():
        if i.filename.startswith("classes") and i.filename.endswith(".dex"):
            b = z.read(i)
            dex += len(b); methods += struct.unpack_from("<I", b, 0x58)[0]; classes += struct.unpack_from("<I", b, 0x60)[0]
        elif i.filename.startswith("lib/") and i.filename.endswith(".so"):
            so += i.file_size
print(f"{sc}|apk={os.path.getsize(apk)}|dex={dex}|classes={classes}|methodRefs={methods}|so={so}")
PY
done
