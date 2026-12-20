#!/usr/bin/env bash
set -uo pipefail
cd "$(dirname "$0")"
suites=("$@")
if [ ${#suites[@]} -eq 0 ]; then
  suites=(auth onboarding people compensation import selfonboarding attendance leave payroll payments notifications reports platform rekey)
fi
status=0
for suite in "${suites[@]}"; do
  echo "== $suite"
  if ! node "$suite.mjs" > "/tmp/payflow-e2e-$suite.log" 2>&1; then
    status=1
  fi
  grep -E "FAIL|passed" "/tmp/payflow-e2e-$suite.log"
done
exit $status
