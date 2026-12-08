package com.example.datapad.code

/**
 * The languages the code editor colours. It only edits them: nothing here runs
 * a program. Pure, tested.
 */
enum class Dialect(
    /** Kept in the saved workspace. */
    val id: String,
    val label: String,
    val extension: String,
    val basic: Boolean,
    /** The highest line number the machine takes; 0 where lines have none. */
    val topLine: Int,
    /** DOS files end their lines with CR LF. */
    val crlf: Boolean,
) {
    C64("c64", "C64 BASIC", "bas", true, 63999, false),
    MS("ms", "MS BASIC", "bas", true, 65529, true),
    TB("tb", "TB BASIC", "bas", true, 65535, true),
    ZX("zx", "ZX BASIC", "bas", true, 9999, false),
    ARDUINO("arduino", "ARDUINO C", "ino", false, 0, false),
    JAVA("java", "MICRO JAVA", "java", false, 0, false),
    ;

    /** Whether lines are counted in a gutter: the 8-bit machines number their own. */
    val gutter: Boolean get() = this != C64 && this != ZX

    companion object {
        fun byId(id: String?): Dialect? = entries.firstOrNull { it.id == id }

        private val ARDUINO_FILES = setOf("ino", "pde", "c", "cpp", "h", "hpp", "cc")

        /** Whether the editor is the natural place for a file of this name. */
        fun wants(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext == "bas" || ext == "ino" || ext == "pde" || ext == "java" || ext == "prg" || ext == "tap"
        }

        private val C64_SIGNS = Regex("""(?i)\b(?:POKE\s*5\d{4}|SYS\s*\d{3,5}|PEEK\s*\(\s*5\d{4}|PRINT\s*CHR\$\s*\(\s*147\s*\))""")
        private val ZX_SIGNS = Regex("""(?im)^\s*\d+\s+(?:.*:\s*)?(?:PAPER|INK|BORDER|BRIGHT|FLASH|GO TO|GO SUB|RANDOMIZE USR|PAUSE 0)\b""")
        private val TB_SIGNS = Regex("""(?im)^\s*(?:\$[A-Z]+\b|SUB\s+\w+|END SUB\b|DEF\s+FN\w+.*\n(?:.*\n)*?\s*END DEF\b|%\w+\s*=)""")

        /** What a file is written in, from its name and, for BASIC, what it says. */
        fun guess(name: String, text: String): Dialect {
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext == "java") return JAVA
            if (ext in ARDUINO_FILES) return ARDUINO
            val sample = text.take(20_000)
            return when {
                C64_SIGNS.containsMatchIn(sample) -> C64
                ZX_SIGNS.containsMatchIn(sample) -> ZX
                TB_SIGNS.containsMatchIn(sample) -> TB
                else -> MS
            }
        }
    }
}
