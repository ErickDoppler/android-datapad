package com.example.datapad.files

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.datapad.ui.Look
import java.io.IOException
import java.util.concurrent.Executor

/**
 * VIEW and EDIT inside the browser's panel, as in Far: the file as text or HEX,
 * either read or edited, in a choice of encodings, with search and replace.
 * The file is never loaded whole ([Doc]), so a 120 MB log opens like any other.
 * Text editing works on one part of a big file at a time.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class TextScreen(
    private val activity: Activity,
    private val look: Look,
    private val dialogs: Dialogs,
    private val worker: Executor,
    private val name: String,
    /** The bytes on this device; the share's file was fetched first. */
    private val doc: Doc,
    private val onActivity: () -> Unit,
    /** Whether the file on disk is no longer the one that was opened. Off the main thread. */
    private val changedOnDisk: () -> Boolean,
    /** Writes the document back. Off the main thread. */
    private val write: (Doc, (Long) -> Unit) -> Unit,
    private val onSaved: () -> Unit,
) : LinearLayout(activity) {

    private val main = Handler(Looper.getMainLooper())

    private var editing = false
    private var hex = false
    private var encoding = Encoding.UTF8
    private var crlf = false
    private var closed = false

    private val page = PageView(activity, look)
    private var rows: Rows? = null

    private val field: EditText = dialogs.field("", "").apply {
        isSingleLine = false
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        background = null
    }

    /** The part of the document in the field. */
    private var partFrom = 0L
    private var partTo = 0L
    private var part: TextFile? = null
    private var loaded = ""

    private val head = dialogs.label("", look.accent, 13f).apply { isSingleLine = true }
    private val note = dialogs.label("", look.danger, 13f).apply { isSingleLine = true }

    private val findField = dialogs.field("", "find:  * any text   ? one character   \\n line end") { findNext() }
    private val replaceField = dialogs.field("", "replace with:  * ? put back what was caught")
    private val matchCase = check("Aa")
    private val asBytes = check("HEX BYTES")
    private val replaceRow = LinearLayout(activity)
    private val searchPanel = LinearLayout(activity).apply { orientation = VERTICAL }

    private val partLabel = dialogs.label("", look.textDim.color, 13f).apply { gravity = Gravity.CENTER }
    private val partBar = LinearLayout(activity)
    private val keypad = LinearLayout(activity)

    /** HEX: typing puts new bytes in instead of writing over. */
    private val insertKey = key("INS") { toggleInsert() }

    private val saveKey = key("F2 SAVE") { save() }
    private val hexKey = key("F4 HEX") { toggleHex() }
    private val editKey = key("F6 EDIT") { toggleEdit() }
    private val findKey = key("F7 FIND") { toggleSearch() }
    private val encodingKey = key("F8 UTF-8") { switchEncoding(encoding.next()) }.apply {
        setOnLongClickListener { chooseEncoding(); true }
    }
    private val exitKey = key("F10 EXIT") { exit() }

    /** The last hit, while the document is as it was when found. */
    private var found: Hit? = null
    private var foundBy: Query? = null

    private class Query(val key: String, val codec: Codec, val wildcard: Wildcard, val bytes: Boolean)

    /** A running read, search or write. */
    private class Task {
        @Volatile var stop = false
    }

    private var task: Task? = null

    // ------------------------------------------------------------------ layout

    private fun dp(v: Float) = look.dp(v).toInt()

    private fun check(text: String) = CheckBox(activity).apply {
        this.text = text
        setTextColor(look.accent)
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private fun key(text: String, action: () -> Unit): TextView = dialogs.button(text) {
        onActivity()
        if (task == null) action()
    }.apply { isSingleLine = true }

    private fun strip(into: LinearLayout, vararg views: View) {
        for (v in views) into.addView(v, LayoutParams(0, -1, 1f))
    }

    init {
        orientation = VERTICAL
        background = dialogs.frame()
        isFocusable = true
        isFocusableInTouchMode = true
        setPadding(dp(1f), dp(1f), dp(1f), dp(1f))

        val top = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        }
        top.addView(head, LayoutParams(0, -2, 1f))
        top.addView(note, LayoutParams(-2, -2).apply { leftMargin = dp(12f) })
        addView(top)

        val findRow = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        findRow.addView(findField, LayoutParams(0, -2, 1f))
        findRow.addView(matchCase)
        findRow.addView(asBytes)
        findRow.addView(dialogs.row(key("FIND NEXT") { findNext() }, key("CLOSE") { toggleSearch() }))
        replaceRow.gravity = Gravity.CENTER_VERTICAL
        replaceRow.addView(replaceField, LayoutParams(0, -2, 1f))
        replaceRow.addView(dialogs.row(key("REPLACE + NEXT") { replaceOne() }, key("REPLACE ALL") { replaceAll() }))
        searchPanel.addView(findRow)
        searchPanel.addView(replaceRow, LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        searchPanel.visibility = GONE
        addView(searchPanel, LayoutParams(-1, -2).apply { leftMargin = dp(8f); rightMargin = dp(8f); bottomMargin = dp(4f) })

        val body = FrameLayout(activity)
        body.addView(page)
        body.addView(field)
        addView(body, LayoutParams(-1, 0, 1f))

        strip(partBar, key("< PREVIOUS PART") { step(-1) }, partLabel, key("NEXT PART >") { step(1) })
        addView(partBar, LayoutParams(-1, dp(36f)))

        for (c in "0123456789ABCDEF") strip(keypad, key(c.toString()) { type(Character.digit(c, 16)) })
        strip(keypad, key("<") { moveCursor(-1) }, key(">") { moveCursor(1) }, insertKey, key("DEL") { deleteByte(0) })
        for (i in 0 until keypad.childCount) keypad.getChildAt(i).setPadding(0, 0, 0, 0)
        addView(keypad, LayoutParams(-1, dp(40f)))

        val bar = LinearLayout(activity)
        strip(bar, saveKey, hexKey, editKey, findKey, encodingKey, exitKey)
        addView(bar, LayoutParams(-1, dp(46f)))

        page.doc = doc
        for (f in listOf(findField, replaceField)) f.setOnFocusChangeListener { _, _ -> showKeypad() }
        page.onPick = { at ->
            onActivity()
            if (editing && hex) {
                page.cursor = at
                dialogs.hideKeyboard()
                requestFocus()
                page.lowNibble = false
                page.invalidate()
            }
        }
        page.onMoved = { onActivity(); header() }
        dialogs.watch(field) { header() }
    }

    /** [asEdit]: straight into editing. */
    fun start(asEdit: Boolean) {
        val sample = doc.bytes(0, SAMPLE)
        encoding = Encoding.guess(sample)
        hex = TextFile.binary(sample)
        crlf = sample.indexOf('\n'.code.toByte()).let { it > 0 && sample[it - 1] == '\r'.code.toByte() }
        page.encoding = encoding
        page.hex = hex
        requestFocus()
        withRows { show(0, asEdit) }
    }

    fun dispose() {
        closed = true
        task?.stop = true
        // A running task may still be reading; it closes the file when it ends.
        if (task == null) doc.close()
    }

    // ------------------------------------------------------------------- state

    private val pageColumns get() = page.columnsFor(resources.displayMetrics.widthPixels * 9 / 10)

    private fun say(text: String) {
        note.text = text
        main.removeCallbacks(clearNote)
        main.postDelayed(clearNote, 6000)
    }

    private val clearNote = Runnable { note.text = "" }

    private val typing get() = editing && !hex

    private val unsaved get() = doc.dirty || (part != null && field.text.toString() != loaded)

    private fun header() {
        val where = if (typing) "" else "   ${page.percent()}%"
        head.text = "${if (unsaved) "* " else ""}$name   ${if (editing) "EDIT" else "VIEW"} ${if (hex) "HEX" else "TEXT"}" +
            "   ${encoding.label}   ${Paths.shortSize(doc.size)}$where"
    }

    /** Shows the page, or the field, as the mode says, at the byte [at]. */
    private fun show(at: Long, edit: Boolean = editing) {
        editing = edit
        page.hex = hex
        page.encoding = encoding
        page.rows = rows
        page.visibility = if (typing) GONE else VISIBLE
        field.visibility = if (typing) VISIBLE else GONE
        saveKey.alpha = if (editing) 1f else 0.35f
        hexKey.text = if (hex) "F4 TEXT" else "F4 HEX"
        editKey.text = if (editing) "F6 VIEW" else if (hex) "F6 EDIT HEX" else "F6 EDIT"
        encodingKey.text = "F8 ${encoding.label}"
        replaceRow.visibility = if (editing) VISIBLE else GONE
        asBytes.visibility = if (hex) VISIBLE else GONE
        showKeypad()
        page.cursor = if (editing && hex) at.coerceIn(0, lastCursor()) else -1
        page.lowNibble = false
        if (typing) {
            load(at)
        } else {
            part = null
            partBar.visibility = GONE
            dialogs.hideKeyboard()
            requestFocus()
            // The page has no height until it has been laid out.
            if (page.height > 0) page.toOffset(at) else page.post { page.toOffset(at); header() }
            page.invalidate()
        }
        header()
    }

    // ------------------------------------------------------------ the part edit

    /** Puts the part of the document around [at] into the field. */
    private fun load(at: Long) {
        val index = rows ?: return
        if (doc.size <= WHOLE) {
            partFrom = 0
            partTo = doc.size
        } else {
            var row = index.rowOf(at)
            // A little before, so the place asked for is not the very first line.
            row = (row - 5).coerceAtLeast(0)
            partFrom = index.start(row)
            val last = index.rowOf(partFrom + PART)
            partTo = if (partFrom + PART >= doc.size) doc.size else index.start(last)
        }
        val file = TextFile.of(doc.bytes(partFrom, partTo), encoding, partFrom == 0L, crlf)
        part = file
        field.setText(file.text)
        loaded = field.text.toString()
        partBar.visibility = if (partFrom > 0 || partTo < doc.size) VISIBLE else GONE
        val at1 = Paths.fullSize(partFrom).removeSuffix(" B")
        partLabel.text = "BYTES $at1 - ${Paths.fullSize(partTo).removeSuffix(" B")}"
        goTo(file.charAt(doc.bytes(partFrom, partTo), (at - partFrom).toInt()), 0)
    }

    private fun goTo(from: Int, length: Int) {
        field.requestFocus()
        val a = from.coerceIn(0, field.text.length)
        field.setSelection(a, (a + length).coerceIn(a, field.text.length))
        field.post { field.bringPointIntoView(a) }
    }

    private fun step(direction: Int) {
        if (!commit()) return
        val at = if (direction > 0) partTo else (partFrom - PART).coerceAtLeast(0)
        if (at >= doc.size) return say("THE END OF THE FILE")
        load(at)
        // load() backs up a few rows; after a step forward show the new part from its top.
        goTo(if (direction > 0) part!!.charAt(doc.bytes(partFrom, partTo), (at - partFrom).toInt()) else 0, 0)
    }

    /** Takes what was typed in the field into the document. False if it cannot be written in this encoding. */
    private fun commit(): Boolean {
        val file = part ?: return true
        val now = field.text.toString()
        if (now == loaded) return true
        val bytes = try {
            file.encode(now)
        } catch (e: CannotEncode) {
            say("${e.message}. PICK ANOTHER ENCODING OR REMOVE IT")
            return false
        }
        replace(partFrom, partTo, bytes)
        partTo = partFrom + bytes.size
        loaded = now
        return true
    }

    private fun replace(from: Long, to: Long, bytes: ByteArray) {
        doc.splice(from, to, bytes)
        rows?.update(doc, from, to, bytes.size)
        found = null
    }

    /** The byte the user is at: the caret, the HEX cursor, or the top of the page. */
    private fun position(): Long {
        val file = part
        if (typing && file != null) {
            val upTo = field.selectionStart.coerceIn(0, field.text.length)
            return try {
                partFrom + file.encode(field.text.substring(0, upTo)).size
            } catch (_: CannotEncode) {
                partFrom
            }
        }
        return if (page.cursor >= 0) page.cursor else page.topOffset()
    }

    // -------------------------------------------------------------------- tasks

    /**
     * Runs [work] off the main thread with a percentage and a STOP, then [done].
     * [work] reports the byte it is at.
     */
    private fun <T> run(title: String, work: ((Long) -> Boolean) -> T, done: (T) -> Unit) {
        val current = Task()
        task = current
        val box = dialogs.box(title)
        val state = dialogs.label("0%", look.accent, 22f)
        dialogs.add(box, state)
        dialogs.add(box, dialogs.row(dialogs.button("STOP", danger = true) { current.stop = true }))
        var shown = false
        val show = Runnable {
            shown = true
            dialogs.push(box, onBack = { current.stop = true })
        }
        // Quick work needs no window.
        main.postDelayed(show, 250)
        val total = doc.size.coerceAtLeast(1)
        var said = -1
        worker.execute {
            val result = runCatching {
                work { at ->
                    val percent = (at * 100 / total).toInt().coerceIn(0, 100)
                    if (percent != said) {
                        said = percent
                        main.post { state.text = "$percent%" }
                    }
                    !current.stop
                }
            }
            main.post {
                main.removeCallbacks(show)
                task = null
                if (closed) {
                    doc.close()
                    return@post
                }
                if (shown) dialogs.pop()
                val e = result.exceptionOrNull()
                when {
                    e == null -> done(result.getOrThrow())
                    e is InterruptedException || current.stop -> say("STOPPED")
                    e is CannotEncode -> say(e.message ?: "")
                    e is OutOfMemoryError -> say("NOT ENOUGH MEMORY FOR THAT MANY")
                    else -> say(FileOps.reason(e as? Exception ?: IOException(e.toString())))
                }
                header()
            }
        }
    }

    private fun withRows(then: () -> Unit) {
        if (rows != null) return then()
        val columns = pageColumns
        val utf8 = !encoding.oneByte
        run("READING", { Rows.of(doc, columns, utf8, it) }) {
            rows = it
            page.rows = it
            then()
        }
    }

    // ------------------------------------------------------------------ actions

    private fun toggleHex() {
        if (!commit()) return
        val at = position()
        part = null
        hex = !hex
        found = null
        page.hit = null
        withRows { show(at) }
    }

    private fun toggleEdit() {
        if (!commit()) return
        val at = position()
        withRows { show(at, !editing) }
    }

    private fun switchEncoding(to: Encoding) {
        if (!commit()) return
        val at = position()
        part = null
        // Rows of UTF-8 count characters, the others bytes.
        if (to.oneByte != encoding.oneByte) rows = null
        encoding = to
        page.encoding = to
        page.rows = rows
        found = null
        page.hit = null
        withRows { show(at) }
    }

    private fun chooseEncoding() {
        if (task != null) return
        val box = dialogs.choices("ENCODING")
        var row: LinearLayout? = null
        for ((i, e) in Encoding.entries.withIndex()) {
            if (i % 4 == 0) {
                row = LinearLayout(activity)
                dialogs.add(box, row, 6f)
            }
            row!!.addView(dialogs.button(e.label) { dialogs.pop(); switchEncoding(e) }, LayoutParams(0, -2, 1f))
        }
        dialogs.pushChoices(box)
    }

    /** How far the HEX cursor goes: in insert mode, one past the last byte. */
    private fun lastCursor() = if (page.inserting) doc.size else (doc.size - 1).coerceAtLeast(0)

    private fun toggleInsert() {
        if (!(editing && hex)) return
        page.inserting = !page.inserting
        insertKey.setTextColor(if (page.inserting) look.danger else look.accent)
        page.lowNibble = false
        page.cursor = page.cursor.coerceIn(0, lastCursor())
        say(if (page.inserting) "INSERT: DIGITS ADD NEW BYTES" else "OVERWRITE")
        page.invalidate()
    }

    /** Takes out the byte [offset] from the cursor: 0 the one it is on, -1 the one before. */
    private fun deleteByte(offset: Int) {
        if (!(editing && hex) || page.cursor < 0) return
        val at = page.cursor + offset
        if (at < 0 || at >= doc.size) return
        replace(at, at + 1, ByteArray(0))
        page.hit = null
        page.cursor = at.coerceIn(0, lastCursor())
        page.lowNibble = false
        page.reveal(page.cursor)
        header()
    }

    private fun type(digit: Int) {
        val at = page.cursor
        if (!(editing && hex) || at < 0) return
        // The first digit of an inserted byte makes it; the second fills it in.
        if (page.inserting && !page.lowNibble) {
            replace(at, at, byteArrayOf((digit shl 4).toByte()))
            page.hit = null
            page.lowNibble = true
            page.invalidate()
            header()
            return
        }
        if (at >= doc.size) return
        val old = doc.bytes(at, at + 1)[0].toInt() and 0xFF
        val new = if (page.lowNibble) (old and 0xF0) or digit else (old and 0x0F) or (digit shl 4)
        replace(at, at + 1, byteArrayOf(new.toByte()))
        if (page.lowNibble) moveCursor(1) else page.lowNibble = true
        page.invalidate()
        header()
    }

    private fun moveCursor(by: Long) {
        if (page.cursor < 0) return
        page.cursor = (page.cursor + by).coerceIn(0, lastCursor())
        page.lowNibble = false
        page.reveal(page.cursor)
        header()
    }

    private fun save(then: () -> Unit = {}) {
        if (!editing && !doc.dirty) return say("PRESS F6 TO EDIT")
        if (!commit()) return
        if (!doc.dirty) {
            say("NOTHING TO SAVE")
            return then()
        }
        val put = {
            run("SAVING", { progress ->
                write(doc) { at -> if (!progress(at)) throw InterruptedException() }
            }) {
                doc.saved()
                say("SAVED")
                onSaved()
                then()
            }
        }
        run("CHECKING", { changedOnDisk() }) { changed ->
            if (!changed) put()
            else dialogs.ask(
                "THE FILE CHANGED ON DISK", listOf(name, "Something else wrote to it since it was opened."),
                Dialogs.Choice("SAVE OVER IT", danger = true) { put() }, danger = true,
            )
        }
    }

    /** The HEX keys, except while typing a search: they would take the page's place. */
    private fun showKeypad() {
        val typingSearch = findField.hasFocus() || replaceField.hasFocus()
        keypad.visibility = if (editing && hex && !typingSearch) VISIBLE else GONE
    }

    /** Back and Esc: the search bar first, then the screen. */
    fun leave() {
        if (task == null && searchPanel.visibility == VISIBLE) return toggleSearch()
        exit()
    }

    private fun exit() {
        if (task != null) {
            task?.stop = true
            return
        }
        if (!unsaved) return dialogs.pop()
        dialogs.hideKeyboard()
        dialogs.ask(
            "SAVE THE CHANGES?", listOf(name),
            Dialogs.Choice("SAVE") { save { dialogs.pop() } },
            Dialogs.Choice("DISCARD", danger = true) { dialogs.pop() },
        )
    }

    // ------------------------------------------------------------------- search

    private fun toggleSearch() {
        if (searchPanel.visibility == VISIBLE) {
            searchPanel.visibility = GONE
            page.hit = null
            page.invalidate()
            dialogs.hideKeyboard()
            if (typing) field.requestFocus() else requestFocus()
        } else {
            searchPanel.visibility = VISIBLE
            dialogs.focus(findField)
        }
    }

    /** What the search fields ask for, or null with the reason said. */
    private fun query(): Query? {
        val typed = findField.text.toString()
        if (typed.isEmpty()) {
            say("TYPE WHAT TO FIND")
            return null
        }
        val byBytes = hex && asBytes.isChecked
        val key = "$typed\u0000$byBytes\u0000${matchCase.isChecked}\u0000$hex\u0000$encoding"
        return try {
            if (byBytes) {
                val pattern = hexPattern(typed) ?: run { say("HEX BYTES LOOK LIKE: 0D 0A ?? 41"); return null }
                Query(key, RawBytes, Wildcard(pattern, ignoreCase = false, raw = true), true)
            } else if (hex) {
                // In HEX the text is looked for as the bytes this encoding gives it.
                Query(key, RawBytes, Wildcard(RawBytes.decode(encoding.encode(typed)), ignoreCase = false), false)
            } else {
                Query(key, encoding, Wildcard(typed, ignoreCase = !matchCase.isChecked), false)
            }
        } catch (e: CannotEncode) {
            say(e.message ?: "")
            null
        }
    }

    private fun findNext() {
        if (task != null || !commit()) return
        val q = query() ?: return
        dialogs.hideKeyboard()
        val last = found
        val from = if (last != null && foundBy?.key == q.key) last.to else position()
        seek(q, from)
    }

    private fun seek(q: Query, from: Long) {
        run("SEARCHING", { Search(doc, q.codec, q.wildcard).next(from, it) }) { hit ->
            if (hit != null) {
                reveal(q, hit)
            } else if (from > 0) {
                dialogs.ask(
                    "END OF FILE REACHED", listOf("Nothing more below. Search again from the top?"),
                    Dialogs.Choice("FROM THE TOP") { seek(q, 0) },
                )
            } else {
                found = null
                page.hit = null
                page.invalidate()
                say("NOT FOUND")
            }
        }
    }

    private fun reveal(q: Query, hit: Hit) {
        found = hit
        foundBy = q
        if (typing) {
            if (hit.from < partFrom || hit.to > partTo) load(hit.from)
            val file = part ?: return
            val bytes = doc.bytes(partFrom, partTo)
            val a = file.charAt(bytes, (hit.from - partFrom).toInt())
            val b = file.charAt(bytes, (hit.to - partFrom).toInt())
            goTo(a, b - a)
        } else {
            page.hit = hit.from until hit.to
            if (editing) {
                page.cursor = hit.from
                page.lowNibble = false
            }
            page.reveal(hit.from)
            requestFocus()
        }
        say("FOUND")
        header()
    }

    private val lineEnd get() = if (crlf) "\r\n" else "\n"

    /** The bytes [hit] is to be replaced with. */
    private fun replacement(q: Query, hit: Hit, with: String): ByteArray {
        if (q.bytes) return RawBytes.encode(q.wildcard.replacement(hit.match, hexPattern(with)!!))
        if (!hex) return encoding.encode(q.wildcard.replacement(hit.match, with, lineEnd))
        val pattern = RawBytes.decode(encoding.encode(with))
        return RawBytes.encode(q.wildcard.replacement(hit.match, pattern, lineEnd))
    }

    private fun replacementText(q: Query): String? {
        val with = replaceField.text.toString()
        if (q.bytes && hexPattern(with) == null) {
            say("REPLACE WITH HEX BYTES, LIKE: 0D 0A")
            return null
        }
        return with
    }

    private fun replaceOne() {
        if (!editing || !commit()) return
        val q = query() ?: return
        val hit = found
        // Nothing found yet, or the search changed: find first, replace on the next press.
        if (hit == null || foundBy?.key != q.key) return findNext()
        val with = replacementText(q) ?: return
        dialogs.hideKeyboard()
        val bytes = try {
            replacement(q, hit, with)
        } catch (e: CannotEncode) {
            return say(e.message ?: "")
        }
        replace(hit.from, hit.to, bytes)
        page.hit = null
        if (typing) load(hit.from)
        page.invalidate()
        header()
        seek(q, hit.from + bytes.size)
    }

    private fun replaceAll() {
        if (!editing || !commit()) return
        val q = query() ?: return
        val with = replacementText(q) ?: return
        dialogs.hideKeyboard()
        run("SEARCHING", { progress ->
            val edits = ArrayList<Doc.Edit>()
            Search(doc, q.codec, q.wildcard).run(0, progress) { hit ->
                edits.add(Doc.Edit(hit.from, hit.to, replacement(q, hit, with)))
                edits.size < MOST
            }
            edits
        }) { edits ->
            if (edits.isEmpty()) {
                say("NOT FOUND")
            } else {
                val more = if (edits.size >= MOST) listOf("These are the first ${edits.size}; run it again for the rest.") else emptyList()
                dialogs.ask(
                    "REPLACE ${edits.size} MATCH${if (edits.size == 1) "" else "ES"}?", more + "Nothing is written until F2 SAVE.",
                    Dialogs.Choice("REPLACE ALL", danger = true) {
                        val at = position()
                        doc.apply(edits)
                        found = null
                        page.hit = null
                        part = null
                        rows = null
                        page.rows = null
                        withRows {
                            show(at.coerceAtMost(doc.size))
                            say("REPLACED ${edits.size}")
                        }
                    },
                )
            }
        }
    }

    // --------------------------------------------------------------------- keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val function = when (code) {
            KeyEvent.KEYCODE_F2 -> saveKey
            KeyEvent.KEYCODE_F4 -> hexKey
            KeyEvent.KEYCODE_F6 -> editKey
            KeyEvent.KEYCODE_F7 -> findKey
            KeyEvent.KEYCODE_F8 -> encodingKey
            KeyEvent.KEYCODE_F10 -> exitKey
            else -> null
        }
        val down = event.action == KeyEvent.ACTION_DOWN
        if (function != null) {
            if (down && event.repeatCount == 0) {
                // Shift+F7, as in Far: the next one.
                if (code == KeyEvent.KEYCODE_F7 && event.isShiftPressed) findNext() else function.performClick()
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_ESCAPE) {
            if (down) leave()
            return true
        }
        if (task != null) return true
        // Text fields get everything else.
        if (!isFocused) return super.dispatchKeyEvent(event)
        if (editing && hex) {
            val digit = Character.digit(event.unicodeChar.toChar(), 16)
            val move = when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1L
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1L
                KeyEvent.KEYCODE_DPAD_UP -> -16L
                KeyEvent.KEYCODE_DPAD_DOWN -> 16L
                else -> 0L
            }
            val edit: (() -> Unit)? = when (code) {
                KeyEvent.KEYCODE_INSERT -> ({ toggleInsert() })
                KeyEvent.KEYCODE_FORWARD_DEL -> ({ deleteByte(0) })
                KeyEvent.KEYCODE_DEL -> ({ deleteByte(-1) })
                else -> null
            }
            if (edit != null) {
                if (down) edit()
                return true
            }
            if (digit >= 0 || move != 0L) {
                if (down) if (digit >= 0) type(digit) else moveCursor(move)
                return true
            }
        }
        val scroll: (() -> Unit)? = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> ({ page.scrollRows(-1) })
            KeyEvent.KEYCODE_DPAD_DOWN -> ({ page.scrollRows(1) })
            KeyEvent.KEYCODE_PAGE_UP -> ({ page.page(-1) })
            KeyEvent.KEYCODE_PAGE_DOWN -> ({ page.page(1) })
            KeyEvent.KEYCODE_MOVE_HOME -> ({ page.home() })
            KeyEvent.KEYCODE_MOVE_END -> ({ page.end() })
            else -> null
        }
        if (scroll != null) {
            if (down) scroll()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val SAMPLE = 64L * 1024
        /** Up to this, the whole file is in the field at once. */
        const val WHOLE = 128L * 1024
        const val PART = 64L * 1024
        /** Replacements in one go; more would not fit in memory. */
        const val MOST = 300_000
    }
}
