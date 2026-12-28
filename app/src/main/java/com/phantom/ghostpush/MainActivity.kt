package com.phantom.ghostpush

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.phantom.ghostpush.bridge.AppSheetBridge
import com.phantom.ghostpush.bridge.BridgeStatus
import com.phantom.ghostpush.bridge.NativeMessageDelegateImpl
import com.phantom.ghostpush.bridge.PushForegroundService
import com.phantom.ghostpush.data.DraftState
import com.phantom.ghostpush.data.FailureKind
import com.phantom.ghostpush.data.PushHistoryStore
import com.phantom.ghostpush.data.PushQueueStore
import com.phantom.ghostpush.data.PushRecord
import com.phantom.ghostpush.data.PushRetryPolicy
import com.phantom.ghostpush.data.QueueStatus
import com.phantom.ghostpush.data.QueuedPushJob
import com.phantom.ghostpush.data.SessionStateStore
import com.phantom.ghostpush.data.SheetCacheRepository
import com.phantom.ghostpush.parser.ClipboardReportParser
import com.phantom.ghostpush.parser.ParsedStoreReport
import com.phantom.ghostpush.parser.PayloadBuilder
import com.phantom.ghostpush.update.AppRelease
import com.phantom.ghostpush.update.AppUpdater
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val APPSHEET_URL =
            "https://www.appsheet.com/start/139cf409-0465-4955-8469-6c883b62f06a"
        private const val EXT_URI = "resource://android/assets/ghostpush-ext/"
        private const val EXT_ID = "ghostpush@phantom.local"
        private var sharedRuntime: GeckoRuntime? = null
        private var sharedBridge: AppSheetBridge? = null
    }

    private data class PendingDeepLink(
        val text: String?,
        val gps: String?,
        val date: String?,
        val account: String?,
        val branchCode: String?,
        val shopName: String?
    )

    private lateinit var cacheRepo: SheetCacheRepository
    private lateinit var historyStore: PushHistoryStore
    private lateinit var queueStore: PushQueueStore
    private lateinit var sessionStore: SessionStateStore
    private lateinit var bridge: AppSheetBridge
    private lateinit var geckoSession: GeckoSession
    private lateinit var geckoView: GeckoView
    private lateinit var webProgressBar: ProgressBar
    private lateinit var viewShutterFlash: View
    private lateinit var captureMotion: CaptureMotionController

    private lateinit var contentFrame: View
    private lateinit var viewStatusDot: View
    private lateinit var tvStatusBadge: TextView
    private lateinit var btnMoreMenu: ImageButton
    private lateinit var panelPush: View
    private lateinit var panelAppSheet: View
    private lateinit var viewHome: View
    private lateinit var viewPreview: View

    // Preview views
    private lateinit var tvStoreSubhead: TextView
    private lateinit var tvStoreTitle: TextView
    private lateinit var tvStoreMeta: TextView
    private lateinit var tvSummaryLine: TextView
    private lateinit var layoutWarning: View
    private lateinit var tvWarning: TextView
    private lateinit var tabFilter: TabLayout
    private lateinit var containerSkuList: LinearLayout
    private lateinit var btnSend: MaterialButton

    // Queue & History views
    private lateinit var sectionQueue: View
    private lateinit var tvQueueCount: TextView
    private lateinit var containerQueueList: LinearLayout
    private lateinit var tvHistoryCount: TextView
    private lateinit var containerHistoryList: LinearLayout

    // AppSheet toolbar inline sync
    private lateinit var layoutInlineSync: View
    private lateinit var viewInlineSyncDot: View
    private lateinit var tvInlineSync: TextView

    // Custom proportional bottom navigation views
    private lateinit var navPushTab: View
    private lateinit var navAppSheetTab: View
    private lateinit var ivNavPush: ImageView
    private lateinit var tvNavPush: TextView
    private lateinit var ivNavAppSheet: ImageView
    private lateinit var tvNavAppSheet: TextView

    // In-app Bottom Slide Sheet Alert (visible over ALL tabs, never covers Capture button)
    private lateinit var alertStack: LinearLayout
    private data class AlertEntry(
        val view: View,
        var remainingMs: Long,
        var deadlineMs: Long = 0L,
        var autoHideJob: Job? = null,
        var dismissing: Boolean = false
    )
    private val alertEntries = mutableListOf<AlertEntry>()
    private val expandedHistoryDates = mutableSetOf<String>()

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var bridgeStatus = BridgeStatus()
    private var statusHandler: ((BridgeStatus) -> Unit)? = null
    private var currentReport: ParsedStoreReport? = null
    private var currentGps: String = ""
    private var currentGpsSource: String = ""
    private var pendingDeepLink: PendingDeepLink? = null
    private var selectedFilterIdx: Int = 0 // 0=orders, 1=all, 2=available, 3=absent
    @Volatile
    private var queueWorkerRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        sessionStore = SessionStateStore(this)
        AppCompatDelegate.setDefaultNightMode(sessionStore.themeMode)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        cacheRepo = SheetCacheRepository(this).apply { loadFromDisk() }
        historyStore = PushHistoryStore(this)
        queueStore = PushQueueStore(this).apply { resetStuckSendingToPending() }

        bindViews()

        val handler: (BridgeStatus) -> Unit = { status ->
            if (status.syncToken.isNotEmpty()) sessionStore.savedSyncToken = status.syncToken
            if (status.appVersion.isNotEmpty()) sessionStore.savedAppVersion = status.appVersion
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                bridgeStatus = status
                updateStatusHeader()
                if (status.hasSchema && status.hasSyncToken) {
                    processQueueIfIdle()
                }
            }
        }
        statusHandler = handler
        bridge = sharedBridge?.also {
            it.setStatusListener(handler)
        } ?: AppSheetBridge(handler).also {
            sharedBridge = it
        }

        setupGeckoView()
        setupActions()
        registerNetworkMonitor()
        updateStatusHeader()
        renderQueue()
        renderHistory()
        lifecycleScope.launch {
            delay(1000L)
            bridge.pingStatus()
        }

        // Restore last active tab (unless opened via deep link)
        val isDeepLink = intent?.data?.scheme == "ghostpush"
        selectTab(isAppSheet = !isDeepLink && sessionStore.lastTabIsAppSheet)

        // Restore any unfinished draft after app close / force-stop
        if (!isDeepLink) {
            sessionStore.loadDraft()?.let { draft ->
                if (cacheRepo.skuNameCount > 0) {
                    parseAndRenderReport(
                        text = draft.rawText,
                        overrideGps = draft.gps.ifBlank { null },
                        overrideSource = draft.gpsSource.ifBlank { null },
                        dateOverride = draft.dateOverride,
                        accountOverride = draft.accountOverride,
                        branchOverride = draft.branchOverride,
                        shopOverride = draft.shopOverride,
                        saveToSession = false
                    )
                }
            }
        }

        if (cacheRepo.locationCount == 0 || cacheRepo.skuNameCount == 0) {
            refreshCache(silent = true)
        }
        checkForUpdates(silent = true)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        if (::captureMotion.isInitialized) captureMotion.dispose()
        alertEntries.forEach {
            it.autoHideJob?.cancel()
            it.view.animate().cancel()
        }
        alertEntries.clear()
        unregisterNetworkMonitor()
        sharedBridge?.clearStatusListener(statusHandler)
        statusHandler = null
        runCatching {
            if (::geckoView.isInitialized) geckoView.releaseSession()
            if (::geckoSession.isInitialized) geckoSession.close()
        }
        super.onDestroy()
    }

    private fun registerNetworkMonitor() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager = cm
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runOnUiThread {
                        if (queueStore.wakeWaitingRetries()) {
                            renderQueue()
                        }
                        if (bridgeStatus.hasSchema) {
                            processQueueIfIdle()
                        }
                    }
                }
            }
            networkCallback = cb
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {}
    }

    private fun unregisterNetworkMonitor() {
        try {
            val cb = networkCallback
            if (cb != null) connectivityManager?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {}
        networkCallback = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && pendingDeepLink != null) {
            val dl = pendingDeepLink
            pendingDeepLink = null
            if (dl != null) consumeDeepLink(dl)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "ghostpush" || uri.host != "push") return
        selectTab(isAppSheet = false)

        val lat = uri.getQueryParameter("lat")
        val lng = uri.getQueryParameter("lng")
        val gps = if (!lat.isNullOrBlank() && !lng.isNullOrBlank()) {
            PayloadBuilder.formatGps("$lat, $lng")
        } else {
            PayloadBuilder.formatGps(uri.getQueryParameter("location") ?: uri.getQueryParameter("gps"))
        }.ifEmpty { null }

        val dl = PendingDeepLink(
            text = uri.getQueryParameter("text")?.takeIf { it.isNotBlank() },
            gps = gps,
            date = uri.getQueryParameter("date")?.takeIf { it.isNotBlank() },
            account = uri.getQueryParameter("account")?.takeIf { it.isNotBlank() },
            branchCode = uri.getQueryParameter("branchCode")?.takeIf { it.isNotBlank() },
            shopName = uri.getQueryParameter("shopName")?.takeIf { it.isNotBlank() }
        )

        if (dl.text != null) {
            consumeDeepLink(dl)
        } else {
            pendingDeepLink = dl
            if (hasWindowFocus()) {
                pendingDeepLink = null
                consumeDeepLink(dl)
            }
        }
    }

    private fun consumeDeepLink(dl: PendingDeepLink) {
        val text = dl.text ?: readClipboardText()
        if (text.isBlank()) {
            showSnackbar("รับ Deep Link แล้ว แต่ไม่พบข้อความใน Clipboard")
            return
        }
        if (cacheRepo.skuNameCount == 0) {
            lifecycleScope.launch {
                try {
                    cacheRepo.refreshFromGoogleSheets()
                    updateStatusHeader()
                    parseAndRenderReport(
                        text = text,
                        overrideGps = dl.gps,
                        overrideSource = if (dl.gps != null) "Deep Link" else null,
                        dateOverride = dl.date,
                        accountOverride = dl.account,
                        branchOverride = dl.branchCode,
                        shopOverride = dl.shopName,
                        saveToSession = true
                    )
                } catch (e: Exception) {
                    showSnackbar("โหลดฐานข้อมูล SKU ไม่สำเร็จ: ${e.message}")
                }
            }
            return
        }
        parseAndRenderReport(
            text = text,
            overrideGps = dl.gps,
            overrideSource = if (dl.gps != null) "Deep Link" else null,
            dateOverride = dl.date,
            accountOverride = dl.account,
            branchOverride = dl.branchCode,
            shopOverride = dl.shopName,
            saveToSession = true
        )
    }

    private fun bindViews() {
        contentFrame = findViewById(R.id.contentFrame)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        btnMoreMenu = findViewById(R.id.btnMoreMenu)
        panelPush = findViewById(R.id.panelPush)
        panelAppSheet = findViewById(R.id.panelAppSheet)
        viewHome = findViewById(R.id.viewHome)
        viewPreview = findViewById(R.id.viewPreview)

        tvStoreSubhead = findViewById(R.id.tvStoreSubhead)
        tvStoreTitle = findViewById(R.id.tvStoreTitle)
        tvStoreMeta = findViewById(R.id.tvStoreMeta)
        tvSummaryLine = findViewById(R.id.tvSummaryLine)
        layoutWarning = findViewById(R.id.layoutWarning)
        tvWarning = findViewById(R.id.tvWarning)
        tabFilter = findViewById(R.id.tabFilter)
        containerSkuList = findViewById(R.id.containerSkuList)
        btnSend = findViewById(R.id.btnSend)

        sectionQueue = findViewById(R.id.sectionQueue)
        tvQueueCount = findViewById(R.id.tvQueueCount)
        containerQueueList = findViewById(R.id.containerQueueList)
        tvHistoryCount = findViewById(R.id.tvHistoryCount)
        containerHistoryList = findViewById(R.id.containerHistoryList)

        layoutInlineSync = findViewById(R.id.layoutInlineSync)
        viewInlineSyncDot = findViewById(R.id.viewInlineSyncDot)
        tvInlineSync = findViewById(R.id.tvInlineSync)

        navPushTab = findViewById(R.id.navPushTab)
        navAppSheetTab = findViewById(R.id.navAppSheetTab)
        ivNavPush = findViewById(R.id.ivNavPush)
        tvNavPush = findViewById(R.id.tvNavPush)
        ivNavAppSheet = findViewById(R.id.ivNavAppSheet)
        tvNavAppSheet = findViewById(R.id.tvNavAppSheet)

        alertStack = findViewById(R.id.alertStack)

        webProgressBar = findViewById(R.id.webProgressBar)
        viewShutterFlash = findViewById(R.id.viewShutterFlash)
        captureMotion = CaptureMotionController(
            frame = viewShutterFlash.parent as android.widget.FrameLayout,
            flash = viewShutterFlash,
            button = findViewById(R.id.btnWebCapture),
            alertStack = alertStack
        )

        // Initialize the 4 underline filter tabs
        tabFilter.removeAllTabs()
        tabFilter.addTab(tabFilter.newTab().setText("สั่งเพิ่ม"))
        tabFilter.addTab(tabFilter.newTab().setText("ทั้งหมด"))
        tabFilter.addTab(tabFilter.newTab().setText("มีสินค้า"))
        tabFilter.addTab(tabFilter.newTab().setText("ไม่มี"))
    }

    private fun setupGeckoView() {
        geckoView = findViewById(R.id.geckoView)
        val runtime = sharedRuntime ?: GeckoRuntime.create(
            this,
            GeckoRuntimeSettings.Builder()
                .consoleOutput(false)
                .loginAutofillEnabled(true)
                .automaticFontSizeAdjustment(false)
                .build()
        ).also { sharedRuntime = it }

        runtime.webExtensionController
            .ensureBuiltIn(EXT_URI, EXT_ID)
            .accept { ext ->
                ext?.setMessageDelegate(NativeMessageDelegateImpl(bridge), "ghostpush")
            }

        val sessionSettings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .allowJavascript(true)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .build()

        geckoSession = GeckoSession(sessionSettings)

        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank() && url.contains("appsheet.com/start/")) {
                    sessionStore.lastAppSheetUrl = url
                }
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession> {
                session.loadUri(uri)
                return GeckoResult.fromValue(null)
            }
        }

        geckoSession.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(prompt.title ?: "AppSheet")
                        .setMessage(prompt.message ?: "")
                        .setPositiveButton("ตกลง") { _, _ -> res.complete(prompt.dismiss()) }
                        .setOnCancelListener { res.complete(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onButtonPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(prompt.title ?: "ยืนยัน")
                        .setMessage(prompt.message ?: "")
                        .setPositiveButton("ตกลง") { _, _ ->
                            res.complete(prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE))
                        }
                        .setNegativeButton("ยกเลิก") { _, _ ->
                            res.complete(prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE))
                        }
                        .setOnCancelListener { res.complete(prompt.dismiss()) }
                        .show()
                }
                return res
            }

            override fun onChoicePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ChoicePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                val choices = prompt.choices
                val labels = choices.map { it.label ?: "" }.toTypedArray()
                runOnUiThread {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle(prompt.title ?: "เลือกรายการ")
                        .setItems(labels) { _, which ->
                            res.complete(prompt.confirm(choices[which]))
                        }
                        .setOnCancelListener { res.complete(prompt.dismiss()) }
                        .show()
                }
                return res
            }
        }

        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) {
                runOnUiThread {
                    showSnackbar("กำลังกู้คืนหน้า AppSheet...")
                    val url = sessionStore.lastAppSheetUrl.ifBlank { APPSHEET_URL }
                    session.open(runtime)
                    session.loadUri(url)
                }
            }

            override fun onKill(session: GeckoSession) {
                runOnUiThread {
                    val url = sessionStore.lastAppSheetUrl.ifBlank { APPSHEET_URL }
                    session.open(runtime)
                    session.loadUri(url)
                }
            }
        }

        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                runOnUiThread {
                    if (progress in 1..99) {
                        webProgressBar.visibility = View.VISIBLE
                        webProgressBar.progress = progress
                    } else {
                        webProgressBar.visibility = View.GONE
                    }
                }
            }
        }

        geckoSession.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int> {
                return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
            }
        }

        geckoSession.open(runtime)
        geckoView.setSession(geckoSession)
        val startUrl = sessionStore.lastAppSheetUrl.ifBlank { APPSHEET_URL }
        geckoSession.loadUri(startUrl)
    }

    private fun selectTab(isAppSheet: Boolean) {
        panelPush.visibility = if (isAppSheet) View.GONE else View.VISIBLE
        if (!isAppSheet && ::captureMotion.isInitialized) captureMotion.clearPreview()
        sessionStore.lastTabIsAppSheet = isAppSheet

        val activeColor = ContextCompat.getColor(this, R.color.brand_submit)
        val inactiveColor = ContextCompat.getColor(this, R.color.ink_muted)

        ivNavPush.imageTintList = ColorStateList.valueOf(if (!isAppSheet) activeColor else inactiveColor)
        tvNavPush.setTextColor(if (!isAppSheet) activeColor else inactiveColor)
        tvNavPush.setTypeface(null, if (!isAppSheet) Typeface.BOLD else Typeface.NORMAL)

        ivNavAppSheet.imageTintList = ColorStateList.valueOf(if (isAppSheet) activeColor else inactiveColor)
        tvNavAppSheet.setTextColor(if (isAppSheet) activeColor else inactiveColor)
        tvNavAppSheet.setTypeface(null, if (isAppSheet) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun setupActions() {
        // Keep panelAppSheet ALWAYS VISIBLE underneath panelPush so GeckoView never detaches!
        navPushTab.setOnClickListener { selectTab(isAppSheet = false) }
        navAppSheetTab.setOnClickListener { selectTab(isAppSheet = true) }

        btnMoreMenu.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            val installed = AppUpdater.installedVersion(this)
            val themeLabel = when (sessionStore.themeMode) {
                AppCompatDelegate.MODE_NIGHT_NO -> "สว่าง"
                AppCompatDelegate.MODE_NIGHT_YES -> "มืด"
                else -> "ตามระบบ"
            }
            popup.menu.add(0, 1, 0, "อัปเดตฐานข้อมูล (${cacheRepo.locationCount} ร้าน)")
            popup.menu.add(0, 2, 1, "ธีม: $themeLabel")
            popup.menu.add(0, 3, 2, "รีสตาร์ทแอป (รีเซ็ตเซสชัน)")
            popup.menu.add(0, 4, 3, "ตรวจอัปเดต (v$installed)")
            popup.setOnMenuItemClickListener { mi ->
                when (mi.itemId) {
                    1 -> { refreshCache(silent = false); true }
                    2 -> { showThemePickerDialog(); true }
                    3 -> { confirmRestartAndResetSession(); true }
                    4 -> { checkForUpdates(silent = false); true }
                    else -> false
                }
            }
            popup.show()
        }

        findViewById<ImageButton>(R.id.btnWebBack).setOnClickListener {
            lifecycleScope.launch {
                val closedOverlay = bridge.closePreview()
                if (!closedOverlay) {
                    geckoSession.goBack()
                }
            }
        }
        findViewById<ImageButton>(R.id.btnWebReload).setOnClickListener {
            lifecycleScope.launch {
                bridge.closePreview()
                geckoSession.reload()
                showSnackbar("กำลังรีโหลดหน้า AppSheet")
                delay(2500L)
                bridge.pingStatus()
            }
        }
        findViewById<MaterialButton>(R.id.btnWebCapture).setOnClickListener {
            captureAppSheetOnly()
        }

        findViewById<MaterialButton>(R.id.btnPaste).setOnClickListener {
            pasteAndParse()
        }
        findViewById<MaterialButton>(R.id.btnClearBottom).setOnClickListener {
            clearCurrentReport(showToast = true)
        }
        btnSend.setOnClickListener {
            confirmBeforeSend()
        }

        tabFilter.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                selectedFilterIdx = tab?.position ?: 0
                currentReport?.let { renderSkuReviewList(it) }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun showThemePickerDialog() {
        val options = arrayOf("ตามระบบ (ค่าเริ่มต้น)", "สว่าง (Light)", "มืด (Dark)")
        val modes = intArrayOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES
        )
        val currentIdx = modes.indexOf(sessionStore.themeMode).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("เลือกธีมของแอป")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                val chosen = modes[which]
                sessionStore.themeMode = chosen
                AppCompatDelegate.setDefaultNightMode(chosen)
                dialog.dismiss()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun confirmRestartAndResetSession() {
        MaterialAlertDialogBuilder(this)
            .setTitle("รีสตาร์ทแอปและรีเซ็ตเซสชัน")
            .setMessage("ระบบจะล้าง syncToken, เวอร์ชันแอป และ cache ของหน้า AppSheet เพื่อให้โหลดใหม่ทั้งหมด\n\nข้อมูลพิกัด/SKU, ประวัติการส่ง และคิวงานที่ค้างอยู่จะยังอยู่ครบ")
            .setPositiveButton("รีสตาร์ทเลย") { _, _ ->
                lifecycleScope.launch {
                    showInAppAlertSheet(
                        isSuccess = true,
                        title = "กำลังรีเซ็ตเซสชัน",
                        body = "กำลังล้าง cache และรีสตาร์ทแอป..."
                    )
                    runCatching { bridge.clearWebCache() }
                    bridge.resetLastStatus()
                    sessionStore.resetAppSheetSession()
                    delay(200L)
                    val restartIntent = packageManager.getLaunchIntentForPackage(packageName)
                    if (restartIntent != null) {
                        restartIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        startActivity(restartIntent)
                    } else {
                        recreate()
                    }
                    finish()
                }
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun updateStatusHeader() {
        if (isFinishing || isDestroyed || !::viewStatusDot.isInitialized || !::tvStatusBadge.isInitialized) return
        // Require live syncToken captured from today's session (not yesterday's cached token!)
        val hasToken = bridgeStatus.hasSyncToken || sessionStore.savedSyncToken.isNotEmpty()
        val ready = bridgeStatus.hasSchema && hasToken
        val district = bridgeStatus.sessionUserLogin

        val dotColor: Int
        val label: String
        when {
            ready -> {
                dotColor = R.color.semantic_ok
                label = if (district.isNotEmpty()) district else "พร้อมส่ง"
            }
            bridgeStatus.hasSchema || hasToken || district.isNotEmpty() -> {
                dotColor = R.color.semantic_warn_dot
                label = if (district.isNotEmpty()) "$district · รอข้อมูล" else "กำลังเชื่อมต่อ"
            }
            else -> {
                dotColor = R.color.semantic_err
                label = "ยังไม่ล็อกอิน"
            }
        }
        viewStatusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
        tvStatusBadge.text = label
    }

    private fun refreshCache(silent: Boolean) {
        lifecycleScope.launch {
            try {
                if (!silent) showSnackbar("กำลังอัปเดตฐานข้อมูล...")
                cacheRepo.refreshFromGoogleSheets()
                updateStatusHeader()
                if (!silent) {
                    showSnackbar("อัปเดตแล้ว (${cacheRepo.locationCount} ร้าน · ${cacheRepo.skuNameCount} SKU)")
                }
            } catch (e: Exception) {
                if (!silent) showSnackbar("อัปเดตฐานข้อมูลไม่สำเร็จ: ${e.message}")
            }
        }
    }

    private fun readClipboardText(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(this)?.toString().orEmpty().trim()
    }

    private fun clearCurrentReport(showToast: Boolean) {
        currentReport = null
        currentGps = ""
        currentGpsSource = ""
        sessionStore.clearDraft()
        containerSkuList.removeAllViews()
        viewPreview.visibility = View.GONE
        viewHome.visibility = View.VISIBLE
        if (showToast) showSnackbar("ล้างข้อมูลแล้ว")
    }

    private fun confirmBeforeSend() {
        val report = currentReport ?: return
        if (currentGps.isEmpty()) {
            showSnackbar("ไม่มีพิกัด GPS สำหรับร้านนี้")
            return
        }
        val view = layoutInflater.inflate(R.layout.bottom_sheet_confirm, null)
        val sheet = MaterialAlertDialogBuilder(this)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .create()

        view.findViewById<TextView>(R.id.tvConfirmBranch).text =
            "${report.rawBranch} ${report.shopName}".trim()
        view.findViewById<TextView>(R.id.tvConfirmAccountDate).text =
            "${report.account} · ${report.isoDate}"
        view.findViewById<TextView>(R.id.tvConfirmOrders).text =
            "${report.positiveOrderCount} รายการ (${report.totalOrderPieces} ชิ้น)"
        view.findViewById<TextView>(R.id.tvConfirmGps).text =
            "$currentGps ($currentGpsSource)"

        val warnings = mutableListOf<String>()
        if (report.hasBlockingUnmappedOrders) {
            val names = report.unmappedLines
                .filter { it.section == "order" && (it.rawValue.toIntOrNull() ?: 0) > 0 }
                .joinToString(", ") { "${it.rawLabel} (${it.rawValue})" }
            warnings.add("* ข้ามสินค้าที่ยังไม่มีช่องใน AppSheet: $names")
        } else if (report.unmappedLines.isNotEmpty()) {
            warnings.add("* ข้าม ${report.unmappedLines.size} สินค้าที่ยังไม่มีช่องใน AppSheet (ยอดสั่ง 0)")
        }
        if (historyStore.wasSentToday(report.isoDate, report.account, report.rawBranch)) {
            warnings.add("* ร้านนี้เคยส่งสำเร็จแล้วในวันที่ ${report.isoDate}")
        } else if (queueStore.hasQueuedOrActive(report.isoDate, report.account, report.rawBranch)) {
            warnings.add("* ร้านนี้กำลังอยู่ในคิวส่งของวันที่ ${report.isoDate}")
        }

        val tvConfirmWarn = view.findViewById<TextView>(R.id.tvConfirmWarning)
        if (warnings.isNotEmpty()) {
            tvConfirmWarn.visibility = View.VISIBLE
            tvConfirmWarn.text = warnings.joinToString("\n")
        } else {
            tvConfirmWarn.visibility = View.GONE
        }

        view.findViewById<MaterialButton>(R.id.btnSheetCancel).setOnClickListener {
            sheet.dismiss()
        }
        view.findViewById<MaterialButton>(R.id.btnSheetConfirm).setOnClickListener {
            sheet.dismiss()
            if (historyStore.wasSentToday(report.isoDate, report.account, report.rawBranch) ||
                queueStore.hasQueuedOrActive(report.isoDate, report.account, report.rawBranch)
            ) {
                showDuplicateConfirmSheet(report)
            } else {
                sendCurrentReport()
            }
        }
        sheet.show()
    }

    private fun showDuplicateConfirmSheet(report: ParsedStoreReport) {
        val view = layoutInflater.inflate(R.layout.bottom_sheet_duplicate, null)
        val dupSheet = MaterialAlertDialogBuilder(this)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .create()

        view.findViewById<TextView>(R.id.tvDupDesc).text =
            "พบร้าน ${report.account} · ${report.rawBranch} ${report.shopName}\nวันที่ ${report.isoDate} เคยส่งสำเร็จไปแล้ว\n\nหากส่งอีกครั้งอาจทำให้เกิดข้อมูลซ้ำใน AppSheet"

        view.findViewById<MaterialButton>(R.id.btnDupCancel).setOnClickListener {
            dupSheet.dismiss()
            showSnackbar("ยกเลิกการส่งซ้ำแล้ว")
        }
        view.findViewById<MaterialButton>(R.id.btnDupConfirm).setOnClickListener {
            dupSheet.dismiss()
            sendCurrentReport()
        }
        dupSheet.show()
    }

    private fun pasteAndParse() {
        val text = readClipboardText()
        if (text.isEmpty()) {
            showSnackbar("Clipboard ว่างอยู่ กรุณาคัดลอกรายงานร้านก่อน")
            return
        }
        if (cacheRepo.skuNameCount == 0) {
            showSnackbar("ยังไม่มีฐานข้อมูล SKU กรุณาอัปเดตฐานข้อมูลจากเมนู ⋮")
            return
        }
        parseAndRenderReport(
            text = text,
            overrideGps = null,
            overrideSource = null,
            dateOverride = null,
            accountOverride = null,
            branchOverride = null,
            shopOverride = null,
            saveToSession = true
        )
    }

    private fun parseAndRenderReport(
        text: String,
        overrideGps: String?,
        overrideSource: String?,
        dateOverride: String?,
        accountOverride: String?,
        branchOverride: String?,
        shopOverride: String?,
        saveToSession: Boolean
    ) {
        try {
            val report = ClipboardReportParser.parse(
                clipboardText = text,
                dateOverride = dateOverride,
                accountOverride = accountOverride,
                branchOverride = branchOverride,
                shopOverride = shopOverride,
                gpsOverride = overrideGps
            ) { acc, normKey ->
                cacheRepo.lookupSkuId(acc, normKey)
            }
            val (gps, gpsSrc) = when {
                !overrideGps.isNullOrEmpty() -> overrideGps to (overrideSource ?: "Deep Link")
                !report.explicitGps.isNullOrEmpty() -> (report.explicitGps ?: "") to "Clipboard"
                else -> {
                    val found = cacheRepo.lookupLocation(report.account, report.normalizedBranch).orEmpty()
                    found to if (found.isNotEmpty()) "Location_data" else "ไม่พบ"
                }
            }

            currentReport = report
            currentGps = gps
            currentGpsSource = gpsSrc

            if (saveToSession) {
                sessionStore.saveDraft(
                    DraftState(
                        rawText = text,
                        gps = gps,
                        gpsSource = gpsSrc,
                        dateOverride = dateOverride,
                        accountOverride = accountOverride,
                        branchOverride = branchOverride,
                        shopOverride = shopOverride
                    )
                )
            }

            tvStoreSubhead.text = "${report.account} · ${report.isoDate}"
            tvStoreTitle.text = "${report.rawBranch} ${report.shopName}".trim()
            tvStoreMeta.text = buildString {
                if (report.storeType.isNotEmpty()) append("${report.storeType} · ")
                append("${report.locationMode} · ")
                append(if (gps.isNotEmpty()) "พิกัดพร้อม ($gpsSrc)" else "ไม่พบพิกัด")
            }
            tvSummaryLine.text =
                "มีสินค้า ${report.availableCount}   |   สั่งเพิ่ม ${report.positiveOrderCount} รายการ   |   รวม ${report.totalOrderPieces} ชิ้น"

            val allKeys = (report.skuChecks.keys + report.orderQuantities.keys).toSet()
            val absentCount = allKeys.count { report.skuChecks[it] != true }
            tabFilter.getTabAt(0)?.text = "สั่งเพิ่ม ${report.positiveOrderCount}"
            tabFilter.getTabAt(1)?.text = "ทั้งหมด ${allKeys.size}"
            tabFilter.getTabAt(2)?.text = "มีสินค้า ${report.availableCount}"
            tabFilter.getTabAt(3)?.text = "ไม่มี $absentCount"

            selectedFilterIdx = if (report.positiveOrderCount > 0) 0 else 1
            tabFilter.getTabAt(selectedFilterIdx)?.select()
            renderSkuReviewList(report)

            val warnings = mutableListOf<String>()
            if (gps.isEmpty()) warnings.add("ไม่พบพิกัดสาขานี้ กรุณาแนบพิกัดท้ายข้อความหรืออัปเดตฐานข้อมูล")
            if (report.hasBlockingUnmappedOrders) {
                val names = report.unmappedLines
                    .filter { it.section == "order" && (it.rawValue.toIntOrNull() ?: 0) > 0 }
                    .joinToString(", ") { "${it.rawLabel} (${it.rawValue} ชิ้น)" }
                warnings.add("ข้ามสินค้าที่ยังไม่มีช่องใน AppSheet: $names")
            } else if (report.unmappedLines.isNotEmpty()) {
                val names = report.unmappedLines.joinToString(", ") { it.rawLabel }
                warnings.add("ข้าม ${report.unmappedLines.size} สินค้าที่ยังไม่มีช่องใน AppSheet (สั่ง 0): $names")
            }
            if (historyStore.wasSentToday(report.isoDate, report.account, report.rawBranch)) {
                warnings.add("ร้านนี้เคยส่งสำเร็จแล้วในวันที่ ${report.isoDate}")
            }

            if (warnings.isNotEmpty()) {
                layoutWarning.visibility = View.VISIBLE
                tvWarning.text = warnings.joinToString("\n")
            } else {
                layoutWarning.visibility = View.GONE
            }

            btnSend.isEnabled = gps.isNotEmpty()
            btnSend.text = "ส่งเข้า AppSheet"
            viewHome.visibility = View.GONE
            viewPreview.visibility = View.VISIBLE
        } catch (e: Exception) {
            viewPreview.visibility = View.GONE
            viewHome.visibility = View.VISIBLE
            showSnackbar("อ่านข้อมูลไม่สำเร็จ: ${e.message}")
        }
    }

    private fun renderSkuReviewList(report: ParsedStoreReport) {
        containerSkuList.removeAllViews()
        val allIds = (report.skuChecks.keys + report.orderQuantities.keys).toList()
        val filtered = allIds.filter { id ->
            val avail = report.skuChecks[id] == true
            val qty = report.orderQuantities[id] ?: 0
            when (selectedFilterIdx) {
                0 -> qty > 0
                2 -> avail
                3 -> !avail
                else -> true
            }
        }

        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = "ไม่มีรายการในตัวกรองนี้"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_muted))
                textSize = 12.5f
                setPadding(0, 24, 0, 24)
            }
            containerSkuList.addView(empty)
            return
        }

        val inflater = LayoutInflater.from(this)
        val colorOk = ContextCompat.getColor(this, R.color.semantic_ok)
        val colorFaint = ContextCompat.getColor(this, R.color.ink_faint)
        val colorBrand = ContextCompat.getColor(this, R.color.brand_submit)
        val colorDisabled = ContextCompat.getColor(this, R.color.ink_disabled)

        for (id in filtered) {
            val row = inflater.inflate(R.layout.item_sku_row, containerSkuList, false)
            val tvName = row.findViewById<TextView>(R.id.tvSkuName)
            val tvStatus = row.findViewById<TextView>(R.id.tvSkuStatus)
            val tvQty = row.findViewById<TextView>(R.id.tvSkuQty)

            val avail = report.skuChecks[id] == true
            val qty = report.orderQuantities[id] ?: 0
            tvName.text = report.skuDisplayNames[id] ?: id
            tvStatus.text = if (avail) "มีสินค้า" else "ไม่เคยมีสินค้าชนิดนี้ขาย"
            tvStatus.setTextColor(if (avail) colorOk else colorFaint)
            if (qty > 0) {
                tvQty.text = "$qty ชิ้น"
                tvQty.setTextColor(colorBrand)
                tvQty.setTypeface(null, Typeface.BOLD)
            } else {
                tvQty.text = "—"
                tvQty.setTextColor(colorDisabled)
                tvQty.setTypeface(null, Typeface.NORMAL)
            }

            containerSkuList.addView(row)
        }
    }

    private fun sendCurrentReport() {
        val report = currentReport ?: return
        val gps = currentGps
        if (gps.isEmpty()) {
            showSnackbar("ไม่มีพิกัด GPS สำหรับร้านนี้")
            return
        }
        btnSend.isEnabled = false
        btnSend.text = "กำลังเตรียมข้อมูล..."

        lifecycleScope.launch {
            try {
                val ctx = bridge.getLiveContext(report.appAccount, report.normalizedBranch)
                val columnsArr = ctx.getJSONArray("columns")
                val schemaCols = PayloadBuilder.parseSchemaColumns(columnsArr)
                val mapping = PayloadBuilder.parseTsvMappings(cacheRepo.tsvMappingsText, report.account)

                val sessionDistrict = ctx.optString("sessionUserLogin", "").trim().uppercase()
                val exactStoreName = ctx.optString("exactStoreName", "").trim()

                // Lock idService & Time stamp ONCE so Detail screenshot matches server record 100%
                val lockedIdService = java.util.UUID.randomUUID().toString().replace("-", "").take(8)
                val tsFmt = SimpleDateFormat("MM/dd/yyyy HH:mm:ss", Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("Asia/Bangkok")
                }
                val lockedTimestamp = tsFmt.format(Date())

                val built = PayloadBuilder.build(
                    schemaColumns = schemaCols,
                    report = report,
                    mapping = mapping,
                    coordinates = gps,
                    sessionDistrict = sessionDistrict,
                    exactStoreName = exactStoreName,
                    allowUnmapped = true,
                    idServiceOverride = lockedIdService,
                    timestampOverride = lockedTimestamp
                )

                val submitPayload = JSONObject()
                    .put("row", built.row)
                    .put("pii", built.pii)
                    .put("settings", ctx.opt("settings") ?: JSONObject.NULL)
                    .put("appVersion", ctx.optString("appVersion").ifBlank { sessionStore.savedAppVersion })
                    .put("fallbackSyncToken", sessionStore.savedSyncToken)
                    .put("clientId", ctx.optString("clientId"))
                    .put("lastSyncTime", ctx.optString("lastSyncTime"))
                    .put("appStartTime", ctx.optString("appStartTime"))
                    .put("build", ctx.optString("build"))

                val job = QueuedPushJob(
                    idService = lockedIdService,
                    timestampStr = lockedTimestamp,
                    isoDate = report.isoDate,
                    district = sessionDistrict.ifEmpty { report.district },
                    account = report.account,
                    branch = report.rawBranch,
                    shopName = report.shopName,
                    matchedSkus = built.matchedSkuCount,
                    submitPayloadJson = submitPayload.toString(),
                    status = QueueStatus.PENDING
                )
                queueStore.enqueue(job)
                clearCurrentReport(showToast = false)
                renderQueue()

                // Open zero-reload Detail overlay immediately inside GeckoView and switch to AppSheet tab!
                val previewRes = runCatching { bridge.previewRow(built.row, lockedIdService) }.getOrNull()
                if (previewRes?.optBoolean("ok", false) == true) {
                    selectTab(isAppSheet = true)
                    showSnackbar("เปิดหน้า Detail แล้ว — กำลังส่งเบื้องหลัง")
                } else {
                    showSnackbar("เข้าคิวส่งเบื้องหลังแล้ว · ${report.rawBranch} ${report.shopName}")
                }

                processQueueIfIdle()
            } catch (e: Exception) {
                showSnackbar("เตรียมข้อมูลไม่สำเร็จ: ${e.message}")
            } finally {
                btnSend.text = "ส่งเข้า AppSheet"
                btnSend.isEnabled = true
            }
        }
    }

    private fun processQueueIfIdle() {
        if (queueWorkerRunning) return
        val activeJobs = queueStore.list().filter { it.status == QueueStatus.PENDING || it.status == QueueStatus.RETRY_WAIT }
        if (activeJobs.isEmpty()) {
            PushForegroundService.stop(this)
            updateInlineSyncBar(null)
            return
        }
        queueWorkerRunning = true

        lifecycleScope.launch {
            try {
                while (true) {
                    val now = System.currentTimeMillis()
                    val jobs = queueStore.list()
                    // Pick PENDING first, or a RETRY_WAIT job whose backoff timer is ready
                    val readyJob = jobs.firstOrNull { it.status == QueueStatus.PENDING }
                        ?: jobs.filter { it.status == QueueStatus.RETRY_WAIT && it.nextRetryAtMs <= now }
                            .minByOrNull { it.nextRetryAtMs }

                    if (readyJob == null) {
                        val nextWait = jobs.filter { it.status == QueueStatus.RETRY_WAIT }
                            .minByOrNull { it.nextRetryAtMs } ?: break
                        val remainSec = ((nextWait.nextRetryAtMs - now).coerceAtLeast(1000L) + 999L) / 1000L
                        renderQueue()
                        updateInlineSyncBar("รอส่งซ้ำ · ${remainSec} วิ", isDone = false)
                        PushForegroundService.startOrUpdate(
                            this@MainActivity,
                            "Ghost Push · รอส่งซ้ำ (${remainSec} วิ)",
                            "${nextWait.account} ${nextWait.branch} ${nextWait.shopName}"
                        )
                        delay(1000L)
                        continue
                    }

                    val next = readyJob
                    val attemptNum = next.attempts + 1
                    val total = jobs.count { it.status != QueueStatus.FAILED }
                    queueStore.updateStatus(next.idService, QueueStatus.SENDING, "", incrementAttempt = true)
                    renderQueue(activeElapsedSec = 0)
                    val attemptLabel = if (attemptNum > 1) " (ครั้งที่ $attemptNum)" else ""
                    updateInlineSyncBar("กำลังส่ง$attemptLabel · 0 วิ", isDone = false)

                    val t0 = System.currentTimeMillis()
                    PushForegroundService.startOrUpdate(
                        this@MainActivity,
                        "Ghost Push · กำลังส่ง$attemptLabel",
                        "${next.account} ${next.branch} ${next.shopName} (คิว $total ร้าน)"
                    )

                    val tickJob = lifecycleScope.launch {
                        while (true) {
                            delay(2000L)
                            val sec = (System.currentTimeMillis() - t0) / 1000L
                            PushForegroundService.startOrUpdate(
                                this@MainActivity,
                                "Ghost Push · กำลังส่ง$attemptLabel (${sec} วิ)",
                                "${next.account} ${next.branch} ${next.shopName}"
                            )
                            renderQueue(activeElapsedSec = sec)
                            updateInlineSyncBar("กำลังส่ง$attemptLabel · ${sec} วิ", isDone = false)
                        }
                    }

                    try {
                        val payload = JSONObject(next.submitPayloadJson)
                        if (sessionStore.savedSyncToken.isNotEmpty()) {
                            payload.put("fallbackSyncToken", sessionStore.savedSyncToken)
                        }
                        val res = bridge.submitRow(payload)
                        tickJob.cancel()
                        val elapsed = System.currentTimeMillis() - t0
                        val ok = res.optBoolean("success", false)
                        val httpStatus = res.optInt("httpStatus", 0)
                        val errDesc = res.optString("errorDescription", "")

                        val failureKind = if (ok) null else PushRetryPolicy.classify(httpStatus, errDesc, isTimeout = false)

                        if (ok || failureKind == FailureKind.ALREADY_EXISTS) {
                            onJobConfirmedSuccess(next, elapsed, confirmedByIdempotency = !ok)
                        } else {
                            handleJobFailure(next, attemptNum, failureKind!!, "HTTP $httpStatus: $errDesc")
                        }
                    } catch (e: Exception) {
                        tickJob.cancel()
                        val isTimeout = e is TimeoutCancellationException || e.message == "TIMEOUT_SUBMIT"
                        val rawMsg = if (isTimeout) "หมดเวลารอ 5 นาที" else (e.message ?: "เกิดข้อผิดพลาด")
                        val kind = PushRetryPolicy.classify(0, rawMsg, isTimeout = isTimeout)
                        handleJobFailure(next, attemptNum, kind, rawMsg)
                    } finally {
                        tickJob.cancel()
                        renderQueue()
                        renderHistory()
                    }
                }
            } finally {
                queueWorkerRunning = false
                PushForegroundService.stop(this@MainActivity)
                renderQueue()
                lifecycleScope.launch {
                    delay(4000L)
                    if (!queueWorkerRunning) updateInlineSyncBar(null)
                }
            }
        }
    }

    private fun onJobConfirmedSuccess(job: QueuedPushJob, elapsedMs: Long, confirmedByIdempotency: Boolean) {
        queueStore.remove(job.idService)
        historyStore.append(
            PushRecord(
                timestampMs = System.currentTimeMillis(),
                isoDate = job.isoDate,
                district = job.district,
                account = job.account,
                branch = job.branch,
                shopName = job.shopName,
                matchedSkus = job.matchedSkus,
                elapsedMs = elapsedMs,
                success = true
            )
        )
        val secStr = String.format(Locale.US, "%.1f", elapsedMs / 1000.0)
        val suffix = if (confirmedByIdempotency) "ยืนยันบันทึกแล้ว (ไม่ซ้ำ)" else "${secStr} วิ"
        updateInlineSyncBar("บันทึกแล้ว ($suffix)", isDone = true)
        showInAppAlertSheet(
            isSuccess = true,
            title = "ส่งข้อมูลสำเร็จ",
            body = "${job.account} · ${job.branch} ${job.shopName} ($suffix)"
        )
        PushForegroundService.showAlert(
            this,
            "ส่งข้อมูลสำเร็จ",
            "${job.account} ${job.branch} ${job.shopName} ($suffix)"
        )
    }

    private suspend fun handleJobFailure(
        job: QueuedPushJob,
        attemptNum: Int,
        kind: FailureKind,
        errText: String
    ) {
        if (kind == FailureKind.AUTH_REFRESH && attemptNum < PushRetryPolicy.MAX_AUTO_ATTEMPTS) {
            // Clear stale token/version, trigger AppSheet sync/reload, then retry with same idService!
            sessionStore.clearSyncToken()
            val refreshed = runCatching { bridge.invalidateToken() }.getOrDefault(false)
            if (!refreshed || attemptNum >= 2) {
                runCatching { bridge.clearWebCache() }
                runOnUiThread {
                    geckoSession.loadUri(APPSHEET_URL)
                }
            }
            val delayMs = PushRetryPolicy.backoffDelayMs(attemptNum)
            queueStore.scheduleRetry(job.idService, delayMs, "รีเซ็ตเซสชันแล้ว รอส่งซ้ำ ($errText)")
            showInAppAlertSheet(
                isSuccess = false,
                title = "กำลังรีเฟรชเซสชัน AppSheet",
                body = "${job.branch} ${job.shopName} · ล้าง token เก่าและกำลังดึงใหม่ให้อัตโนมัติ",
                dotColorRes = R.color.semantic_warn_dot
            )
            return
        }

        if (kind == FailureKind.TRANSIENT_RETRY && attemptNum < PushRetryPolicy.MAX_AUTO_ATTEMPTS) {
            val delayMs = PushRetryPolicy.backoffDelayMs(attemptNum)
            queueStore.scheduleRetry(job.idService, delayMs, errText)
            return
        }

        // Fatal error or exhausted all automatic retries
        queueStore.updateStatus(job.idService, QueueStatus.FAILED, errText)
        updateInlineSyncBar(null)
        showInAppAlertSheet(
            isSuccess = false,
            title = "ส่งข้อมูลไม่สำเร็จ",
            body = "${job.branch} ${job.shopName} · $errText",
            actionLabel = "ส่งซ้ำ"
        ) {
            queueStore.retryById(job.idService)
            renderQueue()
            processQueueIfIdle()
        }
        PushForegroundService.showAlert(
            this,
            "ส่งข้อมูลไม่สำเร็จ — แตะเพื่อส่งซ้ำ",
            "${job.branch} ${job.shopName}: $errText"
        )
    }

    private fun showInAppAlertSheet(
        isSuccess: Boolean,
        title: String,
        body: String,
        actionLabel: String? = null,
        dotColorRes: Int? = null,
        onAction: (() -> Unit)? = null
    ) {
        runOnUiThread {
            if (isFinishing || isDestroyed || !::alertStack.isInitialized) return@runOnUiThread
            val view = layoutInflater.inflate(R.layout.item_in_app_alert, alertStack, false)
            val dot = view.findViewById<View>(R.id.viewAlertDot)
            val titleView = view.findViewById<TextView>(R.id.tvAlertTitle)
            val bodyView = view.findViewById<TextView>(R.id.tvAlertBody)
            val action = view.findViewById<TextView>(R.id.btnAlertAction)
            val close = view.findViewById<View>(R.id.btnAlertClose)
            val resolvedColorRes = dotColorRes ?: if (isSuccess) R.color.semantic_ok else R.color.semantic_err
            dot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, resolvedColorRes))
            titleView.text = title
            bodyView.text = body
            val entry = AlertEntry(view, if (isSuccess && actionLabel.isNullOrEmpty()) 4000L else 10000L)

            if (!actionLabel.isNullOrEmpty() && onAction != null) {
                action.visibility = View.VISIBLE
                action.text = actionLabel
                action.setOnClickListener {
                    if (!entry.dismissing && entry in alertEntries) {
                        dismissAlert(entry)
                        onAction()
                    }
                }
            } else {
                action.visibility = View.GONE
            }
            close.setOnClickListener { dismissAlert(entry) }
            attachSwipeToDismiss(entry, fromBottom = true)

            animateAlertStack()
            // Keep at most three cards. Never reset another card's timeout.
            while (alertEntries.size >= 3) removeAlert(alertEntries.first(), animateStack = false)
            alertEntries.add(entry)
            alertStack.addView(view)
            view.translationY = dp(110).toFloat()
            view.alpha = 0f
            view.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
                .start()
            scheduleAlertAutoHide(entry)
        }
    }

    private fun animateAlertStack() {
        if (!::alertStack.isInitialized || !alertStack.isLaidOut) return
        val parent = alertStack.parent as? android.view.ViewGroup ?: return
        val transition = android.transition.ChangeBounds().apply {
            duration = 200L
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addTarget(alertStack)
            alertEntries.forEach { addTarget(it.view) }
        }
        android.transition.TransitionManager.beginDelayedTransition(parent, transition)
    }

    private fun scheduleAlertAutoHide(entry: AlertEntry) {
        if (entry.dismissing || entry !in alertEntries) return
        entry.autoHideJob?.cancel()
        entry.deadlineMs = android.os.SystemClock.elapsedRealtime() + entry.remainingMs
        entry.autoHideJob = lifecycleScope.launch {
            delay(entry.remainingMs)
            entry.autoHideJob = null
            dismissAlert(entry)
        }
    }

    private fun pauseAlertAutoHide(entry: AlertEntry) {
        entry.remainingMs = (entry.deadlineMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        entry.autoHideJob?.cancel()
        entry.autoHideJob = null
    }

    private fun removeAlert(entry: AlertEntry, animateStack: Boolean = true) {
        if (entry !in alertEntries) return
        if (animateStack) animateAlertStack()
        alertEntries.remove(entry)
        entry.autoHideJob?.cancel()
        entry.view.animate().cancel()
        alertStack.removeView(entry.view)
    }

    private fun dismissAlert(entry: AlertEntry, exitDx: Float = 0f, exitDy: Float = dp(110).toFloat()) {
        if (entry.dismissing || entry !in alertEntries) return
        entry.dismissing = true
        entry.autoHideJob?.cancel()
        entry.view.animate().cancel()
        entry.view.animate()
            .translationX(exitDx)
            .translationY(exitDy)
            .alpha(0f)
            .setDuration(150L)
            .setInterpolator(PathInterpolator(0.3f, 0f, 1f, 1f))
            .withEndAction { removeAlert(entry) }
            .start()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attachSwipeToDismiss(entry: AlertEntry, fromBottom: Boolean) {
        val view = entry.view
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val minFlingVel = ViewConfiguration.get(this).scaledMinimumFlingVelocity * 6f
        var downX = 0f
        var downY = 0f
        var axis = 0 // 0=undecided, 1=horizontal, 2=vertical
        var vt: VelocityTracker? = null

        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (entry.dismissing) return@setOnTouchListener false
                    pauseAlertAutoHide(entry)
                    v.animate().cancel()
                    v.translationX = 0f
                    v.translationY = 0f
                    v.alpha = 1f
                    downX = ev.rawX
                    downY = ev.rawY
                    axis = 0
                    vt?.recycle()
                    vt = VelocityTracker.obtain().apply { addMovement(ev) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(ev)
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (axis == 0) {
                        if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) {
                            axis = if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) 1 else 2
                        }
                    }
                    if (axis == 1) {
                        v.translationX = dx
                        v.translationY = 0f
                        val w = v.width.coerceAtLeast(1).toFloat()
                        v.alpha = (1f - (kotlin.math.abs(dx) / (w * 0.85f))).coerceIn(0.25f, 1f)
                        return@setOnTouchListener true
                    } else if (axis == 2) {
                        // Bottom sheet dismisses downward (dy > 0); top sheet dismisses upward (dy < 0)
                        val allowDy = if (fromBottom) dy.coerceAtLeast(0f) else dy.coerceAtMost(0f)
                        v.translationY = allowDy
                        v.translationX = 0f
                        val h = v.height.coerceAtLeast(1).toFloat()
                        v.alpha = (1f - (kotlin.math.abs(allowDy) / (h * 1.6f))).coerceIn(0.25f, 1f)
                        return@setOnTouchListener true
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt?.addMovement(ev)
                    vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null

                    val dx = v.translationX
                    val dy = v.translationY
                    val w = v.width.coerceAtLeast(1).toFloat()
                    val h = v.height.coerceAtLeast(1).toFloat()

                    val dismissHoriz = ev.actionMasked == MotionEvent.ACTION_UP && axis == 1 && (kotlin.math.abs(dx) > w * 0.28f || kotlin.math.abs(vx) > minFlingVel)
                    val dismissVert = ev.actionMasked == MotionEvent.ACTION_UP && axis == 2 && if (fromBottom) {
                        dy > h * 0.38f || dy > dp(34) || vy > minFlingVel
                    } else {
                        -dy > h * 0.38f || -dy > dp(34) || -vy > minFlingVel
                    }

                    when {
                        dismissHoriz -> {
                            val dir = if (dx != 0f) kotlin.math.sign(dx) else kotlin.math.sign(vx)
                            dismissAlert(entry, exitDx = dir * w * 1.15f, exitDy = 0f)
                        }
                        dismissVert -> {
                            val dir = if (fromBottom) 1f else -1f
                            dismissAlert(entry, exitDx = 0f, exitDy = dir * (h + dp(80)))
                        }
                        else -> {
                            v.animate()
                                .translationX(0f)
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(150L)
                                .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f))
                                .start()
                            scheduleAlertAutoHide(entry)
                        }
                    }
                    axis = 0
                    true
                }
                else -> false
            }
        }
    }

    private fun updateInlineSyncBar(text: String?, isDone: Boolean = false) {
        if (text.isNullOrEmpty()) {
            layoutInlineSync.visibility = View.INVISIBLE
            return
        }
        layoutInlineSync.visibility = View.VISIBLE
        tvInlineSync.text = text
        val colorRes = if (isDone) R.color.semantic_ok else R.color.brand_submit
        val color = ContextCompat.getColor(this, colorRes)
        tvInlineSync.setTextColor(color)
        viewInlineSyncDot.backgroundTintList = ColorStateList.valueOf(color)
    }

    private fun renderQueue(activeElapsedSec: Long? = null) {
        val jobs = queueStore.list()
        if (jobs.isEmpty()) {
            sectionQueue.visibility = View.GONE
            containerQueueList.removeAllViews()
            return
        }
        sectionQueue.visibility = View.VISIBLE
        tvQueueCount.text = "${jobs.size}"
        containerQueueList.removeAllViews()

        val inflater = LayoutInflater.from(this)
        val colorBrand = ContextCompat.getColor(this, R.color.brand_submit)
        val colorErr = ContextCompat.getColor(this, R.color.semantic_err)
        val colorMuted = ContextCompat.getColor(this, R.color.ink_muted)

        for (j in jobs) {
            val row = inflater.inflate(R.layout.item_queue_row, containerQueueList, false)
            val tvTitle = row.findViewById<TextView>(R.id.tvQueueTitle)
            val tvSub = row.findViewById<TextView>(R.id.tvQueueSub)
            val btnAction = row.findViewById<TextView>(R.id.btnQueueAction)
            val pb = row.findViewById<ProgressBar>(R.id.pbQueueRow)

            tvTitle.text = "${j.branch} ${j.shopName}".trim()
            when (j.status) {
                QueueStatus.SENDING -> {
                    val secText = if (activeElapsedSec != null) "กำลังส่ง ${activeElapsedSec} วิ" else "กำลังส่ง..."
                    tvSub.text = "${j.account} · $secText"
                    tvSub.setTextColor(colorMuted)
                    pb.visibility = View.VISIBLE
                    btnAction.visibility = View.VISIBLE
                    btnAction.text = "เปิดหน้าแคป"
                    btnAction.setTextColor(colorBrand)
                    btnAction.setBackgroundResource(R.drawable.bg_action_outline)
                    btnAction.setOnClickListener {
                        selectTab(isAppSheet = true)
                    }
                }
                QueueStatus.PENDING -> {
                    tvSub.text = "${j.account} · รอคิวส่ง"
                    tvSub.setTextColor(colorMuted)
                    pb.visibility = View.GONE
                    btnAction.visibility = View.GONE
                }
                QueueStatus.RETRY_WAIT -> {
                    val remSec = ((j.nextRetryAtMs - System.currentTimeMillis()).coerceAtLeast(0L) + 999L) / 1000L
                    tvSub.text = "${j.account} · รอส่งซ้ำใน ${remSec} วิ (ครั้งที่ ${j.attempts}/${PushRetryPolicy.MAX_AUTO_ATTEMPTS})"
                    tvSub.setTextColor(ContextCompat.getColor(this, R.color.semantic_warn))
                    pb.visibility = View.GONE
                    btnAction.visibility = View.VISIBLE
                    btnAction.text = "ส่งเลย"
                    btnAction.setTextColor(ContextCompat.getColor(this, R.color.ink_primary))
                    btnAction.setBackgroundResource(R.drawable.bg_action_outline)
                    btnAction.setOnClickListener {
                        queueStore.retryById(j.idService)
                        renderQueue()
                        processQueueIfIdle()
                    }
                }
                QueueStatus.FAILED -> {
                    tvSub.text = "${j.account} · ส่งไม่สำเร็จ (${j.lastError})"
                    tvSub.setTextColor(colorErr)
                    pb.visibility = View.GONE
                    btnAction.visibility = View.VISIBLE
                    btnAction.text = "ส่งซ้ำ"
                    btnAction.setTextColor(ContextCompat.getColor(this, R.color.ink_primary))
                    btnAction.setBackgroundResource(R.drawable.bg_action_outline)
                    btnAction.setOnClickListener {
                        queueStore.retryAllFailed()
                        renderQueue()
                        processQueueIfIdle()
                    }
                }
            }
            containerQueueList.addView(row)
        }
    }

    private fun renderHistory() {
        val records = historyStore.list()
        containerHistoryList.removeAllViews()
        tvHistoryCount.text = if (records.isEmpty()) "" else "${records.size} ร้าน (14 วัน)"

        if (records.isEmpty()) {
            val empty = TextView(this).apply {
                text = "ยังไม่มีรายการ"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_faint))
                textSize = 13f
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            containerHistoryList.addView(empty)
            return
        }

        val grouped = PushHistoryStore.groupByDateDesc(records)
        val todayIso = SessionStateStore.todayBangkokIso()
        val latestDateKey = grouped.keys.firstOrNull()

        val inflater = LayoutInflater.from(this)
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val colorOk = ContextCompat.getColor(this, R.color.semantic_ok)
        val colorErr = ContextCompat.getColor(this, R.color.semantic_err)
        val colorDivider = ContextCompat.getColor(this, R.color.border_subtle)

        for ((dateKey, dayRecords) in grouped) {
            val isLatest = dateKey == latestDateKey
            val isExpanded = isLatest || expandedHistoryDates.contains(dateKey)

            val header = inflater.inflate(R.layout.item_history_date_header, containerHistoryList, false)
            val tvTitle = header.findViewById<TextView>(R.id.tvDateHeaderTitle)
            val tvCount = header.findViewById<TextView>(R.id.tvDateHeaderCount)
            val tvChevron = header.findViewById<TextView>(R.id.tvDateHeaderChevron)

            val dateLabel = if (dateKey == todayIso) "วันนี้ ($dateKey)" else dateKey
            tvTitle.text = dateLabel
            tvCount.text = "${dayRecords.size} ร้าน"
            tvChevron.text = if (isExpanded) "▾" else "▸"

            header.setOnClickListener {
                if (!isLatest) {
                    if (expandedHistoryDates.contains(dateKey)) expandedHistoryDates.remove(dateKey)
                    else expandedHistoryDates.add(dateKey)
                    renderHistory()
                }
            }
            containerHistoryList.addView(header)

            if (isExpanded) {
                for (r in dayRecords) {
                    val row = inflater.inflate(R.layout.item_history_row, containerHistoryList, false)
                    val tvRowTitle = row.findViewById<TextView>(R.id.tvHistoryTitle)
                    val tvRowSub = row.findViewById<TextView>(R.id.tvHistorySub)
                    val tvState = row.findViewById<TextView>(R.id.tvHistoryState)

                    tvRowTitle.text = "${r.branch} ${r.shopName}".trim()
                    tvRowSub.text = "${r.account} · ${r.matchedSkus} SKU · ${fmt.format(Date(r.timestampMs))}"
                    tvState.text = if (r.success) "สำเร็จ" else "ไม่สำเร็จ"
                    tvState.setTextColor(if (r.success) colorOk else colorErr)
                    containerHistoryList.addView(row)
                }
            }

            val sep = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                setBackgroundColor(colorDivider)
            }
            containerHistoryList.addView(sep)
        }
    }

    private fun captureAppSheetOnly() {
        if (panelPush.visibility == View.VISIBLE) {
            showSnackbar("กรุณาเปิดแท็บ AppSheet ก่อน")
            return
        }
        if (!captureMotion.begin()) return

        try {
            geckoView.capturePixels().accept(
                { bitmap ->
                    if (bitmap == null) {
                        runOnUiThread { if (!isFinishing && !isDestroyed) { captureMotion.failure(); showSnackbar("แคปจอไม่สำเร็จ") } }
                        return@accept
                    }
                    try {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val name = "appsheet_$stamp.png"
                        val saved = saveBitmapToGallery(bitmap, name)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (saved) {
                                captureMotion.success(bitmap, showPreview = panelPush.visibility != View.VISIBLE)
                                showSnackbar("บันทึกภาพแล้ว · Pictures/GhostPush")
                            } else {
                                captureMotion.failure()
                                showSnackbar("บันทึกรูปไม่สำเร็จ")
                            }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { if (!isFinishing && !isDestroyed) { captureMotion.failure(); showSnackbar("แคปจอผิดพลาด: ${e.message}") } }
                    }
                },
                { err ->
                    runOnUiThread { if (!isFinishing && !isDestroyed) { captureMotion.failure(); showSnackbar("แคปจอไม่สำเร็จ: ${err?.message ?: err}") } }
                }
            )
        } catch (e: Exception) {
            runOnUiThread { if (!isFinishing && !isDestroyed) { captureMotion.failure(); showSnackbar("แคปจอผิดพลาด: ${e.message}") } }
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap, fileName: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/GhostPush")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        contentResolver.openOutputStream(uri)?.use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return false
        } ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        }
        return true
    }

    private fun checkForUpdates(silent: Boolean) {
        lifecycleScope.launch {
            try {
                val installed = AppUpdater.installedVersion(this@MainActivity)
                if (!silent) showSnackbar("กำลังตรวจอัปเดต (v$installed)...")
                val release = AppUpdater.checkLatest(this@MainActivity)
                if (release == null) {
                    if (!silent) showSnackbar("กำลังใช้เวอร์ชันล่าสุด v$installed")
                    return@launch
                }
                showUpdateDialog(release, installed)
            } catch (e: Exception) {
                if (!silent) showSnackbar("ตรวจอัปเดตไม่สำเร็จ: ${e.message}")
            }
        }
    }

    private fun showUpdateDialog(release: AppRelease, installed: String) {
        val sizeMb = String.format(Locale.US, "%.1f", release.sizeBytes / (1024.0 * 1024.0))
        val msg = buildString {
            appendLine("เวอร์ชันปัจจุบัน: v$installed")
            appendLine("เวอร์ชันใหม่: v${release.version} ($sizeMb MB)")
            if (release.notes.isNotBlank()) {
                appendLine()
                append(release.notes.take(400))
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("พบอัปเดตใหม่ v${release.version}")
            .setMessage(msg)
            .setPositiveButton("ดาวน์โหลดและติดตั้ง") { _, _ ->
                downloadAndInstallUpdate(release)
            }
            .setNegativeButton("ไว้ทีหลัง", null)
            .show()
    }

    private fun downloadAndInstallUpdate(release: AppRelease) {
        lifecycleScope.launch {
            try {
                showSnackbar("กำลังดาวน์โหลด v${release.version}...")
                val apk = AppUpdater.downloadAndVerify(this@MainActivity, release) { pct ->
                    if (pct % 25 == 0) {
                        runOnUiThread { showSnackbar("กำลังดาวน์โหลด v${release.version}... ($pct%)") }
                    }
                }
                val launched = AppUpdater.launchInstaller(this@MainActivity, apk)
                if (!launched) {
                    showSnackbar("กรุณาเปิดสิทธิ์ติดตั้งแอปจากแหล่งนี้ แล้วกดตรวจอัปเดตอีกครั้ง")
                }
            } catch (e: Exception) {
                showSnackbar("อัปเดตไม่สำเร็จ: ${e.message}")
            }
        }
    }

    private fun showSnackbar(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        val lower = message.lowercase()
        val isError = lower.contains("ไม่สำเร็จ") || lower.contains("ผิดพลาด") || lower.contains("ว่างอยู่") || lower.contains("ไม่มี")
        val dotColor = when {
            isError -> R.color.semantic_err
            lower.contains("กำลัง") -> R.color.brand_submit
            else -> R.color.semantic_ok
        }
        val title = when {
            isError -> "แจ้งเตือน"
            lower.contains("บันทึกภาพ") -> "แคปหน้าจอสำเร็จ"
            lower.contains("กำลัง") -> "กำลังดำเนินการ"
            else -> "Ghost Push"
        }
        showInAppAlertSheet(
            isSuccess = !isError,
            title = title,
            body = message,
            actionLabel = actionLabel,
            dotColorRes = dotColor,
            onAction = onAction
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
