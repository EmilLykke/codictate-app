package app.codictate.dictation.keyboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.codictate.dictation.SpeechModel

/** What the keyboard shows for its Dictation turn. */
internal sealed class KeyboardViewState {
  data object Idle : KeyboardViewState()
  data object Recording : KeyboardViewState()
  data object Processing : KeyboardViewState()
  /** A transcript was just inserted: a checkmark on the idle capsule. */
  data object Delivered : KeyboardViewState()
  /** One short line in the strip; [action] makes the line a button (open Codictate). */
  data class Error(val message: String, val action: (() -> Unit)? = null) : KeyboardViewState()
}

/**
 * The Codictate keyboard's input view, the Android `DictationKeyboardView`: a quiet 44 dp
 * strip (the dismiss glyph and the Keyboard model panel's chip at the left, the Dictate
 * button at the right, an error line between them only when there is one) over the key area,
 * which the model panel replaces at the same height. Each strip control answers across the
 * strip's full height, out to the keyboard's edge beside it; where two want the same points
 * they split them at the middle. An empty strip point just above the keys goes to the
 * nearest top-row key.
 */
@SuppressLint("ViewConstructor")
internal class CodictateKeyboardView(
  context: Context,
  val palette: KeyboardPalette,
  keyListener: KeysView.Listener,
) : ViewGroup(context) {
  interface Delegate {
    fun onDictate()
    fun onDismiss()
    /** The model panel is opening: what it lists now. */
    fun panelContent(): SpeechModelPanelContent
    /** A Speech Model tile was picked (the current one included); the panel has closed. */
    fun onSelectSpeechModel(model: SpeechModel)
    fun onToggleFormatting(isOn: Boolean)
    fun onPanelTouchDown()
  }

  var delegate: Delegate? = null

  val keys = KeysView(context, palette).apply { listener = keyListener }
  private val panel = ModelPanelView(context, palette)
  private val dismiss = DismissView(context, palette)
  private val chip = ModelChipView(context, palette)
  val pill = DictatePillView(context, palette)
  private val errorLabel = TextView(context)
  private val preview = KeyPreviewView(context, palette)

  private val stripHeight = context.dp(STRIP_DP)
  private val keysHeight = context.dp(KeysView.heightDp(STRIP_GAP_DP))
  private var bottomInset = 0
  private val main = Handler(Looper.getMainLooper())

  var isModelPanelOpen = false
    private set
  private var state: KeyboardViewState = KeyboardViewState.Idle
  private var errorGeneration = 0
  private var errorAction: (() -> Unit)? = null

  init {
    setBackgroundColor(palette.board)
    clipChildren = false
    keys.topOffset = context.dp(STRIP_KEY_SNAP_DP + STRIP_GAP_DP)

    panel.visibility = INVISIBLE
    panel.alpha = 0f
    panel.onSelect = { model ->
      closeModelPanel(animated = true)
      delegate?.onSelectSpeechModel(model)
    }
    panel.onFormattingChange = { isOn -> delegate?.onToggleFormatting(isOn) }
    panel.onTouchDown = { delegate?.onPanelTouchDown() }

    dismiss.setOnClickListener {
      // While the model panel is open, the dismiss glyph closes it instead.
      if (isModelPanelOpen) closeModelPanel(animated = true) else delegate?.onDismiss()
    }
    chip.setOnClickListener {
      if (isModelPanelOpen) closeModelPanel(animated = true) else openModelPanel()
    }
    chip.visibility = INVISIBLE
    pill.setOnClickListener { delegate?.onDictate() }

    errorLabel.setTextColor(palette.error)
    errorLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    errorLabel.typeface = keyboardTypeface(400)
    errorLabel.gravity = Gravity.CENTER
    errorLabel.maxLines = 1
    errorLabel.isSingleLine = true
    errorLabel.ellipsize = TextUtils.TruncateAt.END
    errorLabel.alpha = 0f
    errorLabel.isClickable = false
    errorLabel.setOnClickListener { errorAction?.invoke() }
    errorLabel.isClickable = false

    preview.isClickable = false
    preview.isFocusable = false

    // Z order: the keys at the bottom, so the strip's controls take their own points first.
    addView(keys)
    addView(panel)
    addView(dismiss)
    addView(chip)
    addView(pill)
    addView(errorLabel)
    addView(preview)

    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
      val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
      if (bottom != bottomInset) {
        bottomInset = bottom
        requestLayout()
      }
      insets
    }
  }

  /** The callout for a pressed character key, in [keys]' coordinates. */
  fun showPreview(keyRect: RectF?, text: String?) {
    if (keyRect == null || text == null) {
      preview.hide()
      return
    }
    val rect = RectF(keyRect).apply { offset(keys.left.toFloat(), keys.top.toFloat()) }
    preview.show(rect, text, width)
  }

  // MARK: Layout

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val width = MeasureSpec.getSize(widthMeasureSpec)
    val height = (stripHeight + keysHeight).toInt() + bottomInset
    for (index in 0 until childCount) {
      getChildAt(index).measure(
        MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
        MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST),
      )
    }
    setMeasuredDimension(width, height)
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val width = r - l
    val strip = stripHeight.toInt()
    val snap = context.dp(STRIP_KEY_SNAP_DP).toInt()
    val keysBottom = (stripHeight + keysHeight).toInt()
    keys.layout(0, strip - snap, width, keysBottom)
    panel.layout(0, strip, width, keysBottom)
    preview.layout(0, 0, width, keysBottom)

    // The visuals: dismiss glyph, chip text, Dictate capsule.
    val sideInset = context.dp(KeysView.SIDE_INSET_DP)
    val glyphRight = sideInset + context.dp(44f)
    val capsuleLeft = width - context.dp(8f) - context.dp(60f)
    val chipStart = glyphRight + context.dp(CHIP_LEADING_DP)
    val chipRoomEnd = capsuleLeft - context.dp(12f)
    val chipEnd = chipStart + chip.contentWidth(chipRoomEnd - chipStart)

    // The touch spans.
    var dismissEnd = maxOf(glyphRight, context.dp(52f))
    var chipSpanStart = chipStart - context.dp(CHIP_TOUCH_MARGIN_DP)
    var chipSpanEnd = chipEnd + context.dp(CHIP_TOUCH_MARGIN_DP)
    var dictateStart = minOf(capsuleLeft, width - context.dp(80f))
    if (chip.visibility == VISIBLE) {
      if (dismissEnd > chipSpanStart) {
        val middle = (dismissEnd + chipSpanStart) / 2
        dismissEnd = middle
        chipSpanStart = middle
      }
      if (chipSpanEnd > dictateStart) {
        val middle = (chipSpanEnd + dictateStart) / 2
        chipSpanEnd = middle
        dictateStart = middle
      }
    } else if (dismissEnd > dictateStart) {
      val middle = (dismissEnd + dictateStart) / 2
      dismissEnd = middle
      dictateStart = middle
    }

    dismiss.layout(0, 0, dismissEnd.toInt(), strip)
    dismiss.glyphBox.set(sideInset, 0f, glyphRight, stripHeight)
    chip.layout(chipSpanStart.toInt(), 0, chipSpanEnd.toInt(), strip)
    chip.contentStart = chipStart - chipSpanStart.toInt()
    chip.maxContentEnd = chipRoomEnd - chipSpanStart.toInt()
    pill.layout(dictateStart.toInt(), 0, width, strip)

    // The error line sits between the chip and the capsule, or after the dismiss glyph.
    val errorStart = if (chip.visibility == VISIBLE) chipEnd + context.dp(CHIP_TRAILING_DP + 4f) else glyphRight + context.dp(4f)
    val errorEnd = capsuleLeft - context.dp(12f)
    errorLabel.measure(
      MeasureSpec.makeMeasureSpec(maxOf(0, (errorEnd - errorStart).toInt()), MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(strip, MeasureSpec.EXACTLY),
    )
    errorLabel.layout(errorStart.toInt(), 0, maxOf(errorStart.toInt(), errorEnd.toInt()), strip)
  }

  // MARK: State

  fun apply(newState: KeyboardViewState) {
    if (newState == state) return
    state = newState
    // The Speech Model stays put while a turn uses it.
    val turnRunning = newState == KeyboardViewState.Recording || newState == KeyboardViewState.Processing
    chip.isEnabled = !turnRunning
    if (turnRunning) closeModelPanel(animated = true)
    pill.setMode(
      when (newState) {
        KeyboardViewState.Idle, is KeyboardViewState.Error -> DictatePillView.Mode.IDLE
        KeyboardViewState.Recording -> DictatePillView.Mode.RECORDING
        KeyboardViewState.Processing -> DictatePillView.Mode.PROCESSING
        KeyboardViewState.Delivered -> DictatePillView.Mode.DONE
      },
    )
    if (newState is KeyboardViewState.Error) showError(newState.message, newState.action) else hideError()
  }

  /** The chip's Speech Model name, cross-faded when it changes; null hides the chip. */
  fun setSpeechModelName(name: String?, animated: Boolean) {
    if (name == null) {
      closeModelPanel(animated = false)
      chip.visibility = INVISIBLE
      requestLayout()
      return
    }
    val wasHidden = chip.visibility != VISIBLE
    chip.setName(name, animated && !wasHidden)
    chip.visibility = VISIBLE
    requestLayout()
  }

  // MARK: Model panel

  private fun openModelPanel() {
    val content = delegate?.panelContent() ?: return
    panel.setContent(content)
    setModelPanelOpen(true, animated = true)
  }

  fun closeModelPanel(animated: Boolean) {
    setModelPanelOpen(false, animated)
  }

  /**
   * Cross-fades the panel and the keys: in over 0.2 s rising 8 dp, out over 0.15 s sinking
   * 4 dp. Interruptible: a new direction starts from what is on screen. Without animations,
   * fades only.
   */
  private fun setModelPanelOpen(open: Boolean, animated: Boolean) {
    if (open == isModelPanelOpen) return
    isModelPanelOpen = open
    chip.setOpen(open, animated)
    dismiss.contentDescription = if (open) "Close speech models" else "Hide keyboard"
    keys.releaseAll()
    preview.hide()

    panel.animate().cancel()
    keys.animate().cancel()
    keys.visibility = VISIBLE
    panel.visibility = VISIBLE
    keys.isEnabled = !open
    panel.isEnabled = open

    val finish = {
      keys.visibility = if (open) INVISIBLE else VISIBLE
      panel.visibility = if (open) VISIBLE else INVISIBLE
      panel.translationY = 0f
      (if (open) panel else chip).sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
    }
    if (!animated || !isAttachedToWindow) {
      panel.alpha = if (open) 1f else 0f
      keys.alpha = if (open) 0f else 1f
      finish()
      return
    }
    val reduceMotion = KeyboardMotion.reduceMotion(context)
    if (open) {
      // Only a fully faded panel starts low; one caught leaving rises from where it is.
      if (panel.alpha < 0.01f) panel.translationY = if (reduceMotion) 0f else context.dp(KeyboardMotion.PANEL_IN_OFFSET_DP)
      keys.animate().alpha(0f).setDuration(KeyboardMotion.PANEL_IN_MS).setInterpolator(KeyboardMotion.strongEaseOut())
        .setListener(null).start()
      panel.animate().alpha(1f).translationY(0f).setDuration(KeyboardMotion.PANEL_IN_MS)
        .setInterpolator(KeyboardMotion.strongEaseOut()).setListener(endListener(finish)).start()
    } else {
      keys.animate().alpha(1f).setDuration(KeyboardMotion.PANEL_OUT_MS).setListener(null).start()
      panel.animate().alpha(0f)
        .translationY(if (reduceMotion) 0f else context.dp(KeyboardMotion.PANEL_OUT_OFFSET_DP))
        .setDuration(KeyboardMotion.PANEL_OUT_MS).setInterpolator(android.view.animation.DecelerateInterpolator())
        .setListener(endListener(finish)).start()
    }
  }

  private fun endListener(finish: () -> Unit) = object : AnimatorListenerAdapter() {
    private var cancelled = false
    override fun onAnimationCancel(animation: Animator) {
      cancelled = true
    }

    override fun onAnimationEnd(animation: Animator) {
      if (!cancelled) finish()
    }
  }

  // MARK: Error line

  private fun showError(message: String, action: (() -> Unit)?) {
    errorGeneration += 1
    val generation = errorGeneration
    errorAction = action
    errorLabel.isClickable = action != null
    errorLabel.animate().cancel()
    errorLabel.text = message
    errorLabel.contentDescription = message
    errorLabel.translationY = 0f
    errorLabel.animate().alpha(1f).setDuration(KeyboardMotion.TEXT_IN_MS)
      .setInterpolator(android.view.animation.DecelerateInterpolator()).setListener(null).start()
    announceForAccessibility(message)
    main.postDelayed({
      if (errorGeneration == generation) hideError()
    }, ERROR_VISIBLE_MS)
  }

  /** Fades out, drifting down a few dp; without animations, fades only. */
  private fun hideError() {
    if (errorLabel.text.isNullOrEmpty()) return
    errorGeneration += 1
    val generation = errorGeneration
    errorAction = null
    errorLabel.isClickable = false
    val drift = if (KeyboardMotion.reduceMotion(context)) 0f else context.dp(KeyboardMotion.TEXT_OUT_OFFSET_DP)
    errorLabel.animate().alpha(0f).translationY(drift).setDuration(KeyboardMotion.TEXT_OUT_MS)
      .setInterpolator(android.view.animation.DecelerateInterpolator())
      .setListener(endListener {
        if (errorGeneration == generation) {
          errorLabel.text = null
          errorLabel.translationY = 0f
        }
      }).start()
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    main.removeCallbacksAndMessages(null)
  }

  companion object {
    const val STRIP_DP = 44f
    const val STRIP_GAP_DP = 4f
    /** An empty strip point this close above the key area goes to the nearest top-row key. */
    const val STRIP_KEY_SNAP_DP = 8f
    const val CHIP_LEADING_DP = 4f
    const val CHIP_TRAILING_DP = 10f
    const val CHIP_TOUCH_MARGIN_DP = 10f
    /** Error text shows for this long, then fades. */
    const val ERROR_VISIBLE_MS = 3_000L
  }
}

