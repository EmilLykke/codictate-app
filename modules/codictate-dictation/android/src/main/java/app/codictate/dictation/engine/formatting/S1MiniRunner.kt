package app.codictate.dictation.engine.formatting

import android.os.SystemClock
import android.util.Log
import app.codictate.dictation.engine.ENGINE_THREADS
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException

/**
 * S1-mini on llama.cpp, the Android counterpart of `targets/codictateapp/S1MiniBridge.mm`:
 * one model, loaded on its own thread on the first [prewarm] or [format] and kept until
 * [release]. Every load, run and free happens on that thread, so a format never races a
 * release and nothing loads twice. CPU only (ADR-0006): prompts are read on [ENGINE_THREADS]
 * threads, and at most 4 of them generate (s1mini.cpp's `kGenerationThreads`).
 *
 * The GGUF is memory-mapped and the weights run from the mapping, so they are clean,
 * file-backed pages the kernel can drop under pressure (about 40 MB of anonymous memory
 * beside them on the moto g06 power, against 420 MB with llama.cpp's weight repacking, which
 * is twice as fast at reading the prompt). Every load first reads whatever part of the file
 * the page cache misses ([S1MiniNative.pageIn]), in order, instead of leaving it to the page
 * faults of the first turn.
 *
 * Beside the model, the native side keeps one context of 512 tokens (a 56 MB KV cache) between
 * calls, so a turn reads only the part of its prompt that differs from the last one; [release]
 * frees it with the model. A chunk too long for it runs in a context of its own. [prewarm]
 * fills it with the prompt prefix every turn shares while the user speaks, and stops while a
 * Speech Model transcribes ([holdingPrewarm]).
 *
 * A [format] whose caller is cancelled (the Formatting Manager's timeout) stops the run at its
 * next token, or inside the decode it is in, through [S1MiniNative.cancelPending].
 */
