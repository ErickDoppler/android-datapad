package com.example.datapad.media

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackOrderTest {
    private fun t(path: String, artist: String = "", album: String = "") =
        Track("file://$path", path.substringAfterLast('/').substringBeforeLast('.'), artist, 0, album, path)

    private val list = listOf(
        t("/m/b/zeta.mp3", "Yes", "Close"),
        t("/m/a/Beta.flac", "", ""),
        t("/m/b/alpha.ogg", "Abba", "Arrival"),
        t("/m/a/gamma.m4a", "Abba", "Waterloo"),
    )

    private fun names(l: List<Track>) = l.map { it.path.substringAfterLast('/') }

    @Test fun byNameIgnoresCaseAndFolder() =
        assertEquals(listOf("alpha.ogg", "Beta.flac", "gamma.m4a", "zeta.mp3"), names(TrackOrder.sorted(list, SortBy.NAME)))

    @Test fun byFolderThenName() =
        assertEquals(listOf("Beta.flac", "gamma.m4a", "alpha.ogg", "zeta.mp3"), names(TrackOrder.sorted(list, SortBy.FOLDER)))

    @Test fun byArtistPutsUnknownLast() =
        assertEquals(listOf("alpha.ogg", "gamma.m4a", "zeta.mp3", "Beta.flac"), names(TrackOrder.sorted(list, SortBy.ARTIST)))

    @Test fun byAlbumPutsUnknownLast() =
        assertEquals(listOf("alpha.ogg", "zeta.mp3", "gamma.m4a", "Beta.flac"), names(TrackOrder.sorted(list, SortBy.ALBUM)))

    @Test fun shuffleKeepsEveryTrack() {
        val s = TrackOrder.shuffled(list, Random(7))
        assertEquals(list.toSet(), s.toSet())
        assertEquals(list.size, s.size)
    }

    @Test fun kinds() {
        assertEquals(Kind.AAC, TrackOrder.kind(t("/x/a.m4a")))
        assertEquals(Kind.LOSSLESS, TrackOrder.kind(t("/x/a.FLAC")))
        assertEquals(Kind.VORBIS, TrackOrder.kind(t("/x/a.opus")))
        assertEquals(Kind.MIDI, TrackOrder.kind(t("/x/a.mid")))
        assertEquals(Kind.MODULE, TrackOrder.kind(t("/x/a.xm")))
        assertEquals(Kind.PLAIN, TrackOrder.kind(t("/x/a.mp3")))
    }

    @Test fun historyIsNewestFirstWithoutRepeatsAndCapped() {
        val h = HistoryList(max = 3)
        for (n in 1..5) h.add(t("/x/$n.mp3"))
        assertEquals(listOf("5.mp3", "4.mp3", "3.mp3"), names(h.tracks))
        h.add(t("/x/4.mp3"))
        assertEquals(listOf("4.mp3", "5.mp3", "3.mp3"), names(h.tracks))
        assertFalse(h.add(t("/x/4.mp3")))
    }

    @Test fun historySurvivesJson() {
        val h = HistoryList()
        h.add(t("/x/a.mp3", "Art", "Alb"))
        val g = HistoryList()
        g.load(h.toJson())
        assertEquals(h.tracks, g.tracks)
        g.load("garbage")
        assertTrue(g.tracks.isEmpty())
    }
}
