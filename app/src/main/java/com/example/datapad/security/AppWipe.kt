package com.example.datapad.security

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import com.example.datapad.DatapadApp
import com.example.datapad.desk.DesktopStore
import java.io.File

/**
 * ZZZ itself: wipes everything the datapad keeps and starts it again, blank.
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

    fun run(activity: Activity) {
        val app = activity.application as DatapadApp
        DesktopStore.frozen = true
        try {
            app.runtime.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "shutdown: $e")
        }
        for (name in PREFS) activity.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        val roots = ArrayList<File>()
        roots += activity.filesDir
        roots += activity.cacheDir
        roots += activity.noBackupFilesDir
        roots += activity.codeCacheDir
        roots += File(activity.applicationInfo.dataDir, "shared_prefs")
        roots += File(activity.applicationInfo.dataDir, "databases")
        activity.getExternalFilesDirs(null).filterNotNull().forEach { roots += it }
        activity.externalCacheDirs.filterNotNull().forEach { roots += it }
        val n = Wiper.wipeContents(roots)
        Log.i(TAG, "ZZZ: $n files wiped")

        // Start again from nothing.
        activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            activity.startActivity(it)
        }
        activity.finishAndRemoveTask()
        Process.killProcess(Process.myPid())
    }

    /** Every preferences file the datapad writes. */
    private val PREFS = listOf("datapad", SecurityStore.NAME)
}
