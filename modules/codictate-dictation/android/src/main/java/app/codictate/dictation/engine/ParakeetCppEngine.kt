package app.codictate.dictation.engine

import android.os.SystemClock
import android.util.Log
import app.codictate.dictation.SpeechEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The Speech Models parakeet.cpp runs, the Android counterpart of
 * `targets/codictateapp/ParakeetCppEngine.swift` + `EkkoBridge.mm`, on our NDK build of
 * parakeet.cpp with the mmap patch (docs/adr/0004, 0006), CPU only. One instance per Speech
 * Engine:
 *
 * - [SpeechEngine.EKKO]: the Danish ekko (RyeAI ekko-v1-tiny, q5_0): ekko's slices
 *   ([AudioSlicer.Options.EKKO]), its attention context (128), and a Raw Transcript that is
 *   lowercase and unpunctuated, exactly what ekko said. Punctuation Restoration runs after
 *   the engine, never here.
 * - [SpeechEngine.PARAKEET]: Parakeet V3 (NVIDIA's original) or Fluid Speech Pro (FluidVoice's
 *   fine-tune), whichever GGUF [modelPath] names: desktop's default slices, the model's own
 *   attention, punctuated text. `[Parakeet]` timing lines go to logcat.
 *
 * iOS passes the Speech Model with every call; on Android the router builds one engine per
 * installed weights file (`EngineProvider`) and releases it before building the other
 * Speech Model's on the same Speech Engine, so a switch between Parakeet V3 and Fluid Speech
 * Pro loads the other GGUF in place of the first, as on iOS.
 *
 * Codictate cuts the recording itself ([AudioSlicer]) and transcribes slice by slice, in
 * order, one at a time: never the whole recording in one call, since the model's memory grows
 * with the square of the audio's length. A recording with no speech throws
 * [NoSpeechException], like every Android engine (iOS returns "").
 *
 * The model loads on the first [warmUp] or [transcribe], on [Dispatchers.IO]; decoding runs on
 * [Dispatchers.Default]. Calls are serialized, so a [warmUp] still loading when [transcribe]
 * arrives is waited for, never loaded twice. Thanks to the mmap patch the GGUF is mapped and
 * the mapping is the weight buffer: the weights stay clean, file-backed pages the kernel can
 * drop under pressure and read again, never anonymous memory (Parakeet V3 peaks at about
 * 190 MB of its own memory for a 60 s recording, against 770 MB unpatched for 15 s). The load
 * reads the file through once so the first slice does not fault the weights in from flash:
 * 0.2 s when the file is cached, about 2.2 s (Parakeet) or 0.5 s (ekko) when it is not.
 * parakeet.cpp has no abort hook: a cancelled [transcribe] finishes the slice running and stops
 * before the next one.
 *
 * [release] may be called from any thread and never blocks on a running transcription: the
 * model is freed at once, or when that transcription returns.
 */
