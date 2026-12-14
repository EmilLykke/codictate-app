package app.codictate.dictation.engine.punctuation

import org.json.JSONArray
import org.json.JSONObject

/** What Python's `tokenizer.encode(words, is_pretokenized=True)` gives. */
internal class PretokenizedEncoding(
    /** `encoding.ids`, special tokens included. */
    val ids: LongArray,
    /** `encoding.word_ids`: the word each token belongs to, null for a special token. */
    val wordIds: Array<Int?>,
)

/**
 * ekko-pnc's tokenizer: a port of the Rust `tokenizers` library (0.22.2, what the Python
 * reference runs) for exactly the pipeline its `tokenizer.json` declares, encoding
 * pretokenized words the way `tokenizer.encode(words, is_pretokenized=True)` does. Port of
 * `targets/codictateapp/EkkoPncTokenizer.swift`:
 *
 * 1. Each word on its own: the added tokens (`[CLS]`, `[UNK]`, ...) are cut out of the raw
 *    word first, leftmost-longest, as tokens of their own.
 * 2. `BertNormalizer` on the rest, with the flags `tokenizer.json` sets.
 * 3. `BertPreTokenizer`: split on whitespace, then isolate every punctuation character.
 * 4. `WordPiece`, greedy longest match with `continuing_subword_prefix`, one `[UNK]` for a
 *    piece over `max_input_chars_per_word` code points or with no match.
 * 5. Every token of a word is tagged with the word's index; then `TemplateProcessing`'s
 *    single-sequence template adds the special tokens, tagged with none.
 *
 * Anything else in `tokenizer.json` (another normalizer, `lowercase` or `strip_accents`,
 * truncation, padding, an added token that is normalized or strips) is refused at load,
 * not approximated: this port is verified byte for byte only on the pinned file.
 *
 * Strings are compared with Kotlin `String` equality, which is code-unit equality and so the
 * same as Rust's byte equality (it never treats canonically equivalent spellings as one).
 */
internal class EkkoPncTokenizer(tokenizerJson: String) {

    private class AddedToken(val content: String, val utf8Length: Int, val id: Long)

    private val vocabulary: HashMap<String, Long>
    private val unknownId: Long
    private val continuingPrefix: String
    private val maxInputCharsPerWord: Int
    private val cleanText: Boolean
    private val handleChineseChars: Boolean
    /** Longest first, so the first match at a position is the leftmost-longest one. */
    private val addedTokens: List<AddedToken>
    /** The single-sequence template, resolved: special token ids, null where the words go. */
    private val template: List<Long?>

