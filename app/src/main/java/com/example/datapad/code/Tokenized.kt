package com.example.datapad.code

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln

/** A program that cannot be turned into its binary form, with why. */
class BadProgram(message: String) : IOException(message)

/**
 * BASIC programs saved the way their machines kept them, with one byte per
 * keyword: Commodore 64 `.prg` and ZX Spectrum `.tap`. [decode] gives the
 * listing; [encode] turns an edited listing back. Characters a keyboard does
 * not have are written `{CLR}` or `{$C1}`. Pure, tested.
 */
enum class Tokenized(val extension: String, val dialect: Dialect) {
    PRG("prg", Dialect.C64),
    TAP("tap", Dialect.ZX),
    ;

    /** The listing of a program file. */
    fun decode(bytes: ByteArray): String = if (this == PRG) Commodore.list(bytes) else Spectrum.list(bytes)

    /**
     * The file for [listing]. [old] is what the file holds now, if anything:
     * what is in it besides this program is kept, or the save is refused.
     * [name] is the file's name.
     */
    fun encode(listing: String, old: ByteArray?, name: String): ByteArray =
        if (this == PRG) Commodore.store(listing, old) else Spectrum.store(listing, old, name.substringBeforeLast('.'))

    companion object {
        fun of(name: String): Tokenized? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { it.extension == ext }
        }
    }
}

/** One numbered line of a listing; throws for text without a number or numbers out of order. */
private fun lines(listing: String, top: Int): List<Pair<Int, String>> {
    val out = ArrayList<Pair<Int, String>>()
    for ((i, raw) in listing.split('\n').withIndex()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val digits = line.takeWhile { it in '0'..'9' }
        val number = digits.toIntOrNull() ?: throw BadProgram("ROW ${i + 1} HAS NO LINE NUMBER")
        if (number > top) throw BadProgram("LINE NUMBERS GO UP TO $top: $number")
        if (out.isNotEmpty() && number <= out.last().first) throw BadProgram("LINE NUMBERS MUST RISE: $number AFTER ${out.last().first}")
        out += number to line.substring(digits.length).trimStart()
    }
    return out
}

/** "{$C1}" at [at]: the byte and the index after the brace, or null. */
private fun escape(text: String, at: Int, names: Map<String, Int>): Pair<Int, Int>? {
    if (text[at] != '{') return null
    val end = text.indexOf('}', at + 1)
    if (end < 0 || end - at > 10) return null
    val inside = text.substring(at + 1, end).uppercase()
    val value = names[inside] ?: if (inside.length == 3 && inside[0] == '$') inside.substring(1).toIntOrNull(16) else null
    return value?.let { it to end + 1 }
}

// ------------------------------------------------------------ Commodore 64

private object Commodore {

    private const val BASIC_START = 0x0801

    private val TOKENS = listOf(
        "END", "FOR", "NEXT", "DATA", "INPUT#", "INPUT", "DIM", "READ", "LET", "GOTO", "RUN", "IF", "RESTORE", "GOSUB",
        "RETURN", "REM", "STOP", "ON", "WAIT", "LOAD", "SAVE", "VERIFY", "DEF", "POKE", "PRINT#", "PRINT", "CONT", "LIST",
        "CLR", "CMD", "SYS", "OPEN", "CLOSE", "GET", "NEW", "TAB(", "TO", "FN", "SPC(", "THEN", "NOT", "STEP", "+", "-",
        "*", "/", "^", "AND", "OR", ">", "=", "<", "SGN", "INT", "ABS", "USR", "FRE", "POS", "SQR", "RND", "LOG", "EXP",
        "COS", "SIN", "TAN", "ATN", "PEEK", "LEN", "STR$", "VAL", "ASC", "CHR$", "LEFT$", "RIGHT$", "MID$", "GO",
    )

