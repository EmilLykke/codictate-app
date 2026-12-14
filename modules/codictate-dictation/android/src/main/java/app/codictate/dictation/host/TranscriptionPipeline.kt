package app.codictate.dictation.host

import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.TranscriptionEngine

/**
 * One Dictation turn's recording to text, in the Host's order: Language Lock resolution,
 * Dictation Readiness, the Speech Model's engine, then formatting. The port of
 * `targets/codictateapp/TranscriptionPipeline.swift`. It knows nothing about where the text
 * goes; the caller delivers the [Outcome].
 *
 * Not yet on Android: Punctuation Restoration (ekko, which has no engine here yet) and
 * S1-mini (`format` gives the text back unchanged).
 */
class TranscriptionPipeline(
  /** The verdict for (Speech Model, resolved Transcription Language). */
  private val readiness: (SpeechModel, String) -> DictationReadinessState,
  /** The engine that runs the Speech Model, loaded with its weights. */
  private val engine: suspend (SpeechModel) -> TranscriptionEngine,
  /** S1-mini when eligible; the text unchanged otherwise, and on any fault. */
  private val format: suspend (String, String) -> String = { text, _ -> text },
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
    val rawText = try {
      engine(model).transcribe(wavPath, languageId)
    } catch (error: kotlinx.coroutines.CancellationException) {
      throw error
    } catch (error: Throwable) {
      return Outcome.Failed(error)
    }
    if (rawText.isEmpty() || NON_SPEECH.matches(rawText)) return Outcome.NoSpeech
    return Outcome.Text(format(rawText, languageId))
  }

  private companion object {
    /**
     * A transcript made only of Whisper's non-speech tags, such as `[BLANK_AUDIO]` or
     * `(silence)`: the Speech Model heard no words, so nothing is delivered.
     */
    val NON_SPEECH = Regex("""^(\s*[\[(][^\])]*[\])]\s*)+$""")
  }
}
