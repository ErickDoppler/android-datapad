package com.example.datapad

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.example.datapad.bus.Bus
import com.example.datapad.code.WorkspaceStore
import com.example.datapad.desk.Desktop
import com.example.datapad.desk.DesktopStore
import com.example.datapad.files.FileHub
import com.example.datapad.runner.RunnerHub
import com.example.datapad.sensors.DisplayRotation
import com.example.datapad.sensors.SensorHub
import com.example.datapad.tool.Runtime
import com.example.datapad.security.SecurityStore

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
    val security by lazy { SecurityStore(this) }
    val files by lazy { FileHub(this) }
    val runner by lazy { RunnerHub(this) }
    val code by lazy { WorkspaceStore(java.io.File(filesDir, "ide")) }

    /**
     * Whether the desktop is behind the lock screen. Process-wide, so a new
     * window opens locked; a new process starts locked whenever a secret is set.
     */
    var locked = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.example.datapad.nav.Units.init(this)
        DisplayRotation.start(this)
        locked = security.secret != null
    }

    companion object {
        lateinit var instance: DatapadApp
            private set
    }
}