    private val CONTROLS = mapOf(
        "WHT" to 5, "DOWN" to 17, "RVSON" to 18, "HOME" to 19, "DEL" to 20, "RED" to 28, "RIGHT" to 29, "GRN" to 30,
        "BLU" to 31, "ORNG" to 129, "BLK" to 144, "UP" to 145, "RVSOFF" to 146, "CLR" to 147, "INST" to 148, "BRN" to 149,
        "LRED" to 150, "GRY1" to 151, "GRY2" to 152, "LGRN" to 153, "LBLU" to 154, "GRY3" to 155, "PUR" to 156,
        "LEFT" to 157, "YEL" to 158, "CYN" to 159,
    )
    private val CONTROL_NAMES = CONTROLS.entries.associate { it.value to it.key }

    private fun shown(b: Int): String = when {
        b == 0x5C -> "£"
        b in 0x20..0x5F -> b.toChar().toString()
        b == 0xFF -> "π"
        else -> "{" + (CONTROL_NAMES[b] ?: "$" + "%02X".format(java.util.Locale.US, b)) + "}"
    }

    private class Line(val number: Int, val body: ByteArray)

    /** The lines, and where the bytes after the program begin. */
    private fun parse(bytes: ByteArray): Pair<List<Line>, Int> {
        fun u16(at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        if (bytes.size < 4) throw BadProgram("NOT A BASIC PROGRAM")
        val load = u16(0)
        val out = ArrayList<Line>()
        var at = 2
        while (true) {
            if (at + 2 > bytes.size) throw BadProgram("NOT A BASIC PROGRAM: IT BREAKS OFF")
            val link = u16(at)
            if (link == 0) return out to at + 2
            // Each line links to the next; anything else is not a BASIC program.
            val next = link - load + 2
            if (next <= at + 4 || next > bytes.size || bytes[next - 1] != 0.toByte()) throw BadProgram("NOT A BASIC PROGRAM")
            out += Line(u16(at + 2), bytes.copyOfRange(at + 4, next - 1))
            at = next
        }
    }

    fun list(bytes: ByteArray): String {
        val sb = StringBuilder()
        for (line in parse(bytes).first) {
            sb.append(line.number).append(' ')
            var quoted = false
            var literal = false
            for (raw in line.body) {
                val b = raw.toInt() and 0xFF
                if (b == '"'.code) quoted = !quoted
                if (!quoted && !literal && b in 0x80 until 0x80 + TOKENS.size) {
                    sb.append(TOKENS[b - 0x80])
                    if (b == 0x8F) literal = true // REM
                } else {
                    sb.append(shown(b))
                }
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun petscii(c: Char): Int = when {
        c == '£' -> 0x5C
        c == 'π' -> 0xFF
        c in 'a'..'z' -> c.code - 32
        c.code in 0x20..0x5F -> c.code
        else -> throw BadProgram("THE C64 HAS NO CHARACTER '$c'")
    }

    private fun crunch(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        var quoted = false
        var rem = false
        var data = false
        while (i < text.length) {
            val c = text[i]
            val esc = escape(text, i, CONTROLS)
            if (esc != null) {
                out.write(esc.first)
                i = esc.second
                continue
            }
            if (c == '"') quoted = !quoted
            if (c == ':' && !quoted) data = false
            if (!quoted && !rem && !data) {
                if (c == '?') {
                    out.write(0x80 + TOKENS.indexOf("PRINT"))
                    i++
                    continue
                }
                // The first keyword of the table that fits wins, as in the machine itself.
                val t = TOKENS.indexOfFirst { text.regionMatches(i, it, 0, it.length, ignoreCase = true) }
                if (t >= 0) {
                    out.write(0x80 + t)
                    i += TOKENS[t].length
                    if (TOKENS[t] == "REM") rem = true
                    if (TOKENS[t] == "DATA") data = true
                    continue
                }
            }
            out.write(petscii(c))
            i++
        }
        return out.toByteArray()
    }

    fun store(listing: String, old: ByteArray?): ByteArray {
        var load = BASIC_START
        if (old != null && old.size >= 2) {
            val parsed = runCatching { parse(old) }.getOrNull()
                ?: throw BadProgram("THE FILE THERE IS NOT A BASIC PROGRAM: SAVE UNDER ANOTHER NAME")
            // Machine code after the program would move or be lost.
            if (old.size - parsed.second > 2) throw BadProgram("IT ALSO HOLDS MACHINE CODE, WHICH SAVING HERE WOULD LOSE. SAVE AS A NEW FILE KEEPS THE BASIC ONLY")
            load = (old[0].toInt() and 0xFF) or ((old[1].toInt() and 0xFF) shl 8)
        }
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            out.write(v)
            out.write(v shr 8)
        }
        u16(load)
        var address = load
        for ((number, text) in lines(listing, 63999)) {
            val body = crunch(text)
            address += 5 + body.size
            if (address > 0xFFFF) throw BadProgram("THE PROGRAM IS TOO LONG")
            u16(address)
            u16(number)
            out.write(body)
            out.write(0)
        }
        u16(0)
        return out.toByteArray()
    }
}

// ------------------------------------------------------------ ZX Spectrum

internal object Spectrum {

    private const val FIRST = 0xA3

    private val TOKENS = listOf(
        "SPECTRUM", "PLAY", "RND", "INKEY$", "PI", "FN", "POINT", "SCREEN$", "ATTR", "AT", "TAB", "VAL$", "CODE", "VAL",
        "LEN", "SIN", "COS", "TAN", "ASN", "ACS", "ATN", "LN", "EXP", "INT", "SQR", "SGN", "ABS", "PEEK", "IN", "USR",
        "STR$", "CHR$", "NOT", "BIN", "OR", "AND", "<=", ">=", "<>", "LINE", "THEN", "TO", "STEP", "DEF FN", "CAT",
        "FORMAT", "MOVE", "ERASE", "OPEN #", "CLOSE #", "MERGE", "VERIFY", "BEEP", "CIRCLE", "INK", "PAPER", "FLASH",
        "BRIGHT", "INVERSE", "OVER", "OUT", "LPRINT", "LLIST", "STOP", "READ", "DATA", "RESTORE", "NEW", "BORDER",
        "CONTINUE", "DIM", "REM", "FOR", "GO TO", "GO SUB", "INPUT", "LOAD", "LIST", "LET", "PAUSE", "NEXT", "POKE",
        "PRINT", "PLOT", "RUN", "SAVE", "RANDOMIZE", "IF", "CLS", "DRAW", "CLEAR", "RETURN", "COPY",
    )

    /** Spellings accepted beside the Spectrum's own, longest first when matching. */
    private val SPELLINGS: List<Pair<String, Int>> = (
        TOKENS.mapIndexed { i, t -> t to FIRST + i }
            // SPECTRUM and PLAY are words of the 128K model only: as names they would catch variables.
            .drop(2) +
            listOf("GOTO", "GOSUB", "DEFFN", "OPEN#", "CLOSE#").map { s ->
                val spaced = mapOf("GOTO" to "GO TO", "GOSUB" to "GO SUB", "DEFFN" to "DEF FN", "OPEN#" to "OPEN #", "CLOSE#" to "CLOSE #")
                s to FIRST + TOKENS.indexOf(spaced.getValue(s))
            }
        ).sortedByDescending { it.first.length }

    private fun block(bytes: ByteArray, at: Int): Pair<Int, Int>? {
        if (at + 2 > bytes.size) return null
        val length = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        return if (length < 2 || at + 2 + length > bytes.size) null else at + 2 to length
    }

    private class Found(val headerAt: Int, val header: ByteArray, val body: ByteArray, val end: Int)

    /** The first program on the tape: its header block and the data block after it. */
    private fun find(bytes: ByteArray): Found? {
        var at = 0
        while (true) {
            val (from, length) = block(bytes, at) ?: return null
            if (length == 19 && bytes[from] == 0.toByte() && bytes[from + 1] == 0.toByte()) {
                val data = block(bytes, from + length)
                if (data != null && bytes[data.first] == 0xFF.toByte()) {
                    return Found(
                        at, bytes.copyOfRange(from, from + length),
                        bytes.copyOfRange(data.first + 1, data.first + data.second - 1), data.first + data.second,
                    )
                }
            }
            at = from + length
        }
    }

    private fun word(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    /** How much of the data block is program; the rest is saved variables. */
    private fun programLength(f: Found) = word(f.header, 16).coerceAtMost(f.body.size)

    fun list(bytes: ByteArray): String {
        if (String(bytes, 0, minOf(12, bytes.size), Charsets.ISO_8859_1) == "C64-TAPE-RAW") {
            throw BadProgram("A C64 .TAP IS A RECORDING OF THE SIGNAL; ONLY ZX SPECTRUM TAPES OPEN")
        }
        val found = find(bytes) ?: throw BadProgram("NO BASIC PROGRAM ON THIS TAPE")
        val body = found.body
        val length = programLength(found)
        val sb = StringBuilder()
        var at = 0
        while (at + 4 <= length) {
            val number = ((body[at].toInt() and 0xFF) shl 8) or (body[at + 1].toInt() and 0xFF)
            val size = word(body, at + 2)
            at += 4
            if (number > 16383 || at + size > length) break
            sb.append(number).append(' ')
            val start = sb.length
            var i = at
            while (i < at + size) {
                val b = body[i].toInt() and 0xFF
                when {
                    b == 0x0D -> Unit
                    b == 0x0E -> i += 5 // the number again, in binary
                    b >= FIRST -> {
                        val t = TOKENS[b - FIRST]
                        val wordy = t[0].isLetter()
                        // A space before a word only where it would otherwise run into what is there.
                        if (wordy && sb.length > start && (sb.last().isLetterOrDigit() || sb.last() in "$)\":.")) sb.append(' ')
                        sb.append(t)
                        if (wordy) sb.append(' ')
                    }
                    b == 0x5E -> sb.append('^')
                    b == 0x60 -> sb.append('£')
                    b == 0x7F -> sb.append('©')
                    b in 0x20..0x7E -> sb.append(b.toChar())
                    else -> sb.append("{$").append("%02X".format(java.util.Locale.US, b)).append('}')
                }
                i++
            }
            while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
            sb.append('\n')
            at += size
        }
        return sb.toString()
    }

    private fun code(c: Char): Int = when {
        c == '£' -> 0x60
        c == '©' -> 0x7F
        c.code in 0x20..0x7E -> c.code
        else -> throw BadProgram("THE SPECTRUM HAS NO CHARACTER '$c'")
    }

    /** The five bytes the machine reads a number from. */
    fun number(v: Double): ByteArray {
        val out = ByteArray(5)
        if (v == floor(v) && abs(v) <= 65535) {
            val n = v.toInt()
            val m = if (n < 0) n + 65536 else n
            out[1] = if (n < 0) 0xFF.toByte() else 0
            out[2] = m.toByte()
            out[3] = (m shr 8).toByte()
            return out
        }
        var e = floor(ln(abs(v)) / ln(2.0)).toInt() + 1
        var mantissa = Math.round(Math.scalb(abs(v), 32 - e))
        if (mantissa >= 1L shl 32) {
            mantissa = mantissa shr 1
            e++
        }
        if (e + 128 !in 1..255) throw BadProgram("A NUMBER OUT OF RANGE: $v")
        out[0] = (e + 128).toByte()
        val bits = (mantissa and 0x7FFFFFFFL) or if (v < 0) 0x80000000L else 0L
        for (k in 0..3) out[1 + k] = (bits shr (24 - 8 * k)).toByte()
        return out
    }

    private val NUMBER = Regex("""(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?""")

    private fun tokenize(text: String): ByteArray {
        val out = ArrayList<Byte>()
        var i = 0
        var quoted = false
        var rem = false
        var name = false // inside a variable's name, where digits are letters
        var definition = 0 // 1 after DEF FN, 2 inside its brackets
        while (i < text.length) {
            val c = text[i]
            val esc = escape(text, i, emptyMap())
            if (esc != null) {
                out += esc.first.toByte()
                i = esc.second
                name = false
                continue
            }
            if (c == '"') quoted = !quoted
            if (!quoted && !rem && c != '"') {
                val match = SPELLINGS.firstOrNull { (spelling, _) ->
                    if (!text.regionMatches(i, spelling, 0, spelling.length, ignoreCase = true)) return@firstOrNull false
                    if (!spelling[0].isLetter()) return@firstOrNull true
                    // A keyword is not part of a longer word.
                    val before = i == 0 || !text[i - 1].isLetter()
                    val after = !spelling.last().isLetter() || i + spelling.length >= text.length || !text[i + spelling.length].isLetter()
                    before && after
                }
                if (match != null) {
                    val (spelling, token) = match
                    // The listing puts its own spaces round keywords.
                    if (spelling[0].isLetter()) while (out.isNotEmpty() && out.last() == ' '.code.toByte()) out.removeAt(out.lastIndex)
                    out += token.toByte()
                    i += spelling.length
                    // One space after REM is the listing's; any more are the remark's own.
                    if (spelling[0].isLetter()) {
                        if (TOKENS[token - FIRST] == "REM") { if (i < text.length && text[i] == ' ') i++ }
                        else while (i < text.length && text[i] == ' ') i++
                    }
                    name = false
                    when (TOKENS[token - FIRST]) {
                        "REM" -> rem = true
                        "DEF FN" -> definition = 1
                        "BIN" -> {
                            val digits = text.substring(i).takeWhile { it == '0' || it == '1' }
                            if (digits.isNotEmpty()) {
                                for (d in digits) out += d.code.toByte()
                                out += 0x0E.toByte()
                                out += number((digits.takeLast(16).toInt(2)).toDouble()).toList()
                                i += digits.length
                            }
                        }
                    }
                    continue
                }
                if (!name && (c.isDigit() || (c == '.' && i + 1 < text.length && text[i + 1].isDigit()))) {
                    val n = NUMBER.matchAt(text, i)!!.value
                    for (d in n) out += d.code.toByte()
                    out += 0x0E.toByte()
                    out += number(n.toDouble()).toList()
                    i += n.length
                    continue
                }
                if (definition == 1 && c == '(') definition = 2
                else if (definition == 2 && c == ')') definition = 0
                else if (definition == 1 && c == '=') definition = 0
                name = c.isLetter() || (name && c.isDigit())
            }
            out += code(c).toByte()
            // Each parameter of DEF FN leaves room for its value.
            if (definition == 2 && c != '(' && c != ',' && c != ' ' && (i + 1 >= text.length || text[i + 1] == ',' || text[i + 1] == ')')) {
                out += 0x0E.toByte()
                out += List(5) { 0.toByte() }
            }
            i++
        }
        return out.toByteArray()
    }

    private fun tapBlock(into: ByteArrayOutputStream, flag: Int, data: ByteArray) {
        val length = data.size + 2
        into.write(length)
        into.write(length shr 8)
        into.write(flag)
        into.write(data)
        var sum = flag
        for (b in data) sum = sum xor (b.toInt() and 0xFF)
        into.write(sum)
    }

    fun store(listing: String, old: ByteArray?, name: String): ByteArray {
        val program = ByteArrayOutputStream()
        for ((number, text) in lines(listing, 9999)) {
            val body = tokenize(text)
            program.write(number shr 8)
            program.write(number)
            program.write(body.size + 1)
            program.write((body.size + 1) shr 8)
            program.write(body)
            program.write(0x0D)
        }
        val found = old?.let { find(it) }
        if (old != null && old.isNotEmpty() && found == null) {
            throw BadProgram("THE TAPE THERE HOLDS NO BASIC PROGRAM: SAVE UNDER ANOTHER NAME")
        }
        val variables = found?.let { it.body.copyOfRange(programLength(it), it.body.size) } ?: ByteArray(0)
        val data = program.toByteArray() + variables
        if (data.size > 0xFF00) throw BadProgram("THE PROGRAM IS TOO LONG")
        val header = found?.header?.copyOfRange(1, 18) ?: ByteArray(17).also { h ->
            val plain = name.filter { it.code in 0x20..0x7E }.take(10).padEnd(10)
            plain.forEachIndexed { i, ch -> h[1 + i] = ch.code.toByte() }
            h[14] = 0x80.toByte() // starts only when told to
        }
        header[11] = data.size.toByte()
        header[12] = (data.size shr 8).toByte()
        header[15] = program.size().toByte()
        header[16] = (program.size() shr 8).toByte()
        val out = ByteArrayOutputStream()
        if (found != null) out.write(old, 0, found.headerAt)
        tapBlock(out, 0, header)
        tapBlock(out, 0xFF, data)
        if (found != null) out.write(old, found.end, old.size - found.end)
        return out.toByteArray()
    }
}
