package com.example.datapad.files

/**
 * A piece of a file as the text field gets it, remembering how it was written
 * so that saving changes only what the user changed: the line ends and the byte
 * order mark go back as they were. Pure, tested.
 */
class TextFile private constructor(
    /** With plain "\n" line ends. */
    val text: String,
    val encoding: Encoding,
    val crlf: Boolean,
    val bom: Boolean,
) {
    /** @throws CannotEncode for characters [encoding] does not have. */
    fun encode(edited: String): ByteArray = encode(edited, encoding, crlf, bom)

    /** Where in [text] the byte at [offset] of the original [bytes] is. */
    fun charAt(bytes: ByteArray, offset: Int): Int {
        var s = encoding.decode(bytes, 0, offset.coerceIn(0, bytes.size))
        if (crlf) s = s.replace("\r\n", "\n")
        return (s.length - if (bom && s.isNotEmpty()) 1 else 0).coerceIn(0, text.length)
    }

    companion object {
        private const val BOM = "﻿"

        /** [text] with plain "\n" ends, written the way a file was. @throws CannotEncode */
        fun encode(text: String, encoding: Encoding, crlf: Boolean, bom: Boolean): ByteArray {
            val body = if (crlf) text.replace("\n", "\r\n") else text
            return encoding.encode(if (bom) BOM + body else body)
        }

        /** Zero bytes mean it is not text. */
        fun binary(sample: ByteArray): Boolean = sample.any { it == 0.toByte() }

        /** [atStart]: these bytes begin the file, where a byte order mark may be. [otherwise]: the line end of a piece that has none. */
        fun of(bytes: ByteArray, encoding: Encoding, atStart: Boolean = true, otherwise: Boolean = false): TextFile {
            var s = encoding.decode(bytes)
            val bom = atStart && s.startsWith(BOM)
            if (bom) s = s.substring(1)
            // Only text that uses CRLF throughout can be given it back faithfully.
            var pairs = 0
            var ends = 0
            for (i in s.indices) {
                if (s[i] != '\n') continue
                ends++
                if (i > 0 && s[i - 1] == '\r') pairs++
            }
            val crlf = if (ends == 0) otherwise else pairs == ends
            if (crlf) s = s.replace("\r\n", "\n")
            return TextFile(s, encoding, crlf, bom)
        }
    }
}
