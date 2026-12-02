#!/usr/bin/env sh

set -eu

platform="${1:-}"
mode="${2:-assert}"

case "$platform" in
  android)
    baseline_image=".maestro/visual-regression/baselines/android/blank-toolbar-layout.png"
    ;;
  ios)
    baseline_image=".maestro/visual-regression/baselines/ios/blank-toolbar-layout.png"
    ;;
  *)
    echo "Expected platform android or ios"
    exit 1
    ;;
esac

flow_path=".maestro/visual-regression-assert.yaml"
record_flow_path=".maestro/visual-regression-record.yaml"
deep_link_flow_path=".maestro/deep-link-prevented-${platform}.yaml"

# Suite mode runs the deep link prevented flow and the visual regression flow in ONE Maestro
# invocation on the device that is already booted, so CI pays the simulator/emulator boot, the
# app install and the Maestro driver start once instead of once per flow.
# scripts/run-maestro-ci-suite.sh turns it on. The deep link flow runs first because the
# Android flow expects the freshly started app; the visual flow relaunches the app itself.
# Record mode never runs the suite, so a baseline refresh only records the visual flow.
suite_mode=0
if [ "$mode" = "assert" ] && [ "${MAESTRO_CI_SUITE:-0}" = "1" ]; then
  suite_mode=1
fi

script_dir="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
maestro_bin="${HOME}/.maestro/bin/maestro"
app_id="${APP_ID:-app.capgo.inappbrowser}"
log_file="/tmp/maestro-${platform}-visual-regression.log"
debug_dir="/tmp/maestro-${platform}-visual-regression-debug"
if [ "$platform" = "ios" ]; then
  trap 'sh "$script_dir/stop-ios-maestro-leftovers-ci.sh" >/dev/null 2>&1 || true' EXIT
fi

if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi

if [ -z "$maestro_bin" ] || [ ! -x "$maestro_bin" ]; then
  echo "Maestro CLI is not available"
  exit 1
fi

if [ -f "$baseline_image" ]; then
  baseline_for_maestro="$(CDPATH= cd -- "$(dirname "$baseline_image")" && pwd)/$(basename "$baseline_image")"
else
  baseline_for_maestro="$(pwd)/${baseline_image}"
fi

