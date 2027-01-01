package yagidf.core

/**
 * Minimal JSON for profile files, so the core has no dependencies and behaves the same on the PC and on Android.
 * Values: null, Boolean, Double, String, List<Any?>, Map<String, Any?> (insertion ordered).
 */
object Json {
    class ParseError(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.value()
        p.skipWs()
        if (p.i != text.length) throw ParseError("unexpected data after the JSON value at ${p.i}")
        return v
    }

    fun write(value: Any?, indent: Boolean = true): String {
        val sb = StringBuilder()
        writeValue(sb, value, if (indent) 0 else -1)
        if (indent) sb.append('\n')
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, v: Any?, level: Int) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int -> sb.append(v)
            is Long -> sb.append(v)
            is Number -> {
                val d = v.toDouble()
                require(d.isFinite()) { "JSON cannot hold $d" }
                sb.append(if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString())
            }
            is String -> writeString(sb, v)
            is DoubleArray -> writeList(sb, v.toList(), level, forceInline = true)
            is List<*> -> writeList(sb, v, level, forceInline = false)
            is Map<*, *> -> {
                if (v.isEmpty()) { sb.append("{}"); return }
                sb.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) sb.append(',')
                    first = false
                    newline(sb, if (level >= 0) level + 1 else -1)
                    writeString(sb, k as String)
                    sb.append(if (level >= 0) ": " else ":")
                    writeValue(sb, x, if (level >= 0) level + 1 else -1)
                }
                newline(sb, level)
                sb.append('}')
            }
            else -> throw IllegalArgumentException("cannot write ${v::class}")
        }
    }

    private fun writeList(sb: StringBuilder, v: List<*>, level: Int, forceInline: Boolean) {
        if (v.isEmpty()) { sb.append("[]"); return }
        val inline = forceInline || v.all { it == null || it is Number || it is Boolean || it is String }
        sb.append('[')
        for ((idx, x) in v.withIndex()) {
            if (idx > 0) sb.append(if (inline) "," else ",")
            if (!inline) newline(sb, if (level >= 0) level + 1 else -1) else if (idx > 0 && level >= 0) sb.append(' ')
            writeValue(sb, x, if (level >= 0) level + 1 else -1)
        }
        if (!inline) newline(sb, level)
        sb.append(']')
    }

    private fun newline(sb: StringBuilder, level: Int) {
        if (level < 0) return
        sb.append('\n')
        repeat(level) { sb.append("  ") }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Parser(val s: String) {
        var i = 0

        fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(): Any? {
            if (i >= s.length) throw ParseError("unexpected end of data")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw ParseError("unexpected '$c' at $i")
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw ParseError("bad literal at $i")
            i += word.length
            return v
        }

        fun num(): Double {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(st, i).toDoubleOrNull() ?: throw ParseError("bad number at $st")
        }

        fun str(): String {
            i++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw ParseError("unterminated string")
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) throw ParseError("unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseError("bad \\u escape")
                                sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                            }
                            else -> throw ParseError("bad escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        fun arr(): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                skipWs(); out.add(value()); skipWs()
                if (i >= s.length) throw ParseError("unterminated array")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; return out }
                throw ParseError("expected , or ] at $i")
            }
        }

        fun obj(): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') throw ParseError("expected a key at $i")
                val k = str()
                skipWs()
                if (i >= s.length || s[i] != ':') throw ParseError("expected : at $i")
                i++
                skipWs()
                out[k] = value()
                skipWs()
                if (i >= s.length) throw ParseError("unterminated object")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; return out }
                throw ParseError("expected , or } at $i")
            }
        }
    }
}
