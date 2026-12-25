#!/usr/bin/env bash
# Boot the simulator unless it is already Booted (fail on any other error).
set -euo pipefail

udid="${1:-}"
if [ -z "$udid" ]; then
  echo "simulator UDID is required"
  exit 1
fi

err_file="$(mktemp)"
trap 'rm -f "$err_file"' EXIT

if xcrun simctl boot "$udid" 2>"$err_file"; then
  exit 0
fi

if grep -Fq 'current state: Booted' "$err_file"; then
  exit 0
fi

cat "$err_file" >&2
exit 1