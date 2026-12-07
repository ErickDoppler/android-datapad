package com.example.datapad.runner

import com.example.datapad.code.Dialect

/** A compiled expression: its type, how to read it and, if it is a place, how to write it. */
internal class E(val type: Type, val get: CExpr, val place: Place? = null)

/** Somewhere to put a value. [open] finds it once, so `a[i++] += 1` counts i once. */
internal fun interface Place {
    fun open(f: Frame): Slot
}

internal class Slot private constructor(private val data: Array<Any?>?, private val list: ArrayList<Any?>?, private val at: Int) {
    constructor(data: Array<Any?>, at: Int) : this(data, null, at)
    constructor(list: ArrayList<Any?>, at: Int) : this(null, list, at)

    var value: Any?
        get() = if (data != null) data[at] else list!![at]
        set(v) {
            if (data != null) data[at] = v else list!![at] = v
        }
}

/** Reads the program and turns it into closures; also keeps what is running. */
internal class CCompiler(val env: Env, val dialect: Dialect, private val tokens: List<CTok>) {

    val isJava = dialect == Dialect.JAVA
    private val library = CLibrary(this)

    private var at = 0
    val line: Int get() = tokens[minOf(at, tokens.size - 1)].line

    /** The source line now running, for error messages. */
    var running = 0

    private val globals = CClass("")
    private val classes = LinkedHashMap<String, CClass>()

    private var cls = globals
    private var method: CMethod? = null
    private var scopes = ArrayList<HashMap<String, Pair<Int, Type>>>()
    private var slots = 0
    private var maxSlots = 0

    private val frames = ArrayList<Frame>()
    private var depth = 0

    // ----------------------------------------------------------------- tokens

    private fun peek(k: Int = 0): CTok = tokens[minOf(at + k, tokens.size - 1)]
    private fun next(): CTok = tokens[at].also { if (at < tokens.size - 1) at++ }
    private fun look(s: String, k: Int = 0): Boolean = peek(k).let { it.text == s && (it.type == CTok.T.SYM || it.type == CTok.T.WORD) }

    fun accept(s: String): Boolean {
        if (!look(s)) return false
        next()
        return true
    }

    fun expect(s: String) {
        if (!accept(s)) fail("$s EXPECTED, NOT ${peek()}")
    }

    private fun name(): String {
        val t = next()
        if (t.type != CTok.T.WORD) fail("NAME EXPECTED, NOT $t")
        return t.text
    }

    fun fail(why: String = "SYNTAX ERROR"): Nothing = throw RunError(why)

    // ------------------------------------------------------------------ types

    private fun primitive(w: String): Type? = when (w) {
        "void" -> Type.VOID
        "boolean", "bool" -> Type.BOOL
        "byte", "uint8_t", "int8_t" -> Type.BYTE
        "char" -> Type.CHAR
        "short", "int16_t" -> Type.SHORT
        "int", "word", "uint16_t", "int32_t", "size_t" -> Type.INT
        "long", "uint32_t", "int64_t", "uint64_t" -> Type.LONG
        "float", "double" -> Type.FLOAT
        "String" -> Type.STRING
        else -> null
    }

    private fun isClassName(w: String) = w in classes || w in BUILTIN_CLASSES

    /** Whether a declaration starts here. */
    private fun declarationAhead(): Boolean {
        var k = 0
        if (peek().type != CTok.T.WORD) return false
        if (peek().text in MODIFIERS) return true
        val w = peek().text
        if (primitive(w) == null && !isClassName(w)) return false
        k++
        while (look("[", k) && look("]", k + 1)) k += 2
        while (look("*", k) || look("&", k)) k++
        if (primitive(w) != null && (w == "int" || w == "long" || w == "short" || w == "char")) {
            while (peek(k).text == "int" || peek(k).text == "long") k++
        }
        return peek(k).type == CTok.T.WORD
    }

    private fun skipModifiers(): Boolean {
        var static = false
        while (peek().type == CTok.T.WORD && peek().text in MODIFIERS) {
            // "unsigned" on its own is a type.
            if (peek().text == "unsigned" && peek(1).text !in listOf("int", "long", "char", "short")) break
            if (next().text == "static") static = true
        }
        return static
    }

    private fun type(): Type {
        skipModifiers()
        // "unsigned" alone is an int.
        if (accept("unsigned")) return Type.INT
        val w = name()
        var t = primitive(w) ?: if (isClassName(w)) Type.obj(w) else fail("NO SUCH TYPE $w")
        if (t == Type.LONG) while (look("int") || look("long")) next()
        if (t == Type.SHORT) accept("int")
        // Generics are not kept.
        if (look("<") && t.kind == Type.Kind.OBJECT) fail("GENERICS ARE NOT SUPPORTED")
        while (look("[") && look("]", 1)) {
            next()
            next()
            t = Type.array(t)
        }
        while (accept("*") || accept("&")) if (t != Type.CHAR) fail("POINTERS ARE NOT SUPPORTED")
        return t
    }

    // ------------------------------------------------------------ conversions

    fun wrap(t: Type): (Any?) -> Any? = when (t.kind) {
        Type.Kind.BYTE -> if (isJava) { v -> number(v).toByte().toLong() } else { v -> number(v) and 0xFF }
        Type.Kind.CHAR -> { v -> number(v) and 0xFFFF }
        Type.Kind.SHORT -> { v -> number(v).toShort().toLong() }
        Type.Kind.INT -> { v -> number(v).toInt().toLong() }
        Type.Kind.LONG -> { v -> number(v) }
        Type.Kind.FLOAT -> { v -> real(v) }
        Type.Kind.BOOL -> { v -> truth(v) }
        else -> { v -> v }
    }

    fun number(v: Any?): Long = when (v) {
        is Long -> v
        is Double -> v.toLong()
        is Boolean -> if (v) 1L else 0L
        null -> fail("NULL")
        else -> fail("A NUMBER EXPECTED")
    }

    fun real(v: Any?): Double = when (v) {
        is Double -> v
        is Long -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        else -> fail("A NUMBER EXPECTED")
    }

