package com.phantom.ghostpush.data

import android.content.Context
import com.phantom.ghostpush.parser.ClipboardReportParser
import org.json.JSONArray
import org.json.JSONObject

enum class QueueStatus { PENDING, SENDING, RETRY_WAIT, FAILED }

data class QueuedPushJob(
    val idService: String,
    val timestampStr: String,
    val isoDate: String,
    val district: String,
    val account: String,
    val branch: String,
    val shopName: String,
    val matchedSkus: Int,
    val submitPayloadJson: String,
    val status: QueueStatus = QueueStatus.PENDING,
    val lastError: String = "",
    val attempts: Int = 0,
    val nextRetryAtMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
)

class PushQueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("ghost_push_queue", Context.MODE_PRIVATE)
    private val key = "jobs"

    @Synchronized
    fun list(): List<QueuedPushJob> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                QueuedPushJob(
                    idService = o.optString("idService"),
                    timestampStr = o.optString("timestampStr"),
                    isoDate = o.optString("isoDate"),
                    district = o.optString("district"),
                    account = o.optString("account"),
                    branch = o.optString("branch"),
                    shopName = o.optString("shopName"),
                    matchedSkus = o.optInt("matchedSkus"),
                    submitPayloadJson = o.optString("submitPayloadJson"),
                    status = runCatching { QueueStatus.valueOf(o.optString("status")) }
                        .getOrDefault(QueueStatus.PENDING),
                    lastError = o.optString("lastError"),
                    attempts = o.optInt("attempts"),
                    nextRetryAtMs = o.optLong("nextRetryAtMs", 0L),
                    createdAtMs = o.optLong("createdAtMs")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun enqueue(job: QueuedPushJob) {
        val current = list().filterNot { it.idService == job.idService }.toMutableList()
        current.add(job)
        save(current)
    }

    @Synchronized
    fun updateStatus(
        idService: String,
        status: QueueStatus,
        error: String = "",
        incrementAttempt: Boolean = false,
        nextRetryAtMs: Long = 0L
    ) {
        val updated = list().map { j ->
            if (j.idService == idService) {
                j.copy(
                    status = status,
                    lastError = error,
                    attempts = if (incrementAttempt) j.attempts + 1 else j.attempts,
                    nextRetryAtMs = nextRetryAtMs
                )
            } else j
        }
        save(updated)
    }

    @Synchronized
    fun scheduleRetry(idService: String, delayMs: Long, error: String) {
        updateStatus(
            idService = idService,
            status = QueueStatus.RETRY_WAIT,
            error = error,
            incrementAttempt = false,
            nextRetryAtMs = System.currentTimeMillis() + delayMs
        )
    }

    @Synchronized
    fun hasQueuedOrActive(isoDate: String, account: String, branch: String): Boolean {
        val wantAcc = ClipboardReportParser.canonicalAccount(account)
        val wantBr = ClipboardReportParser.branchKey(branch)
        return list().any { j ->
            j.status != QueueStatus.FAILED &&
                j.isoDate == isoDate &&
                ClipboardReportParser.canonicalAccount(j.account) == wantAcc &&
                ClipboardReportParser.branchKey(j.branch) == wantBr
        }
    }

    @Synchronized
    fun remove(idService: String) {
        save(list().filterNot { it.idService == idService })
    }

    @Synchronized
    fun resetStuckSendingToPending() {
        val fixed = list().map { j ->
            if (j.status == QueueStatus.SENDING || j.status == QueueStatus.RETRY_WAIT) {
                j.copy(status = QueueStatus.PENDING, nextRetryAtMs = 0L)
            } else j
        }
        save(fixed)
    }

    @Synchronized
    fun wakeWaitingRetries(): Boolean {
        var woke = false
        val fixed = list().map { j ->
            if (j.status == QueueStatus.RETRY_WAIT) {
                woke = true
                j.copy(status = QueueStatus.PENDING, nextRetryAtMs = 0L)
            } else j
        }
        if (woke) save(fixed)
        return woke
    }

    @Synchronized
    fun retryAllFailed() {
        val fixed = list().map { j ->
            if (j.status == QueueStatus.FAILED || j.status == QueueStatus.RETRY_WAIT) {
                j.copy(status = QueueStatus.PENDING, lastError = "", attempts = 0, nextRetryAtMs = 0L)
            } else j
        }
        save(fixed)
    }

    @Synchronized
    fun retryById(idService: String) {
        val fixed = list().map { j ->
            if (j.idService == idService) {
                j.copy(status = QueueStatus.PENDING, lastError = "", attempts = 0, nextRetryAtMs = 0L)
            } else j
        }
        save(fixed)
    }

    private fun save(jobs: List<QueuedPushJob>) {
        val arr = JSONArray()
        for (j in jobs) {
            arr.put(
                JSONObject()
                    .put("idService", j.idService)
                    .put("timestampStr", j.timestampStr)
                    .put("isoDate", j.isoDate)
                    .put("district", j.district)
                    .put("account", j.account)
                    .put("branch", j.branch)
                    .put("shopName", j.shopName)
                    .put("matchedSkus", j.matchedSkus)
                    .put("submitPayloadJson", j.submitPayloadJson)
                    .put("status", j.status.name)
                    .put("lastError", j.lastError)
                    .put("attempts", j.attempts)
                    .put("nextRetryAtMs", j.nextRetryAtMs)
                    .put("createdAtMs", j.createdAtMs)
            )
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
