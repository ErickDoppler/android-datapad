package com.example.datapad.runner

import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Java's Graphics: a colour and a moved origin over the machine's screen. */
internal class Pen(var colour: Int = 15) {
    var dx = 0
    var dy = 0
}

private class Screen
private class Console
private class Thready(val target: CObject?)

/** The built-in functions and classes of Arduino C and Micro Java. */
internal class CLibrary(private val c: CCompiler) {

    private val env get() = c.env
    private val machine get() = c.env.machine
    private var chance = java.util.Random()

    // The Java screen: what is shown, and whether it is waiting to be painted.
    private var canvas: CObject? = null
    private var stale = false
    private var busy = false
    private var delivering = false
    private var finger = false
    private var fingerX = 0
    private var fingerY = 0
    private val pen = Pen()
    private val threads = ArrayList<CObject>()

    /** The values of one call's arguments. */
    private inner class A(val v: Array<Any?>, val types: List<E>) {
        val size get() = v.size
        fun l(k: Int): Long = c.number(v[k])
        fun i(k: Int): Int = l(k).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

        /** A coordinate: fractions are rounded. */
        fun x(k: Int): Int = (v[k] as? Double)?.let { if (it.isNaN()) 0 else it.roundToInt() } ?: i(k)
        fun d(k: Int): Double = c.real(v[k])
        fun s(k: Int): String = c.show(v[k], types[k].type)
        fun colour(k: Int): Int = if (k < size) i(k) and 255 else machine.colour
    }

    private fun built(name: String, type: Type, args: List<E>, count: IntRange, body: (A) -> Any?): E {
        if (args.size !in count) c.fail("$name TAKES ${if (count.first == count.last) "${count.first}" else "${count.first} TO ${count.last}"}")
        val gets = args.map { it.get }.toTypedArray()
        return E(type, { f -> body(A(Array(gets.size) { gets[it](f) }, args)) })
    }

    private fun built(name: String, type: Type, args: List<E>, count: Int, body: (A) -> Any?) = built(name, type, args, count..count, body)

    private fun done(name: String, args: List<E>, count: IntRange, body: (A) -> Unit) = built(name, Type.VOID, args, count) { body(it); null }
    private fun done(name: String, args: List<E>, count: Int, body: (A) -> Unit) = done(name, args, count..count, body)

    private fun value(type: Type, v: Any?) = E(type, { v })

    private fun strings(list: List<String>): CArray {
        val a = c.newArray(Type.STRING, list.size.toLong())
        for (i in list.indices) a.data[i] = list[i]
        return a
    }

    private fun io(work: () -> Any?): Any? = try {
        work()
    } catch (e: java.io.IOException) {
        c.fail(e.message ?: "DRIVE ERROR")
    }

    private fun printed(a: A): String {
        if (a.size == 0) return ""
        if (a.size > 1) {
            val how = a.i(1)
            return if (a.types[0].type.floating) c.show(a.v[0], Type.FLOAT, how)
            else java.lang.Long.toString(a.l(0), how.coerceIn(2, 36)).uppercase(Locale.US)
        }
        return a.s(0)
    }

    // ------------------------------------------------------------ plain functions

