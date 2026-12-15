package app.codictate.dictation.keyboard

import android.content.Intent
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import app.codictate.dictation.R
import app.codictate.dictation.SpeechModel
import app.codictate.dictation.host.CodictateHost
import app.codictate.dictation.host.DictationBlockedReason
import app.codictate.dictation.host.DictationPhase
import app.codictate.dictation.host.DictationReadinessState
import app.codictate.dictation.host.DictationSource
import app.codictate.dictation.host.EngineFactory
import app.codictate.dictation.host.HostListener
import app.codictate.dictation.voiceinput.VoiceInputMethod

/**
 * The Codictate keyboard (ADR-0005): an input method inside the Host's process. A Dictation
 * turn from the Dictate button records and transcribes right here, through the Host's
 * [app.codictate.dictation.host.HostRecorder] with source `keyboard`, and its transcript is
 * committed at the cursor. There is one path: no Warm, Cold or In-keyboard split, no
 * Dictation AU and no shared folder, because the keyboard, the app and the Host are one
 * process reading the same settings and files.
 *
 * It types like the iOS keyboard (`KeyboardViewController.swift`): auto-capitalization from
 * the field's own setting, double space for ". ", a return key that honors the field's
 * editor action, and no autocorrect.
 */
class CodictateKeyboardService : InputMethodService() {
  private val host by lazy { CodictateHost.get(this) }
  private val main = Handler(Looper.getMainLooper())
  private var keyboard: CodictateKeyboardView? = null

  /**
   * Voice input: started with its `voice` subtype (another keyboard's mic key), the service
   * shows [VoiceInputMethod]'s panel instead of the keys.
   */
  private var voiceInput: VoiceInputMethod? = null
  private var inVoiceMode = false

  private var viewState: KeyboardViewState = KeyboardViewState.Idle
    set(value) {
      field = value
      keyboard?.apply(value)
      scheduleReturnToIdle(value)
    }
  private var stateGeneration = 0

  /** This keyboard started the Host's current turn and still owes its outcome. */
  private var ownsTurn = false

  /** The space key's last insert, for double space to ". ". */
  private var lastSpaceAt = 0L
  /** The cursor as the field last reported it, moved ahead by our own edits since. */
  private var cursor = -1
  /** Where our recent edits leave the cursor; a move anywhere else ends a double space. */
  private val expectedCursors = ArrayDeque<Int>()

  private val listener = object : HostListener {
    override fun onDictationStateChange(phase: String, error: String?, source: String?) {
      if (source != DictationSource.KEYBOARD || !ownsTurn) return
      when (phase) {
        DictationPhase.RECORDING.id -> viewState = KeyboardViewState.Recording
        DictationPhase.STOP_REQUESTED.id, DictationPhase.PROCESSING.id ->
          if (viewState != KeyboardViewState.Processing) viewState = KeyboardViewState.Processing
        DictationPhase.IDLE.id -> {
          // Cancelled, or a turn that ended with no words.
          ownsTurn = false
          if (viewState == KeyboardViewState.Recording || viewState == KeyboardViewState.Processing) {
            viewState = KeyboardViewState.Idle
          }
        }
      }
    }

    override fun onTranscript(transcript: String, source: String) {
      if (source != DictationSource.KEYBOARD) return
      if (transcript.isNotEmpty()) insertDictation(transcript)
      // A turn delivered while a newer one already records: the newer one owns the button.
      if (viewState == KeyboardViewState.Recording) return
      ownsTurn = false
      host.recorder.acknowledge(DictationSource.KEYBOARD)
      viewState = if (transcript.isNotEmpty()) KeyboardViewState.Delivered else KeyboardViewState.Idle
    }

    override fun onDictationFailed(message: String, source: String?) {
      if (source != DictationSource.KEYBOARD || !ownsTurn) return
      ownsTurn = false
      host.recorder.acknowledge(DictationSource.KEYBOARD)
      // No speech is not an error worth a line: back to Dictate, as on iOS.
      viewState = if (message.contains("no speech", ignoreCase = true)) {
        KeyboardViewState.Idle
      } else {
        KeyboardViewState.Error(shortFailure(message))
      }
    }

    override fun onPreferredModelChange(model: SpeechModel) = refreshChip(animated = true)

    override fun onReadinessChange(readiness: DictationReadinessState) = refreshChip(animated = true)
  }

