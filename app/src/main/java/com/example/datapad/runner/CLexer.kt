package com.example.datapad.runner

internal class CTok(val type: T, val text: String, val line: Int, val value: Any? = null) {
    enum class T { INT, FLOAT, STRING, CHAR, WORD, SYM, END }

    override fun toString() = if (type == T.END) "END OF FILE" else text
}

/** Cuts Arduino C or Java into words; #define is carried out here. Pure. */
internal object CLexer {

    private val SYMBOLS = listOf(
        ">>>=", "<<=", ">>=", ">>>", "++", "--", "==", "!=", "<=", ">=", "&&", "||", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=",
        "<<", ">>", "->", "::",
    )

    fun lex(source: String): List<CTok> {
        val out = ArrayList<CTok>()
        val defines = HashMap<String, List<CTok>>()
        var i = 0
        var line = 1
        var lineStart = true
        val n = source.length

        fun add(t: CTok) {
            val body = if (t.type == CTok.T.WORD) defines[t.text] else null
            if (body == null) out.add(t) else for (b in body) out.add(CTok(b.type, b.text, t.line, b.value))
            if (out.size > 200_000) throw RunError("THE PROGRAM IS TOO LONG")
        }

        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else ' '
            if (c == '\n') {
                line++
                i++
                lineStart = true
                continue
            }
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '/' && next == '/') {
                while (i < n && source[i] != '\n') i++
                continue
            }
            if (c == '/' && next == '*') {
                i += 2
                while (i < n && !(source[i] == '*' && i + 1 < n && source[i + 1] == '/')) {
                    if (source[i] == '\n') line++
                    i++
                }
                i += 2
                continue
            }
            if (c == '#' && lineStart) {
                var end = source.indexOf('\n', i)
                if (end < 0) end = n
                val directive = source.substring(i + 1, end).substringBefore("//").trim()
                if (directive.startsWith("define")) {
                    val rest = directive.removePrefix("define").trim()
                    val name = rest.takeWhile { it.isLetterOrDigit() || it == '_' }
                    val body = rest.drop(name.length)
                    if (body.startsWith("(")) throw RunError("MACROS WITH ARGUMENTS ARE NOT SUPPORTED, LINE $line")
                    if (name.isNotEmpty()) {
                        val inner = lex(body)
                        defines[name] = inner.dropLast(1).flatMap { t -> defines[t.text] ?: listOf(t) }
                    }
                }
                i = end
                continue
            }
            lineStart = false
            when {
                c == '"' || c == '\'' -> {
                    val s = StringBuilder()
                    var j = i + 1
                    while (j < n && source[j] != c && source[j] != '\n') {
                        if (source[j] == '\\' && j + 1 < n) {
                            j++
                            when (val e = source[j]) {
                                'n' -> s.append('\n')
                                't' -> s.append('\t')
                                'r' -> s.append('\r')
                                'b' -> s.append('\b')
                                '0' -> s.append('\u0000')
                                'u' -> {
                                    val code = source.substring(j + 1, minOf(n, j + 5)).toIntOrNull(16) ?: throw RunError("BAD \\u, LINE $line")
                                    s.append(code.toChar())
                                    j += 4
                                }
                                else -> s.append(e)
                            }
                        } else {
                            s.append(source[j])
                        }
                        j++
                    }
                    if (j >= n || source[j] != c) throw RunError("UNCLOSED QUOTE, LINE $line")
                    if (c == '"') add(CTok(CTok.T.STRING, s.toString(), line, s.toString()))
                    else {
                        if (s.length != 1) throw RunError("ONE CHARACTER BETWEEN ' ', LINE $line")
                        add(CTok(CTok.T.CHAR, "'$s'", line, s[0].code.toLong()))
                    }
                    i = j + 1
                }
                c.isDigit() || (c == '.' && next.isDigit()) -> {
                    var j = i
                    if (c == '0' && (next == 'x' || next == 'X' || next == 'b' || next == 'B')) {
                        val radix = if (next == 'x' || next == 'X') 16 else 2
                        j = i + 2
                        while (j < n && (Character.digit(source[j], radix) >= 0 || source[j] == '_')) j++
                        val v = source.substring(i + 2, j).replace("_", "").toLongOrNull(radix) ?: throw RunError("BAD NUMBER, LINE $line")
                        add(CTok(CTok.T.INT, source.substring(i, j), line, v))
                    } else {
                        var float = false
                        while (j < n && (source[j].isDigit() || source[j] == '_')) j++
                        if (j < n && source[j] == '.') {
                            float = true
                            j++
                            while (j < n && source[j].isDigit()) j++
                        }
                        if (j < n && (source[j] == 'e' || source[j] == 'E')) {
                            float = true
                            j++
                            if (j < n && (source[j] == '+' || source[j] == '-')) j++
                            while (j < n && source[j].isDigit()) j++
                        }
                        val text = source.substring(i, j).replace("_", "")
                        if (j < n && source[j] in "fFdD") {
                            float = true
                            j++
                        }
                        val value: Any = (if (float) text.toDoubleOrNull() else text.toLongOrNull())
                            ?: throw RunError("BAD NUMBER, LINE $line")
                        add(CTok(if (float) CTok.T.FLOAT else CTok.T.INT, text, line, value))
                    }
                    while (j < n && source[j] in "uUlL") j++
                    i = j
                }
                c.isLetter() || c == '_' -> {
                    var j = i + 1
                    while (j < n && (source[j].isLetterOrDigit() || source[j] == '_')) j++
                    add(CTok(CTok.T.WORD, source.substring(i, j), line))
                    i = j
                }
                else -> {
                    val s = SYMBOLS.firstOrNull { source.startsWith(it, i) } ?: c.toString()
                    add(CTok(CTok.T.SYM, s, line))
                    i += s.length
                }
            }
        }
        out.add(CTok(CTok.T.END, "", line))
        return out
    }
}
