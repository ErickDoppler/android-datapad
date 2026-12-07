package com.example.datapad.code

import com.example.datapad.files.Encoding
import com.example.datapad.files.Paths
import com.example.datapad.files.TextFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One tab: a text being worked on. [text] is what is in the editor and [base]
 * what its file held when last read or saved; the two differ while there is
 * something to save. Line ends are plain "\n" here.
 */
class Tab(val id: Int) {
    /** Null until it has a file. */
    var path: String? = null
    var name = "NEW"

    /** Null for a new space whose language is not picked yet. */
    var dialect: Dialect? = null
    var encoding = Encoding.UTF8
    var crlf = false
    var bom = false
    var text = ""
    var base = ""
    var cursor = 0
    var scrollX = 0
    var scrollY = 0

    val dirty: Boolean get() = text != base

    /** The bytes [text] is written as. */
    fun bytes(): ByteArray = TextFile.encode(text, encoding, crlf, bom)

    /** Takes in the file at [at] as read: it is what is saved now. */
    fun load(at: String, file: TextFile) {
        path = at
        name = Paths.name(at)
        encoding = file.encoding
        crlf = file.crlf
        bom = file.bom
        text = file.text
        base = file.text
        cursor = cursor.coerceIn(0, text.length)
    }
}

/** The open tabs and which one is in front. */
class Workspace(val tabs: MutableList<Tab> = ArrayList(), var active: Int = 0) {

    val current: Tab? get() = tabs.getOrNull(active)

    /** A new empty space, put in front. */
    fun add(): Tab {
        val tab = Tab((tabs.maxOfOrNull { it.id } ?: 0) + 1)
        tabs.add(tab)
        active = tabs.size - 1
        return tab
    }

    fun close(tab: Tab) {
        val at = tabs.indexOf(tab)
        if (at < 0) return
        tabs.removeAt(at)
        if (active > at) active--
        active = active.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    }

    /** "untitled1.ino", counting past the names in use. */
    fun untitled(dialect: Dialect): String {
        var n = 1
        while (tabs.any { it.name.equals("untitled$n.${dialect.extension}", true) }) n++
        return "untitled$n.${dialect.extension}"
    }
}

/**
 * Keeps the workspace in the datapad's own folder, so leaving loses nothing.
 * The user's files are never written here: only copies. Pure, tested.
 */
class WorkspaceStore(private val dir: File) {

    private var frozen = false

    /** What is already on disk, so an unchanged text is not written again. */
    private val written = HashMap<String, String>()

    private val index get() = File(dir, "workspace.json")

    @Synchronized
    fun load(): Workspace {
        val ws = Workspace()
        val o = try {
            JSONObject(index.readText())
        } catch (_: Exception) {
            return ws
        }
        val list = o.optJSONArray("tabs") ?: JSONArray()
        for (i in 0 until list.length()) {
            val t = list.optJSONObject(i) ?: continue
            val tab = Tab(t.optInt("id", i + 1))
            tab.name = t.optString("name", "NEW")
            tab.path = t.optString("path").ifEmpty { null }
            tab.dialect = Dialect.byId(t.optString("dialect"))
            tab.encoding = Encoding.entries.firstOrNull { it.name == t.optString("encoding") } ?: Encoding.UTF8
            tab.crlf = t.optBoolean("crlf")
            tab.bom = t.optBoolean("bom")
            tab.cursor = t.optInt("cursor")
            tab.scrollX = t.optInt("scrollX")
            tab.scrollY = t.optInt("scrollY")
            tab.text = read("${tab.id}.txt") ?: ""
            tab.base = if (t.optBoolean("dirty")) read("${tab.id}.base") ?: "" else tab.text
            ws.tabs.add(tab)
        }
        ws.active = o.optInt("active").coerceIn(0, (ws.tabs.size - 1).coerceAtLeast(0))
        return ws
    }

    @Synchronized
    fun save(ws: Workspace) {
        if (frozen) return
        dir.mkdirs()
        val list = JSONArray()
        val keep = hashSetOf(index.name)
        for (tab in ws.tabs) {
            put("${tab.id}.txt", tab.text)
            keep.add("${tab.id}.txt")
            if (tab.dirty) {
                put("${tab.id}.base", tab.base)
                keep.add("${tab.id}.base")
            }
            list.put(
                JSONObject()
                    .put("id", tab.id).put("name", tab.name).put("path", tab.path ?: "")
                    .put("dialect", tab.dialect?.id ?: "").put("encoding", tab.encoding.name)
                    .put("crlf", tab.crlf).put("bom", tab.bom).put("dirty", tab.dirty)
                    .put("cursor", tab.cursor).put("scrollX", tab.scrollX).put("scrollY", tab.scrollY),
            )
        }
        // The texts first, then the list that names them.
        replace(index, JSONObject().put("active", ws.active).put("tabs", list).toString().toByteArray())
        for (f in dir.listFiles().orEmpty()) {
            if (f.name !in keep) {
                f.delete()
                written.remove(f.name)
            }
        }
    }

    /** From here on nothing is written (ZZZ). */
    @Synchronized
    fun freeze() {
        frozen = true
    }

    private fun read(name: String): String? = try {
        Encoding.UTF8.decode(File(dir, name).readBytes()).also { written[name] = it }
    } catch (_: Exception) {
        null
    }

    private fun put(name: String, text: String) {
        val file = File(dir, name)
        if (written[name] == text && file.exists()) return
        replace(file, Encoding.UTF8.encode(text))
        written[name] = text
    }

    private fun replace(file: File, bytes: ByteArray) {
        val temp = File(dir, file.name + ".new")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }
}
