package com.example.datapad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the datapad process alive.
 *
 * A foreground service is what stops Android reclaiming the process when the
 * desktop is in the background or the screen is off, and START_STICKY brings it
 * back if the system kills it anyway. The user always has the last word: Quit
 * in the notification stops everything and keeps it stopped, reboot included.
 *
 * Later this service will own the tool runtime (timers, shared sensor sources,
 * the message bus) so tools keep running while the activity is gone.
 */
class DatapadService : Service() {

    override fun onCreate() {
        super.onCreate()
        // The tools live here, not in the window: they keep running with the desktop closed.
        (application as DatapadApp).runtime.start()
        Log.i(TAG, "created")
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_QUIT) {
            quit()
            return START_NOT_STICKY
        }

        // A sticky restart after the user quit must not resurrect us.
        if (Prefs(this).userQuit) {
            Log.i(TAG, "start ignored: user quit")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } catch (e: Exception) {
            // Android 12+ refuses a foreground start from some background
            // states. Never crash over it: the activity will start us again.
            Log.w(TAG, "startForeground refused: $e")
            stopSelf()
            return START_NOT_STICKY
        }
        Log.i(TAG, if (intent == null) "restarted by the system" else "running")
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the desktop out of recents closes the window, not the datapad:
        // background tools keep running. Quit is the way to stop everything.
        Log.i(TAG, "task removed; service stays")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        Log.i(TAG, "destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun quit() {
        Log.i(TAG, "quit by user")
        Prefs(this).userQuit = true
        DesktopActivity.finishIfOpen()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID, "Datapad running", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shown while the datapad keeps its tools running."
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, DesktopActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val quit = PendingIntent.getService(
            this, 1,
            Intent(this, DatapadService::class.java).setAction(ACTION_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        @Suppress("DEPRECATION") // Notification.Action.Builder(Icon,...) needs a converted Icon; this is fine on 28+
        val quitAction = Notification.Action.Builder(0, "Quit", quit).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_datapad)
            .setContentTitle("Datapad")
            .setContentText("Online")
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(quitAction)
            .build()
    }

    companion object {
        private const val TAG = "DatapadService"
        private const val CHANNEL_ID = "datapad"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_QUIT = "com.example.datapad.QUIT"

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, DatapadService::class.java)
                )
            } catch (e: Exception) {
                Log.w(TAG, "could not start: $e")
            }
        }
    }
}
