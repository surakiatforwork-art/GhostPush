package com.phantom.ghostpush.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class PushRecord(
    val timestampMs: Long,
    val isoDate: String,
    val district: String,
    val account: String,
    val branch: String,
    val shopName: String,
    val matchedSkus: Int,
    val elapsedMs: Long,
    val success: Boolean
)

class PushHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("ghost_push_history", Context.MODE_PRIVATE)
    private val key = "records"

    fun list(): List<PushRecord> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                PushRecord(
                    timestampMs = o.optLong("timestampMs"),
                    isoDate = o.optString("isoDate"),
                    district = o.optString("district"),
                    account = o.optString("account"),
                    branch = o.optString("branch"),
                    shopName = o.optString("shopName"),
                    matchedSkus = o.optInt("matchedSkus"),
                    elapsedMs = o.optLong("elapsedMs"),
                    success = o.optBoolean("success")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun wasSentToday(isoDate: String, account: String, branch: String): Boolean {
        return list().any {
            it.success && it.isoDate == isoDate && it.account == account && it.branch == branch
        }
    }

    fun append(record: PushRecord) {
        val arr = JSONArray()
        arr.put(
            JSONObject()
                .put("timestampMs", record.timestampMs)
                .put("isoDate", record.isoDate)
                .put("district", record.district)
                .put("account", record.account)
                .put("branch", record.branch)
                .put("shopName", record.shopName)
                .put("matchedSkus", record.matchedSkus)
                .put("elapsedMs", record.elapsedMs)
                .put("success", record.success)
        )
        list().take(49).forEach { r ->
            arr.put(
                JSONObject()
                    .put("timestampMs", r.timestampMs)
                    .put("isoDate", r.isoDate)
                    .put("district", r.district)
                    .put("account", r.account)
                    .put("branch", r.branch)
                    .put("shopName", r.shopName)
                    .put("matchedSkus", r.matchedSkus)
                    .put("elapsedMs", r.elapsedMs)
                    .put("success", r.success)
            )
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