    fun function(name: String, args: List<E>): E {
        val floating = args.any { it.type.floating }
        val wide = if (args.any { it.type == Type.LONG }) Type.LONG else Type.INT
        val number = if (floating) Type.FLOAT else wide
        fun real(f: (Double) -> Double) = built(name, Type.FLOAT, args, 1) { f(it.d(0)) }
        return when (name) {
            "print" -> done(name, args, 0..2) { machine.print(printed(it)) }
            "println" -> done(name, args, 0..2) { machine.print(printed(it) + "\n") }
            "cls" -> done(name, args, 0..1) { machine.cls(if (it.size > 0) it.i(0) and 255 else machine.background) }
            "color" -> done(name, args, 1..2) {
                machine.colour = it.i(0) and 255
                if (it.size > 1) machine.background = it.i(1) and 255
            }
            "background" -> done(name, args, 1) { machine.background = it.i(0) and 255 }
            "pset" -> done(name, args, 2..3) { machine.plot(it.x(0), it.x(1), it.colour(2)) }
            "point" -> built(name, Type.INT, args, 2) { machine.point(it.x(0), it.x(1)).toLong() }
            "line" -> done(name, args, 4..5) { machine.line(it.x(0), it.x(1), it.x(2), it.x(3), it.colour(4)) }
            "rect", "fillRect" -> done(name, args, 4..5) {
                val w = it.x(2)
                val h = it.x(3)
                if (w > 0 && h > 0) machine.box(it.x(0), it.x(1), it.x(0) + w - 1, it.x(1) + h - 1, it.colour(4), name == "fillRect")
            }
            "circle", "fillCircle" -> done(name, args, 3..4) {
                machine.ellipse(it.x(0), it.x(1), it.x(2), it.x(2), it.colour(3), name == "fillCircle")
            }
            "ellipse", "fillEllipse" -> done(name, args, 4..5) {
                machine.ellipse(it.x(0), it.x(1), it.x(2), it.x(3), it.colour(4), name == "fillEllipse")
            }
            "paint" -> done(name, args, 3..4) { machine.paint(it.x(0), it.x(1), it.i(2) and 255, if (it.size > 3) it.i(3) and 255 else null) }
            "text" -> done(name, args, 3..5) {
                var x = it.x(0)
                val fore = it.colour(3)
                val back = if (it.size > 4) it.i(4) and 255 else null
                for (ch in it.s(2)) {
                    machine.letter(x, it.x(1), ch, fore, back)
                    x += Machine.CELL_W
                    if (x >= Machine.WIDTH) break
                }
            }
            "locate" -> done(name, args, 2) { machine.locate(it.i(0), it.i(1)) }
            "palette" -> done(name, args, 4) { machine.setPalette(it.i(0), it.i(1), it.i(2), it.i(3)) }
            "resetPalette" -> done(name, args, 0) { machine.resetPalette() }
            "rgb" -> built(name, Type.INT, args, 3) { machine.nearest(it.i(0), it.i(1), it.i(2)).toLong() }
            "showPage" -> done(name, args, 1) { machine.show(it.i(0)) }
            "drawPage" -> done(name, args, 1) { machine.draw(it.i(0)) }
            "copyPage" -> done(name, args, 2) { machine.copyPage(it.i(0), it.i(1)) }
            "poke" -> done(name, args, 2) { machine.poke(it.l(0), it.i(1)) }
            "peek" -> built(name, Type.INT, args, 1) { machine.peek(it.l(0)).toLong() }

            "delay" -> done(name, args, 1) { pause(it.l(0)) }
            "delayMicroseconds" -> done(name, args, 1) { pause(it.l(0) / 1000) }
            "millis" -> built(name, Type.LONG, args, 0) { env.millis() }
            "micros" -> built(name, Type.LONG, args, 0) { env.millis() * 1000 }
            "random" -> built(name, Type.LONG, args, 1..2) {
                val low = if (it.size == 2) it.l(0) else 0L
                val high = it.l(it.size - 1)
                if (high <= low) low else low + Math.floorMod(chance.nextLong(), high - low)
            }
            "randomSeed" -> done(name, args, 1) { chance = java.util.Random(it.l(0)) }

            "tone" -> done(name, args, 2..3) {
                when {
                    it.size == 2 -> env.tone(it.d(0), it.i(1))
                    it.types[2].type == Type.STRING -> env.tone(it.d(0), it.i(1), it.s(2).lowercase(Locale.US))
                    // Arduino's own form, a pin first: it starts and goes on.
                    else -> env.world.tone(it.d(1).coerceIn(20.0, 20_000.0), it.i(2).coerceIn(0, 60_000), "square")
                }
            }
            "noTone" -> done(name, args, 0..1) { env.world.silence() }
            "play" -> done(name, args, 1..2) { env.play(it.s(0), if (it.size > 1) it.s(1).lowercase(Locale.US) else "square") }
            "sensor" -> built(name, Type.FLOAT, args, 1) { env.world.sensor(it.s(0).lowercase(Locale.US)) }

            "getareas" -> built(name, Type.array(Type.STRING), args, 0..1) { strings(env.world.areas(if (it.size > 0) it.s(0) else "")) }
            "getvalue" -> built(name, Type.STRING, args, 2) { env.world.value(it.s(0), it.s(1)) }
            "sendmessage" -> built(name, Type.BOOL, args, 3) { env.world.send(it.s(0), it.s(1), it.s(2)) }
            "receivemessage" -> built(name, Type.STRING, args, 2) { env.world.receive(it.s(0), it.s(1)) }
            "listenmessage" -> built(name, Type.BOOL, args, 1..2) {
                val area = it.s(0)
                val end = if (it.size > 1) env.millis() + (it.d(1) * 1000).toLong() else Long.MAX_VALUE
                while (!env.world.pending(area) && env.millis() < end) pause(20)
                env.world.pending(area)
            }
            "myarea" -> built(name, Type.STRING, args, 0) { env.world.myArea }
            "strtoint" -> built(name, Type.LONG, args, 1) { Numbers.first(it.s(0)).toLong() }
            "strtofloat" -> built(name, Type.FLOAT, args, 1) { Numbers.first(it.s(0)) }

            "key" -> built(name, Type.INT, args, 0) { env.step(); (env.key()?.code ?: 0).toLong() }
            "readKey" -> built(name, Type.INT, args, 0) { env.readKey().code.toLong() }
            "readLine" -> built(name, Type.STRING, args, 0) { env.readLine() }
            "touched" -> built(name, Type.BOOL, args, 0) { env.step(); env.touched }
            "touchX" -> built(name, Type.INT, args, 0) { env.touchX.toLong() }
            "touchY" -> built(name, Type.INT, args, 0) { env.touchY.toLong() }

            "writeFile", "appendFile" -> done(name, args, 2) {
                io { env.drive.put(it.s(0), env.encode(it.s(1)), name == "appendFile") }
            }
            "readFile" -> built(name, Type.STRING, args, 1) { io { env.checkString(env.decode(env.drive.bytes(it.s(0)))) } }
            "fileExists" -> built(name, Type.BOOL, args, 1) { env.drive.info(it.s(0)) != null }
            "deleteFile" -> done(name, args, 1) { io { env.drive.delete(it.s(0)) } }
            "mkdir" -> done(name, args, 1) { io { env.drive.mkdir(it.s(0)) } }
            "listFiles" -> built(name, Type.array(Type.STRING), args, 0..1) {
                io { strings(env.drive.list(if (it.size > 0) it.s(0) else "").map { f -> f.name }) }
            }

            "abs" -> built(name, number, args, 1) { if (floating) abs(it.d(0)) else abs(it.l(0)) }
            "min" -> built(name, number, args, 2) { if (floating) minOf(it.d(0), it.d(1)) else minOf(it.l(0), it.l(1)) }
            "max" -> built(name, number, args, 2) { if (floating) maxOf(it.d(0), it.d(1)) else maxOf(it.l(0), it.l(1)) }
            "constrain" -> built(name, number, args, 3) {
                if (floating) maxOf(it.d(1), minOf(it.d(2), it.d(0))) else maxOf(it.l(1), minOf(it.l(2), it.l(0)))
            }
            "map" -> built(name, Type.LONG, args, 5) {
                val span = it.l(2) - it.l(1)
                if (span == 0L) c.fail("DIVISION BY ZERO")
                (it.l(0) - it.l(1)) * (it.l(4) - it.l(3)) / span + it.l(3)
            }
            "sq" -> built(name, number, args, 1) { if (floating) it.d(0) * it.d(0) else it.l(0) * it.l(0) }
            "sqrt" -> real(::sqrt)
            "sin" -> real(::sin)
            "cos" -> real(::cos)
            "tan" -> real(::tan)
            "asin" -> real(::asin)
            "acos" -> real(::acos)
            "atan" -> real(::atan)
            "exp" -> real(::exp)
            "log" -> real(::ln)
            "log10" -> real(::log10)
            "floor" -> real(::floor)
            "ceil" -> real(::ceil)
            "radians" -> real(Math::toRadians)
            "degrees" -> real(Math::toDegrees)
            "round" -> built(name, Type.LONG, args, 1) { it.d(0).roundToLong() }
            "atan2" -> built(name, Type.FLOAT, args, 2) { atan2(it.d(0), it.d(1)) }
            "pow" -> built(name, Type.FLOAT, args, 2) { it.d(0).pow(it.d(1)) }

            // There are no pins.
            "pinMode", "digitalWrite", "analogWrite" -> done(name, args, 2) { }
            "digitalRead", "analogRead" -> built(name, Type.INT, args, 1) { 0L }

            "exit" -> done(name, args, 0..1) { throw EndProgram() }

            // The Java screen.
            "getWidth" -> built(name, Type.INT, args, 0) { Machine.WIDTH.toLong() }
            "getHeight" -> built(name, Type.INT, args, 0) { Machine.HEIGHT.toLong() }
            "repaint" -> done(name, args, 0..4) {
                env.step()
                stale = true
                paint()
            }
            "serviceRepaints" -> done(name, args, 0) { paint() }
            "setFullScreenMode" -> done(name, args, 1) { }
            "notifyDestroyed" -> done(name, args, 0) { throw EndProgram() }
            "getGameAction" -> built(name, Type.INT, args, 1) { action(it.i(0)).toLong() }
            "setCurrent" -> done(name, args, 1) { show(it.v[0]) }
            else -> c.fail("NO FUNCTION $name THAT TAKES ${args.size}")
        }
    }

