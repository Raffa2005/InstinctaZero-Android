package com.instinctazero.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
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

/** Minimalist repertoire library and backup controls. Source PGNs never change. */
internal object RepertoireLibraryView {
    fun build(
        context: Context,
        state: RepertoireLibraryState,
        render: () -> Unit,
        save: (JSONObject) -> Unit,
        open: (String?) -> Unit,
        privacy: AccountPrivacy? = null,
        backupAction: (String, String) -> Unit = { _, _ -> },
    ): View {
        val ui = WorkspaceMenu(context)
        val font = Typeface.createFromAsset(context.assets, "analysis/fonts/fontawesome-webfont.ttf")
        val page = ui.column().apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(24)) }

        if (state.error.isNotBlank()) {
            page.addView(ui.column().apply {
                background = ui.surface(0xff1e1414.toInt(), 10, 0xff4b2a29.toInt())
                setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
                addView(ui.text(
                    privacy?.message(state.error, "Repertoire operation failed. Your saved copy is unchanged.") ?: state.error,
                    13.5f,
                ).apply { setTextColor(WorkspaceMenu.ROSE) })
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(12) })
        }

        if (state.backupsOpen) {
            val busy = state.backup.optBoolean("busy")
            val saved = state.backup.optLong("saved_ms")
            val date = { ms: Long ->
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))
            }
            val statusLine = when {
                busy -> "Connecting to your PC…"
                state.backup.optBoolean("pending") -> "Changes saved on this phone · PC backup pending"
                saved > 0 -> "Last saved: ${date(saved)}"
                else -> "No confirmed backup from this phone yet"
            }

            page.addView(ui.card(14) {
                addView(ui.text(statusLine, 14.5f).apply { typeface = Typeface.DEFAULT_BOLD })
                if (state.backup.optString("message").isNotBlank()) {
                    addView(ui.text(state.backup.getString("message"), 13f, true).apply {
                        setTextColor(WorkspaceMenu.GOLD)
                        setPadding(0, ui.dp(6), 0, 0)
                    })
                }
                addView(ui.text(
                    "Backups contain repertoire edits and selections. Games and original PGNs are not changed.",
                    12.5f,
                    true,
                ).apply { setPadding(0, ui.dp(6), 0, 0) })
            })

            if (state.restoreVersion.isNotEmpty()) {
                page.addView(ui.section("Restore this version?"))
                page.addView(ui.card(16) {
                    addView(ui.text(
                        "Your current repertoire edits are backed up first. This replaces only phone repertoire edits and selections. On a replacement phone, pair with the same PC and download its repertoire library, then restore here.",
                        13.5f,
                        true,
                    ).apply { setLineSpacing(0f, 1.25f) })
                    addView(ui.goldButton(if (busy) "Restoring…" else "Restore repertoire edits") {
                        if (!busy) backupAction("restore", state.restoreVersion)
                    }.apply {
                        contentDescription = "Restore repertoire edits"
                        isEnabled = !busy
                        alpha = if (busy) 0.5f else 1f
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(16) })
                    addView(ui.ghostButton("Cancel") {
                        state.restoreVersion = ""
                        render()
                    }.apply {
                        contentDescription = "Cancel"
                        isEnabled = !busy
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
                })
            } else {
                page.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(ui.goldButton("Back up now") {
                        if (!busy) backupAction("save", "")
                    }.apply { isEnabled = !busy }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(8) })
                    addView(ui.subtleButton("Refresh") {
                        if (!busy) backupAction("list", "")
                    }.apply {
                        contentDescription = "Refresh history"
                        isEnabled = !busy
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })

                page.addView(ui.section("Saved versions"))
                val versions = state.backup.optJSONArray("versions")
                if (versions == null || versions.length() == 0) {
                    page.addView(ui.card(14) {
                        addView(ui.text("Connect to your PC and refresh to see saved versions.", 13.5f, true))
                    })
                } else {
                    val items = (0 until versions.length()).map { i ->
                        val item = versions.getJSONObject(i)
                        val fromThis = item.optBoolean("this_device")
                        ui.row(
                            "\uf017",
                            date(item.getLong("saved_ms")),
                            if (fromThis) "From this phone" else "From another paired phone",
                            fromThis,
                            true,
                            null,
                        ) {
                            state.restoreVersion = item.getString("id")
                            render()
                        }.apply { isEnabled = !busy }
                    }
                    page.addView(ui.listGroup(items))
                }
            }
            return ui.scroll(page)
        }

        if (state.editing) {
            if (privacy?.enabled == true && privacy.text(state.name) != state.name && !state.revealPrivateText) {
                page.addView(ui.section("Private name"))
                page.addView(ui.card(16) {
                    addView(ui.text("Renaming displays the original name, which contains hidden identity information.", 13.5f, true))
                    addView(ui.goldButton("Show original name (reveals identity)") {
                        state.revealPrivateText = true
                        render()
                    }.apply { contentDescription = "Show original name (reveals identity)" }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(14) })
                    addView(ui.ghostButton("Cancel") {
                        state.editing = false
                        render()
                    }.apply { contentDescription = "Cancel" }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
                })
                return ui.scroll(page)
            }

            page.addView(ui.section(if (state.id.isEmpty()) "New repertoire" else "Rename repertoire"))
            page.addView(ui.column().apply {
                background = ui.surface(WorkspaceMenu.BG_SURFACE, 10, 0xff2d2c28.toInt())
                setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4))
                addView(EditText(context).apply {
                    hint = "Repertoire name"
                    contentDescription = "Repertoire name"
                    textSize = 16f
                    background = null
                    setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                    setHintTextColor(WorkspaceMenu.TEXT_MUTED)
                    setPadding(0, ui.dp(10), 0, ui.dp(10))
                    setSingleLine()
                    filters = arrayOf(InputFilter.LengthFilter(80))
                    setText(state.name)
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { state.name = s.toString() }
                        override fun afterTextChanged(s: Editable?) {}
                    })
                })
            })

            if (state.id.isEmpty()) {
                page.addView(ui.section("Play as"))
                page.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = ui.surface(WorkspaceMenu.BG_SURFACE, 10, WorkspaceMenu.HAIRLINE)
                    setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3))
                    for (side in listOf("white", "black")) {
                        val label = side.replaceFirstChar(Char::uppercase)
                        val selected = state.side == side
                        addView(Button(context).apply {
                            text = label
                            contentDescription = label
                            textSize = 14f
                            isAllCaps = false
                            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                            setTextColor(if (selected) WorkspaceMenu.TEXT_PRIMARY else WorkspaceMenu.TEXT_SECONDARY)
                            minWidth = 0
                            minHeight = ui.dp(38)
                            backgroundTintList = null
                            background = RippleDrawable(
                                ColorStateList.valueOf(WorkspaceMenu.RIPPLE),
                                if (selected) ui.surface(WorkspaceMenu.GOLD_SURFACE, 8, WorkspaceMenu.GOLD_BORDER) else null,
                                null,
                            )
                            isSelected = selected
                            setOnClickListener {
                                state.side = side
                                render()
                            }
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    }
                })
            }

            val submitLabel = if (state.busy) "Saving…" else if (state.id.isEmpty()) "Create repertoire" else "Save name"
            val submitDesc = if (state.id.isEmpty()) "Create repertoire" else "Save name"
            page.addView(ui.goldButton(submitLabel) {
                if (!state.busy) save(JSONObject().put("id", state.id).put("name", state.name).put("side", state.side))
            }.apply {
                contentDescription = submitDesc
                isEnabled = !state.busy
                alpha = if (state.busy) 0.5f else 1f
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(18) })

            page.addView(ui.ghostButton("Cancel") {
                state.editing = false
                state.error = ""
                render()
            }.apply {
                contentDescription = "Cancel"
                isEnabled = !state.busy
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })

            return ui.scroll(page)
        }

        // Minimalist library home: two compact top controls, clean grouped rows, no duplicate buttons.
        page.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.goldButton("+ New repertoire") {
                state.editing = true
                state.id = ""
                state.name = ""
                state.side = "white"
                state.error = ""
                state.revealPrivateText = false
                render()
            }.apply { contentDescription = "New repertoire" }, LinearLayout.LayoutParams(0, -2, 1.2f).apply { marginEnd = ui.dp(8) })
            addView(ui.subtleButton("Backups") {
                state.backupsOpen = true
                state.restoreVersion = ""
                render()
                backupAction("list", "")
            }.apply { contentDescription = "Backups and restore" }, LinearLayout.LayoutParams(0, -2, 1f))
        })

        val rows = state.catalog.optJSONArray("repertoires")
        for (local in listOf(true, false)) {
            val reps = if (rows == null) emptyList() else (0 until rows.length())
                .map { rows.getJSONObject(it) }
                .filter { it.optBoolean("local") == local }
            if (reps.isEmpty()) continue
            page.addView(ui.section(if (local) "On this phone" else "From your PC"))
            val entries = reps.map { rep ->
                val rawName = rep.getString("name")
                val label = privacy?.text(rawName) ?: rawName
                val sideLabel = rep.getString("side").replaceFirstChar(Char::uppercase)
                val renameBtn = if (local) {
                    TextView(context).apply {
                        text = "\uf040"
                        textSize = 14f
                        typeface = font
                        gravity = Gravity.CENTER
                        setTextColor(WorkspaceMenu.TEXT_SECONDARY)
                        contentDescription = "Rename $label"
                        isClickable = true
                        isFocusable = true
                        background = RippleDrawable(
                            ColorStateList.valueOf(WorkspaceMenu.RIPPLE),
                            null,
                            ui.surface(Color.WHITE, 18),
                        )
                        setOnClickListener {
                            state.editing = true
                            state.id = rep.getString("id")
                            state.name = rawName
                            state.side = rep.getString("side")
                            state.revealPrivateText = false
                            render()
                        }
                    }.also {
                        it.layoutParams = LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)).apply { marginStart = ui.dp(4) }
                    }
                } else null
                ui.row("\uf02d", label, sideLabel, !local, true, renameBtn) { open(rep.getString("id")) }
            }
            page.addView(ui.listGroup(entries))
        }

        return ui.scroll(page)
    }
}
