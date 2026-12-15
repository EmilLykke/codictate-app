// Pinned CrispASR release and the exact slices codictate-app keeps from it.
//
// `scripts/fetch-crispasr.ts` (which downloads and verifies) and
// `plugins/withCrispASR.ts` (which vendors the result into the generated ios/
// tree) both read this file, so the fetched artifact and the linked artifact
// cannot drift apart.
//
// On iOS crispasr is a prebuilt release asset verified by sha256; nothing is
// built from source. See docs/adr/0001-crispasr-as-the-ios-asr-harness.md for
// why. Android builds its own (see the Android section at the end, ADR-0006).

/**
 * CrispASR, the iOS ASR Harness. The same tag the desktop app pins (both moved
 * to v0.8.57 for Cohere Transcribe's cohere_v2 backend, codictate#118), so a
 * bug reproduces identically on either.
 */
export const CRISPASR_VERSION = "v0.8.57";

export const CRISPASR_RELEASE_BASE = `https://github.com/CrispStrobe/CrispASR/releases/download/${CRISPASR_VERSION}`;

export interface VendorArchive {
  /** Asset file name inside the pinned release. */
  asset: string;
  /** sha256 of the asset, as published by the GitHub release asset digest. */
  sha256: string;
}

/**
 * The official xcframework, ~690 MB across seven platform slices plus a dSYM
 * per slice. The fetch script keeps two slices and no dSYM, which is roughly
 * 4% of the archive; the rest never lands on disk.
 */
export const CRISPASR_XCFRAMEWORK_ARCHIVE: VendorArchive = {
  asset: `crispasr-${CRISPASR_VERSION}-xcframework.zip`,
  sha256: "027cd78b1567ec322726bed0ea9bef61a254cc3b1d62e165897a4549e933ef58",
};

export const CRISPASR_XCFRAMEWORK_NAME = "crispasr.xcframework";

/**
 * The two `LibraryIdentifier`s kept from the archive. Everything else
 * (`macos-*`, `tvos-*`, `xros-*`, and every dSYM) is discarded, and the
 * xcframework's `Info.plist` is rewritten so `AvailableLibraries` lists only
 * these two - Xcode errors on a slice the plist promises but the bundle lacks.
 */
export const CRISPASR_IOS_SLICES = [
  "ios-arm64",
  "ios-arm64_x86_64-simulator",
] as const;

export interface CrispASRSourceHeader {
  /** File name under the tag's `src/`, and in `vendors/crispasr/include/`. */
  name: string;
  /** A declaration the header must contain, so an error page is never written. */
  declares: string;
}

/**
 * The framework ships `crispasr.h`, `ggml*.h` and `gguf.h` in `Headers/`, but
 * not the backend headers the bridges call: `cohere.h` (the cohere backend,
 * hviske's) and `cohere_v2.h` (the cohere_v2 backend, Cohere Transcribe's).
 * They are fetched from the same tag so the headers and the binary cannot
 * disagree.
 */
export const CRISPASR_SOURCE_HEADERS: readonly CrispASRSourceHeader[] = [
  { name: "cohere.h", declares: "cohere_transcribe" },
  { name: "cohere_v2.h", declares: "cohere_v2_transcribe_ex" },
];

export function crispasrSourceHeaderUrl(name: string): string {
  return `https://raw.githubusercontent.com/CrispStrobe/CrispASR/${CRISPASR_VERSION}/src/${name}`;
}

// -- vendors/ layout, relative to the project root ---------------------------
//
// `vendors/` is gitignored: it is a fetched artifact, never committed.

export const CRISPASR_VENDOR_DIR = "vendors/crispasr";

export const CRISPASR_VENDOR_XCFRAMEWORK = `${CRISPASR_VENDOR_DIR}/${CRISPASR_XCFRAMEWORK_NAME}`;

export const CRISPASR_VENDOR_INCLUDE_DIR = `${CRISPASR_VENDOR_DIR}/include`;

/** Written last by the fetch script, so an interrupted run re-downloads. */
export const CRISPASR_VENDOR_VERSION_STAMP = `${CRISPASR_VENDOR_DIR}/.version`;

