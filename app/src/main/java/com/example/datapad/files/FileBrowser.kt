package com.example.datapad.files

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.datapad.DatapadApp
import com.example.datapad.code.Dialect
import com.example.datapad.media.Track
import com.example.datapad.media.tracker.Module
import com.example.datapad.runner.RamDrive
import com.example.datapad.tools.PlayerTool
import com.example.datapad.ui.Look
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The file browser: a two-pane commander over the desktop. It holds the panes
 * and decides what each gesture does; [BrowserView] draws, [Dialogs] asks,
 * [FileHub] does the file work off the main thread.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class FileBrowser(private val activity: Activity) : FrameLayout(activity), BrowserView.Host {

    private val app = activity.application as DatapadApp
    private val hub get() = app.files
    private val look = Look(resources)
    private val panes = listOf(Pane(0), Pane(1))
    private val view = BrowserView(activity, look, panes, this)
    private val dialogs = Dialogs(activity, look) { onActivity() }
    private val viewers = Viewers(activity, look, dialogs)
    private val main = Handler(Looper.getMainLooper())

    override var active = 0
        private set

    /** Told when the user does something, so the screensaver waits. */
    var onActivity: () -> Unit = {}

    /** Opens a source file in the code editor; the second argument is run if the editor will not have it. */
    var onEdit: (String, () -> Unit) -> Unit = { _, refused -> refused() }

    /** Told of a long hold, for the ZZZ trigger. */
    var onLongHold: (Long) -> Unit = {}

    val showing: Boolean get() = visibility == VISIBLE

    /** A video is on: no screensaver over it. */
    val watching: Boolean get() = showing && viewers.watching

    private var message: String? = null
    private var progressShown = false
    private var afterJob: (() -> Unit)? = null
    private val clearMessage = Runnable { message = null; view.invalidate() }

    init {
        visibility = GONE
        addView(view)
        addView(dialogs)
        // The window does not resize for the keyboard; keep the dialogs above it ourselves.
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            dialogs.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
            insets
        }
    }

    // ------------------------------------------------------------- open, close

    fun open() {
        if (showing) return
        look.apply(app.desktop.theme)
        view.recolour()
        visibility = VISIBLE
        hub.onJobDone = ::jobDone
        for (p in panes) {
            val m = hub.pane(p.index)
            p.sort = m.sort
            p.reverse = m.reverse
            if (p.items.isEmpty()) load(p, m.path) else load(p, p.path, keep = p.current?.name)
        }
        hub.goTo?.let {
            hub.goTo = null
            active = 0
            load(panes[0], it)
        }
        view.requestFocus()
        if (hub.job != null) showProgress()
    }

    /** Opened from a program's menu: its RAM drive on the left, to copy to and from. */
    fun openDrive(drive: RamDrive) {
        close()
        hub.mounted = drive
        look.apply(app.desktop.theme)
        view.recolour()
        visibility = VISIBLE
        hub.onJobDone = ::jobDone
        active = 0
        for (p in panes) {
            val m = hub.pane(p.index)
            p.sort = m.sort
            p.reverse = m.reverse
        }
        load(panes[0], RamDrive.ROOT)
        load(panes[1], hub.pane(1).path)
        view.requestFocus()
        if (hub.job != null) showProgress()
    }

    fun close() {
        if (!showing) return
        releaseKeyboard()
        dialogs.clear()
        progressShown = false
        if (hub.mounted == null) {
            for (p in panes) hub.remember(p.index, FileHub.PaneMemory(p.path, p.sort, p.reverse))
        } else {
            // Nothing of the program's drive is left behind in the panes.
            hub.mounted = null
            for (p in panes) {
                p.generation++
                p.path = Paths.PLACES
                p.items = emptyList()
                p.selected.clear()
                p.cursor = 0
                p.scroll = 0f
                p.error = null
            }
        }
        visibility = GONE
        clearCache()
    }

    fun back() {
        if (dialogs.open) dialogs.back() else close()
    }

    fun releaseKeyboard() = dialogs.hideKeyboard()

    /** The code editor above has gone. */
    fun takeFocus() {
        if (showing && !dialogs.open) view.requestFocus()
    }

    /** Back from Android's settings, or from elsewhere: the folders may have changed. */
    fun refresh() {
        if (showing) for (p in panes) load(p, p.path, keep = p.current?.name)
    }

    private fun say(text: String) {
        message = text
        main.removeCallbacks(clearMessage)
        main.postDelayed(clearMessage, 5000)
        view.invalidate()
    }

    // ----------------------------------------------------------------- loading

    private fun load(p: Pane, path: String, keep: String? = null) {
        val generation = ++p.generation
        val same = path == p.path
        p.path = path
        if (!same) {
            p.selected.clear()
            p.items = emptyList()
            p.cursor = 0
            p.scroll = 0f
        }
        p.error = null
        if (path == Paths.PLACES) {
            showPlaces(p, keep)
            return
        }
        p.loading = true
        view.invalidate()
        val fs = hub.fs(path)
        val sort = p.sort
        val reverse = p.reverse
        hub.worker.execute {
            val result = runCatching { sortItems(fs.list(path), sort, reverse) }
            main.post {
                if (p.generation != generation) return@post
                p.loading = false
                val list = result.getOrDefault(emptyList())
                p.items = listOf(FileItem(Pane.UP, true)) + list
                p.selected.retainAll(list.map { it.name }.toSet())
                p.cursor = p.items.indexOfFirst { it.name == keep }.takeIf { it >= 0 }
                    ?: p.cursor.coerceIn(0, p.items.size - 1)
                val e = result.exceptionOrNull()
                if (e == null) {
                    hub.visited(path)
                    if (!Paths.isNet(path) && !RamDrive.isRam(path) && !hub.hasAccess() && !ownFolder(path)) p.error = "LIMITED: ALLOW ACCESS UNDER PLACES"
                    if (keep != null) view.reveal(p)
                } else {
                    p.error = FileOps.reason(e)
                    if (e is AuthNeeded) signIn(e) { load(p, path) }
                    Log.w(TAG, "cannot list: ${e.javaClass.simpleName}: ${e.message}")
                }
                view.invalidate()
            }
        }
    }

    private fun ownFolder(path: String): Boolean {
        val own = activity.getExternalFilesDir(null)?.path ?: return false
        return Paths.inside(path, own)
    }

    private fun showPlaces(p: Pane, keep: String?) {
        p.loading = false
        val places = ArrayList(hub.places())
        if (hub.mounted != null) places.add(0, "PROGRAM DRIVE" to RamDrive.ROOT)
        places += NETWORK to NETWORK
        if (!hub.hasAccess()) places += ALLOW to ALLOW
        p.targets = places.toMap()
        p.items = places.map { FileItem(it.first, true) }
        p.cursor = p.items.indexOfFirst { it.name == keep }.takeIf { it >= 0 } ?: p.cursor.coerceIn(0, p.items.size - 1)
        view.invalidate()
    }

    private fun signIn(e: AuthNeeded, retry: () -> Unit) = signIn(activity, look, dialogs, hub, e, retry)

    // ------------------------------------------------------------- BrowserView

    override fun activate(pane: Pane) {
        if (active != pane.index) message = null
        active = pane.index
        view.invalidate()
    }

    override fun pick(pane: Pane, row: Int) {
        pane.cursor = row
        message = null
        view.invalidate()
    }

    override fun select(pane: Pane, row: Int) {
        val item = pane.items.getOrNull(row) ?: return
        pane.cursor = row
        message = null
        if (pane.path == Paths.PLACES) {
            val target = pane.targets[item.name]
            if (target != null && Paths.isNet(target)) askForget(target)
        } else if (item.name != Pane.UP) {
            if (!pane.selected.remove(item.name)) pane.selected.add(item.name)
        }
        view.invalidate()
    }

    override fun open(pane: Pane, row: Int) {
        val item = pane.items.getOrNull(row) ?: return
        pane.cursor = row
        when {
            pane.path == Paths.PLACES -> when (val target = pane.targets[item.name]) {
                NETWORK -> editPath(pane)
                ALLOW -> askAccess()
                null -> Unit
                else -> load(pane, target)
            }
            item.name == Pane.UP -> {
                val leaving = Paths.name(pane.path)
                val up = hub.up(pane.path)
                load(pane, up, keep = if (up == Paths.PLACES) null else leaving)
            }
            item.isDir -> load(pane, Paths.child(pane.path, item.name))
            else -> openFile(pane, item)
        }
    }

    override fun up(path: String) = hub.up(path)

    override fun editPath(pane: Pane) {
        lateinit var go: () -> Unit
        val box = dialogs.form("GO TO", "GO") { go() }
        dialogs.add(box, dialogs.label("\\\\server\\share  or  /path on this device", look.textDim.color), 6f)
        val field = dialogs.field(if (pane.path == Paths.PLACES) "\\\\" else pane.path, "\\\\server\\share") { go() }
        go = {
            val path = Paths.normalise(field.text.toString())
            if (path == null) {
                field.error = "A SERVER, A SHARE OR /PATH"
            } else {
                dialogs.pop()
                load(pane, path)
            }
        }
        dialogs.add(box, field)
        dialogs.push(box)
        dialogs.focus(field)
    }

    override fun sortBy(pane: Pane, key: SortKey) {
        pane.reverse = pane.sort == key && !pane.reverse
        pane.sort = key
        if (pane.path != Paths.PLACES && pane.items.isNotEmpty()) {
            val on = pane.current?.name
            pane.items = listOf(pane.items[0]) + sortItems(pane.items.drop(1), pane.sort, pane.reverse)
            pane.cursor = pane.items.indexOfFirst { it.name == on }.coerceAtLeast(0)
        }
        hub.remember(pane.index, FileHub.PaneMemory(pane.path, pane.sort, pane.reverse))
        view.invalidate()
    }

    override fun drop(from: Pane, items: List<FileItem>, to: String) = transfer(from.path, items, to, move = false)

    override fun press(button: Button) {
        val p = panes[active]
        val other = panes[1 - active]
        if (button == Button.EXIT) return close()
        if (hub.job != null) return showProgress()
        when (button) {
            Button.VIEW, Button.EDIT -> {
                val item = p.current
                if (p.path == Paths.PLACES || item == null || item.isDir) say("PICK A FILE FIRST")
                else openDoc(p, item, edit = button == Button.EDIT)
            }
            Button.COPY, Button.MOVE -> transfer(p.path, p.marked(), other.path, button == Button.MOVE)
            Button.MKDIR -> makeFolder(p)
            Button.RENAME -> rename(p)
            Button.DELETE -> if (p.path == Paths.PLACES) {
                p.current?.let { c -> p.targets[c.name]?.takeIf(Paths::isNet)?.let(::askForget) }
            } else delete(p, secure = false)
            Button.EXIT -> Unit
        }
    }

    override fun longPress(button: Button) {
        if (button != Button.DELETE) return press(button)
        if (hub.job != null) return showProgress()
        delete(panes[active], secure = true)
    }

    override fun held(ms: Long) = onLongHold(ms)

    override fun info(): Pair<String, Boolean> {
        message?.let { return it to true }
        val p = panes[active]
        if (p.selected.isNotEmpty()) {
            val m = p.marked()
            val folders = m.count { it.isDir }
            return "${m.size} SELECTED   ${Paths.fullSize(m.sumOf { it.size })}" +
                (if (folders > 0) "  + $folders FOLDER${if (folders > 1) "S" else ""}" else "") to true
        }
        val item = p.current ?: return "" to false
        if (p.path == Paths.PLACES) return (p.targets[item.name]?.takeIf { it != item.name } ?: item.name) to false
        if (item.name == Pane.UP) return p.path to false
        val size = if (item.isDir) "<DIR>" else Paths.fullSize(item.size)
        val date = if (item.modified > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(item.modified)) else ""
        return "$size   $date   ${item.name}" to false
    }

    // ----------------------------------------------------------------- actions

    private fun names(items: List<FileItem>): List<String> =
        items.take(5).map { it.name + if (it.isDir) "/" else "" } +
            if (items.size > 5) listOf("... and ${items.size - 5} more") else emptyList()

    private fun count(items: List<FileItem>) = if (items.size == 1) "1 ITEM" else "${items.size} ITEMS"

    private fun transfer(dir: String, items: List<FileItem>, dest: String, move: Boolean) {
        if (hub.job != null) return showProgress()
        val verb = if (move) "MOVE" else "COPY"
        if (items.isEmpty()) return say("SELECT SOMETHING TO $verb")
        if (dir == Paths.PLACES || dest == Paths.PLACES) return say("OPEN A FOLDER IN THE OTHER PANE")
        if (Paths.isServer(dest)) return say("OPEN A SHARE IN THE OTHER PANE")
        if (move && Paths.isServer(dir)) return say("A SHARE CANNOT BE MOVED")
        say("CHECKING...")
        hub.worker.execute {
            // What would stop it, and what is there already.
            val result = runCatching {
                val refusal = FileOps(hub::fs).refusal(dir, items, dest)
                refusal to if (refusal != null) 0 else items.count { hub.fs(dest).info(Paths.child(dest, it.name)) != null }
            }
            main.post {
                if (!showing || dialogs.open) return@post
                message = null
                view.invalidate()
                val (refusal, there) = result.getOrElse { return@post failed(it) { transfer(dir, items, dest, move) } }
                if (refusal != null) return@post say(refusal)
                fun go(overwrite: Boolean) {
                    start(verb) { if (move) it.move(dir, items, dest, overwrite) else it.copy(dir, items, dest, overwrite) }
                }
                val lines = names(items) + "TO ${Paths.label(dest)}"
                if (there == 0) {
                    dialogs.ask("$verb ${count(items)}?", lines, Dialogs.Choice(verb) { go(false) })
                } else {
                    dialogs.ask(
                        "$verb ${count(items)}?", lines + "$there ALREADY THERE",
                        Dialogs.Choice("OVERWRITE", danger = true) { go(true) },
                        Dialogs.Choice("SKIP EXISTING") { go(false) },
                    )
                }
            }
        }
    }

    private fun delete(p: Pane, secure: Boolean) {
        if (p.path == Paths.PLACES) return
        if (Paths.isServer(p.path)) return say("A SHARE CANNOT BE DELETED")
        val items = p.marked()
        if (items.isEmpty()) return say("SELECT SOMETHING TO DELETE")
        val dir = p.path
        val verb = if (secure) "SECURE DELETE" else "DELETE"
        fun go() = start(verb) { it.delete(dir, items, secure) }
        val warning = if (secure) listOf("OVERWRITES THE CONTENTS, THEN DELETES.", "FLASH STORAGE MAY STILL KEEP OLD COPIES.") else listOf()
        dialogs.ask(
            "$verb ${count(items)}?", names(items) + warning,
            Dialogs.Choice(verb, danger = true) {
                hub.worker.execute {
                    // A folder with something in it is asked about once more.
                    val full = runCatching {
                        items.filter { it.isDir && !it.isLink && hub.fs(dir).list(Paths.child(dir, it.name)).isNotEmpty() }
                    }
                    main.post {
                        if (!showing) return@post
                        val folders = full.getOrElse { return@post failed(it) { delete(p, secure) } }
                        if (folders.isEmpty()) go()
                        else dialogs.ask(
                            if (folders.size == 1) "FOLDER IS NOT EMPTY" else "${folders.size} FOLDERS ARE NOT EMPTY",
                            names(folders) + "DELETE EVERYTHING INSIDE?",
                            Dialogs.Choice("$verb ALL", danger = true) { go() },
                            danger = true,
                        )
                    }
                }
            },
            danger = true,
        )
    }

    private fun rename(p: Pane) {
        val item = p.current
        if (p.path == Paths.PLACES || item == null || item.name == Pane.UP) return say("PICK A FILE OR FOLDER FIRST")
        if (Paths.isServer(p.path)) return say("A SHARE CANNOT BE RENAMED HERE")
        val dir = p.path
        val old = item.name
        lateinit var go: () -> Unit
        val box = dialogs.form("RENAME", "RENAME") { go() }
        dialogs.add(box, dialogs.label(old, look.textDim.color), 6f)
        val field = dialogs.field(old, "new name") { go() }
        go = {
            val name = field.text.toString().trim()
            val bad = Paths.badName(name, Paths.isNet(dir))
            if (bad != null) {
                field.error = bad
            } else {
                dialogs.pop()
                hub.worker.execute {
                    val r = runCatching { FileOps.rename(hub.fs(dir), dir, old, name) }
                    main.post {
                        p.selected.remove(old)
                        r.exceptionOrNull()?.let { failed(it) {} }
                        refreshAll(p, if (r.isSuccess) name else old)
                    }
                }
            }
        }
        dialogs.add(box, field)
        dialogs.push(box)
        dialogs.focus(field)
    }

    private fun makeFolder(p: Pane) {
        if (p.path == Paths.PLACES) return say("OPEN A FOLDER FIRST")
        if (Paths.isServer(p.path)) return say("OPEN A SHARE FIRST")
        val dir = p.path
        lateinit var make: () -> Unit
        val box = dialogs.form("NEW FOLDER", "CREATE") { make() }
        val field = dialogs.field("", "name") { make() }
        make = {
            val name = field.text.toString().trim()
            if (name.isEmpty() || name == "." || name == ".." || name.any { it == '/' || it == '\\' }) {
                field.error = "NOT A NAME"
            } else {
                dialogs.pop()
                hub.worker.execute {
                    val r = runCatching { hub.fs(dir).mkdir(Paths.child(dir, name)) }
                    main.post {
                        r.exceptionOrNull()?.let { failed(it) {} }
                        refreshAll(p, name)
                    }
                }
            }
        }
        dialogs.add(box, field)
        dialogs.push(box)
        dialogs.focus(field)
    }

    private fun askForget(share: String) {
        dialogs.ask(
            "FORGET THIS SHARE?", listOf(share, "Its saved password goes too, unless", "another share on the server stays."),
            Dialogs.Choice("FORGET", danger = true) {
                hub.worker.execute {
                    hub.forget(share)
                    main.post { for (p in panes) if (p.path == Paths.PLACES) load(p, Paths.PLACES) }
                }
            },
        )
    }

    private fun askAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}")),
                )
            } catch (e: Exception) {
                say("ALLOW IT IN ANDROID'S SETTINGS: ALL FILES ACCESS")
            }
        } else {
            activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_ACCESS)
        }
    }

    private fun failed(e: Throwable, retry: () -> Unit) {
        if (e is AuthNeeded) signIn(e, retry) else say(FileOps.reason(e))
    }

    private fun refreshAll(focus: Pane? = null, name: String? = null) {
        for (p in panes) load(p, p.path, keep = if (p === focus) name else p.current?.name)
    }

    // --------------------------------------------------------------------- jobs

    private fun start(verb: String, work: (FileOps) -> Outcome) {
        if (hub.start(verb, work)) showProgress()
    }

    private fun showProgress() {
        val job = hub.job ?: return
        if (progressShown) return
        progressShown = true
        val box = dialogs.box(job.verb)
        dialogs.add(box, ProgressView(activity, look, job), 10f)
        dialogs.add(box, dialogs.row(dialogs.button("STOP", danger = true) { job.progress.cancelled = true }), 8f)
        // Back does not dismiss it: STOP does, and EXIT leaves the job running.
        dialogs.push(box, onBack = { close() }, onGone = { progressShown = false })
    }

    private fun jobDone(job: Job) {
        val outcome = job.outcome ?: return
        val next = afterJob
        afterJob = null
        if (!showing) return
        if (progressShown) dialogs.pop()
        if (next != null) {
            if (outcome.failures.isEmpty() && !outcome.cancelled) next()
            else say(outcome.failures.firstOrNull() ?: "STOPPED")
            return
        }
        for (p in panes) p.selected.clear()
        refreshAll()
        say(outcome.summary(job.verb))
        if (outcome.failures.isNotEmpty()) {
            val more = if (outcome.failures.size > 6) listOf("... and ${outcome.failures.size - 6} more") else emptyList()
            dialogs.ask(outcome.summary(job.verb), outcome.failures.take(6) + more, danger = true)
        }
    }

    // ------------------------------------------------------------------ opening

    private val cacheDir get() = java.io.File(activity.cacheDir, "open")

    private fun clearCache() {
        if (hub.job == null) cacheDir.deleteRecursively()
    }

    /** A double tap: media is played, source code opens in the code editor, anything else in the viewer. */
    private fun openFile(p: Pane, item: FileItem) {
        if (RamDrive.isRam(p.path)) return say("COPY IT OUT OF THE PROGRAM DRIVE FIRST")
        val path = Paths.child(p.path, item.name)
        val kind = FileKind.of(item.name)
        if (kind != FileKind.AUDIO && kind != FileKind.VIDEO && kind != FileKind.IMAGE) {
            val view = { openDoc(p, item, edit = kind == FileKind.BASIC) }
            return if (Dialect.wants(item.name)) onEdit(path, view) else view()
        }
        if (kind == FileKind.AUDIO && !Paths.isNet(path) && toPlayerArea(p, item)) return
        // Android's own player cannot open a tracker module.
        if (kind == FileKind.AUDIO && Paths.extension(item.name) in Module.EXTENSIONS) {
            return say(if (Paths.isNet(path)) "COPY THE MODULE HERE FIRST" else "PUT A MEDIA PLAYER IN AN AREA TO PLAY MODULES")
        }
        if (kind == FileKind.VIDEO) return openVideo(p, item, path)
        if (!Paths.isNet(path)) return viewers.show(kind, path)
        // The players want a file of their own: fetch it first.
        fetch(p, item) { viewers.show(kind, it) }
    }

    /** The video panel, with the folder's other videos to step through. A share's file is fetched first, alone. */
    private fun openVideo(p: Pane, item: FileItem, path: String) {
        if (Paths.isNet(path)) return fetch(p, item) { app.runtime.openVideo?.invoke(listOf(com.example.datapad.ui.VideoScreen.track(it)), 0) }
        val videos = p.items.filter { !it.isDir && FileKind.of(it.name) == FileKind.VIDEO }
        val tracks = videos.map { com.example.datapad.ui.VideoScreen.track(Paths.child(p.path, it.name)) }
        val ok = app.runtime.openVideo?.invoke(tracks, videos.indexOfFirst { it.name == item.name }.coerceAtLeast(0)) ?: false
        if (!ok) viewers.show(FileKind.VIDEO, path)
    }

    /** Copies a share's file here, then [then] gets the copy's path. */
    private fun fetch(p: Pane, item: FileItem, then: (String) -> Unit) {
        if (hub.job != null) return showProgress()
        val dir = cacheDir
        dir.deleteRecursively()
        dir.mkdirs()
        val from = p.path
        afterJob = { then(java.io.File(dir, item.name).path) }
        start("FETCHING") { it.copy(from, listOf(item), dir.path, true) }
    }

    /** A MEDIA PLAYER on the desktop plays it, with the folder's other music queued. */
    private fun toPlayerArea(p: Pane, item: FileItem): Boolean {
        val area = app.bus.snapshot().entries
            .firstOrNull { it.key.endsWith(".role") && it.value == PlayerTool.ROLE }
            ?.key?.substringBefore('.')?.toIntOrNull() ?: return false
        val music = p.items.filter { !it.isDir && FileKind.of(it.name) == FileKind.AUDIO }
        val tracks = music.map { Track(Uri.fromFile(java.io.File(Paths.child(p.path, it.name))).toString(), it.name) }
        app.bus.command(area, "play", mapOf("tracks" to tracks, "index" to music.indexOfFirst { it.name == item.name }))
        say("PLAYING IN AREA $area")
        return true
    }

    /** VIEW and EDIT, inside the panel. A share's file is worked on here and written back on SAVE. */
    private fun openDoc(p: Pane, item: FileItem, edit: Boolean) {
        if (RamDrive.isRam(p.path)) return say("COPY IT OUT OF THE PROGRAM DRIVE FIRST")
        // The line index counts in Ints.
        if (item.size >= Int.MAX_VALUE) return say("TOO BIG TO OPEN (2G OR MORE)")
        val target = Paths.child(p.path, item.name)
        if (!Paths.isNet(target)) showDoc(target, target, item, edit)
        else fetch(p, item) { showDoc(it, target, item, edit) }
    }

    private fun showDoc(local: String, target: String, item: FileItem, edit: Boolean) {
        val doc = try {
            Doc(FileSource(local))
        } catch (e: Exception) {
            return say(FileOps.reason(e))
        }
        // What the file looked like when opened, to notice someone else writing to it.
        var stamp: FileItem? = if (Paths.isNet(target)) item else LocalFs.info(target)
        val kind = if (FileKind.of(item.name) == FileKind.BASIC) "BASIC: " else ""
        val screen = TextScreen(
            activity, look, dialogs, hub.worker, kind + item.name, doc, onActivity,
            changedOnDisk = {
                val now = hub.fs(target).info(target)
                now == null || now.size != stamp?.size || now.modified != stamp?.modified
            },
            write = { d, progress ->
                FileOps(hub::fs).save(target) { out -> d.writeTo(out, progress) }
                stamp = hub.fs(target).info(target)
            },
            onSaved = { refreshAll() },
        )
        dialogs.push(screen, full = true, onBack = { screen.leave() }, onGone = { screen.dispose(); view.requestFocus() })
        try {
            screen.start(edit)
        } catch (e: java.io.IOException) {
            dialogs.pop()
            say(FileOps.reason(e))
        }
    }

    private companion object {
        const val TAG = "FileBrowser"
        const val NETWORK = "NETWORK PATH..."
        const val ALLOW = "ALLOW ACCESS TO ALL FILES"
        const val REQ_ACCESS = 4
    }
}
