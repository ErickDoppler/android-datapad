package com.example.datapad.files

/**
 * The encodings the viewer and editor switch between. The one-byte Cyrillic
 * tables are carried here (generated from the JDK's, and tested against them)
 * so they work the same on every Android build. A byte a table leaves undefined
 * becomes a private-use character, and a byte that is not valid UTF-8 a lone
 * low surrogate (U+DC80..U+DCFF), so both survive a save. All of them keep
 * ASCII, so a line ends with the byte 0A in every one. Pure.
 *
 * [high] is what the bytes 0x80..0xFF stand for; null for UTF-8.
 * The order is the order the ENCODING button steps through.
 */
enum class Encoding(val label: String, private val high: String?) : Codec {
    UTF8("UTF-8", null),
    CP866("DOS 866",
            "\u0410\u0411\u0412\u0413\u0414\u0415\u0416\u0417\u0418\u0419\u041A\u041B\u041C\u041D\u041E\u041F" +
            "\u0420\u0421\u0422\u0423\u0424\u0425\u0426\u0427\u0428\u0429\u042A\u042B\u042C\u042D\u042E\u042F" +
            "\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0439\u043A\u043B\u043C\u043D\u043E\u043F" +
            "\u2591\u2592\u2593\u2502\u2524\u2561\u2562\u2556\u2555\u2563\u2551\u2557\u255D\u255C\u255B\u2510" +
            "\u2514\u2534\u252C\u251C\u2500\u253C\u255E\u255F\u255A\u2554\u2569\u2566\u2560\u2550\u256C\u2567" +
            "\u2568\u2564\u2565\u2559\u2558\u2552\u2553\u256B\u256A\u2518\u250C\u2588\u2584\u258C\u2590\u2580" +
            "\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044A\u044B\u044C\u044D\u044E\u044F" +
            "\u0401\u0451\u0404\u0454\u0407\u0457\u040E\u045E\u00B0\u2219\u00B7\u221A\u2116\u00A4\u25A0\u00A0"),
    CP1251("WIN 1251",
            "\u0402\u0403\u201A\u0453\u201E\u2026\u2020\u2021\u20AC\u2030\u0409\u2039\u040A\u040C\u040B\u040F" +
            "\u0452\u2018\u2019\u201C\u201D\u2022\u2013\u2014\uF798\u2122\u0459\u203A\u045A\u045C\u045B\u045F" +
            "\u00A0\u040E\u045E\u0408\u00A4\u0490\u00A6\u00A7\u0401\u00A9\u0404\u00AB\u00AC\u00AD\u00AE\u0407" +
            "\u00B0\u00B1\u0406\u0456\u0491\u00B5\u00B6\u00B7\u0451\u2116\u0454\u00BB\u0458\u0405\u0455\u0457" +
            "\u0410\u0411\u0412\u0413\u0414\u0415\u0416\u0417\u0418\u0419\u041A\u041B\u041C\u041D\u041E\u041F" +
            "\u0420\u0421\u0422\u0423\u0424\u0425\u0426\u0427\u0428\u0429\u042A\u042B\u042C\u042D\u042E\u042F" +
            "\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0439\u043A\u043B\u043C\u043D\u043E\u043F" +
            "\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044A\u044B\u044C\u044D\u044E\u044F"),
    KOI8R("KOI8-R",
            "\u2500\u2502\u250C\u2510\u2514\u2518\u251C\u2524\u252C\u2534\u253C\u2580\u2584\u2588\u258C\u2590" +
            "\u2591\u2592\u2593\u2320\u25A0\u2219\u221A\u2248\u2264\u2265\u00A0\u2321\u00B0\u00B2\u00B7\u00F7" +
            "\u2550\u2551\u2552\u0451\u2553\u2554\u2555\u2556\u2557\u2558\u2559\u255A\u255B\u255C\u255D\u255E" +
            "\u255F\u2560\u2561\u0401\u2562\u2563\u2564\u2565\u2566\u2567\u2568\u2569\u256A\u256B\u256C\u00A9" +
            "\u044E\u0430\u0431\u0446\u0434\u0435\u0444\u0433\u0445\u0438\u0439\u043A\u043B\u043C\u043D\u043E" +
            "\u043F\u044F\u0440\u0441\u0442\u0443\u0436\u0432\u044C\u044B\u0437\u0448\u044D\u0449\u0447\u044A" +
            "\u042E\u0410\u0411\u0426\u0414\u0415\u0424\u0413\u0425\u0418\u0419\u041A\u041B\u041C\u041D\u041E" +
            "\u041F\u042F\u0420\u0421\u0422\u0423\u0416\u0412\u042C\u042B\u0417\u0428\u042D\u0429\u0427\u042A"),
    KOI8U("KOI8-U",
            "\u2500\u2502\u250C\u2510\u2514\u2518\u251C\u2524\u252C\u2534\u253C\u2580\u2584\u2588\u258C\u2590" +
            "\u2591\u2592\u2593\u2320\u25A0\u2219\u221A\u2248\u2264\u2265\u00A0\u2321\u00B0\u00B2\u00B7\u00F7" +
            "\u2550\u2551\u2552\u0451\u0454\u2554\u0456\u0457\u2557\u2558\u2559\u255A\u255B\u0491\u255D\u255E" +
            "\u255F\u2560\u2561\u0401\u0404\u2563\u0406\u0407\u2566\u2567\u2568\u2569\u256A\u0490\u256C\u00A9" +
            "\u044E\u0430\u0431\u0446\u0434\u0435\u0444\u0433\u0445\u0438\u0439\u043A\u043B\u043C\u043D\u043E" +
            "\u043F\u044F\u0440\u0441\u0442\u0443\u0436\u0432\u044C\u044B\u0437\u0448\u044D\u0449\u0447\u044A" +
            "\u042E\u0410\u0411\u0426\u0414\u0415\u0424\u0413\u0425\u0418\u0419\u041A\u041B\u041C\u041D\u041E" +
            "\u041F\u042F\u0420\u0421\u0422\u0423\u0416\u0412\u042C\u042B\u0417\u0428\u042D\u0429\u0427\u042A"),
    ISO5("ISO 8859-5",
            "\u0080\u0081\u0082\u0083\u0084\u0085\u0086\u0087\u0088\u0089\u008A\u008B\u008C\u008D\u008E\u008F" +
            "\u0090\u0091\u0092\u0093\u0094\u0095\u0096\u0097\u0098\u0099\u009A\u009B\u009C\u009D\u009E\u009F" +
            "\u00A0\u0401\u0402\u0403\u0404\u0405\u0406\u0407\u0408\u0409\u040A\u040B\u040C\u00AD\u040E\u040F" +
            "\u0410\u0411\u0412\u0413\u0414\u0415\u0416\u0417\u0418\u0419\u041A\u041B\u041C\u041D\u041E\u041F" +
            "\u0420\u0421\u0422\u0423\u0424\u0425\u0426\u0427\u0428\u0429\u042A\u042B\u042C\u042D\u042E\u042F" +
            "\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0439\u043A\u043B\u043C\u043D\u043E\u043F" +
            "\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044A\u044B\u044C\u044D\u044E\u044F" +
            "\u2116\u0451\u0452\u0453\u0454\u0455\u0456\u0457\u0458\u0459\u045A\u045B\u045C\u00A7\u045E\u045F"),
    MAC("MAC CYRILLIC",
            "\u0410\u0411\u0412\u0413\u0414\u0415\u0416\u0417\u0418\u0419\u041A\u041B\u041C\u041D\u041E\u041F" +
            "\u0420\u0421\u0422\u0423\u0424\u0425\u0426\u0427\u0428\u0429\u042A\u042B\u042C\u042D\u042E\u042F" +
            "\u2020\u00B0\u00A2\u00A3\u00A7\u2022\u00B6\u0406\u00AE\u00A9\u2122\u0402\u0452\u2260\u0403\u0453" +
            "\u221E\u00B1\u2264\u2265\u0456\u00B5\u2202\u0408\u0404\u0454\u0407\u0457\u0409\u0459\u040A\u045A" +
            "\u0458\u0405\u00AC\u221A\u0192\u2248\u2206\u00AB\u00BB\u2026\u00A0\u040B\u045B\u040C\u045C\u0455" +
            "\u2013\u2014\u201C\u201D\u2018\u2019\u00F7\u201E\u040E\u045E\u040F\u045F\u2116\u0401\u0451\u044F" +
            "\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0439\u043A\u043B\u043C\u043D\u043E\u043F" +
            "\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044A\u044B\u044C\u044D\u044E\u00A4");

