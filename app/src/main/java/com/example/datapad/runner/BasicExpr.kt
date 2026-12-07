package com.example.datapad.runner

import com.example.datapad.code.Dialect
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** BASIC's expressions and built-in functions. */
internal class BasicExpr(private val vm: BasicVm, private val compiler: BasicCompiler) {

    private val dialect = vm.dialect
    private val machine = vm.machine
    private val env = vm.env

    private var began: Tok? = null
    private var beganNext: Tok? = null

    // ------------------------------------------------------------- values

    fun num(v: Any): Double = v as? Double ?: throw RunError("TYPE MISMATCH")

    fun text(v: Any): String = v as? String ?: throw RunError("TYPE MISMATCH")

    fun int(v: Any): Int {
        val d = num(v)
        if (d.isNaN() || d < Int.MIN_VALUE || d > Int.MAX_VALUE) throw RunError("OVERFLOW")
        // The old machines cut towards minus infinity; Microsoft's later ones round.
        return if (dialect == Dialect.C64) floor(d).toInt() else Math.rint(d).toInt()
    }

    fun long(v: Any): Long = num(v).toLong()

    fun truth(v: Any): Boolean = if (v is String) v.isNotEmpty() else v as Double != 0.0

    private fun bool(b: Boolean): Double = if (b) vm.truth else 0.0

    /** The Spectrum's eight colours among VGA's. */
    fun zxColour(c: Int): Int = if (c in 0..7) intArrayOf(0, 1, 4, 5, 2, 3, 14, 15)[c] else c and 255

    // ------------------------------------------------------------- grammar

    /** Whether the expression just read is a string. */
    fun looksString(): Boolean {
        val t = began ?: return false
        return t.type == Tok.T.STR || (t.type == Tok.T.WORD && t.text.endsWith("$"))
    }

    fun expression(): Expr {
        val first = compiler.peek()
        val e = or()
        began = first
        return e
    }

    fun list(): List<Expr> {
        val out = ArrayList<Expr>()
        do out.add(expression()) while (compiler.accept(","))
        return out
    }

    fun bracketOptional(): Expr = expression()

    private fun or(): Expr {
        var left = and()
        while (true) {
            val a = left
            left = when {
                compiler.accept("OR") -> and().let { b -> { (long(a()) or long(b())).toDouble().let { v -> if (dialect == Dialect.ZX) bool(v != 0.0) else v } } }
                compiler.accept("XOR") -> and().let { b -> { (long(a()) xor long(b())).toDouble() } }
                else -> return a
            }
        }
    }

    private fun and(): Expr {
        var left = not()
        while (compiler.accept("AND")) {
            val a = left
            val b = not()
            left = if (dialect == Dialect.ZX) {
                { if (truth(b())) a() else if (a() is String) "" else 0.0 }
            } else {
                { (long(a()) and long(b())).toDouble() }
            }
        }
        return left
    }

    private fun not(): Expr {
        if (compiler.accept("NOT")) {
            val e = not()
            return if (dialect == Dialect.ZX) { { bool(!truth(e())) } } else { { long(e()).inv().toDouble() } }
        }
        return comparison()
    }

    fun compare(op: String, x: Any, y: Any): Boolean {
        val c = if (x is String) x.compareTo(text(y)) else num(x).compareTo(num(y))
        return when (op) {
            "=" -> c == 0
            "<>" -> c != 0
            "<" -> c < 0
            ">" -> c > 0
            "<=" -> c <= 0
            ">=" -> c >= 0
            else -> throw RunError("SYNTAX ERROR")
        }
    }

    private fun comparison(): Expr {
        var left = sum()
        while (compiler.peek().type == Tok.T.SYM && compiler.peek().text in COMPARISONS) {
            val op = compiler.next().text
            val a = left
            val b = sum()
            left = { bool(compare(op, a(), b())) }
        }
        return left
    }

