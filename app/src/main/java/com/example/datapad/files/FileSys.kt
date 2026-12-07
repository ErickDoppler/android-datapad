package com.example.datapad.files

import com.example.datapad.runner.RamDrive
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.SecureRandom

/**
 * What the browser needs of a place that holds files: this device or a share.
 * Every call may block and fails with [IOException]; none belongs on the main
 * thread.
 */
interface FileSys {
    fun list(dir: String): List<FileItem>

    /** Null when there is nothing there. */
    fun info(path: String): FileItem?

    fun read(path: String): InputStream

    /** A new file, or an existing one emptied. */
    fun write(path: String): OutputStream

    fun mkdir(path: String)

    /** A file, a link, or an empty folder. */
    fun delete(path: String)

    /** Within one drive or share. With [replace] an existing file at [to] gives way. */
    fun rename(from: String, to: String, replace: Boolean)

    /** Whether [rename] can move one to the other, so no copying is needed. */
    fun canRename(from: String, to: String): Boolean

    /** Writes random bytes over all [size] bytes of a file and flushes them out. */
    fun scrub(path: String, size: Long, step: (Int) -> Unit)

    fun setModified(path: String, time: Long) {}

    /** The address with links resolved, to tell two spellings of one folder apart. */
    fun canonical(path: String): String = path
}

/** A place that is not there: a program's drive seen from outside its window. */
object NoFs : FileSys {
    private fun no(): Nothing = throw IOException("NOT AVAILABLE")
    override fun list(dir: String): List<FileItem> = no()
    override fun info(path: String): FileItem? = no()
    override fun read(path: String): InputStream = no()
    override fun write(path: String): OutputStream = no()
    override fun mkdir(path: String) = no()
    override fun delete(path: String) = no()
    override fun rename(from: String, to: String, replace: Boolean) = no()
    override fun canRename(from: String, to: String) = false
    override fun scrub(path: String, size: Long, step: (Int) -> Unit) = no()
}

/** The device's own storage. */
object LocalFs : FileSys {

    private fun item(f: File) = FileItem(
        f.name, f.isDirectory, if (f.isDirectory) 0 else f.length(), f.lastModified(),
        java.nio.file.Files.isSymbolicLink(f.toPath()),
    )

    override fun list(dir: String): List<FileItem> {
        val all = File(dir).listFiles() ?: throw IOException(if (File(dir).isDirectory) "NO ACCESS" else "NO SUCH FOLDER")
        return all.map(::item)
    }

    override fun info(path: String): FileItem? {
        val f = File(path)
        return if (f.exists() || java.nio.file.Files.isSymbolicLink(f.toPath())) item(f) else null
    }

    override fun read(path: String): InputStream = FileInputStream(path)

    override fun write(path: String): OutputStream = FileOutputStream(path)

    override fun mkdir(path: String) {
        if (!File(path).mkdir()) throw IOException("CANNOT MAKE THE FOLDER")
    }

    override fun delete(path: String) {
        if (!File(path).delete()) throw IOException("CANNOT DELETE")
    }

    override fun rename(from: String, to: String, replace: Boolean) {
        if (!replace && File(to).exists()) throw IOException("ALREADY EXISTS")
        // Atomic, so it never turns into a silent copy onto another volume.
        try {
            java.nio.file.Files.move(File(from).toPath(), File(to).toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            throw IOException("CANNOT RENAME")
        }
    }

    // Another volume makes the rename itself fail, and the caller copies instead.
    override fun canRename(from: String, to: String) =
        !Paths.isNet(from) && !Paths.isNet(to) && !RamDrive.isRam(from) && !RamDrive.isRam(to)

    override fun scrub(path: String, size: Long, step: (Int) -> Unit) {
        val random = SecureRandom()
        val buf = ByteArray(64 * 1024)
        RandomAccessFile(path, "rw").use { f ->
            var left = size
            while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                random.nextBytes(buf)
                f.write(buf, 0, n)
                left -= n
                step(n)
            }
            f.fd.sync()
        }
    }

    override fun setModified(path: String, time: Long) {
        if (time > 0) File(path).setLastModified(time)
    }

    override fun canonical(path: String): String = File(path).canonicalPath
}
