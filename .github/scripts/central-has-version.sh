#!/usr/bin/env bash
# Is <version> among the <versions> of Maven Central's maven-metadata.xml, among those of its own major line?
#   central-has-version.sh <version> <metadata.xml>        exit 0 listed, 1 not listed, 2 usage
# <latest> is NOT read: it names the newest version of every line, prereleases included, so once 7.0.0-alphaNN is on Central a 6.x
# release never becomes <latest>. A stable version is compared with the stable versions of its major; a prerelease by its exact name.
# Prints the newest listed version of the line, for the job log.
set -uo pipefail
v="${1:-}" f="${2:-}"
if ! printf '%s' "$v" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$' || [ ! -r "$f" ]; then
  echo "usage: central-has-version.sh <X.Y.Z[-pre]> <metadata.xml>" >&2
  exit 2
fi
major="${v%%.*}"
line="$(sed -n 's:.*<version>\([^<]*\)</version>.*:\1:p' "$f" | grep -E "^${major}\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.]+)?\$" | { if printf '%s' "$v" | grep -q -- '-'; then cat; else grep -Ev -- '-'; fi; } || true)"
newest="$(printf '%s\n' "$line" | sort -V | tail -1)"
echo "line $major.x: newest listed ${newest:-none}"
printf '%s\n' "$line" | grep -Fxq -- "$v"
