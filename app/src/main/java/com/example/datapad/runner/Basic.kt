package com.example.datapad.runner

import com.example.datapad.code.Dialect

/**
 * The BASIC interpreter: C64, Microsoft, Turbo and ZX Spectrum dialects on the
 * datapad's own machine (640 by 480, its own memory map). The program is turned
 * into a flat list of steps once, then run. Expressions are in [BasicExpr].
 * Pure, tested.
 */
class Basic(env: Env, dialect: Dialect) {

    private val vm = BasicVm(env, dialect)

    /** Runs [source] from the top. @throws RunError, [Halt] */
    fun run(source: String) {
        val compiler = BasicCompiler(vm)
        try {
            compiler.compile(source)
        } catch (e: RunError) {
            throw RunError("${e.message} IN ${compiler.where()}")
        }
        try {
            vm.execute(0)
            vm.closeAll()
        } catch (_: EndProgram) {
            vm.closeAll()
        } catch (e: RunError) {
            throw RunError("${e.message} IN ${compiler.name(vm.line)}")
        } catch (_: StackOverflowError) {
            throw RunError("TOO DEEP IN ${compiler.name(vm.line)}")
        } finally {
            runCatching { vm.closeAll() }
        }
    }
}

/** Statements. */
internal class BasicCompiler(private val vm: BasicVm) {

    private val dialect = vm.dialect
    private val machine = vm.machine
    private val env = vm.env
    val expr = BasicExpr(vm, this)

    private var tokens: List<Tok> = emptyList()
    private var at = 0
    private var source = 0

    /** The line number written on each source line, if it has one. */
    private val numbers = HashMap<Int, String>()
    private val targets = HashMap<String, Int>()
    private val jumps = ArrayList<Pair<String, (Int) -> Unit>>()
    private val dataStarts = HashMap<String, Int>()

    val routines = HashMap<String, Routine>()
    var routine: Routine? = null
    var locals = HashMap<String, Int>()
    private val shared = HashSet<String>()
    private val constants = HashSet<String>()

    private class Block(val kind: String, val start: Int) {
        /** Jumps waiting to learn where the block ends. */
        val exits = ArrayList<(Int) -> Unit>()
        var next: ((Int) -> Unit)? = null
        var variable: String? = null
        var selector: Var? = null
    }

    private val blocks = ArrayList<Block>()

    fun name(line: Int): String = numbers[line] ?: "LINE ${line + 1}"
    fun where(): String = name(source)

    // ---------------------------------------------------------------- tokens

    fun peek(): Tok = tokens[at]
    fun peek(k: Int): Tok = tokens[minOf(at + k, tokens.size - 1)]
    fun next(): Tok = tokens[at].also { if (at < tokens.size - 1) at++ }
    fun look(text: String): Boolean = peek().let { it.type != Tok.T.STR && it.text == text }

    fun accept(text: String): Boolean {
        if (!look(text)) return false
        next()
        return true
    }

    fun expect(text: String) {
        if (!accept(text)) fail("$text EXPECTED")
    }

    fun word(): String {
        val t = next()
        if (t.type != Tok.T.WORD) fail("NAME EXPECTED, NOT $t")
        return t.text
    }

    fun fail(why: String = "SYNTAX ERROR"): Nothing = throw RunError(why)

    private fun atEnd(): Boolean = peek().type == Tok.T.END || look(":") || look("ELSE")

    // --------------------------------------------------------------- compile

    private fun emit(op: Op): Int {
        vm.code.add(op)
        vm.lines.add(source)
        return vm.code.size - 1
    }

    private val here: Int get() = vm.code.size

    /** A jump whose target is filled in later. */
    private fun jumpLater(condition: Expr? = null, whenTrue: Boolean = false): (Int) -> Unit {
        var target = -1
        if (condition == null) emit { vm.pc = target }
        else emit { if (expr.truth(condition()) == whenTrue) vm.pc = target }
        return { target = it }
    }

    fun compile(text: String) {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val lexed = ArrayList<List<Tok>>()
        for ((i, raw) in lines.withIndex()) {
            source = i
            var t = BasicLexer.lex(raw.trimEnd('\u001a'), dialect)
            if (t[0].type == Tok.T.NUM) {
                numbers[i] = t[0].text
                t = t.drop(1)
            }
            lexed.add(t)
        }
        findRoutines(lexed)
        for ((i, t) in lexed.withIndex()) {
            source = i
            tokens = t
            at = 0
            numbers[i]?.let { label(it) }
            // A label of the DOS dialects, alone before a colon.
            if (dialect != Dialect.ZX && dialect != Dialect.C64 && peek().type == Tok.T.WORD && peek(1).text == ":" &&
                peek().text !in STATEMENTS && peek().text !in routines
            ) {
                label(next().text)
                next()
            }
            statements()
        }
        if (blocks.isNotEmpty()) fail("${blocks.last().kind} IS NEVER CLOSED")
        for ((target, patch) in jumps) {
            val to = targets[target]
            if (to == null) {
                // A jump to a line that is not there goes to the next one that is.
                val n = target.toIntOrNull() ?: fail("NO LABEL $target")
                val next = targets.keys.mapNotNull { it.toIntOrNull() }.filter { it > n }.minOrNull()
                if (dialect != Dialect.ZX || next == null) fail("NO LINE $target")
                patch(targets.getValue(next.toString()))
            } else {
                patch(to)
            }
        }
    }

    private fun label(name: String) {
        targets[name] = here
        dataStarts[name] = vm.data.size
    }

    private fun jumpTo(target: String, patch: (Int) -> Unit) {
        jumps.add(target to patch)
    }

    private fun target(): String {
        val t = next()
        if (t.type == Tok.T.NUM) return t.text
        if (t.type == Tok.T.WORD) return t.text
        fail("LINE NUMBER EXPECTED")
    }

