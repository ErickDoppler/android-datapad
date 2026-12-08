package com.example.datapad.code

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.datapad.DatapadApp
import com.example.datapad.files.AuthNeeded
import com.example.datapad.files.CannotEncode
import com.example.datapad.files.Dialogs
import com.example.datapad.files.Encoding
import com.example.datapad.files.FileOps
import com.example.datapad.files.Paths
import com.example.datapad.files.TextFile
import com.example.datapad.security.SecureFolder
import com.example.datapad.files.Wildcard
import com.example.datapad.files.signIn
import com.example.datapad.ui.Look
import java.io.File
import java.io.IOException

/**
 * The code editor over the desktop: tabs at the top, the text, the keys at the
 * bottom; holding the text or a tab for a second gives the menu. It edits and
 * colours; it does not run anything. Leaving keeps every tab as it is, and a
 * file is only overwritten by SAVE.
 */
@SuppressLint("ViewConstructor", "SetTextI18n", "ClickableViewAccessibility")
class CodeEditor(private val activity: Activity) : FrameLayout(activity) {

    private val app = activity.application as DatapadApp
    private val hub get() = app.files
    private val look = Look(resources)
    private val dialogs = Dialogs(activity, look) { onActivity() }
    private val picker by lazy { FilePicker(activity, look, dialogs, hub) }
    private val main = Handler(Looper.getMainLooper())

    /** Told when the user does something, so the screensaver waits. */
    var onActivity: () -> Unit = {}

    /** Told of a long hold, for the ZZZ trigger. */
    var onLongHold: (Long) -> Unit = {}

    /** Told when the editor leaves the screen. */
    var onClosed: () -> Unit = {}

    val showing: Boolean get() = visibility == VISIBLE

    private var workspace: Workspace? = null
    private val fields = HashMap<Int, CodeField>()
    private var lastFolder: String? = null
    private var painted = emptyList<Int>() // the colours the kept fields were made with

    private val panel = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val strip = LinearLayout(activity)
    private val stripScroll = HorizontalScrollView(activity)
    private val body = FrameLayout(activity)
    private val status = dialogs.label("", size = 11f)
    private val searchBar = LinearLayout(activity)
    private lateinit var findField: android.widget.EditText
    private lateinit var replaceField: android.widget.EditText
    private val keys = LinearLayout(activity)
    private lateinit var dialectKey: TextView
    private var message: String? = null
    private var keyboard = 0

    private val clearMessage = Runnable { message = null; showStatus() }
    private val keep = Runnable { sync() }

