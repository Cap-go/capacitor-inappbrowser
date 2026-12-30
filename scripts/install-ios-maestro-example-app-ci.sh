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

tmp_root="${TMPDIR:-/tmp}"
tmp_root="${tmp_root%/}"
tmp_root="${tmp_root:-/}"

bootstatus_log=""
warmup_log="$(mktemp "${tmp_root}/maestro-ios-warmup.XXXXXX")"
exported_warmup_log=0
cleanup() {
  if [ -n "$bootstatus_log" ]; then
    rm -f "$bootstatus_log" || true
  fi
  if [ "$exported_warmup_log" -eq 0 ] && [ -n "$warmup_log" ]; then
    rm -f "$warmup_log" || true
  fi
}
trap cleanup EXIT

# Warm the Maestro CLI (JVM and jar files) and xcodebuild in the background while the simulator
# boots. Maestro starts both when it runs, and a cold start of each is slow on a fresh CI VM.
# This never blocks the script; the timings land in a private log passed via GITHUB_ENV.
exec 3>"$warmup_log"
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
) >&3 2>&1 3>&- &
exec 3>&-

# Boot the simulator. An earlier workflow step may already have called
# start-ios-maestro-simulator-boot-ci.sh so artifact download can overlap boot.
if [ "${MAESTRO_IOS_EARLY_BOOT_UDID:-}" = "$IOS_SIMULATOR_UDID" ]; then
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
bootstatus_log="$(mktemp "${tmp_root}/maestro-ios-bootstatus.XXXXXX")"
fail_bootstatus() {
  echo "$1" >&2
  if [ -f "$bootstatus_log" ] && [ -s "$bootstatus_log" ]; then
    tail -n 10 "$bootstatus_log" >&2 || true
  fi
  exit "$2"
}
# Track the deadline separately because bootstatus can itself exit 142. The helper prints the
# outcome and exits 0, so a nonzero exit is always a failure of the helper itself.
bootstatus_result="$(python3 -c '
import subprocess
import sys

timeout = int(sys.argv[2])
opened = False
try:
    with open(sys.argv[1], "wb") as log:
        opened = True
        try:
            result = subprocess.run(
                sys.argv[3:],
                stdout=log,
                stderr=subprocess.STDOUT,
                timeout=timeout,
                check=False,
            )
        except subprocess.TimeoutExpired:
            print(f"Simulator bootstatus capped at {timeout}s; continuing for Maestro.")
        else:
            code = result.returncode
            print(code if code >= 0 else 128 - code)
except OSError as exc:
    if opened:
        raise
    print(
        f"failed to open bootstatus log {sys.argv[1]}: {type(exc).__name__}: {exc}",
        file=sys.stderr,
    )
    print("log-open-failed")
' "$bootstatus_log" 75 xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b)" || {
  status=$?
  fail_bootstatus "bootstatus wait helper failed with status $status" "$status"
}
# Accept only the exact outcomes, so that no other output can reach exit as a status.
case "$bootstatus_result" in
  0) ;;
  "Simulator bootstatus capped at "*"s; continuing for Maestro.") echo "$bootstatus_result" ;;
  "log-open-failed")
    echo "bootstatus wait helper failed to open log" >&2
    exit 1
    ;;
  [1-9] | [1-9][0-9] | 1[0-9][0-9] | 2[0-4][0-9] | 25[0-5])
    fail_bootstatus "simctl bootstatus failed with status $bootstatus_result" "$bootstatus_result"
    ;;
  *) fail_bootstatus "bootstatus wait helper failed with unexpected output: $bootstatus_result" 1 ;;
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

if [ -n "${GITHUB_ENV:-}" ]; then
  echo "MAESTRO_IOS_WARMUP_LOG=$warmup_log" >>"$GITHUB_ENV"
  exported_warmup_log=1
fi
