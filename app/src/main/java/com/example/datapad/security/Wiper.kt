package com.example.datapad.security

import java.io.File
import java.io.RandomAccessFile

/**
 * ZZZ's eraser: every file under the given folders is overwritten with zeros,
 * synced to the storage, then deleted; then the folders' contents go. Pure
 * java.io: unit-tested on a temporary folder.
 *
 * Flash storage remaps blocks (wear levelling), so an overwrite cannot promise
 * the old blocks are gone; it does make sure the files are, and that a plain
 * file-level recovery finds zeros. Decided in docs/VISION.md, accepted.
 */
object Wiper {

    /** Wipes everything inside [roots], keeping the roots themselves. Returns files wiped. Never throws. */
    fun wipeContents(roots: List<File>): Int {
        var n = 0
        for (root in roots) {
            val children = root.listFiles() ?: continue
            for (c in children) n += wipe(c)
        }
        return n
    }

    private fun wipe(f: File): Int {
        // Never follow a link out of the folder being wiped.
        if (isLink(f)) { f.delete(); return 0 }
        if (f.isDirectory) {
            var n = 0
            f.listFiles()?.forEach { n += wipe(it) }
            f.delete()
            return n
        }
        overwrite(f)
        f.delete()
        return 1
    }

    private fun overwrite(f: File) {
        try {
            RandomAccessFile(f, "rw").use { raf ->
                val len = raf.length()
                val zeros = ByteArray(64 * 1024)
                var done = 0L
                raf.seek(0)
                while (done < len) {
                    val n = minOf(zeros.size.toLong(), len - done).toInt()
                    raf.write(zeros, 0, n)
                    done += n
                }
                raf.fd.sync()
            }
        } catch (_: Exception) {
            // Unwritable: it is still deleted.
        }
    }

    private fun isLink(f: File): Boolean = try {
        f.canonicalFile != File(f.parentFile?.canonicalFile, f.name)
    } catch (_: Exception) {
        false
    }
}
