package com.example.datapad.sdr

import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadedSinkTest {

    private class SlowSink(val delayMs: Long) : AudioSink {
        val seen = Collections.synchronizedList(ArrayList<Short>())
        @Volatile var closed = false
        override fun write(pcm: ShortArray, count: Int) {
            Thread.sleep(delayMs)
            seen.add(pcm[0])
        }
        override fun close() { closed = true }
    }

    @Test
    fun aSlowSpeakerDoesNotHoldUpTheCaller() {
        val slow = SlowSink(50)
        val sink = ThreadedSink(slow, maxBlocks = 8)
        val t0 = System.nanoTime()
        for (i in 0 until 100) sink.write(shortArrayOf(i.toShort(), 0), 2)
        val ms = (System.nanoTime() - t0) / 1_000_000
        sink.close()
        // 100 writes at 50 ms each would take five seconds if the caller waited.
        assertTrue("writes took $ms ms", ms < 500)
        assertTrue(slow.closed)
    }

    @Test
    fun soundArrivesInOrderAndTheOldestIsDroppedWhenItBacksUp() {
        val slow = SlowSink(20)
        val sink = ThreadedSink(slow, maxBlocks = 4)
        for (i in 0 until 40) sink.write(shortArrayOf(i.toShort()), 1)
        Thread.sleep(400)
        sink.close()
        val got = slow.seen.toList()
        assertEquals(got.sorted(), got)
        assertEquals(39.toShort(), got.last())
        assertTrue("dropped some: ${got.size}", got.size < 40)
    }
}
