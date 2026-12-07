package com.example.datapad.runner

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * The example programs and the language reference that come with the app,
 * copied out to DATAPAD FILES/Code so they can be opened, read and changed.
 * A file the user has already is never overwritten.
 */
object Examples {

    private const val ASSETS = "runner"

    /** Where the examples are, after copying what is missing; null without shared storage. */
    fun folder(context: Context): File? {
        val code = File(context.getExternalFilesDir(null) ?: return null, "Code")
        try {
            copy(context, ASSETS, code)
        } catch (e: IOException) {
            Log.w("Runner", "cannot copy the examples: ${e.message}")
        }
        return File(code, "Examples").takeIf { it.isDirectory }
    }

    private fun copy(context: Context, from: String, to: File) {
        val inside = context.assets.list(from).orEmpty()
        if (inside.isEmpty()) {
            if (!to.exists()) {
                to.parentFile?.mkdirs()
                context.assets.open(from).use { input -> to.outputStream().use { input.copyTo(it) } }
            }
            return
        }
        to.mkdirs()
        for (name in inside) copy(context, "$from/$name", File(to, name))
    }
}
