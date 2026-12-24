#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/deep-link-prevented-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-ios-deep-link.log"

if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi
if [ -z "$maestro_bin" ] || [ ! -x "$maestro_bin" ]; then
  echo "Maestro CLI is not available"
  exit 1
fi

maestro_args=""
if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
  maestro_args="--udid $IOS_SIMULATOR_UDID"
fi

flow_started_at="$(date +%s)"
set +e
# shellcheck disable=SC2086
"$maestro_bin" $maestro_args test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
status=$?
set -e
cat "$log_file"
echo "[timing] maestro flow wall: $(($(date +%s) - flow_started_at))s"
if grep -q ' COMPLETED$' "$log_file" 2>/dev/null; then
  echo "[timing] Maestro steps (last lines with COMPLETED/FAILED):"
  grep -E ' (COMPLETED|FAILED)$' "$log_file" | tail -n 12 || true
fi
exit "$status"