    val oneByte: Boolean get() = high != null

    private val back: Map<Char, Byte> by lazy {
        val m = HashMap<Char, Byte>()
        high?.forEachIndexed { i, c -> m[c] = (i + 128).toByte() }
        m
    }

    /** The character of a single byte; null when it takes several, as in UTF-8. */
    fun charOf(b: Byte): Char? {
        val v = b.toInt() and 0xFF
        return if (v < 128) v.toChar() else high?.get(v - 128)
    }

    override fun decode(bytes: ByteArray, from: Int, to: Int): String {
        val table = high ?: return utf8(bytes, from, to)
        val out = CharArray(to - from)
        for (i in from until to) {
            val v = bytes[i].toInt() and 0xFF
            out[i - from] = if (v < 128) v.toChar() else table[v - 128]
        }
        return String(out)
    }

    private fun utf8(bytes: ByteArray, from: Int, to: Int): String {
        // The platform's decoder is much the faster, and right unless something is broken.
        val quick = String(bytes, from, to - from, Charsets.UTF_8)
        if (quick.indexOf('�') < 0) return quick
        val out = StringBuilder(to - from)
        var i = from
        while (i < to) {
            val b = bytes[i].toInt() and 0xFF
            val length = when {
                b < 0x80 -> 1
                b in 0xC2..0xDF -> 2
                b in 0xE0..0xEF -> 3
                b in 0xF0..0xF4 -> 4
                else -> 0
            }
            var code = if (length > 1) b and (0xFF shr (length + 1)) else b
            var good = length > 0 && i + length <= to
            var k = 1
            while (good && k < length) {
                val c = bytes[i + k].toInt() and 0xFF
                if (c and 0xC0 != 0x80) good = false else code = (code shl 6) or (c and 0x3F)
                k++
            }
            // Over-long forms, surrogates and codes past the end are broken too.
            if (good && length == 3 && (code < 0x800 || code in 0xD800..0xDFFF)) good = false
            if (good && length == 4 && (code < 0x10000 || code > 0x10FFFF)) good = false
            if (good) {
                out.appendCodePoint(code)
                i += length
            } else {
                out.append((0xDC00 + b).toChar())
                i++
            }
        }
        return out.toString()
    }

