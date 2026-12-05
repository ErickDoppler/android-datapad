package com.example.datapad.sensors

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display

/**
 * The default display's current rotation, kept live by a DisplayListener so
 * sensor threads can read it at any time. Works without an activity, so tools
 * running in the service see the right value with the desktop closed.
 */
object DisplayRotation {

    /** `Surface.ROTATION_*`. Read from any thread. */
    @Volatile
    var rotation: Int = ScreenAxes.ROTATION_90
        private set

    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val dm = context.applicationContext.getSystemService(DisplayManager::class.java)
        fun read() {
            dm.getDisplay(Display.DEFAULT_DISPLAY)?.let { rotation = it.rotation }
        }
        read()
        dm.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) read()
            }
        }, Handler(Looper.getMainLooper()))
    }
}
