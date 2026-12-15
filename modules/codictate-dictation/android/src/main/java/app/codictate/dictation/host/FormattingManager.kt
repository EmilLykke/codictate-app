package app.codictate.dictation.host

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.formatting.S1Mini
import app.codictate.dictation.engine.formatting.S1MiniFormatter
import app.codictate.dictation.engine.formatting.S1MiniRunner
import app.codictate.dictation.engine.formatting.SystemLanguageDetector
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** S1-mini's download, as the JS events iOS sends. On the main thread. */
interface FormattingListener {
  fun onFormattingModelProgress(progress: Double) {}

  /** A download ended: the status after it, with `error` when it failed. */
  fun onFormattingModelStatus(status: Map<String, Any?>) {}
}

/**
 * The Formatting Model in the Host: S1-mini's download and files, its loading, and the
 * `format` step of every Dictation turn. The port of `targets/codictateapp/FormattingManager.swift`
 * (and S1-mini's part of `ModelManager.swift`); the keyboard and in-app turns both go through
 * it, with or without React Native.
 *
 * - **Formatting never fails a Dictation turn.** Not selected, not installed, not confidently
 *   English, any fault, or no result within its time budget: the transcript is delivered as
 *   the Speech Model (and Punctuation Restoration) wrote it.
 * - A successful cleanup that removes everything (a filler-only transcript) delivers no text.
 * - S1-mini loads when it is turned on and while the user speaks ([prewarm]), and stays loaded
 *   until it is turned off, deleted, or memory runs short.
 * - The GGUF downloads from the upstream repository at a pinned commit and installs only if
 *   its size and sha256 match, through the Host's one downloader ([ModelManager]).
 */
