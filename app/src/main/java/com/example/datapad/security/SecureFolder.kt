package com.example.datapad.security

import android.content.Context
import android.os.Environment
import com.example.datapad.DatapadApp
import java.io.File
import java.io.IOException
import java.net.URLDecoder

/**
 * The folder ZZZ erases, as the place the datapad saves its documents: DOCS,
 * with DOWNLOADS and DCIM beside it for the tools that will fill them. It is a
 * plain folder; writing there needs the same storage access the file browser
 * asks for, and without it the datapad's own storage is used instead.
 */
object SecureFolder {

    private const val AUTHORITY = "com.android.externalstorage.documents"
    val SUBFOLDERS = listOf("DOCS", "DOWNLOADS", "DCIM")

    /**
     * The path of a folder picked with Android's picker, or null where the
     * picker's address is not one of a folder on this device. Pure: unit-tested.
     * [primary] is the top of the internal storage.
     */
    fun path(treeUri: String, primary: String): String? {
        if (!treeUri.startsWith("content://$AUTHORITY/tree/")) return null
        val id = try {
            // A "+" in a name is itself, not a space.
            URLDecoder.decode(treeUri.substringAfter("/tree/").substringBefore('/').replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (':' !in id) return null
        val volume = id.substringBefore(':')
        val rest = id.substringAfter(':').trim('/')
        if (rest.split('/').any { it == ".." || it == "." }) return null
        val top = when {
            volume == "primary" -> primary
            volume == "home" -> "$primary/Documents"
            volume.matches(Regex("[0-9A-Za-z]{4}-[0-9A-Za-z]{4}")) -> "/storage/$volume"
            else -> return null
        }
        return if (rest.isEmpty()) top else "$top/$rest"
    }

    /** The chosen folder's path while ZZZ is on and a folder is chosen, whether or not it can be written. */
    fun chosen(context: Context): String? {
        val config = (context.applicationContext as DatapadApp).security.config
        if (!config.zzz || config.zzzFolder.isEmpty()) return null
        @Suppress("DEPRECATION")
        return path(config.zzzFolder, Environment.getExternalStorageDirectory().path)
    }

    /** DOCS in the chosen folder, if the datapad can save there; null otherwise. */
    fun docs(context: Context): File? {
        val root = File(chosen(context) ?: return null)
        // A folder that has gone is not made again: it may have been removed on purpose.
        if (!root.isDirectory) return null
        for (name in SUBFOLDERS) File(root, name).mkdir()
        val docs = File(root, "DOCS")
        return try {
            File.createTempFile("probe", null, docs).delete()
            docs
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
