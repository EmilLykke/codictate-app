package app.codictate.dictation.engine.formatting

import android.icu.text.BreakIterator
import app.codictate.dictation.SpeechModel
import java.util.Locale

/**
 * Runs S1-mini on one transcript: the English gate, chunking and the runner. The port of
 * `S1MiniFormatter` in `targets/codictateapp/S1MiniFormatter.swift`, with the same limits and
 * thresholds. Never decides whether S1-mini is selected; the Formatting Manager does.
 */
class S1MiniFormatter(
    private val runner: S1MiniRunner,
    private val detector: LanguageDetector,
) {
    /** Why S1-mini must not touch [transcript], or null when it may. */
    fun ineligibilityReason(transcript: String, languageId: String): String? =
        protocolReason(transcript) ?: languageReason(transcript, languageId)

    /** The part of [ineligibilityReason] that must pass before S1-mini sees [transcript]. Instant. */
    fun protocolReason(transcript: String): String? =
        if (transcript.contains("<|") || transcript.contains("|>")) "transcript holds protocol tokens" else null

    /**
     * The English gate's part of [ineligibilityReason]: binder calls to the system's language
     * detector, about 200 ms for a sentence on the moto g06 power under Auto-detect, instant for
     * a picked language.
     */
    fun languageReason(transcript: String, languageId: String): String? =
        if (EnglishGate.isConfidentEnglish(transcript, languageId, detector)) null else "not confidently English"

    /** Whether [languageReason] asks the detector (Auto-detect), rather than answering at once. */
    fun languageGateDetects(languageId: String): Boolean = languageId == SpeechModel.AUTOMATIC_LANGUAGE_ID

    /**
     * The cleaned transcript; an empty string is a successful cleanup with no output. Throws
     * when any chunk fails, so the caller keeps the transcript.
     */
    suspend fun format(transcript: String, modelPath: String, style: String, context: String): String {
        val cleaned = ArrayList<String>()
        for (chunk in chunks(transcript)) cleaned += runner.format(chunk, modelPath, style, context)
        return cleaned.filter { it.isNotEmpty() }.joinToString("\n\n")
    }

    companion object {
        private const val CHUNK_LIMIT = 2_800

        /** Sentences packed into chunks of at most 2,800 characters; a longer sentence is cut at words. */
        fun chunks(text: String): List<String> {
            if (text.length <= CHUNK_LIMIT) return listOf(text)
            val pieces = ArrayList<String>()
            for (raw in sentences(text)) {
                val sentence = raw.trim()
                if (sentence.length <= CHUNK_LIMIT) {
                    pieces += sentence
                    continue
                }
                var current = StringBuilder()
                for (word in sentence.split(WHITESPACE).filter { it.isNotEmpty() }) {
                    if (current.length + word.length + 1 > CHUNK_LIMIT && current.isNotEmpty()) {
                        pieces += current.toString()
                        current = StringBuilder()
                    }
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                }
                if (current.isNotEmpty()) pieces += current.toString()
            }
            val chunks = ArrayList<String>()
            for (piece in pieces) {
                val last = chunks.lastOrNull()
                if (last != null && last.length + piece.length + 1 <= CHUNK_LIMIT) {
                    chunks[chunks.size - 1] = "$last $piece"
                } else if (piece.isNotEmpty()) {
                    chunks += piece
                }
            }
            return chunks.ifEmpty { listOf(text) }
        }

        internal fun sentences(text: String): List<String> {
            val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
            iterator.setText(text)
            val out = ArrayList<String>()
            var start = iterator.first()
            var end = iterator.next()
            while (end != BreakIterator.DONE) {
                out += text.substring(start, end)
                start = end
                end = iterator.next()
            }
            return out
        }

        internal val WHITESPACE = Regex("\\s+")
    }
}

/**
 * Whether a transcript is confidently English, the port of `S1MiniFormatter.isConfidentEnglish`
 * on iOS. A transcript picked as English (`en`) always is; any other picked language never is;
 * Auto-detect (Parakeet V3 and Fluid Speech Pro included) asks the [LanguageDetector]: the
 * whole text must be English with a clear margin, no sentence may be confidently Danish, and
 * no window of 4 to 6 words may be either, since code-switching often happens inside one
 * unpunctuated sentence. Mixed or uncertain text stays raw (ADR-0002); so does every text
 * when the detector gives no answer.
 *
 * One difference from iOS: Android's detector splits short Danish between Danish and
 * Norwegian (`kan du hente børnene i børnehaven klokken fire` scores no 0.50, da 0.49), so
 * the sentence and window checks count Danish and Norwegian together.
 */
object EnglishGate {
    fun isConfidentEnglish(text: String, languageId: String, detector: LanguageDetector): Boolean {
        if (languageId == "en") return true
        if (languageId != SpeechModel.AUTOMATIC_LANGUAGE_ID) return false

        val words = words(text)
        if (words.size < 4 || letterCount(text) < 20) return false

        val document = detector.detect(text) ?: return false
        val english = document.score(ENGLISH)
        if (document.dominant != ENGLISH || english < 0.75f || english - document.bestOtherThan(ENGLISH) < 0.20f) {
            return false
        }

        // A dominant whole-document score can hide a substantial Danish sentence in otherwise
        // English text. Keep mixed dictation raw rather than partially clean it.
        for (sentence in S1MiniFormatter.sentences(text)) {
            if (words(sentence).size < 3 || letterCount(sentence) < 12) continue
            val hypotheses = detector.detect(sentence) ?: continue
            if (isConfidentlyDanish(hypotheses, minimum = 0.55f, margin = 0.20f)) return false
        }

        // Overlapping word windows: code-switching inside one unpunctuated sentence.
        for (start in 0..(words.size - 4)) {
            val window = words.subList(start, minOf(words.size, start + 6)).joinToString(" ")
            val hypotheses = detector.detect(window) ?: continue
            if (isConfidentlyDanish(hypotheses, minimum = 0.65f, margin = 0.30f)) return false
        }
        return true
    }

    private const val ENGLISH = "en"

    /** Danish, and the Norwegian Android's detector mistakes short Danish for. */
    private val DANISH = setOf("da", "no", "nb")

    /** iOS's rule (dominant, at least [minimum], [margin] over English), Danish and Norwegian as one. */
    private fun isConfidentlyDanish(hypotheses: LanguageHypotheses, minimum: Float, margin: Float): Boolean {
        val danish = DANISH.sumOf { hypotheses.score(it).toDouble() }.toFloat()
        val bestOther = hypotheses.scores.filterKeys { it !in DANISH }.values.maxOrNull() ?: 0f
        return danish > bestOther && danish >= minimum && danish - hypotheses.score(ENGLISH) >= margin
    }

    private fun words(text: String): List<String> =
        text.split(S1MiniFormatter.WHITESPACE).filter { word -> word.any { isLetter(it) } }

    private fun letterCount(text: String): Int {
        var count = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (isLetter(codePoint)) count += 1
            index += Character.charCount(codePoint)
        }
        return count
    }

    /** Foundation's `CharacterSet.letters`: Unicode letters and marks. */
    private fun isLetter(char: Char): Boolean = isLetter(char.code)

    private fun isLetter(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
        Character.MODIFIER_LETTER, Character.OTHER_LETTER,
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
        else -> false
    }
}
