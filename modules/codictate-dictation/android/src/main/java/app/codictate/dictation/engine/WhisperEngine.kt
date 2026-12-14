package app.codictate.dictation.engine

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Whisper on crispasr's whisper backend, the Android counterpart of
 * `targets/codictateapp/WhisperEngine.swift` + `WhisperBridge.mm`. Runs `ggml-base-q8_0.bin`
 * or `ggml-base.en-q8_0.bin` (iOS: q5_1) on the CPU (ADR-0006: no GPU backend on Android).
 *
 * The model loads on the first [warmUp] or [transcribe], on [Dispatchers.IO]; decoding runs
 * on [Dispatchers.Default]. Calls are serialized, so a [warmUp] still loading when
 * [transcribe] arrives is waited for, never loaded twice. Cancelling the coroutine of a
 * running [transcribe] aborts whisper at its next step.
 *
 * [release] may be called from any thread, the main thread included: it never blocks on a
 * running transcription. The model is freed at once, or when that transcription returns.
 */
class WhisperEngine(private val modelPath: String) : TranscriptionEngine {

    /** Serializes load and transcribe, like iOS's serial queue. */
    private val calls = Mutex()

    /** Guards the three fields below against [release], which is not a suspend function. */
    private val lock = Any()
    private var handle = 0L
    private var busy = false
    private var released = false

    override suspend fun warmUp() {
        calls.withLock { withContext(Dispatchers.IO) { loadIfNeeded() } }
    }

    override suspend fun transcribe(wavPath: String, languageId: String): String = calls.withLock {
        withContext(Dispatchers.IO) { loadIfNeeded() }
        val running = synchronized(lock) {
            check(!released) { RELEASED }
            busy = true
            handle
        }
        try {
            // The value is a picker id, not a whisper code: `zh-cn` and `zh-tw` are both
            // whisper `zh`. Converted here, at the Harness boundary, as on iOS.
            val language = WhisperLanguages.whisperCode(languageId)
            val started = SystemClock.elapsedRealtime()
            val bytes = abortingOnCancel(running) {
                CrispAsrNative.whisperTranscribe(running, wavPath, language, THREADS)
            }
            Log.i(TAG, "[Whisper] transcribed in ${SystemClock.elapsedRealtime() - started} ms ($language)")
            val text = String(bytes, Charsets.UTF_8)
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
        val loaded = try {
            CrispAsrNative.whisperInit(modelPath)
        } catch (error: LinkageError) {
            // The .so is missing for this ABI, or failed to load (ExceptionInInitializerError
            // on first use, NoClassDefFoundError after).
            Log.e(TAG, "[Whisper] crispasr failed to load", error)
            throw IllegalStateException("Could not load the speech engine.", error)
        }
        if (loaded == 0L) throw IllegalStateException("Could not load the speech model.")
        synchronized(lock) {
            if (released) {
                CrispAsrNative.whisperFree(loaded)
                throw IllegalStateException(RELEASED)
            }
            handle = loaded
        }
    }

    /** Under [lock]. */
    private fun freeLocked() {
        if (handle == 0L) return
        CrispAsrNative.whisperFree(handle)
        handle = 0L
    }

    /**
     * Runs the blocking [work] on [Dispatchers.Default]. If the caller is cancelled meanwhile,
     * whisper is told to stop, and the cancellation propagates once the native call returns,
     * so the model is never freed under a running decode.
     */
    private suspend fun <T> abortingOnCancel(running: Long, work: () -> T): T = coroutineScope {
        val decode = async(Dispatchers.Default) { work() }
        try {
            decode.await()
        } catch (cancelled: CancellationException) {
            CrispAsrNative.whisperAbort(running)
            throw cancelled
        }
    }

    private companion object {
        const val TAG = "CrispAsr"
        const val RELEASED = "The Whisper engine was released."

        /**
         * All cores but two, between 4 (iOS's WhisperBridge.mm count, or every core of a
         * smaller phone) and 8. On the moto g06 power (2x A75 + 6x A55) 6 threads are 25-30%
         * faster than 4. 8 were a little faster again on an idle phone, but ggml's threads
         * wait for each other at every step, so with any other app busy a decode at 8 took
         * 5-7x longer; two spare cores keep that from happening.
         */
        val THREADS = Runtime.getRuntime().availableProcessors().let { cores ->
            (cores - 2).coerceIn(minOf(cores, 4), 8)
        }
    }
}

/**
 * Transcription Language picker id -> whisper language code, ported from
 * `targets/codictateapp/TranscriptionLanguages.swift` (itself from
 * `src/constants/transcription-languages.ts`). Keep the three in sync.
 */
internal object WhisperLanguages {

    /** The picker id meaning "let the Speech Model decide". */
    const val AUTOMATIC_ID = "auto"

    /** What whisper's `language` wants when it should detect the language. */
    const val WHISPER_AUTO_CODE = "auto"

    /** In the picker's own label order. */
    private val idToWhisperCode: Map<String, String> = mapOf(
        "af" to "af",
        "sq" to "sq",
        "ar" to "ar",
        "hy" to "hy",
        "az" to "az",
        "eu" to "eu",
        "be" to "be",
        "bn" to "bn",
        "yue-cn" to "yue", // Cantonese (CN)
        "yue-hk" to "yue", // Cantonese (HK)
        "ca" to "ca",
        "cs" to "cs",
        "da" to "da",
        "nl" to "nl",
        "en" to "en",
        "et" to "et",
        "fi" to "fi",
        "fr" to "fr",
        "gl" to "gl",
        "de" to "de",
        "el" to "el",
        "he" to "he",
        "hi" to "hi",
        "hu" to "hu",
        "id" to "id",
        "it" to "it",
        "ja" to "ja",
        "kk" to "kk",
        "ko" to "ko",
        "lv" to "lv",
        "lt" to "lt",
        "mk" to "mk",
        "zh-cn" to "zh", // Mandarin (CN)
        "zh-tw" to "zh", // Mandarin (TW)
        "mr" to "mr",
        "ne" to "ne",
        "nn" to "nn",
        "fa" to "fa",
        "pl" to "pl",
        "pt" to "pt",
        "pa" to "pa",
        "ro" to "ro",
        "ru" to "ru",
        "sr" to "sr",
        "sk" to "sk",
        "sl" to "sl",
        "es" to "es",
        "sw" to "sw",
        "sv" to "sv",
        "ta" to "ta",
        "th" to "th",
        "tr" to "tr",
        "uk" to "uk",
        "ur" to "ur",
        "vi" to "vi",
        "cy" to "cy",
    )

    fun isValid(id: String): Boolean = id == AUTOMATIC_ID || idToWhisperCode.containsKey(id)

    /**
     * whisper's language code for a picker id. The automatic id, an empty string and any id
     * this table does not know all resolve to `auto`: whisper detects rather than
     * transcribing in a wrong language, and an unknown id is a bug in the picker rather than
     * a language.
     */
    fun whisperCode(id: String): String {
        val trimmed = id.trim().lowercase()
        if (trimmed.isEmpty() || trimmed == AUTOMATIC_ID) return WHISPER_AUTO_CODE
        return idToWhisperCode[trimmed] ?: WHISPER_AUTO_CODE
    }
}
