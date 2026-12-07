package com.example.datapad.runner

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.example.datapad.DatapadApp
import java.io.File
import java.io.InputStream

/** What a runner area asks the desktop window to show. */
sealed class RunnerRequest {
    class Open(val picked: (String) -> Unit) : RunnerRequest()
    class Dump(val sandbox: Sandbox) : RunnerRequest()
    class Browse(val drive: RamDrive) : RunnerRequest()
    class Edit(val path: String) : RunnerRequest()
}

/**
 * The process-wide side of the runner: it makes the sandboxes (at most
 * [MOST]) and is their only way out: the messages, the other tools' published
 * values, sound and sensors. Made on the main thread.
 */
class RunnerHub(private val app: DatapadApp) : SandboxHost {

    private val main = Handler(Looper.getMainLooper())
    private val sandboxes = java.util.concurrent.ConcurrentHashMap<Int, Sandbox>()
    private val mail = Mail()
    private val tones = Tones()
    private val feed = SensorFeed(app)
    private val locks = HashMap<Int, PowerManager.WakeLock>()
    private val prefs = app.getSharedPreferences("runner", Context.MODE_PRIVATE)

    /** Which tool each area holds, kept for programs to ask about from their own threads. */
    @Volatile
    private var areas: List<Pair<Int, String>> = emptyList()

    /** All the RAM drives together: a twentieth of the device's memory. */
    override val pool = DrivePool(
        ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem / 20,
    )

    override val glyphs: Glyphs = FontGlyphs()

    init {
        app.desktop.addListener(::look)
        look()
    }

    private fun look() {
        areas = app.desktop.layout?.areas.orEmpty().mapNotNull { a -> a.tool?.let { a.id to it } }
    }

    /** The sandbox of [area], or null when [MOST] others already hold programs. */
    fun sandbox(area: Int): Sandbox? {
        sandboxes[area]?.let { return it }
        if (sandboxes.size >= MOST) return null
        return Sandbox(area, this).also { sandboxes[area] = it }
    }

    fun drop(area: Int) {
        sandboxes.remove(area)?.destroy()
        mail.clear(area)
        tones.release(area)
        feed.release(area)
        locks.remove(area)?.let { if (it.isHeld) it.release() }
    }

    /** Where OPEN starts: the folder last used, or the examples. */
    var folder: String
        get() = prefs.getString("folder", null) ?: Examples.folder(app)?.path ?: ""
        set(value) = prefs.edit().putString("folder", value).apply()

    // ------------------------------------------------------------ SandboxHost

    override fun open(path: String): InputStream =
        if (path.startsWith("\\\\")) app.files.fs(path).read(path) else File(path).inputStream()

    override fun post(what: () -> Unit) {
        main.post(what)
    }

    override fun awake(area: Int, on: Boolean) {
        val lock = locks.getOrPut(area) {
            app.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "datapad:runner$area")
                .apply { setReferenceCounted(false) }
        }
        if (on) lock.acquire(LONGEST_MS) else if (lock.isHeld) lock.release()
    }

    override fun quiet(area: Int) {
        tones.release(area)
        feed.release(area)
    }

    override fun world(area: Int): World = object : World {
        override val myArea = "area$area"

        override fun areas(type: String): List<String> {
            val wanted = type.trim().lowercase()
            return areas.filter { wanted.isEmpty() || it.second == wanted }.sortedBy { it.first }.map { "area${it.first}" }
        }

        override fun value(area: String, name: String): String {
            val id = Mail.area(area) ?: return ""
            return app.bus.value(id, name)?.toString() ?: ""
        }

        override fun send(area: String, name: String, value: String): Boolean {
            val id = Mail.area(area) ?: return false
            val tool = areas.firstOrNull { it.first == id }?.second ?: return false
            return if (tool == RUNNER) mail.post(id, ownId, name, value)
            else app.bus.command(id, name, mapOf("value" to value))
        }

        private val ownId = area

        override fun receive(area: String, name: String): String {
            val id = Mail.area(area) ?: return ""
            mail.take(ownId, id, name)?.let { return it }
            // A tool does not write letters: what it has published is its answer.
            return if (areas.any { it.first == id && it.second == RUNNER }) "" else value(area, name)
        }

        override fun pending(area: String): Boolean = Mail.area(area)?.let { mail.waiting(ownId, it) } == true

        override fun sensor(name: String): Double = feed.read(ownId, name)

        override fun tone(hz: Double, millis: Int, wave: String) = tones.play(ownId, hz, millis, wave)

        override fun silence() = tones.release(ownId)
    }

    companion object {
        const val MOST = 10
        const val RUNNER = "runner"
        private const val LONGEST_MS = 12 * 60 * 60_000L
    }
}
