package com.example.datapad.runner

import com.example.datapad.code.Dialect
import com.example.datapad.files.Encoding
import com.example.datapad.files.FileOps
import java.io.InputStream

/** What a sandbox needs from the datapad. */
interface SandboxHost {
    val pool: DrivePool
    val glyphs: Glyphs

    /** The way out for the program in [area]. */
    fun world(area: Int): World

    fun open(path: String): InputStream

    /** The processor is wanted (or no longer) for the program in [area]. */
    fun awake(area: Int, on: Boolean)

    /** The program in [area] has stopped making use of sound and sensors. */
    fun quiet(area: Int)

    /** Runs [what] on the main thread. */
    fun post(what: () -> Unit)
}

enum class RunState { EMPTY, STOPPED, RUNNING, PAUSED, ENDED, FAILED }

/**
 * One area's computer: its memory and screen, its RAM drive, and the thread its
 * program runs on, with an interpreter of its own. Nothing is shared with other
 * sandboxes, so one can be stopped, restarted or thrown away without the others
 * noticing. Controlled from the main thread. Pure.
 */
class Sandbox(private val area: Int, private val host: SandboxHost) {

    var machine = Machine(host.glyphs)
        private set

    var drive = RamDrive(host.pool)
        private set

    var env: Env = Env(machine, drive, host.world(area))
        private set

    var path: String? = null
        private set

    var dialect: Dialect? = null
        private set

    @Volatile
    var state = RunState.EMPTY
        private set

    /** Told on the main thread when [state] or [dialect] changes. */
    var onChange: () -> Unit = {}

    var table: Encoding = Encoding.UTF8
        set(value) {
            field = value
            env.table = value
        }

    private var thread: Thread? = null

    val running: Boolean get() = state == RunState.RUNNING || state == RunState.PAUSED

    /** Takes a program without starting it. A different program gets a clean machine and drive. */
    fun load(file: String) {
        stop()
        if (file != path) {
            if (path != null) {
                drive.erase()
                machine.clear()
            }
            path = file
            dialect = null
        }
        change(RunState.STOPPED)
    }

    /** From where it was paused, or from the start. */
    fun run() {
        val file = path ?: return
        if (state == RunState.PAUSED) {
            env.pause(false)
            host.awake(area, true)
            change(RunState.RUNNING)
            return
        }
        if (state == RunState.RUNNING) return
        stop()
        machine.fresh()
        val mine = Env(machine, drive, host.world(area))
        mine.table = table
        env = mine
        change(RunState.RUNNING)
        host.awake(area, true)
        thread = Thread(null, { execute(file, mine) }, "runner-$area", STACK).apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
            start()
        }
    }

    fun pause() {
        if (state != RunState.RUNNING) return
        env.pause(true)
        host.quiet(area)
        host.awake(area, false)
        change(RunState.PAUSED)
    }

    /** Halts the program; RUN then starts it afresh. The screen stays as it was. */
    fun stop() {
        val t = thread
        thread = null
        if (t != null) {
            env.stop()
            host.quiet(area)
            try {
                t.join(JOIN_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (t.isAlive) {
                // Stuck in something long: leave it its machine and take a new one.
                val old = machine
                machine = Machine(host.glyphs)
                old.show(old.shown)
            }
        }
        host.quiet(area)
        host.awake(area, false)
        if (path != null) change(RunState.STOPPED)
    }

    /** Stops and wipes the program's memory and screen; the drive is left alone. */
    fun clearRam() {
        stop()
        machine.clear()
        change(state)
    }

    /** Gone for good. */
    fun destroy() {
        stop()
        drive.erase()
        path = null
        dialect = null
        change(RunState.EMPTY)
    }

    private fun change(to: RunState) {
        state = to
        onChange()
    }

    private fun execute(file: String, mine: Env) {
        var end = RunState.ENDED
        try {
            val source = read(file, mine)
            val found = Dialect.guess(file.substringAfterLast('/').substringAfterLast('\\'), source)
            host.post { if (env === mine) { dialect = found; onChange() } }
            when (found) {
                Dialect.ARDUINO, Dialect.JAVA -> CLike(mine, found).run(source)
                else -> Basic(mine, found).run(source)
            }
        } catch (_: Halt) {
            return // STOP: whoever asked has seen to the state
        } catch (e: RunError) {
            end = report(mine, e.message ?: "ERROR")
        } catch (e: OutOfMemoryError) {
            end = report(mine, "OUT OF MEMORY")
        } catch (e: StackOverflowError) {
            end = report(mine, "TOO DEEP")
        } catch (e: java.io.IOException) {
            end = report(mine, FileOps.reason(e))
        } catch (e: Throwable) {
            end = report(mine, "INTERPRETER ERROR: ${e.javaClass.simpleName}")
        }
        host.post {
            // A newer run, or a STOP, has overtaken this one.
            if (env !== mine || thread == null) return@post
            thread = null
            host.quiet(area)
            host.awake(area, false)
            change(end)
        }
    }

    private fun report(mine: Env, what: String): RunState {
        val m = mine.machine
        m.draw(m.shown)
        m.colour = 12
        m.background = 0
        if (m.column != 0) m.print("\n")
        m.print("?$what\n")
        return RunState.FAILED
    }

    private fun read(file: String, mine: Env): String {
        val bytes = host.open(file).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val block = ByteArray(64 * 1024)
            while (true) {
                mine.step()
                val n = input.read(block)
                if (n < 0) break
                out.write(block, 0, n)
                if (out.size() > MAX_SOURCE) throw RunError("THE PROGRAM IS TOO LONG")
            }
            out.toByteArray()
        }
        // UTF-8 if it is that; otherwise the table chosen for this area.
        val text = try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            val table = if (mine.table == Encoding.UTF8) Encoding.CP866 else mine.table
            table.decode(bytes)
        }
        return text.removePrefix("﻿")
    }

    private companion object {
        const val STACK = 8L * 1024 * 1024
        const val JOIN_MS = 700L
        const val MAX_SOURCE = 2 * 1024 * 1024
    }
}