// llama.cpp is a separate dynamic framework from crispasr. Both export ggml,
// but Mach-O's two-level namespace keeps each framework's internal references
// bound to its own image; S1-mini uses llama while ASR stays on crispasr.
// b9999 is intentionally pinned instead of the newer b10470 used by the CLI
// smoke harness: b10470's official xcframework dropped the iOS Simulator
// slice, while Codictate and crispasr support both device and Simulator.
export const LLAMA_VERSION = "b9999";
export const LLAMA_XCFRAMEWORK_ARCHIVE: VendorArchive = {
  asset: `llama-${LLAMA_VERSION}-xcframework.zip`,
  sha256: "edc986f1e646d69fc331074a57b909082e9172c0bb09eef06ade6afdf4496c5a",
};
export const LLAMA_RELEASE_BASE = `https://github.com/ggml-org/llama.cpp/releases/download/${LLAMA_VERSION}`;
export const LLAMA_XCFRAMEWORK_NAME = "llama.xcframework";
export const LLAMA_IOS_SLICES = [
  "ios-arm64",
  "ios-arm64_x86_64-simulator",
] as const;
export const LLAMA_VENDOR_DIR = "vendors/llama";
export const LLAMA_VENDOR_XCFRAMEWORK = `${LLAMA_VENDOR_DIR}/${LLAMA_XCFRAMEWORK_NAME}`;
export const LLAMA_VENDOR_VERSION_STAMP = `${LLAMA_VENDOR_DIR}/.version`;

// parakeet.cpp runs the Speech Models ekko, Parakeet V3 and Fluid Speech Pro.
// Upstream publishes no iOS artifact, so scripts/build-parakeet-xcframework.sh
// builds a dynamic xcframework from the pinned tag, with our mmap patch
// (third-party/parakeet.cpp/0001-mmap-weights-zero-copy-metal.patch, see
// docs/adr/0004-parakeet-runs-on-parakeet-cpp.md) applied, and the zip lives on
// a vendor-scoped prerelease of this repo. ggml is linked in privately: the
// framework exports only `parakeet_capi_*`, so it cannot bind to crispasr's or
// llama's ggml.
// To bump: change the tag and commit in the build script (or the patch), run
// it, upload the zip to a new `vendor-parakeet.cpp-<tag>[-<suffix>]`
// prerelease, then update these pins. The release tag carries a suffix when
// the same upstream tag is rebuilt with a different patch.
export const PARAKEET_VERSION = "v0.6.1";
export const PARAKEET_RELEASE_TAG = `vendor-parakeet.cpp-${PARAKEET_VERSION}-mmap`;
export const PARAKEET_RELEASE_BASE = `https://github.com/EmilLykke/codictate-app/releases/download/${PARAKEET_RELEASE_TAG}`;
export const PARAKEET_XCFRAMEWORK_ARCHIVE: VendorArchive = {
  asset: `parakeet-${PARAKEET_VERSION}-ios-xcframework.zip`,
  sha256: "989e2e26783d23092304a9064d1530faaf6ac546b44cca655bb57e9b526a058e",
};
export const PARAKEET_XCFRAMEWORK_NAME = "parakeet.xcframework";
export const PARAKEET_IOS_SLICES = [
  "ios-arm64",
  "ios-arm64_x86_64-simulator",
] as const;
export const PARAKEET_VENDOR_DIR = "vendors/parakeet";
export const PARAKEET_VENDOR_XCFRAMEWORK = `${PARAKEET_VENDOR_DIR}/${PARAKEET_XCFRAMEWORK_NAME}`;
export const PARAKEET_VENDOR_VERSION_STAMP = `${PARAKEET_VENDOR_DIR}/.version`;
/**
 * The asset is our own build, so a rebuild could replace it under the same tag.
 * Stamping the digest as well as the tag makes a re-pin refetch.
 */
export const PARAKEET_STAMP = `${PARAKEET_VERSION} ${PARAKEET_XCFRAMEWORK_ARCHIVE.sha256}`;

