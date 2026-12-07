package com.example.datapad.runner

import com.example.datapad.code.Dialect

/** One word of a BASIC line. */
internal class Tok(val type: T, val text: String, val number: Double = 0.0) {
    enum class T { NUM, STR, WORD, SYM, END }

    override fun toString() = if (type == T.END) "END OF LINE" else text
}

/** Cuts a line of BASIC into words. Words come out in capitals. Pure. */
internal object BasicLexer {

    // Commodore BASIC lets words run into what follows them: FORI=1TO10.
    private val LEADING = listOf("GOSUB", "GOTO", "PRINT", "INPUT", "NEXT", "POKE", "READ", "FOR", "DIM", "GET", "LET", "IF", "ON")
    private val INNER = listOf("THEN", "GOSUB", "GOTO", "STEP", "TO")

    private val TAKES_HASH = setOf("PRINT", "INPUT", "CLOSE", "GET", "WRITE")

    fun lex(line: String, d: Dialect): List<Tok> {
        val out = ArrayList<Tok>()
        val c64 = d == Dialect.C64
        var i = 0
        val n = line.length
        fun sym(s: String) {
            out.add(Tok(Tok.T.SYM, s))
            i += s.length
        }
        fun statementStart() = out.isEmpty() || (out.size == 1 && out[0].type == Tok.T.NUM) ||
            out.last().let { it.text == ":" || it.text == "THEN" || it.text == "ELSE" }
        while (i < n) {
            val c = line[i]
            when {
                c == ' ' || c == '\t' || c == '\r' -> i++
                c == '"' -> {
                    var j = i + 1
                    val s = StringBuilder()
                    while (j < n && line[j] != '"') s.append(line[j++])
                    out.add(Tok(Tok.T.STR, s.toString()))
                    i = j + 1
                }
                c == '\'' && !c64 && d != Dialect.ZX -> i = n
                c in '0'..'9' || (c == '.' && i + 1 < n && line[i + 1] in '0'..'9') -> {
                    var j = i
                    while (j < n && (line[j] in '0'..'9' || line[j] == '.')) j++
                    if (j + 1 < n && line[j].uppercaseChar() in "ED") {
                        var k = j + 1
                        if (line[k] == '+' || line[k] == '-') k++
                        if (k < n && line[k] in '0'..'9') {
                            while (k < n && line[k] in '0'..'9') k++
                            j = k
                        }
                    }
                    val text = line.substring(i, j)
                    val v = text.uppercase().replace('D', 'E').toDoubleOrNull() ?: throw RunError("BAD NUMBER $text")
                    out.add(Tok(Tok.T.NUM, text, v))
                    i = j
                    // A type sign after a number says nothing here.
                    if (i < n && line[i] in "!#%" && !(i + 1 < n && line[i + 1].isLetterOrDigit())) i++
                }
                c == '&' && i + 1 < n && line[i + 1].uppercaseChar() in "HOB" -> {
                    val radix = when (line[i + 1].uppercaseChar()) { 'H' -> 16; 'O' -> 8; else -> 2 }
                    var j = i + 2
                    while (j < n && Character.digit(line[j], radix) >= 0) j++
                    val v = line.substring(i + 2, j).toLongOrNull(radix) ?: throw RunError("BAD NUMBER")
                    out.add(Tok(Tok.T.NUM, line.substring(i, j), v.toDouble()))
                    i = j
                    if (i < n && line[i] == '&') i++
                }
                c.isLetter() -> {
                    var j = i + 1
                    while (j < n && (line[j].isLetterOrDigit() || line[j] == '_' || (line[j] == '.' && !c64))) j++
                    var word = line.substring(i, j).uppercase()
                    if (c64 && word != "REM") {
                        val cut = crunch(word, statementStart(), line.drop(j).trimStart().firstOrNull())
                        if (cut < word.length) {
                            word = word.substring(0, cut)
                            j = i + cut
                            out.add(Tok(Tok.T.WORD, word))
                            i = j
                            continue
                        }
                    }
                    if (j < n && line[j] in "$%!#&" && !(line[j] in "#&" && word in TAKES_HASH)) {
                        word += line[j]
                        j++
                    }
                    if (word == "REM") {
                        i = n
                    } else {
                        out.add(Tok(Tok.T.WORD, word))
                        i = j
                    }
                }
                c == '<' && i + 1 < n && line[i + 1] == '>' -> sym("<>")
                c == '<' && i + 1 < n && line[i + 1] == '=' -> sym("<=")
                c == '>' && i + 1 < n && line[i + 1] == '=' -> sym(">=")
                c == '=' && i + 1 < n && line[i + 1] == '<' -> { out.add(Tok(Tok.T.SYM, "<=")); i += 2 }
                c == '=' && i + 1 < n && line[i + 1] == '>' -> { out.add(Tok(Tok.T.SYM, ">=")); i += 2 }
                else -> sym(c.toString())
            }
        }
        out.add(Tok(Tok.T.END, ""))
        return out
    }

    /** How much of a run-together word stands on its own. */
    private fun crunch(word: String, first: Boolean, next: Char?): Int {
        if (first) {
            for (k in LEADING) {
                if (word.length > k.length && word.startsWith(k) && (k == "FOR" || k == "IF" || (next != '=' && next != '('))) return k.length
            }
        }
        // TO10, THEN200, STEP2.
        for (k in INNER) {
            if (word.length > k.length && word.startsWith(k) && (word[k.length].isDigit() || k == "THEN")) return k.length
        }
        // XTHEN, ITO10: a short variable run into the word after it.
        for (at in 1..2) {
            for (k in INNER) {
                if (word.length >= at + k.length && word.startsWith(k, at)) {
                    val rest = word.substring(at + k.length)
                    if (rest.isEmpty() && k != "TO") return at
                    if (rest.isNotEmpty() && rest[0].isDigit()) return at
                }
            }
        }
        return word.length
    }
}
