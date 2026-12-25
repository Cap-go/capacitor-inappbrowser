#!/usr/bin/env bash
# Run BrowserFullscreenTests active selection tests via xcodebuild on an iOS Simulator.
#
# Usage:
#   ./scripts/run-unregister-active-selection-fullscreen-test.sh [pr|main-plugin] [simulator]
#
# Arguments:
#   pr|main-plugin   Plugin sources (default: pr)
#   simulator        One of:
#                    - DEST=id=<udid> or a full xcodebuild destination string (via DEST env)
#                    - A device type name such as "iPhone Duo" (creates a new simulator)
#                    - Omitted: first available iPhone simulator
#
# Environment:
#   DEST   Full destination, or id=<udid> only
#
# Example app QA (multi-open harness, separate from this script):
#   bun run build
#   cd example-app && bun install --ignore-scripts && bun run build && bunx cap sync ios
#
# Logs: lines prefixed with [UnregisterActiveSelection]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PLUGIN_DIR="$ROOT/ios/Sources/InAppBrowserPlugin"
TEST_DIR="$ROOT/ios/Tests/InAppBrowserPluginTests"
MODE="${1:-pr}"
SIM_ARG="${2:-}"
SCHEME="CapgoCapacitorInappbrowser"
TEST_FILTER="InappbrowserPluginTests/BrowserFullscreenTests/testUnregisteringNonActiveWebViewPreservesCurrentActiveSelection"
TEST_FILTER_SECOND="InappbrowserPluginTests/BrowserFullscreenTests/testRefusedImmediateOpenPreservesActiveSurvivingBrowser"
TEST_FILTER_THIRD="InappbrowserPluginTests/BrowserFullscreenTests/testClosingInactiveWebViewPreservesSelectionThatDiffersFromRegistrationOrder"
PLUGIN_BACKUP=""
EXCLUDED_TEST_BACKUP=""
EXCLUDED_TEST_FILES=(
  InAppBrowserPluginTests.swift
  PresentationConfirmationSupportTests.swift
)
CREATED_SIM_UDID=""
RESOLVED_DESTINATION=""

restore_workspace() {
  if [[ -n "$CREATED_SIM_UDID" ]]; then
    xcrun simctl shutdown "$CREATED_SIM_UDID" 2>/dev/null || true
    xcrun simctl delete "$CREATED_SIM_UDID" 2>/dev/null || true
    CREATED_SIM_UDID=""
  fi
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
    rm -rf "$EXCLUDED_TEST_BACKUP"
    EXCLUDED_TEST_BACKUP=""
  fi
}

trap restore_workspace EXIT

list_device_type_names() {
  xcrun simctl list devicetypes | sed -E 's/^[[:space:]]+(.+) \([^)]+\)$/\1/'
}

latest_ios_runtime_identifier() {
  xcrun simctl list runtimes available | awk '/iOS/ {
    for (i = 1; i <= NF; i++) {
      if ($i ~ /^com\.apple\.CoreSimulator\.SimRuntime\.iOS-/) {
        identifier=$i
      }
    }
  } END { print identifier }'
}

existing_simulator_udid_for_name() {
  local name="$1"
  xcrun simctl list devices available | grep -F "${name} (" | head -1 | sed -E 's/.*\(([0-9A-F-]{36})\).*/\1/'
}