    // ------------------------------------------------------------------- names

    fun namespace(w: String): Boolean = w in NAMESPACES

    fun constant(space: String, name: String): E {
        when (space) {
            "" -> Unit
            "Math" -> if (name == "PI") return value(Type.FLOAT, Math.PI) else if (name == "E") return value(Type.FLOAT, Math.E)
            "System" -> if (name == "out" || name == "err") return value(Type.obj("PrintStream"), Console())
            "Integer" -> if (name == "MAX_VALUE") return value(Type.INT, Int.MAX_VALUE.toLong())
            else if (name == "MIN_VALUE") return value(Type.INT, Int.MIN_VALUE.toLong())
            "Long" -> if (name == "MAX_VALUE") return value(Type.LONG, Long.MAX_VALUE)
            else if (name == "MIN_VALUE") return value(Type.LONG, Long.MIN_VALUE)
            // Graphics.LEFT is an anchor; Canvas.LEFT is a way.
            "Graphics" -> if (name == "LEFT") return value(Type.INT, 4L) else if (name == "RIGHT") return value(Type.INT, 8L)
        }
        CONSTANTS[name]?.let { return value(Type.INT, it.toLong()) }
        if (name == "PI") return value(Type.FLOAT, Math.PI)
        if (name == "TWO_PI") return value(Type.FLOAT, 2 * Math.PI)
        if (name == "HALF_PI") return value(Type.FLOAT, Math.PI / 2)
        if (space == "" && name == "Serial") return value(Type.obj("PrintStream"), Console())
        c.fail("${if (space == "") name else "$space.$name"} IS NOT DECLARED")
    }