// ONNX Runtime runs the ekko-pnc Punctuation Model, CPU execution provider
// only. 1.30.0 matches desktop's onnxruntime-node. This is Microsoft's prebuilt
// CocoaPods archive; its xcframework is a *static* framework, so it is linked
// into the app binary and never embedded.
//
// The archive is hosted on a vendor-scoped prerelease of this repo, because
// download.onnxruntime.ai stopped serving it (2026-11-24: a certificate for
// *.azureedge.net, then 404). The zip holds only the iOS slices, extracted on
// 2026-10-30 from Microsoft's pod-archive-onnxruntime-c-1.30.0.zip, which was
// verified against sha256 e6f1670c...a2ea. Microsoft published no checksum for
// that archive. The SPM Package.swift (microsoft/onnxruntime-swift-package-manager)
// stops at 1.24.2, whose pinned checksum f7100a99...0b54 did match
// download.onnxruntime.ai.
// To bump: extract the iOS slices from Microsoft's new archive, zip
// `onnxruntime.xcframework/`, upload it to a new `vendor-onnxruntime-<version>`
// prerelease, then update these pins.
export const ONNXRUNTIME_VERSION = "1.30.0";
export const ONNXRUNTIME_ARCHIVE_URL = `https://github.com/EmilLykke/codictate-app/releases/download/vendor-onnxruntime-${ONNXRUNTIME_VERSION}/onnxruntime-${ONNXRUNTIME_VERSION}-ios-xcframework.zip`;
export const ONNXRUNTIME_ARCHIVE_SHA256 =
  "08b490a96d5660bab95a250c99453b5b5670d4c20b69f860f5022296ba691bf0";
export const ONNXRUNTIME_XCFRAMEWORK_NAME = "onnxruntime.xcframework";
/** The archive also has `macos-arm64_x86_64`, which the fetch drops. */
export const ONNXRUNTIME_IOS_SLICES = [
  "ios-arm64",
  "ios-arm64_x86_64-simulator",
] as const;
/** System frameworks the onnxruntime-c podspec declares for iOS. */
export const ONNXRUNTIME_SYSTEM_FRAMEWORKS = [
  "CoreFoundation",
  "Foundation",
  "Network",
  "Security",
  "SystemConfiguration",
  "UIKit",
] as const;
export const ONNXRUNTIME_VENDOR_DIR = "vendors/onnxruntime";
export const ONNXRUNTIME_VENDOR_XCFRAMEWORK = `${ONNXRUNTIME_VENDOR_DIR}/${ONNXRUNTIME_XCFRAMEWORK_NAME}`;
export const ONNXRUNTIME_VENDOR_VERSION_STAMP = `${ONNXRUNTIME_VENDOR_DIR}/.version`;

// -- Android -----------------------------------------------------------------
//
// crispasr on Android is our own NDK build (docs/adr/0006): one self-contained
// `libcodictate_crispasr.so` per ABI with ggml and libc++ linked in privately,
// exporting only `whisper_*` and `cohere_*`. scripts/build-crispasr-android.sh
// builds it from the same tag as iOS (CRISPASR_VERSION); the zip lives on a
// vendor-scoped prerelease of this repo and scripts/fetch-crispasr-android.ts
// extracts it into vendors/android/, where the Expo module's CMakeLists
// (modules/codictate-dictation/android/src/main/cpp/) imports it.
// Every Android engine library comes in two CPU variants, both in the zip and
// both shipped (scripts/android-cpu-variants.sh): tuned,
// `libcodictate_<engine>.so` (armv8.2-a+dotprod), and baseline,
// `libcodictate_<engine>_v80.so` (armv8-a, for ARMv8.0 CPUs such as
// Cortex-A53-only phones). The app loads one by the CPU's features
// (EngineLibraries.kt).
// The build applies our patch (third-party/crispasr/, pinned below): with
// language auto, whisper_full reuses the language detection's encode of the
// first window instead of encoding it twice.
// To bump: change the tag and commits in the build script (or the patch), run
// it, upload the zip (and the unstripped .so.gz) to a new
// `vendor-crispasr-android-<tag>-r<n>` prerelease, then update these pins. The
// release tag's -r<n> moves whenever the same upstream tag is rebuilt
// differently; old releases stay up.

/** The only ABI built; ADR-0006. Matches the module's `abiFilters`. */
export const ANDROID_ABIS = ["arm64-v8a"] as const;

export const ANDROID_VENDOR_DIR = "vendors/android";

