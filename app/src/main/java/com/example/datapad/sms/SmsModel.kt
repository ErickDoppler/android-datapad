package com.example.datapad.sms

import java.util.Locale

/** One text message, from the phone's message store or from the datapad's own outbox. */
data class Msg(
    val address: String,
    val body: String,
    val date: Long,
    /** Telephony.Sms.MESSAGE_TYPE_*: 1 received, 2 sent, 5 failed, 6 queued; 4 is still going out. */
    val type: Int,
) {
    val incoming: Boolean get() = type == 1
}

/** A conversation: every message to or from one number, newest last. */
class Conversation(val key: String, val address: String, val messages: List<Msg>) {
    val last: Msg get() = messages.last()
}

/** Pure parts of the SMS tool, tested without a phone. */
object SmsModel {

    /**
     * What makes two addresses the same correspondent: the last nine digits of a
     * number, so +380501234567 and 0501234567 meet; a sender that is a name
     * (a bank, a shop) is its own name in capitals.
     */
    fun keyOf(address: String): String {
        val digits = address.filter { it.isDigit() }
        val letters = address.any { it.isLetter() }
        if (letters || digits.length < 3) return address.trim().uppercase(Locale.US)
        return digits.takeLast(9)
    }

    /** Groups messages into conversations, the one with the newest message first. */
    fun conversations(msgs: List<Msg>): List<Conversation> {
        val by = LinkedHashMap<String, MutableList<Msg>>()
        for (m in msgs.sortedBy { it.date }) by.getOrPut(keyOf(m.address)) { ArrayList() }.add(m)
        return by.map { (k, v) ->
            // Show the address as the other party wrote it; a "+" number reads best.
            val shown = v.map { it.address }.firstOrNull { it.startsWith("+") } ?: v.last().address
            Conversation(k, shown, v)
        }.sortedByDescending { it.last.date }
    }

    /**
     * A number to send to, tidied (spaces, dashes and brackets dropped), or null when
     * it is not one: 3 to 15 digits with at most one leading plus. Names are not
     * numbers; the tool answers a name, it never sends to one.
     */
    fun cleanNumber(text: String): String? {
        val t = text.filter { !it.isWhitespace() && it != '-' && it != '(' && it != ')' && it != '.' }
        if (t.isEmpty()) return null
        val plus = t.startsWith("+")
        val digits = if (plus) t.substring(1) else t
        if (digits.length !in 3..15 || !digits.all { it.isDigit() }) return null
        return (if (plus) "+" else "") + digits
    }

    /** Breaks [text] into lines no wider than [maxWidth] by [measure]; long words are cut. */
    fun wrap(text: String, maxWidth: Float, measure: (String) -> Float): List<String> {
        val out = ArrayList<String>()
        for (para in text.replace("\r", "").split('\n')) {
            var line = ""
            for (word in para.split(' ')) {
                var w = word
                val joined = if (line.isEmpty()) w else "$line $w"
                if (measure(joined) <= maxWidth) {
                    line = joined
                    continue
                }
                if (line.isNotEmpty()) {
                    out.add(line)
                    line = ""
                }
                // A word wider than the line is cut where it no longer fits.
                while (measure(w) > maxWidth && w.length > 1) {
                    var n = w.length - 1
                    while (n > 1 && measure(w.substring(0, n)) > maxWidth) n--
                    out.add(w.substring(0, n))
                    w = w.substring(n)
                }
                line = w
            }
            out.add(line)
        }
        return out
    }

    /** How many parts a text of [length] characters goes out in (GSM-7: 160, then 153 each). */
    fun partsFor(length: Int): Int = if (length <= 160) 1 else (length + 152) / 153
}
