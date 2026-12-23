package com.phantom.ghostpush.data

import android.content.Context
import com.phantom.ghostpush.parser.ClipboardReportParser
import com.phantom.ghostpush.parser.PayloadBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class CacheRefreshResult(
    val locationCount: Int,
    val skuNameCount: Int,
    val mappingRowCount: Int,
    val mappingFromRemote: Boolean,
    val updatedAtMs: Long
)

class SheetCacheRepository(private val context: Context) {
    companion object {
        const val SHEET_ID = "1u773Jjht-gRDCdv6tx58Y4If9WmwswJ2k03cjXad034"
        const val LOCATION_GID = "657198606"
        const val DATA_GID = "838730890"
        const val REMOTE_TSV_URL =
            "https://raw.githubusercontent.com/surakiatforwork-art/GhostPush/main/app/src/main/assets/appsheet-skus.tsv"
        private const val LOCATION_FILE = "location_cache.csv"
        private const val DATA_FILE = "data_cache.csv"
        private const val TSV_CACHE_FILE = "appsheet_skus_cache.tsv"
        private const val PREFS = "ghost_push_cache"
        private const val KEY_UPDATED_AT = "updated_at_ms"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val locFile = File(context.filesDir, LOCATION_FILE)
    private val dataFile = File(context.filesDir, DATA_FILE)
    private val tsvCacheFile = File(context.filesDir, TSV_CACHE_FILE)

    // key: "$canonicalAccount|$normalizedBranch" -> "lat, lng"
    @Volatile
    private var locationMap: Map<String, String> = emptyMap()

    // key: "$canonicalAccount|$labelKey" -> skuId
    @Volatile
    private var skuNameMap: Map<String, String> = emptyMap()

    @Volatile
    private var cachedTsvText: String? = null

    val locationCount: Int get() = locationMap.size
    val skuNameCount: Int get() = skuNameMap.size
    val updatedAtMs: Long get() = prefs.getLong(KEY_UPDATED_AT, 0L)

    private val bundledTsvText: String by lazy {
        context.assets.open("appsheet-skus.tsv").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    val tsvMappingsText: String
        get() = cachedTsvText ?: bundledTsvText

    fun loadFromDisk() {
        if (locFile.exists()) {
            locationMap = parseLocationCsv(locFile.readText(Charsets.UTF_8))
        }
        if (dataFile.exists()) {
            skuNameMap = parseDataCsv(dataFile.readText(Charsets.UTF_8))
        }
        if (tsvCacheFile.exists()) {
            val txt = tsvCacheFile.readText(Charsets.UTF_8)
            if (txt.contains("7-ELEVEN\t")) {
                cachedTsvText = txt
            }
        }
    }

    fun lookupLocation(account: String, branchCode: String): String? {
        val acc = ClipboardReportParser.canonicalAccount(account)
        val br = ClipboardReportParser.branchKey(branchCode)
        return locationMap["$acc|$br"]
    }

    fun lookupSkuId(account: String, normalizedLabel: String): String? {
        val acc = ClipboardReportParser.canonicalAccount(account)
        return skuNameMap["$acc|$normalizedLabel"]
            ?: BUILTIN_THAI_LABEL_FALLBACKS["$acc|$normalizedLabel"]
            ?: BUILTIN_THAI_LABEL_FALLBACKS["*|$normalizedLabel"]
    }

    private val BUILTIN_THAI_LABEL_FALLBACKS: Map<String, String> by lazy {
        val raw = listOf(
            "TOPS DAILY" to ("SME เบบี้เฟชเจลล้างหน้า 3.3oz" to "cj_sme_baby_face_gel_3_3oz"),
            "TOPS DAILY" to ("SME เมคอัพคลีนซิ่งวอเทอร์ 100ml" to "cj_sme_makeup_cleansing_water_100ml"),
            "TOPS DAILY" to ("SME แอคเน่คลีนซิ่งเจล 1oz" to "appsheet_sme_acne_cleansing_gel_1oz"),
            "TOPS DAILY" to ("SME เบบี้เฟซ ไฮเดรชั่นโฟม 40ml" to "sme_green_foam_new"),
            "TOPS DAILY" to ("SME ครีมเขียว 40g" to "cj_sme_cream_40g"),
            "TOPS DAILY" to ("SME แอคเน่ไฮโดรเจลพลัส 10g" to "cj_sme_acne_hydrogel_plus_10g"),
            "TOPS DAILY" to ("SME ครีมเขียว 5g" to "appsheet_sme_cream_5g"),
            "TOPS DAILY" to ("DEN เดนทิสเต้อัลตร้าเซนซิทีฟ 45G" to "appsheet_den_ultra_sensitive_45g"),
            "TOPS DAILY" to ("DEN เดนทิสเต้ทูปเซ็ท 160G x 2" to "appsheet_den_tube_2x160g"),
            "TOPS DAILY" to ("DEN เดนทิสเต้ Travel Pack (ชุดพกพา)" to "appsheet_den_travel_pack"),
            "*" to ("SME เบบี้เฟชเจลล้างหน้า 3.3oz" to "cj_sme_baby_face_gel_3_3oz"),
            "*" to ("SME เมคอัพคลีนซิ่งวอเทอร์ 100ml" to "cj_sme_makeup_cleansing_water_100ml"),
            "*" to ("SME แอคเน่คลีนซิ่งเจล 1oz" to "appsheet_sme_acne_cleansing_gel_1oz"),
            "*" to ("SME เบบี้เฟซ ไฮเดรชั่นโฟม 40ml" to "sme_green_foam_new"),
            "*" to ("SME ครีมเขียว 40g" to "cj_sme_cream_40g"),
            "*" to ("SME แอคเน่ไฮโดรเจลพลัส 10g" to "cj_sme_acne_hydrogel_plus_10g"),
            "*" to ("SME ครีมเขียว 5g" to "appsheet_sme_cream_5g"),
            "*" to ("DEN เดนทิสเต้อัลตร้าเซนซิทีฟ 45G" to "appsheet_den_ultra_sensitive_45g"),
            "*" to ("DEN เดนทิสเต้ทูปเซ็ท 160G x 2" to "appsheet_den_tube_2x160g"),
            "*" to ("DEN เดนทิสเต้ Travel Pack (ชุดพกพา)" to "appsheet_den_travel_pack")
        )
        buildMap {
            for ((acc, pair) in raw) {
                val k = ClipboardReportParser.labelKey(ClipboardReportParser.stripDecorations(pair.first))
                put("$acc|$k", pair.second)
            }
        }
    }

    suspend fun refreshFromGoogleSheets(): CacheRefreshResult = withContext(Dispatchers.IO) {
        val locCsv = fetchCsv(LOCATION_GID)
        val dataCsv = fetchCsv(DATA_GID)
        val parsedLoc = parseLocationCsv(locCsv)
        val parsedData = parseDataCsv(dataCsv)

        if (parsedLoc.isEmpty()) {
            throw IllegalStateException("โหลด Location_data ไม่สำเร็จ (ไม่พบข้อมูลพิกัด)")
        }
        if (parsedData.isEmpty()) {
            throw IllegalStateException("โหลดแท็บ data ไม่สำเร็จ (ไม่พบรายการ SKU)")
        }

        locFile.writeText(locCsv, Charsets.UTF_8)
        dataFile.writeText(dataCsv, Charsets.UTF_8)
        locationMap = parsedLoc
        skuNameMap = parsedData

        // Also refresh dynamic SKU mapping table from GitHub (non-fatal fallback to bundled asset)
        var mappingFromRemote = false
        try {
            val remoteTsv = fetchUrlText(REMOTE_TSV_URL)
            if (remoteTsv.contains("7-ELEVEN\t") && remoteTsv.lines().count { it.contains('\t') } >= 50) {
                tsvCacheFile.writeText(remoteTsv, Charsets.UTF_8)
                cachedTsvText = remoteTsv
                mappingFromRemote = true
            }
        } catch (_: Exception) {
            // Keep existing cached or bundled TSV
        }

        val mappingRows = tsvMappingsText.lines().count { it.isNotBlank() && !it.startsWith("#") && it.contains('\t') }
        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_UPDATED_AT, now).apply()
        CacheRefreshResult(parsedLoc.size, parsedData.size, mappingRows, mappingFromRemote, now)
    }

    private fun fetchCsv(gid: String): String {
        return fetchUrlText("https://docs.google.com/spreadsheets/d/$SHEET_ID/gviz/tq?tqx=out:csv&gid=$gid")
    }

    private fun fetchUrlText(urlStr: String): String {
        val url = URL(urlStr)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseLocationCsv(csv: String): Map<String, String> {
        val rows = parseCsv(csv)
        if (rows.isEmpty()) return emptyMap()
        val header = rows[0].map { it.trim().lowercase() }
        val locIdx = header.indexOf("location")
        val accIdx = header.indexOf("account")
        val numIdx = header.indexOf("number")
        if (locIdx < 0 || accIdx < 0 || numIdx < 0) return emptyMap()

        val map = LinkedHashMap<String, String>()
        for (i in 1 until rows.size) {
            val r = rows[i]
            val acc = ClipboardReportParser.canonicalAccount(r.getOrNull(accIdx) ?: "")
            val br = ClipboardReportParser.branchKey(r.getOrNull(numIdx) ?: "")
            val loc = PayloadBuilder.formatGps(r.getOrNull(locIdx))
            if (acc.isNotEmpty() && br.isNotEmpty() && loc.isNotEmpty()) {
                map["$acc|$br"] = loc
            }
        }
        return map
    }

    internal fun parseDataCsv(csv: String): Map<String, String> {
        val rows = parseCsv(csv)
        if (rows.isEmpty()) return emptyMap()
        val header = rows[0].map { it.trim().lowercase() }
        val accIdx = header.indexOf("account")
        val kindIdx = header.indexOf("kind")
        val idIdx = header.indexOf("id")
        val dataIdx = header.indexOf("data")
        if (accIdx < 0 || kindIdx < 0 || idIdx < 0 || dataIdx < 0) return emptyMap()

        val map = LinkedHashMap<String, String>()
        for (i in 1 until rows.size) {
            val r = rows[i]
            if ((r.getOrNull(kindIdx) ?: "").trim().lowercase() != "sku") continue
            val acc = ClipboardReportParser.canonicalAccount(r.getOrNull(accIdx) ?: "")
            val id = (r.getOrNull(idIdx) ?: "").trim()
            val jsonStr = (r.getOrNull(dataIdx) ?: "").trim()
            if (acc.isEmpty() || id.isEmpty() || jsonStr.isEmpty()) continue
            try {
                val obj = JSONObject(jsonStr)
                val name = obj.optString("name")
                    .ifEmpty { obj.optString("label") }
                    .ifEmpty { obj.optString("title") }
                val key = ClipboardReportParser.labelKey(ClipboardReportParser.stripDecorations(name))
                if (key.isNotEmpty()) {
                    map["$acc|$key"] = id
                }
            } catch (_: Exception) {
                // skip malformed JSON rows
            }
        }
        return map
    }

    private fun parseCsv(input: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < input.length && input[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> {
                        // ignore CR
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow.toList())
        }
        return rows
    }
}
