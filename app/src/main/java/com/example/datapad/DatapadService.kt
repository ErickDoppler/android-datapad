package com.example.datapad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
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
        instance = this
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
                foregroundTypes(),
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
        if (instance === this) instance = null
        Log.i(TAG, "destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun quit() {
        Log.i(TAG, "quit by user")
        Prefs(this).userQuit = true
        DesktopActivity.finishIfOpen()
        // The tools live in the app, not the service: without this a player, the
        // microphone or a serial link would carry on in the process after "Quit".
        try {
            (application as DatapadApp).runtime.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "shutdown: $e")
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        // Then the process itself, so nothing is left running; the next launch starts clean.
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 500)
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

    // Main thread only: set by the microphone source when it opens and closes.
    private var micInUse = false
    private val playing = HashSet<Any>()

    /**
     * Re-states the foreground types: specialUse always, microphone while the
     * mic is open. Android 11+ hands a background app silence from the mic
     * unless the service carries the microphone type, and Android 14+ grants
     * that type only while the app is visible -- which it is, since the mic
     * opens when the user puts a spectrum on screen.
     */
    private fun foregroundTypes() = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
        (if (micInUse) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
        (if (playing.isNotEmpty()) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)

    private fun restate(): Boolean {
        val types = foregroundTypes()
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), types)
            true
        } catch (e: Exception) {
            Log.w(TAG, "foreground types $types refused: $e")
            false
        }
    }

    companion object {
        private const val TAG = "DatapadService"
        private const val CHANNEL_ID = "datapad"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_QUIT = "com.example.datapad.QUIT"

        @Volatile
        private var instance: DatapadService? = null

        /**
         * Adds or drops the microphone foreground type. False when it could not
         * be added (no service, or refused): the mic may then hear silence
         * while the desktop is closed. Main thread.
         */
        fun useMicrophone(on: Boolean): Boolean {
            val s = instance ?: return false
            if (s.micInUse == on) return true
            s.micInUse = on
            val ok = s.restate()
            if (!ok && on) s.micInUse = false
            return ok
        }

        /** Adds the mediaPlayback type while any player ([who]) makes sound. Main thread. */
        fun useMedia(who: Any, on: Boolean) {
            val s = instance ?: return
            val was = s.playing.isNotEmpty()
            if (on) s.playing.add(who) else s.playing.remove(who)
            if (was != s.playing.isNotEmpty()) s.restate()
        }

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
