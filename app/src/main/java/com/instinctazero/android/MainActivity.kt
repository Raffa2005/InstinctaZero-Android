package com.instinctazero.android

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.AbsListView
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

private const val ARCHIVE_PAGE_SIZE = 20

/**
 * Local WebView shell for the legacy analysis UI. Web content is always packaged in the APK and
 * cannot make network requests. Its small, documented JavaScript bridge delegates only analysis
 * work to [NativeAnalysisBridge], which holds the paired-device bearer token in encrypted Android
 * storage and speaks only to the build-configured HTTPS gateway. The server maps the phone's
 * closed CPU/SYCL choice to code-owned BT4 profiles; arbitrary engine configuration is absent.
 */
class MainActivity : ComponentActivity() {
    private lateinit var shellRoot: FrameLayout
    private lateinit var nativeLayer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var nativeBridge: NativeAnalysisBridge
    internal val privacy by lazy { AccountPrivacy(getSharedPreferences("display_privacy",Context.MODE_PRIVATE)) }
    private var privacyRefreshPending = false
    private var privacyRefreshGeneration = 0
    private var renderedPrivacy = ""
    private val navigation = ShellNavigation()
    private val pairingCode = PairingCodeBuffer()
    private var webPageLoaded = false
    private var pendingRepertoires = false
    private var pendingBoardEditor = false
    private var pendingRepertoireId: String? = null
    private val repertoireLibrary = RepertoireLibraryState()
    private var bookLoginResult:BookLogin?=null
    private var connectionMessage: String? = null
    private val archiveGames = mutableListOf<JSONObject>()
    private var archiveAccount = ""
    private var archiveTotal = 0
    private var archiveCursor: String? = null
    private var archiveFirstPageCursor: String? = null
    private var archiveCacheLoaded = false
    private var archiveLoading = false
    private var archiveSyncing = false
    private var lastGamesRefresh=0L
    private var archiveRefreshedThisSession = false
    private var archiveMessage: String? = null
    private var archiveAdapter: GameArchiveAdapter? = null
    private var pendingArchivedGame: JSONObject? = null
    private val iconTypeface by lazy {
        Typeface.createFromAsset(assets, "analysis/fonts/fontawesome-webfont.ttf")
    }

