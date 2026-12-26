package com.phantom.ghostpush.data

import android.content.Context
import com.phantom.ghostpush.parser.ClipboardReportParser
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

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

    companion object {
        const val RETENTION_DAYS = 14

        fun cutoffIsoDate(daysBack: Int = RETENTION_DAYS - 1, nowMs: Long = System.currentTimeMillis()): String {
            val tz = TimeZone.getTimeZone("Asia/Bangkok")
            val cal = Calendar.getInstance(tz).apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, -daysBack)
            }
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
            return fmt.format(cal.time)
        }

        fun pruneOlderThan(records: List<PushRecord>, days: Int = RETENTION_DAYS, nowMs: Long = System.currentTimeMillis()): List<PushRecord> {
            val cutoff = cutoffIsoDate(daysBack = (days - 1).coerceAtLeast(0), nowMs = nowMs)
            return records.filter { r ->
                val day = r.isoDate.trim()
                if (day.length == 10 && day[4] == '-' && day[7] == '-') {
                    day >= cutoff
                } else {
                    (nowMs - r.timestampMs) <= days * 86_400_000L
                }
            }
        }

        fun groupByDateDesc(records: List<PushRecord>): LinkedHashMap<String, List<PushRecord>> {
            val sorted = records.sortedWith(
                compareByDescending<PushRecord> { it.isoDate }
                    .thenByDescending { it.timestampMs }
            )
            val grouped = LinkedHashMap<String, MutableList<PushRecord>>()
            for (r in sorted) {
                val dayKey = r.isoDate.ifBlank { "ไม่ระบุวันที่" }
                grouped.getOrPut(dayKey) { mutableListOf() }.add(r)
            }
            val result = LinkedHashMap<String, List<PushRecord>>()
            for ((k, v) in grouped) result[k] = v
            return result
        }
    }

    fun list(): List<PushRecord> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        val parsed = try {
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
        val pruned = pruneOlderThan(parsed, RETENTION_DAYS)
        if (pruned.size != parsed.size) {
            save(pruned)
        }
        return pruned
    }

    fun wasSentToday(isoDate: String, account: String, branch: String): Boolean {
        val wantAcc = ClipboardReportParser.canonicalAccount(account)
        val wantBr = ClipboardReportParser.branchKey(branch)
        return list().any { r ->
            r.success &&
                r.isoDate == isoDate &&
                ClipboardReportParser.canonicalAccount(r.account) == wantAcc &&
                ClipboardReportParser.branchKey(r.branch) == wantBr
        }
    }

    fun append(record: PushRecord) {
        val current = pruneOlderThan(list() + record, RETENTION_DAYS)
            .sortedByDescending { it.timestampMs }
        save(current)
    }

    private fun save(records: List<PushRecord>) {
        val arr = JSONArray()
        for (r in records) {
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
