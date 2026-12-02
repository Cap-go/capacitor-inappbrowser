#!/usr/bin/env bash
# Shared by boot-ios-simulator-ci.sh and install-ios-maestro-example-app-ci.sh.

# Print the UDID of a NEW simulator with the same device type and runtime as the given one, or
# the given UDID when that fails. The iPhone simulators baked into the macOS runner image were
# created before the image's runtime update, so their first boot spends minutes in
# "Waiting on Data Migration" (bootstatus 77s to 138s, then `simctl install` blocked 25s to 146s
# more). A device created on the runner has no data to migrate.
# Only on CI (CI=true); set IOS_SIMULATOR_FRESH_DEVICE=0 to keep the image device.
ios_ci_fresh_simulator() {
  local udid="$1"
  if [ "${CI:-}" != "true" ] || [ "${IOS_SIMULATOR_FRESH_DEVICE:-1}" != "1" ]; then
    echo "$udid"
    return 0
  fi
  local spec
  spec="$(xcrun simctl list devices -j 2>/dev/null | UDID="$udid" /usr/bin/python3 -c '
import json, os, sys
udid = os.environ["UDID"]
for runtime, devices in json.load(sys.stdin)["devices"].items():
    for device in devices:
        if device.get("udid") == udid:
            print(device.get("deviceTypeIdentifier", ""), runtime)
            sys.exit(0)
' 2>/dev/null || true)"
  local device_type="${spec%% *}"
  local runtime="${spec#* }"
  if [ -z "$spec" ] || [ -z "$device_type" ] || [ -z "$runtime" ]; then
    echo "$udid"
    return 0
  fi
  local created
  created="$(xcrun simctl create "maestro-ci-$(date +%s)" "$device_type" "$runtime" 2>/dev/null || true)"
  if [ -n "$created" ]; then
    echo "$created"
  else
    echo "$udid"
  fi
}
