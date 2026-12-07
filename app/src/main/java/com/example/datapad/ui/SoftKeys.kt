package com.example.datapad.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText

/**
 * The on-screen keyboard stays away while a real one (USB or Bluetooth) is
 * there. Everything that would raise it asks here.
 */
object SoftKeys {

    /** A real keyboard is attached and can be typed on. */
    fun hardware(context: Context): Boolean {
        val c = context.resources.configuration
        return c.keyboard == Configuration.KEYBOARD_QWERTY && c.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
    }

    fun show(view: View) {
        if (!hardware(view.context)) view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    fun hide(view: View) {
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
    }
}

/** A text field that, tapped, brings no on-screen keyboard while a real one is there. */
@SuppressLint("AppCompatCustomView")
open class Field(context: Context) : EditText(context) {

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        showSoftInputOnFocus = !SoftKeys.hardware(context)
    }

    // A keyboard plugged in or pulled out while the field is up.
    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        showSoftInputOnFocus = !SoftKeys.hardware(context)
    }
}
