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
bootstatus_poll_dir=""
bootstatus_pid=""
warmup_log="$(mktemp "${tmp_root}/maestro-ios-warmup.XXXXXX")"
exported_warmup_log=0

kill_bootstatus_group() {
  # The private job-control group can outlive its leader, including during cancellation.
  if [ -n "$bootstatus_pid" ] && [ "$bootstatus_pid" -gt 1 ] && kill -0 -- "-$bootstatus_pid" 2>/dev/null; then
    kill -KILL -- "-$bootstatus_pid" 2>/dev/null || true
  fi
}

cleanup() {
  # Bash 3.2 read -t can leave a pending SIGALRM when SIGTERM triggers EXIT.
  # A late SIGTERM must not interrupt file removal or replace the original exit status.
  trap '' ALRM TERM
  kill_bootstatus_group
  if [ -n "$bootstatus_pid" ] && [ "$bootstatus_pid" -gt 1 ] && kill -0 "$bootstatus_pid" 2>/dev/null; then
    kill -KILL "$bootstatus_pid" 2>/dev/null || true
  fi
  exec 3>&- 4>&- 2>/dev/null || true
  if [ -n "$bootstatus_log" ]; then
    rm -f "$bootstatus_log" || true
  fi
  if [ -n "$bootstatus_poll_dir" ]; then
    rm -rf "$bootstatus_poll_dir" || true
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
fail_bootstatus() {
  echo "$1" >&2
  if [ -f "$bootstatus_log" ] && [ -s "$bootstatus_log" ]; then
    tail -n 10 "$bootstatus_log" >&2 || true
  fi
  exit "$2"
}

now_ms() {
  local t="${EPOCHREALTIME/,/.}"
  local sec="${t%.*}"
  local frac="${t#*.}"
  if [ "$frac" = "$t" ]; then
    frac="000"
  else
    frac="${frac}000"
  fi
  now_ms_out="${sec}${frac:0:3}"
}

run_bootstatus_with_deadline() {
  local timeout="$1"
  local status=0
  shift
  case "$timeout" in
    "" | 0* | *[!0-9]*)
      echo "bootstatus wait setup failed: invalid timeout '$timeout'" >&2
      exit 1
      ;;
  esac
  if [ "$#" -eq 0 ]; then
    echo "bootstatus wait setup failed: missing command" >&2
    exit 1
  fi

  local resolved_cmd=""
  resolved_cmd="$(command -v "$1" 2>/dev/null || true)"
  if [ -z "$resolved_cmd" ] || [ -d "$resolved_cmd" ] || [ ! -x "$resolved_cmd" ]; then
    echo "bootstatus wait setup failed: command '$1' is not executable" >&2
    exit 127
  fi

  # Use a private file: a fixed /tmp path could be a planted symlink that this step would truncate.
  bootstatus_log="$(mktemp "${tmp_root}/maestro-ios-bootstatus.XXXXXX")" || {
    status=$?
    echo "bootstatus wait setup failed: could not create log file (status $status)" >&2
    exit "$status"
  }
  if ! exec 3>"$bootstatus_log"; then
    echo "bootstatus wait setup failed: could not open log file '$bootstatus_log'" >&2
    exit 1
  fi

  # Use a private FIFO opened read-write so `read -t` sleeps in-process without external sleep
  # forks and cannot hit EOF prematurely.
  bootstatus_poll_dir="$(mktemp -d "${tmp_root}/maestro-ios-poll.XXXXXX")" || {
    status=$?
    exec 3>&-
    echo "bootstatus wait setup failed: could not create poll directory (status $status)" >&2
    exit "$status"
  }
  local poll_fifo="${bootstatus_poll_dir}/wait"
  if ! mkfifo "$poll_fifo"; then
    exec 3>&-
    echo "bootstatus wait setup failed: could not create poll fifo" >&2
    exit 1
  fi
  if ! exec 4<>"$poll_fifo"; then
    exec 3>&-
    echo "bootstatus wait setup failed: could not open poll fifo" >&2
    exit 1
  fi

  local use_ms=0
  local poll_interval=1
  local deadline_ms=0
  local deadline_s=0
  if [ -n "${EPOCHREALTIME:-}" ]; then
    use_ms=1
    poll_interval="0.1"
    now_ms
    deadline_ms=$((now_ms_out + timeout * 1000))
  else
    deadline_s=$((SECONDS + timeout))
  fi

  # Run bootstatus directly as a child in its own process group without launching python3 or perl.
  # Starting an external interpreter after simctl boot stalled on CI runners before the timer began.
  local had_monitor=0
  case "$-" in
    *m*) had_monitor=1 ;;
    *) set -m ;;
  esac
  # Defer SIGTERM until the PID is recorded, because cleanup cannot stop an unknown child.
  local term_pending=0
  trap 'term_pending=1' TERM
  "$@" </dev/null >&3 2>&1 3>&- 4>&- &
  bootstatus_pid=$!
  trap - TERM
  if [ "$term_pending" -eq 1 ]; then
    kill -TERM "$$"
  fi
  if [ "$had_monitor" -eq 0 ]; then
    set +m
  fi
  exec 3>&-

  local capped=0
  local slept=0
  local expired=0
  local proc_stat=""
  local is_zombie=0
  while kill -0 "$bootstatus_pid" 2>/dev/null; do
    expired=0
    if [ "$use_ms" -eq 1 ]; then
      now_ms
      if [ "$now_ms_out" -ge "$deadline_ms" ]; then
        expired=1
      fi
    elif [ "$slept" -eq 1 ] && [ "$SECONDS" -ge "$deadline_s" ]; then
      expired=1
    fi
    if [ "$expired" -eq 1 ]; then
      if kill -0 "$bootstatus_pid" 2>/dev/null; then
        proc_stat=""
        is_zombie=0
        if [ -r "/proc/$bootstatus_pid/stat" ] && IFS= read -r proc_stat <"/proc/$bootstatus_pid/stat" 2>/dev/null; then
          proc_stat="${proc_stat##*) }"
          case "$proc_stat" in
            Z* | X*) is_zombie=1 ;;
          esac
        fi
        # Kill the process group in-process (no external ps fork). On macOS, killpg returns EPERM
        # for a zombie-only group, so a zero exit status confirms a live process was signaled.
        if kill -KILL -- "-$bootstatus_pid" 2>/dev/null && [ "$is_zombie" -eq 0 ]; then
          capped=1
        fi
        kill -KILL "$bootstatus_pid" 2>/dev/null || true
      fi
      break
    fi
    LC_ALL=C read -r -t "$poll_interval" _ <&4 || true
    slept=1
  done

  exec 4>&-

  local bootstatus_status=0
  wait "$bootstatus_pid" 2>/dev/null || bootstatus_status=$?
  if [ "$bootstatus_status" -ne 0 ] && [ "$capped" -eq 0 ]; then
    kill_bootstatus_group
  fi
  bootstatus_pid=""

  # Only a process killed by our deadline SIGKILL (status 137) counts as a cap.
  if [ "$capped" -eq 1 ] && [ "$bootstatus_status" -eq 137 ]; then
    echo "Simulator bootstatus capped at ${timeout}s; continuing for Maestro."
  elif [ "$bootstatus_status" -ne 0 ]; then
    fail_bootstatus "simctl bootstatus failed with status $bootstatus_status" "$bootstatus_status"
  fi
}

run_bootstatus_with_deadline 75 xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b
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
