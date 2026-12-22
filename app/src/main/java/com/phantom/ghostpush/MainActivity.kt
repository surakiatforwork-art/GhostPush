package com.phantom.ghostpush

import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.phantom.ghostpush.bridge.AppSheetBridge
import com.phantom.ghostpush.bridge.BridgeStatus
import com.phantom.ghostpush.bridge.NativeMessageDelegateImpl
import com.phantom.ghostpush.bridge.PushForegroundService
import com.phantom.ghostpush.data.DraftState
import com.phantom.ghostpush.data.PushHistoryStore
import com.phantom.ghostpush.data.PushQueueStore
import com.phantom.ghostpush.data.PushRecord
import com.phantom.ghostpush.data.QueueStatus
import com.phantom.ghostpush.data.QueuedPushJob
import com.phantom.ghostpush.data.SessionStateStore
import com.phantom.ghostpush.data.SheetCacheRepository
import com.phantom.ghostpush.parser.ClipboardReportParser
import com.phantom.ghostpush.parser.ParsedStoreReport
import com.phantom.ghostpush.parser.PayloadBuilder
import com.phantom.ghostpush.update.AppRelease
import com.phantom.ghostpush.update.AppUpdater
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

    private lateinit var tvStatusBadge: TextView
    private lateinit var tvSubStatus: TextView
    private lateinit var panelPush: View
    private lateinit var panelAppSheet: View
    private lateinit var cardPreview: MaterialCardView
    private lateinit var tvStoreAccount: TextView
    private lateinit var tvStoreDate: TextView
    private lateinit var tvStoreTitle: TextView
    private lateinit var tvStoreMeta: TextView
    private lateinit var tvSummaryLine: TextView
    private lateinit var tvWarning: TextView
    private lateinit var chipGroupFilter: ChipGroup
    private lateinit var chipOrders: Chip
    private lateinit var chipAll: Chip
    private lateinit var chipAvailable: Chip
    private lateinit var chipAbsent: Chip
    private lateinit var containerSkuList: LinearLayout
    private lateinit var btnSend: MaterialButton
    private lateinit var tvResult: TextView
    private lateinit var cardQueue: MaterialCardView
    private lateinit var tvQueueHeader: TextView
    private lateinit var tvQueueBody: TextView
    private lateinit var btnRetryQueue: MaterialButton
    private lateinit var tvHistory: TextView
    private lateinit var bottomNav: BottomNavigationView

    private var bridgeStatus = BridgeStatus()
    private var currentReport: ParsedStoreReport? = null
    private var currentGps: String = ""
    private var currentGpsSource: String = ""
    private var pendingDeepLink: PendingDeepLink? = null
    @Volatile
    private var queueWorkerRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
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
        sessionStore = SessionStateStore(this)
        bridge = AppSheetBridge { status ->
            if (status.syncToken.isNotEmpty()) sessionStore.savedSyncToken = status.syncToken
            if (status.appVersion.isNotEmpty()) sessionStore.savedAppVersion = status.appVersion
            runOnUiThread {
                bridgeStatus = status
                updateStatusHeader()
                if (status.hasSchema && (status.hasSyncToken || sessionStore.savedSyncToken.isNotEmpty())) {
                    processQueueIfIdle()
                }
            }
        }

        bindViews()
        setupGeckoView()
        setupActions()
        updateStatusHeader()
        renderQueue()
        renderHistory()

        // Restore last active tab (unless opened via deep link)
        val isDeepLink = intent?.data?.scheme == "ghostpush"
        if (!isDeepLink && sessionStore.lastTabIsAppSheet) {
            bottomNav.selectedItemId = R.id.nav_appsheet
        }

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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android 10+ requires window focus to read ClipboardManager for fallback Deep Links
        if (hasFocus && pendingDeepLink != null) {
            val dl = pendingDeepLink
            pendingDeepLink = null
            if (dl != null) consumeDeepLink(dl)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (uri.scheme != "ghostpush" || uri.host != "push") return
        bottomNav.selectedItemId = R.id.nav_push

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
            // Fallback mode from CVS: text is in Clipboard, wait for window focus to read it cleanly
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
            showResult("รับ Deep Link แล้ว แต่ไม่พบข้อความรายงานใน Clipboard", R.color.semantic_warn)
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
                    showResult("โหลดฐานข้อมูล SKU ไม่สำเร็จ: ${e.message}", R.color.semantic_err)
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
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        tvSubStatus = findViewById(R.id.tvSubStatus)
        panelPush = findViewById(R.id.panelPush)
        panelAppSheet = findViewById(R.id.panelAppSheet)
        cardPreview = findViewById(R.id.cardPreview)
        tvStoreAccount = findViewById(R.id.tvStoreAccount)
        tvStoreDate = findViewById(R.id.tvStoreDate)
        tvStoreTitle = findViewById(R.id.tvStoreTitle)
        tvStoreMeta = findViewById(R.id.tvStoreMeta)
        tvSummaryLine = findViewById(R.id.tvSummaryLine)
        tvWarning = findViewById(R.id.tvWarning)
        chipGroupFilter = findViewById(R.id.chipGroupFilter)
        chipOrders = findViewById(R.id.chipOrders)
        chipAll = findViewById(R.id.chipAll)
        chipAvailable = findViewById(R.id.chipAvailable)
        chipAbsent = findViewById(R.id.chipAbsent)
        containerSkuList = findViewById(R.id.containerSkuList)
        btnSend = findViewById(R.id.btnSend)
        tvResult = findViewById(R.id.tvResult)
        cardQueue = findViewById(R.id.cardQueue)
        tvQueueHeader = findViewById(R.id.tvQueueHeader)
        tvQueueBody = findViewById(R.id.tvQueueBody)
        btnRetryQueue = findViewById(R.id.btnRetryQueue)
        tvHistory = findViewById(R.id.tvHistory)
        bottomNav = findViewById(R.id.bottomNav)
        webProgressBar = findViewById(R.id.webProgressBar)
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

        // Persist last AppSheet URL & handle OAuth / in-app redirects smoothly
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
                // Keep OAuth / target=_blank popups inside the same persistent session
                session.loadUri(uri)
                return GeckoResult.fromValue(null)
            }
        }

        // Native dialogs for JS alert/confirm/select dropdowns so AppSheet touch UX works reliably
        geckoSession.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                runOnUiThread {
                    AlertDialog.Builder(this@MainActivity)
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
                    AlertDialog.Builder(this@MainActivity)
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
                    AlertDialog.Builder(this@MainActivity)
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

        // Auto-recover if Android kills or crashes GeckoView's background tab process
        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) {
                runOnUiThread {
                    toast("กำลังกู้คืนหน้า AppSheet...")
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

        // Smooth top progress bar for AppSheet tab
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

        // Allow persistent storage & standard web permissions inside AppSheet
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

    private fun setupActions() {
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_push -> {
                    panelPush.visibility = View.VISIBLE
                    panelAppSheet.visibility = View.GONE
                    sessionStore.lastTabIsAppSheet = false
                    true
                }
                R.id.nav_appsheet -> {
                    panelPush.visibility = View.GONE
                    panelAppSheet.visibility = View.VISIBLE
                    sessionStore.lastTabIsAppSheet = true
                    true
                }
                else -> false
            }
        }

        findViewById<MaterialButton>(R.id.btnWebBack).setOnClickListener {
            geckoSession.goBack()
        }
        findViewById<MaterialButton>(R.id.btnWebReload).setOnClickListener {
            geckoSession.reload()
            toast("กำลังรีโหลดหน้า AppSheet")
        }
        findViewById<MaterialButton>(R.id.btnWebCapture).setOnClickListener {
            captureAppSheetOnly()
        }
        findViewById<MaterialButton>(R.id.btnRefreshCache).setOnClickListener {
            refreshCache(silent = false)
        }
        findViewById<MaterialButton>(R.id.btnCheckUpdate).setOnClickListener {
            checkForUpdates(silent = false)
        }
        findViewById<MaterialButton>(R.id.btnPaste).setOnClickListener {
            pasteAndParse()
        }
        btnSend.setOnClickListener {
            confirmAndSendCurrentReport()
        }
        findViewById<MaterialButton>(R.id.btnClearTop).setOnClickListener {
            clearCurrentReport(showToast = true)
        }
        findViewById<MaterialButton>(R.id.btnClearBottom).setOnClickListener {
            clearCurrentReport(showToast = true)
        }
        btnRetryQueue.setOnClickListener {
            queueStore.list()
                .filter { it.status == QueueStatus.FAILED }
                .forEach { queueStore.updateStatus(it.idService, QueueStatus.PENDING, "") }
            renderQueue()
            processQueueIfIdle()
        }
        chipGroupFilter.setOnCheckedStateChangeListener { _, _ ->
            currentReport?.let { renderSkuReviewList(it) }
        }
    }

    private fun updateStatusHeader() {
        val hasToken = bridgeStatus.hasSyncToken || sessionStore.savedSyncToken.isNotEmpty()
        val ready = bridgeStatus.hasSchema && hasToken
        tvStatusBadge.text = when {
            ready -> "พร้อมส่ง"
            bridgeStatus.hasSchema -> "รอ Sync"
            else -> "รอเชื่อมต่อ"
        }
        val colorRes = when {
            ready -> R.color.semantic_ok
            bridgeStatus.hasSchema -> R.color.semantic_warn
            else -> R.color.ink_secondary
        }
        tvStatusBadge.setTextColor(ContextCompat.getColor(this, colorRes))

        val schemaText = if (bridgeStatus.hasSchema) "${bridgeStatus.columnCount} ช่อง" else "ยังไม่เชื่อมต่อ"
        tvSubStatus.text = "AppSheet: $schemaText  ·  ฐานพิกัด ${cacheRepo.locationCount} ร้าน"
    }

    private fun refreshCache(silent: Boolean) {
        lifecycleScope.launch {
            try {
                if (!silent) showResult("กำลังอัปเดตฐานข้อมูลพิกัดและ SKU...", R.color.ink_secondary)
                val res = cacheRepo.refreshFromGoogleSheets()
                updateStatusHeader()
                if (!silent) {
                    val srcTag = if (res.mappingFromRemote) "GitHub" else "ในเครื่อง"
                    showResult(
                        "อัปเดตเรียบร้อย: พิกัด ${res.locationCount} ร้าน · SKU ${res.skuNameCount} · Mapping ${res.mappingRowCount} ($srcTag)",
                        R.color.semantic_ok
                    )
                }
            } catch (e: Exception) {
                showResult("อัปเดตไม่สำเร็จ: ${e.message}", R.color.semantic_err)
            }
        }
    }

    private fun readClipboardText(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
    }

    private fun clearCurrentReport(showToast: Boolean = true) {
        currentReport = null
        currentGps = ""
        currentGpsSource = ""
        sessionStore.clearDraft()
        containerSkuList.removeAllViews()
        cardPreview.visibility = View.GONE
        if (showToast) {
            tvResult.visibility = View.GONE
            toast("ล้างข้อมูลที่แสดงอยู่แล้ว")
        }
    }

    private fun confirmAndSendCurrentReport() {
        val report = currentReport ?: return
        val gps = currentGps
        if (gps.isEmpty()) {
            showResult("ไม่มีพิกัด GPS สำหรับร้านนี้", R.color.semantic_err)
            return
        }
        val dupNote = if (historyStore.wasSentToday(report.isoDate, report.account, report.rawBranch)) {
            "\n\nคำเตือน: ร้านนี้เคยส่งสำเร็จแล้วในวันที่ ${report.isoDate}"
        } else ""

        val skippedNote = if (report.hasBlockingUnmappedOrders) {
            val items = report.unmappedLines
                .filter { it.section == "order" && (it.rawValue.toIntOrNull() ?: 0) > 0 }
                .joinToString("\n• ", prefix = "• ") { "${it.rawLabel} (${it.rawValue} ชิ้น)" }
            "\n\nรายการที่ยังไม่มีช่องใน AppSheet (จะถูกข้าม):\n$items"
        } else ""

        val msg = buildString {
            appendLine("ร้าน: ${report.account} ${report.rawBranch} ${report.shopName}".trim())
            appendLine("วันที่: ${report.isoDate}")
            appendLine("พิกัด: $gps")
            appendLine("มีสินค้า: ${report.availableCount} รายการ")
            append("สั่งเพิ่ม: ${report.positiveOrderCount} รายการ (${report.totalOrderPieces} ชิ้น)")
            append(skippedNote)
            append(dupNote)
        }

        AlertDialog.Builder(this)
            .setTitle("ยืนยันส่งข้อมูลเข้า AppSheet")
            .setMessage(msg)
            .setPositiveButton("ยืนยันส่งข้อมูล") { _, _ ->
                sendCurrentReport()
            }
            .setNegativeButton("ยกเลิก", null)
            .show()
    }

    private fun pasteAndParse() {
        val text = readClipboardText()
        if (text.isEmpty()) {
            showResult("Clipboard ว่างอยู่ กรุณาคัดลอกรายงานร้านก่อน", R.color.semantic_warn)
            return
        }
        if (cacheRepo.skuNameCount == 0) {
            showResult("ยังไม่มีฐานข้อมูล SKU กรุณากด 'อัปเดตฐานข้อมูล' ก่อน", R.color.semantic_warn)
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

            tvStoreAccount.text = report.account
            tvStoreDate.text = report.isoDate
            tvStoreTitle.text = "${report.rawBranch} ${report.shopName}".trim()
            tvStoreMeta.text = buildString {
                if (report.storeType.isNotEmpty()) append("${report.storeType} · ")
                append("${report.locationMode}\n")
                append("พิกัด: ${gps.ifEmpty { "ไม่พบพิกัด" }} ($gpsSrc)")
            }
            tvSummaryLine.text =
                "มีสินค้า ${report.availableCount}  ·  สั่งเพิ่ม ${report.positiveOrderCount} รายการ (${report.totalOrderPieces} ชิ้น)"

            val allKeys = (report.skuChecks.keys + report.orderQuantities.keys).toSet()
            val absentCount = allKeys.count { report.skuChecks[it] != true }
            chipOrders.text = "สั่งเพิ่ม (${report.positiveOrderCount})"
            chipAll.text = "ทั้งหมด (${allKeys.size})"
            chipAvailable.text = "มีสินค้า (${report.availableCount})"
            chipAbsent.text = "ไม่มี ($absentCount)"

            if (report.positiveOrderCount > 0) chipOrders.isChecked = true
            else chipAll.isChecked = true

            renderSkuReviewList(report)

            val warnings = mutableListOf<String>()
            if (gps.isEmpty()) warnings.add("ไม่พบพิกัดสาขานี้ กรุณาแนบพิกัดท้ายข้อความหรืออัปเดตฐานข้อมูล")
            if (report.hasBlockingUnmappedOrders) {
                val names = report.unmappedLines
                    .filter { it.section == "order" && (it.rawValue.toIntOrNull() ?: 0) > 0 }
                    .joinToString(", ") { "${it.rawLabel} (${it.rawValue} ชิ้น)" }
                warnings.add("สินค้าที่ยังไม่มีช่องใน AppSheet (จะถูกข้ามเมื่อส่ง): $names")
            } else if (report.unmappedLines.isNotEmpty()) {
                val names = report.unmappedLines.joinToString(", ") { it.rawLabel }
                warnings.add("ข้ามสินค้าที่ยังไม่มีในระบบ (ยอดสั่ง 0): $names")
            }
            if (historyStore.wasSentToday(report.isoDate, report.account, report.rawBranch)) {
                warnings.add("ร้านนี้เคยส่งสำเร็จแล้วในวันที่ ${report.isoDate}")
            }

            if (warnings.isNotEmpty()) {
                tvWarning.visibility = View.VISIBLE
                tvWarning.text = warnings.joinToString("\n")
            } else {
                tvWarning.visibility = View.GONE
            }

            btnSend.isEnabled = gps.isNotEmpty()
            btnSend.text = "ส่งข้อมูลเข้า AppSheet"
            cardPreview.visibility = View.VISIBLE
            tvResult.visibility = View.GONE
        } catch (e: Exception) {
            cardPreview.visibility = View.GONE
            showResult("ไม่สามารถอ่านข้อมูลได้: ${e.message}", R.color.semantic_err)
        }
    }

    private fun renderSkuReviewList(report: ParsedStoreReport) {
        containerSkuList.removeAllViews()
        val allIds = (report.skuChecks.keys + report.orderQuantities.keys).toList()
        val checkedId = chipGroupFilter.checkedChipId
        val filtered = allIds.filter { id ->
            val avail = report.skuChecks[id] == true
            val qty = report.orderQuantities[id] ?: 0
            when (checkedId) {
                R.id.chipOrders -> qty > 0
                R.id.chipAvailable -> avail
                R.id.chipAbsent -> !avail
                else -> true
            }
        }

        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = "ไม่มีรายการในตัวกรองนี้"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_muted))
                textSize = 12f
                setPadding(4, 12, 4, 12)
            }
            containerSkuList.addView(empty)
            return
        }

        val inflater = LayoutInflater.from(this)
        val colorOk = ContextCompat.getColor(this, R.color.semantic_ok)
        val colorMuted = ContextCompat.getColor(this, R.color.ink_muted)
        val colorPrimary = ContextCompat.getColor(this, R.color.ink_primary)

        for (id in filtered) {
            val row = inflater.inflate(R.layout.item_sku_row, containerSkuList, false)
            val tvName = row.findViewById<TextView>(R.id.tvSkuName)
            val tvStatus = row.findViewById<TextView>(R.id.tvSkuStatus)
            val tvQty = row.findViewById<TextView>(R.id.tvSkuQty)

            val avail = report.skuChecks[id] == true
            val qty = report.orderQuantities[id] ?: 0
            tvName.text = report.skuDisplayNames[id] ?: id
            tvStatus.text = if (avail) "มีสินค้า" else "ไม่เคยมีสินค้าชนิดนี้ขาย"
            tvStatus.setTextColor(if (avail) colorOk else colorMuted)
            tvQty.text = if (qty > 0) "$qty ชิ้น" else "0"
            tvQty.setTextColor(if (qty > 0) colorPrimary else colorMuted)

            containerSkuList.addView(row)
        }
    }

    private fun sendCurrentReport() {
        val report = currentReport ?: return
        val gps = currentGps
        if (gps.isEmpty()) {
            showResult("ไม่มีพิกัด GPS สำหรับร้านนี้", R.color.semantic_err)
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
                    allowUnmapped = false,
                    idServiceOverride = lockedIdService,
                    timestampOverride = lockedTimestamp
                )

                if (built.unknownSkuColumns.isNotEmpty()) {
                    throw IllegalStateException(
                        "พบคอลัมน์ SKU ใหม่ใน AppSheet ที่ยังไม่รู้จัก: ${built.unknownSkuColumns.joinToString(", ")}"
                    )
                }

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

                // Insert optimistic row into AppSheet local table and open Detail immediately for screenshot!
                val previewRes = runCatching { bridge.previewRow(built.row, lockedIdService) }.getOrNull()
                if (previewRes?.optBoolean("ok", false) == true) {
                    bottomNav.selectedItemId = R.id.nav_appsheet
                    toast("แสดงหน้ารายละเอียดแล้ว แคปจอได้ทันที — กำลังส่งขึ้นเซิร์ฟเวอร์เบื้องหลัง")
                } else {
                    showResult(
                        "เข้าคิวส่งเบื้องหลังแล้ว · ${report.rawBranch} ${report.shopName} (กำลังส่งขึ้น AppSheet)",
                        R.color.ink_secondary
                    )
                }

                processQueueIfIdle()
            } catch (e: Exception) {
                showResult("เตรียมข้อมูลไม่สำเร็จ: ${e.message}", R.color.semantic_err)
            } finally {
                btnSend.text = "ส่งข้อมูลเข้า AppSheet"
                btnSend.isEnabled = true
            }
        }
    }

    private fun processQueueIfIdle() {
        if (queueWorkerRunning) return
        val pendingJobs = queueStore.list().filter { it.status == QueueStatus.PENDING }
        if (pendingJobs.isEmpty()) {
            PushForegroundService.stop(this)
            return
        }
        queueWorkerRunning = true

        lifecycleScope.launch {
            try {
                while (true) {
                    val next = queueStore.list().firstOrNull { it.status == QueueStatus.PENDING } ?: break
                    val total = queueStore.list().count { it.status != QueueStatus.FAILED }
                    queueStore.updateStatus(next.idService, QueueStatus.SENDING, "", incrementAttempt = true)
                    renderQueue()

                    val t0 = System.currentTimeMillis()
                    PushForegroundService.startOrUpdate(
                        this@MainActivity,
                        "Ghost Push · กำลังส่งข้อมูล",
                        "${next.account} ${next.branch} ${next.shopName} (รอคิว $total ร้าน)"
                    )

                    val tickJob = lifecycleScope.launch {
                        while (true) {
                            delay(2000L)
                            val sec = (System.currentTimeMillis() - t0) / 1000L
                            PushForegroundService.startOrUpdate(
                                this@MainActivity,
                                "Ghost Push · กำลังส่ง (${sec} วิ)",
                                "${next.account} ${next.branch} ${next.shopName}"
                            )
                            renderQueue(activeElapsedSec = sec)
                        }
                    }

                    try {
                        val payload = JSONObject(next.submitPayloadJson)
                        if (payload.optString("fallbackSyncToken").isBlank() && sessionStore.savedSyncToken.isNotEmpty()) {
                            payload.put("fallbackSyncToken", sessionStore.savedSyncToken)
                        }
                        val res = bridge.submitRow(payload)
                        tickJob.cancel()
                        val elapsed = System.currentTimeMillis() - t0
                        val ok = res.optBoolean("success", false)

                        if (ok) {
                            queueStore.remove(next.idService)
                            historyStore.append(
                                PushRecord(
                                    timestampMs = System.currentTimeMillis(),
                                    isoDate = next.isoDate,
                                    district = next.district,
                                    account = next.account,
                                    branch = next.branch,
                                    shopName = next.shopName,
                                    matchedSkus = next.matchedSkus,
                                    elapsedMs = elapsed,
                                    success = true
                                )
                            )
                            val secStr = String.format(Locale.US, "%.1f", elapsed / 1000.0)
                            showResult(
                                "บันทึกสำเร็จ · ${next.branch} ${next.shopName} (${next.matchedSkus} SKU, ${secStr} วิ)",
                                R.color.semantic_ok
                            )
                            PushForegroundService.showAlert(
                                this@MainActivity,
                                "ส่งข้อมูลสำเร็จ",
                                "${next.account} ${next.branch} ${next.shopName} (${secStr} วินาที)"
                            )
                        } else {
                            val err = "HTTP ${res.optInt("httpStatus")}: ${res.optString("errorDescription")}"
                            queueStore.updateStatus(next.idService, QueueStatus.FAILED, err)
                            PushForegroundService.showAlert(
                                this@MainActivity,
                                "ส่งข้อมูลไม่สำเร็จ — แตะเพื่อส่งซ้ำ",
                                "${next.branch} ${next.shopName}: $err"
                            )
                        }
                    } catch (e: Exception) {
                        tickJob.cancel()
                        val isTimeout = e is TimeoutCancellationException || e.message == "TIMEOUT_SUBMIT"
                        val errMsg = if (isTimeout) {
                            "หมดเวลารอ 5 นาที (กรุณาเช็ก Sync ใน AppSheet ก่อนกดส่งซ้ำ)"
                        } else {
                            e.message ?: "เกิดข้อผิดพลาด"
                        }
                        queueStore.updateStatus(next.idService, QueueStatus.FAILED, errMsg)
                        PushForegroundService.showAlert(
                            this@MainActivity,
                            "ส่งข้อมูลไม่สำเร็จ — แตะเพื่อตรวจสอบ",
                            "${next.branch} ${next.shopName}: $errMsg"
                        )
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
            }
        }
    }

    private fun renderQueue(activeElapsedSec: Long? = null) {
        val jobs = queueStore.list()
        if (jobs.isEmpty()) {
            cardQueue.visibility = View.GONE
            return
        }
        cardQueue.visibility = View.VISIBLE
        val hasFailed = jobs.any { it.status == QueueStatus.FAILED }
        btnRetryQueue.visibility = if (hasFailed) View.VISIBLE else View.GONE
        tvQueueHeader.text = "คิวส่งข้อมูลเบื้องหลัง (${jobs.size} ร้าน)"
        tvQueueBody.text = jobs.joinToString("\n") { j ->
            val st = when (j.status) {
                QueueStatus.SENDING -> if (activeElapsedSec != null) "กำลังส่ง (${activeElapsedSec} วิ)" else "กำลังส่ง..."
                QueueStatus.PENDING -> "รอคิวส่ง"
                QueueStatus.FAILED -> "ไม่สำเร็จ: ${j.lastError}"
            }
            "${j.account} ${j.branch} ${j.shopName} · $st"
        }
    }

    private fun showResult(message: String, colorRes: Int) {
        tvResult.visibility = View.VISIBLE
        tvResult.text = message
        tvResult.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun renderHistory() {
        val records = historyStore.list().take(10)
        if (records.isEmpty()) {
            tvHistory.text = "ยังไม่มีรายการ"
            return
        }
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        tvHistory.text = records.joinToString("\n") { r ->
            val state = if (r.success) "สำเร็จ" else "ไม่สำเร็จ"
            "${fmt.format(Date(r.timestampMs))}  ·  ${r.account} ${r.branch} ${r.shopName}  ·  $state (${r.elapsedMs} ms)"
        }
    }

    private fun captureAppSheetOnly() {
        if (panelAppSheet.visibility != View.VISIBLE) {
            toast("กรุณาเปิดแท็บ AppSheet ก่อน")
            return
        }
        geckoView.capturePixels().accept(
            { bitmap ->
                if (bitmap == null) {
                    runOnUiThread { toast("แคปจอไม่สำเร็จ") }
                    return@accept
                }
                try {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val name = "appsheet_$stamp.png"
                    val saved = saveBitmapToGallery(bitmap, name)
                    runOnUiThread {
                        if (saved) toast("บันทึกรูปแล้ว: Pictures/GhostPush/$name")
                        else toast("บันทึกรูปไม่สำเร็จ")
                    }
                } catch (e: Exception) {
                    runOnUiThread { toast("แคปจอผิดพลาด: ${e.message}") }
                }
            },
            { err ->
                runOnUiThread { toast("แคปจอไม่สำเร็จ: ${err?.message ?: err}") }
            }
        )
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
                if (!silent) showResult("กำลังตรวจสอบอัปเดต (ปัจจุบัน v$installed)...", R.color.ink_secondary)
                val release = AppUpdater.checkLatest(this@MainActivity)
                if (release == null) {
                    if (!silent) showResult("ใช้งานเวอร์ชันล่าสุดแล้ว (v$installed)", R.color.semantic_ok)
                    return@launch
                }
                showUpdateDialog(release, installed)
            } catch (e: Exception) {
                if (!silent) showResult("ตรวจสอบอัปเดตไม่สำเร็จ: ${e.message}", R.color.semantic_err)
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
        AlertDialog.Builder(this)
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
                showResult("กำลังดาวน์โหลด Ghost Push v${release.version}... (0%)", R.color.ink_secondary)
                val apk = AppUpdater.downloadAndVerify(this@MainActivity, release) { pct ->
                    runOnUiThread {
                        showResult("กำลังดาวน์โหลด Ghost Push v${release.version}... ($pct%)", R.color.ink_secondary)
                    }
                }
                showResult("ดาวน์โหลดและตรวจสอบ SHA-256 สำเร็จ กำลังเปิดตัวติดตั้ง...", R.color.semantic_ok)
                val launched = AppUpdater.launchInstaller(this@MainActivity, apk)
                if (!launched) {
                    showResult(
                        "กรุณาเปิดสิทธิ์ 'อนุญาตให้ติดตั้งแอปจากแหล่งนี้' แล้วกด 'ตรวจอัปเดต' อีกครั้ง",
                        R.color.semantic_warn
                    )
                }
            } catch (e: Exception) {
                showResult("อัปเดตไม่สำเร็จ: ${e.message}", R.color.semantic_err)
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
