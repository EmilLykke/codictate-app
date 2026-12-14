package app.codictate.dictation.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.animation.PathInterpolator

/**
 * The keyboard's colors, light or dark with the system (the input view is rebuilt when the
 * configuration changes, so nothing watches the night mode itself). The iOS keyboard's
 * roles (`KeyboardPalette` in `DictatePill.swift`) in an Android key style: character keys
 * lighter than the board, special keys a step darker, the Dictate button idle as one more
 * key, red while recording and the brand orange while transcribing.
 */
class KeyboardPalette private constructor(val isDark: Boolean) {
  val board: Int = if (isDark) 0xFF1B1C1F.toInt() else 0xFFE8EAED.toInt()
  val characterKey: Int = if (isDark) 0xFF3B3C40.toInt() else Color.WHITE
  val characterKeyPressed: Int = if (isDark) 0xFF2B2C30.toInt() else 0xFFD2D5DA.toInt()
  val specialKey: Int = if (isDark) 0xFF2A2B2F.toInt() else 0xFFC4C9D0.toInt()
  /** As on iOS, a pressed special key lights up to a character key's color. */
  val specialKeyPressed: Int = characterKey
  /** The dismiss glyph's press, which has no fill at rest. */
  val toolbarPressed: Int = if (isDark) 0x1FFFFFFF else 0x14000000
  /** Shift while on or locked. */
  val engagedKey: Int = if (isDark) 0xFFE8EAED.toInt() else Color.WHITE
  val engagedGlyph: Int = 0xFF1F1F1F.toInt()
  /** The keys' bottom edge, iOS's 1 pt shadow. */
  val keyShadow: Int = if (isDark) 0x66000000 else 0x40000000
  val label: Int = if (isDark) 0xFFE8EAED.toInt() else 0xFF1F1F1F.toInt()
  val secondaryLabel: Int = if (isDark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
  val separator: Int = if (isDark) 0x33FFFFFF else 0x26000000
  val dictateIdleFill: Int = characterKey
  val dictateRecordingFill: Int = if (isDark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
  val brandOrange: Int = 0xFFFF8C3C.toInt()
  val error: Int = if (isDark) 0xFFFF6B60.toInt() else 0xFFD93025.toInt()
  /** The current Speech Model's tile: the key fill tinted blue, as on iOS. */
  val selectedTile: Int = if (isDark) 0xFF43688D.toInt() else 0xFFDBEEFF.toInt()
  val selectedCheck: Int = if (isDark) 0xFF8AB4F8.toInt() else 0xFF1A73E8.toInt()

  companion object {
    fun of(context: Context): KeyboardPalette {
      val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
      return KeyboardPalette(night == Configuration.UI_MODE_NIGHT_YES)
    }
  }
}

/** Motion values, the iOS keyboard's (`KeyboardMotion`). Keys never animate. */
internal object KeyboardMotion {
  const val SPRING_MS = 300L
  const val PRESS_SCALE = 0.96f
  /** Swapped glyphs shrink to this, never to 0. */
  const val SWAP_SCALE = 0.25f
  const val COLOR_MS = 150L
  const val TEXT_IN_MS = 150L
  const val TEXT_OUT_MS = 200L
  const val TEXT_OUT_OFFSET_DP = 4f
  const val PANEL_IN_MS = 200L
  const val PANEL_OUT_MS = 150L
  const val PANEL_IN_OFFSET_DP = 8f
  const val PANEL_OUT_OFFSET_DP = 4f

  /** Strong ease-out (0.23, 1, 0.32, 1); never ease-in. */
  fun strongEaseOut() = PathInterpolator(0.23f, 1f, 0.32f, 1f)

  /** A critically damped spring's feel without overshoot. */
  fun spring() = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)

  /** "Remove animations" in the system's accessibility settings: fades only. */
  fun reduceMotion(context: Context): Boolean = try {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
  } catch (_: Exception) {
    false
  }
}

internal fun Context.dp(value: Float): Float = value * resources.displayMetrics.density

internal fun Context.sp(value: Float): Float =
  TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

/** The system sans serif at a weight (400 regular, 500 medium, 600 semibold). */
internal fun keyboardTypeface(weight: Int): Typeface =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
    Typeface.create(Typeface.DEFAULT, weight, false)
  } else if (weight >= 500) {
    Typeface.create("sans-serif-medium", Typeface.NORMAL)
  } else {
    Typeface.DEFAULT
  }
