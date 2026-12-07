package com.example.datapad.code

/** What a coloured stretch of source is. */
enum class Token { KEYWORD, FUNCTION, TYPE, STRING, NUMBER, COMMENT, LINE, DIRECTIVE }

/** The coloured stretches of a text, in order, none overlapping. */
class Spans {
    private var data = IntArray(192)

    var count = 0
        private set

    fun start(i: Int) = data[i * 3]
    fun end(i: Int) = data[i * 3 + 1]
    fun token(i: Int): Token = Token.entries[data[i * 3 + 2]]

    fun add(from: Int, to: Int, token: Token) {
        if (to <= from) return
        if (count * 3 == data.size) data = data.copyOf(data.size * 2)
        data[count * 3] = from
        data[count * 3 + 1] = to
        data[count * 3 + 2] = token.ordinal
        count++
    }

    /** The first span that reaches past [at]. */
    fun firstAfter(at: Int): Int {
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) / 2
            if (end(mid) <= at) low = mid + 1 else high = mid
        }
        return low
    }
}

/** Reads source code just well enough to colour it. Pure, tested. */
object Highlighter {

    fun scan(text: CharSequence, dialect: Dialect): Spans {
        val out = Spans()
        if (dialect.basic) basic(text, dialect, out) else cLike(text, dialect, out)
        return out
    }

    private fun digit(c: Char) = c in '0'..'9'

    private fun lineEnd(s: CharSequence, from: Int): Int {
        var i = from
        while (i < s.length && s[i] != '\n') i++
        return i
    }

    // ------------------------------------------------------------------- BASIC

    private fun basic(s: CharSequence, d: Dialect, out: Spans) {
        val words = Words.of(d)
        // Commodore BASIC finds its words inside anything: FORI=1TO10.
        val crunched = d == Dialect.C64
        val dos = d == Dialect.MS || d == Dialect.TB
        var i = 0
        var lineStart = true
        var inName = false // within a crunched variable name, whose digits are not numbers
        while (i < s.length) {
            val c = s[i]
            if (c == '\n') {
                i++
                lineStart = true
                inName = false
                continue
            }
            if (c == ' ' || c == '\t' || c == '\r') {
                i++
                inName = false
                continue
            }
            val first = lineStart
            lineStart = false
            if (first && digit(c)) {
                var j = i
                while (j < s.length && digit(s[j])) j++
                out.add(i, j, Token.LINE)
                i = j
                continue
            }
            when {
                c == '"' -> {
                    var j = i + 1
                    while (j < s.length && s[j] != '"' && s[j] != '\n') j++
                    if (j < s.length && s[j] == '"') j++
                    out.add(i, j, Token.STRING)
                    i = j
                    inName = false
                }
                c == '\'' && dos -> {
                    val j = lineEnd(s, i)
                    out.add(i, j, Token.COMMENT)
                    i = j
                }
                c == '?' && d != Dialect.ZX -> {
                    out.add(i, i + 1, Token.KEYWORD) // PRINT
                    i++
                    inName = false
                }
                c == '$' && d == Dialect.TB && i + 1 < s.length && s[i + 1].isLetter() -> {
                    var j = i + 1
                    while (j < s.length && s[j].isLetter()) j++
                    out.add(i, j, Token.DIRECTIVE) // a metastatement: $INCLUDE
                    i = j
                }
                c == '&' && dos && i + 1 < s.length && s[i + 1].uppercaseChar() in "HOB" -> {
                    var j = i + 2
                    while (j < s.length && s[j].isLetterOrDigit()) j++
                    out.add(i, j, Token.NUMBER)
                    i = j
                }
                digit(c) || (c == '.' && i + 1 < s.length && digit(s[i + 1])) -> {
                    var j = i
                    while (j < s.length && (digit(s[j]) || s[j] == '.')) j++
                    if (j + 1 < s.length && (s[j] == 'E' || s[j] == 'e' || (dos && (s[j] == 'D' || s[j] == 'd')))) {
                        var k = j + 1
                        if (s[k] == '+' || s[k] == '-') k++
                        if (k < s.length && digit(s[k])) {
                            while (k < s.length && digit(s[k])) k++
                            j = k
                        }
                    }
                    if (!inName) out.add(i, j, Token.NUMBER)
                    i = j
                }
                c.isLetter() -> {
                    if (crunched) {
                        val word = words.at(s, i)
                        if (word == null) {
                            inName = true
                            i++
                            continue
                        }
                        inName = false
                        if (word == "REM") {
                            val j = lineEnd(s, i)
                            out.add(i, j, Token.COMMENT)
                            i = j
                        } else {
                            out.add(i, i + word.length, words.kind(word)!!)
                            i += word.length
                        }
                    } else {
                        i = word(s, i, first, d, words, out)
                    }
                }
                else -> {
                    i++
                    inName = false
                }
            }
        }
    }

