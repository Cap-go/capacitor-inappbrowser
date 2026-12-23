#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/deep-link-prevented-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-ios-deep-link.log"

if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi

maestro_cmd() {
  if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
    "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" "$@"
  else
    "$maestro_bin" "$@"
  fi
}

test_args=""
if [ "${MAESTRO_IOS_DRIVER_PREWARMED:-0}" = "1" ]; then
  test_args="--no-reinstall-driver"
fi

run_flow() {
  set +e
  # shellcheck disable=SC2086
  maestro_cmd test $test_args -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
  status=$?
  cat "$log_file"
  return $status
}

set +e
run_flow
first_status=$?
set -e

if [ "$first_status" -eq 0 ]; then
  exit 0
fi

if ! grep -q 'IOSDriverTimeoutException' "$log_file"; then
  exit "$first_status"
fi

echo "Maestro iOS deep link run failed with IOSDriverTimeoutException. Retrying once..."
sleep 5
set +e
run_flow
retry_status=$?
set -e
exit "$retry_status"