    override fun byteLength(text: CharSequence, from: Int, to: Int): Int {
        if (oneByte) return to - from
        var n = 0
        var i = from
        while (i < to) {
            val c = text[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> { i++; 4 }
                c.code in 0xDC80..0xDCFF -> 1
                else -> 3
            }
            i++
        }
        return n
    }

    override fun encode(text: String): ByteArray {
        if (high == null) return encodeUtf8(text)
        val out = ByteArray(text.length)
        val bad = LinkedHashSet<Char>()
        for (i in text.indices) {
            val c = text[i]
            if (c.code < 128) out[i] = c.code.toByte() else back[c]?.let { out[i] = it } ?: bad.add(c)
        }
        if (bad.isNotEmpty()) throw CannotEncode(bad.take(8).joinToString(" "))
        return out
    }

    private fun encodeUtf8(text: String): ByteArray {
        val out = ByteArray(byteLength(text, 0, text.length))
        var at = 0
        var i = 0
        while (i < text.length) {
            var code = text[i].code
            if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                code = Character.toCodePoint(text[i], text[i + 1])
                i++
            } else if (code in 0xDC80..0xDCFF) {
                out[at++] = (code and 0xFF).toByte()
                i++
                continue
            } else if (code in 0xD800..0xDFFF) {
                throw CannotEncode("HALF A CHARACTER")
            }
            if (code < 0x80) {
                out[at++] = code.toByte()
            } else {
                val more = if (code < 0x800) 1 else if (code < 0x10000) 2 else 3
                out[at++] = ((0xF00 shr (more + 1) and 0xFF) or (code shr (6 * more))).toByte()
                for (k in more - 1 downTo 0) out[at++] = (0x80 or (code shr (6 * k) and 0x3F)).toByte()
            }
            i++
        }
        return out
    }

    fun next(): Encoding = entries[(ordinal + 1) % entries.size]

    companion object {
        /** Russian's commonest small letters: right far more often in the right encoding. */
        private const val COMMON = "оеаинтсрвлкмдпуяыьгзбч"

        /** A first guess from the start of a file; the user can always switch. */
        fun guess(sample: ByteArray): Encoding {
            // Valid UTF-8, allowing for a character cut off at the end of the sample.
            val s = UTF8.decode(sample, 0, sample.size)
            if (s.dropLast(3).none { it.code in 0xDC80..0xDCFF }) return UTF8
            var best = CP1251
            var most = 0
            for (e in listOf(CP1251, CP866, KOI8R, ISO5)) {
                var score = 0
                for (b in sample) {
                    if (b >= 0) continue
                    val c = e.charOf(b)!!
                    val rank = COMMON.indexOf(c)
                    // Small letters outnumber capitals in text, which tells 1251 from KOI8.
                    when {
                        rank >= 0 -> score += if (rank < 10) 3 else 2
                        c !in 'А'..'Я' && c !in 'а'..'я' -> score -= 1
                    }
                }
                if (score > most) {
                    most = score
                    best = e
                }
            }
            return best
        }
    }
}
