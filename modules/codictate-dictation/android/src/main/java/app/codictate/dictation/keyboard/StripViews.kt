package app.codictate.dictation.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import androidx.core.content.ContextCompat
import app.codictate.dictation.R

/**
 * The dismiss glyph at the strip's left. No fill at rest. The view spans its touch area (from
 * the keyboard's left edge, the strip's full height); the glyph sits in [glyphBox].
 */
@SuppressLint("ViewConstructor")
internal class DismissView(context: Context, private val palette: KeyboardPalette) : View(context) {
  /** Where the glyph's 44 dp box is, in this view. */
  val glyphBox = RectF()
  private val glyph: Drawable =
    ContextCompat.getDrawable(context, R.drawable.codictate_kb_keyboard_hide)!!.mutate()
  private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val glyphSize = context.dp(22f).toInt()

  init {
    isClickable = true
    isSoundEffectsEnabled = false
    contentDescription = "Hide keyboard"
  }

  override fun setPressed(pressed: Boolean) {
    super.setPressed(pressed)
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    if (isPressed) {
      pressedPaint.color = palette.toolbarPressed
      val inset = context.dp(4f)
      val radius = context.dp(6f)
      canvas.drawRoundRect(
        glyphBox.left + inset, glyphBox.top + inset, glyphBox.right - inset, glyphBox.bottom - inset,
        radius, radius, pressedPaint,
      )
    }
    val left = (glyphBox.centerX() - glyphSize / 2f).toInt()
    val top = (glyphBox.centerY() - glyphSize / 2f).toInt()
    glyph.setBounds(left, top, left + glyphSize, top + glyphSize)
    glyph.setTint(palette.secondaryLabel)
    glyph.draw(canvas)
  }
}

/**
 * The Keyboard model panel's chip: the current Speech Model's short name and a small up-down
 * chevron, right of the dismiss glyph, no fill. Pressing dims it at once; it dims while a
 * Dictation turn runs; while the panel is open the chevron becomes a close mark. The view
 * spans its touch area; the name starts at [contentStart].
 */
@SuppressLint("ViewConstructor")
internal class ModelChipView(context: Context, private val palette: KeyboardPalette) : View(context) {
  var contentStart = 0f
    set(value) {
      field = value
      invalidate()
    }
  /** The farthest right the chevron may end, so the chip never runs under the Dictate button. */
  var maxContentEnd = Float.MAX_VALUE
    set(value) {
      field = value
      invalidate()
    }

