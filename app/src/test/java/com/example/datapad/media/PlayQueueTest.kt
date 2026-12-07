package com.example.datapad.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class PlayQueueTest {

    private val songs = listOf("a", "b", "c", "d").map { Track("file:/$it", it) }

    @Test
    fun playsInOrderAndWrapsWithRepeatAll() {
        val q = PlayQueue()
        q.set(songs, 2)
        assertEquals("c", q.current?.title)
        assertEquals("d", q.next(auto = true)?.title)
        assertEquals("a", q.next(auto = true)?.title)
        assertEquals("d", q.previous()?.title)
    }

    @Test
    fun repeatOffEndsAfterTheLastButTheButtonStillMoves() {
        val q = PlayQueue()
        q.repeat = Repeat.OFF
        q.set(songs, 3)
        assertNull(q.next(auto = true))
        assertEquals("d", q.current?.title)
        assertEquals("a", q.next(auto = false)?.title)
    }

    @Test
    fun repeatOneStaysOnlyByItself() {
        val q = PlayQueue()
        q.repeat = Repeat.ONE
        q.set(songs, 1)
        assertEquals("b", q.next(auto = true)?.title)
        assertEquals("c", q.next(auto = false)?.title)
    }

    @Test
    fun shufflePlaysEveryTrackOnceStartingWithTheCurrentOne() {
        val q = PlayQueue(Random(7))
        q.set(songs, 2)
        q.shuffle = true
        val heard = mutableListOf(q.current!!.title)
        repeat(3) { heard += q.next(auto = true)!!.title }
        assertEquals("c", heard.first())
        assertEquals(listOf("a", "b", "c", "d"), heard.sorted())
        // Turning shuffle off carries on in list order from wherever it is.
        val at = q.index
        q.shuffle = false
        q.next(auto = false)
        assertEquals((at + 1) % 4, q.index)
    }

    @Test
    fun anEmptyQueueHasNothing() {
        val q = PlayQueue()
        q.set(emptyList())
        assertEquals(-1, q.index)
        assertNull(q.current)
        assertNull(q.next(auto = false))
        assertNull(q.previous())
    }

    @Test
    fun timesAndPlayableNames() {
        assertEquals("0:07", mediaTime(7_400))
        assertEquals("3:05", mediaTime(185_000))
        assertEquals("1:02:09", mediaTime(3_729_000))
        assertEquals("--:--", mediaTime(-1))
        assertEquals(true, MediaLibrary.playable("Song.MP3"))
        assertEquals(false, MediaLibrary.playable("cover.jpg"))
        assertEquals(false, MediaLibrary.playable("mp3"))
    }
}
