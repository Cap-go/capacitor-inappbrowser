#!/usr/bin/env bash
# Pick an available iPhone simulator and export IOS_SIMULATOR_UDID to GITHUB_ENV.
# Matches main CI: first available iPhone in `simctl list` order (visual baseline is Pro-class).
set -euo pipefail

if [ -z "${GITHUB_ENV:-}" ]; then
  echo "GITHUB_ENV is not set"
  exit 1
fi

selection="$(
  xcrun simctl list devices available | awk -F '[()]' '
    /iPhone/ {
      name = $1
      sub(/^[[:space:]]+/, "", name)
      print name
      print $2
      exit
    }
  '
)"

device_name="$(printf '%s\n' "$selection" | sed -n '1p')"
udid="$(printf '%s\n' "$selection" | sed -n '2p')"

if [ -z "$udid" ]; then
  echo "No available iPhone simulator found"
  exit 1
fi

echo "IOS_SIMULATOR_UDID=$udid" >>"$GITHUB_ENV"
echo "Selected iOS simulator ${device_name} UDID $udid"