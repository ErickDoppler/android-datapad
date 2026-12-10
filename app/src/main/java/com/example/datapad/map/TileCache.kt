package com.example.datapad.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * How the map looks. Both are OpenStreetMap's own tiles (the one server that wants no key);
 * DARK draws them inverted and muted, so a night screen is not a white sheet.
 */
enum class TileStyle(val label: String, val dark: Boolean) {
    DARK("DARK", true),
    STREETS("STREETS", false);

    val credit: String get() = "© OpenStreetMap contributors"

    companion object {
        const val URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
        fun of(i: Int) = values().getOrElse(i) { DARK }
    }
}

/**
 * Map tiles, from memory, then the disk, then the network, in that order. [get] never blocks: it
 * returns what it has (null for a tile still on its way) and calls [onTile] when one arrives.
 * Nothing is fetched except what [get] asks for, so a map that is not drawn costs no traffic.
 * Failed tiles are not asked again for [RETRY_MS]. Disk entries older than [KEEP_DAYS] days are
 * dropped at start.
 */
class TileCache(context: Context, private val onTile: () -> Unit) {

    private val dir = File(context.applicationContext.cacheDir, "osm-tiles")
    private val memory = object : LruCache<String, Bitmap>(MEMORY_TILES) {}
    private val inFlight = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    private val pool = Executors.newFixedThreadPool(3, ThreadFactory { r -> Thread(r, "tiles").also { it.isDaemon = true } })

    /** Tiles that failed to load lately, for a caption that says the map is offline. */
    @Volatile var failures = 0; private set

    init {
        pool.execute { prune() }
    }

    fun get(z: Int, x: Int, y: Int): Bitmap? {
        val n = 1 shl z
        if (y < 0 || y >= n) return null
        val xx = ((x % n) + n) % n
        val key = "$z/$xx/$y"
        synchronized(this) {
            memory.get(key)?.let { return it }
            if (key in inFlight) return null
            val bad = failedAt[key]
            if (bad != null && SystemClock.elapsedRealtime() - bad < RETRY_MS) return null
            inFlight += key
        }
        pool.execute { load(z, xx, y, key) }
        return null
    }

    private fun load(z: Int, x: Int, y: Int, key: String) {
        var bmp: Bitmap? = null
        try {
            val file = File(dir, "$key.png")
            if (file.exists()) bmp = decode(file.readBytes())
            if (bmp == null) {
                val bytes = download(TileStyle.URL.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y"))
                bmp = decode(bytes)
                if (bmp != null) {
                    file.parentFile?.mkdirs()
                    try { file.writeBytes(bytes) } catch (_: IOException) {}
                }
            }
        } catch (_: IOException) {
        } catch (_: RuntimeException) {
        }
        synchronized(this) {
            inFlight -= key
            if (bmp != null) { memory.put(key, bmp); failedAt.remove(key) }
            else failedAt[key] = SystemClock.elapsedRealtime()
            failures = failedAt.size
        }
        if (bmp != null) onTile()
    }

    private fun decode(b: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        return BitmapFactory.decodeByteArray(b, 0, b.size, o)
    }

    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6_000
            c.readTimeout = 8_000
            // The tile servers ask for an identifying agent.
            c.setRequestProperty("User-Agent", "AndroidDatapad/1.0 (tile viewer)")
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun prune() {
        val cut = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        fun walk(f: File) {
            val list = f.listFiles() ?: return
            for (c in list) if (c.isDirectory) walk(c) else if (c.lastModified() < cut) c.delete()
        }
        walk(dir)
    }

    fun close() {
        pool.shutdownNow()
        synchronized(this) { memory.evictAll() }
    }

    private companion object {
        const val MEMORY_TILES = 90
        const val RETRY_MS = 30_000L
        const val KEEP_DAYS = 14
    }
}
