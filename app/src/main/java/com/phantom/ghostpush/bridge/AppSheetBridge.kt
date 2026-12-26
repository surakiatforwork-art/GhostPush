package com.phantom.ghostpush.bridge

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class BridgeStatus(
    val hasSchema: Boolean = false,
    val hasSyncToken: Boolean = false,
    val syncToken: String = "",
    val appVersion: String = "",
    val columnCount: Int = 0,
    val sessionUserLogin: String = ""
)

class AppSheetBridge(
    @Volatile private var onStatus: ((BridgeStatus) -> Unit)? = null
) : WebExtension.PortDelegate {

    @Volatile
    private var port: WebExtension.Port? = null
    @Volatile
    var lastStatus: BridgeStatus = BridgeStatus()
        private set
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    val isConnected: Boolean get() = port != null

    fun setStatusListener(listener: (BridgeStatus) -> Unit) {
        onStatus = listener
        if (lastStatus.hasSchema || lastStatus.hasSyncToken || lastStatus.sessionUserLogin.isNotEmpty()) {
            listener(lastStatus)
        }
    }

    fun clearStatusListener(expected: ((BridgeStatus) -> Unit)? = null) {
        if (expected == null || onStatus === expected) {
            onStatus = null
        }
    }

    fun resetLastStatus() {
        lastStatus = BridgeStatus()
    }

    fun attachPort(newPort: WebExtension.Port) {
        port = newPort
        newPort.setDelegate(this)
    }

    suspend fun pingStatus() {
        runCatching { sendCommand("getStatus", null, timeoutMs = 4_000L) }
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val obj = when (message) {
            is JSONObject -> message
            else -> return
        }
        if (obj.optString("type") == "status") {
            val p = obj.optJSONObject("payload") ?: return
            val status = BridgeStatus(
                hasSchema = p.optBoolean("hasSchema", false),
                hasSyncToken = p.optBoolean("hasSyncToken", false),
                syncToken = p.optString("syncToken", ""),
                appVersion = p.optString("appVersion", ""),
                columnCount = p.optInt("columnCount", 0),
                sessionUserLogin = p.optString("sessionUserLogin", "")
            )
            lastStatus = status
            onStatus?.invoke(status)
            return
        }
        val reqId = obj.optString("reqId")
        if (reqId.isNotEmpty()) {
            pending.remove(reqId)?.complete(obj)
        }
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (this.port === port) {
            this.port = null
        }
        pending.values.forEach { it.completeExceptionally(IllegalStateException("WebExtension disconnected")) }
        pending.clear()
    }

    suspend fun getLiveContext(appAccount: String = "", branchCode: String = ""): JSONObject {
        val req = JSONObject()
            .put("appAccount", appAccount)
            .put("branchCode", branchCode)
        val resp = sendCommand("getContext", req, timeoutMs = 30_000L)
        if (!resp.isNull("error") && resp.optString("error").isNotEmpty()) {
            throw IllegalStateException(resp.optString("error"))
        }
        return resp.optJSONObject("payload")
            ?: throw IllegalStateException("ไม่ได้รับข้อมูล schema จากหน้า AppSheet")
    }

    suspend fun previewRow(row: org.json.JSONArray, idService: String): JSONObject {
        val req = JSONObject()
            .put("row", row)
            .put("idService", idService)
        val resp = sendCommand("previewRow", req, timeoutMs = 15_000L)
        if (!resp.isNull("error") && resp.optString("error").isNotEmpty()) {
            throw IllegalStateException(resp.optString("error"))
        }
        return resp.optJSONObject("payload") ?: JSONObject().put("ok", false)
    }

    suspend fun closePreview(): Boolean {
        val resp = runCatching { sendCommand("closePreview", null, timeoutMs = 3_000L) }.getOrNull()
        return resp?.optJSONObject("payload")?.optBoolean("closed", false) == true
    }

    suspend fun invalidateToken(): Boolean {
        val resp = runCatching { sendCommand("invalidateToken", null, timeoutMs = 5_000L) }.getOrNull()
        return resp?.optJSONObject("payload")?.optBoolean("ok", false) == true
    }

    suspend fun clearWebCache(): Boolean {
        val resp = runCatching { sendCommand("clearWebCache", null, timeoutMs = 6_000L) }.getOrNull()
        return resp?.optJSONObject("payload")?.optBoolean("ok", false) == true
    }

    suspend fun submitRow(payload: JSONObject): JSONObject {
        val resp = sendCommand("submitRow", payload, timeoutMs = 310_000L)
        if (!resp.isNull("error") && resp.optString("error").isNotEmpty()) {
            throw IllegalStateException(resp.optString("error"))
        }
        return resp.optJSONObject("payload")
            ?: throw IllegalStateException("ไม่ได้รับผลตอบกลับการบันทึกจาก AppSheet")
    }

    private suspend fun sendCommand(cmd: String, payload: JSONObject?, timeoutMs: Long): JSONObject {
        val p = port ?: throw IllegalStateException("กรุณาเปิดแท็บ AppSheet และรอหน้าเว็บโหลดสักครู่ครับ")
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<JSONObject>()
        pending[reqId] = deferred
        val msg = JSONObject()
            .put("reqId", reqId)
            .put("cmd", cmd)
            .put("payload", payload ?: JSONObject.NULL)
        p.postMessage(msg)
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(reqId)
        }
    }
}

class NativeMessageDelegateImpl(
    private val bridge: AppSheetBridge
) : WebExtension.MessageDelegate {
    override fun onConnect(port: WebExtension.Port) {
        bridge.attachPort(port)
    }

    override fun onMessage(
        nativeApp: String,
        message: Any,
        sender: WebExtension.MessageSender
    ): GeckoResult<Any>? = null
}
