package com.example.datapad.files

import java.io.IOException
import java.util.UUID

/** How far a job has got. Written by the worker, read by the screen. */
class Progress {
    @Volatile var phase = "SCANNING"
    @Volatile var totalBytes = 0L
    @Volatile var doneBytes = 0L
    @Volatile var totalFiles = 0
    @Volatile var doneFiles = 0
    @Volatile var current = ""
    @Volatile var cancelled = false
}

/** An entry and, for a folder, everything in it, as found before the job began. */
class Node(val path: String, val item: FileItem, val children: List<Node>) {
    val files: Int get() = if (item.isDir && !item.isLink) children.sumOf { it.files } else 1
    val bytes: Long get() = if (item.isDir) children.sumOf { it.bytes } else item.size
}

class Outcome(val done: Int, val skipped: Int, val failures: List<String>, val cancelled: Boolean) {
    fun summary(verb: String): String = buildString {
        append(if (cancelled) "$verb STOPPED" else "$verb DONE")
        append(": $done FILE${if (done == 1) "" else "S"}")
        if (skipped > 0) append(", $skipped SKIPPED")
        if (failures.isNotEmpty()) append(", ${failures.size} FAILED")
    }
}

private class Cancelled : RuntimeException()

/**
 * Copy, move and delete, over any [FileSys].
 *
 * The rules that keep files safe:
 *  - The source tree is listed before anything is written.
 *  - A copy is written beside its target under a temporary name and renamed
 *    over it only when complete, so a failure leaves the old file as it was.
 *  - A move deletes a source file only after its copy is in place, and a source
 *    folder only once it is empty.
 *  - Links are never followed.
 */
class FileOps(private val fsOf: (String) -> FileSys, val progress: Progress = Progress()) {

    private var done = 0
    private var skipped = 0
    private val failures = ArrayList<String>()

    /** Why [items] of [dir] cannot go to [dest], or null. */
    fun refusal(dir: String, items: List<FileItem>, dest: String): String? {
        if (dir == Paths.PLACES || dest == Paths.PLACES) return "NOT A FOLDER"
        val from = fsOf(dir).canonical(dir)
        val to = fsOf(dest).canonical(dest)
        if (from.equals(to, true)) return "SOURCE AND TARGET ARE THE SAME FOLDER"
        if (items.any { it.isDir && Paths.inside(to, Paths.child(from, it.name)) }) return "CANNOT PUT A FOLDER INSIDE ITSELF"
        return null
    }

    fun scan(dir: String, items: List<FileItem>): List<Node> = items.map { walk(Paths.child(dir, it.name), it, 0) }

    private fun walk(path: String, item: FileItem, depth: Int): Node {
        check()
        progress.current = item.name
        if (!item.isDir || item.isLink) return Node(path, item, emptyList())
        if (depth > MAX_DEPTH) throw IOException("FOLDERS TOO DEEP")
        return Node(path, item, fsOf(path).list(path).map { walk(Paths.child(path, it.name), it, depth + 1) })
    }

    fun copy(dir: String, items: List<FileItem>, dest: String, overwrite: Boolean): Outcome =
        transfer(dir, items, dest, overwrite, move = false)

    fun move(dir: String, items: List<FileItem>, dest: String, overwrite: Boolean): Outcome =
        transfer(dir, items, dest, overwrite, move = true)

    private fun transfer(dir: String, items: List<FileItem>, dest: String, overwrite: Boolean, move: Boolean): Outcome =
        run {
            refusal(dir, items, dest)?.let { throw IOException(it) }
            val tree = scan(dir, items)
            start(if (move) "MOVING" else "COPYING", tree, tree.sumOf { it.bytes })
            for (n in tree) place(n, dest, overwrite, move)
        }

    /** True when everything under [n] arrived (and, for a move, left its old place). */
    private fun place(n: Node, destDir: String, overwrite: Boolean, move: Boolean): Boolean {
        check()
        val name = n.item.name
        progress.current = name
        return try {
            val target = Paths.child(destDir, name)
            val to = fsOf(target)
            val from = fsOf(n.path)
            val there = to.info(target)
            if (move && there == null && from.canRename(n.path, target) && renamed(from, n, target)) return true
            if (n.item.isLink) {
                skipped++
                return false
            }
            if (n.item.isDir) {
                if (there == null) to.mkdir(target) else if (!there.isDir) throw IOException("A FILE IS IN THE WAY")
                var all = true
                for (child in n.children) if (!place(child, target, overwrite, move)) all = false
                if (move && all) from.delete(n.path)
                all
            } else {
                if (there?.isDir == true) throw IOException("A FOLDER IS IN THE WAY")
                if (there != null && !overwrite) {
                    skipped++
                    progress.doneBytes += n.item.size
                    progress.doneFiles++
                    return false
                }
                copyFile(n, destDir, target, there != null, move)
                if (move) from.delete(n.path)
                done++
                progress.doneFiles++
                true
            }
        } catch (e: Cancelled) {
            throw e
        } catch (e: Exception) {
            failures += "$name: ${reason(e)}"
            false
        }
    }

