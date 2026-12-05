package com.example.datapad.tools

/**
 * The parts of the clock faces that are only arithmetic: the time in words
 * and the binary-coded digits. Pure, unit-tested.
 */
object ClockFaces {

    private val NUMBERS = arrayOf(
        "TWELVE", "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX",
        "SEVEN", "EIGHT", "NINE", "TEN", "ELEVEN", "TWELVE",
    )

    /**
     * The time as a word clock says it, to the nearest five minutes:
     * "IT IS" / "TWENTY FIVE PAST" / "TEN". [hour] is 0..23.
     */
    fun words(hour: Int, minute: Int): List<String> {
        val five = ((minute + 2) / 5) % 12 // nearest five minutes, 0..11
        val carry = if (minute >= 58) 1 else 0 // 10:58 says ELEVEN O'CLOCK
        val past = five <= 6 && !(five == 0 && carry == 1)
        val h = (hour + carry + (if (five > 6) 1 else 0)) % 12
        val name = NUMBERS[h]
        val lead = when (if (five > 6) 12 - five else five) {
            1 -> "FIVE"
            2 -> "TEN"
            3 -> "QUARTER"
            4 -> "TWENTY"
            5 -> "TWENTY FIVE"
            6 -> "HALF"
            else -> null
        }
        return when {
            lead == null -> listOf("IT IS", name, "O'CLOCK")
            past -> listOf("IT IS", "$lead PAST", name)
            else -> listOf("IT IS", "$lead TO", name)
        }
    }

    /** Hours, minutes and seconds as six decimal digits, the columns of a binary-coded clock. */
    fun bcd(hour: Int, minute: Int, second: Int): IntArray =
        intArrayOf(hour / 10, hour % 10, minute / 10, minute % 10, second / 10, second % 10)

    /** 0..23 to 1..12. */
    fun twelve(hour: Int): Int = if (hour % 12 == 0) 12 else hour % 12
}
