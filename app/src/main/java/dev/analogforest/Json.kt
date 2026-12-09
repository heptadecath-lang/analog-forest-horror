package dev.analogforest

/**
 * Minimal JSON reader for glTF. Objects become LinkedHashMap, arrays ArrayList, numbers Double.
 * No dependency: org.json is only a stub in JVM unit tests, so the loader does not use it.
 */
object Json {
    fun parse(text: String): Any? {
        val p = Reader(text)
        val v = p.value()
        p.skipWs()
        require(p.pos == text.length) { "trailing data at ${p.pos}" }
        return v
    }

    private class Reader(private val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\n' || s[pos] == '\r' || s[pos] == '\t')) pos++
        }

        fun value(): Any? {
            skipWs()
            require(pos < s.length) { "unexpected end of JSON" }
            return when (s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            require(s.startsWith(word, pos)) { "bad literal at $pos" }
            pos += word.length
            return v
        }

        private fun obj(): Map<String, Any?> {
            pos++ // {
            val m = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return m }
            while (true) {
                skipWs()
                require(pos < s.length && s[pos] == '"') { "expected key at $pos" }
                val k = str()
                skipWs()
                require(pos < s.length && s[pos] == ':') { "expected ':' at $pos" }
                pos++
                m[k] = value()
                skipWs()
                require(pos < s.length) { "unterminated object" }
                if (s[pos] == ',') { pos++; continue }
                require(s[pos] == '}') { "expected '}' at $pos" }
                pos++
                return m
            }
        }

        private fun arr(): List<Any?> {
            pos++ // [
            val a = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return a }
            while (true) {
                a.add(value())
                skipWs()
                require(pos < s.length) { "unterminated array" }
                if (s[pos] == ',') { pos++; continue }
                require(s[pos] == ']') { "expected ']' at $pos" }
                pos++
                return a
            }
        }

        private fun str(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                require(pos < s.length) { "unterminated string" }
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < s.length) { "bad escape" }
                        when (val e = s[pos++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= s.length) { "bad unicode escape" }
                                sb.append(s.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("bad escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun number(): Double {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '-' || s[pos] == '+' || s[pos] == '.' || s[pos] == 'e' || s[pos] == 'E')) pos++
            require(pos > start) { "unexpected character '${s[start]}' at $start" }
            return s.substring(start, pos).toDouble()
        }
    }
}