    /** Space.name(…) */
    fun member(space: String, name: String, args: List<E>): E {
        val full = "$space.$name"
        fun same() = function(name, args)
        return when (space) {
            "Serial" -> serial(name, args)
            "Math" -> when (name) {
                "random" -> built(full, Type.FLOAT, args, 0) { chance.nextDouble() }
                "toRadians" -> built(full, Type.FLOAT, args, 1) { Math.toRadians(it.d(0)) }
                "toDegrees" -> built(full, Type.FLOAT, args, 1) { Math.toDegrees(it.d(0)) }
                "round" -> built(full, Type.LONG, args, 1) { it.d(0).roundToLong() }
                "hypot" -> built(full, Type.FLOAT, args, 2) { hypot(it.d(0), it.d(1)) }
                else -> same()
            }
            "System" -> when (name) {
                "currentTimeMillis" -> built(full, Type.LONG, args, 0) { System.currentTimeMillis() }
                "nanoTime" -> built(full, Type.LONG, args, 0) { System.nanoTime() }
                "gc" -> done(full, args, 0) { }
                "arraycopy" -> done(full, args, 5) {
                    val from = it.v[0] as? CArray ?: c.fail("NOT AN ARRAY")
                    val to = it.v[2] as? CArray ?: c.fail("NOT AN ARRAY")
                    val at = it.i(1)
                    val into = it.i(3)
                    val n = it.i(4)
                    if (n < 0 || at < 0 || into < 0 || at > from.data.size - n || into > to.data.size - n) c.fail("INDEX OUT OF RANGE")
                    System.arraycopy(from.data, at, to.data, into, n)
                }
                "exit" -> same()
                else -> c.fail("NO $full")
            }
            "Thread" -> if (name == "sleep") done(full, args, 1) { pause(it.l(0)) } else if (name == "yield") done(full, args, 0) { pause(0) } else c.fail("NO $full")
            "Display" -> if (name == "getDisplay") built(full, Type.obj("Display"), args, 1) { Screen() } else c.fail("NO $full")
            "Integer", "Long" -> when (name) {
                "parseInt", "parseLong", "valueOf" -> built(full, if (space == "Long") Type.LONG else Type.INT, args, 1..2) {
                    it.s(0).trim().toLongOrNull(if (it.size > 1) it.i(1).coerceIn(2, 36) else 10) ?: c.fail("NOT A NUMBER: ${it.s(0)}")
                }
                "toString" -> built(full, Type.STRING, args, 1) { it.s(0) }
                "toHexString" -> built(full, Type.STRING, args, 1) { java.lang.Long.toHexString(it.l(0) and 0xFFFFFFFFL) }
                "toBinaryString" -> built(full, Type.STRING, args, 1) { java.lang.Long.toBinaryString(it.l(0) and 0xFFFFFFFFL) }
                else -> c.fail("NO $full")
            }
            "Double", "Float" -> built(full, Type.FLOAT, args, 1) { it.s(0).trim().toDoubleOrNull() ?: c.fail("NOT A NUMBER: ${it.s(0)}") }
            "String" -> when (name) {
                "valueOf" -> built(full, Type.STRING, args, 1) { it.s(0) }
                else -> c.fail("NO $full")
            }
            "Character" -> when (name) {
                "isDigit" -> built(full, Type.BOOL, args, 1) { Character.isDigit(it.i(0)) }
                "isLetter" -> built(full, Type.BOOL, args, 1) { Character.isLetter(it.i(0)) }
                "isUpperCase" -> built(full, Type.BOOL, args, 1) { Character.isUpperCase(it.i(0)) }
                "toUpperCase" -> built(full, Type.CHAR, args, 1) { Character.toUpperCase(it.i(0)).toLong() }
                "toLowerCase" -> built(full, Type.CHAR, args, 1) { Character.toLowerCase(it.i(0)).toLong() }
                else -> c.fail("NO $full")
            }
            else -> c.fail("NO $full")
        }
    }

    private fun serial(name: String, args: List<E>): E = when (name) {
        "begin", "flush", "setTimeout" -> done(name, args, 0..2) { }
        "print", "println" -> function(name, args)
        "write" -> done(name, args, 1) { machine.print(if (it.types[0].type == Type.STRING) it.s(0) else env.chr(it.i(0) and 255)) }
        "available" -> built(name, Type.INT, args, 0) { env.step(); if (env.keyWaiting()) 1L else 0L }
        "read" -> built(name, Type.INT, args, 0) { env.step(); (env.key()?.code ?: -1).toLong() }
        "readString", "readStringUntil" -> built(name, Type.STRING, args, 0..1) { env.readLine() }
        "parseInt" -> built(name, Type.LONG, args, 0) { Numbers.first(env.readLine()).toLong() }
        "parseFloat" -> built(name, Type.FLOAT, args, 0) { Numbers.first(env.readLine()) }
        else -> c.fail("NO Serial.$name")
    }

