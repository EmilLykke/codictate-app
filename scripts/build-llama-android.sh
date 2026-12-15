#!/usr/bin/env bash
#
# Build libcodictate_llama.so, the Android runtime of S1-mini (the optional
# English Formatting Model, ADR-0002), from the pinned llama.cpp tag, and zip
# it for upload as a release asset.
#
# llama.cpp's own Android build uses the same libggml*.so names as crispasr's,
# and two libraries with one name cannot ship side by side (docs/adr/0006), so
# we build our own. This script is not part of the app build: the zip is
# uploaded once to the `vendor-llama.cpp-android-<tag>` prerelease on
# EmilLykke/codictate-app, pinned by sha256 in scripts/vendor-manifest.ts and
# fetched by scripts/fetch-llama-android.ts like every other vendored binary.
# The tag is iOS's (LLAMA_VERSION), with one patch of ours (third-party/llama.cpp/,
# pinned by sha256 in vendor-manifest.ts, so an edited patch fails the build
# until the pin and the release move with it):
#   0001-cpu-flash-attn-batch-invariant.patch  ggml's CPU flash attention runs
#     every batch of two or more tokens through its tiled f32 kernel, not only
#     batches of 64 or more (smaller ones took a kernel that rounds Q and the V
#     sum to f16), and computes only a tile's valid rows. A token's KV and logits
#     then no longer depend on the batch it was read in, so S1-mini reuses every
#     cached prompt token and its output stays the same as reading the whole
#     prompt (src/main/cpp/s1mini.cpp, ReusableTokens).
#
# What it produces (inside the zip):
#   arm64-v8a/libcodictate_llama.so       stripped, tuned (armv8.2-a+dotprod)
#   arm64-v8a/libcodictate_llama_v80.so   stripped, baseline (armv8-a), for ARMv8.0 CPUs
#   include/llama/*.h                     llama.h and the ggml headers it includes
#   LICENSE-llama.cpp.txt
# The app ships both and loads one by the CPU's features (docs/adr/0006).
# Beside the zip, each unstripped .so (gzipped) for symbolicating native
# crashes; they are uploaded to the same release, never fetched.
#
# The .so is self-contained: llama.cpp, ggml and libc++ are linked in
# statically and only the llama_* calls the JNI bridge makes (EXPORTS below,
# the ones S1MiniBridge.mm makes on iOS) are exported. Android's linker
# resolves symbols globally, so a ggml symbol exported here would bind to (or
# be bound by) crispasr's or parakeet.cpp's ggml. The build fails if anything
# else leaks. No chat template helper is used: the prompt is S1-mini's
# documented ChatML text, built by the bridge as on iOS.
#
# Usage:
#   scripts/build-llama-android.sh [output-dir]
#
# Requires git, cmake and the NDK below (Android Studio's SDK Manager:
# "NDK (Side by side)" 27.1.12297006). The work happens in
# ~/Library/Caches/codictate-vendor-build/llama-android unless
# LLAMA_ANDROID_WORK_DIR points somewhere else; the zip lands in output-dir
# (default: <work-dir>/out).

set -euo pipefail

LLAMA_TAG="b9999"
# The commit the tag pointed at when the published asset was built (the tag
# iOS's prebuilt xcframework comes from). ggml is in-tree at this tag. A moved
# tag fails the build instead of silently producing a different binary.
LLAMA_COMMIT="47c786924ad1ab7e91da2cdc72fcdb563780c2bd"
LLAMA_REPO="https://github.com/ggml-org/llama.cpp.git"

NDK_VERSION="27.1.12297006"
ANDROID_PLATFORM="android-24"
ABI="arm64-v8a"
# ADR-0006: no OpenMP, CPU only, two CPU variants (scripts/android-cpu-variants.sh).
ENGINE_LIB="codictate_llama"

