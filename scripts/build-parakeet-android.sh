#!/usr/bin/env bash
#
# Build libcodictate_parakeet.so, the Android ASR Harness that Parakeet V3,
# Fluid Speech Pro and ekko run on, from the pinned parakeet.cpp tag with our
# patches applied, and zip it for upload as a release asset.
#
# parakeet.cpp publishes no Android artifact, so this script is the only way the
# library comes to exist (docs/adr/0006). It is not part of the app build: the
# zip is uploaded once to the `vendor-parakeet.cpp-android-<tag>-r<n>`
# prerelease on EmilLykke/codictate-app, pinned by sha256 in
# scripts/vendor-manifest.ts and fetched by scripts/fetch-parakeet-android.ts
# like every other vendored binary.
#
# Our patches (third-party/parakeet.cpp/, each pinned by sha256 in
# vendor-manifest.ts, so an edited patch fails the build until the pin and the
# release move with it):
#   0001-mmap-weights-zero-copy-metal.patch  the iOS patch (ADR-0004): the GGUF
#     is mapped instead of read into the heap. On the CPU the mapping is the
#     weight buffer (ggml_backend_cpu_buffer_from_ptr), so the 675 MB Parakeet
#     weights stay clean file-backed pages the kernel can drop and re-read,
#     never anonymous memory.
#   0002-capi-threads-and-backend-release.patch  two C API calls:
#     parakeet_capi_set_threads(), the CLI's --threads (upstream's default is 8
#     threads, which on a phone collapses as soon as another app is busy, see
#     ENGINE_THREADS), and parakeet_capi_release_backend(), which frees the
#     process-wide backend's graph buffers that parakeet_capi_free leaves
#     behind (about 100 MB after a 15 s slice), so a release under memory
#     pressure really gives the memory back.
#
# What it produces (inside the zip):
#   arm64-v8a/libcodictate_parakeet.so       stripped, tuned (armv8.2-a+dotprod)
#   arm64-v8a/libcodictate_parakeet_v80.so   stripped, baseline (armv8-a), for ARMv8.0 CPUs
#   include/parakeet/parakeet_capi.h         the patched C API header
#   LICENSE-parakeet.cpp.txt, LICENSE-ggml.txt
# The app ships both and loads one by the CPU's features (docs/adr/0006).
# Beside the zip, each unstripped .so (gzipped) for symbolicating native
# crashes; they are uploaded to the same release, never fetched.
#
# The .so is self-contained: parakeet.cpp, ggml and libc++ are linked in
# statically and only parakeet_capi_* is exported. Android's linker resolves
# symbols globally, so a ggml symbol exported here would bind to (or be bound
# by) crispasr's or llama's ggml. The build fails if anything else leaks.
#
# Usage:
#   scripts/build-parakeet-android.sh [output-dir]
#
# Requires git, cmake and the NDK below (Android Studio's SDK Manager:
# "NDK (Side by side)" 27.1.12297006). The work happens in
# ~/Library/Caches/codictate-vendor-build/parakeet-android unless
# PARAKEET_ANDROID_WORK_DIR points somewhere else; the zip lands in output-dir
# (default: <work-dir>/out).

set -euo pipefail

PARAKEET_TAG="v0.6.1"
# The commits the tag and its ggml submodule pointed at when the published asset
# was built (the same tag and commit iOS builds). A moved tag fails the build
# instead of silently producing a different binary.
PARAKEET_COMMIT="5c9b0fbbd8e611d88e47d7e1ebae9bca9b447e8f"
GGML_COMMIT="e705c5fed490514458bdd2eaddc43bd098fcce9b"
PARAKEET_REPO="https://github.com/mudler/parakeet.cpp.git"

NDK_VERSION="27.1.12297006"
ANDROID_PLATFORM="android-24"
ABI="arm64-v8a"
# ADR-0006: no OpenMP, CPU only, two CPU variants (scripts/android-cpu-variants.sh).
ENGINE_LIB="codictate_parakeet"

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK_DIR="${ANDROID_NDK_HOME:-$SDK_DIR/ndk/$NDK_VERSION}"
TOOLCHAIN="$NDK_DIR/build/cmake/android.toolchain.cmake"
LLVM_BIN="$(echo "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin)"

WORK_DIR="${PARAKEET_ANDROID_WORK_DIR:-$HOME/Library/Caches/codictate-vendor-build/parakeet-android}"
mkdir -p "$WORK_DIR" "${1:-$WORK_DIR/out}"
WORK_DIR="$(cd "$WORK_DIR" && pwd)"
OUT_DIR="$(cd "${1:-$WORK_DIR/out}" && pwd)"
SRC_DIR="$WORK_DIR/parakeet.cpp-$PARAKEET_TAG"
JOBS="$(sysctl -n hw.ncpu 2> /dev/null || nproc)"

log() { printf '[build-parakeet-android] %s\n' "$*"; }
fail() { printf 'error: %s\n' "$*" >&2; exit 1; }
# shellcheck source=android-cpu-variants.sh
source "$(dirname "$0")/android-cpu-variants.sh"

