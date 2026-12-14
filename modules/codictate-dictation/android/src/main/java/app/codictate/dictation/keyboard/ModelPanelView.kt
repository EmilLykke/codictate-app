package app.codictate.dictation.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import app.codictate.dictation.R
import app.codictate.dictation.SpeechModel
import kotlin.math.floor
import kotlin.math.sqrt

/** One Speech Model tile of the Keyboard model panel. */
internal data class SpeechModelOption(
  val model: SpeechModel,
  val name: String,
  /** Its maker or languages, or why it cannot run the stored Transcription Language. */
  val hint: String,
  /** Its Language Lock accepts the stored Transcription Language. */
  val isAvailable: Boolean,
  val isCurrent: Boolean,
)

internal data class SpeechModelPanelContent(
  /** The installed Speech Models. */
  val models: List<SpeechModelOption>,
  /** S1-mini's switch; null hides the row (S1-mini is not downloaded). */
  val formattingIsOn: Boolean?,
)

/**
 * The Keyboard model panel, iOS's `SpeechModelPanel`: it takes the key area's place at the
 * same height and never scrolls. The installed Speech Models are key-like tiles, three to a
 * row (name over a short hint, the current one tinted with a small checkmark, one its
 * Language Lock rejects dimmed with the reason), then a hairline and S1-mini's row with its
 * switch when S1-mini is downloaded; a tap anywhere on the row flips it. Every point near a
 * tile or the row belongs to it; a touch farther than [TOUCH_REACH_DP] from all of them does
 * nothing.
 */
@SuppressLint("ViewConstructor")
internal class ModelPanelView(context: Context, private val palette: KeyboardPalette) : View(context) {
  var onSelect: ((SpeechModel) -> Unit)? = null
  var onFormattingChange: ((Boolean) -> Unit)? = null
  /** Feedback on touch-down, like a key. */
  var onTouchDown: (() -> Unit)? = null

  private var content = SpeechModelPanelContent(emptyList(), null)
  private val tileRects = mutableListOf<RectF>()
  private val formattingRect = RectF()
  private var footnote: String? = null
  private var footnoteTop = 0f

  /** -1 none, 0..n-1 a tile, [FORMATTING] the S1-mini row. */
  private var pressedIndex = -1
  private var downX = 0f
  private var downY = 0f
  private var formattingOn = false
  private var switchFraction = 0f
  private var switchAnimator: ValueAnimator? = null

