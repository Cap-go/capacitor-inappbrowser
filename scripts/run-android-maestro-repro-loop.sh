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

repetition=1
while :; do
  echo "[repro] repetition ${repetition} starts $(($(date +%s) - job_started_at))s into the job"
  sh "$script_dir/run-android-maestro-visual-regression.sh"
  status=$?
  # Shows whether the kill timer still fires, even when it hits no process and the run passes.
  kill_timers="$(timeout -k 2s 15s adb logcat -d </dev/null 2>/dev/null | grep -c 'Destroy timeout of remove-task')"
  echo "[repro] remove-task kill timers fired so far: ${kill_timers}"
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
