#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PID_FILE="$ROOT/logs/backend.pid"
JAR="$ROOT/backend/target/payflow-backend-1.0.0-SNAPSHOT.jar"
mkdir -p "$ROOT/logs"

stop() {
  if [ -f "$PID_FILE" ]; then
    pid="$(cat "$PID_FILE")"
    if [ -n "$pid" ]; then
      taskkill.exe //T //F //PID "$pid" >/dev/null 2>&1 || kill "$pid" 2>/dev/null || true
    fi
    rm -f "$PID_FILE"
  fi
}

start() {
  stop
  (cd "$ROOT/backend" && mvn -B -q package -DskipTests)
  cd "$ROOT/backend"
  "$ROOT/scripts/with-env.sh" java -jar "$JAR" > "$ROOT/logs/run.log" 2>&1 &
  sleep 2
  powershell.exe -NoProfile -Command "(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \$_.CommandLine -like '*payflow-backend-1.0.0-SNAPSHOT.jar*' } | Select-Object -First 1).ProcessId" | tr -d '\r' > "$PID_FILE"
  for _ in $(seq 1 120); do
    if grep -qE "Started PayflowApplication" "$ROOT/logs/run.log"; then echo "started pid $(cat "$PID_FILE")"; return 0; fi
    if grep -qE "APPLICATION FAILED|Caused by" "$ROOT/logs/run.log"; then grep -E "APPLICATION FAILED|Caused by|Description" "$ROOT/logs/run.log" | head -5; return 1; fi
    sleep 1
  done
  echo "timed out"; return 1
}

case "${1:-start}" in
  start) start ;;
  stop) stop; echo stopped ;;
  *) echo "usage: $0 start|stop"; exit 2 ;;
esac
