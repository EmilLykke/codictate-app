import Foundation

/// The Danish ekko Speech Model (RyeAI ekko-v1-tiny, q5_0) on parakeet.cpp. A port of
/// desktop's ekko Speech Engine Adapter (codictate `ekko-engine.ts`), in-process through
/// EkkoBridge instead of one `parakeet-cli` per slice.
///
/// Codictate cuts the recording itself (`AudioSlicer` with `.ekko`, as desktop does) and
/// transcribes slice by slice, in order, one at a time: never the whole recording in one call,
/// since the model's memory grows with the square of the audio's length. The result is the Raw
/// Transcript, lowercase and unpunctuated, exactly what ekko said; Punctuation Restoration
/// runs after the engine. A silent recording returns "".
///
/// The model is loaded once and held, like CohereEngine's. `warmUp()` or `preload(modelPath:)`
/// loads it ahead of a Dictation turn, for example while the user speaks; a `transcribe()` that
/// arrives meanwhile waits for that load instead of starting another.
///
/// The same engine runs the Parakeet TDT v3 GGUF experiment (`.parakeetCpp`) on its own
/// instance: that GGUF instead, desktop's default slices (no ekko pause rule), the model's own
/// attention (no `PARAKEET_ATT_CONTEXT`), and `[ParakeetCpp]` timing lines in keyboard.log.
/// Its text is already punctuated; Punctuation Restoration never runs on it.
final class EkkoEngine: TranscriptionEngine {

    /// ekko is Danish only and parakeet.cpp takes no language for it, so the language is
    /// pinned here for callers and never passed on.
    static let pinnedLanguageId = "da"

    private static let sampleRate = 16_000

    /// Resolves the ekko GGUF on disk, downloading it if the caller does that.
    private let modelPath: ModelPathProvider
    /// `.ekko`, or `.parakeetCpp` for the Parakeet TDT v3 GGUF experiment.
    private let variant: SpeechModelCatalog.Variant
    private let bridge = EkkoBridge()
    /// Every load, transcription and unload runs here, one at a time and in arrival order.
    private let queue: DispatchQueue

    /// The GPU for the next load (the Host's setting). The Dictation AU turns it off after a
    /// Metal fault; a model loaded on the GPU is then loaded again on the CPU.
    var allowsGPU: Bool {
        get { bridge.usesGPU }
        set { bridge.usesGPU = newValue }
    }

    init(variant: SpeechModelCatalog.Variant = .ekko, modelPath: @escaping ModelPathProvider) {
        self.variant = variant
        self.modelPath = modelPath
        queue = DispatchQueue(label: "com.codictate.\(variant.rawValue)", qos: .userInitiated)
        if variant == .parakeetCpp {
            bridge.attentionContext = nil
        }
    }

    private var logsTimings: Bool { variant == .parakeetCpp }

    private var sliceOptions: AudioSlicer.Options {
        variant == .ekko ? .ekko : .defaults
    }

    /// `languageId` is ignored: the Language Lock pins ekko to Danish before a turn starts, and
    /// Parakeet TDT v3 takes no language.
    func transcribe(wavPath: String, languageId: String) async throws -> String {
        let started = Date()
        let path = try await modelPath(variant)
        let samples = try Self.readSamples(wavPath: wavPath)
        let audioSeconds = Double(samples.count) / Double(Self.sampleRate)
        let slices = try samples.withUnsafeBufferPointer {
            try AudioSlicer.plan(samples: $0, sampleRate: Self.sampleRate, options: sliceOptions)
        }
        guard !slices.isEmpty else {
            NSLog("[EkkoEngine] No speech detected (0 slices)")
            if logsTimings {
                SpeechTimingLog.write(String(
                    format: "[ParakeetCpp] transcribe %.1f s audio: no speech (0 slices) %@",
                    audioSeconds, SpeechTimingLog.memory()))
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
        NSLog("[EkkoEngine] Transcribed \(slices.count) slices in \(String(format: "%.2f", seconds))s, \(transcript.count) characters")
        if logsTimings {
            let model = loadInTranscribe.map { String(format: "loaded here in %.2f s", $0) } ?? "already loaded"
            SpeechTimingLog.write(String(
                format: "[ParakeetCpp] transcribe %.1f s audio in %.2f s (RTF %.3f), %d slices, model %@, queue wait %.2f s, %@, %d chars %@",
                audioSeconds, seconds, audioSeconds > 0 ? seconds / audioSeconds : 0, slices.count, model,
                queueWait, allowsGPU ? "GPU requested" : "CPU", transcript.count, SpeechTimingLog.memory()))
        }
        return transcript
    }

    func warmUp() async throws {
        try await preload(modelPath: modelPath(variant))
    }

    /// Loads the GGUF at `modelPath` and holds it. A no-op when it is already loaded (on the
    /// GPU or not, as `allowsGPU` asks).
    func preload(modelPath: String) async throws {
        let started = Date()
        let (loaded, loadSeconds) = try await onQueue { [bridge] () -> (Bool, TimeInterval) in
            let wasLoaded = bridge.isLoaded && bridge.loadedModelPath == modelPath
            let loadStarted = Date()
            try bridge.loadModel(atPath: modelPath)
            return (!wasLoaded, Date().timeIntervalSince(loadStarted))
        }
        if loaded {
            NSLog("[EkkoEngine] Model loaded in \(String(format: "%.2f", Date().timeIntervalSince(started)))s")
        }
        guard logsTimings else { return }
        if loaded {
            SpeechTimingLog.write(String(
                format: "[ParakeetCpp] load %.2f s (cold, after %.2f s queued) on %@ %@",
                loadSeconds, Date().timeIntervalSince(started) - loadSeconds,
                allowsGPU ? "GPU requested" : "CPU", SpeechTimingLog.memory()))
        } else {
            SpeechTimingLog.write("[ParakeetCpp] load skipped: already loaded \(SpeechTimingLog.memory())")
        }
    }

    /// Releases the model, after any transcription already queued. The next turn loads it again.
    func unload() {
        let logsTimings = logsTimings
        queue.async { [bridge] in
            let wasLoaded = bridge.isLoaded
            bridge.unloadModel()
            if logsTimings, wasLoaded {
                SpeechTimingLog.write("[ParakeetCpp] unloaded \(SpeechTimingLog.memory())")
            }
        }
    }

    // MARK: - Private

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
    /// back by dr_wav as `int16 / 32768`. So ekko hears exactly what desktop's benchmark measured.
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
    /// written without spaces (Han, kana, Thai...) never applies: ekko writes only Danish.
    /// `<unk>` needs nothing here: parakeet.cpp drops special pieces from the text it returns,
    /// and desktop strips `<unk>` only from per-word timings, which iOS does not use.
    static func joinSliceTexts(_ texts: [String]) -> String {
        texts.filter { !$0.isEmpty }.joined(separator: " ")
    }
}