    /** The quick way to move: nothing to copy. False when the drive will not (another volume). */
    private fun renamed(fs: FileSys, n: Node, target: String): Boolean = try {
        fs.rename(n.path, target, false)
        done += n.files
        progress.doneFiles += n.files
        progress.doneBytes += n.bytes
        true
    } catch (e: IOException) {
        false
    }

    private fun copyFile(n: Node, destDir: String, target: String, replace: Boolean, move: Boolean) {
        val from = fsOf(n.path)
        val to = fsOf(target)
        val tempName = tempName()
        val temp = Paths.child(destDir, tempName)
        var finished = false
        try {
            var written = 0L
            from.read(n.path).use { input ->
                to.write(temp).use { output ->
                    val buf = ByteArray(BLOCK)
                    while (true) {
                        check()
                        val got = input.read(buf)
                        if (got < 0) break
                        output.write(buf, 0, got)
                        written += got
                        progress.doneBytes += got
                    }
                }
            }
            if (written < n.item.size) throw IOException("COPY CAME UP SHORT")
            // Two spellings of one share (a name and its address) look like two
            // folders. If the new file shows up beside the source, they are one,
            // and deleting the source would delete the copy.
            if (move && Paths.isNet(n.path) && Paths.isNet(target) &&
                from.info(Paths.child(Paths.parent(n.path), tempName)) != null
            ) throw IOException("SOURCE AND TARGET ARE THE SAME FOLDER")
            to.rename(temp, target, replace)
            finished = true
            to.setModified(target, n.item.modified)
        } finally {
            if (!finished) try { to.delete(temp) } catch (_: Exception) {}
        }
    }

    /**
     * Deletes. [secure] first writes random bytes over each file and renames it
     * to a meaningless name. (Flash storage may still keep old blocks.)
     */
    fun delete(dir: String, items: List<FileItem>, secure: Boolean): Outcome = run {
        if (dir == Paths.PLACES) throw IOException("NOT A FOLDER")
        val tree = scan(dir, items)
        start(if (secure) "SHREDDING" else "DELETING", tree, if (secure) tree.sumOf { it.bytes } else 0)
        for (n in tree) remove(n, secure)
    }

    private fun remove(n: Node, secure: Boolean): Boolean {
        check()
        progress.current = n.item.name
        var all = true
        for (child in n.children) if (!remove(child, secure)) all = false
        // The children's failures say why; a folder that still holds them stays.
        if (!all) return false
        return try {
            val fs = fsOf(n.path)
            var path = n.path
            if (secure && !n.item.isLink) {
                if (!n.item.isDir) fs.scrub(path, n.item.size) { progress.doneBytes += it; check() }
                val blank = Paths.child(Paths.parent(path), tempName())
                fs.rename(path, blank, false)
                path = blank
            }
            fs.delete(path)
            if (!n.item.isDir || n.item.isLink) {
                done++
                progress.doneFiles++
            }
            true
        } catch (e: Cancelled) {
            throw e
        } catch (e: Exception) {
            failures += "${n.item.name}: ${reason(e)}"
            false
        }
    }

    /** Replaces a file's contents the same careful way a copy does (the text editor's SAVE). */
    fun save(path: String, write: (java.io.OutputStream) -> Unit) {
        val fs = fsOf(path)
        val temp = Paths.child(Paths.parent(path), tempName())
        var finished = false
        try {
            fs.write(temp).use(write)
            fs.rename(temp, path, true)
            finished = true
        } finally {
            if (!finished) try { fs.delete(temp) } catch (_: Exception) {}
        }
    }

    private fun start(phase: String, tree: List<Node>, bytes: Long) {
        progress.totalFiles = tree.sumOf { it.files }
        progress.totalBytes = bytes
        progress.phase = phase
    }

    private fun run(work: () -> Unit): Outcome {
        var stopped = false
        try {
            work()
        } catch (e: Cancelled) {
            stopped = true
        } catch (e: Exception) {
            failures += reason(e)
        }
        return Outcome(done, skipped, failures.toList(), stopped)
    }

    private fun check() {
        if (progress.cancelled) throw Cancelled()
    }

    private fun tempName() = ".dp-" + UUID.randomUUID().toString().take(12) + ".part"

    companion object {
        /**
         * Gives [old] in [dir] the name [new]. Never writes over another file. A
         * change of letter case alone goes by way of a temporary name, since a
         * share or shared storage would see the target as already there.
         */
        fun rename(fs: FileSys, dir: String, old: String, new: String) {
            if (old == new) return
            val from = Paths.child(dir, old)
            val to = Paths.child(dir, new)
            if (!old.equals(new, true)) {
                if (fs.info(to) != null) throw IOException("ALREADY EXISTS: $new")
                fs.rename(from, to, false)
                return
            }
            val between = Paths.child(dir, ".dp-${System.nanoTime()}.part")
            fs.rename(from, between, false)
            try {
                fs.rename(between, to, false)
            } catch (e: IOException) {
                fs.rename(between, from, false)
                throw e
            }
        }

        private const val BLOCK = 128 * 1024
        private const val MAX_DEPTH = 64

        fun reason(e: Throwable): String = (e.message ?: e.javaClass.simpleName).uppercase(java.util.Locale.US).take(80)
    }
}