  /** The keys' and the strip's callbacks; the service's members stay private to it. */
  private val keyListener = object : KeysView.Listener {
    override fun onCharacter(text: String) = this@CodictateKeyboardService.onCharacter(text)
    override fun onSpace() = this@CodictateKeyboardService.onSpace()
    override fun onReturn() = this@CodictateKeyboardService.onReturn()
    override fun onDelete() = this@CodictateKeyboardService.onDelete()
    override fun onDeleteWord() = this@CodictateKeyboardService.onDeleteWord()
    override fun onSwitchInputMethod() = this@CodictateKeyboardService.onSwitchInputMethod()
    override fun onShowInputMethodPicker() = this@CodictateKeyboardService.onShowInputMethodPicker()
    override fun onKeyDown(kind: KeysView.KeyKind) = this@CodictateKeyboardService.onKeyDown(kind)
    override fun onPreview(key: RectF?, text: String?) = this@CodictateKeyboardService.onPreview(key, text)
  }

  private val viewDelegate = object : CodictateKeyboardView.Delegate {
    override fun onDictate() = this@CodictateKeyboardService.onDictate()
    override fun onDismiss() = this@CodictateKeyboardService.onDismiss()
    override fun panelContent() = this@CodictateKeyboardService.panelContent()
    override fun onSelectSpeechModel(model: SpeechModel) = this@CodictateKeyboardService.onSelectSpeechModel(model)
    override fun onToggleFormatting(isOn: Boolean) = this@CodictateKeyboardService.onToggleFormatting(isOn)
    override fun onPanelTouchDown() = this@CodictateKeyboardService.onPanelTouchDown()
  }

  /** A Quick Settings tile turn's text goes into this field while the keys show, as on iOS. */
  private val intentTextReceiver: (String) -> Boolean = { text ->
    if (!inVoiceMode && isInputViewShown && currentInputConnection != null) {
      insertDictation(text)
      true
    } else {
      false
    }
  }

  override fun onCreate() {
    super.onCreate()
    host.events.addListener(listener)
    host.recorder.intentTextReceiver = intentTextReceiver
  }

  override fun onDestroy() {
    host.events.removeListener(listener)
    if (host.recorder.intentTextReceiver === intentTextReceiver) host.recorder.intentTextReceiver = null
    voiceInput?.destroy()
    voiceInput = null
    cancelOwnTurn()
    main.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  /** Rebuilt on every configuration change, so the palette follows the system's dark mode. */
  override fun onCreateInputView(): View {
    inVoiceMode = VoiceInputMethod.isVoiceSubtype(this)
    if (inVoiceMode) {
      keyboard = null
      val voice = voiceInput ?: VoiceInputMethod(this, host).also { voiceInput = it }
      return voice.createView()
    }
    val view = CodictateKeyboardView(this, KeyboardPalette.of(this), keyListener)
    view.delegate = viewDelegate
    view.pill.levels = { host.recorder.inputLevels() }
    keyboard = view
    view.apply(viewState)
    refreshChip(animated = false)
    return view
  }

  override fun onEvaluateFullscreenMode(): Boolean = false

  override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
    super.onStartInputView(info, restarting)
    if (VoiceInputMethod.isVoiceSubtype(this) != inVoiceMode) setInputView(onCreateInputView())
    if (inVoiceMode) {
      voiceInput?.onStartInputView()
      return
    }
    val view = keyboard ?: return
    if (!restarting) {
      view.keys.page = when (info.inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME ->
          KeysView.Page.NUMBERS
        else -> KeysView.Page.LETTERS
      }
    }
    view.keys.showsInputMethodKey = shouldOfferSwitchingToNextInputMethod()
    view.keys.setReturnIcon(returnIcon(info))
    lastSpaceAt = 0
    cursor = info.initialSelStart
    expectedCursors.clear()
    refreshChip(animated = false)
    refreshAutoShift()
  }

  /** Another field, or the keyboard going away. A turn goes on into the next field. */
  override fun onFinishInputView(finishingInput: Boolean) {
    super.onFinishInputView(finishingInput)
    keyboard?.closeModelPanel(animated = false)
    keyboard?.keys?.releaseAll()
    keyboard?.showPreview(null, null)
  }