    fun truth(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is Long -> v != 0L
        is Double -> v != 0.0
        else -> v != null
    }

    /** [v] of type [t] as text, as the language prints it. */
    fun show(v: Any?, t: Type, decimals: Int = -1): String = when {
        v == null -> "null"
        t.kind == Type.Kind.CHAR && v is Long -> v.toInt().toChar().toString()
        v is Double -> when {
            decimals >= 0 -> String.format(java.util.Locale.US, "%.${decimals.coerceAtMost(12)}f", v)
            !isJava -> String.format(java.util.Locale.US, "%.2f", v)
            else -> v.toString()
        }
        v is Boolean -> if (isJava) v.toString() else if (v) "1" else "0"
        v is CArray && v.of == Type.CHAR -> v.data.takeWhile { it != 0L }.joinToString("") { (it as Long).toInt().toChar().toString() }
        else -> v.toString()
    }

    /** [e] converted for a place of type [to]. */
    fun fit(e: E, to: Type): CExpr {
        if (e.type.kind == Type.Kind.VOID) fail("THAT GIVES NO VALUE")
        val get = e.get
        if (to.kind == Type.Kind.STRING) {
            if (e.type == Type.STRING) return get
            val from = e.type
            return { f -> get(f)?.let { v -> show(v, from) } }
        }
        if (to.kind == Type.Kind.ARRAY || to.kind == Type.Kind.OBJECT || to.kind == Type.Kind.ANY) return get
        if (e.type == Type.STRING) fail("A $to EXPECTED, NOT A STRING")
        if (e.type == to) return get
        val w = wrap(to)
        return { f -> w(get(f)) }
    }

    // ------------------------------------------------------------------ memory

    /** Takes memory; when it runs short, only what can still be reached is counted. */
    fun allocate(bytes: Long) {
        val m = env.machine
        if (m.held + bytes <= Machine.MEMORY - Machine.VIDEO) {
            m.reserve(bytes)
            return
        }
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        var total = 0L
        val work = ArrayList<Any?>()
        work.addAll(globals.statics)
        for (c in classes.values) work.addAll(c.statics)
        for (f in frames) {
            work.addAll(f.v)
            work.add(f.self)
        }
        while (work.isNotEmpty()) {
            val v = work.removeAt(work.lastIndex) ?: continue
            if (v !is CArray && v !is CObject && v !is String) continue
            if (seen.put(v, true) != null) continue
            when (v) {
                is String -> total += 2L * v.length
                is CArray -> {
                    total += 8L * v.data.size
                    work.addAll(v.data)
                }
                is CObject -> {
                    total += 16L * v.fields.size + 16
                    work.addAll(v.fields)
                }
            }
        }
        m.release()
        m.reserve(total + bytes)
    }

    fun newArray(of: Type, size: Long): CArray {
        if (size < 0 || size > Machine.MEMORY / 8) fail("OUT OF MEMORY")
        allocate(8 * size)
        return CArray(of, Array(size.toInt()) { blank(of) })
    }

    private var blanks = 0

    /** What a variable holds before it is given anything. A struct of C is there as soon as it is declared. */
    private fun blank(t: Type): Any? {
        if (isJava || t.kind != Type.Kind.OBJECT) return t.zero()
        val c = classes[t.name] ?: return null
        if (blanks >= 8) return null // a struct holding its own kind
        blanks++
        try {
            val o = instance(c)
            c.methods["<init>/0"]?.let { run(it, emptyArray(), o) }
            return o
        } finally {
            blanks--
        }
    }

    // ----------------------------------------------------------------- program

    fun compile() {
        // Class names first, so that they read as types anywhere.
        for (i in 0 until tokens.size - 1) {
            if (tokens[i].text == "class" || tokens[i].text == "struct") {
                val n = tokens[i + 1]
                if (n.type == CTok.T.WORD && n.text !in classes) classes[n.text] = CClass(n.text)
            }
        }
        at = 0
        while (peek().type != CTok.T.END) declaration(globals)
        for (c in classes.values) {
            c.parentName?.let { c.parent = classes[it] }
            var p = c.parent
            var steps = 0
            while (p != null) {
                if (p === c || steps++ > 100) fail("CLASS ${c.name} EXTENDS ITSELF")
                p = p.parentName?.let { classes[it] }
            }
        }
        // Instance fields are numbered from the top of the family down.
        val done = HashSet<CClass>()
        fun number(c: CClass) {
            if (!done.add(c)) return
            var n = c.parent?.let { number(it); it.instanceSize } ?: 0
            for (f in c.fields.values.filter { !it.static }) {
                val moved = CField(f.name, f.type, n++, false)
                moved.start = f.start
                c.fields[f.name] = moved
            }
            c.instanceSize = n
        }
        classes.values.forEach { number(it) }
        // Field values, then bodies, now that every name is known.
        for (d in dimensions) {
            cls = d.owner
            method = null
            openLocals(16)
            val sizes = d.sizes.map { position ->
                if (position == null) null else {
                    at = position
                    fit(expression(), Type.LONG)
                }
            }
            d.owner.fields.getValue(d.field).start = { f -> nested(d.of, sizes.map { it?.let { s -> number(s(f)) } ?: 0 }, 0) }
        }
        for ((owner, field, position) in initialisers) {
            at = position
            cls = owner
            method = null
            openLocals(16)
            val real = owner.fields.getValue(field)
            real.start = if (look("{")) braces(real.type) else fit(assignment(), real.type)
        }
        for (m in methods) {
            at = m.bodyAt
            cls = m.owner
            method = m
            openLocals(0)
            for ((n, t) in m.params) declare(n, t)
            m.body = block()
            m.locals = maxOf(maxSlots, 1)
        }
        at = tokens.size - 1
    }

    private val initialisers = ArrayList<Triple<CClass, String, Int>>()
    private val methods = ArrayList<CMethod>()

    private fun skipBlock(open: String, close: String) {
        expect(open)
        var level = 1
        while (level > 0) {
            val t = next()
            if (t.type == CTok.T.END) fail("$close IS MISSING")
            if (t.type == CTok.T.SYM && t.text == open) level++
            if (t.type == CTok.T.SYM && t.text == close) level--
        }
    }

