package com.example.datapad.runner

import com.example.datapad.files.FileItem
import com.example.datapad.files.FileSys
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The room all RAM drives share. A drive takes from it only as files are written. */
class DrivePool(val limit: Long) {
    var used = 0L
        private set

    @Synchronized
    fun take(bytes: Long) {
        if (bytes > 0 && used + bytes > limit) throw IOException("DRIVE FULL")
        used = (used + bytes).coerceAtLeast(0)
    }
}

/**
 * A program's own drive, held in memory and gone with it. Paths start at
 * [ROOT]; the program itself may leave that off. Safe from any thread: the file
 * manager copies in and out while the program runs. Names ignore case, as on
 * the old machines. Pure.
 */
class RamDrive(private val pool: DrivePool) : FileSys {

    private class Node(var name: String, val dir: Boolean) {
        var data = ByteArray(0)
        var modified = System.currentTimeMillis()
        val kids = LinkedHashMap<String, Node>()
    }

    private val root = Node("", true)

    private fun parts(path: String): List<String> {
        val out = ArrayList<String>()
        for (p in path.removePrefix(ROOT).split('/', '\\')) {
            when (p) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                else -> out += p
            }
        }
        return out
    }

    private fun find(path: List<String>): Node? {
        var n = root
        for (p in path) n = n.kids[p.lowercase()] ?: return null
        return n
    }

    private fun need(path: String): Node = find(parts(path)) ?: throw IOException("NO SUCH FILE")

    private fun folderOf(path: String): Pair<Node, String> {
        val p = parts(path)
        if (p.isEmpty()) throw IOException("NO NAME")
        if (p.last().length > 120) throw IOException("NAME TOO LONG")
        val dir = find(p.dropLast(1)) ?: throw IOException("NO SUCH FOLDER")
        if (!dir.dir) throw IOException("NOT A FOLDER")
        return dir to p.last()
    }

    private fun item(n: Node) = FileItem(n.name, n.dir, n.data.size.toLong(), n.modified)

    @Synchronized
    override fun list(dir: String): List<FileItem> {
        val n = need(dir)
        if (!n.dir) throw IOException("NOT A FOLDER")
        return n.kids.values.map(::item)
    }

    @Synchronized
    override fun info(path: String): FileItem? = find(parts(path))?.let(::item)

    @Synchronized
    fun bytes(path: String): ByteArray {
        val n = need(path)
        if (n.dir) throw IOException("THAT IS A FOLDER")
        return n.data
    }

    @Synchronized
    fun put(path: String, data: ByteArray, append: Boolean = false) {
        val (dir, name) = folderOf(path)
        val old = dir.kids[name.lowercase()]
        if (old?.dir == true) throw IOException("THAT IS A FOLDER")
        val next = if (append && old != null) old.data + data else data
        pool.take(next.size.toLong() - (old?.data?.size ?: 0))
        val n = old ?: Node(name, false).also { dir.kids[name.lowercase()] = it }
        n.data = next
        n.modified = System.currentTimeMillis()
    }

    override fun read(path: String): InputStream = ByteArrayInputStream(bytes(path))

    override fun write(path: String): OutputStream {
        put(path, ByteArray(0))
        return object : OutputStream() {
            private val buffer = ByteArrayOutputStream()
            private var closed = false

            override fun write(b: Int) {
                room(1)
                buffer.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                room(len)
                buffer.write(b, off, len)
            }

            private fun room(more: Int) {
                // Said while writing, not only at the end, so a huge copy stops early.
                if (buffer.size().toLong() + more > pool.limit - pool.used) throw IOException("DRIVE FULL")
            }

            override fun close() {
                if (closed) return
                closed = true
                put(path, buffer.toByteArray())
            }
        }
    }

    @Synchronized
    override fun mkdir(path: String) {
        val (dir, name) = folderOf(path)
        if (dir.kids.containsKey(name.lowercase())) throw IOException("ALREADY EXISTS")
        dir.kids[name.lowercase()] = Node(name, true)
    }

    @Synchronized
    override fun delete(path: String) {
        val (dir, name) = folderOf(path)
        val n = dir.kids[name.lowercase()] ?: throw IOException("NO SUCH FILE")
        if (n.dir && n.kids.isNotEmpty()) throw IOException("FOLDER NOT EMPTY")
        dir.kids.remove(name.lowercase())
        pool.take(-n.data.size.toLong())
    }

    @Synchronized
    override fun rename(from: String, to: String, replace: Boolean) {
        val (fromDir, fromName) = folderOf(from)
        val n = fromDir.kids[fromName.lowercase()] ?: throw IOException("NO SUCH FILE")
        val (toDir, toName) = folderOf(to)
        val there = toDir.kids[toName.lowercase()]
        if (there != null && there !== n) {
            if (!replace || there.dir) throw IOException("ALREADY EXISTS")
            pool.take(-there.data.size.toLong())
        }
        if (n.dir && parts(to).size > parts(from).size &&
            parts(to).take(parts(from).size).map { it.lowercase() } == parts(from).map { it.lowercase() }
        ) throw IOException("CANNOT MOVE A FOLDER INTO ITSELF")
        fromDir.kids.remove(fromName.lowercase())
        n.name = toName
        toDir.kids[toName.lowercase()] = n
    }

    override fun canRename(from: String, to: String) = isRam(from) && isRam(to)

    override fun scrub(path: String, size: Long, step: (Int) -> Unit) {
        synchronized(this) { need(path).data.fill(0) }
        step(size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    /** Gives the room back. */
    @Synchronized
    fun erase() {
        fun total(n: Node): Long = n.data.size + n.kids.values.sumOf(::total)
        pool.take(-total(root))
        root.kids.clear()
    }

    @get:Synchronized
    val empty: Boolean get() = root.kids.isEmpty()

    companion object {
        const val ROOT = "/@drive"

        fun isRam(path: String) = path == ROOT || path.startsWith("$ROOT/")
    }
}
