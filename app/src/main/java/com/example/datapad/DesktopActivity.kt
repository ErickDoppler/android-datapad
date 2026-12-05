package com.example.datapad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.view.KeyEvent
import com.example.datapad.sensors.DisplayRotation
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

        val prefs = Prefs(this)
        requestedOrientation = TURNS[prefs.screenTurn]
        DisplayRotation.start(this)

        val app = application as DatapadApp
        app.runtime.askPermissions = { perms ->
            requestPermissions(perms, REQ_TOOL)
            true
        }
        desktop = DesktopView(this, application as DatapadApp)
        setContentView(desktop)
        // A fresh launch shows what every gesture and button does, unless the user turned it off.
        if (savedInstanceState == null && prefs.showSplash) desktop.showSplash()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        enterImmersive()

        // Opening the datapad is consent to run it again.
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

    override fun onResume() {
        super.onResume()
        // A permission may have been granted or revoked in Settings meanwhile.
        (application as DatapadApp).runtime.permissionsChanged()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_TOOL) (application as DatapadApp).runtime.permissionsChanged()
    }

    override fun onDestroy() {
        if (current?.get() === this) {
            current = null
            (application as DatapadApp).runtime.askPermissions = null
        }
        super.onDestroy()
    }

    @SuppressLint("MissingSuperCall")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Back closes the menu or leaves Draw Split. The desktop is the bottom
        // of the stack, so with nothing open Back does nothing.
        desktop.onBack()
    }

    // ------------------------------------------------------------ volume up
    //
    // Clicks are counted on key UP and settle after 600 ms (yacht-compass's
    // timing): one click raises the volume as usual, two rotate the screen.
    // Holding the key raises the volume continuously and is never a click.
    // Volume Down is left to the system.

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var volUpClicks = 0
    private var volUpHeld = false
    private val volUpSettle = Runnable {
        val n = volUpClicks
        volUpClicks = 0
        when {
            n == 1 -> raiseVolume()
            n >= 2 -> turnScreen()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.repeatCount == 0) {
                volUpHeld = false
            } else {
                // Held: behave like a volume key, and cancel any pending clicks.
                volUpHeld = true
                handler.removeCallbacks(volUpSettle)
                volUpClicks = 0
                raiseVolume()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (!volUpHeld) {
                volUpClicks++
                handler.removeCallbacks(volUpSettle)
                handler.postDelayed(volUpSettle, VOL_SETTLE_MS)
            }
            volUpHeld = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun raiseVolume() {
        getSystemService(AudioManager::class.java).adjustSuggestedStreamVolume(
            AudioManager.ADJUST_RAISE, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI
        )
    }

    /** Next of the four fixed orientations, a quarter turn each time. */
    private fun turnScreen() {
        if (desktop.isEditing) {
            desktop.flash("FINISH FIRST - THEN ROTATE")
            return
        }
        val prefs = Prefs(this)
        val next = (prefs.screenTurn + 1) and 3
        prefs.screenTurn = next
        requestedOrientation = TURNS[next]
        Log.i(TAG, "screen turn $next")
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
        private const val REQ_TOOL = 2
        private const val VOL_SETTLE_MS = 600L

        /**
         * The cycle double Volume Up steps through: display rotation 90, 0,
         * 270, 180, so every step is the same quarter turn. Landscape first.
         */
        private val TURNS = intArrayOf(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
        )

        private var current: WeakReference<DesktopActivity>? = null

        /** Quit from the notification closes the window too. Main thread only. */
        fun finishIfOpen() {
            current?.get()?.finishAndRemoveTask()
        }
    }
}
