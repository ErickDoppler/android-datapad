package com.example.datapad.files

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/** Bytes that can be read from anywhere: a file, without loading it. */
interface ByteSource : Closeable {
    val size: Long
    fun read(at: Long, into: ByteArray, off: Int, len: Int)
    override fun close() {}
}

class ArraySource(private val bytes: ByteArray) : ByteSource {
    override val size get() = bytes.size.toLong()
    override fun read(at: Long, into: ByteArray, off: Int, len: Int) {
        System.arraycopy(bytes, at.toInt(), into, off, len)
    }
}

class FileSource(path: String) : ByteSource {
    private val file = RandomAccessFile(path, "r")
    override val size = file.length()

    @Synchronized
    override fun read(at: Long, into: ByteArray, off: Int, len: Int) {
        file.seek(at)
        try {
            file.readFully(into, off, len)
        } catch (e: java.io.EOFException) {
            throw IOException("THE FILE GOT SHORTER")
        }
    }

    override fun close() = file.close()
}

/**
 * A file being edited, however big: the original stays where it is and the
 * changes are kept beside it as a list of pieces (a piece table). Pure, tested.
 */
class Doc(private val source: ByteSource) : Closeable {

    /** [length] bytes at [from], of the original or of what was typed. */
    private class Piece(val added: Boolean, val from: Long, val length: Long)

    private var pieces = ArrayList<Piece>()
    private var starts = LongArray(0)
    private var added = ByteArray(1024)
    private var addedSize = 0

    var size = 0L
        private set

    var dirty = false
        private set

    init {
        if (source.size > 0) pieces.add(Piece(false, 0, source.size))
        index()
    }

    private fun index() {
        starts = LongArray(pieces.size)
        var at = 0L
        for ((i, p) in pieces.withIndex()) {
            starts[i] = at
            at += p.length
        }
        size = at
    }

    /** The piece holding the byte at [at]. */
    private fun find(at: Long): Int {
        val i = starts.binarySearch(at)
        return if (i >= 0) i else -i - 2
    }

    @Synchronized
    fun read(at: Long, into: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        var done = 0
        var i = find(at)
        while (done < len) {
            val p = pieces[i]
            val inside = at + done - starts[i]
            val n = minOf(p.length - inside, (len - done).toLong()).toInt()
            if (p.added) System.arraycopy(added, (p.from + inside).toInt(), into, off + done, n)
            else source.read(p.from + inside, into, off + done, n)
            done += n
            i++
        }
    }

    /** The bytes from [from] until [to], or as many as there are. */
    fun bytes(from: Long, to: Long): ByteArray {
        val a = from.coerceIn(0, size)
        val out = ByteArray((to.coerceIn(a, size) - a).toInt())
        read(a, out, 0, out.size)
        return out
    }

    /** Whether the byte at [at] was typed. */
    @Synchronized
    fun changed(at: Long): Boolean = at in 0 until size && pieces[find(at)].added

    private fun keep(bytes: ByteArray): Piece {
        if (addedSize + bytes.size > added.size) added = added.copyOf(maxOf(added.size * 2, addedSize + bytes.size))
        System.arraycopy(bytes, 0, added, addedSize, bytes.size)
        val p = Piece(true, addedSize.toLong(), bytes.size.toLong())
        addedSize += bytes.size
        return p
    }

    class Edit(val from: Long, val to: Long, val bytes: ByteArray)

    fun splice(from: Long, to: Long, bytes: ByteArray) = apply(listOf(Edit(from, to, bytes)))

    /** Replaces several ranges at once: in order, not overlapping. One pass however many. */
    @Synchronized
    fun apply(edits: List<Edit>) {
        if (edits.isEmpty()) return
        val out = ArrayList<Piece>(pieces.size + edits.size * 2)
        var i = 0
        var used = 0L // of pieces[i]
        var at = 0L

        fun advance(until: Long, copy: Boolean) {
            while (at < until) {
                val p = pieces[i]
                val n = minOf(p.length - used, until - at)
                if (copy) out.add(if (n == p.length) p else Piece(p.added, p.from + used, n))
                used += n
                at += n
                if (used == p.length) {
                    i++
                    used = 0
                }
            }
        }

        for (e in edits) {
            advance(e.from, true)
            if (e.bytes.isNotEmpty()) out.add(keep(e.bytes))
            advance(e.to, false)
        }
        advance(size, true)
        pieces = out
        index()
        dirty = true
    }

