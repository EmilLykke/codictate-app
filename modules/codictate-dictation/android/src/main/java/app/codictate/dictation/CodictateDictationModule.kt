package app.codictate.dictation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationPhase
import app.codictate.dictation.host.LongRecordingCaution
import app.codictate.dictation.host.DictationReadinessState
import app.codictate.dictation.host.DictationSource
import app.codictate.dictation.host.FormattingListener
import app.codictate.dictation.host.HostListener
import app.codictate.dictation.keyboard.KeyboardStatus
import app.codictate.dictation.tile.DictationTile
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.exception.Exceptions
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.interfaces.permissions.PermissionsResponseListener
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** A Speech Model download failed; the message is the Host's, shown as is. */
internal class ModelDownloadException(message: String, cause: Throwable?) :
  CodedException("ERR_MODEL_DOWNLOAD", message, cause)

/** S1-mini's download failed; the message is the Host's, shown as is. */
internal class FormattingModelDownloadException(message: String, cause: Throwable?) :
  CodedException("ERR_FORMATTING_MODEL_DOWNLOAD", message, cause)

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
  private var formattingListener: FormattingListener? = null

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
      formattingListener = forwarder
      host.formatting.addListener(forwarder)
      // A first render reads a value the Host actually computed.
      host.readiness.publish()
    }

    OnDestroy {
      listener?.let { appContext.reactContext?.let { ctx -> CodictateHost.get(ctx).events.removeListener(it) } }
      listener = null
      formattingListener?.let { appContext.reactContext?.let { ctx -> CodictateHost.get(ctx).formatting.removeListener(it) } }
      formattingListener = null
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
        // Android only: "Long recording: about N s" while a long turn transcribes.
        "caution" to LongRecordingCaution.current(host),
      )
    }

    AsyncFunction("consumeTranscript") { host.recorder.consumeTranscript() }

    AsyncFunction("acknowledgeError") { host.recorder.acknowledgeError() }

    // MARK: Keyboard warm session (iOS only, ADR-0005)

    AsyncFunction("getKeyboardWarmDuration") { DEFAULT_WARM_DURATION_SECONDS }

    AsyncFunction("setKeyboardWarmDuration") { _: Int -> }

    AsyncFunction("isKeyboardWarmSessionActive") { false }

    AsyncFunction("endKeyboardWarmSession") { }

    // MARK: The Codictate keyboard (Android only; keyboard/CodictateKeyboardService.kt)

    Function("getKeyboardStatus") {
      mapOf(
        "enabled" to KeyboardStatus.isEnabled(context),
        "selected" to KeyboardStatus.isSelected(context),
      )
    }

    AsyncFunction("openKeyboardSettings") { KeyboardStatus.openSettings(context) }

    AsyncFunction("showKeyboardPicker") { KeyboardStatus.showPicker(context) }.runOnQueue(Queues.MAIN)

    // MARK: The Quick Settings tile (Android only; tile/DictationTileService.kt)

    // Asks for notifications first: the tile's recording notification carries Stop and the
    // "Copied to clipboard" notice. Then the system's add-tile prompt, Android 13 and later.
    AsyncFunction("requestAddQuickSettingsTile") Coroutine { ->
      awaitNotificationPermission()
      DictationTile.requestAdd(context)
    }

    // MARK: Transcription Language + Dictation Readiness

    // `Function`, not `AsyncFunction`, as on iOS: JS reads both during first render.

    Function("getTranscriptionLanguageId") { host.settings.transcriptionLanguageId }

    Function("setTranscriptionLanguageId") { id: String -> host.selectTranscriptionLanguage(id) }

    Function("getDictationReadiness") { host.readiness.publish().toMap() }

    // MARK: Transcript formatting (S1-mini, the Host's FormattingManager)

    Function("getFormattingModel") { host.settings.formattingModel }

    Function("setFormattingModel") { value: String -> host.setFormattingModel(value) }

    Function("getFormattingStyle") { host.settings.formattingStyle }

    Function("setFormattingStyle") { value: String -> host.setFormattingStyle(value) }

    Function("getFormattingContext") { host.settings.formattingContext }

    Function("setFormattingContext") { value: String -> host.setFormattingContext(value) }

    AsyncFunction("isFormattingModelReady") { host.formatting.modelIsReady }

    AsyncFunction("getFormattingModelStatus") { host.formatting.status() }

    // A Promise, like `ensureModel`: JS shows the Host's message as is.
    AsyncFunction("ensureFormattingModel") { promise: Promise ->
      val formatting = host.formatting
      if (!formatting.modelIsReady) requestNotificationPermission()
      appContext.backgroundCoroutineScope.launch {
        try {
          promise.resolve(formatting.ensureModel())
        } catch (error: Throwable) {
          promise.reject(FormattingModelDownloadException(error.message ?: "S1-mini download failed.", error))
        }
      }
    }

    AsyncFunction("deleteFormattingModel") { host.deleteFormattingModel() }

    // MARK: Model management

    AsyncFunction("isModelReady") { variant: String? -> host.models.isReady(model(variant)) }

    // A Promise rather than `Coroutine`, whose rejections prefix "Call to function ... has
    // been rejected": JS shows this message as is, like iOS's.
    AsyncFunction("ensureModel") { variant: String?, promise: Promise ->
      val host = host
      val model = model(variant)
      if (!host.models.isReady(model)) requestNotificationPermission()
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
      val profile = host.profile
      // A Speech Model this phone's Memory Tier hides is never offered.
      SpeechModel.entries.filter { profile.offers(it) }.map { model ->
        mapOf<String, Any?>(
          "variant" to model.id,
          "ready" to models.isReady(model),
          "size" to models.installedBytes(model),
          // A screen opened mid-download shows its progress at once, not 0% until the next event.
          "downloading" to models.isDownloading(model),
          "progress" to models.downloadProgress(model),
          "label" to model.label,
          "engine" to model.engine.id,
          // Language Lock: `supportedLanguages` null means the full picker.
          "supportedLanguages" to model.supportedLanguages,
          "locksLanguageToAutomatic" to model.locksLanguageToAutomatic,
          "pinnedLanguageId" to model.pinnedLanguageId,
          // "Slow on this phone: about N s per minute of speech", or null.
          "speedNote" to profile.speedNote(model),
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

  /**
   * Asks once per download for the notification that shows its progress (Android 13 and
   * later). Never waits and never blocks the download: refused, it runs without the
   * notification, which then shows only in the system's list of running apps.
   */
  private fun requestNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
    val permissions = appContext.permissions ?: return
    try {
      permissions.askForPermissions(PermissionsResponseListener { }, Manifest.permission.POST_NOTIFICATIONS)
    } catch (_: IllegalStateException) {
      // No Activity, or another request is showing.
    }
  }

  private suspend fun awaitNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
    val permissions = appContext.permissions ?: return
    suspendCancellableCoroutine { continuation ->
      try {
        permissions.askForPermissions(
          PermissionsResponseListener { if (continuation.isActive) continuation.resume(Unit) },
          Manifest.permission.POST_NOTIFICATIONS,
        )
      } catch (_: IllegalStateException) {
        continuation.resume(Unit)
      }
    }
  }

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

  /** The Host's reports as the JS events iOS sends. */
  private inner class Forwarder : HostListener, FormattingListener {
    override fun onDictationStateChange(phase: String, error: String?, source: String?) {
      // The keyboard shows its own turns; the app's dictation UI follows in-app turns only.
      if (source != null && source != DictationSource.HOST) return
      val payload = mutableMapOf<String, Any?>("phase" to phase)
      if (error != null) payload["error"] = error
      if (phase == DictationPhase.PROCESSING.id) LongRecordingCaution.current(host)?.let { payload["caution"] = it }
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

    override fun onDictationFailed(message: String, source: String?) {
      if (source != null && source != DictationSource.HOST) return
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

    override fun onFormattingModelProgress(progress: Double) {
      sendEvent("onFormattingModelProgress", mapOf("progress" to progress))
    }

    override fun onFormattingModelStatus(status: Map<String, Any?>) {
      sendEvent("onFormattingModelStatus", status)
    }
  }

  private companion object {
    /** The JS event name is the iOS notification's name, on purpose. */
    const val READINESS_EVENT_NAME = "codictate.readiness.changed"
    const val DEFAULT_WARM_DURATION_SECONDS = 60
  }
}
