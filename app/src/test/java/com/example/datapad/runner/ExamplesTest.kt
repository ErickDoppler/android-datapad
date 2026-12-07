package com.example.datapad.runner

import com.example.datapad.code.Dialect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every program that ships with the app runs for a while without an error. */
class ExamplesTest {

    private val folder = File("src/main/assets/runner/Examples")

    private fun programs() = folder.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()

    private val dialects = mapOf(
        "04_c64.bas" to Dialect.C64, "05_spectrum.bas" to Dialect.ZX, "06_turbo.bas" to Dialect.TB,
    )

    @Test fun eachIsTakenForItsDialect() {
        for (file in programs()) {
            val d = Dialect.guess(file.name, file.readText())
            val wanted = dialects[file.name]
            if (wanted != null) assertEquals(file.name, wanted, d)
            else if (file.extension == "ino") assertEquals(file.name, Dialect.ARDUINO, d)
            else if (file.extension == "java") assertEquals(file.name, Dialect.JAVA, d)
            else assertTrue("${file.name} is taken for $d", d == Dialect.MS || d == Dialect.TB)
        }
    }

    @Test(timeout = 180_000) fun eachRuns() {
        val failures = ArrayList<String>()
        assertTrue("no examples found in ${folder.absolutePath}", programs().size >= 20)
        for (file in programs()) {
            val rig = Rig("TESTER\n50\n3\n \n")
            val source = file.readText()
            var error: Throwable? = null
            val thread = Thread(null, {
                try {
                    when (val d = Dialect.guess(file.name, source)) {
                        Dialect.ARDUINO, Dialect.JAVA -> CLike(rig.env, d).run(source)
                        else -> Basic(rig.env, d).run(source)
                    }
                } catch (_: Halt) {
                } catch (e: Throwable) {
                    error = e
                }
            }, file.name, 8L * 1024 * 1024)
            thread.start()
            // Fingers and keys while it runs.
            for (i in 0 until 12) {
                if (!thread.isAlive) break
                rig.env.touch(60 + i * 47, 50 + i * 33, i % 2 == 0)
                rig.env.type(((i % 9) + '1'.code).toChar().toString())
                thread.join(100)
            }
            rig.env.stop()
            thread.join(5000)
            if (thread.isAlive) failures.add("${file.name}: does not stop")
            error?.let { failures.add("${file.name}: ${it.message ?: it}") }
        }
        assertEquals("", failures.joinToString("\n"))
    }

    /** A move is made by touch, the discs jump, the datapad answers and they settle. */
    @Test(timeout = 60_000) fun reversiPlaysAMove() {
        val rig = Rig()
        var error: Throwable? = null
        val thread = Thread(null, {
            try {
                CLike(rig.env, Dialect.JAVA).run(File(folder, "Games/Reversi.java").readText())
            } catch (_: Halt) {
            } catch (e: Throwable) {
                error = e
            }
        }, "reversi", 8L * 1024 * 1024)
        thread.start()
        Thread.sleep(500)
        // Column 4, row 2: one of the opening moves.
        rig.env.touch(272, 156, true)
        Thread.sleep(150)
        rig.env.touch(272, 156, false)
        Thread.sleep(4000)
        rig.env.stop()
        thread.join(5000)
        assertEquals(null, error)
        var white = 0
        var black = 0
        for (i in 0 until 64) {
            // Beside the middle of each square, clear of the shine on a disc.
            when (rig.machine.point(20 + (i % 8) * 56 + 28, 16 + (i / 8) * 56 + 34)) {
                15 -> white++
                18 -> black++
            }
        }
        assertEquals(6, white + black)
        assertTrue("$white white, $black black", white > 0 && black > 0)
    }
}
