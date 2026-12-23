#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/multi-open-active-selection-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-ios-multi-open.log"

maestro_args=""
if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
  maestro_args="--udid $IOS_SIMULATOR_UDID"
fi

set +e
# shellcheck disable=SC2086
"$maestro_bin" $maestro_args test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
status=$?
cat "$log_file"
if [ "$status" -ne 0 ]; then
  latest_debug="$(ls -td "${HOME}/.maestro/tests/"* 2>/dev/null | head -n 1 || true)"
  if [ -n "$latest_debug" ]; then
    mkdir -p maestro-artifacts/maestro-debug
    cp -R "$latest_debug" maestro-artifacts/maestro-debug/
    echo "Maestro debug copied to maestro-artifacts/maestro-debug"
    find "$latest_debug" -name '*.png' 2>/dev/null | head -n 5
  fi
fi
exit "$status"