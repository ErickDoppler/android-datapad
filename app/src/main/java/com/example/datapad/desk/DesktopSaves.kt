package com.example.datapad.desk

import android.util.AtomicFile
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One saved desktop: [name] is what the user sees, [inMenu] puts it in the DESKTOPS selector. */
class SavedDesktop(val id: String, val name: String, val time: Long, val inMenu: Boolean, val state: DesktopState)

/**
 * The desktops the user saved, one JSON file each in `saves/`. A saved desktop is the
 * whole [DesktopState]. Writes are atomic; one that will not parse is skipped. A save
 * whose name equals a ready-made desktop's, once added to the menu, stands in for it there.
 * Main thread; the files are small.
 */
class DesktopSaves(private val dir: File) {

    private var cache: List<SavedDesktop>? = null

    /** Newest first. */
    fun list(): List<SavedDesktop> {
        cache?.let { return it }
        val out = ArrayList<SavedDesktop>()
        for (f in dir.listFiles { x -> x.isFile && x.name.endsWith(".json") }.orEmpty()) {
            read(f)?.let { out += it }
        }
        out.sortByDescending { it.time }
        cache = out
        return out
    }

    fun get(id: String): SavedDesktop? = list().firstOrNull { it.id == id }

    /** The saves shown in the DESKTOPS selector, newest first. */
    fun inMenu(): List<SavedDesktop> = list().filter { it.inMenu }

    /** The menu save that stands in for the ready-made desktop called [name], if any. */
    fun overriding(name: String): SavedDesktop? = inMenu().firstOrNull { it.name.equals(name, true) }

    /** "Launchpad-11-12-26" for [base], numbered when the name is taken. */
    fun nameFor(base: String, now: Long = System.currentTimeMillis()): String {
        val stem = stripDate(base.trim()).ifEmpty { "Desktop" }
        val day = SimpleDateFormat("dd-MM-yy", Locale.US).format(Date(now))
        var name = "$stem-$day"
        var n = 2
        while (taken(name, null)) name = "$stem-$day-${n++}"
        return name
    }

    /** Saves [state] under [name]; null when it could not be written. */
    fun add(name: String, state: DesktopState, now: Long = System.currentTimeMillis()): SavedDesktop? {
        if (DesktopStore.frozen) return null
        dir.mkdirs()
        var id = "s$now"
        while (File(dir, "$id.json").exists()) id += "x"
        val saved = SavedDesktop(id, name, now, false, state.copy(name = stripDate(name)))
        return if (write(saved)) saved else null
    }

    /** Why not, or null when done. */
    fun rename(id: String, to: String): String? {
        val s = get(id) ?: return "NOT FOUND"
        val name = to.trim()
        if (name.isEmpty()) return "TYPE A NAME"
        if (name.length > MAX_NAME) return "TOO LONG"
        if (name.any { !(it.isLetterOrDigit() || it in " -_.") }) return "LETTERS, DIGITS, - _ . ONLY"
        if (taken(name, id)) return "NAME IN USE"
        return if (write(SavedDesktop(s.id, name, s.time, s.inMenu, s.state))) null else "CANNOT WRITE"
    }

    fun setInMenu(id: String, on: Boolean): Boolean {
        val s = get(id) ?: return false
        return write(SavedDesktop(s.id, s.name, s.time, on, s.state))
    }

    fun delete(id: String): Boolean {
        if (DesktopStore.frozen) return false
        val ok = File(dir, "$id.json").delete()
        cache = null
        return ok
    }

    private fun taken(name: String, except: String?) = list().any { it.name.equals(name, true) && it.id != except }

    private fun write(s: SavedDesktop): Boolean {
        if (DesktopStore.frozen) return false
        val f = AtomicFile(File(dir, "${s.id}.json"))
        val out = try { f.startWrite() } catch (e: Exception) { Log.w(TAG, "cannot write $e"); return false }
        return try {
            val o = JSONObject().put("format", 1).put("name", s.name).put("time", s.time).put("inMenu", s.inMenu)
                .put("desktop", JSONObject(DesktopJson.write(s.state)))
            out.write(o.toString(1).toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
            cache = null
            true
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "cannot write $e")
            false
        }
    }

    private fun read(f: File): SavedDesktop? = try {
        val o = JSONObject(f.readText(Charsets.UTF_8))
        val state = DesktopJson.read(o.getJSONObject("desktop").toString())
        if (o.optInt("format") != 1 || state == null) null
        else SavedDesktop(f.name.removeSuffix(".json"), o.getString("name"), o.optLong("time"), o.optBoolean("inMenu"), state)
    } catch (e: Exception) {
        Log.w(TAG, "${f.name} is not a saved desktop: $e")
        null
    }

    companion object {
        private const val TAG = "DesktopSaves"
        const val MAX_NAME = 40
        private val DATE = Regex("-\\d\\d-\\d\\d-\\d\\d(-\\d+)?$")

        /** "Launchpad-11-12-26-2" -> "Launchpad". */
        fun stripDate(name: String): String = name.replace(DATE, "")

        /** Display form of a ready-made desktop's name: LAUNCHPAD -> Launchpad. */
        fun title(name: String): String =
            name.lowercase(Locale.US).split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    }
}