    /** A class, field or method, in [owner]. */
    private fun declaration(owner: CClass) {
        if (accept(";")) return
        if (accept("import") || accept("package") || accept("using")) {
            while (!accept(";") && peek().type != CTok.T.END) next()
            return
        }
        if (accept("@")) {
            name()
            return
        }
        val static = skipModifiers() || owner === globals
        if (accept("class") || accept("struct") || accept("interface")) {
            val c = classes.getValue(name())
            if (accept("extends") || accept(":")) {
                accept("public")
                var p = name()
                while (accept(".")) p = name()
                c.parentName = p
            }
            if (accept("implements")) do name() while (accept(","))
            expect("{")
            while (!accept("}")) {
                if (peek().type == CTok.T.END) fail("} IS MISSING")
                if (accept("public") && accept(":")) continue
                if (accept("private") && accept(":")) continue
                declaration(c)
            }
            accept(";")
            return
        }
        if (accept("enum")) {
            if (peek().type == CTok.T.WORD) next()
            expect("{")
            var value = 0L
            while (!accept("}")) {
                val n = name()
                if (accept("=")) {
                    val minus = accept("-")
                    value = (next().value as? Long ?: fail("A NUMBER EXPECTED")) * if (minus) -1 else 1
                }
                val v = value++
                val f = CField(n, Type.INT, owner.statics.size, true)
                owner.fields[n] = f
                owner.statics.add(v)
                accept(",")
            }
            accept(";")
            return
        }
        // A constructor.
        if (owner !== globals && look(owner.name) && look("(", 1)) {
            next()
            method(owner, "<init>", Type.VOID, false)
            return
        }
        val type = type()
        var n = name()
        while (accept("::")) n = name()
        if (look("(")) {
            method(owner, n, type, static)
            return
        }
        while (true) {
            var t = type
            // C writes the brackets after the name. The sizes are read later,
            // when the constants they may use are known.
            val dims = ArrayList<Int?>()
            while (look("[")) {
                if (look("]", 1)) {
                    dims.add(null)
                    next()
                    next()
                } else {
                    dims.add(at + 1)
                    skipBlock("[", "]")
                }
            }
            for (d in dims.indices) t = Type.array(t)
            val index = if (static) owner.statics.size else 0
            val field = CField(n, t, index, static)
            if (owner.fields.containsKey(n)) fail("$n IS DECLARED TWICE")
            owner.fields[n] = field
            if (static) owner.statics.add(t.zero())
            if (dims.isNotEmpty() && dims[0] != null) dimensions.add(Sized(owner, n, type, dims))
            if (accept("=")) {
                initialisers.add(Triple(owner, n, at))
                var level = 0
                while (!(level == 0 && (look(",") || look(";")))) {
                    val x = next()
                    if (x.type == CTok.T.END) fail("; IS MISSING")
                    if (x.text == "(" || x.text == "{" || x.text == "[") level++
                    if (x.text == ")" || x.text == "}" || x.text == "]") level--
                }
            }
            if (static) order.add(owner to n)
            if (!accept(",")) break
            n = name()
        }
        expect(";")
    }

    private val order = ArrayList<Pair<CClass, String>>()

    private class Sized(val owner: CClass, val field: String, val of: Type, val sizes: List<Int?>)

    private val dimensions = ArrayList<Sized>()

    private fun nested(type: Type, sizes: List<Long>, from: Int): CArray {
        var of = type
        for (i in from + 1 until sizes.size) of = Type.array(of)
        val a = newArray(of, sizes[from])
        if (from + 1 < sizes.size) for (i in a.data.indices) a.data[i] = nested(type, sizes, from + 1)
        return a
    }

    private fun method(owner: CClass, n: String, result: Type, static: Boolean) {
        val m = CMethod(n, owner, result, static)
        expect("(")
        if (look("void") && look(")", 1)) next()
        while (!accept(")")) {
            var t = type()
            val p = name()
            while (accept("[")) {
                if (!look("]")) next()
                expect("]")
                t = Type.array(t)
            }
            m.params.add(p to t)
            accept(",")
        }
        accept("const")
        if (accept("throws")) do name() while (accept(","))
        if (accept(";")) return // only announced; defined later
        m.bodyAt = at
        skipBlock("{", "}")
        val key = "$n/${m.params.size}"
        if (key in owner.methods) fail("$n IS DEFINED TWICE")
        owner.methods[key] = m
        methods.add(m)
    }

    // ------------------------------------------------------------------ locals

    private fun openLocals(room: Int) {
        scopes = arrayListOf(HashMap())
        slots = 0
        maxSlots = room
    }

    private fun declare(n: String, t: Type): Int {
        if (n in scopes.last()) fail("$n IS DECLARED TWICE")
        val slot = slots++
        maxSlots = maxOf(maxSlots, slots)
        scopes.last()[n] = slot to t
        return slot
    }

    private fun local(n: String): Pair<Int, Type>? {
        for (i in scopes.indices.reversed()) scopes[i][n]?.let { return it }
        return null
    }

    private inline fun <T> scoped(body: () -> T): T {
        scopes.add(HashMap())
        val mark = slots
        try {
            return body()
        } finally {
            scopes.removeAt(scopes.lastIndex)
            slots = mark
        }
    }

    // -------------------------------------------------------------- statements

    private fun block(): CStmt {
        expect("{")
        val list = ArrayList<CStmt>()
        scoped {
            while (!accept("}")) {
                if (peek().type == CTok.T.END) fail("} IS MISSING")
                list.add(statement())
            }
        }
        return sequence(list)
    }

    private fun sequence(list: List<CStmt>): CStmt {
        val steps = list.toTypedArray()
        return { f ->
            var how = NORMAL
            var i = 0
            while (i < steps.size && how == NORMAL) how = steps[i++](f)
            how
        }
    }

    private fun statement(): CStmt {
        val here = line
        val inner = bare()
        return { f ->
            running = here
            inner(f)
        }
    }

