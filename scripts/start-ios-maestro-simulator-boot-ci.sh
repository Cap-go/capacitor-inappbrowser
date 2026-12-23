#!/usr/bin/env bash
# Start booting the selected simulator (IOS_SIMULATOR_UDID from a prior workflow step).
set -euo pipefail

if [ -z "${IOS_SIMULATOR_UDID:-}" ]; then
  echo "IOS_SIMULATOR_UDID is not set"
  exit 1
fi

mark="/tmp/maestro-ios-early-boot-${IOS_SIMULATOR_UDID}"
if [ -f "$mark" ]; then
  echo "Simulator boot already started for $IOS_SIMULATOR_UDID"
  exit 0
fi

bash "$(CDPATH='' cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)/boot-ios-simulator-if-needed-ci.sh" "$IOS_SIMULATOR_UDID"
: >"$mark"
echo "Started early simulator boot for $IOS_SIMULATOR_UDID"
