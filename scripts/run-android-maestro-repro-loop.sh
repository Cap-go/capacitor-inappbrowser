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
load_pids=""
# load_pids is a list, so it must be split.
# shellcheck disable=SC2086
trap 'kill $load_pids 2>/dev/null; rm -rf "$work_dir" || true' EXIT
# One endless checksum per core. It starts here, so it slows the flows but not the build or the boot.
if [ "${REPRO_CPU_LOAD:-}" = 1 ]; then
  cores="$(nproc)"
  while [ "$(echo "$load_pids" | wc -w)" -lt "$cores" ]; do
    sha1sum /dev/zero >/dev/null 2>&1 </dev/null &
    load_pids="$load_pids $!"
  done
  echo "[repro] CPU load: ${cores} sha1sum loops on ${cores} cores"
fi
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
  # Shows whether the kill timer still fires, even when it hits no process and the run passes.
  kill_timers="$(timeout -k 2s 15s adb logcat -d </dev/null 2>/dev/null | grep -c 'Destroy timeout of remove-task')"
  echo "[repro] remove-task kill timers fired so far: ${kill_timers}"
  if [ -r /proc/loadavg ]; then echo "[repro] load average: $(cat /proc/loadavg)"; fi
  elapsed=$(($(date +%s) - job_started_at))
  if [ "$status" -ne 0 ]; then
    echo "[repro] repetition ${repetition} failed with status ${status} at ${elapsed}s; stopping"
    exit "$status"
  fi
  if [ "$repetition" -ge "$max_repetitions" ] || [ "$elapsed" -gt "$last_start_seconds" ]; then
    echo "[repro] no failure in ${repetition} repetitions, ${elapsed}s into the job"
    exit 0
  fi
  repetition=$((repetition + 1))
done
