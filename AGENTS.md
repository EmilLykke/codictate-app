# codictate-app

Expo + React Native iOS app. On-device speech-to-text with two ASR Harnesses: crispasr (v0.8.57, the desktop app's tag) runs Whisper base, the Danish hviske and Cohere Transcribe 2 Nano; parakeet.cpp (with our mmap patch, ADR-0004) runs Parakeet V3 (NVIDIA's original Parakeet TDT 0.6B v3), Fluid Speech Pro (FluidVoice's fine-tune of Parakeet) and the Danish ekko (always followed by the ekko-pnc Punctuation Model on ONNX Runtime). No cloud transcription.

## Building

Never run prebuild just to edit Swift files; build directly in Xcode or `expo run:ios`. Prebuild is only needed when `app.config.ts`, config plugins, or native module setup changes. Since SDK 57 `expo prebuild` deletes and recreates `ios/` every run (`--no-clean` keeps it), so the plugins must produce a working project from an empty `ios/` in one pass.

**Never edit files inside `ios/` directly.** Prebuild regenerates the entire `ios/` folder, wiping any direct edits. Always edit the source of truth:
- Swift source files → `targets/codictateapp/` (copied into `ios/` by `withKeyboardExtension` plugin)
- AppDelegate and SceneDelegate modifications → `plugins/withKeyboardExtension.ts` (string patches on Expo's SDK 58 template; prebuild fails loudly when an anchor is missing)
- Widget files → `targets/widgets/`
- Expo module native code → `modules/codictate-dictation/ios/`

```bash
bun run prebuild:ios   # recreate ios/ from app.config.ts (clean)
bun run ios            # expo run:ios
```

**Launch (scene life cycle, SDK 58):** `AppDelegate.didFinishLaunching` runs `KeyboardHostRecorder.bootstrap()` on every launch and only creates the React Native factory. `SceneDelegate` starts React Native when its scene first enters the foreground, never on a background launch (Action Button intent, background download relaunch). Host deep links (`keyboard-record`, `keyboard-session`, `dictation`) go to `AppDelegate.handleHostDeepLink` and never reach JS; `SceneDelegate` filters them out of warm links.

Plugin order matters: Expo runs mods in reverse registration order, so inner wrappers in `app.config.ts` run later. `withKeyboardExtension` registers the keyboard target last so it exists before its other mods. `withFormattingAU` (the Dictation AU) is innermost, so it runs last and finds the crispasr, llama, parakeet and onnxruntime references to link (were it first, those plugins would find a reference and skip embedding their framework in the app), the keyboard target and the app's shared sources.

## Architecture

**App Group**: `group.app.codictate` -- shared container for UserDefaults state and every Speech Model's files.

**Entry points:**
- Main app (JS + `KeyboardHostRecorder.swift`) -- in-app dictation
- `CodictateDictationKeyboard` extension -- system keyboard with a Dictate button. It dictates by itself on the In-keyboard path with every Speech Model (`InKeyboardDictation.swift`: `getUserMedia` in a hidden `WKWebView` writes a WAV to the App Group's `KeyboardRecordings/`). Every Speech Model runs in the Dictation AU; the keyboard transcribes nothing itself. When the In-keyboard path is not eligible it triggers the Host (Warm or Cold path)
- `CodictateFormattingAU` extension -- the Dictation AU (`targets/CodictateFormattingAU/`, wired by `plugins/withFormattingAU.ts`; target and bundle id keep their old Formatting AU name): an `aufx` Audio Unit (`com.apple.AudioUnit-UI`, no interface, no memory ceiling) that the keyboard instantiates out of process (`KeyboardDictationAUClient.swift`). It transcribes In-keyboard turns of every Speech Model with the Host's own `TranscriptionPipeline`, engines and bridges (`DictationAUSpeech.swift` keeps one engine loaded and falls back to the CPU for the rest of its process when Metal fails), restores ekko's punctuation and formats with S1-mini. It compiles the Host's files listed in `HOST_SOURCES` in `withFormattingAU.ts` (the same files, not copies), links the app's dynamic `crispasr`, `parakeet` and `llama` xcframeworks (embedded once, in the app, loaded through `@executable_path/../../Frameworks`) and the static `onnxruntime`. The keyboard needs the `inter-app-audio` entitlement, without which iOS hides the AU from it. Messages: `DictationAUContract.swift` (compiled into both; `prewarm {variant}`, `transcribe`, `poll`, `cancel`, `unload`). Both write `[Keyboard]` / `[DictationAU]` lines to `<App Group>/Library/Logs/keyboard.log` (`AppGroupLog.swift`), pulled with `xcrun devicectl device copy from --domain-type appGroupDataContainer --domain-identifier group.app.codictate --source Library/Logs/keyboard.log`
- `AudioRecordingIntent` -- Action Button / Shortcuts

**Recording flow:** keyboard (Warm or Cold path; the In-keyboard path writes no phase and never involves the Host) or intent writes phase=start to App Group, main app picks it up via Darwin notification or deep link, records with `AVAudioRecorder` at 16 kHz, then routes through `TranscriptionEngine` protocol to `WhisperEngine`, `CohereEngine`, `CohereTranscribeEngine` or one of two `ParakeetCppEngine`s (Parakeet V3 and Fluid Speech Pro, or ekko; ekko's text then goes through `PunctuationRestorer`), runs S1-mini formatting when eligible, writes transcript back to App Group. The steps after recording are `TranscriptionPipeline` (`admit`: Language Lock and Dictation Readiness; `transcribe`: engine, Punctuation Restoration, S1-mini), shared by the Host and the Dictation AU. On the In-keyboard path the Dictation AU is prewarmed with the Speech Model and S1-mini when the turn starts, so they load while the user speaks. Then one `transcribe` request with the WAV's App Group path; the AU replies `transcribed` (text, or empty for no speech), `blocked` or `failed`, and reports `formatting` with the unformatted text while S1-mini runs, which the keyboard inserts if formatting runs out of time. Its timeout scales with the audio (`KeyboardDictationAUClient.transcriptionTimeout`); a failure or timeout shows "Transcription failed" and sets the In-keyboard path aside for that Speech Model in the keyboard process.

**Recordings.** Every Host turn records one WAV into `KeyboardRecordings/` (`host-` in the app, `intent-` from the Action Button, `kbd-` from the Warm and Cold paths). As on Android (`HostRecorder.deleteOldRecordings`), a turn that starts recording deletes the Host's earlier ones except one still recording or being transcribed (`KeyboardHostRecorder.deleteEarlierRecordings`, with every transcription going through `KeyboardHostRecorder.transcribeWav`), and `bootstrap()` deletes leftovers except the newest. The In-keyboard path's `kbd-local-` files are the keyboard's own, which deletes them; the Host never touches them. The folder and every downloaded model file (Speech Models, ekko-pnc, S1-mini) are excluded from iCloud Backup (`ModelManager.excludeFromBackup`); App Group settings are still backed up.

**ASR engines (TranscriptionEngine protocol):**
- `WhisperEngine` -- wraps the existing `WhisperBridge` (ObjC++). Loads `ggml-base-q5_1.bin` (or `ggml-base.en-q5_1.bin`) from the App Group container. Asks crispasr for Metal on device (`WhisperBridge.usesGPU`), CPU on the simulator.
- `CohereEngine` -- wraps `CohereBridge` (ObjC++) on crispasr's cohere backend. Runs the Danish hviske GGUF slice by slice (`AudioSlicer.Options.hviske`: ekko's pause rule, and any pause over 700 ms ends a slice), never the whole recording in one call: hviske writes about one utterance per decode and drops the speech on one side of a long pause. Android's `CohereEngine.kt` does the same.
- `CohereTranscribeEngine` -- wraps `CohereV2Bridge` (ObjC++) on crispasr's cohere_v2 backend (`cohere_v2.h`, fetched from the tag beside `cohere.h`). Runs Cohere Transcribe 2 Nano, always in the clean transcript mode, with the picker id mapped to its language code (`auto` stays `auto` and the model detects). Not warmed in the Host, like hviske; freed on a memory warning, like ekko and Parakeet.
- `ParakeetCppEngine` -- wraps `EkkoBridge` (ObjC++) on parakeet.cpp's C API; one instance per Speech Engine (`.ekko`, `.parakeet`); the Speech Model is an argument of every call, never engine state (`running(_:)` hands the pipeline a `TranscriptionEngine` bound to one). Runs a GGUF slice by slice (`AudioSlicer`; ekko with its 128-frame attention context, Parakeet V3 and Fluid Speech Pro with the defaults), Metal on device, CPU on the simulator, and logs `[Parakeet]` timing lines for Parakeet V3 and Fluid Speech Pro. ekko's Raw Transcript is lowercase and unpunctuated, so the router always passes it through `PunctuationRestorer` (ekko-pnc on ONNX Runtime via `EkkoPncBridge`), which never fails a Dictation. Loaded while the user speaks. Parakeet V3 and Fluid Speech Pro take no language input, no Punctuation Restoration and no ITN.

Engine selection is stored in UserDefaults under `preferredModelVariant` (App Group). Default is `base`. Retired ids (`parakeet_cpp`, the test build) are remapped at launch by `ModelManager.migrateSpeechModelsIfNeeded()` (`SpeechModelCatalog.Variant.retiredIds`); until then every reader of the stored id (Host, keyboard, Expo module) maps them too, through `Variant(storedId:)`, never `Variant(rawValue:)`. The `TranscriptionRouter` class in `KeyboardHostRecorder.swift` reads this preference and dispatches to the correct engine.

**Settings with two writers.** `preferredModelVariant` and `formattingModel` (`"s1-mini"` or `"off"`) are written by the Expo module (`setPreferredModel`, `setFormattingModel`) and by the keyboard's model panel (`SpeechModelSwitcher.swift`, wired in `KeyboardViewController`), which writes the same values and leaves `formattingStyle` and `formattingContext` alone. After its write the keyboard posts the Darwin notification `app.codictate.keyboard.speechModelChanged` or `app.codictate.keyboard.formattingChanged`. A running Host (`KeyboardHostRecorder.installNotificationObservers`) republishes Dictation Readiness and posts `codictate.speechModel.changed`, or posts `codictate.formatting.settingsChanged` (`FormattingManager` frees S1-mini when it is off); the Expo module forwards them to JS as `onPreferredModelChange` and `onFormattingSettingsChange`. A suspended Host misses the Darwin notification, so the JS hooks that show either setting (`use-model-management`, `use-native-model`, `use-formatting-settings`) also re-read on every foreground. Anything new that reads these settings in JS must do the same.

## Speech Models

Adding one, here or on desktop, follows the `add-speech-model` skill in `../codictate/.agents/skills/add-speech-model/SKILL.md`.

| Variant | Engine | Storage | Size | Hardware |
|---|---|---|---|---|
| `parakeet` | Parakeet V3: NVIDIA Parakeet TDT 0.6B v3 q4_k (parakeet.cpp) | `parakeet-tdt-0.6b-v3-q4_k.gguf` (App Group) | ~675 MB | GPU (Metal) |
| `fluid_speech_pro` | Fluid Speech Pro: FluidVoice's Parakeet fine-tune q4_k (parakeet.cpp) | `fluid-speech-pro-q4_k.gguf` (App Group) | ~675 MB | GPU (Metal) |
| `base` | Whisper base-q5_1 | `ggml-base-q5_1.bin` (App Group) | ~57 MB | GPU (Metal) |
| `base_en` | Whisper base.en-q5_1 | `ggml-base.en-q5_1.bin` (App Group) | ~57 MB | GPU (Metal) |
| `hviske` | hviske-v5-tiny q5_0 (crispasr) | `hviske-v5-tiny-q5_0.gguf` (App Group) | ~181 MB | GPU (Metal) |
| `ekko` | ekko-v1-tiny q5_0 (parakeet.cpp) + ekko-pnc (ONNX Runtime) | `ekko-v1-tiny-q5_0.gguf` + `ekko-pnc/` (App Group) | ~152 MB | GPU (Metal) + CPU |
| `cohere_transcribe_2_nano` | Cohere Transcribe 2 Nano q4_k (crispasr cohere_v2) | `cohere-transcribe-2-nano-q4_k.gguf` (App Group) | ~284 MB | GPU (Metal) |

Parakeet V3 and Fluid Speech Pro download from their Mirrors (`huggingface.co/emillykkegrann/parakeet-tdt-0.6b-v3-GGUF` and `fluid-speech-pro-GGUF`, pinned commits) and install only if size and sha256 match the pin. Builds before parakeet.cpp kept Parakeet as FluidAudio's Core ML models in `<App Group>/FluidAudio/` (and older ones in Application Support) with `parakeetModelReady`, `parakeetPreparedBuild` and `parakeetPreparing` flags: `ModelManager.removeFluidAudioParakeetIfReplaced()` deletes all of that, but only once a Parakeet V3 or Fluid Speech Pro GGUF is installed with a verified sha256 (the `speechModelVerifiedSha256.<variant>` App Group key the download writes after its check; a GGUF from before that key is hashed once in the background), at launch and right after such a download, and deleting Parakeet from the app removes it too. Deleting a Speech Model posts `codictate.model.willDelete` first, so the Host's `TranscriptionRouter` releases the engine holding it. Whisper models are downloaded from `https://huggingface.co/ggerganov/whisper.cpp/resolve/main/` into the App Group container. hviske downloads from its Mirror (`huggingface.co/emillykkegrann/hviske-v5-tiny-GGUF`) at a pinned commit and installs only if size and sha256 match the pin. Cohere Transcribe 2 Nano downloads with no Mirror, straight from `huggingface.co/cstr/cohere-transcribe-2.0-nano-GGUF` at a pinned commit (codictate's ADR-0014), and installs only if size and sha256 match the pin. Its Language Lock is a list of 14 languages (no Danish) that still accepts Auto-detect. ekko downloads its GGUF and ekko-pnc's three runtime files from their Mirrors at pinned commits, all at once with one progress value, and installs a file only if its size and sha256 match the pin. It is ready only with all four on disk, and deleting it deletes both parts.

## TranscriptionEngine -- files that must stay consistent

The engine abstraction lives in `targets/codictateapp/`:
- `TranscriptionEngine.swift` -- protocol with `func transcribe(wavPath: String, languageId: String) async throws -> String`, `ModelPathProvider` (engines never download themselves: the Host passes `ModelManager.ensureModel`, the Dictation AU the installed file only) and `TranscriptionEngineError.noSpeech`
- `TranscriptionPipeline.swift` -- the steps after recording, shared by the Host's `TranscriptionRouter` and the Dictation AU
- `SpeechModelCatalog.swift` -- the Speech Models (`ModelManager.Variant` is an alias) and their on-disk readiness; compiled into the Host, the keyboard and the Dictation AU
- `DictationReadinessState.swift` -- Dictation Readiness's verdict and rule; compiled into the Host and the Dictation AU
- `WhisperEngine.swift` -- WhisperBridge wrapper
- `CohereEngine.swift` -- CohereBridge wrapper (hviske)
- `CohereTranscribeEngine.swift` -- CohereV2Bridge wrapper (Cohere Transcribe 2 Nano)
- `ParakeetCppEngine.swift` -- EkkoBridge wrapper (Parakeet V3, Fluid Speech Pro, ekko), with `AudioSlicer.swift`
- `PunctuationRestorer.swift` -- ekko-pnc, with `EkkoPnc.swift`, `EkkoPncTokenizer.swift`, `EkkoPncModel.swift`, `PythonText.swift` and `EkkoPncBridge`

These are compiled into the main app target by the `withKeyboardExtension` config plugin (see `ensureSourceFileBuiltByMainAppTarget` calls). A new Obj-C++ bridge header also goes in that plugin's bridging-header list. Every one (and their bridges, `WavPCMReader.mm` and `TranscriptionLanguages.swift`) is compiled into the Dictation AU too: keep `HOST_SOURCES` in `plugins/withFormattingAU.ts` and `targets/CodictateFormattingAU/CodictateFormattingAU-Bridging-Header.h` in step, and keep these files free of Host-only APIs (`UIApplication`, Live Activities, `ModelManager`, download notifications). The bridges' `usesGPU` defaults to the Host's Metal; only the Dictation AU turns it off.

## ModelManager -- three files that must stay in sync

Whenever you add, remove, or modify a model variant, update all three:

1. `targets/codictateapp/SpeechModelCatalog.swift` -- source of truth for `Variant` (shared by the Host, the keyboard and the Dictation AU); its download URLs are in `targets/codictateapp/ModelManager.swift`
2. `ios/Codictate/ModelManager.swift` -- main app target (generated by prebuild)
3. `modules/codictate-dictation/ios/AppGroupModelManager.swift` -- Expo module (cannot import main-app symbols)

The `Variant` enum uses explicit rawValues so the JS-facing string matches (`parakeet = "parakeet"`, `base = "base"`).

Download URLs live only in the main app target's copy: the Host performs every download,
so the module's copy has no `url` to drift from.

## ModelManager -- cross-module download flow

Every Speech Model downloads through the Host: **the Expo module must never own a background `URLSession`.** iOS
relaunches a terminated app to finish a background download without initialising React
Native, so a session attached from the module's `OnCreate` is never recreated on the one
launch that exists to file the bytes. The Host owns the single session and the module is a
requester:

1. Expo module posts `codictate.model.ensureModel` (userInfo: `["variant": String]`)
2. `ModelManager.installObserver()` (installed in `KeyboardHostRecorder.bootstrap()`) receives it and downloads on the one background session, `app.codictate.modeldownload.host`
3. Progress posted via `codictate.model.progress` (userInfo: `["variant": String, "progress": Double]`)
4. Completion posted via `codictate.model.ready` (`["variant", "path"]`) or `codictate.model.failed` (`["variant", "error"]`)
5. `AppGroupModelManager` listens for these and resolves the `ensureModel` callback

The module keeps everything that does not download and works with no Host code running:
readiness (`modelIsReady`), paths, `listModels` and `deleteModel`. There is exactly one
background session identifier in the process, declared as
`BackgroundDownloadEvents.sessionIdentifier` and consumed by `ModelManager`; the
AppDelegate hook injected by `plugins/withKeyboardExtension.ts` answers its completion
handler.

## DictationActivityAttributes -- three files that must stay in sync

Whenever you modify `ContentState` (e.g. adding a field), update all three:

1. `targets/codictateapp/DictationActivityAttributes.swift` -- source of truth
2. `ios/Codictate/DictationActivityAttributes.swift` -- main app target copy
3. `ios/ExpoWidgetsTarget/DictationActivityAttributes.swift` -- widget target copy

## DictationLiveActivityWidget -- two files that must stay in sync

1. `targets/widgets/DictationLiveActivityWidget.swift` -- source of truth
2. `ios/ExpoWidgetsTarget/DictationLiveActivityWidget.swift` -- compiled widget target copy

## codictate-dictation Expo module

Local module at `modules/codictate-dictation/`. Declared as `"codictate-dictation": "file:./modules/codictate-dictation"` in `package.json`.

**Important:** `node_modules/codictate-dictation/` is a real copy, not a symlink. After editing `modules/codictate-dictation/index.ts`, sync it manually; TypeScript reads from `node_modules`:

```bash
cp modules/codictate-dictation/index.ts node_modules/codictate-dictation/index.ts
```

Running `bun install` re-copies automatically, but won't happen mid-session.

## Domain docs

`GLOSSARY.md` is the glossary for this app's domain terms (Dictation turn, Warm path, Speech
Model, ASR Harness, Language Lock, Punctuation Restoration, Dictation Readiness). Use those terms in code and docs.
Architectural decisions and their rejected alternatives live in `docs/adr/`:

| ADR | Decision |
|---|---|
| `0001-crispasr-as-the-ios-asr-harness.md` | crispasr replaces `whisper.rn` as the ASR Harness, unlocking the Danish hviske Speech Model. FluidAudio kept Parakeet (superseded by 0004) |
| `0002-s1-mini-for-optional-english-cleanup.md` | S1-mini is the optional English Formatting Model |
| `0003-parakeet-cpp-and-onnx-runtime-for-ekko.md` | parakeet.cpp, built from source as a dynamic framework, runs the Danish ekko beside hviske; ONNX Runtime runs its Punctuation Model ekko-pnc |
| `0004-parakeet-runs-on-parakeet-cpp.md` | Parakeet V3 and Fluid Speech Pro run on parakeet.cpp with our mmap patch, in the Host and the Dictation AU; FluidAudio is removed |
| `0005-android-keyboard-runs-in-the-host.md` | On Android the keyboard runs inside the Host with one path; no Dictation AU, Warm or Cold path |
| `0006-android-engines-built-in-house-one-so-per-engine.md` | Android engines are our own NDK builds, one isolated `.so` per engine with private ggml, in a tuned (dotprod) and a baseline (ARMv8.0) variant chosen at load time; ONNX Runtime from the Maven AAR |

## Android

Android is the same Expo app (ADR-0005, ADR-0006). All its native code lives in `modules/codictate-dictation/android/`: the Host in Kotlin under `host/` (usable without React Native), engines under `engine/`, JNI under `src/main/cpp/`. There is no `targets/` counterpart and `android/` is generated. Engines are our own NDK builds, one isolated `.so` per engine, fetched by `prebuild:android` from `vendor-*-android` prereleases (built by `scripts/build-*-android.sh`, pinned in `scripts/vendor-manifest.ts`). Every engine ships in two CPU variants, tuned `libcodictate_<engine>.so` (armv8.2-a+dotprod) and baseline `libcodictate_<engine>_v80.so` (armv8-a, for ARMv8.0 phones that would die with SIGILL in the tuned one), each with its own JNI wrapper (`..._jni.so`, `..._v80_jni.so`). `engine/EngineLibraries.kt` is the one place that picks the variant (CPU features from `/proc/cpuinfo`, once per process, logged under `CodictateHost`) and loads an engine; never call `System.loadLibrary` for an engine anywhere else. The variant names live in `scripts/android-cpu-variants.sh`, the module's `CMakeLists.txt`, `EngineLibraries.kt` and `vendor-manifest.ts`. Android's Whisper uses q8_0 files where iOS uses q5_1.

Every download (Speech Models and S1-mini) runs in `host/ModelManager.kt`, the one downloader, and survives leaving the app as iOS's background session does: `host/ModelDownloadService.kt` holds the process with a "Downloading X" progress notification, as a user-initiated data transfer job on Android 14 and later and a foreground service below. Without it, Android 15 cuts a cached app's network within seconds (`blocked=APP_BACKGROUND`), and the download dies with "Software caused connection abort". The Codictate keyboard, when it is the current one, keeps the process uncached by itself, which hides this. The download stays in `ModelManager`'s coroutine; the job never reschedules it, and a retry resumes from the `.partial/` file.

S1-mini (the Formatting Model) runs in the Host on our llama.cpp build (`libcodictate_llama.so`, JNI `s1mini_jni.cpp` over `s1mini.cpp`, which the standalone benchmark compiles too): `host/FormattingManager.kt` owns its download (pinned like iOS, `noBackupFilesDir/models/s1-mini-q4_k_m.gguf`), loads it when it is turned on and while the user speaks (`FormattingManager.prewarm`, from `CodictateHost.setFormattingModel` and `TranscriptionRouter.warmUpForRecording`; its prompt prefix waits while a Speech Model transcribes, `S1MiniRunner.holdingPrewarm`), frees it when it is off or memory runs short, and is the pipeline's `format` step, which never fails a turn. English eligibility is `engine/formatting/S1MiniFormatter.kt`'s `EnglishGate` on the system `TextClassifier` (ADR-0002).

What a phone offers and how fast it runs is `host/PhoneProfile.kt`, the one place that answers both (GLOSSARY: Memory Tier, Measured Speed): `MemoryTier` hides Parakeet V3, Fluid Speech Pro, Cohere Transcribe 2 Nano and S1-mini on Low phones (`listModels` leaves them out, `getFormattingModelStatus` says `offered: false`, the keyboard's panel skips them, and `HostSettings` reads a hidden stored selection as Base and S1-mini as off). `PhoneProfile.expectedRtf` is the Measured Speed: `TranscriptionPipeline` times every engine run and `FormattingManager.formatIfEligible` every S1-mini run (`onFormatted`), and `HostSettings` keeps the last five per Speech Model (`measuredSpeed.<id>`, only for the phone that measured them). Its notes reach JS already worded: `listModels`' `speedNote` and the formatting status's `note`. `host/LongRecordingCaution.kt` turns it into the Long-recording caution, shown by the recording notification and sent to JS as `caution` with the `processing` phase (`onStateChange`, `getState`). iOS has none of this.

The Codictate keyboard is `keyboard/CodictateKeyboardService.kt`, an `InputMethodService` in the Host's process (declared in the module's `AndroidManifest.xml`, subtype in `res/xml/codictate_kb_method.xml`). Plain Views drawn on canvases (`KeysView`, `DictatePillView`, `ModelPanelView`), no Compose. Its Dictation turn is the Host's `HostRecorder` with source `keyboard`: the Expo module forwards only `host` turns to JS, and the keyboard returns its finished turn to idle (`HostRecorder.acknowledge`), so the app never shows it. Its level bars read `HostRecorder.inputLevels`. Hiding the keyboard discards a turn, as on iOS. The app's Settings shows its setup (`getKeyboardStatus`, `openKeyboardSettings`, `showKeyboardPicker`).

The Quick Settings tile (`tile/DictationTileService.kt`, an active tile) stands in for the Action Button: its turns carry source `intent`, and `HostRecorder` hands their transcript to the Codictate keyboard when its keys show (`intentTextReceiver`, which inserts it), else copies it to the clipboard, and returns to idle, as iOS does. A tap cannot start the `microphone` foreground service itself (Android 14 and later throw a `SecurityException` from `startForeground` for a background start; below that the microphone would record silence), so it goes through `TileTurnActivity`, transparent, which starts it while visible. A tap that would start a turn behind a secure lock screen (`isLocked && isSecure`) asks to unlock first (`unlockAndRun`) and starts the turn only after: it never records from the lock screen. A swipe-only lock screen starts it directly (`TileTurnActivity` is `showWhenLocked`), and it refuses a turn while `KeyguardManager.isDeviceLocked` still holds, asking to unlock again (`requestDismissKeyguard`). A tap that stops a turn works while locked. `host/DictationForegroundService.kt` holds in-app and tile turns in that service with the recording notification (Recording with elapsed time and Stop, then Transcribing; a failure stays as a notice), so leaving the app mid-turn keeps recording. `DictationTile` refreshes the tile on every turn and Dictation Readiness change. Settings offers it through `requestAddQuickSettingsTile` (notification permission, then `StatusBarManager.requestAddTileService`, Android 13 and later).

Voice input (`voiceinput/`) runs one turn with source `voice_input` (`VoiceInputTurn`; the app never sees it) for three callers. Other keyboards' mic keys (HeliBoard and AOSP LatinIME through `getShortcutInputMethodsAndSubtypes`, FlorisBoard, Unexpected Keyboard) switch to an enabled input method with a subtype of mode `voice`: the Codictate keyboard declares one (`codictate_kb_method.xml`), shows `VoiceInputMethod`'s panel for it, records at once, commits the transcript and switches back (`switchToPreviousInputMethod`). The system prefers a system voice input method, so with Google voice typing enabled those keyboards pick it; the user turns it off in the keyboard list. `CodictateRecognitionService` serves `SpeechRecognizer` (ends on a 2 s pause after speech); only as the system's default voice input (`voice_recognition_service`) is it bound with the caller's microphone capability, so a caller that names it explicitly while Codictate is in the background records silence and gets `ERROR_SPEECH_TIMEOUT`. `VoiceInputActivity` answers `RECOGNIZE_SPEECH` with `EXTRA_RESULTS` and asks for the microphone itself. Gboard and Samsung Keyboard use only their own voice typing.

```bash
export ANDROID_HOME=$HOME/Library/Android/sdk
bun run prebuild:android                         # fetch engine libraries, recreate android/
cd android && ./gradlew :app:assembleRelease -PreactNativeArchitectures=arm64-v8a
adb install -r app/build/outputs/apk/release/app-release.apk   # JS bundled, no Metro needed
```

Google Play builds (EAS local build, AAB, `eas submit` as a draft) are `bun run eas:release-android`; the steps, signing and tracks are in `docs/android-release.md`.

## Linting / type checking

```bash
bun run lint          # ESLint
bun run lint:fix      # ESLint with auto-fix
bunx tsc --noEmit     # TypeScript
```