  private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = context.sp(14f) }
  private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.sp(11f)
    typeface = keyboardTypeface(400)
  }
  private val rowNamePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.sp(15f)
    typeface = keyboardTypeface(500)
  }
  private val rowHintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.sp(12f)
    typeface = keyboardTypeface(400)
  }
  private val footnotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = context.sp(13f)
    typeface = keyboardTypeface(400)
  }
  private val check = ContextCompat.getDrawable(context, R.drawable.codictate_kb_check)!!.mutate()

  init {
    isSoundEffectsEnabled = false
    contentDescription = "Speech models"
  }

  fun setContent(newContent: SpeechModelPanelContent) {
    content = newContent
    footnote = when {
      newContent.models.isEmpty() -> "Download a model in Codictate."
      newContent.models.size == 1 -> "Download more models in Codictate."
      else -> null
    }
    switchAnimator?.cancel()
    formattingOn = newContent.formattingIsOn == true
    switchFraction = if (formattingOn) 1f else 0f
    pressedIndex = -1
    contentDescription = "Speech models: " + newContent.models.joinToString { option ->
      option.name + (if (option.isCurrent) ", selected" else "") + (if (!option.isAvailable) ", ${option.hint}" else "")
    }
    layoutContent()
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    layoutContent()
  }

  // MARK: Layout

  private fun layoutContent() {
    tileRects.clear()
    if (width == 0) return
    val side = context.dp(SIDE_INSET_DP)
    val spacing = context.dp(TILE_SPACING_DP)
    val top = context.dp(TOP_INSET_DP)
    val gap = context.dp(SECTION_GAP_DP)
    val rowHeight = context.dp(FORMATTING_ROW_DP)
    val contentWidth = width - side * 2
    val tileWidth = (contentWidth - spacing * (COLUMNS - 1)) / COLUMNS
    val rows = (content.models.size + COLUMNS - 1) / COLUMNS
    val footnoteHeight = if (footnote != null) footnotePaint.fontSpacing else 0f

    // 44 dp tiles, or shorter (down to 38) when more would not fit.
    var tileHeight = 0f
    if (rows > 0) {
      var fixed = top + (rows - 1) * spacing
      if (footnote != null) fixed += gap + footnoteHeight
      if (content.formattingIsOn != null) fixed += gap + rowHeight
      val fitting = floor((height - fixed) / rows)
      tileHeight = fitting.coerceIn(context.dp(MIN_TILE_DP), context.dp(TILE_DP))
    }
    content.models.indices.forEach { index ->
      val row = index / COLUMNS
      val column = index % COLUMNS
      val left = side + column * (tileWidth + spacing)
      val tileTop = top + row * (tileHeight + spacing)
      tileRects += RectF(left, tileTop, left + tileWidth, tileTop + tileHeight)
    }
    var y = top
    if (rows > 0) y += rows * tileHeight + (rows - 1) * spacing
    if (footnote != null) {
      if (rows > 0) y += gap
      footnoteTop = y
      y += footnoteHeight
    }
    if (content.formattingIsOn != null) {
      if (rows > 0 || footnote != null) y += gap
      formattingRect.set(0f, y, width.toFloat(), y + rowHeight)
    } else {
      formattingRect.setEmpty()
    }
  }

  // MARK: Drawing

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val radius = context.dp(10f)
    content.models.forEachIndexed { index, option ->
      val rect = tileRects.getOrNull(index) ?: return@forEachIndexed
      val alpha = if (option.isAvailable) 255 else (255 * 0.4f).toInt()
      fill.color = palette.keyShadow
      fill.alpha = fill.alpha * alpha / 255
      canvas.drawRoundRect(rect.left, rect.top + context.dp(1f), rect.right, rect.bottom + context.dp(1f), radius, radius, fill)
      fill.color = when {
        pressedIndex == index -> palette.characterKeyPressed
        option.isCurrent -> palette.selectedTile
        else -> palette.characterKey
      }
      fill.alpha = alpha
      canvas.drawRoundRect(rect, radius, radius, fill)

      val leading = context.dp(10f)
      val trailing = context.dp(8f)
      val checkSize = context.dp(12f).toInt()
      val checkInset = context.dp(6f)
      namePaint.typeface = keyboardTypeface(if (option.isCurrent) 600 else 500)
      namePaint.color = palette.label
      namePaint.alpha = alpha
      hintPaint.color = palette.secondaryLabel
      hintPaint.alpha = alpha
      // The name's line passes beside the corner checkmark; the hint's line runs under it.
      val nameRoom = rect.width() - leading - trailing - if (option.isCurrent) checkSize + context.dp(2f) else 0f
      val hintRoom = rect.width() - leading - trailing
      val nameText = fitted(option.name, namePaint, nameRoom, context.sp(14f), 0.8f)
      val hintText = fitted(option.hint, hintPaint, hintRoom, context.sp(11f), 0.85f)
      val nameHeight = namePaint.fontMetrics.let { it.descent - it.ascent }
      val hintHeight = hintPaint.fontMetrics.let { it.descent - it.ascent }
      val blockTop = rect.centerY() - (nameHeight + context.dp(1f) + hintHeight) / 2
      canvas.drawText(nameText, rect.left + leading, blockTop - namePaint.fontMetrics.ascent, namePaint)
      canvas.drawText(
        hintText, rect.left + leading,
        blockTop + nameHeight + context.dp(1f) - hintPaint.fontMetrics.ascent, hintPaint,
      )
      if (option.isCurrent) {
        val right = (rect.right - checkInset).toInt()
        val top = (rect.top + checkInset).toInt()
        check.setBounds(right - checkSize, top, right, top + checkSize)
        check.setTint(palette.selectedCheck)
        check.alpha = alpha
        check.draw(canvas)
      }
    }

    footnote?.let { text ->
      footnotePaint.color = palette.secondaryLabel
      canvas.drawText(text, context.dp(SIDE_INSET_DP), footnoteTop - footnotePaint.fontMetrics.ascent, footnotePaint)
    }

    if (!formattingRect.isEmpty) drawFormattingRow(canvas)
  }

  private fun drawFormattingRow(canvas: Canvas) {
    val rect = formattingRect
    if (pressedIndex == FORMATTING) {
      fill.color = palette.toolbarPressed
      canvas.drawRect(rect, fill)
    }
    fill.color = palette.separator
    canvas.drawRect(rect.left, rect.top, rect.right, rect.top + maxOf(1f, context.dp(0.5f)), fill)

    val side = context.dp(SIDE_INSET_DP)
    // The model's name, exactly as its license asks.
    rowNamePaint.color = palette.label
    val metrics = rowNamePaint.fontMetrics
    val baseline = rect.centerY() - (metrics.ascent + metrics.descent) / 2
    canvas.drawText("S1-mini", side, baseline, rowNamePaint)
    val hintLeft = side + rowNamePaint.measureText("S1-mini") + context.dp(8f)

    // A Material switch: track and thumb.
    val trackWidth = context.dp(36f)
    val trackHeight = context.dp(20f)
    val trackRight = rect.right - side
    val trackTop = rect.centerY() - trackHeight / 2
    val track = RectF(trackRight - trackWidth, trackTop, trackRight, trackTop + trackHeight)
    rowHintPaint.color = palette.secondaryLabel
    val hint = TextUtils.ellipsize(
      "Clean up English text", rowHintPaint, track.left - context.dp(10f) - hintLeft, TextUtils.TruncateAt.END,
    ).toString()
    canvas.drawText(hint, hintLeft, baseline, rowHintPaint)

    fill.color = blend(palette.specialKey, palette.selectedCheck, switchFraction)
    canvas.drawRoundRect(track, trackHeight / 2, trackHeight / 2, fill)
    val thumbRadius = context.dp(8f)
    val travel = trackWidth - trackHeight
    val cx = track.left + trackHeight / 2 + travel * switchFraction
    fill.color = if (palette.isDark && switchFraction < 0.5f) palette.secondaryLabel else 0xFFFFFFFF.toInt()
    canvas.drawCircle(cx, track.centerY(), thumbRadius, fill)
  }

  /** [text] at its size, or shrunk to [minScale] of it, then truncated. */
  private fun fitted(text: String, paint: TextPaint, room: Float, size: Float, minScale: Float): String {
    paint.textSize = size
    val width = paint.measureText(text)
    if (width > room && room > 0) paint.textSize = maxOf(size * minScale, size * room / width)
    return TextUtils.ellipsize(text, paint, maxOf(room, 0f), TextUtils.TruncateAt.END).toString()
  }

  private fun blend(from: Int, to: Int, fraction: Float): Int {
    fun channel(shift: Int): Int {
      val a = (from shr shift) and 0xFF
      val b = (to shr shift) and 0xFF
      return (a + (b - a) * fraction).toInt() and 0xFF
    }
    return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
  }

  // MARK: Touches

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (!isEnabled) return false
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        downX = event.x
        downY = event.y
        val target = nearestControl(event.x, event.y)
        pressedIndex = if (target != null && isEnabled(target)) target else -1
        if (target != null) onTouchDown?.invoke()
        invalidate()
      }
      MotionEvent.ACTION_MOVE -> {
        if (pressedIndex != -1 && !withinSlop(pressedIndex, event.x, event.y)) {
          pressedIndex = -1
          invalidate()
        }
      }
      MotionEvent.ACTION_UP -> {
        val target = pressedIndex
        pressedIndex = -1
        invalidate()
        if (target != -1 && withinSlop(target, event.x, event.y)) activate(target)
      }
      MotionEvent.ACTION_CANCEL -> {
        pressedIndex = -1
        invalidate()
      }
    }
    return true
  }

  private fun isEnabled(target: Int): Boolean =
    target == FORMATTING || content.models.getOrNull(target)?.isAvailable == true

  private fun rectOf(target: Int): RectF = if (target == FORMATTING) formattingRect else tileRects[target]

  /** Within the control grown by the slop, or within the slop of where the touch began. */
  private fun withinSlop(target: Int, x: Float, y: Float): Boolean {
    val slop = context.dp(SLOP_DP)
    val rect = rectOf(target)
    val inRect = x >= rect.left - slop && x <= rect.right + slop && y >= rect.top - slop && y <= rect.bottom + slop
    val nearStart = kotlin.math.abs(x - downX) <= slop && kotlin.math.abs(y - downY) <= slop
    return inRect || nearStart
  }

  private fun nearestControl(x: Float, y: Float): Int? {
    var nearest: Int? = null
    var nearestDistance = Float.MAX_VALUE
    val controls = tileRects.indices.toMutableList()
    if (!formattingRect.isEmpty) controls += FORMATTING
    for (index in controls) {
      val rect = rectOf(index)
      val dx = maxOf(rect.left - x, 0f, x - rect.right)
      val dy = maxOf(rect.top - y, 0f, y - rect.bottom)
      val distance = sqrt(dx * dx + dy * dy)
      if (distance < nearestDistance) {
        nearest = index
        nearestDistance = distance
      }
    }
    return if (nearestDistance <= context.dp(TOUCH_REACH_DP)) nearest else null
  }

  private fun activate(target: Int) {
    if (target == FORMATTING) {
      formattingOn = !formattingOn
      switchAnimator?.cancel()
      switchAnimator = ValueAnimator.ofFloat(switchFraction, if (formattingOn) 1f else 0f).apply {
        duration = KeyboardMotion.SPRING_MS
        interpolator = KeyboardMotion.spring()
        addUpdateListener {
          switchFraction = it.animatedValue as Float
          invalidate()
        }
        start()
      }
      onFormattingChange?.invoke(formattingOn)
      return
    }
    val option = content.models.getOrNull(target) ?: return
    if (option.isAvailable) onSelect?.invoke(option.model)
  }

  companion object {
    const val SIDE_INSET_DP = 16f
    const val COLUMNS = 3
    const val TILE_SPACING_DP = 8f
    const val TILE_DP = 44f
    const val MIN_TILE_DP = 38f
    const val TOP_INSET_DP = 6f
    const val SECTION_GAP_DP = 6f
    const val FORMATTING_ROW_DP = 44f
    const val TOUCH_REACH_DP = 16f
    const val SLOP_DP = 12f
    private const val FORMATTING = Int.MAX_VALUE
  }
}
