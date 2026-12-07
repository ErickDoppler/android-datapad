package com.example.datapad.files

/** A match in a document: the bytes it covers, and what the wildcards caught. */
class Hit(val from: Long, val to: Long, val match: Wildcard.Match)

/**
 * Looks through a document of any size a block of whole lines at a time.
 * Pure, tested.
 */
class Search(
    private val doc: Doc,
    private val codec: Codec,
    private val wildcard: Wildcard,
    private val block: Int = 256 * 1024,
) {
    /**
     * Hands [take] every match starting at or after [from], in order, until it
     * answers false. [progress] says whether to go on.
     */
    fun run(from: Long, progress: (Long) -> Boolean = { true }, take: (Hit) -> Boolean) {
        var at = lineStart(from.coerceIn(0, doc.size))
        var taken = from
        while (at < doc.size) {
            if (!progress(at)) throw InterruptedException()
            var want = block
            var bytes: ByteArray
            var cut: Int
            while (true) {
                bytes = doc.bytes(at, at + want)
                val all = at + bytes.size >= doc.size
                cut = if (all) bytes.size else lastLine(bytes)
                // A line longer than the block, or fewer lines than the pattern spans: look further,
                // and past 4 MB give up on whole lines.
                if (all || want >= LONGEST || (cut > 0 && count(bytes, cut) > wildcard.lines)) break
                want *= 2
            }
            if (cut <= 0) cut = whole(bytes)
            val atEnd = at + cut >= doc.size
            // A pattern spanning lines needs the last few again with the next block.
            var next = cut
            if (!atEnd) repeat(wildcard.lines) { next = lastLine(bytes, next - 1).coerceAtLeast(0) }
            if (next <= 0) next = cut

            val text = codec.decode(bytes, 0, cut)
            var chars = 0
            var offset = 0L
            for (m in wildcard.findIn(text)) {
                offset += codec.byteLength(text, chars, m.start)
                chars = m.start
                if (!atEnd && offset >= next) break
                val start = at + offset
                if (start < taken) continue
                val end = start + codec.byteLength(text, m.start, m.end)
                taken = end
                if (!take(Hit(start, end, m))) return
            }
            at += next
        }
    }

    fun next(from: Long, progress: (Long) -> Boolean = { true }): Hit? {
        var found: Hit? = null
        run(from, progress) { found = it; false }
        return found
    }

    private fun count(bytes: ByteArray, upTo: Int): Int {
        var n = 0
        for (i in 0 until upTo) if (bytes[i] == '\n'.code.toByte()) n++
        return n
    }

    /** The start of the line holding [from], looking back at most 4 MB. */
    private fun lineStart(from: Long): Long {
        var end = from
        while (end > 0 && from - end < LONGEST) {
            val a = (end - 4096).coerceAtLeast(0)
            val i = doc.bytes(a, end).indexOfLast { it == '\n'.code.toByte() }
            if (i >= 0) return a + i + 1
            end = a
        }
        return end
    }

    /** Just after the last line end before [before]; 0 or less when there is none. */
    private fun lastLine(bytes: ByteArray, before: Int = bytes.size): Int {
        var i = before - 1
        while (i >= 0 && bytes[i] != '\n'.code.toByte()) i--
        return i + 1
    }

    /** The length of [bytes] without a UTF-8 character cut off at the end. */
    private fun whole(bytes: ByteArray): Int {
        var n = bytes.size
        while (n > bytes.size - 4 && n > 1 && bytes[n - 1].toInt() and 0xC0 == 0x80) n--
        return if (n > 1 && bytes[n - 1].toInt() and 0xC0 == 0xC0) n - 1 else bytes.size
    }

    private companion object {
        const val LONGEST = 4 * 1024 * 1024
    }
}