    /** A whole word of the spaced dialects; gives where to go on. */
    private fun word(s: CharSequence, from: Int, first: Boolean, d: Dialect, words: Words, out: Spans): Int {
        var j = from + 1
        while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '_' || s[j] == '.')) j++
        if (j < s.length && s[j] in "$%!#&") j++
        var w = s.subSequence(from, j).toString().uppercase()
        // A name may carry a type sign its keyword does not: PRINT#1.
        var end = j
        if (words.kind(w) == null && w.last() == '#' && words.kind(w.dropLast(1)) != null) {
            w = w.dropLast(1)
            end--
        }
        if (w == "REM") {
            val e = lineEnd(s, from)
            out.add(from, e, Token.COMMENT)
            return e
        }
        val kind = words.kind(w)
        when {
            kind != null -> out.add(from, end, kind)
            // FNA(X): a function the program defined.
            w.startsWith("FN") && w.length > 2 -> out.add(from, end, Token.FUNCTION)
            // A label of the DOS dialects, at the start of its line.
            first && d != Dialect.ZX && end < s.length && s[end] == ':' -> out.add(from, end + 1, Token.LINE)
        }
        return j
    }

    // --------------------------------------------------------------- C and Java

    private fun cLike(s: CharSequence, d: Dialect, out: Spans) {
        val words = Words.of(d)
        var i = 0
        var lineStart = true
        var include = false
        while (i < s.length) {
            val c = s[i]
            if (c == '\n') {
                i++
                lineStart = true
                include = false
                continue
            }
            if (c == ' ' || c == '\t' || c == '\r') {
                i++
                continue
            }
            val first = lineStart
            lineStart = false
            val next = if (i + 1 < s.length) s[i + 1] else ' '
            when {
                c == '/' && next == '/' -> {
                    val j = lineEnd(s, i)
                    out.add(i, j, Token.COMMENT)
                    i = j
                }
                c == '/' && next == '*' -> {
                    var j = i + 2
                    while (j < s.length && !(s[j] == '*' && j + 1 < s.length && s[j + 1] == '/')) j++
                    j = minOf(j + 2, s.length)
                    out.add(i, j, Token.COMMENT)
                    i = j
                }
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < s.length && s[j] != c && s[j] != '\n') {
                        if (s[j] == '\\' && j + 1 < s.length && s[j + 1] != '\n') j++
                        j++
                    }
                    if (j < s.length && s[j] == c) j++
                    out.add(i, j, Token.STRING)
                    i = j
                }
                c == '#' && first && d == Dialect.ARDUINO -> {
                    var j = i + 1
                    while (j < s.length && s[j] == ' ') j++
                    val name = j
                    while (j < s.length && s[j].isLetter()) j++
                    out.add(i, j, Token.DIRECTIVE)
                    include = s.subSequence(name, j).toString() == "include"
                    i = j
                }
                c == '<' && include -> {
                    var j = i + 1
                    while (j < s.length && s[j] != '>' && s[j] != '\n') j++
                    if (j < s.length && s[j] == '>') j++
                    out.add(i, j, Token.STRING)
                    i = j
                }
                c == '@' && d == Dialect.JAVA -> {
                    var j = i + 1
                    while (j < s.length && s[j].isJavaIdentifierPart()) j++
                    out.add(i, j, Token.DIRECTIVE)
                    i = j
                }
                digit(c) || (c == '.' && digit(next)) -> {
                    var j = i + 1
                    while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '.' || s[j] == '_' ||
                            ((s[j] == '+' || s[j] == '-') && s[j - 1] in "eE" && !(c == '0' && next in "xX")))
                    ) j++
                    out.add(i, j, Token.NUMBER)
                    i = j
                }
                Character.isJavaIdentifierStart(c) -> {
                    var j = i + 1
                    while (j < s.length && Character.isJavaIdentifierPart(s[j])) j++
                    words.kind(s.subSequence(i, j).toString())?.let { out.add(i, j, it) }
                    i = j
                }
                else -> i++
            }
        }
    }
}