[[ -f "$TOOLCHAIN" ]] || fail "NDK $NDK_VERSION not found at $NDK_DIR (install it with the SDK Manager or set ANDROID_NDK_HOME)"
grep -q "Pkg.Revision = $NDK_VERSION" "$NDK_DIR/source.properties" \
  || fail "$NDK_DIR is not NDK $NDK_VERSION"

# -- source -------------------------------------------------------------------

if [[ ! -d "$SRC_DIR/.git" ]]; then
  log "cloning $PARAKEET_REPO at $PARAKEET_TAG"
  git clone --quiet --depth 1 --branch "$PARAKEET_TAG" "$PARAKEET_REPO" "$SRC_DIR"
fi
actual_commit="$(git -C "$SRC_DIR" rev-parse HEAD)"
[[ "$actual_commit" == "$PARAKEET_COMMIT" ]] \
  || fail "$PARAKEET_TAG resolves to $actual_commit, expected $PARAKEET_COMMIT"
# Only ggml is needed: ced.cpp and voice-detect.cpp are switched off below. The
# submodule is checked out at the commit the tag records, never a branch tip.
git -C "$SRC_DIR" submodule update --init --depth 1 third_party/ggml
actual_ggml="$(git -C "$SRC_DIR/third_party/ggml" rev-parse HEAD)"
[[ "$actual_ggml" == "$GGML_COMMIT" ]] \
  || fail "ggml submodule is at $actual_ggml, expected $GGML_COMMIT"
log "parakeet.cpp $PARAKEET_COMMIT, ggml $GGML_COMMIT"

# Applied in order, idempotently on a reused work dir; an older version of a
# patch there fails to apply, so delete the work dir after changing one.
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
apply_pinned_patch() {
  local patch="$REPO_ROOT/third-party/parakeet.cpp/$1" pin_name="$2"
  local pinned actual
  # The value is on the line after the name (Prettier wraps it).
  pinned="$(grep -A1 "^export const $pin_name =" "$REPO_ROOT/scripts/vendor-manifest.ts" \
    | grep -oE '"[0-9a-f]{64}"' | tr -d '"' || true)"
  [[ -n "$pinned" ]] || fail "no $pin_name in scripts/vendor-manifest.ts"
  actual="$(shasum -a 256 "$patch" | awk '{print $1}')"
  [[ "$actual" == "$pinned" ]] \
    || fail "$1 has sha256 $actual, vendor-manifest.ts pins $pinned"
  if git -C "$SRC_DIR" apply --reverse --check "$patch" 2> /dev/null; then
    log "patch $1 already applied"
  else
    git -C "$SRC_DIR" apply "$patch" || fail "$1 does not apply to $PARAKEET_TAG"
    log "applied $1"
  fi
}
apply_pinned_patch 0001-mmap-weights-zero-copy-metal.patch PARAKEET_ANDROID_MMAP_PATCH_SHA256
apply_pinned_patch 0002-capi-threads-and-backend-release.patch PARAKEET_ANDROID_CAPI_PATCH_SHA256

# Reproducible: timestamps from the tagged commit, no absolute paths in the binary.
SOURCE_DATE_EPOCH="$(git -C "$SRC_DIR" log -1 --format=%ct)"
export SOURCE_DATE_EPOCH

# -- checks -------------------------------------------------------------------

check_library() {
  local so="$1"
  local exported leaked needed align
  exported="$("$LLVM_BIN/llvm-nm" -D --defined-only "$so" | awk '{print $3}' | sort -u)"
  leaked="$(grep -vE '^parakeet_capi_' <<< "$exported" || true)"
  if [[ -n "$leaked" ]]; then
    echo "error: $(basename "$so") exports symbols outside parakeet_capi_*:" >&2
    echo "$leaked" | head -40 >&2
    exit 1
  fi
  # The calls the JNI bridge makes (src/main/cpp/parakeet_jni.cpp, the port of
  # EkkoBridge.mm).
  for sym in parakeet_capi_load parakeet_capi_load_error parakeet_capi_free \
             parakeet_capi_transcribe_pcm parakeet_capi_last_error \
             parakeet_capi_free_string parakeet_capi_set_threads parakeet_capi_release_backend; do
    grep -qx "$sym" <<< "$exported" || fail "$(basename "$so") does not export $sym"
  done

  # Self-contained: only Android system libraries, never libc++_shared or libomp.
  needed="$("$LLVM_BIN/llvm-readelf" -dW "$so" | awk '/NEEDED/ {gsub(/[\[\]]/, "", $NF); print $NF}' | sort)"
  local lib
  for lib in $needed; do
    case "$lib" in
      libc.so | libm.so | libdl.so | liblog.so) ;;
      *) fail "$(basename "$so") needs $lib; it must link only libc, libm, libdl and liblog" ;;
    esac
  done

  # 16 KB pages: every LOAD segment aligned to 0x4000 (Google Play, Feb 2027).
  align="$("$LLVM_BIN/llvm-readelf" -lW "$so" | awk '$1 == "LOAD" {print $NF}' | sort -u)"
  [[ "$align" == "0x4000" ]] || fail "$(basename "$so") LOAD alignment is '$align', expected 0x4000"

  log "$(basename "$so"): $(wc -l <<< "$exported" | tr -d ' ') exports (parakeet_capi_*), needs $(echo $needed | tr ' ' ','), LOAD align 0x4000"
}

