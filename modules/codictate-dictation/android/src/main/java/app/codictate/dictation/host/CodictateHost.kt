package app.codictate.dictation.host

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.engine.formatting.S1Mini
import app.codictate.dictation.tile.DictationTile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The Host: this app's process, which owns every Speech Model download, Dictation
 * Readiness and every Dictation turn (ADR-0005: on Android the keyboard runs here too). One
 * instance per process, tied to the application context and usable without React Native:
 * the Expo module is a thin adapter over it, and the keyboard service will call it directly.
 *
 * - [settings]: the shared settings, single writer.
 * - [profile]: the phone's Memory Tier and measured speed: what it offers and how fast it runs.
 * - [models]: Speech Model files and the one downloader.
 * - [readiness]: Dictation Readiness, computed here.
 * - [formatting]: S1-mini, the Formatting Model (download, loading, the format step).
 * - [router]: the loaded engines, one transcription at a time.
 * - [recorder]: Dictation turns (record, transcribe, deliver).
 * - [events]: what all of them report, on the main thread.
 */
class CodictateHost private constructor(context: Context) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  val events = HostEvents()
  private val memoryTier = MemoryTier.read(context)
  val settings = HostSettings(context, memoryTier)
  val profile = PhoneProfile.read(memoryTier, settings)
  val models = ModelManager(context, settings, events, scope)
  val readiness = DictationReadiness(context, settings, models, events)
  val formatting = FormattingManager(context, settings, models, profile, scope)
  val router = TranscriptionRouter(models, formatting, profile, scope)
  val recorder = HostRecorder(context, settings, readiness, router, events, scope)

  init {
    models.onInstallStateChange = { readiness.publish() }
    // Follow every turn, whoever starts it: the recording notification and the Quick Settings tile.
    RecordingNotification.install(context, events)
    DictationTile.install(context, events)
    observeProcess(context)
    readiness.publish()
    scope.launch { models.removeRetiredWeights() }
  }

  // MARK: Settings that change Dictation Readiness

  /**
   * Selects the Speech Model. [announce] reports it as `onPreferredModelChange`, for writers
   * other than JS (the keyboard's model switcher); JS's own write is not echoed back, as on iOS.
   */
  fun selectSpeechModel(model: SpeechModel, announce: Boolean = false) {
    settings.preferredModel = model
    readiness.publish()
    if (announce) events.emit { it.onPreferredModelChange(model) }
  }

  fun selectTranscriptionLanguage(id: String) {
    settings.transcriptionLanguageId = id
    readiness.publish()
  }

  /** Formatting settings. Turning S1-mini off frees it, as on iOS. */
  fun setFormattingModel(value: String) {
    settings.formattingModel = value
    formatting.onSettingsChanged()
    announceFormattingSettings()
  }

  fun setFormattingStyle(value: String) {
    settings.formattingStyle = value
    announceFormattingSettings()
  }

  fun setFormattingContext(value: String) {
    settings.formattingContext = value
    announceFormattingSettings()
  }

  /** Deletes S1-mini and turns formatting off if it was on. */
  fun deleteFormattingModel() {
    formatting.deleteModel()
    if (settings.formattingModel == S1Mini.MODEL_S1_MINI) settings.formattingModel = S1Mini.MODEL_OFF
    announceFormattingSettings()
  }

  private fun announceFormattingSettings() {
    val model = settings.formattingModel
    events.emit { it.onFormattingSettingsChange(model) }
  }

  // MARK: Speech Models

  /** Releases the engine holding the Speech Model, then deletes its files. */
  fun deleteModel(model: SpeechModel) {
    router.release(model)
    models.delete(model)
  }

  /**
   * Re-reads Dictation Readiness whenever an Activity resumes (the microphone permission can
   * change in Settings, or in the system dialog, while the app is away), and frees the
   * engines iOS frees on a memory warning.
   */
  private fun observeProcess(context: Context) {
    val application = context.applicationContext as? Application ?: return
    application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
      override fun onActivityResumed(activity: Activity) {
        readiness.publish()
      }

      override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
      override fun onActivityStarted(activity: Activity) {}
      override fun onActivityPaused(activity: Activity) {}
      override fun onActivityStopped(activity: Activity) {}
      override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
      override fun onActivityDestroyed(activity: Activity) {}
    })
    application.registerComponentCallbacks(object : ComponentCallbacks2 {
      /** Memory pressure, not UI_HIDDEN: hiding the app's UI alone frees nothing. */
      @Suppress("DEPRECATION")
      override fun onTrimMemory(level: Int) {
        val pressure = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
          level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (pressure) router.releaseUnderMemoryPressure()
      }

      override fun onConfigurationChanged(newConfig: Configuration) {}

      @Deprecated("Deprecated in Java")
      override fun onLowMemory() {
        router.releaseUnderMemoryPressure()
      }
    })
  }

  companion object {
    @Volatile private var instance: CodictateHost? = null

    /** The process's Host, created on first use from the application context. */
    fun get(context: Context): CodictateHost =
      instance ?: synchronized(this) {
        instance ?: CodictateHost(context.applicationContext).also { instance = it }
      }
  }
}
