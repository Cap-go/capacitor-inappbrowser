#!/usr/bin/env sh
# Prints the UDID of the first available iPhone simulator, or fails when there is none.
# Matches the UDID itself: names such as "iPhone SE (3rd generation)" contain parentheses too.
set -eu

devices="$(xcrun simctl list devices available)"
udid="$(printf '%s\n' "$devices" | sed -nE '/^[[:space:]]*iPhone/s/.*\(([0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12})\).*/\1/p' | head -n 1)"
if [ -z "$udid" ]; then
  echo "No available iPhone simulator found" >&2
  exit 1
fi
printf '%s\n' "$udid"