    init {
        val root = try {
            JSONObject(tokenizerJson)
        } catch (error: org.json.JSONException) {
            throw PunctuationException("PnC tokenizer.json is not a JSON object")
        }
        if (!isNull(root, "truncation") || !isNull(root, "padding")) {
            throw PunctuationException("PnC tokenizer.json sets truncation or padding")
        }

        // Normalizer
        val normalizer = root.opt("normalizer") as? JSONObject
        if (normalizer == null || normalizer.opt("type") != "BertNormalizer") {
            throw PunctuationException("PnC tokenizer.json has no BertNormalizer")
        }
        val lowercase = flag(normalizer, "lowercase")
        // `strip_accents: null` means "as lowercase".
        val stripAccents = if (isNull(normalizer, "strip_accents")) lowercase else flag(normalizer, "strip_accents")
        if (lowercase || stripAccents) {
            throw PunctuationException("PnC tokenizer.json lowercases or strips accents, which this port does not do")
        }
        cleanText = flag(normalizer, "clean_text")
        handleChineseChars = flag(normalizer, "handle_chinese_chars")

        // Pre-tokenizer
        if ((root.opt("pre_tokenizer") as? JSONObject)?.opt("type") != "BertPreTokenizer") {
            throw PunctuationException("PnC tokenizer.json has no BertPreTokenizer")
        }

        // Model
        val model = root.opt("model") as? JSONObject
        val vocab = model?.opt("vocab") as? JSONObject
        val unkToken = model?.opt("unk_token") as? String
        val prefix = model?.opt("continuing_subword_prefix") as? String
        val maxChars = (model?.opt("max_input_chars_per_word") as? Number)?.toInt()
        if (model == null || model.opt("type") != "WordPiece" || vocab == null || unkToken == null ||
            prefix == null || maxChars == null
        ) {
            throw PunctuationException("PnC tokenizer.json has no WordPiece model")
        }
        val vocabulary = HashMap<String, Long>(vocab.length() * 2)
        val keys = vocab.keys()
        while (keys.hasNext()) {
            val token = keys.next()
            val id = vocab.opt(token) as? Number
                ?: throw PunctuationException("PnC tokenizer.json has a malformed vocabulary entry")
            vocabulary[token] = id.toLong()
        }
        if (vocabulary.size != vocab.length()) {
            throw PunctuationException("PnC tokenizer.json vocabulary has colliding entries")
        }
        this.vocabulary = vocabulary
        unknownId = vocabulary[unkToken]
            ?: throw PunctuationException("PnC tokenizer.json vocabulary has no $unkToken")
        continuingPrefix = prefix
        maxInputCharsPerWord = maxChars

        // Added tokens
        val added = ArrayList<AddedToken>()
        val addedArray = root.opt("added_tokens") as? JSONArray
        if (addedArray != null) {
            for (index in 0 until addedArray.length()) {
                val token = addedArray.opt(index) as? JSONObject ?: continue
                val content = token.opt("content") as? String
                val id = (token.opt("id") as? Number)?.toLong()
                if (content.isNullOrEmpty() || id == null) {
                    throw PunctuationException("PnC tokenizer.json has a malformed added token")
                }
                for (option in listOf("normalized", "single_word", "lstrip", "rstrip")) {
                    if (boolValue(token.opt(option)) != false) {
                        throw PunctuationException(
                            "PnC tokenizer.json added token $content sets $option, which this port does not do",
                        )
                    }
                }
                added.add(AddedToken(content, content.toByteArray(Charsets.UTF_8).size, id))
            }
        }
        addedTokens = added.sortedByDescending { it.utf8Length }

        // Post-processor
        val processor = root.opt("post_processor") as? JSONObject
        val single = processor?.opt("single") as? JSONArray
        val specialTokens = processor?.opt("special_tokens") as? JSONObject
        if (processor == null || processor.opt("type") != "TemplateProcessing" || single == null ||
            specialTokens == null || (0 until single.length()).any { single.opt(it) !is JSONObject }
        ) {
            throw PunctuationException("PnC tokenizer.json has no single-sequence template")
        }
        val template = ArrayList<Long?>()
        for (index in 0 until single.length()) {
            val piece = single.getJSONObject(index)
            val special = piece.opt("SpecialToken") as? JSONObject
            if (special != null) {
                val name = special.opt("id") as? String
                val ids = name?.let { (specialTokens.opt(it) as? JSONObject)?.opt("ids") as? JSONArray }
                if (ids == null || (0 until ids.length()).any { ids.opt(it) !is Number }) {
                    throw PunctuationException("PnC tokenizer.json has no special token ${special.opt("id") ?: ""}")
                }
                for (slot in 0 until ids.length()) template.add((ids.opt(slot) as Number).toLong())
            } else if (piece.has("Sequence")) {
                template.add(null)
            } else {
                throw PunctuationException("PnC tokenizer.json has an unknown template piece")
            }
        }
        if (template.count { it == null } != 1) {
            throw PunctuationException("PnC tokenizer.json has no single-sequence template")
        }
        this.template = template
    }

    /** `tokenizer.encode(words, is_pretokenized=True)`. */
    fun encode(words: List<String>): PretokenizedEncoding {
        val ids = ArrayList<Long>()
        val wordIds = ArrayList<Int?>()
        for (slot in template) {
            if (slot != null) {
                ids.add(slot)
                wordIds.add(null)
                continue
            }
            for ((index, word) in words.withIndex()) {
                for (id in encodeWord(PythonText.codePoints(word))) {
                    ids.add(id)
                    wordIds.add(index)
                }
            }
        }
        return PretokenizedEncoding(ids.toLongArray(), wordIds.toTypedArray())
    }

    // MARK: - One word

    /** [`AddedVocabulary::extract_and_normalize`] then the pre-tokenizer and the model. */
    private fun encodeWord(word: IntArray): List<Long> {
        val ids = ArrayList<Long>()
        val pending = ArrayList<Int>()
        var index = 0
        while (index < word.size) {
            val match = addedToken(word, index)
            if (match != null) {
                ids += encodePlain(pending.toIntArray())
                pending.clear()
                ids.add(match.first.id)
                index += match.second
            } else {
                pending.add(word[index])
                index += 1
            }
        }
        ids += encodePlain(pending.toIntArray())
        return ids
    }

