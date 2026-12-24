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

# Boot the simulator. The first boot of a device on a fresh CI VM spends most of its time in
# "Waiting on Data Migration", so cap the wait and let `simctl install` block on the rest.
xcrun simctl boot "$IOS_SIMULATOR_UDID" 2>/dev/null || true
log_phase "simctl boot"

# Keep the timer independent of the waiter. Only a deadline kill confirmed
# by the raw child status is a cap (an explicit exit 137 is still a failure).
python3 -c '
import os, select, signal, subprocess, sys

timeout = int(sys.argv[1])
reader, writer = os.pipe()

def publish_group():
    # Report before exec, even if the command immediately stops its waiter.
    os.setsid()
    os.write(writer, f"{os.getpid()}\n".encode())

waiter = os.fork()
if not waiter:
    os.close(reader)
    with open("/tmp/maestro-ios-bootstatus.log", "w") as log:
        code = subprocess.call(sys.argv[2:], stdout=log, stderr=log, preexec_fn=publish_group)
    os.write(writer, f"{code}\n".encode())
    os._exit(0)

os.close(writer)
with os.fdopen(reader, "rb", buffering=0) as report:
    pid = int(report.readline())
    expired = not select.select([report], [], [], timeout)[0]
    status = None if expired else report.readline()
    capped = False
    if not status:
        # A stopped waiter can leave a zombie while descendants are still live.
        state = subprocess.run(["ps", "-o", "stat=", "-p", str(pid)], capture_output=True).stdout.strip()
        try:
            os.killpg(pid, signal.SIGKILL)
            capped = expired and bool(state) and not state.startswith(b"Z")
        except ProcessLookupError:
            pass  # The entire group already exited.
        except PermissionError:
            # macOS returns EPERM for a group containing only a zombie.
            if not state.startswith(b"Z"):
                raise
    if expired:
        # Resume a stopped waiter to reap the command, including an earlier exit.
        os.kill(waiter, signal.SIGCONT)
        status = report.readline()
os.waitpid(waiter, 0)
if not status:
    sys.exit(1)
code = int(status)
if capped and code == -signal.SIGKILL:
    print(f"Simulator bootstatus capped at {timeout}s; continuing for Maestro.")
else:
    sys.exit(code if code >= 0 else 128 - code)
' 75 xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b || {
  status=$?
  echo "simctl bootstatus failed with status $status" >&2
  tail -n 10 /tmp/maestro-ios-bootstatus.log >&2 || true
  exit "$status"
}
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
