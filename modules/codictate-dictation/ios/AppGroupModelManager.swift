import Foundation

/// Mirrors `ModelManager` from the main app target.
/// Duplicated intentionally -- the Expo module pod cannot import main-app symbols.
/// Keep variant filenames, minBytes, engines, labels, Language Locks and the ekko-pnc
/// runtime files in sync with `ModelManager.swift`. Download URLs are deliberately absent here: the Host owns every
/// download, so this copy never needs one and the two cannot drift on it.
final class AppGroupModelManager {

    enum Variant: String {
        /// Parakeet V3, NVIDIA's original.
        case parakeet = "parakeet"
        case base = "base"
        case baseEn = "base_en"
        case hviske = "hviske"
        case ekko = "ekko"
        /// Fluid Speech Pro, FluidVoice's fine-tune of Parakeet.
        case fluidSpeechPro = "fluid_speech_pro"
        /// Cohere Transcribe 2 Nano, Cohere Labs' smaller Transcribe 2.
        case cohereTranscribe2Nano = "cohere_transcribe_2_nano"

        /// The Transcription Language id meaning "let the Speech Model decide".
        static let automaticLanguageId = "auto"

        /// The runtime that executes this Speech Model's weights.
        enum Engine: String {
            case parakeet
            case whisper
            case cohere
            case ekko
            case cohereTranscribe
        }

        var engine: Engine {
            switch self {
            case .parakeet, .fluidSpeechPro: return .parakeet
            case .base, .baseEn: return .whisper
            case .hviske: return .cohere
            case .ekko: return .ekko
            case .cohereTranscribe2Nano: return .cohereTranscribe
            }
        }

        var label: String {
            switch self {
            case .parakeet: return "Parakeet V3"
            case .base: return "Base (Q5_1)"
            case .baseEn: return "Base.en (Q5_1)"
            case .hviske: return "Hviske V5 Tiny Q5"
            case .ekko: return "Ekko V1 Tiny Q5"
            case .fluidSpeechPro: return "Fluid Speech Pro"
            case .cohereTranscribe2Nano: return "Cohere Transcribe 2 Nano"
            }
        }

        /// Language Lock: the Transcription Languages this Speech Model accepts.
        /// `nil` means the full picker.
        var supportedLanguages: [String]? {
            switch self {
            case .parakeet, .fluidSpeechPro: return nil
            case .base: return nil
            case .baseEn: return ["en"]
            case .hviske, .ekko: return ["da"]
            case .cohereTranscribe2Nano: return Variant.cohereTranscribeLanguages
            }
        }

        /// Cohere Transcribe's 14 languages as picker ids (both Mandarin rows are its `zh`).
        static let cohereTranscribeLanguages = [
            "ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh-cn", "zh-tw",
        ]

        /// Parakeet V3 and Fluid Speech Pro take no language input at all, so they lock to
        /// automatic rather than to a list of codes.
        var locksLanguageToAutomatic: Bool {
            switch self {
            case .parakeet, .fluidSpeechPro: return true
            case .base, .baseEn, .hviske, .ekko, .cohereTranscribe2Nano: return false
            }
        }

        /// The single Transcription Language a locked Speech Model runs, or nil when it
        /// accepts the full list or several languages.
        var pinnedLanguageId: String? {
            if locksLanguageToAutomatic { return Variant.automaticLanguageId }
            guard let supported = supportedLanguages, supported.count == 1 else { return nil }
            return supported[0]
        }

        /// A Speech Model locked to a language list accepts exactly that list, plus the
        /// automatic id: `auto` is the absence of a choice, not a conflicting one.
        /// `resolvedLanguageId` turns it into the pinned language of a one-language lock;
        /// a Speech Model locked to several languages detects among them. A Speech Model
        /// locked to automatic accepts only automatic.
        func accepts(languageId: String) -> Bool {
            if languageId == Variant.automaticLanguageId { return true }
            if locksLanguageToAutomatic { return false }
            guard let supported = supportedLanguages else { return true }
            return supported.contains(languageId)
        }