    /** What is here now is what is on disk. */
    fun saved() {
        dirty = false
    }

    fun writeTo(out: OutputStream, progress: (Long) -> Unit = {}) {
        val buf = ByteArray(256 * 1024)
        var at = 0L
        while (at < size) {
            val n = minOf(buf.size.toLong(), size - at).toInt()
            read(at, buf, 0, n)
            out.write(buf, 0, n)
            at += n
            progress(at)
        }
    }

    override fun close() = source.close()
}

/**
 * Where each screen row of a text starts: after every line end, and every
 * [columns] characters of a long line. One Int per row, so a 120 MB log fits
 * easily. Pure, tested.
 */
class Rows private constructor(private val columns: Int, private val utf8: Boolean) {

    private var starts = IntArray(1024)

    var count = 0
        private set

    fun start(row: Int): Long = starts[row].toLong()

    /** The row holding the byte at [at]. */
    fun rowOf(at: Long): Int {
        val i = starts.binarySearch(at.toInt(), 0, count)
        return (if (i >= 0) i else -i - 2).coerceIn(0, (count - 1).coerceAtLeast(0))
    }

    private fun add(at: Long) {
        if (count == starts.size) starts = starts.copyOf(count * 2)
        starts[count++] = at.toInt()
    }

    /** Adds the rows of [from] until [to]; [from] starts a line. */
    private fun scan(doc: Doc, from: Long, to: Long, progress: (Long) -> Boolean) {
        val buf = ByteArray(256 * 1024)
        var at = from
        var column = 0
        var fresh = true
        while (at < to) {
            if (!progress(at)) throw InterruptedException()
            val n = minOf(buf.size.toLong(), to - at).toInt()
            doc.read(at, buf, 0, n)
            for (i in 0 until n) {
                val b = buf[i].toInt()
                if (fresh) {
                    add(at + i)
                    fresh = false
                    column = 0
                }
                if (b == '\n'.code) {
                    fresh = true
                    continue
                }
                if (b == '\r'.code) continue
                // A UTF-8 continuation byte belongs to the character before it.
                if (utf8 && b and 0xC0 == 0x80) continue
                val wide = if (b == '\t'.code) 4 - column % 4 else 1
                if (column + wide > columns) {
                    add(at + i)
                    column = if (b == '\t'.code) 4 else 1
                } else {
                    column += wide
                }
            }
            at += n
        }
    }

    private fun startsLine(doc: Doc, at: Long) = at == 0L || doc.bytes(at - 1, at)[0] == '\n'.code.toByte()

    /**
     * Brings the index up to date after the bytes from [from] until [to] became
     * [length] bytes, rereading only the lines touched. [doc] is already changed.
     */
    fun update(doc: Doc, from: Long, to: Long, length: Int) {
        val delta = length - (to - from)
        // Back to the start of the line the change begins in (rows before it have not moved).
        var first = rowOf((from - 1).coerceAtLeast(0))
        while (first > 0 && !startsLine(doc, start(first))) first--
        // On to the first row after the change that still starts a line.
        var last = first + 1
        while (last < count && !(start(last) > to && startsLine(doc, start(last) + delta))) last++
        val tail = if (last >= count) IntArray(0) else IntArray(count - last) { (starts[last + it] + delta).toInt() }
        val begin = if (count == 0) 0 else start(first)
        count = first
        scan(doc, begin, if (tail.isEmpty()) doc.size else tail[0].toLong()) { true }
        for (v in tail) add(v.toLong())
        if (count == 0) add(0)
    }

    companion object {
        /** [progress] says whether to go on. */
        fun of(doc: Doc, columns: Int, utf8: Boolean, progress: (Long) -> Boolean = { true }): Rows {
            val r = Rows(columns.coerceAtLeast(8), utf8)
            r.scan(doc, 0, doc.size, progress)
            if (r.count == 0) r.add(0)
            return r
        }
    }
}
