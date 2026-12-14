package app.codictate.dictation.keyboard

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import app.codictate.dictation.R
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The Dictate button (the Glossary's "Keyboard dictate button"), iOS's `DictatePill`: a small
 * capsule at the right of the strip. It carries no text; each mode has a fill and a glyph.
 * Idle is a key-colored capsule with a mic, recording is red with five white level bars that
 * follow the microphone (on Android the keyboard always hears its own audio), transcribing
 * is orange with a spinner, and a delivered transcript shows a checkmark on the idle capsule.
 *
 * The view spans its whole touch area (full strip height, out to the keyboard's right edge);
 * the capsule is drawn at its right.
 */
@SuppressLint("ViewConstructor")
internal class DictatePillView(context: Context, private val palette: KeyboardPalette) : View(context) {
  enum class Mode { IDLE, RECORDING, PROCESSING, DONE }

  var mode = Mode.IDLE
    private set

  /** The latest input levels (one linear RMS per 40 ms slice, oldest first), read every frame while recording. */
  var levels: () -> FloatArray = { FloatArray(0) }

  /** The capsule's frame in this view, for the strip's layout. */
  val capsule = RectF()
  private val capsuleWidth = context.dp(60f)
  private val capsuleHeight = context.dp(34f)
  private val rightInset = context.dp(8f)

  private val mic: Drawable = ContextCompat.getDrawable(context, R.drawable.codictate_kb_mic)!!.mutate()
  private val check: Drawable = ContextCompat.getDrawable(context, R.drawable.codictate_kb_check)!!.mutate()
  private val glyphSize = context.dp(20f).toInt()

  private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
  private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = 0xFFFFFFFF.toInt()
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeWidth = context.dp(2f)
  }
  private val spinnerRect = RectF()

  private var fillColor = palette.dictateIdleFill
  private var colorAnimator: ValueAnimator? = null
  /** Per mode: the content's alpha and scale on screen. */
  private val contentAlpha = FloatArray(4).also { it[Mode.IDLE.ordinal] = 1f }
  private val contentScale = FloatArray(4) { KeyboardMotion.SWAP_SCALE }.also { it[Mode.IDLE.ordinal] = 1f }
  private var contentAnimator: ValueAnimator? = null
  private var pressScale = 1f
  private var pressAnimator: ValueAnimator? = null

  private val barCount = 5
  private val barWidth = context.dp(2.5f)
  private val barHeight = context.dp(18f)
  private val barSpacing = context.dp(2.5f)
  private val targets = FloatArray(barCount)
  private val smoothed = FloatArray(barCount)
  private var lastFrameAt = 0L
  private val startedAt = SystemClock.uptimeMillis()

  init {
    isClickable = true
    isFocusable = true
    isSoundEffectsEnabled = false
    contentDescription = "Dictate"
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    val right = w - rightInset
    val top = (h - capsuleHeight) / 2
    capsule.set(right - capsuleWidth, top, right, top + capsuleHeight)
  }

  fun setMode(newMode: Mode, animated: Boolean = true) {
    if (newMode == mode) return
    mode = newMode
    if (newMode != Mode.RECORDING) {
      targets.fill(0f)
      smoothed.fill(0f)
    }
    // The button takes no taps while transcribing.
    isEnabled = newMode != Mode.PROCESSING
    contentDescription = when (newMode) {
      Mode.IDLE -> "Dictate"
      Mode.RECORDING -> "Stop dictation"
      Mode.PROCESSING -> "Transcribing"
      Mode.DONE -> "Inserted"
    }
    val color = when (newMode) {
      Mode.IDLE, Mode.DONE -> palette.dictateIdleFill
      Mode.RECORDING -> palette.dictateRecordingFill
      Mode.PROCESSING -> palette.brandOrange
    }
    animateFill(color, animated)
    animateContent(newMode, animated)
    postInvalidateOnAnimation()
  }

  private fun animateFill(target: Int, animated: Boolean) {
    colorAnimator?.cancel()
    if (!animated) {
      fillColor = target
      invalidate()
      return
    }
    // Interruptible: from whatever is on screen.
    val from = fillColor
    colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = KeyboardMotion.COLOR_MS
      interpolator = KeyboardMotion.strongEaseOut()
      val evaluator = ArgbEvaluator()
      addUpdateListener {
        fillColor = evaluator.evaluate(it.animatedFraction, from, target) as Int
        invalidate()
      }
      start()
    }
  }

  /**
   * Cross-fades to the mode's content: the outgoing glyph shrinks to SWAP_SCALE and fades,
   * the incoming one grows from it. Without animations, the fade only.
   */
  private fun animateContent(target: Mode, animated: Boolean) {
    contentAnimator?.cancel()
    val reduceMotion = KeyboardMotion.reduceMotion(context)
    val fromAlpha = contentAlpha.copyOf()
    val fromScale = contentScale.copyOf()
    // Only a fully faded glyph starts small; one caught mid-fade continues from where it is.
    if (fromAlpha[target.ordinal] < 0.01f) fromScale[target.ordinal] = if (reduceMotion) 1f else KeyboardMotion.SWAP_SCALE
    fun apply(fraction: Float) {
      for (index in 0 until 4) {
        val isTarget = index == target.ordinal
        val alphaTo = if (isTarget) 1f else 0f
        val scaleTo = if (isTarget || reduceMotion) 1f else KeyboardMotion.SWAP_SCALE
        contentAlpha[index] = fromAlpha[index] + (alphaTo - fromAlpha[index]) * fraction
        contentScale[index] = fromScale[index] + (scaleTo - fromScale[index]) * fraction
      }
      invalidate()
    }
    if (!animated) {
      apply(1f)
      return
    }
    contentAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = KeyboardMotion.SPRING_MS
      interpolator = KeyboardMotion.spring()
      addUpdateListener { apply(it.animatedValue as Float) }
      start()
    }
  }

  override fun setPressed(pressed: Boolean) {
    val changed = pressed != isPressed
    super.setPressed(pressed)
    if (!changed) return
    pressAnimator?.cancel()
    if (KeyboardMotion.reduceMotion(context)) {
      pressScale = 1f
      invalidate()
      return
    }
    val target = if (pressed) KeyboardMotion.PRESS_SCALE else 1f
    pressAnimator = ValueAnimator.ofFloat(pressScale, target).apply {
      duration = KeyboardMotion.SPRING_MS
      interpolator = KeyboardMotion.spring()
      addUpdateListener {
        pressScale = it.animatedValue as Float
        invalidate()
      }
      start()
    }
  }

  // MARK: Drawing

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val radius = capsule.height() / 2
    canvas.save()
    canvas.scale(pressScale, pressScale, capsule.centerX(), capsule.centerY())
    // The keys' shadow, so idle reads as one more key.
    fillPaint.color = palette.keyShadow
    canvas.drawRoundRect(
      capsule.left, capsule.top + context.dp(1f), capsule.right, capsule.bottom + context.dp(1f),
      radius, radius, fillPaint,
    )
    fillPaint.color = fillColor
    val pressedDim = isPressed && KeyboardMotion.reduceMotion(context)
    if (pressedDim) fillPaint.alpha = (255 * 0.82f).toInt()
    canvas.drawRoundRect(capsule, radius, radius, fillPaint)

    drawGlyph(canvas, mic, Mode.IDLE, palette.label, dy = -context.dp(0.5f))
    drawGlyph(canvas, check, Mode.DONE, palette.label, dx = context.dp(0.5f))
    drawBars(canvas)
    drawSpinner(canvas)
    canvas.restore()

    val running = mode == Mode.RECORDING || mode == Mode.PROCESSING ||
      contentAnimator?.isRunning == true
    if (running) postInvalidateOnAnimation()
  }

  private fun drawGlyph(canvas: Canvas, drawable: Drawable, owner: Mode, color: Int, dx: Float = 0f, dy: Float = 0f) {
    val alpha = contentAlpha[owner.ordinal]
    if (alpha < 0.01f) return
    val scale = contentScale[owner.ordinal]
    val cx = capsule.centerX() + dx
    val cy = capsule.centerY() + dy
    canvas.save()
    canvas.scale(scale, scale, cx, cy)
    val half = glyphSize / 2
    drawable.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx - half).toInt() + glyphSize, (cy - half).toInt() + glyphSize)
    drawable.setTint(color)
    drawable.alpha = (alpha * 255).toInt()
    drawable.draw(canvas)
    canvas.restore()
  }

  /**
   * Five rounded bars driven by the capture's RMS: fast attack, quick release, frame-rate
   * independent, with a slight center bias. Bars change height, so their caps stay round.
   */
  private fun drawBars(canvas: Canvas) {
    val alpha = contentAlpha[Mode.RECORDING.ordinal]
    if (alpha < 0.01f) return
    val now = SystemClock.uptimeMillis()
    val dt = if (lastFrameAt == 0L) 1f / 60 else min(0.1f, (now - lastFrameAt) / 1000f)
    lastFrameAt = now
    val reduceMotion = KeyboardMotion.reduceMotion(context)
    if (mode == Mode.RECORDING) {
      val latest = levels()
      if (latest.isNotEmpty()) {
        for (index in 0 until barCount) {
          val rms = latest[index * latest.size / barCount]
          val db = 20 * log10(max(rms.toDouble(), 0.000_01))
          val linear = ((db - FLOOR_DB) / (CEILING_DB - FLOOR_DB)).coerceIn(0.0, 1.0)
          // A gentle curve lifts quiet speech so the bars move with normal talking.
          targets[index] = linear.pow(0.75).toFloat()
        }
      }
      for (index in 0 until barCount) {
        val perFrame = if (targets[index] > smoothed[index]) 0.5f else 0.22f
        val k = 1 - (1 - perFrame).toDouble().pow((dt * 60).toDouble()).toFloat()
        smoothed[index] += (targets[index] - smoothed[index]) * k
      }
    }
    val scale = contentScale[Mode.RECORDING.ordinal]
    val total = barCount * barWidth + (barCount - 1) * barSpacing
    canvas.save()
    canvas.scale(scale, scale, capsule.centerX(), capsule.centerY())
    barPaint.alpha = (alpha * 255).toInt()
    var x = capsule.centerX() - total / 2
    for (index in 0 until barCount) {
      val level = if (reduceMotion) 0.25f + 0.4f * WEIGHTS[index]
      else REST_SCALE + (1 - REST_SCALE) * WEIGHTS[index] * smoothed[index]
      val height = max(barWidth, barHeight * level)
      val top = capsule.centerY() - height / 2
      canvas.drawRoundRect(x, top, x + barWidth, top + height, barWidth / 2, barWidth / 2, barPaint)
      x += barWidth + barSpacing
    }
    canvas.restore()
  }

  private fun drawSpinner(canvas: Canvas) {
    val alpha = contentAlpha[Mode.PROCESSING.ordinal]
    if (alpha < 0.01f) return
    val scale = contentScale[Mode.PROCESSING.ordinal]
    val radius = context.dp(6.5f) * scale
    spinnerRect.set(
      capsule.centerX() - radius, capsule.centerY() - radius,
      capsule.centerX() + radius, capsule.centerY() + radius,
    )
    spinnerPaint.alpha = (alpha * 255).toInt()
    val elapsed = (SystemClock.uptimeMillis() - startedAt) % SPIN_MS
    val rotation = 360f * elapsed / SPIN_MS
    canvas.drawArc(spinnerRect, rotation, 270f, false, spinnerPaint)
  }

  private companion object {
    const val REST_SCALE = 0.2f
    val WEIGHTS = floatArrayOf(0.8f, 0.92f, 1f, 0.92f, 0.8f)
    /** Speech without auto gain sits around -35 to -25 dBFS at arm's length. */
    const val FLOOR_DB = -55.0
    const val CEILING_DB = -20.0
    const val SPIN_MS = 900L
  }
}
