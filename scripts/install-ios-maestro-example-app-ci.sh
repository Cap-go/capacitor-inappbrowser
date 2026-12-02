#!/usr/bin/env bash
# Boot the selected simulator and install a prebuilt App.app for Maestro.
set -euo pipefail

# When scripts/boot-ios-simulator-ci.sh ran, its background choice wins, even over a preset
# IOS_SIMULATOR_UDID: on CI it boots a fresh copy of that device, so installing on the preset one
# would leave the booted device unused. Hand the choice to the later steps.
if [ -f /tmp/ios-simulator-boot.started ]; then
  # Wait for the background selection to end (it writes the done marker on success and on
  # failure) instead of a fixed timer: the first simctl call took 41s to 93s on some runners.
  # The job's own 10 minute cap still bounds it.
  while [ ! -f /tmp/ios-simulator-boot.done ]; do
    sleep 1
  done
  cat /tmp/ios-simulator-boot.log 2>/dev/null || true
  selected_udid="$(cat /tmp/ios-simulator-udid 2>/dev/null || true)"
  if [ -n "$selected_udid" ]; then
    IOS_SIMULATOR_UDID="$selected_udid"
    if [ -n "${GITHUB_ENV:-}" ]; then
      echo "IOS_SIMULATOR_UDID=$IOS_SIMULATOR_UDID" >>"$GITHUB_ENV"
    fi
  fi
fi
if [ -z "${IOS_SIMULATOR_UDID:-}" ]; then
  echo "IOS_SIMULATOR_UDID is not set"
  exit 1
fi
# When the workflow picked an image simulator itself (no boot-ios-simulator-ci.sh), swap it for a
# fresh device of the same type and runtime on CI, and hand the new UDID to the later steps.
if [ "${CI:-}" = "true" ] && [ ! -f /tmp/ios-simulator-boot.started ]; then
  # shellcheck source=scripts/ios-simulator-ci-lib.sh
  . "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/ios-simulator-ci-lib.sh"
  fresh_started_at="$(date +%s)"
  fresh_udid="$(ios_ci_fresh_simulator "$IOS_SIMULATOR_UDID")"
  if [ "$fresh_udid" != "$IOS_SIMULATOR_UDID" ]; then
    echo "Created simulator $fresh_udid like $IOS_SIMULATOR_UDID in $(($(date +%s) - fresh_started_at))s"
    IOS_SIMULATOR_UDID="$fresh_udid"
    if [ -n "${GITHUB_ENV:-}" ]; then
      echo "IOS_SIMULATOR_UDID=$IOS_SIMULATOR_UDID" >>"$GITHUB_ENV"
    fi
  fi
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
# scripts/boot-ios-simulator-ci.sh already started it when the boot began before the build.
if [ ! -f /tmp/maestro-ios-warmup.started ]; then
  touch /tmp/maestro-ios-warmup.started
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
fi

# Boot the simulator (a no-op when boot-ios-simulator-ci.sh already started it). The first boot
# of a device on a fresh CI VM spends most of its time in "Waiting on Data Migration", so cap the
# wait at 75s and let `simctl install` block on the rest.
# The cap is enforced with a watchdog: a SIGALRM from `perl -e alarm` was not honoured by
# `simctl bootstatus` on the macOS 26 runners (it returned after 101s to 138s with a 75s alarm).
xcrun simctl boot "$IOS_SIMULATOR_UDID" 2>/dev/null || true
log_phase "simctl boot"
bootstatus_cap_seconds=75
xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b >/tmp/maestro-ios-bootstatus.log 2>&1 &
bootstatus_pid=$!
# Measure wall time with bash's SECONDS, not by counting `sleep 1` rounds: on a VM busy with the
# data migration 75 rounds ran for about 109s (PR run 46783137380, job
# 143128477348).
bootstatus_started=$SECONDS
while kill -0 "$bootstatus_pid" 2>/dev/null; do
  if [ $((SECONDS - bootstatus_started)) -ge "$bootstatus_cap_seconds" ]; then
    pkill -KILL -P "$bootstatus_pid" 2>/dev/null || true
    kill -KILL "$bootstatus_pid" 2>/dev/null || true
    echo "Simulator bootstatus capped at ${bootstatus_cap_seconds}s; continuing for Maestro."
    break
  fi
  sleep 1
done
wait "$bootstatus_pid" 2>/dev/null || true
# bootstatus prints one block of lines per second; keep the first and last non-empty lines.
grep -v '^[[:space:]]*$' /tmp/maestro-ios-bootstatus.log | sed -n '1p;$p' || true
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
