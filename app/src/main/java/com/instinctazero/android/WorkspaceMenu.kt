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

/** Shared native menu language: InsetGrouped surfaces, crisp typography, iOS-inspired accents. */
internal class WorkspaceMenu(private val context: Context) {
    private val font = Typeface.createFromAsset(context.assets, "analysis/fonts/fontawesome-webfont.ttf")
    fun dp(n: Int): Int = (n * context.resources.displayMetrics.density + .5f).toInt()
    private fun dpf(n: Int): Float = dp(n).toFloat()

    companion object {
        const val BG_CANVAS = 0xff0b0c0e.toInt()
        const val BG_SURFACE = 0xff16181d.toInt()
        const val BG_CONTROL = 0xff1e2129.toInt()
        const val BG_HERO = 0xff141a24.toInt()
        const val BORDER_HERO = 0xff243854.toInt()
        const val BORDER_HAIRLINE = 0xff232732.toInt()
        const val DIVIDER_INSET = 0xff222630.toInt()
        const val TEXT_PRIMARY = 0xfff5f6f8.toInt()
        const val TEXT_SECONDARY = 0xff9ba1ae.toInt()
        const val TEXT_TERTIARY = 0xff6b7280.toInt()
        const val CHEVRON_COLOR = 0xff525866.toInt()
        const val ACCENT_BLUE = 0xff0a84ff.toInt()
        const val ACCENT_BLUE_LIGHT = 0xff409cff.toInt()
        const val ACCENT_GREEN = 0xff30d158.toInt()
        const val ACCENT_RED = 0xffff453a.toInt()
        const val ACCENT_AMBER = 0xffff9f0a.toInt()
        const val ACCENT_INDIGO = 0xff5e5ce6.toInt()
        const val ACCENT_TEAL = 0xff32ade6.toInt()
        const val ACCENT_PURPLE = 0xffbf5af2.toInt()
        const val RIPPLE_NEUTRAL = 0x22ffffff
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
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.06f
        setTextColor(TEXT_TERTIARY)
        setPadding(dp(4), dp(18), dp(4), dp(8))
    }

    fun iconBadge(icon: String, accent: Int, solid: Boolean = false): View = TextView(context).apply {
        text = icon
        textSize = 15f
        typeface = font
        gravity = Gravity.CENTER
        setTextColor(if (solid) Color.WHITE else accent)
        val fill = if (solid) accent else ((0x2e shl 24) or (accent and 0x00ffffff))
        background = surface(fill, 9)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }.also {
        it.layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(14) }
    }

    fun row(icon: String, title: String, subtitle: String? = null, action: () -> Unit): LinearLayout =
        row(icon, title, subtitle, ACCENT_BLUE, true, null, action)

    fun row(
        icon: String,
        title: String,
        subtitle: String? = null,
        accent: Int = ACCENT_BLUE,
        showChevron: Boolean = true,
        trailing: View? = null,
        action: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(11), dp(14), dp(11))
        minimumHeight = dp(if (subtitle == null) 54 else 66)
        background = RippleDrawable(
            ColorStateList.valueOf(RIPPLE_NEUTRAL),
            surface(BG_SURFACE, 14, BORDER_HAIRLINE),
            null,
        )
        isClickable = true
        isFocusable = true
        contentDescription = listOfNotNull(title, subtitle).joinToString(". ")
        addView(iconBadge(icon, accent))
        addView(column().apply {
            addView(text(title, 16f).apply { typeface = Typeface.DEFAULT_BOLD })
            if (subtitle != null) addView(text(subtitle, 13f, true).apply { setPadding(0, dp(2), 0, 0) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing)
        if (showChevron) {
            addView(TextView(context).apply {
                text = "\uf105"
                textSize = 16f
                typeface = font
                gravity = Gravity.CENTER
                setTextColor(CHEVRON_COLOR)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(18), dp(26)).apply { marginStart = dp(8) })
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        }
    }

    fun cardGroup(entries: List<View>): View = column().apply {
        background = surface(BG_SURFACE, 14, BORDER_HAIRLINE)
        clipToOutline = true
        for ((i, entry) in entries.withIndex()) {
            if (i > 0) addView(
                View(context).apply { setBackgroundColor(DIVIDER_INSET) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(62)
                    marginEnd = dp(14)
                },
            )
            entry.background = RippleDrawable(ColorStateList.valueOf(RIPPLE_NEUTRAL), null, surface(Color.WHITE, 6))
            addView(entry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    fun card(paddingDp: Int = 16, content: LinearLayout.() -> Unit): View = column().apply {
        background = surface(BG_SURFACE, 14, BORDER_HAIRLINE)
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
        textSize = 15.5f
        isAllCaps = false
        setTextColor(textColor)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        minWidth = 0
        minHeight = dp(48)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        backgroundTintList = null
        background = RippleDrawable(
            ColorStateList.valueOf(RIPPLE_NEUTRAL),
            surface(fill, 12, stroke),
            null,
        )
        setOnClickListener { action() }
    }

    fun primaryButton(label: String, action: () -> Unit): Button =
        styledButton(label, ACCENT_BLUE, 0, Color.WHITE, true, action)

    fun secondaryButton(label: String, action: () -> Unit): Button =
        styledButton(label, BG_CONTROL, 0xff2d3240.toInt(), TEXT_PRIMARY, false, action)

    fun destructiveButton(label: String, action: () -> Unit): Button =
        styledButton(label, 0xff2a1618.toInt(), 0xff522327.toInt(), ACCENT_RED, true, action)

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
        // Primary hero destination
        addView(row(
            "\uf201",
            "Analysis board",
            "Board, Leela & Stockfish",
            ACCENT_BLUE,
            true,
            null,
            analysis,
        ).apply {
            setPadding(dp(16), dp(14), dp(14), dp(14))
            minimumHeight = dp(72)
            background = RippleDrawable(
                ColorStateList.valueOf(0x330a84ff),
                surface(BG_HERO, 16, BORDER_HERO),
                null,
            )
            // Upgrade the hero icon tile to solid Apple Blue
            (getChildAt(0) as? TextView)?.apply {
                setTextColor(Color.WHITE)
                background = surface(ACCENT_BLUE, 10)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        })

        addView(section("Workspace"))
        addView(cardGroup(listOf(
            row("\uf044", "Board editor", null, ACCENT_INDIGO, true, null, editor),
            row("\uf009", "Games", if (paired) null else "PC not paired", ACCENT_GREEN, true, null, games),
        )))

        addView(section("Repertoires"))
        addView(cardGroup(listOf(
            row("\uf02d", "Repertoire library", null, ACCENT_AMBER, true, null, library),
            row("\uf279", "Repertoire board", null, ACCENT_TEAL, true, null, repertoire),
        )))

        addView(section("Connection"))
        addView(cardGroup(listOf(
            row("\uf108", "Account / PC", connection, if (paired) ACCENT_GREEN else ACCENT_PURPLE, true, null, profile),
        )))

        privacy?.let {
            addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(18)
            })
        }
    })
}
