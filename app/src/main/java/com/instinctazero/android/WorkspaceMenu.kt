package com.instinctazero.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Minimalist obsidian-black and whisper champagne-gold native UI components. */
internal class WorkspaceMenu(private val context: Context) {
    private val font = Typeface.createFromAsset(context.assets, "analysis/fonts/fontawesome-webfont.ttf")
    fun dp(n: Int): Int = (n * context.resources.displayMetrics.density + .5f).toInt()
    private fun dpf(n: Int): Float = dp(n).toFloat()

    companion object {
        const val BG_CANVAS = 0xff0c0c0e.toInt()
        const val BG_SURFACE = 0xff141417.toInt()
        const val BG_PRESSED = 0xff1e1e22.toInt()
        const val HAIRLINE = 0xff222226.toInt()
        const val DIVIDER = 0xff1f1f23.toInt()
        const val TEXT_PRIMARY = 0xfff2efe9.toInt()
        const val TEXT_SECONDARY = 0xff8e8b84.toInt()
        const val TEXT_MUTED = 0xff5e5c57.toInt()
        const val CHEVRON = 0xff4a4945.toInt()
        const val GOLD = 0xffc8b27e.toInt()
        const val GOLD_SURFACE = 0xff191713.toInt()
        const val GOLD_BORDER = 0xff463e2e.toInt()
        const val GOLD_BUTTON_FILL = 0xff1b1812.toInt()
        const val GOLD_BUTTON_BORDER = 0xff6b5d3f.toInt()
        const val SAGE = 0xff86a873.toInt()
        const val ROSE = 0xffd4726a.toInt()
        const val RIPPLE = 0x1fc8b27e
    }

    fun surface(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Int = 1) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp)
        if (strokeColor != 0) setStroke(dp(strokeDp), strokeColor)
    }

    fun text(label: String, size: Float = 16f, muted: Boolean = false) = TextView(context).apply {
        text = label
        textSize = size
        setTextColor(if (muted) TEXT_SECONDARY else TEXT_PRIMARY)
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun section(label: String) = TextView(context).apply {
        text = label.uppercase()
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
        setTextColor(TEXT_MUTED)
        setPadding(dp(4), dp(18), dp(4), dp(6))
    }

    fun row(icon: String, title: String, subtitle: String? = null, action: () -> Unit): LinearLayout =
        row(icon, title, subtitle, false, true, null, action)

    fun row(
        icon: String,
        title: String,
        subtitle: String? = null,
        accentIcon: Boolean = false,
        showChevron: Boolean = true,
        trailing: View? = null,
        action: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minimumHeight = dp(if (subtitle == null) 52 else 64)
        background = RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            surface(BG_SURFACE, 12, HAIRLINE),
            null,
        )
        isClickable = true
        isFocusable = true
        contentDescription = listOfNotNull(title, subtitle).joinToString(". ")
        addView(TextView(context).apply {
            text = icon
            textSize = 17f
            typeface = font
            gravity = Gravity.CENTER
            setTextColor(if (accentIcon) GOLD else TEXT_SECONDARY)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(28)).apply { marginEnd = dp(12) })
        addView(column().apply {
            addView(text(title, 16f).apply { typeface = Typeface.DEFAULT_BOLD })
            if (subtitle != null) addView(text(subtitle, 12.5f, true).apply { setPadding(0, dp(2), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing)
        if (showChevron) {
            addView(TextView(context).apply {
                text = "\uf105"
                textSize = 15f
                typeface = font
                gravity = Gravity.CENTER
                setTextColor(CHEVRON)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(16), dp(24)).apply { marginStart = dp(8) })
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
    }

    fun listGroup(entries: List<View>): View = column().apply {
        background = surface(BG_SURFACE, 12, HAIRLINE)
        clipToOutline = true
        for ((i, entry) in entries.withIndex()) {
            if (i > 0) addView(
                View(context).apply { setBackgroundColor(DIVIDER) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(50)
                    marginEnd = dp(14)
                },
            )
            entry.background = RippleDrawable(ColorStateList.valueOf(RIPPLE), null, surface(Color.WHITE, 4))
            addView(entry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    fun card(paddingDp: Int = 16, content: LinearLayout.() -> Unit): View = column().apply {
        background = surface(BG_SURFACE, 12, HAIRLINE)
        setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
        content()
    }

    private fun styledButton(
        label: String,
        fill: Int,
        stroke: Int,
        textColor: Int,
        bold: Boolean,
        action: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        setTextColor(textColor)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        minWidth = 0
        minHeight = dp(46)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        backgroundTintList = null
        background = RippleDrawable(
            ColorStateList.valueOf(RIPPLE),
            surface(fill, 10, stroke),
            null,
        )
        setOnClickListener { action() }
    }

    fun goldButton(label: String, action: () -> Unit): Button =
        styledButton(label, GOLD_BUTTON_FILL, GOLD_BUTTON_BORDER, TEXT_PRIMARY, true, action)

    fun subtleButton(label: String, action: () -> Unit): Button =
        styledButton(label, 0xff161619.toInt(), 0xff27272c.toInt(), 0xffd8d5ce.toInt(), false, action)

    fun destructiveButton(label: String, action: () -> Unit): Button =
        styledButton(label, 0xff1e1414.toInt(), 0xff4b2a29.toInt(), ROSE, true, action)

    fun ghostButton(label: String, action: () -> Unit): Button =
        styledButton(label, Color.TRANSPARENT, 0, TEXT_SECONDARY, false, action)

    fun scroll(content: View) = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(content)
    }

    fun home(
        paired: Boolean,
        connection: String,
        analysis: () -> Unit,
        games: () -> Unit,
        library: () -> Unit,
        repertoire: () -> Unit,
        profile: () -> Unit,
        editor: () -> Unit,
        privacy: View? = null,
    ): View = scroll(column().apply {
        setPadding(dp(16), dp(14), dp(16), dp(24))
        addView(row("\uf201", "Analysis board", null, true, true, null, analysis).apply {
            minimumHeight = dp(58)
            background = RippleDrawable(
                ColorStateList.valueOf(RIPPLE),
                surface(GOLD_SURFACE, 12, GOLD_BORDER),
                null,
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        })

        addView(listGroup(listOf(
            row("\uf044", "Board editor", null, false, true, null, editor),
            row("\uf009", "Games", if (paired) null else "PC not paired", false, true, null, games),
        )))

        addView(View(context), LinearLayout.LayoutParams(1, dp(12)))
        addView(listGroup(listOf(
            row("\uf02d", "Repertoire library", null, false, true, null, library),
            row("\uf279", "Repertoire board", null, false, true, null, repertoire),
        )))

        addView(View(context), LinearLayout.LayoutParams(1, dp(12)))
        addView(listGroup(listOf(
            row("\uf108", "Account / PC", connection, paired, true, null, profile),
        )))

        privacy?.let {
            addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            })
        }
    })
}
