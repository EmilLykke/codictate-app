import Foundation

/// The Speech Models and what is on disk for each: compiled into the Host, the keyboard and
/// the Dictation AU (`CodictateFormattingAU`), so all three read one definition of a Speech
/// Model's Language Lock, files and readiness. Nothing here downloads, posts notifications or
/// uses UIKit; that is `ModelManager`'s, which names these types `ModelManager.Variant`,
/// `ModelManager.PinnedFile` and `ModelManager.PunctuationModel` and adds the download URLs.
enum SpeechModelCatalog {

    /// A Speech Model: its id, its weights and its declared capabilities (its download URL is
    /// the Host's: `ModelManager.swift`). Keep in sync with `AppGroupModelManager.Variant` and
    /// the Speech Model table in AGENTS.md.
    enum Variant: String {
        /// Parakeet V3: NVIDIA's original Parakeet TDT 0.6B v3, a q4_k GGUF from its Mirror.
        case parakeet = "parakeet"
        case base = "base"
        case baseEn = "base_en"
        case hviske = "hviske"
        case ekko = "ekko"
        /// Fluid Speech Pro: FluidVoice's fine-tune of Parakeet TDT 0.6B v3, a q4_k GGUF from
        /// its Mirror. Always named as FluidVoice's, never as NVIDIA's Parakeet.
        case fluidSpeechPro = "fluid_speech_pro"
        /// Cohere Transcribe 2 Nano: Cohere Labs' smaller Transcribe 2 as a q4_k GGUF,
        /// downloaded from crispasr's maintainer's upstream repo at a pinned commit (no Mirror).
        case cohereTranscribe2Nano = "cohere_transcribe_2_nano"

        /// Stored ids an older build wrote that now mean another Speech Model:
        /// `parakeet_cpp`, the test build of Parakeet on parakeet.cpp, whose GGUF is
        /// byte-identical to Parakeet V3's. The Host rewrites them at launch
        /// (`ModelManager.migrateSpeechModelsIfNeeded`).
        static let retiredIds: [String: Variant] = ["parakeet_cpp": .parakeet]

        /// A stored id as a Speech Model, retired ids included, so a reader never depends on
        /// the Host having rewritten the selection yet. Use it wherever `preferredModelVariant`
        /// is read; nil for an id no build ever wrote.
        init?(storedId: String) {
            guard let variant = Variant(rawValue: storedId) ?? Self.retiredIds[storedId] else { return nil }
            self = variant
        }

        /// The Transcription Language id meaning "let the Speech Model decide".
        static let automaticLanguageId = "auto"

        /// The runtime that executes this Speech Model's weights.
        /// Replaces the old `isWhisper` flag, which stopped being a sufficient
        /// discriminator the moment a third engine arrived.
        enum Engine: String {
            /// parakeet.cpp running NVIDIA's Parakeet architecture: Parakeet V3 and Fluid
            /// Speech Pro, which take no language and write punctuated text.
            case parakeet
            /// crispasr's whisper backend.
            case whisper
            /// crispasr's cohere backend, the only runtime that reads hviske GGUF weights.
            case cohere
            /// parakeet.cpp running ekko, whose Raw Transcript then gets Punctuation
            /// Restoration. Its own engine: never called Parakeet, with its own loaded model.
            case ekko
            /// Cohere Transcribe: crispasr's cohere_v2 backend running Cohere Labs' Transcribe
            /// 2 weights. Not hviske's engine: different weights, backend and languages.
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

        /// The short name the keyboard's model switcher shows. Model names keep their own
        /// spelling and casing. Bare "Parakeet" is only ever NVIDIA's original.
        var shortName: String {
            switch self {
            case .parakeet: return "Parakeet"
            case .base: return "Whisper base"
            case .baseEn: return "Whisper base.en"
            case .hviske: return "hviske"
            case .ekko: return "ekko"
            case .fluidSpeechPro: return "Fluid Pro"
            case .cohereTranscribe2Nano: return "Cohere Nano"
            }
        }

        /// Who made it and what it covers, for the keyboard's model panel, where a tile is
        /// about 118 pt wide; nil shows the Language Lock instead. Fluid Speech Pro's always
        /// names FluidVoice, so it is never taken for NVIDIA's original.
        var keyboardHint: String? {
            switch self {
            case .parakeet: return "NVIDIA \u{00B7} 25 languages"
            case .fluidSpeechPro: return "FluidVoice fine-tune"
            case .cohereTranscribe2Nano: return "14 languages, no Danish"
            case .base, .baseEn, .hviske, .ekko: return nil
            }
        }

