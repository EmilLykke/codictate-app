package app.codictate.dictation.host

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.codictate.dictation.SpeechModel

/**
 * Resolves Dictation Readiness from (selected Speech Model, stored Transcription Language,
 * engine built for Android, weights on disk, download in flight, microphone permission) and
 * reports it when it changes. The port of `targets/codictateapp/DictationReadiness.swift`.
 *
 * Computed in the Host, never in React Native: keyboard dictation will run with no JS
 * involved. JS reads [current] and listens for [HostListener.onReadinessChange].
 */
class DictationReadiness internal constructor(
  private val context: Context,
  private val settings: HostSettings,
  private val models: ModelManager,
  private val events: HostEvents,
) {
  private val lock = Any()
  private var published: DictationReadinessState? = null

  /** The verdict for the current selection, from the stored settings. */
  fun current(): DictationReadinessState {
    val model = settings.preferredModel
    // The same resolution the engine applies, so the verdict describes the turn that
    // would actually run.
    val languageId = model.resolvedLanguageId(settings.transcriptionLanguageId)
    return resolve(model, languageId)
  }

  /** The Host's inputs to [DictationReadinessState.resolve], which decides the order. */
  fun resolve(model: SpeechModel, languageId: String): DictationReadinessState =
    DictationReadinessState.resolve(
      model = model,
      languageId = languageId,
      micPermissionDenied = !micPermissionGranted(),
      engineAvailable = EngineFactory.supports(model),
      downloadInProgress = models.isDownloading(model),
      modelIsReady = { models.isReady(model) },
    )

  /** Resolves, and if the answer changed, reports it. Returns the answer either way. Any thread. */
  fun publish(): DictationReadinessState {
    val state = current()
    val changed = synchronized(lock) {
      if (state == published) false else {
        published = state
        true
      }
    }
    if (changed) events.emit { it.onReadinessChange(state) }
    return state
  }

  /**
   * Android cannot tell "never asked" from "denied" without an Activity, so anything but
   * granted blocks. The Expo module's `start` asks first when it can, which stands in for
   * iOS's prompt on the recording path.
   */
  fun micPermissionGranted(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED
}
