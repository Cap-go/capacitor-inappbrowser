#!/usr/bin/env sh

set -eu

maestro_bin="${HOME}/.maestro/bin/maestro"
flow_path=".maestro/multi-open-active-selection-ios.yaml"
app_id="${APP_ID:-app.capgo.inappbrowser}"
tmp_root="${TMPDIR:-/tmp}"
tmp_root="${tmp_root%/}"
tmp_root="${tmp_root:-/}"
log_file="$(mktemp "${tmp_root}/maestro-ios-multi-open.XXXXXX")"
trap 'rm -f "$log_file" || true' EXIT

# Maestro lists Android devices before every run, even with --udid. Without the SDK variables its
# avdmanager and emulator lookups fail at once instead of starting those tools during an iOS run.
maestro_cmd() {
  if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
    env -u ANDROID_HOME -u ANDROID_SDK_ROOT -u ANDROID_SDK_HOME -u ANDROID_SDK -u ANDROID \
      "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" "$@"
  else
    "$maestro_bin" "$@"
  fi
}

flow_started_at="$(date +%s)"
set +e
maestro_cmd test -e "APP_ID=${app_id}" "$flow_path" >"$log_file" 2>&1
status=$?
set -e
cat "$log_file"
echo "[timing] maestro flow wall: $(($(date +%s) - flow_started_at))s"
if grep -q ' COMPLETED$' "$log_file" 2>/dev/null; then
  echo "[timing] Maestro steps (last lines with COMPLETED/FAILED):"
  grep -E ' (COMPLETED|FAILED)$' "$log_file" | tail -n 12 || true
fi
set +e
if [ "$status" -ne 0 ]; then
  if [ -n "${XDG_STATE_HOME:-}" ]; then
    maestro_tests_root="${XDG_STATE_HOME}/maestro/tests"
  else
    maestro_tests_root="${HOME}/.maestro/tests"
  fi
  latest_debug="$(ls -td "${maestro_tests_root}/"* 2>/dev/null | head -n 1 || true)"
  if [ -n "$latest_debug" ]; then
    mkdir -p maestro-artifacts/maestro-debug
    cp -R "$latest_debug" maestro-artifacts/maestro-debug/
    echo "Maestro debug copied to maestro-artifacts/maestro-debug"
    find "$latest_debug" -name '*.png' 2>/dev/null | head -n 5
  fi
fi
exit "$status"