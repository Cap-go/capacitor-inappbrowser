#!/usr/bin/env sh

set -eu

label="${1:?screenshot label}"
dest_file="${2:?destination .png path}"

if [ -n "${MAESTRO_TEST_OUTPUT_DIR:-}" ]; then
  search_root="${MAESTRO_TEST_OUTPUT_DIR}"
elif [ -n "${3:-}" ]; then
  search_root="$3"
else
  if [ -n "${XDG_STATE_HOME:-}" ]; then
    maestro_tests_root="${XDG_STATE_HOME}/maestro/tests"
  else
    maestro_tests_root="${HOME}/.maestro/tests"
  fi

  search_root="$(ls -td "${maestro_tests_root}"/*/ 2>/dev/null | head -n 1)"
  search_root="${search_root%/}"
  if [ -z "$search_root" ]; then
    echo "No Maestro test output directory under ${maestro_tests_root}"
    exit 1
  fi
fi

if [ ! -d "$search_root" ]; then
  echo "Maestro test output directory does not exist: ${search_root}"
  exit 1
fi

found="$(find "$search_root" -type f -name "${label}.png" 2>/dev/null | head -n 1)"
if [ -z "$found" ]; then
  found="$(find "$search_root" -type f -name "*${label}*.png" 2>/dev/null | head -n 1)"
fi

if [ -z "$found" ] || [ ! -f "$found" ]; then
  echo "No Maestro screenshot for label ${label} under ${search_root}"
  exit 1
fi

mkdir -p "$(dirname "$dest_file")"
cp "$found" "$dest_file"