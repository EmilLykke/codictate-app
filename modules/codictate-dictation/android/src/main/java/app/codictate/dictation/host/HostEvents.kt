package app.codictate.dictation.host

import android.os.Handler
import android.os.Looper
import app.codictate.dictation.SpeechModel
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the Host reports, the Android counterpart of the NotificationCenter names the iOS
 * Host posts (`codictate.dictation.*`, `codictate.model.*`, `codictate.readiness.changed`).
 * Every callback arrives on the main thread. The Expo module turns them into JS events; the
 * keyboard listens to the same ones.
 */
interface HostListener {
  /**
   * `phase` is one of [DictationPhase]'s ids; `source` is the turn's ([DictationSource]), so
   * each entry point follows only its own turns.
   */
  fun onDictationStateChange(phase: String, error: String?, source: String?) {}

  /** A Dictation turn produced text. `source` is the turn's (`host`, `keyboard`, `intent`). */
  fun onTranscript(transcript: String, source: String) {}

  fun onDictationFailed(message: String, source: String?) {}

  fun onModelProgress(model: SpeechModel, progress: Double) {}

  /** A Speech Model download finished or failed, whoever started it. */
  fun onModelDownloadEnded(model: SpeechModel) {}

  fun onReadinessChange(readiness: DictationReadinessState) {}

  /** The Speech Model changed outside JS (the keyboard's model panel). */
  fun onPreferredModelChange(model: SpeechModel) {}

  fun onFormattingSettingsChange(formattingModel: String) {}
}

class HostEvents internal constructor() {
  private val listeners = CopyOnWriteArrayList<HostListener>()
  private val main = Handler(Looper.getMainLooper())

  fun addListener(listener: HostListener) {
    listeners.addIfAbsent(listener)
  }

  fun removeListener(listener: HostListener) {
    listeners.remove(listener)
  }

  internal fun emit(event: (HostListener) -> Unit) {
    val deliver = { listeners.forEach(event) }
    if (Looper.myLooper() == Looper.getMainLooper()) deliver() else main.post(deliver)
  }
}
