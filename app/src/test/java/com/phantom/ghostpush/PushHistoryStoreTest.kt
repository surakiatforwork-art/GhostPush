package com.phantom.ghostpush

import com.phantom.ghostpush.data.PushHistoryStore
import com.phantom.ghostpush.data.PushRecord
import org.junit.Assert.assertEquals
import org.junit.Test

class PushHistoryStoreTest {

    private fun rec(isoDate: String, ts: Long, branch: String) = PushRecord(
        timestampMs = ts,
        isoDate = isoDate,
        district = "CVSE20",
        account = "7-ELEVEN",
        branch = branch,
        shopName = "สาขา $branch",
        matchedSkus = 47,
        elapsedMs = 1500,
        success = true
    )

    @Test
    fun groupsByDateDescendingWithout15ItemLimit() {
        val records = (1..20).map { i ->
            val day = if (i <= 16) "2026-12-26" else "2026-12-25"
            rec(day, 1000L + i, i.toString().padStart(5, '0'))
        }
        val grouped = PushHistoryStore.groupByDateDesc(records)
        assertEquals(listOf("2026-12-26", "2026-12-25"), grouped.keys.toList())
        assertEquals(16, grouped["2026-12-26"]?.size)
        assertEquals(4, grouped["2026-12-25"]?.size)
    }

    @Test
    fun prunesRecordsOlderThan14Days() {
        // Fixed reference: 2026-12-26 12:00 Bangkok
        val nowMs = 1798261200000L
        val cutoff = PushHistoryStore.cutoffIsoDate(daysBack = 13, nowMs = nowMs)
        val records = listOf(
            rec("2026-12-26", nowMs, "00001"),
            rec(cutoff, nowMs - 13 * 86_400_000L, "00002"),
            rec("2026-12-01", nowMs - 25 * 86_400_000L, "00003")
        )
        val pruned = PushHistoryStore.pruneOlderThan(records, days = 14, nowMs = nowMs)
        assertEquals(listOf("00001", "00002"), pruned.map { it.branch })
    }
}
