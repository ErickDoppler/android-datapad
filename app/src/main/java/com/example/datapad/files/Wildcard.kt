package com.example.datapad.files

import java.util.regex.Pattern

/**
 * Search and replace with wildcards, as typed: `*` is any run of characters on
 * one line, `?` any one character, `\n` a line end, `\t` a tab, and `\*`, `\?`,
 * `\\` the characters themselves. In the replacement, `*` and `?` put back what
 * the search's wildcards matched, in order. A line end in the search matches
 * CRLF too, and wildcards never catch the CR. Pure, tested.
 *
 * With [raw] the characters are bytes (a HEX search): 0A and 0D are ordinary,
 * and `?` is any byte at all.
 */
class Wildcard(search: String, ignoreCase: Boolean = true, raw: Boolean = false) {

    class Match(val start: Int, val end: Int, val parts: List<String>)

    /** One entry for each wildcard of the search: '*' or '?'. */
    private val kinds = StringBuilder()
    private val pattern: Pattern?

    /** How many line ends a match can span. */
    val lines: Int

    init {
        val tokens = tokens(search)
        val one = if (raw) "[\\s\\S]" else "[^\\r\\n]"
        val run = if (raw) "[^\\n]" else "[^\\r\\n]"
        val regex = StringBuilder()
        // From the start of the line, which is what a leading * means anyway; unanchored it crawls.
        if (tokens.firstOrNull()?.wild == '*') regex.append('^')
        for ((i, t) in tokens.withIndex()) {
            when (t.wild) {
                null -> regex.append(
                    if (raw) Pattern.quote(t.text)
                    else t.text.split('\n').joinToString("\\r?\\n") { if (it.isEmpty()) "" else Pattern.quote(it) },
                )
                '?' -> {
                    regex.append("($one)")
                    kinds.append('?')
                }
                else -> if (i == 0 || tokens[i - 1].wild != '*') {
                    // The shortest run, except at the end, where it means the rest of the line.
                    val last = tokens.drop(i).all { it.wild == '*' }
                    regex.append(if (last) "($run*)" else "($run*?)")
                    kinds.append('*')
                }
            }
        }
        var flags = Pattern.MULTILINE or Pattern.UNIX_LINES
        if (ignoreCase) flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        pattern = if (tokens.isEmpty()) null else Pattern.compile(regex.toString(), flags)
        lines = tokens.filter { it.wild == null }.sumOf { t -> t.text.count { it == '\n' } } +
            if (raw) kinds.count { it == '?' } else 0
    }

    /** Every match in order, none empty. */
    fun findIn(text: CharSequence): Sequence<Match> {
        val m = pattern?.matcher(text) ?: return emptySequence()
        return generateSequence {
            var next: Match? = null
            while (next == null && m.find()) {
                if (m.end() > m.start()) next = Match(m.start(), m.end(), (1..m.groupCount()).map { m.group(it) ?: "" })
            }
            next
        }
    }

    /** The same as a list, at most [limit]. */
    fun find(text: CharSequence, limit: Int = 100_000): List<Match> = findIn(text).take(limit).toList()

    /** What [match] turns into; a `\n` in [with] becomes [lineEnd]. */
    fun replacement(match: Match, with: String, lineEnd: String = "\n"): String {
        val used = HashMap<Char, Int>()
        val out = StringBuilder()
        for (t in tokens(with)) {
            val wild = t.wild
            if (wild == null) {
                out.append(t.text.replace("\n", lineEnd))
                continue
            }
            // The nth * of the replacement is the nth * of the search; with none left it is just a *.
            val n = used[wild] ?: 0
            var seen = 0
            val at = kinds.indices.firstOrNull { kinds[it] == wild && seen++ == n }
            used[wild] = n + 1
            out.append(if (at == null) wild.toString() else match.parts[at])
        }
        return out.toString()
    }

    private class Token(val text: String, val wild: Char? = null)

    private fun tokens(s: String): List<Token> {
        val out = ArrayList<Token>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) out += Token(plain.toString())
            plain.setLength(0)
        }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> plain.append('\n')
                    't' -> plain.append('\t')
                    'r' -> plain.append('\r')
                    '\\', '*', '?' -> plain.append(n)
                    else -> plain.append(c).append(n)
                }
                i += 2
                continue
            }
            if (c == '*' || c == '?') {
                flush()
                out += Token(c.toString(), c)
            } else {
                plain.append(c)
            }
            i++
        }
        flush()
        return out
    }
}

/**
 * Hex bytes as a search pattern: "0D 0A", "??" for any byte, "*" for any run.
 * Gives a [Wildcard] string over bytes read one per char ([RawBytes]).
 */
fun hexPattern(typed: String): String? {
    val s = typed.filterNot { it.isWhitespace() }
    val out = StringBuilder()
    var i = 0
    while (i < s.length) {
        if (s[i] == '*') {
            out.append('*')
            i++
            continue
        }
        if (i + 1 >= s.length) return null
        val pair = s.substring(i, i + 2)
        i += 2
        if (pair == "??") {
            out.append('?')
            continue
        }
        if (pair.any { Character.digit(it, 16) < 0 }) return null
        val c = pair.toInt(16).toChar()
        if (c == '*' || c == '?' || c == '\\') out.append('\\')
        out.append(c)
    }
    return out.toString()
}
