import AVFoundation
import Darwin
import Foundation

/// Abstraction over ASR backends (Parakeet, Whisper, cohere, ekko).
/// Conforming types must be safe to call from any thread; the router
/// serializes access so only one transcription runs at a time.
///
/// `languageId` is a Transcription Language **picker id**, not a harness language
/// code: see `TranscriptionLanguages`. It is already resolved against the selected
/// Speech Model by `SpeechModelCatalog.Variant.resolvedLanguageId`, so a Speech Model with
/// a pinned language never receives a bare `auto`. Each engine converts from there at
/// its own boundary -- Parakeet takes no language input, Whisper maps the id to a
/// whisper code, and cohere pins Danish.
///
/// Every engine but Parakeet is compiled into the Host and the Dictation AU
/// (`CodictateFormattingAU`) too, which runs it for the keyboard's In-keyboard path. The
/// engines never download: each is handed a `ModelPathProvider`, which in the Host may
/// download and in the AU only finds the file.
protocol TranscriptionEngine: AnyObject {
    func transcribe(wavPath: String, languageId: String) async throws -> String
    func warmUp() async throws
}

extension TranscriptionEngine {
    func warmUp() async throws {}
}

/// Resolves a Speech Model's weights on disk for an engine.
typealias ModelPathProvider = (SpeechModelCatalog.Variant) async throws -> String

/// Thrown by an engine whose run succeeded but heard no words. Its description is the
/// message the Host has always shown for it.
enum TranscriptionEngineError: LocalizedError {
    case noSpeech

    var errorDescription: String? { "No speech detected." }
}

/// Speech Model timing lines for on-device comparisons (`[ParakeetCpp]`, `[ParakeetFA]`),
/// appended to `<App Group>/Library/Logs/keyboard.log` in the same line shape as the keyboard's
/// and the Dictation AU's `AppGroupLog`, so the Host's timings land in the one file pulled from
/// a device. Here because the Host does not compile `AppGroupLog.swift` (adding it means a
/// prebuild); this file is compiled into the Host and the Dictation AU.
enum SpeechTimingLog {
    private static let queue = DispatchQueue(label: "app.codictate.speech-timing-log", qos: .utility)
    private static let process = ProcessInfo.processInfo.processName

    private static let fileURL: URL? = {
        guard let container = SpeechModelCatalog.containerURL else { return nil }
        let directory = container.appendingPathComponent("Library/Logs", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appendingPathComponent("keyboard.log")
    }()

    private static let timestamp: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss.SSS"
        return formatter
    }()

    /// `message` carries its own prefix. One `O_APPEND` write per line, as `AppGroupLog`
    /// writes, so processes interleave whole lines; `AppGroupLog` rotates the file.
    static func write(_ message: String) {
        NSLog("%@", message)
        let date = Date()
        let pid = getpid()
        queue.async {
            guard let url = fileURL else { return }
            let line = "\(timestamp.string(from: date)) \(process)[\(pid)] \(message)\n"
            let fd = open(url.path, O_WRONLY | O_APPEND | O_CREAT, 0o644)
            guard fd >= 0 else { return }
            defer { close(fd) }
            let bytes = Array(line.utf8)
            _ = bytes.withUnsafeBytes { Darwin.write(fd, $0.baseAddress, $0.count) }
        }
    }

    /// This process's memory: `[footprint X MB, available Y MB]` (available 0: no limit).
    static func memory() -> String {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        let megabyte = 1_048_576.0
        let available = Double(os_proc_available_memory()) / megabyte
        guard result == KERN_SUCCESS else {
            return String(format: "[footprint ?, available %.1f MB]", available)
        }
        return String(format: "[footprint %.1f MB, available %.1f MB]", Double(info.phys_footprint) / megabyte, available)
    }

    /// The recording's length in seconds; 0 when it cannot be read as audio.
    static func audioSeconds(wavPath: String) -> Double {
        guard let file = try? AVAudioFile(forReading: URL(fileURLWithPath: wavPath)),
              file.fileFormat.sampleRate > 0 else { return 0 }
        return Double(file.length) / file.fileFormat.sampleRate
    }
}