    private fun sum(): Expr {
        var left = modulo()
        while (true) {
            val a = left
            left = when {
                compiler.accept("+") -> modulo().let { b ->
                    {
                        val x = a()
                        val y = b()
                        if (x is String) env.checkString(x + text(y)) else num(x) + num(y)
                    }
                }
                compiler.accept("-") -> modulo().let { b -> { num(a()) - num(b()) } }
                else -> return a
            }
        }
    }

    private fun modulo(): Expr {
        var left = intDivision()
        while (compiler.accept("MOD")) {
            val a = left
            val b = intDivision()
            left = {
                val d = long(b())
                if (d == 0L) throw RunError("DIVISION BY ZERO")
                (long(a()) % d).toDouble()
            }
        }
        return left
    }

    private fun intDivision(): Expr {
        var left = product()
        while (compiler.accept("\\")) {
            val a = left
            val b = product()
            left = {
                val d = long(b())
                if (d == 0L) throw RunError("DIVISION BY ZERO")
                (long(a()) / d).toDouble()
            }
        }
        return left
    }

    private fun product(): Expr {
        var left = unary()
        while (true) {
            val a = left
            left = when {
                compiler.accept("*") -> unary().let { b -> { num(a()) * num(b()) } }
                compiler.accept("/") -> unary().let { b ->
                    {
                        val d = num(b())
                        if (d == 0.0) throw RunError("DIVISION BY ZERO")
                        num(a()) / d
                    }
                }
                else -> return a
            }
        }
    }

    private fun unary(): Expr {
        if (compiler.accept("-")) {
            val e = unary()
            return { -num(e()) }
        }
        if (compiler.accept("+")) return unary()
        return power()
    }

    private fun power(): Expr {
        var left = primary()
        while (compiler.accept("^")) {
            val a = left
            val b = if (compiler.look("-")) unary() else primary()
            left = { num(a()).pow(num(b())) }
        }
        return left
    }

    private fun primary(): Expr {
        val t = compiler.next()
        return when (t.type) {
            Tok.T.NUM -> {
                val v: Any = t.number
                ({ v })
            }
            Tok.T.STR -> {
                val v: Any = t.text
                ({ v })
            }
            Tok.T.SYM -> {
                if (t.text != "(") compiler.fail("SYNTAX ERROR AT $t")
                val e = expression()
                compiler.expect(")")
                e
            }
            Tok.T.WORD -> named(t.text)
            Tok.T.END -> compiler.fail("SOMETHING IS MISSING")
        }
    }

