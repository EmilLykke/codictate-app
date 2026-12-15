#!/usr/bin/env bash
#
# Build libcodictate_crispasr.so, the Android ASR Harness that Whisper base
# (and later hviske and Cohere Transcribe 2 Nano) run on, from the pinned
# crispasr tag with our patch applied, and zip it for upload as a release asset.
#
# Upstream's Android prebuilt is aligned to 4 KB pages, lacks dotprod and needs
# a libomp.so it does not ship, so we build our own (docs/adr/0006), twice: a
# tuned variant (armv8.2-a+dotprod) and a baseline one (armv8-a) for ARMv8.0
# phones (scripts/android-cpu-variants.sh). This script
# is not part of the app build: the zip is uploaded once to the
# `vendor-crispasr-android-<tag>-r<n>` prerelease on EmilLykke/codictate-app,
# pinned by sha256 in scripts/vendor-manifest.ts and fetched by
# scripts/fetch-crispasr-android.ts like every other vendored binary.
#
# Our patch (third-party/crispasr/0001-reuse-language-detection-encode.patch):
# with language auto, whisper_full encodes the first 30 s window twice, once to
# detect the language and once to transcribe it; the patch reuses the first
# encode. Its sha256 is pinned in vendor-manifest.ts too, so an edited patch
# fails the build until the pin (and the release) move with it.
#
# What it produces (inside the zip):
#   arm64-v8a/libcodictate_crispasr.so       stripped, tuned (armv8.2-a+dotprod)
#   arm64-v8a/libcodictate_crispasr_v80.so   stripped, baseline (armv8-a)
#   include/crispasr/*.h                     crispasr.h, cohere.h, cohere_v2.h, ggml headers
#   LICENSE-crispasr.txt, LICENSE-ggml.txt
# The app ships both and loads one by the CPU's features. Beside the zip, each
# unstripped .so (gzipped, ~55 MB of debug info) for symbolicating native
# crashes; they are uploaded to the same release, never fetched.
#
# The .so is self-contained: crispasr, its backends, ggml and libc++ are linked
# in statically and exports are limited to the C API the JNI calls (whisper_*,
# cohere_*, which includes cohere_v2_*). Android's linker resolves symbols
# globally, so a ggml symbol exported here would bind to (or be bound by) the
# parakeet or llama library's ggml. The build fails if anything else leaks.
#
# Usage:
#   scripts/build-crispasr-android.sh [output-dir]
#
# Requires git, cmake and the NDK below (Android Studio's SDK Manager:
# "NDK (Side by side)" 27.1.12297006). The work happens in
# ~/Library/Caches/codictate-vendor-build/crispasr-android unless
# CRISPASR_ANDROID_WORK_DIR points somewhere else; the zip lands in output-dir
# (default: <work-dir>/out).

set -euo pipefail

CRISPASR_TAG="v0.8.57"
# The commits the tag and its ggml submodule pointed at when the published
# asset was built. A moved tag fails the build instead of silently producing a
# different binary.
CRISPASR_COMMIT="328e046a018610c4ac0354b1cc0d6fe2a9694f8e"
GGML_COMMIT="1c9bc9943061adb75142f0b1385f779c76379539"
C2PA_AUDIO_COMMIT="e40329b83f16f67bb5ddc7bb13ae18de0a9376fc"
CRISPASR_REPO="https://github.com/CrispStrobe/CrispASR.git"

NDK_VERSION="27.1.12297006"
ANDROID_PLATFORM="android-24"
ABI="arm64-v8a"
# ADR-0006: no OpenMP, CPU only, two CPU variants (scripts/android-cpu-variants.sh).
# Measured on the tuned variant and left out (Whisper base on a moto g06 power,
# Helio G85, 2026-12):
# +fp16 gave identical transcripts at the same speed with q5_1 and q8_0, and
# GGML_CPU_KLEIDIAI=ON does nothing for q5_1 (no q5 kernels) and made q8_0's
# encoder 3-6% faster for twice the load time and different transcripts.
# Re-measure KleidiAI when a q4_0, q4_K or q8_0 Speech Model ships.
ENGINE_LIB="codictate_crispasr"

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK_DIR="${ANDROID_NDK_HOME:-$SDK_DIR/ndk/$NDK_VERSION}"
TOOLCHAIN="$NDK_DIR/build/cmake/android.toolchain.cmake"
LLVM_BIN="$(echo "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin)"

