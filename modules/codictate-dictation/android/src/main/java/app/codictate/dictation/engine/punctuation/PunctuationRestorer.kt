package app.codictate.dictation.engine.punctuation

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * The Punctuation Restorer: Punctuation Restoration for a Raw Transcript, with ekko-pnc.
 * Port of `targets/codictateapp/PunctuationRestorer.swift` (desktop
 * `punctuation-restorer.ts`). Danish only: the pipeline runs it on ekko's Raw Transcript and
 * on no other Speech Model's.
 *
 * One call, [restore], gives back the text with punctuation and capitals added. It never
 * throws: whatever goes wrong (the Punctuation Model fails to load, a model run fails, the
 * result would not have the same words, or it takes too long), the caller gets its input
 * back unchanged, and the cause is logged. A Dictation must never be lost to a punctuation
 * fault.
 *
 * Inside it, in order:
 *
 * - **The strip step** removes the marks a Speech Engine already put at word ends.
 * - **The port** of the Python reference ([EkkoPnc]), byte-identical to
 *   `ekko-stt[pnc]==0.1.2`'s `Punctuator.__call__` on the same weights.
 *
 * The Punctuation Model is loaded on the first call (or [warmUp]) and kept until [release]
 * (memory pressure, or ekko being deleted); a failed load is tried again on the next call.
 * Every load and model run happens on one thread, on the CPU, so the restorer is safe to
 * call from any thread and never loads twice.
 */
class PunctuationRestorer internal constructor(
    private val loadModel: () -> PunctuationModel,
    /**
     * Hands the text to the port with its existing marks, as the Python `__call__` sees it.
     * Only for the parity check against the Python reference; the app always strips.
     */
    private val keepExistingPunctuation: Boolean = false,
    private val log: (String) -> Unit = { message -> Log.w(TAG, message) },
) {
    /** The restorer for the ekko-pnc weights in `modelDirectory`. Creating it loads nothing. */
    constructor(modelDirectory: String) : this(loadModel = { EkkoPncModel(modelDirectory) })

    data class Result(
        /** The punctuated text, or the input unchanged when [restored] is false. */
        val text: String,
        val restored: Boolean,
    )

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "codictate-punctuation").apply { isDaemon = true }
    }

    /** Only touched on [worker]. */
    private var model: PunctuationModel? = null

    /** Punctuate a Raw Transcript. Never fails: on any fault, the input comes back as is. */
    suspend fun restore(rawTranscript: String): String = restoreReportingResult(rawTranscript).text

    /** [restore], saying whether the text was punctuated. */
    suspend fun restoreReportingResult(text: String): Result {
        val words = PythonText.split(text)
        val input = if (keepExistingPunctuation) words else words.map(::stripWordEndMarks)
        // `" ".join([])`: what the Python reference gives for a text with no words.
        if (input.isEmpty()) return Result("", restored = true)

        val startedAt = System.nanoTime()
        val budget = AtomicLong(TIMEOUT_NANOS)
        val outcome = CompletableDeferred<Pair<Result, String?>>()
        try {
            worker.execute {
                // A call that already gave up wastes no model runs.
                if (outcome.isCompleted) return@execute
                try {
                    val model = loadedModel()
                    val windows = EkkoPnc.planWindows(model, input)
                    budget.set(maxOf(TIMEOUT_NANOS, TIMEOUT_PER_WINDOW_NANOS * windows.size))
                    val punctuated = EkkoPnc.punctuateWords(model, input, windows).joinToString(" ")
                    val outputWords = PythonText.split(punctuated).size
                    if (outputWords != words.size) {
                        throw PunctuationException("Punctuation changed the word count: ${words.size} -> $outputWords")
                    }
                    outcome.complete(Result(punctuated, restored = true) to null)
                } catch (error: Throwable) {
                    // Throwable, not Exception: a missing native library or an out-of-memory
                    // in ONNX Runtime must not fail the Dictation either.
                    outcome.complete(Result(text, restored = false) to error.toString())
                }
            }
        } catch (error: Throwable) {
            outcome.complete(Result(text, restored = false) to error.toString())
        }

        // A call gives up `budget` after it was made; the worker may raise the budget once it
        // knows the window count. A run already inside ONNX Runtime cannot be stopped: it
        // finishes on the worker and its result is dropped.
        while (!outcome.isCompleted) {
            val remaining = startedAt + budget.get() - System.nanoTime()
            if (remaining <= 0) {
                outcome.complete(Result(text, restored = false) to "timed out after ${budget.get() / 1_000_000} ms")
                break
            }
            withTimeoutOrNull((remaining + 999_999) / 1_000_000) { outcome.await() }
        }
        val (result, cause) = outcome.await()
        if (cause != null) {
            log("Punctuation Restoration failed, kept the text as is: $cause (words: ${words.size})")
        }
        return result
    }

    /**
     * Loads the Punctuation Model ahead of the first call, for a background warm-up while the
     * user speaks. Returns once the load has finished or failed; never throws.
     */
    suspend fun warmUp() {
        val done = CompletableDeferred<Unit>()
        try {
            worker.execute {
                try {
                    loadedModel()
                } catch (error: Throwable) {
                    log("Punctuation Model failed to load: $error")
                }
                done.complete(Unit)
            }
        } catch (error: Throwable) {
            return
        }
        done.await()
    }

    /**
     * Frees the Punctuation Model (memory pressure, or ekko's files being deleted), after any
     * call already running. The next call loads it again. Any thread; never blocks.
     */
    fun release() {
        try {
            worker.execute {
                val loaded = model ?: return@execute
                model = null
                try {
                    loaded.close()
                } catch (error: Throwable) {
                    log("Punctuation Model failed to close: $error")
                }
            }
        } catch (_: Throwable) {
        }
    }

    /** On [worker] only. */
    private fun loadedModel(): PunctuationModel {
        model?.let { return it }
        val loaded = loadModel()
        model = loaded
        return loaded
    }

    private companion object {
        const val TAG = "CodictatePunctuation"

        /**
         * A call gives up after `max(10 s, 100 ms × model runs)`, measured from when it was
         * made. Desktop measured a model run at 3 to 8 ms and the load at about 250 ms, so
         * only something stuck gets near it.
         */
        const val TIMEOUT_NANOS = 10_000_000_000L
        const val TIMEOUT_PER_WINDOW_NANOS = 100_000_000L

        /**
         * The strip step: drop the `,` `.` `?` `!` a Speech Engine already put at the end of
         * a word (`dig,` -> `dig`, `f.eks.` -> `f.eks`; `3,5` keeps its inner comma). The
         * Python reference keeps existing marks and adds its own, which gives `,,`, `,?` and
         * `f.eks..` on hviske's output. A word made only of marks is left whole: emptying it
         * would change the word count. A no-op for ekko, whose Raw Transcript has no marks.
         */
        fun stripWordEndMarks(word: String): String {
            var end = word.length
            while (end > 0) {
                val last = word[end - 1]
                if (last != ',' && last != '.' && last != '?' && last != '!') break
                end -= 1
            }
            return if (end == 0) word else word.substring(0, end)
        }
    }
}