    // ------------------------------------------------------------------ objects

    fun create(w: String, args: List<E>): E = when (w) {
        "String" -> newString(args)
        "Random" -> built(w, Type.obj(w), args, 0..1) { if (it.size > 0) java.util.Random(it.l(0)) else java.util.Random() }
        "StringBuffer", "StringBuilder" -> built(w, Type.obj(w), args, 0..1) {
            StringBuilder(if (it.size > 0 && it.types[0].type == Type.STRING) it.s(0) else "")
        }
        "Thread" -> built(w, Type.obj(w), args, 1) { Thready(it.v[0] as? CObject) }
        else -> c.fail("NO CLASS $w")
    }

    /** String(x) and String(x, decimals or base). */
    fun newString(args: List<E>): E = built("String", Type.STRING, args, 0..2) {
        if (it.size == 1 && it.v[0] is CArray) c.show(it.v[0], it.types[0].type) else printed(it)
    }

    /** thing.name(…) */
    fun method(target: E, name: String, args: List<E>): E {
        val type = target.type
        if (type == Type.STRING) return string(target, name, args)
        if (type.kind == Type.Kind.OBJECT) {
            c.classNamed(type.name)?.let { cls ->
                cls.method(name, args.size)?.let { return c.virtual(it, args, target.get) }
                // Inherited from Canvas or MIDlet.
                if (name == "setCurrent" || cls.isA("Canvas") || cls.isA("MIDlet")) return function(name, args)
                c.fail("NO METHOD $name IN ${cls.name}")
            }
        }
        val full = "${type.name}.$name"
        val get = target.get
        /** Runs [body] on the object itself. */
        fun <T> on(result: Type, count: IntRange, body: (T, A) -> Any?): E {
            if (args.size !in count) c.fail("$full TAKES ${count.first}")
            val gets = args.map { it.get }
            @Suppress("UNCHECKED_CAST")
            return E(result, { f ->
                val o = get(f) as T ?: c.fail("NULL")
                body(o, A(Array(gets.size) { gets[it](f) }, args))
            })
        }
        return when (type.name) {
            "PrintStream" -> serial(name, args)
            "Graphics" -> graphics(name, args, get)
            "Display" -> if (name == "setCurrent") function(name, args) else c.fail("NO METHOD $full")
            "Thread" -> when (name) {
                "start" -> on<Thready>(Type.VOID, 0..0) { t, _ -> t.target?.let { threads.add(it) }; null }
                "setPriority", "join", "interrupt" -> on<Any>(Type.VOID, 0..1) { _, _ -> null }
                else -> c.fail("NO METHOD $full")
            }
            "Random" -> when (name) {
                "nextInt" -> on<java.util.Random>(Type.INT, 0..1) { r, a ->
                    if (a.size == 0) r.nextInt().toLong() else r.nextInt(a.i(0).coerceAtLeast(1)).toLong()
                }
                "nextDouble", "nextFloat" -> on<java.util.Random>(Type.FLOAT, 0..0) { r, _ -> r.nextDouble() }
                "nextBoolean" -> on<java.util.Random>(Type.BOOL, 0..0) { r, _ -> r.nextBoolean() }
                "setSeed" -> on<java.util.Random>(Type.VOID, 1..1) { r, a -> r.setSeed(a.l(0)); null }
                else -> c.fail("NO METHOD $full")
            }
            "StringBuffer", "StringBuilder" -> when (name) {
                "append" -> on<StringBuilder>(type, 1..1) { s, a -> s.append(a.s(0)).also { env.checkString(it.toString()) } }
                "insert" -> on<StringBuilder>(type, 2..2) { s, a -> s.insert(a.i(0).coerceIn(0, s.length), a.s(1)) }
                "deleteCharAt" -> on<StringBuilder>(type, 1..1) { s, a -> if (a.i(0) in s.indices) s.deleteCharAt(a.i(0)); s }
                "setCharAt" -> on<StringBuilder>(Type.VOID, 2..2) { s, a -> if (a.i(0) in s.indices) s.setCharAt(a.i(0), a.i(1).toChar()); null }
                "setLength" -> on<StringBuilder>(Type.VOID, 1..1) { s, a -> s.setLength(a.i(0).coerceIn(0, Env.MAX_STRING)); null }
                "reverse" -> on<StringBuilder>(type, 0..0) { s, _ -> s.reverse() }
                "length" -> on<StringBuilder>(Type.INT, 0..0) { s, _ -> s.length.toLong() }
                "charAt" -> on<StringBuilder>(Type.CHAR, 1..1) { s, a ->
                    if (a.i(0) !in s.indices) c.fail("INDEX OUT OF RANGE")
                    s[a.i(0)].code.toLong()
                }
                "toString" -> on<StringBuilder>(Type.STRING, 0..0) { s, _ -> s.toString() }
                else -> c.fail("NO METHOD $full")
            }
            else -> c.fail("NO METHOD $name HERE")
        }
    }

