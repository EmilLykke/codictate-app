package app.codictate.dictation.host

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.codictate.dictation.engine.formatting.S1MiniRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** A Dictation turn's phase. `id` is the string JS reads (`DictationPhase`). */
enum class DictationPhase(val id: String) {
  IDLE("idle"),
  START("start"),
  RECORDING("recording"),
  STOP_REQUESTED("stop_requested"),
  PROCESSING("processing"),
  READY("ready"),
  FAILED("failed"),
}

/** Where a Dictation turn started. `id` is the string JS reads (`DictationSource`). */
object DictationSource {
  const val HOST = "host"
  const val KEYBOARD = "keyboard"
  /** iOS's Action Button; on Android the Quick Settings tile (`tile/DictationTileService.kt`). */
  const val INTENT = "intent"
  /** Another keyboard's mic key or another app asked for one turn (`voiceinput/`). */
  const val VOICE_INPUT = "voice_input"
}

/** What JS's `getState` returns. */
data class DictationSnapshot(
  val phase: DictationPhase,
  val transcript: String?,
  val error: String?,
  val source: String?,
  /** The finished recording's length, 0 until it stops. */
  val recordedSeconds: Double = 0.0,
)

/**
 * Runs Dictation turns: start, record, stop, transcribe, deliver. The port of the in-app
 * parts of `KeyboardHostRecorder.swift` (no Warm or Cold path, listen session or Live
 * Activity: ADR-0005). The keyboard (`keyboard/CodictateKeyboardService.kt`) drives the same object.
 *
 * Every state change runs on the main thread. The turn's state lives here, in memory: the
 * Host is this process, so there is no App Group to hand it across, and a new process starts
 * idle as iOS's `recoverStaleState` leaves it.
 */
