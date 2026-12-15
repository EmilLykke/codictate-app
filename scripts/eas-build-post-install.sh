#!/usr/bin/env bash
set -euo pipefail

# EAS runs package.json's `eas-build-post-install` after installing
# dependencies and before its own `expo prebuild`, local builds included. The
# engine binaries live in gitignored vendors/, so the build's fresh snapshot of
# the repo has none: fetch them here, only for the platform being built.
# EAS_BUILD_PLATFORM is set by EAS to "android" or "ios".

cd "$(dirname "$0")/.."

case "${EAS_BUILD_PLATFORM:-}" in
  android) bun run fetch-android ;;
  ios) bun run fetch-ios ;;
  *)
    echo "EAS_BUILD_PLATFORM is '${EAS_BUILD_PLATFORM:-}', expected android or ios." >&2
    exit 1
    ;;
esac
