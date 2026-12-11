package com.example.datapad.media

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The last tracks played or recorded, newest first, at most [MAX], each once. The media player shows them when it
 * is open as a panel, to play again with a tap. Kept in a file of its own, not in the desktop's.
 */
class HistoryList(private val max: Int = MAX) {

    private val items = ArrayList<Track>()

    val tracks: List<Track> get() = items

    /** Puts [t] at the top; an earlier entry of the same track goes. Returns true when the list changed. */
    fun add(t: Track): Boolean {
        if (items.firstOrNull()?.uri == t.uri) return false
        items.removeAll { it.uri == t.uri }
        items.add(0, t)
        while (items.size > max) items.removeAt(items.size - 1)
        return true
    }

    fun clear() = items.clear()

    fun toJson(): String {
        val a = JSONArray()
        for (t in items) a.put(
            JSONObject().put("u", t.uri).put("t", t.title).put("a", t.artist).put("d", t.durationMs)
                .put("b", t.album).put("f", t.file),
        )
        return a.toString()
    }

    fun load(json: String) {
        items.clear()
        try {
            val a = JSONArray(json)
            for (i in 0 until minOf(a.length(), max)) {
                val o = a.getJSONObject(i)
                items += Track(o.getString("u"), o.optString("t"), o.optString("a"), o.optLong("d"), o.optString("b"), o.optString("f"))
            }
        } catch (_: Exception) {
            items.clear()
        }
    }

    companion object {
        const val MAX = 1000
    }
}

/** The history on disk. Main thread. */
object PlayHistory {
    private val list = HistoryList()
    private var loaded = false
    private var dirty = false

    private fun file(c: Context) = File(c.applicationContext.filesDir, "play-history.json")

    fun tracks(c: Context): List<Track> {
        ensure(c)
        return list.tracks
    }

    fun add(c: Context, t: Track) {
        ensure(c)
        if (list.add(t)) dirty = true
        if (dirty) flush(c)
    }

    private fun ensure(c: Context) {
        if (loaded) return
        loaded = true
        val f = file(c)
        if (f.exists()) try { list.load(f.readText()) } catch (_: Exception) { }
    }

    private fun flush(c: Context) {
        dirty = false
        try {
            val f = file(c)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(list.toJson())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) { }
    }

    /** ZZZ and the like: forget everything. */
    fun clear(c: Context) {
        ensure(c)
        list.clear()
        file(c).delete()
    }
}