WORK_DIR="${CRISPASR_ANDROID_WORK_DIR:-$HOME/Library/Caches/codictate-vendor-build/crispasr-android}"
mkdir -p "$WORK_DIR" "${1:-$WORK_DIR/out}"
WORK_DIR="$(cd "$WORK_DIR" && pwd)"
OUT_DIR="$(cd "${1:-$WORK_DIR/out}" && pwd)"
SRC_DIR="$WORK_DIR/crispasr-$CRISPASR_TAG"
JOBS="$(sysctl -n hw.ncpu 2> /dev/null || nproc)"

log() { printf '[build-crispasr-android] %s\n' "$*"; }
fail() { printf 'error: %s\n' "$*" >&2; exit 1; }
# shellcheck source=android-cpu-variants.sh
source "$(dirname "$0")/android-cpu-variants.sh"

[[ -f "$TOOLCHAIN" ]] || fail "NDK $NDK_VERSION not found at $NDK_DIR (install it with the SDK Manager or set ANDROID_NDK_HOME)"
grep -q "Pkg.Revision = $NDK_VERSION" "$NDK_DIR/source.properties" \
  || fail "$NDK_DIR is not NDK $NDK_VERSION"

# -- source -------------------------------------------------------------------

if [[ ! -d "$SRC_DIR/.git" ]]; then
  log "cloning $CRISPASR_REPO at $CRISPASR_TAG"
  git clone --quiet --depth 1 --branch "$CRISPASR_TAG" "$CRISPASR_REPO" "$SRC_DIR"
fi
actual_commit="$(git -C "$SRC_DIR" rev-parse HEAD)"
[[ "$actual_commit" == "$CRISPASR_COMMIT" ]] \
  || fail "$CRISPASR_TAG resolves to $actual_commit, expected $CRISPASR_COMMIT"
# Both submodules, at the commits the tag records, never a branch tip. The
# c2pa-audio WAV signer is never called by the bridges (--gc-sections drops it),
# but qwen3_tts includes its sha256.h through the signer's include path.
git -C "$SRC_DIR" submodule update --init --depth 1 ggml third_party/c2pa-audio
actual_ggml="$(git -C "$SRC_DIR/ggml" rev-parse HEAD)"
[[ "$actual_ggml" == "$GGML_COMMIT" ]] \
  || fail "ggml submodule is at $actual_ggml, expected $GGML_COMMIT"
actual_c2pa="$(git -C "$SRC_DIR/third_party/c2pa-audio" rev-parse HEAD)"
[[ "$actual_c2pa" == "$C2PA_AUDIO_COMMIT" ]] \
  || fail "c2pa-audio submodule is at $actual_c2pa, expected $C2PA_AUDIO_COMMIT"
log "crispasr $CRISPASR_COMMIT, ggml $GGML_COMMIT, c2pa-audio $C2PA_AUDIO_COMMIT"

# Applied idempotently on a reused work dir; an older version of the patch
# there fails to apply, so delete the work dir after changing it.
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PATCH="$REPO_ROOT/third-party/crispasr/0001-reuse-language-detection-encode.patch"
# The value is on the line after the name (Prettier wraps it).
PATCH_SHA256="$(grep -A1 '^export const CRISPASR_ANDROID_PATCH_SHA256 =' "$REPO_ROOT/scripts/vendor-manifest.ts" \
  | grep -oE '"[0-9a-f]{64}"' | tr -d '"' || true)"
[[ -n "$PATCH_SHA256" ]] || fail "no CRISPASR_ANDROID_PATCH_SHA256 in scripts/vendor-manifest.ts"
actual_patch="$(shasum -a 256 "$PATCH" | awk '{print $1}')"
[[ "$actual_patch" == "$PATCH_SHA256" ]] \
  || fail "$(basename "$PATCH") has sha256 $actual_patch, vendor-manifest.ts pins $PATCH_SHA256"
if git -C "$SRC_DIR" apply --reverse --check "$PATCH" 2> /dev/null; then
  log "patch $(basename "$PATCH") already applied"
