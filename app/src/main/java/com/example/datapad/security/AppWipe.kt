package com.example.datapad.security

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import com.example.datapad.DatapadApp
import com.example.datapad.desk.DesktopStore
import com.example.datapad.files.FileHub
import com.example.datapad.files.NetAuth
import java.io.File

/**
 * ZZZ itself: erases the chosen folder and everything the datapad keeps, then
 * starts it again, blank.
 *
 * The order matters. The tools are destroyed first, so none writes a file
 * after the wipe (a notepad saves when it stops). The desktop store is
 * frozen, so the in-memory layout cannot be written back. The preferences
 * are cleared through their own objects before their files go, or the cached
 * copies would be written again. Then the process ends and the datapad
 * starts fresh: no lock, no layout, no documents.
 */
object AppWipe {

    private const val TAG = "AppWipe"

    /** Main thread. The erasing itself runs on a worker: a full folder takes a while. */
    fun run(activity: Activity) {
        val app = activity.application as DatapadApp
        DesktopStore.frozen = true
        try {
            app.runtime.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "shutdown: $e")
        }
        val folder = app.security.config.zzzFolder
        Thread({
            // A running copy must stop writing before anything is erased.
            app.files.shutdown()
            app.code.freeze()
            // The chosen folder first, while the settings that name it are still
            // there: cut short, ZZZ can simply be run again.
            if (folder.isNotEmpty()) {
                val t = FolderWipe.run(app, folder)
                Log.i(TAG, "ZZZ: chosen folder, ${t.files} files erased, ${t.failed} failed")
            }
            app.files.auth.wipe()
            wipeOwn(app)
            activity.runOnUiThread { restart(activity) }
        }, "zzz").start()
    }

    private fun wipeOwn(c: Context) {
        for (name in PREFS) c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        val roots = ArrayList<File>()
        roots += c.filesDir
        roots += c.cacheDir
        roots += c.noBackupFilesDir
        roots += c.codeCacheDir
        roots += File(c.applicationInfo.dataDir, "shared_prefs")
        roots += File(c.applicationInfo.dataDir, "databases")
        c.getExternalFilesDirs(null).filterNotNull().forEach { roots += it }
        c.externalCacheDirs.filterNotNull().forEach { roots += it }
        val n = Wiper.wipeContents(roots)
        Log.i(TAG, "ZZZ: $n files wiped")
        // Let go of the chosen folder as well.
        for (p in c.contentResolver.persistedUriPermissions) {
            try {
                c.contentResolver.releasePersistableUriPermission(
                    p.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: Exception) {}
        }
    }

    /** Start again from nothing. */
    private fun restart(activity: Activity) {
        activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            activity.startActivity(it)
        }
        activity.finishAndRemoveTask()
        Process.killProcess(Process.myPid())
    }

    /** Every preferences file the datapad writes. */
    private val PREFS = listOf("datapad", SecurityStore.NAME, FileHub.NAME, NetAuth.NAME)
}
