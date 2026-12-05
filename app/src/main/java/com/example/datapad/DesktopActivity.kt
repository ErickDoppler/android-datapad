package com.example.datapad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.example.datapad.saver.SaverConfig
import com.example.datapad.saver.SaverView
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
        saverView = SaverView(this)
        setContentView(android.widget.FrameLayout(this).apply {
            addView(desktop)
            addView(saverView)
        })
        desktop.onPreviewSaver = { showSaver(it) }
        desktop.onUserActivity = { poke() }
        app.desktop.addListener(saverChanged)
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
        // BATTERY_CHANGED is sticky: registering hands back the current state at once.
        registerReceiver(powerReceiver, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { readPlugged(it) }
        resumed = true
        applyKeepOn()
        poke()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(idle)
        try { unregisterReceiver(powerReceiver) } catch (_: Exception) {}
        super.onPause()
    }

    // ------------------------------------------------------------ screensaver
    //
    // The idle timer restarts on every touch and key the activity sees, and on
    // soft-keyboard typing (which the desktop reports). While the screensaver
    // shows, the desktop is INVISIBLE, so tool redraws cost nothing, and the
    // touch or key that ends it is swallowed whole: it does nothing else.

    private lateinit var saverView: SaverView
    private var resumed = false
    private var plugged = false
    private var swallowTouch = false
    private val swallowKeys = HashSet<Int>()

    private val idle = Runnable {
        val c = (application as DatapadApp).desktop.saver
        if (resumed && c.kind != SaverConfig.Kind.OFF) showSaver(c.kind)
    }

    private val saverChanged: () -> Unit = {
        applyKeepOn()
        if (!saverView.showing) poke()
    }

    private val powerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            readPlugged(i)
            applyKeepOn()
        }
    }

    private fun readPlugged(i: Intent) {
        plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private fun applyKeepOn() {
        val on = (application as DatapadApp).desktop.saver.keepScreenOn(plugged)
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** The user did something: start the wait again. */
    private fun poke() {
        handler.removeCallbacks(idle)
        val c = (application as DatapadApp).desktop.saver
        if (resumed && c.kind != SaverConfig.Kind.OFF && !saverView.showing) handler.postDelayed(idle, c.waitMs)
    }

    private fun showSaver(kind: SaverConfig.Kind) {
        val app = application as DatapadApp
        handler.removeCallbacks(idle)
        saverView.start(kind, app.desktop.theme, app.desktop.saver.clock)
        if (saverView.showing) desktop.visibility = View.INVISIBLE
        Log.i(TAG, "screensaver ${kind.id}")
    }

    private fun hideSaver() {
        saverView.stop()
        desktop.visibility = View.VISIBLE
        poke()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (saverView.showing && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            hideSaver()
            swallowTouch = true
        }
        if (swallowTouch) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowTouch = false
            return true
        }
        poke()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (saverView.showing) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                hideSaver()
                swallowKeys += event.keyCode
            }
            return true
        }
        if (event.keyCode in swallowKeys) {
            if (event.action == KeyEvent.ACTION_UP) swallowKeys -= event.keyCode
            return true
        }
        poke()
        return super.dispatchKeyEvent(event)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_TOOL) (application as DatapadApp).runtime.permissionsChanged()
    }

    override fun onDestroy() {
        (application as DatapadApp).desktop.removeListener(saverChanged)
        handler.removeCallbacks(idle)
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
