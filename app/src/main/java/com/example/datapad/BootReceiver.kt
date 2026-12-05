package com.example.datapad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Brings the datapad back after a reboot or an app update, unless the user
 * quit it. Only the service starts here; the desktop opens when the user does.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (Prefs(context).userQuit) {
                    Log.i(TAG, "${intent.action}: user quit, staying closed")
                } else {
                    Log.i(TAG, "${intent.action}: starting service")
                    DatapadService.start(context)
                }
            }
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
    }
}
