package app.codictate.dictation

import android.Manifest
import android.content.Context
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationReadinessState
import app.codictate.dictation.host.DictationSource
import app.codictate.dictation.host.HostListener
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.exception.Exceptions
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.interfaces.permissions.PermissionsResponseListener
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Rejects a call for something Android does not have yet (S1-mini). */
internal class NotOnAndroidYetException(what: String) :
  CodedException("ERR_NOT_ON_ANDROID_YET", "$what is not available on Android yet.", null)

/** A Speech Model download failed; the message is the Host's, shown as is. */
internal class ModelDownloadException(message: String, cause: Throwable?) :
  CodedException("ERR_MODEL_DOWNLOAD", message, cause)

/**
 * The Android side of `codictate-dictation`: the same JS API as
 * `ios/CodictateDictationModule.swift`, as a thin adapter over the Host
 * ([CodictateHost], ADR-0005). Every download, Dictation Readiness verdict and Dictation
 * turn is the Host's; this module forwards calls and turns the Host's reports into the
 * events JS listens for.
 */
class CodictateDictationModule : Module() {
  private val context: Context
    get() = appContext.reactContext ?: throw Exceptions.ReactContextLost()

  private val host: CodictateHost
    get() = CodictateHost.get(context)

  private var listener: HostListener? = null

  /** Whether JS listens for `onTranscript`, so a sent transcript reaches the draft. */
  @Volatile private var jsObserving = false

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

    OnStartObserving("onTranscript") { jsObserving = true }
    OnStopObserving("onTranscript") { jsObserving = false }

    OnCreate {
      val host = host
      val forwarder = Forwarder()
      listener = forwarder
      host.events.addListener(forwarder)
      // A first render reads a value the Host actually computed.
      host.readiness.publish()
    }

    OnDestroy {
      listener?.let { appContext.reactContext?.let { ctx -> CodictateHost.get(ctx).events.removeListener(it) } }
      listener = null
    }

    // MARK: Dictation turn

    AsyncFunction("start") Coroutine { source: String? ->
      // iOS prompts for the microphone on the recording path; here the Host has no
      // Activity, so the module asks first. Denied, Dictation Readiness blocks the turn.
      if (!host.readiness.micPermissionGranted()) requestMicrophonePermission()
      host.recorder.start(source ?: DictationSource.HOST)
    }

    AsyncFunction("stop") { host.recorder.stop() }

    AsyncFunction("cancel") { host.recorder.cancel() }

    AsyncFunction("getState") {
      val snapshot = host.recorder.snapshot()
      mapOf<String, Any?>(
        "phase" to snapshot.phase.id,
        "transcript" to snapshot.transcript,
        "error" to snapshot.error,
        "source" to snapshot.source,
      )
    }

    AsyncFunction("consumeTranscript") { host.recorder.consumeTranscript() }

    AsyncFunction("acknowledgeError") { host.recorder.acknowledgeError() }

    // MARK: Keyboard warm session (iOS only, ADR-0005)

    AsyncFunction("getKeyboardWarmDuration") { DEFAULT_WARM_DURATION_SECONDS }

    AsyncFunction("setKeyboardWarmDuration") { _: Int -> }

    AsyncFunction("isKeyboardWarmSessionActive") { false }

    AsyncFunction("endKeyboardWarmSession") { }

    // MARK: Transcription Language + Dictation Readiness

    // `Function`, not `AsyncFunction`, as on iOS: JS reads both during first render.

    Function("getTranscriptionLanguageId") { host.settings.transcriptionLanguageId }

    Function("setTranscriptionLanguageId") { id: String -> host.selectTranscriptionLanguage(id) }

    Function("getDictationReadiness") { host.readiness.publish().toMap() }

    // MARK: Transcript formatting (stored; S1-mini does not run on Android yet)

    Function("getFormattingModel") { host.settings.formattingModel }

    Function("setFormattingModel") { value: String -> host.setFormattingModel(value) }

    Function("getFormattingStyle") { host.settings.formattingStyle }

    Function("setFormattingStyle") { value: String -> host.setFormattingStyle(value) }

    Function("getFormattingContext") { host.settings.formattingContext }

    Function("setFormattingContext") { value: String -> host.setFormattingContext(value) }

    AsyncFunction("isFormattingModelReady") { false }

    AsyncFunction("getFormattingModelStatus") { formattingModelStatus() }

    AsyncFunction("ensureFormattingModel") {
      throw NotOnAndroidYetException("S1-mini")
    }

    AsyncFunction("deleteFormattingModel") {
      val current = host.settings.formattingModel
      host.setFormattingModel(if (current == "s1-mini") "off" else current)
    }

