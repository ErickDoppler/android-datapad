package com.example.datapad.ipcam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import java.security.SecureRandom

/**
 * Polls one camera's snapshot a few times a second on its own thread and hands each decoded picture to
 * [onFrame] (that thread). It signs in with Digest, the way Hikvision asks, or Basic if that is what it
 * asks for, and says what went wrong in plain words through [onStatus] ("" when a picture arrived).
 */
class IpCamSource(
    private val cam: IpCamera,
    private val password: String,
    private val onFrame: (Bitmap, ByteArray) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var digest: Digest? = null
    private var basic = false
    private val rng = SecureRandom()

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "datapad-ipcam").also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun auth(): String? = when {
        digest != null -> digest!!.header(cam.user, password, "GET", cam.path, cnonce())
        basic -> "Basic " + Base64.encodeToString("${cam.user}:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        else -> null
    }

    private fun cnonce(): String = ByteArray(8).also { rng.nextBytes(it) }.joinToString("") { String.format(java.util.Locale.US, "%02x", it) }

    private fun loop() {
        var fails = 0
        while (running) {
            val t0 = System.nanoTime()
            try {
                var r = HttpFetch.get(cam.host, cam.port, cam.path, auth())
                if (r.status == 401) {
                    val ch = r.headers["www-authenticate"] ?: ""
                    digest = Digest.parse(ch)
                    basic = digest == null && ch.startsWith("Basic", ignoreCase = true)
                    if (digest == null && !basic) throw Refused("WRONG SIGN-IN TYPE")
                    r = HttpFetch.get(cam.host, cam.port, cam.path, auth())
                }
                when {
                    r.status == 401 -> { digest = null; basic = false; throw Refused("WRONG USER OR PASSWORD") }
                    r.status == 404 -> throw Refused("NO SUCH CHANNEL ${cam.channel}")
                    r.status != 200 -> throw Refused("CAMERA ANSWERED ${r.status}")
                }
                val bmp = BitmapFactory.decodeByteArray(r.body, 0, r.body.size) ?: throw Refused("NOT A PICTURE")
                fails = 0
                onStatus("")
                onFrame(bmp, r.body)
            } catch (e: InterruptedException) {
                return
            } catch (e: Refused) {
                onStatus(e.message ?: "REFUSED")
                if (!sleep(3000)) return
                continue
            } catch (e: java.io.IOException) {
                fails++
                Log.d(TAG, "snapshot: $e")
                onStatus(if (e is java.net.SocketTimeoutException || e is java.net.ConnectException) "NO ANSWER FROM ${cam.host}" else "LINK LOST: ${e.message?.take(40)}")
                if (!sleep(if (fails < 3) 1000L else 4000L)) return
                continue
            }
            val spent = (System.nanoTime() - t0) / 1_000_000
            if (!sleep((GAP_MS - spent).coerceAtLeast(20))) return
        }
    }

    private class Refused(msg: String) : Exception(msg)

    private fun sleep(ms: Long): Boolean {
        if (!running) return false
        return try { Thread.sleep(ms); running } catch (_: InterruptedException) { false }
    }

    private companion object {
        const val TAG = "IpCamSource"
        const val GAP_MS = 400L // about 2.5 pictures a second: a snapshot is a whole JPEG
    }
}
