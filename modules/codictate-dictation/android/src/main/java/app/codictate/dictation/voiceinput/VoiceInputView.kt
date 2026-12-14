package app.codictate.dictation.voiceinput

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.codictate.dictation.keyboard.DictatePillView
import app.codictate.dictation.keyboard.DismissView
import app.codictate.dictation.keyboard.KeyboardMotion
import app.codictate.dictation.keyboard.KeyboardPalette
import app.codictate.dictation.keyboard.dp
import app.codictate.dictation.keyboard.keyboardTypeface

/** What the Voice input panel shows. */
internal sealed class VoiceInputViewState {
  data object Starting : VoiceInputViewState()
  data object Recording : VoiceInputViewState()
  data object Processing : VoiceInputViewState()
  data object Delivered : VoiceInputViewState()
  /** One short line; [action] makes it tappable (open Codictate for the microphone). */
  data class Error(val message: String, val action: (() -> Unit)? = null) : VoiceInputViewState()
}

/**
 * The Voice input panel: the Codictate keyboard's Dictate button ([DictatePillView], red with
 * live level bars while recording, orange while transcribing) alone in the middle of a quiet
 * board, with the Speech Model's name and one line under it, and the dismiss glyph at the top
 * left. Tapping the button stops; the dismiss glyph cancels. Used by the Codictate keyboard's
 * voice mode and by [VoiceInputActivity] ([roundedTop] for the activity's sheet).
 */
@SuppressLint("ViewConstructor")
internal class VoiceInputView(
  context: Context,
  val palette: KeyboardPalette,
  roundedTop: Boolean,
) : ViewGroup(context) {
  val pill = DictatePillView(context, palette)
  val dismiss = DismissView(context, palette)
  private val modelLabel = label(palette.secondaryLabel, 13f, 500)
  private val statusLabel = label(palette.secondaryLabel, 13f, 400)
  private var statusAction: (() -> Unit)? = null
  private var bottomInset = 0
  private val panelHeight = context.dp(PANEL_DP)
  private val pillScale = 1.4f

  init {
    background = GradientDrawable().apply {
      setColor(palette.board)
      if (roundedTop) {
        val radius = context.dp(16f)
        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
      }
    }
    dismiss.contentDescription = "Cancel voice input"
    pill.scaleX = pillScale
    pill.scaleY = pillScale
    statusLabel.setOnClickListener { statusAction?.invoke() }
    statusLabel.isClickable = false
    addView(dismiss)
    addView(pill)
    addView(modelLabel)
    addView(statusLabel)
    isClickable = true

    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
      val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
      if (bottom != bottomInset) {
        bottomInset = bottom
        requestLayout()
      }
      insets
    }
  }

  fun setSpeechModelName(name: String) {
    modelLabel.text = name
  }

  fun apply(state: VoiceInputViewState) {
    pill.setMode(
      when (state) {
        VoiceInputViewState.Starting, is VoiceInputViewState.Error -> DictatePillView.Mode.IDLE
        VoiceInputViewState.Recording -> DictatePillView.Mode.RECORDING
        VoiceInputViewState.Processing -> DictatePillView.Mode.PROCESSING
        VoiceInputViewState.Delivered -> DictatePillView.Mode.DONE
      },
    )
    pill.contentDescription = when (state) {
      VoiceInputViewState.Recording -> "Stop dictation"
      is VoiceInputViewState.Error -> "Try again"
      else -> pill.contentDescription
    }
    val (text, color) = when (state) {
      VoiceInputViewState.Starting -> "" to palette.secondaryLabel
      VoiceInputViewState.Recording -> "Tap to stop" to palette.secondaryLabel
      VoiceInputViewState.Processing -> "Transcribing" to palette.secondaryLabel
      VoiceInputViewState.Delivered -> "" to palette.secondaryLabel
      is VoiceInputViewState.Error -> state.message to palette.error
    }
    statusAction = (state as? VoiceInputViewState.Error)?.action
    statusLabel.isClickable = statusAction != null
    statusLabel.setTextColor(color)
    if (statusLabel.text.toString() != text) {
      statusLabel.text = text
      statusLabel.contentDescription = text
      if (text.isNotEmpty()) {
        statusLabel.alpha = 0f
        statusLabel.animate().alpha(1f).setDuration(KeyboardMotion.TEXT_IN_MS).start()
        if (state is VoiceInputViewState.Error) announceForAccessibility(text)
      }
    }
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val width = MeasureSpec.getSize(widthMeasureSpec)
    val height = panelHeight.toInt() + bottomInset
    val labelWidth = MeasureSpec.makeMeasureSpec((width - context.dp(48f).toInt()).coerceAtLeast(0), MeasureSpec.EXACTLY)
    val labelHeight = MeasureSpec.makeMeasureSpec(context.dp(LABEL_DP).toInt(), MeasureSpec.EXACTLY)
    modelLabel.measure(labelWidth, labelHeight)
    statusLabel.measure(labelWidth, labelHeight)
    setMeasuredDimension(width, height)
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val width = r - l
    val strip = context.dp(STRIP_DP)
    dismiss.layout(0, 0, context.dp(60f).toInt(), strip.toInt())
    dismiss.glyphBox.set(context.dp(8f), 0f, context.dp(52f), strip)

    // DictatePillView draws its capsule at its right, 8 dp in: a view of capsule + 16 dp
    // centers it. Scaled up from its center, so it stays centered.
    val pillWidth = context.dp(60f + 16f).toInt()
    val pillHeight = context.dp(PILL_DP).toInt()
    val pillTop = context.dp(36f).toInt()
    val pillLeft = (width - pillWidth) / 2
    pill.layout(pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight)

    val labelLeft = (width - modelLabel.measuredWidth) / 2
    val modelTop = pillTop + pillHeight + context.dp(10f).toInt()
    modelLabel.layout(labelLeft, modelTop, labelLeft + modelLabel.measuredWidth, modelTop + modelLabel.measuredHeight)
    val statusTop = modelTop + modelLabel.measuredHeight
    statusLabel.layout(labelLeft, statusTop, labelLeft + statusLabel.measuredWidth, statusTop + statusLabel.measuredHeight)
  }

  private fun label(color: Int, sizeSp: Float, weight: Int) = TextView(context).apply {
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    typeface = keyboardTypeface(weight)
    gravity = Gravity.CENTER
    maxLines = 1
    isSingleLine = true
    ellipsize = TextUtils.TruncateAt.END
  }

  private companion object {
    const val PANEL_DP = 176f
    const val STRIP_DP = 44f
    const val PILL_DP = 56f
    const val LABEL_DP = 22f
  }
}
