package com.example.datapad.runner

import com.example.datapad.code.Dialect

internal typealias Expr = () -> Any
internal typealias Op = () -> Unit

/** A variable's box. Numbers are Double, strings String. */
internal class Var(val isString: Boolean, val isInteger: Boolean = false) {
    var value: Any = if (isString) "" else 0.0
}

internal class Arr(val isString: Boolean, val isInteger: Boolean, var dims: IntArray, var base: Int) {
    var data: Array<Any> = Array(size(dims, base)) { if (isString) "" else 0.0 }

    fun at(index: IntArray): Int {
        if (index.size != dims.size) throw RunError("BAD SUBSCRIPT")
        var at = 0
        for (i in index.indices) {
            val k = index[i] - base
            val n = dims[i] - base + 1
            if (k < 0 || k >= n) throw RunError("BAD SUBSCRIPT")
            at = at * n + k
        }
        return at
    }

    companion object {
        fun size(dims: IntArray, base: Int): Int {
            var total = 1L
            for (d in dims) {
                val n = (d - base + 1).toLong()
                if (n <= 0) throw RunError("BAD SUBSCRIPT")
                total *= n
                if (total > Machine.MEMORY / 8) throw RunError("OUT OF MEMORY")
            }
            return total.toInt()
        }
    }
}

/** Somewhere a value can be put. */
internal interface Ref {
    val isString: Boolean
    fun get(): Any
    fun set(v: Any)
}

/** A SUB or FUNCTION, or one line DEF FN. */
internal class Routine(val name: String, val isFunction: Boolean) {
    var start = -1

    /** How its locals are made, parameters first. */
    val localKinds = ArrayList<Pair<Boolean, Boolean>>()
    val localArrays = HashMap<String, Int>()
    var params = 0
    val arrayParams = HashMap<Int, String>()
    var result = -1
}

internal class ForFrame(val variable: Ref, val limit: Double, val step: Double, val body: Int, val depth: Int) {
    var name = ""
}

/** Leaves the program: END, or STOP in the source. */
internal class EndProgram : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/** Leaves a SUB or FUNCTION. */
internal class LeaveRoutine : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

internal class Channel(val path: String, val writing: Boolean) {
    var text = ""
    var at = 0
    val out = StringBuilder()
    val eof: Boolean get() = at >= text.length
}

/** The running state of a BASIC program. */
internal class BasicVm(val env: Env, val dialect: Dialect) {
    val machine get() = env.machine

    val code = ArrayList<Op>()
    val lines = ArrayList<Int>()
    var pc = 0
    var line = 0

    val vars = HashMap<String, Var>()
    val arrays = HashMap<String, Arr>()
    val data = ArrayList<Any>()
    var dataAt = 0
    val forStack = ArrayList<ForFrame>()
    val gosubStack = ArrayList<Int>()
    var frame: Array<Var> = emptyArray()
    var localArrays: Array<Arr?> = emptyArray()
    var depth = 0
    val channels = HashMap<Int, Channel>()

    var random = java.util.Random()
    var lastRandom = 0.5

    /** TRUE as the dialect has it. */
    val truth: Double = if (dialect == Dialect.ZX) 1.0 else -1.0

    fun execute(from: Int) {
        pc = from
        while (pc >= 0 && pc < code.size) {
            env.step()
            val at = pc++
            line = lines[at]
            code[at]()
        }
    }

    /** Runs a SUB or FUNCTION to its end. */
    fun call(r: Routine, args: List<Any>, arrays: Map<Int, Arr>): Any {
        if (depth >= MAX_DEPTH) throw RunError("TOO DEEP: CHECK THE RECURSION")
        val locals = Array(r.localKinds.size) { Var(r.localKinds[it].first, r.localKinds[it].second) }
        for ((i, a) in args.withIndex()) if (i !in arrays) assign(locals[i], a)
        val savedFrame = frame
        val savedArrays = localArrays
        val savedPc = pc
        val savedLine = line
        val forDepth = forStack.size
        val gosubDepth = gosubStack.size
        frame = locals
        localArrays = arrayOfNulls(r.localArrays.size)
        for ((param, name) in r.arrayParams) localArrays[r.localArrays.getValue(name)] = arrays[param]
        depth++
        try {
            execute(r.start)
        } catch (_: LeaveRoutine) {
            // Back to the caller.
        } finally {
            depth--
            while (forStack.size > forDepth) forStack.removeAt(forStack.lastIndex)
            while (gosubStack.size > gosubDepth) gosubStack.removeAt(gosubStack.lastIndex)
            for ((i, v) in locals.withIndex()) if (v.isString && i >= 0) machine.reserve(-2L * (v.value as String).length)
        }
        // The parameters as the routine left them, for those passed by reference.
        lastParams = Array(r.params) { locals[it].value }
        val result = if (r.result >= 0) locals[r.result].value else 0.0
        frame = savedFrame
        localArrays = savedArrays
        pc = savedPc
        line = savedLine
        return result
    }

