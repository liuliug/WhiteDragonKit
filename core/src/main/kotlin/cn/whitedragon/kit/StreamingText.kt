package cn.whitedragon.kit

/** Incremental scanner for WhiteDragonPet's [mood:...] protocol, also at sentence boundaries. */
class MoodStream(
    private val onText: (String) -> Unit,
    private val onMood: (Mood) -> Unit
) {
    private val candidate = StringBuilder()
    private var leading = true
    private var ended = false
    private var skippingKey = false

    fun feed(chunk: String) {
        check(!ended)
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                onText(plain.toString())
                plain.clear()
            }
        }
        fun append(text: String) {
            val visible = if (leading) text.trimStart() else text
            if (visible.isNotEmpty()) {
                plain.append(visible)
                leading = false
            }
        }
        for (char in chunk) {
            if (skippingKey) {
                if (char != ']' && char != '[' && char != '\n') continue
                skippingKey = false
                if (char != '[') continue
            }
            if (char == '[') {
                if (candidate.isNotEmpty() && !isControl()) append(candidate.toString())
                candidate.clear()
                candidate.append(char)
                continue
            }
            if (candidate.isEmpty()) {
                if (!leading || !char.isWhitespace()) {
                    plain.append(char)
                    leading = false
                }
                continue
            }
            candidate.append(char)
            val prefix = candidate.substring(1).trimStart()
            when {
                char == ']' -> {
                    if (isControl()) {
                        val key = TAG.matchEntire(candidate)?.groupValues?.get(1)
                        val mood = Mood.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
                        if (mood != null) {
                            flush()
                            onMood(mood)
                        }
                    } else append(candidate.toString())
                    candidate.clear()
                }
                !isControl() && !"mood".startsWith(prefix, ignoreCase = true) -> {
                    append(candidate.toString())
                    candidate.clear()
                }
                candidate.length >= MAX_TAG || char == '\n' -> {
                    if (isControl()) skippingKey = char != '\n' else append(candidate.toString())
                    candidate.clear()
                }
            }
        }
        flush()
    }

    private fun isControl(): Boolean {
        val value = candidate.substring(1).trimStart()
        return value.startsWith("mood", ignoreCase = true) &&
            (value.length == 4 || !value[4].isLetterOrDigit())
    }

    fun finish() {
        if (ended) return
        ended = true
        // An unclosed reserved prefix is control data. Preserve a lone ordinary bracket.
        if (candidate.isNotEmpty() && candidate.substring(1).isBlank()) onText(candidate.toString())
        candidate.clear()
    }

    private companion object {
        const val MAX_TAG = 64
        val TAG = Regex("""\[\s*mood\s*:\s*([a-z_]+)\s*]""", RegexOption.IGNORE_CASE)
    }
}

/** Whole-message bridge for hosts which previously consumed EmotionTagParser.parse(). */
data class ParsedReply(val cleanText: String, val mood: Mood, val hasTag: Boolean)

fun parseReply(raw: String?): ParsedReply {
    val text = StringBuilder()
    var first: Mood? = null
    val stream = MoodStream({ text.append(it) }, { if (first == null) first = it })
    stream.feed(raw.orEmpty())
    stream.finish()
    return ParsedReply(text.toString().trim(), first ?: Mood.NEUTRAL, first != null)
}

class SentenceBuffer(private val maxChars: Int = 90, private val emit: (String) -> Unit) {
    private val buffer = StringBuilder()
    init { require(maxChars in 2..2048) }

    fun append(text: String) {
        for (char in text) {
            if (char.isHighSurrogate() && buffer.length == maxChars - 1) flush()
            buffer.append(char)
            if (char in "。！？!?；;\n…" || buffer.length >= maxChars ||
                (char in "，、,：:" && buffer.length >= 18)) flush()
        }
    }

    fun flush() {
        val sentence = buffer.toString().trim()
        buffer.clear()
        if (sentence.isNotEmpty()) emit(sentence)
    }
}
