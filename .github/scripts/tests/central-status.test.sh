#!/usr/bin/env bash
#
# Offline tests for central-status.sh. CENTRAL_FETCH is a stub that answers each call with the next recorded answer
# ("<fixture>:<http code>" per line in $SEQ; the last line repeats), so no network is touched and no sleeping happens.
# Covered: an HTML 502, an empty body, a truncated JSON body and a 200 with an HTML body are logged and asked again,
# never fatal; a bounded run of unreadable answers ends in a failure that says the state is unknown; FAILED fails;
# the accepted set differs per caller; the credential never reaches the log.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
script="$here/../central-status.sh"
fx="$here/fixtures/central"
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
lacks() { # <name> <text> <needle>
  if grep -qF -- "$3" <<<"$2"; then echo "FAIL: $1: '$3' leaked in: $2"; fail=$((fail + 1)); else pass=$((pass + 1)); fi
}

cat >"$tmp/fetch" <<'STUB'
#!/usr/bin/env bash
n=$(($(cat "$COUNT" 2>/dev/null || echo 0) + 1))
echo "$n" >"$COUNT"
total=$(wc -l <"$SEQ")
[ "$n" -gt "$total" ] && n=$total
line=$(sed -n "${n}p" "$SEQ")
cat "$FIXTURES/${line%%:*}.body"
printf '\n%s\n' "${line##*:}"
STUB
chmod +x "$tmp/fetch"
printf '#!/usr/bin/env bash\ntrue\n' >"$tmp/nosleep"
chmod +x "$tmp/nosleep"

# run <accept> <max-attempts> <fixture:code>...   -> sets out, code, calls
run() {
  accept=$1
  max=$2
  shift 2
  printf '%s\n' "$@" >"$tmp/seq"
  rm -f "$tmp/count"
  out=$(SEQ="$tmp/seq" COUNT="$tmp/count" FIXTURES="$fx" CENTRAL_FETCH="$tmp/fetch" CENTRAL_SLEEP="$tmp/nosleep" \
    MAVEN_CENTRAL_USERNAME=user MAVEN_CENTRAL_PASSWORD=hunter2-secret \
    bash "$script" dep-1 "$accept" "$max" 1 2>&1)
  code=$?
  calls=$(cat "$tmp/count" 2>/dev/null || echo 0)
}

run PUBLISHED 5 validating:200 published:200
expect "valid: exit" "$code" 0
expect "valid: asked twice" "$calls" 2
contains "valid: state logged" "$out" "VALIDATING"

run PUBLISHED 5 html-502:502 published:200
expect "html 502 then valid: exit" "$code" 0
expect "html 502 then valid: asked twice" "$calls" 2
contains "html 502: status in log" "$out" "HTTP 502"
contains "html 502: body start in log" "$out" "502 Bad Gateway"

run PUBLISHED 5 empty:200 empty:000 published:200
expect "empty then valid: exit" "$code" 0
contains "empty: says empty" "$out" "empty body"

run PUBLISHED 5 truncated:200 published:200
expect "truncated json then valid: exit" "$code" 0
contains "truncated: body start in log" "$out" '"deploymentState":"PUBL'

run PUBLISHED 5 html-502:200 published:200
expect "html with 200 then valid: exit" "$code" 0

run PUBLISHED 50 html-502:502
expect "endless html: fails" "$code" 1
expect "endless html: bounded asks" "$calls" 10
contains "endless html: says unknown" "$out" "state is unknown"

run PUBLISHED 5 failed:200
expect "failed: exit" "$code" 1
contains "failed: shows errors" "$out" "bad signature"

run PUBLISHED 3 validating:200
expect "timeout: exit" "$code" 1
expect "timeout: asked max times" "$calls" 3
contains "timeout: says timed out" "$out" "Timed out"

run VALIDATED,PUBLISHING,PUBLISHED 5 validating:200 publishing:200
expect "publishing accepted by the publish workflow: exit" "$code" 0
run PUBLISHED 3 publishing:200
expect "publishing not accepted by the release workflow: exit" "$code" 1

run PUBLISHED 5 html-502:502 published:200
lacks "credential not logged" "$out" "hunter2-secret"
lacks "encoded credential not logged" "$out" "$(printf %s 'user:hunter2-secret' | base64)"

echo "central-status.test.sh: $pass passed, $fail failed"
[ "$fail" -eq 0 ]
