package com.instinctazero.android

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.LinearLayout.LayoutParams

/** Native modal over the existing board. The study controller validates the target on reply. */
internal fun variationMenu(activity: Activity, ui: WorkspaceMenu, san: String, canPromote: Boolean,
                           choose: (String) -> Unit): Dialog = with(ui) {
    val dialog = Dialog(activity)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    var result = "cancel"
    fun finish(action: String) {
        result = action
        dialog.dismiss()
    }
    val sheet = column().apply {
        background = round(0xff30302e.toInt(), 22)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        addView(strip().apply {
            setPadding(dp(12), 0, 0, 0)
            addView(title("Variation · $san", 18f), LayoutParams(0, WRAP_CONTENT, 1f))
            addView(iconButton("\uf00d", "Close") { dialog.cancel() }, LayoutParams(dp(48), dp(48)))
        })
        fun option(symbol: String, label: String, action: String) {
            addView(row(symbol, label, forward = false) { finish(action) }.apply {
                background = feedback()
                minimumHeight = dp(54)
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        if (canPromote) option("\uf062", "Promote to main line", "promote")
        option("\uf1f8", "Delete variation", "delete")
        option("\uf00d", "Cancel", "cancel")
    }
    dialog.setContentView(column().apply {
        setPadding(dp(8), 0, dp(8), dp(8))
        addView(sheet)
    })
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setDimAmount(.44f)
        setLayout(MATCH_PARENT, WRAP_CONTENT)
    }
    dialog.setCanceledOnTouchOutside(true)
    dialog.setOnDismissListener { choose(result) }
    dialog.show()
    dialog
}
