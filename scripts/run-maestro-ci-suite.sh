#!/usr/bin/env sh
# Run every CI Maestro flow for one platform (deep link prevented, then visual regression) in a
# single Maestro invocation on the already booted simulator or emulator.
# Usage: run-maestro-ci-suite.sh <android|ios>

set -eu

MAESTRO_CI_SUITE=1
export MAESTRO_CI_SUITE
exec sh "$(CDPATH= cd -- "$(dirname "$0")" && pwd)/run-maestro-visual-regression.sh" "${1:-}" assert
