package app.codictate.dictation.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import app.codictate.dictation.R

/**
 * The key area: the iOS keyboard's pages (`DictationKeyboardView.swift`: letters, numbers,
 * symbols), shift with caps lock on a double tap, a repeating delete and the bottom row
 * [123/ABC] [switch keyboard] [space] [return], drawn on one canvas. Typed hundreds of times
 * a day, so keys never animate: pressing changes a color at once, and a character key shows
 * its callout instead. A touch anywhere in the area, gaps and margins included, goes to the
 * nearest key, as on the system keyboard.
 */
@SuppressLint("ViewConstructor")
internal class KeysView(context: Context, private val palette: KeyboardPalette) : View(context) {
  enum class Page { LETTERS, NUMBERS, SYMBOLS }
  enum class Shift { OFF, ON, LOCKED }

  /** What the keys do; the service edits the text. */
  interface Listener {
    fun onCharacter(text: String)
    fun onSpace()
    fun onReturn()
    fun onDelete()
    fun onDeleteWord()
    fun onSwitchInputMethod()
    fun onShowInputMethodPicker()
    /** Every key gives feedback on touch-down, like the system keyboard. */
    fun onKeyDown(kind: KeyKind)
    /** A character key's callout, in this view's coordinates; null hides it. */
    fun onPreview(key: RectF?, text: String?)
  }

  enum class KeyKind { CHARACTER, SHIFT, DELETE, PAGE_SWITCH, MODE, INPUT_METHOD, SPACE, RETURN }

  private class Key(val kind: KeyKind, val text: String) {
    val rect = RectF()
  }

  var listener: Listener? = null

  /** How far above the first row the view starts (the strip's snap band and gap). */
  var topOffset = 0f
    set(value) {
      field = value
      requestKeyLayout()
    }

  var page = Page.LETTERS
    set(value) {
      if (field == value) return
      field = value
      stopDeleteRepeat()
      releaseAll()
      requestKeyLayout()
    }

  var shift = Shift.OFF
    private set(value) {
      if (field == value) return
      field = value
      invalidate()
    }

  /** Shown only when the system offers switching (`shouldOfferSwitchingToNextInputMethod`). */
  var showsInputMethodKey = true
    set(value) {
      if (field == value) return
      field = value
      requestKeyLayout()
    }

  private var returnIcon: Drawable = icon(R.drawable.codictate_kb_return)
  private val shiftIcons = mapOf(
    Shift.OFF to icon(R.drawable.codictate_kb_shift),
    Shift.ON to icon(R.drawable.codictate_kb_shift_on),
    Shift.LOCKED to icon(R.drawable.codictate_kb_caps_lock),
  )
  private val deleteIcon = icon(R.drawable.codictate_kb_backspace)
  private val inputMethodIcon = icon(R.drawable.codictate_kb_language)

  private var keys: List<Key> = emptyList()
  /** Pointer id to the key it holds. */
  private val pressed = mutableMapOf<Int, Key>()
  private var lastShiftTapAt = 0L
  private val handler = Handler(Looper.getMainLooper())
  private var deleteStartedAt = 0L
  private var deleteTicks = 0
  private var inputMethodLongPressed = false

  private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
  private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
  private val radius = context.dp(6f)
  private val shadowOffset = context.dp(1f)
  private val letterSize = context.sp(23f)
  private val labelSize = context.sp(15f)
  private val iconSize = context.dp(22f).toInt()
  private val shiftIconSize = context.dp(20f).toInt()

  private val deleteRepeat = object : Runnable {
    override fun run() {
      deleteTicks += 1
      if (SystemClock.uptimeMillis() - deleteStartedAt >= WORD_DELETE_AFTER_MS) {
        if (deleteTicks % 2 == 0) {
          listener?.onKeyDown(KeyKind.DELETE)
          listener?.onDeleteWord()
        }
      } else {
        listener?.onKeyDown(KeyKind.DELETE)
        listener?.onDelete()
      }
      handler.postDelayed(this, DELETE_INTERVAL_MS)
    }
  }

  private val inputMethodLongPress = Runnable {
    inputMethodLongPressed = true
    listener?.onShowInputMethodPicker()
  }

  init {
    isSoundEffectsEnabled = false
    isHapticFeedbackEnabled = true
  }