    private fun named(name: String): Expr {
        var w = name
        if (w == "FN" && compiler.peek().type == Tok.T.WORD) w = "FN" + compiler.next().text
        if (w in RESERVED) compiler.fail("SYNTAX ERROR AT $w")

        val routine = compiler.routines[w]
        if (routine != null && routine.isFunction) {
            // Its own name inside a FUNCTION is the value being built, unless called.
            if (compiler.routine === routine && !compiler.look("(")) {
                val r = compiler.scalar(w)
                return { r.get() }
            }
            val brackets = compiler.accept("(")
            val call = callArguments(routine) { !brackets || compiler.look(")") }
            if (brackets) compiler.expect(")")
            return call
        }
        if (w == "GETAREAS") return getAreas(bracketed = compiler.accept("("))
        NILADIC[w]?.let { f ->
            if (compiler.accept("(")) {
                // RND(1), TIMER(): the argument of RND picks the next, the last or a new seed.
                val arg = if (compiler.look(")")) null else expression()
                compiler.expect(")")
                if (w == "RND" && arg != null) return { rnd(num(arg())) }
            }
            return { f(this) }
        }
        if (w in FUNCTIONS) {
            val args = if (compiler.accept("(")) {
                val a = if (compiler.look(")")) emptyList() else arguments()
                compiler.expect(")")
                a
            } else if (dialect == Dialect.ZX) {
                // The Spectrum needs no brackets: INT x, CHR$ 65.
                listOf(power())
            } else {
                compiler.fail("( EXPECTED AFTER $w")
            }
            return function(w, args)
        }
        if (compiler.accept("(")) {
            // Part of a string: a$(2 TO 4), or on the Spectrum a$(3).
            if (w.endsWith("$")) {
                var from: Expr? = if (compiler.look("TO")) null else expression()
                if (compiler.accept("TO")) {
                    val to = if (compiler.look(")")) null else expression()
                    compiler.expect(")")
                    val whole = compiler.scalar(w)
                    val a = from
                    return {
                        val s = text(whole.get())
                        val i = if (a == null) 1 else int(a())
                        val j = if (to == null) s.length else int(to())
                        if (i > j) "" else if (i < 1 || j > s.length) throw RunError("BAD SUBSCRIPT") else s.substring(i - 1, j)
                    }
                }
                val index = arrayListOf(from!!)
                while (compiler.accept(",")) index.add(expression())
                compiler.expect(")")
                val element = compiler.element(w, index)
                if (dialect == Dialect.ZX && index.size == 1) {
                    val whole = compiler.scalar(w)
                    val one = index[0]
                    return {
                        if (vm.arrays.containsKey(w)) element.get()
                        else {
                            val s = text(whole.get())
                            val i = int(one())
                            if (i < 1 || i > s.length) throw RunError("BAD SUBSCRIPT")
                            s[i - 1].toString()
                        }
                    }
                }
                return { element.get() }
            }
            val index = list()
            compiler.expect(")")
            val element = compiler.element(w, index)
            return { element.get() }
        }
        val r = compiler.scalar(w)
        return { r.get() }
    }

    private fun arguments(): List<Expr> {
        val out = ArrayList<Expr>()
        do {
            compiler.accept("#")
            out.add(expression())
        } while (compiler.accept(","))
        return out
    }

    /** The arguments of a SUB or FUNCTION; [done] says when they end. */
    fun callArguments(r: Routine, done: () -> Boolean): Expr {
        val values = ArrayList<Expr?>()
        val refs = ArrayList<Ref?>()
        val arrays = HashMap<Int, () -> Arr>()
        while (!done()) {
            val i = values.size
            val t = compiler.peek()
            val after = compiler.peek(1).text
            if (i in r.arrayParams) {
                val name = compiler.word()
                if (compiler.accept("(")) compiler.expect(")")
                arrays[i] = compiler.array(name, 1)
                values.add(null)
                refs.add(null)
            } else if (t.type == Tok.T.WORD && (after == "," || after == ")" || after == "" || after == ":") &&
                t.text !in NILADIC && t.text !in compiler.routines && t.text !in FUNCTIONS
            ) {
                // A bare variable goes by reference.
                val ref = compiler.scalar(compiler.next().text)
                values.add({ ref.get() })
                refs.add(ref)
            } else {
                values.add(expression())
                refs.add(null)
            }
            if (!compiler.accept(",")) break
        }
        if (values.size != r.params) compiler.fail("${r.name} TAKES ${r.params}, NOT ${values.size}")
        return {
            val args = values.map { it?.invoke() ?: 0.0 }
            val result = vm.call(r, args, arrays.mapValues { it.value() })
            val after = vm.lastParams
            for ((i, ref) in refs.withIndex()) if (ref != null) ref.set(after[i])
            result
        }
    }

