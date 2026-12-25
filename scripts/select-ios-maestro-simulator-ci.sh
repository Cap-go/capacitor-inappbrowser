#!/usr/bin/env bash
# Pick a Pro-class iPhone simulator (visual baseline 1206x2622) and export IOS_SIMULATOR_UDID.
# The runner image ships the same device on several iOS runtimes and the simctl JSON does not sort
# them, so always take the oldest one. It is also first in the simctl text list, which the green
# runs used; on a newer runtime both iOS Maestro jobs were too slow for the 10 minute job cap.
set -euo pipefail

if [ -z "${GITHUB_ENV:-}" ]; then
  echo "GITHUB_ENV is not set"
  exit 1
fi

selection="$(
  xcrun simctl list devices available -j | python3 -c '
import json
import re
import sys

preferred = ("iPhone 17 Pro", "iPhone 16 Pro")
payload = json.load(sys.stdin)
runtimes = []
for runtime, devices in payload.get("devices", {}).items():
    match = re.search(r"\.iOS-([0-9-]+)$", runtime)
    if match:
        version = tuple(int(part) for part in match.group(1).split("-"))
        runtimes.append((version, devices))

found = {}
for version, devices in sorted(runtimes, key=lambda entry: entry[0]):
    for device in devices:
        if device.get("isAvailable") is False:
            continue
        name = device.get("name", "")
        if name in preferred and name not in found:
            found[name] = (device["udid"], ".".join(map(str, version)))

for name in preferred:
    if name in found:
        print(name)
        print(*found[name], sep="\n")
        sys.exit(0)

names = ", ".join(preferred)
print(f"No available Pro-class iPhone simulator (need one of: {names})", file=sys.stderr)
sys.exit(1)
'
)"

device_name="$(printf '%s\n' "$selection" | sed -n '1p')"
udid="$(printf '%s\n' "$selection" | sed -n '2p')"
ios_version="$(printf '%s\n' "$selection" | sed -n '3p')"

if [ -z "$udid" ]; then
  echo "Failed to resolve iOS simulator UDID"
  exit 1
fi

echo "IOS_SIMULATOR_UDID=$udid" >>"$GITHUB_ENV"
echo "Selected iOS simulator ${device_name} (iOS ${ios_version}) UDID $udid"
