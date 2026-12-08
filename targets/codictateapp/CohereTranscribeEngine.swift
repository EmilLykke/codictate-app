import Foundation

/// The Speech Engine Cohere Transcribe: Cohere Labs' Transcribe 2 weights on crispasr's
/// cohere_v2 backend (`CohereV2Bridge`). Its own engine, not hviske's `CohereEngine`: the
/// weights, backend and languages all differ. It speaks 14 languages and detects among them
/// when the Transcription Language is automatic, and always writes the clean transcript.
/// `@unchecked Sendable`: every use of the bridge and the loaded-model state runs on the main
/// queue; `allowsGPU` is set only between runs (the Dictation AU's serial chain).
final class CohereTranscribeEngine: TranscriptionEngine, @unchecked Sendable {

    /// The one Speech Model this engine runs on iOS.
    static let variant: SpeechModelCatalog.Variant = .cohereTranscribe2Nano

    /// Metal for the next load (the Host's setting). The Dictation AU turns it off after a
    /// Metal fault; a model loaded the other way is loaded again.
    var allowsGPU = true
    private let modelPath: ModelPathProvider
    private let bridge = CohereV2Bridge()
    private var loadedModelPath: String?
    private var loadedWithGPU = true

    init(modelPath: @escaping ModelPathProvider) {
        self.modelPath = modelPath
    }

    /// `languageId` is a picker id the Language Lock has already accepted: `auto` or one of
    /// the model's 14. Cohere Transcribe's codes are whisper's for those (both Mandarin rows
    /// are `zh`), and `auto` stays `auto`, which the model detects.
    func transcribe(wavPath: String, languageId: String) async throws -> String {
        let modelPath = try await modelPath(Self.variant)
        let language = TranscriptionLanguages.whisperCode(forId: languageId)
        return try await runBridge(wavPath: wavPath, modelPath: modelPath, language: language)
    }

    /// Resolves the model and loads it, so the next `transcribe` finds it loaded.
    func warmUp() async throws {
        let modelPath = try await modelPath(Self.variant)
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            DispatchQueue.main.async { [self] in
                continuation.resume(with: Result { try ensureLoaded(modelPath) })
            }
        }
    }

    /// Frees the model. Call only with no transcription running.
    func unload() {
        DispatchQueue.main.async { [self] in
            bridge.unloadModel()
            loadedModelPath = nil
        }
    }

    // MARK: - Private

    /// Main queue only, like every use of `bridge` and `loadedModelPath`.
    private func ensureLoaded(_ modelPath: String) throws {
        if bridge.isLoaded, loadedModelPath == modelPath, loadedWithGPU == allowsGPU { return }
        bridge.usesGPU = allowsGPU
        guard bridge.loadModel(atPath: modelPath) else {
            loadedModelPath = nil
            throw NSError(
                domain: "CohereTranscribeEngine", code: 2,
                userInfo: [NSLocalizedDescriptionKey: "Could not load Cohere Transcribe."]
            )
        }
        loadedModelPath = modelPath
        loadedWithGPU = allowsGPU
    }

    private func runBridge(wavPath: String, modelPath: String, language: String) async throws -> String {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.main.async { [weak self] in
                guard let self else {
                    continuation.resume(throwing: NSError(
                        domain: "CohereTranscribeEngine", code: 1,
                        userInfo: [NSLocalizedDescriptionKey: "Engine was deallocated."]
                    ))
                    return
                }

                do {
                    try self.ensureLoaded(modelPath)
                } catch {
                    continuation.resume(throwing: error)
                    return
                }

                self.bridge.transcribeWavFile(wavPath, language: language) { transcript, errorMsg in
                    if let text = transcript, !text.isEmpty {
                        continuation.resume(returning: text)
                    } else if let errorMsg {
                        continuation.resume(throwing: NSError(
                            domain: "CohereTranscribeEngine", code: 3,
                            userInfo: [NSLocalizedDescriptionKey: errorMsg]
                        ))
                    } else {
                        continuation.resume(throwing: TranscriptionEngineError.noSpeech)
                    }
                }
            }
        }
    }
}