/**
 * sha256 of third-party/crispasr/0001-reuse-language-detection-encode.patch.
 * build-crispasr-android.sh reads this line and refuses any other patch.
 */
export const CRISPASR_ANDROID_PATCH_SHA256 =
  "46a61862c559f4b61950e2d0b4640a8f7fe4ea46ae0b5112b69ac6d17f236f1f";

export const CRISPASR_ANDROID_RELEASE_TAG = `vendor-crispasr-android-${CRISPASR_VERSION}-r3`;
export const CRISPASR_ANDROID_RELEASE_BASE = `https://github.com/EmilLykke/codictate-app/releases/download/${CRISPASR_ANDROID_RELEASE_TAG}`;
export const CRISPASR_ANDROID_ARCHIVE: VendorArchive = {
  asset: `crispasr-${CRISPASR_VERSION}-android-arm64-v8a.zip`,
  sha256: "28c9f43a078588b2e62dcda05529257f620ec7316c5b9d8372343a2a473e6f85",
};
/** The tuned and the baseline variant, both under `vendors/android/<abi>/`. */
export const CRISPASR_ANDROID_LIBRARIES = [
  "libcodictate_crispasr.so",
  "libcodictate_crispasr_v80.so",
] as const;
/** The headers the JNI includes, under `vendors/android/include/crispasr/`. */
export const CRISPASR_ANDROID_HEADERS = [
  "crispasr.h",
  "cohere.h",
  "cohere_v2.h",
  "ggml.h",
  "ggml-cpu.h",
  "ggml-backend.h",
  "ggml-alloc.h",
] as const;
export const CRISPASR_ANDROID_INCLUDE_DIR = `${ANDROID_VENDOR_DIR}/include/crispasr`;
/**
 * Our own build, so a rebuild could replace it under the same tag. Stamping the
 * digest as well as the tag makes a re-pin refetch. vendors/android/ is shared
 * with the other Android engines, so each one has its own stamp.
 */
export const CRISPASR_ANDROID_VENDOR_VERSION_STAMP = `${ANDROID_VENDOR_DIR}/.crispasr-version`;
export const CRISPASR_ANDROID_STAMP = `${CRISPASR_VERSION} ${CRISPASR_ANDROID_ARCHIVE.sha256}`;

// parakeet.cpp on Android is our own NDK build too (docs/adr/0006): one
// self-contained `libcodictate_parakeet.so` per ABI with ggml and libc++ linked
// in privately, exporting only `parakeet_capi_*`. scripts/build-parakeet-android.sh
// builds it from the same tag and commit as iOS (PARAKEET_VERSION) with two
// patches of ours, pinned below: the iOS mmap patch (ADR-0004; on the CPU the
// mapped GGUF is the weight buffer) and two C API calls,
// `parakeet_capi_set_threads` (the CLI's --threads) and
// `parakeet_capi_release_backend` (frees the graph buffers the process-wide
// backend keeps after the last model is freed). scripts/fetch-parakeet-android.ts extracts the zip
// into vendors/android/ beside crispasr's library.
// To bump: change the tag and commits in the build script (or a patch), run
// it, upload the zip (and the unstripped .so.gz) to a new
// `vendor-parakeet.cpp-android-<tag>-r<n>` prerelease, then update these pins.

/**
 * sha256 of third-party/parakeet.cpp/0001-mmap-weights-zero-copy-metal.patch.
 * build-parakeet-android.sh reads this line and refuses any other patch.
 */
export const PARAKEET_ANDROID_MMAP_PATCH_SHA256 =
  "e403b4e41cae64a85c7904ff8090e98555915646fddf6e4e9ab22911ef460172";

/**
 * sha256 of third-party/parakeet.cpp/0002-capi-threads-and-backend-release.patch, read
 * the same way.
 */
export const PARAKEET_ANDROID_CAPI_PATCH_SHA256 =
  "6f9de45b31a85c56ed3543abb72db3d4fcc74ade7ec3beddfc6a01b324adef6f";

