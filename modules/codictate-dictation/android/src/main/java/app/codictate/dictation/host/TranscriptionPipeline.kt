package app.codictate.dictation.host

import app.codictate.dictation.SpeechEngine
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.TranscriptionEngine
import app.codictate.dictation.engine.punctuation.PunctuationRestorer
import java.io.File

/**
 * One Dictation turn's recording to text, in the Host's order: Language Lock resolution,
 * Dictation Readiness, the Speech Model's engine, Punctuation Restoration (ekko only,
 * always), then S1-mini formatting when eligible ([FormattingManager.formatIfEligible]). The
 * port of `targets/codictateapp/TranscriptionPipeline.swift`. It knows nothing about where the
 * text goes; the caller delivers the [Outcome].
 */
class TranscriptionPipeline(
  /** The verdict for (Speech Model, resolved Transcription Language). */
  private val readiness: (SpeechModel, String) -> DictationReadinessState,
  /** The engine that runs the Speech Model, loaded with its weights. */
  private val engine: suspend (SpeechModel) -> TranscriptionEngine,
  /** ekko-pnc, for ekko's Raw Transcript. Never fails: on any fault it gives the words back. */
  private val punctuation: PunctuationRestorer? = null,
  /**
   * S1-mini when eligible; the text unchanged otherwise, and on any fault. Its third argument
   * is the recording's length in seconds.
   */
  private val format: suspend (String, String, Double) -> String = { text, _, _ -> text },
  /**
   * Each engine run that produced words: the Speech Model, the recording's length and the
   * run's time, both in seconds ([PhoneProfile.recordTranscription]).
   */
  private val timed: (SpeechModel, Double, Double) -> Unit = { _, _, _ -> },
) {
  sealed interface Admission {
    /** Run with this Transcription Language, already resolved against the Speech Model. */
    data class Run(val languageId: String) : Admission

    /** Dictation Readiness refused the turn; nothing runs. */
    data class Blocked(val readiness: DictationReadinessState) : Admission
  }

  sealed interface Outcome {
    /** The text to deliver. Empty only when formatting cleaned it down to nothing. */
    data class Text(val text: String) : Outcome

    /** The Speech Model ran and returned no words. */
    data object NoSpeech : Outcome

    /** The engine failed ([app.codictate.dictation.engine.NoSpeechException] included, as on iOS). */
    data class Failed(val error: Throwable) : Outcome
  }

  /**
   * `auto` resolves once, here, and goes to both the readiness check and the engine, so
   * the verdict and the run cannot disagree. Consulted before the engine is touched: the
   * pre-run race check for a state that changed while the user was speaking.
   */
  fun admit(model: SpeechModel, storedLanguageId: String): Admission {
    val languageId = model.resolvedLanguageId(storedLanguageId)
    val verdict = readiness(model, languageId)
    return if (verdict.blocked) Admission.Blocked(verdict) else Admission.Run(languageId)
  }

  /** A turn [admit] let run. */
  suspend fun transcribe(wavPath: String, model: SpeechModel, languageId: String): Outcome {
    val audioSeconds = wavSeconds(wavPath)
    val rawText = try {
      val running = engine(model)
      val started = System.nanoTime()
      running.transcribe(wavPath, languageId).also { text ->
        if (text.isNotBlank()) timed(model, audioSeconds, (System.nanoTime() - started) / 1e9)
      }
    } catch (error: kotlinx.coroutines.CancellationException) {
      throw error
    } catch (error: Throwable) {
      return Outcome.Failed(error)
    }
    if (rawText.isEmpty() || NON_SPEECH.matches(rawText)) return Outcome.NoSpeech

    // ekko's Raw Transcript is lowercase and unpunctuated, so Punctuation Restoration always
    // runs on it, and on no other Speech Model's. It never fails: on any fault it hands the
    // words back unchanged.
    val restorer = if (model.engine == SpeechEngine.EKKO) punctuation else null
    val punctuated = restorer?.restore(rawText) ?: rawText
    return Outcome.Text(format(punctuated, languageId, audioSeconds))
  }

  private companion object {
    /** A 16 kHz mono 16-bit WAV with [WavRecorder]'s 44-byte header. */
    fun wavSeconds(wavPath: String): Double =
      (File(wavPath).length() - 44).coerceAtLeast(0) / 2.0 / WavRecorder.SAMPLE_RATE

    /**
     * A transcript made only of Whisper's non-speech tags, such as `[BLANK_AUDIO]` or
     * `(silence)`: the Speech Model heard no words, so nothing is delivered.
     */
    val NON_SPEECH = Regex("""^(\s*[\[(][^\])]*[\])]\s*)+$""")
  }
}
