#!/usr/bin/env sh

set -eu

plugin_mode="${1:-head}"
screenshot_path="${2:?screenshot path required}"
script_dir="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
repo_root="$(CDPATH= cd -- "$script_dir/.." && pwd)"
example_dir="$repo_root/example-app"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$HOME/.bun/bin:$HOME/.maestro/bin:$PATH"

plugin_paths="
android/src/main/java/ee/forgr/capacitor_inappbrowser/SafeAreaInsetsSupport.java
android/src/main/java/ee/forgr/capacitor_inappbrowser/WebViewDialog.java
ios/Sources/InAppBrowserPlugin/WKWebViewController.swift
"

restore_plugin_files() {
  git -C "$repo_root" checkout HEAD -- $plugin_paths
}

if [ "$plugin_mode" = "main" ]; then
  git -C "$repo_root" checkout origin/main -- $plugin_paths
  trap restore_plugin_files EXIT
fi

cd "$repo_root"
bun run build

cd "$example_dir"
bun install
bun run build
bunx cap sync android

cd "$example_dir/android"
./gradlew :app:assembleDebug

adb wait-for-device
sh "$script_dir/wait-android-system-ready.sh"

adb install -r "$example_dir/android/app/build/outputs/apk/debug/app-debug.apk"

APP_ID=app.capgo.inappbrowser SCREENSHOT_PATH="$screenshot_path" \
  maestro test "$repo_root/.maestro/safe-area-814-android.yaml"