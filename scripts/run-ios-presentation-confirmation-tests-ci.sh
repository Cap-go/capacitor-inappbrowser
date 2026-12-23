#!/usr/bin/env sh
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SCHEME="CapgoCapacitorInappbrowser"
TEST_TARGET="InappbrowserPluginTests/PresentationConfirmationSupportTests"
DERIVED_DATA="$ROOT/build/ios-xctest-derived"

IOS_SIMULATOR_UDID="${IOS_SIMULATOR_UDID:-$(
  xcrun simctl list devices available | awk -F '[()]' '/iPhone/ { print $2; exit }'
)}"

if [ -z "$IOS_SIMULATOR_UDID" ]; then
  echo "No available iPhone simulator found" >&2
  exit 1
fi

xcrun simctl boot "$IOS_SIMULATOR_UDID" 2>/dev/null || true

cd "$ROOT"
xcodebuild test \
  -scheme "$SCHEME" \
  -destination "platform=iOS Simulator,id=${IOS_SIMULATOR_UDID}" \
  -only-testing:"$TEST_TARGET" \
  -derivedDataPath "$DERIVED_DATA" \
  CODE_SIGNING_ALLOWED=NO