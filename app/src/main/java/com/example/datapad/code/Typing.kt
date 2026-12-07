package com.example.datapad.code

/** The small help while typing: indents and BASIC's line numbers. Pure, tested. */
object Typing {

    /** Replace [from] until [to] with [put]. */
    class Fix(val from: Int, val to: Int, val put: String)

    private const val STEP = 10
    private const val INDENT = "    "

    private fun lineStart(s: CharSequence, at: Int): Int {
        var i = at
        while (i > 0 && s[i - 1] != '\n') i--
        return i
    }

    /** After a line end was typed at [at] of [text] (which holds it): what to add or take, if anything. */
    fun afterEnter(text: CharSequence, at: Int, d: Dialect): Fix? {
        val start = lineStart(text, at)
        val line = text.subSequence(start, at).toString()
        if (d.basic) return number(text, at, start, line, d)
        var n = 0
        while (n < line.length && (line[n] == ' ' || line[n] == '\t')) n++
        var indent = line.substring(0, n)
        if (line.trimEnd().endsWith("{")) indent += INDENT
        return if (indent.isEmpty()) null else Fix(at + 1, at + 1, indent)
    }

    private fun number(text: CharSequence, at: Int, start: Int, line: String, d: Dialect): Fix? {
        // Only while writing on at the end: numbers in the middle of a program are the writer's business.
        for (i in at + 1 until text.length) if (!text[i].isWhitespace()) return null
        val digits = line.trimStart().takeWhile { it in '0'..'9' }
        val n = digits.toIntOrNull() ?: return null
        // A number with nothing after it ends the numbering.
        if (line.trim() == digits) return Fix(start, at, "")
        val next = n + STEP
        return if (next > d.topLine) null else Fix(at + 1, at + 1, "$next ")
    }

    /** After a `}` was typed at [at]: one indent back, when it is alone on its line. */
    fun afterBrace(text: CharSequence, at: Int, d: Dialect): Fix? {
        if (d.basic) return null
        val start = lineStart(text, at)
        val before = text.subSequence(start, at)
        if (before.length < INDENT.length || !before.isBlank() || !before.endsWith(INDENT)) return null
        return Fix(at - INDENT.length, at, "")
    }
}