/** The callout above a pressed character key. Draws only; never takes a touch. */
@SuppressLint("ViewConstructor")
internal class KeyPreviewView(context: Context, private val palette: KeyboardPalette) : View(context) {
  private val bubble = RectF()
  private var text: String? = null
  private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    textSize = context.sp(30f)
    typeface = keyboardTypeface(400)
  }

  fun show(key: RectF, value: String, containerWidth: Int) {
    text = value
    val width = key.width() + context.dp(16f)
    val height = key.height() + context.dp(14f)
    val half = width / 2
    val centerX = key.centerX().coerceIn(half + context.dp(2f), containerWidth - half - context.dp(2f))
    val top = maxOf(0f, key.top - height + context.dp(2f))
    bubble.set(centerX - half, top, centerX + half, top + height)
    invalidate()
  }

  fun hide() {
    if (text == null) return
    text = null
    invalidate()
  }

  override fun onTouchEvent(event: android.view.MotionEvent?): Boolean = false

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val value = text ?: return
    val radius = context.dp(8f)
    fill.color = 0x33000000
    canvas.drawRoundRect(bubble.left, bubble.top + context.dp(1.5f), bubble.right, bubble.bottom + context.dp(1.5f), radius, radius, fill)
    fill.color = palette.characterKey
    canvas.drawRoundRect(bubble, radius, radius, fill)
    label.color = palette.label
    val metrics = label.fontMetrics
    canvas.drawText(value, bubble.centerX(), bubble.centerY() - (metrics.ascent + metrics.descent) / 2 - context.dp(1f), label)
  }
}
