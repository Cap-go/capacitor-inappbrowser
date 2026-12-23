#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/multi-open-active-selection-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-ios-multi-open.log"

set +e
"$maestro_bin" test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
status=$?
cat "$log_file"
exit "$status"