    private val assetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }

    @SuppressLint("SetJavaScriptEnabled") // The bundled Chessground UI needs JavaScript.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            repertoireLibrary.name=it.getString("repertoire.name","")
            repertoireLibrary.side=it.getString("repertoire.side","white")
            repertoireLibrary.id=it.getString("repertoire.id","")
            repertoireLibrary.editing=it.getBoolean("repertoire.editing")
        }

        WebView.setWebContentsDebuggingEnabled(false)
        CookieManager.getInstance().setAcceptCookie(false)
        nativeBridge = NativeAnalysisBridge(this)

        shellRoot = FrameLayout(this).apply { setBackgroundColor(SHELL_BACKGROUND) }
        nativeLayer = FrameLayout(this).apply { setBackgroundColor(SHELL_BACKGROUND) }

        webView = WebView(this).apply {
            // WebView Force Dark can recolour the legacy SVG piece sprites. The app theme also
            // opts out, but this guards WebView providers independently on API 29+.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_OFF)
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
            }
            setBackgroundColor(WorkspaceMenu.BG_CANVAS)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                databaseEnabled = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                allowFileAccess = false
                allowContentAccess = false
                // Only NativeAnalysisBridge may use the network.
                blockNetworkLoads = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                mediaPlaybackRequiresUserGesture = true
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            setDownloadListener { _, _, _, _, _ -> /* No downloads from the analysis shell. */ }
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message,
                ): Boolean = false

                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            }
            webViewClient = LocalAnalysisWebViewClient()
            // This object is only attached after all non-asset navigation has been blocked. No
            // token-returning method exists, and all callbacks are JSON-quoted before injection.
            addJavascriptInterface(nativeBridge, NativeAnalysisBridge.JS_OBJECT)
            // Keep the local page laid out beneath the opaque native shell so its bundled board
            // and piece assets are decoded before Analysis is opened for the first time.
            visibility = View.VISIBLE
        }
        nativeBridge.attachWebView(webView)

        shellRoot.addView(webView, matchFrame())
        shellRoot.addView(nativeLayer, matchFrame())
        setContentView(shellRoot)
        renderNativeScreen()
        // Paint Home first, then warm the packaged analysis page behind it. This keeps launch
        // responsive while still making the first Analysis tap effectively instantaneous.
        shellRoot.post { webView.loadUrl(AnalysisWebPolicy.MAIN_PAGE_URL) }
        if(savedInstanceState?.getBoolean("repertoire.open")==true) showRepertoireLibrary()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleShellBack()
        })
        receiveSignIn(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveSignIn(intent)
    }

    private fun openBookBrowser(uri:Uri) {
        // Resolve web browsers on a neutral address, not applications claiming lichess.org links.
        val web=Intent(Intent.ACTION_VIEW,Uri.parse("https://example.org/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val packages=packageManager.queryIntentActivities(web,android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.distinct()
        val preferred=web.resolveActivity(packageManager)?.packageName
        val choices=packages.map { Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(it) }
        require(choices.isNotEmpty())
        val browser=choices.firstOrNull { it.`package`==preferred } ?: choices.singleOrNull()
        startActivity(browser ?: Intent.createChooser(choices.first(),"Open Lichess in a browser").putExtra(Intent.EXTRA_INITIAL_INTENTS,choices.drop(1).toTypedArray()))
    }

    private fun receiveSignIn(incoming: Intent?) {
        val uri=incoming?.data ?: return
        if(incoming.action!=Intent.ACTION_VIEW || uri.toString().substringBefore('?')!=LichessPhone.REDIRECT)return
        incoming.data=null
        navigation.showProfile()
        renderNativeScreen()
        nativeBridge.finishLichess(uri) { outcome ->
            bookLoginResult=outcome
            if(navigation.screen==ShellScreen.PROFILE)renderNativeScreen()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("repertoire.name",repertoireLibrary.name)
        outState.putString("repertoire.side",repertoireLibrary.side)
        outState.putString("repertoire.id",repertoireLibrary.id)
        outState.putBoolean("repertoire.editing",repertoireLibrary.editing)
        outState.putBoolean("repertoire.open",navigation.screen==ShellScreen.REPERTOIRES)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (::nativeBridge.isInitialized) nativeBridge.resumeRepertoireBackup()
        if (::webView.isInitialized) {
            webView.onResume()
            if (navigation.screen == ShellScreen.ANALYSIS) setAnalysisActive(true)
            else {
                renderNativeScreen()
                if (navigation.screen == ShellScreen.GAMES && !archiveRefreshedThisSession) refreshArchive()
            }
        }
    }

    override fun onPause() {
        // Closing the native calls closes the gateway response body and cancels the SSE search.
        if (::webView.isInitialized && webPageLoaded) webView.evaluateJavascript(
            "window.InstinctaZero&&window.InstinctaZero.persistStudy&&window.InstinctaZero.persistStudy();void 0;",
            null,
        )
        if (::webView.isInitialized) setAnalysisActive(false)
        if (::nativeBridge.isInitialized) nativeBridge.cancelAll("backgrounded")
        if (pairingCode.busy) connectionMessage = null
        pairingCode.finishPair()
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (::nativeBridge.isInitialized) nativeBridge.close()
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface(NativeAnalysisBridge.JS_OBJECT)
            webView.stopLoading()
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }

    internal fun showHomeScreen() {
        releaseExtraArchiveRows()
        cancelPairingIfActive("left profile")
        navigation.showHome()
        setAnalysisActive(false)
        nativeBridge.cancelAll("left analysis")
        archiveLoading = false
        webView.visibility = View.VISIBLE
        nativeLayer.visibility = View.VISIBLE
        renderNativeScreen()
    }

    internal fun onBridgeConnectionState(payload: JSONObject) {
        rememberPrivateAccounts(payload)
        refreshPrivacyDisplay()
        connectionMessage = payload.optString("error").ifBlank { null }
        pairingCode.finishPair()
        if (payload.optBoolean("paired")) {
            val selectedAccount = payload.optString("accountUsername")
            val accountChanged = selectedAccount.isNotBlank() && archiveAccount.isNotBlank() &&
                !archiveAccount.equals(selectedAccount, ignoreCase = true)
            if (accountChanged) {
                bookLoginResult=null
                archiveGames.clear()
                archiveCursor = null
                archiveFirstPageCursor = null
                archiveTotal = 0
                archiveCacheLoaded = false
                archiveRefreshedThisSession = false
                archiveSyncing = false
                nativeBridge.clearArchivedStudyContext()
                if (webPageLoaded) webView.evaluateJavascript(
                    "window.InstinctaZero&&window.InstinctaZero.onAccountChanged&&window.InstinctaZero.onAccountChanged();void 0;",
                    null,
                )
            }
            if (selectedAccount.isNotBlank()) archiveAccount = selectedAccount
            pairingCode.clear()
            navigation.closeKeypad()
        } else {
            archiveGames.clear()
            archiveAccount = ""
            archiveCursor = null
            archiveFirstPageCursor = null
            archiveTotal = 0
            archiveCacheLoaded = true
            archiveRefreshedThisSession = false
            archiveSyncing = false
        }
        if (navigation.screen != ShellScreen.ANALYSIS) renderNativeScreen()
    }

    private fun showProfileScreen() {
        releaseExtraArchiveRows()
        navigation.showProfile()
        setAnalysisActive(false)
        nativeBridge.cancelAll("opened profile")
        archiveLoading = false
        webView.visibility = View.VISIBLE
        nativeLayer.visibility = View.VISIBLE
        renderNativeScreen()
        nativeBridge.refreshSession()
    }

    private fun showGamesScreen() {
        cancelPairingIfActive("left profile")
        if (!archiveCacheLoaded) {
            nativeBridge.cachedArchive()?.let { applyArchivePayload(it, append = false) }
            archiveCacheLoaded = true
        }
        navigation.showGames()
        setAnalysisActive(false)
        nativeBridge.cancelAll("opened games")
        webView.visibility = View.VISIBLE
        nativeLayer.visibility = View.VISIBLE
        renderNativeScreen()
        if (!archiveRefreshedThisSession || android.os.SystemClock.elapsedRealtime()-lastGamesRefresh>30_000) refreshArchive()
    }

    private fun showAnalysisScreen() {
        releaseExtraArchiveRows()
        cancelPairingIfActive("left profile")
        navigation.showAnalysis()
        archiveLoading = false
        nativeLayer.visibility = View.GONE
        webView.visibility = if(privacyRefreshPending) View.INVISIBLE else View.VISIBLE
        if (webPageLoaded && pendingArchivedGame == null && !pendingBoardEditor) setAnalysisActive(true)
    }

    private fun showRepertoires(id: String? = null) {
        pendingRepertoireId = id
        pendingRepertoires = true
        showAnalysisScreen()
        if (webPageLoaded) openRepertoirePage()
    }

    private fun showBoardEditor() {
        nativeBridge.cancelAll("opened board editor")
        pendingBoardEditor=true;showAnalysisScreen()
        if(webPageLoaded)openBoardEditorPage()
    }
    private fun openBoardEditorPage() {
        pendingBoardEditor=false
        webView.evaluateJavascript("window.InstinctaZero&&window.InstinctaZero.openBoardEditor&&window.InstinctaZero.openBoardEditor();void 0;",null)
        setAnalysisActive(true)
    }

    private fun openRepertoirePage() {
        pendingRepertoires = false
        val id = pendingRepertoireId?.let(JSONObject::quote) ?: "null"
        pendingRepertoireId = null
        webView.evaluateJavascript("window.InstinctaZero&&window.InstinctaZero.openRepertoires&&window.InstinctaZero.openRepertoires($id);void 0;", null)
    }
    internal fun showRepertoireLibrary() {
        cancelPairingIfActive("opened repertoires")
        releaseExtraArchiveRows(); navigation.showRepertoires(); setAnalysisActive(false)
        nativeBridge.cancelAll("opened repertoires"); nativeLayer.visibility=View.VISIBLE
        renderNativeScreen()
        nativeBridge.manageRepertoires(JSONObject().put("action","catalog")) { data ->
            repertoireLibrary.catalog=data
            if(data.optString("event")=="error") repertoireLibrary.error=data.optString("message")
            if(navigation.screen==ShellScreen.REPERTOIRES)renderNativeScreen()
        }
    }
    internal fun showRepertoireBackups() {
        repertoireLibrary.backupsOpen=true;repertoireLibrary.restoreVersion=""
        showRepertoireLibrary();nativeBridge.repertoireBackupAction("list","")
    }
    internal fun onRepertoireBackup(state: JSONObject) {
        state.keys().forEach { repertoireLibrary.backup.put(it,state.get(it)) }
        if(state.optBoolean("restored")) {
            repertoireLibrary.restoreVersion=""
            state.optJSONObject("catalog")?.let { repertoireLibrary.catalog=it }
        }
        if(navigation.screen==ShellScreen.REPERTOIRES && repertoireLibrary.backupsOpen)renderNativeScreen()
    }

    private fun refreshArchive() {
        if (archiveLoading || navigation.screen != ShellScreen.GAMES || !nativeBridge.isPaired()) return
        lastGamesRefresh=android.os.SystemClock.elapsedRealtime()
        archiveRefreshedThisSession = true
        archiveLoading = true
        archiveMessage = null
        if (::nativeLayer.isInitialized) renderNativeScreen()
        nativeBridge.refreshArchive()
    }

    private fun loadMoreArchive() {
        val cursor = archiveCursor ?: return
        if (archiveLoading || navigation.screen != ShellScreen.GAMES || !nativeBridge.isPaired()) return
        archiveLoading = true
        archiveMessage = null
        nativeBridge.loadMoreArchive(cursor)
    }

    internal fun onArchivePayload(payload: JSONObject?, error: String?, append: Boolean = false) {
        archiveLoading = false
        archiveMessage = error
        payload?.let { applyArchivePayload(it, append) }
        if (navigation.screen == ShellScreen.GAMES) {
            if (append) archiveAdapter?.notifyDataSetChanged() else renderNativeScreen()
        }
    }

    private fun applyArchivePayload(payload: JSONObject, append: Boolean = false) {
        archiveCacheLoaded = true
        val incoming = payload.optJSONArray("games") ?: JSONArray()
        if (!append) archiveGames.clear()
        val existingIds = archiveGames.mapTo(mutableSetOf()) { it.optString("id") }
        for (index in 0 until incoming.length()) {
            incoming.optJSONObject(index)?.let { game ->
                if (existingIds.add(game.optString("id"))) archiveGames += game
            }
        }
        payload.optString("account").takeIf(String::isNotBlank)?.let { archiveAccount = it }
        privacy.remember(archiveAccount)
        archiveTotal = payload.optInt("total", archiveTotal.coerceAtLeast(archiveGames.size))
        archiveSyncing = payload.optBoolean("sync_running", archiveSyncing)
        archiveCursor = archiveCursorFrom(
            if (payload.isNull("next_cursor")) null else payload.optString("next_cursor"),
        )
        if (!append) archiveFirstPageCursor = archiveCursor
    }

    private fun releaseExtraArchiveRows() {
        if (navigation.screen != ShellScreen.GAMES || archiveGames.size <= ARCHIVE_PAGE_SIZE) return
        archiveGames.subList(ARCHIVE_PAGE_SIZE, archiveGames.size).clear()
        archiveCursor = archiveFirstPageCursor
        archiveAdapter = null
    }

    internal fun onArchivedGame(payload: JSONObject?, error: String?) {
        archiveMessage = error
        if (payload != null) {
            val game = payload.optJSONObject("game") ?: payload
            val account = archiveAccount.lowercase(Locale.ROOT)
            val white = playerName(game.optJSONObject("white")).lowercase(Locale.ROOT)
            game.put("mobile_orientation", if (account.isNotBlank() && account == white) "white" else "black")
            pendingArchivedGame = JSONObject().put("game", game)
            showAnalysisScreen()
            deliverPendingArchivedGame()
        } else if (navigation.screen == ShellScreen.GAMES) renderNativeScreen()
    }

    private fun deliverPendingArchivedGame() {
        val payload = pendingArchivedGame ?: return
        if (!webPageLoaded) return
        pendingArchivedGame = null
        webView.evaluateJavascript(
            "window.InstinctaZero&&window.InstinctaZero.loadArchivedGame&&window.InstinctaZero.loadArchivedGame(${JSONObject.quote(payload.toString())});void 0;",
            null,
        )
        setAnalysisActive(true)
    }

    private fun setAnalysisActive(active: Boolean) {
        if (!webPageLoaded) return
        webView.evaluateJavascript(
            "window.InstinctaZero&&window.InstinctaZero.setAnalysisActive&&window.InstinctaZero.setAnalysisActive(${if (active) "true" else "false"});void 0;",
            null,
        )
    }

    private fun cancelPairingIfActive(reason: String) {
        if (!pairingCode.busy) return
        nativeBridge.cancelAll(reason)
        pairingCode.finishPair()
        connectionMessage = null
    }

    private fun handleShellBack() {
        if(navigation.screen==ShellScreen.REPERTOIRES && repertoireLibrary.backupsOpen) {
            if(repertoireLibrary.restoreVersion.isNotEmpty())repertoireLibrary.restoreVersion="" else repertoireLibrary.backupsOpen=false
            renderNativeScreen();return
        }
        if(navigation.screen==ShellScreen.REPERTOIRES && repertoireLibrary.editing && !repertoireLibrary.busy) {
            repertoireLibrary.editing=false; repertoireLibrary.error=""; renderNativeScreen(); return
        }
        val wasBusyKeypad = navigation.keypadOpen && pairingCode.busy
        when (navigation.onBack()) {
            ShellBackAction.RENDER_NATIVE -> {
                if (wasBusyKeypad) {
                    nativeBridge.cancelAll("pairing dismissed")
                    pairingCode.finishPair()
                    connectionMessage = null
                }
                renderNativeScreen()
            }
            ShellBackAction.EXIT -> finish()
            ShellBackAction.REQUEST_ANALYSIS_BACK -> webView.evaluateJavascript(
                "window.InstinctaZero&&window.InstinctaZero.handleAndroidBack?window.InstinctaZero.handleAndroidBack():false",
            ) { result -> if (result != "true") showHomeScreen() }
        }
    }

    private fun renderNativeScreen() {
        rememberPrivateAccounts(JSONObject(nativeBridge.getConnectionState()))
        if (navigation.screen != ShellScreen.GAMES) archiveAdapter = null
        nativeLayer.removeAllViews()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SHELL_BACKGROUND)
        }
        page.addView(nativeHeader())
        when (navigation.screen) {
            ShellScreen.PROFILE -> page.addView(profileContent(), weighted())
            ShellScreen.GAMES -> page.addView(gamesContent(), weighted())
            ShellScreen.REPERTOIRES -> page.addView(RepertoireLibraryView.build(this,repertoireLibrary,::renderNativeScreen,{ request ->
                repertoireLibrary.busy=true; repertoireLibrary.error=""; renderNativeScreen()
                nativeBridge.manageRepertoires(request.put("action","save_repertoire")) { data ->
                    repertoireLibrary.busy=false
                    if(data.optString("event")=="error") repertoireLibrary.error=data.optString("message")
                    else { repertoireLibrary.catalog=data; repertoireLibrary.editing=false }
                    if(navigation.screen==ShellScreen.REPERTOIRES)renderNativeScreen()
                }
            },::showRepertoires,privacy,nativeBridge::repertoireBackupAction),weighted())
            else -> page.addView(homeContent(), weighted())
        }
        nativeLayer.addView(page, matchFrame())
        if (navigation.drawerOpen) nativeLayer.addView(drawerOverlay(), matchFrame())
    }

    private fun roundedLogo(radiusDp: Int) = ImageView(this).apply {
        setImageResource(com.instinctazero.android.R.drawable.instinctazero_logo)
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusDp.dp.toFloat())
            }
        }
    }

    private fun nativeHeader(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(HEADER_BACKGROUND)
        val childScreen = navigation.screen in listOf(ShellScreen.PROFILE, ShellScreen.GAMES, ShellScreen.REPERTOIRES)
        val bar = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6.dp, 0, 12.dp, 0)
            val leading = shellButton(if (childScreen) "‹" else "☰", if (childScreen) 28f else 22f).apply {
                setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                background = android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                    null,
                    roundedBackground(Color.WHITE, 0, 0, 22),
                )
                contentDescription = if (childScreen) "Back to home" else "Open menu"
                setOnClickListener {
                    if (navigation.screen == ShellScreen.REPERTOIRES && (repertoireLibrary.editing || repertoireLibrary.backupsOpen)) handleShellBack()
                    else if (childScreen) showHomeScreen()
                    else { navigation.openDrawer(); renderNativeScreen() }
                }
            }
            addView(leading, LinearLayout.LayoutParams(44.dp, 44.dp))
            if (navigation.screen != ShellScreen.GAMES) {
                addView(roundedLogo(7).apply {
                    contentDescription = null
                }, LinearLayout.LayoutParams(28.dp, 28.dp).apply { marginStart = 4.dp; marginEnd = 10.dp })
            } else {
                addView(View(this@MainActivity), LinearLayout.LayoutParams(6.dp, 1))
            }
            addView(TextView(this@MainActivity).apply {
                text = when (navigation.screen) {
                    ShellScreen.PROFILE -> "Account / PC"
                    ShellScreen.GAMES -> privacy.account(archiveAccount).ifBlank { "Games" }
                    ShellScreen.REPERTOIRES -> when {
                        repertoireLibrary.backupsOpen -> "Backups"
                        repertoireLibrary.editing -> if (repertoireLibrary.id.isEmpty()) "New repertoire" else "Rename repertoire"
                        else -> "Repertoires"
                    }
                    else -> "InstinctaZero"
                }
                setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                textSize = 18.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, 54.dp, 1f))
            if (navigation.screen == ShellScreen.GAMES) {
                addView(FrameLayout(this@MainActivity).apply {
                    background = android.graphics.drawable.RippleDrawable(
                        ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                        roundedBackground(WorkspaceMenu.BG_SURFACE, 1, WorkspaceMenu.BORDER_HAIRLINE, 19),
                        null,
                    )
                    contentDescription = "Open analysis board"
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { showAnalysisScreen() }
                    addView(roundedLogo(6).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(24.dp, 24.dp, Gravity.CENTER))
                }, LinearLayout.LayoutParams(38.dp, 38.dp))
            }
        }
        addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 54.dp))
        addView(View(this@MainActivity).apply { setBackgroundColor(0xff1e222b.toInt()) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1.dp))
    }.also { it.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }

    private fun homeContent(): View {
        val paired = nativeBridge.isPaired()
        val menu = WorkspaceMenu(this)
        return menu.home(paired,connectionSummary(),::showAnalysisScreen,
            { if(paired)showGamesScreen() else showProfileScreen() },::showRepertoireLibrary,{showRepertoires()},::showProfileScreen,::showBoardEditor,privacyControl())
    }

    private fun gamesContent(): View {
        val ui = WorkspaceMenu(this)
        if (!nativeBridge.isPaired()) return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 18.dp, 16.dp, 18.dp)
            addView(ui.card(18) {
                addView(nativeText("Connect your Lichess account", 20f, WorkspaceMenu.TEXT_PRIMARY, true).apply {
                    isSingleLine = false; maxLines = 2
                })
                addView(nativeText("Pair this phone with your InstinctaZero PC first.", 14.5f, TEXT_MUTED).apply {
                    isSingleLine = false; maxLines = 3
                    setPadding(0, 8.dp, 0, 18.dp)
                })
                addView(ui.primaryButton("Open Account / PC") { showProfileScreen() })
            })
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SHELL_BACKGROUND)
        }
        page.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp, 10.dp, 14.dp, 8.dp)
            addView(TextView(this@MainActivity).apply {
                text = (if (archiveTotal < 0 && archiveCursor != null) "Recent games" else "${archiveTotal.coerceAtLeast(archiveGames.size)} games") +
                    if (archiveSyncing) "  ·  Syncing…" else ""
                setTextColor(TEXT_MUTED)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(shellButton(if (archiveLoading) "…" else "\uf021", 15f).apply {
                typeface = iconTypeface
                setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                background = android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                    roundedBackground(WorkspaceMenu.BG_SURFACE, 1, WorkspaceMenu.BORDER_HAIRLINE, 18),
                    null,
                )
                contentDescription = "Refresh completed games"
                isEnabled = !archiveLoading
                alpha = if (archiveLoading) 0.5f else 1f
                setOnClickListener { refreshArchive() }
            }, LinearLayout.LayoutParams(36.dp, 36.dp))
        })
        archiveMessage?.let { message ->
            page.addView(ui.column().apply {
                background = roundedBackground(0xff2a1618.toInt(), 1, 0xff522327.toInt(), 10)
                setPadding(12.dp, 8.dp, 12.dp, 8.dp)
                addView(nativeText(privacy.message(message, "Unable to load games. Try refreshing or check the PC connection."), 13f, ERROR_TEXT).apply {
                    isSingleLine = false; maxLines = 2
                })
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(14.dp, 0, 14.dp, 8.dp) })
        }

        val list = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            dividerHeight = 10.dp
            setPadding(14.dp, 4.dp, 14.dp, 16.dp)
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            cacheColorHint = Color.TRANSPARENT
            setBackgroundColor(SHELL_BACKGROUND)
        }
        val empty = TextView(this).apply {
            text = if (archiveLoading) "Loading completed games…" else "No completed games cached yet."
            setTextColor(TEXT_MUTED)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(18.dp, 40.dp, 18.dp, 18.dp)
        }
        val body = FrameLayout(this).apply {
            addView(list, matchFrame())
            addView(empty, matchFrame())
        }
        list.emptyView = empty
        archiveAdapter = GameArchiveAdapter().also { list.adapter = it }
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) = Unit

            override fun onScroll(
                view: AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int,
            ) {
                if (totalItemCount > 0 && firstVisibleItem + visibleItemCount >= totalItemCount - 3) {
                    loadMoreArchive()
                }
            }
        })
        page.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return page
    }

    private inner class GameArchiveAdapter : BaseAdapter() {
        override fun getCount(): Int = archiveGames.size
        override fun getItem(position: Int): JSONObject = archiveGames[position]
        override fun getItemId(position: Int): Long = getItem(position).optString("id").hashCode().toLong()
        override fun hasStableIds(): Boolean = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? GameRowView ?: GameRowView(this@MainActivity)
            row.bind(getItem(position), position)
            return row
        }
    }

    private inner class GameRowView(context: Context) : LinearLayout(context) {
        private val thumbnail = GameThumbnailView(context, "", "white").apply {
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, 10.dp.toFloat())
                }
            }
        }
        private val perfIcon = nativeText("", 14f, WorkspaceMenu.ACCENT_BLUE_LIGHT).apply {
            typeface = iconTypeface
            gravity = Gravity.CENTER
        }
        private val titleView = nativeText("", 13f, TEXT_MUTED, true)
        private val dateView = nativeText("", 11.5f, WorkspaceMenu.TEXT_TERTIARY)
        private val whiteNameView = nativeText("", 14f, WorkspaceMenu.TEXT_PRIMARY, true)
        private val whiteRatingView = nativeText("", 12.5f, TEXT_MUTED)
        private val blackNameView = nativeText("", 14f, WorkspaceMenu.TEXT_PRIMARY, true)
        private val blackRatingView = nativeText("", 12.5f, TEXT_MUTED)
        private val resultView = nativeText("", 12.5f, GAME_DRAW, true)
        private val analysisView = nativeText("", 11.5f, WorkspaceMenu.TEXT_TERTIARY)

        private fun playerChip(isWhite: Boolean) = View(context).apply {
            background = GradientDrawable().apply {
                setColor(if (isWhite) 0xfff5f6f8.toInt() else 0xff2c313d.toInt())
                if (!isWhite) setStroke(1.dp, 0xff6b7280.toInt())
                cornerRadius = 2.5f * resources.displayMetrics.density
            }
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp, 12.dp, 14.dp, 12.dp)
            minimumHeight = 124.dp
            background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                roundedBackground(WorkspaceMenu.BG_SURFACE, 1, WorkspaceMenu.BORDER_HAIRLINE, 14),
                null,
            )
            addView(thumbnail, LayoutParams(100.dp, 100.dp).apply { marginEnd = 12.dp })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(perfIcon, LayoutParams(18.dp, 18.dp).apply { marginEnd = 6.dp })
                    addView(titleView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(dateView, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 6.dp })
                }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 6.dp })

                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(playerChip(true), LayoutParams(9.dp, 9.dp).apply { marginEnd = 7.dp })
                    addView(whiteNameView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(whiteRatingView, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dp })
                }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 3.dp })

                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(playerChip(false), LayoutParams(9.dp, 9.dp).apply { marginEnd = 7.dp })
                    addView(blackNameView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(blackRatingView, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 8.dp })
                }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 6.dp })

                addView(resultView)
                addView(analysisView.apply { setPadding(0, 2.dp, 0, 0) })
            }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(game: JSONObject, position: Int) {
            val white = playerName(game.optJSONObject("white"))
            val black = playerName(game.optJSONObject("black"))
            val boardOrientation = if (archiveAccount.equals(white, ignoreCase = true)) "white" else "black"
            thumbnail.setPosition(game.optString("preview_fen"), boardOrientation)
            perfIcon.text = gamePerfIcon(game)
            titleView.text = listOf(
                gameClockLabel(game),
                gameVariantLabel(game.optString("variant")),
                if (game.optBoolean("rated")) "Rated" else "Casual",
            ).filter(String::isNotBlank).joinToString(" · ")
            dateView.text = DateFormat.getDateInstance(DateFormat.MEDIUM)
                .format(Date(game.optLong("last_move_at_ms")))
            val whiteDisplay = privacy.player(white, archiveAccount)
            val blackDisplay = privacy.player(black, archiveAccount)
            whiteNameView.text = whiteDisplay
            blackNameView.text = blackDisplay
            contentDescription = "$whiteDisplay  ⚔  $blackDisplay"
            if (privacy.enabled) {
                whiteRatingView.text = ""
                blackRatingView.text = ""
            } else {
                whiteRatingView.text = playerRating(game.optJSONObject("white")).takeIf { it > 0 }?.toString() ?: "—"
                blackRatingView.text = playerRating(game.optJSONObject("black")).takeIf { it > 0 }?.toString() ?: "—"
            }
            val result = gameResultPresentation(game, white, black)
            resultView.text = result.text
            resultView.setTextColor(result.color)
            val analyzable = game.optBoolean("analyzable")
            analysisView.text = if (analyzable) "Tap to analyze"
                else privacy.message(game.optString("analysis_block_reason").ifBlank { "Analysis unavailable" }, "Analysis unavailable for this game")
            analysisView.setTextColor(if (analyzable) WorkspaceMenu.TEXT_TERTIARY else ERROR_TEXT)
            isClickable = analyzable
            isFocusable = isClickable
            alpha = if (isClickable) 1f else .65f
            setOnClickListener(if (isClickable) View.OnClickListener {
                archiveMessage = "Loading game…"
                nativeBridge.loadArchivedGame(game.optString("id"))
            } else null)
        }
    }

    private fun nativeText(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun playerName(player: JSONObject?): String = player?.optString("name")
        ?.ifBlank { player.optString("username") }?.ifBlank { "Anonymous" } ?: "Anonymous"

    private fun playerRating(player: JSONObject?): Int = player?.optInt("rating", 0) ?: 0
    private fun gamePerfIcon(game: JSONObject): String = when {
        game.optString("variant").equals("chess960", true) -> "\uf142"
        game.optString("speed").equals("bullet", true) -> "\uf0e7"
        game.optString("speed").equals("blitz", true) -> "\uf06d"
        game.optString("speed").equals("rapid", true) -> "\uf017"
        game.optString("speed").equals("classical", true) -> "\uf252"
        game.optString("speed").equals("correspondence", true) -> "\uf0e0"
        else -> "\uf1da"
    }

    private fun gameClockLabel(game: JSONObject): String {
        val clock = game.optJSONObject("clock")
        val initial = clock?.optInt("initial", 0) ?: 0
        val increment = clock?.optInt("increment", 0) ?: 0
        if (initial > 0 || increment > 0) {
            val minutes = initial / 60
            val seconds = initial % 60
            val base = if (seconds == 0) minutes.toString() else "%d:%02d".format(minutes, seconds)
            return "$base+$increment"
        }
        val speed=game.optString("speed")
        return if(privacy.enabled && speed.lowercase(Locale.ROOT) !in setOf("ultrabullet","bullet","blitz","rapid","classical","correspondence"))"Game"
            else speed.replaceFirstChar { it.uppercase() }
    }

    private fun gameVariantLabel(value: String): String = when (value.lowercase(Locale.ROOT)) {
        "", "standard" -> "Standard"
        "fromposition", "from_position" -> "From Position"
        "chess960" -> "Chess960"
        else -> if(privacy.enabled)"Variant" else value.replaceFirstChar { it.uppercase() }
    }

    private data class GameResultPresentation(val text: String, val color: Int)

    private fun gameResultPresentation(game: JSONObject, white: String, black: String): GameResultPresentation {
        val accountIsWhite = archiveAccount.equals(white, ignoreCase = true)
        val accountIsBlack = archiveAccount.equals(black, ignoreCase = true)
        val accountWon = (accountIsWhite && game.optString("result") == "1-0") ||
            (accountIsBlack && game.optString("result") == "0-1")
        val accountLost = (accountIsWhite && game.optString("result") == "0-1") ||
            (accountIsBlack && game.optString("result") == "1-0")
        val opponent = privacy.player(if (accountIsWhite) black else white,archiveAccount)
        val status = game.optString("status").lowercase(Locale.ROOT)
        if (accountWon) {
            val text = when (status) {
                "resign" -> "$opponent resigned. You won."
                "outoftime", "timeout" -> "$opponent ran out of time. You won."
                "mate" -> "Checkmate. You won."
                else -> "You won."
            }
            return GameResultPresentation(text, GAME_WIN)
        }
        if (accountLost) {
            val text = when (status) {
                "resign" -> "You resigned. $opponent won."
                "outoftime", "timeout" -> "Your time ran out. $opponent won."
                "mate" -> "Checkmate. $opponent won."
                else -> "$opponent won."
            }
            return GameResultPresentation(text, GAME_LOSS)
        }
        return GameResultPresentation("Draw.", GAME_DRAW)
    }

    private fun profileContent(): View {
        val state = JSONObject(nativeBridge.getConnectionState())
        val paired = state.optBoolean("paired")
        val ui = WorkspaceMenu(this)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 14.dp, 16.dp, 24.dp)
            if (navigation.keypadOpen && !paired) addView(pairingKeypad())
            else {
                addView(ui.card(16) {
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(View(this@MainActivity).apply {
                            background = roundedBackground(if (paired) GAME_WIN else WorkspaceMenu.TEXT_TERTIARY, 0, 0, 4)
                        }, LinearLayout.LayoutParams(8.dp, 8.dp).apply { marginEnd = 8.dp })
                        addView(TextView(this@MainActivity).apply {
                            text = if (paired) "Connected" else "Not connected"
                            textSize = 12.5f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(if (paired) GAME_WIN else TEXT_MUTED)
                        })
                    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8.dp })

                    addView(TextView(this@MainActivity).apply {
                        text = if (paired) "Analysis PC connected" else "Connect your analysis PC"
                        setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                        textSize = 21f
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = connectionMessage?.let {
                            privacy.message(it, "Account connection could not be updated. Refresh or check the PC.")
                        } ?: if (paired) listOf(
                            archiveAccount.ifBlank { state.optString("accountUsername") }.takeIf(String::isNotBlank)
                                ?.let { "Lichess: ${privacy.account(it)}" },
                            if (privacy.enabled) "Paired analysis PC" else state.optString("deviceName").ifBlank { "InstinctaZero Android" },
                            "Leela: ${nativeBridge.engineBackendLabel()}",
                        ).filterNotNull().joinToString("\n")
                        else "Generate a pairing code on the InstinctaZero PC already signed into your Lichess account."
                        setTextColor(if (connectionMessage == null) TEXT_MUTED else ERROR_TEXT)
                        textSize = 14f
                        setLineSpacing(0f, 1.3f)
                        setPadding(0, 8.dp, 0, 0)
                    })
                })

                if (paired) {
                    bookLoginResult?.let {
                        addView(nativeText(it.label, 13f, if (it == BookLogin.READY) GAME_WIN else ERROR_TEXT).apply {
                            isSingleLine = false; maxLines = 3
                            setPadding(4.dp, 10.dp, 4.dp, 0)
                        })
                    }
                    val connected = nativeBridge.phoneConnected()
                    addView(ui.section("Opening book"))
                    val bookLabel = if (connected) "Disconnect direct opening book"
                    else if (privacy.enabled) "Connect book · opens real Lichess account"
                    else "Connect opening book directly to Lichess"
                    val bookAction = {
                        bookLoginResult = null
                        if (connected) { nativeBridge.forgetLichess(); renderNativeScreen() }
                        else runCatching { openBookBrowser(nativeBridge.lichessSignIn()) }.onFailure {
                            connectionMessage = "Select an account and open a browser to connect the book."; renderNativeScreen()
                        }
                        Unit
                    }
                    addView(if (connected) ui.secondaryButton(bookLabel, bookAction) else ui.primaryButton(bookLabel, bookAction),
                        LinearLayout.LayoutParams(-1, -2))

                    addView(ui.section("Lichess account"))
                    val accounts = state.optJSONArray("availableAccounts") ?: JSONArray()
                    val accountRows = (0 until accounts.length()).mapNotNull { index ->
                        val account = accounts.optJSONObject(index) ?: return@mapNotNull null
                        val username = account.optString("username")
                        if (username.isBlank()) return@mapNotNull null
                        val selected = username.equals(state.optString("accountUsername"), ignoreCase = true)
                        val label = if (privacy.enabled) "Account ${index + 1}" else username
                        val checkMark = if (selected) TextView(this@MainActivity).apply {
                            text = "\uf00c"
                            textSize = 14f
                            typeface = iconTypeface
                            setTextColor(WorkspaceMenu.ACCENT_BLUE)
                        } else null
                        ui.row(
                            "\uf007",
                            label,
                            if (selected) "Active" else null,
                            if (selected) WorkspaceMenu.ACCENT_BLUE else WorkspaceMenu.TEXT_TERTIARY,
                            false,
                            checkMark,
                        ) {
                            if (selected) return@row
                            connectionMessage = "Switching to $username…"
                            renderNativeScreen()
                            if (nativeBridge.selectAccount(username) == null) {
                                connectionMessage = "That account is no longer available on the PC."
                                renderNativeScreen()
                            }
                        }.apply {
                            isEnabled = !selected
                            if (!selected) ((getChildAt(1) as? ViewGroup)?.getChildAt(0) as? TextView)?.setOnClickListener { performClick() }
                        }
                    }
                    if (accountRows.isNotEmpty()) addView(ui.cardGroup(accountRows))
                    addView(nativeText(
                        "To add another account, sign into InstinctaZero on the PC in another browser profile, then refresh this list.",
                        12f,
                        WorkspaceMenu.TEXT_TERTIARY,
                    ).apply {
                        isSingleLine = false
                        maxLines = 3
                        ellipsize = null
                        setPadding(4.dp, 8.dp, 4.dp, 4.dp)
                    })

                    addView(ui.section("Connection"))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(ui.secondaryButton("Refresh accounts") {
                            connectionMessage = "Refreshing accounts…"
                            renderNativeScreen()
                            nativeBridge.refreshSession()
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 8.dp })
                        addView(ui.destructiveButton("Disconnect PC") {
                            connectionMessage = null
                            nativeBridge.disconnectLocalFirst()
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    })
                } else {
                    addView(ui.primaryButton("Connect PC") {
                        connectionMessage = null
                        navigation.openKeypad()
                        renderNativeScreen()
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 16.dp })
                }

                addView(ui.section("Privacy"))
                addView(privacyControl())
            }
        }.let { if (navigation.keypadOpen) it else ui.scroll(it) }
    }

    private fun pairingKeypad(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val ui = WorkspaceMenu(this@MainActivity)
        addView(TextView(this@MainActivity).apply {
            text = "Connect analysis PC"
            setTextColor(WorkspaceMenu.TEXT_PRIMARY)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        })
        addView(TextView(this@MainActivity).apply {
            text = connectionMessage?.let { privacy.message(it, "Pairing could not be completed. Check the code and PC connection.") } ?: "Enter the 8-character pairing code"
            setTextColor(if (connectionMessage == null || pairingCode.busy) TEXT_MUTED else ERROR_TEXT)
            textSize = 13.5f
            setPadding(0, 4.dp, 0, 10.dp)
        })
        val slots = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        repeat(PairingCodeBuffer.REQUIRED_LENGTH) { index ->
            if (index == 4) {
                slots.addView(TextView(this@MainActivity).apply {
                    text = "–"
                    gravity = Gravity.CENTER
                    setTextColor(WorkspaceMenu.TEXT_TERTIARY)
                    textSize = 18f
                }, LinearLayout.LayoutParams(12.dp, 42.dp))
            }
            val filled = index < pairingCode.value.length
            val active = index == pairingCode.value.length && !pairingCode.busy
            slots.addView(TextView(this@MainActivity).apply {
                text = pairingCode.value.getOrNull(index)?.toString() ?: ""
                gravity = Gravity.CENTER
                setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                textSize = 19f
                typeface = Typeface.MONOSPACE
                background = roundedBackground(
                    WorkspaceMenu.BG_SURFACE,
                    if (active) 2 else 1,
                    when {
                        active -> WorkspaceMenu.ACCENT_BLUE
                        filled -> 0xff3b4254.toInt()
                        else -> WorkspaceMenu.BORDER_HAIRLINE
                    },
                    10,
                )
            }, LinearLayout.LayoutParams(0, 42.dp, 1f).apply { setMargins(2.dp, 0, 2.dp, 0) })
        }
        addView(slots, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 42.dp).apply { bottomMargin = 10.dp })
        PairingCodeBuffer.ALPHABET.chunked(ShellLayoutMetrics.KEYPAD_COLUMNS).forEach { rowCharacters ->
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                rowCharacters.forEach { character ->
                    addView(shellButton(character.toString(), 16f).apply {
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                        backgroundTintList = null
                        background = android.graphics.drawable.RippleDrawable(
                            ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                            roundedBackground(0xff1c2028.toInt(), 1, 0xff282d38.toInt(), 10),
                            null,
                        )
                        isEnabled = !pairingCode.busy
                        setOnClickListener { if (pairingCode.append(character)) renderNativeScreen() }
                    }, LinearLayout.LayoutParams(0, 44.dp, 1f).apply { setMargins(2.dp, 2.dp, 2.dp, 2.dp) })
                }
                repeat(ShellLayoutMetrics.KEYPAD_COLUMNS - rowCharacters.length) {
                    addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 44.dp, 1f).apply {
                        setMargins(2.dp, 2.dp, 2.dp, 2.dp)
                    })
                }
            })
        }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ui.secondaryButton("⌫") { if (pairingCode.erase()) renderNativeScreen() }.apply {
                isEnabled = !pairingCode.busy
            }, LinearLayout.LayoutParams(0, 46.dp, 1f).apply { marginEnd = 6.dp })
            addView(ui.secondaryButton("Clear") { if (pairingCode.clear()) renderNativeScreen() }.apply {
                isEnabled = !pairingCode.busy
            }, LinearLayout.LayoutParams(0, 46.dp, 1f).apply { marginEnd = 6.dp })
            val ready = pairingCode.complete && !pairingCode.busy
            val pairAction = {
                if (pairingCode.beginPair()) {
                    connectionMessage = "Pairing…"
                    renderNativeScreen()
                    nativeBridge.pairFromNative(pairingCode.value, nativeDeviceName())
                }
            }
            addView((if (ready) ui.primaryButton("Pair", pairAction) else ui.secondaryButton("Pair", pairAction)).apply {
                isEnabled = ready
                alpha = if (ready) 1f else 0.5f
            }, LinearLayout.LayoutParams(0, 46.dp, 1.35f))
        }.also { it.setPadding(0, 8.dp, 0, 0) })
    }

    private fun drawerOverlay(): View = FrameLayout(this).apply {
        addView(View(this@MainActivity).apply {
            setBackgroundColor(0xb3000000.toInt())
            setOnClickListener { navigation.closeDrawer(); renderNativeScreen() }
        }, matchFrame())
        val ui = WorkspaceMenu(this@MainActivity)
        fun drawerItem(icon: String, label: String, accent: Int, active: Boolean, action: () -> Unit): View =
            LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                minimumHeight = 46.dp
                isClickable = true
                isFocusable = true
                contentDescription = label
                background = android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(WorkspaceMenu.RIPPLE_NEUTRAL),
                    if (active) roundedBackground(0xff182942.toInt(), 1, 0xff24436b.toInt(), 11) else null,
                    roundedBackground(Color.WHITE, 0, 0, 11),
                )
                addView(ui.iconBadge(icon, accent, solid = active).apply {
                    layoutParams = LinearLayout.LayoutParams(30.dp, 30.dp).apply { marginEnd = 12.dp }
                })
                addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 15.5f
                    typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (active) WorkspaceMenu.ACCENT_BLUE_LIGHT else WorkspaceMenu.TEXT_PRIMARY)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener { action() }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = 3.dp
                }
            }

        val drawerPanel = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14.dp, 18.dp, 14.dp, 18.dp)
                setBackgroundColor(0xff111317.toInt())
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(6.dp, 6.dp, 6.dp, 16.dp)
                    addView(roundedLogo(8).apply {
                        contentDescription = null
                    }, LinearLayout.LayoutParams(30.dp, 30.dp).apply { marginEnd = 10.dp })
                    addView(ui.column().apply {
                        addView(TextView(this@MainActivity).apply {
                            text = "InstinctaZero"
                            setTextColor(WorkspaceMenu.TEXT_PRIMARY)
                            textSize = 18f
                            typeface = Typeface.DEFAULT_BOLD
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = connectionSummary()
                            setTextColor(TEXT_MUTED)
                            textSize = 11.5f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                })
                addView(View(this@MainActivity).apply { setBackgroundColor(WorkspaceMenu.DIVIDER_INSET) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1.dp).apply { bottomMargin = 10.dp })

                addView(drawerItem("\uf015", "Home", WorkspaceMenu.ACCENT_BLUE, navigation.screen == ShellScreen.HOME) { showHomeScreen() })
                addView(drawerItem("\uf201", "Analysis board", WorkspaceMenu.ACCENT_BLUE, navigation.screen == ShellScreen.ANALYSIS) { showAnalysisScreen() })
                addView(drawerItem("\uf044", "Board editor", WorkspaceMenu.ACCENT_INDIGO, false) { showBoardEditor() })
                addView(drawerItem("\uf009", "Games", WorkspaceMenu.ACCENT_GREEN, navigation.screen == ShellScreen.GAMES) {
                    if (nativeBridge.isPaired()) showGamesScreen() else showProfileScreen()
                })
                addView(View(this@MainActivity).apply { setBackgroundColor(WorkspaceMenu.DIVIDER_INSET) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1.dp).apply { topMargin = 6.dp; bottomMargin = 9.dp })
                addView(drawerItem("\uf02d", "Repertoire library", WorkspaceMenu.ACCENT_AMBER, navigation.screen == ShellScreen.REPERTOIRES) { showRepertoireLibrary() })
                addView(drawerItem("\uf279", "Repertoire board", WorkspaceMenu.ACCENT_TEAL, false) { showRepertoires() })
                addView(drawerItem("\uf108", "Account / PC", WorkspaceMenu.ACCENT_PURPLE, navigation.screen == ShellScreen.PROFILE) { showProfileScreen() })
                addView(privacyControl().apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = 14.dp
                    }
                })
            }.let { content ->
                android.widget.ScrollView(this@MainActivity).apply {
                    setBackgroundColor(0xff111317.toInt())
                    isFillViewport = true
                    isVerticalScrollBarEnabled = false
                    addView(content)
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(View(this@MainActivity).apply { setBackgroundColor(WorkspaceMenu.BORDER_HAIRLINE) },
                LinearLayout.LayoutParams(1.dp, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        addView(drawerPanel, FrameLayout.LayoutParams(296.dp, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
    }

    private fun shellButton(label: String, size: Float): Button = Button(this).apply {
        text = label
        textSize = size
        isAllCaps = false
        setTextColor(Color.WHITE)
        minWidth = 0
        minHeight = 0
        setPadding(8.dp, 0, 8.dp, 0)
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
    }

    private fun roundedBackground(fill: Int, strokeWidth: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(strokeWidth.dp, stroke)
        cornerRadius = radius.dp.toFloat()
    }

    private fun connectionSummary(): String = JSONObject(nativeBridge.getConnectionState()).let { state ->
        if (state.optBoolean("paired")) if(privacy.enabled)"Paired PC · identity hidden" else "Paired as ${state.optString("deviceName").ifBlank { "InstinctaZero Android" }}"
        else "Not paired"
    }

    private fun rememberPrivateAccounts(state: JSONObject) {
        val accounts=state.optJSONArray("availableAccounts") ?: JSONArray()
        privacy.remember(state.optString("accountUsername"),archiveAccount,
            *(0 until accounts.length()).map { accounts.optJSONObject(it)?.optString("username").orEmpty() }.toTypedArray())
    }
    private fun privacyControl() = PrivacyModeView.build(this,privacy) { enabled ->
        // Keep the warm WebView covered until its presentation policy has updated.
        privacyRefreshPending=true;webView.visibility=View.INVISIBLE
        if(!privacy.setEnabled(enabled))connectionMessage="Privacy setting could not be saved."
        repertoireLibrary.revealPrivateText=false
        refreshPrivacyDisplay();renderNativeScreen()
    }
    private fun refreshPrivacyDisplay() {
        val config=privacy.config().toString()
        if(config==renderedPrivacy && !privacyRefreshPending)return
        val generation=++privacyRefreshGeneration
        if(!::webView.isInitialized || !webPageLoaded)return
        privacyRefreshPending=true;webView.visibility=View.INVISIBLE
        webView.evaluateJavascript("window.InstinctaZero&&window.InstinctaZero.refreshDisplayPrivacy&&window.InstinctaZero.refreshDisplayPrivacy();void 0;") {
            if(!isDestroyed && generation==privacyRefreshGeneration){renderedPrivacy=config;privacyRefreshPending=false;webView.visibility=View.VISIBLE}
        }
    }

    private fun nativeDeviceName(): String {
        val model = Build.MODEL.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().take(36)
        return if (model.isBlank()) "InstinctaZero Android" else "InstinctaZero · $model"
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density + 0.5f).toInt()
    private fun matchFrame() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    private fun weighted() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

    private inner class LocalAnalysisWebViewClient : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val url = request.url.toString()
            return if (AnalysisWebPolicy.isAllowedAssetUrl(url)) {
                nativeBridge.stockfishResponse(url) ?: assetLoader.shouldInterceptRequest(request.url) ?: blockedResponse()
            } else {
                blockedResponse()
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            !AnalysisWebPolicy.isAllowedMainFrameUrl(request.url.toString())

        override fun onPageFinished(view: WebView, url: String) {
            if (AnalysisWebPolicy.isAllowedMainFrameUrl(url)) {
                webPageLoaded = true
                renderedPrivacy = ""
                refreshPrivacyDisplay()
                setAnalysisActive(navigation.screen == ShellScreen.ANALYSIS && pendingArchivedGame == null && !pendingBoardEditor)
                deliverPendingArchivedGame()
                if (pendingRepertoires) openRepertoirePage()
                if (pendingBoardEditor) openBoardEditorPage()
            }
        }
    }

    private fun blockedResponse() = WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Blocked",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

    companion object {
        private val SHELL_BACKGROUND = WorkspaceMenu.BG_CANVAS
        private val HEADER_BACKGROUND = WorkspaceMenu.BG_CANVAS
        private val TEXT_MUTED = WorkspaceMenu.TEXT_SECONDARY
        private val ERROR_TEXT = 0xffff6961.toInt()
        private val GAME_WIN = WorkspaceMenu.ACCENT_GREEN
        private val GAME_LOSS = WorkspaceMenu.ACCENT_RED
        private val GAME_DRAW = WorkspaceMenu.TEXT_SECONDARY
    }
}

/** Pure URL policy, kept Android-free so ordinary JVM tests cover the security boundary. */
internal object AnalysisWebPolicy {
    const val ORIGIN = "https://appassets.androidplatform.net"
    const val ASSET_PREFIX = "/assets/analysis/"
    const val MAIN_PAGE_URL = "$ORIGIN${ASSET_PREFIX}index.html"
    private val gatewayOrigin: URI = URI(BuildConfig.LEELA_GATEWAY_ORIGIN)

    fun isAllowedMainFrameUrl(rawUrl: String): Boolean = rawUrl == MAIN_PAGE_URL

    fun isAllowedAssetUrl(rawUrl: String): Boolean = try {
        val uri = URI(rawUrl)
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("appassets.androidplatform.net", ignoreCase = true) &&
            uri.port == -1 && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.startsWith(ASSET_PREFIX) && uri.rawPath.length > ASSET_PREFIX.length &&
            '%' !in uri.rawPath && "/../" !in uri.rawPath && "/./" !in uri.rawPath
    } catch (_: Exception) {
        false
    }

    fun isAllowedNativeGatewayUrl(rawUrl: String): Boolean = try {
        val uri = URI(rawUrl)
        val fixedRoute = uri.rawPath in setOf(
            "/api/mobile/v1/pair/claim",
            "/api/mobile/v1/session",
            "/api/mobile/v1/account/select",
            "/api/mobile/v1/sync",
            "/api/mobile/v1/study/analysis/stream",
            "/api/mobile/v1/study/explorer",
            "/api/mobile/v1/repertoires",
            "/api/mobile/v1/repertoires/index",
        ) && uri.rawQuery == null
        val gamesList = uri.rawPath == "/api/mobile/v1/games" &&
            (uri.rawQuery == null || Regex("limit=20(?:&cursor=[A-Za-z0-9_-]{1,256})?").matches(uri.rawQuery))
        val gameDetail = Regex("/api/mobile/v1/games/[A-Za-z0-9]{8,16}").matches(uri.rawPath) &&
            uri.rawQuery == null
        val backup = uri.rawPath=="/api/mobile/v1/repertoire-backups" &&
            (uri.rawQuery==null || Regex("snapshot=[a-f0-9]{64}").matches(uri.rawQuery))
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(gatewayOrigin.host, ignoreCase = true) &&
            uri.port == gatewayOrigin.port && uri.userInfo == null &&
            uri.rawFragment == null && (fixedRoute || gamesList || gameDetail || backup)
    } catch (_: Exception) {
        false
    }
}

internal fun archiveCursorFrom(rawCursor: String?): String? {
    val cursor = rawCursor?.trim().orEmpty()
    if (cursor.isEmpty()) return null
    require(cursor != "null" && cursor.matches(Regex("[A-Za-z0-9_-]{1,256}"))) {
        "Invalid game cursor."
    }
    return cursor
}

/**
 * The complete public JavaScript ABI. All methods return a request id immediately; results are
 * sent to the local page as:
 *
 * - `window.InstinctaZero.onNativeAnalysis(id, payloadJson)`
 * - `window.InstinctaZero.onNativeExplorer(id, payloadJson)`
 * - `window.InstinctaZero.onNativeConnectionState(payloadJson)`
 *
 * `payloadJson` is a JSON string, never a bearer token. The page should use Abort-like behaviour
 * by calling [cancelAnalysis] on board/tab/background changes. Analysis requests carry a
 * legal UCI history, search limits, and one closed CPU/SYCL selector.
 */
class NativeAnalysisBridge(private val activity: MainActivity) {
    companion object {
        const val JS_OBJECT = "InstinctaZeroNative"
        private const val TOKEN_KEY = "paired_device_token"
        private const val DEVICE_NAME_KEY = "paired_device_name"
        private const val ACCOUNT_NAME_KEY = "paired_account_name"
        private const val ACCOUNT_LIST_KEY = "paired_account_list"
        private const val MAX_REQUEST_JSON = 16 * 1024
        private const val MAX_SETTINGS_JSON = 2 * 1024
        private const val MAX_ARCHIVE_JSON = 2 * 1024 * 1024
        private const val MAX_CACHED_ARCHIVE_JSON = 256 * 1024
        private val BOOK_SPEEDS = listOf("bullet", "blitz", "rapid", "classical", "correspondence")
        private val BOOK_RATINGS = listOf(1600, 1800, 2000, 2200, 2500)
    }

    private val executor = Executors.newCachedThreadPool()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val newestAnalysis = java.util.concurrent.atomic.AtomicReference<PendingCall?>()
    private val calls = ConcurrentHashMap<String, PendingCall>()
    @Volatile private var webView: WebView? = null
    private val restHttp = GatewayHttpPolicy.restClient()
    // The backend heartbeat is every 10 seconds. A read timeout on this long-lived response can
    // race engine startup or ordinary network jitter, so only explicit request/lifecycle
    // cancellation terminates analysis. This client shares the bounded connect/write settings.
    private val streamHttp = GatewayHttpPolicy.streamClient(restHttp)
    private val directHttp=restHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val phone by lazy { LichessPhone(encryptedPreferences) }
    private val owner get()=encryptedPreferences.getString(ACCOUNT_NAME_KEY,"").orEmpty()
    fun phoneConnected()=phone.connected(owner)
    fun forgetLichess()=phone.forget()
    fun lichessSignIn()=phone.authorize(owner)
    internal fun finishLichess(uri:Uri, callback:(BookLogin)->Unit) {
        executor.execute {
            val signed=try { phone.finish(uri,owner){directRead(PendingCall(),it)};BookLogin.READY } catch(e:BookLoginFailure){e.reason} catch(_:Exception){BookLogin.NETWORK}
            activity.runOnUiThread { if(!bridgeClosed)callback(signed) }
        }
    }
    private val downloadHttp=restHttp.newBuilder().dispatcher(okhttp3.Dispatcher()).followSslRedirects(false).build()
    private val fishFiles=StockfishDownloads(java.io.File(activity.filesDir,"stockfish19"),downloadHttp)
    private val installing=java.util.concurrent.atomic.AtomicBoolean(false)
    fun stockfishResponse(url:String)=fishFiles.response(url)
    @JavascriptInterface fun copyText(raw: String): Boolean {
        val text = raw.take(4096)
        if (text.isBlank()) return false
        return runCatching {
            val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.setPrimaryClip(ClipData.newPlainText("InstinctaZero", text))
            true
        }.getOrDefault(false)
    }

    @JavascriptInterface fun stockfishOptions()=JSONObject().put("local",uiPreferences.getString("fish.local","off"))
        .put("server",uiPreferences.getBoolean("fish.server",false)).put("lite",fishFiles.installed("lite")).put("full",fishFiles.installed("full")).toString()
    @JavascriptInterface fun setStockfishOptions(local:String,server:Boolean) {
        if(local=="off" || fishFiles.installed(local))uiPreferences.edit().putString("fish.local",local).putBoolean("fish.server",server).apply()
    }
    @JavascriptInterface fun downloadStockfish(key:String) {
        if(key !in setOf("lite","full") || !installing.compareAndSet(false,true))return
        executor.execute {
            val ok=runCatching { fishFiles.install(key) }.isSuccess
            installing.set(false)
            activity.runOnUiThread { if(!bridgeClosed)webView?.evaluateJavascript("window.InstinctaZero?.onStockfishDownload("+JSONObject.quote(key)+","+ok+");void 0;",null) }
        }
    }
    private val repertoireStore = RepertoireStore(activity)
    private val repertoireExecutor = Executors.newSingleThreadExecutor()
    private val repertoireDownloading = java.util.concurrent.atomic.AtomicBoolean(false)
    private val repertoireReads = LatestRepertoireRead()
    private val backupCall=java.util.concurrent.atomic.AtomicReference<Call?>()
    @Volatile private var bridgeClosed=false
    private val repertoireBackups by lazy { RepertoireBackups(repertoireStore,
        activity.getSharedPreferences("repertoire_backups",Context.MODE_PRIVATE),::backupTransport) { state ->
            activity.runOnUiThread { if(!activity.isDestroyed)activity.onRepertoireBackup(state) }
            if(state.optBoolean("restored"))emit("onNativeRepertoireRestored","restore","{}")
        } }
    private val archivedGameRequest = java.util.concurrent.atomic.AtomicReference<PendingCall?>()

    @JavascriptInterface fun getRepertoireSettings(): String = repertoireStore.settings()
    @JavascriptInterface fun saveRepertoireSettings(raw: String) { runCatching { repertoireStore.saveSettings(raw);repertoireBackups.edited() } }
    @JavascriptInterface fun cancelRepertoireLookup() { repertoireReads.cancel() }
    @JavascriptInterface fun openRepertoireLibrary() { activity.runOnUiThread { activity.showRepertoireLibrary() } }
    @JavascriptInterface fun openRepertoireBackups() { activity.runOnUiThread { activity.showRepertoireBackups() } }
    fun resumeRepertoireBackup() { repertoireBackups.resume() }
    fun repertoireBackupAction(action: String,version: String) { repertoireBackups.action(action,version) }
    private fun backupTransport(version: String,payload: JSONObject?): JSONObject {
        val token=encryptedPreferences.getString(TOKEN_KEY,null) ?: throw IOException("Pair your PC first.")
        val base=apiUrl("repertoire-backups")
        val url=if(version.isEmpty())base else base.newBuilder().addQueryParameter("snapshot",version).build()
        check(AnalysisWebPolicy.isAllowedNativeGatewayUrl(url.toString()))
        val builder=Request.Builder().url(url).header("Authorization","Bearer $token")
        if(payload==null)builder.get() else builder.post(GatewayHttpPolicy.nonReplayable(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())))
        val call=restHttp.newBuilder().callTimeout(45,java.util.concurrent.TimeUnit.SECONDS).build().newCall(builder.build())
        // Backup work survives switching native menus; it is separate from analysis cancellation.
        backupCall.set(call)
        if(bridgeClosed)call.cancel()
        try { return call.execute().use { response ->
            if(!response.isSuccessful)throw IOException("PC backup unavailable.")
            val body=response.body ?: throw IOException("Empty backup response.")
            val limit=12L*1024*1024+1024
            require(body.contentLength()<=limit)
            val source=body.source();source.request(limit+1);require(source.buffer.size<=limit)
            JSONObject(source.readUtf8())
        } } finally { backupCall.compareAndSet(call,null) }
    }
    fun manageRepertoires(request: JSONObject, done: (JSONObject) -> Unit) {
        repertoireExecutor.execute {
            val result = try {
                if(request.optString("action")=="save_repertoire") repertoireStore.saveRepertoire(request).also { repertoireBackups.edited() } else repertoireStore.catalog()
            } catch(error: Exception) { JSONObject(errorPayload(error.safeMessage())) }
            activity.runOnUiThread { done(result) }
        }
    }
    @JavascriptInterface fun requestRepertoire(requestJson: String): String = newRequestId().also { id ->
        val lookup = requestJson.length <= 128 * 1024 && runCatching { JSONObject(requestJson).optString("action") == "lookup" }.getOrDefault(false)
        val read = if (lookup) repertoireReads.begin() else null
        repertoireExecutor.execute {
            try {
                read?.throwIfCanceled()
                require(requestJson.length <= 128 * 1024)
                val request = JSONObject(requestJson)
                val result = when (request.optString("action")) {
                    "catalog" -> repertoireStore.catalog()
                    "edit" -> { repertoireStore.edit(request); repertoireBackups.edited();JSONObject().put("saved", true).put("undo", repertoireStore.undoInfo() ?: JSONObject.NULL) }
                    "undo" -> { repertoireStore.undo(request.getString("token")); repertoireBackups.edited();JSONObject().put("saved", true).put("undo", JSONObject.NULL) }
                    "lookup" -> {
                        emit("onNativeRepertoireMarker",id,repertoireStore.markers(request,read).toString()) { read!=null && repertoireReads.isCurrent(read) }
                        repertoireStore.lookup(request,read)
                    }
                    else -> throw IllegalArgumentException("Unknown repertoire action")
                }
                read?.throwIfCanceled()
                emit("onNativeRepertoire", id, result.toString()) { read==null || repertoireReads.isCurrent(read) }
            } catch (_: android.os.OperationCanceledException) {
                // Obsolete reads are replaceable, unlike edits/Undo. No stale UI/error callback.
            } catch (error: Exception) { emit("onNativeRepertoire", id, JSONObject(errorPayload(error.safeMessage()))
                .put("undo", runCatching { repertoireStore.undoInfo() }.getOrNull() ?: JSONObject.NULL).toString()) { read==null || repertoireReads.isCurrent(read) } }
        }
    }
    @JavascriptInterface fun downloadRepertoires(): String = newRequestId().also { id ->
        val pending = PendingCall(); calls[id] = pending
        if (!repertoireDownloading.compareAndSet(false, true)) {
            calls.remove(id, pending)
            activity.runOnUiThread { emit("onNativeRepertoire", id, errorPayload("A repertoire download is already running")) }
        } else executor.execute {
            try {
                val token = encryptedPreferences.getString(TOKEN_KEY, null) ?: throw IOException("Pair this phone with your PC first")
                val call = restHttp.newBuilder().readTimeout(90, java.util.concurrent.TimeUnit.SECONDS).callTimeout(180, java.util.concurrent.TimeUnit.SECONDS).build().newCall(
                    Request.Builder().url(apiUrl("repertoires/index")).header("Authorization", "Bearer $token").get().build())
                if (!pending.attach(call)) throw IOException("Download cancelled")
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("PC repertoire unavailable (${response.code}). Your saved copy is unchanged.")
                    val body = response.body ?: throw IOException("Empty repertoire download")
                    body.byteStream().use { repertoireStore.install(it, response.header("X-Repertoire-SHA256").orEmpty()) }
                }
                emit("onNativeRepertoire", id, repertoireStore.catalog().put("downloaded", true).toString())
            } catch (error: Exception) { emit("onNativeRepertoire", id, errorPayload(error.safeMessage())) }
            finally { calls.remove(id, pending); repertoireDownloading.set(false) }
        }
    }
    private val encryptedPreferences by lazy {
        val key = MasterKey.Builder(activity).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            activity,
            "study_gateway_credentials",
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
    private val uiPreferences by lazy {
        activity.getSharedPreferences("study_ui_settings", Context.MODE_PRIVATE)
    }
    private val studyPreferences by lazy {
        activity.getSharedPreferences("local_study_state", Context.MODE_PRIVATE)
    }
    private val archivePreferences by lazy {
        activity.getSharedPreferences("completed_game_cache", Context.MODE_PRIVATE)
    }
    private val gatewayBase: HttpUrl = BuildConfig.LEELA_GATEWAY_ORIGIN.toHttpUrlChecked()

    fun attachWebView(value: WebView) {
        webView = value
    }

    fun getConnectionState(): String = connectionState().toString()
    fun isPaired(): Boolean = encryptedPreferences.contains(TOKEN_KEY)
    fun cachedArchive(): JSONObject? = runCatching {
        val raw = archivePreferences.getString("games_v1", null) ?: return@runCatching null
        if (raw.length > MAX_CACHED_ARCHIVE_JSON) {
            // v0.4.0 cached the whole archive. Drop only that rebuildable display cache instead of
            // parsing megabytes on the UI thread; the PC remains the authoritative game store.
            archivePreferences.edit().remove("games_v1").apply()
            return@runCatching null
        }
        JSONObject(raw).let { cached ->
            val source = cached.optJSONArray("games") ?: JSONArray()
            val games = JSONArray()
            for (index in 0 until minOf(source.length(), ARCHIVE_PAGE_SIZE)) {
                source.optJSONObject(index)?.let(games::put)
            }
            JSONObject()
                .put("account", cached.optString("account").ifBlank {
                    encryptedPreferences.getString(ACCOUNT_NAME_KEY, "").orEmpty()
                })
                .put("games", games)
                .put("total", cached.optInt("total", source.length()))
                .put("next_cursor", if (source.length() > ARCHIVE_PAGE_SIZE) JSONObject.NULL else cached.opt("next_cursor"))
        }
    }.getOrNull()

    /** Typed UI preferences only; this is not a generic WebView key-value store. */
    @JavascriptInterface
    fun getDisplayPrivacy(): String = activity.privacy.config().toString()

    @JavascriptInterface
    fun getUiSettings(): String = uiSettings().toString()

    @JavascriptInterface
    fun saveUiSettings(rawSettings: String?): String = try {
        require(rawSettings != null && rawSettings.length <= MAX_SETTINGS_JSON) { "Invalid settings." }
        val requested = JSONObject(rawSettings)
        val nodes = requested.optInt("nodes", uiSettings().getInt("nodes")).coerceIn(100, 100_000)
        val arrowCount = requested.optInt("arrowCount", uiSettings().getInt("arrowCount")).coerceIn(1, 8)
        val arrowMode = requested.optString("arrowMode", uiSettings().getString("arrowMode"))
        require(arrowMode in setOf("best", "maneuver")) { "Invalid arrow mode." }
        val smartInput = requested.optBoolean("smartInput", uiSettings().getBoolean("smartInput"))
        val leelaEnabled = requested.optBoolean("leelaEnabled", uiSettings().getBoolean("leelaEnabled"))
        val arrowsEnabled = requested.optBoolean("arrowsEnabled", uiSettings().getBoolean("arrowsEnabled"))
        val engineBackend = requested.optString("engineBackend", uiSettings().getString("engineBackend"))
        require(engineBackend in setOf("cpu", "sycl")) { "Invalid engine backend." }
        val appearance = requested.optString("appearance", uiSettings().getString("appearance"))
        val bookSource = requested.optString("bookSource", uiSettings().getString("bookSource"))
        require(bookSource in setOf("masters", "lichess")) { "Invalid opening-book source." }
        val bookSpeeds = normalizedStringSelection(
            requested.optJSONArray("bookSpeeds") ?: uiSettings().getJSONArray("bookSpeeds"),
            BOOK_SPEEDS,
        )
        val bookRatings = normalizedIntSelection(
            requested.optJSONArray("bookRatings") ?: uiSettings().getJSONArray("bookRatings"),
            BOOK_RATINGS,
        )
        require(appearance in setOf("brown", "blue", "green", "grey")) { "Invalid board appearance." }
        check(uiPreferences.edit()
            .putInt("nodes", nodes)
            .putInt("leelaLines",requested.optInt("leelaLines",uiPreferences.getInt("leelaLines",0)).coerceIn(0,8))
            .putInt("sfLines",requested.optInt("sfLines",uiPreferences.getInt("sfLines",2)).coerceIn(1,8))
            .putInt("sfDepth",requested.optInt("sfDepth",uiPreferences.getInt("sfDepth",16)).coerceIn(8,24))
            .putInt("arrowCount", arrowCount)
            .putString("arrowMode", arrowMode)
            .putBoolean("smartInput", smartInput)
            .putBoolean("leelaEnabled", leelaEnabled)
            .putBoolean("arrowsEnabled", arrowsEnabled)
            .putString("engineBackend", engineBackend)
            .putString("appearance", appearance)
            .putString("bookSource", bookSource)
            .putString("bookSpeeds", JSONArray(bookSpeeds).toString())
            .putString("bookRatings", JSONArray(bookRatings).toString())
            .commit()) { "Could not save settings." }
        uiSettings().toString()
    } catch (_: Exception) {
        // Return the last known-good typed state; callers never receive arbitrary stored data.
        uiSettings().toString()
    }

    @JavascriptInterface
    fun getStudyState(): String = runCatching {studyDatabase.current()}.getOrDefault("{\"load_error\":true}")

    private val studyWorkspaces by lazy { StudyWorkspaceStore(studyPreferences) }
    private val studyDatabase by lazy { StudyDatabase(activity.filesDir,studyPreferences) }
    @JavascriptInterface fun getSourceStudyState(): String = runCatching {studyDatabase.current(source=true)}.getOrDefault("{\"load_error\":true}")
    @JavascriptInterface fun saveStudyDelta(raw: String): String = studyDatabase.save(raw)
    @JavascriptInterface fun getStudyRevision(edited: Boolean): Long = studyDatabase.revision(edited)
    @JavascriptInterface fun getEditorDraft(): String = studyWorkspaces.draft()
    @JavascriptInterface fun saveEditorDraft(raw: String?): Boolean = studyWorkspaces.saveDraft(raw)
    @JavascriptInterface fun pastePositionFen(): String = runCatching {
        val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.primaryClip?.takeIf { it.itemCount>0 }?.getItemAt(0)?.text?.toString()?.take(200).orEmpty()
    }.getOrDefault("")
    @JavascriptInterface fun copyPositionFen(raw: String): Boolean = runCatching {
        val fen=PositionFen.checked(raw)
        (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Chess position FEN",fen))
        true
    }.getOrDefault(false)

    @JavascriptInterface
    fun saveStudyState(rawState: String?): Boolean = studyDatabase.saveLegacy(rawState)

    fun clearArchivedStudyContext() {
        // onAccountChanged detaches the visible archived board transactionally in JS.
        // Do not erase its frozen pre-migration recovery preferences here.
    }

    /** Native-only pairing entry point. The bearer can never cross into WebView JavaScript. */
    fun pairFromNative(code: String?, deviceName: String?): String = newRequestId().also { id ->
        val safeCode = code?.trim()?.uppercase().orEmpty()
        val safeName = deviceName?.trim().orEmpty().take(64)
        if (safeCode.length != PairingCodeBuffer.REQUIRED_LENGTH ||
            safeCode.any { it !in PairingCodeBuffer.ALPHABET } || safeName.isEmpty()
        ) {
            emitConnectionError("Invalid pairing details.")
        } else {
            val pending = PendingCall()
            calls[id] = pending
            executor.execute { pairOnWorker(id, pending, safeCode, safeName) }
        }
    }

    fun refreshArchive(): String = newRequestId().also { id ->
        val pending = PendingCall()
        calls[id] = pending
        executor.execute { refreshArchiveOnWorker(id, pending) }
    }

    fun refreshSession(): String? {
        if (!isPaired()) return null
        return newRequestId().also { id ->
            val pending = PendingCall()
            calls[id] = pending
            executor.execute { refreshSessionOnWorker(id, pending) }
        }
    }

    fun selectAccount(username: String): String? {
        val safeUsername = username.trim()
        val allowed = connectionState().optJSONArray("availableAccounts") ?: JSONArray()
        val canonical = (0 until allowed.length())
            .mapNotNull { allowed.optJSONObject(it)?.optString("username") }
            .firstOrNull { it.equals(safeUsername, ignoreCase = true) }
            ?: return null
        return newRequestId().also { id ->
            val pending = PendingCall()
            calls[id] = pending
            executor.execute { selectAccountOnWorker(id, pending, canonical) }
        }
    }

    fun loadMoreArchive(cursor: String): String = newRequestId().also { id ->
        val safeCursor = runCatching { archiveCursorFrom(cursor) }.getOrNull()
        if (safeCursor == null) {
            activity.runOnUiThread { activity.onArchivePayload(null, "Invalid game cursor.", append = true) }
            return@also
        }
        val pending = PendingCall()
        calls[id] = pending
        executor.execute { loadMoreArchiveOnWorker(id, pending, safeCursor) }
    }

    fun loadArchivedGame(gameId: String): String = newRequestId().also { id ->
        if (!gameId.matches(Regex("[A-Za-z0-9]{8,16}"))) {
            activity.runOnUiThread { activity.onArchivedGame(null, "Invalid stored game.") }
            return@also
        }
        val pending = PendingCall()
        repertoireReads.cancel()
        archivedGameRequest.getAndSet(pending)?.cancel()
        calls[id] = pending
        executor.execute { loadArchivedGameOnWorker(id, pending, gameId) }
    }

    /** Starts the authorized Leela SSE stream from standard chess initial position. */
    @JavascriptInterface
    fun startAnalysis(requestJson: String?): String = newRequestId().also { id ->
        val pending = PendingCall()
        newestAnalysis.getAndSet(pending)?.cancel()
        calls[id] = pending
        analysisExecutor.execute {
            if(pending.isCanceled() || newestAnalysis.get()!==pending){calls.remove(id,pending);return@execute}
            val request = parseStudyRequest(requestJson, id, "analysis")
            if (request == null) calls.remove(id, pending) else streamAnalysis(id, pending, request)
        }
    }

    @JavascriptInterface
    fun cancelAnalysis(requestId: String?): Boolean {
        val pending = requestId?.let(calls::remove) ?: return false
        pending.cancel()
        return true
    }

    @JavascriptInterface
    fun requestExplorer(requestJson: String?): String = newRequestId().also { id ->
        val pending = PendingCall()
        calls[id] = pending
        executor.execute {
            val request = parseStudyRequest(requestJson, id, "explorer")
            if (request == null) calls.remove(id, pending) else requestExplorerOnWorker(id, pending, request)
        }
    }

    @JavascriptInterface
    fun leaveAnalysis() {
        activity.runOnUiThread { activity.showHomeScreen() }
    }

    /** Forget locally first; remote self-revocation is deliberately best-effort. */
    fun disconnectLocalFirst() {
        backupCall.getAndSet(null)?.cancel()
        val token = encryptedPreferences.getString(TOKEN_KEY, null)
        cancelAll("disconnected")
        forgetLichess()
        encryptedPreferences.edit().remove(TOKEN_KEY).remove(DEVICE_NAME_KEY)
            .remove(ACCOUNT_NAME_KEY).remove(ACCOUNT_LIST_KEY).commit()
        archivePreferences.edit().clear().commit()
        publishConnectionState(connectionState())
        if (token.isNullOrBlank()) return
        executor.execute {
            runCatching {
                restHttp.newCall(
                    Request.Builder()
                        .url(apiUrl("session"))
                        .header("Authorization", "Bearer $token")
                        .delete()
                        .build(),
                ).execute().use { /* Local state remains disconnected for every response. */ }
            }
        }
    }

    fun cancelAll(reason: String) {
        repertoireReads.cancel()
        // A completed HTTP worker may already have queued its UI delivery.
        archivedGameRequest.getAndSet(null)?.cancel()
        calls.entries.toList().forEach { (id, pending) ->
            calls.remove(id, pending)
            pending.cancel()
        }
    }

    fun close() {
        bridgeClosed=true;backupCall.getAndSet(null)?.cancel()
        cancelAll("destroyed")
        repertoireBackups.close()
        downloadHttp.dispatcher.cancelAll()
        executor.shutdownNow()
        // Accepted edits are not obsolete navigation reads. Let queued writes reach
        // their durable transaction when the Activity is recreated or closed.
        repertoireExecutor.shutdown()
        analysisExecutor.shutdownNow()
        restHttp.dispatcher.executorService.shutdown()
        restHttp.connectionPool.evictAll()
    }

    private fun pairOnWorker(id: String, pending: PendingCall, code: String, deviceName: String) {
        val body = GatewayHttpPolicy.nonReplayable(
            JSONObject().put("code", code).put("device_name", deviceName).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType()),
        )
        val call = restHttp.newCall(
            Request.Builder().url(apiUrl("pair/claim")).post(body).build(),
        )
        if (!pending.attach(call)) {
            calls.remove(id, pending)
            return
        }
        try {
            call.execute().use { response ->
                val payload = response.body.boundedString(512 * 1024)
                if (!response.isSuccessful) throw GatewayException(response.code, responseError(response, payload))
                val responseJson = JSONObject(payload)
                val token = responseJson.optString("token")
                val accountName = responseJson.optJSONObject("server")?.optString("account_username").orEmpty()
                if (token.isBlank() || token.length > 512) throw IOException("Pairing response had no valid token.")
                encryptedPreferences.edit()
                    .putString(TOKEN_KEY, token)
                    .putString(DEVICE_NAME_KEY, deviceName)
                    .putString(ACCOUNT_NAME_KEY, accountName)
                    .putString(
                        ACCOUNT_LIST_KEY,
                        JSONArray().put(JSONObject().put("username", accountName).put("selected", true)).toString(),
                    )
                    .commit()
                publishConnectionState(connectionState())
            }
        } catch (error: Exception) {
            if (!call.isCanceled()) emitConnectionError(error.safeMessage(), error.gatewayCode())
        } finally {
            calls.remove(id, pending)
        }
    }

    private val syncPending=java.util.concurrent.atomic.AtomicBoolean(false)
    private fun requestPcArchiveSync(token:String) {
        if(!syncPending.compareAndSet(false,true))return
        executor.execute {
            try { restHttp.newCall(Request.Builder().url(apiUrl("sync")).header("Authorization","Bearer $token")
                .post(GatewayHttpPolicy.nonReplayable("{}".toRequestBody("application/json".toMediaType()))).build()).execute().close()
            } catch(_:IOException) { /* Archive sync is independent; a later refresh tries again. */ }
            finally { syncPending.set(false) }
        }
    }

    private fun refreshArchiveOnWorker(id: String, pending: PendingCall) {
        val token = encryptedPreferences.getString(TOKEN_KEY, null)
        if (token.isNullOrBlank()) {
            calls.remove(id, pending)
            activity.runOnUiThread { activity.onArchivePayload(null, "Pair the analysis PC first.") }
            return
        }
        try {
            requestPcArchiveSync(token)
            val account=owner.ifBlank {
                storeSessionPayload(executeJson(pending,Request.Builder().url(apiUrl("session")).header("Authorization","Bearer $token").build(),256*1024))
            }
            val result=try {
                phone.page(account,null,ARCHIVE_PAGE_SIZE){directRead(pending,it)}
            } catch(e:Exception) {
                if(pending.isCanceled())throw e
                fetchArchivePage(pending,token,null)
            }.put("account",account).put("sync_running",false)
            if(pending.isCanceled() || account!=owner)return
            require(result.toString().length <= MAX_ARCHIVE_JSON) { "Completed-game cache is too large." }
            check(archivePreferences.edit().putString("games_v1", result.toString()).commit())
            if (!pending.isCanceled()) activity.runOnUiThread { if(!pending.isCanceled() && account==owner)activity.onArchivePayload(result, null, append = false) }
        } catch (error: Exception) {
            if (!pending.isCanceled()) activity.runOnUiThread {
                activity.onArchivePayload(null, error.safeMessage(), append = false)
            }
        } finally {
            calls.remove(id, pending)
        }
    }

    private fun refreshSessionOnWorker(id: String, pending: PendingCall) {
        val token = encryptedPreferences.getString(TOKEN_KEY, null)
        if (token.isNullOrBlank()) {
            calls.remove(id, pending)
            return
        }
        try {
            val session = executeJson(
                pending,
                Request.Builder().url(apiUrl("session"))
                    .header("Authorization", "Bearer $token")
                    .get().build(),
                256 * 1024,
            )
            storeSessionPayload(session)
            if (!pending.isCanceled()) publishConnectionState(connectionState())
        } catch (error: Exception) {
            if (!pending.isCanceled()) emitConnectionError(error.safeMessage(), error.gatewayCode())
        } finally {
            calls.remove(id, pending)
        }
    }

    private fun selectAccountOnWorker(
        id: String,
        pending: PendingCall,
        username: String,
    ) {
        val token = encryptedPreferences.getString(TOKEN_KEY, null)
        if (token.isNullOrBlank()) {
            calls.remove(id, pending)
            emitConnectionError("Pair the analysis PC first.")
            return
        }
        try {
            val body = GatewayHttpPolicy.nonReplayable(
                JSONObject().put("username", username).toString()
                    .toRequestBody("application/json; charset=utf-8".toMediaType()),
            )
            val session = executeJson(
                pending,
                Request.Builder().url(apiUrl("account/select"))
                    .header("Authorization", "Bearer $token")
                    .post(body).build(),
                256 * 1024,
            )
            storeSessionPayload(session)
            archivePreferences.edit().clear().apply()
            if (!pending.isCanceled()) publishConnectionState(connectionState())
        } catch (error: Exception) {
            if (!pending.isCanceled()) emitConnectionError(error.safeMessage(), error.gatewayCode())
        } finally {
            calls.remove(id, pending)
        }
    }

    private fun storeSessionPayload(session: JSONObject): String {
        val account = session.optJSONObject("account")?.optString("username").orEmpty()
        val accounts = session.optJSONArray("accounts") ?: JSONArray().apply {
            if (account.isNotBlank()) put(JSONObject().put("username", account).put("selected", true))
        }
        encryptedPreferences.edit()
            .putString(ACCOUNT_NAME_KEY, account)
            .putString(ACCOUNT_LIST_KEY, accounts.toString())
            .apply()
        return account
    }

    private fun loadMoreArchiveOnWorker(id: String, pending: PendingCall, cursor: String) {
        val token = encryptedPreferences.getString(TOKEN_KEY, null)
        if (token.isNullOrBlank()) {
            calls.remove(id, pending)
            activity.runOnUiThread { activity.onArchivePayload(null, "Pair the analysis PC first.", append = true) }
            return
        }
        try {
            val result = if(cursor.startsWith("lc_"))phone.page(owner,cursor,ARCHIVE_PAGE_SIZE){directRead(pending,it)} else fetchArchivePage(pending, token, cursor)
            if (!pending.isCanceled()) activity.runOnUiThread {
                if(!pending.isCanceled())activity.onArchivePayload(result, null, append = true)
            }
        } catch (error: Exception) {
            if (!pending.isCanceled()) activity.runOnUiThread {
                activity.onArchivePayload(null, error.safeMessage(), append = true)
            }
        } finally {
            calls.remove(id, pending)
        }
    }

    private fun fetchArchivePage(pending: PendingCall, token: String, cursor: String?): JSONObject {
        val gamesUrl = apiUrl("games").newBuilder()
            .addQueryParameter("limit", ARCHIVE_PAGE_SIZE.toString())
            .apply { cursor?.let { addQueryParameter("cursor", it) } }
            .build()
        check(AnalysisWebPolicy.isAllowedNativeGatewayUrl(gamesUrl.toString()))
        val page = executeJson(
            pending,
            Request.Builder().url(gamesUrl)
                .header("Authorization", "Bearer $token")
                .get().build(),
            MAX_ARCHIVE_JSON,
        )
        val next = archiveCursorFrom(
            if (page.isNull("next_cursor")) null else page.optString("next_cursor"),
        )
        return JSONObject()
            .put("games", page.optJSONArray("games") ?: JSONArray())
            .put("next_cursor", next ?: JSONObject.NULL)
            .put("total", page.optInt("total", 0))
    }

    private fun loadArchivedGameOnWorker(id: String, pending: PendingCall, gameId: String) {
        val token = encryptedPreferences.getString(TOKEN_KEY, null)
        if (token.isNullOrBlank()) {
            calls.remove(id, pending)
            activity.runOnUiThread {
                if (!pending.isCanceled() && archivedGameRequest.compareAndSet(pending, null)) {
                    activity.onArchivedGame(null, "Pair the analysis PC first.")
                }
            }
            return
        }
        try {
            val payload = try { phone.detail(owner,gameId){directRead(pending,it)} } catch(e:Exception) {
                if(pending.isCanceled())throw e
                executeJson(
                pending,
                Request.Builder().url(apiUrl("games/$gameId"))
                    .header("Authorization", "Bearer $token")
                    .get().build(),
                MAX_ARCHIVE_JSON,
            ) }
            if (!pending.isCanceled()) activity.runOnUiThread {
                if (!pending.isCanceled() && archivedGameRequest.compareAndSet(pending, null)) activity.onArchivedGame(payload, null)
            }
        } catch (error: Exception) {
            if (!pending.isCanceled()) activity.runOnUiThread {
                if (!pending.isCanceled() && archivedGameRequest.compareAndSet(pending, null)) activity.onArchivedGame(null, error.safeMessage())
            }
        } finally {
            calls.remove(id, pending)
        }
    }

    @Volatile private var directResumeAt=0L
    private fun directRead(pending:PendingCall,request:Request):String {
        if(android.os.SystemClock.elapsedRealtime()<directResumeAt)throw IOException("Lichess rate limit. Try again in a minute.")
        val call=directHttp.newCall(request.newBuilder().header("User-Agent","InstinctaZeroAndroid/"+BuildConfig.VERSION_NAME+" (github.com/Raffa2005/InstinctaZero-Android)").build())
        if(!pending.attach(call))throw IOException("Cancelled.")
        return call.execute().use { r ->
            if(r.code==429)directResumeAt=android.os.SystemClock.elapsedRealtime()+1000L*(r.header("Retry-After")?.toLongOrNull() ?: 60L).coerceIn(60,86400)
            if(r.code==401) { phone.forgetRejected(request.header("Authorization"));throw LichessUnauthorized() }
            if(!r.isSuccessful)throw IOException("Lichess returned "+r.code+".")
            r.body.boundedString(MAX_ARCHIVE_JSON)
        }
    }

    private fun executeJson(pending: PendingCall, request: Request, maximumBytes: Int): JSONObject {
        val call = restHttp.newCall(request)
        if (!pending.attach(call)) throw IOException("Request cancelled.")
        return call.execute().use { response ->
            val body = response.body.boundedString(maximumBytes)
            if (!response.isSuccessful) throw GatewayException(response.code, responseError(response, body))
            JSONObject(body)
        }
    }

    private fun streamAnalysis(id: String, pending: PendingCall, request: JSONObject) {
        val call = authorizedPost("study/analysis/stream", request, streaming = true) ?: run {
            if (!pending.isCanceled()) {
                emit("onNativeAnalysis", id, errorPayload("Pair this device before requesting analysis."))
            }
            calls.remove(id, pending)
            return
        }
        if (!pending.attach(call)) {
            calls.remove(id, pending)
            return
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw GatewayException(response.code, responseError(response, response.body.boundedString(512 * 1024)))
                }
                val source = response.body?.source() ?: throw IOException("Analysis gateway returned no stream.")
                val terminal=AnalysisStreamReader.read(source,{ !pending.isCanceled() && newestAnalysis.get()===pending }) { wrapped ->
                    emit("onNativeAnalysis",id,wrapped.toString()) { !pending.isCanceled() && newestAnalysis.get()===pending }
                }
                if(!terminal && !pending.isCanceled())emit("onNativeAnalysis",id,JSONObject().put("event","stream-ended").put("data",JSONObject()).toString()) { !pending.isCanceled() && newestAnalysis.get()===pending }
            }
        } catch (error: Exception) {
            if (!call.isCanceled()) emit("onNativeAnalysis", id, JSONObject(errorPayload(error.safeMessage(), error.gatewayCode()))
                .put("retryable",error.gatewayCode()==null || error.gatewayCode() in listOf(429,502,504)).toString()) { !pending.isCanceled() && newestAnalysis.get()===pending }
        } finally {
            calls.remove(id, pending)
        }
    }

    private fun requestExplorerOnWorker(id: String, pending: PendingCall, request: JSONObject) {
        if(phoneConnected() && request.has("fen")) {
            try {
                val result=phone.explorer(request,owner){directRead(pending,it)}
                if(!pending.isCanceled())emit("onNativeExplorer",id,result.toString())
                calls.remove(id,pending);return
            } catch(_:LichessUnauthorized) {
                // Revoked direct credential: the paired PC independently checks ongoing games.
                if(pending.isCanceled()){calls.remove(id,pending);return}
            } catch(error:Exception) {
                if(!pending.isCanceled())emit("onNativeExplorer",id,errorPayload(error.safeMessage()))
                calls.remove(id,pending);return
            }
        }
        request.remove("fen")
        val call = authorizedPost("study/explorer", request) ?: run {
            if (!pending.isCanceled()) {
                emit("onNativeExplorer", id, errorPayload("Pair this device before requesting the book."))
            }
            calls.remove(id, pending)
            return
        }
        if (!pending.attach(call)) {
            calls.remove(id, pending)
            return
        }
        try {
            call.execute().use { response ->
                val payload = response.body.boundedString(512 * 1024)
                if (!response.isSuccessful) throw GatewayException(response.code, responseError(response, payload))
                // Reject malformed values before they cross the native/web boundary.
                JSONObject(payload)
                emit("onNativeExplorer", id, payload)
            }
        } catch (error: Exception) {
            if (!call.isCanceled()) emit("onNativeExplorer", id, errorPayload(error.safeMessage(), error.gatewayCode()))
        } finally {
            calls.remove(id, pending)
        }
    }

    private fun authorizedPost(path: String, payload: JSONObject, streaming: Boolean = false): Call? {
        val token = encryptedPreferences.getString(TOKEN_KEY, null) ?: return null
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val requestBody = if (streaming) GatewayHttpPolicy.nonReplayable(body) else body
        return (if (streaming) streamHttp else restHttp).newCall(
            Request.Builder()
                .url(apiUrl(path))
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json, text/event-stream")
                .post(requestBody)
                .build(),
        )
    }

    private fun parseStudyRequest(raw: String?, id: String, target: String): JSONObject? = try {
        require(raw != null && raw.length <= MAX_REQUEST_JSON) { "Invalid study request." }
        val parsed = JSONObject(raw)
        val history = parsed.optJSONArray("history") ?: JSONArray()
        require(history.length() <= 512) { "Invalid study position." }
        val normalizedHistory = JSONArray()
        for (index in 0 until history.length()) {
            val move = history.getString(index)
            require(move.matches(Regex("[a-h][1-8][a-h][1-8][qrbn]?"))) { "Invalid move history." }
            normalizedHistory.put(move)
        }
        // Only a separate position study may supply a root. The PC validates its
        // legality and replays every move; stored games always keep their own root.
        JSONObject().put("history", normalizedHistory).apply {
            if (parsed.has("game_id")) {
                require(!parsed.has("initial_fen")) { "An edited position cannot replace a stored game root." }
                val gameId = parsed.getString("game_id")
                require(gameId.matches(Regex("[A-Za-z0-9]{8,16}"))) { "Invalid stored game." }
                put("game_id", gameId)
            } else if(parsed.has("initial_fen")) {
                put("initial_fen",PositionFen.checked(parsed.getString("initial_fen")))
            }
            if (target == "analysis") {
                if(parsed.has("leela_lines"))put("leela_lines",parsed.getInt("leela_lines").coerceIn(0,8))
                if(parsed.has("sf_lines"))put("sf_lines",parsed.getInt("sf_lines").coerceIn(1,8))
                if(parsed.has("sf_depth"))put("sf_depth",parsed.getInt("sf_depth").coerceIn(8,24))
                if(parsed.has("engines"))put("engines",parsed.getString("engines").also { require(it in setOf("leela","both","stockfish")) })
                put("nodes", parsed.optInt("nodes", 1000).coerceIn(1, 100_000))
                val backend = parsed.optString("backend", "cpu")
                require(backend == "cpu" || backend == "sycl") { "Invalid engine backend." }
                put("backend", backend)
            } else {
                val source = parsed.optString("source", "masters")
                require(source == "masters" || source == "lichess") { "Invalid opening-book source." }
                put("source", source)
                if(parsed.has("fen"))put("fen",PositionFen.checked(parsed.getString("fen")))
                if (source == "lichess") {
                    parsed.optJSONArray("speeds")?.let {
                        put("speeds", JSONArray(normalizedStringSelection(it, BOOK_SPEEDS)))
                    }
                    parsed.optJSONArray("ratings")?.let {
                        put("ratings", JSONArray(normalizedIntSelection(it, BOOK_RATINGS)))
                    }
                }
            }
        }
    } catch (error: Exception) {
        emit(if (target == "analysis") "onNativeAnalysis" else "onNativeExplorer", id, errorPayload(error.safeMessage()))
        null
    }

    private fun apiUrl(path: String): HttpUrl {
        val fullPath = "api/mobile/v1/$path"
        val builder = gatewayBase.newBuilder().encodedPath("/").addPathSegments(fullPath)
        val url = builder.build()
        check(AnalysisWebPolicy.isAllowedNativeGatewayUrl(url.toString())) { "Refusing non-study gateway route." }
        return url
    }

    private fun connectionState() = JSONObject().let { state ->
        val paired = encryptedPreferences.contains(TOKEN_KEY)
        state.put("paired", paired)
            .put("state", if (paired) "paired" else "unpaired")
            .put("deviceName", encryptedPreferences.getString(DEVICE_NAME_KEY, ""))
            .put("accountUsername", encryptedPreferences.getString(ACCOUNT_NAME_KEY, ""))
            .put("availableAccounts", storedEncryptedArray(ACCOUNT_LIST_KEY))
    }

    private fun storedEncryptedArray(key: String): JSONArray = runCatching {
        JSONArray(encryptedPreferences.getString(key, "[]"))
    }.getOrElse { JSONArray() }

    private fun uiSettings() = JSONObject()
        .put("nodes", uiPreferences.getInt("nodes", 1000))
        .put("leelaLines",uiPreferences.getInt("leelaLines",0))
        .put("sfLines",uiPreferences.getInt("sfLines",2))
        .put("sfDepth",uiPreferences.getInt("sfDepth",16))
        .put("arrowCount", uiPreferences.getInt("arrowCount", 8).coerceIn(1, 8))
        .put("arrowMode", uiPreferences.getString("arrowMode", "best").takeIf { it in setOf("best", "maneuver") } ?: "best")
        .put("smartInput", uiPreferences.getBoolean("smartInput", true))
        .put("leelaEnabled", uiPreferences.getBoolean("leelaEnabled", true))
        .put("arrowsEnabled", uiPreferences.getBoolean("arrowsEnabled", true))
        .put("engineBackend", uiPreferences.getString("engineBackend", "cpu"))
        .put("appearance", uiPreferences.getString("appearance", "brown"))
        .put("bookSource", uiPreferences.getString("bookSource", "lichess"))
        .put("bookSpeeds", storedArray("bookSpeeds", "[]"))
        .put("bookRatings", storedArray("bookRatings", "[]"))

    fun engineBackendLabel(): String =
        if (uiPreferences.getString("engineBackend", "cpu") == "sycl")
            "iGPU · exact SYCL"
        else
            "CPU · safe INT8"

    private fun storedArray(key: String, fallback: String): JSONArray = runCatching {
        JSONArray(uiPreferences.getString(key, fallback))
    }.getOrElse { JSONArray(fallback) }

    private fun normalizedStringSelection(values: JSONArray, allowed: List<String>): List<String> {
        val selected = mutableSetOf<String>()
        for (index in 0 until values.length()) {
            val value = values.getString(index)
            require(value in allowed) { "Invalid opening-book filter." }
            selected += value
        }
        return allowed.filter(selected::contains)
    }

    private fun normalizedIntSelection(values: JSONArray, allowed: List<Int>): List<Int> {
        val selected = mutableSetOf<Int>()
        for (index in 0 until values.length()) {
            val value = values.getInt(index)
            require(value in allowed) { "Invalid opening-book filter." }
            selected += value
        }
        return allowed.filter(selected::contains)
    }

    private fun publishConnectionState(state: JSONObject) {
        activity.runOnUiThread { activity.onBridgeConnectionState(state) }
        emit("onNativeConnectionState", null, state.toString())
    }

    private fun emitConnectionError(message: String, code: Int? = null) = publishConnectionState(
        connectionState().put("error", message).apply { code?.let { put("code", it) } },
    )

    private fun emit(callback: String, requestId: String?, payload: String, current: () -> Boolean = { true }) {
        val invocation = buildString {
            append("window.InstinctaZero&&window.InstinctaZero.")
            append(callback)
            append("&&window.InstinctaZero.")
            append(callback)
            append('(')
            if (requestId != null) append(JSONObject.quote(requestId)).append(',')
            append(JSONObject.quote(payload))
            append(");void 0;")
        }
        activity.runOnUiThread {
            // A callback may race with Activity destruction; simply discard it then.
            if (!activity.isFinishing && !activity.isDestroyed && current()) webView?.evaluateJavascript(invocation, null)
        }
    }

    private fun errorPayload(message: String, code: Int? = null) = JSONObject()
        .put("event", "error")
        .put("message", message)
        .apply { code?.let { put("code", it) } }
        .toString()

    private fun newRequestId(): String = UUID.randomUUID().toString()

    private fun Throwable.safeMessage(): String = message?.take(180) ?: "Unable to contact the analysis gateway."

    private fun Throwable.gatewayCode(): Int? = (this as? GatewayException)?.code

    private fun responseError(response: Response, payload: String): String {
        val message = runCatching { JSONObject(payload).optString("error") }.getOrDefault("").trim()
        return (message.ifBlank { "Gateway returned ${response.code}." }).take(180)
    }

    private class GatewayException(val code: Int, message: String) : IOException(message)

    /**
     * Registered before a request id crosses the JavaScript boundary. Cancellation therefore
     * remains authoritative even when it races request parsing or OkHttp Call construction.
     */
    private class PendingCall {
        private var canceled = false
        private var call: Call? = null

        @Synchronized
        fun attach(value: Call): Boolean {
            if (canceled) {
                value.cancel()
                return false
            }
            call = value
            return true
        }

        @Synchronized
        fun cancel() {
            canceled = true
            call?.cancel()
        }

        @Synchronized
        fun isCanceled(): Boolean = canceled
    }
}

private fun String.toHttpUrlChecked(): HttpUrl {
    val uri = URI(this)
    require(uri.scheme.equals("https", ignoreCase = true) && uri.host != null && (uri.port == -1 || uri.port in 1..65535) &&
        uri.userInfo == null && (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") &&
        uri.rawQuery == null && uri.rawFragment == null) { "Invalid configured HTTPS gateway." }
    return HttpUrl.Builder().scheme("https").host(requireNotNull(uri.host)).port(if (uri.port == -1) 443 else uri.port).build()
}