    /** SUBs, FUNCTIONs and DEF FNs are known before anything calls them. */
    private fun findRoutines(lexed: List<List<Tok>>) {
        for (t in lexed) {
            for (i in 0 until t.size - 1) {
                val w = t[i].text
                if (i > 0 && t[i - 1].text != ":") continue
                if (w == "SUB" || w == "FUNCTION") {
                    val name = t[i + 1].text
                    val r = Routine(name, w == "FUNCTION")
                    routines[name] = r
                    // How many it takes, so calls above the SUB can be checked.
                    var k = i + 2
                    if (t[k].text != "(") continue
                    var depth = 1
                    var entry = false
                    while (depth > 0 && t[++k].type != Tok.T.END) {
                        val x = t[k].text
                        if (x == "(") {
                            if (depth == 1) r.arrayParams[r.params] = t[k - 1].text
                            depth++
                        } else if (x == ")") {
                            depth--
                        } else if (x == "," && depth == 1) {
                            r.params++
                        }
                        if (depth > 0) entry = true
                    }
                    if (entry) r.params++
                }
            }
        }
    }

    private fun statements() {
        while (peek().type != Tok.T.END) {
            if (accept(":")) continue
            if (look("ELSE") && blocks.none { it.kind == "IF" || it.kind == "CASE" }) fail("ELSE WITHOUT IF")
            statement()
            if (!atEnd() && !look(":")) fail("SYNTAX ERROR AT ${peek()}")
            if (look("ELSE")) return
        }
    }

    // ------------------------------------------------------------- variables

    private fun kind(name: String): Pair<Boolean, Boolean> =
        name.endsWith("$") to name.endsWith("%")

    private val declared = HashMap<String, Pair<Boolean, Boolean>>()

    /** The variable [name] as a place to read and write. */
    fun scalar(name: String): Ref {
        val key = name
        val r = routine
        if (r != null && key !in shared && key !in constants) {
            val index = locals.getOrPut(key) {
                r.localKinds.add(declared[key] ?: kind(key))
                r.localKinds.size - 1
            }
            val string = r.localKinds[index].first
            return object : Ref {
                override val isString = string
                override fun get() = vm.frame[index].value
                override fun set(v: Any) = vm.assign(vm.frame[index], v)
            }
        }
        val v = vm.vars.getOrPut(key) {
            val k = declared[key] ?: kind(key)
            Var(k.first, k.second)
        }
        return object : Ref {
            override val isString = v.isString
            override fun get() = v.value
            override fun set(value: Any) = vm.assign(v, value)
        }
    }

    /** The array [name], made with ten of each on first use. */
    fun array(name: String, dimensions: Int): () -> Arr {
        val local = routine?.localArrays?.get(name)
        if (local != null) return { vm.localArrays[local] ?: fail("ARRAY $name IS NOT THERE") }
        return {
            vm.arrays.getOrPut(name) {
                val k = declared[name] ?: kind(name)
                vm.newArray(k.first, k.second, IntArray(dimensions) { 10 })
            }
        }
    }

    fun element(name: String, index: List<Expr>): Ref {
        val a = array(name, index.size)
        val string = (declared[name] ?: kind(name)).first
        fun where(arr: Arr) = arr.at(IntArray(index.size) { expr.int(index[it]()) })
        return object : Ref {
            override val isString = string
            override fun get(): Any {
                val arr = a()
                return arr.data[where(arr)]
            }

            override fun set(v: Any) {
                val arr = a()
                vm.store(arr, where(arr), v)
            }
        }
    }

    /** A variable or an array element, read from the tokens. */
    private fun place(): Ref {
        val name = word()
        if (name in constants) fail("$name IS A CONSTANT")
        if (accept("(")) {
            val index = expr.list()
            expect(")")
            return element(name, index)
        }
        return scalar(name)
    }

    // ------------------------------------------------------------ statements

