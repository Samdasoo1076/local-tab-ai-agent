package kr.leejimin.localaiagent.core

/**
 * A tiny JSON reader/writer.
 *
 * The app talks to OpenAI-compatible APIs from a background thread and from a ServerSocket
 * serve loop, and the unit tests need the same behaviour off-device. A self-contained
 * implementation keeps the wire format identical in both places (org.json is a stub under
 * plain JVM unit tests, so it cannot be used here).
 */
sealed class Json {
    object Null : Json()
    data class Bool(val value: Boolean) : Json()
    data class Num(val value: Double) : Json()
    data class Str(val value: String) : Json()
    data class Arr(val items: List<Json>) : Json()
    data class Obj(val fields: Map<String, Json>) : Json()

    fun stringify(): String = buildString { write(this) }

    internal fun write(sb: StringBuilder) {
        when (this) {
            is Null -> sb.append("null")
            is Bool -> sb.append(if (value) "true" else "false")
            is Num -> sb.append(formatNumber(value))
            is Str -> writeString(sb, value)
            is Arr -> {
                sb.append('[')
                items.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    item.write(sb)
                }
                sb.append(']')
            }
            is Obj -> {
                sb.append('{')
                var first = true
                for ((k, v) in fields) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k)
                    sb.append(':')
                    v.write(sb)
                }
                sb.append('}')
            }
        }
    }

    val isNull: Boolean get() = this is Null

    operator fun get(key: String): Json? = (this as? Obj)?.fields?.get(key)
    operator fun get(index: Int): Json? = (this as? Arr)?.items?.getOrNull(index)

    fun asString(): String? = when (this) {
        is Str -> value
        is Num -> formatNumber(value)
        is Bool -> if (value) "true" else "false"
        else -> null
    }

    fun asDouble(): Double? = when (this) {
        is Num -> value
        is Str -> value.trim().toDoubleOrNull()
        else -> null
    }

    fun asInt(): Int? = asDouble()?.toInt()

    fun asLong(): Long? = asDouble()?.toLong()

    fun asBool(): Boolean? = when (this) {
        is Bool -> value
        is Str -> when (value.lowercase()) { "true", "1", "yes" -> true; "false", "0", "no" -> false; else -> null }
        else -> null
    }

    fun asArray(): List<Json> = (this as? Arr)?.items ?: emptyList()

    fun asObject(): Map<String, Json> = (this as? Obj)?.fields ?: emptyMap()

    fun stringOrNull(): String? = (this as? Str)?.value

    override fun toString(): String = stringify()

    companion object {
        fun of(value: String): Json = Str(value)
        fun of(value: Boolean): Json = Bool(value)
        fun of(value: Int): Json = Num(value.toDouble())
        fun of(value: Long): Json = Num(value.toDouble())
        fun of(value: Double): Json = Num(value)
        fun arr(items: List<Json>): Json = Arr(items)
        fun arr(vararg items: Json): Json = Arr(items.toList())
        fun obj(vararg pairs: Pair<String, Json>): Json = Obj(linkedMapOf(*pairs))
        fun obj(fields: Map<String, Json>): Json = Obj(LinkedHashMap(fields))
        fun strOrNull(value: String?): Json = if (value == null) Null else Str(value)

        fun parse(text: String): Json {
            val p = Parser(text)
            p.skipWhitespace()
            val v = p.readValue()
            p.skipWhitespace()
            if (!p.atEnd()) throw JsonException("Trailing data at ${p.pos}")
            return v
        }

        /** Parses text that may hold surrounding prose or a fenced block; returns null when no JSON is found. */
        fun parseLenient(text: String): Json? = try {
            parse(text)
        } catch (e: JsonException) {
            val start = text.indexOfFirst { it == '{' || it == '[' }
            if (start < 0) null else try {
                parse(text.substring(start, findMatching(text, start) + 1))
            } catch (e2: JsonException) {
                null
            }
        }

        private fun findMatching(text: String, start: Int): Int {
            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until text.length) {
                val c = text[i]
                if (inString) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            return text.lastIndex
        }

        fun quote(value: String): String = buildString { writeString(this, value) }

        private fun formatNumber(value: Double): String =
            if (value.isFinite() && value == Math.floor(value) && Math.abs(value) < 1e15) {
                value.toLong().toString()
            } else {
                value.toString()
            }

        private fun writeString(sb: StringBuilder, value: String) {
            sb.append('"')
            for (c in value) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
                }
            }
            sb.append('"')
        }
    }

    private class Parser(val text: String) {
        var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        fun readValue(): Json {
            if (atEnd()) throw JsonException("Unexpected end of input")
            return when (val c = text[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> Str(readString())
                't' -> literal("true", Bool(true))
                'f' -> literal("false", Bool(false))
                'n' -> literal("null", Null)
                else -> {
                    if (c == '-' || c.isDigit()) readNumber() else throw JsonException("Unexpected '$c' at $pos")
                }
            }
        }

        private fun literal(word: String, value: Json): Json {
            if (!text.startsWith(word, pos)) throw JsonException("Expected $word at $pos")
            pos += word.length
            return value
        }

        private fun readObject(): Json {
            pos++ // {
            val fields = LinkedHashMap<String, Json>()
            skipWhitespace()
            if (!atEnd() && text[pos] == '}') { pos++; return Obj(fields) }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[pos] != '"') throw JsonException("Expected key at $pos")
                val key = readString()
                skipWhitespace()
                if (atEnd() || text[pos] != ':') throw JsonException("Expected ':' at $pos")
                pos++
                skipWhitespace()
                fields[key] = readValue()
                skipWhitespace()
                if (atEnd()) throw JsonException("Unterminated object")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return Obj(fields) }
                    else -> throw JsonException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun readArray(): Json {
            pos++ // [
            val items = ArrayList<Json>()
            skipWhitespace()
            if (!atEnd() && text[pos] == ']') { pos++; return Arr(items) }
            while (true) {
                skipWhitespace()
                items.add(readValue())
                skipWhitespace()
                if (atEnd()) throw JsonException("Unterminated array")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return Arr(items) }
                    else -> throw JsonException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun readString(): String {
            val sb = StringBuilder()
            pos++ // opening quote
            while (true) {
                if (atEnd()) throw JsonException("Unterminated string")
                when (val c = text[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) throw JsonException("Unterminated escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) throw JsonException("Bad unicode escape")
                                val hex = text.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: throw JsonException("Bad unicode escape"))
                            }
                            else -> throw JsonException("Bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Json {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            while (!atEnd() && text[pos].isDigit()) pos++
            if (!atEnd() && text[pos] == '.') {
                pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            val raw = text.substring(start, pos)
            val value = raw.toDoubleOrNull() ?: throw JsonException("Bad number '$raw'")
            return Num(value)
        }
    }
}

class JsonException(message: String) : Exception(message)
