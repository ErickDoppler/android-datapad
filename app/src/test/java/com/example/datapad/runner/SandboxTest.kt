package com.example.datapad.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class SandboxTest {

    /** The datapad as a sandbox sees it; [pump] plays the main thread. */
    private class Host(private val files: Map<String, String>) : SandboxHost {
        override val pool = DrivePool(1_000_000)
        override val glyphs = Glyphs { ByteArray(16) }
        private val posts = LinkedBlockingQueue<() -> Unit>()
        val awake = HashSet<Int>()

        override fun world(area: Int): World = Rig().world
        override fun open(path: String) = files.getValue(path).byteInputStream()
        override fun awake(area: Int, on: Boolean) {
            if (on) awake.add(area) else awake.remove(area)
        }
        override fun quiet(area: Int) {}
        override fun post(what: () -> Unit) {
            posts.add(what)
        }

        fun pump(until: () -> Boolean) {
            val end = System.currentTimeMillis() + 5000
            while (!until()) {
                assertTrue("TIMED OUT", System.currentTimeMillis() < end)
                posts.poll(10, TimeUnit.MILLISECONDS)?.invoke()
            }
        }
    }

    // Counts into the first byte of free memory, for ever.
    private val counter = "10 POKE 921600, (PEEK(921600) + 1) MOD 256\n20 DELAY .002\n30 GOTO 10"

    private fun count(s: Sandbox) = s.machine.peek(Machine.VIDEO.toLong())

    @Test fun runPauseStop() {
        val host = Host(mapOf("/c.bas" to counter))
        val s = Sandbox(1, host)
        s.load("/c.bas")
        assertEquals(RunState.STOPPED, s.state)
        s.run()
        host.pump { count(s) > 3 }
        assertTrue(1 in host.awake)
        s.pause()
        Thread.sleep(50)
        val held = count(s)
        Thread.sleep(50)
        assertEquals(held, count(s))
        assertFalse(1 in host.awake)
        s.run()
        host.pump { count(s) != held }
        s.stop()
        assertEquals(RunState.STOPPED, s.state)
        val last = count(s)
        Thread.sleep(50)
        assertEquals(last, count(s))
        s.destroy()
        assertEquals(RunState.EMPTY, s.state)
    }

    @Test fun oneStoppingLeavesTheOtherRunning() {
        val host = Host(mapOf("/c.bas" to counter))
        val a = Sandbox(1, host)
        val b = Sandbox(2, host)
        for (s in listOf(a, b)) {
            s.load("/c.bas")
            s.run()
        }
        host.pump { count(a) > 2 && count(b) > 2 }
        a.destroy()
        val seen = count(b)
        host.pump { count(b) != seen }
        b.destroy()
    }

    @Test fun endsFailsAndKeepsItsDrive() {
        val writer = "OPEN \"x\" FOR APPEND AS #1\nPRINT #1, \"a\"\nCLOSE\n"
        val host = Host(mapOf("/w.bas" to writer, "/bad.bas" to "PRINT 1/0", "/Main.java" to "class Main { static void main() { } }"))
        val s = Sandbox(1, host)
        s.load("/w.bas")
        s.run()
        host.pump { s.state == RunState.ENDED }
        val once = host.pool.used
        assertTrue(once > 0)
        s.load("/w.bas")
        s.run()
        host.pump { s.state == RunState.ENDED }
        assertTrue(host.pool.used > once)
        s.load("/bad.bas")
        assertEquals(0L, host.pool.used)
        s.run()
        host.pump { s.state == RunState.FAILED }
        s.load("/Main.java")
        s.run()
        host.pump { s.state == RunState.ENDED }
        s.destroy()
    }

    @Test fun mail() {
        val mail = Mail()
        assertTrue(mail.post(2, 1, "n", "a"))
        assertTrue(mail.post(2, 1, "n", "b"))
        assertTrue(mail.waiting(2, 1))
        assertFalse(mail.waiting(2, 3))
        assertEquals("a", mail.take(2, 1, "n"))
        assertEquals("b", mail.take(2, 1, "n"))
        assertNull(mail.take(2, 1, "n"))
        for (i in 0..Mail.DEPTH) mail.post(2, 1, "n", "$i")
        assertEquals("1", mail.take(2, 1, "n"))
        mail.clear(2)
        assertFalse(mail.waiting(2, 1))
        assertNotNull(Mail.area("area3"))
        assertEquals(3, Mail.area(" 3 "))
        assertNull(Mail.area("battery"))
    }
}
