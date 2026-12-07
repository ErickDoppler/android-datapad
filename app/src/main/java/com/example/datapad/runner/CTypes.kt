package com.example.datapad.runner

/** A type of the C-like languages. */
internal class Type(val kind: Kind, val of: Type? = null, val name: String = "") {
    enum class Kind { VOID, BOOL, BYTE, CHAR, SHORT, INT, LONG, FLOAT, STRING, ARRAY, OBJECT, ANY }

    val integral: Boolean get() = kind == Kind.BYTE || kind == Kind.CHAR || kind == Kind.SHORT || kind == Kind.INT || kind == Kind.LONG
    val floating: Boolean get() = kind == Kind.FLOAT
    val numeric: Boolean get() = integral || floating || kind == Kind.ANY

    fun zero(): Any? = when {
        integral -> 0L
        floating -> 0.0
        kind == Kind.BOOL -> false
        kind == Kind.STRING -> ""
        else -> null
    }

    override fun toString(): String = when (kind) {
        Kind.ARRAY -> "$of[]"
        Kind.OBJECT -> name
        Kind.FLOAT -> "float"
        else -> kind.name.lowercase()
    }

    companion object {
        val VOID = Type(Kind.VOID)
        val BOOL = Type(Kind.BOOL)
        val BYTE = Type(Kind.BYTE)
        val CHAR = Type(Kind.CHAR)
        val SHORT = Type(Kind.SHORT)
        val INT = Type(Kind.INT)
        val LONG = Type(Kind.LONG)
        val FLOAT = Type(Kind.FLOAT)
        val STRING = Type(Kind.STRING)

        /** Not known until it runs. */
        val ANY = Type(Kind.ANY)

        fun array(of: Type) = Type(Kind.ARRAY, of)
        fun obj(name: String) = Type(Kind.OBJECT, name = name)
    }
}

internal class CArray(val of: Type, val data: Array<Any?>)

internal class CObject(val cls: CClass, val fields: Array<Any?>) {
    override fun toString() = cls.name
}

/** The locals of one call. */
internal class Frame(size: Int, val self: CObject?) {
    val v = arrayOfNulls<Any?>(size)
    var result: Any? = null
}

internal typealias CExpr = (Frame) -> Any?

/** A statement; says how it ended. */
internal typealias CStmt = (Frame) -> Int

internal const val NORMAL = 0
internal const val BREAK = 1
internal const val CONTINUE = 2
internal const val RETURN = 3

internal class CField(val name: String, val type: Type, val index: Int, val static: Boolean) {
    var start: CExpr? = null
}

internal class CMethod(val name: String, val owner: CClass, val result: Type, val static: Boolean) {
    val params = ArrayList<Pair<String, Type>>()
    var bodyAt = -1
    var locals = 0
    var body: CStmt? = null
}

internal class CClass(val name: String) {
    var parent: CClass? = null
    var parentName: String? = null
    val fields = LinkedHashMap<String, CField>()
    val methods = HashMap<String, CMethod>()
    var instanceSize = 0
    val statics = ArrayList<Any?>()

    fun field(n: String): CField? = fields[n] ?: parent?.field(n)

    /** Methods are told apart by name and how many they take. */
    fun method(n: String, count: Int): CMethod? = methods["$n/$count"] ?: parent?.method(n, count)

    /** Built-in classes it stands on: MIDlet, Canvas. */
    fun isA(base: String): Boolean = name == base || parentName == base || parent?.isA(base) == true
}