  private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.sp(13f)
    typeface = keyboardTypeface(500)
  }
  private val chevron = ContextCompat.getDrawable(context, R.drawable.codictate_kb_unfold_more)!!.mutate()
  private val close = ContextCompat.getDrawable(context, R.drawable.codictate_kb_close)!!.mutate()
  private val glyphSize = context.dp(14f).toInt()
  private val glyphGap = context.dp(4f)

  private var name: String? = null
  private var previousName: String? = null
  private var nameFade = 1f
  private var nameAnimator: ValueAnimator? = null
  private var openFraction = 0f
  private var openAnimator: ValueAnimator? = null
  private var enabledAlpha = 1f
  private var enabledAnimator: ValueAnimator? = null
  var isOpen = false
    private set

  init {
    isClickable = true
    isSoundEffectsEnabled = false
    updateDescription()
  }

  /** The name and chevron's width when they may take up to [room]. */
  fun contentWidth(room: Float): Float {
    val text = name ?: return 0f
    return minOf(namePaint.measureText(text), maxOf(room - glyphGap - glyphSize, 0f)) + glyphGap + glyphSize
  }

  private fun nameWidth(text: String?): Float {
    if (text == null) return 0f
    val room = maxContentEnd - contentStart - glyphGap - glyphSize
    return minOf(namePaint.measureText(text), maxOf(room, 0f))
  }

  /** Cross-fades to [newName] when animated. */
  fun setName(newName: String, animated: Boolean) {
    if (newName == name) return
    nameAnimator?.cancel()
    previousName = if (animated && name != null) name else null
    name = newName
    updateDescription()
    if (previousName == null) {
      nameFade = 1f
      requestLayout()
      invalidate()
      return
    }
    nameFade = 0f
    nameAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = CHIP_TEXT_MS
      addUpdateListener {
        nameFade = it.animatedValue as Float
        invalidate()
      }
      start()
    }
    requestLayout()
  }

  fun setOpen(open: Boolean, animated: Boolean) {
    if (open == isOpen) return
    isOpen = open
    updateDescription()
    openAnimator?.cancel()
    if (!animated) {
      openFraction = if (open) 1f else 0f
      invalidate()
      return
    }
    openAnimator = ValueAnimator.ofFloat(openFraction, if (open) 1f else 0f).apply {
      duration = KeyboardMotion.SPRING_MS
      interpolator = KeyboardMotion.spring()
      addUpdateListener {
        openFraction = it.animatedValue as Float
        invalidate()
      }
      start()
    }
  }

  override fun setEnabled(enabled: Boolean) {
    if (enabled == isEnabled) return
    super.setEnabled(enabled)
    updateDescription()
    enabledAnimator?.cancel()
    enabledAnimator = ValueAnimator.ofFloat(enabledAlpha, if (enabled) 1f else 0.4f).apply {
      duration = KeyboardMotion.COLOR_MS
      interpolator = KeyboardMotion.strongEaseOut()
      addUpdateListener {
        enabledAlpha = it.animatedValue as Float
        invalidate()
      }
      start()
    }
  }

  override fun setPressed(pressed: Boolean) {
    super.setPressed(pressed)
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val current = name ?: return
    val base = enabledAlpha * if (isPressed) 0.5f else 1f
    val metrics = namePaint.fontMetrics
    val baseline = height / 2f - (metrics.ascent + metrics.descent) / 2
    namePaint.color = palette.secondaryLabel
    previousName?.let { old ->
      namePaint.alpha = (255 * base * (1 - nameFade)).toInt()
      canvas.drawText(ellipsized(old), contentStart, baseline, namePaint)
    }
    namePaint.alpha = (255 * base * nameFade).toInt()
    val shown = ellipsized(current)
    canvas.drawText(shown, contentStart, baseline, namePaint)

    val glyphLeft = contentStart + namePaint.measureText(shown) + glyphGap
    val cy = height / 2f + context.dp(0.5f)
    drawSwapped(canvas, chevron, 1 - openFraction, glyphLeft, cy, base)
    drawSwapped(canvas, close, openFraction, glyphLeft, cy, base)
  }

  private fun ellipsized(text: String): String =
    TextUtils.ellipsize(text, namePaint, nameWidth(text), TextUtils.TruncateAt.END).toString()

  /** The outgoing glyph shrinks to SWAP_SCALE and fades as the other grows from it. */
  private fun drawSwapped(canvas: Canvas, drawable: Drawable, fraction: Float, left: Float, cy: Float, alpha: Float) {
    if (fraction < 0.01f) return
    val scale = KeyboardMotion.SWAP_SCALE + (1 - KeyboardMotion.SWAP_SCALE) * fraction
    val cx = left + glyphSize / 2f
    canvas.save()
    canvas.scale(scale, scale, cx, cy)
    val l = (cx - glyphSize / 2f).toInt()
    val t = (cy - glyphSize / 2f).toInt()
    drawable.setBounds(l, t, l + glyphSize, t + glyphSize)
    drawable.setTint(palette.secondaryLabel)
    drawable.alpha = (255 * alpha * fraction).toInt()
    drawable.draw(canvas)
    canvas.restore()
  }

  private fun updateDescription() {
    contentDescription = buildString {
      append("Speech model")
      name?.let { append(", ").append(it) }
      append(if (isOpen) ". Double tap to close" else ". Double tap to change")
    }
  }

  private companion object {
    const val CHIP_TEXT_MS = 150L
  }
}
