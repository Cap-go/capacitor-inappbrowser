#!/usr/bin/env bash
# Pick an available iPhone simulator and export IOS_SIMULATOR_UDID to GITHUB_ENV.
set -euo pipefail

if [ -z "${GITHUB_ENV:-}" ]; then
  echo "GITHUB_ENV is not set"
  exit 1
fi

udid="$(
  xcrun simctl list devices available | awk '
    function device_uuid(line) {
      if (match(line, /[0-9A-F]{8}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{12}/)) {
        return substr(line, RSTART, RLENGTH)
      }
      return ""
    }
    /iPhone SE \(3rd generation\)/ {
      u = device_uuid($0)
      if (u != "") se = u
    }
    /iPhone 16 \(/ && $0 !~ /Pro|Plus/ {
      u = device_uuid($0)
      if (u != "" && i16 == "") i16 = u
    }
    /iPhone/ {
      u = device_uuid($0)
      if (u != "" && any == "") any = u
    }
    END {
      if (se != "") { print se; exit }
      if (i16 != "") { print i16; exit }
      if (any != "") { print any; exit }
      exit 1
    }
  '
)"

if [ -z "$udid" ]; then
  echo "No available iPhone simulator found"
  exit 1
fi

echo "IOS_SIMULATOR_UDID=$udid" >>"$GITHUB_ENV"
echo "Selected iOS simulator UDID $udid"
