package app.codictate.dictation.host

import android.content.Context
import android.content.SharedPreferences
import app.codictate.dictation.SpeechModel

/**
 * Every setting the Host and JS share, in this process's SharedPreferences. The single
 * writer: the Expo module and, later, the keyboard (ADR-0005: it runs in this process) read
 * and write through here only. Keys and values are the App Group's on iOS.
 */
class HostSettings internal constructor(context: Context) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** The selected Speech Model, retired ids mapped. Default Base. */
  var preferredModel: SpeechModel
    get() = SpeechModel.fromStoredId(prefs.getString(PREFERRED_VARIANT_KEY, null)) ?: SpeechModel.BASE
    internal set(value) {
      prefs.edit().putString(PREFERRED_VARIANT_KEY, value.id).apply()
    }

  /** The Transcription Language picker id, or `auto`. */
  var transcriptionLanguageId: String
    get() = prefs.getString(TRANSCRIPTION_LANGUAGE_KEY, null)?.trim().orEmpty()
      .ifEmpty { SpeechModel.AUTOMATIC_LANGUAGE_ID }
    internal set(value) {
      val trimmed = value.trim().lowercase()
      prefs.edit()
        .putString(TRANSCRIPTION_LANGUAGE_KEY, trimmed.ifEmpty { SpeechModel.AUTOMATIC_LANGUAGE_ID })
        .apply()
    }

  /** `off` or `s1-mini`. Stored for JS; S1-mini does not run on Android yet. */
  var formattingModel: String
    get() = read(FORMATTING_MODEL_KEY, FORMATTING_MODELS, "off")
    internal set(value) = write(value, FORMATTING_MODEL_KEY, FORMATTING_MODELS, "off")

  var formattingStyle: String
    get() = read(FORMATTING_STYLE_KEY, FORMATTING_STYLES, "semi-formal")
    internal set(value) = write(value, FORMATTING_STYLE_KEY, FORMATTING_STYLES, "semi-formal")

  var formattingContext: String
    get() = read(FORMATTING_CONTEXT_KEY, FORMATTING_CONTEXTS, "general")
    internal set(value) = write(value, FORMATTING_CONTEXT_KEY, FORMATTING_CONTEXTS, "general")

  /** The sha256 a pinned Speech Model's installed file was checked against, as on iOS. */
  internal fun recordVerifiedSha256(model: SpeechModel, sha256: String?) {
    val key = "$VERIFIED_SHA256_KEY_PREFIX${model.id}"
    prefs.edit().apply { if (sha256 == null) remove(key) else putString(key, sha256) }.apply()
  }

  private fun read(key: String, allowed: Set<String>, defaultValue: String): String {
    val raw = prefs.getString(key, null)?.trim()?.lowercase()
    return if (raw != null && raw in allowed) raw else defaultValue
  }

  private fun write(value: String, key: String, allowed: Set<String>, defaultValue: String) {
    val normalized = value.trim().lowercase()
    prefs.edit().putString(key, if (normalized in allowed) normalized else defaultValue).apply()
  }

  private companion object {
    const val PREFS_NAME = "app.codictate"
    const val PREFERRED_VARIANT_KEY = "preferredModelVariant"
    const val TRANSCRIPTION_LANGUAGE_KEY = "transcriptionLanguageId"
    const val FORMATTING_MODEL_KEY = "formattingModel"
    const val FORMATTING_STYLE_KEY = "formattingStyle"
    const val FORMATTING_CONTEXT_KEY = "formattingContext"
    const val VERIFIED_SHA256_KEY_PREFIX = "speechModelVerifiedSha256."

    val FORMATTING_MODELS = setOf("off", "s1-mini")
    val FORMATTING_STYLES = setOf("casual", "semi-casual", "semi-formal", "formal")
    val FORMATTING_CONTEXTS = setOf("general", "email")
  }
}
