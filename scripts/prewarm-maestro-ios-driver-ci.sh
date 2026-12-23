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
export MAESTRO_DRIVER_STARTUP_TIMEOUT="${MAESTRO_DRIVER_STARTUP_TIMEOUT:-120000}"

set +e
perl -e 'alarm shift; exec @ARGV' 120 "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" hierarchy --no-reinstall-driver \
  >"$log_file" 2>&1
status=$?
set -e

elapsed=$(( $(date +%s) - phase_started_at ))
echo "[timing] maestro driver prewarm: ${elapsed}s (exit $status)"
tail -n 20 "$log_file" 2>/dev/null || true

if [ "$status" -eq 0 ] && [ -n "${GITHUB_ENV:-}" ]; then
  echo "MAESTRO_IOS_DRIVER_PREWARMED=1" >>"$GITHUB_ENV"
fi

exit 0