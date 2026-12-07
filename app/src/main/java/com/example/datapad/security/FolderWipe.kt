package com.example.datapad.security

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.FileOutputStream
import java.net.URLDecoder

/** A file or folder inside the chosen one. */
interface Entry {
    val isFolder: Boolean
    fun children(): List<Entry>

    /** Zeroes a file's bytes. May fail quietly: the file is still deleted. */
    fun overwrite()

    /** False when it is still there. */
    fun delete(): Boolean
}

/**
 * The walk over the folder the user chose for ZZZ: every file overwritten and
 * deleted, then the emptied folders, deepest first. The chosen folder itself
 * stays. Pure: unit-tested.
 */
object TreeWiper {

    data class Tally(val files: Int = 0, val failed: Int = 0) {
        operator fun plus(o: Tally) = Tally(files + o.files, failed + o.failed)
    }

    fun wipeContents(root: Entry): Tally = inside(root, 0)

    private fun inside(folder: Entry, depth: Int): Tally {
        var t = Tally()
        val children = try {
            folder.children()
        } catch (_: Exception) {
            return Tally(failed = 1)
        }
        for (c in children) t += one(c, depth)
        return t
    }

    private fun one(e: Entry, depth: Int): Tally {
        var t = Tally()
        // One unreachable file must not stop the rest.
        try {
            if (e.isFolder) {
                if (depth >= MAX_DEPTH) return Tally(failed = 1)
                t += inside(e, depth + 1)
                if (!e.delete()) t += Tally(failed = 1)
            } else {
                try { e.overwrite() } catch (_: Exception) {}
                t += if (e.delete()) Tally(files = 1) else Tally(failed = 1)
            }
        } catch (_: Exception) {
            t += Tally(failed = 1)
        }
        return t
    }

    private const val MAX_DEPTH = 64
}

/** The chosen folder through Android's Storage Access Framework. */
object FolderWipe {

    private const val TAG = "FolderWipe"

    /** "Secret/Plans" from the picker's tree URI, or "SD card: Secret" for another volume. */
    fun name(treeUri: String): String {
        val id = try {
            URLDecoder.decode(treeUri.substringAfter("/tree/", "").substringBefore('/'), "UTF-8")
        } catch (_: Exception) {
            ""
        }
        if (id.isEmpty()) return "CHOSEN FOLDER"
        val volume = id.substringBefore(':', "")
        val path = id.substringAfter(':')
        return when {
            volume.isEmpty() -> path
            volume == "primary" -> path.ifEmpty { "INTERNAL STORAGE" }
            else -> "$volume: $path"
        }
    }

    /** Whether the folder is still there and the permission to it still held. */
    fun reachable(c: Context, treeUri: String): Boolean = try {
        val tree = Uri.parse(treeUri)
        c.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission } &&
            c.contentResolver.query(
                DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
                arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null,
            )?.use { it.moveToFirst() } == true
    } catch (_: Exception) {
        false
    }

    /** Erases everything inside the folder. Slow for a full one: not on the main thread. */
    fun run(c: Context, treeUri: String): TreeWiper.Tally = try {
        val tree = Uri.parse(treeUri)
        TreeWiper.wipeContents(Doc(c, tree, DocumentsContract.getTreeDocumentId(tree), true, 0))
    } catch (e: Exception) {
        Log.w(TAG, "cannot erase: $e")
        TreeWiper.Tally(failed = 1)
    }

    private class Doc(
        private val c: Context,
        private val tree: Uri,
        private val id: String,
        override val isFolder: Boolean,
        private val size: Long,
    ) : Entry {

        private val uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, id)

        override fun children(): List<Entry> {
            val out = ArrayList<Entry>()
            val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
            c.contentResolver.query(list, columns, null, null, null)!!.use { q ->
                while (q.moveToNext()) {
                    out += Doc(c, tree, q.getString(0), q.getString(1) == Document.MIME_TYPE_DIR, q.getLong(2))
                }
            }
            return out
        }

        override fun overwrite() {
            // "rw" keeps the length, so the zeros land on the file's own blocks.
            c.contentResolver.openFileDescriptor(uri, "rw")?.use { fd ->
                val len = maxOf(size, fd.statSize)
                val out = FileOutputStream(fd.fileDescriptor)
                val zeros = ByteArray(64 * 1024)
                var done = 0L
                while (done < len) {
                    val n = minOf(zeros.size.toLong(), len - done).toInt()
                    out.write(zeros, 0, n)
                    done += n
                }
                fd.fileDescriptor.sync()
            }
        }

        override fun delete(): Boolean = DocumentsContract.deleteDocument(c.contentResolver, uri)
    }
}