    private fun string(target: E, name: String, args: List<E>): E {
        val get = target.get
        fun on(result: Type, count: IntRange, body: (String, A) -> Any?): E {
            if (args.size !in count) c.fail("$name TAKES ${count.first}")
            val gets = args.map { it.get }
            return E(result, { f ->
                val s = get(f) as? String ?: c.fail("NULL")
                body(s, A(Array(gets.size) { gets[it](f) }, args))
            })
        }
        fun on(result: Type, count: Int, body: (String, A) -> Any?) = on(result, count..count, body)

        /** Arduino changes the string itself; Java gives a new one. */
        fun changed(count: Int, body: (String, A) -> String): E {
            val made = on(Type.STRING, count, body)
            val place = target.place
            if (c.isJava || place == null) return made
            return E(Type.STRING, { f ->
                val v = made.get(f)
                place.open(f).value = v
                v
            })
        }
        fun place(s: String, k: Int): Int = k.coerceIn(0, s.length)
        return when (name) {
            "length" -> on(Type.INT, 0) { s, _ -> s.length.toLong() }
            "charAt" -> on(Type.CHAR, 1) { s, a ->
                if (a.i(0) !in s.indices) c.fail("INDEX ${a.i(0)} OUT OF RANGE")
                s[a.i(0)].code.toLong()
            }
            "substring" -> on(Type.STRING, 1..2) { s, a ->
                val from = a.i(0)
                val to = if (a.size > 1) a.i(1) else s.length
                if (from < 0 || to > s.length || from > to) c.fail("INDEX OUT OF RANGE")
                s.substring(from, to)
            }
            "indexOf" -> on(Type.INT, 1..2) { s, a -> s.indexOf(a.s(0), if (a.size > 1) place(s, a.i(1)) else 0).toLong() }
            "lastIndexOf" -> on(Type.INT, 1..2) { s, a -> s.lastIndexOf(a.s(0), if (a.size > 1) a.i(1) else s.length).toLong() }
            "equals" -> on(Type.BOOL, 1) { s, a -> a.v[0] != null && s == a.s(0) }
            "equalsIgnoreCase" -> on(Type.BOOL, 1) { s, a -> s.equals(a.s(0), ignoreCase = true) }
            "compareTo" -> on(Type.INT, 1) { s, a -> s.compareTo(a.s(0)).toLong() }
            "startsWith" -> on(Type.BOOL, 1) { s, a -> s.startsWith(a.s(0)) }
            "endsWith" -> on(Type.BOOL, 1) { s, a -> s.endsWith(a.s(0)) }
            "contains" -> on(Type.BOOL, 1) { s, a -> s.contains(a.s(0)) }
            "isEmpty" -> on(Type.BOOL, 0) { s, _ -> s.isEmpty() }
            "concat" -> changed(1) { s, a -> env.checkString(s + a.s(0)) }
            "toUpperCase" -> changed(0) { s, _ -> s.uppercase(Locale.US) }
            "toLowerCase" -> changed(0) { s, _ -> s.lowercase(Locale.US) }
            "trim" -> changed(0) { s, _ -> s.trim() }
            "replace" -> changed(2) { s, a ->
                val from = a.s(0)
                if (from.isEmpty()) s else env.checkString(s.replace(from, a.s(1)))
            }
            "split" -> on(Type.array(Type.STRING), 1) { s, a ->
                val by = a.s(0)
                strings(if (by.isEmpty()) s.map { it.toString() } else s.split(by))
            }
            "toInt" -> on(Type.LONG, 0) { s, _ -> Numbers.first(s).toLong() }
            "toFloat", "toDouble" -> on(Type.FLOAT, 0) { s, _ -> Numbers.first(s) }
            "toString", "getMessage" -> on(Type.STRING, 0) { s, _ -> s }
            else -> c.fail("NO STRING METHOD $name")
        }
    }

    // ------------------------------------------------------------- Java screen

