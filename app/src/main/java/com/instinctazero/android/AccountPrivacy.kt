package com.instinctazero.android

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Presentation only. Never passed to authentication, ownership, storage or export code. */
internal class AccountPrivacy(private val prefs: SharedPreferences) {
    val enabled: Boolean get() = prefs.getBoolean("enabled", false)
    private var names = runCatching {
        val array=JSONArray(prefs.getString("known_names","[]"))
        (0 until array.length()).map { array.getString(it) }.takeLast(128)
    }.getOrDefault(emptyList())
    private var matcher: Regex? = pattern()
    private fun pattern() = names.takeIf { it.isNotEmpty() }?.let {
        Regex("(?<![a-z0-9])(?:"+it.sortedByDescending(String::length).joinToString("|",transform=Regex::escape)+")(?![a-z0-9])",RegexOption.IGNORE_CASE)
    }
    @Synchronized fun remember(vararg identities: String) {
        val next=(names+identities.filter { it.matches(Regex("[A-Za-z0-9_-]{2,40}")) }.map { it.lowercase(Locale.ROOT) }).distinct().takeLast(128)
        if(next!=names){names=next;matcher=pattern();prefs.edit().putString("known_names",JSONArray(names).toString()).apply()}
    }
    fun setEnabled(value: Boolean): Boolean = prefs.edit().putBoolean("enabled",value).commit()
    @Synchronized fun config() = JSONObject().put("enabled",enabled).put("names",JSONArray(names))
    @Synchronized fun text(raw: String): String {
        if(!enabled)return raw
        val pattern=matcher ?: return raw
        val links=raw.replace(Regex("""https?://[^\s<>"]+|(?:www\.)?lichess\.org/[^\s<>"]+""",RegexOption.IGNORE_CASE)){
            if(pattern.containsMatchIn(it.value))"[link hidden]" else it.value
        }
        return pattern.replace(links,"Player")
    }
    fun account(raw: String) = if(enabled && raw.isNotBlank())"Player" else raw
    fun linked(raw:String,owner:String)=enabled && (raw.equals(owner,true) || names.any { raw.equals(it,true) })
    fun player(raw:String,owner:String)=if(linked(raw,owner))"Player" else raw
    fun message(raw: String, fallback: String): String = if(!enabled)raw else when(raw) {
        "Loading game…", "Refreshing accounts…", "Refreshing games…" -> raw
        else -> if(raw.startsWith("Switching to "))"Switching accounts…" else fallback
    }
}

internal object PrivacyModeView {
    fun build(context: Context, privacy: AccountPrivacy, explain: Boolean = false, changed: (Boolean) -> Unit): View {
        val ui=WorkspaceMenu(context); val dp=context.resources.displayMetrics.density
        return ui.column().apply {
            setPadding((4*dp).toInt(),(5*dp).toInt(),(4*dp).toInt(),(10*dp).toInt())
            addView(Switch(context).apply {
                text="Privacy mode"; textSize=16f; setTextColor(Color.WHITE); minimumHeight=(48*dp).toInt()
                gravity=Gravity.CENTER_VERTICAL; isChecked=privacy.enabled
                contentDescription="Privacy mode. On hides account names; off shows real identities."
                trackTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(0xff766844.toInt(),0xff555550.toInt()))
                thumbTintList=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(0xffc4af75.toInt(),0xffa5a5a0.toInt()))
                setOnCheckedChangeListener { _, value -> changed(value) }
            },LinearLayout.LayoutParams(-1,-2))
            if(explain) addView(ui.text("Hides linked names and ratings in Games and Account. Explorer, imported PGNs and shared files show original names.",13f,true))
            else if(privacy.enabled) addView(ui.text("Linked accounts hidden",13f,true))
        }
    }
}
