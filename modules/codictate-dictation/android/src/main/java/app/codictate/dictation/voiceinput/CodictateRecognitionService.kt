package app.codictate.dictation.voiceinput

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationBlockedReason
import kotlin.math.log10
import kotlin.math.max

/**
 * Voice input as a speech recognizer: what `SpeechRecognizer.createSpeechRecognizer` reaches
 * once Codictate is the system's voice input (Settings > Default apps > Digital assistant >
 * Voice input, `voice_recognition_service`), or what a caller names directly. One
 * `startListening` is one Dictation turn on the Host ([VoiceInputTurn]); the caller shows its
 * own UI. Recording ends on the caller's `stopListening`, or by itself after a pause once
 * speech began, as callers of a recognizer expect. Results carry the whole transcript as one
 * `RESULTS_RECOGNITION` entry; no partial results. The language is the Host's (its Language
 * Lock and Transcription Language), not `EXTRA_LANGUAGE`.
 */
class CodictateRecognitionService : RecognitionService() {
  private val host by lazy { CodictateHost.get(this) }
  private val main = Handler(Looper.getMainLooper())
  private var turn: VoiceInputTurn? = null
  private var callback: Callback? = null
  private var endpointer: Endpointer? = null

  private val client = object : VoiceInputTurn.Client {
    override fun onRecording() {
      val listener = callback ?: return
      deliver { listener.readyForSpeech(Bundle()) }
      endpointer?.let { main.post(it) }
    }

    override fun onProcessing() {
      val ended = endpointer ?: return
      endpointer = null
      main.removeCallbacks(ended)
      callback?.let { listener -> deliver { listener.endOfSpeech() } }
    }

    override fun onText(text: String) {
      val listener = finish() ?: return
      if (text.isEmpty()) {
        deliver { listener.error(SpeechRecognizer.ERROR_NO_MATCH) }
        return
      }
      val results = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
        putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(1f))
      }
      Log.i(TAG, "Recognizer results, length=${text.length}")
      deliver { listener.results(results) }
    }

    override fun onFailed(failure: VoiceInputTurn.Failure) {
      val listener = finish() ?: return
      Log.i(TAG, "Recognizer failed: $failure")
      deliver { listener.error(errorCode(failure)) }
    }
  }

  override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
    if (callback != null) {
      deliver { listener.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) }
      return
    }
    val active = turn ?: VoiceInputTurn(host, client).also {
      it.attach()
      turn = it
    }
    callback = listener
    endpointer = Endpointer(active, recognizerIntent)
    Log.i(TAG, "Recognizer turn requested")
    active.start()
  }

  override fun onStopListening(listener: Callback) {
    if (listener.isCurrent()) turn?.stop()
  }

  override fun onCancel(listener: Callback) {
    if (!listener.isCurrent()) return
    Log.i(TAG, "Recognizer turn cancelled by its caller")
    finish()
    turn?.cancel()
  }

  override fun onDestroy() {
    finish()
    turn?.detach()
    turn = null
    main.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  private fun Callback.isCurrent() = callback?.let { it === this } == true

  /** Ends the session: returns its callback for the last word, once. */
  private fun finish(): Callback? {
    endpointer?.let { main.removeCallbacks(it) }
    endpointer = null
    return callback.also { callback = null }
  }

  /** The caller may have gone away; nothing to tell it then. */
  private inline fun deliver(call: () -> Unit) {
    try {
      call()
    } catch (error: RemoteException) {
      Log.w(TAG, "Recognizer caller went away: ${error.message}")
    }
  }

  private fun errorCode(failure: VoiceInputTurn.Failure): Int = when (failure) {
    is VoiceInputTurn.Failure.Blocked -> when (failure.readiness.reason) {
      DictationBlockedReason.MIC_PERMISSION_MISSING -> SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
      DictationBlockedReason.LANGUAGE_UNSUPPORTED_BY_MODEL -> SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
      DictationBlockedReason.WEIGHTS_MISSING, DictationBlockedReason.DOWNLOAD_IN_PROGRESS ->
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
      null -> SpeechRecognizer.ERROR_CLIENT
    }
    VoiceInputTurn.Failure.Busy -> SpeechRecognizer.ERROR_RECOGNIZER_BUSY
    VoiceInputTurn.Failure.NoSpeech -> SpeechRecognizer.ERROR_SPEECH_TIMEOUT
    is VoiceInputTurn.Failure.Audio -> SpeechRecognizer.ERROR_AUDIO
    is VoiceInputTurn.Failure.Transcription -> SpeechRecognizer.ERROR_CLIENT
  }

  /**
   * While recording, every [TICK_MS]: reports the input level (`rmsChanged`, in the dB-like
   * range of about -2 to 10 recognizers use), `beginningOfSpeech` once the voice is up, and
   * stops after [silenceMs] of quiet that follows speech, or gives up with no speech at all.
   */
  private inner class Endpointer(private val turn: VoiceInputTurn, intent: Intent) : Runnable {
    private val silenceMs = intent.getLongExtra(
      RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, DEFAULT_SILENCE_MS,
    ).coerceIn(MIN_SILENCE_MS, MAX_SILENCE_MS)
    private val startedAt = SystemClock.uptimeMillis()
    private var lastVoiceAt = 0L
    private var spoke = false

    override fun run() {
      val listener = callback ?: return
      if (endpointer !== this) return
      val levels = turn.levels()
      val latest = levels.lastOrNull() ?: 0f
      val loudest = levels.maxOrNull() ?: 0f
      val db = 20 * log10(max(latest.toDouble(), 0.000_01))
      val rms = ((db - FLOOR_DB) / (CEILING_DB - FLOOR_DB) * 12 - 2).coerceIn(-2.0, 10.0).toFloat()
      deliver { listener.rmsChanged(rms) }

      val now = SystemClock.uptimeMillis()
      if (20 * log10(max(loudest.toDouble(), 0.000_01)) > SPEECH_DB) {
        lastVoiceAt = now
        if (!spoke) {
          spoke = true
          deliver { listener.beginningOfSpeech() }
        }
      }
      when {
        spoke && now - lastVoiceAt > silenceMs -> {
          Log.i(TAG, "Recognizer heard ${silenceMs}ms of silence; stopping")
          turn.stop()
          return
        }
        !spoke && now - startedAt > NO_SPEECH_MS -> {
          Log.i(TAG, "Recognizer heard no speech; giving up")
          val ended = finish() ?: return
          turn.cancel()
          deliver { ended.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }
          return
        }
      }
      main.postDelayed(this, TICK_MS)
    }
  }

  private companion object {
    const val TAG = "CodictateVoiceInput"
    const val TICK_MS = 100L
    const val DEFAULT_SILENCE_MS = 2_000L
    const val MIN_SILENCE_MS = 500L
    const val MAX_SILENCE_MS = 10_000L
    const val NO_SPEECH_MS = 8_000L
    /** Speech without auto gain sits around -35 to -25 dBFS at arm's length (DictatePillView). */
    const val SPEECH_DB = -40.0
    const val FLOOR_DB = -55.0
    const val CEILING_DB = -20.0
  }
}