    private fun graphics(name: String, args: List<E>, get: CExpr): E {
        val gets = args.map { it.get }
        fun on(count: IntRange, body: (Pen, A) -> Unit): E {
            if (args.size !in count) c.fail("Graphics.$name TAKES ${count.first}")
            return E(Type.VOID, { f ->
                val pen = get(f) as? Pen ?: c.fail("NULL")
                body(pen, A(Array(gets.size) { gets[it](f) }, args))
                null
            })
        }
        fun on(count: Int, body: (Pen, A) -> Unit) = on(count..count, body)
        return when (name) {
            "setColor" -> on(1..3) { g, a ->
                val rgb = if (a.size == 3) intArrayOf(a.i(0), a.i(1), a.i(2))
                else a.i(0).let { intArrayOf((it shr 16) and 255, (it shr 8) and 255, it and 255) }
                g.colour = machine.nearest(rgb[0], rgb[1], rgb[2])
            }
            "setPaletteColor" -> on(1) { g, a -> g.colour = a.i(0) and 255 }
            "setGrayScale" -> on(1) { g, a -> g.colour = machine.nearest(a.i(0), a.i(0), a.i(0)) }
            "translate" -> on(2) { g, a -> g.dx += a.x(0); g.dy += a.x(1) }
            "setClip", "setFont", "setStrokeStyle" -> on(0..4) { _, _ -> }
            "drawLine" -> on(4) { g, a -> machine.line(g.dx + a.x(0), g.dy + a.x(1), g.dx + a.x(2), g.dy + a.x(3), g.colour) }
            // As on the phones: an outline is one wider and higher than what fillRect fills.
            "drawRect", "drawRoundRect" -> on(4..6) { g, a ->
                if (a.x(2) >= 0 && a.x(3) >= 0) {
                    machine.box(g.dx + a.x(0), g.dy + a.x(1), g.dx + a.x(0) + a.x(2), g.dy + a.x(1) + a.x(3), g.colour, false)
                }
            }
            "fillRect", "fillRoundRect" -> on(4..6) { g, a ->
                if (a.x(2) > 0 && a.x(3) > 0) {
                    machine.box(g.dx + a.x(0), g.dy + a.x(1), g.dx + a.x(0) + a.x(2) - 1, g.dy + a.x(1) + a.x(3) - 1, g.colour, true)
                }
            }
            "drawArc", "fillArc" -> on(6) { g, a ->
                arc(g.dx + a.x(0), g.dy + a.x(1), a.x(2), a.x(3), a.i(4), a.i(5), g.colour, name == "fillArc")
            }
            "fillTriangle" -> on(6) { g, a ->
                triangle(IntArray(6) { a.x(it) + if (it % 2 == 0) g.dx else g.dy }, g.colour)
            }
            "drawString" -> on(3..4) { g, a -> write(g, a.s(0), a.x(1), a.x(2), if (a.size > 3) a.i(3) else 0) }
            "drawChar" -> on(3..4) { g, a -> write(g, a.i(0).toChar().toString(), a.x(1), a.x(2), if (a.size > 3) a.i(3) else 0) }
            else -> c.fail("NO METHOD Graphics.$name")
        }
    }

    private fun write(g: Pen, text: String, x: Int, y: Int, anchor: Int) {
        val width = text.length * Machine.CELL_W
        var left = g.dx + x
        var top = g.dy + y
        if (anchor and 1 != 0) left -= width / 2 // HCENTER
        if (anchor and 8 != 0) left -= width // RIGHT
        if (anchor and 2 != 0) top -= Machine.CELL_H / 2 // VCENTER
        if (anchor and (32 or 64) != 0) top -= Machine.CELL_H // BOTTOM, BASELINE
        for (ch in text.take(Machine.COLUMNS * 2)) {
            machine.letter(left, top, ch, g.colour, null)
            left += Machine.CELL_W
        }
    }

    /** A slice of the ellipse in a box; degrees counter-clockwise from three o'clock. */
    private fun arc(x: Int, y: Int, w: Int, h: Int, start: Int, sweep: Int, colour: Int, filled: Boolean) {
        if (w <= 0 || h <= 0 || w > 4000 || h > 4000) return
        val rx = w / 2
        val ry = h / 2
        val cx = x + rx
        val cy = y + ry
        if (sweep >= 360 || sweep <= -360) {
            machine.ellipse(cx, cy, rx, ry, colour, filled)
            return
        }
        val from = Math.floorMod(if (sweep < 0) start + sweep else start, 360)
        val wide = abs(sweep)
        if (filled) {
            for (py in maxOf(0, y)..minOf(Machine.HEIGHT - 1, y + h)) {
                for (px in maxOf(0, x)..minOf(Machine.WIDTH - 1, x + w)) {
                    val u = (px - cx) / (rx + 0.5)
                    val v = (py - cy) / (ry + 0.5)
                    if (u * u + v * v > 1) continue
                    val angle = Math.floorMod(Math.toDegrees(atan2(-v, u)).roundToInt() - from, 360)
                    if (angle <= wide) machine.plot(px, py, colour)
                }
            }
        } else {
            val steps = ((rx + ry) * wide / 40).coerceIn(2, 4000)
            var lastX = 0
            var lastY = 0
            for (i in 0..steps) {
                val a = Math.toRadians(from + wide.toDouble() * i / steps)
                val px = (cx + rx * cos(a)).roundToInt()
                val py = (cy - ry * sin(a)).roundToInt()
                if (i > 0) machine.line(lastX, lastY, px, py, colour)
                lastX = px
                lastY = py
            }
        }
    }