# On iOS, target the simulator chosen by the workflow so Maestro never picks another booted device.
maestro_cmd() {
  if [ "$platform" = "ios" ] && [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
    "$maestro_bin" --udid "$IOS_SIMULATOR_UDID" "$@"
  else
    "$maestro_bin" "$@"
  fi
}

# Print when each Maestro step ran (from the debug log) so slow steps show up in CI logs.
print_timeline() {
  if [ "$platform" != "ios" ]; then
    return 0
  fi
  run_log="$(find "$debug_dir" -name maestro.log -path '*/.maestro/tests/*' -maxdepth 5 2>/dev/null | sort | tail -n 1)"
  if [ -z "$run_log" ]; then
    return 0
  fi
  echo "[timing] Maestro step timeline (${platform}):"
  cat /tmp/maestro-ios-warmup.log 2>/dev/null || true
  head -n 1 "$run_log" | cut -c1-150
  grep -E 'Selected device|runSingle|Install XCUITest runner|Launch app|Tap on|Assert|Run visual-regression|Apply configuration (COMPLETED|FAILED)' "$run_log" \
    | grep -v 'metadata' | grep -vE 'Apply configuration|RUNNING' | sed -e 's/ \[ *[A-Z]*\] / /' | cut -c1-150 || true
  runner_log="$(find "$debug_dir" -name 'xctest_runner_*.log' -maxdepth 5 2>/dev/null | sort | tail -n 1)"
  if [ -n "$runner_log" ]; then
    echo "[timing] XCTest driver log:"
    grep -E "Running tests|Test Suite 'Selected tests' started" "$runner_log" | cut -c1-120 || true
  fi
}

# The current test.yml uploads maestro-artifacts but not the debug dir, so on a failed run keep
# the screenshots and command logs where the upload finds them.
keep_debug_output() {
  if [ "$1" -eq 0 ] || [ ! -d "$debug_dir" ] || [ ! -d maestro-artifacts ]; then
    return 0
  fi
  keep_dir="maestro-artifacts/maestro-debug-${platform}"
  rm -rf "$keep_dir"
  mkdir -p "$keep_dir"
  find "$debug_dir" -maxdepth 6 -type f \( -name '*.png' -o -name 'commands-*.json' -o -name 'maestro.log' \) \
    -exec cp {} "$keep_dir/" \; 2>/dev/null || true
  echo "Kept Maestro debug output in $keep_dir"
}

run_flow() {
  set +e
  debug_args=""
  if [ "$platform" = "ios" ]; then
    rm -rf "$debug_dir"
    debug_args="--debug-output $debug_dir"
  fi
  if [ "$suite_mode" = "1" ]; then
    if [ "$platform" = "android" ]; then
      # The Android deep link flow does not launch the app itself; start it fresh so a retry
      # never begins inside the browser a failed attempt left open.
      sh "$script_dir/start-android-maestro-app.sh" "$app_id" "${app_id}/.MainActivity" || return $?
    fi
    suite_config="/tmp/maestro-${platform}-ci-suite-config.yaml"
    {
      echo "executionOrder:"
      echo "  continueOnFailure: true"
      echo "  flowsOrder:"
      echo "    - $(basename "$deep_link_flow_path" .yaml)"
      echo "    - $(basename "$flow_path" .yaml)"
    } >"$suite_config"
    echo "Maestro CI suite (${platform}): $deep_link_flow_path then $flow_path in one run"
    # shellcheck disable=SC2086
    maestro_cmd test $debug_args --config "$suite_config" -e "APP_ID=${app_id}" -e "BASELINE_PATH=${baseline_for_maestro}" \
      "$deep_link_flow_path" "$flow_path" >"$log_file" 2>&1
  else
    # shellcheck disable=SC2086
    maestro_cmd test $debug_args -e "APP_ID=${app_id}" -e "BASELINE_PATH=${baseline_for_maestro}" "$flow_path" >"$log_file" 2>&1
  fi
  status=$?
  cat "$log_file"
  print_timeline
  keep_debug_output "$status"
  return "$status"
}

baseline_bytes=0
if [ -f "$baseline_image" ]; then
  baseline_bytes="$(wc -c <"$baseline_image" | tr -d ' ')"
fi

needs_record=0
if [ "$mode" = "record" ]; then
  needs_record=1
elif [ ! -f "$baseline_image" ] || [ "$baseline_bytes" -lt 500 ]; then
  echo "Baseline image $baseline_image is missing or too small (${baseline_bytes} bytes). Assert mode never records; run with mode record locally and commit the baseline."
  exit 1
fi

if [ "$needs_record" -eq 1 ]; then
  echo "Recording baseline at $baseline_image"
  "$maestro_bin" test -e "APP_ID=${app_id}" -e "BASELINE_PATH=${baseline_for_maestro}" "$record_flow_path" >"$log_file" 2>&1 || {
    cat "$log_file"
    exit 1
  }
  cat "$log_file"
fi

if [ "$mode" = "record" ]; then
  exit 0
fi

baseline_bytes=0
if [ -f "$baseline_image" ]; then
  baseline_bytes="$(wc -c <"$baseline_image" | tr -d ' ')"
fi

if [ "$baseline_bytes" -lt 500 ]; then
  echo "Baseline image $baseline_image is missing or too small (${baseline_bytes} bytes)"
  exit 1
fi

set +e
run_flow
first_status=$?
set -e

if [ "$platform" != "ios" ] || [ "$first_status" -eq 0 ]; then
  exit "$first_status"
fi

if ! grep -q 'IOSDriverTimeoutException' "$log_file"; then
  exit "$first_status"
fi

echo "Maestro iOS visual regression failed with IOSDriverTimeoutException. Retrying once..."
sleep 5
set +e
run_flow
retry_status=$?
set -e
exit "$retry_status"