class S1MiniRunner {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "codictate-s1-mini").apply { isDaemon = true }
    }

    /** Only touched on [worker]. */
    private var handle = 0L
    private var loadedPath: String? = null

    /** Bumped by every [release]: a prewarm in progress stops. */
    private val releases = AtomicInteger(0)

    /** Whether the model is loaded (or loading would be a no-op). Any thread. */
    @Volatile var isLoaded = false
        private set

    /**
     * Loads the model on its thread if it is not loaded, after paging in what the page cache
     * misses, and reads the prompt prefix of a turn with [style] and [context] into the kept
     * context; returns once it has, or failed. Cheap when all of it is done. Never throws.
     */
    suspend fun prewarm(modelPath: String, style: String, context: String): Boolean {
        val done = CompletableDeferred<Boolean>()
        val submitted = submit {
            done.complete(
                runCatching { runPrewarm(modelPath, style, context) }.getOrElse { logFailure("prewarm", it); false },
            )
        }
        if (!submitted) return false
        return done.await()
    }

    /**
     * Cleans one chunk. Returns the cleaned text; an empty string is a successful cleanup with
     * no output. Throws on any fault, so the caller keeps the transcript.
     */
    suspend fun format(chunk: String, modelPath: String, style: String, context: String): String {
        val epoch = S1MiniNative.cancelEpoch()
        val result = CompletableDeferred<Result<String>>()
        formatQueued(+1)
        val submitted = submit {
            formatQueued(-1)
            // A request whose caller already gave up runs nothing.
            if (result.isCompleted) return@submit
            result.complete(
                runCatching {
                    check(load(modelPath)) { "S1-mini could not be loaded." }
                    decodeUtf8(
                        S1MiniNative.format(handle, chunk.toByteArray(Charsets.UTF_8), style, context, ENGINE_THREADS, epoch),
                    ).trim()
                },
            )
        }
        if (!submitted) formatQueued(-1)
        check(submitted) { "S1-mini is shut down." }
        try {
            return result.await().getOrThrow()
        } catch (cancelled: CancellationException) {
            // The run stops at its next token; its result is dropped.
            result.complete(Result.failure(cancelled))
            runCatching { S1MiniNative.cancelPending() }
            throw cancelled
        }
    }

    /** Frees the model after any run already queued. The next call loads it again. Any thread; never blocks. */
    fun release() {
        releases.incrementAndGet()
        wakePrewarm()
        submit {
            val loaded = handle
            if (loaded == 0L) return@submit
            handle = 0L
            loadedPath = null
            isLoaded = false
            S1MiniNative.free(loaded)
            Log.i(TAG, "[S1Mini] model unloaded")
        }
    }

    /** On [worker]. */
    private fun runPrewarm(modelPath: String, style: String, context: String): Boolean {
        val started = SystemClock.elapsedRealtime()
        val releasesAtStart = releases.get()
        val epoch = S1MiniNative.cancelEpoch()
        // A loaded model's pages may have been dropped since: the check is cheap when they were not.
        val pageIn = if (handle != 0L && loadedPath == modelPath) pageIn(modelPath) else null
        val loadMs = SystemClock.elapsedRealtime()
        if (!load(modelPath)) return false
        val prefillStarted = SystemClock.elapsedRealtime()
        var heldMs = 0L
        var steps = 0
        var yields = 0
        var first: IntArray? = null
        while (true) {
            if (releases.get() != releasesAtStart) break
            heldMs += waitWhileHeld(releasesAtStart)
            if (releases.get() != releasesAtStart) break
            val step = S1MiniNative.prewarm(handle, style, context, ENGINE_THREADS, epoch, PREWARM_STEP_TOKENS)
            if (first == null) first = step
            if (step[0] == PREWARM_YIELDED) {
                // Stopped for a transcription: wait for it, then read the piece again. A hold
                // that outlasts MAX_HOLD_MS leaves the prefix to the turn.
                yields += 1
                if (heldMs >= MAX_HOLD_MS) break
                continue
            }
            if (step[0] < 0) return false
            steps += 1
            if (step[0] == 0) break
        }
        val now = SystemClock.elapsedRealtime()
        val prefix = first
        Log.i(
            TAG,
            "[S1Mini] prewarm in ${now - started} ms: " +
                (pageIn?.let { "${it}, " } ?: "") +
                (if (prefillStarted - loadMs > 5) "load ${prefillStarted - loadMs} ms, " else "") +
                if (prefix == null) "stopped" else
                    "prefix ${prefix[1]} tokens (${prefix[2]} cached) read in ${now - prefillStarted - heldMs} ms, " +
                        "$steps steps, held $heldMs ms ($yields stopped)",
        )
        return true
    }

    /** On [worker]. Reads what the page cache misses; a short description for the log. */
    private fun pageIn(modelPath: String): String {
        val stats = S1MiniNative.pageIn(modelPath)
        return "page-in ${stats[3]} ms (${stats[2] / MB} of ${stats[0] / MB} MB read, ${stats[1] / MB} MB cached)"
    }

    /** On [worker]. */
    private fun load(modelPath: String): Boolean {
        if (handle != 0L && loadedPath == modelPath) return true
        if (handle != 0L) {
            S1MiniNative.free(handle)
            handle = 0L
            loadedPath = null
            isLoaded = false
        }
        val started = SystemClock.elapsedRealtime()
        val pageIn = pageIn(modelPath)
        val loading = SystemClock.elapsedRealtime()
        if (!nativeInUse) {
            nativeInUse = true
            holdLock.withLock { updateYieldLocked() }
        }
        handle = S1MiniNative.load(modelPath, false)
        loadedPath = modelPath
        isLoaded = true
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "[S1Mini] model loaded in ${now - started} ms ($pageIn, load ${now - loading} ms) on CPU ($ENGINE_THREADS threads)")
        return true
    }

    /**
     * On [worker]: blocks while a Speech Model transcribes ([holdingPrewarm]) and no format is
     * queued, at most [MAX_HOLD_MS]. Returns the milliseconds it waited.
     */
    private fun waitWhileHeld(releasesAtStart: Int): Long {
        val started = SystemClock.elapsedRealtime()
        holdLock.withLock {
            while (holds > 0 && queuedFormats == 0 && releases.get() == releasesAtStart) {
                val left = MAX_HOLD_MS - (SystemClock.elapsedRealtime() - started)
                if (left <= 0) break
                holdChanged.await(left, TimeUnit.MILLISECONDS)
            }
        }
        return SystemClock.elapsedRealtime() - started
    }

    private fun submit(task: () -> Unit): Boolean = try {
        worker.execute {
            try {
                task()
            } catch (error: Throwable) {
                // Throwable: a missing native library must not kill the worker thread.
                logFailure("run", error)
            }
        }
        true
    } catch (error: Throwable) {
        false
    }

    private fun logFailure(what: String, error: Throwable) {
        Log.w(TAG, "[S1Mini] $what failed: $error")
    }

    companion object {
        private const val TAG = "CodictateFormatting"
        private const val MB = 1L shl 20

        /**
         * Prefix tokens per prewarm step: the whole prefix (67 tokens with the default
         * settings) in one batch, which reads it faster than pieces do; a transcription stops
         * the step at once ([S1MiniNative.setPrewarmYield]).
         */
        private const val PREWARM_STEP_TOKENS = 128
        private const val PREWARM_YIELDED = -2

        /** A hold never stops a prewarm for longer than this. */
        private const val MAX_HOLD_MS = 30_000L

        private val holdLock = ReentrantLock()
        private val holdChanged = holdLock.newCondition()

        /** Transcriptions running ([holdingPrewarm]). Guarded by [holdLock]. */
        private var holds = 0

        /** Formats submitted and not yet started: a prewarm goes on for them. Guarded by [holdLock]. */
        private var queuedFormats = 0

        /** The native library is loaded (a model was), so the yield can be set. */
        @Volatile private var nativeInUse = false

        private fun wakePrewarm() {
            holdLock.withLock { holdChanged.signalAll() }
        }

        private fun formatQueued(delta: Int) {
            holdLock.withLock {
                queuedFormats += delta
                updateYieldLocked()
                holdChanged.signalAll()
            }
        }

        /** Under [holdLock]. */
        private fun updateYieldLocked() {
            if (nativeInUse) runCatching { S1MiniNative.setPrewarmYield(holds > 0 && queuedFormats == 0) }
        }

        /**
         * Runs [block] (a Speech Model's transcription) with S1-mini's prewarm stopped: a step in
         * progress stops inside its decode and the next waits, so the two never share the CPU
         * (ggml's threads wait for each other at every step, and two engines' threads on one
         * CPU slow both down several times over). A format queued meanwhile lets the prewarm go
         * on, since that turn waits for it. Loads no native library.
         */
        suspend fun <T> holdingPrewarm(block: suspend () -> T): T {
            holdLock.withLock {
                holds += 1
                updateYieldLocked()
            }
            try {
                return block()
            } finally {
                holdLock.withLock {
                    holds -= 1
                    updateYieldLocked()
                    holdChanged.signalAll()
                }
            }
        }

        /** Strict, as NSString's UTF-8 initializer is: invalid bytes fail the run. */
        private fun decodeUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }
}
