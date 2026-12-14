package app.codictate.dictation.engine

import android.util.Log
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * The JNI surface of crispasr's whisper backend. crispasr is the ASR Harness behind Whisper,
 * hviske ([CohereNative]) and Cohere Transcribe 2 Nano ([CohereV2Native]). `libcodictate_crispasr.so` is our NDK build of crispasr with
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
/**
 * The thread count every crispasr engine decodes with: all cores but two, between 4 (iOS's
 * WhisperBridge.mm count, or every core of a smaller phone) and 8. On the moto g06 power
 * (2x A75 + 6x A55) 6 threads are 25-30% faster than 4. 8 were a little faster again on an
 * idle phone, but ggml's threads wait for each other at every step, so with any other app
 * busy a decode at 8 took 5-7x longer; two spare cores keep that from happening.
 *
 * Top level, not in [CrispAsrNative], so reading it loads no library.
 */
internal val CRISPASR_THREADS: Int = Runtime.getRuntime().availableProcessors().let { cores ->
    (cores - 2).coerceIn(minOf(cores, 4), 8)
}

/**
 * A cohere or cohere_v2 transcript's UTF-8 bytes as text, or "" (no speech) when they are not
 * valid UTF-8: iOS builds it with -[NSString stringWithUTF8String:], which yields nil there.
 */
internal fun decodeStrictUtf8(bytes: ByteArray, logPrefix: String): String = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
} catch (error: CharacterCodingException) {
    Log.w("CrispAsr", "$logPrefix transcript is not valid UTF-8")
    ""
}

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
