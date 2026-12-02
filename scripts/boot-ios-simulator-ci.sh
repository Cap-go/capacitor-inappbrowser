#!/usr/bin/env bash
# Pick the CI iPhone simulator and start booting it WITHOUT waiting, so the first-boot
# "Waiting on Data Migration" phase and the cold Maestro CLI start overlap with the example
# app build. scripts/install-ios-maestro-example-app-ci.sh later waits for the boot (capped)
# and installs the app.
set -euo pipefail

udid="${IOS_SIMULATOR_UDID:-}"
if [ -z "$udid" ]; then
  udid="$(xcrun simctl list devices available | awk -F '[()]' '/iPhone/ { print $2; exit }')"
fi
if [ -z "$udid" ]; then
  echo "No available iPhone simulator found"
  exit 1
fi
echo "IOS_SIMULATOR_UDID=$udid"
if [ -n "${GITHUB_ENV:-}" ]; then
  echo "IOS_SIMULATOR_UDID=$udid" >>"$GITHUB_ENV"
fi

started_at="$(date +%s)"
xcrun simctl boot "$udid" 2>/dev/null || true
echo "[timing] simctl boot request: $(($(date +%s) - started_at))s"

# Warm the Maestro CLI (JVM and jars) and xcodebuild in the background. A cold start of each
# takes minutes on a fresh CI VM while the simulator migrates its data.
# install-ios-maestro-example-app-ci.sh skips its own warm-up when this marker exists.
warmup_log=/tmp/maestro-ios-warmup.log
: >"$warmup_log"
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
) >>"$warmup_log" 2>&1 </dev/null &
disown || true