    private fun statement() {
        val t = peek()
        if (t.type == Tok.T.SYM && t.text == "?") {
            next()
            printStatement()
            return
        }
        if (t.type != Tok.T.WORD) fail("SYNTAX ERROR AT $t")
        // A word followed by = is a variable even when it looks like a command.
        if (peek(1).text == "=" && peek(1).type == Tok.T.SYM) {
            assignment()
            return
        }
        when (val w = next().text) {
            "LET" -> assignment()
            "PRINT" -> printStatement()
            "LPRINT" -> printStatement()
            "IF" -> ifStatement()
            "ELSEIF" -> elseIf()
            "ELSE" -> elseStatement()
            "ENDIF" -> endIf()
            "END" -> endStatement()
            "STOP" -> emit { throw EndProgram() }
            "SYSTEM" -> emit { throw EndProgram() }
            "FOR" -> forStatement()
            "NEXT" -> nextStatement()
            "WHILE" -> {
                val start = here
                val condition = expr.expression()
                val b = Block("WHILE", start)
                b.exits.add(jumpLater(condition, whenTrue = false))
                blocks.add(b)
            }
            "WEND" -> {
                val b = close("WHILE")
                emit { vm.pc = b.start }
                b.exits.forEach { it(here) }
            }
            "DO" -> doStatement()
            "LOOP" -> loopStatement()
            "EXIT" -> exitStatement()
            "SELECT" -> selectStatement()
            "CASE" -> caseStatement()
            "GOTO" -> goto()
            "GO" -> when {
                accept("TO") -> goto()
                accept("SUB") -> gosub()
                else -> fail()
            }
            "GOSUB" -> gosub()
            "RETURN" -> emit {
                if (vm.gosubStack.isEmpty()) {
                    if (vm.depth > 0) throw LeaveRoutine()
                    fail("RETURN WITHOUT GOSUB")
                }
                vm.pc = vm.gosubStack.removeAt(vm.gosubStack.lastIndex)
            }
            "ON" -> onStatement()
            "SUB", "FUNCTION" -> routineStart(w == "FUNCTION")
            "DECLARE" -> skipRest()
            "CALL" -> {
                val name = word()
                val r = routines[name] ?: fail("NO SUB $name")
                callStatement(r, bracketed = true)
            }
            "DEF" -> defStatement()
            "DIM", "REDIM" -> dimStatement(w == "REDIM")
            "SHARED" -> {
                do {
                    val name = word()
                    if (accept("(")) expect(")")
                    skipAs(name)
                    if (shared.add(name) && routine != null) localShared.add(name)
                } while (accept(","))
            }
            "STATIC" -> fail("STATIC IS NOT SUPPORTED")
            "CONST" -> {
                do {
                    val name = word()
                    expect("=")
                    val value = expr.expression()
                    declared[name] = (name.endsWith("$") || expr.looksString()) to false
                    val r = scalar(name)
                    constants.add(name)
                    emit { r.set(value()) }
                } while (accept(","))
            }
            "DEFINT", "DEFLNG", "DEFSNG", "DEFDBL", "DEFSTR", "OPTION", "CLEAR$", "WIDTH", "VIEW", "WINDOW",
            "BRIGHT", "FLASH", "OVER", "INVERSE", "BORDER", "NEW" -> skipRest()
            "BEEP" -> beepStatement()
            "SOUND" -> {
                // Hertz and clock ticks, 18.2 to the second, as Microsoft has it.
                val hz = expr.expression()
                expect(",")
                val ticks = expr.expression()
                emit { env.tone(expr.num(hz()), (expr.num(ticks()) * 1000 / 18.2).toInt()) }
            }
            "TONE" -> {
                val hz = expr.expression()
                expect(",")
                val ms = expr.expression()
                val wave = if (accept(",")) expr.expression() else null
                emit { env.tone(expr.num(hz()), expr.int(ms()), wave?.let { expr.text(it()).lowercase() } ?: "square") }
            }
            "PLAY" -> {
                val tune = expr.expression()
                emit { env.play(expr.text(tune())) }
            }
            "PALETTE" -> {
                if (atEnd()) {
                    emit { machine.resetPalette() }
                } else {
                    val v = expr.list()
                    if (v.size != 4) fail("PALETTE NUMBER, RED, GREEN, BLUE")
                    emit { machine.setPalette(expr.int(v[0]()), expr.int(v[1]()), expr.int(v[2]()), expr.int(v[3]())) }
                }
            }
            "DATA" -> dataStatement()
            "READ" -> {
                do {
                    val r = place()
                    emit {
                        if (vm.dataAt >= vm.data.size) fail("OUT OF DATA")
                        val v = vm.data[vm.dataAt++]
                        r.set(if (r.isString) expr.text(v) else v as? Double ?: Numbers.first(v as String))
                    }
                } while (accept(","))
            }
            "RESTORE" -> {
                if (atEnd()) emit { vm.dataAt = 0 }
                else {
                    val label = target()
                    var to = 0
                    jumps.add(label to { to = dataStarts[label] ?: 0 })
                    emit { vm.dataAt = to }
                }
            }
            "INPUT" -> inputStatement(false)
            "LINE" -> when {
                accept("INPUT") -> inputStatement(true)
                else -> lineStatement()
            }
            "GET" -> getStatement()
            "CLS" -> {
                val c = if (atEnd()) null else expr.expression()
                emit { if (c != null && expr.int(c()) == 0) machine.cls(0) else machine.cls() }
            }
            "LOCATE" -> {
                val r = if (look(",")) null else expr.expression()
                val c = if (accept(",") && !look(",") && !atEnd()) expr.expression() else null
                skipRest()
                emit {
                    machine.locate(
                        if (r == null) machine.row else expr.int(r()) - 1,
                        if (c == null) machine.column else expr.int(c()) - 1,
                    )
                }
            }
            "COLOR" -> {
                val f = if (look(",")) null else expr.expression()
                val b = if (accept(",") && !look(",") && !atEnd()) expr.expression() else null
                skipRest()
                emit {
                    if (f != null) machine.colour = expr.int(f()) and 255
                    if (b != null) machine.background = expr.int(b()) and 255
                }
            }
            "INK" -> {
                val c = expr.expression()
                emit { machine.colour = expr.zxColour(expr.int(c())) }
                accept(";")
            }
            "PAPER" -> {
                val c = expr.expression()
                emit { machine.background = expr.zxColour(expr.int(c())) }
                accept(";")
            }
            "SCREEN" -> screenStatement()
            "SHOWPAGE" -> {
                val p = expr.bracketOptional()
                emit { machine.show(expr.int(p())) }
            }
            "DRAWPAGE" -> {
                val p = expr.bracketOptional()
                emit { machine.draw(expr.int(p())) }
            }
            "PCOPY" -> {
                val from = expr.expression()
                expect(",")
                val to = expr.expression()
                emit {
                    machine.copyPage(expr.int(from()), expr.int(to()))
                }
            }
            "PSET", "PRESET" -> psetStatement(w == "PRESET")
            "PLOT" -> plotStatement()
            "DRAW" -> drawStatement()
            "CIRCLE" -> circleStatement()
            "PAINT" -> paintStatement()
            "POKE" -> {
                val a = expr.expression()
                expect(",")
                val v = expr.expression()
                emit { machine.poke(expr.long(a()), expr.int(v())) }
            }
            "SYS" -> {
                skipRest()
                emit { fail("NO MACHINE CODE HERE") }
            }
            "RANDOMIZE" -> {
                val seed = if (atEnd()) null else expr.expression()
                emit { vm.random = if (seed == null) java.util.Random() else java.util.Random(expr.long(seed())) }
            }
            "SLEEP" -> {
                val s = if (atEnd()) null else expr.expression()
                emit { if (s == null) env.readKey() else env.sleep((expr.num(s()) * 1000).toLong()) }
            }
            "PAUSE" -> {
                // Fiftieths of a second; nothing or 0 waits for a key.
                val n = if (atEnd()) null else expr.expression()
                emit {
                    val v = if (n == null) 0.0 else expr.num(n())
                    if (v <= 0) env.readKey() else env.sleep((v * 20).toLong())
                }
            }
            "DELAY" -> {
                val s = expr.expression()
                emit { env.sleep((expr.num(s()) * 1000).toLong()) }
            }
            "CLR", "CLEAR" -> {
                skipRest()
                emit {
                    for (v in vm.vars.values) v.value = if (v.isString) "" else 0.0
                    vm.arrays.clear()
                    vm.dataAt = 0
                    machine.release()
                }
            }
            "RUN" -> emit {
                for (v in vm.vars.values) v.value = if (v.isString) "" else 0.0
                vm.arrays.clear()
                vm.forStack.clear()
                vm.gosubStack.clear()
                vm.dataAt = 0
                machine.release()
                vm.closeAll()
                vm.pc = 0
            }
            "OPEN" -> openStatement()
            "CLOSE" -> {
                if (atEnd()) emit { vm.closeAll() }
                else do {
                    accept("#")
                    val n = expr.expression()
                    emit { vm.close(expr.int(n())) }
                } while (accept(","))
            }
            "WRITE" -> writeStatement()
            "KILL", "DELETE" -> {
                val name = expr.expression()
                emit { vm.io { env.drive.delete(expr.text(name())) } }
            }
            "MKDIR" -> {
                val name = expr.expression()
                emit { vm.io { env.drive.mkdir(expr.text(name())) } }
            }
            "NAME" -> {
                val from = expr.expression()
                expect("AS")
                val to = expr.expression()
                emit { vm.io { env.drive.rename(expr.text(from()), expr.text(to()), false) } }
            }
            "SWAP" -> {
                val a = place()
                expect(",")
                val b = place()
                emit {
                    val x = a.get()
                    a.set(b.get())
                    b.set(x)
                }
            }
            "SENDMESSAGE", "LISTENMESSAGE", "GETAREAS" -> {
                // Commands as well as functions: brackets are optional here.
                at--
                val bare = peek(1).text != "("
                val call = if (bare) expr.command(word()) else expr.expression()
                emit { call() }
            }
            else -> {
                val r = routines[w]
                if (r != null) {
                    callStatement(r, bracketed = false)
                    return
                }
                at--
                assignment()
            }
        }
    }

