#!/usr/bin/env sh

set -eu

script_dir="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
repo_root="$(CDPATH= cd -- "$script_dir/.." && pwd)"
example_dir="$repo_root/example-app"
head_apk="/tmp/safe-area-814-head-debug.apk"
before_png="$repo_root/maestro-artifacts/safe-area-814/before-main.png"

plugin_paths="
android/src/main/java/ee/forgr/capacitor_inappbrowser/SafeAreaInsetsSupport.java
android/src/main/java/ee/forgr/capacitor_inappbrowser/WebViewDialog.java
ios/Sources/InAppBrowserPlugin/WKWebViewController.swift
"

maestro_bin="${HOME}/.maestro/bin/maestro"
app_id="${APP_ID:-app.capgo.inappbrowser}"

if [ ! -x "$maestro_bin" ]; then
  maestro_bin="$(command -v maestro || true)"
fi

if [ -z "$maestro_bin" ] || [ ! -x "$maestro_bin" ]; then
  echo "Maestro CLI is not available"
  exit 1
fi

apk_path="$example_dir/android/app/build/outputs/apk/debug/app-debug.apk"
if [ ! -f "$apk_path" ]; then
  echo "Expected HEAD example APK at $apk_path"
  exit 1
fi

cp "$apk_path" "$head_apk"

restore_plugin_files() {
  git -C "$repo_root" checkout HEAD -- $plugin_paths
}

echo "Recording safe area before screenshot from origin/main plugin sources"
if ! git -C "$repo_root" diff --quiet -- $plugin_paths && ! git -C "$repo_root" diff --cached --quiet -- $plugin_paths; then
  echo "Refusing to overwrite local plugin edits in: $plugin_paths"
  exit 1
fi

git -C "$repo_root" fetch origin main
git -C "$repo_root" checkout origin/main -- $plugin_paths
trap restore_plugin_files EXIT

cd "$repo_root"
bun run build
cd "$example_dir"
bun install --ignore-scripts
bunx cap sync android
cd android
./gradlew :app:assembleDebug
apk_path="$example_dir/android/app/build/outputs/apk/debug/app-debug.apk"

mkdir -p "$(dirname "$before_png")"
adb uninstall "$app_id" >/dev/null 2>&1 || true
sh "$repo_root/scripts/install-android-apk-with-retry.sh" "$apk_path"
sh "$repo_root/scripts/start-android-maestro-app.sh" "$app_id" "$app_id/.MainActivity"
"$maestro_bin" test -e "APP_ID=${app_id}" -e "SCREENSHOT_PATH=${before_png}" "$repo_root/.maestro/safe-area-814-android.yaml"

restore_plugin_files
trap - EXIT

adb uninstall "$app_id" >/dev/null 2>&1 || true
sh "$repo_root/scripts/install-android-apk-with-retry.sh" "$head_apk"
sh "$repo_root/scripts/start-android-maestro-app.sh" "$app_id" "$app_id/.MainActivity"