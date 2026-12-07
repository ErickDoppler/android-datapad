package com.example.datapad.files

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.CheckBox
import com.example.datapad.ui.Look

/** Asks for the name and password a share wants, then tries [retry] again. */
fun signIn(activity: Activity, look: Look, dialogs: Dialogs, hub: FileHub, e: AuthNeeded, retry: () -> Unit) {
    val saved = hub.auth.get(e.host)
    lateinit var connect: () -> Unit
    val box = dialogs.form("SIGN IN: ${e.host}", "CONNECT") { connect() }
    dialogs.add(box, dialogs.label(e.message ?: "", look.textDim.color), 6f)
    val user = dialogs.field(
        saved?.let { if (it.domain.isEmpty()) it.user else "${it.domain}\\${it.user}" } ?: "", "user, or DOMAIN\\user",
    )
    val password = dialogs.field("", "password", password = true) { connect() }
    val remember = CheckBox(activity).apply {
        text = "REMEMBER (ZZZ ERASES IT)"
        isChecked = true
        setTextColor(look.accent)
        typeface = android.graphics.Typeface.MONOSPACE
    }
    connect = {
        val typed = user.text.toString().trim()
        if (typed.isNotEmpty()) {
            val domain = typed.substringBefore('\\', "")
            hub.auth.put(e.host, Login(typed.substringAfter('\\'), password.text.toString(), domain), remember.isChecked)
            dialogs.pop()
            hub.worker.execute {
                hub.smb.disconnect(e.host)
                Handler(Looper.getMainLooper()).post(retry)
            }
        }
    }
    dialogs.add(box, user)
    dialogs.add(box, password)
    dialogs.add(box, remember)
    dialogs.push(box)
    dialogs.focus(user)
}