    private fun beepStatement() {
        if (atEnd()) {
            emit { env.tone(800.0, 150) }
            return
        }
        // The Spectrum's: seconds, then semitones above middle C.
        val seconds = expr.expression()
        expect(",")
        val pitch = expr.expression()
        emit { env.tone(261.63 * Math.pow(2.0, expr.num(pitch()) / 12.0), (expr.num(seconds()) * 1000).toInt()) }
    }

    private fun skipRest() {
        while (!atEnd()) next()
    }

    private fun assignment() {
        val name = peek().text
        // ZX writes into part of a string: LET a$(2 TO 3)="XY".
        val r = place()
        if (!accept("=")) fail("SYNTAX ERROR AT $name")
        val value = expr.expression()
        emit {
            val v = value()
            r.set(v)
        }
    }

    // ------------------------------------------------------------- printing

    private fun printStatement() {
        var channel: Expr? = null
        if (accept("#")) {
            channel = expr.expression()
            if (!accept(",")) accept(";")
        }
        val items = ArrayList<(StringBuilderOut) -> Unit>()
        var newline = true
        while (!atEnd()) {
            newline = true
            when {
                accept(";") -> newline = false
                accept("'") -> items.add { it.text("\n") }
                accept(",") -> {
                    newline = false
                    items.add { it.zone() }
                }
                look("TAB") && peek(1).text == "(" -> {
                    next()
                    expect("(")
                    val c = expr.expression()
                    expect(")")
                    val base = if (dialect == Dialect.MS || dialect == Dialect.TB) 1 else 0
                    items.add { out -> out.tab(expr.int(c()) - base) }
                }
                dialect == Dialect.ZX && look("TAB") -> {
                    next()
                    val c = expr.expression()
                    items.add { out -> out.tab(expr.int(c())) }
                }
                look("SPC") && peek(1).text == "(" -> {
                    next()
                    expect("(")
                    val c = expr.expression()
                    expect(")")
                    items.add { out -> out.text(" ".repeat(expr.int(c()).coerceIn(0, 1000))) }
                }
                accept("AT") -> {
                    val r = expr.expression()
                    expect(",")
                    val c = expr.expression()
                    accept(";")
                    newline = false
                    items.add { machine.locate(expr.int(r()), expr.int(c())) }
                }
                accept("INK") -> {
                    val c = expr.expression()
                    items.add { machine.colour = expr.zxColour(expr.int(c())) }
                }
                accept("PAPER") -> {
                    val c = expr.expression()
                    items.add { machine.background = expr.zxColour(expr.int(c())) }
                }
                accept("USING") -> {
                    val format = expr.expression()
                    if (!accept(";")) expect(",")
                    val values = expr.list()
                    items.add { out -> out.text(expr.using(expr.text(format()), values.map { it() })) }
                }
                else -> {
                    val e = expr.expression()
                    items.add { out -> out.value(e()) }
                }
            }
        }
        val end = newline
        val ch = channel
        emit {
            val colour = machine.colour
            val back = machine.background
            val out = StringBuilderOut(ch?.let { vm.channel(expr.int(it())) })
            for (item in items) item(out)
            if (end) out.text("\n")
            // Colours set inside a PRINT last for that PRINT.
            machine.colour = colour
            machine.background = back
        }
    }

    /** Where PRINT's items go: the screen or a file. */
    inner class StringBuilderOut(private val channel: Channel?) {
        private var written = 0

        fun text(s: String) {
            written += s.length
            if (channel != null) vm.write(channel, s) else machine.print(s)
        }

        fun value(v: Any) {
            if (v is String) {
                // Commodore's cursor codes, the ones that matter.
                if (channel == null && dialect == Dialect.C64) {
                    for (c in v) when (c.code) {
                        147 -> machine.cls()
                        19 -> machine.locate(0, 0)
                        13 -> machine.print("\n")
                        else -> machine.print(c.toString())
                    }
                } else {
                    text(v)
                }
            } else {
                val n = v as Double
                val s = Numbers.show(n)
                text(if (dialect == Dialect.ZX) s else if (n >= 0) " $s " else "$s ")
            }
        }

        private val column: Int get() = if (channel != null) written else machine.column

        fun tab(to: Int) {
            val c = to.coerceIn(0, Machine.COLUMNS - 1)
            if (column > c) text("\n")
            if (c > column) text(" ".repeat(c - column))
        }

        fun zone() {
            val width = when (dialect) { Dialect.C64 -> 10; Dialect.ZX -> 16; else -> 14 }
            val to = (column / width + 1) * width
            if (channel == null && to >= Machine.COLUMNS) text("\n")
            else text(" ".repeat(maxOf(1, to - column)))
        }
    }