# Every symbol the library exports: the calls src/main/cpp/s1mini.cpp makes
# (the same as targets/codictateapp/S1MiniBridge.mm, minus Metal, plus
# llama_get_memory and llama_memory_seq_rm, with which the context kept between
# requests drops the cells after the prompt prefix it reuses), plus
# llama_log_set (logcat) and llama_print_system_info (the benchmark's CPU
# features line).
EXPORTS=(
  llama_backend_init
  llama_log_set
  llama_print_system_info
  llama_model_default_params
  llama_model_load_from_file
  llama_model_free
  llama_model_get_vocab
  llama_context_default_params
  llama_init_from_model
  llama_free
  llama_get_memory
  llama_memory_seq_rm
  llama_tokenize
  llama_token_to_piece
  llama_vocab_is_eog
  llama_batch_get_one
  llama_decode
  llama_sampler_init_greedy
  llama_sampler_sample
  llama_sampler_accept
  llama_sampler_free
)

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK_DIR="${ANDROID_NDK_HOME:-$SDK_DIR/ndk/$NDK_VERSION}"
TOOLCHAIN="$NDK_DIR/build/cmake/android.toolchain.cmake"
LLVM_BIN="$(echo "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin)"

WORK_DIR="${LLAMA_ANDROID_WORK_DIR:-$HOME/Library/Caches/codictate-vendor-build/llama-android}"
mkdir -p "$WORK_DIR" "${1:-$WORK_DIR/out}"
WORK_DIR="$(cd "$WORK_DIR" && pwd)"
OUT_DIR="$(cd "${1:-$WORK_DIR/out}" && pwd)"
SRC_DIR="$WORK_DIR/llama.cpp-$LLAMA_TAG"
JOBS="$(sysctl -n hw.ncpu 2> /dev/null || nproc)"

log() { printf '[build-llama-android] %s\n' "$*"; }
fail() { printf 'error: %s\n' "$*" >&2; exit 1; }
# shellcheck source=android-cpu-variants.sh
source "$(dirname "$0")/android-cpu-variants.sh"

[[ -f "$TOOLCHAIN" ]] || fail "NDK $NDK_VERSION not found at $NDK_DIR (install it with the SDK Manager or set ANDROID_NDK_HOME)"
grep -q "Pkg.Revision = $NDK_VERSION" "$NDK_DIR/source.properties" \
  || fail "$NDK_DIR is not NDK $NDK_VERSION"

# -- source -------------------------------------------------------------------

if [[ ! -d "$SRC_DIR/.git" ]]; then
  log "cloning $LLAMA_REPO at $LLAMA_TAG"
  git clone --quiet --depth 1 --branch "$LLAMA_TAG" "$LLAMA_REPO" "$SRC_DIR"
fi
actual_commit="$(git -C "$SRC_DIR" rev-parse HEAD)"
[[ "$actual_commit" == "$LLAMA_COMMIT" ]] \
  || fail "$LLAMA_TAG resolves to $actual_commit, expected $LLAMA_COMMIT"
log "llama.cpp $LLAMA_COMMIT"

