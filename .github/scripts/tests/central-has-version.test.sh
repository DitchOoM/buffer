#!/usr/bin/env bash
# merged.yaml's "Wait for Central to index this release" used to wait until maven-metadata.xml's <latest> was the version just released.
# Alphas of the next major (7.0.0-alpha11) are on Central, so <latest> names one of them and the job failed after 30 minutes with the
# release complete (run 51025304130, 6.31.9). It waits for the version among the <versions> of its own major line instead.
# And what computes the NEXT version (getLatestVersion in gradle/setup.gradle.kts) must never take a prerelease for the newest release.
set -u
here="$(cd "$(dirname "$0")" && pwd)"
s="$here/../central-has-version.sh"
fx="$here/fixtures/central-versions"
setup="$here/../../../gradle/setup.gradle.kts"
pass=0 fail=0
check() { if [ "$2" = 0 ]; then echo "ok: $1"; pass=$((pass + 1)); else echo "FAIL: $1"; fail=$((fail + 1)); fi; }
has() { bash "$s" "$1" "$fx/$2" >/dev/null 2>&1; }

has 6.31.9 alpha-latest-release-listed.xml; check "6.31.9 is found although <latest> is an alpha of 7.0" "$?"
has 6.31.9 alpha-latest-release-missing.xml; [ $? -eq 1 ]; check "6.31.9 is not found while only 6.31.8 is listed" "$?"
has 6.31.9 alpha-only-other-line.xml; [ $? -eq 1 ]; check "an alpha of another line does not satisfy a 6.x release" "$?"
has 6.31.9 plain.xml; check "a plain metadata file where <latest> is the version" "$?"
has 6.31.8 alpha-latest-release-listed.xml; check "an older release of the line is found as well" "$?"
has 7.0.0-alpha11 alpha-latest-release-listed.xml; check "a prerelease is waited for by its exact name" "$?"
has 7.0.0-alpha12 alpha-latest-release-listed.xml; [ $? -eq 1 ]; check "a prerelease that is not listed is not found" "$?"
has 6.31 plain.xml; [ $? -eq 2 ]; check "a version that is not X.Y.Z[-pre] is a usage error (2)" "$?"
# 6.31.9 must not match 6.31.90 or 16.31.9.
printf '%s\n' '<metadata><versioning><versions><version>6.31.90</version><version>16.31.9</version></versions></versioning></metadata>' > /tmp/central-has-version.$$.xml
bash "$s" 6.31.9 /tmp/central-has-version.$$.xml >/dev/null 2>&1; [ $? -eq 1 ]; check "6.31.9 is not 6.31.90 or 16.31.9" "$?"
rm -f /tmp/central-has-version.$$.xml

# The next-version side: the pattern getLatestVersion applies to every listed version, taken from the file itself.
res="$(python3 -I - "$setup" "$fx/alpha-latest-release-listed.xml" <<'PY'
import re, sys
src = open(sys.argv[1]).read()
m = re.search(r'private val release = Regex\("""(.*?)"""\)', src)
if not m:
    print("no `release` Regex in setup.gradle.kts"); sys.exit()
rx = re.compile(m.group(1))
if "matchEntire" not in src.split("fun getLatestVersion")[1]:
    print("getLatestVersion does not use matchEntire"); sys.exit()
vs = re.findall(r"<version>([^<]*)</version>", open(sys.argv[2]).read())
stable = [v for v in vs if rx.fullmatch(v)]
if any("-" in v for v in stable):
    print("a prerelease passes the pattern: " + str([v for v in stable if "-" in v])); sys.exit()
t = lambda v: tuple(int(x) for x in v.split("."))
ok = [v for v in stable if all(int(x) < 2**32 for x in v.split("."))]
print("ok" if max(ok, key=t) == "6.31.9" else "newest stable is " + max(ok, key=t))
PY
)"
check "the next version is counted from the newest stable release, never an alpha (${res})" "$([ "$res" = ok ] && echo 0 || echo 1)"
echo "passed=$pass failed=$fail"
[ "$fail" -eq 0 ]
