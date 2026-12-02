#!/usr/bin/env bash
# Start booting the CI iPhone simulator WITHOUT waiting, so the slow first simulator steps overlap
# with the example app build: the first `simctl list` (it starts CoreSimulatorService and took
# 41s to 93s on some runners), the first-boot "Waiting on Data Migration" phase and the cold
# Maestro CLI start.
# scripts/install-ios-maestro-example-app-ci.sh later picks up the UDID, waits for the boot
# (capped) and installs the app.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/ios-simulator-ci-lib.sh
. "$script_dir/ios-simulator-ci-lib.sh"

udid_file=/tmp/ios-simulator-udid
boot_log=/tmp/ios-simulator-boot.log
done_file=/tmp/ios-simulator-boot.done
rm -f "$udid_file" "$udid_file.tmp" "$done_file"
: >"$boot_log"
touch /tmp/ios-simulator-boot.started /tmp/maestro-ios-warmup.started

(
  # install-ios-maestro-example-app-ci.sh waits for this marker. It is written once the boot is
  # requested, and on any early exit, so that step never needs its own timer for a slow first
  # simctl call.
  trap 'touch "$done_file"' EXIT
  started_at="$(date +%s)"
  udid="${IOS_SIMULATOR_UDID:-}"
  if [ -z "$udid" ]; then
    udid="$(xcrun simctl list devices available | awk -F '[()]' '/iPhone/ { print $2; exit }')"
  fi
  echo "[timing] select simulator: $(($(date +%s) - started_at))s"
  if [ -z "$udid" ]; then
    echo "No available iPhone simulator found"
    exit 1
  fi
  image_udid="$udid"
  udid="$(ios_ci_fresh_simulator "$image_udid")"
  if [ "$udid" != "$image_udid" ]; then
    echo "Created simulator $udid like $image_udid: $(($(date +%s) - started_at))s"
  fi
  echo "$udid" >"$udid_file.tmp"
  mv "$udid_file.tmp" "$udid_file"
  xcrun simctl boot "$udid" 2>/dev/null || true
  echo "[timing] simctl boot request: $(($(date +%s) - started_at))s"
  # The selection is done: the install step can take the UDID now.
  touch "$done_file"
  # Keep going in the background while the example app builds: wait for the full first boot
  # (data migration included) and apply the status bar override, so neither waits in the
  # foreground later. This wait blocks no step; the install step keeps its own 75s cap.
  xcrun simctl bootstatus "$udid" -b >/dev/null 2>&1 || true
  echo "[timing] background bootstatus done: $(($(date +%s) - started_at))s"
  IOS_SIMULATOR_UDID="$udid" sh "$script_dir/prepare-maestro-visual-regression.sh" ios >/dev/null 2>&1 || true
  echo "[timing] background status bar override: $(($(date +%s) - started_at))s"
) >>"$boot_log" 2>&1 </dev/null &
disown || true

# Warm the Maestro CLI (JVM and jars) and xcodebuild in the background. A cold start of each
# took minutes on a fresh CI VM while the simulator migrated its data.
# install-ios-maestro-example-app-ci.sh skips its own warm-up because of the marker above.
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
) >/tmp/maestro-ios-warmup.log 2>&1 </dev/null &
disown || true

echo "Simulator boot started in the background (log: $boot_log)"
