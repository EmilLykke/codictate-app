package app.codictate.dictation.host

import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.formatting.S1Mini
import kotlin.math.roundToInt

/**
 * The Long-recording caution: "Long recording: about N s" while a turn transcribes, when its
 * expected wait passes [THRESHOLD_SECONDS]. The wait is the recording's length times the
 * Speech Model's expected RTF on this phone ([PhoneProfile.expectedRtf]), plus S1-mini's
 * cost per second of speech when it may format the turn. No expected RTF, no caution. The
 * recording notification's Transcribing state and the app's show it.
 */
internal object LongRecordingCaution {
  const val THRESHOLD_SECONDS = 30.0

  /** The caution for the turn now transcribing, or null. Any thread. */
  fun current(host: CodictateHost): String? {
    val snapshot = host.recorder.snapshot()
    if (snapshot.phase != DictationPhase.PROCESSING) return null
    val recordedSeconds = snapshot.recordedSeconds.takeIf { it > 0 } ?: return null
    val model = host.settings.preferredModel
    val rtf = host.profile.expectedRtf(model) ?: return null
    val formattingCost = if (mayFormat(host, model)) host.profile.expectedFormattingCost() else null
    return message(expectedWaitSeconds(recordedSeconds, rtf, formattingCost))
  }

  fun expectedWaitSeconds(recordedSeconds: Double, rtf: Double, formattingCost: Double?): Double =
    recordedSeconds * (rtf + (formattingCost ?: 0.0))

  /** Rounded to 5 s: it is an estimate. */
  fun message(waitSeconds: Double): String? {
    if (waitSeconds <= THRESHOLD_SECONDS) return null
    return "Long recording: about ${(waitSeconds / 5).roundToInt() * 5} s"
  }

  /**
   * S1-mini is on and installed and the turn can be English: the condition under which
   * [FormattingManager] loads it while the user speaks. Under Auto-detect a turn in another
   * language is not formatted, so the caution may overstate its wait.
   */
  private fun mayFormat(host: CodictateHost, model: SpeechModel): Boolean {
    if (host.settings.formattingModel != S1Mini.MODEL_S1_MINI || !host.formatting.modelIsReady) return false
    val languageId = model.resolvedLanguageId(host.settings.transcriptionLanguageId)
    return languageId == "en" || languageId == SpeechModel.AUTOMATIC_LANGUAGE_ID
  }
}