    private fun bare(): CStmt {
        if (look("{")) return block()
        if (accept(";")) return { NORMAL }
        if (declarationAhead() && !(look("final") && look("{", 1))) {
            val s = localDeclaration()
            expect(";")
            return s
        }
        if (peek().type == CTok.T.WORD) {
            when (peek().text) {
                "if" -> return ifStatement()
                "while" -> return whileStatement()
                "do" -> return doStatement()
                "for" -> return forStatement()
                "switch" -> return switchStatement()
                "try" -> return tryStatement()
                "break" -> {
                    next()
                    expect(";")
                    return { BREAK }
                }
                "continue" -> {
                    next()
                    expect(";")
                    return { CONTINUE }
                }
                "return" -> {
                    next()
                    if (accept(";")) return { RETURN }
                    val result = method?.result ?: Type.VOID
                    if (result == Type.VOID) fail("A void METHOD RETURNS NOTHING")
                    val value = fit(expression(), result)
                    expect(";")
                    return { f ->
                        f.result = value(f)
                        RETURN
                    }
                }
                "throw" -> {
                    next()
                    val e = expression()
                    expect(";")
                    return { f -> fail(show(e.get(f), e.type)) }
                }
            }
        }
        val e = expression().get
        expect(";")
        return { f ->
            e(f)
            NORMAL
        }
    }

    private fun localDeclaration(): CStmt {
        val static = skipModifiers()
        val type = type()
        val steps = ArrayList<CStmt>()
        do {
            val n = name()
            var t = type
            val dims = ArrayList<CExpr?>()
            while (accept("[")) {
                dims.add(if (look("]")) null else fit(expression(), Type.LONG))
                expect("]")
                t = Type.array(t)
            }
            var value: CExpr? = null
            if (accept("=")) {
                value = if (look("{")) braces(t) else fit(assignment(), t)
            } else if (look("(") && t.kind == Type.Kind.OBJECT) {
                value = construct(t.name)
            } else if (dims.isNotEmpty() && dims[0] != null) {
                val sizes = dims
                val base = type
                value = { f -> nested(base, sizes.map { it?.let { s -> number(s(f)) } ?: 0 }, 0) }
            }
            val zero = t.zero()
            val record = !isJava && t.kind == Type.Kind.OBJECT
            if (static) {
                // Kept between calls: a field no one else can see.
                val owner = cls
                val index = owner.statics.size
                owner.statics.add(zero)
                var made = false
                val hidden = " static$index"
                owner.fields[hidden] = CField(hidden, t, index, true)
                scopes.last()[n] = -index - 1 to t
                val v = value
                steps.add { f ->
                    if (!made) {
                        made = true
                        owner.statics[index] = if (v != null) v(f) else blank(t)
                    }
                    NORMAL
                }
            } else {
                val slot = declare(n, t)
                val v = value
                steps.add { f ->
                    f.v[slot] = if (v != null) v(f) else if (record) blank(t) else zero
                    NORMAL
                }
            }
        } while (accept(","))
        return if (steps.size == 1) steps[0] else sequence(steps)
    }

    /** {1, 2, 3} for an array or a struct. */
    private fun braces(t: Type): CExpr {
        expect("{")
        if (t.kind == Type.Kind.OBJECT) {
            val c = classes[t.name] ?: fail("NOT A STRUCT")
            val values = ArrayList<Pair<Int, CExpr>>()
            val fields = c.fields.values.filter { !it.static }
            while (!accept("}")) {
                val field = fields.getOrNull(values.size) ?: fail("TOO MANY VALUES")
                values.add(field.index to fit(assignment(), field.type))
                accept(",")
            }
            return { f ->
                val o = instance(c)
                for ((i, v) in values) o.fields[i] = v(f)
                o
            }
        }
        val of = t.of ?: fail("NOT AN ARRAY")
        val values = ArrayList<CExpr>()
        while (!accept("}")) {
            values.add(if (look("{")) braces(of) else fit(assignment(), of))
            accept(",")
        }
        return { f ->
            val a = newArray(of, values.size.toLong())
            for (i in values.indices) a.data[i] = values[i](f)
            a
        }
    }

    private fun condition(): CExpr {
        expect("(")
        val e = expression()
        expect(")")
        val get = e.get
        return { f -> truth(get(f)) }
    }

    private fun ifStatement(): CStmt {
        next()
        val c = condition()
        val yes = statement()
        val no = if (accept("else")) statement() else null
        return { f -> if (c(f) == true) yes(f) else no?.invoke(f) ?: NORMAL }
    }

    private fun pass(f: Frame, body: CStmt): Int {
        env.step()
        return body(f)
    }

    private fun whileStatement(): CStmt {
        next()
        val c = condition()
        val body = statement()
        return { f ->
            var how = NORMAL
            while (c(f) == true) {
                how = pass(f, body)
                if (how == BREAK || how == RETURN) break
            }
            if (how == RETURN) RETURN else NORMAL
        }
    }

    private fun doStatement(): CStmt {
        next()
        val body = statement()
        expect("while")
        val c = condition()
        expect(";")
        return { f ->
            var how: Int
            do {
                how = pass(f, body)
            } while (how != BREAK && how != RETURN && c(f) == true)
            if (how == RETURN) RETURN else NORMAL
        }
    }

