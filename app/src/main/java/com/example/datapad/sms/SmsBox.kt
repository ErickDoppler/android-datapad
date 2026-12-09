package com.example.datapad.sms

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The phone's text messages: reading the message store, sending through the radio,
 * and the datapad's own outbox. Android lets only the default messaging app write
 * to the store, so what this app sends is not there afterwards; the outbox keeps
 * it, so a conversation reads in full. The tool never sends by itself: only
 * [send], called when the user presses SEND.
 */
class SmsBox(private val app: Context, private val onChange: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val outFile = File(app.filesDir, "sms-outbox.json")
    private val out = ArrayList<Msg>()
    private var started = false

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            main.removeCallbacks(notify)
            main.postDelayed(notify, 600)
        }
    }
    private val notify = Runnable { onChange() }

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val date = intent.getLongExtra(EXTRA_DATE, 0L)
            val ok = resultCode == Activity.RESULT_OK
            mark(date, ok)
        }
    }

    fun hasTelephony() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun canRead() = ContextCompat.checkSelfPermission(app, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun canSend() = ContextCompat.checkSelfPermission(app, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** Watches the message store and the results of sends, while the tool runs. Main thread. */
    fun start() {
        if (started) return
        started = true
        loadOutbox()
        if (canRead()) {
            try {
                app.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
            } catch (e: Exception) {
                Log.w(TAG, "cannot watch messages", e)
            }
        }
        ContextCompat.registerReceiver(app, sentReceiver, IntentFilter(ACTION_SENT), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(notify)
        try { app.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) {}
        try { app.unregisterReceiver(sentReceiver) } catch (_: Exception) {}
    }

    /** Every message in the store (newest [limit]) and in the outbox. Blocking: call off the main thread. */
    fun read(limit: Int = 600): List<Msg> {
        val list = ArrayList<Msg>()
        if (canRead()) {
            try {
                app.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
                    null, null, "${Telephony.Sms.DATE} DESC LIMIT $limit",
                )?.use { c ->
                    while (c.moveToNext()) {
                        val address = c.getString(0) ?: continue
                        list.add(Msg(address, c.getString(1) ?: "", c.getLong(2), c.getInt(3)))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "cannot read messages", e)
            }
        }
        synchronized(out) { list.addAll(out) }
        return list
    }

    /**
     * Sends [body] to [to] (already a clean number). Returns false when it could not
     * even be handed to the radio. The result of the send arrives later and updates the outbox.
     */
    fun send(to: String, body: String): Boolean {
        if (!canSend()) return false
        val date = System.currentTimeMillis()
        try {
            val sms = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            val parts = sms.divideMessage(body)
            val intents = ArrayList<PendingIntent>()
            for (i in parts.indices) {
                val i1 = Intent(ACTION_SENT).setPackage(app.packageName).putExtra(EXTRA_DATE, date)
                intents.add(PendingIntent.getBroadcast(app, ((date + i) and 0x7FFFFFFF).toInt(), i1, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            synchronized(out) { out.add(Msg(to, body, date, TYPE_QUEUED)) }
            saveOutbox()
            if (parts.size > 1) sms.sendMultipartTextMessage(to, null, parts, intents, null)
            else sms.sendTextMessage(to, null, body, intents[0], null)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "send failed", e)
            mark(date, false)
            return false
        }
    }

    private fun mark(date: Long, ok: Boolean) {
        synchronized(out) {
            val i = out.indexOfFirst { it.date == date }
            if (i >= 0) {
                val m = out[i]
                // One failed part fails the message, whatever the others did.
                val type = if (!ok) TYPE_FAILED else if (m.type == TYPE_FAILED) TYPE_FAILED else TYPE_SENT
                out[i] = m.copy(type = type)
            }
        }
        saveOutbox()
        main.post { onChange() }
    }

    private fun loadOutbox() {
        synchronized(out) {
            out.clear()
            try {
                if (!outFile.isFile) return
                val a = JSONArray(outFile.readText())
                for (i in 0 until a.length()) {
                    val j = a.getJSONObject(i)
                    // A message still "going out" from before a restart did not make it.
                    var type = j.optInt("type", TYPE_SENT)
                    if (type == TYPE_QUEUED) type = TYPE_FAILED
                    out.add(Msg(j.getString("to"), j.optString("body"), j.getLong("date"), type))
                }
            } catch (e: Exception) {
                Log.w(TAG, "outbox unreadable", e)
            }
        }
    }

    private fun saveOutbox() {
        try {
            val a = JSONArray()
            synchronized(out) {
                while (out.size > MAX_OUT) out.removeAt(0)
                for (m in out) a.put(JSONObject().put("to", m.address).put("body", m.body).put("date", m.date).put("type", m.type))
            }
            outFile.writeText(a.toString())
        } catch (e: Exception) {
            Log.w(TAG, "outbox not saved", e)
        }
    }

    companion object {
        private const val TAG = "SmsBox"
        const val ACTION_SENT = "com.example.datapad.SMS_SENT"
        private const val EXTRA_DATE = "date"
        private const val MAX_OUT = 200
        const val TYPE_SENT = 2
        const val TYPE_FAILED = 5
        const val TYPE_QUEUED = 6
    }
}
