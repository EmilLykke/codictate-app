package app.codictate.dictation.engine

import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Speech Engine Cohere Transcribe: Cohere Labs' Transcribe 2 weights on crispasr's
 * cohere_v2 backend, the Android counterpart of `targets/codictateapp/CohereTranscribeEngine.swift`
 * + `CohereV2Bridge.mm`. Runs `cohere-transcribe-2-nano-q4_k.gguf` on the CPU (ADR-0006). It
 * speaks 14 languages, detects among them when the Transcription Language is automatic, and
 * always writes the clean transcript.
 *
 * The model loads on the first [warmUp] or [transcribe], on [Dispatchers.IO]; decoding runs on
 * [Dispatchers.Default]. Calls are serialized. cohere_v2 has no abort hook, so a cancelled
 * [transcribe] finishes its native run before the cancellation propagates.
 *
 * [release] may be called from any thread and never blocks on a running transcription: the
 * model is freed at once, or when that transcription returns.
 */
class CohereTranscribeEngine(private val modelPath: String) : TranscriptionEngine {

    private val calls = Mutex()

    /** Guards the three fields below against [release], which is not a suspend function. */
    private val lock = Any()
    private var handle = 0L
    private var busy = false
    private var released = false

    override suspend fun warmUp() {
        calls.withLock { withContext(Dispatchers.IO) { loadIfNeeded() } }
    }

    /**
     * `languageId` is a picker id the Language Lock has already accepted: `auto` or one of
     * the model's 14. Cohere Transcribe's codes are whisper's for those (both Mandarin rows
     * are `zh`), and `auto` stays `auto`, which the model detects.
     */
    override suspend fun transcribe(wavPath: String, languageId: String): String = calls.withLock {
        withContext(Dispatchers.IO) { loadIfNeeded() }
        val running = synchronized(lock) {
            check(!released) { RELEASED }
            busy = true
            handle
        }
        try {
            val language = WhisperLanguages.whisperCode(languageId)
            val started = SystemClock.elapsedRealtime()
            val bytes = withContext(Dispatchers.Default) {
                CohereV2Native.transcribe(running, wavPath, language)
            }
            Log.i(TAG, "[CohereV2] transcribed in ${SystemClock.elapsedRealtime() - started} ms ($language)")
            val text = decodeStrictUtf8(bytes).trim()
            if (text.isEmpty()) throw NoSpeechException()
            text
        } finally {
            synchronized(lock) {
                busy = false
                if (released) freeLocked()
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            released = true
            if (!busy) freeLocked()
        }
    }

    // -- private ------------------------------------------------------------------------

    /** Blocking; runs on [Dispatchers.IO] while holding [calls]. */
    private fun loadIfNeeded() {
        synchronized(lock) {
            check(!released) { RELEASED }
            if (handle != 0L) return
        }
        val started = SystemClock.elapsedRealtime()
        val loaded = try {
            CohereV2Native.load(modelPath, THREADS)
        } catch (error: LinkageError) {
            Log.e(TAG, "[CohereV2] crispasr failed to load", error)
            throw IllegalStateException("Could not load the speech engine.", error)
        }
        if (loaded == 0L) throw IllegalStateException("Could not load Cohere Transcribe.")
        Log.i(TAG, "[CohereV2] loaded in ${SystemClock.elapsedRealtime() - started} ms")
        synchronized(lock) {
            if (released) {
                CohereV2Native.free(loaded)
                throw IllegalStateException(RELEASED)
            }
            handle = loaded
        }
    }

    /** Under [lock]. */
    private fun freeLocked() {
        if (handle == 0L) return
        CohereV2Native.free(handle)
        handle = 0L
    }

    private companion object {
        const val TAG = "CrispAsr"
        const val RELEASED = "The Cohere Transcribe engine was released."

        /**
         * The same count as WhisperEngine's THREADS (all cores but two, between 4 and 8);
         * keep the two in step until they share one constant.
         */
        val THREADS = Runtime.getRuntime().availableProcessors().let { cores ->
            (cores - 2).coerceIn(minOf(cores, 4), 8)
        }

        /**
         * iOS builds the transcript with -[NSString stringWithUTF8String:], which yields nil
         * (no speech) for invalid UTF-8; a strict decoder does the same here.
         */
        fun decodeStrictUtf8(bytes: ByteArray): String = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (error: CharacterCodingException) {
            Log.w(TAG, "[CohereV2] transcript is not valid UTF-8")
            ""
        }
    }
}

/**
 * The JNI surface of crispasr's cohere_v2 backend (`src/main/cpp/cohere_v2_jni.cpp`, built into
 * `libcodictate_crispasr_jni.so` beside the whisper bridge in [CrispAsrNative]). Loads the same
 * two libraries on first use; a second `loadLibrary` of a loaded library is a no-op.
 *
 * Every call blocks and must run off the main thread; a handle is used by one call at a time.
 */
internal object CohereV2Native {
    init {
        System.loadLibrary("codictate_crispasr")
        System.loadLibrary("codictate_crispasr_jni")
    }

    /** Loads a Cohere Transcribe 2 GGUF on the CPU. Returns a handle, or 0 when it cannot load. */
    external fun load(modelPath: String, threads: Int): Long

    /** Frees the model behind [handle]. Never while a [transcribe] on it runs. */
    external fun free(handle: Long)

    /**
     * Transcribes a WAV file in the clean mode with a Cohere Transcribe language code (`en`,
     * `zh`, ...) or `auto`. Returns the untrimmed transcript as UTF-8, empty when nothing was
     * heard. Throws [IllegalStateException] with the message the Host shows.
     */
    external fun transcribe(handle: Long, wavPath: String, language: String): ByteArray
}
