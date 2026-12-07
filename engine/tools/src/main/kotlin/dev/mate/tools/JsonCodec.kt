package dev.mate.tools

/**
 * Lightweight zero-dependency JSON parser and serializer for ReAct reasoning steps,
 * tool schemas, DAG node payloads, and connector descriptors.
 */
object JsonCodec {
    fun parseStrictObject(raw: String, maxValues: Int = Int.MAX_VALUE): Result<Map<String, Any?>> = runCatching {
        val parser = Parser(raw, strict = true, maxValues = maxValues)
        val parsed = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Trailing characters after JSON object" }
        @Suppress("UNCHECKED_CAST")
        parsed as? Map<String, Any?> ?: error("Expected a JSON object")
    }

    fun stripCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutOpen = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed.removePrefix("```")
        val closeIdx = withoutOpen.lastIndexOf("```")
        return (if (closeIdx >= 0) withoutOpen.substring(0, closeIdx) else withoutOpen).trim()
    }

    fun parseObject(raw: String): Result<Map<String, Any?>> = runCatching {
        val cleaned = stripCodeFences(raw)
        val firstBrace = cleaned.indexOf('{')
        val lastBrace = cleaned.lastIndexOf('}')
        require(firstBrace >= 0 && lastBrace > firstBrace) { "Expected a JSON object" }
        val slice = cleaned.substring(firstBrace, lastBrace + 1)
        val parser = Parser(slice)
        val parsed = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Trailing characters after JSON object" }
        @Suppress("UNCHECKED_CAST")
        parsed as? Map<String, Any?> ?: error("Root value is not a JSON object")
    }

    fun parseArray(raw: String): Result<List<Any?>> = runCatching {
        val cleaned = stripCodeFences(raw)
        val firstBracket = cleaned.indexOf('[')
        val lastBracket = cleaned.lastIndexOf(']')
        require(firstBracket >= 0 && lastBracket > firstBracket) { "Expected a JSON array" }
        val slice = cleaned.substring(firstBracket, lastBracket + 1)
        val parser = Parser(slice)
        val parsed = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Trailing characters after JSON array" }
        @Suppress("UNCHECKED_CAST")
        parsed as? List<Any?> ?: error("Root value is not a JSON array")
    }

    fun encode(value: Any?): String = buildString { appendValue(value) }

    private fun StringBuilder.appendValue(value: Any?) {
        when (value) {
            null -> append("null")
            is Boolean -> append(value)
            is Number -> append(value)
            is String -> appendQuoted(value)
            is Map<*, *> -> {
                append('{')
                val entries = value.entries.toList()
                entries.forEachIndexed { idx, (k, v) ->
                    if (idx > 0) append(',')
                    appendQuoted(k?.toString().orEmpty())
                    append(':')
                    appendValue(v)
                }
                append('}')
            }
            is Iterable<*> -> {
                append('[')
                var first = true
                for (item in value) {
                    if (!first) append(',')
                    first = false
                    appendValue(item)
                }
                append(']')
            }
            is Array<*> -> {
                append('[')
                value.forEachIndexed { idx, item ->
                    if (idx > 0) append(',')
                    appendValue(item)
                }
                append(']')
            }
            else -> appendQuoted(value.toString())
        }
    }

    private fun StringBuilder.appendQuoted(s: String) {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private class Parser(private val src: String, private val strict: Boolean = false, private var maxValues: Int = Int.MAX_VALUE) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && if (strict) src[pos] in " \t\r\n" else src[pos].isWhitespace()) pos++
        }

        fun parseValue(depth: Int = 0): Any? {
            require(depth <= 64) { "JSON nesting limit exceeded" }
            require(maxValues-- > 0) { "JSON value limit exceeded" }
            skipWhitespace()
            if (pos >= src.length) error("Unexpected end of JSON")
            return when (val c = src[pos]) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected token '$c' at index $pos")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            expect('{')
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek('}')) {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                require(!strict || key !in result) { "Duplicate JSON property" }
                skipWhitespace()
                expect(':')
                val value = parseValue(depth + 1)
                result[key] = value
                skipWhitespace()
                if (peek(',')) {
                    pos++
                } else if (peek('}')) {
                    pos++
                    return result
                } else {
                    error("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek(']')) {
                pos++
                return list
            }
            while (true) {
                list += parseValue(depth + 1)
                skipWhitespace()
                if (peek(',')) {
                    pos++
                } else if (peek(']')) {
                    pos++
                    return list
                } else {
                    error("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Unterminated escape at $pos")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) error("Invalid unicode escape at $pos")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> error("Invalid escape '\\$esc' at $pos")
                        }
                    }
                    else -> {
                        require(!strict || c.code >= 0x20) { "Unescaped JSON control character" }
                        sb.append(c)
                    }
                }
            }
            error("Unterminated string")
        }

        private fun parseBoolean(): Boolean {
            return if (src.startsWith("true", pos)) {
                pos += 4
                true
            } else if (src.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                error("Invalid boolean at $pos")
            }
        }

        private fun parseNull(): Any? {
            if (src.startsWith("null", pos)) {
                pos += 4
                return null
            }
            error("Invalid null at $pos")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            require(!strict || jsonNumber.matches(token)) { "Invalid JSON number" }
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun peek(expected: Char): Boolean = pos < src.length && src[pos] == expected

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                error("Expected '$expected' at index $pos")
            }
            pos++
        }
    }

    private val jsonNumber = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
}