class HostRecorder internal constructor(
  private val context: Context,
  private val settings: HostSettings,
  private val readiness: DictationReadiness,
  private val router: TranscriptionRouter,
  private val events: HostEvents,
  private val scope: CoroutineScope,
) {
  private val main = Handler(Looper.getMainLooper())
  private val recordingsDirectory = File(context.cacheDir, "recordings")

  /**
   * Guards the turn's state. Every change runs on the main thread and holds it; JS's reads
   * (`getState`, `consumeTranscript`, `acknowledgeError`) arrive on other threads and take it
   * too, never waiting on the main thread.
   */
  private val lock = Any()
  private var phase = DictationPhase.IDLE
  private var transcript: String? = null
  private var error: String? = null
  private var source: String? = null
  private var recordedSeconds = 0.0
  private var recorder: WavRecorder? = null
  private var wavFile: File? = null
  /** Bumped by every cancel, so a late result of a cancelled turn is dropped. */
  private var cancelGeneration = 0L
  /** WAVs a queued or running transcription still reads. */
  private val wavsInUse = mutableSetOf<File>()
  private val autoStop = Runnable {
    Log.i(TAG, "Auto-stop fallback fired for a $source turn")
    locked { stopOnMain() }
  }

  /** Lookup only. Any thread. */
  fun snapshot(): DictationSnapshot = locked { DictationSnapshot(phase, transcript, error, source, recordedSeconds) }

  fun start(source: String = DictationSource.HOST) {
    main.post { locked { startOnMain(source) } }
  }

  /** Stops the recording and transcribes it. Safe to call when not recording. */
  fun stop() {
    main.post { locked { stopOnMain() } }
  }

  /** Discards the current recording without transcribing. */
  fun cancel() {
    main.post { locked { cancelOnMain() } }
  }

  /**
   * Reads and clears a `ready` transcript of an in-app turn, for JS to flush one produced
   * while it was not listening, as iOS's `consumeTranscript`.
   */
  fun consumeTranscript(): String? = locked {
    val text = transcript
    if (phase != DictationPhase.READY || text == null) return@locked null
    if (text.isEmpty()) {
      resetToIdle()
      return@locked null
    }
    if ((source ?: DictationSource.HOST) != DictationSource.HOST) return@locked null
    resetToIdle()
    text
  }

  /** The live input level while recording ([WavRecorder.levels]), empty otherwise. Any thread. */
  fun inputLevels(): FloatArray = locked { recorder?.levels() } ?: FloatArray(0)

  /**
   * Returns a delivered or failed turn of [source] to idle once its owner (the keyboard) has
   * shown it, so the app's foreground flush (`getState`) never reports another entry point's
   * turn as its own.
   */
  fun acknowledge(source: String): Unit = locked {
    if ((phase == DictationPhase.READY || phase == DictationPhase.FAILED) && this.source == source) {
      resetToIdle()
    }
  }

  fun acknowledgeError(): Unit = locked {
    if (phase == DictationPhase.FAILED) {
      phase = DictationPhase.IDLE
      error = null
    }
  }

  // MARK: Turn

  private fun startOnMain(source: String) {
    if (recorder != null) return
    deleteOldRecordings()
    val file = File(recordingsDirectory, "$source-${UUID.randomUUID()}.wav")
    phase = DictationPhase.START
    this.source = source
    recordedSeconds = 0.0
    wavFile = file
    error = null
    transcript = null

    // Dictation Readiness gates the turn before any recording begins. Blocked means
    // blocked: no substitution, no fallback Speech Model.
    val verdict = readiness.publish()
    if (verdict.blocked) {
      Log.i(TAG, "Dictation blocked: ${verdict.reason?.id}")
      fail(verdict.message ?: "Dictation cannot start right now.")
      return
    }

    val wav = WavRecorder(file)
    wav.start()?.let { message ->
      fail(message)
      return
    }
    recorder = wav

    phase = DictationPhase.RECORDING
    notifyPhase(DictationPhase.RECORDING)
    main.removeCallbacks(autoStop)
    main.postDelayed(autoStop, if (source == DictationSource.INTENT) INTENT_AUTO_STOP_AFTER_MS else AUTO_STOP_AFTER_MS)
    Log.i(TAG, "Recording to ${file.absolutePath}")
    // After the recording is under way and announced: the Speech Model loads while the
    // user speaks, and the transcription at stop waits for that load instead of starting
    // its own.
    router.warmUpForRecording(settings.preferredModel)
  }

  private fun stopOnMain() {
    if (phase != DictationPhase.RECORDING && phase != DictationPhase.START &&
      phase != DictationPhase.STOP_REQUESTED
    ) return
    phase = DictationPhase.STOP_REQUESTED
    main.removeCallbacks(autoStop)

    val wav = recorder
    val file = wavFile
    if (wav == null || file == null) {
      resetToIdle()
      notifyPhase(DictationPhase.IDLE)
      Log.i(TAG, "Stop requested before recording; reset to idle")
      return
    }
    recorder = null

    val dataBytes = try {
      wav.stop()
    } catch (failure: HostException) {
      fail(failure.message ?: "Microphone recording failed.")
      return
    }
    Log.i(TAG, "Recording stopped, ${dataBytes / 2} samples, source=$source")
    recordedSeconds = dataBytes / 2.0 / WavRecorder.SAMPLE_RATE

    enterProcessing()
    // iOS's engines report an empty recording as "Failed to read audio file."; the same
    // turn ends the same way here, before any engine is loaded for it.
    if (dataBytes == 0L) {
      fail("Transcription failed: Failed to read audio file.")
      return
    }
    transcribe(file)
  }

  private fun cancelOnMain() {
    main.removeCallbacks(autoStop)
    cancelGeneration += 1
    recorder?.discard()
    recorder = null
    wavFile = null
    resetToIdle()
    notifyPhase(DictationPhase.IDLE)
  }

  private fun enterProcessing() {
    phase = DictationPhase.PROCESSING
    transcript = null
    notifyPhase(DictationPhase.PROCESSING)
  }

  private fun transcribe(file: File) {
    val generation = cancelGeneration
    val turnSource = source ?: DictationSource.HOST
    val model = settings.preferredModel
    val pipeline = router.pipeline(readiness)

    val languageId = when (val admission = pipeline.admit(model, settings.transcriptionLanguageId)) {
      is TranscriptionPipeline.Admission.Blocked -> {
        readiness.publish()
        fail(admission.readiness.message ?: "Dictation cannot start right now.")
        return
      }
      is TranscriptionPipeline.Admission.Run -> admission.languageId
    }

    Log.i(TAG, "Transcribing ${file.absolutePath} with ${model.id} ($languageId)")
    wavsInUse += file
    scope.launch {
      // S1-mini's prewarm waits while the Speech Model transcribes, and goes on for the format step.
      val outcome = S1MiniRunner.holdingPrewarm {
        router.transcribe(pipeline, file.absolutePath, model, languageId)
      }
      main.post {
        locked {
          wavsInUse -= file
          deliver(outcome, generation, turnSource)
        }
      }
    }
  }

  private fun deliver(outcome: TranscriptionPipeline.Outcome, generation: Long, turnSource: String) {
    if (generation != cancelGeneration) {
      Log.i(TAG, "Dropping the result of a cancelled turn")
      return
    }
    // A newer turn started recording while this one transcribed: its words still go out,
    // but the newer turn owns the phase.
    if (phase == DictationPhase.START || phase == DictationPhase.RECORDING ||
      phase == DictationPhase.STOP_REQUESTED
    ) {
      if (outcome is TranscriptionPipeline.Outcome.Text && outcome.text.isNotEmpty()) {
        if (turnSource == DictationSource.INTENT) handOffIntentText(outcome.text)
        events.emit { it.onTranscript(outcome.text, turnSource) }
      } else {
        Log.w(TAG, "Earlier turn ended without text while a newer one records: $outcome")
      }
      return
    }
    when (outcome) {
      is TranscriptionPipeline.Outcome.NoSpeech -> fail("No speech detected.")
      is TranscriptionPipeline.Outcome.Failed ->
        fail("Transcription failed: ${outcome.error.message ?: outcome.error.javaClass.simpleName}")
      is TranscriptionPipeline.Outcome.Text -> {
        val text = outcome.text
        if (text.isEmpty()) {
          // Formatting may remove a filler-only transcript: a successful turn with no output.
          resetToIdle()
          events.emit { it.onTranscript("", turnSource) }
          notifyPhase(DictationPhase.IDLE)
          Log.i(TAG, "Formatting completed with no output")
          return
        }
        if (turnSource == DictationSource.INTENT) {
          // As iOS's Action Button: the text goes into the field of a showing Codictate
          // keyboard, else to the clipboard, never the app's draft; the turn is delivered,
          // so the app's foreground flush finds nothing.
          handOffIntentText(text)
          resetToIdle()
          events.emit { it.onTranscript(text, turnSource) }
          notifyPhase(DictationPhase.IDLE)
          return
        }
        transcript = text
        phase = DictationPhase.READY
        error = null
        events.emit { it.onTranscript(text, turnSource) }
        notifyPhase(DictationPhase.READY)
        Log.i(TAG, "Transcription ready, length=${text.length}")
      }
    }
  }

  private fun fail(message: String) {
    main.removeCallbacks(autoStop)
    recorder?.discard()
    recorder = null
    phase = DictationPhase.FAILED
    error = message
    transcript = null
    val turnSource = source
    events.emit { it.onDictationFailed(message, turnSource) }
    events.emit { it.onDictationStateChange(DictationPhase.FAILED.id, message, turnSource) }
    Log.w(TAG, "Failed: $message")
  }

  private fun resetToIdle() {
    phase = DictationPhase.IDLE
    error = null
    transcript = null
  }

  private fun notifyPhase(phase: DictationPhase) {
    val turnSource = source
    events.emit { it.onDictationStateChange(phase.id, null, turnSource) }
  }

  /**
   * The Codictate keyboard while its keys show: inserts an `intent` turn's text into its field
   * and answers true, or answers false when it cannot. Set and called on the main thread.
   */
  @Volatile var intentTextReceiver: ((String) -> Boolean)? = null

  /** An `intent` turn's text: into the showing Codictate keyboard's field, else the clipboard. */
  private fun handOffIntentText(text: String) {
    val inserted = try {
      intentTextReceiver?.invoke(text) == true
    } catch (error: RuntimeException) {
      Log.w(TAG, "The keyboard could not insert the transcript", error)
      false
    }
    if (inserted) {
      Log.i(TAG, "Transcription inserted by the Codictate keyboard, length=${text.length}")
    } else {
      copyToClipboard(text)
      Log.i(TAG, "Transcription copied to the clipboard, length=${text.length}")
    }
  }

  /** Writing the clipboard is allowed from the background; only reading it is not. */
  private fun copyToClipboard(text: String) {
    try {
      val clipboard = context.getSystemService(ClipboardManager::class.java)
      clipboard.setPrimaryClip(ClipData.newPlainText("Codictate", text))
    } catch (error: RuntimeException) {
      Log.w(TAG, "Could not copy the transcript to the clipboard", error)
    }
  }

  /** Keeps the last turn's WAV for inspection until the next turn starts. */
  private fun deleteOldRecordings() {
    recordingsDirectory.listFiles()?.forEach { if (it !in wavsInUse) it.delete() }
  }

  private inline fun <T> locked(block: () -> T): T = synchronized(lock, block)

  private companion object {
    const val TAG = "CodictateHost"
    /** iOS's auto-stop fallback for in-app and keyboard turns. */
    const val AUTO_STOP_AFTER_MS = 60_000L
    /** iOS's longer one for Action Button turns, here the Quick Settings tile's. */
    const val INTENT_AUTO_STOP_AFTER_MS = 300_000L
  }
}
