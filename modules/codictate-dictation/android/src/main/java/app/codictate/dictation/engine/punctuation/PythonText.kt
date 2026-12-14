package app.codictate.dictation.engine.punctuation

import java.util.Locale

/**
 * The handful of Python `str` behaviours the ekko-pnc port depends on, matched exactly.
 * Port of `targets/codictateapp/PythonText.swift` (desktop `python-text.ts`).
 *
 * Python works on code points, so everything here works on code points (`Int`), never on
 * UTF-16 `Char`s. The character classes come from the platform's Unicode properties
 * (`java.lang.Character`, ICU on Android), which agree with Python 3.12.2's (Unicode 15.0) on
 * every code point both know, as the iOS port's stdlib properties do; whitespace and
 * titlecase come from tables Python generated (desktop scripts/generate-titlecase-table.py).
 */
internal object PythonText {

    /** Python `text.split()`: split on runs of Python whitespace, dropping empty ends. */
    fun split(text: String): List<String> {
        val words = ArrayList<String>()
        val current = StringBuilder()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            if (codePoint in WHITESPACE) {
                if (current.isNotEmpty()) {
                    words.add(current.toString())
                    current.setLength(0)
                }
            } else {
                current.appendCodePoint(codePoint)
            }
        }
        if (current.isNotEmpty()) words.add(current.toString())
        return words
    }

    /**
     * Python `c.isupper() or c.istitle()` for one code point: it has the Uppercase property
     * (which includes `Ⓐ` and Roman numerals, not only Lu) or is a titlecase letter (Lt).
     * `Character.isUpperCase(int)` is Lu or Other_Uppercase, which is the Uppercase property.
     */
    fun isUpperOrTitle(codePoint: Int): Boolean =
        Character.isUpperCase(codePoint) ||
            Character.getType(codePoint) == Character.TITLECASE_LETTER.toInt()

    /** Python `c.isalpha()` for one code point: categories Lu, Ll, Lt, Lm and Lo. */
    fun isAlpha(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.UPPERCASE_LETTER.toInt(),
        Character.LOWERCASE_LETTER.toInt(),
        Character.TITLECASE_LETTER.toInt(),
        Character.MODIFIER_LETTER.toInt(),
        Character.OTHER_LETTER.toInt(),
        -> true
        else -> false
    }

    /**
     * Python `c.title()` for one code point, with its special mappings (`ß` -> `Ss`,
     * `ǆ` -> `ǅ`). Anything else is its full uppercase mapping, as Swift's
     * `uppercaseMapping`: the root locale's, so no Turkish or Lithuanian rule applies.
     */
    fun title(codePoint: Int): String =
        TITLECASE_EXCEPTIONS[codePoint] ?: String(Character.toChars(codePoint)).uppercase(Locale.ROOT)

    // MARK: - Tables (Python 3.12.2, Unicode 15.0.0; desktop python-text-tables.ts)

    /** Every character Python's `str.split()` splits on (`str.isspace()`). */
    private val WHITESPACE: Set<Int> = hashSetOf(
        0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x001C, 0x001D, 0x001E, 0x001F, 0x0020, 0x0085,
        0x00A0, 0x1680, 0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008,
        0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000,
    )

    /**
     * Every code point whose Python `str.title()` differs from its `str.upper()`, with its
     * `str.title()`. For any other code point, the full uppercase mapping is the title case.
     */
    private val TITLECASE_EXCEPTIONS: Map<Int, String> = hashMapOf(
        0x00DF to "Ss", 0x01C4 to "ǅ", 0x01C5 to "ǅ", 0x01C6 to "ǅ",
        0x01C7 to "ǈ", 0x01C8 to "ǈ", 0x01C9 to "ǈ", 0x01CA to "ǋ",
        0x01CB to "ǋ", 0x01CC to "ǋ", 0x01F1 to "ǲ", 0x01F2 to "ǲ",
        0x01F3 to "ǲ", 0x0587 to "Եւ", 0x10D0 to "ა", 0x10D1 to "ბ",
        0x10D2 to "გ", 0x10D3 to "დ", 0x10D4 to "ე", 0x10D5 to "ვ",
        0x10D6 to "ზ", 0x10D7 to "თ", 0x10D8 to "ი", 0x10D9 to "კ",
        0x10DA to "ლ", 0x10DB to "მ", 0x10DC to "ნ", 0x10DD to "ო",
        0x10DE to "პ", 0x10DF to "ჟ", 0x10E0 to "რ", 0x10E1 to "ს",
        0x10E2 to "ტ", 0x10E3 to "უ", 0x10E4 to "ფ", 0x10E5 to "ქ",
        0x10E6 to "ღ", 0x10E7 to "ყ", 0x10E8 to "შ", 0x10E9 to "ჩ",
        0x10EA to "ც", 0x10EB to "ძ", 0x10EC to "წ", 0x10ED to "ჭ",
        0x10EE to "ხ", 0x10EF to "ჯ", 0x10F0 to "ჰ", 0x10F1 to "ჱ",
        0x10F2 to "ჲ", 0x10F3 to "ჳ", 0x10F4 to "ჴ", 0x10F5 to "ჵ",
        0x10F6 to "ჶ", 0x10F7 to "ჷ", 0x10F8 to "ჸ", 0x10F9 to "ჹ",
        0x10FA to "ჺ", 0x10FD to "ჽ", 0x10FE to "ჾ", 0x10FF to "ჿ",
        0x1F80 to "ᾈ", 0x1F81 to "ᾉ", 0x1F82 to "ᾊ", 0x1F83 to "ᾋ",
        0x1F84 to "ᾌ", 0x1F85 to "ᾍ", 0x1F86 to "ᾎ", 0x1F87 to "ᾏ",
        0x1F88 to "ᾈ", 0x1F89 to "ᾉ", 0x1F8A to "ᾊ", 0x1F8B to "ᾋ",
        0x1F8C to "ᾌ", 0x1F8D to "ᾍ", 0x1F8E to "ᾎ", 0x1F8F to "ᾏ",
        0x1F90 to "ᾘ", 0x1F91 to "ᾙ", 0x1F92 to "ᾚ", 0x1F93 to "ᾛ",
        0x1F94 to "ᾜ", 0x1F95 to "ᾝ", 0x1F96 to "ᾞ", 0x1F97 to "ᾟ",
        0x1F98 to "ᾘ", 0x1F99 to "ᾙ", 0x1F9A to "ᾚ", 0x1F9B to "ᾛ",
        0x1F9C to "ᾜ", 0x1F9D to "ᾝ", 0x1F9E to "ᾞ", 0x1F9F to "ᾟ",
        0x1FA0 to "ᾨ", 0x1FA1 to "ᾩ", 0x1FA2 to "ᾪ", 0x1FA3 to "ᾫ",
        0x1FA4 to "ᾬ", 0x1FA5 to "ᾭ", 0x1FA6 to "ᾮ", 0x1FA7 to "ᾯ",
        0x1FA8 to "ᾨ", 0x1FA9 to "ᾩ", 0x1FAA to "ᾪ", 0x1FAB to "ᾫ",
        0x1FAC to "ᾬ", 0x1FAD to "ᾭ", 0x1FAE to "ᾮ", 0x1FAF to "ᾯ",
        0x1FB2 to "Ὰͅ", 0x1FB3 to "ᾼ", 0x1FB4 to "Άͅ",
        0x1FB7 to "ᾼ͂", 0x1FBC to "ᾼ", 0x1FC2 to "Ὴͅ",
        0x1FC3 to "ῌ", 0x1FC4 to "Ήͅ", 0x1FC7 to "ῌ͂",
        0x1FCC to "ῌ", 0x1FF2 to "Ὼͅ", 0x1FF3 to "ῼ",
        0x1FF4 to "Ώͅ", 0x1FF7 to "ῼ͂", 0x1FFC to "ῼ",
        0xFB00 to "Ff", 0xFB01 to "Fi", 0xFB02 to "Fl",
        0xFB03 to "Ffi", 0xFB04 to "Ffl",
        0xFB05 to "St", 0xFB06 to "St", 0xFB13 to "Մն",
        0xFB14 to "Մե", 0xFB15 to "Մի", 0xFB16 to "Վն",
        0xFB17 to "Մխ",
    )

    /** A string's code points, as Python indexes it. */
    fun codePoints(text: String): IntArray = text.codePoints().toArray()

    /** Code points back to a string. */
    fun string(codePoints: IntArray, from: Int = 0, to: Int = codePoints.size): String =
        String(codePoints, from, to - from)
}
