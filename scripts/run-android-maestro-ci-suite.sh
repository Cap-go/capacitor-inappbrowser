#!/usr/bin/env sh
# Android entry point for scripts/run-android-maestro-with-retry.sh, which runs a script without
# arguments: deep link prevented then visual regression in one Maestro invocation.

set -eu
exec sh "$(CDPATH= cd -- "$(dirname "$0")" && pwd)/run-maestro-ci-suite.sh" android
