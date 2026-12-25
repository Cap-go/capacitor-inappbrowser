#!/usr/bin/env sh
# Rewrites an iOS Simulator .xctestrun so its test bundle runs inside PresentationTestHost.app.
#
# SwiftPM test bundles run in the bare `xctest` agent, which has no window scene, so UIKit never
# finishes a modal transition there. Prints the path of the rewritten .xctestrun on stdout.
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
XCTESTRUN="${1:?path to .xctestrun}"
HOST_SOURCES="$ROOT/ios/Tests/PresentationTestHost"
HOST_BUNDLE_ID="app.capgo.inappbrowser.presentation-test-host"
CONFIGURATION="Debug-iphonesimulator"
PRODUCTS="$(cd "$(dirname "$XCTESTRUN")" && pwd)"
HOST_APP="$PRODUCTS/$CONFIGURATION/PresentationTestHost.app"
HOSTED_XCTESTRUN="$PRODUCTS/PresentationTestHost.xctestrun"
TARGET="TestConfigurations.0.TestTargets.0"
INJECT="__PLATFORMS__/iPhoneSimulator.platform/Developer/usr/lib/libXCTestBundleInject.dylib"

rm -rf "$HOST_APP" "$HOSTED_XCTESTRUN"
mkdir -p "$HOST_APP/PlugIns"
cp "$HOST_SOURCES/Info.plist" "$HOST_APP/Info.plist"
xcrun --sdk iphonesimulator swiftc \
  -target "$(uname -m)-apple-ios16.0-simulator" \
  "$HOST_SOURCES/main.swift" \
  -o "$HOST_APP/PresentationTestHost" >&2
cp -R "$PRODUCTS/$CONFIGURATION/InappbrowserPluginTests.xctest" "$HOST_APP/PlugIns/"
codesign --force --sign - "$HOST_APP/PlugIns/InappbrowserPluginTests.xctest" >&2
codesign --force --sign - "$HOST_APP" >&2

cp "$XCTESTRUN" "$HOSTED_XCTESTRUN"
inserted="$(plutil -extract "$TARGET.TestingEnvironmentVariables.DYLD_INSERT_LIBRARIES" raw -o - "$HOSTED_XCTESTRUN" 2>/dev/null || true)"
plutil -replace "$TARGET.TestingEnvironmentVariables.DYLD_INSERT_LIBRARIES" -string "$INJECT${inserted:+:$inserted}" "$HOSTED_XCTESTRUN"
plutil -replace "$TARGET.TestHostPath" -string "__TESTROOT__/$CONFIGURATION/PresentationTestHost.app" "$HOSTED_XCTESTRUN"
plutil -replace "$TARGET.TestHostBundleIdentifier" -string "$HOST_BUNDLE_ID" "$HOSTED_XCTESTRUN"
plutil -replace "$TARGET.TestBundlePath" -string "__TESTHOST__/PlugIns/InappbrowserPluginTests.xctest" "$HOSTED_XCTESTRUN"
plutil -replace "$TARGET.IsAppHostedTestBundle" -bool true "$HOSTED_XCTESTRUN"

printf '%s\n' "$HOSTED_XCTESTRUN"