    /**
     * The longest added token starting at `index`, and its length in code points: take code
     * points until they hold at least the token's UTF-8 length, then compare.
     */
    private fun addedToken(word: IntArray, index: Int): Pair<AddedToken, Int>? {
        for (token in addedTokens) {
            var bytes = 0
            var end = index
            while (bytes < token.utf8Length && end < word.size) {
                bytes += utf8Length(word[end])
                end += 1
            }
            if (bytes == token.utf8Length && PythonText.string(word, index, end) == token.content) {
                return token to (end - index)
            }
        }
        return null
    }

    /** A stretch of a word with no added token in it: normalize, pre-tokenize, WordPiece. */
    private fun encodePlain(text: IntArray): List<Long> {
        if (text.isEmpty()) return emptyList()
        return preTokenize(normalize(text)).flatMap(::wordPiece)
    }

    /** [`BertNormalizer::normalize`] with `lowercase` and `strip_accents` off. */
    private fun normalize(text: IntArray): IntArray {
        val normalized = ArrayList<Int>(text.size)
        for (codePoint in text) {
            var character = codePoint
            if (cleanText) {
                // [`do_clean_text`]
                if (codePoint == 0 || codePoint == 0xFFFD || isControl(codePoint)) continue
                if (isWhitespace(codePoint)) character = ' '.code
            }
            if (handleChineseChars && isChineseChar(character)) {
                // [`do_handle_chinese_chars`]
                normalized.add(' '.code)
                normalized.add(character)
                normalized.add(' '.code)
            } else {
                normalized.add(character)
            }
        }
        return normalized.toIntArray()
    }

    /** [`BertPreTokenizer`]: split on whitespace (removed), then on punctuation (isolated). */
    private fun preTokenize(text: IntArray): List<IntArray> {
        val pieces = ArrayList<IntArray>()
        val current = ArrayList<Int>()
        for (codePoint in text) {
            if (isRustWhitespace(codePoint)) {
                if (current.isNotEmpty()) pieces.add(current.toIntArray())
                current.clear()
            } else if (isBertPunctuation(codePoint)) {
                if (current.isNotEmpty()) pieces.add(current.toIntArray())
                pieces.add(intArrayOf(codePoint))
                current.clear()
            } else {
                current.add(codePoint)
            }
        }
        if (current.isNotEmpty()) pieces.add(current.toIntArray())
        return pieces
    }

    /** [`WordPiece::tokenize`] on one pre-token. */
    private fun wordPiece(piece: IntArray): List<Long> {
        if (piece.size > maxInputCharsPerWord) return listOf(unknownId)
        val ids = ArrayList<Long>()
        var start = 0
        while (start < piece.size) {
            var end = piece.size
            var match: Long? = null
            while (start < end) {
                val body = PythonText.string(piece, start, end)
                val candidate = if (start > 0) continuingPrefix + body else body
                val id = vocabulary[candidate]
                if (id != null) {
                    match = id
                    break
                }
                end -= 1
            }
            if (match == null) return listOf(unknownId)
            ids.add(match)
            start = end
        }
        return ids
    }

