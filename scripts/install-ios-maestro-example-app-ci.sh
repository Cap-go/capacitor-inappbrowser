#!/usr/bin/env bash
# Boot the selected simulator and install a prebuilt App.app for Maestro.
set -euo pipefail

if [ -z "${IOS_SIMULATOR_UDID:-}" ]; then
  echo "IOS_SIMULATOR_UDID is not set"
  exit 1
fi

app_bundle="${1:-}"
if [ -z "$app_bundle" ]; then
  if [ -d example-app/ios/DerivedData/Build/Products/Debug-iphonesimulator/App.app ]; then
    app_bundle="example-app/ios/DerivedData/Build/Products/Debug-iphonesimulator/App.app"
  elif [ -d maestro-artifacts/App.app ]; then
    app_bundle="maestro-artifacts/App.app"
  else
    app_bundle="$(find maestro-artifacts -maxdepth 3 -type d -name '*.app' 2>/dev/null | head -n 1 || true)"
  fi
fi
if [ -z "$app_bundle" ] || [ ! -d "$app_bundle" ]; then
  if [ -f maestro-artifacts/Info.plist ]; then
    app_bundle="$(mktemp -d)/App.app"
    mkdir -p "$app_bundle"
    cp -R maestro-artifacts/. "$app_bundle/"
  fi
fi
if [ -z "$app_bundle" ] || [ ! -d "$app_bundle" ]; then
  echo "Simulator app bundle not found"
  exit 1
fi

phase_started_at="$(date +%s)"
log_phase() {
  now="$(date +%s)"
  echo "[timing] $1: $((now - phase_started_at))s"
  phase_started_at="$now"
}

# Warm the Maestro CLI (JVM and jar files) and xcodebuild in the background while the simulator
# boots. Maestro starts both when it runs, and a cold start of each is slow on a fresh CI VM.
# This never blocks the script; the timings land in /tmp/maestro-ios-warmup.log.
(
  timed() {
    started="$(date +%s)"
    "$@" >/dev/null 2>&1 || true
    echo "warm-up $1 took $(($(date +%s) - started))s"
  }
  maestro_bin="${HOME}/.maestro/bin/maestro"
  [ -x "$maestro_bin" ] || maestro_bin="$(command -v maestro || true)"
  if [ -n "$maestro_bin" ]; then
    timed "$maestro_bin" --version
  fi
  timed xcodebuild -version
) >/tmp/maestro-ios-warmup.log 2>&1 &

# Boot the simulator. An earlier workflow step may already have called
# start-ios-maestro-simulator-boot-ci.sh so artifact download can overlap boot.
early_boot_mark="/tmp/maestro-ios-early-boot-${IOS_SIMULATOR_UDID}"
if [ -f "$early_boot_mark" ]; then
  log_phase "simctl boot (already started)"
else
  bash "$(CDPATH='' cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)/boot-ios-simulator-if-needed-ci.sh" "$IOS_SIMULATOR_UDID"
  log_phase "simctl boot"
fi
# Check python3 first so that its own startup failure is not reported as a bootstatus failure.
python3 -c 'import subprocess' || {
  status=$?
  echo "python3 failed to start with status $status; cannot wait for the simulator" >&2
  exit "$status"
}
# Use a private file: a fixed /tmp path could be a planted symlink that this step would truncate.
bootstatus_log="$(mktemp "${TMPDIR:-/tmp}/maestro-ios-bootstatus.XXXXXX")"
trap 'rm -f "$bootstatus_log" || true' EXIT
# Track the deadline separately because bootstatus can itself exit 142. The helper prints the
# outcome and exits 0, so a nonzero exit is always a failure of the helper itself.
bootstatus_result="$(python3 -c '
import subprocess
import sys

timeout = int(sys.argv[2])
with open(sys.argv[1], "w") as log:
    try:
        result = subprocess.run(sys.argv[3:], stdout=log, stderr=subprocess.STDOUT, timeout=timeout)
    except subprocess.TimeoutExpired:
        print(f"Simulator bootstatus capped at {timeout}s; continuing for Maestro.")
    else:
        code = result.returncode
        print(code if code >= 0 else 128 - code)
' "$bootstatus_log" 75 xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b)" || {
  status=$?
  echo "bootstatus wait helper failed with status $status" >&2
  exit "$status"
}
case "$bootstatus_result" in
  0) ;;
  "Simulator bootstatus capped at "*) echo "$bootstatus_result" ;;
  *)
    echo "simctl bootstatus failed with status $bootstatus_result" >&2
    tail -n 10 "$bootstatus_log" >&2 || true
    exit "$bootstatus_result"
    ;;
esac
# bootstatus prints one block of lines per second; keep the first and last non-empty lines.
grep -v '^[[:space:]]*$' "$bootstatus_log" | sed -n '1p;$p' || true
log_phase "simctl bootstatus"

xcrun simctl install "$IOS_SIMULATOR_UDID" "$app_bundle"
log_phase "simctl install"

# Maestro talks to the simulator through simctl and its XCTest driver, so the Simulator.app GUI is
# not needed on CI. Rendering its window costs CPU on small runners. Set OPEN_SIMULATOR_APP=1 to
# open it for local debugging.
if [ "${OPEN_SIMULATOR_APP:-0}" = "1" ]; then
  open -a Simulator --args -CurrentDeviceUDID "$IOS_SIMULATOR_UDID"
  log_phase "open Simulator"
fi