class FormattingManager internal constructor(
  context: Context,
  private val settings: HostSettings,
  private val models: ModelManager,
  private val profile: PhoneProfile,
  private val scope: CoroutineScope,
) {
  private val runner = S1MiniRunner()
  private val formatter = S1MiniFormatter(runner, SystemLanguageDetector(context))
  private val listeners = CopyOnWriteArrayList<FormattingListener>()
  private val main = Handler(Looper.getMainLooper())

  val modelFile = File(models.modelsDirectory, S1Mini.FILENAME)

  private class Download(val job: Job, val result: CompletableDeferred<String>)

  private val lock = Any()
  private var download: Download? = null

  /** The running download's last progress, so a screen opened mid-download shows it. */
  @Volatile private var downloadFraction = 0.0

  fun addListener(listener: FormattingListener) {
    listeners.addIfAbsent(listener)
  }

  fun removeListener(listener: FormattingListener) {
    listeners.remove(listener)
  }

  // MARK: Files

  /** The Host verified the download and the file is whole. */
  val modelIsReady: Boolean
    get() = settings.s1MiniModelVerified && modelFile.length() == S1Mini.PINNED.bytes

  val isDownloading: Boolean
    get() = synchronized(lock) { download != null }

  /** `getFormattingModelStatus`'s shape on iOS. */
  fun status(error: String? = null): Map<String, Any?> {
    val ready = modelIsReady
    val status = mutableMapOf<String, Any?>(
      "ready" to ready,
      "downloading" to isDownloading,
      "size" to modelFile.length(),
      "expectedSize" to S1Mini.PINNED.bytes,
      "path" to if (ready) modelFile.absolutePath else null,
      // Android only: whether this phone's Memory Tier offers S1-mini, and its settings note.
      "offered" to profile.offersFormatting,
      "note" to profile.formattingNote(),
    )
    if (status["downloading"] == true) status["progress"] = downloadFraction
    if (error != null) status["error"] = error
    return status
  }

  /** Makes S1-mini present and returns its path. Joins a download already running. */
  suspend fun ensureModel(): String {
    if (modelIsReady) return modelFile.absolutePath
    val running = synchronized(lock) { download ?: startDownload() }
    return running.result.await()
  }

  /** Under [lock]. */
  private fun startDownload(): Download {
    val result = CompletableDeferred<String>()
    var failure: Throwable? = null
    settings.s1MiniModelVerified = false
    val job = scope.launch {
      try {
        var lastFraction = -1.0
        var lastAt = 0L
        downloadFraction = 0.0
        emit { it.onFormattingModelProgress(0.0) }
        models.downloadPinnedFile(S1Mini.URL, modelFile, S1Mini.PINNED, "S1-mini") { fraction ->
          val now = SystemClock.elapsedRealtime()
          if (fraction - lastFraction >= 0.005 || now - lastAt >= 100) {
            lastFraction = fraction
            lastAt = now
            downloadFraction = fraction.coerceIn(0.0, 1.0)
            emit { it.onFormattingModelProgress(fraction.coerceIn(0.0, 1.0)) }
          }
        }
        // Only after the size and sha256 matched: the file on disk is the pinned one.
        settings.s1MiniModelVerified = true
        emit { it.onFormattingModelProgress(1.0) }
        result.complete(modelFile.absolutePath)
      } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
      } catch (error: Throwable) {
        // Answered here, never rethrown: an uncaught failure in the Host's scope would crash it.
        Log.w(TAG, "S1-mini download failed", error)
        failure = downloadError(error)
        result.completeExceptionally(failure!!)
      }
    }
    val started = Download(job, result)
    download = started
    job.invokeOnCompletion { cause ->
      if (cause != null && failure == null) failure = downloadError(cause)
      failure?.let { if (!result.isCompleted) result.completeExceptionally(it) }
      synchronized(lock) { if (download === started) download = null }
      val error = failure?.message
      Log.i(TAG, "S1-mini download ended (${error ?: "installed"})")
      val status = status(error)
      emit { it.onFormattingModelStatus(status) }
    }
    return started
  }

  /**
   * Removes S1-mini: cancels a download in flight, frees the model and deletes the file. The
   * caller turns formatting off ([CodictateHost.deleteFormattingModel]).
   */
  fun deleteModel() {
    synchronized(lock) { download }?.let { running ->
      running.result.completeExceptionally(HostException("S1-mini was deleted."))
      running.job.cancel()
    }
    runner.release()
    settings.s1MiniModelVerified = false
    models.deletePinnedFile(modelFile)
  }

  // MARK: Loading

  private val isSelected: Boolean
    get() = settings.formattingModel == S1Mini.MODEL_S1_MINI

  /**
   * Gets S1-mini ready for a turn with [model], when it is selected and installed and the turn
   * can be English (`en`, or Auto-detect, after the Speech Model's Language Lock): pages in the
   * part of its file the page cache lost, loads it, and reads the prompt prefix of a turn with
   * the current style and context, so the turn reads only its transcript. Runs when S1-mini is
   * turned on and on every recording (each part is cheap when it is done). A Speech Model's
   * transcription holds back the prefix ([S1MiniRunner.holdingPrewarm]); a turn that comes first
   * waits for it. Fire-and-forget.
   */
  fun prewarm(model: SpeechModel) {
    if (!isSelected || !modelIsReady) return
    val languageId = model.resolvedLanguageId(settings.transcriptionLanguageId)
    if (languageId != "en" && languageId != SpeechModel.AUTOMATIC_LANGUAGE_ID) return
    val path = modelFile.absolutePath
    val style = settings.formattingStyle
    val context = settings.formattingContext
    scope.launch {
      if (!runner.prewarm(path, style, context)) Log.w(TAG, "Prewarm failed")
    }
  }

  /**
   * A formatting setting changed: S1-mini is freed when it is off, as on iOS, and loaded when it
   * is on, so the first turn after turning it on does not wait for the load (about 4 to 9 s on
   * the moto g06 power).
   */
  fun onSettingsChanged() {
    if (isSelected) prewarm(settings.preferredModel) else runner.release()
  }

  fun releaseUnderMemoryPressure() {
    runner.release()
  }

  // MARK: The format step

  /**
   * S1-mini on [transcript] when it is selected, installed and the transcript is confidently
   * English; [transcript] unchanged otherwise. Never throws.
   *
   * Under Auto-detect the English gate's detector calls (about 200 ms) run while S1-mini
   * already reads the transcript: a transcript the gate rejects has its run cancelled and is
   * delivered unchanged, as if S1-mini had never started. The protocol-token check comes first.
   * [onFormatted] gets the seconds a run that formatted took ([PhoneProfile.recordFormatting]).
   */
  suspend fun formatIfEligible(
    transcript: String,
    languageId: String,
    onFormatted: (Double) -> Unit = {},
  ): String {
    if (!isSelected || !modelIsReady) return transcript
    val started = SystemClock.elapsedRealtime()
    return try {
      val detects = formatter.languageGateDetects(languageId)
      (formatter.protocolReason(transcript) ?: if (detects) null else formatter.languageReason(transcript, languageId))
        ?.let { reason ->
          Log.i(TAG, "Not formatting: $reason (language $languageId)")
          return transcript
        }
      val style = settings.formattingStyle
      val context = settings.formattingContext
      val budgetMs = TIME_BUDGET_BASE_MS + TIME_BUDGET_PER_CHAR_MS * transcript.length
      var gateMs = 0L
      var rejected = false
      val formatted = coroutineScope {
        val run = async {
          withTimeoutOrNull(budgetMs) { formatter.format(transcript, modelFile.absolutePath, style, context) }
        }
        if (detects) {
          val reason = formatter.languageReason(transcript, languageId)
          gateMs = SystemClock.elapsedRealtime() - started
          if (reason != null) {
            rejected = true
            run.cancel()
            Log.i(TAG, "Not formatting: $reason (language $languageId, gate $gateMs ms)")
            return@coroutineScope null
          }
        }
        run.await()
      }
      if (rejected) return transcript
      val totalMs = SystemClock.elapsedRealtime() - started
      if (formatted == null) {
        Log.w(TAG, "Preserving raw transcript: S1-mini took over $budgetMs ms")
        return transcript
      }
      Log.i(TAG, "Formatted ${transcript.length} -> ${formatted.length} chars, $style/$context, gate $gateMs ms, total $totalMs ms")
      onFormatted(totalMs / 1000.0)
      formatted
    } catch (error: kotlinx.coroutines.CancellationException) {
      throw error
    } catch (error: Throwable) {
      // Throwable: a missing native library or an out-of-memory must not fail the turn either.
      Log.w(TAG, "Preserving raw transcript after failure: $error")
      transcript
    }
  }

  private fun emit(event: (FormattingListener) -> Unit) {
    val deliver = { listeners.forEach(event) }
    if (Looper.myLooper() == Looper.getMainLooper()) deliver() else main.post(deliver)
  }

  private fun downloadError(error: Throwable): Throwable = when (error) {
    is HostException -> error
    is kotlinx.coroutines.CancellationException -> HostException("S1-mini download was cancelled.")
    is IOException -> HostException(
      "S1-mini download failed: ${error.message ?: "network error"}. Check your connection and try again.",
    )
    else -> HostException("S1-mini download failed: ${error.message ?: error.javaClass.simpleName}")
  }

  private companion object {
    const val TAG = "CodictateFormatting"

    /**
     * A fault guard, not a latency target (ADR-0002 sets none): 20 s, which covers a load from
     * flash (about 9 s on the moto g06 power), plus 80 ms a character, about twice what S1-mini
     * needs there (a 220-character transcript took 7.7 s).
     */
    const val TIME_BUDGET_BASE_MS = 20_000L
    const val TIME_BUDGET_PER_CHAR_MS = 80L
  }
}
