package app.codictate.dictation.engine.formatting

import app.codictate.dictation.PinnedFile

/**
 * S1-mini by Superwhisper, the optional English Formatting Model (ADR-0002): its selection
 * values, its writing styles and contexts, and its pinned GGUF. The Android counterpart of
 * `FormattingConfiguration` in `targets/codictateapp/S1MiniFormatter.swift`; the ids are the
 * App Group's values on iOS, so JS sends and reads the same strings.
 */
object S1Mini {
    const val MODEL_OFF = "off"
    const val MODEL_S1_MINI = "s1-mini"
    val MODELS = setOf(MODEL_OFF, MODEL_S1_MINI)

    /** `[Styling: ...]`. Default `semi-formal`: standard written English with contractions. */
    val STYLES = setOf("casual", "semi-casual", "semi-formal", "formal")
    const val DEFAULT_STYLE = "semi-formal"

    /** `[Context: ...]`. */
    val CONTEXTS = setOf("general", "email")
    const val DEFAULT_CONTEXT = "general"

    const val FILENAME = "s1-mini-q4_k_m.gguf"

    /** The upstream repository at a pinned commit, as on iOS; installed only if both match. */
    const val URL =
        "https://huggingface.co/superwhisper/s1-mini-GGUF/resolve/34add00a48a2e5d24e5a4ee5405a99620a3a240c/s1-mini-q4_k_m.gguf"
    val PINNED = PinnedFile(
        bytes = 484_219_808L,
        sha256 = "3b41ebe2502cbd03e811d5d16b022f5ab551eda58d62597d152f89535003c634",
    )
}
