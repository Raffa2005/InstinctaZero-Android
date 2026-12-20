package com.instinctazero.android

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.text.InputFilter
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONObject

internal class RepertoireLibraryState {
    var catalog = JSONObject()
    var editing = false
    var id = ""
    var name = ""
    var side = "white"
    var busy = false
    var error = ""
    var revealPrivateText = false
    var backupsOpen = false
    var backup = JSONObject()
    var restoreVersion = ""
}

/** The same library state drives browsing, naming and explicit restore confirmation. */
internal object RepertoireLibraryView {
    fun build(context: Context, state: RepertoireLibraryState, render: () -> Unit,
        save: (JSONObject) -> Unit, open: (String?) -> Unit, privacy: AccountPrivacy? = null,
        backupAction: (String,String) -> Unit = { _,_ -> }): android.view.View = with(WorkspaceMenu(context)) {
        fun start(id: String = "", name: String = "", side: String = "white") {
            state.id = id
            state.name = name
            state.side = side
            state.error = ""
            state.editing = true
            state.revealPrivateText = false
            render()
        }
        fun cancel() {
            state.editing = false
            state.error = ""
            render()
        }
        val page = column()
        if (state.error.isNotBlank()) page.addView(note(privacy?.message(state.error,
            "Could not update repertoire. The saved copy is unchanged.") ?: state.error,true))
        if (state.backupsOpen) {
            val backup = state.backup
            val busy = backup.optBoolean("busy")
            fun date(ms: Long) = java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT
            ).format(java.util.Date(ms))
            fun command(label: String, run: () -> Unit) = action(label,chosen=true) {
                if (!busy) run()
            }.apply { isEnabled = !busy; if (busy) alpha = .5f }
            val saved = backup.optLong("saved_ms")
            page.addView(section(when {
                busy -> "Connecting to PC…"
                backup.optBoolean("pending") -> "Saved locally · PC backup pending"
                saved > 0 -> "Last backup  ·  " + date(saved)
                else -> "No confirmed PC backup"
            }))
            if (backup.optString("message").isNotBlank()) {
                val message = backup.getString("message")
                page.addView(note(privacy?.text(message) ?: message))
            }
            page.addView(note("Repertoire edits and selections only. Games and original PGNs are not changed."))
            val versions = backup.optJSONArray("versions")
            if (state.restoreVersion.isNotEmpty()) {
                val chosen = (0 until (versions?.length() ?: 0)).map { versions!!.getJSONObject(it) }
                    .find { it.optString("id") == state.restoreVersion }
                page.addView(section("Restore " + (chosen?.let { date(it.getLong("saved_ms")) } ?: "this version") + "?"))
                page.addView(note("This replaces local edits and selections after backing up the current version."))
                page.addView(command("Restore repertoire edits") { backupAction("restore",state.restoreVersion) })
                page.addView(action("Cancel") { state.restoreVersion = ""; render() }.apply { isEnabled = !busy })
            } else {
                page.addView(strip().apply {
                    addView(command("Back up now") { backupAction("save","") },width())
                    addView(action("Refresh history") { if (!busy) backupAction("list","") }.apply { isEnabled = !busy },width())
                })
                page.addView(section("Saved versions"))
                if (versions == null || versions.length() == 0) page.addView(note("Connect to your PC and refresh history."))
                else for (i in 0 until versions.length()) {
                    val item = versions.getJSONObject(i)
                    val origin = if (item.optBoolean("this_device")) "From this phone" else "From another paired phone"
                    page.addView(row("\uf017",date(item.getLong("saved_ms")),origin) {
                        state.restoreVersion = item.getString("id")
                        render()
                    }.apply { isEnabled = !busy })
                }
            }
        } else if (state.editing) {
            if (privacy?.enabled == true && privacy.text(state.name) != state.name && !state.revealPrivateText) {
                page.addView(note("Showing the original name reveals identity information."))
                page.addView(row("\uf06e","Show original name") { state.revealPrivateText = true; render() })
                page.addView(action("Cancel",run=::cancel))
                return@with scroll(page)
            }
            page.addView(section("Repertoire name"))
            val input = EditText(context).apply {
                hint = "Name"
                contentDescription = "Repertoire name"
                textSize = 17f
                minimumHeight = dp(50)
                isEnabled = !state.busy
                setTextColor(Ink.primary)
                setHintTextColor(Ink.muted)
                setSingleLine()
                filters = arrayOf(InputFilter.LengthFilter(80))
                setText(state.name)
                setSelection(length())
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { state.name = s.toString() }
                    override fun afterTextChanged(s: Editable?) {}
                })
            }
            page.addView(input,LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(14),0,dp(14),dp(10)) })
            if (state.id.isEmpty()) {
                page.addView(section("Play as"))
                val choices = strip()
                fun colors() {
                    choices.removeAllViews()
                    for (color in listOf("white","black")) {
                        choices.addView(action(color.replaceFirstChar(Char::uppercase),chosen=state.side == color) {
                            state.side = color
                            colors()
                        }.apply { isEnabled = !state.busy },width())
                    }
                }
                colors()
                page.addView(choices)
            }
            page.addView(rule())
            page.addView(strip().apply {
                setPadding(dp(16),dp(22),dp(16),0)
                addView(action("Cancel",run=::cancel).apply { isEnabled = !state.busy },width())
                val label = if (state.busy) "Saving…" else if (state.id.isEmpty()) "Create repertoire" else "Save name"
                addView(action(label,chosen=true) {
                    if (!state.busy) save(JSONObject().put("id",state.id).put("name",state.name).put("side",state.side))
                }.apply { isEnabled = !state.busy },LinearLayout.LayoutParams(0,-2,1.7f))
            })
        } else {
            page.addView(row("\uf067","New repertoire") { start() })
            page.addView(row("\uf279","Repertoire board") { open(null) })
            page.addView(row("\uf0ee","Backups and restore") {
                state.backupsOpen = true
                state.restoreVersion = ""
                render()
                backupAction("list","")
            })
            page.addView(rule())
            val books = state.catalog.optJSONArray("repertoires") ?: org.json.JSONArray()
            val items = (0 until books.length()).map { books.getJSONObject(it) }
            for (local in listOf(true,false)) {
                val sectionBooks = items.filter { it.optBoolean("local") == local }
                if (sectionBooks.isEmpty()) continue
                page.addView(section(if (local) "On this phone" else "From your PC"))
                for (book in sectionBooks) {
                    val name = book.getString("name")
                    val label = privacy?.text(name) ?: name
                    val side = book.getString("side")
                    val id = book.getString("id")
                    page.addView(strip().apply {
                        addView(row(if (side == "white") "\uf10c" else "\uf111",label,side.replaceFirstChar(Char::uppercase)) {
                            open(id)
                        },width())
                        if (local) addView(action("Rename $label","\uf040") { start(id,name,side) })
                    })
                    page.addView(rule(58))
                }
            }
        }
        scroll(page)
    }
}
