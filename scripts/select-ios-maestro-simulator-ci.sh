#!/usr/bin/env bash
# Pick an available iPhone simulator and export IOS_SIMULATOR_UDID to GITHUB_ENV.
set -euo pipefail

if [ -z "${GITHUB_ENV:-}" ]; then
  echo "GITHUB_ENV is not set"
  exit 1
fi

udid="$(
  xcrun simctl list devices available | awk -F '[()]' '
    $0 ~ /iPhone SE \(3rd generation)/ { se = $2 }
    $0 ~ /iPhone 16 \(/ && $0 !~ /Pro|Plus|e/ { if (i16 == "") i16 = $2 }
    $0 ~ /iPhone/ && any == "" { any = $2 }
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