package app.codictate.dictation.engine

/**
 * The JNI surface of crispasr, the ASR Harness behind Whisper (and later hviske and
 * Cohere Transcribe 2 Nano). `libcodictate_crispasr.so` is our NDK build of crispasr with
 * ggml linked in privately (docs/adr/0006); `libcodictate_crispasr_jni.so` is the thin
 * wrapper in `src/main/cpp/`.
 *
 * The libraries load the first time anything here is touched, never at app start, so a
 * launch that never transcribes with crispasr never maps them.
 *
 * Every call blocks and must run off the main thread. A handle is used by one call at a
 * time, except [whisperAbort], which may come from any thread. Use the engines, not this
 * object, from the Host.
 */
internal object CrispAsrNative {
    init {
        System.loadLibrary("codictate_crispasr")
        System.loadLibrary("codictate_crispasr_jni")
    }

    /** Loads a whisper GGML model on the CPU. Returns a handle, or 0 when it cannot load. */
    external fun whisperInit(modelPath: String): Long

    /** Frees the model behind [handle]. Never while a [whisperTranscribe] on it runs. */
    external fun whisperFree(handle: Long)

    /** Makes a running [whisperTranscribe] on [handle] stop early and throw. */
    external fun whisperAbort(handle: Long)

    /**
     * Transcribes a WAV file with whisper's language code (`en`, `zh`, or `auto` to detect).
     * Returns the trimmed transcript as UTF-8, empty when nothing was heard. Throws
     * [IllegalStateException] with the message the Host shows when the audio cannot be
     * read or whisper fails.
     */
    external fun whisperTranscribe(handle: Long, wavPath: String, language: String, threads: Int): ByteArray
}
