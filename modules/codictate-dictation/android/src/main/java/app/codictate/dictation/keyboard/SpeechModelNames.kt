package app.codictate.dictation.keyboard

import app.codictate.dictation.SpeechModel
import java.util.Locale

/**
 * How the keyboard names Speech Models: iOS's `shortName` and `keyboardHint`
 * (`targets/codictateapp/SpeechModelCatalog.swift`), the keyboard's only readers.
 */
internal object SpeechModelNames {
  /** The Keyboard model panel's order, iOS's `Variant.all`. */
  val panelOrder = listOf(
    SpeechModel.PARAKEET,
    SpeechModel.FLUID_SPEECH_PRO,
    SpeechModel.COHERE_TRANSCRIBE_2_NANO,
    SpeechModel.BASE,
    SpeechModel.BASE_EN,
    SpeechModel.HVISKE,
    SpeechModel.EKKO,
  )

  /** The chip's and the tiles' name. */
  fun shortName(model: SpeechModel): String = when (model) {
    SpeechModel.PARAKEET -> "Parakeet"
    SpeechModel.FLUID_SPEECH_PRO -> "Fluid Pro"
    SpeechModel.COHERE_TRANSCRIBE_2_NANO -> "Cohere Nano"
    SpeechModel.BASE -> "Whisper base"
    SpeechModel.BASE_EN -> "Whisper base.en"
    SpeechModel.HVISKE -> "hviske"
    SpeechModel.EKKO -> "ekko"
  }

  /**
   * A tile's hint: who made it and what it covers, or its Language Lock. Fluid Speech Pro's
   * always names FluidVoice, so it is never taken for NVIDIA's original.
   */
  fun hint(model: SpeechModel): String = when (model) {
    SpeechModel.PARAKEET -> "NVIDIA · 25 languages"
    SpeechModel.FLUID_SPEECH_PRO -> "FluidVoice fine-tune"
    SpeechModel.COHERE_TRANSCRIBE_2_NANO -> "14 languages, no Danish"
    else -> {
      val supported = model.supportedLanguages
      when {
        model.locksLanguageToAutomatic || supported == null -> "Many languages"
        supported.size == 1 -> languageName(supported[0])
        else -> "${supported.size} languages"
      }
    }
  }

  /** "Danish" for "da", in English like the rest of the keyboard. */
  fun languageName(id: String): String {
    val code = id.substringBefore('-')
    val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
    return name.ifEmpty { id }
  }
}
