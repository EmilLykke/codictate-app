import Foundation

/// The Speech Models parakeet.cpp runs, in-process through EkkoBridge (parakeet.cpp's C API,
/// first bridged for ekko). One instance per engine, each holding its own model:
///
/// - `.ekko`: the Danish ekko (RyeAI ekko-v1-tiny, q5_0). A port of desktop's ekko Speech
///   Engine Adapter (codictate `ekko-engine.ts`), in-process instead of one `parakeet-cli`
///   per slice: ekko's slices (`AudioSlicer.Options.ekko`), its attention context (128), and a
///   Raw Transcript that is lowercase and unpunctuated, exactly what ekko said; Punctuation
///   Restoration runs after the engine.
/// - `.parakeet`: Parakeet V3 (NVIDIA's original) or Fluid Speech Pro (FluidVoice's
///   fine-tune), whichever the call names: desktop's default slices, the model's own
///   attention (no `PARAKEET_ATT_CONTEXT`), and punctuated text that nothing rewrites but
///   S1-mini. A switch between the two loads the other GGUF in place of the first.
///   `[Parakeet]` timing lines go to keyboard.log.
///
/// Codictate cuts the recording itself (`AudioSlicer`) and transcribes slice by slice, in
/// order, one at a time: never the whole recording in one call, since the model's memory
/// grows with the square of the audio's length. A silent recording returns "".
///
/// The Speech Model is an argument of every call, never state on the engine, so a warm-up for
/// one turn cannot change the GGUF a transcription already running reads. The pipeline gets a
/// `TranscriptionEngine` bound to one Speech Model from `running(_:)`.
///
/// The model is loaded once and held, like CohereEngine's. `warmUp(variant:)` loads it ahead of a
/// Dictation turn, for example while the user speaks; a `transcribe()` that arrives meanwhile
/// waits for that load instead of starting another. Thanks to our parakeet.cpp patch the GGUF
/// is memory-mapped, and on Metal the mapping is the weight buffer, so a load costs little
/// memory and time (docs/adr/0004-parakeet-runs-on-parakeet-cpp.md).
final class ParakeetCppEngine {

    private static let sampleRate = 16_000

    /// `.ekko` or `.parakeet`.
    let engine: SpeechModelCatalog.Variant.Engine
    /// Resolves the GGUF on disk, downloading it if the caller does that.
    private let modelPath: ModelPathProvider
    private let bridge = EkkoBridge()
    /// Every load, transcription and unload runs here, one at a time and in arrival order.
    private let queue: DispatchQueue

    /// The GPU for the next load (the Host's setting). The Dictation AU turns it off after a
    /// Metal fault; a model loaded on the GPU is then loaded again on the CPU.
    var allowsGPU: Bool {
        get { bridge.usesGPU }
        set { bridge.usesGPU = newValue }
    }

    init(engine: SpeechModelCatalog.Variant.Engine, modelPath: @escaping ModelPathProvider) {
        precondition(engine == .ekko || engine == .parakeet, "parakeet.cpp runs ekko and Parakeet only")
        self.engine = engine
        self.modelPath = modelPath
        queue = DispatchQueue(label: "com.codictate.parakeetcpp.\(engine.rawValue)", qos: .userInitiated)
        if engine == .parakeet {
            bridge.attentionContext = nil
        }
    }

    /// `[Parakeet]` timing lines, for Parakeet V3 and Fluid Speech Pro only.
    private var logsTimings: Bool { engine == .parakeet }

    private var sliceOptions: AudioSlicer.Options {
        engine == .ekko ? .ekko : .defaults
    }

    /// This engine as the pipeline sees it, running `variant` (`.ekko` for ekko's engine,
    /// Parakeet V3 or Fluid Speech Pro for Parakeet's).
    func running(_ variant: SpeechModelCatalog.Variant) -> TranscriptionEngine {
        precondition(variant.engine == engine, "\(variant) does not run on \(engine)")
        return Bound(engine: self, variant: variant)
    }