  /** Auto-capitalization from the service; a locked shift stays locked. */
  fun setAutoShift(on: Boolean) {
    if (shift == Shift.LOCKED) return
    shift = if (on) Shift.ON else Shift.OFF
  }

  /** The return key's glyph for the field's editor action. */
  fun setReturnIcon(resource: Int) {
    returnIcon = icon(resource)
    invalidate()
  }

  /** Lifts every finger: the view is going away or being replaced by the model panel. */
  fun releaseAll() {
    stopDeleteRepeat()
    handler.removeCallbacks(inputMethodLongPress)
    if (pressed.isNotEmpty()) {
      pressed.clear()
      listener?.onPreview(null, null)
      invalidate()
    }
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    releaseAll()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    layoutKeys()
  }

  private fun requestKeyLayout() {
    if (width > 0) layoutKeys()
    invalidate()
  }

  // MARK: Layout

  private fun layoutKeys() {
    val side = context.dp(SIDE_INSET_DP)
    val spacing = context.dp(KEY_SPACING_DP)
    val rowSpacing = context.dp(ROW_SPACING_DP)
    val bottom = context.dp(BOTTOM_INSET_DP)
    val contentWidth = width - side * 2
    val rowHeight = (height - topOffset - bottom - rowSpacing * 3) / 4
    val keyWidth = (contentWidth - spacing * 9) / 10
    val sideKeyWidth = keyWidth * SIDE_KEY_WIDTH
    val built = mutableListOf<Key>()
    fun rowTop(row: Int) = topOffset + row * (rowHeight + rowSpacing)

    fun place(key: Key, left: Float, row: Int, keyW: Float) {
      key.rect.set(left, rowTop(row), left + keyW, rowTop(row) + rowHeight)
      built += key
    }

    fun characters(row: List<String>, rowIndex: Int, left: Float, keyW: Float) {
      row.forEachIndexed { index, character ->
        place(Key(KeyKind.CHARACTER, character), left + index * (keyW + spacing), rowIndex, keyW)
      }
    }

    fun equalRow(row: List<String>, rowIndex: Int) = characters(row, rowIndex, side, keyWidth)

    fun centeredRow(row: List<String>, rowIndex: Int) {
      val rowWidth = row.size * keyWidth + (row.size - 1) * spacing
      characters(row, rowIndex, (width - rowWidth) / 2, keyWidth)
    }

    when (page) {
      Page.LETTERS -> {
        equalRow(LETTER_ROWS[0], 0)
        centeredRow(LETTER_ROWS[1], 1)
        place(Key(KeyKind.SHIFT, ""), side, 2, sideKeyWidth)
        centeredRow(LETTER_ROWS[2], 2)
      }
      Page.NUMBERS, Page.SYMBOLS -> {
        val rows = if (page == Page.NUMBERS) NUMBER_ROWS else SYMBOL_ROWS
        equalRow(rows[0], 0)
        equalRow(rows[1], 1)
        place(Key(KeyKind.PAGE_SWITCH, if (page == Page.NUMBERS) "#+=" else "123"), side, 2, sideKeyWidth)
        // The punctuation fills the space between the side keys.
        val left = side + sideKeyWidth + spacing * 2
        val right = width - side - sideKeyWidth - spacing * 2
        val count = PUNCTUATION_ROW.size
        val punctuationWidth = (right - left - spacing * (count - 1)) / count
        characters(PUNCTUATION_ROW, 2, left, punctuationWidth)
      }
    }
    place(Key(KeyKind.DELETE, ""), width - side - sideKeyWidth, 2, sideKeyWidth)

    // Bottom row, shared by every page.
    var x = side
    place(Key(KeyKind.MODE, if (page == Page.LETTERS) "123" else "ABC"), x, 3, sideKeyWidth)
    x += sideKeyWidth + spacing
    if (showsInputMethodKey) {
      place(Key(KeyKind.INPUT_METHOD, ""), x, 3, sideKeyWidth)
      x += sideKeyWidth + spacing
    }
    val returnWidth = keyWidth * RETURN_KEY_WIDTH
    val spaceRight = width - side - returnWidth - spacing
    place(Key(KeyKind.SPACE, " "), x, 3, spaceRight - x)
    place(Key(KeyKind.RETURN, ""), width - side - returnWidth, 3, returnWidth)
    keys = built
  }