    private fun triangle(p: IntArray, colour: Int) {
        if (p.any { abs(it) > 20_000 }) return
        val top = maxOf(0, minOf(p[1], p[3], p[5]))
        val bottom = minOf(Machine.HEIGHT - 1, maxOf(p[1], p[3], p[5]))
        for (y in top..bottom) {
            var left = Int.MAX_VALUE
            var right = Int.MIN_VALUE
            for (e in 0..2) {
                val x0 = p[e * 2]
                val y0 = p[e * 2 + 1]
                val x1 = p[(e * 2 + 2) % 6]
                val y1 = p[(e * 2 + 3) % 6]
                if (y < minOf(y0, y1) || y > maxOf(y0, y1)) continue
                val xs = if (y0 == y1) intArrayOf(x0, x1) else intArrayOf(x0 + (x1 - x0) * (y - y0) / (y1 - y0))
                for (x in xs) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
            }
            if (left <= right) machine.line(left, y, right, y, colour)
        }
    }

    private fun show(what: Any?) {
        canvas = what as? CObject ?: c.fail("setCurrent NEEDS A Canvas")
        stale = true
        paint()
    }

    private fun handler(name: String, vararg values: Any?) {
        val o = canvas ?: return
        val m = o.cls.method(name, values.size) ?: return
        c.run(m, arrayOf(*values), o)
    }

    private fun paint() {
        if (busy || !stale || canvas == null) return
        stale = false
        busy = true
        try {
            pen.dx = 0
            pen.dy = 0
            handler("paint", pen)
        } finally {
            busy = false
        }
    }

    /** Keys and touches go to the canvas when the program waits. */
    private fun deliver() {
        val o = canvas ?: return
        // A handler that waits does not get the next event on top of itself.
        if (busy || delivering) return
        delivering = true
        try {
            events(o)
        } finally {
            delivering = false
        }
    }

    private fun events(o: CObject) {
        if (o.cls.method("keyPressed", 1) != null) {
            var k = env.key()
            var n = 0
            while (k != null && n++ < 16) {
                handler("keyPressed", k.code.toLong())
                handler("keyReleased", k.code.toLong())
                k = env.key()
            }
        }
        if (o.cls.method("pointerPressed", 2) == null && o.cls.method("pointerDragged", 2) == null &&
            o.cls.method("pointerReleased", 2) == null
        ) {
            paint()
            return
        }
        val down = env.touched
        val x = env.touchX
        val y = env.touchY
        val was = finger
        val moved = x != fingerX || y != fingerY
        finger = down
        fingerX = x
        fingerY = y
        if (down && !was) handler("pointerPressed", x.toLong(), y.toLong())
        else if (down && moved) handler("pointerDragged", x.toLong(), y.toLong())
        else if (!down && was) handler("pointerReleased", x.toLong(), y.toLong())
        paint()
    }

    private fun pause(millis: Long) {
        deliver()
        env.sleep(millis)
    }

    /** What goes on after startApp or main: threads, then waiting for keys and touches. */
    fun events() {
        var i = 0
        while (i < threads.size) {
            val t = threads[i++]
            t.cls.method("run", 0)?.let { c.run(it, emptyArray(), t) }
        }
        if (canvas == null) return
        while (true) {
            pause(15)
        }
    }

    private fun action(code: Int): Int = when (code) {
        Env.UP, '2'.code -> 1
        Env.LEFT, '4'.code -> 2
        Env.RIGHT, '6'.code -> 5
        Env.DOWN, '8'.code -> 6
        Env.ENTER, ' '.code, '5'.code -> 8
        else -> 0
    }

    private companion object {
        val NAMESPACES = setOf("Serial", "Math", "System", "Thread", "Display", "Integer", "Long", "Double", "Float", "String", "Character", "Graphics", "Canvas")

        val CONSTANTS = mapOf(
            "BLACK" to 0, "BLUE" to 1, "GREEN" to 2, "CYAN" to 3, "RED" to 4, "MAGENTA" to 5, "BROWN" to 6, "LIGHTGRAY" to 7,
            "DARKGRAY" to 8, "LIGHTBLUE" to 9, "LIGHTGREEN" to 10, "LIGHTCYAN" to 11, "LIGHTRED" to 12, "PINK" to 13, "YELLOW" to 14, "WHITE" to 15,
            "HIGH" to 1, "LOW" to 0, "INPUT" to 0, "OUTPUT" to 1, "INPUT_PULLUP" to 2, "LED_BUILTIN" to 13,
            "A0" to 14, "A1" to 15, "A2" to 16, "A3" to 17, "A4" to 18, "A5" to 19,
            "DEC" to 10, "HEX" to 16, "OCT" to 8, "BIN" to 2,
            "KEY_UP" to Env.UP, "KEY_DOWN" to Env.DOWN, "KEY_LEFT" to Env.LEFT, "KEY_RIGHT" to Env.RIGHT,
            "KEY_ENTER" to Env.ENTER, "KEY_BACKSPACE" to Env.BACKSPACE, "KEY_ESCAPE" to Env.ESCAPE,
            // Java's Canvas and Graphics.
            "UP" to 1, "DOWN" to 6, "LEFT" to 2, "RIGHT" to 5, "FIRE" to 8,
            "HCENTER" to 1, "VCENTER" to 2, "TOP" to 16, "BOTTOM" to 32, "BASELINE" to 64,
        )
    }
}
