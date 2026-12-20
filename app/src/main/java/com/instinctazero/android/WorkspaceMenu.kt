package com.instinctazero.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

internal object Ink {
    val canvas = 0xff14191e.toInt()
    val bar = 0xff1d242b.toInt()
    val selected = 0xff263c46.toInt()
    val line = 0xff303840.toInt()
    val primary = 0xffeef2f5.toInt()
    val muted = 0xffa4b0ba.toInt()
    val active = 0xff90d1e0.toInt()
    val error = 0xffff9489.toInt()
}

internal const val START_BOARD = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

/** Native list and app-bar primitives; every actionable row has one spoken label. */
internal class WorkspaceMenu(private val context: Context) {
    private val icons by lazy { Typeface.createFromAsset(context.assets, "analysis/fonts/fontawesome-webfont.ttf") }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    fun width() = LinearLayout.LayoutParams(0,-2,1f)
    fun text(label: String, size: Float = 15f, muted: Boolean = false) = TextView(context).apply {
        text = label
        textSize = size
        setTextColor(if (muted) Ink.muted else Ink.primary)
        gravity = Gravity.CENTER_VERTICAL
    }
    fun title(label: String, size: Float = 16f) = text(label,size).apply {
        typeface = medium
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun strip() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    fun scroll(content: View) = ScrollView(context).apply {
        setBackgroundColor(Ink.canvas)
        isFillViewport = true
        addView(content)
    }
    fun rule(inset: Int = 0) = View(context).apply {
        setBackgroundColor(Ink.line)
        layoutParams = LinearLayout.LayoutParams(-1,1).apply { marginStart = dp(inset) }
    }
    fun section(label: String) = title(label,13f).apply {
        setTextColor(Ink.active)
        setPadding(dp(18),dp(17),dp(12),dp(5))
    }
    fun note(label: String, error: Boolean = false) = text(label,13f,true).apply {
        setPadding(dp(18),dp(7),dp(18),dp(9))
        if (error) setTextColor(Ink.error)
    }
    fun icon(glyph: String, size: Float = 18f) = text(glyph,size,true).apply {
        gravity = Gravity.CENTER
        typeface = icons
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun ripple(base: Int = Ink.canvas) = RippleDrawable(
        ColorStateList.valueOf(0x3490d1e0), ColorDrawable(base), null
    )
    fun action(label: String, glyph: String? = null, chosen: Boolean = false,
               base: Int = Ink.canvas, run: () -> Unit): TextView {
        val button = if (glyph == null) title(label,14f) else icon(glyph)
        return button.apply {
            contentDescription = label
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isSelected = chosen
            setTextColor(if (chosen) Ink.active else Ink.primary)
            isFocusable = true
            background = ripple(if (chosen) Ink.selected else base)
            setOnClickListener { run() }
        }
    }
    fun bar(label: String, back: (() -> Unit)? = null, subtitle: String? = null,
            vararg buttons: View) = strip().apply {
        setBackgroundColor(Ink.bar)
        minimumHeight = dp(54)
        setPadding(dp(if (back == null) 18 else 2),0,dp(4),0)
        if (back != null) addView(action("Back","\uf060",base=Ink.bar,run=back))
        addView(column().apply {
            addView(title(label,18f))
            if (!subtitle.isNullOrBlank()) addView(text(subtitle,12f,true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }, width())
        buttons.forEach { addView(it) }
    }
    fun row(icon: String, title: String, subtitle: String? = null, action: () -> Unit): View = strip().apply {
        setPadding(dp(8),dp(6),dp(16),dp(6))
        minimumHeight = dp(if (subtitle == null) 54 else 62)
        background = ripple()
        isFocusable = true
        contentDescription = listOfNotNull(title,subtitle).joinToString(". ")
        val symbol = when (icon) {
            "\uf044" -> R.drawable.nav_editor
            "\uf009" -> R.drawable.nav_games
            "\uf02d" -> R.drawable.nav_library
            "\uf279" -> R.drawable.nav_board
            "\uf108" -> R.drawable.nav_pc
            "\uf013" -> R.drawable.nav_settings
            else -> null
        }
        val leading = if (symbol == null) icon(icon) else ImageView(context).apply {
            setImageResource(symbol)
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(leading, LinearLayout.LayoutParams(dp(42),dp(36)).apply { marginEnd = dp(8) })
        addView(column().apply {
            addView(text(title,16f))
            if (subtitle != null) addView(text(subtitle,13f,true))
        },width())
        setOnClickListener { action() }
    }
    fun toggle(label: String, value: Boolean, changed: (Boolean) -> Unit) = Switch(context).apply {
        text = label
        textSize = 16f
        setTextColor(Ink.primary)
        isChecked = value
        setPadding(dp(18),0,dp(18),0)
        minimumHeight = dp(52)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states,intArrayOf(Ink.active,Ink.muted))
        trackTintList = ColorStateList(states,intArrayOf(0xff426876.toInt(),0xff3d454d.toInt()))
        setOnCheckedChangeListener { _, enabled -> changed(enabled) }
    }

    fun home(paired: Boolean, connection: String, analysis: () -> Unit, games: () -> Unit,
             library: () -> Unit, repertoire: () -> Unit, profile: () -> Unit, editor: () -> Unit,
             privacy: View? = null, fen: String = START_BOARD, orientation: String = "white",
             caption: String = "", preferences: (() -> Unit)? = null) = scroll(column().apply {
        addView(strip().apply {
            setPadding(dp(18),dp(16),dp(14),dp(16))
            background = ripple()
            isFocusable = true
            contentDescription = "Analysis board. $caption"
            setOnClickListener { analysis() }
            addView(GameThumbnailView(context,fen,orientation).apply {
                if (fen.isBlank()) alpha = .18f
            },LinearLayout.LayoutParams(dp(96),dp(96)))
            addView(column().apply {
                setPadding(dp(18),0,dp(4),0)
                addView(title("Analysis board",17f))
                if (caption.isNotBlank()) addView(text(caption,13f,true))
            },width())
            addView(icon("\uf105",20f).apply { setTextColor(Ink.active) })
        })
        addView(rule())
        addView(row("\uf044","Board editor",action=editor))
        addView(row("\uf009","Games",if (paired) null else "Pair your PC to load games",games))
        addView(rule(58))
        addView(row("\uf02d","Repertoire library",action=library))
        addView(row("\uf279","Repertoire board",action=repertoire))
        addView(rule(58))
        addView(row("\uf108","Account / PC",connection,profile))
        preferences?.let { addView(row("\uf013","Preferences",action=it)) }
        if (privacy != null) {
            addView(rule())
            addView(privacy)
        }
    })
}