        /// The Transcription Language the engine actually runs with. A Speech Model with
        /// a pinned language reads the automatic id as its own language; everything else
        /// keeps the stored id.
        func resolvedLanguageId(_ storedId: String) -> String {
            guard let pinned = pinnedLanguageId, storedId == Variant.automaticLanguageId else {
                return storedId
            }
            return pinned
        }

        var filename: String {
            switch self {
            case .parakeet: return "parakeet-tdt-0.6b-v3-q4_k.gguf"
            case .base: return "ggml-base-q5_1.bin"
            case .baseEn: return "ggml-base.en-q5_1.bin"
            case .hviske: return "hviske-v5-tiny-q5_0.gguf"
            case .ekko: return "ekko-v1-tiny-q5_0.gguf"
            case .fluidSpeechPro: return "fluid-speech-pro-q4_k.gguf"
            case .cohereTranscribe2Nano: return "cohere-transcribe-2-nano-q4_k.gguf"
            }
        }

        /// Sanity floor for "these are real weights, not a truncated file or an error page".
        var minBytes: Int64 {
            switch self {
            case .base, .baseEn: return 50 * 1024 * 1024
            case .hviske: return 150 * 1024 * 1024
            // The pinned sizes; the Host verifies each sha256 before installing the file.
            case .ekko: return 134_710_976
            case .parakeet: return 675_200_864
            case .fluidSpeechPro: return 675_201_184
            case .cohereTranscribe2Nano: return 283_641_920
            }
        }

        static let all: [Variant] = [
            .parakeet, .fluidSpeechPro, .cohereTranscribe2Nano, .base, .baseEn, .hviske, .ekko,
        ]

        /// Mirror of `SpeechModelCatalog.Variant.retiredIds`: ids a stored selection may
        /// still hold, and the Speech Model each now means.
        static let retiredIds: [String: Variant] = ["parakeet_cpp": .parakeet]

        /// A stored id as a Speech Model, retired ids included.
        init?(storedId: String) {
            if let variant = Variant(rawValue: storedId) ?? Self.retiredIds[storedId] {
                self = variant
            } else {
                return nil
            }
        }
    }

    /// ekko-pnc, the Punctuation Model ekko needs: its App Group folder and the runtime
    /// files with their pinned sizes. Mirror of `ModelManager.PunctuationModel`.
    enum PunctuationModel {
        static let directoryName = "ekko-pnc"
        static let runtimeFiles: [(path: String, bytes: Int64)] = [
            ("pnc.int8.onnx", 22_424_741),
            ("tokenizer.json", 2_301_084),
            ("config.json", 1_062),
        ]
    }

    static let shared = AppGroupModelManager()

    private let groupID = "group.app.codictate"

    // MARK: - Cross-module notification names
    //
    // Mirrors of `ModelDownloadNotification`. String literals because a separate Swift module cannot import the main app target's types.

    private static let ensureModelNotification = Notification.Name("codictate.model.ensureModel")
    private static let progressNotification = Notification.Name("codictate.model.progress")
    private static let readyNotification = Notification.Name("codictate.model.ready")
    private static let failedNotification = Notification.Name("codictate.model.failed")
    private static let willDeleteNotification = Notification.Name("codictate.model.willDelete")

    /// Mirror of `SpeechModelCatalog.verifiedSha256Key`.
    private static func verifiedSha256Key(for variant: Variant) -> String {
        "speechModelVerifiedSha256.\(variant.rawValue)"
    }

    private typealias Waiter = (
        onProgress: (Double) -> Void,
        onComplete: (Result<String, Error>) -> Void
    )

    /// Keyed by `Variant.rawValue`. Main queue only, like the observers that drain it.
    private var waiters: [String: [Waiter]] = [:]
    private var requested: Set<String> = []
    private var observersInstalled = false

    private init() {}