        /// Language Lock: the Transcription Languages this Speech Model accepts.
        /// `nil` means the full picker. Feeding a Speech Model a language it does not
        /// support yields a fluent wrong-language transcript and never an error, which
        /// is why the lock is declared data rather than a runtime guess.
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
        /// No Danish, and no other Nordic language.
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
        /// accepts the full list or several languages. The UI shows this instead of an
        /// enabled picker.
        var pinnedLanguageId: String? {
            if locksLanguageToAutomatic { return Variant.automaticLanguageId }
            guard let supported = supportedLanguages, supported.count == 1 else { return nil }
            return supported[0]
        }

        /// Human-readable form of the Language Lock, for the Dictation Readiness message.
        var languageLockLabel: String {
            switch self {
            case .parakeet, .fluidSpeechPro: return "automatic language detection"
            case .base: return "every language"
            case .baseEn: return "English"
            case .hviske, .ekko: return "Danish"
            case .cohereTranscribe2Nano:
                return "Arabic, Chinese, Dutch, English, French, German, Greek, Italian, Japanese, Korean, Polish, Portuguese, Spanish and Vietnamese"
            }
        }

        /// Language Lock check. A Speech Model locked to a language list accepts exactly
        /// that list, plus the automatic id: `auto` is the absence of a choice, not a
        /// conflicting one. `resolvedLanguageId` turns it into the pinned language of a
        /// one-language lock before any engine sees it; a Speech Model locked to several
        /// languages (Cohere Transcribe) detects among them, so it runs `auto` as is. Only
        /// an explicitly picked other language conflicts. A Speech Model locked to
        /// automatic accepts only automatic.
        func accepts(languageId: String) -> Bool {
            if languageId == Variant.automaticLanguageId { return true }
            if locksLanguageToAutomatic { return false }
            guard let supported = supportedLanguages else { return true }
            return supported.contains(languageId)
        }

        /// The Transcription Language the engine actually runs with. A Speech Model with
        /// a pinned language reads the automatic id as its own language; everything else
        /// keeps the stored id. This is the single place the stored picker id becomes an
        /// engine input, so a bare `auto` can never reach weights that cannot detect a
        /// language. Idempotent: resolving an already-resolved id returns it unchanged.
        func resolvedLanguageId(_ storedId: String) -> String {
            guard let pinned = pinnedLanguageId, storedId == Variant.automaticLanguageId else {
                return storedId
            }
            return pinned
        }

        var filename: String {
            switch self {
            // The same name the parakeet_cpp test build used for the same bytes, so a file it
            // downloaded is Parakeet V3's without a move.
            case .parakeet: return "parakeet-tdt-0.6b-v3-q4_k.gguf"
            case .base: return "ggml-base-q5_1.bin"
            case .baseEn: return "ggml-base.en-q5_1.bin"
            case .hviske: return "hviske-v5-tiny-q5_0.gguf"
            case .ekko: return "ekko-v1-tiny-q5_0.gguf"
            case .fluidSpeechPro: return "fluid-speech-pro-q4_k.gguf"
            case .cohereTranscribe2Nano: return "cohere-transcribe-2-nano-q4_k.gguf"
            }
        }

        /// The exact file a download must be, for a Speech Model pinned by size and sha256.
        /// A downloaded file that does not match is never installed. nil for the Speech
        /// Models fetched from an unpinned `main`, which only get the `minBytes` floor.
        var pinnedFile: PinnedFile? {
            switch self {
            case .base, .baseEn: return nil
            case .hviske:
                return PinnedFile(
                    bytes: 190_292_704,
                    sha256: "f3301e8d10cc0a0ce3ffb519a6441404fd25aa47fb7d8f66de056f33b6a7df49"
                )
            case .ekko:
                return PinnedFile(
                    bytes: 134_710_976,
                    sha256: "f5380485d80d552ae46313185126d7ade54b2e7360cb0d15b91f1ab26ced7791"
                )
            case .parakeet:
                return PinnedFile(
                    bytes: 675_200_864,
                    sha256: "993d73feb4206dadda865ab25bd64b50c48dc4d013c3bf6126a721f28b1d5ee8"
                )
            case .fluidSpeechPro:
                return PinnedFile(
                    bytes: 675_201_184,
                    sha256: "b903c2e271de38a7275561ec782bf653a846eb6f4b06c5f6aa437958c50d2fae"
                )
            case .cohereTranscribe2Nano:
                return PinnedFile(
                    bytes: 283_641_920,
                    sha256: "8371a9b6f043166d2775094de78bf070f949959abb5739be247c5300b8deb3b6"
                )
            }
        }

