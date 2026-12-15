#!/usr/bin/env bash
#
# `apt-get update` that tries the runner's own mirror first and then a fixed list of alternates, once each.
#
#   apt-update-failover.sh <budget>        budget is a timeout(1) duration, applied to every attempt
#
# An attempt moves on to the next mirror when it ran past the budget (exit 124) or when a mirror served an
# index that disagrees with its InRelease ("File has unexpected size", "Hash Sum mismatch", "Mirror sync in
# progress"): the mirror is mid-sync, retrying it inside the same window fetches the same mismatch. Any other
# failure (a bad source, a 403) is not a mirror problem and fails at once. Each attempt prints which mirror
# served which indexes; the step ends in one annotation naming every mirror tried if none succeeded.
#
# Exit: 0 updated; 124 every attempt stalled; 1 every attempt failed, or a failure no mirror can fix; any other
# code is a failure that failed over to nothing.
#
# Test seams: APT_GET, SUDO, APT_ARCH, APT_SOURCE_FILES, APT_MIRRORS_FILE.
set -uo pipefail

budget=${1:?usage: apt-update-failover.sh <budget>}
apt_get=${APT_GET:-apt-get}
read -r -a sudo_cmd <<<"${SUDO-sudo}"
arch=${APT_ARCH:-$(dpkg --print-architecture)}
mirrors_file=${APT_MIRRORS_FILE-/etc/apt/apt-mirrors.txt}
read -r -a source_files <<<"${APT_SOURCE_FILES:-/etc/apt/sources.list /etc/apt/sources.list.d/ubuntu.sources}"

mismatch='File has unexpected size|Hash Sum mismatch|Mirror sync in progress|Writing more data than expected'

# The default mirror is whatever the runner is configured with; alternates are base URLs that serve the same
# suites (noble, noble-updates, noble-security) for this architecture.
case "$arch" in
  amd64 | i386)
    default_label=azure.archive.ubuntu.com
    alternates=(https://archive.ubuntu.com/ubuntu/)
    pattern='https?://[^[:space:]]*archive\.ubuntu\.com/ubuntu/?'
    ;;
  *)
    default_label=ports.ubuntu.com
    alternates=(https://mirrors.ocf.berkeley.edu/ubuntu-ports/ http://mirror.us.leaseweb.net/ubuntu-ports/)
    pattern='https?://[^[:space:]]*/ubuntu-ports/?'
    ;;
esac

point_at() { # <base url>
  if [ -n "$mirrors_file" ] && [ -e "$mirrors_file" ]; then
    # The amd64 runner image reads its mirror from this list, not from the sources files.
    printf '%s\tpriority:1\n' "$1" | ${sudo_cmd[@]+"${sudo_cmd[@]}"} tee "$mirrors_file" >/dev/null
  fi
  for f in "${source_files[@]}"; do
    [ -e "$f" ] || continue
    sed -E "s#$pattern#$1#g" "$f" | ${sudo_cmd[@]+"${sudo_cmd[@]}"} tee "$f.new" >/dev/null
    ${sudo_cmd[@]+"${sudo_cmd[@]}"} mv "$f.new" "$f"
  done
}

# Which mirror served which index, from apt's own Hit/Get/Err/Ign lines.
report() { # <log>
  awk '
    $1 ~ /^(Hit|Get|Err|Ign):[0-9]+$/ {
      split($1, k, ":"); url = $2; sub(/^https?:\/\//, "", url); host = url; sub(/\/.*/, "", host)
      state = (k[1] == "Hit") ? "up to date" : (k[1] == "Get") ? "fetched" : (k[1] == "Err") ? "FAILED" : "ignored"
      n[host " " state]++
      if (k[1] == "Err") bad[host] = bad[host] " [" $3 " " $4 " " $5 "]"
    }
    END { for (x in n) printf "  %s: %d\n", x, n[x]; for (h in bad) printf "  failed on %s:%s\n", h, bad[h] }
  ' "$1" | sort
}

labels=("$default_label")
for a in "${alternates[@]}"; do labels+=("$a"); done
tried=()
all_stalled=1
rc=1
log="$(mktemp)"
trap 'rm -f "$log"' EXIT

for i in "${!labels[@]}"; do
  label=${labels[$i]}
  if [ "$i" -gt 0 ]; then
    echo "::warning::apt-get update failed on ${labels[$((i - 1))]} (${tried[$((i - 1))]}) — retrying against $label."
    point_at "$label"
  fi
  echo "apt-get update attempt $((i + 1))/${#labels[@]}: $label"
  timeout --foreground "$budget" ${sudo_cmd[@]+"${sudo_cmd[@]}"} "$apt_get" update -o Acquire::Retries=3 -o Acquire::By-Hash=yes 2>&1 | tee "$log"
  rc=${PIPESTATUS[0]}
  echo "indexes by mirror:"
  report "$log"
  if [ "$rc" -eq 0 ]; then
    echo "apt-get update succeeded on $label"
    exit 0
  fi
  if [ "$rc" -eq 124 ]; then
    tried+=("stalled past $budget")
  elif grep -qE "$mismatch" "$log"; then
    all_stalled=0
    tried+=("index mismatch: $(grep -oE "$mismatch" "$log" | head -1)")
  else
    echo "::error::apt-get update failed on $label with exit $rc, not a mirror sync or stall — failing over would not help."
    exit "$rc"
  fi
done

if [ "$all_stalled" -eq 1 ]; then
  exit 124
fi
summary=""
for i in "${!labels[@]}"; do summary+="${labels[$i]}: ${tried[$i]}; "; done
echo "::error::apt-get update failed on every mirror (${summary%; }). Mirrors mid-sync or stalled, not this change; a re-run after the sync finishes is the workaround."
exit 1
