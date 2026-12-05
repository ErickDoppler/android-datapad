package com.example.datapad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.lang.ref.WeakReference

/**
 * The full-screen desktop. A plain Activity (no AppCompat): the shell is a
 * single self-drawn view, and everything that has to outlive the window lives
 * in [DatapadService].
 */
class DesktopActivity : Activity() {

    private lateinit var desktop: DesktopView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)

        desktop = DesktopView(this)
        setContentView(desktop)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        enterImmersive()

        // Opening the datapad is consent to run it again.
        val prefs = Prefs(this)
        prefs.userQuit = false
        DatapadService.start(this)

        askNotificationPermission()
        askBatteryExemptionOnce(prefs)
        Log.i(TAG, "desktop up")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Dialogs and the notification shade bring the bars back; hide them again.
        if (hasFocus) enterImmersive()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    @SuppressLint("MissingSuperCall")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // The desktop is the bottom of the stack: Back never closes it.
        // (Back will dismiss menus and leave Draw Split once those exist.)
    }

    private fun enterImmersive() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun askNotificationPermission() {
        // Android 13+: without it the keep-alive notification is hidden, though
        // the service still runs.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemptionOnce(prefs: Prefs) {
        if (prefs.askedBatteryExemption) return
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        prefs.askedBatteryExemption = true
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            Log.w(TAG, "no battery-optimisation screen: $e")
        }
    }

    companion object {
        private const val TAG = "DesktopActivity"
        private const val REQ_NOTIFY = 1

        private var current: WeakReference<DesktopActivity>? = null

        /** Quit from the notification closes the window too. Main thread only. */
        fun finishIfOpen() {
            current?.get()?.finishAndRemoveTask()
        }
    }
}