    private companion object {
        fun utf8Length(codePoint: Int): Int = when {
            codePoint < 0x80 -> 1
            codePoint < 0x800 -> 2
            codePoint < 0x10000 -> 3
            else -> 4
        }

        /** The key is present and JSON `null` (a missing key is not null). */
        fun isNull(json: JSONObject, key: String): Boolean = json.has(key) && json.opt(key) == JSONObject.NULL

        /** A JSON boolean (or number, as `NSNumber` reads one), else null. */
        fun boolValue(value: Any?): Boolean? = when (value) {
            is Boolean -> value
            is Number -> value.toDouble() != 0.0
            else -> null
        }

        fun flag(json: JSONObject, key: String): Boolean =
            boolValue(json.opt(key)) ?: throw PunctuationException("PnC tokenizer.json normalizer has no $key")

        // MARK: - Character classes, exactly as tokenizers 0.22.2 has them

        /** [`bert::is_whitespace`]: `\t`, `\n`, `\r` or Rust `char::is_whitespace`. */
        fun isWhitespace(value: Int): Boolean = isRustWhitespace(value)

        /**
         * Rust `char::is_whitespace`: the Unicode White_Space property. Unlike Python's
         * `str.isspace()`, U+001C to U+001F are not in it.
         */
        fun isRustWhitespace(value: Int): Boolean = when (value) {
            in 0x0009..0x000D, 0x0020, 0x0085, 0x00A0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029,
            0x202F, 0x205F, 0x3000,
            -> true
            else -> false
        }

        /**
         * [`bert::is_control`]: unicode_categories 0.1.1's `is_other` (Cc, Cf and Co from its
         * own, older Unicode tables; never Cn), except `\t`, `\n` and `\r`.
         */
        fun isControl(value: Int): Boolean = when (value) {
            0x0009, 0x000A, 0x000D -> false
            in 0x0000..0x001F, in 0x007F..0x009F -> true
            in 0xE000..0xF8FF, in 0xF0000..0xFFFFD, in 0x100000..0x10FFFD -> true
            else -> contains(OTHER_FORMAT, value)
        }

        /** [`bert::is_chinese_char`]. */
        fun isChineseChar(value: Int): Boolean = when (value) {
            in 0x4E00..0x9FFF, in 0x3400..0x4DBF, in 0x20000..0x2A6DF, in 0x2A700..0x2B73F,
            in 0x2B740..0x2B81F, in 0x2B920..0x2CEAF, in 0xF900..0xFAFF, in 0x2F800..0x2FA1F,
            -> true
            else -> false
        }

        /**
         * [`is_bert_punc`]: ASCII punctuation (symbols included) or unicode_categories 0.1.1's
         * `is_punctuation` (Pc, Pd, Pe, Pf, Pi, Po, Ps from its own tables).
         */
        fun isBertPunctuation(value: Int): Boolean = when (value) {
            in 0x21..0x2F, in 0x3A..0x40, in 0x5B..0x60, in 0x7B..0x7E -> true
            else -> contains(PUNCTUATION, value)
        }

        /** `ranges` is sorted pairs of inclusive bounds: `[low0, high0, low1, high1, ...]`. */
        fun contains(ranges: IntArray, value: Int): Boolean {
            var low = 0
            var high = ranges.size / 2
            while (low < high) {
                val middle = (low + high) / 2
                if (ranges[middle * 2 + 1] < value) low = middle + 1 else high = middle
            }
            return low < ranges.size / 2 && ranges[low * 2] <= value && value <= ranges[low * 2 + 1]
        }

        /** unicode_categories 0.1.1 `OTHER_FORMAT` (Cf), as sorted ranges. */
        val OTHER_FORMAT = intArrayOf(
            0x00AD, 0x00AD, 0x0600, 0x0605, 0x061C, 0x061C, 0x06DD, 0x06DD, 0x070F, 0x070F,
            0x180E, 0x180E, 0x200B, 0x200F, 0x202A, 0x202E, 0x2060, 0x2064, 0x2066, 0x206F,
            0xFEFF, 0xFEFF, 0xFFF9, 0xFFFB, 0x110BD, 0x110BD, 0x1BCA0, 0x1BCA3, 0x1D173, 0x1D17A,
            0xE0001, 0xE0001, 0xE0020, 0xE007F,
        )

        /** unicode_categories 0.1.1 `PUNCTUATION_*` (all P categories), as sorted ranges. */
        val PUNCTUATION = intArrayOf(
            0x0021, 0x0023, 0x0025, 0x002A, 0x002C, 0x002F, 0x003A, 0x003B, 0x003F, 0x0040,
            0x005B, 0x005D, 0x005F, 0x005F, 0x007B, 0x007B, 0x007D, 0x007D, 0x00A1, 0x00A1,
            0x00A7, 0x00A7, 0x00AB, 0x00AB, 0x00B6, 0x00B7, 0x00BB, 0x00BB, 0x00BF, 0x00BF,
            0x037E, 0x037E, 0x0387, 0x0387, 0x055A, 0x055F, 0x0589, 0x058A, 0x05BE, 0x05BE,
            0x05C0, 0x05C0, 0x05C3, 0x05C3, 0x05C6, 0x05C6, 0x05F3, 0x05F4, 0x0609, 0x060A,
            0x060C, 0x060D, 0x061B, 0x061B, 0x061E, 0x061F, 0x066A, 0x066D, 0x06D4, 0x06D4,
            0x0700, 0x070D, 0x07F7, 0x07F9, 0x0830, 0x083E, 0x085E, 0x085E, 0x0964, 0x0965,
            0x0970, 0x0970, 0x0AF0, 0x0AF0, 0x0DF4, 0x0DF4, 0x0E4F, 0x0E4F, 0x0E5A, 0x0E5B,
            0x0F04, 0x0F12, 0x0F14, 0x0F14, 0x0F3A, 0x0F3D, 0x0F85, 0x0F85, 0x0FD0, 0x0FD4,
            0x0FD9, 0x0FDA, 0x104A, 0x104F, 0x10FB, 0x10FB, 0x1360, 0x1368, 0x1400, 0x1400,
            0x166D, 0x166E, 0x169B, 0x169C, 0x16EB, 0x16ED, 0x1735, 0x1736, 0x17D4, 0x17D6,
            0x17D8, 0x17DA, 0x1800, 0x180A, 0x1944, 0x1945, 0x1A1E, 0x1A1F, 0x1AA0, 0x1AA6,
            0x1AA8, 0x1AAD, 0x1B5A, 0x1B60, 0x1BFC, 0x1BFF, 0x1C3B, 0x1C3F, 0x1C7E, 0x1C7F,
            0x1CC0, 0x1CC7, 0x1CD3, 0x1CD3, 0x2010, 0x2027, 0x2030, 0x2043, 0x2045, 0x2051,
            0x2053, 0x205E, 0x207D, 0x207E, 0x208D, 0x208E, 0x2308, 0x230B, 0x2329, 0x232A,
            0x2768, 0x2775, 0x27C5, 0x27C6, 0x27E6, 0x27EF, 0x2983, 0x2998, 0x29D8, 0x29DB,
            0x29FC, 0x29FD, 0x2CF9, 0x2CFC, 0x2CFE, 0x2CFF, 0x2D70, 0x2D70, 0x2E00, 0x2E2E,
            0x2E30, 0x2E42, 0x3001, 0x3003, 0x3008, 0x3011, 0x3014, 0x301F, 0x3030, 0x3030,
            0x303D, 0x303D, 0x30A0, 0x30A0, 0x30FB, 0x30FB, 0xA4FE, 0xA4FF, 0xA60D, 0xA60F,
            0xA673, 0xA673, 0xA67E, 0xA67E, 0xA6F2, 0xA6F7, 0xA874, 0xA877, 0xA8CE, 0xA8CF,
            0xA8F8, 0xA8FA, 0xA8FC, 0xA8FC, 0xA92E, 0xA92F, 0xA95F, 0xA95F, 0xA9C1, 0xA9CD,
            0xA9DE, 0xA9DF, 0xAA5C, 0xAA5F, 0xAADE, 0xAADF, 0xAAF0, 0xAAF1, 0xABEB, 0xABEB,
            0xFD3E, 0xFD3F, 0xFE10, 0xFE19, 0xFE30, 0xFE52, 0xFE54, 0xFE61, 0xFE63, 0xFE63,
            0xFE68, 0xFE68, 0xFE6A, 0xFE6B, 0xFF01, 0xFF03, 0xFF05, 0xFF0A, 0xFF0C, 0xFF0F,
            0xFF1A, 0xFF1B, 0xFF1F, 0xFF20, 0xFF3B, 0xFF3D, 0xFF3F, 0xFF3F, 0xFF5B, 0xFF5B,
            0xFF5D, 0xFF5D, 0xFF5F, 0xFF65, 0x10100, 0x10102, 0x1039F, 0x1039F, 0x103D0, 0x103D0,
            0x1056F, 0x1056F, 0x10857, 0x10857, 0x1091F, 0x1091F, 0x1093F, 0x1093F,
            0x10A50, 0x10A58, 0x10A7F, 0x10A7F, 0x10AF0, 0x10AF6, 0x10B39, 0x10B3F,
            0x10B99, 0x10B9C, 0x11047, 0x1104D, 0x110BB, 0x110BC, 0x110BE, 0x110C1,
            0x11140, 0x11143, 0x11174, 0x11175, 0x111C5, 0x111C9, 0x111CD, 0x111CD,
            0x111DB, 0x111DB, 0x111DD, 0x111DF, 0x11238, 0x1123D, 0x112A9, 0x112A9,
            0x114C6, 0x114C6, 0x115C1, 0x115D7, 0x11641, 0x11643, 0x1173C, 0x1173E,
            0x12470, 0x12474, 0x16A6E, 0x16A6F, 0x16AF5, 0x16AF5, 0x16B37, 0x16B3B,
            0x16B44, 0x16B44, 0x1BC9F, 0x1BC9F, 0x1DA87, 0x1DA8B,
        )
    }
}
