#!/usr/bin/env bash
# Runs the downloadPreview 'none' failure flows (network failure, low memory, app killed mid-download).
#
#   scripts/run-maestro-download-failures.sh android [network|low-memory|kill ...]
#   scripts/run-maestro-download-failures.sh ios     [network|low-memory|kill ...]
#
# It starts scripts/maestro-download-server.mjs (a fresh one per flow so its counters start at zero), runs
# the flow, and for the low memory flow delivers a real trigger while the server is streaming the file:
#   android: adb shell am send-trim-memory <app id> RUNNING_CRITICAL
#   ios:     a UIKit memory warning in the simulator: `xcrun simctl spawn <udid> notifyutil -p app.capgo.inappbrowser.test.memory-warning`
#            (the example app's Debug AppDelegate turns that into UIKit's memory warning, see AppDelegate.swift)
# The trigger is only reported to the server after the app logged that it received it (IABTEST line in
# logcat or in the simulator log), so the flow cannot pass without the app really seeing the trigger.
#
# Env: APP_ID, MAESTRO_BIN, MAESTRO_DOWNLOAD_SERVER_PORT, MAESTRO_FAILURE_LOG_DIR, ANDROID_SERIAL, ADB,
#      IOS_SIMULATOR_UDID (default: booted), MAESTRO_DEVICE (override for the maestro --device flag)
set -u

platform="${1:-}"
case "$platform" in
  android | ios) shift ;;
  *)
    echo "usage: $0 <android|ios> [network|low-memory|kill ...]" >&2
    exit 2
    ;;
esac
flows="${*:-network low-memory kill}"

app_id="${APP_ID:-app.capgo.inappbrowser}"
default_port=8796
port="${MAESTRO_DOWNLOAD_SERVER_PORT:-$default_port}"
if [ "$port" != "$default_port" ]; then
  echo "MAESTRO_DOWNLOAD_SERVER_PORT must be $default_port until the example app harness reads a custom port" >&2
  exit 2
fi
log_dir="${MAESTRO_FAILURE_LOG_DIR:-/tmp/maestro-download-failures}"
maestro_bin="${MAESTRO_BIN:-$HOME/.maestro/bin/maestro}"
adb_bin="${ADB:-adb}"
udid="${IOS_SIMULATOR_UDID:-booted}"
base="http://127.0.0.1:${port}"
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$log_dir"

if command -v node >/dev/null 2>&1; then
  js_runtime=node
elif command -v bun >/dev/null 2>&1; then
  js_runtime=bun
else
  echo "node or bun is required to run the test server" >&2
  exit 2
fi

device_args=""
if [ -n "${MAESTRO_DEVICE:-}" ]; then
  device_args="--device ${MAESTRO_DEVICE}"
elif [ "$platform" = android ] && [ -n "${ANDROID_SERIAL:-}" ]; then
  device_args="--device ${ANDROID_SERIAL}"
elif [ "$platform" = ios ] && [ "$udid" != booted ]; then
  device_args="--device ${udid}"
fi

server_pid=""
watcher_pid=""
log_stream_pid=""

stop_server() {
  if [ -n "$server_pid" ]; then
    kill "$server_pid" 2>/dev/null
    wait "$server_pid" 2>/dev/null
    server_pid=""
  fi
}

stop_watcher() {
  if [ -n "$watcher_pid" ]; then
    kill "$watcher_pid" 2>/dev/null
    wait "$watcher_pid" 2>/dev/null
    watcher_pid=""
  fi
  if [ -n "$log_stream_pid" ]; then
    kill "$log_stream_pid" 2>/dev/null
    wait "$log_stream_pid" 2>/dev/null
    log_stream_pid=""
  fi
}

cleanup() {
  stop_watcher
  stop_server
}
trap cleanup EXIT

start_server() {
  stop_server
  "$js_runtime" "$repo_root/scripts/maestro-download-server.mjs" "$port" >"$log_dir/server-$1.log" 2>&1 &
  server_pid=$!
  for _ in $(seq 1 40); do
    if curl -fsS "$base/health" >/dev/null 2>&1; then
      return 0
    fi
    sleep 0.25
  done
  echo "test server did not start, see $log_dir/server-$1.log" >&2
  return 1
}

# Prints "<inflight> <bytesSent>" of the slow download as the server sees it.
slow_state() {
  curl -fsS "$base/state" 2>/dev/null | sed -n 's/.*"slow":{"requests":[0-9]*,"inflight":\([0-9]*\),"completed":[0-9]*,"aborted":[0-9]*,"bytesSent":\([0-9]*\)}.*/\1 \2/p'
}

