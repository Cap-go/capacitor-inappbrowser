#!/usr/bin/env bash
# Run BrowserFullscreenTests.testUnregisteringNonActiveWebViewPreservesCurrentActiveSelection
# with either the PR checkout plugin sources (default) or origin/main plugin sources.
#
# Usage:
#   ./scripts/run-unregister-active-selection-fullscreen-test.sh          # PR plugin sources
#   ./scripts/run-unregister-active-selection-fullscreen-test.sh pr
#   ./scripts/run-unregister-active-selection-fullscreen-test.sh main-plugin
#
# Logs: Console.app / xctest output lines prefixed with [UnregisterActiveSelection]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PLUGIN_DIR="$ROOT/ios/Sources/InAppBrowserPlugin"
MODE="${1:-pr}"
FILTER="BrowserFullscreenTests.testUnregisteringNonActiveWebViewPreservesCurrentActiveSelection"
BACKUP_DIR=""

restore_plugin_sources() {
  if [[ -n "$BACKUP_DIR" && -d "$BACKUP_DIR" ]]; then
    rm -rf "$PLUGIN_DIR"
    mv "$BACKUP_DIR" "$PLUGIN_DIR"
    BACKUP_DIR=""
  fi
}

trap restore_plugin_sources EXIT

run_swift_test() {
  cd "$ROOT"
  echo "=== swift test --filter '$FILTER' (plugin sources: $MODE) ==="
  swift test --filter "$FILTER"
}

if [[ "$MODE" == "main-plugin" ]]; then
  git -C "$ROOT" fetch origin main
  BACKUP_DIR="$(mktemp -d)"
  cp -R "$PLUGIN_DIR" "$BACKUP_DIR"
  rm -rf "$PLUGIN_DIR"
  git -C "$ROOT" archive origin/main ios/Sources/InAppBrowserPlugin | tar -x -C "$ROOT"
elif [[ "$MODE" == "pr" ]]; then
  :
else
  echo "Unknown mode: $MODE (use pr or main-plugin)" >&2
  exit 2
fi

run_swift_test