    /// `languageId` is ignored: the Language Lock pins ekko to Danish before a turn starts, and
    /// Parakeet V3 and Fluid Speech Pro take no language.
    func transcribe(wavPath: String, languageId: String, variant: SpeechModelCatalog.Variant) async throws -> String {
        precondition(variant.engine == engine, "\(variant) does not run on \(engine)")
        let started = Date()
        let path = try await modelPath(variant)
        let samples = try Self.readSamples(wavPath: wavPath)
        let audioSeconds = Double(samples.count) / Double(Self.sampleRate)
        let slices = try samples.withUnsafeBufferPointer {
            try AudioSlicer.plan(samples: $0, sampleRate: Self.sampleRate, options: sliceOptions)
        }
        guard !slices.isEmpty else {
            NSLog("[ParakeetCppEngine] \(variant.rawValue): no speech detected (0 slices)")
            if logsTimings {
                SpeechTimingLog.write(String(
                    format: "[Parakeet] %@ transcribe %.1f s audio: no speech (0 slices) %@",
                    variant.rawValue, audioSeconds, SpeechTimingLog.memory()))
            }
            return ""
        }

        // For the timing line: how long the first slice waited on the queue (a preload still
        // running), and the load the first slice did itself (nil when the model was loaded).
        var queueWait: TimeInterval = 0
        var loadInTranscribe: TimeInterval?
        var texts: [String] = []
        for (index, slice) in slices.enumerated() {
            try Task.checkCancellation()
            let pcm = Self.pcm16RoundTrip(samples, slice)
            let enqueued = Date()
            let (text, waited, loadSeconds) = try await onQueue { [bridge] () -> (String, TimeInterval, TimeInterval?) in
                let waited = Date().timeIntervalSince(enqueued)
                let wasLoaded = bridge.isLoaded && bridge.loadedModelPath == path
                let loadStarted = Date()
                try bridge.loadModel(atPath: path)
                let loadSeconds = wasLoaded ? nil : Date().timeIntervalSince(loadStarted)
                let text = try pcm.withUnsafeBufferPointer { buffer in
                    guard let base = buffer.baseAddress else { return "" }
                    return try bridge.transcribe(
                        samples: base, count: buffer.count, sampleRate: Self.sampleRate)
                }
                return (text, waited, loadSeconds)
            }
            if index == 0 {
                queueWait = waited
                loadInTranscribe = loadSeconds
            }
            texts.append(text.trimmingCharacters(in: .whitespacesAndNewlines))
        }

        let transcript = Self.joinSliceTexts(texts)
        let seconds = Date().timeIntervalSince(started)
        NSLog("[ParakeetCppEngine] \(variant.rawValue): transcribed \(slices.count) slices in \(String(format: "%.2f", seconds))s, \(transcript.count) characters")
        if logsTimings {
            let model = loadInTranscribe.map { String(format: "loaded here in %.2f s", $0) } ?? "already loaded"
            SpeechTimingLog.write(String(
                format: "[Parakeet] %@ transcribe %.1f s audio in %.2f s (RTF %.3f), %d slices, model %@, queue wait %.2f s, %@, %d chars %@",
                variant.rawValue, audioSeconds, seconds, audioSeconds > 0 ? seconds / audioSeconds : 0, slices.count, model,
                queueWait, allowsGPU ? "GPU requested" : "CPU", transcript.count, SpeechTimingLog.memory()))
        }
        return transcript
    }

    func warmUp(variant: SpeechModelCatalog.Variant) async throws {
        precondition(variant.engine == engine, "\(variant) does not run on \(engine)")
        try await preload(modelPath: modelPath(variant), variant: variant)
    }