    /** GETAREAS(type$, a$) fills a$(1) onwards and gives how many; without an array, a list. */
    private fun getAreas(bracketed: Boolean): Expr {
        val type = if (compiler.look(")")) null else expression()
        var into: String? = null
        if (compiler.accept(",")) {
            into = compiler.word()
            if (compiler.accept("(")) compiler.expect(")")
            if (!into.endsWith("$")) compiler.fail("GETAREAS NEEDS A STRING ARRAY")
        }
        if (bracketed) compiler.expect(")")
        val name = into
        val array = name?.let { compiler.array(it, 1) }
        return {
            val found = env.world.areas(if (type == null) "" else text(type()))
            if (array == null) {
                found.joinToString(",")
            } else {
                val a = array()
                if (a.dims.size != 1) throw RunError("BAD SUBSCRIPT")
                if (found.size > a.dims[0]) {
                    machine.reserve(8L * (found.size - a.dims[0]))
                    a.dims = intArrayOf(found.size)
                    a.data = Array(Arr.size(a.dims, a.base)) { i -> a.data.getOrNull(i) ?: "" }
                }
                for (i in 1..a.dims[0]) vm.store(a, a.at(intArrayOf(i)), found.getOrElse(i - 1) { "" })
                found.size.toDouble()
            }
        }
    }

    /** SENDMESSAGE a, b, c written as a command. */
    fun command(name: String): Expr {
        if (name == "GETAREAS") return getAreas(bracketed = false)
        return function(name, list())
    }

    // ----------------------------------------------------------- functions

    private fun rnd(x: Double): Double {
        if (x < 0) vm.random = java.util.Random(java.lang.Double.doubleToLongBits(x))
        if (x != 0.0) vm.lastRandom = vm.random.nextDouble()
        return vm.lastRandom
    }

    private fun told(v: Any): String = if (v is String) v else Numbers.show(v as Double)

    private fun function(name: String, args: List<Expr>): Expr {
        val spec = FUNCTIONS[name] ?: compiler.fail("NO FUNCTION $name")
        if (args.size < spec.first || args.size > spec.second) compiler.fail("WRONG NUMBER OF ARGUMENTS FOR $name")
        return { apply(name, Array(args.size) { args[it]() }) }
    }

