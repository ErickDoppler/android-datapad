package com.example.datapad.desk

import org.json.JSONArray
import org.json.JSONObject
import com.example.datapad.saver.SaverConfig

/** Everything Save All writes: the global symbol size, the layout as last edited, the colours. */
data class DesktopState(
    val symbolSp: Float = DEFAULT_SYMBOL_SP,
    /** Null until the first grid exists: the blank desktop is made at the screen's size. */
    val layout: Layout? = null,
    /** Colours chosen in SETTINGS. */
    val theme: Theme = Theme(),
    /** The screensaver chosen in SETTINGS. */
    val saver: SaverConfig = SaverConfig(),
    /** The looks chosen in ADD COOLNESS. */
    val cool: Coolness = Coolness(),
    /** What the desktop is called (the ready-made one it began as, or the save it was loaded from); empty when unknown. */
    val name: String = "",
) {
    companion object {
        const val DEFAULT_SYMBOL_SP = 14f
        const val MIN_SYMBOL_SP = 8f
        const val MAX_SYMBOL_SP = 40f
    }
}

/**
 * One JSON blob per desktop. The cell owners are run-length encoded
 * ("0*120,3*7,...") so a 49 x 53 grid stays a few hundred bytes. A tool's config
 * is stored as a JSON object, not a string, so the file stays readable.
 */
object DesktopJson {
    const val FORMAT = 1

    fun write(state: DesktopState): String {
        val o = JSONObject()
        o.put("format", FORMAT)
        o.put("symbolSp", state.symbolSp.toDouble())
        state.layout?.let { o.put("layout", writeLayout(it)) }
        o.put("theme", state.theme.toJson())
        o.put("saver", state.saver.toJson())
        o.put("cool", state.cool.toJson())
        if (state.name.isNotEmpty()) o.put("name", state.name)
        return o.toString(1)
    }

    /** Null when [text] is not a desktop this version understands. Never throws. */
    fun read(text: String): DesktopState? = try {
        val o = JSONObject(text)
        if (o.optInt("format", -1) != FORMAT) {
            null
        } else {
            val sp = o.optDouble("symbolSp", DesktopState.DEFAULT_SYMBOL_SP.toDouble()).toFloat()
            val layoutJson = o.optJSONObject("layout")
            val layout = layoutJson?.let { readLayout(it) }
            when {
                layoutJson != null && layout == null -> null // present but broken
                !sp.isFinite() -> null
                else -> DesktopState(
                    sp.coerceIn(DesktopState.MIN_SYMBOL_SP, DesktopState.MAX_SYMBOL_SP), layout,
                    Theme.fromJson(o.optJSONObject("theme")),
                    SaverConfig.fromJson(o.optJSONObject("saver")),
                    Coolness.fromJson(o.optJSONObject("cool")),
                    o.optString("name"),
                )
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun writeLayout(l: Layout): JSONObject {
        val o = JSONObject()
        o.put("cols", l.cols)
        o.put("rows", l.rows)
        o.put("nextId", l.nextId)
        o.put("cells", encodeRuns(l.ownersCopy()))
        val arr = JSONArray()
        for (a in l.areas) {
            val ao = JSONObject()
            ao.put("id", a.id)
            ao.put("parent", a.parent)
            ao.put("tool", a.tool ?: JSONObject.NULL)
            ao.put("zoom", a.zoom.toDouble())
            ao.put("config", try { JSONObject(a.config) } catch (e: Exception) { JSONObject() })
            ao.put("power", a.power.id)
            if (a.turn != 0) ao.put("turn", a.turn)
            a.look?.let { ao.put("look", it.toJson()) }
            a.triggers?.let { t -> ao.put("triggers", JSONArray(t.map { it.id }.sorted())) }
            arr.put(ao)
        }
        o.put("areas", arr)
        return o
    }

    private fun readLayout(o: JSONObject): Layout? {
        val cols = o.getInt("cols")
        val rows = o.getInt("rows")
        if (cols <= 0 || rows <= 0 || cols.toLong() * rows > 1_000_000) return null
        val owners = decodeRuns(o.getString("cells"), cols * rows) ?: return null
        val arr = o.getJSONArray("areas")
        val areas = ArrayList<Area>(arr.length())
        for (i in 0 until arr.length()) {
            val ao = arr.getJSONObject(i)
            val zoom = ao.optDouble("zoom", 1.0).toFloat()
            if (!zoom.isFinite() || zoom <= 0f) return null
            areas += Area(
                id = ao.getInt("id"),
                parent = ao.optInt("parent", -1),
                tool = if (ao.isNull("tool")) null else ao.getString("tool"),
                zoom = zoom.coerceIn(Area.MIN_ZOOM, Area.MAX_ZOOM),
                config = (ao.optJSONObject("config") ?: JSONObject()).toString(),
                power = Power.of(ao.optString("power", Power.RUN.id)),
                turn = ao.optInt("turn", 0).let { if (it in 0..3) it else 0 },
                look = AreaLook.fromJson(ao.optJSONObject("look")),
                // Unknown trigger ids (from a newer version) are dropped, not fatal.
                triggers = ao.optJSONArray("triggers")?.let { t ->
                    (0 until t.length()).mapNotNull { Trigger.of(t.optString(it)) }.toSet()
                },
            )
        }
        return Layout.of(cols, rows, owners, areas, o.getInt("nextId"))
    }

    fun encodeRuns(cells: IntArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < cells.size) {
            var j = i
            while (j < cells.size && cells[j] == cells[i]) j++
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(cells[i]).append('*').append(j - i)
            i = j
        }
        return sb.toString()
    }

    /** Null unless the runs are well formed and add up to exactly [size] cells. */
    fun decodeRuns(text: String, size: Int): IntArray? {
        val out = IntArray(size)
        var n = 0
        if (text.isEmpty()) return if (size == 0) out else null
        for (run in text.split(',')) {
            val star = run.indexOf('*')
            if (star <= 0) return null
            val id = run.substring(0, star).toIntOrNull() ?: return null
            val count = run.substring(star + 1).toIntOrNull() ?: return null
            if (id < 0 || count <= 0 || n + count > size) return null
            out.fill(id, n, n + count)
            n += count
        }
        return if (n == size) out else null
    }
}
