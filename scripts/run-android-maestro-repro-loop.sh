#!/usr/bin/env sh

# Repro only, do not merge: repeat the Android visual regression run (main flow, then the safe area
# relaunch) until one repetition fails or the job has no time left for another one. It calls the run
# directly instead of through run-android-maestro-with-retry.sh, whose retry would hide a failure.
set -u

script_dir="$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)"
max_repetitions="${REPRO_MAX_REPETITIONS:-6}"
# A repetition that starts later could hit the 600s job timeout before its diagnostics are saved:
# a safe area failure takes about 165s, then up to 34s of capture, emulator shutdown and upload.
last_start_seconds=370
job_started_at="${REPRO_JOB_STARTED_AT:-$(date +%s)}"

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/maestro-repro.XXXXXX")" || exit 1
trap 'kill "${capture_pid:-}" 2>/dev/null; rm -rf "$work_dir" || true' EXIT

# Stream logcat for the whole loop. Only lines of the tags that the diagnostics allow reach the file,
# so it is safe to upload even when the job is cut off.
logcat_tags="$(sed -n 's/^ *logcat_tags="\(.*\)"$/\1/p' "$script_dir/run-maestro-visual-regression.sh")"
if [ -z "$logcat_tags" ]; then
  echo "[repro] ERROR: no logcat allowlist found" >&2
  exit 1
fi
lifecycle_log="maestro-artifacts/repro-lifecycle-logcat.txt"
mkdir -p maestro-artifacts
# A larger buffer, so that a capture that stopped can be read again with every line since loop_start.
timeout -k 2s 15s adb logcat -G 16M </dev/null || echo "[repro] WARNING: logcat buffer not enlarged"
loop_start="$(timeout -k 2s 15s adb shell "date '+%m-%d %H:%M:%S.000'" </dev/null)"
allowed_lines="^[0-9-]+ +[0-9:.]+ +[0-9]+ +[0-9]+ [A-Z] (${logcat_tags}) *: "
# grep is the last command of the pipeline, so $! is its pid. adb stops when its reader is gone.
adb logcat -v threadtime -T "$loop_start" </dev/null 2>/dev/null |
  grep --line-buffered -aE "$allowed_lines" >"$lifecycle_log" 2>/dev/null &
capture_pid=$!

# The timer that fires, and the app processes that it really kills.
print_kill_counts() {
  if ! kill -0 "$capture_pid" 2>/dev/null; then
    echo "[repro] WARNING: the logcat capture had stopped; reading the buffer from the loop start"
    timeout -k 2s 15s adb logcat -d -v threadtime -T "$loop_start" </dev/null |
      grep -aE "$allowed_lines" >"$lifecycle_log"
  fi
  timers="$(grep -c 'Destroy timeout of remove-task' "$lifecycle_log")"
  kills="$(grep -cE 'Killing [0-9]+:app\.capgo\.inappbrowser.*: remove task' "$lifecycle_log")"
  echo "[repro] $1: remove-task timers ${timers}, remove-task kills ${kills}, captured lines $(wc -l <"$lifecycle_log" | tr -d ' ')"
}

total_main=0
total_safe_area=0
total_failures=0

repetition=1
while :; do
  echo "[repro] repetition ${repetition} starts $(($(date +%s) - job_started_at))s into the job"
  # A pipeline returns the status of tee, so keep the status of the run in a file.
  {
    sh "$script_dir/run-android-maestro-visual-regression.sh" 2>&1
    echo "$?" >"$work_dir/status"
  } | tee "$work_dir/output"
  status="$(cat "$work_dir/status")"
  main="$(grep -c '> Flow visual-regression-assert' "$work_dir/output")"
  safe_area="$(grep -c '> Flow safe-area-814-android' "$work_dir/output")"
  failures=0
  [ "$status" -eq 0 ] || failures=1
  total_main=$((total_main + main))
  total_safe_area=$((total_safe_area + safe_area))
  total_failures=$((total_failures + failures))
  echo "[repro] repetition ${repetition}: main flow launches ${main}, safe area relaunches ${safe_area}, failures ${failures} (total ${total_main}, ${total_safe_area}, ${total_failures})"
  print_kill_counts "so far"
  if [ -r /proc/loadavg ]; then echo "[repro] load average: $(cat /proc/loadavg)"; fi
  elapsed=$(($(date +%s) - job_started_at))
  if [ "$status" -ne 0 ]; then
    echo "[repro] repetition ${repetition} failed with status ${status} at ${elapsed}s; stopping"
    print_kill_counts "whole loop"
    exit "$status"
  fi
  if [ "$repetition" -ge "$max_repetitions" ] || [ "$elapsed" -gt "$last_start_seconds" ]; then
    echo "[repro] no failure in ${repetition} repetitions, ${elapsed}s into the job"
    print_kill_counts "whole loop"
    exit 0
  fi
  repetition=$((repetition + 1))
done
