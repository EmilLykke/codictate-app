package app.codictate.dictation.engine.punctuation

/**
 * Why Punctuation Restoration failed. Never reaches the Host: [PunctuationRestorer] logs it
 * and hands back the text unchanged.
 */
internal class PunctuationException(message: String) : Exception(message)

/** One model run's output tensor: row-major scores of shape `[1, tokens, labels]`. */
internal class PunctuationLogits(val data: FloatArray, val dims: LongArray)

/**
 * A loaded Punctuation Model: what the Python reference holds as its tokenizer, ONNX session
 * and `id2label`. The real one is [EkkoPncModel]; a fake one tests the rest.
 */
internal interface PunctuationModel {
    /** `config.json`'s `id2label`, keyed by label id (`O`, `,`, `.|U`, ...). */
    val labels: Map<Int, String>

    /**
     * Tokenize whitespace words as one pretokenized sequence, exactly as the Python
     * `tokenizers` library does with `is_pretokenized=True`.
     */
    fun encode(words: List<String>): PretokenizedEncoding

    /**
     * One session run on a single sequence of at most 128 ids: `input_ids` of shape `[1, n]`
     * (int64) and an all-ones `attention_mask`. Gives the first output.
     */
    fun run(inputIds: LongArray): PunctuationLogits

    /** Frees the session. The model is unusable afterwards. */
    fun close() {}
}

/**
 * The port of ekko-pnc's Python reference: `Punctuator.__call__` from `ekko/pnc.py` in the
 * `ekko-stt[pnc]==0.1.2` wheel, by way of `targets/codictateapp/EkkoPnc.swift` (desktop
 * `ekko-pnc.ts`). Its output must be byte-identical to that reference on the same weights,
 * so every step follows the Python line for line, including its edge behaviour; the names
 * in brackets are the Python functions each piece mirrors. Changing it means bumping the pin
 * and regenerating desktop's parity fixture, not improving it here.
 *
 * Text is handled as code points, as Python does.
 *
 * Internal to the Punctuation Restorer: callers go through [PunctuationRestorer].
 */
internal object EkkoPnc {

    /** `Punctuator(max_length=128)`: the most tokens one model run sees. */
    const val MAX_LENGTH = 128

    /** `Punctuator(overlap_words=12)`: words of context shared by neighbouring windows. */
    const val OVERLAP_WORDS = 12

    /** One model run: the words it sees, and the slice of them whose predictions are kept. */
    data class Window(val contextStart: Int, val windowEnd: Int, val emitStart: Int, val emitEnd: Int)

    /**
     * Where the windows fall [`_punctuate_words_locked`]. The Python decides each window from
     * token counts alone, never from a prediction, so the whole sequence can be laid out
     * before the first model run; that is what lets the restorer size its timeout by window
     * count.
     */
    fun planWindows(model: PunctuationModel, words: List<String>): List<Window> {
        val encoding = model.encode(words)
        val tokenCounts = IntArray(words.size)
        var specialTokens = 0
        for (wordId in encoding.wordIds) {
            if (wordId != null) {
                tokenCounts[checkedWordIndex(wordId, words.size)] += 1
            } else {
                specialTokens += 1
            }
        }
        val prefix = IntArray(words.size + 1)
        for (index in tokenCounts.indices) prefix[index + 1] = prefix[index] + tokenCounts[index]

        fun maxWindowEnd(start: Int): Int {
            val tokenBudget = prefix[start] + MAX_LENGTH - specialTokens
            return minOf(
                words.size,
                start + MAX_LENGTH,
                maxOf(start + 1, bisectRight(prefix, tokenBudget) - 1),
            )
        }

        val windows = ArrayList<Window>()
        var nextWord = 0
        while (nextWord < words.size) {
            var contextStart = maxOf(0, nextWord - OVERLAP_WORDS)
            var windowEnd = maxWindowEnd(contextStart)
            if (windowEnd <= nextWord) {
                contextStart = nextWord
                windowEnd = maxWindowEnd(contextStart)
            }
            val finalWindow = windowEnd == words.size
            val emitEnd = if (finalWindow) windowEnd else maxOf(nextWord + 1, windowEnd - OVERLAP_WORDS)
            windows.add(Window(contextStart, windowEnd, nextWord, emitEnd))
            nextWord = emitEnd
        }
        return windows
    }

    /**
     * Punctuate whitespace words along a window plan [`punctuate_words`]: one model run per
     * window, in order, then the sentence-case pass. Throws on anything the Python would
     * raise on, and on a change in the number of words.
     */
    fun punctuateWords(model: PunctuationModel, words: List<String>, windows: List<Window>): List<String> {
        if (words.isEmpty()) return emptyList()
        val output = ArrayList<String>(words.size)
        for (window in windows) {
            val rendered = predictWindow(model, words.subList(window.contextStart, window.windowEnd))
            output += rendered.subList(window.emitStart - window.contextStart, window.emitEnd - window.contextStart)
        }
        if (output.size != words.size) {
            throw PunctuationException("PnC changed word cardinality: ${words.size} -> ${output.size}")
        }
        return stabilizeSentenceCase(output)
    }

