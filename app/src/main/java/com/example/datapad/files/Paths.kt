package com.example.datapad.files

import com.example.datapad.runner.RamDrive
import java.util.Locale

/** One entry of a folder. */
data class FileItem(
    val name: String,
    val isDir: Boolean,
    val size: Long = 0,
    val modified: Long = 0,
    val isLink: Boolean = false,
)

/**
 * Addresses, as the browser writes them: "" is the list of places, "/..." is
 * this device, "\\host\share\..." a Windows or Samba share. Pure, tested.
 */
object Paths {

    const val PLACES = ""

    fun isNet(p: String) = p.startsWith("\\\\")

    /** A server with no share named: what it holds is the list of its shares. */
    fun isServer(p: String) = isNet(p) && netParts(p).second.isEmpty()

    private fun sep(p: String) = if (isNet(p)) "\\" else "/"

    /** What the user typed as a location, tidied; null when it names no folder. */
    fun normalise(input: String): String? {
        var s = input.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("\\\\") || s.startsWith("//") || s.startsWith("smb:", true)) {
            if (s.startsWith("smb:", true)) s = s.substring(4)
            val parts = s.replace('/', '\\').split('\\').filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.any { it == "." || it == ".." }) return null
            return "\\\\" + parts.joinToString("\\")
        }
        if (!s.startsWith("/")) return null
        val out = ArrayList<String>()
        for (p in s.split('/')) {
            when (p) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                else -> out += p
            }
        }
        return "/" + out.joinToString("/")
    }

    /** Host, share and the path inside the share ("" at its top). */
    fun netParts(p: String): Triple<String, String, String> {
        val parts = p.removePrefix("\\\\").split('\\')
        return Triple(parts[0], parts.getOrElse(1) { "" }, parts.drop(2).joinToString("\\"))
    }

    fun child(dir: String, name: String): String =
        if (dir.endsWith(sep(dir))) dir + name else dir + sep(dir) + name

    /** One level up; [PLACES] above the top of a drive or share. */
    fun parent(p: String): String {
        if (p == PLACES || p == "/" || p == RamDrive.ROOT) return PLACES
        if (isNet(p)) {
            val parts = p.removePrefix("\\\\").split('\\')
            return if (parts.size <= 1) PLACES else "\\\\" + parts.dropLast(1).joinToString("\\")
        }
        val cut = p.lastIndexOf('/')
        return if (cut <= 0) "/" else p.substring(0, cut)
    }

    /**
     * Where ".." leads. [tops] are the tops of the device's drives: above them
     * are only system folders nobody can read, so it goes to [PLACES].
     */
    fun up(p: String, tops: Collection<String>): String = if (p in tops) PLACES else parent(p)

    fun name(p: String): String = p.substringAfterLast(sep(p))

    /** Why [name] cannot be a file's name, or null when it can. A share also refuses what Windows does. */
    fun badName(name: String, net: Boolean): String? = when {
        name.isEmpty() || name == "." || name == ".." -> "NOT A NAME"
        name.any { it == '/' || it == '\\' || it == '\u0000' } -> "A NAME HAS NO SLASHES"
        net && name.any { it in "<>:\"|?*" || it.code < 32 } -> "A SHARE REFUSES < > : \" | ? *"
        else -> null
    }

    /** The last two levels, for a pane's header. */
    fun label(p: String): String {
        if (p == PLACES) return "PLACES"
        if (p == RamDrive.ROOT) return "PROGRAM DRIVE"
        val s = sep(p)
        val parts = p.split(s).filter { it.isNotEmpty() }
        if (parts.size <= 2) return p
        return "...$s" + parts.takeLast(2).joinToString(s)
    }

    /** True when [path] is [dir] or lies inside it. Names compare as shares and shared storage do: without case. */
    fun inside(path: String, dir: String): Boolean =
        path.equals(dir, true) || path.startsWith(if (dir.endsWith(sep(dir))) dir else dir + sep(dir), true)

    /** "532", "1.2K", "29M", "3.4G". */
    fun shortSize(bytes: Long): String {
        if (bytes < 1000) return bytes.toString()
        var v = bytes.toDouble()
        var unit = -1
        do { v /= 1024; unit++ } while (v >= 999.5 && unit < 3)
        val text = if (v < 9.95) String.format(Locale.US, "%.1f", v).removeSuffix(".0")
        else Math.round(v).toString()
        return text + "KMGT"[unit]
    }

    /** "1,234,567 B". */
    fun fullSize(bytes: Long): String = String.format(Locale.US, "%,d B", bytes)

    /** The extension in lower case, without the dot; "" for none. A leading dot is not one. */
    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) "" else name.substring(dot + 1).lowercase(Locale.US)
    }
}

enum class SortKey(val label: String) { NAME("NAME"), EXT("EXT"), SIZE("SIZE") }

/** Folders first, then files. Name and extension run A to Z, size biggest first; [reverse] turns it round. */
fun sortItems(items: List<FileItem>, key: SortKey, reverse: Boolean): List<FileItem> {
    val byName = Comparator<FileItem> { a, b -> a.name.compareTo(b.name, ignoreCase = true) }
    var order = when (key) {
        SortKey.NAME -> byName
        SortKey.EXT -> compareBy<FileItem> { if (it.isDir) "" else Paths.extension(it.name) }.then(byName)
        SortKey.SIZE -> compareByDescending<FileItem> { if (it.isDir) 0 else it.size }.then(byName)
    }
    if (reverse) order = order.reversed()
    return items.sortedWith(compareBy<FileItem> { !it.isDir }.then(order))
}

/** What a double tap does with a file. */
enum class FileKind {
    AUDIO, VIDEO, IMAGE, TEXT, BASIC, OTHER;

    companion object {
        private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "mid", "midi", "amr", "mod", "s3m", "xm", "it")
        private val VIDEO_EXT = setOf("mp4", "m4v", "3gp", "mkv", "webm")
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp")
        private val TEXT_EXT = setOf(
            "txt", "md", "log", "csv", "tsv", "json", "xml", "ini", "cfg", "conf", "yml", "yaml", "toml",
            "properties", "sh", "bat", "cmd", "ps1", "py", "js", "kt", "kts", "java", "c", "h", "cpp", "hpp",
            "rs", "go", "html", "htm", "css", "sql", "srt", "nmea", "gpx",
        )

        fun of(name: String): FileKind = if (name.equals("go.mod", true)) TEXT else when (Paths.extension(name)) {
            "bas" -> BASIC
            in AUDIO_EXT -> AUDIO
            in VIDEO_EXT -> VIDEO
            in IMAGE_EXT -> IMAGE
            in TEXT_EXT -> TEXT
            else -> OTHER
        }
    }
}
