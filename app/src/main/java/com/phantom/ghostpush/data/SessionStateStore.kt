package com.phantom.ghostpush.data

import android.content.Context

data class DraftState(
    val rawText: String,
    val gps: String,
    val gpsSource: String,
    val dateOverride: String?,
    val accountOverride: String?,
    val branchOverride: String?,
    val shopOverride: String?
)

class SessionStateStore(context: Context) {
    private val prefs = context.getSharedPreferences("ghost_push_session", Context.MODE_PRIVATE)

    var lastAppSheetUrl: String
        get() = prefs.getString("last_url", "") ?: ""
        set(value) {
            if (value.contains("appsheet.com")) {
                prefs.edit().putString("last_url", value).apply()
            }
        }

    var savedSyncToken: String
        get() = prefs.getString("sync_token", "") ?: ""
        set(value) {
            if (value.length > 20) prefs.edit().putString("sync_token", value).apply()
        }

    var savedAppVersion: String
        get() = prefs.getString("app_version", "") ?: ""
        set(value) {
            if (value.isNotBlank()) prefs.edit().putString("app_version", value).apply()
        }

    var lastTabIsAppSheet: Boolean
        get() = prefs.getBoolean("last_tab_appsheet", false)
        set(value) {
            prefs.edit().putBoolean("last_tab_appsheet", value).apply()
        }

    fun saveDraft(draft: DraftState) {
        prefs.edit()
            .putString("draft_text", draft.rawText)
            .putString("draft_gps", draft.gps)
            .putString("draft_gps_src", draft.gpsSource)
            .putString("draft_date_ov", draft.dateOverride ?: "")
            .putString("draft_acc_ov", draft.accountOverride ?: "")
            .putString("draft_br_ov", draft.branchOverride ?: "")
            .putString("draft_shop_ov", draft.shopOverride ?: "")
            .apply()
    }

    fun loadDraft(): DraftState? {
        val txt = prefs.getString("draft_text", null) ?: return null
        if (txt.isBlank()) return null
        return DraftState(
            rawText = txt,
            gps = prefs.getString("draft_gps", "") ?: "",
            gpsSource = prefs.getString("draft_gps_src", "") ?: "",
            dateOverride = prefs.getString("draft_date_ov", "")?.ifBlank { null },
            accountOverride = prefs.getString("draft_acc_ov", "")?.ifBlank { null },
            branchOverride = prefs.getString("draft_br_ov", "")?.ifBlank { null },
            shopOverride = prefs.getString("draft_shop_ov", "")?.ifBlank { null }
        )
    }

    fun clearDraft() {
        prefs.edit()
            .remove("draft_text")
            .remove("draft_gps")
            .remove("draft_gps_src")
            .remove("draft_date_ov")
            .remove("draft_acc_ov")
            .remove("draft_br_ov")
            .remove("draft_shop_ov")
            .apply()
    }
}
