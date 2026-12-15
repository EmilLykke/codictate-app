#!/usr/bin/env bash
set -euo pipefail

# Builds the Play AAB with `eas build --local`, reads it back with bundletool,
# and submits it with `eas submit` as a draft on the track eas.json names.
# docs/android-release.md has the whole flow.

cd "$(dirname "$0")/.."

# Helpers sit above the steps: bash needs a function defined before its call.

# The JDK major version of a java binary. `java -version` prints to stderr, as
# `openjdk version "17.0.20.1" ...` or, before JDK 9, `java version "1.8.0_x"`.
java_major() {
  local version
  version="$("$1" -version 2>&1 | sed -n 's/.* version "\([^"]*\)".*/\1/p' | head -1 || true)"
  version="${version#1.}"
  echo "${version%%[.+-]*}"
}

# One value from the AAB's base manifest. bundletool's --xpath prints only
# attribute values, one match per line, with the manifest's `android` prefix.
dump_manifest() {
  bundletool dump manifest --bundle="$AAB_PATH" --xpath="$1"
}

release_status_phrase() {
  if [[ "$1" == "draft" ]]; then
    echo "a draft"
  else
    echo "releaseStatus $1"
  fi
}

PROFILE="${PROFILE:-production}"
AAB_PATH="build/codictate-$PROFILE.aab"

# EAS copies the working tree when the build STARTS. Refuse a dirty tree up
# front so the AAB is exactly one commit, and refuse to submit if HEAD moved
# during the build.
if [[ -n "$(git status --porcelain)" ]]; then
  echo "Working tree is dirty. Commit first, so the AAB is exactly one commit." >&2
  exit 1
fi
START_SHA="$(git rev-parse HEAD)"
echo "Building from $(git log --oneline -1 HEAD)"

# `version` in app.config.ts becomes the AAB's versionName, the one Play shows.
# eas.json's autoIncrement only touches the versionCode. Pass the version you
# intend to ship as $1 to assert it before the build time is spent.
APP_VERSION="$(bunx expo config --type public --json |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["version"])')"
EXPECTED_VERSION="${1:-}"
if [[ -n "$EXPECTED_VERSION" && "$APP_VERSION" != "$EXPECTED_VERSION" ]]; then
  echo "app.config.ts version is $APP_VERSION, expected $EXPECTED_VERSION. Bump it before building." >&2
  exit 1
fi
echo "Marketing version $APP_VERSION (versionName). The versionCode is EAS's remote counter."

# The track and release status come from eas.json's submit profile, the one
# eas submit reads, so the closed -> production switch stays a single edit there.
# Tab-separated: the closed track's name has spaces. Command substitution, so
# `set -e` stops the script when python3 exits non-zero.
SUBMIT_TARGET="$(python3 -c '
import json, sys
profile = sys.argv[1]
android = json.load(open("eas.json")).get("submit", {}).get(profile, {}).get("android", {})
if "track" not in android or "releaseStatus" not in android:
    sys.exit(f"eas.json has no submit.{profile}.android track and releaseStatus.")
print(android["track"], android["releaseStatus"], sep="\t")
' "$PROFILE")"
IFS=$'\t' read -r TRACK RELEASE_STATUS <<<"$SUBMIT_TARGET"

mkdir -p build
rm -f "$AAB_PATH"

# Preflight: both problems would otherwise surface deep into a long build.
# Gradle runs on the JDK in JAVA_HOME when it is set, else on `java` from the
# PATH; React Native's CMake configure fails on JDK 24+, so only 17 is accepted.
if ! command -v bundletool >/dev/null; then
  echo "bundletool is not on the PATH. Install it once (brew install bundletool); the script reads the AAB back with it." >&2
  exit 1
fi
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if ! command -v "$JAVA_BIN" >/dev/null; then
  echo "No java at $JAVA_BIN. Install JDK 17 and point JAVA_HOME at it." >&2
  exit 1
fi
JAVA_MAJOR="$(java_major "$JAVA_BIN")"
if [[ "$JAVA_MAJOR" != "17" ]]; then
  echo "$JAVA_BIN is JDK ${JAVA_MAJOR:-unknown}, not 17. Point JAVA_HOME at JDK 17 (newer JDKs fail the native build)." >&2
  exit 1
fi
if [[ -z "${ANDROID_HOME:-}" ]]; then
  echo "ANDROID_HOME is not set. Point it at the Android SDK (\$HOME/Library/Android/sdk)." >&2
  exit 1
fi

# The engine libraries are fetched inside the build by the
# `eas-build-post-install` hook (scripts/eas-build-post-install.sh), and EAS
# runs its own prebuild, since android/ is gitignored and never in the copy.
# The keyboard stays attached: if EAS ever holds no upload keystore it asks
# "Generate a new Android Keystore?", answered by hand.
bunx eas build \
  --profile "$PROFILE" \
  --platform android \
  --local \
  --output "$AAB_PATH"

if [[ "$(git rev-parse HEAD)" != "$START_SHA" ]]; then
  echo "HEAD moved during the build. $AAB_PATH is a stale snapshot; re-run to rebuild from the new commit." >&2
  exit 1
fi

if [[ ! -f "$AAB_PATH" ]]; then
  echo "Build produced no AAB at $AAB_PATH. Build failed; nothing submitted." >&2
  exit 1
fi

AAB_VERSION="$(dump_manifest '/manifest/@android:versionName')"
VERSION_CODE="$(dump_manifest '/manifest/@android:versionCode')"
TARGET_SDK="$(dump_manifest '/manifest/uses-sdk/@android:targetSdkVersion')"

# Read from the AAB rather than trusting the config.
if [[ "$AAB_VERSION" != "$APP_VERSION" ]]; then
  echo "AAB says versionName $AAB_VERSION but app.config.ts says $APP_VERSION. Rebuild." >&2
  exit 1
fi
echo "targetSdkVersion $TARGET_SDK (Play requires 36 for new apps and updates since 2026-08-31)."

# app.config.ts blocks these, and expo-audio's mediaPlayback service is off. One
# here means a library or plugin re-added it; refuse before Play's review asks
# for a declaration the app cannot back.
PERMISSIONS="$(dump_manifest '/manifest/uses-permission/@android:name | /manifest/uses-permission-sdk-23/@android:name')"
echo "Permissions in the AAB:"
while read -r permission; do echo "  $permission"; done <<<"$PERMISSIONS"
if grep -qE '^android\.permission\.(SYSTEM_ALERT_WINDOW|READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|FOREGROUND_SERVICE_MEDIA_PLAYBACK|READ_MEDIA_.*)$' <<<"$PERMISSIONS"; then
  echo "AAB declares a permission the app does not use (see blockedPermissions in app.config.ts). Find what added it before submitting." >&2
  exit 1
fi

# Every engine must be in the bundle in both CPU variants, each with its JNI
# wrapper, for arm64-v8a only (ADR-0006): a missing one is a fetch that did not
# run (a phone without dotprod would have no engine), another ABI would reach
# phones it cannot serve.
NATIVE_LIBS="$(unzip -Z1 "$AAB_PATH" 'base/lib/*' 2>/dev/null || true)"
REQUIRED_LIBS=(libonnxruntime)
for engine in crispasr parakeet llama; do
  for variant in "" _v80; do
    REQUIRED_LIBS+=("libcodictate_${engine}${variant}" "libcodictate_${engine}${variant}_jni")
  done
done
for lib in "${REQUIRED_LIBS[@]}"; do
  if ! grep -q "^base/lib/arm64-v8a/$lib\.so$" <<<"$NATIVE_LIBS"; then
    echo "AAB has no base/lib/arm64-v8a/$lib.so. The engine fetch did not reach the build." >&2
    exit 1
  fi
done
OTHER_ABIS="$(grep -v '^base/lib/arm64-v8a/' <<<"$NATIVE_LIBS" | cut -d/ -f3 | sort -u || true)"
if [[ -n "$OTHER_ABIS" ]]; then
  echo "AAB carries libraries for $OTHER_ABIS besides arm64-v8a. Check buildArchs in app.config.ts." >&2
  exit 1
fi

# NO_SUBMIT=1 stops here with a checked AAB: for the first upload, which goes
# into Play Console by hand, and for a build to look at before it goes anywhere.
if [[ -n "${NO_SUBMIT:-}" ]]; then
  echo "NO_SUBMIT set: $AAB_PATH is versionName $AAB_VERSION versionCode $VERSION_CODE (commit $START_SHA). Nothing submitted."
  exit 0
fi

echo "Submitting versionName $AAB_VERSION versionCode $VERSION_CODE (commit $START_SHA) to track $TRACK as $(release_status_phrase "$RELEASE_STATUS")"

bunx eas submit \
  --platform android \
  --profile "$PROFILE" \
  --path "$AAB_PATH"

echo
echo "Next, in Play Console: open the \"$TRACK\" track of Codictate,"
echo "find the release with versionCode $VERSION_CODE, add release notes, then send it"
echo "for review. See docs/android-release.md."
