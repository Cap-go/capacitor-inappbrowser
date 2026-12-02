#!/usr/bin/env sh
# After the last step of a GitHub Actions job, the runner terminates the DTServiceHub and adb
# processes that a Maestro iOS run leaves behind, one at a time. That took 13s to 34s per iOS
# job (143179461315 was cancelled at the 10 minute cap during it). Stop them as soon as the
# Maestro run ends. Only on GitHub Actions, where the VM is ephemeral and these processes
# belong to this job.
if [ "${GITHUB_ACTIONS:-}" != "true" ]; then
  exit 0
fi
pkill -KILL -x DTServiceHub 2>/dev/null || true
pkill -KILL -x adb 2>/dev/null || true
exit 0
