package com.example.datapad.runner

/** A machine with no screen to look at: what is printed is read back from the letters drawn. */
class Rig(typed: String = "") {
    val text = StringBuilder()

    /** Every letter's glyph carries its code, so the screen can be read again. */
    private val glyphs = Glyphs { c -> ByteArray(16).also { it[0] = (c.code shr 8).toByte(); it[1] = c.code.toByte() } }

    val machine = Machine(glyphs)
    val pool = DrivePool(1_000_000)
    val drive = RamDrive(pool)

    val sent = ArrayList<String>()
    val mail = HashMap<String, ArrayDeque<String>>()

    val world = object : World {
        override val myArea = "area1"
        override fun areas(type: String) = if (type == "battery") listOf("area2", "area3") else emptyList()
        override fun value(area: String, name: String) = if (area == "area2" && name == "level") "87" else ""
        override fun send(area: String, name: String, value: String): Boolean {
            sent.add("$area/$name=$value")
            return true
        }
        override fun receive(area: String, name: String) = mail["$area/$name"]?.removeFirstOrNull() ?: ""
        override fun pending(area: String) = mail.any { it.key.startsWith("$area/") && it.value.isNotEmpty() }
    }

    val env = Env(machine, drive, world).also { it.type(typed) }

    private fun cell(row: Int, column: Int): Char {
        var high = 0
        var low = 0
        for (b in 0 until 8) {
            val x = column * 8 + b
            if (machine.point(x, row * 16) == machine.colour) high = high or (0x80 shr b)
            if (machine.point(x, row * 16 + 1) == machine.colour) low = low or (0x80 shr b)
        }
        return ((high shl 8) or low).toChar()
    }

    /** The screen's text, trailing spaces and empty lines taken off. */
    fun screen(): String = (0 until Machine.ROWS).joinToString("\n") { r ->
        (0 until Machine.COLUMNS).map { c -> cell(r, c).let { if (it.code == 0) ' ' else it } }.joinToString("").trimEnd()
    }.trimEnd()
}