else
  git -C "$SRC_DIR" apply "$PATCH" || fail "$(basename "$PATCH") does not apply to $CRISPASR_TAG"
  log "applied $(basename "$PATCH")"
fi

# Reproducible: timestamps from the tagged commit, no absolute paths in the binary.
SOURCE_DATE_EPOCH="$(git -C "$SRC_DIR" log -1 --format=%ct)"
export SOURCE_DATE_EPOCH

# -- checks -------------------------------------------------------------------

check_library() {
  local so="$1"
  local exported leaked needed align
  exported="$("$LLVM_BIN/llvm-nm" -D --defined-only "$so" | awk '{print $3}' | sort -u)"
  leaked="$(grep -vE '^(whisper_|cohere|crispasr_)' <<< "$exported" || true)"
  if [[ -n "$leaked" ]]; then
    echo "error: $(basename "$so") exports symbols outside whisper_*, cohere*, crispasr_*:" >&2
    echo "$leaked" | head -40 >&2
    exit 1
  fi
  # The calls the bridges make (WhisperBridge.mm, CohereBridge.mm, CohereV2Bridge.mm).
  for sym in whisper_context_default_params whisper_init_from_file_with_params whisper_free \
             whisper_full_default_params whisper_full whisper_full_n_segments \
             whisper_full_get_segment_text \
             cohere_context_default_params cohere_init_from_file cohere_transcribe cohere_free \
             cohere_v2_context_default_params cohere_v2_init_from_file cohere_v2_transcribe_ex \
             cohere_v2_result_free cohere_v2_free; do
    grep -qx "$sym" <<< "$exported" || fail "$(basename "$so") does not export $sym"
  done

  # Self-contained: only Android system libraries, never libc++_shared or libomp.
  needed="$("$LLVM_BIN/llvm-readelf" -dW "$so" | awk '/NEEDED/ {gsub(/[\[\]]/, "", $NF); print $NF}' | sort)"
  local lib
  for lib in $needed; do
    case "$lib" in
      libc.so | libm.so | libdl.so | liblog.so | libandroid.so) ;;
      *) fail "$(basename "$so") needs $lib; it must link only Android system libraries" ;;
    esac
  done

  # 16 KB pages: every LOAD segment aligned to 0x4000 (Google Play, Feb 2027).
  align="$("$LLVM_BIN/llvm-readelf" -lW "$so" | awk '$1 == "LOAD" {print $NF}' | sort -u)"
  [[ "$align" == "0x4000" ]] || fail "$(basename "$so") LOAD alignment is '$align', expected 0x4000"

  log "$(basename "$so"): $(wc -l <<< "$exported" | tr -d ' ') exports (whisper_*/cohere*), needs $(echo $needed | tr ' ' ','), LOAD align 0x4000"
}

STAGE="$WORK_DIR/stage"
rm -rf "$STAGE"
mkdir -p "$STAGE/$ABI" "$STAGE/include/crispasr"

# -- link step injected into crispasr's CMake ---------------------------------
#
# crispasr's own CMake makes static archives. A deferred call, injected through
# CMAKE_PROJECT_crispasr_INCLUDE so no upstream file is patched, adds one shared
# library that links them with an export list once every target exists. (A
# wrapper project with add_subdirectory does not work: crispasr resolves paths
# from CMAKE_SOURCE_DIR.) CMake resolves the archives' transitive link order.

