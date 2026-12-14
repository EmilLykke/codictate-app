package app.codictate.dictation.voiceinput

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationBlockedReason
import app.codictate.dictation.keyboard.KeyboardMotion
import app.codictate.dictation.keyboard.KeyboardPalette
import app.codictate.dictation.keyboard.SpeechModelNames

/**
 * Voice input for `RecognizerIntent.ACTION_RECOGNIZE_SPEECH`: what an app's or a keyboard's
 * mic button opens with `startActivityForResult` when it asks "any app" to recognize speech
 * (AnySoftKeyboard's intent trigger, apps' search fields). The Voice input panel as a sheet
 * over the caller: it records at once, the Dictate button stops, and the transcript returns
 * as the one entry of `EXTRA_RESULTS`. Back, a tap outside or the dismiss glyph cancel
 * (`RESULT_CANCELED`). Being an activity in the foreground, it may ask for the microphone
 * itself. The language is the Host's, not `EXTRA_LANGUAGE`.
 */
internal class VoiceInputActivity : Activity(), VoiceInputTurn.Client {
  private val host by lazy { CodictateHost.get(this) }
  private val main = Handler(Looper.getMainLooper())
  private lateinit var turn: VoiceInputTurn
  private lateinit var panel: VoiceInputView
  private var started = false
  private var askedForMicrophone = false
  private var state: VoiceInputViewState = VoiceInputViewState.Starting
    set(value) {
      field = value
      panel.apply(value)
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    turn = VoiceInputTurn(host, this).also { it.attach() }

    val palette = KeyboardPalette.of(this)
    panel = VoiceInputView(this, palette, roundedTop = true)
    panel.pill.levels = { turn.levels() }
    panel.pill.setOnClickListener { onPill() }
    panel.dismiss.setOnClickListener { cancelAndFinish() }
    panel.setSpeechModelName(SpeechModelNames.shortName(host.settings.preferredModel))
    panel.apply(state)

    val scrim = FrameLayout(this).apply {
      setBackgroundColor(SCRIM)
      setOnClickListener { cancelAndFinish() }
      addView(
        panel,
        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
      )
    }
    setContentView(scrim)
    scrim.alpha = 0f
    scrim.animate().alpha(1f).setDuration(KeyboardMotion.PANEL_IN_MS).setInterpolator(KeyboardMotion.strongEaseOut()).start()
    setResult(RESULT_CANCELED)
  }

  override fun onResume() {
    super.onResume()
    if (!started) {
      started = true
      Log.i(TAG, "Voice input turn requested by RECOGNIZE_SPEECH")
      startTurn()
    }
  }

  /** Leaving the sheet (home, another app) cancels, as Back does. */
  override fun onStop() {
    super.onStop()
    if (!isFinishing && !isChangingConfigurations) cancelAndFinish()
  }

  override fun onDestroy() {
    main.removeCallbacksAndMessages(null)
    turn.detach()
    super.onDestroy()
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    cancelAndFinish()
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != MICROPHONE_REQUEST) return
    host.readiness.publish()
    if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startTurn() else showFailure(micFailure())
  }

  private fun startTurn() {
    state = VoiceInputViewState.Starting
    if (turn.start()) panel.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
  }

  private fun onPill() {
    when (state) {
      VoiceInputViewState.Recording -> {
        panel.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
    if (text.isEmpty()) {
      showFailure(VoiceInputTurn.Failure.NoSpeech)
      return
    }
    Log.i(TAG, "RECOGNIZE_SPEECH result, length=${text.length}")
    setResult(
      RESULT_OK,
      Intent()
        .putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(text))
        .putExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES, floatArrayOf(1f)),
    )
    state = VoiceInputViewState.Delivered
    main.postDelayed({ finish() }, DELIVERED_VISIBLE_MS)
  }

  override fun onFailed(failure: VoiceInputTurn.Failure) {
    // The first time, ask for the microphone right here instead of sending the user away.
    if (failure.needsApp && !askedForMicrophone) {
      askedForMicrophone = true
      requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
      return
    }
    showFailure(failure)
  }

  /**
   * The error line stays until the user retries (the Dictate button) or leaves; the result
   * says why it ended if they leave.
   */
  private fun showFailure(failure: VoiceInputTurn.Failure) {
    Log.i(TAG, "RECOGNIZE_SPEECH failed: $failure")
    setResult(resultCode(failure))
    state = VoiceInputViewState.Error(failure.shortMessage(host), if (failure.needsApp) ::openApp else null)
  }

  private fun micFailure() = VoiceInputTurn.Failure.Blocked(host.readiness.current())

  /** Opens Codictate, which asks for the microphone. */
  private fun openApp() {
    val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    turn.cancel()
    startActivity(launch)
    finish()
  }

  private fun cancelAndFinish() {
    if (isFinishing) return
    if (turn.isActive) Log.i(TAG, "RECOGNIZE_SPEECH cancelled")
    turn.cancel()
    if (state !is VoiceInputViewState.Error) setResult(RESULT_CANCELED)
    finish()
  }

  private fun resultCode(failure: VoiceInputTurn.Failure): Int = when (failure) {
    VoiceInputTurn.Failure.NoSpeech -> RecognizerIntent.RESULT_NO_MATCH
    is VoiceInputTurn.Failure.Audio -> RecognizerIntent.RESULT_AUDIO_ERROR
    is VoiceInputTurn.Failure.Blocked ->
      if (failure.readiness.reason == DictationBlockedReason.MIC_PERMISSION_MISSING) RecognizerIntent.RESULT_AUDIO_ERROR
      else RecognizerIntent.RESULT_CLIENT_ERROR
    else -> RecognizerIntent.RESULT_CLIENT_ERROR
  }

  override fun finish() {
    super.finish()
    @Suppress("DEPRECATION")
    overridePendingTransition(0, 0)
  }

  private companion object {
    const val TAG = "CodictateVoiceInput"
    const val MICROPHONE_REQUEST = 1
    const val DELIVERED_VISIBLE_MS = 400L
    const val SCRIM = 0x66000000
  }
}