device_type_identifier_for_name() {
  local name="$1"
  local line
  line="$(xcrun simctl list devicetypes | grep -F "${name} (" | head -1 || true)"
  if [[ -z "$line" ]]; then
    line="$(xcrun simctl list devicetypes | grep -F "$name" | head -1 || true)"
  fi
  if [[ -z "$line" ]]; then
    return 1
  fi
  sed -E 's/.*\(([^)]+)\)[[:space:]]*$/\1/' <<< "$line"
}

resolve_destination() {
  local dest_override="${DEST:-}"
  if [[ -z "$dest_override" && -n "$SIM_ARG" && ( "$SIM_ARG" == id=* || "$SIM_ARG" == platform=* ) ]]; then
    dest_override="$SIM_ARG"
  fi
  if [[ -n "$dest_override" ]]; then
    if [[ "$dest_override" == id=* ]]; then
      local udid="${dest_override#id=}"
      udid="${udid%"${udid##*[![:space:]]}"}"
      RESOLVED_DESTINATION="platform=iOS Simulator,id=${udid}"
      return 0
    fi
    RESOLVED_DESTINATION="$dest_override"
    return 0
  fi

  if [[ -n "$SIM_ARG" ]]; then
    local devicetype runtime udid sim_name existing_udid
    existing_udid="$(existing_simulator_udid_for_name "$SIM_ARG" || true)"
    if [[ -n "$existing_udid" ]]; then
      xcrun simctl boot "$existing_udid" 2>/dev/null || true
      RESOLVED_DESTINATION="platform=iOS Simulator,id=${existing_udid}"
      return 0
    fi
    if ! devicetype="$(device_type_identifier_for_name "$SIM_ARG")"; then
      echo "No booted or available simulator named '$SIM_ARG' and no matching device type." >&2
      echo "Available device types from xcrun simctl list devicetypes:" >&2
      list_device_type_names | sed 's/^/  /' >&2
      exit 2
    fi
    runtime="$(latest_ios_runtime_identifier)"
    if [[ -z "$runtime" ]]; then
      echo "No available iOS simulator runtime from xcrun simctl list runtimes." >&2
      exit 2
    fi
    sim_name="capgo-iab-$(echo "$SIM_ARG" | tr ' ' '-' | tr '[:upper:]' '[:lower:]')-$$"
    udid="$(xcrun simctl create "$sim_name" "$devicetype" "$runtime")"
    CREATED_SIM_UDID="$udid"
    xcrun simctl boot "$udid" 2>/dev/null || true
    echo "Created simulator $sim_name ($udid) for device type $SIM_ARG" >&2
    RESOLVED_DESTINATION="platform=iOS Simulator,id=${udid}"
    return 0
  fi

  local udid
  udid="$(
    xcrun simctl list devices available | awk -F '[()]' '/^[[:space:]]+iPhone/ {
      gsub(/^[[:space:]]+|[[:space:]]+$/, "", $2)
      print $2
      exit
    }'
  )"
  if [[ -z "$udid" ]]; then
    echo "No available iPhone simulator. Pass DEST=id=<udid> or a device type name." >&2
    exit 2
  fi
  RESOLVED_DESTINATION="platform=iOS Simulator,id=${udid}"
}

run_xcodebuild_test() {
  local swift_flags
  resolve_destination
  swift_flags=""
  if [[ "$MODE" == "main-plugin" ]]; then
    swift_flags="-D CAPGO_MAIN_PLUGIN_COMPARE"
  fi
  cd "$ROOT"
  echo "=== xcodebuild test (mode=$MODE, destination=$RESOLVED_DESTINATION) ==="
  if [[ -n "$swift_flags" ]]; then
    xcodebuild test \
      -scheme "$SCHEME" \
      -destination "$RESOLVED_DESTINATION" \
      -only-testing:"$TEST_FILTER" \
      -only-testing:"$TEST_FILTER_SECOND" \
      -only-testing:"$TEST_FILTER_THIRD" \
      CODE_SIGNING_ALLOWED=NO \
      "OTHER_SWIFT_FLAGS=\$(inherited) ${swift_flags}"
  else
    xcodebuild test \
      -scheme "$SCHEME" \
      -destination "$RESOLVED_DESTINATION" \
      -only-testing:"$TEST_FILTER" \
      -only-testing:"$TEST_FILTER_SECOND" \
      -only-testing:"$TEST_FILTER_THIRD" \
      CODE_SIGNING_ALLOWED=NO
  fi
}

if [[ "$MODE" == "main-plugin" ]]; then
  git -C "$ROOT" fetch origin main
  plugin_backup_staging="$(mktemp -d)"
  cp -a "$PLUGIN_DIR" "$plugin_backup_staging/InAppBrowserPlugin"
  PLUGIN_BACKUP="$plugin_backup_staging/InAppBrowserPlugin"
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