    private fun writeStatement() {
        var channel: Expr? = null
        if (accept("#")) {
            channel = expr.expression()
            expect(",")
        }
        val values = if (atEnd()) emptyList() else expr.list()
        val ch = channel
        emit {
            val s = values.joinToString(",") { v ->
                val x = v()
                if (x is String) "\"$x\"" else Numbers.show(x as Double)
            } + "\n"
            if (ch != null) vm.write(vm.channel(expr.int(ch())), s) else machine.print(s)
        }
    }

    // ------------------------------------------------------------ branching

    private fun ifStatement() {
        val condition = expr.expression()
        var jumped = false
        if (!accept("THEN")) {
            if (look("GOTO") || look("GO")) jumped = true else fail("THEN EXPECTED")
        }
        if (!jumped && peek().type == Tok.T.END) {
            val b = Block("IF", here)
            b.next = jumpLater(condition, whenTrue = false)
            blocks.add(b)
            return
        }
        val skip = jumpLater(condition, whenTrue = false)
        branch()
        if (look("ELSE")) {
            next()
            val over = jumpLater()
            skip(here)
            branch()
            over(here)
        } else {
            // On a false condition the whole rest of the line is passed over.
            skip(here)
        }
    }

    /** The statements of a one line IF, up to ELSE or the end of the line. */
    private fun branch() {
        if (peek().type == Tok.T.NUM) {
            val to = target()
            jumpTo(to, jumpLater())
        }
        while (peek().type != Tok.T.END && !look("ELSE")) {
            if (accept(":")) continue
            statement()
        }
    }

    private fun elseIf() {
        val b = blocks.lastOrNull()?.takeIf { it.kind == "IF" } ?: fail("ELSEIF WITHOUT IF")
        b.exits.add(jumpLater())
        b.next?.invoke(here)
        val condition = expr.expression()
        expect("THEN")
        b.next = jumpLater(condition, whenTrue = false)
    }

    private fun elseStatement() {
        val b = blocks.lastOrNull() ?: fail("ELSE WITHOUT IF")
        if (b.kind != "IF") fail("ELSE WITHOUT IF")
        b.exits.add(jumpLater())
        b.next?.invoke(here)
        b.next = null
    }

    private fun endIf() {
        val b = close("IF")
        b.next?.invoke(here)
        b.exits.forEach { it(here) }
    }

    private fun close(kind: String): Block {
        val b = blocks.lastOrNull()
        if (b == null || b.kind != kind) fail("NOTHING TO CLOSE: NO $kind IS OPEN")
        blocks.removeAt(blocks.lastIndex)
        return b
    }

    private fun endStatement() {
        when {
            accept("IF") -> endIf()
            accept("SUB") || accept("FUNCTION") -> {
                if (routine == null) fail("NOT IN A SUB")
                val b = close("SUB")
                emit { throw LeaveRoutine() }
                b.exits.forEach { it(here) }
                routine = null
                locals = HashMap()
                shared.removeAll(localShared)
                localShared.clear()
            }
            accept("SELECT") -> {
                val b = close("CASE")
                b.next?.invoke(here)
                b.exits.forEach { it(here) }
            }
            else -> emit { throw EndProgram() }
        }
    }

    private val localShared = HashSet<String>()

    private fun goto() {
        val to = target()
        jumpTo(to, jumpLater())
    }

    private fun gosub() {
        val to = target()
        var address = -1
        jumpTo(to) { address = it }
        emit {
            if (vm.gosubStack.size > 10_000) fail("TOO MANY GOSUBS")
            vm.gosubStack.add(vm.pc)
            vm.pc = address
        }
    }

    private fun onStatement() {
        val which = expr.expression()
        val sub = when {
            accept("GOTO") -> false
            accept("GOSUB") -> true
            accept("GO") -> if (accept("SUB")) true else { expect("TO"); false }
            else -> fail("GOTO OR GOSUB EXPECTED")
        }
        val names = ArrayList<String>()
        do names.add(target()) while (accept(","))
        val addresses = IntArray(names.size) { -1 }
        for ((i, n) in names.withIndex()) jumpTo(n) { addresses[i] = it }
        emit {
            val k = expr.int(which()) - 1
            if (k in addresses.indices) {
                if (sub) vm.gosubStack.add(vm.pc)
                vm.pc = addresses[k]
            }
        }
    }

    // ----------------------------------------------------------------- loops

    private fun forStatement() {
        val name = word()
        val variable = scalar(name)
        expect("=")
        val from = expr.expression()
        expect("TO")
        val to = expr.expression()
        val step = if (accept("STEP")) expr.expression() else null
        var after = -1
        val skips = dialect != Dialect.C64
        emit {
            val a = expr.num(from())
            val limit = expr.num(to())
            val s = if (step == null) 1.0 else expr.num(step())
            variable.set(a)
            // Starting the same loop again drops the old one and those inside it.
            val old = vm.forStack.indexOfLast { it.depth == vm.depth && it.body == vm.pc }
            if (old >= 0) while (vm.forStack.size > old) vm.forStack.removeAt(vm.forStack.lastIndex)
            if (skips && after >= 0 && (if (s >= 0) a > limit else a < limit)) {
                vm.pc = after
            } else {
                if (vm.forStack.size > 1000) fail("TOO MANY FOR LOOPS")
                vm.forStack.add(ForFrame(variable, limit, s, vm.pc, vm.depth).also { it.name = name })
            }
        }
        val b = Block("FOR", here)
        b.variable = name
        b.next = { after = it }
        forBlocks.add(b)
    }

    private val forBlocks = ArrayList<Block>()

    private fun nextStatement() {
        val names = ArrayList<String?>()
        if (atEnd()) names.add(null)
        else do names.add(word()) while (accept(","))
        for (name in names) {
            emit { step(name) }
            val i = forBlocks.indexOfLast { name == null || it.variable == name }
            if (i >= 0) {
                forBlocks[i].next?.invoke(here)
                forBlocks.removeAt(i)
            }
        }
    }

