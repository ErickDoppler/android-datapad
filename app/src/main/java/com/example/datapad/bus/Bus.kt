package com.example.datapad.bus

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * How areas talk to each other.
 *
 *  - **Values**: a tool publishes named values under its area ("3.level" = 87).
 *    The latest value of every name is kept, so a BASIC program or a newly
 *    placed tool can read it at once; subscribers hear every change.
 *  - **Commands**: one area tells another to do something ("play" with a file),
 *    e.g. a playlist driving a media player in another area.
 *
 * Publish and command from any thread. Every delivery goes through [post]
 * (the main thread in the app, direct in tests), so listeners never run on a
 * sensor or audio thread and never block it. Pure Kotlin.
 */
class Bus(private val post: (Runnable) -> Unit) {

    fun interface Listener {
        fun onValue(area: Int, name: String, value: Any)
    }

    fun interface CommandHandler {
        fun onCommand(name: String, args: Map<String, Any?>)
    }

    private class Sub(val area: Int?, val name: String?, val listener: Listener)

    private val values = ConcurrentHashMap<String, Any>()
    private val subs = CopyOnWriteArrayList<Sub>()
    private val handlers = ConcurrentHashMap<Int, CommandHandler>()

    fun publish(area: Int, name: String, value: Any) {
        val key = key(area, name)
        if (values.put(key, value) == value) return // unchanged: nobody needs telling
        for (s in subs) {
            if ((s.area == null || s.area == area) && (s.name == null || s.name == name)) {
                post(Runnable { if (subs.contains(s)) s.listener.onValue(area, name, value) })
            }
        }
    }

    fun value(area: Int, name: String): Any? = values[key(area, name)]

    /** Every current value, keyed "area.name", sorted. For pickers and BASIC. */
    fun snapshot(): Map<String, Any> = values.toSortedMap()

    /** Null [area] or [name] matches any. Close the result to unsubscribe. */
    fun subscribe(area: Int?, name: String?, listener: Listener): AutoCloseable {
        val s = Sub(area, name, listener)
        subs += s
        return AutoCloseable { subs -= s }
    }

    /** The area's tool receives commands sent to it. One handler per area. */
    fun handle(area: Int, handler: CommandHandler): AutoCloseable {
        handlers[area] = handler
        return AutoCloseable { handlers.remove(area, handler) }
    }

    /** False when no tool in [area] takes commands. */
    fun command(area: Int, name: String, args: Map<String, Any?> = emptyMap()): Boolean {
        val h = handlers[area] ?: return false
        post(Runnable { if (handlers[area] === h) h.onCommand(name, args) })
        return true
    }

    /** Forget an area's values (its tool was removed or replaced). */
    fun clearArea(area: Int) {
        val prefix = "$area."
        values.keys.removeIf { it.startsWith(prefix) }
    }

    private fun key(area: Int, name: String) = "$area.$name"
}
