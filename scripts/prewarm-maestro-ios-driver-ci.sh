#!/usr/bin/env bash
# Install and start the Maestro XCTest driver on a booted simulator (CI only).
set -euo pipefail

if [ -z "${IOS_SIMULATOR_UDID:-}" ]; then
  exit 0
fi

maestro_bin="${HOME}/.maestro/bin/maestro"
if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi
if [ -z "$maestro_bin" ] || [ ! -x "$maestro_bin" ]; then
  exit 0
fi

log_file="/tmp/maestro-ios-driver-prewarm.log"
phase_started_at="$(date +%s)"
prewarm_max_sec=120
export MAESTRO_DRIVER_STARTUP_TIMEOUT="${MAESTRO_DRIVER_STARTUP_TIMEOUT:-120000}"

set -m
set +e
"$maestro_bin" --udid "$IOS_SIMULATOR_UDID" hierarchy --no-reinstall-driver >"$log_file" 2>&1 &
maestro_pid=$!
deadline=$((phase_started_at + prewarm_max_sec))
status=1

while kill -0 "$maestro_pid" 2>/dev/null; do
  if [ "$(date +%s)" -ge "$deadline" ]; then
    echo "maestro driver prewarm timed out after ${prewarm_max_sec}s" >&2
    kill -TERM "-${maestro_pid}" 2>/dev/null || kill -TERM "$maestro_pid" 2>/dev/null
    wait "$maestro_pid" 2>/dev/null
    status=124
    break
  fi
  sleep 1
done

if [ "$status" -ne 124 ]; then
  wait "$maestro_pid"
  status=$?
fi
set -e

elapsed=$(( $(date +%s) - phase_started_at ))
echo "[timing] maestro driver prewarm: ${elapsed}s (exit $status)"
tail -n 20 "$log_file" 2>/dev/null || true

if [ "$status" -eq 0 ] && [ -n "${GITHUB_ENV:-}" ]; then
  echo "MAESTRO_IOS_DRIVER_PREWARMED=1" >>"$GITHUB_ENV"
fi

exit "$status"