    private fun forStatement(): CStmt {
        next()
        expect("(")
        return scoped<CStmt> {
            // for (int x : list)
            var k = 0
            var level = 0
            var each = false
            while (peek(k).type != CTok.T.END) {
                val s = peek(k).text
                if (s == "(") level++
                if (s == ")") level--
                if (level < 0 || s == ";") break
                if (s == ":" && level == 0) {
                    each = (0 until k).none { look("?", it) }
                    break
                }
                k++
            }
            if (each) {
                val t = type()
                val n = name()
                expect(":")
                val list = expression()
                expect(")")
                if (list.type.kind != Type.Kind.ARRAY) fail("AN ARRAY EXPECTED")
                val slot = declare(n, t)
                val body = statement()
                val get = list.get
                val w = wrap(t)
                return@scoped { f: Frame ->
                    val a = get(f) as CArray
                    var how = NORMAL
                    for (v in a.data) {
                        f.v[slot] = w(v)
                        how = pass(f, body)
                        if (how == BREAK || how == RETURN) break
                    }
                    if (how == RETURN) RETURN else NORMAL
                }
            }
            val init = ArrayList<CStmt>()
            if (!look(";")) {
                if (declarationAhead()) {
                    init.add(localDeclaration())
                } else {
                    do {
                        val e = expression().get
                        init.add { f -> e(f); NORMAL }
                    } while (accept(","))
                }
            }
            expect(";")
            val c = if (look(";")) null else expression().get
            expect(";")
            val steps = ArrayList<CExpr>()
            while (!accept(")")) {
                steps.add(expression().get)
                accept(",")
            }
            val body = statement()
            val start = sequence(init)
            val after = steps.toTypedArray()
            val loop: CStmt = { f ->
                start(f)
                var how = NORMAL
                while (c == null || truth(c(f))) {
                    how = pass(f, body)
                    if (how == BREAK || how == RETURN) break
                    for (s in after) s(f)
                }
                if (how == RETURN) RETURN else NORMAL
            }
            loop
        }
    }

    private fun switchStatement(): CStmt {
        next()
        expect("(")
        val subject = expression()
        expect(")")
        expect("{")
        val cases = HashMap<Any, Int>()
        var otherwise = -1
        val list = ArrayList<CStmt>()
        scoped {
            while (!accept("}")) {
                if (accept("case")) {
                    val value = ternary().get(Frame(maxOf(maxSlots, 1), null)) ?: fail("A CONSTANT EXPECTED")
                    cases[value] = list.size
                    expect(":")
                } else if (accept("default")) {
                    expect(":")
                    otherwise = list.size
                } else {
                    if (peek().type == CTok.T.END) fail("} IS MISSING")
                    list.add(statement())
                }
            }
        }
        val get = subject.get
        val steps = list.toTypedArray()
        val miss = otherwise
        return { f ->
            var i = cases[get(f)] ?: miss
            var how = NORMAL
            if (i >= 0) while (i < steps.size && how == NORMAL) how = steps[i++](f)
            if (how == BREAK) NORMAL else how
        }
    }

    private fun tryStatement(): CStmt {
        next()
        val body = block()
        var caught: CStmt? = null
        var slot = -1
        while (accept("catch")) {
            expect("(")
            scoped {
                var n = name()
                while (accept(".") || accept("|")) n = name()
                val variable = name()
                expect(")")
                slot = declare(variable, Type.STRING)
                caught = block()
            }
        }
        val last = if (accept("finally")) block() else null
        val c = caught
        val s = slot
        return { f ->
            var how = NORMAL
            try {
                how = body(f)
            } catch (e: RunError) {
                if (c == null) throw e
                f.v[s] = e.message
                how = c(f)
            } finally {
                last?.invoke(f)
            }
            how
        }
    }

    // ------------------------------------------------------------- expressions

    fun expression(): E = assignment()

    fun assignment(): E {
        val left = ternary()
        val t = peek()
        if (t.type != CTok.T.SYM || t.text !in ASSIGNS) return left
        next()
        val place = left.place ?: fail("THAT CANNOT BE ASSIGNED")
        val right = assignment()
        if (t.text == "=") {
            val value = fit(right, left.type)
            return E(left.type, { f ->
                val s = place.open(f)
                val v = value(f)
                s.value = v
                v
            })
        }
        val op = t.text.dropLast(1)
        val result = combine(op, E(left.type, { f -> f.result }), E(right.type, { f -> right.get(f) }))
        val w = wrap(left.type)
        return E(left.type, { f ->
            val s = place.open(f)
            val kept = f.result
            f.result = s.value
            val v = result.get(f)
            f.result = kept
            val stored = if (left.type == Type.STRING) v else w(v)
            s.value = stored
            stored
        })
    }

    private fun ternary(): E {
        val c = binary(0)
        if (!accept("?")) return c
        val a = ternary()
        expect(":")
        val b = ternary()
        val type = when {
            a.type == Type.STRING || b.type == Type.STRING -> Type.STRING
            a.type.floating || b.type.floating -> Type.FLOAT
            else -> a.type
        }
        val x = fit(a, type)
        val y = fit(b, type)
        val get = c.get
        return E(type, { f -> if (truth(get(f))) x(f) else y(f) })
    }

    private fun binary(level: Int): E {
        if (level == LEVELS.size) return unary()
        var left = binary(level + 1)
        while (peek().type == CTok.T.SYM && peek().text in LEVELS[level] || (level == RELATIONAL && look("instanceof"))) {
            val op = next().text
            if (op == "instanceof") {
                val n = name()
                val get = left.get
                left = E(Type.BOOL, { f -> (get(f) as? CObject)?.cls?.isA(n) == true })
                continue
            }
            left = combine(op, left, binary(level + 1))
        }
        return left
    }

