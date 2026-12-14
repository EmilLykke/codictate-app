# iOS introduces optional English cleanup with S1-mini

iOS will offer Off and S1-mini by Superwhisper as its initial formatting choices. Qwen is outside this change: the reason for introducing S1-mini is its smaller model footprint and suitability for everyday transcript cleanup, not parity with every desktop Formatting Model.

Cleanup applies only to English and never switches to another model for an ineligible transcript. It must work for keyboard, Action Button and in-app Dictation, including destinations outside desktop app presets.

The small model download motivates this choice but does not establish the runtime memory budget. Speech recognition and cleanup residency, background execution and latency still need real-device validation before support can be claimed.

The default is standard written English with contractions retained. Users can select the model's supported writing styles. Codictate always sends the model's `lists` structure control so it can add bullets when the transcript calls for them and otherwise return prose. iOS does not need desktop app detection: general settings apply before each completed transcript is delivered.

There is no latency acceptance target. Users opt into S1-mini and decide whether its speed and output suit them. Live Transcription cleanup is outside this feature.

## Implementation requirements

- The native Host owns cleanup, model download and persisted selection so keyboard and Action Button dictation work without React Native running.
- Determine English eligibility, including Parakeet and automatic-language transcription. Preserve non-English or uncertain transcripts without model substitution. Detection cannot guarantee identifying every mixed-language transcript.
- A successful empty cleanup delivers no text. It is distinct from an inference failure, which preserves the transcript.
- Use the model's documented prompt and plain-text output contract, with its upstream name and distribution notices.
- Add the native runtime and sources through the existing config plugins. Validate compatibility with crispasr's existing native libraries and test memory, background execution and inference on an actual iPhone.

The implementation uses Apple's NaturalLanguage framework for automatic-language eligibility and a pinned llama.cpp xcframework for inference in the Host. The generic iPhoneOS build passes with llama and crispasr linked together, and the same Objective-C++ bridge passes real model tests using the runtime's macOS slice. Actual iPhone inference, memory pressure and background operation remain unvalidated on hardware.

## Android

Android runs the same prompt, limits and output checks (`src/main/cpp/s1mini.cpp`, `engine/formatting/`, `host/FormattingManager.kt`) on our own CPU build of llama.cpp at iOS's tag (ADR-0006). The weights run from the memory-mapped GGUF, not llama.cpp's repacked copy: repacking reads the prompt twice as fast but holds 420 MB of anonymous memory against 40 MB, on a 3.8 GB phone that may hold Parakeet V3 too. Instead of iOS's 2,048-token context, whose f16 KV cache alone would be 224 MB, a 512-token context (56 MB) stays loaded and keeps the system prompt cached between turns; a request too large for it runs in its own context sized to it. Reuse stops early enough that each turn decodes the same batches as an uncached turn, because ggml's CPU attention rounds differently below 64 tokens and full reuse changed some outputs. A turn gives S1-mini 20 s plus 80 ms a character, then delivers the transcript unformatted.

English eligibility uses the system's `TextClassifier.detectLanguage` (API 29+), the platform's on-device LangID model (CLD3's successor, run by Android System Intelligence or the ExtServices module), with the iOS thresholds and checks. Rejected: ML Kit Language ID, which bundles a model and Google's usage logging, and bundling a detector such as CLD3 or Lingua, which adds a native build or tens of MB the system detector made unnecessary: it kept every Danish, German and mixed test sentence but one unformatted and passed every English one (30 each). Android's detector splits short Danish between Danish and Norwegian, so the sentence and word-window checks count both as Danish. Where the system classifier is missing or off, every Auto-detect transcript stays unformatted.
