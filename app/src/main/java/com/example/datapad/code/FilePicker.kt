package com.example.datapad.code

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.example.datapad.files.AuthNeeded
import com.example.datapad.files.Dialogs
import com.example.datapad.files.FileHub
import com.example.datapad.files.FileItem
import com.example.datapad.files.FileOps
import com.example.datapad.files.Paths
import com.example.datapad.files.SortKey
import com.example.datapad.files.signIn
import com.example.datapad.files.sortItems
import com.example.datapad.ui.Look

/** The editor's OPEN and SAVE AS: one list of folders and files, on this device or a share. */
@SuppressLint("SetTextI18n")
class FilePicker(
    private val activity: Activity,
    private val look: Look,
    private val dialogs: Dialogs,
    private val hub: FileHub,
) {
    private val main = Handler(Looper.getMainLooper())

    /**
     * With [name] it saves: a name is typed and [picked] gets the whole path.
     * Without, a file is tapped. [folder] is told where the list was left.
     */
    fun show(start: String, name: String?, folder: (String) -> Unit, picked: (String) -> Unit) {
        var dir = start
        var generation = 0
        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val where = dialogs.field(start, "\\\\server\\share or /path")
        val file = name?.let { dialogs.field(it, "file name") }
        val status = dialogs.label("", look.textDim.color, 12f)

        fun done(path: String) {
            folder(dir)
            dialogs.pop()
            picked(path)
        }

        fun row(text: String, color: Int, tap: () -> Unit): View = dialogs.label(text, color).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = look.dp(38f).toInt()
            setPadding(look.dp(8f).toInt(), 0, look.dp(8f).toInt(), 0)
            setOnClickListener { tap() }
        }

        fun list(to: String) {
            dir = to
            val mine = ++generation
            rows.removeAllViews()
            if (dir == Paths.PLACES) {
                where.setText("")
                status.text = "PLACES"
                for ((label, target) in hub.places()) rows.addView(row("[$label]", look.accent) { list(target) })
                return
            }
            where.setText(dir)
            status.text = "READING..."
            val asked = dir
            hub.worker.execute {
                val result = runCatching { sortItems(hub.fs(asked).list(asked), SortKey.NAME, false) }
                main.post {
                    if (mine != generation) return@post
                    rows.addView(row("[..]", look.accent) { list(Paths.parent(asked)) })
                    val items: List<FileItem> = result.getOrDefault(emptyList())
                    for (item in items.take(MOST)) {
                        val path = Paths.child(asked, item.name)
                        rows.addView(
                            if (item.isDir) row("[${item.name}]", look.accent) { list(path) }
                            else row("${item.name}   ${Paths.shortSize(item.size)}", look.textDim.color) {
                                if (file == null) done(path) else file.setText(item.name)
                            },
                        )
                    }
                    val e = result.exceptionOrNull()
                    status.text = when {
                        e != null -> FileOps.reason(e)
                        items.size > MOST -> "THE FIRST $MOST OF ${items.size}: TYPE THE PATH"
                        else -> "${items.size} HERE"
                    }
                    if (e is AuthNeeded) signIn(activity, look, dialogs, hub, e) { list(asked) }
                }
            }
        }

        fun go() {
            val path = Paths.normalise(where.text.toString())
            if (path == null) where.error = "A SERVER AND A SHARE, OR /PATH"
            else {
                dialogs.hideKeyboard()
                list(path)
            }
        }

        fun save() {
            val typed = file?.text?.toString()?.trim().orEmpty()
            if (typed.isEmpty() || typed.any { it == '/' || it == '\\' } || typed == "." || typed == "..") {
                file?.error = "A FILE NAME"
            } else if (dir == Paths.PLACES) {
                status.text = "PICK A FOLDER FIRST"
            } else {
                done(Paths.child(dir, typed))
            }
        }

        val box = dialogs.box(if (name == null) "OPEN" else "SAVE AS")
        box.removeAllViews()
        val head = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(dialogs.label(if (name == null) "OPEN" else "SAVE AS", size = 16f), LinearLayout.LayoutParams(0, -2, 1f))
        val buttons = ArrayList<TextView>()
        buttons += dialogs.button("PLACES") { list(Paths.PLACES) }
        buttons += dialogs.button("GO") { go() }
        if (name != null) buttons += dialogs.button("SAVE") { save() }
        buttons += dialogs.button("CANCEL") { dialogs.pop() }
        head.addView(dialogs.row(*buttons.toTypedArray()))
        box.addView(head)
        dialogs.add(box, where)
        if (file != null) dialogs.add(box, file)
        dialogs.add(box, status, 4f)
        box.addView(rows, LinearLayout.LayoutParams(-1, -2))
        // One scrolling column: above a keyboard there is no room for a list of its own.
        val whole = ScrollView(activity).apply {
            isFillViewport = true
            addView(box)
        }
        dialogs.push(whole, full = true)
        list(dir)
    }

    private companion object {
        const val MOST = 400
    }
}