# Applied in order, idempotently on a reused work dir; any other local change,
# or an older version of a patch, fails the build: delete the work dir after
# changing one.
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PATCHES=(0001-cpu-flash-attn-batch-invariant.patch)
PATCH_PINS=(LLAMA_ANDROID_FA_PATCH_SHA256)
check_pinned_patch() {
  local patch="$REPO_ROOT/third-party/llama.cpp/$1" pin_name="$2"
  local pinned actual
  # The value is on the line after the name (Prettier wraps it).
  pinned="$(grep -A1 "^export const $pin_name =" "$REPO_ROOT/scripts/vendor-manifest.ts" \
    | grep -oE '"[0-9a-f]{64}"' | tr -d '"' || true)"
  [[ -n "$pinned" ]] || fail "no $pin_name in scripts/vendor-manifest.ts"
  actual="$(shasum -a 256 "$patch" | awk '{print $1}')"
  [[ "$actual" == "$pinned" ]] \
    || fail "$1 has sha256 $actual, vendor-manifest.ts pins $pinned"
}
for i in "${!PATCHES[@]}"; do check_pinned_patch "${PATCHES[$i]}" "${PATCH_PINS[$i]}"; done
patch_paths=()
for patch in "${PATCHES[@]}"; do patch_paths+=("$REPO_ROOT/third-party/llama.cpp/$patch"); done
if [[ -n "$(git -C "$SRC_DIR" status --porcelain --untracked-files=no)" ]]; then
  # Only our patches may be there (they touch different files, so the tree's
  # diff is their concatenation).
  diff <(git -C "$SRC_DIR" diff) <(cat "${patch_paths[@]}") > /dev/null \
    || fail "$SRC_DIR has local changes besides our patches; delete it and run again"
  log "patches already applied"
else
  for patch in "${patch_paths[@]}"; do
    git -C "$SRC_DIR" apply "$patch" || fail "$(basename "$patch") does not apply to $LLAMA_TAG"
    log "applied $(basename "$patch")"
  done
fi

# Reproducible: timestamps from the tagged commit, no absolute paths in the binary.
SOURCE_DATE_EPOCH="$(git -C "$SRC_DIR" log -1 --format=%ct)"
export SOURCE_DATE_EPOCH

# -- checks -------------------------------------------------------------------

check_library() {
  local so="$1"
  local exported expected needed align
  exported="$("$LLVM_BIN/llvm-nm" -D --defined-only "$so" | awk '{print $3}' | sort -u)"
  expected="$(printf '%s\n' "${EXPORTS[@]}" | sort -u)"
  if [[ "$exported" != "$expected" ]]; then
    echo "error: $(basename "$so") exports differ from the list (< exported, > expected):" >&2
    diff <(echo "$exported") <(echo "$expected") | head -40 >&2
    exit 1
  fi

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

  log "$(basename "$so"): ${#EXPORTS[@]} exports (llama_*), needs $(echo $needed | tr ' ' ','), LOAD align 0x4000"
}

STAGE="$WORK_DIR/stage"
rm -rf "$STAGE"
mkdir -p "$STAGE/$ABI" "$STAGE/include/llama"

# -- link step injected into llama.cpp's CMake --------------------------------
#
# llama.cpp's CMake makes static archives (BUILD_SHARED_LIBS=OFF). A deferred
# call, injected through CMAKE_PROJECT_llama.cpp_INCLUDE so no upstream file is
# patched, adds one shared library that links them with an export list once
# every target exists. CMake resolves the archives' transitive link order.

