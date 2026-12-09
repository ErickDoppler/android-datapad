package com.example.datapad.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.example.datapad.media.tracker.Module
import com.example.datapad.weather.WeatherSource
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The Mod Archive (modarchive.org) as a place to get tracker music from.
 *
 * Only its public, key-less parts are used: the RSS feed of the hundred newest
 * additions for the list, and the download link each item carries for the file.
 * The site's search needs an API key granted to an application by its
 * administrator, so there is none here. The feed is kept for an hour, so
 * opening the tab again costs the site nothing, and nothing is fetched until
 * the user opens the tab or presses a track.
 *
 * Only the four formats the datapad's own player mixes are listed; the feed
 * also carries MO3, MPTM, MED and others.
 */
object ModArchive {

    const val FEED = "https://modarchive.org/rss.php?request=uploads"
    private const val DOWNLOAD = "https://api.modarchive.org/downloads.php?moduleid="
    private const val FRESH_MS = 60L * 60 * 1000
    /** The biggest module taken: a few are tens of megabytes, which no list should fetch by a tap. */
    const val MAX_BYTES = 12L * 1024 * 1024

    /** One module in the feed. [size] is the site's own text, like "27.08KB". */
    data class Entry(
        val id: Long,
        val filename: String,
        val title: String,
        val artist: String,
        val format: String,
        val size: String,
    ) {
        val playable get() = format.lowercase(Locale.US) in Module.EXTENSIONS
    }

    private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "modarchive") } }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    // ----------------------------------------------------------------- the feed

    private val item = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
    private val link = Regex("moduleid=(\\d+)#([^<\"\\s]+)")
    private val title = Regex("<b>Title:</b>:?\\s*(.*?)\\s*<br", RegexOption.DOT_MATCHES_ALL)
    private val format = Regex("<b>Format:</b>\\s*([A-Za-z0-9]+)")
    private val size = Regex("Download</a>\\s*\\(([^)]*)\\)")
    private val artist = Regex("Uploaded by:</b>\\s*Artist\\s*<a[^>]*title='([^']*)'")

    /** The playable modules in an RSS feed, in feed order. Anything unreadable is skipped. */
    fun parse(xml: String): List<Entry> = item.findAll(xml).mapNotNull { m ->
        val body = m.groupValues[1]
        val l = link.find(body) ?: return@mapNotNull null
        val id = l.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val name = clean(unescape(l.groupValues[2]))
        val fmt = format.find(body)?.groupValues?.get(1)?.uppercase(Locale.US)
            ?: name.substringAfterLast('.', "").uppercase(Locale.US)
        val text = unescape(title.find(body)?.groupValues?.get(1) ?: "").trim()
        Entry(
            id = id,
            filename = name,
            title = text.ifEmpty { name.substringBeforeLast('.') },
            artist = unescape(artist.find(body)?.groupValues?.get(1) ?: "").trim(),
            format = fmt,
            size = size.find(body)?.groupValues?.get(1)?.trim() ?: "",
        )
    }.filter { it.playable }.toList()

    private fun unescape(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#039;", "'").replace("&#39;", "'").replace("&amp;", "&")

    /** A file name that is safe to create: no folders, no control characters. */
    internal fun clean(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val safe = base.filter { it >= ' ' && it !in "<>:\"|?*" }.trim().trimStart('.')
        return if (safe.isEmpty()) "module" else safe.take(80)
    }

    /** The file a module is saved as: its own name, then its number, so two songs both called song.mod stay apart. */
    fun localName(e: Entry): String {
        val dot = e.filename.lastIndexOf('.')
        val stem = if (dot > 0) e.filename.substring(0, dot) else e.filename
        val ext = if (dot > 0) e.filename.substring(dot) else "." + e.format.lowercase(Locale.US)
        return "$stem (${e.id})$ext"
    }

    /** Where saved modules go: inside the Music folder, so MY TRACKS lists them too. */
    fun folder(c: Context): File = File(MediaLibrary.folder(c), "Mod Archive").also { it.mkdirs() }

    fun file(c: Context, e: Entry) = File(folder(c), localName(e))

    fun saved(c: Context, e: Entry) = file(c, e).let { it.isFile && it.length() > 0 }

    fun track(c: Context, e: Entry): Track =
        Track(android.net.Uri.fromFile(file(c, e)).toString(), e.title, e.artist)

    // ---------------------------------------------------------------- the network

    /** The feed (from the hour-old copy unless [force]) as entries, on the main thread; or why not. */
    fun list(c: Context, force: Boolean, done: (List<Entry>?, String?) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            var list: List<Entry>? = null
            var why: String? = null
            try {
                val cache = File(app.cacheDir, "modarchive-feed.xml")
                val fresh = cache.isFile && System.currentTimeMillis() - cache.lastModified() < FRESH_MS
                val xml = if (fresh && !force) cache.readText() else {
                    val body = get(FEED).toString(Charsets.UTF_8)
                    if (!body.contains("<item>")) throw IOException("NOT THE FEED")
                    cache.writeText(body)
                    body
                }
                list = parse(xml)
                if (list.isEmpty()) why = "NO MODULES IN THE FEED"
            } catch (e: IOException) {
                why = reason(e)
            }
            main.post { done(list, why) }
        }
    }

    /** Fetches a module into the Mod Archive folder (nothing to do when it is there), on the main thread. */
    fun save(c: Context, e: Entry, done: (File?, String?) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val target = file(app, e)
            var why: String? = null
            if (!saved(app, e)) {
                val part = File(target.parentFile, target.name + ".part")
                try {
                    val bytes = get(DOWNLOAD + e.id)
                    target.parentFile?.mkdirs()
                    part.writeBytes(bytes)
                    if (!part.renameTo(target)) throw IOException("CANNOT SAVE IT")
                } catch (x: IOException) {
                    part.delete()
                    why = reason(x)
                }
            }
            main.post { done(if (why == null) target else null, why) }
        }
    }

    private fun reason(e: IOException): String = when {
        e.message?.startsWith("HTTP") == true -> "THE SITE SAID ${e.message}"
        e.message?.all { it.isUpperCase() || it == ' ' } == true -> e.message!!
        else -> "NO CONNECTION"
    }

    /** A GET with the app's User-Agent. Refuses anything over [MAX_BYTES]. */
    private fun get(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", WeatherSource.USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            if (conn.contentLengthLong > MAX_BYTES) throw IOException("TOO BIG TO FETCH")
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("TOO BIG TO FETCH")
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }
}
