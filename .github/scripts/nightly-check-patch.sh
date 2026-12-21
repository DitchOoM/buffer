#!/usr/bin/env bash
# Gate between the nightly dependency agent and the job that holds a write token.
# Usage: nightly-check-patch.sh <patch-file>
# Exit 0 only if the patch is non-empty, touches nothing but the files the agent owns, and changes
# gradle/libs.versions.toml only on the toolchain version keys it owns. Anything else is refused,
# whatever the agent (or the web content it read) asked for.
set -euo pipefail
patch=${1:?patch file}
[ -s "$patch" ] || { echo "empty patch: nothing to propose"; exit 3; }

allowed_files='^(gradle/libs\.versions\.toml|gradle/wrapper/gradle-wrapper\.properties|kotlin-js-store/yarn\.lock)$'
files=$(grep -E '^(\+\+\+|---) ' "$patch" | grep -v '/dev/null' | sed -E 's#^(\+\+\+|---) [ab]/##' | sort -u)
[ -n "$files" ] || { echo "::error::patch names no file"; exit 1; }
while IFS= read -r f; do
  [[ "$f" =~ $allowed_files ]] || { echo "::error::patch touches '$f', which the nightly update may not change"; exit 1; }
done <<< "$files"
grep -qE '^(GIT binary patch|Binary files)' "$patch" && { echo "::error::binary patch refused"; exit 1; }

# In libs.versions.toml only these keys may change.
awk '
  /^\+\+\+ b\/gradle\/libs\.versions\.toml/ { in_toml=1; next }
  /^\+\+\+ / { in_toml=0; next }
  /^--- / { next }
  in_toml && /^[+-][^+-]/ && !/^[+-](kotlin|ksp|kotlinWrappers|androidGradlePlugin|kctfork) = "[^"]+"[[:space:]]*$/ { print "::error::libs.versions.toml: key not owned by the nightly update: " $0; bad=1 }
  END { exit bad }
' "$patch"
echo "patch ok: $(echo "$files" | tr '\n' ' ')"
