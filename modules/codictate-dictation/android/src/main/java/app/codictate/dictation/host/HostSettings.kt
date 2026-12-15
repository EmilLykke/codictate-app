package app.codictate.dictation.host

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.formatting.S1Mini
import java.util.Locale

/**
 * Every setting the Host and JS share, in this process's SharedPreferences. The single
 * writer: the Expo module and, later, the keyboard (ADR-0005: it runs in this process) read
 * and write through here only. Keys and values are the App Group's on iOS.
 */
class HostSettings internal constructor(
  context: Context,
  /** What this phone offers: a hidden Speech Model or S1-mini is never the stored selection's answer. */
  private val memoryTier: MemoryTier,
) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /**
   * The selected Speech Model, retired ids mapped. Default Base. A Speech Model this phone's
   * Memory Tier hides reads as Base, like an unknown id (a selection restored from a backup
   * of a bigger phone): every reader then agrees, and the app downloads Base as on a fresh
   * install. The stored id is left alone.
   */
  var preferredModel: SpeechModel
    get() = SpeechModel.fromStoredId(prefs.getString(PREFERRED_VARIANT_KEY, null))
      ?.takeIf { memoryTier.offers(it) } ?: SpeechModel.BASE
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

  /**
   * The Formatting Model: `off` or `s1-mini` ([FormattingManager] runs it). Off until the user
   * turns it on, on every Memory Tier; always off where the Memory Tier hides S1-mini.
   */
  var formattingModel: String
    get() = if (!memoryTier.offersFormatting) S1Mini.MODEL_OFF else read(FORMATTING_MODEL_KEY, S1Mini.MODELS, S1Mini.MODEL_OFF)
    internal set(value) = write(value, FORMATTING_MODEL_KEY, S1Mini.MODELS, S1Mini.MODEL_OFF)

  var formattingStyle: String
    get() = read(FORMATTING_STYLE_KEY, S1Mini.STYLES, S1Mini.DEFAULT_STYLE)
    internal set(value) = write(value, FORMATTING_STYLE_KEY, S1Mini.STYLES, S1Mini.DEFAULT_STYLE)

  var formattingContext: String
    get() = read(FORMATTING_CONTEXT_KEY, S1Mini.CONTEXTS, S1Mini.DEFAULT_CONTEXT)
    internal set(value) = write(value, FORMATTING_CONTEXT_KEY, S1Mini.CONTEXTS, S1Mini.DEFAULT_CONTEXT)

  /** S1-mini's GGUF was installed after its size and sha256 matched the pin, as on iOS. */
  internal var s1MiniModelVerified: Boolean
    get() = prefs.getBoolean(S1_MINI_VERIFIED_KEY, false)
    set(value) {
      prefs.edit().putBoolean(S1_MINI_VERIFIED_KEY, value).apply()
    }

  /** The sha256 a pinned Speech Model's installed file was checked against, as on iOS. */
  internal fun recordVerifiedSha256(model: SpeechModel, sha256: String?) {
    val key = "$VERIFIED_SHA256_KEY_PREFIX${model.id}"
    prefs.edit().apply { if (sha256 == null) remove(key) else putString(key, sha256) }.apply()
  }

  /**
   * The last real-time factors measured for [key] (a Speech Model's id, or `s1-mini`), oldest
   * first, for [PhoneProfile]. Measured on this phone only: samples restored from another
   * phone's backup are ignored, then dropped on the next write.
   */
  internal fun speedSamples(key: String): List<Double> {
    if (prefs.getString(SPEED_PHONE_KEY, null) != PHONE) return emptyList()
    return prefs.getString("$SPEED_KEY_PREFIX$key", null)
      ?.split(',')?.mapNotNull { it.toDoubleOrNull() }
      ?: emptyList()
  }

  /** Adds one sample for [key], keeps the last [keep] and returns them. */
  internal fun addSpeedSample(key: String, rtf: Double, keep: Int): List<Double> = synchronized(this) {
    val editor = prefs.edit()
    if (prefs.getString(SPEED_PHONE_KEY, null) != PHONE) {
      prefs.all.keys.filter { it.startsWith(SPEED_KEY_PREFIX) }.forEach { editor.remove(it) }
      editor.putString(SPEED_PHONE_KEY, PHONE)
    }
    val samples = (speedSamples(key) + rtf).takeLast(keep)
    editor.putString("$SPEED_KEY_PREFIX$key", samples.joinToString(",") { "%.4f".format(Locale.ROOT, it) })
    editor.apply()
    samples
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
    const val S1_MINI_VERIFIED_KEY = "s1MiniModelVerified"
    const val SPEED_KEY_PREFIX = "measuredSpeed."
    const val SPEED_PHONE_KEY = "measuredSpeedPhone"
    /** The phone the measured speeds belong to. */
    val PHONE = "${Build.MANUFACTURER} ${Build.MODEL}"
  }
}
