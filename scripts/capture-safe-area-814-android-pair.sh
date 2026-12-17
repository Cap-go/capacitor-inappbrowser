#!/usr/bin/env sh

set -eu

script_dir="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
repo_root="$(CDPATH= cd -- "$script_dir/.." && pwd)"
example_dir="$repo_root/example-app"
output_dir="$repo_root/maestro-artifacts/safe-area-814"
before_png="$output_dir/before-main.png"
after_png="$output_dir/after-head.png"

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

run_maestro_shot() {
  screenshot_path="$1"
  mkdir -p "$output_dir"
  "$maestro_bin" test -e "APP_ID=${app_id}" -e "SCREENSHOT_PATH=${screenshot_path}" "$repo_root/.maestro/safe-area-814-android.yaml"
}

build_install_apk() {
  cd "$repo_root"
  bun run build
  cd "$example_dir"
  bun run build
  bunx cap sync android
  cd "$example_dir/android"
  ./gradlew :app:assembleDebug
  sh "$repo_root/scripts/install-android-apk-with-retry.sh" "$example_dir/android/app/build/outputs/apk/debug/app-debug.apk"
  sh "$repo_root/scripts/start-android-maestro-app.sh" "$app_id" "$app_id/.MainActivity"
}

restore_plugin_files() {
  git -C "$repo_root" checkout HEAD -- $plugin_paths
}

echo "Recording safe area before screenshot from origin/main plugin sources"
git -C "$repo_root" fetch origin main
git -C "$repo_root" checkout origin/main -- $plugin_paths
trap restore_plugin_files EXIT

build_install_apk
run_maestro_shot "$before_png"

restore_plugin_files
trap - EXIT

echo "Recording safe area after screenshot from HEAD plugin sources"
build_install_apk
run_maestro_shot "$after_png"

cp "$before_png" "$repo_root/docs/pr-815/android-safe-area-before-main.png"
cp "$after_png" "$repo_root/docs/pr-815/android-safe-area-after-head.png"