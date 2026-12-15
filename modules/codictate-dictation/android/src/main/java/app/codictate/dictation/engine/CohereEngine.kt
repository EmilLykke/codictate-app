package app.codictate.dictation.engine

import android.os.SystemClock
import android.util.Log
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Danish hviske on crispasr's cohere backend, the only runtime that reads the hviske GGUF:
 * the Android counterpart of `targets/codictateapp/CohereEngine.swift` + `CohereBridge.mm`.
 * Runs `hviske-v5-tiny-q5_0.gguf` on the CPU (ADR-0006). hviske is not Cohere Transcribe
 * ([CohereTranscribeEngine]): other weights, another backend, Danish only.
 *
 * Codictate cuts the recording itself ([AudioSlicer.Options.HVISKE]) and transcribes slice by
 * slice, in order, joining the texts with one space, as [ParakeetCppEngine] does. Never the
 * whole recording in one call: crispasr would cut it into 30 s windows itself, and hviske
 * writes about one utterance per decode, so a window holding a long pause often lost the speech
 * on one side of it (a 5 min Danish recording came back with 417 of its 577 words). Slices
 * also cap the model's memory. A recording with no speech throws [NoSpeechException].
 *
 * The model loads on the first [warmUp] or [transcribe], on [Dispatchers.IO]; decoding runs on
 * [Dispatchers.Default]. Calls are serialized. cohere has no abort hook, so a cancelled
 * [transcribe] finishes the slice running and stops before the next one.
 *
 * [release] may be called from any thread and never blocks on a running transcription: the
 * model is freed at once, or when that transcription returns.
 */
class CohereEngine(private val modelPath: String) : TranscriptionEngine {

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
     * `languageId` is ignored, and by the time it arrives it is already `da`: the Speech
     * Model resolves the automatic id to Danish and the Language Lock refuses every other
     * Transcription Language before a Dictation turn starts.
     */
    override suspend fun transcribe(wavPath: String, languageId: String): String = calls.withLock {
        val started = SystemClock.elapsedRealtime()
        withContext(Dispatchers.IO) { loadIfNeeded() }
        val running = synchronized(lock) {
            check(!released) { RELEASED }
            busy = true
            handle
        }
        try {
            val samples = withContext(Dispatchers.IO) { CohereNative.readWav(wavPath) }
            val audioSeconds = samples.size.toDouble() / SAMPLE_RATE
            val slices = withContext(Dispatchers.Default) {
                AudioSlicer.plan(samples, SAMPLE_RATE, AudioSlicer.Options.HVISKE)
            }
            if (slices.isEmpty()) {
                Log.i(TAG, "[Cohere] %.1f s audio: no speech (0 slices)".format(Locale.ROOT, audioSeconds))
                throw NoSpeechException()
            }
            val texts = ArrayList<String>(slices.size)
            for (slice in slices) {
                currentCoroutineContext().ensureActive()
                val bytes = withContext(Dispatchers.Default) {
                    CohereNative.transcribe(running, samples, slice.startSample, slice.endSample, PINNED_LANGUAGE)
                }
                texts.add(decodeStrictUtf8(bytes, "[Cohere]").trim())
            }
            val text = ParakeetCppEngine.joinSliceTexts(texts)
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
            Log.i(
                TAG,
                "[Cohere] transcribed %.1f s audio in %.2f s (RTF %.3f), %d slices (%s)".format(
                    Locale.ROOT, audioSeconds, seconds, if (audioSeconds > 0) seconds / audioSeconds else 0.0,
                    slices.size, PINNED_LANGUAGE,
                ),
            )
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
            CohereNative.load(modelPath, ENGINE_THREADS)
        } catch (error: LinkageError) {
            Log.e(TAG, "[Cohere] crispasr failed to load", error)
            throw IllegalStateException("Could not load the speech engine.", error)
        }
        if (loaded == 0L) throw IllegalStateException("Could not load the Danish speech model.")
        Log.i(TAG, "[Cohere] loaded in ${SystemClock.elapsedRealtime() - started} ms")
        synchronized(lock) {
            if (released) {
                CohereNative.free(loaded)
                throw IllegalStateException(RELEASED)
            }
            handle = loaded
        }
    }

    /** Under [lock]. */
    private fun freeLocked() {
        if (handle == 0L) return
        CohereNative.free(handle)
        handle = 0L
    }

    private companion object {
        const val TAG = "CrispAsr"
        const val RELEASED = "The Danish speech engine was released."
        private const val SAMPLE_RATE = 16_000

        /**
         * hviske is Danish only, so the language is pinned rather than passed through: a
         * wrong code yields a fluent wrong-language transcript and never an error, and
         * upstream autodetect is unimplemented. iOS: `CohereEngine.pinnedLanguageId`.
         */
        const val PINNED_LANGUAGE = "da"
    }
}

/**
 * The JNI surface of crispasr's cohere backend (`src/main/cpp/cohere_jni.cpp`, built into
 * `libcodictate_crispasr_jni.so` beside the whisper bridge in [CrispAsrNative]). Loads the same
 * two libraries on first use; a second `loadLibrary` of a loaded library is a no-op.
 *
 * Every call blocks and must run off the main thread; a handle is used by one call at a time.
 */
internal object CohereNative {
    init {
        System.loadLibrary("codictate_crispasr")
        System.loadLibrary("codictate_crispasr_jni")
    }

    /** Loads a hviske GGUF on the CPU. Returns a handle, or 0 when it cannot load. */
    external fun load(modelPath: String, threads: Int): Long

    /** Frees the model behind [handle]. Never while a [transcribe] on it runs. */
    external fun free(handle: Long)

    /** Reads a WAV as 16 kHz mono float PCM. Throws [IllegalStateException] when it cannot. */
    external fun readWav(wavPath: String): FloatArray

    /**
     * Transcribes `samples[start, end)` as one slice in an ISO-639-1 language (`da`; empty also
     * means Danish). Returns the untrimmed transcript as UTF-8, empty when nothing was heard.
     * Throws [IllegalStateException] with the message the Host shows.
     */
    external fun transcribe(handle: Long, samples: FloatArray, start: Int, end: Int, language: String): ByteArray
}