    private fun apply(name: String, a: Array<Any>): Any {
        fun n(i: Int) = num(a[i])
        fun s(i: Int) = text(a[i])
        fun k(i: Int) = int(a[i])
        fun count(i: Int) = k(i).also { if (it < 0) throw RunError("ILLEGAL QUANTITY") }
        return when (name) {
            "ABS" -> abs(n(0))
            "INT" -> floor(n(0))
            "FIX" -> if (n(0) < 0) -floor(-n(0)) else floor(n(0))
            "CINT", "CLNG" -> Math.rint(n(0))
            "CSNG", "CDBL" -> n(0)
            "SGN" -> Math.signum(n(0))
            "SQR", "SQRT" -> if (n(0) < 0) throw RunError("ILLEGAL QUANTITY") else Math.sqrt(n(0))
            "SIN" -> Math.sin(n(0))
            "COS" -> Math.cos(n(0))
            "TAN" -> Math.tan(n(0))
            "ATN" -> Math.atan(n(0))
            "ASN" -> Math.asin(n(0))
            "ACS" -> Math.acos(n(0))
            "LOG", "LN" -> if (n(0) <= 0) throw RunError("ILLEGAL QUANTITY") else Math.log(n(0))
            "EXP" -> Math.exp(n(0))
            "MIN" -> minOf(n(0), n(1))
            "MAX" -> maxOf(n(0), n(1))
            "LEN" -> s(0).length.toDouble()
            "LEFT$" -> s(0).take(count(1))
            "RIGHT$" -> s(0).takeLast(count(1))
            "MID$" -> {
                val from = k(1)
                if (from < 1) throw RunError("ILLEGAL QUANTITY")
                val rest = s(0).drop(from - 1)
                if (a.size > 2) rest.take(count(2)) else rest
            }
            "INSTR" -> {
                val start = if (a.size == 3) maxOf(1, k(0)) else 1
                val base = a.size - 2
                val hay = s(base)
                val at = if (start > hay.length) -1 else hay.indexOf(s(base + 1), start - 1)
                (at + 1).toDouble()
            }
            "CHR$" -> env.chr(k(0))
            "ASC" -> if (s(0).isEmpty()) throw RunError("ILLEGAL QUANTITY") else env.asc(s(0)[0]).toDouble()
            "CODE" -> if (s(0).isEmpty()) 0.0 else env.asc(s(0)[0]).toDouble()
            "STR$" -> {
                val t = Numbers.show(n(0))
                if (dialect != Dialect.ZX && n(0) >= 0) " $t" else t
            }
            "VAL" -> s(0).trim().let { t -> Regex("^[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?").find(t)?.value?.toDouble() ?: 0.0 }
            "VAL$" -> s(0)
            "UCASE$" -> s(0).uppercase(Locale.ROOT)
            "LCASE$" -> s(0).lowercase(Locale.ROOT)
            "LTRIM$" -> s(0).trimStart()
            "RTRIM$" -> s(0).trimEnd()
            "TRIM$" -> s(0).trim()
            "SPACE$" -> " ".repeat(count(0).coerceAtMost(Env.MAX_STRING))
            "STRING$" -> {
                val c = if (a[1] is String) s(1).take(1) else env.chr(k(1))
                c.repeat(count(0).coerceAtMost(Env.MAX_STRING))
            }
            "HEX$" -> java.lang.Long.toHexString(long(a[0])).uppercase(Locale.ROOT)
            "OCT$" -> java.lang.Long.toOctalString(long(a[0]))
            "BIN$" -> java.lang.Long.toBinaryString(long(a[0]))
            "SENSOR" -> env.world.sensor(s(0).lowercase(Locale.ROOT))
            "RGB" -> machine.nearest(k(0), k(1), k(2)).toDouble()
            "PEEK" -> machine.peek(long(a[0])).toDouble()
            "POINT" -> machine.point(k(0), if (dialect == Dialect.ZX) Machine.HEIGHT - 1 - k(1) else k(1)).toDouble()
            "USR" -> throw RunError("NO MACHINE CODE HERE")
            "FRE" -> (Machine.MEMORY - Machine.VIDEO - machine.held).toDouble()
            "POS" -> (machine.column + if (dialect == Dialect.C64) 0 else 1).toDouble()
            "EOF" -> bool(vm.channel(k(0)).eof)
            "LOF" -> vm.channel(k(0)).text.length.toDouble()
            "EXISTS" -> bool(env.drive.info(s(0)) != null)
            "TAB" -> " ".repeat((k(0) - machine.column).coerceAtLeast(0))
            "SPC" -> " ".repeat(count(0).coerceAtMost(1000))
            "STRTOINT" -> Numbers.first(told(a[0])).toLong().toDouble()
            "STRTOFLOAT" -> Numbers.first(told(a[0]))
            "GETVALUE", "GETVALUE$" -> env.world.value(s(0), s(1))
            "SENDMESSAGE" -> bool(env.world.send(s(0), s(1), told(a[2])))
            "RECEIVEMESSAGE", "RECEIVEMESSAGE$" -> env.world.receive(s(0), s(1))
            "LISTENMESSAGE" -> {
                val from = s(0)
                val until = if (a.size > 1) env.millis() + (n(1) * 1000).toLong() else Long.MAX_VALUE
                while (!env.world.pending(from) && env.millis() < until) env.sleep(20)
                bool(env.world.pending(from))
            }
            else -> throw RunError("NO FUNCTION $name")
        }
    }