    private fun combine(op: String, a: E, b: E): E {
        if (a.type == Type.VOID || b.type == Type.VOID) fail("THAT GIVES NO VALUE")
        val x = a.get
        val y = b.get
        when (op) {
            "&&" -> return E(Type.BOOL, { f -> truth(x(f)) && truth(y(f)) })
            "||" -> return E(Type.BOOL, { f -> truth(x(f)) || truth(y(f)) })
        }
        val text = a.type == Type.STRING || b.type == Type.STRING
        if (op == "+" && text) {
            val at = a.type
            val bt = b.type
            return E(Type.STRING, { f ->
                val s = env.checkString(show(x(f), at) + show(y(f), bt))
                if (s.length > 256) allocate(2L * s.length)
                s
            })
        }
        if (op == "==" || op == "!=") {
            val same: CExpr = if (a.type.numeric && b.type.numeric || a.type == Type.BOOL || b.type == Type.BOOL) {
                if (a.type.floating || b.type.floating) { f -> real(x(f)) == real(y(f)) }
                else { f -> number(x(f)) == number(y(f)) }
            } else {
                { f -> x(f) == y(f) }
            }
            return E(Type.BOOL, if (op == "==") same else { f -> same(f) != true })
        }
        if (text) {
            if (op !in listOf("<", ">", "<=", ">=")) fail("CANNOT $op STRINGS")
            val at = a.type
            val bt = b.type
            return E(Type.BOOL, { f -> compared(op, show(x(f), at).compareTo(show(y(f), bt))) })
        }
        val floating = a.type.floating || b.type.floating
        if (op in listOf("<", ">", "<=", ">=")) {
            return if (floating || a.type == Type.ANY || b.type == Type.ANY) E(Type.BOOL, { f -> compared(op, real(x(f)).compareTo(real(y(f)))) })
            else E(Type.BOOL, { f -> compared(op, number(x(f)).compareTo(number(y(f)))) })
        }
        if (a.type == Type.BOOL && b.type == Type.BOOL) {
            when (op) {
                "&" -> return E(Type.BOOL, { f -> truth(x(f)) and truth(y(f)) })
                "|" -> return E(Type.BOOL, { f -> truth(x(f)) or truth(y(f)) })
                "^" -> return E(Type.BOOL, { f -> truth(x(f)) xor truth(y(f)) })
            }
        }
        if (floating) {
            val g: CExpr = when (op) {
                "+" -> { f -> real(x(f)) + real(y(f)) }
                "-" -> { f -> real(x(f)) - real(y(f)) }
                "*" -> { f -> real(x(f)) * real(y(f)) }
                "/" -> { f -> real(x(f)) / real(y(f)) }
                "%" -> { f -> real(x(f)) % real(y(f)) }
                else -> fail("CANNOT $op A float")
            }
            return E(Type.FLOAT, g)
        }
        val long = a.type == Type.LONG || b.type == Type.LONG
        val type = if (long) Type.LONG else Type.INT
        fun divisor(v: Long): Long = if (v == 0L) fail("DIVISION BY ZERO") else v
        val g: (Long, Long) -> Long = when (op) {
            "+" -> { p, q -> p + q }
            "-" -> { p, q -> p - q }
            "*" -> { p, q -> p * q }
            "/" -> { p, q -> p / divisor(q) }
            "%" -> { p, q -> p % divisor(q) }
            "&" -> { p, q -> p and q }
            "|" -> { p, q -> p or q }
            "^" -> { p, q -> p xor q }
            "<<" -> { p, q -> p shl q.toInt() }
            ">>" -> { p, q -> p shr q.toInt() }
            ">>>" -> { p, q -> if (long) p ushr q.toInt() else ((p.toInt()) ushr q.toInt()).toLong() }
            else -> fail("NO OPERATOR $op")
        }
        val w = wrap(type)
        return E(type, { f -> w(g(number(x(f)), number(y(f)))) })
    }

    private fun compared(op: String, c: Int): Boolean = when (op) {
        "<" -> c < 0
        ">" -> c > 0
        "<=" -> c <= 0
        else -> c >= 0
    }

    private fun step(e: E, by: Long, before: Boolean): E {
        val place = e.place ?: fail("THAT CANNOT BE CHANGED")
        if (!e.type.numeric) fail("++ AND -- ARE FOR NUMBERS")
        val w = wrap(e.type)
        val floating = e.type.floating
        return E(e.type, { f ->
            val s = place.open(f)
            val old = s.value
            val new = if (floating) real(old) + by else w(number(old) + by)
            s.value = new
            if (before) new else old
        })
    }

    private fun unary(): E {
        val t = peek()
        if (t.type == CTok.T.SYM) {
            when (t.text) {
                "!" -> {
                    next()
                    val get = unary().get
                    return E(Type.BOOL, { f -> !truth(get(f)) })
                }
                "-" -> {
                    next()
                    val e = unary()
                    val get = e.get
                    return if (e.type.floating) E(Type.FLOAT, { f -> -real(get(f)) })
                    else E(if (e.type == Type.LONG) Type.LONG else Type.INT, { f -> -number(get(f)) })
                }
                "+" -> {
                    next()
                    return unary()
                }
                "~" -> {
                    next()
                    val e = unary()
                    val get = e.get
                    return E(if (e.type == Type.LONG) Type.LONG else Type.INT, { f -> number(get(f)).inv() })
                }
                "++" -> {
                    next()
                    return step(unary(), 1, true)
                }
                "--" -> {
                    next()
                    return step(unary(), -1, true)
                }
                "(" -> {
                    val w = peek(1)
                    val cast = w.type == CTok.T.WORD && (
                        primitive(w.text) != null && w.text != "String" || w.text == "unsigned" ||
                            (isClassName(w.text) || w.text == "String") && look(")", 2) && (peek(3).type == CTok.T.WORD || look("(", 3))
                        )
                    if (cast) {
                        next()
                        val to = type()
                        expect(")")
                        val e = unary()
                        return E(to, fit(e, to))
                    }
                }
            }
        }
        var e = primary()
        while (true) {
            e = when {
                accept("[") -> {
                    val index = fit(expression(), Type.LONG)
                    expect("]")
                    element(e, index)
                }
                accept(".") || accept("->") -> member(e, name())
                accept("++") -> step(e, 1, false)
                accept("--") -> step(e, -1, false)
                else -> return e
            }
        }
    }

    private fun element(e: E, index: CExpr): E {
        val get = e.get
        if (e.type == Type.STRING) {
            return E(Type.CHAR, { f ->
                val s = get(f) as String
                val i = number(index(f))
                if (i < 0 || i >= s.length) fail("INDEX $i OUT OF RANGE")
                s[i.toInt()].code.toLong()
            })
        }
        val of = e.type.of ?: if (e.type == Type.ANY) Type.ANY else fail("NOT AN ARRAY")
        val place = Place { f ->
            val a = get(f) as? CArray ?: fail("NOT AN ARRAY")
            val i = number(index(f))
            if (i < 0 || i >= a.data.size) fail("INDEX $i OUT OF RANGE")
            Slot(a.data, i.toInt())
        }
        return E(of, { f -> place.open(f).value }, place)
    }

