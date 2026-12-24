#!/usr/bin/env sh
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SCHEME="CapgoCapacitorInappbrowser"
TEST_TARGET="InappbrowserPluginTests/PresentationConfirmationSupportTests"
DERIVED_DATA="$ROOT/build/ios-xctest-derived"
SWIFTPM_CLONES="$ROOT/build/swiftpm-clones-presentation"

step_start() {
  STEP_NAME="$1"
  STEP_TS="$(date +%s)"
  echo "::group::${STEP_NAME}"
  echo "[presentation-test] START ${STEP_NAME} at $(date -u +%Y-%m-%dT%H:%M:%SZ)"
}

step_end() {
  END_TS="$(date +%s)"
  DURATION="$((END_TS - STEP_TS))"
  echo "[presentation-test] END ${STEP_NAME} duration=${DURATION}s"
  echo "::endgroup::"
}

if [ "${IOS_PRESENTATION_TESTS_SKIP_BUILD:-0}" != "1" ]; then
  sh "$ROOT/scripts/build-ios-presentation-tests-for-ci.sh"
fi

step_start "resolve iOS Simulator destination"
SIMULATOR_DESTINATION="${IOS_SIMULATOR_DESTINATION:-}"
if [ -z "$SIMULATOR_DESTINATION" ]; then
  IOS_SIMULATOR_UDID="$(xcrun simctl list devices available | awk -F '[()]' '/iPhone/ { print $2; exit }')"
  if [ -z "$IOS_SIMULATOR_UDID" ]; then
    echo "No available iPhone simulator found" >&2
    exit 1
  fi
  SIMULATOR_DESTINATION="platform=iOS Simulator,id=${IOS_SIMULATOR_UDID}"
fi
step_end

step_start "boot simulator"
case "$SIMULATOR_DESTINATION" in
  *id=*)
    IOS_SIMULATOR_UDID="${SIMULATOR_DESTINATION#*id=}"
    ;;
esac
if [ -n "${IOS_SIMULATOR_UDID:-}" ]; then
  xcrun simctl boot "$IOS_SIMULATOR_UDID" 2>/dev/null || true
fi
step_end

step_start "xcodebuild test-without-building"
cd "$ROOT"
XCTESTRUN=""
if [ -f "$ROOT/build/ios-presentation-xctestrun.txt" ]; then
  XCTESTRUN="$(tr -d '\r\n' <"$ROOT/build/ios-presentation-xctestrun.txt")"
fi
if [ -z "$XCTESTRUN" ] || [ ! -f "$XCTESTRUN" ]; then
  XCTESTRUN="$(find "$DERIVED_DATA" -path '*/Build/Products/*.xctestrun' -type f 2>/dev/null | head -1)"
fi
if [ -n "$XCTESTRUN" ] && [ -f "$XCTESTRUN" ]; then
  echo "[presentation-test] using xctestrun=$XCTESTRUN"
  xcodebuild test-without-building \
    -xctestrun "$XCTESTRUN" \
    -destination "$SIMULATOR_DESTINATION" \
    -only-testing:"$TEST_TARGET" \
    -skipPackageUpdates \
    CODE_SIGNING_ALLOWED=NO \
    COMPILER_INDEX_STORE_ENABLE=NO
else
  echo "[presentation-test] no xctestrun; falling back to scheme" >&2
  xcodebuild test-without-building \
    -scheme "$SCHEME" \
    -destination "$SIMULATOR_DESTINATION" \
    -only-testing:"$TEST_TARGET" \
    -derivedDataPath "$DERIVED_DATA" \
    -clonedSourcePackagesDirPath "$SWIFTPM_CLONES" \
    -skipPackageUpdates \
    CODE_SIGNING_ALLOWED=NO \
    COMPILER_INDEX_STORE_ENABLE=NO
fi
step_end