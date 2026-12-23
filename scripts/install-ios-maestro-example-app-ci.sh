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
if ! perl -e 'alarm shift; exec @ARGV' 75 xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b >/tmp/maestro-ios-bootstatus.log 2>&1; then
  echo "Simulator bootstatus capped at 75s; continuing for Maestro."
fi
# bootstatus prints one block of lines per second; keep the first and last non-empty lines.
grep -v '^[[:space:]]*$' /tmp/maestro-ios-bootstatus.log | sed -n '1p;$p' || true
log_phase "simctl bootstatus"

script_dir="$(CDPATH='' cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
bash "$script_dir/prewarm-maestro-ios-driver-ci.sh" &
prewarm_pid=$!

xcrun simctl install "$IOS_SIMULATOR_UDID" "$app_bundle"
log_phase "simctl install"

prewarm_wait_sec=120
prewarm_deadline=$(( $(date +%s) + prewarm_wait_sec ))
while kill -0 "$prewarm_pid" 2>/dev/null; do
  if [ "$(date +%s)" -ge "$prewarm_deadline" ]; then
    echo "[timing] driver prewarm still running ${prewarm_wait_sec}s after install; continuing to Maestro test" >&2
    break
  fi
  sleep 1
done
if ! kill -0 "$prewarm_pid" 2>/dev/null; then
  set +e
  wait "$prewarm_pid"
  prewarm_status=$?
  set -e
  if [ "$prewarm_status" -ne 0 ]; then
    echo "[timing] driver prewarm exited $prewarm_status (Maestro test may reinstall driver)" >&2
  fi
fi

# Maestro talks to the simulator through simctl and its XCTest driver, so the Simulator.app GUI is
# not needed on CI. Rendering its window costs CPU on small runners. Set OPEN_SIMULATOR_APP=1 to
# open it for local debugging.
if [ "${OPEN_SIMULATOR_APP:-0}" = "1" ]; then
  open -a Simulator --args -CurrentDeviceUDID "$IOS_SIMULATOR_UDID"
  log_phase "open Simulator"
fi
