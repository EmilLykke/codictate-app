package app.codictate.dictation

import android.content.Context
import android.content.SharedPreferences
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.exception.Exceptions
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

/** Rejects a call that needs an engine, a recording or a download, none of which Android has yet. */
internal class NotOnAndroidYetException(what: String) :
  CodedException("ERR_NOT_ON_ANDROID_YET", "$what is not available on Android yet.", null)

/**
 * The Android side of `codictate-dictation`: the same JS API as
 * `ios/CodictateDictationModule.swift`, with dictation stubbed.
 *
 * Settings (Speech Model, Transcription Language, formatting) are stored in this
 * process's SharedPreferences. ADR-0005: the Android keyboard runs inside the Host, so
 * there is no App Group. Nothing records, transcribes or downloads yet; Dictation
 * Readiness always reports blocked.
 */
class CodictateDictationModule : Module() {
  private val context: Context
    get() = appContext.reactContext ?: throw Exceptions.ReactContextLost()

  private val prefs: SharedPreferences
    get() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  override fun definition() = ModuleDefinition {
    Name("CodictateDictation")

    Events(
      "onStateChange",
      "onTranscript",
      "onError",
      "onModelProgress",
      "onModelDownloadEnded",
      "onFormattingModelProgress",
      "onFormattingModelStatus",
      "onPreferredModelChange",
      "onFormattingSettingsChange",
      READINESS_EVENT_NAME,
    )

    // MARK: Dictation turn

    AsyncFunction<Unit, String?>("start") { _ ->
      throw NotOnAndroidYetException("Dictation")
    }

    AsyncFunction("stop") { }

    AsyncFunction("cancel") { }

    AsyncFunction("getState") {
      mapOf<String, Any?>(
        "phase" to "idle",
        "transcript" to null,
        "error" to null,
        "source" to null,
      )
    }

    AsyncFunction("consumeTranscript") { null as String? }

    AsyncFunction("acknowledgeError") { }

    // MARK: Keyboard warm session (iOS only, ADR-0005)

    AsyncFunction("getKeyboardWarmDuration") { DEFAULT_WARM_DURATION_SECONDS }

    AsyncFunction("setKeyboardWarmDuration") { _: Int -> }

    AsyncFunction("isKeyboardWarmSessionActive") { false }

    AsyncFunction("endKeyboardWarmSession") { }

    // MARK: Transcription Language + Dictation Readiness

    // `Function`, not `AsyncFunction`, as on iOS: JS reads both during first render.

    Function("getTranscriptionLanguageId") {
      val raw = prefs.getString(TRANSCRIPTION_LANGUAGE_KEY, null)?.trim().orEmpty()
      raw.ifEmpty { SpeechModel.AUTOMATIC_LANGUAGE_ID }
    }

    Function("setTranscriptionLanguageId") { id: String ->
      val trimmed = id.trim().lowercase()
      prefs.edit()
        .putString(TRANSCRIPTION_LANGUAGE_KEY, trimmed.ifEmpty { SpeechModel.AUTOMATIC_LANGUAGE_ID })
        .apply()
    }

    Function("getDictationReadiness") { blockedReadiness() }

    // MARK: Transcript formatting

    Function("getFormattingModel") {
      readSetting(FORMATTING_MODEL_KEY, FORMATTING_MODELS, "off")
    }

    Function("setFormattingModel") { value: String ->
      writeSetting(value, FORMATTING_MODEL_KEY, FORMATTING_MODELS, "off")
      sendFormattingSettingsChange()
    }

    Function("getFormattingStyle") {
      readSetting(FORMATTING_STYLE_KEY, FORMATTING_STYLES, "semi-formal")
    }

    Function("setFormattingStyle") { value: String ->
      writeSetting(value, FORMATTING_STYLE_KEY, FORMATTING_STYLES, "semi-formal")
      sendFormattingSettingsChange()
    }

    Function("getFormattingContext") {
      readSetting(FORMATTING_CONTEXT_KEY, FORMATTING_CONTEXTS, "general")
    }

    Function("setFormattingContext") { value: String ->
      writeSetting(value, FORMATTING_CONTEXT_KEY, FORMATTING_CONTEXTS, "general")
      sendFormattingSettingsChange()
    }

    AsyncFunction("isFormattingModelReady") { false }

    AsyncFunction("getFormattingModelStatus") { formattingModelStatus() }

    AsyncFunction("ensureFormattingModel") {
      throw NotOnAndroidYetException("S1-mini")
    }

    AsyncFunction("deleteFormattingModel") {
      if (prefs.getString(FORMATTING_MODEL_KEY, null) == "s1-mini") {
        prefs.edit().putString(FORMATTING_MODEL_KEY, "off").apply()
      }
      sendFormattingSettingsChange()
    }

    // MARK: Model management

    AsyncFunction("isModelReady") { _: String? -> false }

    AsyncFunction<Unit, String?>("ensureModel") { variant ->
      val model = SpeechModel.fromId(variant) ?: SpeechModel.BASE
      throw NotOnAndroidYetException("Downloading ${model.label}")
    }

    AsyncFunction("deleteModel") { _: String? -> }

    AsyncFunction("listModels") {
      SpeechModel.entries.map { model ->
        mapOf<String, Any?>(
          "variant" to model.id,
          "ready" to false,
          "size" to 0,
          "label" to model.label,
          "engine" to model.engine,
          "supportedLanguages" to model.supportedLanguages,
          "locksLanguageToAutomatic" to model.locksLanguageToAutomatic,
          "pinnedLanguageId" to model.pinnedLanguageId,
        )
      }
    }

    AsyncFunction("getPreferredModel") {
      val stored = prefs.getString(PREFERRED_VARIANT_KEY, null)
      (SpeechModel.fromStoredId(stored) ?: SpeechModel.BASE).id
    }

    AsyncFunction("setPreferredModel") { variant: String? ->
      val trimmed = variant.orEmpty().trim().lowercase()
      val model = SpeechModel.fromId(trimmed) ?: SpeechModel.BASE
      prefs.edit().putString(PREFERRED_VARIANT_KEY, model.id).apply()
    }
  }