    private fun member(e: E, n: String): E {
        if (look("(")) return library.method(e, n, arguments())
        val get = e.get
        if (e.type.kind == Type.Kind.ARRAY && n == "length") return E(Type.INT, { f -> (get(f) as CArray).data.size.toLong() })
        val c = classes[e.type.name] ?: fail("NO FIELD $n")
        val field = c.field(n) ?: fail("NO FIELD $n IN ${c.name}")
        if (field.static) return static(ownerOf(c, n), field)
        val place = Place { f -> Slot((get(f) as? CObject ?: fail("NULL")).fields, field.index) }
        return E(field.type, { f -> place.open(f).value }, place)
    }

    private fun ownerOf(c: CClass, field: String): CClass = if (field in c.fields) c else ownerOf(c.parent!!, field)

    private fun static(owner: CClass, field: CField): E {
        val index = field.index
        return E(field.type, { owner.statics[index] }, { _ -> Slot(owner.statics, index) })
    }

    fun arguments(): List<E> {
        expect("(")
        val out = ArrayList<E>()
        while (!accept(")")) {
            if (peek().type == CTok.T.END) fail(") IS MISSING")
            out.add(assignment())
            accept(",")
        }
        return out
    }

    private fun constantOf(type: Type, v: Any?): E = E(type, { v })

    private fun primary(): E {
        val t = next()
        when (t.type) {
            CTok.T.INT -> {
                val v = t.value as Long
                return constantOf(if (v > Int.MAX_VALUE) Type.LONG else Type.INT, v)
            }
            CTok.T.FLOAT -> return constantOf(Type.FLOAT, t.value)
            CTok.T.STRING -> return constantOf(Type.STRING, t.value)
            CTok.T.CHAR -> return constantOf(Type.CHAR, t.value)
            CTok.T.SYM -> {
                if (t.text == "(") {
                    val e = expression()
                    expect(")")
                    return e
                }
                fail("SYNTAX ERROR AT ${t.text}")
            }
            CTok.T.END -> fail("THE PROGRAM ENDS TOO SOON")
            CTok.T.WORD -> Unit
        }
        when (val w = t.text) {
            "true" -> return constantOf(Type.BOOL, true)
            "false" -> return constantOf(Type.BOOL, false)
            "null", "NULL", "nullptr" -> return constantOf(Type.ANY, null)
            "this" -> return E(Type.obj(cls.name), { f -> f.self })
            "super" -> return superCall()
            "new" -> return creation()
            "sizeof" -> return sizeOf()
            else -> return named(w)
        }
    }

    private fun named(w: String): E {
        local(w)?.let { (slot, type) ->
            if (slot < 0) {
                val index = -slot - 1
                val owner = cls
                return E(type, { owner.statics[index] }, { _ -> Slot(owner.statics, index) })
            }
            val place = Place { f -> Slot(f.v, slot) }
            return E(type, { f -> f.v[slot] }, place)
        }
        if (look("(")) {
            // A cast written as a call: int(x), String(5).
            primitive(w)?.let { to ->
                val args = arguments()
                if (to == Type.STRING) return library.newString(args)
                if (args.size != 1) fail("ONE VALUE TO CONVERT")
                return E(to, fit(args[0], to))
            }
            return call(w, arguments())
        }
        for (c in listOf(cls, globals)) {
            val field = c.field(w) ?: continue
            val owner = ownerOf(c, w)
            if (field.static) return static(owner, field)
            if (method?.static == true) fail("$w NEEDS AN OBJECT")
            val index = field.index
            val place = Place { f -> Slot((f.self ?: fail("NO OBJECT")).fields, index) }
            return E(field.type, { f -> (f.self ?: fail("NO OBJECT")).fields[index] }, place)
        }
        classes[w]?.let { c ->
            expect(".")
            val n = name()
            if (look("(")) {
                val args = arguments()
                val m = c.method(n, args.size) ?: fail("NO METHOD $n IN $w")
                if (!m.static) fail("$n NEEDS AN OBJECT")
                return invoke(m, args, null)
            }
            val field = c.field(n) ?: fail("NO FIELD $n IN $w")
            if (!field.static) fail("$n NEEDS AN OBJECT")
            return static(ownerOf(c, n), field)
        }
        if (library.namespace(w)) {
            expect(".")
            val n = name()
            return if (look("(")) library.member(w, n, arguments()) else library.constant(w, n)
        }
        return library.constant("", w)
    }

    private fun sizeOf(): E {
        val bracketed = accept("(")
        val of = if (peek().type == CTok.T.WORD && primitive(peek().text) != null) type() else null
        val e = if (of == null) expression() else null
        if (bracketed) expect(")")
        fun size(t: Type): Long = when (t.kind) {
            Type.Kind.BOOL, Type.Kind.BYTE, Type.Kind.CHAR -> 1
            Type.Kind.SHORT, Type.Kind.INT -> 2
            else -> 4
        }
        if (of != null) return constantOf(Type.INT, size(of))
        val get = e!!.get
        val type = e.type
        if (type.kind != Type.Kind.ARRAY) return constantOf(Type.INT, size(type))
        return E(Type.INT, { f -> (get(f) as CArray).data.size * size(type.of!!) })
    }

    private fun creation(): E {
        val w = name()
        if (look("[")) {
            val base = primitive(w) ?: Type.obj(w)
            val sizes = ArrayList<CExpr?>()
            while (accept("[")) {
                sizes.add(if (look("]")) null else fit(expression(), Type.LONG))
                expect("]")
            }
            var type = base
            repeat(sizes.size) { type = Type.array(type) }
            if (look("{")) {
                val value = braces(type)
                return E(type, value)
            }
            if (sizes[0] == null) fail("HOW MANY?")
            val known = sizes.takeWhile { it != null }
            var inner = base
            repeat(sizes.size - known.size) { inner = Type.array(inner) }
            val element = inner
            return E(type, { f -> nested(element, known.map { number(it!!(f)) }, 0) })
        }
        if (w in classes) return E(Type.obj(w), construct(w))
        // An exception is no more than what it says.
        if (w.endsWith("Exception") || w == "Error") {
            val args = arguments()
            val said = args.firstOrNull()?.get
            return E(Type.STRING, { f -> said?.invoke(f)?.toString() ?: w })
        }
        return library.create(w, arguments())
    }

