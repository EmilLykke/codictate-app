package app.codictate.dictation.keyboard

/**
 * The keyboard's text rules, the ones `KeyboardViewController.swift` applies on iOS. Pure,
 * so they read the text before the cursor and decide; the service does the editing.
 */
internal object KeyboardText {
  /** Characters a transcript may open with that never get a space before them. */
  private const val CLOSING_PUNCTUATION = ",.!?;:)]}'\"’”%…"

  /**
   * A Dictation turn's transcript with one space before it when it would otherwise run into
   * the text before the cursor ("fedt!How"), as system dictation does. No space after it,
   * and none before a transcript that opens with closing punctuation.
   */
  fun spacedForInsertion(text: String, before: CharSequence): String {
    val last = before.lastOrNull() ?: return text
    val first = text.firstOrNull() ?: return text
    if (last.isWhitespace() || first.isWhitespace() || first in CLOSING_PUNCTUATION) return text
    return " $text"
  }

  /** A letter or digit followed by exactly the one space just typed: double space ends a sentence. */
  fun endsWithWordAndSpace(before: CharSequence): Boolean {
    if (before.lastOrNull() != ' ') return false
    val previous = before.getOrNull(before.length - 2) ?: return false
    return previous.isLetterOrDigit()
  }

  /**
   * How many characters "delete word" removes: the whitespace right before the cursor, then
   * the word before it. At least one.
   */
  fun wordDeleteLength(before: CharSequence): Int {
    var index = before.length
    while (index > 0 && before[index - 1].isWhitespace()) index -= 1
    while (index > 0 && !before[index - 1].isWhitespace()) index -= 1
    return maxOf(before.length - index, 1)
  }
}
