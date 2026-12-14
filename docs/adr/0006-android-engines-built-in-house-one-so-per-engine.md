# Android engines are our own NDK builds, one isolated library per engine

On Android we build crispasr (v0.8.57), parakeet.cpp (with our mmap patch) and llama.cpp ourselves with the NDK. Each becomes one self-contained `.so` with its own ggml linked in statically, exporting only its engine's C API. ONNX Runtime comes from Microsoft's pinned `onnxruntime-android` Maven AAR. Gradle compiles only our thin JNI wrapper. The built libraries are pinned by sha256 in `scripts/vendor-manifest.ts`, hosted on `vendor-*-android` prereleases of this repo, and fetched and cached like the iOS xcframeworks. For Android only, this departs from ADR-0001's reliance on the unchanged upstream crispasr binary.

## Considered Options

- **Upstream Android prebuilts.** Rejected. crispasr's is aligned to 4 KB pages (Google refuses app updates without 16 KB support from February 2027), is missing its `libomp.so` and has no dotprod. llama.cpp's uses the same `libggml*.so` names as crispasr's, and two libraries with one name cannot ship side by side.
- **One shared ggml.** Rejected: crispasr, llama.cpp and parakeet.cpp pin different, diverging ggml versions.
- **Build every engine from source in Gradle on every build.** Rejected as the default because it is slow. whisper.rn and llama.rn also ship prebuilt cores and build from source only on request.
- **sherpa-onnx** (codictate#26). Rejected: it would be a second set of engines to maintain, with Speech Models that differ from iOS.

## Consequences

- Android's dynamic linker looks symbols up globally, so ggml symbols visible from more than one library would cross-bind between engines. The build fails if a library exports anything besides its C API.
- Libraries link with `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`, target `armv8.2-a+dotprod`, build without OpenMP, and are built for `arm64-v8a` only. CPU only: Vulkan is a separate, measured experiment.
- Phones without dotprod (Cortex-A53) would crash. A plain `armv8-a` build of each engine, chosen at load time, must be added before any public release.
- ONNX Runtime's AAR ships a telemetry content provider that would start at launch and send events to Microsoft. The build checks the AAR's sha256, takes only its classes and arm64-v8a libraries and never merges its manifest; telemetry is also switched off in code, as on iOS.
- The cohere and cohere_v2 backends have never been validated on Android, so each Speech Model is checked on a real phone.
- Android's crispasr carries one patch of ours (`third-party/crispasr/0001-reuse-language-detection-encode.patch`): with language `auto`, whisper reuses the language detection's encode of the first window instead of encoding it twice, with identical transcripts. iOS still runs the unchanged upstream binary.
- Android's llama.cpp carries one patch of ours (`third-party/llama.cpp/0001-cpu-flash-attn-batch-invariant.patch`): ggml's CPU flash attention reads every batch of two or more tokens with its tiled f32 kernel, not only batches of 64 or more (smaller ones were rounded to f16), and computes only a tile's real rows. A token's KV cells and logits then no longer depend on the batch that read it, so S1-mini reuses its whole cached prompt prefix with output identical to an uncached turn (ADR-0002). iOS still runs the unchanged upstream xcframework.
- Android's parakeet.cpp carries `third-party/parakeet.cpp/0002-capi-threads-and-backend-release.patch` beside the mmap patch: the C API gains a thread setting (it defaulted to 8) and a call that frees the backend's graph buffers when the last model is freed. Weights stay mapped from the file, so Parakeet V3's 647 MB cost no heap on a 3.8 GB phone; the warm-up reads the file once so the first transcription does not page it in from flash.
