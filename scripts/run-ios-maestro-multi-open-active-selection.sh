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
exit "$status"