    init {
        visibility = GONE
        isClickable = true // nothing falls through to what is behind
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        addView(panel)
        addView(dialogs)
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            dialogs.setPadding(0, 0, 0, keyboard)
            place()
            insets
        }
    }

    private fun dp(v: Float) = look.dp(v).toInt()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (showing) post { place() } // the screen was turned
    }

    /** The panel leaves a rim of the desktop, and stays above the keyboard. */
    private fun place() {
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        panel.layoutParams = LayoutParams(-1, -1).apply { setMargins(w / 20, h / 20, w / 20, maxOf(h / 20, keyboard)) }
    }

    private fun build() {
        removeView(panel)
        addView(panel, 0)
        panel.removeAllViews()
        setBackgroundColor(0xB0000000.toInt())
        panel.background = dialogs.frame()
        panel.setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        place()

        val top = LinearLayout(activity)
        // Built again on every opening, for the theme: the strip leaves its old row first.
        (stripScroll.parent as? android.view.ViewGroup)?.removeView(stripScroll)
        stripScroll.removeAllViews()
        stripScroll.addView(strip)
        stripScroll.isHorizontalScrollBarEnabled = false
        top.addView(stripScroll, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(dialogs.button("+") { newTab() }, LinearLayout.LayoutParams(dp(52f), -1))
        panel.addView(top, LinearLayout.LayoutParams(-1, -2))
        panel.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        status.setSingleLine()
        status.ellipsize = TextUtils.TruncateAt.MIDDLE
        status.setTextColor(look.textDim.color)
        status.setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        panel.addView(status, LinearLayout.LayoutParams(-1, -2))

        searchBar.removeAllViews()
        searchBar.gravity = Gravity.CENTER_VERTICAL
        searchBar.visibility = GONE
        field()?.unmark()
        findField = dialogs.field("", "find  * ? \\n") { findNext() }
        replaceField = dialogs.field("", "replace with") { replaceOne() }
        searchBar.addView(findField, LinearLayout.LayoutParams(0, -2, 1f))
        searchBar.addView(replaceField, LinearLayout.LayoutParams(0, -2, 1f))
        searchBar.addView(
            dialogs.row(
                dialogs.button("NEXT") { findNext() },
                dialogs.button("REPLACE") { replaceOne() },
                dialogs.button("ALL") { replaceAll() },
                dialogs.button("X") { closeSearch() },
            ),
        )
        panel.addView(searchBar, LinearLayout.LayoutParams(-1, -2))

        keys.removeAllViews()
        key("F2 SAVE") { save() }
        key("UNDO") { field()?.onTextContextMenuItem(android.R.id.undo) }
        key("REDO") { field()?.onTextContextMenuItem(android.R.id.redo) }
        key("F7 FIND") { openSearch() }
        key("TAB") { field()?.type(CodeField.TAB) }
        dialectKey = key("DIALECT") { chooseDialect() }
        key("F10 EXIT") { close() }
        panel.addView(keys, LinearLayout.LayoutParams(-1, -2))
    }

    private fun key(text: String, action: () -> Unit): TextView {
        val b = dialogs.button(text) {
            onActivity()
            action()
        }
        b.isFocusable = false // the text keeps the keyboard
        b.setSingleLine()
        b.setPadding(dp(2f), dp(10f), dp(2f), dp(10f))
        keys.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(1f), dp(2f), dp(1f), 0) })
        return b
    }

    // ------------------------------------------------------------- open, close

    private fun ws(): Workspace = workspace ?: app.code.load().also { workspace = it }

    fun open() {
        if (showing) return
        look.apply(app.desktop.theme)
        // A laid out text is kept for the next opening: a long one takes long to lay out again.
        val colours = listOf(look.accent, look.background, look.panel.color, look.textDim.color)
        if (colours != painted) fields.clear()
        painted = colours
        build()
        visibility = VISIBLE
        val ws = ws()
        if (ws.tabs.isEmpty()) ws.add()
        for (tab in ws.tabs) reread(tab)
        show()
    }

    /** Opens, or brings forward, the file at [path]; [refused] is run when it cannot be edited here. */
    fun openPath(path: String, refused: (() -> Unit)? = null) {
        val already = showing
        open()
        load(path, refused?.let { run -> { if (!already) close(); run() } })
    }

    fun close() {
        if (!showing) return
        sync()
        releaseKeyboard()
        dialogs.clear()
        body.removeAllViews()
        visibility = GONE
        onClosed()
    }

    /** Keeps what is open in the datapad's own folder; the user's files are not touched. */
    fun sync() {
        main.removeCallbacks(keep)
        val ws = workspace ?: return
        for (tab in ws.tabs) pull(tab)
        try {
            app.code.save(ws)
        } catch (e: IOException) {
            Log.w(TAG, "cannot keep the workspace: ${e.message}")
            say("CANNOT KEEP THE WORKSPACE: ${FileOps.reason(e)}")
        }
    }

    private fun pull(tab: Tab) {
        val f = fields[tab.id] ?: return
        tab.text = f.text.toString()
        tab.cursor = f.selectionStart.coerceAtLeast(0)
        tab.scrollX = f.scrollX
        tab.scrollY = f.scrollY
    }

    fun back() {
        when {
            dialogs.open -> dialogs.back()
            searchBar.visibility == VISIBLE -> closeSearch()
            else -> close()
        }
    }

    fun releaseKeyboard() {
        if (showing) dialogs.hideKeyboard()
    }

    /** A tab with nothing to save follows its file when something else wrote to it. */
    private fun reread(tab: Tab) {
        val path = tab.path ?: return
        if (tab.dirty || Paths.isNet(path)) return
        val before = tab.text
        hub.worker.execute {
            val read = runCatching { readText(path, tab.encoding) }.getOrNull() ?: return@execute
            main.post {
                pull(tab)
                if (tab.dirty || tab.text != before || read.text == before || tab.path != path) return@post
                tab.load(path, read)
                drop(tab)
                if (ws().current === tab) show()
            }
        }
    }

    private fun drop(tab: Tab) {
        val f = fields.remove(tab.id) ?: return
        body.removeView(f)
    }

    // ------------------------------------------------------------------- shows

    private fun field(): CodeField? = ws().current?.let { fields[it.id] }

    /** Puts the tab in front on screen. */
    private fun show() {
        val tab = ws().current ?: return
        body.removeAllViews()
        val dialect = tab.dialect
        if (dialect == null) {
            body.addView(chooser(tab))
            closeSearch()
        } else {
            if (tab.id !in fields && tab.text.length > SLOW) return opening(tab, dialect)
            val f = fields.getOrPut(tab.id) { newField(tab, dialect) }
            f.dialect = dialect
            body.addView(f, LayoutParams(-1, -1))
            f.requestFocus()
        }
        if (dialect == null) requestFocus()
        for (i in 0 until keys.childCount - 1) keys.getChildAt(i).alpha = if (dialect == null) 0.35f else 1f
        dialectKey.text = tab.dialect?.label ?: "DIALECT"
        showTabs()
        showStatus()
    }

    /** Laying out a long program takes seconds: say so before the screen stands still. */
    private fun opening(tab: Tab, dialect: Dialect) {
        val note = dialogs.label("OPENING ${tab.name}...\n${tab.text.length / 1024}K: THIS TAKES A WHILE", look.accent, 14f)
        note.gravity = Gravity.CENTER
        body.addView(note, LayoutParams(-1, -1))
        requestFocus()
        showTabs()
        showStatus()
        main.postDelayed({
            if (!showing || ws().current !== tab || tab.id in fields) return@postDelayed
            fields[tab.id] = newField(tab, dialect)
            show()
        }, 100)
    }

    private fun newField(tab: Tab, dialect: Dialect): CodeField {
        val f = CodeField(
            activity, look, tab.text, dialect,
            onHold = { menu() },
            onEdit = { edited(tab) },
            onCursor = { if (ws().current === tab) showStatus() },
        )
        val cursor = tab.cursor
        val x = tab.scrollX
        val y = tab.scrollY
        f.post {
            // Only now: taking the focus before it is laid out throws the cursor to the end.
            f.setSelection(cursor.coerceIn(0, f.length()))
            f.scrollTo(x, y)
            showStatus() // line and column are known once it is laid out
        }
        return f
    }

    private fun edited(tab: Tab) {
        onActivity()
        val was = tab.dirty
        pull(tab)
        if (tab.dirty != was) showTabs()
        main.removeCallbacks(keep)
        main.postDelayed(keep, 2000)
    }

    /** A new space: which language it is for. */
    private fun chooser(tab: Tab): View {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(10f), 0, dp(10f))
        }
        fun add(text: String, action: () -> Unit) {
            box.addView(dialogs.button(text) { action() }, LinearLayout.LayoutParams(dp(260f), -2).apply { topMargin = dp(8f) })
        }
        for (d in Dialect.entries) add(d.label) { start(tab, d) }
        add("OPEN A FILE...") { pickOpen() }
        return ScrollView(activity).apply { addView(box) }
    }

    private fun start(tab: Tab, d: Dialect) {
        tab.dialect = d
        tab.name = ws().untitled(d)
        tab.crlf = d.crlf
        show()
        sync()
        field()?.let { dialogs.focus(it) }
    }

    private fun showTabs() {
        val ws = ws()
        strip.removeAllViews()
        var front: View? = null
        for ((i, tab) in ws.tabs.withIndex()) {
            val active = i == ws.active
            val label = dialogs.label((if (tab.dirty) "* " else "") + tab.name, if (active) look.accent else look.textDim.color, 13f)
            label.background = dialogs.frame(if (active) look.accent else look.textDim.color)
            label.setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            label.setSingleLine()
            hold(label, tap = { switchTo(i) }) {
                switchTo(i)
                menu()
            }
            strip.addView(label, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(2f) })
            if (active) front = label
        }
        front?.let { v -> stripScroll.post { stripScroll.requestChildRectangleOnScreen(strip, android.graphics.Rect(v.left, 0, v.right, v.height), false) } }
    }

    /** A tap, or a one second hold, as on the text itself. */
    private fun hold(v: View, tap: () -> Unit, held: () -> Unit) {
        var fired = false
        var x = 0f
        val run = Runnable {
            fired = true
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            held()
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    fired = false
                    x = e.rawX
                    v.postDelayed(run, CodeField.HOLD_MS)
                }
                // The strip took the finger to scroll, or it slid off.
                android.view.MotionEvent.ACTION_CANCEL -> v.removeCallbacks(run)
                android.view.MotionEvent.ACTION_MOVE ->
                    if (kotlin.math.abs(e.rawX - x) > dp(16f)) v.removeCallbacks(run)
                android.view.MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(run)
                    if (!fired) tap()
                }
            }
            true
        }
    }

    private fun switchTo(i: Int) {
        val ws = ws()
        onActivity()
        if (i == ws.active) return
        ws.current?.let { pull(it) }
        ws.active = i
        show()
        sync()
    }

    private fun showStatus() {
        val tab = workspace?.current ?: return
        val said = message
        if (said != null) {
            status.text = said
            status.setTextColor(look.accent)
            return
        }
        status.setTextColor(look.textDim.color)
        val f = fields[tab.id]
        status.text = if (f == null) { if (tab.dialect == null) "PICK A LANGUAGE" else "OPENING..." } else {
            val at = f.selectionStart.coerceAtLeast(0)
            val line = f.layout?.getLineForOffset(at) ?: 0
            val column = at - (f.layout?.getLineStart(line) ?: 0)
            "LN ${line + 1} COL ${column + 1}   ${tab.encoding.label}${if (tab.crlf) " CRLF" else ""}   ${tab.path ?: "NOT SAVED YET"}"
        }
    }

    private fun say(text: String) {
        message = text
        main.removeCallbacks(clearMessage)
        main.postDelayed(clearMessage, 5000)
        showStatus()
    }

    // -------------------------------------------------------------------- menu

    /** Everything, on a one second hold. */
    private fun menu() {
        onLongHold(CodeField.HOLD_MS)
        onActivity()
        val tab = ws().current ?: return
        val f = fields[tab.id]
        dialogs.hideKeyboard()
        val box = dialogs.choices(tab.name)
        fun entry(text: String, enabled: Boolean = true, danger: Boolean = false, action: () -> Unit): View =
            dialogs.button(text, danger) {
                if (enabled) {
                    dialogs.pop()
                    action()
                }
            }.apply { alpha = if (enabled) 1f else 0.35f }
        val written = f != null
        val picked = f != null && f.selectionStart != f.selectionEnd
        val entries = listOf(
            entry("NEW") { newTab() },
            entry("OPEN") { pickOpen() },
            entry("SAVE", written) { save() },
            entry("SAVE AS", written) { saveAs() },
            entry("CLOSE") { closeTab(tab) },
            entry("CLEAR", written, danger = true) { clearText(tab) },
            entry("DIALECT", written) { chooseDialect() },
            entry("FIND", written) { openSearch() },
            entry("SELECT ALL", written) { f?.selectAll() },
            entry("COPY", picked) { f?.onTextContextMenuItem(android.R.id.copy) },
            entry("CUT", picked) { f?.onTextContextMenuItem(android.R.id.cut) },
            entry("PASTE", written) { f?.onTextContextMenuItem(android.R.id.paste) },
        )
        for (three in entries.chunked(3)) {
            val row = LinearLayout(activity)
            for (v in three) row.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3f), 0, dp(3f), 0) })
            dialogs.add(box, row, 6f)
        }
        dialogs.pushChoices(box)
    }

    private fun newTab() {
        onActivity()
        ws().current?.let { pull(it) }
        ws().add()
        show()
        sync()
        dialogs.hideKeyboard()
    }

    private fun closeTab(tab: Tab) {
        pull(tab)
        if (!tab.dirty) return drop(tab, true)
        dialogs.hideKeyboard()
        dialogs.ask(
            "CLOSE ${tab.name}?", listOf("It has changes that are not saved."),
            Dialogs.Choice("SAVE") { save { drop(tab, true) } },
            Dialogs.Choice("DISCARD", danger = true) { drop(tab, true) },
        )
    }

    private fun drop(tab: Tab, close: Boolean) {
        drop(tab)
        if (!close) return
        val ws = ws()
        ws.close(tab)
        if (ws.tabs.isEmpty()) ws.add()
        show()
        sync()
    }

    private fun clearText(tab: Tab) {
        dialogs.hideKeyboard()
        val f = fields[tab.id] ?: return
        dialogs.ask(
            "CLEAR ${tab.name}?", listOf("All the text goes. UNDO brings it back; the file is as it was until SAVE."),
            Dialogs.Choice("CLEAR", danger = true) { f.text.clear() },
            danger = true,
        )
    }

    private fun chooseDialect() {
        val tab = ws().current ?: return
        if (tab.dialect == null) return
        dialogs.hideKeyboard()
        val box = dialogs.choices("DIALECT")
        // Three across, so all six are in sight even above a keyboard.
        for (three in Dialect.entries.chunked(3)) {
            val row = LinearLayout(activity)
            for (d in three) {
                val button = dialogs.button(if (d == tab.dialect) "> ${d.label} <" else d.label) {
                    dialogs.pop()
                    setDialect(tab, d)
                }
                row.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3f), 0, dp(3f), 0) })
            }
            dialogs.add(box, row, 6f)
        }
        dialogs.pushChoices(box)
    }

    private fun setDialect(tab: Tab, d: Dialect) {
        pull(tab)
        // A new space not written in yet takes the new language's name and line ends too.
        if (tab.path == null && tab.text.isEmpty()) {
            tab.name = ""
            tab.name = ws().untitled(d)
            tab.crlf = d.crlf
        }
        tab.dialect = d
        show()
        sync()
    }

    // ------------------------------------------------------------ open and save

    private fun folder(): String {
        ws().current?.path?.let { return Paths.parent(it) }
        lastFolder?.let { return it }
        SecureFolder.docs(activity)?.let { return it.path }
        val own = File(activity.getExternalFilesDir(null) ?: activity.filesDir, "Code")
        own.mkdirs()
        return own.path
    }

    private fun pickOpen() {
        picker.show(folder(), null, { lastFolder = it }) { load(it) }
    }

    private fun readText(path: String, encoding: Encoding? = null): TextFile {
        val fs = hub.fs(path)
        val info = fs.info(path) ?: throw IOException("NO SUCH FILE")
        if (info.isDir) throw IOException("THAT IS A FOLDER")
        val bytes = fs.read(path).use { it.readBytes() }
        Tokenized.of(Paths.name(path))?.let { format ->
            try {
                return TextFile.of(format.decode(bytes).toByteArray(), Encoding.UTF8)
            } catch (e: BadProgram) {
                // A text file that happens to be named so still opens as one.
                if (TextFile.binary(bytes)) throw e
            }
        }
        if (TextFile.binary(bytes)) throw IOException("NOT A TEXT FILE")
        return TextFile.of(bytes, encoding ?: Encoding.guess(bytes))
    }

    private fun load(path: String, refused: (() -> Unit)? = null) {
        val ws = ws()
        val open = ws.tabs.indexOfFirst { it.path == path }
        if (open >= 0) {
            switchTo(open)
            reread(ws.tabs[open])
            return
        }
        say("READING ${Paths.name(path)}...")
        hub.worker.execute {
            val result = runCatching {
                try {
                    readText(path)
                } catch (_: OutOfMemoryError) {
                    throw IOException("NOT ENOUGH MEMORY FOR A FILE THIS SIZE")
                }
            }
            main.post {
                val file = result.getOrNull()
                if (file == null) {
                    val e = result.exceptionOrNull()!!
                    if (e is AuthNeeded) {
                        if (showing) signIn(activity, look, dialogs, hub, e) { load(path, refused) }
                    } else if (refused != null) {
                        refused()
                        return@post
                    }
                    say(FileOps.reason(e))
                    return@post
                }
                if (ws.tabs.any { it.path == path }) return@post
                ws.current?.let { pull(it) }
                // An untouched space makes way for the file.
                val spare = ws.current?.takeIf { it.path == null && it.text.isEmpty() }
                val tab = spare ?: ws.add()
                drop(tab)
                tab.cursor = 0
                tab.scrollX = 0
                tab.scrollY = 0
                tab.load(path, file)
                tab.dialect = Tokenized.of(tab.name)?.dialect ?: Dialect.guess(tab.name, tab.text)
                message = null
                if (showing) show()
                sync()
            }
        }
    }

    private fun save(then: () -> Unit = {}) {
        val tab = ws().current ?: return
        if (tab.dialect == null) return
        pull(tab)
        val path = tab.path ?: return saveAs(then)
        write(tab, path, check = true, then = then)
    }

    private fun saveAs(then: () -> Unit = {}) {
        val tab = ws().current ?: return
        if (tab.dialect == null) return
        pull(tab)
        picker.show(folder(), tab.name, { lastFolder = it }) { path ->
            if (path == tab.path) write(tab, path, check = true, then = then)
            else hub.worker.execute {
                val there = runCatching { hub.fs(path).info(path) }
                main.post {
                    val e = there.exceptionOrNull()
                    val item = there.getOrNull()
                    when {
                        e != null -> say(FileOps.reason(e))
                        item == null -> write(tab, path, check = false, then = then)
                        item.isDir -> say("THAT IS A FOLDER")
                        else -> dialogs.ask(
                            "OVERWRITE ${item.name}?", listOf("A file of that name is already there."),
                            Dialogs.Choice("OVERWRITE", danger = true) { write(tab, path, check = false, then = then) },
                            danger = true,
                        )
                    }
                }
            }
        }
    }

    /** Writes the tab to [path]. With [check], first sees that the file still holds what was read. */
    private fun write(tab: Tab, path: String, check: Boolean, then: () -> Unit) {
        pull(tab)
        val text = tab.text
        // A .prg or .tap is turned into its machine's bytes, on the worker: it needs what is there now.
        val format = Tokenized.of(Paths.name(path))
        val bytes = try {
            if (format == null) tab.bytes() else null
        } catch (e: CannotEncode) {
            dialogs.ask(
                "${tab.encoding.label} CANNOT HOLD IT", listOf(FileOps.reason(e)),
                Dialogs.Choice("SAVE AS UTF-8") {
                    tab.encoding = Encoding.UTF8
                    write(tab, path, check, then)
                },
            )
            return
        }
        val base = tab.base
        val encoding = tab.encoding
        val crlf = tab.crlf
        val bom = tab.bom
        val from = tab.path
        say("SAVING...")
        hub.worker.execute {
            var changed = false
            var saved = text // what the file holds afterwards
            val result = runCatching {
                val fs = hub.fs(path)
                if (check && fs.info(path) != null) {
                    val now = runCatching { readText(path, encoding).text }.getOrNull()
                    changed = now != base && now != text
                }
                if (!changed) {
                    val out = bytes ?: run {
                        fun contents(p: String) = hub.fs(p).read(p).use { it.readBytes() }
                        val old = when {
                            fs.info(path) != null -> contents(path)
                            // A copy of a tape takes the rest of the tape with it.
                            format == Tokenized.TAP && from != null && Tokenized.of(Paths.name(from)) == format -> contents(from)
                            else -> null
                        }
                        if (old != null && old.isNotEmpty() && !TextFile.binary(old)) {
                            TextFile.encode(text, encoding, crlf, bom)
                        } else {
                            format!!.encode(text, old, Paths.name(path)).also { saved = format.decode(it) }
                        }
                    }
                    FileOps(hub::fs).save(path) { it.write(out) }
                }
            }
            main.post {
                val e = result.exceptionOrNull()
                when {
                    e is BadProgram -> {
                        say("NOT SAVED")
                        dialogs.ask("NOT SAVED", listOf(FileOps.reason(e)), Dialogs.Choice("SAVE AS") { saveAs(then) })
                    }
                    e != null -> {
                        if (e is AuthNeeded) signIn(activity, look, dialogs, hub, e) { write(tab, path, check, then) }
                        say("NOT SAVED: ${FileOps.reason(e)}")
                    }
                    changed -> {
                        say("NOT SAVED")
                        dialogs.ask(
                            "${Paths.name(path)} CHANGED OUTSIDE", listOf("Something else wrote to it after it was opened here."),
                            Dialogs.Choice("OVERWRITE", danger = true) { write(tab, path, false, then) },
                            Dialogs.Choice("SAVE AS") { saveAs(then) },
                            danger = true,
                        )
                    }
                    else -> {
                        tab.path = path
                        tab.name = Paths.name(path)
                        tab.base = saved
                        pull(tab)
                        // The listing as the machine gives it back: capitals, its own spacing.
                        if (saved != text && tab.text == text) {
                            tab.text = saved
                            tab.cursor = tab.cursor.coerceIn(0, saved.length)
                            drop(tab)
                            if (showing && ws().current === tab) show()
                        }
                        say("SAVED ${tab.name}")
                        if (showing) showTabs()
                        sync()
                        then()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ search

    private fun openSearch() {
        val f = field() ?: return
        searchBar.visibility = VISIBLE
        val picked = f.text.substring(minOf(f.selectionStart, f.selectionEnd), maxOf(f.selectionStart, f.selectionEnd))
        if (picked.isNotEmpty() && picked.length < 80 && '\n' !in picked) {
            findField.setText(picked.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?"))
        }
        dialogs.focus(findField)
    }

    private fun closeSearch() {
        if (searchBar.visibility != VISIBLE) return
        searchBar.visibility = GONE
        field()?.unmark()
        field()?.requestFocus()
    }

    private fun wildcard(): Wildcard? = findField.text.toString().takeIf { it.isNotEmpty() }?.let { Wildcard(it) }

    private fun findNext(from: Int? = null) {
        val f = field() ?: return
        val w = wildcard() ?: return
        onActivity()
        val start = from ?: maxOf(f.selectionStart, f.selectionEnd).coerceAtLeast(0)
        val hit = w.findIn(f.text).firstOrNull { it.start >= start }
        if (hit != null) {
            f.setSelection(hit.start, hit.end)
            f.mark(hit.start, hit.end)
            f.bringPointIntoView(hit.start)
            say("FOUND: NEXT FOR MORE")
        } else if (start > 0 && w.findIn(f.text).any()) {
            dialogs.ask("END OF THE TEXT", listOf("No more below. Look again from the top?"), Dialogs.Choice("START OVER") { findNext(0) })
        } else {
            say("NOT FOUND")
        }
    }

    /** Replaces the match that is picked, then goes to the next one. */
    private fun replaceOne() {
        val f = field() ?: return
        val w = wildcard() ?: return
        val a = f.selectionStart
        val b = f.selectionEnd
        val hit = w.findIn(f.text).firstOrNull { it.start >= a }
        if (hit == null || hit.start != a || hit.end != b) return findNext()
        val with = w.replacement(hit, replaceField.text.toString())
        f.text.replace(a, b, with)
        f.setSelection(a + with.length)
        findNext(a + with.length)
    }

    private fun replaceAll() {
        val f = field() ?: return
        val w = wildcard() ?: return
        val hits = w.find(f.text)
        if (hits.isEmpty()) return say("NOT FOUND")
        dialogs.ask(
            "REPLACE ${hits.size} MATCH${if (hits.size == 1) "" else "ES"}?", listOf("UNDO takes it back. Nothing is written until F2 SAVE."),
            Dialogs.Choice("REPLACE ALL") {
                // One change from first to last, so one UNDO.
                val s = f.text.toString()
                val out = StringBuilder()
                var at = hits.first().start
                for (m in hits) {
                    out.append(s, at, m.start).append(w.replacement(m, replaceField.text.toString()))
                    at = m.end
                }
                f.text.replace(hits.first().start, at, out)
                say("${hits.size} REPLACED")
            },
        )
    }

    // -------------------------------------------------------------------- keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val action: (() -> Unit)? = when {
            code == KeyEvent.KEYCODE_F2 || (code == KeyEvent.KEYCODE_S && event.isCtrlPressed) -> ({ save() })
            code == KeyEvent.KEYCODE_F7 && event.isShiftPressed -> ({ findNext() })
            code == KeyEvent.KEYCODE_F7 || (code == KeyEvent.KEYCODE_F && event.isCtrlPressed) -> ({ openSearch() })
            code == KeyEvent.KEYCODE_F10 -> ({ close() })
            code == KeyEvent.KEYCODE_ESCAPE -> ({ back() })
            else -> null
        }
        if (action == null) return super.dispatchKeyEvent(event)
        // A question on top is answered first.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && (!dialogs.open || code == KeyEvent.KEYCODE_ESCAPE)) action()
        return true
    }

    private companion object {
        const val TAG = "CodeEditor"

        /** From this length the wait to lay a text out is worth announcing. */
        const val SLOW = 150_000
    }
}
