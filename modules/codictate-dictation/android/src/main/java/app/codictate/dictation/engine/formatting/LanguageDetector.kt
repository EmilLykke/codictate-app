package app.codictate.dictation.engine.formatting

import android.content.Context
import android.os.Build
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLanguage

/** One text's language hypotheses: ISO 639-1 code to confidence (0 to 1). */
class LanguageHypotheses(val scores: Map<String, Float>) {
    /** The most confident language, or null when there is none. */
    val dominant: String? = scores.maxByOrNull { it.value }?.key

    fun score(language: String): Float = scores[language] ?: 0f

    /** The best score of any language but [language]. */
    fun bestOtherThan(language: String): Float =
        scores.filterKeys { it != language }.values.maxOrNull() ?: 0f
}

/** Identifies a text's language. Null: no answer (no detector, or it failed). Never throws. */
fun interface LanguageDetector {
    fun detect(text: String): LanguageHypotheses?
}

/**
 * The system's on-device language identification, `TextClassifier.detectLanguage` (API 29),
 * the counterpart of Apple's NaturalLanguage that the iOS gate uses. It is the platform's
 * TextClassifierService: Google's LangID model (CLD3's successor, in libtextclassifier) run
 * in Android System Intelligence on this phone, or in the ExtServices mainline module, never
 * the network. Nothing is bundled. Below API 29, or where a phone's text classifier is off
 * (NO_OP, no hypotheses), every transcript counts as not English and stays unformatted.
 *
 * Calls are binder calls into another process: never on the main thread.
 */
class SystemLanguageDetector(context: Context) : LanguageDetector {
    private val appContext = context.applicationContext

    private val classifier: TextClassifier? by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@lazy null
        appContext.getSystemService(TextClassificationManager::class.java)?.textClassifier
    }

    override fun detect(text: String): LanguageHypotheses? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val result = classifier?.detectLanguage(TextLanguage.Request.Builder(text).build()) ?: return null
            val scores = HashMap<String, Float>()
            for (index in 0 until result.localeHypothesisCount) {
                val locale = result.getLocale(index)
                val language = locale.language
                scores[language] = maxOf(scores[language] ?: 0f, result.getConfidenceScore(locale))
            }
            if (scores.isEmpty()) null else LanguageHypotheses(scores)
        } catch (error: Throwable) {
            null
        }
    }
}
