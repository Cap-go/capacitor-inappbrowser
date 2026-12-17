#!/usr/bin/env sh

set -eu

script_dir="$(CDPATH= cd -- "$(dirname "$0")" && pwd)"
repo_root="$(CDPATH= cd -- "$script_dir/.." && pwd)"
example_dir="$repo_root/example-app"
head_apk="/tmp/safe-area-814-head-debug.apk"
before_png_dir="$repo_root/maestro-artifacts/safe-area-814"
before_png_file="$before_png_dir/before-main.png"
before_png_maestro="maestro-artifacts/safe-area-814/before-main"
backup_dir="/tmp/safe-area-814-main-plugin-backup"

android_repo_java_paths="
android/src/main/java/ee/forgr/capacitor_inappbrowser/SafeAreaInsetsSupport.java
android/src/main/java/ee/forgr/capacitor_inappbrowser/WebViewDialog.java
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

find_consumed_plugin_android_dir() {
  find "$example_dir/node_modules" -path '*/@capgo/capacitor-inappbrowser/android' -type d 2>/dev/null | head -n 1
}

restore_plugin_files() {
  if [ ! -d "$backup_dir" ]; then
    return 0
  fi
  consumed_android="$(find_consumed_plugin_android_dir)"
  for relative_path in $android_repo_java_paths; do
    backup="$backup_dir/$(echo "$relative_path" | tr '/' '_')"
    if [ ! -f "$backup" ]; then
      continue
    fi
    repo_target="$repo_root/$relative_path"
    consumed_target=""
    if [ -n "$consumed_android" ]; then
      consumed_target="$consumed_android/${relative_path#android/}"
    fi
    cp "$backup" "$repo_target"
    if [ -n "$consumed_target" ] && [ "$repo_target" != "$consumed_target" ] && ! [ "$repo_target" -ef "$consumed_target" ]; then
      cp "$backup" "$consumed_target"
    fi
  done
  rm -rf "$backup_dir"
}

apply_origin_main_android_sources() {
  git -C "$repo_root" fetch origin main

  consumed_android="$(find_consumed_plugin_android_dir)"
  if [ -z "$consumed_android" ]; then
    echo "Could not locate consumed @capgo/capacitor-inappbrowser/android directory"
    exit 1
  fi

  rm -rf "$backup_dir"
  mkdir -p "$backup_dir"

  for relative_path in $android_repo_java_paths; do
    backup="$backup_dir/$(echo "$relative_path" | tr '/' '_')"
    repo_target="$repo_root/$relative_path"
    consumed_target="$consumed_android/${relative_path#android/}"

    cp "$repo_target" "$backup"
    git -C "$repo_root" show "origin/main:$relative_path" >"$repo_target"
    if [ "$repo_target" != "$consumed_target" ] && ! [ "$repo_target" -ef "$consumed_target" ]; then
      cp "$repo_target" "$consumed_target"
    fi
  done
}

echo "Recording safe area before screenshot from origin/main Android plugin sources"
if ! git -C "$repo_root" diff --quiet -- $android_repo_java_paths \
  && ! git -C "$repo_root" diff --cached --quiet -- $android_repo_java_paths; then
  echo "Refusing to overwrite local plugin edits in: $android_repo_java_paths"
  exit 1
fi

apply_origin_main_android_sources
trap restore_plugin_files EXIT

cd "$example_dir/android"
./gradlew :app:assembleDebug

mkdir -p "$before_png_dir"
adb uninstall "$app_id" >/dev/null 2>&1 || true
sh "$repo_root/scripts/install-android-apk-with-retry.sh" "$apk_path"
sh "$repo_root/scripts/start-android-maestro-app.sh" "$app_id" "$app_id/.MainActivity"
cd "$repo_root"
"$maestro_bin" test -e "APP_ID=${app_id}" -e "SCREENSHOT_PATH=${before_png_maestro}" "$repo_root/.maestro/safe-area-814-android.yaml"
if [ ! -f "$before_png_file" ]; then
  echo "Expected Maestro screenshot at $before_png_file"
  exit 1
fi

restore_plugin_files
trap - EXIT

adb uninstall "$app_id" >/dev/null 2>&1 || true
sh "$repo_root/scripts/install-android-apk-with-retry.sh" "$head_apk"
sh "$repo_root/scripts/start-android-maestro-app.sh" "$app_id" "$app_id/.MainActivity"