    var containerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: groupID)
    }

    /// FluidAudio's Parakeet folders from builds before Parakeet ran on parakeet.cpp: the App
    /// Group's and the app's Application Support. The Host deletes them once Parakeet V3's
    /// GGUF is installed (`ModelManager.removeFluidAudioParakeetIfReplaced`); deleting Parakeet
    /// removes them too.
    private var fluidAudioDirectories: [URL] {
        [
            containerURL?.appendingPathComponent("FluidAudio", isDirectory: true),
            FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
                .appendingPathComponent("FluidAudio", isDirectory: true),
        ].compactMap { $0 }
    }

    func modelFilePath(for variant: Variant) -> String? {
        containerURL?.appendingPathComponent(variant.filename).path
    }

    /// ekko is ready only with its GGUF and every ekko-pnc runtime file on disk.
    func modelIsReady(for variant: Variant) -> Bool {
        switch variant {
        case .parakeet, .fluidSpeechPro, .cohereTranscribe2Nano, .base, .baseEn, .hviske:
            return weightsArePresent(variant)
        case .ekko:
            return weightsArePresent(variant) && punctuationModelIsInstalled
        }
    }

    /// The folder holding ekko-pnc's runtime files. Mirror of
    /// `ModelManager.punctuationModelDirectory`.
    var punctuationModelDirectory: URL? {
        containerURL?.appendingPathComponent(PunctuationModel.directoryName, isDirectory: true)
    }

    var punctuationModelIsInstalled: Bool {
        PunctuationModel.runtimeFiles.allSatisfy { file in
            guard let url = punctuationModelDirectory?.appendingPathComponent(file.path) else {
                return false
            }
            return Self.fileSize(atPath: url.path) == file.bytes
        }
    }

    /// Bytes on disk for a file-backed Speech Model, counting ekko-pnc's runtime files for
    /// ekko, which downloads them.
    func installedBytes(for variant: Variant) -> Int64 {
        guard let path = modelFilePath(for: variant) else { return 0 }
        var bytes = Self.fileSize(atPath: path)
        if variant == .ekko, let directory = punctuationModelDirectory {
            for file in PunctuationModel.runtimeFiles {
                bytes += Self.fileSize(atPath: directory.appendingPathComponent(file.path).path)
            }
        }
        return bytes
    }

    /// Removes a Speech Model's files. Deleting ekko removes ekko-pnc too: on iOS only ekko
    /// uses the Punctuation Model, so it is part of what ekko installs and downloading ekko
    /// again brings it back. Revisit if another Speech Model starts using it. Deleting
    /// Parakeet also removes whatever FluidAudio left of it.
    ///
    /// First the Host releases any engine holding the files (`willDelete`, observed by its
    /// `TranscriptionRouter`), and a pending download request for the Speech Model is
    /// answered as failed. The Dictation AU, which only the keyboard can message, keeps its
    /// mapping until the keyboard tears it down; the file stays readable to it until then.
    func deleteFiles(for variant: Variant) {
        NotificationCenter.default.post(
            name: Self.willDeleteNotification,
            object: nil,
            userInfo: ["variant": variant.rawValue]
        )
        onMain {
            self.finish(variant, .failure(NSError(
                domain: "AppGroupModelManager", code: 4,
                userInfo: [NSLocalizedDescriptionKey: "\(variant.label) was deleted."]
            )))
        }
        UserDefaults(suiteName: groupID)?.removeObject(forKey: Self.verifiedSha256Key(for: variant))
        if let path = modelFilePath(for: variant) {
            try? FileManager.default.removeItem(atPath: path)
        }
        if variant == .ekko, let directory = punctuationModelDirectory {
            try? FileManager.default.removeItem(at: directory)
        }
        if variant == .parakeet {
            for directory in fluidAudioDirectories {
                try? FileManager.default.removeItem(at: directory)
            }
        }
    }

    private func weightsArePresent(_ variant: Variant) -> Bool {
        guard let path = modelFilePath(for: variant) else { return false }
        return Self.fileSize(atPath: path) >= variant.minBytes
    }

    private static func fileSize(atPath path: String) -> Int64 {
        let attrs = try? FileManager.default.attributesOfItem(atPath: path)
        return (attrs?[.size] as? Int64) ?? 0
    }

    /// Asks the Host to make a Speech Model's weights present, and reports back on the
    /// callbacks the Expo module turns into `onModelProgress` and a resolved promise.
    ///
    /// This module is a requester, never a downloader. It cannot own the background
    /// URLSession: iOS relaunches a terminated app to finish a background download without
    /// initialising React Native, so a session attached from `OnCreate` would never be
    /// recreated on the one launch that exists to file the bytes. The Host attaches it from
    /// `KeyboardHostRecorder.bootstrap()`, which runs on that launch.
    func ensureModel(
        variant: Variant,
        onProgress: @escaping (Double) -> Void,
        onComplete: @escaping (Result<String, Error>) -> Void
    ) {
        // Expo calls this off the main queue; the waiter bookkeeping below and the
        // observers that drain it are main-queue only.
        onMain {
            self.startEnsure(variant: variant, onProgress: onProgress, onComplete: onComplete)
        }
    }

    // MARK: - Private

    private func startEnsure(
        variant: Variant,
        onProgress: @escaping (Double) -> Void,
        onComplete: @escaping (Result<String, Error>) -> Void
    ) {
        if containerURL == nil {
            onComplete(.failure(NSError(
                domain: "AppGroupModelManager", code: 1,
                userInfo: [NSLocalizedDescriptionKey: "App Group container unavailable."]
            )))
            return
        }

        if modelIsReady(for: variant), let path = modelFilePath(for: variant) {
            onComplete(.success(path))
            return
        }

        installObserversIfNeeded()
        waiters[variant.rawValue, default: []].append((onProgress, onComplete))

        // The Host de-duplicates concurrent tasks for the same URL too; this stops a
        // second tap from posting a second request at all.
        guard !requested.contains(variant.rawValue) else { return }
        requested.insert(variant.rawValue)
        onProgress(0)

        NotificationCenter.default.post(
            name: Self.ensureModelNotification,
            object: nil,
            userInfo: ["variant": variant.rawValue]
        )
    }

    private func installObserversIfNeeded() {
        guard !observersInstalled else { return }
        observersInstalled = true

        NotificationCenter.default.addObserver(
            forName: Self.progressNotification,
            object: nil, queue: .main
        ) { [weak self] note in
            guard let self,
                  let raw = note.userInfo?["variant"] as? String,
                  let variant = Variant(rawValue: raw) else { return }
            self.deliverProgress(variant, (note.userInfo?["progress"] as? Double) ?? 0)
        }

        NotificationCenter.default.addObserver(
            forName: Self.readyNotification,
            object: nil, queue: .main
        ) { [weak self] note in
            guard let self,
                  let raw = note.userInfo?["variant"] as? String,
                  let variant = Variant(rawValue: raw) else { return }
            let path = (note.userInfo?["path"] as? String)
                ?? self.modelFilePath(for: variant)
                ?? ""
            self.finish(variant, .success(path))
        }

        NotificationCenter.default.addObserver(
            forName: Self.failedNotification,
            object: nil, queue: .main
        ) { [weak self] note in
            guard let self,
                  let raw = note.userInfo?["variant"] as? String,
                  let variant = Variant(rawValue: raw) else { return }
            let message = (note.userInfo?["error"] as? String) ?? "Model download failed."
            self.finish(variant, .failure(NSError(
                domain: "AppGroupModelManager", code: 2,
                userInfo: [NSLocalizedDescriptionKey: message]
            )))
        }
    }

    private func deliverProgress(_ variant: Variant, _ fraction: Double) {
        for waiter in waiters[variant.rawValue] ?? [] {
            waiter.onProgress(fraction)
        }
    }

    private func finish(_ variant: Variant, _ result: Result<String, Error>) {
        requested.remove(variant.rawValue)
        let pending = waiters.removeValue(forKey: variant.rawValue) ?? []
        for waiter in pending {
            waiter.onComplete(result)
        }
    }

    private func onMain(_ work: @escaping () -> Void) {
        if Thread.isMainThread {
            work()
        } else {
            DispatchQueue.main.async(execute: work)
        }
    }
}