    /// Loads the GGUF at `modelPath` and holds it. A no-op when it is already loaded (on the
    /// GPU or not, as `allowsGPU` asks).
    private func preload(modelPath: String, variant: SpeechModelCatalog.Variant) async throws {
        let started = Date()
        let (loaded, loadSeconds) = try await onQueue { [bridge] () -> (Bool, TimeInterval) in
            let wasLoaded = bridge.isLoaded && bridge.loadedModelPath == modelPath
            let loadStarted = Date()
            try bridge.loadModel(atPath: modelPath)
            return (!wasLoaded, Date().timeIntervalSince(loadStarted))
        }
        if loaded {
            NSLog("[ParakeetCppEngine] \(variant.rawValue) loaded in \(String(format: "%.2f", Date().timeIntervalSince(started)))s")
        }
        guard logsTimings else { return }
        if loaded {
            SpeechTimingLog.write(String(
                format: "[Parakeet] %@ load %.2f s (cold, after %.2f s queued) on %@ %@",
                variant.rawValue, loadSeconds, Date().timeIntervalSince(started) - loadSeconds,
                allowsGPU ? "GPU requested" : "CPU", SpeechTimingLog.memory()))
        } else {
            SpeechTimingLog.write("[Parakeet] \(variant.rawValue) load skipped: already loaded \(SpeechTimingLog.memory())")
        }
    }

    /// Releases the model, after any transcription already queued. The next turn loads it again.
    func unload() {
        let logsTimings = logsTimings
        queue.async { [bridge] in
            let wasLoaded = bridge.isLoaded
            bridge.unloadModel()
            if logsTimings, wasLoaded {
                SpeechTimingLog.write("[Parakeet] unloaded \(SpeechTimingLog.memory())")
            }
        }
    }

    // MARK: - Private

    /// One Speech Model on this engine, captured when the turn asked for it.
    private final class Bound: TranscriptionEngine {
        let engine: ParakeetCppEngine
        let variant: SpeechModelCatalog.Variant

        init(engine: ParakeetCppEngine, variant: SpeechModelCatalog.Variant) {
            self.engine = engine
            self.variant = variant
        }

        func transcribe(wavPath: String, languageId: String) async throws -> String {
            try await engine.transcribe(wavPath: wavPath, languageId: languageId, variant: variant)
        }

        func warmUp() async throws {
            try await engine.warmUp(variant: variant)
        }
    }

    private func onQueue<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { continuation in
            queue.async {
                continuation.resume(with: Result { try work() })
            }
        }
    }

    private static func readSamples(wavPath: String) throws -> [Float] {
        let data = try EkkoBridge.readWavAsPCMF32(atPath: wavPath)
        return data.withUnsafeBytes { Array($0.bindMemory(to: Float.self)) }
    }

    /// The slice as desktop hands it to `parakeet-cli`: written as 16-bit PCM (`pcm16MonoWav`,
    /// which scales by 0x8000 below zero and 0x7fff above, rounding like `Math.round`) and read
    /// back by dr_wav as `int16 / 32768`. So the model hears exactly what desktop's benchmark
    /// measured.
    private static func pcm16RoundTrip(_ samples: [Float], _ slice: AudioSlicer.Slice) -> [Float] {
        var out = [Float](repeating: 0, count: max(0, slice.endSample - slice.startSample))
        for i in out.indices {
            let s = max(-1, min(1, Double(samples[slice.startSample + i])))
            let scaled = s < 0 ? s * 32768 : s * 32767
            let down = scaled.rounded(.down)
            let quantised = scaled - down >= 0.5 ? down + 1 : down
            out[i] = Float(Int16(quantised)) * (1 / 32768)
        }
        return out
    }

    /// Desktop's `joinTranscriptPieces(texts, { separateDecodes: true })` for trimmed slice
    /// texts: empty ones dropped, one space between the rest. Desktop's exception for scripts
    /// written without spaces (Han, kana, Thai...) never applies: ekko writes only Danish, and
    /// Parakeet's 25 European languages all separate words with spaces.
    /// `<unk>` needs nothing here: parakeet.cpp drops special pieces from the text it returns,
    /// and desktop strips `<unk>` only from per-word timings, which iOS does not use.
    static func joinSliceTexts(_ texts: [String]) -> String {
        texts.filter { !$0.isEmpty }.joined(separator: " ")
    }
}
