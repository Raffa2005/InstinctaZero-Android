package com.instinctazero.android

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.SeekBar
import org.json.JSONObject

/**
 * Native command surface for the active study. The local controller owns the settings,
 * valid choices and persistence. Touch and accessibility actions use the same commands.
 */
internal class WorkspaceSheet(
    private val host: Activity,
    private val send: (String,String) -> Unit
) {
    private val ui = WorkspaceMenu(host)
    private var dialog: Dialog? = null
    private var current = ""

    fun close() {
        dialog?.dismiss()
    }

    fun display(model: JSONObject) {
        if (host.isFinishing || host.isDestroyed) return
        val kind = model.optString("kind")
        if (kind.isEmpty()) {
            current = ""
            close()
            return
        }
        val sheet = dialog ?: Dialog(host).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Ink.canvas))
                setGravity(Gravity.BOTTOM)
                setDimAmount(.35f)
            }
            setOnDismissListener {
                if (dialog === this) {
                    dialog = null
                    if (current.isNotEmpty()) send("dismiss","")
                    current = ""
                }
            }
        }.also { dialog = it }
        current = kind
        val content = content(model)
        sheet.setContentView(content)
        sheet.window?.setLayout(-1,-2)
        if (!sheet.isShowing) sheet.show()
    }

    internal fun content(model: JSONObject): View = with(ui) {
        val page = column()
        val close = action("Close","\uf00d",base=Ink.bar) { send("dismiss","") }
        page.addView(bar(model.getString("title"),null,null,close))
        val body = column()
        val rows = model.getJSONArray("rows")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val key = row.optString("key")
            val label = row.optString("label")
            when (row.getString("type")) {
                "action" -> body.addView(row(row.getString("icon"),label) {
                    send(key,"")
                }.apply {
                    isEnabled = !row.optBoolean("disabled")
                    if (!isEnabled) alpha = .45f
                })
                "toggle" -> body.addView(toggle(label,row.optBoolean("on")) { send(key,it.toString()) })
                "note" -> body.addView(note(label))
                "choice" -> {
                    if (label.isNotBlank()) body.addView(section(label))
                    val choices = row.getJSONArray("choices")
                    body.addView(strip().apply {
                        for (j in 0 until choices.length()) {
                            val choice = choices.getJSONObject(j)
                            val text = choice.getString("label")
                            val on = choice.optBoolean("on")
                            val button = action(text,chosen=on) { send(key,choice.getString("value")) }
                            if (choices.length() >= 5) button.textSize = 12f
                            if (choice.optBoolean("disabled")) {
                                button.isEnabled = false
                                button.alpha = .55f
                            }
                            addView(button,width())
                        }
                    })
                }
                "slider" -> {
                    val values = row.getJSONArray("values")
                    val labels = row.getJSONArray("labels")
                    val selected = row.getInt("index")
                    val value = title(labels.getString(selected),14f).apply { setTextColor(Ink.active) }
                    body.addView(strip().apply {
                        setPadding(dp(18),dp(12),dp(18),0)
                        addView(text(label),width())
                        addView(value)
                    })
                    body.addView(SeekBar(host).apply {
                        max = values.length()-1
                        progress = selected
                        contentDescription = label
                        minimumHeight = dp(48)
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            private var dragging = false
                            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                            override fun onStopTrackingTouch(bar: SeekBar) {
                                dragging = false
                                send(key,values.getString(bar.progress))
                            }
                            override fun onProgressChanged(bar: SeekBar, next: Int, user: Boolean) {
                                value.text = labels.getString(next)
                                if (user && !dragging) send(key,values.getString(next))
                            }
                        })
                    },LinearLayout.LayoutParams(-1,dp(48)))
                }
            }
        }
        // Keep the category strip stationary while switching engine sources.
        if (model.optString("kind") == "settings") body.minimumHeight = dp(384)
        page.addView(scroll(body),LinearLayout.LayoutParams(-1,-2))
        page
    }
}
