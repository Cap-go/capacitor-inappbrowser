#!/usr/bin/env sh
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TEST_TARGET="InappbrowserPluginTests/PresentationConfirmationSupportTests"
DERIVED_DATA="$ROOT/build/ios-xctest-derived"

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
  IOS_SIMULATOR_UDID="$(sh "$ROOT/scripts/select-ios-simulator.sh")"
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
  XCTESTRUN="$(find "$DERIVED_DATA" -path '*/Build/Products/Capgo*.xctestrun' -type f 2>/dev/null | head -1)"
fi
if [ -n "$XCTESTRUN" ] && [ -f "$XCTESTRUN" ]; then
  XCTESTRUN="$(sh "$ROOT/scripts/host-ios-presentation-tests.sh" "$XCTESTRUN")"
  echo "[presentation-test] using xctestrun=$XCTESTRUN"
  xcodebuild test-without-building \
    -xctestrun "$XCTESTRUN" \
    -destination "$SIMULATOR_DESTINATION" \
    -only-testing:"$TEST_TARGET" \
    -skipPackageUpdates \
    CODE_SIGNING_ALLOWED=NO \
    COMPILER_INDEX_STORE_ENABLE=NO
else
  # The scheme would run the bundle without a host app, where UIKit transitions never finish.
  echo "[presentation-test] no .xctestrun found under $DERIVED_DATA" >&2
  exit 1
fi
step_end