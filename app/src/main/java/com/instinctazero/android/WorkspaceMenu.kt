package com.instinctazero.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView

/** The same type, symbols and hit areas on the home screen, drawer, library and sheets. */
internal class WorkspaceMenu(private val context: Context) {
    private val symbols by lazy { Typeface.createFromAsset(context.assets, "analysis/fonts/fontawesome-webfont.ttf") }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val ripple = ColorStateList.valueOf(0x33c4af75)
    val gold = 0xffd0b779.toInt()
    val surface = 0xff353532.toInt()
    val highlight = 0xff464134.toInt()
    fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    fun round(fill: Int, radius: Int = 16) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }
    fun feedback(fill: Int = Color.TRANSPARENT, radius: Int = 12) =
        RippleDrawable(ripple, round(fill, radius), round(Color.WHITE, radius))

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun strip() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    fun scroll(content: View) = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(content)
    }
    fun text(label: String, size: Float = 16f, muted: Boolean = false) = TextView(context).apply {
        text = label
        textSize = size
        setTextColor(if (muted) 0xffbbb8af.toInt() else 0xfff0eee9.toInt())
    }
    fun title(label: String, size: Float = 16f) = text(label, size).apply { typeface = medium }
    fun section(label: String) = title(label, 15f).apply {
        setPadding(dp(6), dp(16), dp(6), dp(9))
    }
    fun glyph(symbol: String, size: Float = 18f) = text(symbol, size).apply {
        typeface = symbols
        gravity = Gravity.CENTER
        setTextColor(gold)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun iconButton(symbol: String, label: String, action: () -> Unit) = glyph(symbol, 20f).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = label
        setTextColor(0xffdddcd8.toInt())
        background = feedback(radius = 24)
        isFocusable = true
        setOnClickListener { action() }
    }
    fun button(label: String, active: Boolean = false, action: () -> Unit) = title(label, 15f).apply {
        background = feedback(if (active) highlight else surface)
        if (active) setTextColor(0xffefcf89.toInt())
        setPadding(dp(9), dp(4), dp(9), dp(4))
        gravity = Gravity.CENTER
        isFocusable = true
        setOnClickListener { action() }
    }

    /** Grouped rows share one rounded outline, not a stack of outlined buttons. */
    fun group(vararg rows: View) = column().apply {
        background = round(surface)
        clipToOutline = true
        rows.forEachIndexed { index, item ->
            if (index > 0) addView(View(context).apply { setBackgroundColor(0x22e6dfce) },
                LayoutParams(MATCH_PARENT, 1).apply { marginStart = dp(54); marginEnd = dp(16) })
            item.background = feedback(radius = 0)
            addView(item, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) }
    }
    fun row(icon: String, title: String, subtitle: String? = null, forward: Boolean = true,
            action: () -> Unit): LinearLayout = strip().apply {
        isFocusable = true
        contentDescription = listOfNotNull(title, subtitle).joinToString(". ")
        minimumHeight = dp(if (subtitle == null) 60 else 74)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = feedback(surface, 16)
        addView(glyph(icon), LayoutParams(dp(30), dp(36)).apply { marginEnd = dp(12) })
        addView(column().apply {
            addView(this@WorkspaceMenu.title(title))
            if (!subtitle.isNullOrBlank()) addView(text(subtitle, 13f, true).apply {
                setPadding(0, dp(2), 0, 0)
            })
        }, LayoutParams(0, WRAP_CONTENT, 1f))
        if (forward) addView(glyph("\uf105", 15f).apply { setTextColor(0xffaba89e.toInt()) },
            LayoutParams(dp(15), dp(32)))
        setOnClickListener { action() }
        layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(7) }
    }

    fun header(label: String, home: Boolean, navigate: () -> Unit, gamesBoard: (() -> Unit)?) = strip().apply {
        setBackgroundColor(0xff222222.toInt())
        setPadding(dp(4), 0, dp(8), 0)
        addView(iconButton(if (home) "\uf0c9" else "\uf104",
            if (home) "Open menu" else "Back", navigate).apply { if (!home) textSize = 26f },
            LayoutParams(dp(48), dp(48)))
        fun logo() = ImageView(context).apply {
            setImageResource(R.drawable.instinctazero_logo)
            background = round(Color.WHITE, 9)
            clipToOutline = true
        }
        if (home) addView(logo(), LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) })
        addView(title(label, 18f).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LayoutParams(0, dp(56), 1f))
        if (gamesBoard != null) addView(logo().apply {
            contentDescription = "Open analysis board"
            isFocusable = true
            setOnClickListener { gamesBoard() }
        }, LayoutParams(dp(38), dp(38)))
    }

    fun home(paired: Boolean, connection: String, analysis: () -> Unit, games: () -> Unit,
             library: () -> Unit, files: () -> Unit, profile: () -> Unit, editor: () -> Unit,
             preview: GameThumbnailView? = null, training: () -> Unit = {}, history: () -> Unit): View = scroll(column().apply {
        setPadding(dp(16),dp(18),dp(16),dp(18))
        addView(strip().apply {
            isFocusable=true
            contentDescription="Analysis board"
            setPadding(dp(17),dp(14),dp(14),dp(14))
            minimumHeight=dp(126)
            background=feedback(highlight,22)
            addView(column().apply {
                addView(glyph("\uf201",21f),LayoutParams(dp(26),dp(32)))
                addView(title("Analysis board",18f).apply { setPadding(0,dp(12),0,0) })
            },LayoutParams(0,WRAP_CONTENT,1f))
            if(preview!=null)addView(preview,LayoutParams(dp(104),dp(104)))
            setOnClickListener { analysis() }
        })
        fun tile(icon:String,label:String,action:()->Unit)=column().apply {
            minimumHeight=dp(98)
            gravity=Gravity.CENTER
            setPadding(dp(4),dp(14),dp(4),dp(14))
            background=feedback(surface,19)
            contentDescription=label
            isFocusable=true
            addView(glyph(icon,21f),LayoutParams(dp(38),dp(32)))
            addView(text(label,15f).apply { gravity=Gravity.CENTER;setPadding(0,dp(7),0,0) })
            setOnClickListener { action() }
        }
        fun pair(a:View,b:View)=strip().apply {
            setPadding(0,dp(10),0,0)
            addView(a,LayoutParams(0,MATCH_PARENT,1f).apply {marginEnd=dp(10)})
            addView(b,LayoutParams(0,MATCH_PARENT,1f))
        }
        addView(pair(tile("\uf044","Board editor",editor),tile("\uf009","Games",games)))
        addView(pair(tile("\uf15c","PGN files",files),tile("\uf02d","Repertoires",library)))
        addView(strip().apply {
            gravity=Gravity.CENTER_VERTICAL
            minimumHeight=dp(64);setPadding(dp(15),0,dp(15),0)
            background=feedback(surface,18);isFocusable=true
            contentDescription="Training"
            addView(glyph("\uf19d",20f),LayoutParams(dp(34),dp(40)))
            addView(text("Training",16f),LayoutParams(0,WRAP_CONTENT,1f))
            addView(glyph("\uf105",18f),LayoutParams(dp(26),dp(38)))
            setOnClickListener { training() }
        },LayoutParams(MATCH_PARENT,WRAP_CONTENT).apply {topMargin=dp(10)})
        addView(pair(strip().apply {
            minimumHeight=dp(54);gravity=Gravity.CENTER
            background=feedback()
            contentDescription="History"
            isFocusable=true
            addView(glyph("\uf1da",16f),LayoutParams(dp(30),dp(32)))
            addView(text("History",14f,true))
            setOnClickListener { history() }
        },strip().apply {
            minimumHeight=dp(54);gravity=Gravity.CENTER
            background=feedback()
            isFocusable=true
            contentDescription="Account / PC. $connection"
            addView(glyph("\uf108",15f),LayoutParams(dp(30),dp(32)))
            addView(text("Account / PC",14f,true))
            if(paired)addView(text("  •",15f).apply {setTextColor(gold)})
            setOnClickListener { profile() }
        }))
    })
}