    private fun step(name: String?) {
        var i = vm.forStack.size - 1
        while (i >= 0 && vm.forStack[i].depth == vm.depth && name != null && vm.forStack[i].name != name) i--
        if (i < 0 || vm.forStack[i].depth != vm.depth) fail("NEXT WITHOUT FOR")
        while (vm.forStack.size > i + 1) vm.forStack.removeAt(vm.forStack.lastIndex)
        val f = vm.forStack[i]
        val v = expr.num(f.variable.get()) + f.step
        f.variable.set(v)
        if (if (f.step >= 0) v <= f.limit else v >= f.limit) vm.pc = f.body
        else vm.forStack.removeAt(vm.forStack.lastIndex)
    }

    private fun doStatement() {
        val start = here
        val b = Block("DO", start)
        if (accept("WHILE")) b.exits.add(jumpLater(expr.expression(), whenTrue = false))
        else if (accept("UNTIL")) b.exits.add(jumpLater(expr.expression(), whenTrue = true))
        blocks.add(b)
    }

    private fun loopStatement() {
        val b = close("DO")
        when {
            accept("WHILE") -> {
                val c = expr.expression()
                emit { if (expr.truth(c())) vm.pc = b.start }
            }
            accept("UNTIL") -> {
                val c = expr.expression()
                emit { if (!expr.truth(c())) vm.pc = b.start }
            }
            else -> emit { vm.pc = b.start }
        }
        b.exits.forEach { it(here) }
    }

    private fun exitStatement() {
        when {
            accept("FOR") -> {
                val f = forBlocks.lastOrNull() ?: fail("EXIT FOR OUTSIDE A FOR")
                val name = f.variable
                var target = -1
                val before = f.next
                f.next = { before?.invoke(it); target = it }
                emit {
                    val i = vm.forStack.indexOfLast { it.name == name && it.depth == vm.depth }
                    if (i >= 0) while (vm.forStack.size > i) vm.forStack.removeAt(vm.forStack.lastIndex)
                    vm.pc = target
                }
            }
            accept("DO") || accept("LOOP") -> {
                val b = blocks.lastOrNull { it.kind == "DO" } ?: fail("EXIT DO OUTSIDE A DO")
                b.exits.add(jumpLater())
            }
            accept("WHILE") -> {
                val b = blocks.lastOrNull { it.kind == "WHILE" } ?: fail("EXIT WHILE OUTSIDE A WHILE")
                b.exits.add(jumpLater())
            }
            accept("SUB") || accept("FUNCTION") -> emit { throw LeaveRoutine() }
            else -> fail()
        }
    }

    private fun selectStatement() {
        expect("CASE")
        val value = expr.expression()
        val b = Block("CASE", here)
        val holder = scalar(if (expr.looksString()) " SELECT${here}$" else " SELECT$here")
        emit { holder.set(value()) }
        b.variable = " SELECT${b.start}" + if (holder.isString) "$" else ""
        blocks.add(b)
    }

    private fun caseStatement() {
        val b = blocks.lastOrNull()?.takeIf { it.kind == "CASE" } ?: fail("CASE WITHOUT SELECT")
        if (b.next != null) b.exits.add(jumpLater())
        b.next?.invoke(here)
        if (accept("ELSE")) {
            b.next = {}
            return
        }
        val held = scalar(b.variable!!)
        val tests = ArrayList<() -> Boolean>()
        do {
            if (accept("IS")) {
                val op = next().text
                val to = expr.expression()
                tests.add { expr.compare(op, held.get(), to()) }
            } else {
                val a = expr.expression()
                if (accept("TO")) {
                    val z = expr.expression()
                    tests.add { expr.compare(">=", held.get(), a()) && expr.compare("<=", held.get(), z()) }
                } else {
                    tests.add { expr.compare("=", held.get(), a()) }
                }
            }
        } while (accept(","))
        b.next = jumpLater({ if (tests.any { it() }) -1.0 else 0.0 }, whenTrue = false)
    }

    // ------------------------------------------------------------- routines

    private fun routineStart(isFunction: Boolean) {
        if (routine != null) fail("A SUB INSIDE A SUB")
        val name = word()
        val r = routines.getValue(name)
        val b = Block("SUB", here)
        b.exits.add(jumpLater())
        routine = r
        locals = HashMap()
        if (accept("(")) {
            while (!accept(")")) {
                val p = word()
                val isArray = accept("(")
                if (isArray) expect(")")
                skipAs(p)
                val index = r.localKinds.size
                r.localKinds.add(declared[p] ?: kind(p))
                if (isArray) {
                    r.arrayParams[index] = p
                    r.localArrays[p] = r.localArrays.size
                } else {
                    locals[p] = index
                }
                accept(",")
            }
        }
        check(r.params == r.localKinds.size)
        skipRest()
        if (isFunction) {
            r.result = r.localKinds.size
            r.localKinds.add(declared[name] ?: kind(name))
            locals[name] = r.result
        }
        r.start = here
        blocks.add(b)
        localShared.clear()
    }

    private fun callStatement(r: Routine, bracketed: Boolean) {
        val brackets = bracketed && accept("(")
        val call = expr.callArguments(r) { if (brackets) look(")") else atEnd() }
        if (brackets) expect(")")
        emit { call() }
    }

    private fun defStatement() {
        var name = word()
        if (name == "FN") name = "FN" + word()
        if (name == "SEG") {
            skipRest()
            return
        }
        if (!name.startsWith("FN")) fail("DEF FN EXPECTED")
        val r = Routine(name, true)
        routines[name] = r
        val params = ArrayList<String>()
        if (accept("(")) {
            while (!accept(")")) {
                params.add(word())
                accept(",")
            }
        }
        expect("=")
        val over = jumpLater()
        val outer = routine
        val outerLocals = locals
        routine = r
        locals = HashMap()
        for (p in params) {
            locals[p] = r.localKinds.size
            r.localKinds.add(kind(p))
        }
        r.params = params.size
        r.result = r.localKinds.size
        r.localKinds.add(kind(name))
        // What a one line function reads that is not its parameter is the program's own.
        val outside = HashSet<String>()
        var depth = at
        while (tokens[depth].type != Tok.T.END && tokens[depth].text != ":") {
            val t = tokens[depth]
            if (t.type == Tok.T.WORD && t.text !in params && tokens[depth + 1].text != "(") outside.add(t.text)
            depth++
        }
        val added = outside.filter { shared.add(it) }
        val value = expr.expression()
        shared.removeAll(added.toSet())
        val result = r.result
        r.start = here
        emit { vm.assign(vm.frame[result], value()) }
        emit { throw LeaveRoutine() }
        routine = outer
        locals = outerLocals
        over(here)
    }