    /** PRINT USING, for numbers (###.##) and strings (&). */
    fun using(format: String, values: List<Any>): String {
        val field = Regex("#[#,]*(\\.#*)?|\\.#+|&|!")
        val fields = field.findAll(format).toList()
        if (fields.isEmpty()) return format
        val out = StringBuilder()
        var last = 0
        var i = 0
        for (v in values) {
            val f = fields[i % fields.size]
            if (i > 0 && i % fields.size == 0) {
                out.append(format.substring(last)).append('\n')
                last = 0
            }
            out.append(format, last, f.range.first)
            val spec = f.value
            out.append(
                when (spec) {
                    "&" -> told(v)
                    "!" -> told(v).take(1)
                    else -> {
                        val decimals = if ('.' in spec) spec.length - spec.indexOf('.') - 1 else 0
                        val grouped = ',' in spec
                        String.format(Locale.US, "%${if (grouped) "," else ""}.${decimals}f", num(v)).padStart(spec.length)
                    }
                },
            )
            last = f.range.last + 1
            i++
        }
        val tail = fields.getOrNull(i % fields.size)
        out.append(format, last, if (tail != null && i % fields.size != 0) tail.range.first else format.length)
        return out.toString()
    }

    private companion object {
        val COMPARISONS = setOf("=", "<>", "<", ">", "<=", ">=")

        /** Words that can never be a variable. */
        val RESERVED = setOf("PRINT", "THEN", "ELSE", "TO", "STEP", "NEXT", "GOTO", "GOSUB", "FOR", "IF", "AND", "OR", "REM", "LET", "RETURN")

        private fun now() = Calendar.getInstance()

        /** Functions written without brackets. */
        val NILADIC: Map<String, (BasicExpr) -> Any> = mapOf(
            "RND" to { e -> e.rnd(1.0) },
            "PI" to { _ -> Math.PI },
            "INKEY$" to { e -> e.env.key()?.toString() ?: "" },
            "TIMER" to { _ ->
                val c = now()
                (c.get(Calendar.HOUR_OF_DAY) * 3600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND)) +
                    c.get(Calendar.MILLISECOND) / 1000.0
            },
            "TI" to { e -> (e.env.millis() * 60 / 1000).toDouble() },
            "TI$" to { _ ->
                val c = now()
                String.format(Locale.US, "%02d%02d%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
            },
            "TIME$" to { _ ->
                val c = now()
                String.format(Locale.US, "%02d:%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
            },
            "DATE$" to { _ ->
                val c = now()
                String.format(Locale.US, "%02d-%02d-%04d", c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.YEAR))
            },
            "CSRLIN" to { e -> (e.machine.row + 1).toDouble() },
            "MYAREA" to { e -> e.env.world.myArea },
            "MYAREA$" to { e -> e.env.world.myArea },
            "TOUCHX" to { e -> e.env.touchX.toDouble() },
            "TOUCHY" to { e -> e.env.touchY.toDouble() },
            "TOUCH" to { e -> e.bool(e.env.touched) },
        )

        /** Name to the fewest and most arguments. */
        val FUNCTIONS: Map<String, Pair<Int, Int>> = HashMap<String, Pair<Int, Int>>().apply {
            for (f in listOf(
                "ABS", "INT", "FIX", "CINT", "CLNG", "CSNG", "CDBL", "SGN", "SQR", "SQRT", "SIN", "COS", "TAN", "ATN", "ASN", "ACS",
                "LOG", "LN", "EXP", "LEN", "CHR$", "ASC", "CODE", "STR$", "VAL", "VAL$", "UCASE$", "LCASE$", "LTRIM$", "RTRIM$",
                "TRIM$", "SPACE$", "HEX$", "OCT$", "BIN$", "PEEK", "USR", "FRE", "POS", "EOF", "LOF", "EXISTS", "TAB", "SPC",
                "STRTOINT", "STRTOFLOAT", "SENSOR",
            )) put(f, 1 to 1)
            for (f in listOf("MIN", "MAX", "LEFT$", "RIGHT$", "STRING$", "POINT", "GETVALUE", "GETVALUE$", "RECEIVEMESSAGE", "RECEIVEMESSAGE$")) put(f, 2 to 2)
            put("MID$", 2 to 3)
            put("RGB", 3 to 3)
            put("INSTR", 2 to 3)
            put("SENDMESSAGE", 3 to 3)
            put("LISTENMESSAGE", 1 to 2)
        }
    }
}
