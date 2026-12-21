package com.instinctazero.android

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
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
    private lateinit var nativePage: FrameLayout
    private var displayedScreen: ShellScreen? = null
    private val settle = android.view.animation.PathInterpolator(.2f,0f,0f,1f)
    private fun View.arrive(back:Boolean, opaque:Boolean=false) {
        animate().cancel()
        if(!android.animation.ValueAnimator.areAnimatorsEnabled()){
            translationX=0f;alpha=1f
            return
        }
        translationX=(if(back) -16.dp else if(opaque) 12.dp else 24.dp).toFloat()
        alpha=if(opaque)1f else 0f
        animate().translationX(0f).alpha(1f).setDuration(if(back)180L else 240L)
            .setInterpolator(settle).start()
    }
    private lateinit var webView: WebView
    private lateinit var nativeBridge: NativeAnalysisBridge
    internal val privacy by lazy { AccountPrivacy(getSharedPreferences("display_privacy",Context.MODE_PRIVATE)) }
    private var privacyRefreshPending = false
    private var privacyRefreshGeneration = 0
    private var renderedPrivacy = ""
    private val navigation = ShellNavigation()
    private val pairingCode = PairingCodeBuffer()
    private var webPageLoaded = false
    private var pendingFresh = false
    private var pendingRepertoires = false
    private var pendingBoardEditor = false
    private var boardGeneration = 0L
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
            setBackgroundColor(0xff2b2b2b.toInt())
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
        nativePage=FrameLayout(this)
        nativeLayer.addView(nativePage,matchFrame())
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
        if(savedInstanceState==null)receivePgn(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receivePgn(intent)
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

    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val audioDevices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = updateBluetoothOutput()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = updateBluetoothOutput()
    }

    private fun updateBluetoothOutput() {
        if (!webPageLoaded || isDestroyed) return
        val available = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            when (it.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> true
                else -> false
            }
        }
        webView.evaluateJavascript("window.InstinctaZero?.onBluetoothOutput?.($available);void 0;", null)
    }

    override fun onResume() {
        super.onResume()
        audioManager.registerAudioDeviceCallback(audioDevices, null)
        if (::nativeBridge.isInitialized) nativeBridge.resumeRepertoireBackup()
        if (::webView.isInitialized) {
            webView.onResume()
            if (navigation.screen == ShellScreen.ANALYSIS) setAnalysisActive(true)
            else if (navigation.screen == ShellScreen.GAMES) refreshArchive()
            else renderNativeScreen()
        }
    }

    override fun onPause() {
        audioManager.unregisterAudioDeviceCallback(audioDevices)
        // Closing the native calls closes the gateway response body and cancels the SSE search.
        if (::webView.isInitialized && webPageLoaded) webView.evaluateJavascript(
            "window.InstinctaZero&&window.InstinctaZero.persistStudy&&window.InstinctaZero.persistStudy();void 0;",
            null,
        )
        if (::webView.isInitialized) setAnalysisActive(false)
        if (::nativeBridge.isInitialized) nativeBridge.cancelAll("backgrounded")
        archiveLoading = false
        if (pairingCode.busy) connectionMessage = null
        pairingCode.finishPair()
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        moveDialog?.dismiss()
        moveDialog = null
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

    private var lastViewedGame: String? = null
    private var listIndex = 0
    private var listTop = 0
    private var gameList: ListView? = null
    internal fun leaveBoard() {
        if(navigation.screen!=ShellScreen.ANALYSIS)return
        pendingBoardEditor=false
        navigation.pop()
        setAnalysisActive(false)
        nativeBridge.cancelAll("left board")
        archiveMessage=null
        nativeLayer.visibility=View.VISIBLE
        renderNativeScreen(back=true)
        if(navigation.screen==ShellScreen.GAMES)gameList?.setSelectionFromTop(listIndex,listTop)
    }

    private fun resumeBelowNative() {
        if(navigation.screen!=ShellScreen.ANALYSIS){renderNativeScreen(back=true);return}
        displayedScreen=ShellScreen.ANALYSIS
        nativeLayer.visibility=View.GONE
        webView.arrive(back=true)
        webView.evaluateJavascript("window.InstinctaZero?.resumeShelf?.();void 0;",null)
        setAnalysisActive(true)
    }

    private var libraryRoute:String?=null
    private var openingFile:Uri?=null
    private var fileAction:JSONObject?=null
    private val openDocument=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){
        finishDocument(it)
    }
    private val createDocument=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/x-chess-pgn")){
        finishDocument(it)
    }
    private fun finishDocument(uri:Uri?) {
        val action=fileAction ?: return
        fileAction=null
        nativeBridge.document(action,uri)
    }
    internal fun pickDocument(action:JSONObject) {
        if(fileAction!=null || isDestroyed || isFinishing)return
        fileAction=action
        try {
            if(action.optString("action")=="export") {
                val name=privacy.text(action.optString("name","Analysis"))
                createDocument.launch(name.substringBeforeLast('.').replace('/','-').take(120)+".pgn")
            } else openDocument.launch(arrayOf("*/*"))
        } catch (_:Exception){finishDocument(null)}
    }
    private fun receivePgn(incoming:Intent?) {
        if(incoming?.action!=Intent.ACTION_VIEW || incoming.data?.scheme!="content")return
        if(incoming.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION==0)return
        openingFile=incoming.data
        showLibrary("incoming")
    }
    private var directBookForm=false
    internal fun newBook(){
        directBookForm=true
        repertoireLibrary.apply { editing=true;name="";id="";side="white";error="";revealPrivateText=false;backupsOpen=false }
        showRepertoireLibrary()
    }
    private fun showLibrary(route:String="library"){
        libraryRoute=route
        showAnalysisScreen()
        if(webPageLoaded)deliverLibrary()
    }
    private fun deliverLibrary() {
        val route=libraryRoute ?: return
        libraryRoute=null
        webView.evaluateJavascript("window.InstinctaZero.openShelf("+JSONObject.quote(route)+")",null)
        if(route=="training")setAnalysisActive(true)
        openingFile?.let { nativeBridge.document(JSONObject().put("action","import"),it) }
        openingFile=null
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

    private fun showFreshBoard() {
        pendingFresh=true
        showAnalysisScreen()
        if(webPageLoaded)openFreshBoard()
    }

    private fun openFreshBoard() {
        pendingFresh=false
        webView.evaluateJavascript("window.InstinctaZero.freshBoard();void 0;",null)
        setAnalysisActive(true)
    }

    private fun showAnalysisScreen() {
        if(navigation.screen==ShellScreen.GAMES){
            listIndex=gameList?.firstVisiblePosition ?: 0
            listTop=gameList?.getChildAt(0)?.top ?: 0
        }
        cancelPairingIfActive("left profile")
        navigation.showAnalysis()
        archiveLoading = false
        boardGeneration++
        if(!pendingBoardEditor) revealAnalysis()
        webView.visibility = if(privacyRefreshPending) View.INVISIBLE else View.VISIBLE
        if (webPageLoaded && libraryRoute!="training" && pendingArchivedGame == null && !pendingBoardEditor && !pendingFresh && !pendingRepertoires) setAnalysisActive(true)
    }

    private fun showRepertoires(id: String? = null) {
        pendingRepertoireId = id
        pendingRepertoires = true
        showAnalysisScreen()
        if (webPageLoaded) openRepertoirePage()
    }

    private fun revealAnalysis(editor:Boolean=false) {
        if(displayedScreen!=ShellScreen.ANALYSIS)webView.arrive(back=false,opaque=editor)
        displayedScreen=ShellScreen.ANALYSIS
        nativeLayer.visibility = View.GONE
    }

    private fun showBoardEditor() {
        nativeBridge.cancelAll("opened board editor")
        pendingBoardEditor=true;showAnalysisScreen()
        if(webPageLoaded)openBoardEditorPage()
    }
    private fun openBoardEditorPage() {
        pendingBoardEditor=false
        val generation = boardGeneration
        // Keep Home covering the warm board until the editor is ready to draw.
        webView.evaluateJavascript("window.InstinctaZero.openBoardEditor();void 0;") {
            if (isDestroyed || generation != boardGeneration) return@evaluateJavascript
            webView.postVisualStateCallback(generation, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (!isDestroyed && requestId == boardGeneration && navigation.screen == ShellScreen.ANALYSIS) revealAnalysis(editor=true)
                }
            })
        }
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
        navigation.showRepertoires(); setAnalysisActive(false)
        nativeBridge.cancelAll("opened repertoires"); nativeLayer.visibility=View.VISIBLE
        renderNativeScreen()
        nativeBridge.manageRepertoires(JSONObject().put("action","catalog")) { data ->
            repertoireLibrary.catalog=data
            if(data.optString("event")=="error") repertoireLibrary.error=data.optString("message")
            if(navigation.screen==ShellScreen.REPERTOIRES)renderNativeScreen()
        }
    }
    internal fun showRepertoireBackups() {
        directBookForm=true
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
        // Keep the cached list in place while the new first page is in flight.
        if (archiveGames.isEmpty()) renderNativeScreen()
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
        val first=gameList?.firstVisiblePosition ?: 0
        val top=gameList?.getChildAt(0)?.top ?: 0
        val anchor=archiveGames.getOrNull(first)?.optString("id")
        payload?.let { applyArchivePayload(it, append) }
        if (navigation.screen == ShellScreen.GAMES) {
            if (append) archiveAdapter?.notifyDataSetChanged() else {
                renderNativeScreen()
                if(first>0)archiveGames.indexOfFirst { it.optString("id")==anchor }.takeIf { it>=0 }
                    ?.let { gameList?.setSelectionFromTop(it,top) }
            }
        }
    }

    private fun applyArchivePayload(payload: JSONObject, append: Boolean = false) {
        archiveCacheLoaded = true
        val incoming = payload.optJSONArray("games") ?: JSONArray()
        // A foreground refresh may overlap several pages the user has scrolled through.
        val overlap = if(!append && archiveGames.size>ARCHIVE_PAGE_SIZE && payload.optString("account")==archiveAccount)
            archiveGames.indexOfFirst { it.optString("id")==incoming.optJSONObject(incoming.length()-1)?.optString("id") } else -1
        val tail=if(overlap>=0)archiveGames.drop(overlap+1) else emptyList()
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
        val previousCursor=archiveCursor
        archiveCursor = archiveCursorFrom(
            if (payload.isNull("next_cursor")) null else payload.optString("next_cursor"),
        )
        if (!append) archiveFirstPageCursor = archiveCursor
        if(tail.isNotEmpty()){
            archiveGames.addAll(tail.filter { existingIds.add(it.optString("id")) })
            archiveCursor=previousCursor
        }
    }

    private fun releaseExtraArchiveRows() {
        if (navigation.screen != ShellScreen.GAMES || archiveGames.size <= ARCHIVE_PAGE_SIZE) return
        archiveGames.subList(ARCHIVE_PAGE_SIZE, archiveGames.size).clear()
        archiveCursor = archiveFirstPageCursor
        archiveAdapter = null
    }

    internal fun onArchivedGame(payload: JSONObject?, error: String?) {
        if(navigation.screen!=ShellScreen.GAMES)return
        archiveMessage = error
        if (payload != null) {
            if(payload.has("savedBoard")){
                pendingArchivedGame=payload
                showAnalysisScreen()
                deliverPendingArchivedGame()
                return
            }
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
        if(navigation.screen==ShellScreen.REPERTOIRES && directBookForm && !repertoireLibrary.busy &&
            repertoireLibrary.restoreVersion.isEmpty()) {
            directBookForm=false
            repertoireLibrary.editing=false
            repertoireLibrary.backupsOpen=false
            navigation.pop()
            resumeBelowNative()
            return
        }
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
                resumeBelowNative()
            }
            ShellBackAction.EXIT -> finish()
            ShellBackAction.REQUEST_ANALYSIS_BACK -> webView.evaluateJavascript(
                "window.InstinctaZero&&window.InstinctaZero.handleAndroidBack?window.InstinctaZero.handleAndroidBack():false",
            ) { result -> if (result == "false" || !webPageLoaded) leaveBoard() }
        }
    }

    private fun renderNativeScreen(back:Boolean=false) {
        rememberPrivateAccounts(JSONObject(nativeBridge.getConnectionState()))
        if (navigation.screen != ShellScreen.GAMES) archiveAdapter = null
        // Keep the transition on a stable host. Archive and pairing callbacks
        // rebuild content, but aren't navigation and mustn't replay or cut it off.
        val changed=displayedScreen!=null && displayedScreen!=navigation.screen
        displayedScreen=navigation.screen
        nativePage.removeAllViews()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SHELL_BACKGROUND)
        }
        page.addView(nativeHeader())
        when (navigation.screen) {
            ShellScreen.PROFILE -> page.addView(profileContent(), weighted())
            ShellScreen.GAMES -> page.addView(gamesContent(), weighted())
            ShellScreen.REPERTOIRES -> page.addView(RepertoireLibraryView.build(this,repertoireLibrary,{
                if(directBookForm && !repertoireLibrary.editing && !repertoireLibrary.backupsOpen)handleShellBack()
                else renderNativeScreen()
            },{ request ->
                repertoireLibrary.busy=true; repertoireLibrary.error=""; renderNativeScreen()
                nativeBridge.manageRepertoires(request.put("action","save_repertoire")) { data ->
                    repertoireLibrary.busy=false
                    if(data.optString("event")=="error") repertoireLibrary.error=data.optString("message")
                    else {
                        repertoireLibrary.catalog=data
                        repertoireLibrary.editing=false
                        if(directBookForm && navigation.screen==ShellScreen.REPERTOIRES)handleShellBack()
                    }
                    if(navigation.screen==ShellScreen.REPERTOIRES)renderNativeScreen()
                }
            },::showRepertoires,privacy,nativeBridge::repertoireBackupAction),weighted())
            else -> page.addView(homeContent(), weighted())
        }
        nativePage.addView(page, matchFrame())
        if(changed)nativePage.arrive(back || navigation.screen==ShellScreen.HOME)
        val drawer=nativeLayer.getChildAt(1)
        if(navigation.drawerOpen){
            if(drawer==null)nativeLayer.addView(drawerOverlay(),matchFrame())
        }else if(drawer!=null){
            nativeLayer.removeView(drawer)
            if(!changed && android.animation.ValueAnimator.areAnimatorsEnabled()){
                // The outgoing scrim cannot swallow taps on the newly exposed page.
                nativeLayer.overlay.add(drawer)
                drawer.animate().alpha(0f).translationX(-32.dp.toFloat()).setDuration(150)
                    .setInterpolator(android.view.animation.AccelerateInterpolator())
                    .withEndAction { nativeLayer.overlay.remove(drawer) }.start()
            }
        }
    }

    private val ui by lazy { WorkspaceMenu(this) }
    private var moveDialog: android.app.Dialog? = null

    internal fun showVariationMenu(serial: Int, san: String, canPromote: Boolean) {
        if (isFinishing || isDestroyed || navigation.screen != ShellScreen.ANALYSIS) return
        moveDialog?.dismiss()
        moveDialog = variationMenu(this, ui, san.take(16), canPromote) { action ->
            if (!isDestroyed && !isFinishing && navigation.screen == ShellScreen.ANALYSIS) {
                webView.evaluateJavascript("window.InstinctaZero?.variationAction($serial,'$action')", null)
            }
        }
    }

    private fun nativeHeader(): View {
        val home = navigation.screen == ShellScreen.HOME
        val title = when (navigation.screen) {
            ShellScreen.GAMES -> privacy.account(archiveAccount).ifBlank { "Games" }
            ShellScreen.REPERTOIRES -> "Repertoires"
            ShellScreen.PROFILE -> "Account / PC"
            else -> "InstinctaZero"
        }
        return ui.header(title, home, navigate = {
            when {
                home -> { navigation.openDrawer(); renderNativeScreen() }
                else -> handleShellBack()
            }
        }, gamesBoard = if (navigation.screen == ShellScreen.GAMES) ::showFreshBoard else null)
    }

    private fun openGames() {
        if (nativeBridge.isPaired()) showGamesScreen() else showProfileScreen()
    }

    private fun homeContent(): View {
        val preview = GameThumbnailView(this, "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", "white")
        return ui.home(nativeBridge.isPaired(), connectionSummary(), ::showFreshBoard,
            ::openGames, { showLibrary("books") }, {showLibrary()}, ::showProfileScreen,
            ::showBoardEditor, preview, {showLibrary("training")}) { showLibrary("history") }
    }

    private fun drawerOverlay() = FrameLayout(this).apply {
        addView(View(this@MainActivity).apply {
            setBackgroundColor(0x99000000.toInt())
            if(android.animation.ValueAnimator.areAnimatorsEnabled()){
                alpha=0f
                animate().alpha(1f).setInterpolator(settle).setDuration(200).start()
            }
            setOnClickListener { navigation.closeDrawer(); renderNativeScreen() }
        }, matchFrame())
        val content = ui.column().apply {
            setPadding(12.dp, 24.dp, 12.dp, 12.dp)
            addView(ui.title("InstinctaZero", 19f).apply { setPadding(14.dp, 8.dp, 0, 20.dp) })
            addView(ui.group(ui.row("\uf015", "Home", action = ::showHomeScreen),
                ui.row("\uf201", "Analysis board", action = ::showFreshBoard),
                ui.row("\uf044", "Board editor", action = ::showBoardEditor),
                ui.row("\uf009", "Games", action = ::openGames)))
            addView(ui.group(ui.row("\uf15c", "PGN files") { showLibrary() },
                ui.row("\uf1da", "History") { showLibrary("history") },
                ui.row("\uf02d", "Repertoire library") { showLibrary("books") },
                ui.row("\uf279", "Repertoire board") { showRepertoires() }))
            addView(ui.group(ui.row("\uf108", "Account / PC", action = ::showProfileScreen)))
        }
        addView(ui.scroll(content).apply {
            background = ui.round(SHELL_BACKGROUND, 22).apply {
                val r = 22.dp.toFloat()
                cornerRadii = floatArrayOf(0f,0f,r,r,r,r,0f,0f)
            }
            clipToOutline = true
            if(android.animation.ValueAnimator.areAnimatorsEnabled()){
                translationX=-54.dp.toFloat()
                alpha=0f
                animate().translationX(0f).alpha(1f).setInterpolator(settle).setDuration(245).start()
            }
        }, FrameLayout.LayoutParams(292.dp, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
    }

    private fun gamesContent(): View {
        if (!nativeBridge.isPaired()) return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18.dp, 24.dp, 18.dp, 18.dp)
            addView(nativeText("Connect your Lichess account", 22f, Color.WHITE, true))
            addView(nativeText("Pair this phone with the InstinctaZero PC account first.", 15f, TEXT_MUTED).apply {
                setPadding(0, 8.dp, 0, 18.dp)
            })
            addView(ui.button("Open Account / PC") { showProfileScreen() })
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SHELL_BACKGROUND)
        }
        page.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dp, 0, 4.dp, 0)
            addView(TextView(this@MainActivity).apply {
                text = (if(archiveTotal<0 && archiveCursor!=null)"▾  Recent games" else "▾  ${archiveTotal.coerceAtLeast(archiveGames.size)} games") +
                    if (archiveSyncing) "  ·  syncing…" else ""
                setTextColor(0xffb8b8b8.toInt())
                textSize = 13f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, 46.dp, 1f))
            addView(ui.iconButton(if (archiveLoading) "\uf110" else "\uf021", "Refresh completed games", ::refreshArchive).apply {
                isEnabled = !archiveLoading
                textSize = 17f
            }, LinearLayout.LayoutParams(48.dp, 46.dp))
        })
        archiveMessage?.let { message ->
            page.addView(nativeText(privacy.message(message,"Unable to load games. Try refreshing or check the PC connection."), 13f, ERROR_TEXT).apply { setPadding(10.dp, 0, 10.dp, 6.dp) })
        }

        val list = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            dividerHeight = 5.dp
            setPadding(6.dp, 0, 6.dp, 8.dp)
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
        gameList=list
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
        private val thumbnail = GameThumbnailView(context, "", "white")
        private val perfIcon = nativeText("", 21f, 0xffbdbdbd.toInt()).apply {
            typeface = iconTypeface
            gravity = Gravity.CENTER
        }
        private val titleView = nativeText("", 15f, 0xffcccccc.toInt())
        private val dateView = nativeText("", 12f, TEXT_MUTED)
        private val matchupView = nativeText("", 14f, 0xffdddddd.toInt(), true).apply {
            gravity = Gravity.CENTER
        }
        private val ratingsView = nativeText("", 11f, TEXT_MUTED).apply {
            gravity = Gravity.CENTER
        }
        private val resultView = nativeText("", 12f, GAME_DRAW).apply { maxLines = 2 }
        private val analysisView = nativeText("", 12f, TEXT_MUTED).apply { maxLines = 2 }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dp, 8.dp, 8.dp, 8.dp)
            minimumHeight = 136.dp
            thumbnail.background = ui.round(ui.surface, 6)
            thumbnail.clipToOutline = true
            addView(thumbnail, LayoutParams(116.dp, 116.dp).apply { marginEnd = 10.dp })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(perfIcon, LayoutParams(30.dp, 30.dp).apply { marginEnd = 3.dp })
                    addView(titleView, LayoutParams(0, 30.dp, 1f))
                })
                addView(dateView.apply { setPadding(33.dp, 0, 0, 7.dp) })
                addView(matchupView)
                addView(ratingsView)
                addView(resultView.apply { setPadding(0, 7.dp, 0, 0) })
                addView(analysisView.apply { setPadding(0, 4.dp, 0, 0) })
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
            matchupView.text = "${privacy.player(white,archiveAccount)}  ⚔  ${privacy.player(black,archiveAccount)}"
            fun rating(side:String,player:String)=if(privacy.linked(player,archiveAccount))"—"
                else playerRating(game.optJSONObject(side)).takeIf { it>0 }?.toString() ?: "—"
            ratingsView.text = rating("white",white)+"    ⚔    "+rating("black",black)
            val result = gameResultPresentation(game, white, black)
            resultView.text = result.text
            resultView.setTextColor(result.color)
            analysisView.visibility = if (game.optBoolean("analyzable")) View.GONE else View.VISIBLE
            analysisView.text = privacy.message(game.optString("analysis_block_reason").ifBlank { "Analysis unavailable" },
                "Analysis unavailable for this game")
            background = ui.feedback(if (lastViewedGame==game.optString("id")) 0xff514a37.toInt() else if (position % 2 == 0) 0xff34332f.toInt() else 0xff31312f.toInt(), 14)
            isClickable = game.optBoolean("analyzable")
            isFocusable = isClickable
            alpha = if (isClickable) 1f else .68f
            setOnClickListener(if (isClickable) View.OnClickListener {
                lastViewedGame = game.optString("id")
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
        if (!paired && navigation.keypadOpen) return pairingKeypad()
        return ui.scroll(ui.column().apply {
            setPadding(16.dp, 8.dp, 16.dp, 16.dp)
            addView(privacyControl())
            connectionMessage?.let {
                addView(ui.text(privacy.message(it, "Check the PC connection and try again."), 14f).apply {
                    setTextColor(ERROR_TEXT)
                    setPadding(4.dp, 6.dp, 4.dp, 8.dp)
                })
            }
            if (!paired) {
                addView(ui.section("Connect your analysis PC"))
                addView(ui.text("Generate a pairing code on the PC signed in to your Lichess account.", 14f, true)
                    .apply { setPadding(6.dp, 0, 6.dp, 16.dp) })
                addView(ui.row("\uf108", "Connect PC") {
                    connectionMessage = null
                    navigation.openKeypad()
                    renderNativeScreen()
                })
                return@apply
            }

            addView(ui.section("Analysis PC connected"))
            addView(ui.text(connectionSummary() + "  ·  Leela " + nativeBridge.engineBackendLabel(), 14f, true)
                .apply { setPadding(6.dp, 0, 6.dp, 12.dp) })
            bookLoginResult?.let { result ->
                addView(ui.text(result.label, 14f, true).apply { setPadding(6.dp, 0, 6.dp, 8.dp) })
            }
            val connected = nativeBridge.phoneConnected()
            addView(ui.row(if (connected) "\uf127" else "\uf0c1",
                if (connected) "Disconnect direct opening book" else "Connect opening book",
                if (!connected && privacy.enabled) "Opens your real Lichess account" else null) {
                bookLoginResult = null
                if (connected) {
                    nativeBridge.forgetLichess()
                    renderNativeScreen()
                } else runCatching { openBookBrowser(nativeBridge.lichessSignIn()) }.onFailure {
                    connectionMessage = "Select an account and open a browser to connect the book."
                    renderNativeScreen()
                }
            })
            addView(ui.section("Lichess account"))
            val accounts = state.optJSONArray("availableAccounts") ?: JSONArray()
            val choices = mutableListOf<View>()
            for (index in 0 until accounts.length()) {
                val username = accounts.optJSONObject(index)?.optString("username").orEmpty()
                if (username.isBlank()) continue
                val selected = username.equals(state.optString("accountUsername"), ignoreCase = true)
                val label = if (privacy.enabled) "Account " + (index + 1) else username
                choices += ui.button(label, selected) {
                    if (selected) return@button
                    connectionMessage = "Switching to $username…"
                    renderNativeScreen()
                    if (nativeBridge.selectAccount(username) == null) {
                        connectionMessage = "That account is no longer available on the PC."
                        renderNativeScreen()
                    }
                }.apply {
                    text = if (selected) "✓  $label" else label
                    minimumHeight = 48.dp
                    isSelected = selected
                    isEnabled = !selected
                }
            }
            if (choices.isNotEmpty()) addView(ui.group(*choices.toTypedArray()))
            else addView(ui.text(privacy.account(state.optString("accountUsername"))))
            addView(ui.text("To add an account, sign in on the PC in another browser profile, then refresh.", 13f, true)
                .apply { setPadding(6.dp, 0, 6.dp, 14.dp) })
            addView(ui.strip().apply {
                addView(ui.button("Refresh accounts") {
                    connectionMessage = "Refreshing accounts…"
                    renderNativeScreen()
                    nativeBridge.refreshSession()
                }, LinearLayout.LayoutParams(0, 52.dp, 1f).apply { marginEnd = 8.dp })
                addView(ui.button("Disconnect PC") {
                    connectionMessage = null
                    nativeBridge.disconnectLocalFirst()
                }, LinearLayout.LayoutParams(0, 52.dp, 1f))
            })
        })
    }

    private fun pairingKeypad(): View {
        val slots = List(PairingCodeBuffer.REQUIRED_LENGTH) {
            ui.title("", 20f).apply {
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
            }
        }
        val pair = ui.button(if (pairingCode.busy) "Pairing…" else "Pair", true) {
            if (!pairingCode.beginPair()) return@button
            connectionMessage = null
            renderNativeScreen()
            nativeBridge.pairFromNative(pairingCode.value, nativeDeviceName())
        }
        fun refresh() {
            val value = pairingCode.value
            slots.forEachIndexed { index, slot ->
                slot.text = value.getOrNull(index)?.toString() ?: "·"
                slot.background = ui.round(if (index == value.length) ui.highlight else ui.surface, 9)
            }
            pair.isEnabled = pairingCode.complete && !pairingCode.busy
            pair.alpha = if (pair.isEnabled) 1f else .52f
        }
        refresh()
        fun keySize() = LinearLayout.LayoutParams(0, 44.dp, 1f).apply { setMargins(2.dp, 2.dp, 2.dp, 2.dp) }
        return ui.scroll(ui.column().apply {
            setPadding(10.dp, 4.dp, 10.dp, 2.dp)
            addView(ui.title("Connect analysis PC", 20f))
            val message = connectionMessage?.let { privacy.message(it, "Check the code and PC connection.") }
            addView(ui.text(message ?: "Enter the 8-character code", 14f, true).apply {
                if (message != null && !pairingCode.busy) setTextColor(ERROR_TEXT)
                setPadding(0, 4.dp, 0, 10.dp)
            })
            addView(ui.strip().apply {
                slots.forEach { addView(it, keySize()) }
                setPadding(0, 0, 0, 6.dp)
            })
            val cols = ShellLayoutMetrics.KEYPAD_COLUMNS
            PairingCodeBuffer.ALPHABET.chunked(cols).forEach { chars ->
                addView(ui.strip().apply {
                    for (ch in chars) addView(ui.button(ch.toString()) {
                        if (pairingCode.append(ch)) refresh()
                    }.apply { isEnabled = !pairingCode.busy }, keySize())
                    repeat(cols - chars.length) { addView(View(this@MainActivity), keySize()) }
                })
            }
            addView(ui.strip().apply {
                setPadding(0, 6.dp, 0, 0)
                addView(ui.button("⌫") { if (pairingCode.erase()) refresh() }.apply {
                    contentDescription = "Erase character"
                    isEnabled = !pairingCode.busy
                }, keySize())
                addView(ui.button("Clear") { if (pairingCode.clear()) refresh() }.apply {
                    isEnabled = !pairingCode.busy
                }, keySize())
                addView(pair, keySize().apply { weight = 1.35f })
            })
        })
    }

    private fun connectionSummary(): String = JSONObject(nativeBridge.getConnectionState()).let { state ->
        if (state.optBoolean("paired")) "Paired as ${privacy.text(state.optString("deviceName").ifBlank { "InstinctaZero Android" })}"
        else "Not paired"
    }

    private fun rememberPrivateAccounts(state: JSONObject) {
        val accounts=state.optJSONArray("availableAccounts") ?: JSONArray()
        privacy.remember(state.optString("accountUsername"),archiveAccount,
            *(0 until accounts.length()).map { accounts.optJSONObject(it)?.optString("username").orEmpty() }.toTypedArray())
    }
    private fun privacyControl() = PrivacyModeView.build(this,privacy, navigation.screen == ShellScreen.PROFILE) { enabled ->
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
                updateBluetoothOutput()
                renderedPrivacy = ""
                refreshPrivacyDisplay()
                setAnalysisActive(navigation.screen == ShellScreen.ANALYSIS && libraryRoute!="training" && pendingArchivedGame == null && !pendingBoardEditor && !pendingFresh && !pendingRepertoires)
                deliverPendingArchivedGame()
                deliverLibrary()
                if (pendingFresh) openFreshBoard()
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
        private val SHELL_BACKGROUND = 0xff2b2b2b.toInt()
        private val TEXT_MUTED = 0xffaaaaaa.toInt()
        private val ERROR_TEXT = 0xffff9e80.toInt()
        private val GAME_WIN = 0xffa4c880.toInt()
        private val GAME_LOSS = 0xffed9188.toInt()
        private val GAME_DRAW = 0xffa5a5a5.toInt()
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
            "/api/mobile/v1/training/history",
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
    private val trainer by lazy { OpeningTrainer(repertoireStore,activity.filesDir) }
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

    @JavascriptInterface fun variationMenu(serial: Int, san: String, canPromote: Boolean) {
        activity.runOnUiThread { activity.showVariationMenu(serial, san, canPromote) }
    }

    @JavascriptInterface fun getRepertoireSettings(): String = repertoireStore.settings()
    @JavascriptInterface fun saveRepertoireSettings(raw: String):Boolean = runCatching { repertoireStore.saveSettings(raw);repertoireBackups.edited() }.isSuccess
    @JavascriptInterface fun cancelRepertoireLookup() { repertoireReads.cancel() }
    @JavascriptInterface fun newBook() { activity.runOnUiThread {activity.newBook()} }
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
    private val trainingCall=java.util.concurrent.atomic.AtomicReference<Call?>()
    private val fetchingReviews=java.util.concurrent.atomic.AtomicBoolean()
    private var lastReviewCheck=0L
    // Called on the repertoire worker. Only network and SAN decoding run off it.
    private fun checkGameReviews(force:Boolean=false) {
        val account=owner
        val now=android.os.SystemClock.elapsedRealtime()
        if(bridgeClosed || !isPaired() || account.isBlank() || !force && lastReviewCheck!=0L && now-lastReviewCheck<30000L)return
        val window=trainer.window(account) ?: return
        if(!fetchingReviews.compareAndSet(false,true))return
        val id=newRequestId()
        val pending=PendingCall()
        calls[id]=pending
        executor.execute {
            try {
                val batch=phone.openings(account,window.since){directRead(pending,it)}
                if(!bridgeClosed && !pending.isCanceled())repertoireExecutor.execute {
                    if(!bridgeClosed && !pending.isCanceled() && account==owner)runCatching {
                        val changed=trainer.ingest(window,batch)
                        lastReviewCheck=if(batch.next==null)now else 0L
                        if(changed)emit("onOpeningGames",null,"{}")
                    }
                }
            } catch(_:Exception) {
                // Optional offline operation. Never advance the checkpoint on failure.
            } finally {calls.remove(id,pending);fetchingReviews.set(false)}
        }
    }

    private fun initializeReviews(id:String,q:JSONObject) {
        val account=owner
        require(account.isNotBlank())
        val seed=trainer.prepareSeed(q)
        val payload=seed.request(account)
        val call=requireNotNull(authorizedPost("training/history",payload))
        check(trainingCall.compareAndSet(null,call))
        executor.execute {
            val history=runCatching {
                call.execute().use { response ->
                    check(response.isSuccessful)
                    JSONObject(response.body.boundedString(16*1024*1024))
                }
            }
            if(!bridgeClosed)repertoireExecutor.execute applyHistory@{
                if(!trainingCall.compareAndSet(call,null))return@applyHistory
                val result=runCatching {
                    check(!bridgeClosed && account==owner && !call.isCanceled())
                    trainer.initialize(seed,history.getOrThrow()).toString()
                }.getOrElse { errorPayload("Could not initialize reviews. Check the paired PC.") }
                emit("onNativeRepertoire",id,result)
            }
        }
    }

    @JavascriptInterface fun requestRepertoire(requestJson: String): String = newRequestId().also { id ->
        val lookup = requestJson.length <= 128 * 1024 && runCatching { JSONObject(requestJson).optString("action") in setOf("lookup","routes") }.getOrDefault(false)
        val read = if (lookup) repertoireReads.begin() else null
        repertoireExecutor.execute {
            try {
                read?.throwIfCanceled()
                require(requestJson.length <= 128 * 1024)
                val request = JSONObject(requestJson)
                val result = when (request.optString("action")) {
                    "catalog" -> repertoireStore.catalog().put("muted",trainer.muted())
                    "training_initialize" -> {initializeReviews(id,request);return@execute}
                    "training_close" -> {trainingCall.getAndSet(null)?.cancel();trainer.handle(request)}
                    "training_mute","training_refresh","training_catalog","training_options","training_start","training_stats","training_activity","training_next","training_grade","training_stop" -> trainer.handle(request)
                    "edit" -> { repertoireStore.edit(request); repertoireBackups.edited();JSONObject().put("saved", true).put("undo", repertoireStore.undoInfo() ?: JSONObject.NULL) }
                    "undo" -> { repertoireStore.undo(request.getString("token")); repertoireBackups.edited();JSONObject().put("saved", true).put("undo", JSONObject.NULL) }
                    "routes" -> repertoireStore.routes(request,read)
                    "lookup" -> {
                        emit("onNativeRepertoireMarker",id,repertoireStore.markers(request,read).toString()) { read!=null && repertoireReads.isCurrent(read) }
                        repertoireStore.lookup(request,read)
                    }
                    else -> throw IllegalArgumentException("Unknown repertoire action")
                }
                read?.throwIfCanceled()
                emit("onNativeRepertoire", id, result.toString()) { read==null || repertoireReads.isCurrent(read) }
                if(request.optString("action") in setOf("training_catalog","training_options"))runCatching { checkGameReviews() }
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
            .putBoolean("moveSounds", requested.optBoolean("moveSounds", uiPreferences.getBoolean("moveSounds", true)))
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
    private val shelf by lazy { StudyShelf(studyDatabase,repertoireStore,activity.cacheDir) }
    private val libraryIO=Executors.newSingleThreadExecutor()

    @JavascriptInterface fun workspaceRevision(slot:String):Long =
        if(StudyDatabase.validSlot(slot))studyDatabase.revision(false,slot) else -1

    @JavascriptInterface fun libraryRequest(raw:String):String=newRequestId().also { id ->
        val q=JSONObject(raw)
        when(q.getString("action")){
            "share","copy" -> libraryIO.execute {
                val dir=java.io.File(activity.cacheDir,"shared-pgn")
                try {
                    dir.mkdirs()
                    dir.listFiles()?.filter { it.lastModified()<System.currentTimeMillis()-86_400_000 }?.forEach { it.delete() }
                    val file=java.io.File.createTempFile("Analysis-", ".pgn",dir)
                    file.bufferedWriter().use { shelf.export(q,it) }
                    val copy=q.getString("action")=="copy"
                    if(copy && file.length()>200_000){
                        file.delete()
                        emit("onLibrary",id,errorPayload("Too large for the clipboard. Use Share PGN."))
                        return@execute
                    }
                    val text=if(copy)file.readText().also { file.delete() } else null
                    activity.runOnUiThread {
                        try {
                            if(text!=null){
                                val manager=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                manager.setPrimaryClip(ClipData.newPlainText("PGN",text))
                            }else{
                                val label=q.optString("name","Analysis").removeSuffix(".pgn").replace('/','-').take(100)
                                val uri=androidx.core.content.FileProvider.getUriForFile(activity,activity.packageName+".pgn",file,"$label.pgn")
                                val send=Intent(Intent.ACTION_SEND).apply {
                                    type="application/x-chess-pgn"
                                    putExtra(Intent.EXTRA_STREAM,uri)
                                    clipData=ClipData.newRawUri("PGN",uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                activity.startActivity(Intent.createChooser(send,"Share PGN"))
                            }
                            emit("onLibrary",id,"{}")
                        } catch(_:Exception){emit("onLibrary",id,errorPayload("Cannot share this PGN."))}
                    }
                } catch(_:Exception){emit("onLibrary",id,errorPayload("Could not prepare PGN."))}
            }
            "import","export" -> activity.runOnUiThread {activity.pickDocument(q.put("request",id))}
            "explorer" -> {
                val pending=PendingCall()
                calls[id]=pending
                executor.execute {
                    val result=try {
                        val key="explorer:"+q.getString("source")+":"+q.getString("id")
                        val saved=JSONObject(studyDatabase.current(requested=key))
                        if(saved.has("v"))saved.toString()
                        else phone.explorerGame(q.getString("source"),q.getString("id")) { directRead(pending,it) }
                            .state(key).put("fresh",true).toString()
                    } catch(_:Exception){errorPayload("Could not open this completed game. Check your connection.")}
                    calls.remove(id,pending)
                    emit("onLibrary",id,result)
                }
            }
            else -> libraryIO.execute {
                val response=try {
                    val result=if(q.optString("action")=="paste"){
                        val (kind,text)=requireNotNull(chessClip())
                        require(kind==q.getString("kind"))
                        if(kind=="fen")JSONObject().put("fen",text) else shelf.importFile("Clipboard.pgn",text.reader())
                    } else shelf.run(q)
                    if(q.optString("action") in listOf("link","rename"))repertoireBackups.edited()
                    result.toString()
                } catch(e:Exception) {
                    errorPayload(if(q.optString("action")=="link")"Use a common start position and a smaller PGN within the 4 MiB edit limit." else "This item could not be opened.")
                }
                emit("onLibrary",id,response)
            }
        }
    }

    internal fun document(q:JSONObject,uri:Uri?) {
        libraryIO.execute {
            val result=try {
                val resolver=activity.contentResolver
                when {
                    uri==null -> JSONObject().put("cancel",true)
                    uri.scheme!="content" -> error("Invalid document")
                    q.getString("action")=="export" -> {
                        requireNotNull(resolver.openOutputStream(uri,"wt")).bufferedWriter().use { shelf.export(q,it) }
                        JSONObject().put("exported",true)
                    }
                    else -> {
                        val name=resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                            if(it.moveToFirst())it.getString(0) else null
                        } ?: "Course.pgn"
                        requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { shelf.importFile(name,it) }
                    }
                }.toString()
            } catch(_:Exception){errorPayload("PGN could not be read or written. Check the file and storage.")}
            emit("onLibrary",q.optString("request"),result)
        }
    }

    @JavascriptInterface fun getSourceStudyState(): String = runCatching {studyDatabase.current(source=true)}.getOrDefault("{\"load_error\":true}")
    @JavascriptInterface fun saveStudyDelta(raw: String): String = studyDatabase.save(raw)
    @JavascriptInterface fun getStudyRevision(edited: Boolean): Long = studyDatabase.revision(edited)
    @JavascriptInterface fun getEditorDraft(): String = studyWorkspaces.draft()
    @JavascriptInterface fun saveEditorDraft(raw: String?): Boolean = studyWorkspaces.saveDraft(raw)
    private fun chessClip()=runCatching {
        val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.primaryClip?.takeIf { it.itemCount>0 }?.getItemAt(0)?.text?.let { StudyShelf.clipboard(it.toString()) }
    }.getOrNull()
    @JavascriptInterface fun clipboardChess():String=chessClip()?.first.orEmpty()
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
    fun goHome() {
        activity.runOnUiThread { activity.showHomeScreen() }
    }

    @JavascriptInterface
    fun leaveAnalysis() {
        activity.runOnUiThread { activity.leaveBoard() }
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
        bridgeClosed=true;backupCall.getAndSet(null)?.cancel();trainingCall.getAndSet(null)?.cancel()
        cancelAll("destroyed")
        repertoireBackups.close()
        downloadHttp.dispatcher.cancelAll()
        executor.shutdownNow()
        // Accepted edits are not obsolete navigation reads. Let queued writes reach
        // their durable transaction when the Activity is recreated or closed.
        repertoireExecutor.shutdown()
        libraryIO.shutdown()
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
            val newer=cachedArchive()?.optJSONArray("games")?.optJSONObject(0)?.optString("id")!=result.optJSONArray("games")?.optJSONObject(0)?.optString("id")
            check(archivePreferences.edit().putString("games_v1", result.toString()).commit())
            if(!bridgeClosed)repertoireExecutor.execute { if(account==owner)runCatching { checkGameReviews(newer) } }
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
            val saved=JSONObject(studyDatabase.current(requested="game:$gameId"))
            val payload = if(saved.has("v"))JSONObject().put("savedBoard",saved)
                else try { phone.detail(owner,gameId){directRead(pending,it)} } catch(e:Exception) {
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
            require(move.matches(StudyDatabase.uciPattern)) { "Invalid move history." }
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
        .put("moveSounds", uiPreferences.getBoolean("moveSounds", true))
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
