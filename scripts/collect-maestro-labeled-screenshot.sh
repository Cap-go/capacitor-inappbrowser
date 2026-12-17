#!/usr/bin/env sh

set -eu

label="${1:?screenshot label}"
dest_file="${2:?destination .png path}"

if [ -n "${XDG_STATE_HOME:-}" ]; then
  maestro_tests_root="${XDG_STATE_HOME}/maestro/tests"
else
  maestro_tests_root="${HOME}/.maestro/tests"
fi

latest_dir="$(ls -td "${maestro_tests_root}"/*/ 2>/dev/null | head -n 1)"
latest_dir="${latest_dir%/}"
if [ -z "$latest_dir" ]; then
  echo "No Maestro test output directory under ${maestro_tests_root}"
  exit 1
fi

for candidate in "${latest_dir}/${label}.png" "${latest_dir}"/*"${label}"*.png; do
  if [ -f "$candidate" ]; then
    mkdir -p "$(dirname "$dest_file")"
    cp "$candidate" "$dest_file"
    exit 0
  fi
done

found="$(find "$latest_dir" -type f -name '*.png' 2>/dev/null | sort | tail -n 1)"
if [ -n "$found" ] && [ -f "$found" ]; then
  mkdir -p "$(dirname "$dest_file")"
  cp "$found" "$dest_file"
  exit 0
fi

echo "No Maestro screenshot for label ${label} under ${latest_dir}"
exit 1