#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/deep-link-prevented-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-ios-deep-link.log"

if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi

reinstall_flag=""
if [ "${MAESTRO_IOS_DRIVER_PREWARMED:-0}" = "1" ]; then
  reinstall_flag="--reinstall-driver=false"
fi

maestro_cmd() {
  if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
    # shellcheck disable=SC2086
    "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" $reinstall_flag "$@"
  else
    # shellcheck disable=SC2086
    "$maestro_bin" $reinstall_flag "$@"
  fi
}

run_flow() {
  set +e
  maestro_cmd test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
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