#!/usr/bin/env sh

set -eu

label="${1:?screenshot label}"
dest_file="${2:?destination .png path}"

latest_dir="$(find "${HOME}/.maestro/tests" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort | tail -n 1)"
if [ -z "$latest_dir" ]; then
  echo "No Maestro test output directory under ${HOME}/.maestro/tests"
  exit 1
fi

for candidate in "${latest_dir}/${label}.png" "${latest_dir}"/*.png; do
  if [ -f "$candidate" ]; then
    mkdir -p "$(dirname "$dest_file")"
    cp "$candidate" "$dest_file"
    exit 0
  fi
done

echo "No Maestro screenshot for label ${label} under ${latest_dir}"
exit 1