package com.example.datapad

import android.content.Context
import android.content.SharedPreferences

/**
 * The few process-level flags the shell needs before any desktop state exists.
 * The desktop layout itself will live in its own JSON blob (Save All / Load All).
 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("datapad", Context.MODE_PRIVATE)

    /**
     * True only after the user chose Quit. This is the line between "Android
     * closed us" (come back) and "the user closed us" (stay closed, even across
     * a reboot). Opening the app clears it again.
     */
    var userQuit: Boolean
        get() = sp.getBoolean(KEY_USER_QUIT, false)
        set(value) = sp.edit().putBoolean(KEY_USER_QUIT, value).apply()

    /** The battery-optimisation exemption is asked for once, not on every start. */
    var askedBatteryExemption: Boolean
        get() = sp.getBoolean(KEY_ASKED_BATTERY, false)
        set(value) = sp.edit().putBoolean(KEY_ASKED_BATTERY, value).apply()

    private companion object {
        const val KEY_USER_QUIT = "user_quit"
        const val KEY_ASKED_BATTERY = "asked_battery_exemption"
    }
}
