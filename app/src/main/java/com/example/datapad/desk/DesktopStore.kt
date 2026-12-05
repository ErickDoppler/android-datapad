package com.example.datapad.desk

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File

/**
 * Two files in the app's private storage:
 *
 *  - `desktop.json`: the live desktop, written after every edit so a restart
 *    (or Android killing us) never loses the layout.
 *  - `desktop-saved.json`: the snapshot Save All writes and Load All restores.
 *
 * Writes go through [AtomicFile], so a crash mid-write leaves the old file. A
 * file that will not parse is kept beside the original as `.bad` for diagnosis
 * and the desktop starts blank rather than refusing to start.
 */
class DesktopStore(context: Context) {

    private val dir = context.applicationContext.filesDir
    private val live = AtomicFile(File(dir, "desktop.json"))
    private val saved = AtomicFile(File(dir, "desktop-saved.json"))

    fun loadLive(): DesktopState = read(live) ?: DesktopState()

    fun saveLive(state: DesktopState) {
        if (!frozen) write(live, state)
    }

    fun hasSnapshot(): Boolean = saved.baseFile.exists()

    fun saveSnapshot(state: DesktopState): Boolean = !frozen && write(saved, state)

    fun loadSnapshot(): DesktopState? = read(saved)

    private fun read(f: AtomicFile): DesktopState? {
        if (!f.baseFile.exists()) return null
        val text = try {
            String(f.readFully(), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "cannot read ${f.baseFile.name}: $e")
            return null
        }
        val state = DesktopJson.read(text)
        if (state == null) {
            Log.w(TAG, "${f.baseFile.name} is not a valid desktop; kept as .bad")
            try {
                File(f.baseFile.path + ".bad").writeText(text)
            } catch (_: Exception) {
            }
        }
        return state
    }

    private fun write(f: AtomicFile, state: DesktopState): Boolean {
        val out = try {
            f.startWrite()
        } catch (e: Exception) {
            Log.w(TAG, "cannot write ${f.baseFile.name}: $e")
            return false
        }
        return try {
            out.write(DesktopJson.write(state).toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
            true
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "cannot write ${f.baseFile.name}: $e")
            false
        }
    }

    companion object {
        /** Set by ZZZ before it wipes: nothing may be written back afterwards. */
        @Volatile var frozen = false

        private const val TAG = "DesktopStore"
    }
}