  // MARK: Drawing

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val held = pressed.values.toSet()
    for (key in keys) {
      val isHeld = key in held
      val engaged = key.kind == KeyKind.SHIFT && shift != Shift.OFF
      val keyFill = when {
        engaged -> palette.engagedKey
        key.kind == KeyKind.CHARACTER -> palette.characterKey // its callout shows the press
        key.kind == KeyKind.SPACE -> if (isHeld) palette.characterKeyPressed else palette.characterKey
        else -> if (isHeld) palette.specialKeyPressed else palette.specialKey
      }
      fill.color = palette.keyShadow
      canvas.drawRoundRect(
        key.rect.left, key.rect.top + shadowOffset, key.rect.right, key.rect.bottom + shadowOffset,
        radius, radius, fill,
      )
      fill.color = keyFill
      canvas.drawRoundRect(key.rect, radius, radius, fill)

      val glyph = if (engaged) palette.engagedGlyph else palette.label
      when (key.kind) {
        KeyKind.CHARACTER -> drawLabel(canvas, key, displayText(key), letterSize, glyph, 400)
        KeyKind.MODE, KeyKind.PAGE_SWITCH -> drawLabel(canvas, key, key.text, labelSize, glyph, 500)
        KeyKind.SHIFT -> drawIcon(canvas, key, shiftIcons.getValue(shift), glyph, shiftIconSize)
        KeyKind.DELETE -> drawIcon(canvas, key, deleteIcon, glyph, iconSize)
        KeyKind.INPUT_METHOD -> drawIcon(canvas, key, inputMethodIcon, glyph, iconSize)
        KeyKind.RETURN -> drawIcon(canvas, key, returnIcon, glyph, iconSize)
        KeyKind.SPACE -> Unit
      }
    }
  }

  private fun displayText(key: Key): String =
    if (page == Page.LETTERS && shift != Shift.OFF) key.text.uppercase() else key.text

  private fun drawLabel(canvas: Canvas, key: Key, label: String, size: Float, color: Int, weight: Int) {
    text.textSize = size
    text.color = color
    text.typeface = keyboardTypeface(weight)
    val metrics = text.fontMetrics
    val baseline = key.rect.centerY() - (metrics.ascent + metrics.descent) / 2
    canvas.drawText(label, key.rect.centerX(), baseline, text)
  }

  private fun drawIcon(canvas: Canvas, key: Key, drawable: Drawable, color: Int, size: Int) {
    val left = (key.rect.centerX() - size / 2f).toInt()
    val top = (key.rect.centerY() - size / 2f).toInt()
    drawable.setBounds(left, top, left + size, top + size)
    drawable.setTint(color)
    drawable.draw(canvas)
  }

  private fun icon(resource: Int): Drawable =
    ContextCompat.getDrawable(context, resource)!!.mutate()

  // MARK: Touches

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    // Disabled while fading out behind the model panel: never snap to a key nobody sees.
    if (!isEnabled) return false
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        val index = event.actionIndex
        val key = nearestKey(event.getX(index), event.getY(index)) ?: return true
        // Rolling from one character to the next: the earlier one is typed now.
        pressed.entries.firstOrNull { it.value.kind == KeyKind.CHARACTER }?.let { (pointer, held) ->
          pressed.remove(pointer)
          commit(held)
        }
        pressed[event.getPointerId(index)] = key
        keyDown(key)
        invalidate()
      }
      MotionEvent.ACTION_MOVE -> {
        for (index in 0 until event.pointerCount) {
          val pointer = event.getPointerId(index)
          val held = pressed[pointer] ?: continue
          if (held.kind != KeyKind.CHARACTER) continue
          // A finger sliding to another character key types that one instead.
          val under = nearestKey(event.getX(index), event.getY(index)) ?: continue
          if (under !== held && under.kind == KeyKind.CHARACTER) {
            pressed[pointer] = under
            listener?.onPreview(under.rect, displayText(under))
            invalidate()
          }
        }
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
        val key = pressed.remove(event.getPointerId(event.actionIndex))
        if (key != null) keyUp(key)
        invalidate()
      }
      MotionEvent.ACTION_CANCEL -> releaseAll()
    }
    return true
  }

  private fun nearestKey(x: Float, y: Float): Key? {
    var nearest: Key? = null
    var nearestDistance = Float.MAX_VALUE
    for (key in keys) {
      val dx = maxOf(key.rect.left - x, 0f, x - key.rect.right)
      val dy = maxOf(key.rect.top - y, 0f, y - key.rect.bottom)
      val distance = dx * dx + dy * dy
      if (distance < nearestDistance) {
        nearest = key
        nearestDistance = distance
      }
    }
    return nearest
  }

  private fun keyDown(key: Key) {
    listener?.onKeyDown(key.kind)
    when (key.kind) {
      KeyKind.CHARACTER -> listener?.onPreview(key.rect, displayText(key))
      KeyKind.SHIFT -> shiftTapped()
      KeyKind.MODE -> page = if (page == Page.LETTERS) Page.NUMBERS else Page.LETTERS
      KeyKind.PAGE_SWITCH -> page = if (page == Page.NUMBERS) Page.SYMBOLS else Page.NUMBERS
      KeyKind.DELETE -> {
        listener?.onDelete()
        stopDeleteRepeat()
        deleteStartedAt = SystemClock.uptimeMillis()
        deleteTicks = 0
        handler.postDelayed(deleteRepeat, DELETE_DELAY_MS)
      }
      KeyKind.INPUT_METHOD -> {
        inputMethodLongPressed = false
        handler.postDelayed(inputMethodLongPress, LONG_PRESS_MS)
      }
      KeyKind.SPACE, KeyKind.RETURN -> Unit
    }
  }

  private fun keyUp(key: Key) {
    when (key.kind) {
      KeyKind.CHARACTER -> commit(key)
      KeyKind.DELETE -> stopDeleteRepeat()
      KeyKind.INPUT_METHOD -> {
        handler.removeCallbacks(inputMethodLongPress)
        if (!inputMethodLongPressed) listener?.onSwitchInputMethod()
      }
      KeyKind.SPACE -> {
        listener?.onSpace()
        if (page != Page.LETTERS) page = Page.LETTERS
      }
      KeyKind.RETURN -> listener?.onReturn()
      KeyKind.SHIFT, KeyKind.MODE, KeyKind.PAGE_SWITCH -> Unit
    }
  }

  private fun commit(key: Key) {
    listener?.onPreview(null, null)
    val typed = displayText(key)
    // Shift is spent before the insert, so the service's auto-capitalization decides next.
    if (page == Page.LETTERS && shift == Shift.ON) shift = Shift.OFF
    listener?.onCharacter(typed)
    // As on the system keyboard, an apostrophe returns to the letters.
    if (page != Page.LETTERS && typed == "'") page = Page.LETTERS
  }

  private fun shiftTapped() {
    val now = SystemClock.uptimeMillis()
    shift = if (shift == Shift.ON && now - lastShiftTapAt < CAPS_LOCK_TAP_WINDOW_MS) {
      Shift.LOCKED
    } else if (shift == Shift.OFF) {
      Shift.ON
    } else {
      Shift.OFF
    }
    lastShiftTapAt = now
  }

  private fun stopDeleteRepeat() {
    handler.removeCallbacks(deleteRepeat)
  }

  companion object {
    const val SIDE_INSET_DP = 3f
    const val KEY_SPACING_DP = 6f
    const val ROW_SPACING_DP = 9f
    const val BOTTOM_INSET_DP = 6f
    const val ROW_HEIGHT_DP = 46f
    private const val SIDE_KEY_WIDTH = 1.3f
    private const val RETURN_KEY_WIDTH = 2.6f
    /** Backspace: first repeat after this hold, then every [DELETE_INTERVAL_MS]. */
    private const val DELETE_DELAY_MS = 500L
    private const val DELETE_INTERVAL_MS = 100L
    /** Held this long, backspace deletes whole words, one every two ticks. */
    private const val WORD_DELETE_AFTER_MS = 2_000L
    private const val CAPS_LOCK_TAP_WINDOW_MS = 300L
    private const val LONG_PRESS_MS = 500L

    val LETTER_ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").map { row -> row.map { it.toString() } }
    val NUMBER_ROWS = listOf(
      "1234567890".map { it.toString() },
      listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "\""),
    )
    val SYMBOL_ROWS = listOf(
      listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "="),
      listOf("_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•"),
    )
    val PUNCTUATION_ROW = listOf(".", ",", "?", "!", "'")

    /** The key area's height in dp: four rows, their gaps and the insets above and below. */
    fun heightDp(gapAboveDp: Float): Float = gapAboveDp + ROW_HEIGHT_DP * 4 + ROW_SPACING_DP * 3 + BOTTOM_INSET_DP
  }
}