    // MARK: Model management

    AsyncFunction("isModelReady") { variant: String? -> host.models.isReady(model(variant)) }

    // A Promise rather than `Coroutine`, whose rejections prefix "Call to function ... has
    // been rejected": JS shows this message as is, like iOS's.
    AsyncFunction("ensureModel") { variant: String?, promise: Promise ->
      val host = host
      val model = model(variant)
      appContext.backgroundCoroutineScope.launch {
        try {
          host.models.ensure(model)
          promise.resolve(null)
        } catch (error: Throwable) {
          promise.reject(ModelDownloadException(error.message ?: "Model download failed.", error))
        }
      }
    }

    AsyncFunction("deleteModel") { variant: String? -> host.deleteModel(model(variant)) }

    AsyncFunction("listModels") {
      val models = host.models
      SpeechModel.entries.map { model ->
        mapOf<String, Any?>(
          "variant" to model.id,
          "ready" to models.isReady(model),
          "size" to models.installedBytes(model),
          "label" to model.label,
          "engine" to model.engine.id,
          // Language Lock: `supportedLanguages` null means the full picker.
          "supportedLanguages" to model.supportedLanguages,
          "locksLanguageToAutomatic" to model.locksLanguageToAutomatic,
          "pinnedLanguageId" to model.pinnedLanguageId,
        )
      }
    }

    AsyncFunction("getPreferredModel") { host.settings.preferredModel.id }

    AsyncFunction("setPreferredModel") { variant: String? ->
      val trimmed = variant.orEmpty().trim().lowercase()
      host.selectSpeechModel(SpeechModel.fromId(trimmed) ?: SpeechModel.BASE)
    }
  }

  /** As iOS: an unknown or missing id means Base. */
  private fun model(variant: String?): SpeechModel = SpeechModel.fromId(variant) ?: SpeechModel.BASE

  private suspend fun requestMicrophonePermission() {
    val permissions = appContext.permissions ?: return
    suspendCancellableCoroutine { continuation ->
      try {
        permissions.askForPermissions(
          PermissionsResponseListener { if (continuation.isActive) continuation.resume(Unit) },
          Manifest.permission.RECORD_AUDIO,
        )
      } catch (_: IllegalStateException) {
        // No Activity, or another request (the launch prompt) is showing.
        continuation.resume(Unit)
      }
    }
    host.readiness.publish()
  }

  private fun formattingModelStatus(): Map<String, Any?> = mapOf(
    "ready" to false,
    "downloading" to false,
    "size" to 0,
    "expectedSize" to FORMATTING_MODEL_BYTE_COUNT,
    "path" to null,
  )

  /** The Host's reports as the JS events iOS sends. */
  private inner class Forwarder : HostListener {
    override fun onDictationStateChange(phase: String, error: String?) {
      val payload = mutableMapOf<String, Any?>("phase" to phase)
      if (error != null) payload["error"] = error
      sendEvent("onStateChange", payload)
    }

    override fun onTranscript(transcript: String, source: String) {
      // Keyboard turns insert in the keyboard; only in-app turns reach the app's draft.
      if (source != DictationSource.HOST) return
      sendEvent("onTranscript", mapOf("transcript" to transcript))
      // JS received it live and inserts it, so it is delivered: clear it, or the
      // foreground flush (`consumeTranscript`) would insert the same text again.
      if (jsObserving) host.recorder.consumeTranscript()
    }

    override fun onDictationFailed(message: String) {
      sendEvent("onError", mapOf("message" to message))
    }

    override fun onModelProgress(model: SpeechModel, progress: Double) {
      sendEvent("onModelProgress", mapOf("variant" to model.id, "progress" to progress))
    }

    override fun onModelDownloadEnded(model: SpeechModel) {
      sendEvent("onModelDownloadEnded", mapOf("variant" to model.id))
    }

    override fun onReadinessChange(readiness: DictationReadinessState) {
      sendEvent(READINESS_EVENT_NAME, readiness.toMap())
    }

    override fun onPreferredModelChange(model: SpeechModel) {
      sendEvent("onPreferredModelChange", mapOf("variant" to model.id))
    }

    override fun onFormattingSettingsChange(formattingModel: String) {
      sendEvent("onFormattingSettingsChange", mapOf("model" to formattingModel))
    }
  }

  private companion object {
    /** The JS event name is the iOS notification's name, on purpose. */
    const val READINESS_EVENT_NAME = "codictate.readiness.changed"
    const val FORMATTING_MODEL_BYTE_COUNT = 484_219_808L
    const val DEFAULT_WARM_DURATION_SECONDS = 60
  }
}