STAGE="$WORK_DIR/stage"
rm -rf "$STAGE"
mkdir -p "$STAGE/$ABI" "$STAGE/include/parakeet"

# -- link step injected into parakeet.cpp's CMake -----------------------------
#
# parakeet.cpp's CMake makes static archives. A deferred call, injected through
# CMAKE_PROJECT_parakeet_cpp_INCLUDE so no upstream file is patched for it, adds
# one shared library that links them with an export list once every target
# exists. CMake resolves the archives' transitive link order.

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
/* The C API the JNI bridge calls. Everything else, parakeet.cpp's internals,
   ggml and libc++, stays local to this library. */
{
  global:
    parakeet_capi_*;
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
# ggml cannot be exported even by mistake. The parakeet target, which defines
# the C API, keeps default visibility (parakeet_capi.h declares no visibility
# attribute); the version script then narrows its exports to parakeet_capi_*.
set_target_properties(parakeet PROPERTIES
  C_VISIBILITY_PRESET default
  CXX_VISIBILITY_PRESET default)

# parakeet's objects go in as plain objects, every other library as an archive.
# --exclude-libs,ALL makes everything that comes from an archive (ggml, dr_wav,
# libc++, libunwind) local, so only symbols defined in these objects can be
# exported, and of those the version script exports only parakeet_capi_*.
# --gc-sections then drops whatever those exports do not reach.
add_library($LIB_NAME SHARED \$<TARGET_OBJECTS:parakeet>)
# For the transitive link dependencies; the archive's own members are never
# pulled in for what the objects above already define.
target_link_libraries($LIB_NAME PRIVATE parakeet)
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

  if [[ "$variant" == "baseline" ]]; then
    cat >> "$INJECT_DIR/link.cmake" << 'EOF'

# Baseline only: parakeet.cpp compiles its ternary-weight kernel with
# -march=armv8.2-a+dotprod in every build and checks HWCAP_ASIMDDP before using
# it. Without that flag the file compiles to its stub (no NEON kernel; ternary
# weights take the reference path), so this library holds no dotprod
# instruction at all. None of our Speech Models has ternary weights.
set_source_files_properties(src/ternary_kernels_neon.cpp PROPERTIES COMPILE_OPTIONS "-ffp-contract=off")
EOF
  fi

  # configure + build

  PREFIX_MAP="-ffile-prefix-map=$SRC_DIR=parakeet.cpp -ffile-prefix-map=$WORK_DIR=. -ffile-prefix-map=$NDK_DIR=ndk"
  COMMON_FLAGS="-ffunction-sections -fdata-sections $PREFIX_MAP"

  log "configuring ($ABI, $ANDROID_PLATFORM, $CPU_ARCH)"
  # parakeet's configure step applies its in-tree ggml patches
  # (scripts/apply_ggml_patches.sh), idempotently, before ggml builds.
  # CMAKE_POLICY_VERSION_MINIMUM lets CMake 4 configure older
  # cmake_minimum_required calls. GGML_OPENMP=OFF covers ggml; find_package(OpenMP)
  # is switched off outright so nothing else picks up the NDK's libomp.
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
    -DCMAKE_PROJECT_parakeet_cpp_INCLUDE="$INJECT_DIR/project-include.cmake" \
    -DCMAKE_DISABLE_FIND_PACKAGE_OpenMP=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DPARAKEET_VERSION="${PARAKEET_TAG#v}" \
    -DPARAKEET_SHARED=OFF \
    -DPARAKEET_BUILD_CLI=OFF \
    -DPARAKEET_BUILD_SERVER=OFF \
    -DPARAKEET_BUILD_TESTS=OFF \
    -DPARAKEET_WITH_CED=OFF \
    -DPARAKEET_WITH_VOICEDETECT=OFF \
    -DGGML_NATIVE=OFF \
    -DGGML_CPU_ARM_ARCH="$CPU_ARCH" \
    -DGGML_OPENMP=OFF \
    -DGGML_METAL=OFF \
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
  check_cpu_instructions "$STRIPPED" "$variant" "$LLVM_BIN" "build-parakeet-android"

  gzip -n -9 -c "$UNSTRIPPED" > "$OUT_DIR/lib$LIB_NAME-$PARAKEET_TAG-$ABI-unstripped.so.gz"
}

for variant in "${ANDROID_CPU_VARIANTS[@]}"; do
  build_variant "$variant"
done

# -- package ------------------------------------------------------------------

# parakeet_capi.h includes only the C standard headers.
cp "$SRC_DIR/include/parakeet_capi.h" "$STAGE/include/parakeet/"
cp "$SRC_DIR/LICENSE" "$STAGE/LICENSE-parakeet.cpp.txt"
cp "$SRC_DIR/third_party/ggml/LICENSE" "$STAGE/LICENSE-ggml.txt"

ASSET="parakeet-$PARAKEET_TAG-android-$ABI.zip"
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
