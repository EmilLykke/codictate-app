package app.codictate.dictation.engine.formatting

import android.os.SystemClock
import android.util.Log
import app.codictate.dictation.engine.ENGINE_THREADS
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException

/**
 * S1-mini on llama.cpp, the Android counterpart of `targets/codictateapp/S1MiniBridge.mm`:
 * one model, loaded on its own thread on the first [prewarm] or [format] and kept until
 * [release]. Every load, run and free happens on that thread, so a format never races a
 * release and nothing loads twice. CPU only (ADR-0006), [ENGINE_THREADS] threads.
 *
 * The GGUF is memory-mapped and the weights run from the mapping, so they are clean,
 * file-backed pages the kernel can drop under pressure (about 40 MB of anonymous memory
 * beside them on the moto g06 power, against 420 MB with llama.cpp's weight repacking, which
 * is twice as fast at reading the prompt).
 *
 * Beside the model, the native side keeps one context of 512 tokens (a 56 MB KV cache) between
 * calls, so a turn reads only the part of its prompt that differs from the last one; [release]
 * frees it with the model. A chunk too long for it runs in a context of its own.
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

    /** Whether the model is loaded (or loading would be a no-op). Any thread. */
    @Volatile var isLoaded = false
        private set

    /** Loads the model on its thread if it is not loaded; returns once it has, or failed. Never throws. */
    suspend fun prewarm(modelPath: String): Boolean {
        val done = CompletableDeferred<Boolean>()
        if (!submit { done.complete(runCatching { load(modelPath) }.getOrElse { logFailure("prewarm", it); false }) }) {
            return false
        }
        return done.await()
    }

    /**
     * Cleans one chunk. Returns the cleaned text; an empty string is a successful cleanup with
     * no output. Throws on any fault, so the caller keeps the transcript.
     */
    suspend fun format(chunk: String, modelPath: String, style: String, context: String): String {
        val epoch = S1MiniNative.cancelEpoch()
        val result = CompletableDeferred<Result<String>>()
        val submitted = submit {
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
    private fun load(modelPath: String): Boolean {
        if (handle != 0L && loadedPath == modelPath) return true
        if (handle != 0L) {
            S1MiniNative.free(handle)
            handle = 0L
            loadedPath = null
            isLoaded = false
        }
        val started = SystemClock.elapsedRealtime()
        handle = S1MiniNative.load(modelPath, false)
        loadedPath = modelPath
        isLoaded = true
        Log.i(TAG, "[S1Mini] model loaded in ${SystemClock.elapsedRealtime() - started} ms on CPU ($ENGINE_THREADS threads)")
        return true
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

    private companion object {
        const val TAG = "CodictateFormatting"

        /** Strict, as NSString's UTF-8 initializer is: invalid bytes fail the run. */
        fun decodeUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }
}
