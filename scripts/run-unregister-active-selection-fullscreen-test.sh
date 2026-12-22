#!/usr/bin/env bash
# Run BrowserFullscreenTests.testUnregisteringNonActiveWebViewPreservesCurrentActiveSelection
# with either the PR checkout plugin sources (default) or origin/main plugin sources.
#
# Usage:
#   ./scripts/run-unregister-active-selection-fullscreen-test.sh [pr|main-plugin] [simulator name]
#
# Environment:
#   DEST   Full xcodebuild destination string (overrides simulator name)
#
# Logs: xctest / Console lines prefixed with [UnregisterActiveSelection]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PLUGIN_DIR="$ROOT/ios/Sources/InAppBrowserPlugin"
TEST_DIR="$ROOT/ios/Tests/InAppBrowserPluginTests"
MODE="${1:-pr}"
SIM_NAME="${2:-}"
SCHEME="CapgoCapacitorInappbrowser"
TEST_TARGET="InappbrowserPluginTests/BrowserFullscreenTests/testUnregisteringNonActiveWebViewPreservesCurrentActiveSelection"
PLUGIN_BACKUP=""
EXCLUDED_TEST_BACKUP=""
EXCLUDED_TEST_FILES=(InAppBrowserPluginTests.swift)

restore_workspace() {
  if [[ -n "$PLUGIN_BACKUP" && -d "$PLUGIN_BACKUP" ]]; then
    rm -rf "$PLUGIN_DIR"
    mkdir -p "$ROOT/ios/Sources"
    cp -a "$PLUGIN_BACKUP" "$PLUGIN_DIR"
    PLUGIN_BACKUP=""
  fi
  if [[ -n "$EXCLUDED_TEST_BACKUP" && -d "$EXCLUDED_TEST_BACKUP" ]]; then
    for file in "${EXCLUDED_TEST_FILES[@]}"; do
      if [[ -f "$EXCLUDED_TEST_BACKUP/$file" ]]; then
        mv "$EXCLUDED_TEST_BACKUP/$file" "$TEST_DIR/$file"
      fi
    done
    rmdir "$EXCLUDED_TEST_BACKUP" 2>/dev/null || rm -rf "$EXCLUDED_TEST_BACKUP"
    EXCLUDED_TEST_BACKUP=""
  fi
}

trap restore_workspace EXIT

resolve_destination() {
  if [[ -n "${DEST:-}" ]]; then
    printf '%s\n' "$DEST"
    return
  fi
  if [[ -n "$SIM_NAME" ]]; then
    printf 'platform=iOS Simulator,name=%s\n' "$SIM_NAME"
    return
  fi
  local first_iphone
  first_iphone="$(
    xcrun simctl list devices available 2>/dev/null |
      awk -F '[()]' '/^[[:space:]]+iPhone/ { gsub(/^[[:space:]]+/, "", $1); print $1; exit }'
  )"
  if [[ -z "$first_iphone" ]]; then
    echo "No available iPhone simulator found. Set DEST or pass a simulator name." >&2
    exit 2
  fi
  printf 'platform=iOS Simulator,name=%s\n' "$first_iphone"
}

run_xcodebuild_test() {
  local destination
  destination="$(resolve_destination)"
  cd "$ROOT"
  echo "=== xcodebuild test (plugin: $MODE, destination: $destination) ==="
  xcodebuild test \
    -scheme "$SCHEME" \
    -destination "$destination" \
    -only-testing:"$TEST_TARGET" \
    CODE_SIGNING_ALLOWED=NO
}

if [[ "$MODE" == "main-plugin" ]]; then
  git -C "$ROOT" fetch origin main
  PLUGIN_BACKUP="$(mktemp -d)/InAppBrowserPlugin"
  cp -a "$PLUGIN_DIR" "$PLUGIN_BACKUP"
  rm -rf "$PLUGIN_DIR"
  git -C "$ROOT" archive origin/main ios/Sources/InAppBrowserPlugin | tar -x -C "$ROOT"
  EXCLUDED_TEST_BACKUP="$(mktemp -d)"
  for file in "${EXCLUDED_TEST_FILES[@]}"; do
    if [[ -f "$TEST_DIR/$file" ]]; then
      mv "$TEST_DIR/$file" "$EXCLUDED_TEST_BACKUP/$file"
    fi
  done
elif [[ "$MODE" == "pr" ]]; then
  :
else
  echo "Unknown mode: $MODE (use pr or main-plugin)" >&2
  exit 2
fi

run_xcodebuild_test