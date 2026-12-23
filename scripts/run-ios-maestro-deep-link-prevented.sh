#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/deep-link-prevented-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-ios-deep-link.log"

run_flow() {
  set +e
  if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
    # shellcheck disable=SC2086
    "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
  else
    "$maestro_bin" test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
  fi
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