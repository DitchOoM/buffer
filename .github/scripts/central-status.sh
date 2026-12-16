#!/usr/bin/env bash
#
# Waits for a Central Portal deployment to reach an accepted state.
#   central-status.sh <deployment-id> <accepted-states, comma separated> <max-attempts> <seconds-between>
# Needs MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD. Exit 0 accepted, 1 FAILED, unknown or timed out.
#
# Only the status query is asked again: it changes nothing. An answer that is not JSON (an HTML error page, an empty
# body, a cut-off body) is logged with its HTTP status and the start of the body, and the query is repeated, at most
# MAX_UNREADABLE times in a row. Upload and publish requests are never sent from here.
#
# Tests swap CENTRAL_FETCH (prints the body, then the HTTP status on its own line) and CENTRAL_SLEEP.
set -euo pipefail

id=$1
accepted=$2
max_attempts=$3
pause=$4
max_unreadable=10
sleep_cmd=${CENTRAL_SLEEP:-sleep}

fetch() {
  if [ -n "${CENTRAL_FETCH:-}" ]; then
    "$CENTRAL_FETCH" "$id"
    return
  fi
  local token
  token=$(printf '%s' "${MAVEN_CENTRAL_USERNAME}:${MAVEN_CENTRAL_PASSWORD}" | base64)
  curl -sS --max-time 60 -w '\n%{http_code}\n' \
    -X POST "https://central.sonatype.com/api/v1/publisher/status?id=${id}" \
    -H "Authorization: Bearer ${token}" \
    -H "Content-Type: application/json" 2>&1 || printf '\n000\n'
}

unreadable=0
attempt=0
while [ "$attempt" -lt "$max_attempts" ]; do
  attempt=$((attempt + 1))
  "$sleep_cmd" "$pause"

  answer=$(fetch || true)
  http=$(printf '%s\n' "$answer" | tail -n 1)
  body=$(printf '%s\n' "$answer" | sed '$d')

  state=""
  case "$http" in
    2*) state=$(printf '%s' "$body" | jq -r '.deploymentState // empty' 2>/dev/null || true) ;;
  esac

  if [ -z "$state" ]; then
    unreadable=$((unreadable + 1))
    if [ -z "$(printf '%s' "$body" | tr -d '[:space:]')" ]; then
      start="(empty body)"
    else
      start=$(printf '%s' "$body" | tr -s '[:space:]' ' ' | cut -c1-200)
    fi
    echo "Attempt ${attempt}/${max_attempts}: no readable state (HTTP ${http}, ${unreadable} in a row), empty body or body start: ${start}"
    if [ "$unreadable" -ge "$max_unreadable" ]; then
      echo "Central gave no readable answer ${unreadable} times in a row; the deployment state is unknown. Check deployment ${id} in the Central Portal before running anything again."
      exit 1
    fi
    continue
  fi
  unreadable=0

  echo "Attempt ${attempt}/${max_attempts}: ${state}"
  case ",${accepted}," in
    *",${state},"*)
      echo "Deployment ${state}: accepted."
      exit 0
      ;;
  esac
  if [ "$state" = FAILED ]; then
    echo "Deployment FAILED:"
    printf '%s' "$body" | jq '.errors // empty' 2>/dev/null || printf '%s\n' "$body" | cut -c1-500
    exit 1
  fi
done

echo "Timed out after ${max_attempts} attempts without reaching: ${accepted}"
exit 1
