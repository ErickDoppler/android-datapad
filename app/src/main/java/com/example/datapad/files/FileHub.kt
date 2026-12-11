package com.example.datapad.files

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.example.datapad.runner.RamDrive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** A copy, move or delete in progress. It outlives the browser window. */
class Job(val verb: String, val progress: Progress) {
    var outcome: Outcome? = null
}

/**
 * The file browser's process-wide parts: the two kinds of file system, the
 * saved sign-ins, the one running job and what the browser remembers (where
 * each pane was, its sorting, the shares visited).
 */
class FileHub(context: Context) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    val auth = NetAuth(app)
    val smb = SmbFs { auth.get(it) }

    /**
     * A program's RAM drive, while its own window has the file browser open on
     * it. Nothing else can reach one.
     */
    var mounted: RamDrive? = null

    fun fs(path: String): FileSys = fs(path, mounted)

    private fun fs(path: String, drive: RamDrive?): FileSys = when {
        RamDrive.isRam(path) -> drive ?: NoFs
        Paths.isNet(path) -> smb
        else -> LocalFs
    }

    /** Listings and other short work. Two threads, so a dead server does not hold up the other pane. */
    val worker = Executors.newFixedThreadPool(2)

    // ---------------------------------------------------------------- the job

    var job: Job? = null
        private set

    /** Told on the main thread when a job ends. */
    var onJobDone: ((Job) -> Unit)? = null

    private val wake = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "datapad:files").apply { setReferenceCounted(false) }

    private var thread: Thread? = null

    /** False when a job is already running. Main thread. */
    fun start(verb: String, work: (FileOps) -> Outcome): Boolean {
        if (job != null) return false
        // A job keeps the drive it started with, should the browser be closed meanwhile.
        val drive = mounted
        val ops = FileOps({ fs(it, drive) })
        val j = Job(verb, ops.progress)
        job = j
        wake.acquire(MAX_MS)
        thread = Thread({
            val outcome = work(ops)
            main.post {
                j.outcome = outcome
                job = null
                if (wake.isHeld) wake.release()
                onJobDone?.invoke(j)
            }
        }, "datapad-files").also { it.start() }
        return true
    }

    /** Stops the job and waits for it to let go of its files (ZZZ). */
    fun shutdown() {
        job?.progress?.cancelled = true
        thread?.join(3000)
        smb.disconnect()
    }

    // ---------------------------------------------------------------- places

    /** The tops of this device's drives: label to path. */
    private fun drives(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        @Suppress("DEPRECATION")
        out += "INTERNAL STORAGE" to Environment.getExternalStorageDirectory().path
        // Every other volume shows up as a second place for the app's own files.
        for (dir in app.getExternalFilesDirs(null).filterNotNull().drop(1)) {
            val root = dir.path.substringBefore("/Android/")
            out += "CARD ${File(root).name}" to root
        }
        return out
    }

    /** Where ".." leads from [path]. */
    fun up(path: String): String = Paths.up(path, drives().map { it.second })

    /** The drives of this device, then the shares visited: label to address. */
    fun places(): List<Pair<String, String>> {
        val out = ArrayList(drives())
        app.getExternalFilesDir(null)?.let { out += "DATAPAD FILES" to it.path }
        com.example.datapad.security.SecureFolder.docs(app)?.let { out += "DOCS" to it.path }
        for (share in shares()) out += share to share
        return out
    }

    fun shares(): List<String> = try {
        val a = JSONArray(prefs.getString(KEY_SHARES, "[]"))
        List(a.length()) { a.getString(it) }
    } catch (_: Exception) {
        emptyList()
    }

    /** Remembers the share of [path] once it has been listed. */
    fun visited(path: String) {
        if (!Paths.isNet(path)) return
        val (host, share, _) = Paths.netParts(path)
        if (share.isEmpty()) return
        val top = "\\\\$host\\$share"
        val all = shares()
        if (all.any { it.equals(top, true) }) return
        prefs.edit().putString(KEY_SHARES, JSONArray(all + top).toString()).apply()
    }

    fun forget(share: String) {
        val left = shares().filterNot { it.equals(share, true) }
        prefs.edit().putString(KEY_SHARES, JSONArray(left).toString()).apply()
        val host = Paths.netParts(share).first
        if (left.none { Paths.netParts(it).first.equals(host, true) }) auth.forget(host)
        smb.disconnect(host)
    }

    // ---------------------------------------------------------------- memory

    /** A folder the next opening of the browser shows in the left pane (a drive just plugged in), once. */
    @Volatile var goTo: String? = null

    class PaneMemory(val path: String, val sort: SortKey, val reverse: Boolean)

    fun pane(index: Int): PaneMemory {
        val o = try { JSONObject(prefs.getString("pane$index", "{}")!!) } catch (_: Exception) { JSONObject() }
        return PaneMemory(
            o.optString("path", Paths.PLACES),
            SortKey.values().firstOrNull { it.name == o.optString("sort") } ?: SortKey.NAME,
            o.optBoolean("reverse"),
        )
    }

    fun remember(index: Int, m: PaneMemory) {
        val o = JSONObject().put("path", m.path).put("sort", m.sort.name).put("reverse", m.reverse)
        prefs.edit().putString("pane$index", o.toString()).apply()
    }

    // ---------------------------------------------------------------- access

    /** Whether the whole of the device's storage may be read and written. */
    fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val NAME = "files"
        private const val KEY_SHARES = "shares"
        private const val MAX_MS = 6 * 60 * 60_000L
    }
}
