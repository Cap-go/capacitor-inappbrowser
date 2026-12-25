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
  echo "[presentation-build] START ${STEP_NAME} at $(date -u +%Y-%m-%dT%H:%M:%SZ)"
}

step_end() {
  END_TS="$(date +%s)"
  DURATION="$((END_TS - STEP_TS))"
  echo "[presentation-build] END ${STEP_NAME} duration=${DURATION}s"
  echo "::endgroup::"
}

step_start "xcodebuild build-for-testing"
cd "$ROOT"
xcodebuild build-for-testing \
  -scheme "$SCHEME" \
  -destination "generic/platform=iOS Simulator" \
  -only-testing:"$TEST_TARGET" \
  -derivedDataPath "$DERIVED_DATA" \
  -clonedSourcePackagesDirPath "$SWIFTPM_CLONES" \
  CODE_SIGNING_ALLOWED=NO \
  COMPILER_INDEX_STORE_ENABLE=NO

XCTESTRUN="$(find "$DERIVED_DATA" -path '*/Build/Products/Capgo*.xctestrun' -type f 2>/dev/null | head -1)"
if [ -z "$XCTESTRUN" ]; then
  echo "No .xctestrun found under $DERIVED_DATA" >&2
  exit 1
fi
printf '%s\n' "$XCTESTRUN" >"$ROOT/build/ios-presentation-xctestrun.txt"
echo "[presentation-build] xctestrun=$XCTESTRUN"
step_end