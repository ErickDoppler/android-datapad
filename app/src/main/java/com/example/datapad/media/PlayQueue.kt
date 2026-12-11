package com.example.datapad.media

import kotlin.random.Random

/** One thing to play. [uri] is a content: or file: URI as text; [durationMs] 0 when unknown. */
data class Track(
    val uri: String,
    val title: String,
    val artist: String = "",
    val durationMs: Long = 0,
    val album: String = "",
    /** The file's own path when the library gave one (a content: URI has none of its own). */
    val file: String = "",
) {
    /** The path of the file, from the library or from a file: URI; empty when unknown. */
    val path: String
        get() = file.ifEmpty { if (uri.startsWith("file:")) try { java.net.URI(uri).path.orEmpty() } catch (_: Exception) { "" } else "" }
}

enum class Repeat(val id: String) {
    OFF("off"), ALL("all"), ONE("one");

    companion object {
        fun of(id: String?): Repeat = values().firstOrNull { it.id == id } ?: ALL
    }
}

/**
 * What plays after what. Holds the tracks in the order the playlist showed them
 * and, with shuffle, a second order over them. Pure, tested.
 */
class PlayQueue(private val random: Random = Random.Default) {

    var tracks: List<Track> = emptyList()
        private set

    /** The current track's place in [tracks], or -1 when the queue is empty. */
    var index = -1
        private set

    var repeat = Repeat.ALL

    var shuffle = false
        set(on) {
            if (field == on) return
            field = on
            reorder()
        }

    private var order: List<Int> = emptyList()

    val current: Track? get() = tracks.getOrNull(index)

    fun set(list: List<Track>, start: Int = 0) {
        tracks = list.toList()
        index = if (tracks.isEmpty()) -1 else start.coerceIn(0, tracks.size - 1)
        reorder()
    }

    /** Shuffled, the current track comes first, so every other one is still ahead. */
    private fun reorder() {
        val all = tracks.indices.toList()
        order = if (!shuffle || index < 0) all else listOf(index) + (all - index).shuffled(random)
    }

    /**
     * Moves on and returns the new current track. [auto] is the track ending by
     * itself: REPEAT ONE then stays, and REPEAT OFF returns null after the last
     * one. The NEXT button always goes somewhere.
     */
    fun next(auto: Boolean): Track? {
        if (index < 0) return null
        if (auto && repeat == Repeat.ONE) return current
        val at = order.indexOf(index)
        if (at == order.size - 1) {
            if (auto && repeat == Repeat.OFF) return null
            index = order.first()
        } else {
            index = order[at + 1]
        }
        return current
    }

    fun previous(): Track? {
        if (index < 0) return null
        val at = order.indexOf(index)
        index = order[(at - 1 + order.size) % order.size]
        return current
    }
}

/** "3:07", "1:02:09"; "--:--" for a length nobody knows. */
fun mediaTime(ms: Long): String {
    if (ms < 0) return "--:--"
    val s = ms / 1000
    val m = s / 60
    val h = m / 60
    fun two(v: Long) = if (v < 10) "0$v" else "$v"
    return if (h > 0) "$h:${two(m % 60)}:${two(s % 60)}" else "$m:${two(s % 60)}"
}
