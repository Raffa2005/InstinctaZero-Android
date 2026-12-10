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

/** Native library and naming form. The form never changes the analysis tree or PGNs. */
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
                background = ui.surface(0xff2a1618.toInt(), 12, 0xff522327.toInt())
                setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
                addView(ui.text(
                    privacy?.message(state.error, "Repertoire operation failed. Your saved copy is unchanged.") ?: state.error,
                    13.5f,
                ).apply { setTextColor(0xffff8a80.toInt()) })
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

            page.addView(ui.section("Private PC backups"))
            page.addView(ui.card(16) {
                addView(ui.text(statusLine, 15f).apply { typeface = Typeface.DEFAULT_BOLD })
                if (state.backup.optString("message").isNotBlank()) {
                    addView(ui.text(state.backup.getString("message"), 13.5f, true).apply {
                        setTextColor(WorkspaceMenu.ACCENT_AMBER)
                        setPadding(0, ui.dp(6), 0, 0)
                    })
                }
                addView(ui.text(
                    "Backups contain repertoire edits and selections. Games and original PGNs are not changed.",
                    13f,
                    true,
                ).apply { setPadding(0, ui.dp(8), 0, 0) })
            })

            if (state.restoreVersion.isNotEmpty()) {
                page.addView(ui.section("Restore this version?"))
                page.addView(ui.card(16) {
                    addView(ui.text(
                        "Your current repertoire edits are backed up first. This replaces only phone repertoire edits and selections. On a replacement phone, pair with the same PC and download its repertoire library, then restore here.",
                        14f,
                        true,
                    ).apply { setLineSpacing(0f, 1.25f) })
                    addView(ui.primaryButton(if (busy) "Restoring…" else "Restore repertoire edits") {
                        if (!busy) backupAction("restore", state.restoreVersion)
                    }.apply {
                        contentDescription = "Restore repertoire edits"
                        isEnabled = !busy
                        alpha = if (busy) 0.55f else 1f
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(16) })
                    addView(ui.ghostButton("Cancel") {
                        state.restoreVersion = ""
                        render()
                    }.apply {
                        contentDescription = "Cancel"
                        isEnabled = !busy
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })
                })
            } else {
                page.addView(ui.section("Actions"))
                page.addView(ui.cardGroup(listOf(
                    ui.row("\uf0ee", "Back up now", null, WorkspaceMenu.ACCENT_BLUE, true, null) {
                        if (!busy) backupAction("save", "")
                    }.apply { isEnabled = !busy },
                    ui.row("\uf021", "Refresh history", null, WorkspaceMenu.ACCENT_TEAL, true, null) {
                        if (!busy) backupAction("list", "")
                    }.apply { isEnabled = !busy },
                )))

                page.addView(ui.section("Saved versions"))
                val versions = state.backup.optJSONArray("versions")
                if (versions == null || versions.length() == 0) {
                    page.addView(ui.card(16) {
                        addView(ui.text("Connect to your PC and refresh to see saved versions.", 14f, true))
                    })
                } else {
                    val items = (0 until versions.length()).map { i ->
                        val item = versions.getJSONObject(i)
                        val fromThis = item.optBoolean("this_device")
                        ui.row(
                            "\uf017",
                            date(item.getLong("saved_ms")),
                            if (fromThis) "From this phone" else "From another paired phone",
                            if (fromThis) WorkspaceMenu.ACCENT_GREEN else WorkspaceMenu.ACCENT_INDIGO,
                            true,
                            null,
                        ) {
                            state.restoreVersion = item.getString("id")
                            render()
                        }.apply { isEnabled = !busy }
                    }
                    page.addView(ui.cardGroup(items))
                }
            }
            return ui.scroll(page)
        }

        if (state.editing) {
            if (privacy?.enabled == true && privacy.text(state.name) != state.name && !state.revealPrivateText) {
                page.addView(ui.section("Private name"))
                page.addView(ui.card(16) {
                    addView(ui.text("Renaming displays the original name, which contains hidden identity information.", 14f, true))
                    addView(ui.primaryButton("Show original name (reveals identity)") {
                        state.revealPrivateText = true
                        render()
                    }.apply { contentDescription = "Show original name (reveals identity)" }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(14) })
                    addView(ui.ghostButton("Cancel") {
                        state.editing = false
                        render()
                    }.apply { contentDescription = "Cancel" }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })
                })
                return ui.scroll(page)
            }

            page.addView(ui.section(if (state.id.isEmpty()) "New repertoire" else "Rename repertoire"))
            page.addView(ui.column().apply {
                background = ui.surface(WorkspaceMenu.BG_SURFACE, 14, 0xff2f3545.toInt())
                setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6))
                addView(EditText(context).apply {
                    hint = "Repertoire name"
                    contentDescription = "Repertoire name"
                    textSize = 16.5f
                    background = null
                    setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                    setHintTextColor(WorkspaceMenu.TEXT_TERTIARY)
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
                    background = ui.surface(WorkspaceMenu.BG_SURFACE, 12, WorkspaceMenu.BORDER_HAIRLINE)
                    setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
                    for (side in listOf("white", "black")) {
                        val label = side.replaceFirstChar(Char::uppercase)
                        val selected = state.side == side
                        addView(Button(context).apply {
                            text = label
                            contentDescription = label
                            textSize = 14.5f
                            isAllCaps = false
                            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                            setTextColor(if (selected) Color.WHITE else WorkspaceMenu.TEXT_SECONDARY)
                            minWidth = 0
                            minHeight = ui.dp(40)
                            backgroundTintList = null
                            background = RippleDrawable(
                                ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                                ui.surface(if (selected) WorkspaceMenu.ACCENT_BLUE else Color.TRANSPARENT, 9),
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
            page.addView(ui.primaryButton(submitLabel) {
                if (!state.busy) save(JSONObject().put("id", state.id).put("name", state.name).put("side", state.side))
            }.apply {
                contentDescription = submitDesc
                isEnabled = !state.busy
                alpha = if (state.busy) 0.55f else 1f
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(20) })

            page.addView(ui.ghostButton("Cancel") {
                state.editing = false
                state.error = ""
                render()
            }.apply {
                contentDescription = "Cancel"
                isEnabled = !state.busy
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })

            return ui.scroll(page)
        }

        // Library home
        page.addView(ui.row("\uf067", "New repertoire", "Create a custom repertoire on this phone", WorkspaceMenu.ACCENT_BLUE, true, null) {
            state.editing = true
            state.id = ""
            state.name = ""
            state.side = "white"
            state.error = ""
            state.revealPrivateText = false
            render()
        }.apply {
            background = RippleDrawable(
                ColorStateList.valueOf(0x330a84ff),
                ui.surface(WorkspaceMenu.BG_HERO, 14, WorkspaceMenu.BORDER_HERO),
                null,
            )
            (getChildAt(0) as? TextView)?.apply {
                setTextColor(Color.WHITE)
                background = ui.surface(WorkspaceMenu.ACCENT_BLUE, 9)
            }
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
                            ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                            ui.surface(WorkspaceMenu.BG_CONTROL, 9, WorkspaceMenu.BORDER_HAIRLINE),
                            null,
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
                        it.layoutParams = LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)).apply { marginStart = ui.dp(8) }
                    }
                } else null
                ui.row(
                    "\uf02d",
                    label,
                    sideLabel,
                    if (local) WorkspaceMenu.ACCENT_TEAL else WorkspaceMenu.ACCENT_AMBER,
                    true,
                    renameBtn,
                ) { open(rep.getString("id")) }
            }
            page.addView(ui.cardGroup(entries))
        }

        page.addView(ui.section("Tools"))
        page.addView(ui.cardGroup(listOf(
            ui.row("\uf0ee", "Backups and restore", "Sync phone edits with your PC", WorkspaceMenu.ACCENT_INDIGO, true, null) {
                state.backupsOpen = true
                state.restoreVersion = ""
                render()
                backupAction("list", "")
            },
            ui.row("\uf279", "Repertoire board", null, WorkspaceMenu.ACCENT_GREEN, true, null) { open(null) },
        )))

        return ui.scroll(page)
    }
}
