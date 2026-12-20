#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ ! -f "$root/.env" ]]; then
  echo "Missing $root/.env; copy .env.example and fill it in" >&2
  exit 1
fi
set -a
source <(tr -d '\r' < "$root/.env")
set +a
exec "$@"