build_variant() {
  local variant="$1"
  # Globals, so the generated CMake below reads the same for both variants.
  CPU_ARCH="$(android_cpu_arch "$variant")"
  LIB_NAME="$(android_variant_lib "$ENGINE_LIB" "$variant")"
  BUILD_DIR="$WORK_DIR/build-$ABI$(android_variant_dir_suffix "$variant")"
  INJECT_DIR="$WORK_DIR/inject$(android_variant_dir_suffix "$variant")"
  log "== $variant variant: lib$LIB_NAME.so, -march=$CPU_ARCH"

  mkdir -p "$INJECT_DIR"

  {
    echo "/* The llama_* calls the JNI bridge makes. Everything else, llama.cpp's"
    echo "   internals, ggml and libc++, stays local to this library. */"
    echo "{"
    echo "  global:"
    for sym in "${EXPORTS[@]}"; do echo "    $sym;"; done
    echo "  local:"
    echo "    *;"
    echo "};"
  } > "$INJECT_DIR/exports.map"

  # A deferred call's arguments expand when it runs, so the path is literal.
  cat > "$INJECT_DIR/project-include.cmake" << EOF
cmake_language(DEFER DIRECTORY "\${CMAKE_SOURCE_DIR}"
  CALL include "$INJECT_DIR/link.cmake")
EOF

  cat > "$INJECT_DIR/link.cmake" << EOF
# Everything compiles with hidden visibility (CMAKE_*_VISIBILITY_PRESET), so
# ggml cannot be exported even by mistake. The llama target, which defines the
# C API, keeps default visibility (a static build leaves LLAMA_API empty); the
# version script then narrows its exports to the list above.
set_target_properties(llama PROPERTIES
  C_VISIBILITY_PRESET default
  CXX_VISIBILITY_PRESET default)

# llama's objects go in as plain objects, every other library as an archive.
# --exclude-libs,ALL makes everything that comes from an archive (ggml, libc++,
# libunwind) local, so only symbols defined in these objects can be exported,
# and of those the version script exports only the list. --gc-sections then
# drops whatever those exports do not reach.
add_library($LIB_NAME SHARED \$<TARGET_OBJECTS:llama>)
# For the transitive link dependencies; the archive's own members are never
# pulled in for what the objects above already define.
target_link_libraries($LIB_NAME PRIVATE llama)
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

  PREFIX_MAP="-ffile-prefix-map=$SRC_DIR=llama.cpp -ffile-prefix-map=$WORK_DIR=. -ffile-prefix-map=$NDK_DIR=ndk"
  COMMON_FLAGS="-ffunction-sections -fdata-sections $PREFIX_MAP"

  log "configuring ($ABI, $ANDROID_PLATFORM, $CPU_ARCH)"
  # CMAKE_POLICY_VERSION_MINIMUM lets CMake 4 configure older
  # cmake_minimum_required calls. GGML_OPENMP=OFF covers ggml; find_package(OpenMP)
  # is switched off outright so nothing else picks up the NDK's libomp. The build
  # number and commit are passed in so the configure step reads nothing from git.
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
    "-DCMAKE_PROJECT_llama.cpp_INCLUDE=$INJECT_DIR/project-include.cmake" \
    -DCMAKE_DISABLE_FIND_PACKAGE_OpenMP=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_BUILD_NUMBER="${LLAMA_TAG#b}" \
    -DLLAMA_BUILD_COMMIT="${LLAMA_COMMIT:0:7}" \
    -DLLAMA_BUILD_COMMON=OFF \
    -DLLAMA_BUILD_TESTS=OFF \
    -DLLAMA_BUILD_TOOLS=OFF \
    -DLLAMA_BUILD_EXAMPLES=OFF \
    -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_APP=OFF \
    -DLLAMA_BUILD_UI=OFF \
    -DLLAMA_OPENSSL=OFF \
    -DGGML_NATIVE=OFF \
    -DGGML_CPU_ARM_ARCH="$CPU_ARCH" \
    -DGGML_OPENMP=OFF \
    -DGGML_CCACHE=OFF \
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
  check_cpu_instructions "$STRIPPED" "$variant" "$LLVM_BIN" "build-llama-android"

  gzip -n -9 -c "$UNSTRIPPED" > "$OUT_DIR/lib$LIB_NAME-$LLAMA_TAG-$ABI-unstripped.so.gz"
}

for variant in "${ANDROID_CPU_VARIANTS[@]}"; do
  build_variant "$variant"
done

# -- package ------------------------------------------------------------------

# llama.h and the ggml headers it includes; the bridge calls no ggml function
# (none is exported), it only needs their types.
cp "$SRC_DIR/include/llama.h" "$STAGE/include/llama/"
for header in ggml.h ggml-cpu.h ggml-backend.h ggml-alloc.h ggml-opt.h gguf.h; do
  cp "$SRC_DIR/ggml/include/$header" "$STAGE/include/llama/"
done
cp "$SRC_DIR/LICENSE" "$STAGE/LICENSE-llama.cpp.txt"

ASSET="llama-$LLAMA_TAG-android-$ABI.zip"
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