class ParakeetCppEngine(
    private val engine: SpeechEngine,
    private val modelPath: String,
) : TranscriptionEngine {

    init {
        require(engine == SpeechEngine.EKKO || engine == SpeechEngine.PARAKEET) {
            "parakeet.cpp runs ekko and Parakeet only, not ${engine.id}"
        }
    }

    private val calls = Mutex()

    /** Guards the three fields below against [release], which is not a suspend function. */
    private val lock = Any()
    private var handle = 0L
    private var busy = false
    private var released = false

    private val isEkko get() = engine == SpeechEngine.EKKO

    /** `PARAKEET_ATT_CONTEXT`: ekko's 128 (as desktop runs it), or the model's own attention. */
    private val attentionContext: String? get() = if (isEkko) EKKO_ATTENTION_CONTEXT else null

    private val sliceOptions get() = if (isEkko) AudioSlicer.Options.EKKO else AudioSlicer.Options.DEFAULTS

    private val modelName get() = File(modelPath).name

    override suspend fun warmUp() {
        calls.withLock {
            val loadMs = withContext(Dispatchers.IO) { loadIfNeeded() }
            if (loadMs != null) {
                Log.i(TAG, "[Parakeet] $modelName load ${loadMs} ms (warm-up, $ENGINE_THREADS threads) ${residentMemory()}")
            } else {
                Log.i(TAG, "[Parakeet] $modelName load skipped: already loaded")
            }
        }
    }

    /**
     * `languageId` is ignored: the Language Lock pins ekko to Danish before a turn starts, and
     * Parakeet V3 and Fluid Speech Pro take no language.
     */
    override suspend fun transcribe(wavPath: String, languageId: String): String = calls.withLock {
        val started = SystemClock.elapsedRealtime()
        val loadMs = withContext(Dispatchers.IO) { loadIfNeeded() }
        val running = synchronized(lock) {
            check(!released) { RELEASED }
            busy = true
            handle
        }
        try {
            val samples = withContext(Dispatchers.IO) { ParakeetNative.readWav(wavPath) }
            val audioSeconds = samples.size.toDouble() / SAMPLE_RATE
            val slices = withContext(Dispatchers.Default) {
                AudioSlicer.plan(samples, SAMPLE_RATE, sliceOptions)
            }
            if (slices.isEmpty()) {
                Log.i(TAG, "[Parakeet] $modelName transcribe %.1f s audio: no speech (0 slices)".format(Locale.ROOT, audioSeconds))
                throw NoSpeechException()
            }
            val attention = attentionContext
            val texts = ArrayList<String>(slices.size)
            for (slice in slices) {
                currentCoroutineContext().ensureActive()
                val bytes = withContext(Dispatchers.Default) {
                    ParakeetNative.transcribe(
                        running, samples, slice.startSample, slice.endSample, ENGINE_THREADS, attention,
                    )
                }
                texts.add(decodeUtf8(bytes).trim())
            }
            val transcript = joinSliceTexts(texts)
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
            val model = loadMs?.let { "loaded here in $it ms" } ?: "already loaded"
            Log.i(
                TAG,
                "[Parakeet] %s transcribe %.1f s audio in %.2f s (RTF %.3f), %d slices, model %s, CPU %d threads, %d chars %s".format(
                    Locale.ROOT, modelName, audioSeconds, seconds, if (audioSeconds > 0) seconds / audioSeconds else 0.0,
                    slices.size, model, ENGINE_THREADS, transcript.length, residentMemory(),
                ),
            )
            if (transcript.isEmpty()) throw NoSpeechException()
            transcript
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

    /** Blocking; runs on [Dispatchers.IO] while holding [calls]. Returns the load's ms, or null when loaded. */
    private fun loadIfNeeded(): Long? {
        synchronized(lock) {
            check(!released) { RELEASED }
            if (handle != 0L) return null
        }
        val started = SystemClock.elapsedRealtime()
        val loaded = try {
            ParakeetNative.load(modelPath, ENGINE_THREADS, attentionContext)
        } catch (error: LinkageError) {
            // The .so is missing for this ABI, or failed to load (ExceptionInInitializerError
            // on first use, NoClassDefFoundError after).
            Log.e(TAG, "[Parakeet] parakeet.cpp failed to load", error)
            throw IllegalStateException("Could not load the speech engine.", error)
        }
        synchronized(lock) {
            if (released) {
                ParakeetNative.free(loaded)
                throw IllegalStateException(RELEASED)
            }
            handle = loaded
        }
        return SystemClock.elapsedRealtime() - started
    }

    /** Under [lock]. */
    private fun freeLocked() {
        if (handle == 0L) return
        ParakeetNative.free(handle)
        handle = 0L
    }

    /** parakeet.cpp's text, strictly: iOS fails the run when it is not UTF-8 (EkkoBridge error 4). */
    private fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (error: CharacterCodingException) {
        throw IllegalStateException("The speech model returned text that is not UTF-8.", error)
    }

    internal companion object {
        const val TAG = "Parakeet"
        const val RELEASED = "The speech engine was released."
        private const val SAMPLE_RATE = 16_000
        /** desktop's EKKO_ENV (ekko-engine.ts): the attention context the gate (#78) measured. */
        private const val EKKO_ATTENTION_CONTEXT = "128"

        /**
         * Desktop's `joinTranscriptPieces(texts, { separateDecodes: true })` for trimmed slice
         * texts: empty ones dropped, one space between the rest. ParakeetCppEngine.swift:
         * `joinSliceTexts`.
         */
        fun joinSliceTexts(texts: List<String>): String = texts.filter { it.isNotEmpty() }.joinToString(" ")

        /** VmRSS split into anonymous and file-backed pages, for the timing lines. */
        private fun residentMemory(): String = try {
            val fields = File("/proc/self/status").readLines()
                .filter { it.startsWith("RssAnon:") || it.startsWith("RssFile:") || it.startsWith("VmHWM:") }
                .joinToString(" ") { line ->
                    val (key, value) = line.split(':', limit = 2)
                    "$key ${(value.trim().substringBefore(' ').toLongOrNull() ?: 0) / 1024} MB"
                }
            "($fields)"
        } catch (error: Exception) {
            ""
        }
    }
}

/**
 * The JNI surface of parakeet.cpp's C API (`src/main/cpp/parakeet_jni.cpp`, built into
 * `libcodictate_parakeet_jni.so`, which links only `libcodictate_parakeet.so`: our NDK build of
 * parakeet.cpp with ggml linked in privately, docs/adr/0006; their `_v80` baseline variants on an
 * ARMv8.0 CPU, [EngineLibrary]). The libraries load the first time anything here is touched,
 * never at app start.
 *
 * Every call blocks and must run off the main thread; a handle is used by one call at a time.
 */
internal object ParakeetNative {
    init {
        EngineLibrary.PARAKEET.load()
    }

    /**
     * Loads a GGUF on the CPU with `threads` compute threads and `attentionContext` (ekko's
     * "128", or null). Returns a handle; throws [IllegalStateException] with parakeet.cpp's
     * reason when it cannot load.
     */
    external fun load(modelPath: String, threads: Int, attentionContext: String?): Long

    /** Frees the model behind [handle]. Never while a [transcribe] on it runs. */
    external fun free(handle: Long)

    /** Reads a WAV as 16 kHz mono float PCM. Throws [IllegalStateException] when it cannot. */
    external fun readWav(wavPath: String): FloatArray

    /**
     * Transcribes `samples[start, end)` as one slice. Returns the untrimmed transcript as UTF-8
     * (lowercase and unpunctuated for ekko, empty when nothing was heard). Throws
     * [IllegalStateException] with the message the Host shows.
     */
    external fun transcribe(
        handle: Long,
        samples: FloatArray,
        start: Int,
        end: Int,
        threads: Int,
        attentionContext: String?,
    ): ByteArray
}
