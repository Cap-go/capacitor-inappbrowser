#!/usr/bin/env bash
# Pick a Pro-class iPhone simulator (visual baseline 1206x2622) and export IOS_SIMULATOR_UDID.
set -euo pipefail

if [ -z "${GITHUB_ENV:-}" ]; then
  echo "GITHUB_ENV is not set"
  exit 1
fi

selection="$(
  xcrun simctl list devices available -j | python3 -c '
import json
import sys

preferred = ("iPhone 17 Pro", "iPhone 16 Pro")
payload = json.load(sys.stdin)
found = {}
for _runtime, devices in payload.get("devices", {}).items():
    if "iOS" not in _runtime:
        continue
    for device in devices:
        if device.get("isAvailable") is False:
            continue
        name = device.get("name", "")
        if name in preferred and name not in found:
            found[name] = device["udid"]

for name in preferred:
    if name in found:
        print(name)
        print(found[name])
        sys.exit(0)

names = ", ".join(preferred)
print(f"No available Pro-class iPhone simulator (need one of: {names})", file=sys.stderr)
sys.exit(1)
'
)"

device_name="$(printf '%s\n' "$selection" | sed -n '1p')"
udid="$(printf '%s\n' "$selection" | sed -n '2p')"

if [ -z "$udid" ]; then
  echo "Failed to resolve iOS simulator UDID"
  exit 1
fi

echo "IOS_SIMULATOR_UDID=$udid" >>"$GITHUB_ENV"
echo "Selected iOS simulator ${device_name} UDID $udid"