deliver_low_memory() {
  out="$log_dir/low-memory-trigger-$platform.log"
  : >"$out"
  if [ "$platform" = ios ]; then
    xcrun simctl spawn "$udid" log stream --level debug --predicate 'eventMessage CONTAINS "IABTEST memory warning"' >"$log_dir/ios-memory-log.txt" 2>&1 &
    log_stream_pid=$!
    trap 'kill "$log_stream_pid" 2>/dev/null' EXIT TERM
    sleep 2
  fi
  # Wait until the server is really streaming the slow file to the app.
  found=""
  for _ in $(seq 1 360); do
    # shellcheck disable=SC2046 # intentional word splitting into "<inflight> <bytes>"
    set -- $(slow_state)
    if [ "${1:-0}" -ge 1 ] 2>/dev/null && [ "${2:-0}" -ge 120000 ] 2>/dev/null; then
      found=1
      break
    fi
    sleep 0.5
  done
  if [ -z "$found" ]; then
    echo "watcher: the slow download never started streaming, no trigger delivered" | tee -a "$out"
    return 1
  fi
  echo "watcher: slow download in flight ($(slow_state)), delivering the low memory trigger" | tee -a "$out"
  if [ "$platform" = android ]; then
    "$adb_bin" logcat -c
    "$adb_bin" shell am send-trim-memory "$app_id" RUNNING_CRITICAL 2>&1 | tee -a "$out"
    name="trim-memory-RUNNING_CRITICAL"
    for _ in $(seq 1 40); do
      if "$adb_bin" logcat -d -s IABTEST:I 2>/dev/null | grep -q 'onTrimMemory level=15'; then
        received=1
        break
      fi
      sleep 0.5
    done
    "$adb_bin" logcat -d -s IABTEST:I 2>/dev/null | tee -a "$out"
  else
    xcrun simctl spawn "$udid" notifyutil -p app.capgo.inappbrowser.test.memory-warning 2>&1 | tee -a "$out"
    name="simulator-memory-warning"
    for _ in $(seq 1 40); do
      if grep -q 'IABTEST memory warning received' "$log_dir/ios-memory-log.txt" 2>/dev/null; then
        received=1
        break
      fi
      sleep 0.5
    done
    grep 'IABTEST' "$log_dir/ios-memory-log.txt" 2>/dev/null | tee -a "$out"
  fi
  if [ -z "${received:-}" ]; then
    echo "watcher: the app never logged that it received the trigger, not reporting it to the server" | tee -a "$out"
    return 1
  fi
  echo "watcher: app received the trigger, reporting $name" | tee -a "$out"
  curl -fsS -X POST "$base/chaos?name=$name" >/dev/null
}

# One attempt of a flow: fresh server, optional low memory watcher, the maestro run. Sets attempt_status.
run_attempt() {
  start_server "$1-$platform" || {
    attempt_status=1
    return 0
  }
  if [ "$1" = low-memory ]; then
    deliver_low_memory &
    watcher_pid=$!
  fi
  (cd "$repo_root" && "$maestro_bin" test $device_args -e "APP_ID=${app_id}" "$2") 2>&1 | tee "$3"
  attempt_status=${PIPESTATUS[0]}
  stop_watcher
}

overall=0
for flow in $flows; do
  flow_file=".maestro/download-failure-${flow}-${platform}.yaml"
  if [ ! -f "$repo_root/$flow_file" ]; then
    echo "unknown flow: $flow_file" >&2
    overall=2
    continue
  fi
  echo "== $platform $flow"
  maestro_log="$log_dir/maestro-$flow-$platform.log"
  : >"$maestro_log"
  run_attempt "$flow" "$flow_file" "$maestro_log"
  status=$attempt_status
  # Same single retry as the deep link and preview none runners: one retry, only on IOSDriverTimeoutException.
  # The driver fails to start before the flow touches the app, so a fresh server and watcher make the retry a clean run.
  if [ "$status" -ne 0 ] && grep -q 'IOSDriverTimeoutException' "$maestro_log"; then
    echo "Maestro iOS download failure run ($flow) failed with IOSDriverTimeoutException. Retrying once..."
    sleep 5
    run_attempt "$flow" "$flow_file" "$maestro_log"
    status=$attempt_status
  fi
  echo "== $platform $flow maestro exit=$status"
  echo "-- server log ($flow):"
  cat "$log_dir/server-$flow-$platform.log"
  if [ "$status" -ne 0 ]; then
    overall=1
  fi
done
exit $overall