    /** An object with its fields set up. */
    fun instance(c: CClass): CObject {
        allocate(16L * c.instanceSize + 16)
        val o = CObject(c, arrayOfNulls(c.instanceSize))
        val family = generateSequence(c) { it.parent }.toList().asReversed()
        for (k in family) {
            for (field in k.fields.values) {
                if (field.static) continue
                o.fields[field.index] = field.start?.invoke(Frame(16, o)) ?: blank(field.type)
            }
        }
        return o
    }

    private fun construct(name: String): CExpr {
        val c = classes[name] ?: fail("NO CLASS $name")
        val args = arguments()
        // Looked up as it runs, when every constructor has been read.
        return { f ->
            val o = instance(c)
            val m = c.methods["<init>/${args.size}"]
            if (m == null) {
                if (args.isNotEmpty()) fail("NO CONSTRUCTOR OF $name TAKES ${args.size}")
                c.parent?.methods?.get("<init>/0")?.let { run(it, emptyArray(), o) }
            } else {
                val values = Array(args.size) { fit(args[it], m.params[it].second)(f) }
                run(m, values, o)
            }
            o
        }
    }

    private fun superCall(): E {
        val parent = cls.parent
        if (look("(")) {
            val args = arguments()
            return E(Type.VOID, { f ->
                val m = parent?.methods?.get("<init>/${args.size}")
                if (m != null) run(m, Array(args.size) { fit(args[it], m.params[it].second)(f) }, f.self)
                null
            })
        }
        expect(".")
        val n = name()
        val args = arguments()
        val m = parent?.method(n, args.size) ?: return E(Type.VOID, { null })
        return invoke(m, args) { f -> f.self }
    }

    private fun call(n: String, args: List<E>): E {
        val own = cls.method(n, args.size)
        if (own != null) {
            if (!own.static && method?.static == true) fail("$n NEEDS AN OBJECT")
            return if (own.static) invoke(own, args, null) else virtual(own, args) { f -> f.self }
        }
        val global = globals.methods["$n/${args.size}"]
        if (global != null) return invoke(global, args, null)
        return library.function(n, args)
    }

    private fun invoke(m: CMethod, args: List<E>, self: CExpr?): E {
        val values = Array(args.size) { fit(args[it], m.params[it].second) }
        return E(m.result, { f ->
            val v = Array(values.size) { values[it](f) }
            run(m, v, self?.invoke(f) as CObject?)
        })
    }

    /** A call on an object: the object's own class decides which method. */
    fun virtual(m: CMethod, args: List<E>, target: CExpr): E {
        val values = Array(args.size) { fit(args[it], m.params[it].second) }
        val name = m.name
        return E(m.result, { f ->
            val o = target(f) as? CObject ?: fail("NULL")
            val v = Array(values.size) { values[it](f) }
            run(o.cls.method(name, v.size) ?: m, v, o)
        })
    }

    fun run(m: CMethod, values: Array<Any?>, self: CObject?): Any? {
        env.step()
        if (depth >= MAX_DEPTH) fail("TOO DEEP: CHECK THE RECURSION")
        val frame = Frame(maxOf(m.locals, values.size, 1), self)
        values.copyInto(frame.v)
        val back = running
        depth++
        frames.add(frame)
        try {
            m.body?.invoke(frame)
        } finally {
            depth--
            frames.removeAt(frames.lastIndex)
        }
        running = back
        return frame.result ?: m.result.zero()
    }

    fun classNamed(n: String): CClass? = classes[n]

    // ----------------------------------------------------------------- running

    fun start() {
        for ((owner, n) in order) {
            val field = owner.fields.getValue(n)
            val value = field.start
            if (value != null) owner.statics[field.index] = value(Frame(16, null))
            else if (field.type.kind == Type.Kind.OBJECT) owner.statics[field.index] = blank(field.type)
        }
        val midlet = classes.values.firstOrNull { it.isA("MIDlet") }
        val main = (listOf(globals) + classes.values).firstNotNullOfOrNull { it.methods["main/1"] ?: it.methods["main/0"] }
        val setup = globals.methods["setup/0"]
        val loop = globals.methods["loop/0"]
        when {
            setup != null || loop != null -> {
                setup?.let { run(it, emptyArray(), null) }
                if (loop != null) {
                    while (true) {
                        run(loop, emptyArray(), null)
                    }
                }
            }
            midlet != null -> {
                val app = instance(midlet)
                midlet.methods["<init>/0"]?.let { run(it, emptyArray(), app) }
                run(midlet.method("startApp", 0) ?: fail("NO startApp()"), emptyArray(), app)
                library.events()
            }
            main != null -> {
                val args: Array<Any?> = if (main.params.isEmpty()) emptyArray() else arrayOf(newArray(Type.STRING, 0))
                run(main, args, if (main.static) null else instance(main.owner))
                library.events()
            }
            else -> fail(if (isJava) "NO main() OR MIDlet" else "NO setup() AND loop()")
        }
    }

    private companion object {
        const val MAX_DEPTH = 400

        val MODIFIERS = setOf(
            "static", "final", "const", "public", "private", "protected", "volatile", "unsigned", "signed", "synchronized",
            "abstract", "constexpr", "inline", "PROGMEM",
        )
        val BUILTIN_CLASSES = setOf("Graphics", "Display", "Random", "Canvas", "MIDlet", "StringBuffer", "StringBuilder", "Thread", "Runnable")
        val ASSIGNS = setOf("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", ">>>=")
        val LEVELS = listOf(
            setOf("||"), setOf("&&"), setOf("|"), setOf("^"), setOf("&"), setOf("==", "!="),
            setOf("<", ">", "<=", ">="), setOf("<<", ">>", ">>>"), setOf("+", "-"), setOf("*", "/", "%"),
        )
        const val RELATIONAL = 6
    }
}
