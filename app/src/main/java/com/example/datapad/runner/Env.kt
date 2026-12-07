package com.example.datapad.runner

import com.example.datapad.files.Encoding
import java.util.Locale

/** What a program may ask of the datapad around it: the other areas, and nothing else. */
interface World {
    val myArea: String

    /** The ids ("area3") of the areas holding a tool of this type; all of them for "". */
    fun areas(type: String): List<String>

    /** The latest value a tool has published, "" when it has none. */
    fun value(area: String, name: String): String

    fun send(area: String, name: String, value: String): Boolean

    /** The next unread message from [area] under [name], "" when there is none. */
    fun receive(area: String, name: String): String

    /** Whether anything from [area] is waiting to be read. */
    fun pending(area: String): Boolean

    /** A reading of the datapad's own sensors ("pitch", "heading", "light"...), 0 when there is none. */
    fun sensor(name: String): Double = 0.0

    /** Starts a tone; [wave] is "sine", "square", "triangle", "saw" or "noise". */
    fun tone(hz: Double, millis: Int, wave: String) {}

    /** Cuts off any tone still sounding. */
    fun silence() {}
}

/**
 * Everything an interpreter is given: its machine, its drive, the keyboard and
 * touches meant for it, and the way out to other areas. Interpreters call
 * [step] between statements, which is where PAUSE and STOP take hold. Pure.
 */
class Env(val machine: Machine, val drive: RamDrive, val world: World) {

    /** How bytes above 127 are read as letters: in CHR$, ASC and files on the drive. */
    @Volatile
    var table: Encoding = Encoding.UTF8

    // ---------------------------------------------------------- pause and stop

    private val lock = Object()

    @Volatile
    private var stopping = false

    @Volatile
    private var paused = false

    fun stop() {
        stopping = true
        synchronized(lock) { lock.notifyAll() }
    }

    fun pause(on: Boolean) {
        paused = on
        synchronized(lock) { lock.notifyAll() }
    }

    /** Ready for another run. */
    fun restart() {
        stopping = false
        paused = false
        keys.clear()
        down = false
        fresh = false
        started = System.currentTimeMillis()
    }

    fun step() {
        if (stopping) throw Halt()
        if (paused) {
            synchronized(lock) {
                while (paused && !stopping) lock.wait()
            }
            if (stopping) throw Halt()
        }
    }

    /** Waits, still obeying PAUSE and STOP. */
    fun sleep(millis: Long) {
        val end = System.nanoTime() + millis.coerceIn(0, 86_400_000) * 1_000_000
        while (true) {
            step()
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return
            synchronized(lock) { if (!stopping && !paused) lock.wait(minOf(left, 50L)) }
        }
    }

    private var started = System.currentTimeMillis()

    fun millis(): Long = System.currentTimeMillis() - started

    /** Sounds a tone and waits while it plays; 0 Hz is a rest. */
    fun tone(hz: Double, millis: Int, wave: String = "square") {
        val ms = millis.coerceIn(0, 60_000)
        if (ms == 0) return
        if (hz > 0) world.tone(hz.coerceIn(20.0, 20_000.0), ms, wave)
        sleep(ms.toLong())
    }

    /** A tune written as in Microsoft BASIC's PLAY: notes A-G, O octave, L length, T tempo, P rest. */
    fun play(tune: String, wave: String = "square") {
        for (n in Tune.notes(tune)) {
            tone(n.first, n.second, wave)
        }
    }

    // ------------------------------------------------------------------ input

    private val keys = java.util.concurrent.ConcurrentLinkedQueue<Char>()

    fun type(text: String) {
        for (c in text) if (keys.size < 4096) keys.add(c)
    }

    /** What the program has asked about, so the window knows what a tap is for. */
    @Volatile
    var wantsKeys = false
        private set

    @Volatile
    var wantsTouch = false
        private set

    fun key(): Char? {
        wantsKeys = true
        return keys.poll()
    }

    fun keyWaiting(): Boolean {
        wantsKeys = true
        return keys.isNotEmpty()
    }

    fun readKey(): Char {
        wantsKeys = true
        while (true) {
            keys.poll()?.let { return it }
            sleep(20)
        }
    }

    /** A line typed on the screen, with a cursor and backspace. */
    fun readLine(): String {
        val line = StringBuilder()
        machine.print("_\b")
        while (true) {
            val c = readKey()
            when (c) {
                '\n', '\r' -> {
                    machine.print(" \b\n")
                    return line.toString()
                }
                '\b' -> if (line.isNotEmpty()) {
                    line.setLength(line.length - 1)
                    machine.print(" \b\b_\b")
                }
                else -> if (c >= ' ' && line.length < 1000) {
                    line.append(c)
                    machine.print("$c")
                    machine.print("_\b")
                }
            }
        }
    }