  private fun readSetting(key: String, allowed: Set<String>, defaultValue: String): String {
    val raw = prefs.getString(key, null)
    return if (raw != null && raw in allowed) raw else defaultValue
  }

  private fun writeSetting(value: String, key: String, allowed: Set<String>, defaultValue: String) {
    val stored = if (value in allowed) value else defaultValue
    prefs.edit().putString(key, stored).apply()
  }

  private fun sendFormattingSettingsChange() {
    sendEvent(
      "onFormattingSettingsChange",
      mapOf("model" to readSetting(FORMATTING_MODEL_KEY, FORMATTING_MODELS, "off")),
    )
  }

  private fun blockedReadiness(): Map<String, Any?> = mapOf(
    "blocked" to true,
    "reason" to "weightsMissing",
    "message" to "Dictation is not available on Android yet.",
  )

  private fun formattingModelStatus(): Map<String, Any?> = mapOf(
    "ready" to false,
    "downloading" to false,
    "size" to 0,
    "expectedSize" to FORMATTING_MODEL_BYTE_COUNT,
    "path" to null,
  )

  private companion object {
    const val PREFS_NAME = "app.codictate"
    const val READINESS_EVENT_NAME = "codictate.readiness.changed"
    const val PREFERRED_VARIANT_KEY = "preferredModelVariant"
    const val TRANSCRIPTION_LANGUAGE_KEY = "transcriptionLanguageId"
    const val FORMATTING_MODEL_KEY = "formattingModel"
    const val FORMATTING_STYLE_KEY = "formattingStyle"
    const val FORMATTING_CONTEXT_KEY = "formattingContext"
    const val FORMATTING_MODEL_BYTE_COUNT = 484_219_808L
    const val DEFAULT_WARM_DURATION_SECONDS = 60

    val FORMATTING_MODELS = setOf("off", "s1-mini")
    val FORMATTING_STYLES = setOf("casual", "semi-casual", "semi-formal", "formal")
    val FORMATTING_CONTEXTS = setOf("general", "email")
  }
}