  /**
   * The microphone never outlives the keyboard: hidden mid-turn, the turn is discarded,
   * recording or transcribing, as iOS discards an In-keyboard turn cut short.
   */
  override fun onWindowHidden() {
    super.onWindowHidden()
    if (inVoiceMode) voiceInput?.onWindowHidden() else cancelOwnTurn()
  }

  /** Between the keys and Voice input while shown (the system switched the subtype). */
  override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
    super.onCurrentInputMethodSubtypeChanged(newSubtype)
    if (VoiceInputMethod.isVoiceSubtype(this) != inVoiceMode) {
      setInputView(onCreateInputView())
      if (inVoiceMode && isInputViewShown) voiceInput?.onStartInputView()
    }
  }

  override fun onUpdateSelection(
    oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
    candidatesStart: Int, candidatesEnd: Int,
  ) {
    super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    if (newSelEnd != newSelStart || newSelStart !in expectedCursors) lastSpaceAt = 0
    if (newSelStart in expectedCursors) {
      while (expectedCursors.isNotEmpty() && expectedCursors.removeFirst() != newSelStart) Unit
    } else {
      expectedCursors.clear()
      cursor = newSelStart
    }
    if (expectedCursors.isEmpty()) cursor = newSelStart
    refreshAutoShift()
  }

  private fun cancelOwnTurn() {
    if (!ownsTurn) return
    ownsTurn = false
    host.recorder.cancel()
    Log.i(TAG, "Keyboard hidden mid-turn; turn discarded")
    viewState = KeyboardViewState.Idle
  }

  // MARK: Dictate

  private fun onDictate() {
    val snapshot = host.recorder.snapshot()
    when (snapshot.phase) {
      DictationPhase.START, DictationPhase.RECORDING -> {
        if (snapshot.source != DictationSource.KEYBOARD) {
          viewState = KeyboardViewState.Error("Codictate is already recording")
          return
        }
        haptic(HapticFeedbackConstants.KEYBOARD_TAP)
        ownsTurn = true
        host.recorder.stop()
        // The stop shows at once; the Host's phase follows.
        viewState = KeyboardViewState.Processing
      }
      DictationPhase.STOP_REQUESTED, DictationPhase.PROCESSING ->
        if (ownsTurn) viewState = KeyboardViewState.Processing else startTurn()
      DictationPhase.IDLE, DictationPhase.READY, DictationPhase.FAILED -> startTurn()
    }
  }

  private fun startTurn() {
    // Dictation Readiness gates the turn before anything records; blocked means blocked.
    val readiness = host.readiness.publish()
    if (readiness.blocked) {
      viewState = blockedState(readiness)
      return
    }
    haptic(HapticFeedbackConstants.KEYBOARD_TAP)
    ownsTurn = true
    host.recorder.start(DictationSource.KEYBOARD)
    viewState = KeyboardViewState.Recording
  }

  /** One short line per reason; the app's own messages are too long for the strip. */
  private fun blockedState(readiness: DictationReadinessState): KeyboardViewState {
    val model = host.settings.preferredModel
    val name = SpeechModelNames.shortName(model)
    return when (readiness.reason) {
      DictationBlockedReason.MIC_PERMISSION_MISSING ->
        KeyboardViewState.Error("Allow the microphone in Codictate", ::openApp)
      DictationBlockedReason.LANGUAGE_UNSUPPORTED_BY_MODEL -> KeyboardViewState.Error(
        "$name is not for ${SpeechModelNames.languageName(host.settings.transcriptionLanguageId)}",
      )
      DictationBlockedReason.DOWNLOAD_IN_PROGRESS -> KeyboardViewState.Error("$name is still downloading")
      DictationBlockedReason.WEIGHTS_MISSING -> KeyboardViewState.Error(
        if (EngineFactory.supports(model)) "$name is not downloaded" else "$name is not on Android yet",
      )
      null -> KeyboardViewState.Error(readiness.message ?: "Dictation cannot start right now")
    }
  }

  private fun shortFailure(message: String): String = when {
    message.startsWith("Transcription failed") -> "Transcription failed"
    else -> message.trimEnd('.')
  }

  /** Opens Codictate, which asks for the microphone. */
  private fun openApp() {
    val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    requestHideSelf(0)
    startActivity(launch)
  }

  /** A delivered transcript's checkmark lasts about a second; an error line about three. */
  private fun scheduleReturnToIdle(state: KeyboardViewState) {
    stateGeneration += 1
    val generation = stateGeneration
    val delay = when (state) {
      KeyboardViewState.Delivered -> DELIVERED_VISIBLE_MS
      is KeyboardViewState.Error -> CodictateKeyboardView.ERROR_VISIBLE_MS
      else -> return
    }
    main.postDelayed({ if (stateGeneration == generation) viewState = KeyboardViewState.Idle }, delay)
  }

  /**
   * Commits a transcript at the cursor with one space before it when it would otherwise run
   * into the text before it.
   */
  private fun insertDictation(text: String) {
    val connection = currentInputConnection ?: return
    val before = connection.getTextBeforeCursor(1, 0) ?: ""
    commit(KeyboardText.spacedForInsertion(text, before))
    refreshAutoShift()
  }

  // MARK: Model panel

  private fun panelContent(): SpeechModelPanelContent {
    val current = host.settings.preferredModel
    val languageId = host.settings.transcriptionLanguageId
    val options = SpeechModelNames.panelOrder
      .filter { EngineFactory.supports(it) && host.profile.offers(it) && host.models.isReady(it) }
      .map { model ->
        val accepts = model.accepts(languageId)
        SpeechModelOption(
          model = model,
          name = SpeechModelNames.shortName(model),
          hint = if (accepts) SpeechModelNames.hint(model) else "Not for ${SpeechModelNames.languageName(languageId)}",
          isAvailable = accepts,
          isCurrent = model == current,
        )
      }
    return SpeechModelPanelContent(options, formattingSwitchState())
  }

  /**
   * S1-mini's switch, shown only once S1-mini is downloaded (the Host verified its file) and
   * never where the Memory Tier hides it.
   */
  private fun formattingSwitchState(): Boolean? =
    if (host.profile.offersFormatting && host.formatting.modelIsReady) host.settings.formattingModel == "s1-mini" else null

  /** Selects the Speech Model exactly as the app does, and loads it for the next tap. */
  private fun onSelectSpeechModel(model: SpeechModel) {
    if (ownsTurn) return
    val previous = host.settings.preferredModel
    if (model == previous) return
    host.selectSpeechModel(model, announce = true)
    haptic(HapticFeedbackConstants.CLOCK_TICK)
    keyboard?.setSpeechModelName(SpeechModelNames.shortName(model), animated = true)
    Log.i(TAG, "Speech Model switched in the keyboard: ${previous.id} -> ${model.id}")
    host.router.warmUpForRecording(model)
  }

  private fun onToggleFormatting(isOn: Boolean) {
    host.setFormattingModel(if (isOn) "s1-mini" else "off")
    haptic(HapticFeedbackConstants.CLOCK_TICK)
  }

  private fun onPanelTouchDown() = keyFeedback(KeysView.KeyKind.CHARACTER)

  private fun onDismiss() {
    requestHideSelf(0)
  }

  private fun refreshChip(animated: Boolean) {
    keyboard?.setSpeechModelName(SpeechModelNames.shortName(host.settings.preferredModel), animated)
  }

  // MARK: Keys

  private fun onCharacter(text: String) {
    commit(text)
    lastSpaceAt = 0
    refreshAutoShift()
  }

  private fun onSpace() {
    val connection = currentInputConnection ?: return
    val now = SystemClock.uptimeMillis()
    val before = connection.getTextBeforeCursor(2, 0) ?: ""
    if (lastSpaceAt != 0L && now - lastSpaceAt < DOUBLE_SPACE_WINDOW_MS && KeyboardText.endsWithWordAndSpace(before)) {
      // Double space ends the sentence, as on the system keyboard.
      connection.beginBatchEdit()
      connection.deleteSurroundingText(1, 0)
      commit(". ", cursorShift = -1)
      connection.endBatchEdit()
      lastSpaceAt = 0
    } else {
      commit(" ")
      lastSpaceAt = now
    }
    refreshAutoShift()
  }

  /** The field's editor action (search, send, go...) or a new line, as `sendKeyChar` decides. */
  private fun onReturn() {
    lastSpaceAt = 0
    sendKeyChar('\n')
    refreshAutoShift()
  }

  private fun onDelete() {
    val connection = currentInputConnection ?: return
    lastSpaceAt = 0
    val selected = connection.getSelectedText(0)
    when {
      !selected.isNullOrEmpty() -> connection.commitText("", 1)
      // Nothing before the cursor: the key event, which fields with chips or custom
      // handling listen for.
      connection.getTextBeforeCursor(1, 0).isNullOrEmpty() -> sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
      else -> connection.deleteSurroundingTextInCodePoints(1, 0)
    }
    refreshAutoShift()
  }

  private fun onDeleteWord() {
    val connection = currentInputConnection ?: return
    lastSpaceAt = 0
    val before = connection.getTextBeforeCursor(WORD_CONTEXT, 0) ?: ""
    if (before.isEmpty()) {
      sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    } else {
      connection.deleteSurroundingText(KeyboardText.wordDeleteLength(before), 0)
    }
    refreshAutoShift()
  }

  private fun onSwitchInputMethod() {
    if (!switchToNextInputMethod(false)) showPicker()
  }

  private fun onShowInputMethodPicker() {
    haptic(HapticFeedbackConstants.LONG_PRESS)
    showPicker()
  }

  private fun showPicker() {
    getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
  }

  private fun onKeyDown(kind: KeysView.KeyKind) = keyFeedback(kind)

  private fun onPreview(key: RectF?, text: String?) {
    keyboard?.showPreview(key, text)
  }

  private fun commit(text: String, cursorShift: Int = 0) {
    val connection = currentInputConnection ?: return
    connection.commitText(text, 1)
    // Where the edit leaves the cursor, so onUpdateSelection can tell it from a tap elsewhere.
    if (cursor >= 0) {
      cursor += text.length + cursorShift
      expectedCursors.addLast(cursor)
      while (expectedCursors.size > MAX_PENDING_EDITS) expectedCursors.removeFirst()
    }
  }

  /** Shift turns on where the field's own capitalization setting asks for a capital. */
  private fun refreshAutoShift() {
    val view = keyboard ?: return
    val info = currentInputEditorInfo ?: return
    val connection = currentInputConnection ?: return
    val isText = (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
    view.keys.setAutoShift(isText && connection.getCursorCapsMode(info.inputType) != 0)
  }

  private fun returnIcon(info: EditorInfo): Int {
    if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return R.drawable.codictate_kb_return
    return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
      EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> R.drawable.codictate_kb_arrow_forward
      EditorInfo.IME_ACTION_SEARCH -> R.drawable.codictate_kb_search
      EditorInfo.IME_ACTION_SEND -> R.drawable.codictate_kb_send
      EditorInfo.IME_ACTION_DONE -> R.drawable.codictate_kb_check
      EditorInfo.IME_ACTION_PREVIOUS -> R.drawable.codictate_kb_arrow_back
      else -> R.drawable.codictate_kb_return
    }
  }

  // MARK: Feedback

  /** Key clicks and vibration, each only when the system's touch sound and touch feedback settings allow it. */
  private fun keyFeedback(kind: KeysView.KeyKind) {
    haptic(HapticFeedbackConstants.KEYBOARD_TAP)
    val effect = when (kind) {
      KeysView.KeyKind.DELETE -> AudioManager.FX_KEYPRESS_DELETE
      KeysView.KeyKind.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
      KeysView.KeyKind.RETURN -> AudioManager.FX_KEYPRESS_RETURN
      else -> AudioManager.FX_KEYPRESS_STANDARD
    }
    getSystemService(AudioManager::class.java)?.playSoundEffect(effect)
  }

  private fun haptic(constant: Int) {
    keyboard?.performHapticFeedback(constant)
  }

  private companion object {
    const val TAG = "CodictateKeyboard"
    const val DELIVERED_VISIBLE_MS = 1_200L
    const val DOUBLE_SPACE_WINDOW_MS = 600L
    const val WORD_CONTEXT = 64
    const val MAX_PENDING_EDITS = 8
  }
}