    @Volatile
    private var atX = 0

    @Volatile
    private var atY = 0

    @Volatile
    private var down = false

    /** A finger on the screen, in its own points. */
    fun touch(x: Int, y: Int, on: Boolean) {
        atX = x.coerceIn(0, Machine.WIDTH - 1)
        atY = y.coerceIn(0, Machine.HEIGHT - 1)
        if (on && !down) fresh = true
        down = on
    }

    /** A tap that has come and gone since the program last looked. */
    @Volatile
    private var fresh = false

    val touchX: Int
        get() {
            wantsTouch = true
            return atX
        }

    val touchY: Int
        get() {
            wantsTouch = true
            return atY
        }

    /** A finger is on the screen, or was since this was last asked. */
    val touched: Boolean
        get() {
            wantsTouch = true
            val was = down || fresh
            fresh = false
            return was
        }

    // ------------------------------------------------------------- characters

    fun chr(code: Int): String {
        if (code < 0 || code > 0xFFFF) throw RunError("ILLEGAL QUANTITY")
        if (code < 128 || !table.oneByte || code > 255) return code.toChar().toString()
        return (table.charOf(code.toByte()) ?: '?').toString()
    }

    fun asc(c: Char): Int {
        if (c.code < 128 || !table.oneByte) return c.code
        for (b in 128..255) if (table.charOf(b.toByte()) == c) return b
        return '?'.code
    }

    fun encode(text: String): ByteArray = try {
        table.encode(text)
    } catch (_: Exception) {
        Encoding.UTF8.encode(text)
    }

    fun decode(bytes: ByteArray): String = table.decode(bytes)

    /** Strings are held in memory too. */
    fun checkString(s: String): String {
        if (s.length > MAX_STRING) throw RunError("STRING TOO LONG")
        return s
    }

    companion object {
        const val MAX_STRING = 1 shl 20

        // What the keys with no letter of their own send.
        const val UP = 17
        const val DOWN = 18
        const val LEFT = 19
        const val RIGHT = 20
        const val ENTER = 13
        const val BACKSPACE = 8
        const val ESCAPE = 27
    }
}

/** Turns a PLAY string into tones: (hertz, milliseconds), 0 Hz for a rest. */
object Tune {
    fun notes(text: String): List<Pair<Double, Int>> {
        val s = text.uppercase(Locale.US)
        val out = ArrayList<Pair<Double, Int>>()
        var octave = 4
        var length = 4
        var tempo = 120
        var i = 0
        fun number(): Int? {
            var j = i
            while (j < s.length && s[j] in '0'..'9') j++
            val v = s.substring(i, j).take(6).toIntOrNull()
            i = j
            return v
        }
        while (i < s.length && out.size < 2000) {
            val c = s[i++]
            var semitone = "C D EF G A B".indexOf(c).takeIf { c in 'A'..'G' } ?: -1
            when {
                semitone >= 0 || c == 'P' || c == 'R' -> {
                    if (semitone >= 0 && i < s.length && (s[i] == '#' || s[i] == '+')) { semitone++; i++ }
                    else if (semitone >= 0 && i < s.length && s[i] == '-') { semitone--; i++ }
                    val own = number()?.takeIf { it > 0 } ?: length
                    var ms = 240_000.0 / tempo / own
                    if (i < s.length && s[i] == '.') { ms *= 1.5; i++ }
                    val hz = if (c == 'P' || c == 'R') 0.0 else 440.0 * Math.pow(2.0, (octave * 12 + semitone - 57) / 12.0)
                    out.add(hz to ms.toInt())
                }
                c == 'O' -> octave = (number() ?: 4).coerceIn(0, 8)
                c == '<' -> octave = maxOf(0, octave - 1)
                c == '>' -> octave = minOf(8, octave + 1)
                c == 'L' -> length = (number() ?: 4).coerceIn(1, 64)
                c == 'T' -> tempo = (number() ?: 120).coerceIn(32, 255)
                c == 'M' -> if (i < s.length) i++
            }
        }
        return out
    }
}

/** Numbers out of messages: "Charge 18% " is 18, "-5.2°C" is -5.2. */
object Numbers {
    private val first = Regex("[-+]?\\d+(?:[.,]\\d+)?|[-+]?[.,]\\d+")

    fun first(text: String): Double =
        first.find(text)?.value?.replace(',', '.')?.toDoubleOrNull() ?: 0.0

    /** A number as a program prints it: whole ones without a point. */
    fun show(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return v.toString().uppercase(Locale.US)
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return v.toLong().toString()
        val s = String.format(Locale.US, "%.10g", v)
        return if ('e' in s) s else s.trimEnd('0').trimEnd('.')
    }
}
