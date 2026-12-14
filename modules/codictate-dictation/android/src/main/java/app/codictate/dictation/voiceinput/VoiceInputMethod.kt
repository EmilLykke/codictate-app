package app.codictate.dictation.voiceinput

import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.keyboard.KeyboardPalette
import app.codictate.dictation.keyboard.KeyboardText
import app.codictate.dictation.keyboard.SpeechModelNames

/**
 * Voice input from another keyboard's mic key: the Codictate keyboard's voice mode.
 *
 * Keyboards built on AOSP's LatinIME (HeliBoard, the AOSP keyboard), FlorisBoard,
 * Unexpected Keyboard and others hand their mic key to whichever enabled input method has a
 * subtype of mode `voice` (`InputMethodManager.getShortcutInputMethodsAndSubtypes` or their
 * own scan), switch to it, and get the text it commits. The Codictate keyboard declares one
 * (`res/xml/codictate_kb_method.xml`); when the system starts it with that subtype, the
 * service shows this panel instead of its keys. It records at once, the Dictate button stops,
 * the transcript is committed into the field, and the previous keyboard comes back. Cancelling
 * (the dismiss glyph, or the window hiding) discards the turn and goes back too.
 */
internal class VoiceInputMethod(
  private val service: InputMethodService,
  private val host: CodictateHost,
) : VoiceInputTurn.Client {
  private val main = Handler(Looper.getMainLooper())
  private val turn = VoiceInputTurn(host, this).also { it.attach() }
  private var view: VoiceInputView? = null
  private var state: VoiceInputViewState = VoiceInputViewState.Starting
    set(value) {
      field = value
      view?.apply(value)
    }
  /** Switched back to the previous keyboard; its own window hiding must not switch again. */
  private var leaving = false

  fun createView(): View {
    val panel = VoiceInputView(service, KeyboardPalette.of(service), roundedTop = false)
    panel.pill.levels = { turn.levels() }
    panel.pill.setOnClickListener { onPill() }
    panel.dismiss.setOnClickListener {
      Log.i(TAG, "Voice input cancelled")
      turn.cancel()
      returnToPreviousKeyboard()
    }
    panel.setSpeechModelName(SpeechModelNames.shortName(host.settings.preferredModel))
    view = panel
    panel.apply(state)
    return panel
  }

  /** The panel is shown for a field: a turn starts right away, as the mic key asked. */
  fun onStartInputView() {
    leaving = false
    view?.setSpeechModelName(SpeechModelNames.shortName(host.settings.preferredModel))
    if (turn.isActive) return
    startTurn()
  }

  /**
   * The window hid (back, or the field lost focus): the turn is discarded and the previous
   * keyboard comes back, so the next field does not open in voice mode.
   */
  fun onWindowHidden() {
    if (turn.isActive) Log.i(TAG, "Voice input hidden mid-turn; turn discarded")
    turn.cancel()
    main.removeCallbacksAndMessages(null)
    returnToPreviousKeyboard()
  }

  fun destroy() {
    main.removeCallbacksAndMessages(null)
    turn.detach()
    view = null
  }

  private fun startTurn() {
    state = VoiceInputViewState.Starting
    if (turn.start()) {
      Log.i(TAG, "Voice input turn started from the keyboard voice subtype")
      haptic()
    }
  }

  private fun onPill() {
    when (state) {
      VoiceInputViewState.Recording -> {
        haptic()
        turn.stop()
        state = VoiceInputViewState.Processing
      }
      is VoiceInputViewState.Error -> startTurn()
      else -> Unit
    }
  }

  override fun onRecording() {
    state = VoiceInputViewState.Recording
  }

  override fun onProcessing() {
    if (state != VoiceInputViewState.Processing) state = VoiceInputViewState.Processing
  }

  override fun onText(text: String) {
    if (text.isNotEmpty()) {
      val connection = service.currentInputConnection
      if (connection == null) {
        Log.w(TAG, "No field to insert the transcript into")
      } else {
        val before = connection.getTextBeforeCursor(1, 0) ?: ""
        connection.commitText(KeyboardText.spacedForInsertion(text, before), 1)
        Log.i(TAG, "Voice input committed ${text.length} chars")
      }
    }
    state = VoiceInputViewState.Delivered
    main.postDelayed({ returnToPreviousKeyboard() }, DELIVERED_VISIBLE_MS)
  }

  override fun onFailed(failure: VoiceInputTurn.Failure) {
    Log.i(TAG, "Voice input failed: $failure")
    state = VoiceInputViewState.Error(
      failure.shortMessage(host),
      if (failure.needsApp) ::openApp else null,
    )
  }

  /** Opens Codictate, which asks for the microphone. */
  private fun openApp() {
    val launch = service.packageManager.getLaunchIntentForPackage(service.packageName) ?: return
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    returnToPreviousKeyboard()
    service.startActivity(launch)
  }

  /**
   * Back to the keyboard whose mic key opened this. With none to go back to, the Codictate
   * keyboard's own keys.
   */
  private fun returnToPreviousKeyboard() {
    main.removeCallbacksAndMessages(null)
    if (leaving) return
    leaving = true
    val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      service.switchToPreviousInputMethod()
    } else {
      val token = service.window?.window?.attributes?.token
      @Suppress("DEPRECATION")
      val back = token != null && service.getSystemService(InputMethodManager::class.java)?.switchToLastInputMethod(token) == true
      back
    }
    if (switched) return
    val keyboardSubtype = keyboardSubtype()
    val id = service.getSystemService(InputMethodManager::class.java)
      ?.enabledInputMethodList?.firstOrNull { it.packageName == service.packageName }?.id
    if (keyboardSubtype != null && id != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      service.switchInputMethod(id, keyboardSubtype)
    }
  }

  private fun keyboardSubtype(): InputMethodSubtype? {
    val manager = service.getSystemService(InputMethodManager::class.java) ?: return null
    val info = manager.enabledInputMethodList.firstOrNull { it.packageName == service.packageName } ?: return null
    return (0 until info.subtypeCount).map { info.getSubtypeAt(it) }.firstOrNull { it.mode == MODE_KEYBOARD }
  }

  private fun haptic() {
    view?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
  }

  companion object {
    private const val TAG = "CodictateVoiceInput"
    private const val DELIVERED_VISIBLE_MS = 500L
    private const val MODE_KEYBOARD = "keyboard"
    /** `InputMethodManager`'s private SUBTYPE_MODE_VOICE, which every keyboard hardcodes too. */
    private const val MODE_VOICE = "voice"

    /** Whether the Codictate keyboard is running as Voice input right now. */
    fun isVoiceSubtype(service: InputMethodService): Boolean =
      service.getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype?.mode == MODE_VOICE
  }
}
