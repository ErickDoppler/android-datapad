package com.example.datapad.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.OnNmeaMessageListener
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

/** One satellite as the receiver sees it. */
class Sat(val azimuth: Float, val elevation: Float, val cn0: Float, val used: Boolean)

/**
 * Everything the GPS knows at one moment. [location] is the last fix, which
 * may be old: compare its elapsedRealtimeNanos with the clock.
 */
class GpsFix(val enabled: Boolean, val location: Location?, val sats: List<Sat>)

/**
 * The one GPS listener: location and satellite status, shared by every area
 * that wants them, delivered on the sensor thread. Opening needs
 * ACCESS_FINE_LOCATION; without it [open] refuses and the tool says so.
 */
class GpsSource(context: Context, private val looper: Looper) : SharedSource<GpsFix>() {

    private val app = context.applicationContext
    private val lm = app.getSystemService(LocationManager::class.java)
    private val handler = Handler(looper)

    @Volatile
    private var enabled = false
    @Volatile
    private var location: Location? = null
    @Volatile
    private var sats: List<Sat> = emptyList()

    val present: Boolean
        get() = lm?.allProviders?.contains(LocationManager.GPS_PROVIDER) == true

    val permitted: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            location = l
            push()
        }

        override fun onProviderEnabled(provider: String) {
            enabled = true
            push()
        }

        override fun onProviderDisabled(provider: String) {
            enabled = false
            sats = emptyList()
            push()
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private val gnss = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            sats = List(s.satelliteCount) { i ->
                Sat(s.getAzimuthDegrees(i), s.getElevationDegrees(i), s.getCn0DbHz(i), s.usedInFix(i))
            }
            push()
        }

        override fun onStopped() {
            sats = emptyList()
            push()
        }
    }

    private val nmea = ArrayDeque<String>()

    /** The last [NMEA_KEEP] NMEA sentences the receiver sent, oldest first. */
    fun nmeaLines(): List<String> = synchronized(nmea) { nmea.toList() }

    private val nmeaListener = OnNmeaMessageListener { message, _ ->
        val line = message.trim()
        if (line.isNotEmpty()) synchronized(nmea) {
            nmea.addLast(line)
            while (nmea.size > NMEA_KEEP) nmea.removeFirst()
        }
    }

    private fun push() = emit(GpsFix(enabled, location, sats))

    @SuppressLint("MissingPermission") // checked in [permitted]
    override fun open(periodUs: Int): Boolean {
        if (lm == null || !present || !permitted) return false
        return try {
            enabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
            location = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, periodUs / 1000L, 0f, listener, looper)
            lm.registerGnssStatusCallback(gnss, handler)
            lm.addNmeaListener(nmeaListener, handler)
            Log.i(TAG, "open at ${periodUs / 1000} ms, enabled=$enabled")
            handler.post { push() }
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "refused: $e")
            false
        }
    }

    override fun close() {
        lm?.removeUpdates(listener)
        lm?.unregisterGnssStatusCallback(gnss)
        lm?.removeNmeaListener(nmeaListener)
        synchronized(nmea) { nmea.clear() }
        sats = emptyList()
        Log.i(TAG, "closed")
    }

    private companion object {
        const val TAG = "GpsSource"
        const val NMEA_KEEP = 64
    }
}
