package com.example.datapad.runner

/**
 * Messages on their way to programs: one box per area, one queue per sender and
 * name. Strings only, and bounded, so a program that is never listened to
 * cannot fill the memory. Safe from any thread. Pure.
 */
class Mail {

    private val boxes = HashMap<Int, LinkedHashMap<String, ArrayDeque<String>>>()

    @Synchronized
    fun post(to: Int, from: Int, name: String, value: String): Boolean {
        val box = boxes.getOrPut(to) { LinkedHashMap() }
        val key = "$from/$name"
        if (key !in box && box.size >= NAMES) return false
        val queue = box.getOrPut(key) { ArrayDeque() }
        // The oldest give way to the newest.
        if (queue.size >= DEPTH) queue.removeFirst()
        queue.add(value.take(LONGEST))
        return true
    }

    @Synchronized
    fun take(to: Int, from: Int, name: String): String? = boxes[to]?.get("$from/$name")?.removeFirstOrNull()

    @Synchronized
    fun waiting(to: Int, from: Int): Boolean =
        boxes[to]?.any { it.key.startsWith("$from/") && it.value.isNotEmpty() } == true

    @Synchronized
    fun clear(to: Int) {
        boxes.remove(to)
    }

    companion object {
        const val DEPTH = 100
        const val NAMES = 64
        const val LONGEST = 64 * 1024

        /** "area3" or "3"; null for anything else. */
        fun area(id: String): Int? = id.trim().lowercase().removePrefix("area").trim().toIntOrNull()
    }
}