    var lastParams: Array<Any> = emptyArray()

    fun assign(v: Var, value: Any) {
        if (v.isString) {
            val s = value as? String ?: throw RunError("TYPE MISMATCH")
            env.checkString(s)
            machine.reserve(2L * (s.length - (v.value as String).length))
            v.value = s
        } else {
            val d = value as? Double ?: throw RunError("TYPE MISMATCH")
            v.value = if (v.isInteger) Math.rint(d) else d
        }
    }

    fun store(a: Arr, at: Int, value: Any) {
        if (a.isString) {
            val s = value as? String ?: throw RunError("TYPE MISMATCH")
            env.checkString(s)
            machine.reserve(2L * (s.length - (a.data[at] as String).length))
            a.data[at] = s
        } else {
            val d = value as? Double ?: throw RunError("TYPE MISMATCH")
            a.data[at] = if (a.isInteger) Math.rint(d) else d
        }
    }

    fun newArray(isString: Boolean, isInteger: Boolean, dims: IntArray): Arr {
        val base = if (dialect == Dialect.ZX) 1 else 0
        machine.reserve(8L * Arr.size(dims, base))
        return Arr(isString, isInteger, dims, base)
    }

    // ------------------------------------------------------------------ files

    fun channel(n: Int): Channel = channels[n] ?: throw RunError("FILE #$n IS NOT OPEN")

    fun open(n: Int, name: String, mode: Char) {
        if (channels.containsKey(n)) throw RunError("FILE #$n IS ALREADY OPEN")
        if (channels.size >= 16) throw RunError("TOO MANY FILES")
        val ch = Channel(name, mode != 'R')
        io {
            when (mode) {
                'R' -> ch.text = env.decode(env.drive.bytes(name)).replace("\r\n", "\n")
                'W' -> env.drive.put(name, ByteArray(0))
                else -> if (env.drive.info(name) == null) env.drive.put(name, ByteArray(0))
            }
        }
        channels[n] = ch
    }

    fun flush(ch: Channel) {
        if (!ch.writing || ch.out.isEmpty()) return
        io { env.drive.put(ch.path, env.encode(ch.out.toString()), append = true) }
        ch.out.setLength(0)
    }

    fun write(ch: Channel, s: String) {
        if (!ch.writing) throw RunError("FILE IS OPEN FOR READING")
        ch.out.append(s)
        if (ch.out.length > 4096) flush(ch)
    }

    /** The next item of a file or typed line: up to a comma or line end, quotes taken off. */
    fun item(ch: Channel): String {
        if (ch.eof) throw RunError("INPUT PAST END")
        var quoted = false
        val s = StringBuilder()
        while (ch.at < ch.text.length) {
            val c = ch.text[ch.at++]
            if (c == '"') quoted = !quoted
            else if (!quoted && (c == ',' || c == '\n')) break
            else s.append(c)
        }
        return s.toString().trim()
    }

    fun readLine(ch: Channel): String {
        if (ch.eof) throw RunError("INPUT PAST END")
        val end = ch.text.indexOf('\n', ch.at).let { if (it < 0) ch.text.length else it }
        val s = ch.text.substring(ch.at, end)
        ch.at = end + 1
        return s
    }

    fun close(n: Int) {
        val ch = channels.remove(n) ?: return
        flush(ch)
    }

    fun closeAll() {
        for (n in channels.keys.toList()) close(n)
    }

    inline fun io(block: () -> Unit) {
        try {
            block()
        } catch (e: java.io.IOException) {
            throw RunError(e.message ?: "FILE ERROR")
        }
    }

    companion object {
        const val MAX_DEPTH = 600
    }
}