    private fun skipAs(name: String) {
        if (!accept("AS")) return
        val type = word()
        if (accept("*") && peek().type == Tok.T.NUM) next()
        declared[name] = when (type) {
            "STRING" -> true to false
            "INTEGER", "LONG", "BYTE", "WORD" -> false to true
            "SINGLE", "DOUBLE" -> false to false
            else -> fail("NO SUCH TYPE $type")
        }
    }

    private fun dimStatement(again: Boolean) {
        val sharedAll = accept("SHARED")
        do {
            val name = word()
            if (!accept("(")) {
                skipAs(name)
                if (sharedAll) shared.add(name)
                scalar(name)
                continue
            }
            val dims = expr.list()
            expect(")")
            skipAs(name)
            if (sharedAll) shared.add(name)
            val r = routine
            if (r != null && name !in shared) {
                val slot = r.localArrays.getOrPut(name) { r.localArrays.size }
                val k = declared[name] ?: kind(name)
                emit { vm.localArrays[slot] = vm.newArray(k.first, k.second, IntArray(dims.size) { expr.int(dims[it]()) }) }
            } else {
                emit {
                    val k = declared[name] ?: kind(name)
                    val old = vm.arrays[name]
                    if (old != null && !again && dialect != Dialect.ZX) fail("ARRAY $name IS ALREADY DIMENSIONED")
                    if (old != null) vm.machine.reserve(-8L * old.data.size)
                    val d = IntArray(dims.size) { expr.int(dims[it]()) }
                    vm.arrays[name] = vm.newArray(k.first, k.second, d)
                }
            }
        } while (accept(","))
    }

    private fun dataStatement() {
        while (true) {
            val t = peek()
            if (t.type == Tok.T.STR) {
                next()
                vm.data.add(t.text)
            } else if (t.type == Tok.T.NUM) {
                next()
                vm.data.add(t.number)
            } else if (t.text == "-" && peek(1).type == Tok.T.NUM) {
                next()
                vm.data.add(-next().number)
            } else {
                // Unquoted words.
                val s = StringBuilder()
                while (!atEnd() && !look(",")) s.append(next().text).append(' ')
                vm.data.add(s.toString().trim())
            }
            if (!accept(",")) break
        }
    }

    // ----------------------------------------------------------------- input

    private fun inputStatement(wholeLine: Boolean) {
        if (accept("#")) {
            val n = expr.expression()
            expect(",")
            val refs = ArrayList<Ref>()
            do refs.add(place()) while (accept(","))
            emit {
                val ch = vm.channel(expr.int(n()))
                for (r in refs) {
                    val s = if (wholeLine) vm.readLine(ch) else vm.item(ch)
                    r.set(if (r.isString) s else Numbers.first(s))
                }
            }
            return
        }
        accept(";")
        var prompt: Expr? = null
        var mark = !wholeLine && dialect != Dialect.ZX
        if (peek().type == Tok.T.STR) {
            val s = next().text
            prompt = { s }
            if (accept(",")) mark = false else accept(";")
        }
        val refs = ArrayList<Ref>()
        do refs.add(place()) while (accept(",") || accept(";"))
        val p = prompt
        val question = mark
        emit {
            if (p != null) machine.print(expr.text(p()))
            var ask = if (question) "? " else ""
            var i = 0
            while (i < refs.size) {
                machine.print(ask)
                val line = env.readLine()
                if (wholeLine) {
                    refs[i++].set(line)
                    continue
                }
                val parts = if (refs.size == 1 && refs[0].isString && !line.startsWith("\"")) listOf(line) else line.split(',')
                for (part in parts) {
                    if (i >= refs.size) break
                    val s = part.trim().removeSurrounding("\"")
                    val r = refs[i]
                    if (r.isString) r.set(s)
                    else {
                        val v = s.toDoubleOrNull()
                        if (v == null && s.isNotEmpty()) {
                            machine.print("?REDO FROM START\n")
                            i = 0
                            break
                        }
                        r.set(v ?: 0.0)
                    }
                    i++
                }
                ask = "?? "
            }
        }
    }

    private fun getStatement() {
        if (accept("#")) {
            val n = expr.expression()
            expect(",")
            val r = place()
            emit {
                val ch = vm.channel(expr.int(n()))
                r.set(if (ch.eof) "" else ch.text[ch.at++].toString())
            }
            return
        }
        val r = place()
        emit {
            val key = env.key()
            r.set(if (r.isString) key?.toString() ?: "" else Numbers.first(key?.toString() ?: ""))
        }
    }

    private fun openStatement() {
        val first = expr.expression()
        if (accept("FOR")) {
            val mode = when (word()) {
                "INPUT" -> 'R'
                "OUTPUT" -> 'W'
                "APPEND" -> 'A'
                else -> fail("INPUT, OUTPUT OR APPEND EXPECTED")
            }
            expect("AS")
            accept("#")
            val n = expr.expression()
            emit { vm.open(expr.int(n()), expr.text(first()), mode) }
            return
        }
        expect(",")
        if (dialect == Dialect.C64) {
            // OPEN 1,8,2,"NAME,S,W"
            val device = expr.expression()
            val name = if (accept(",")) {
                expr.expression()
                if (accept(",")) expr.expression() else null
            } else null
            emit {
                device()
                if (name != null) {
                    val parts = expr.text(name()).split(',')
                    var file = parts[0].substringAfter(':')
                    if (file.startsWith("@")) file = file.drop(1)
                    val how = parts.drop(1).map { it.trim().uppercase() }
                    vm.open(expr.int(first()), file, if ("W" in how) 'W' else if ("A" in how) 'A' else 'R')
                }
            }
            return
        }
        // OPEN "O",#1,"NAME"
        accept("#")
        val n = expr.expression()
        expect(",")
        val name = expr.expression()
        emit {
            val mode = when (expr.text(first()).uppercase().firstOrNull()) {
                'I' -> 'R'
                'O' -> 'W'
                'A' -> 'A'
                else -> fail("BAD FILE MODE")
            }
            vm.open(expr.int(n()), expr.text(name()), mode)
        }
    }