build_variant() {
  local variant="$1"
  # Globals, so the generated CMake below reads the same for both variants.
  CPU_ARCH="$(android_cpu_arch "$variant")"
  LIB_NAME="$(android_variant_lib "$ENGINE_LIB" "$variant")"
  BUILD_DIR="$WORK_DIR/build-$ABI$(android_variant_dir_suffix "$variant")"
  INJECT_DIR="$WORK_DIR/inject$(android_variant_dir_suffix "$variant")"
  log "== $variant variant: lib$LIB_NAME.so, -march=$CPU_ARCH"

  mkdir -p "$INJECT_DIR"

  cat > "$INJECT_DIR/exports.map" << 'EOF'
/* The C API the JNI bridges call. Everything else, crispasr's internals, ggml
   and libc++, stays local to this library. */
{
  global:
    whisper_*;
    cohere_*;
  local:
    *;
};
EOF

  # A deferred call's arguments expand when it runs, so the path is literal.
  cat > "$INJECT_DIR/project-include.cmake" << EOF
cmake_language(DEFER DIRECTORY "\${CMAKE_SOURCE_DIR}"
  CALL include "$INJECT_DIR/link.cmake")
EOF

  cat > "$INJECT_DIR/link.cmake" << EOF
# Everything compiles with hidden visibility (CMAKE_*_VISIBILITY_PRESET), so
# ggml and the backends cannot be exported even by mistake. The three targets
# that define the API the bridges call keep default visibility; the version
# script then narrows their exports to whisper_* and cohere_*. (cohere.h and
# cohere_v2.h declare no visibility attribute, so this is the only way to keep
# their functions exportable.)
set_target_properties(crispasr-lib cohere cohere_v2 PROPERTIES
  C_VISIBILITY_PRESET default
  CXX_VISIBILITY_PRESET default)

# The API targets' objects go in as plain objects, every other library as an
# archive. --exclude-libs,ALL makes everything that comes from an archive
# (ggml, the other backends, libc++, libunwind) local, so only symbols defined
# in these objects can be exported, and of those the version script exports
# only whisper_* and cohere_*. --gc-sections then drops whatever those exports
# do not reach (the TTS, diarization and other backends).
add_library($LIB_NAME SHARED
  \$<TARGET_OBJECTS:crispasr-lib>
  \$<TARGET_OBJECTS:cohere>
  \$<TARGET_OBJECTS:cohere_v2>)
# For the transitive link dependencies; the archives' own members are never
# pulled in, since the objects above already define everything they hold.
target_link_libraries($LIB_NAME PRIVATE crispasr-lib cohere cohere_v2)
target_link_options($LIB_NAME PRIVATE
  -Wl,--exclude-libs,ALL
  "-Wl,--version-script=$INJECT_DIR/exports.map"
  -Wl,--gc-sections
  -Wl,--no-undefined
  -Wl,-z,max-page-size=16384
  -Wl,-z,common-page-size=16384
  -Wl,--build-id=sha1)
set_target_properties($LIB_NAME PROPERTIES LIBRARY_OUTPUT_DIRECTORY "$BUILD_DIR")
EOF

  # configure + build

  PREFIX_MAP="-ffile-prefix-map=$SRC_DIR=crispasr -ffile-prefix-map=$WORK_DIR=. -ffile-prefix-map=$NDK_DIR=ndk"
  COMMON_FLAGS="-ffunction-sections -fdata-sections $PREFIX_MAP"

  log "configuring ($ABI, $ANDROID_PLATFORM, $CPU_ARCH)"
  # pkg-config would find the host's Homebrew libraries (opusfile, opencore-amr);
  # point it at nothing. CMAKE_POLICY_VERSION_MINIMUM lets CMake 4 configure
  # crispasr's older cmake_minimum_required. GGML_OPENMP=OFF covers ggml only:
  # crispasr's cohere and ecapa-lid targets find OpenMP on their own, and the NDK
  # ships one, so find_package(OpenMP) is switched off outright.
  PKG_CONFIG_LIBDIR=/nonexistent PKG_CONFIG_PATH='' \
  cmake -S "$SRC_DIR" -B "$BUILD_DIR" -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM="$ANDROID_PLATFORM" \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DCMAKE_C_VISIBILITY_PRESET=hidden \
    -DCMAKE_CXX_VISIBILITY_PRESET=hidden \
    -DCMAKE_VISIBILITY_INLINES_HIDDEN=ON \
    -DCMAKE_C_FLAGS="$COMMON_FLAGS" \
    -DCMAKE_CXX_FLAGS="$COMMON_FLAGS" \
    -DCMAKE_PROJECT_crispasr_INCLUDE="$INJECT_DIR/project-include.cmake" \
    -DCMAKE_DISABLE_FIND_PACKAGE_OpenMP=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DCRISPASR_BUILD_TESTS=OFF \
    -DCRISPASR_BUILD_EXAMPLES=OFF \
    -DCRISPASR_BUILD_SERVER=OFF \
    -DCRISPASR_CURL=OFF \
    -DCRISPASR_SDL2=OFF \
    -DCRISPASR_OPUS=OFF \
    -DCRISPASR_AMR=OFF \
    -DCRISPASR_MEDIA_NDK=OFF \
    -DCRISPASR_C2PA_FETCH=OFF \
    -DCRISPASR_MEL_BLAS=OFF \
    -DGGML_NATIVE=OFF \
    -DGGML_CPU_ARM_ARCH="$CPU_ARCH" \
    -DGGML_OPENMP=OFF \
    -DGGML_VULKAN=OFF \
    -DGGML_OPENCL=OFF \
    -DGGML_BACKEND_DL=OFF \
    -DGGML_BUILD_TESTS=OFF \
    -DGGML_BUILD_EXAMPLES=OFF \
    > "$BUILD_DIR.configure.log" 2>&1 \
    || { tail -40 "$BUILD_DIR.configure.log" >&2; fail "configure failed, see $BUILD_DIR.configure.log"; }

  log "building (log: $BUILD_DIR.build.log)"
  cmake --build "$BUILD_DIR" --target "$LIB_NAME" -j "$JOBS" > "$BUILD_DIR.build.log" 2>&1 \
    || { tail -40 "$BUILD_DIR.build.log" >&2; fail "build failed, see $BUILD_DIR.build.log"; }

  UNSTRIPPED="$BUILD_DIR/lib$LIB_NAME.so"
  [[ -f "$UNSTRIPPED" ]] || fail "linker produced no $UNSTRIPPED"

  STRIPPED="$STAGE/$ABI/lib$LIB_NAME.so"
  "$LLVM_BIN/llvm-strip" --strip-unneeded -o "$STRIPPED" "$UNSTRIPPED"

  check_library "$UNSTRIPPED"
  check_library "$STRIPPED"
  check_cpu_instructions "$STRIPPED" "$variant" "$LLVM_BIN" "build-crispasr-android"

  gzip -n -9 -c "$UNSTRIPPED" > "$OUT_DIR/lib$LIB_NAME-$CRISPASR_TAG-$ABI-unstripped.so.gz"
}