    /** One model run over one window's words, rendered with their labels [`_predict_window`]. */
    private fun predictWindow(model: PunctuationModel, words: List<String>): List<String> {
        val encoding = model.encode(words)
        val ids = encoding.ids.copyOf(minOf(encoding.ids.size, MAX_LENGTH))
        val wordIds = encoding.wordIds.copyOf(minOf(encoding.wordIds.size, MAX_LENGTH))
        val predictions = argmaxRows(model.run(ids), ids.size)

        val rendered = ArrayList(words)
        val seen = HashSet<Int>()
        for ((index, wordId) in wordIds.withIndex()) {
            if (wordId == null || wordId in seen) continue
            seen.add(wordId)
            val prediction = predictions[index]
            val label = model.labels[prediction]
                ?: throw PunctuationException("PnC predicted label id $prediction, not in id2label")
            val labelPoints = PythonText.codePoints(label)
            val upper = labelPoints.size >= 2 &&
                labelPoints[labelPoints.size - 2] == '|'.code && labelPoints[labelPoints.size - 1] == 'U'.code
            val mark = if (upper) PythonText.string(labelPoints, 0, labelPoints.size - 2) else label
            val word = words[checkedWordIndex(wordId, words.size)]
            rendered[wordId] = (if (upper) capitalizeInitialPreservingCase(word) else word) +
                (if (mark == "O") "" else mark)
        }
        return rendered
    }

    /**
     * `logits[0].argmax(-1)` for the first `rows` tokens: numpy's argmax, which keeps the
     * first of equal maxima and treats NaN as the maximum.
     */
    private fun argmaxRows(logits: PunctuationLogits, rows: Int): IntArray {
        val dims = logits.dims
        if (dims.size != 3 || dims[0] < 1 || dims[1] < rows || dims[2] < 1 ||
            logits.data.size.toLong() < dims[1] * dims[2]
        ) {
            throw PunctuationException("PnC logits have shape ${dims.contentToString()} for $rows tokens")
        }
        val labels = dims[2].toInt()
        val predictions = IntArray(rows)
        for (row in 0 until rows) {
            val offset = row * labels
            var best = 0
            var bestValue = logits.data[offset]
            if (!bestValue.isNaN()) {
                for (label in 1 until labels) {
                    val value = logits.data[offset + label]
                    if (value.isNaN()) {
                        best = label
                        break
                    }
                    if (value > bestValue) {
                        best = label
                        bestValue = value
                    }
                }
            }
            predictions[row] = best
        }
        return predictions
    }

    /**
     * [`_capitalize_initial_preserving_case`] Title-case the first letter, unless the word
     * already holds an uppercase or titlecase character anywhere (`NATO`, `iPhone`, `DR`
     * stay).
     */
    fun capitalizeInitialPreservingCase(word: String): String {
        val points = PythonText.codePoints(word)
        if (points.any(PythonText::isUpperOrTitle)) return word
        val index = points.indexOfFirst(PythonText::isAlpha)
        if (index < 0) return word
        return PythonText.string(points, 0, index) + PythonText.title(points[index]) +
            PythonText.string(points, index + 1, points.size)
    }

    /**
     * [`_stabilize_sentence_case`] Capitalise the first word and every word after one ending
     * in `.`, `!` or `?`, except after an abbreviation like `f.eks.`. Like the Python, the
     * loop reads the words as they stood before it started (it iterates a slice copy), so a
     * word it capitalises is not re-read when deciding about the next one.
     */
    private fun stabilizeSentenceCase(words: List<String>): List<String> {
        if (words.isEmpty()) return words
        val rendered = ArrayList(words)
        rendered[0] = capitalizeInitialPreservingCase(rendered[0])
        val before = ArrayList(rendered.subList(0, rendered.size - 1))
        for ((index, word) in before.withIndex()) {
            if (word.isEmpty()) continue
            val last = word.codePointBefore(word.length)
            if ((last != '.'.code && last != '!'.code && last != '?'.code) || isAbbreviation(word)) continue
            rendered[index + 1] = capitalizeInitialPreservingCase(rendered[index + 1])
        }
        return rendered
    }

    /** A `.` with a letter on both sides somewhere inside the word (`f.eks.`, `i.e.`). */
    private fun isAbbreviation(word: String): Boolean {
        val points = PythonText.codePoints(word)
        if (points.size < 3) return false
        for (index in 1 until points.size - 1) {
            if (points[index] == '.'.code && PythonText.isAlpha(points[index - 1]) &&
                PythonText.isAlpha(points[index + 1])
            ) {
                return true
            }
        }
        return false
    }

    /** Python's `bisect_right` on a non-decreasing list. */
    private fun bisectRight(values: IntArray, target: Int): Int {
        var low = 0
        var high = values.size
        while (low < high) {
            val middle = (low + high) / 2
            if (target < values[middle]) high = middle else low = middle + 1
        }
        return low
    }

    /**
     * A tokenizer word id used as a list index. Python raises `IndexError` on one past the
     * end, so check it rather than crash.
     */
    private fun checkedWordIndex(wordId: Int, wordCount: Int): Int {
        if (wordId < 0 || wordId >= wordCount) {
            throw PunctuationException("PnC tokenizer gave word id $wordId for $wordCount words")
        }
        return wordId
    }
}
