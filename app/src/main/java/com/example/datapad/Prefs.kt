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

    /**
     * Which of the four fixed orientations the desktop uses, as an index into
     * DesktopActivity's cycle. 0 = landscape, the default. It never follows the
     * accelerometer: only double Volume Up changes it.
     */
    var screenTurn: Int
        get() = sp.getInt(KEY_SCREEN_TURN, 0) and 3
        set(value) = sp.edit().putInt(KEY_SCREEN_TURN, value and 3).apply()

    /** Whether the launch screen with the list of actions opens with the desktop. */
    var showSplash: Boolean
        get() = sp.getBoolean(KEY_SHOW_SPLASH, true)
        set(value) = sp.edit().putBoolean(KEY_SHOW_SPLASH, value).apply()

    private companion object {
        const val KEY_SHOW_SPLASH = "show_splash"
        const val KEY_SCREEN_TURN = "screen_turn"
        const val KEY_USER_QUIT = "user_quit"
        const val KEY_ASKED_BATTERY = "asked_battery_exemption"
    }
}
