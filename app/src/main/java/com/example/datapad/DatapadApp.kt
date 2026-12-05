package com.example.datapad

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.example.datapad.bus.Bus
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.DesktopStore
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.sensors.SensorHub
import com.example.datapad.tool.Runtime

/**
 * The process-wide parts: one desktop, one bus, one sensor hub, one tool
 * runtime. The service starts the runtime; the desktop view only shows it, so
 * tools keep running when the window is closed.
 */
class DatapadApp : Application() {

    private val main = Handler(Looper.getMainLooper())

    val desktop by lazy { Desktop(DesktopStore(this)) }
    val bus by lazy { Bus { main.post(it) } }
    val sensors by lazy { SensorHub(this) }
    val runtime by lazy { Runtime(this, desktop, bus, sensors) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        DisplayRotation.start(this)
    }

    companion object {
        lateinit var instance: DatapadApp
            private set
    }
}
