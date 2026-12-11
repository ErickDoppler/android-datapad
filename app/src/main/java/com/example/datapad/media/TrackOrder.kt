package com.example.datapad.media

import java.util.Locale
import kotlin.random.Random

/** How a playlist can be ordered, in the order the menu cycles through them. */
enum class SortBy(val id: String, val label: String) {
    NAME("name", "FILE NAME"),
    FOLDER("folder", "FOLDER AND FILE NAME"),
    ARTIST("artist", "ARTIST"),
    ALBUM("album", "ALBUM");

    fun next(): SortBy = values()[(ordinal + 1) % values().size]

    companion object {
        fun of(id: String?): SortBy = values().firstOrNull { it.id == id } ?: NAME
    }
}

/** What a file is, for colouring a row. */
enum class Kind(val color: Int?) {
    /** MP3 and anything unknown: the theme's own colour. */
    PLAIN(null),
    AAC(0xFF6EA8FF.toInt()),
    LOSSLESS(0xFF5CFF8F.toInt()),
    VORBIS(0xFFFFA040.toInt()),
    MIDI(0xFFC080FF.toInt()),
    MODULE(0xFFFFE040.toInt()),
    VIDEO(0xFFFF6EC7.toInt()),
}

/** Ordering, shuffling and colouring of a list of tracks. Pure, tested. */
object TrackOrder {

    private val AAC = setOf("m4a", "aac", "3gp", "amr")
    private val LOSSLESS = setOf("flac", "wav", "aif", "aiff")
    private val VORBIS = setOf("ogg", "oga", "opus")
    private val MIDI = setOf("mid", "midi")
    private val VIDEO = setOf("mp4", "m4v", "mkv", "webm")

    fun extension(t: Track): String {
        val name = t.path.substringAfterLast('/').ifEmpty { t.title }
        return if ('.' in name) name.substringAfterLast('.').lowercase(Locale.US) else ""
    }

    fun kind(t: Track): Kind {
        val e = extension(t)
        return when {
            e in AAC -> Kind.AAC
            e in LOSSLESS -> Kind.LOSSLESS
            e in VORBIS -> Kind.VORBIS
            e in MIDI -> Kind.MIDI
            e in VIDEO -> Kind.VIDEO
            e.isNotEmpty() && e in com.example.datapad.media.tracker.Module.EXTENSIONS -> Kind.MODULE
            else -> Kind.PLAIN
        }
    }

    private fun fileName(t: Track): String = t.path.substringAfterLast('/').ifEmpty { t.title }.lowercase(Locale.US)
    private fun folder(t: Track): String = t.path.substringBeforeLast('/', "").lowercase(Locale.US)

    /** Empty names go last, whatever the order. */
    private fun last(s: String): String = if (s.isEmpty()) "￿" else s.lowercase(Locale.US)

    fun sorted(list: List<Track>, by: SortBy): List<Track> = when (by) {
        SortBy.NAME -> list.sortedWith(compareBy({ fileName(it) }, { folder(it) }))
        SortBy.FOLDER -> list.sortedWith(compareBy({ last(folder(it)) }, { fileName(it) }))
        SortBy.ARTIST -> list.sortedWith(compareBy({ last(it.artist) }, { last(it.album) }, { fileName(it) }))
        SortBy.ALBUM -> list.sortedWith(compareBy({ last(it.album) }, { last(it.artist) }, { fileName(it) }))
    }

    fun shuffled(list: List<Track>, random: Random = Random.Default): List<Track> = list.shuffled(random)
}
