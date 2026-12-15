package app.codictate.dictation

/**
 * The Speech Models, the Android port of `targets/codictateapp/SpeechModelCatalog.swift`
 * (ids, labels, engines, Language Locks, files and pins) and of the download URLs in
 * `targets/codictateapp/ModelManager.swift`. Keep both in step with iOS and with the Speech
 * Model table in AGENTS.md.
 *
 * Every Speech Model is listed, pinned and downloadable here, so a later step only adds its
 * engine (`host/EngineFactory.kt`). Until then the Host reports it as not on Android yet.
 */
enum class SpeechModel(
  val id: String,
  val label: String,
  val engine: SpeechEngine,
  /** Language Lock. null means the full picker. */
  val supportedLanguages: List<String>?,
  /** Parakeet V3 and Fluid Speech Pro take no language input. */
  val locksLanguageToAutomatic: Boolean,
  /** The weights' file name inside the models folder. */
  val filename: String,
  /** Where the weights download from. Pinned commits wherever iOS pins one. */
  val url: String,
  /**
   * The exact file a download must be. A downloaded file that does not match is never
   * installed. null for the Speech Models fetched from an unpinned `main`, which only get
   * the [minBytes] floor.
   */
  val pinnedFile: PinnedFile?,
  /** Sanity floor for "these are real weights, not a truncated file or an error page". */
  private val unpinnedMinBytes: Long = 0,
  /**
   * Weights this Speech Model shipped as before, in the same models folder. Never loaded:
   * the Host deletes them once [filename] is installed (`ModelManager.removeRetiredWeights`).
   */
  val retiredFilenames: List<String> = emptyList(),
) {
  PARAKEET(
    "parakeet", "Parakeet V3", SpeechEngine.PARAKEET, null, true,
    "parakeet-tdt-0.6b-v3-q4_k.gguf",
    "https://huggingface.co/emillykkegrann/parakeet-tdt-0.6b-v3-GGUF/resolve/d1e2ec131332baa54db03d7ced1bf6c633210c39/parakeet-tdt-0.6b-v3-q4_k.gguf",
    PinnedFile(675_200_864, "993d73feb4206dadda865ab25bd64b50c48dc4d013c3bf6126a721f28b1d5ee8"),
  ),
  FLUID_SPEECH_PRO(
    "fluid_speech_pro", "Fluid Speech Pro", SpeechEngine.PARAKEET, null, true,
    "fluid-speech-pro-q4_k.gguf",
    "https://huggingface.co/emillykkegrann/fluid-speech-pro-GGUF/resolve/c59a820aaa793c7ef5d65b2d80f64d941c6f6f51/fluid-speech-pro-q4_k.gguf",
    PinnedFile(675_201_184, "b903c2e271de38a7275561ec782bf653a846eb6f4b06c5f6aa437958c50d2fae"),
  ),
  COHERE_TRANSCRIBE_2_NANO(
    "cohere_transcribe_2_nano", "Cohere Transcribe 2 Nano", SpeechEngine.COHERE_TRANSCRIBE,
    COHERE_TRANSCRIBE_LANGUAGES, false,
    "cohere-transcribe-2-nano-q4_k.gguf",
    // Straight from crispasr's maintainer's repo at a pinned commit, with no Mirror
    // (desktop ADR-0014); the sha256 pin guards against a rewritten file.
    "https://huggingface.co/cstr/cohere-transcribe-2.0-nano-GGUF/resolve/9a191d6b52e9f34aeb69411cb801c0ec4931f857/cohere-transcribe-2-nano-q4_k.gguf",
    PinnedFile(283_641_920, "8371a9b6f043166d2775094de78bf070f949959abb5739be247c5300b8deb3b6"),
  ),
  // Android runs Whisper base as q8_0, not iOS's q5_1: on a phone CPU (moto g06 power,
  // 2026-12) it transcribes 1.5-1.9x faster at the same English WER, for 82 MB instead of
  // 60. Pinned to ggerganov/whisper.cpp's commit and sha256, since iOS pins neither. A phone
  // that had the q5_1 file downloads q8_0 again; the q5_1 file goes once q8_0 is installed.
  BASE(
    "base", "Base (Q8_0)", SpeechEngine.WHISPER, null, false,
    "ggml-base-q8_0.bin",
    "https://huggingface.co/ggerganov/whisper.cpp/resolve/$WHISPER_CPP_REVISION/ggml-base-q8_0.bin",
    PinnedFile(81_768_585, "c577b9a86e7e048a0b7eada054f4dd79a56bbfa911fbdacf900ac5b567cbb7d9"),
    retiredFilenames = listOf("ggml-base-q5_1.bin"),
  ),
  BASE_EN(
    "base_en", "Base.en (Q8_0)", SpeechEngine.WHISPER, listOf("en"), false,
    "ggml-base.en-q8_0.bin",
    "https://huggingface.co/ggerganov/whisper.cpp/resolve/$WHISPER_CPP_REVISION/ggml-base.en-q8_0.bin",
    PinnedFile(81_781_811, "a4d4a0768075e13cfd7e19df3ae2dbc4a68d37d36a7dad45e8410c9a34f8c87e"),
    retiredFilenames = listOf("ggml-base.en-q5_1.bin"),
  ),
  HVISKE(
    "hviske", "Hviske V5 Tiny Q5", SpeechEngine.COHERE, listOf("da"), false,
    "hviske-v5-tiny-q5_0.gguf",
    // The Mirror commit, never `main`.
    "https://huggingface.co/emillykkegrann/hviske-v5-tiny-GGUF/resolve/146389ba4a6b3731d7a4463d6a4c3e4353d77651/hviske-v5-tiny-q5_0.gguf",
    PinnedFile(190_292_704, "f3301e8d10cc0a0ce3ffb519a6441404fd25aa47fb7d8f66de056f33b6a7df49"),
  ),
  EKKO(
    "ekko", "Ekko V1 Tiny Q5", SpeechEngine.EKKO, listOf("da"), false,
    "ekko-v1-tiny-q5_0.gguf",
    // The Mirror commit, never `main`: desktop's `EKKO_V1_TINY_MIRROR_REVISION`.
    "https://huggingface.co/emillykkegrann/ekko-v1-tiny-GGUF/resolve/d60b91ae714fdccf4ecd7a9f22a06b349c87ffc1/ekko-v1-tiny-q5_0.gguf",
    PinnedFile(134_710_976, "f5380485d80d552ae46313185126d7ade54b2e7360cb0d15b91f1ab26ced7791"),
  );

  val minBytes: Long
    get() = pinnedFile?.bytes ?: unpinnedMinBytes

  /**
   * The single Transcription Language a locked Speech Model runs, or null when it accepts
   * the full list or several languages.
   */
  val pinnedLanguageId: String?
    get() {
      if (locksLanguageToAutomatic) return AUTOMATIC_LANGUAGE_ID
      val supported = supportedLanguages ?: return null
      return if (supported.size == 1) supported[0] else null
    }

  /** Human-readable form of the Language Lock, for the Dictation Readiness message. */
  val languageLockLabel: String
    get() = when (this) {
      PARAKEET, FLUID_SPEECH_PRO -> "automatic language detection"
      BASE -> "every language"
      BASE_EN -> "English"
      HVISKE, EKKO -> "Danish"
      COHERE_TRANSCRIBE_2_NANO ->
        "Arabic, Chinese, Dutch, English, French, German, Greek, Italian, Japanese, Korean, Polish, Portuguese, Spanish and Vietnamese"
    }

  /**
   * Language Lock check. `auto` is the absence of a choice, not a conflicting one, so every
   * Speech Model accepts it; only an explicitly picked other language conflicts. A Speech
   * Model locked to automatic accepts only automatic.
   */
  fun accepts(languageId: String): Boolean {
    if (languageId == AUTOMATIC_LANGUAGE_ID) return true
    if (locksLanguageToAutomatic) return false
    val supported = supportedLanguages ?: return true
    return languageId in supported
  }

  /**
   * The Transcription Language the engine actually runs with: a Speech Model with a pinned
   * language reads `auto` as its own language. The single place the stored picker id
   * becomes an engine input. Idempotent.
   */
  fun resolvedLanguageId(storedId: String): String {
    val pinned = pinnedLanguageId
    return if (pinned != null && storedId == AUTOMATIC_LANGUAGE_ID) pinned else storedId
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

/** The runtime that executes a Speech Model's weights. `id` is the string JS reads. */
enum class SpeechEngine(val id: String) {
  /** parakeet.cpp running Parakeet V3 and Fluid Speech Pro. */
  PARAKEET("parakeet"),
  /** crispasr's whisper backend. */
  WHISPER("whisper"),
  /** crispasr's cohere backend (hviske). */
  COHERE("cohere"),
  /** parakeet.cpp running ekko, whose Raw Transcript then gets Punctuation Restoration. */
  EKKO("ekko"),
  /** crispasr's cohere_v2 backend running Cohere Transcribe 2. */
  COHERE_TRANSCRIBE("cohereTranscribe"),
}

/** A downloaded file's pinned size and sha256. */
data class PinnedFile(val bytes: Long, val sha256: String)

/**
 * ekko-pnc, the Punctuation Model every ekko Raw Transcript goes through: its runtime files,
 * pinned as on iOS, installed in their own folder beside the Speech Models and downloaded as
 * part of ekko.
 */
object PunctuationModel {
  data class File(val path: String, val pinned: PinnedFile) {
    val url: String
      get() = "https://huggingface.co/$MIRROR_REPO_ID/resolve/$MIRROR_REVISION/$path"
  }

  const val DIRECTORY_NAME = "ekko-pnc"
  private const val MIRROR_REPO_ID = "emillykkegrann/ekko-pnc-ONNX"
  /** The Mirror commit, never `main`. Moving it is a new model. */
  private const val MIRROR_REVISION = "44b0483333423a31d36907f1d71dee7e71045a42"

  val runtimeFiles = listOf(
    File("pnc.int8.onnx", PinnedFile(22_424_741, "46bb979d409731872f10b6cb71298594595f16368d2aec2fcaf94d87b4266527")),
    File("tokenizer.json", PinnedFile(2_301_084, "a1e0d43ee307ad7a1ccc23e6e5398d877a68ca7f576067ac507625a0d50e9502")),
    File("config.json", PinnedFile(1_062, "dc655c46f69eeb15dd43786ad58fb5862cc794b36cc9d2c426ab5bc4b01f23ca")),
  )
}

/** ggerganov/whisper.cpp on Hugging Face, the commit Whisper base's q8_0 files are pinned at. */
private const val WHISPER_CPP_REVISION = "5359861c739e955e79d9a303bcbc70fb988958b1"

/** Cohere Transcribe's 14 languages as picker ids (both Mandarin rows are its `zh`). */
private val COHERE_TRANSCRIBE_LANGUAGES =
  listOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh-cn", "zh-tw")