export const PARAKEET_ANDROID_RELEASE_TAG = `vendor-parakeet.cpp-android-${PARAKEET_VERSION}-r2`;
export const PARAKEET_ANDROID_RELEASE_BASE = `https://github.com/EmilLykke/codictate-app/releases/download/${PARAKEET_ANDROID_RELEASE_TAG}`;
export const PARAKEET_ANDROID_ARCHIVE: VendorArchive = {
  asset: `parakeet-${PARAKEET_VERSION}-android-arm64-v8a.zip`,
  sha256: "aa09592f0082d8add256f9ff9a93f96fd0bfb986cf4149ca4565ec26d3f935ff",
};
/** The tuned and the baseline variant, both under `vendors/android/<abi>/`. */
export const PARAKEET_ANDROID_LIBRARIES = [
  "libcodictate_parakeet.so",
  "libcodictate_parakeet_v80.so",
] as const;
/** The header the JNI includes, under `vendors/android/include/parakeet/`. */
export const PARAKEET_ANDROID_HEADERS = ["parakeet_capi.h"] as const;
export const PARAKEET_ANDROID_INCLUDE_DIR = `${ANDROID_VENDOR_DIR}/include/parakeet`;
export const PARAKEET_ANDROID_VENDOR_VERSION_STAMP = `${ANDROID_VENDOR_DIR}/.parakeet-version`;
export const PARAKEET_ANDROID_STAMP = `${PARAKEET_VERSION} ${PARAKEET_ANDROID_ARCHIVE.sha256}`;

// llama.cpp on Android runs S1-mini, the optional English Formatting Model
// (ADR-0002). It is our own NDK build too (docs/adr/0006): one self-contained
// `libcodictate_llama.so` per ABI with ggml and libc++ linked in privately,
// exporting only the llama_* calls the JNI bridge makes (the list is in the
// build script, which fails on any other export). scripts/build-llama-android.sh
// builds it from iOS's tag (LLAMA_VERSION) with one patch of ours, pinned
// below: ggml's CPU flash attention reads every prompt batch with the same f32
// kernel, so S1-mini's cached prompt prefix gives the output a whole prompt
// gives. scripts/fetch-llama-android.ts extracts the zip into vendors/android/
// beside the other engines' libraries.
// To bump: change the tag and commit in the build script (or the patch), run
// it, upload the zip (and the unstripped .so.gz) to a new
// `vendor-llama.cpp-android-<tag>` prerelease (`-r<n>` when the same tag is
// rebuilt differently), then update these pins.

/**
 * sha256 of third-party/llama.cpp/0001-cpu-flash-attn-batch-invariant.patch.
 * build-llama-android.sh reads this line and refuses any other patch.
 */
export const LLAMA_ANDROID_FA_PATCH_SHA256 =
  "a73a5bbe06b2a2abd8295da96b022bf6949ffc8687884cf34be562b1ea82c012";

export const LLAMA_ANDROID_RELEASE_TAG = `vendor-llama.cpp-android-${LLAMA_VERSION}-r4`;
export const LLAMA_ANDROID_RELEASE_BASE = `https://github.com/EmilLykke/codictate-app/releases/download/${LLAMA_ANDROID_RELEASE_TAG}`;
export const LLAMA_ANDROID_ARCHIVE: VendorArchive = {
  asset: `llama-${LLAMA_VERSION}-android-arm64-v8a.zip`,
  sha256: "9c357bb69e65c4acd1d5d775f63f6229667a72450eb85f22869598dcf1936189",
};
/** The tuned and the baseline variant, both under `vendors/android/<abi>/`. */
export const LLAMA_ANDROID_LIBRARIES = [
  "libcodictate_llama.so",
  "libcodictate_llama_v80.so",
] as const;
/** The headers the JNI includes, under `vendors/android/include/llama/`. */
export const LLAMA_ANDROID_HEADERS = [
  "llama.h",
  "ggml.h",
  "ggml-cpu.h",
  "ggml-backend.h",
  "ggml-alloc.h",
  "ggml-opt.h",
  "gguf.h",
] as const;
export const LLAMA_ANDROID_INCLUDE_DIR = `${ANDROID_VENDOR_DIR}/include/llama`;
export const LLAMA_ANDROID_VENDOR_VERSION_STAMP = `${ANDROID_VENDOR_DIR}/.llama-version`;
export const LLAMA_ANDROID_STAMP = `${LLAMA_VERSION} ${LLAMA_ANDROID_ARCHIVE.sha256}`;
