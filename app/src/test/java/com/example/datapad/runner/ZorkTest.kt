package com.example.datapad.runner

import com.example.datapad.code.Dialect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The ported game plays: it takes commands, keeps score and saves. */
class ZorkTest {

    private fun play(commands: String): Rig {
        // Spaces first answer any [MORE] prompts the typing runs into.
        val rig = Rig(commands)
        val source = File("src/main/assets/runner/Examples/Games/ZorkI.java").readText()
        var error: Throwable? = null
        val thread = Thread(null, {
            try {
                CLike(rig.env, Dialect.JAVA).run(source)
            } catch (_: Halt) {
            } catch (e: Throwable) {
                error = e
            }
        }, "zork", 8L * 1024 * 1024)
        thread.start()
        var last = ""
        var same = 0
        val end = System.currentTimeMillis() + 60_000
        while (thread.isAlive && same < 8 && System.currentTimeMillis() < end) {
            thread.join(250)
            val now = rig.screen()
            if (now == last && now.length > 40) same++ else same = 0
            last = now
        }
        rig.env.stop()
        thread.join(5000)
        assertEquals(null, error)
        println(last)
        return rig
    }

    @Test(timeout = 120_000) fun opensTheMailboxAndSaves() {
        val rig = play("open mailbox\nsave\nverify\n")
        val screen = rig.screen()
        assertTrue(screen, screen.contains("leaflet"))
        assertTrue(screen, !screen.contains("?"))
        assertTrue("nothing saved", rig.drive.info(RamDrive.ROOT + "/zork1.sav") != null)
    }

    @Test(timeout = 120_000) fun restoreGoesBack() {
        val without = play("save\nopen mailbox\nlook\n").screen()
        val back = play("save\nopen mailbox\nrestore\nlook\n").screen()
        assertNotEquals(without, back)
        assertTrue(back, !back.substringAfterLast(">look").contains("leaflet"))
    }
}
