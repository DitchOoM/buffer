#!/usr/bin/env bash
#
# Tests for apt-update-failover.sh with a stubbed apt-get: a mid-sync index mismatch on the default arm64 mirror
# fails over to the first alternate and succeeds there; every mirror failing ends in one annotation naming each
# mirror; a stall on every mirror exits 124; a non-mirror failure does not fail over; amd64 keeps its archive failover.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
script="$here/../apt-update-failover.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0
fail=0
expect() { # <name> <got> <want>
  if [ "$2" = "$3" ]; then pass=$((pass + 1)); else echo "FAIL: $1: got '$2', want '$3'"; fail=$((fail + 1)); fi
}
contains() { # <name> <text> <needle>
  if grep -qF -- "$3" <<<"$2"; then pass=$((pass + 1)); else echo "FAIL: $1: '$3' not in: $2"; fail=$((fail + 1)); fi
}

# The stub reads the mirror the script last wrote into $SOURCES and behaves per MODE_DEFAULT / MODE_ALT1 / MODE_ALT2:
# ok, mismatch (mid-sync index), stall, or bad (a failure that is not a mirror's).
cat >"$tmp/apt-get" <<'STUB'
#!/usr/bin/env bash
src=$(grep -m1 '^URIs:' "$SOURCES" | sed 's/^URIs: //')
echo "$src" >>"$CALLS"
case "$src" in
  *azure*) mode=${MODE_DEFAULT:-ok} ;;
  *ocf.berkeley* | *archive.ubuntu.com*) mode=${MODE_ALT1:-ok} ;;
  *leaseweb*) mode=${MODE_ALT2:-ok} ;;
  *) mode=${MODE_DEFAULT:-ok} ;;
esac
case "$mode" in
  ok)
    echo "Get:1 ${src}dists/noble InRelease [126 kB]"
    echo "Get:2 ${src}dists/noble-security/universe arm64 Packages [1 MB]"
    exit 0 ;;
  mismatch)
    echo "Hit:1 ${src}dists/noble InRelease"
    echo "Err:2 ${src}dists/noble-security/universe arm64 Packages"
    echo "E: Failed to fetch ${src}Packages.xz  File has unexpected size (1 != 2). Mirror sync in progress? [IP: 1.2.3.4 80]"
    exit 100 ;;
  stall) sleep 5 ;;
  bad) echo "E: The repository $src noble InRelease is no longer signed."; exit 100 ;;
esac
STUB
chmod +x "$tmp/apt-get"

run() { # <arch> <budget>: sets $out and $rc; the caller sets MODE_*
  if [ "$1" = arm64 ]; then
    printf 'URIs: http://ports.ubuntu.com/ubuntu-ports/\nSuites: noble\n' >"$tmp/sources"
  else
    printf 'URIs: http://azure.archive.ubuntu.com/ubuntu/\nSuites: noble\n' >"$tmp/sources"
  fi
  : >"$tmp/calls"
  out="$(SOURCES="$tmp/sources" CALLS="$tmp/calls" APT_GET="$tmp/apt-get" SUDO='' APT_ARCH="$1" APT_MIRRORS_FILE='' \
    APT_SOURCE_FILES="$tmp/sources" bash "$script" "$2" 2>&1)"
  rc=$?
}
calls() { wc -l <"$tmp/calls" | tr -d ' '; }

# arm64: the default mirror is mid-sync, the first alternate serves a consistent index.
MODE_DEFAULT=mismatch MODE_ALT1=ok run arm64 20s
expect "mismatch then alternate: exit 0" "$rc" 0
expect "mismatch then alternate: two attempts" "$(calls)" 2
contains "names the failing mirror" "$out" "failed on ports.ubuntu.com"
contains "names the serving mirror" "$out" "mirrors.ocf.berkeley.edu fetched: 2"
contains "annotates the failover" "$out" "::warning::apt-get update failed on ports.ubuntu.com (index mismatch: File has unexpected size) — retrying against https://mirrors.ocf.berkeley.edu/ubuntu-ports/"
contains "succeeds on the alternate" "$out" "apt-get update succeeded on https://mirrors.ocf.berkeley.edu/ubuntu-ports/"
contains "sources now point at the alternate" "$(cat "$tmp/sources")" "URIs: https://mirrors.ocf.berkeley.edu/ubuntu-ports/"

# arm64: the default and the first alternate are both mid-sync; the second alternate answers.
MODE_DEFAULT=mismatch MODE_ALT1=mismatch MODE_ALT2=ok run arm64 20s
expect "two mismatches then the second alternate: exit 0" "$rc" 0
expect "three attempts" "$(calls)" 3

# arm64: every mirror fails: one error annotation naming all three.
MODE_DEFAULT=mismatch MODE_ALT1=mismatch MODE_ALT2=mismatch run arm64 20s
expect "all mirrors fail: exit 1" "$rc" 1
expect "all mirrors fail: exactly one error annotation" "$(grep -c '^::error::' <<<"$out")" 1
contains "error names the default" "$out" "ports.ubuntu.com: index mismatch"
contains "error names the first alternate" "$out" "https://mirrors.ocf.berkeley.edu/ubuntu-ports/: index mismatch"
contains "error names the second alternate" "$out" "http://mirror.us.leaseweb.net/ubuntu-ports/: index mismatch"

# A stall on every mirror is exit 124 (the caller prints its network diagnostics).
MODE_DEFAULT=stall MODE_ALT1=stall MODE_ALT2=stall run arm64 1s
expect "all stalled: exit 124" "$rc" 124

# A stall followed by mismatches is not an all-stall: it ends in the annotation.
MODE_DEFAULT=stall MODE_ALT1=mismatch MODE_ALT2=mismatch run arm64 1s
expect "stall then mismatches: exit 1" "$rc" 1

# A failure that is not a mirror sync fails at once, without trying another mirror.
MODE_DEFAULT=bad run arm64 20s
expect "bad source: exit 100" "$rc" 100
expect "bad source: one attempt" "$(calls)" 1

# amd64: a mismatch on the runner's mirror fails over to archive.ubuntu.com.
MODE_DEFAULT=mismatch MODE_ALT1=ok run amd64 20s
expect "amd64 mismatch then archive: exit 0" "$rc" 0
contains "amd64 sources point at archive" "$(cat "$tmp/sources")" "URIs: https://archive.ubuntu.com/ubuntu/"

# A healthy default mirror ends it in one attempt.
MODE_DEFAULT=ok run arm64 20s
expect "healthy default: one attempt" "$(calls)" 1

echo "apt-update-failover: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