for variant in "${ANDROID_CPU_VARIANTS[@]}"; do
  build_variant "$variant"
done

# -- package ------------------------------------------------------------------

# Every header crispasr.h, cohere.h and cohere_v2.h pull in, from this tag.
cp "$SRC_DIR/include/crispasr.h" "$SRC_DIR/src/cohere.h" "$SRC_DIR/src/cohere_v2.h" \
  "$SRC_DIR/ggml/include/ggml.h" "$SRC_DIR/ggml/include/ggml-cpu.h" \
  "$SRC_DIR/ggml/include/ggml-backend.h" "$SRC_DIR/ggml/include/ggml-alloc.h" \
  "$STAGE/include/crispasr/"
cp "$SRC_DIR/LICENSE" "$STAGE/LICENSE-crispasr.txt"
cp "$SRC_DIR/ggml/LICENSE" "$STAGE/LICENSE-ggml.txt"

ASSET="crispasr-$CRISPASR_TAG-android-$ABI.zip"
ZIP="$OUT_DIR/$ASSET"
rm -f "$ZIP"
# Fixed mtimes and sorted entries: the same inputs give the same zip.
find "$STAGE" -exec touch -h -d "@$SOURCE_DATE_EPOCH" {} + 2> /dev/null \
  || find "$STAGE" -exec touch -h -t "$(date -r "$SOURCE_DATE_EPOCH" +%Y%m%d%H%M.%S)" {} +
(cd "$STAGE" && find . -type f | sed 's|^\./||' | LC_ALL=C sort | zip -q -X -D "$ZIP" -@)

log "wrote $ZIP"
log "sha256 $(shasum -a 256 "$ZIP" | awk '{print $1}')"
log "size   $(du -h "$ZIP" | awk '{print $1}') (stripped: $(cd "$STAGE/$ABI" && du -h ./*.so | awk '{printf "%s %s ", $2, $1}'))"
log "unstripped $(ls "$OUT_DIR"/*-unstripped.so.gz | tr '\n' ' ')"