        /// Sanity floor for "these are real weights, not a truncated file or an error page".
        var minBytes: Int64 {
            switch self {
            case .base, .baseEn: return 50 * 1024 * 1024
            case .hviske, .ekko, .parakeet, .fluidSpeechPro, .cohereTranscribe2Nano:
                return pinnedFile?.bytes ?? 0
            }
        }

        /// Every Speech Model: each one's weights are a single file in the App Group
        /// container. ekko's are, though it also needs the Punctuation Model to count as ready.
        static let all: [Variant] = [
            .parakeet, .fluidSpeechPro, .cohereTranscribe2Nano, .base, .baseEn, .hviske, .ekko,
        ]
    }

    /// A downloaded file's pinned size and sha256.
    struct PinnedFile: Equatable {
        let bytes: Int64
        let sha256: String
    }

    /// ekko-pnc, the Punctuation Model every ekko Raw Transcript goes through: the runtime files Punctuation Restoration reads, as desktop pins them
    /// in `src/shared/punctuation-model-files.ts` (the Mirror's licence files are carried in
    /// `third-party/ekko-pnc` instead). Installed in its own App Group folder, beside the
    /// Speech Models, and downloaded as part of ekko.
    enum PunctuationModel {
        struct File: Equatable {
            /// Path inside the Mirror, and inside `directoryName`.
            let path: String
            let pinned: PinnedFile
        }

        /// The App Group folder the runtime files install into.
        static let directoryName = "ekko-pnc"

        /// What `EkkoPncModel` opens. The Punctuation Model is installed only with all three.
        static let runtimeFiles: [File] = [
            File(path: "pnc.int8.onnx", pinned: PinnedFile(
                bytes: 22_424_741,
                sha256: "46bb979d409731872f10b6cb71298594595f16368d2aec2fcaf94d87b4266527")),
            File(path: "tokenizer.json", pinned: PinnedFile(
                bytes: 2_301_084,
                sha256: "a1e0d43ee307ad7a1ccc23e6e5398d877a68ca7f576067ac507625a0d50e9502")),
            File(path: "config.json", pinned: PinnedFile(
                bytes: 1_062,
                sha256: "dc655c46f69eeb15dd43786ad58fb5862cc794b36cc9d2c426ab5bc4b01f23ca")),
        ]
    }

    /// The App Group container, or nil in a process without the entitlement.
    static var containerURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.app.codictate")
    }

    /// Where a Speech Model's weights live; nil without an App Group container.
    static func weightsPath(for variant: Variant) -> String? {
        containerURL?.appendingPathComponent(variant.filename).path
    }

    /// The weights are on disk at their `minBytes` floor.
    static func weightsArePresent(_ variant: Variant) -> Bool {
        guard let path = weightsPath(for: variant) else { return false }
        return fileSize(URL(fileURLWithPath: path)) >= variant.minBytes
    }

    /// App Group key holding the sha256 the Host last checked a pinned Speech Model's installed
    /// file against: the pin, written once the download passed `validateFile`, or what an
    /// older install actually hashed to. Cleared when the Speech Model is deleted
    /// (`AppGroupModelManager.deleteFiles` writes the same key).
    static func verifiedSha256Key(for variant: Variant) -> String {
        "speechModelVerifiedSha256.\(variant.rawValue)"
    }

    /// The folder holding ekko-pnc's runtime files, which `PunctuationRestorer` opens.
    static var punctuationModelDirectory: URL? {
        containerURL?.appendingPathComponent(PunctuationModel.directoryName, isDirectory: true)
    }

    /// Every ekko-pnc runtime file is on disk at its pinned size.
    static var punctuationModelIsInstalled: Bool {
        PunctuationModel.runtimeFiles.allSatisfy { file in
            guard let url = punctuationModelDirectory?.appendingPathComponent(file.path) else {
                return false
            }
            return fileSize(url) == file.pinned.bytes
        }
    }

    /// A Speech Model can run: its weights are on disk, and for ekko the Punctuation Model
    /// too (its Raw Transcript is lowercase and unpunctuated, and Punctuation Restoration
    /// always runs on it).
    static func filesAreInstalled(for variant: Variant) -> Bool {
        switch variant {
        case .parakeet, .fluidSpeechPro, .cohereTranscribe2Nano, .base, .baseEn, .hviske:
            return weightsArePresent(variant)
        case .ekko:
            return weightsArePresent(variant) && punctuationModelIsInstalled
        }
    }

    static func fileSize(_ url: URL) -> Int64 {
        let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
        return (attrs?[.size] as? Int64) ?? 0
    }
}