    // -------------------------------------------------------------- graphics

    /** A "(x,y)" pair, or "STEP (dx,dy)" from the pen. */
    private fun point(): () -> Pair<Int, Int> {
        val relative = accept("STEP")
        expect("(")
        val x = expr.expression()
        expect(",")
        val y = expr.expression()
        expect(")")
        return {
            val dx = if (relative) machine.penX else 0
            val dy = if (relative) machine.penY else 0
            expr.int(x()) + dx to expr.int(y()) + dy
        }
    }

    private fun colourOr(e: Expr?): Int = if (e == null) machine.colour else expr.int(e()) and 255

    private fun optional(): Expr? = if (atEnd() || look(",")) null else expr.expression()

    private fun lineStatement() {
        val from = if (look("-")) null else point()
        expect("-")
        val to = point()
        var colour: Expr? = null
        var shape = ""
        if (accept(",")) {
            colour = optional()
            if (accept(",") && !atEnd()) shape = word()
        }
        val c = colour
        emit {
            val a = from?.invoke() ?: (machine.penX to machine.penY)
            val b = to()
            when (shape) {
                "B" -> machine.box(a.first, a.second, b.first, b.second, colourOr(c), false)
                "BF" -> machine.box(a.first, a.second, b.first, b.second, colourOr(c), true)
                else -> machine.line(a.first, a.second, b.first, b.second, colourOr(c))
            }
        }
    }

    private fun psetStatement(background: Boolean) {
        val p = point()
        val c = if (accept(",")) expr.expression() else null
        emit {
            val (x, y) = p()
            machine.plot(x, y, if (c == null && background) machine.background else colourOr(c))
        }
    }

    /** ZX counts y upwards from the foot of the screen. */
    private fun flip(y: Int) = Machine.HEIGHT - 1 - y

    private fun zxColours() {
        // PLOT INK 2;x,y
        while (look("INK") || look("PAPER") || look("OVER") || look("INVERSE") || look("BRIGHT")) {
            val which = next().text
            val e = expr.expression()
            if (which == "INK") emit { machine.colour = expr.zxColour(expr.int(e())) }
            if (which == "PAPER") emit { machine.background = expr.zxColour(expr.int(e())) }
            accept(";")
        }
    }

    private fun plotStatement() {
        zxColours()
        val x = expr.expression()
        expect(",")
        val y = expr.expression()
        val c = if (accept(",")) expr.expression() else null
        val zx = dialect == Dialect.ZX
        emit {
            val py = expr.int(y())
            machine.plot(expr.int(x()), if (zx) flip(py) else py, colourOr(c))
        }
    }

    private fun drawStatement() {
        zxColours()
        val dx = expr.expression()
        if (!accept(",")) {
            emit { fail("DRAW STRINGS ARE NOT SUPPORTED") }
            return
        }
        val dy = expr.expression()
        val zx = dialect == Dialect.ZX
        emit {
            val x = machine.penX
            val y = machine.penY
            val up = expr.int(dy())
            machine.line(x, y, x + expr.int(dx()), if (zx) y - up else y + up)
        }
    }

    private fun circleStatement() {
        val zx = !look("(")
        val centre: () -> Pair<Int, Int>
        if (zx) {
            zxColours()
            val x = expr.expression()
            expect(",")
            val y = expr.expression()
            centre = {
                val py = expr.int(y())
                expr.int(x()) to if (dialect == Dialect.ZX) flip(py) else py
            }
        } else {
            centre = point()
        }
        expect(",")
        val r = expr.expression()
        var colour: Expr? = null
        var aspect: Expr? = null
        if (accept(",")) {
            colour = optional()
            // Start and end angles of arcs are not drawn.
            if (accept(",")) {
                optional()
                if (accept(",")) {
                    optional()
                    if (accept(",")) aspect = optional()
                }
            }
        }
        val fill = accept(",") && accept("F")
        val c = colour
        val a = aspect
        emit {
            val (x, y) = centre()
            val radius = expr.int(r())
            val ratio = if (a == null) 1.0 else expr.num(a())
            val rx = if (ratio > 1) (radius / ratio).toInt() else radius
            val ry = if (ratio > 1) radius else (radius * ratio).toInt()
            machine.ellipse(x, y, rx, ry, colourOr(c), fill)
        }
    }

    private fun paintStatement() {
        val p = point()
        var colour: Expr? = null
        var border: Expr? = null
        if (accept(",")) {
            colour = optional()
            if (accept(",")) border = optional()
        }
        val c = colour
        val b = border
        emit {
            val (x, y) = p()
            machine.paint(x, y, colourOr(c), b?.let { expr.int(it()) and 255 })
        }
    }

    private fun screenStatement() {
        // SCREEN mode,,drawn page,shown page: the mode is always ours.
        optional()
        var draw: Expr? = null
        var show: Expr? = null
        if (accept(",")) {
            optional()
            if (accept(",")) {
                draw = optional()
                if (accept(",")) show = optional()
            }
        }
        val d = draw
        val s = show
        emit {
            if (d != null) machine.draw(expr.int(d()))
            if (s != null) machine.show(expr.int(s()))
        }
    }

    private companion object {
        val STATEMENTS = setOf(
            "PRINT", "CLS", "END", "STOP", "RETURN", "BEEP", "DO", "LOOP", "WEND", "ELSE", "RANDOMIZE", "CLEAR", "CLOSE", "SLEEP",
        )
    }
}
