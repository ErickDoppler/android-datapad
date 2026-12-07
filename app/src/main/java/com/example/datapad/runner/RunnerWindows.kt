package com.example.datapad.runner

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.datapad.DatapadApp
import com.example.datapad.code.FilePicker
import com.example.datapad.files.Dialogs
import com.example.datapad.files.FileOps
import com.example.datapad.files.Paths
import com.example.datapad.ui.Look

/** The runner's windows over the desktop: choosing a program, and where to put a dump. */
@SuppressLint("ViewConstructor")
class RunnerWindows(private val activity: Activity) : FrameLayout(activity) {

    private val app = activity.application as DatapadApp
    private val look = Look(resources)
    private val dialogs = Dialogs(activity, look) { onActivity() }
    private val picker = FilePicker(activity, look, dialogs, app.files)
    private val main = Handler(Looper.getMainLooper())

    var onActivity: () -> Unit = {}

    val showing: Boolean get() = dialogs.open

    init {
        // With nothing open this takes no touches: the desktop beneath gets them.
        addView(dialogs)
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            dialogs.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
            insets
        }
    }

    fun back() = dialogs.back()

    fun releaseKeyboard() = dialogs.hideKeyboard()

    fun open(picked: (String) -> Unit) {
        dialogs.clear()
        look.apply(app.desktop.theme)
        val hub = app.runner
        picker.show(hub.folder, null, { hub.folder = it }, picked)
    }

    fun dump(sandbox: Sandbox, say: (String) -> Unit) {
        dialogs.clear()
        look.apply(app.desktop.theme)
        val machine = sandbox.machine
        val name = (sandbox.path?.let { Paths.name(it) }?.substringBeforeLast('.') ?: "memory") + ".ram"
        val start = app.getExternalFilesDir(null)?.path ?: Paths.PLACES
        picker.show(start, name, {}) { path ->
            app.files.worker.execute {
                val result = runCatching { FileOps(app.files::fs).save(path) { out -> machine.dump(out) } }
                main.post { say(result.exceptionOrNull()?.let { FileOps.reason(it) } ?: "MEMORY SAVED: ${Paths.name(path)}") }
            }
        }
    }
}
