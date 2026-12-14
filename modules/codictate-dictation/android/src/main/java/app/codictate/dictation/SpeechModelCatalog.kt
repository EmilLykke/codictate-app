package app.codictate.dictation

/**
 * The Speech Models, as `AppGroupModelManager.Variant` lists them on iOS. Keep ids,
 * labels, engines and Language Locks in step with
 * `modules/codictate-dictation/ios/AppGroupModelManager.swift`.
 *
 * Android has no engines yet, so nothing here is ever installed.
 */
enum class SpeechModel(
  val id: String,
  val label: String,
  val engine: String,
  /** Language Lock. null means the full picker. */
  val supportedLanguages: List<String>?,
  /** Parakeet V3 and Fluid Speech Pro take no language input. */
  val locksLanguageToAutomatic: Boolean,
) {
  PARAKEET("parakeet", "Parakeet V3", "parakeet", null, true),
  FLUID_SPEECH_PRO("fluid_speech_pro", "Fluid Speech Pro", "parakeet", null, true),
  COHERE_TRANSCRIBE_2_NANO(
    "cohere_transcribe_2_nano",
    "Cohere Transcribe 2 Nano",
    "cohereTranscribe",
    COHERE_TRANSCRIBE_LANGUAGES,
    false,
  ),
  BASE("base", "Base (Q5_1)", "whisper", null, false),
  BASE_EN("base_en", "Base.en (Q5_1)", "whisper", listOf("en"), false),
  HVISKE("hviske", "Hviske V5 Tiny Q5", "cohere", listOf("da"), false),
  EKKO("ekko", "Ekko V1 Tiny Q5", "ekko", listOf("da"), false);

  val pinnedLanguageId: String?
    get() {
      if (locksLanguageToAutomatic) return AUTOMATIC_LANGUAGE_ID
      val supported = supportedLanguages ?: return null
      return if (supported.size == 1) supported[0] else null
    }

  companion object {
    const val AUTOMATIC_LANGUAGE_ID = "auto"

    /** Ids a stored selection may still hold, and the Speech Model each now means. */
    private val retiredIds = mapOf("parakeet_cpp" to PARAKEET)

    fun fromId(id: String?): SpeechModel? = entries.firstOrNull { it.id == id }

    /** A stored id as a Speech Model, retired ids included. */
    fun fromStoredId(id: String?): SpeechModel? = fromId(id) ?: retiredIds[id]
  }
}

/** Cohere Transcribe's 14 languages as picker ids (both Mandarin rows are its `zh`). */
private val COHERE_TRANSCRIBE_LANGUAGES =
  listOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh-cn", "zh-tw")
