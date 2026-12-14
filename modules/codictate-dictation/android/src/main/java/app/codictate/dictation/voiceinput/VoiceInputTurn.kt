package app.codictate.dictation.voiceinput

import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationBlockedReason
import app.codictate.dictation.host.DictationPhase
import app.codictate.dictation.host.DictationReadinessState
import app.codictate.dictation.host.DictationSource
import app.codictate.dictation.host.EngineFactory
import app.codictate.dictation.host.HostListener
import app.codictate.dictation.keyboard.SpeechModelNames

/**
 * One Voice input Dictation turn, for whichever entry point asked for it (another keyboard's
 * mic key through the Codictate keyboard's voice mode, a `SpeechRecognizer` client, or a
 * `RECOGNIZE_SPEECH` caller). It runs on the Host's [app.codictate.dictation.host.HostRecorder]
 * with source `voice_input`, so it gets the same Speech Model, Punctuation Restoration, S1-mini
 * and Dictation Readiness as every other turn, and the app never shows it (the Expo module
 * forwards `host` turns only). The owner acknowledges nothing itself: this returns its
 * finished turn to idle.
 *
 * Main thread only. Call [attach] before [start] and [detach] when the owner goes away.
 */
internal class VoiceInputTurn(private val host: CodictateHost, private val client: Client) {
  interface Client {
    fun onRecording() {}
    fun onProcessing() {}
    /** The turn's words; empty when formatting left nothing (a successful turn with no output). */
    fun onText(text: String)
    fun onFailed(failure: Failure)
  }

  sealed class Failure {
    /** Dictation Readiness said no before anything recorded. */
    data class Blocked(val readiness: DictationReadinessState) : Failure()
    /** Another entry point is recording. */
    data object Busy : Failure()
    data object NoSpeech : Failure()
    /** The microphone could not record. */
    data class Audio(val message: String) : Failure()
    data class Transcription(val message: String) : Failure()
  }

  /** This owner started the Host's current `voice_input` turn and still owes its outcome. */
  var isActive = false
    private set

  private val listener = object : HostListener {
    override fun onDictationStateChange(phase: String, error: String?, source: String?) {
      if (source != DictationSource.VOICE_INPUT || !isActive) return
      when (phase) {
        DictationPhase.RECORDING.id -> client.onRecording()
        DictationPhase.STOP_REQUESTED.id, DictationPhase.PROCESSING.id -> client.onProcessing()
        // Our own cancel clears isActive first, and a turn with no words reports
        // onTranscript("") first; anything else stopped before it recorded.
        DictationPhase.IDLE.id -> {
          isActive = false
          client.onFailed(Failure.NoSpeech)
        }
      }
    }

    override fun onTranscript(transcript: String, source: String) {
      if (source != DictationSource.VOICE_INPUT || !isActive) return
      isActive = false
      host.recorder.acknowledge(DictationSource.VOICE_INPUT)
      client.onText(transcript)
    }

    override fun onDictationFailed(message: String, source: String?) {
      if (source != DictationSource.VOICE_INPUT || !isActive) return
      isActive = false
      host.recorder.acknowledge(DictationSource.VOICE_INPUT)
      client.onFailed(classify(message))
    }
  }

  fun attach() = host.events.addListener(listener)

  fun detach() {
    cancel()
    host.events.removeListener(listener)
  }

  /**
   * Starts the turn, or reports at once why it cannot ([Failure.Blocked] or [Failure.Busy]).
   * Returns whether it started.
   */
  fun start(): Boolean {
    if (isActive) return true
    val snapshot = host.recorder.snapshot()
    if (snapshot.phase == DictationPhase.START || snapshot.phase == DictationPhase.RECORDING) {
      client.onFailed(Failure.Busy)
      return false
    }
    // Dictation Readiness gates the turn before anything records; blocked means blocked.
    val readiness = host.readiness.publish()
    if (readiness.blocked) {
      client.onFailed(Failure.Blocked(readiness))
      return false
    }
    isActive = true
    host.recorder.start(DictationSource.VOICE_INPUT)
    return true
  }

  /** Stops recording and transcribes. */
  fun stop() {
    if (isActive) host.recorder.stop()
  }

  /** Discards the turn, recording or transcribing. */
  fun cancel() {
    if (!isActive) return
    isActive = false
    host.recorder.cancel()
  }

  /** The live input level while recording, one linear RMS per 40 ms slice, oldest first. */
  fun levels(): FloatArray = host.recorder.inputLevels()

  /** HostRecorder reports failures as text; these are its messages (HostRecorder, WavRecorder). */
  private fun classify(message: String): Failure = when {
    message.contains("no speech", ignoreCase = true) -> Failure.NoSpeech
    message.startsWith("Transcription failed") -> Failure.Transcription(message)
    else -> {
      val readiness = host.readiness.current()
      if (readiness.blocked) Failure.Blocked(readiness) else Failure.Audio(message)
    }
  }
}

/** One short line per failure, the Codictate keyboard's wording (its `blockedState`). */
internal fun VoiceInputTurn.Failure.shortMessage(host: CodictateHost): String {
  val model = host.settings.preferredModel
  val name = SpeechModelNames.shortName(model)
  return when (this) {
    is VoiceInputTurn.Failure.Blocked -> when (readiness.reason) {
      DictationBlockedReason.MIC_PERMISSION_MISSING -> "Allow the microphone in Codictate"
      DictationBlockedReason.LANGUAGE_UNSUPPORTED_BY_MODEL ->
        "$name is not for ${SpeechModelNames.languageName(host.settings.transcriptionLanguageId)}"
      DictationBlockedReason.DOWNLOAD_IN_PROGRESS -> "$name is still downloading"
      DictationBlockedReason.WEIGHTS_MISSING ->
        if (EngineFactory.supports(model)) "$name is not downloaded" else "$name is not on Android yet"
      null -> readiness.message ?: "Dictation cannot start right now"
    }
    VoiceInputTurn.Failure.Busy -> "Codictate is already recording"
    VoiceInputTurn.Failure.NoSpeech -> "No speech detected"
    is VoiceInputTurn.Failure.Audio -> message.trimEnd('.')
    is VoiceInputTurn.Failure.Transcription -> "Transcription failed"
  }
}

/** Whether opening Codictate fixes it: only the microphone permission. */
internal val VoiceInputTurn.Failure.needsApp: Boolean
  get() = this is VoiceInputTurn.Failure.Blocked &&
    readiness.reason == DictationBlockedReason.MIC_PERMISSION_MISSING
