package com.example.datapad.files

/** Bytes as characters and back, so that every byte survives the round trip. */
interface Codec {
    fun decode(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): String

    /** How many bytes the characters [from] until [to] of a decoded string came from. */
    fun byteLength(text: CharSequence, from: Int, to: Int): Int

    /** @throws CannotEncode rather than writing question marks. */
    fun encode(text: String): ByteArray
}

/** Typed characters the chosen encoding has no byte for. */
class CannotEncode(val characters: String) : Exception("NOT IN THIS ENCODING: $characters")

/** One character per byte, for searching in HEX. */
object RawBytes : Codec {
    override fun decode(bytes: ByteArray, from: Int, to: Int) = String(bytes, from, to - from, Charsets.ISO_8859_1)

    override fun byteLength(text: CharSequence, from: Int, to: Int) = to - from

    override fun encode(text: String): ByteArray {
        val bad = text.filter { it.code > 255 }
        if (bad.isNotEmpty()) throw CannotEncode(bad.take(8))
        return text.toByteArray(Charsets.ISO_8859_1)
    }
}
