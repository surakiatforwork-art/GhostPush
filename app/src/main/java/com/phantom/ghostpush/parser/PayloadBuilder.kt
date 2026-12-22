package com.phantom.ghostpush.parser

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class SchemaColumn(
    val idx: Int,
    val name: String,
    val type: String,
    val appFormula: String?,
    val showIf: String?
)

data class SkuMapping(
    val labels: Map<String, String>,
    val qtyLabels: Map<String, String>
)

data class BuiltPayload(
    val row: JSONArray,
    val pii: JSONArray,
    val matchedSkuCount: Int,
    val unknownSkuColumns: List<String>
)

object PayloadBuilder {
    private val rng = SecureRandom()
    private val constNumRegex = Regex("^=?(-?\\d+(?:\\.\\d+)?)$")
    private val priceColRegex = Regex("[:.]\\s*ราคา$", RegexOption.IGNORE_CASE)
    private val oosColRegex = Regex("^(.*?):\\s*OOS$", RegexOption.IGNORE_CASE)
    private val qtyColRegex = Regex("^(.*?):\\s*ยอดขายชิ้น$", RegexOption.IGNORE_CASE)
    private val accountEqRegex = Regex("\\[account\\]\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val dateLtRegex = Regex("\\[Date and Time\\]\\s*<\\s*\"(\\d{1,2})/(\\d{1,2})/(\\d{4})\"", RegexOption.IGNORE_CASE)
    private val dateGeRegex = Regex("\\[Date and Time\\]\\s*>=\\s*\"(\\d{1,2})/(\\d{1,2})/(\\d{4})\"", RegexOption.IGNORE_CASE)

    fun parseTsvMappings(tsvText: String, targetAccount: String): SkuMapping {
        val labels = mutableMapOf<String, String>()
        val qtyLabels = mutableMapOf<String, String>()
        val want = targetAccount.trim().uppercase()
        for (line in tsvText.split(Regex("\\r?\\n"))) {
            if (line.isBlank() || line.startsWith("#")) continue
            val parts = line.split('\t')
            if (parts.size != 3) continue
            val (acc, id, label) = parts
            if (acc.trim().uppercase() != want) continue
            if (label.trim() == "!skip") continue
            val lk = ClipboardReportParser.labelKey(label)
            val qk = ClipboardReportParser.columnKey(label)
            if (lk.isNotEmpty()) labels[lk] = id.trim()
            if (qk.isNotEmpty()) qtyLabels[qk] = id.trim()
        }
        return SkuMapping(labels, qtyLabels)
    }

    fun showIfApplies(showIf: String?, appAccount: String, isoDate: String): Boolean {
        if (showIf.isNullOrBlank()) return false
        val s = showIf.trim()
        if (!s.contains("[account]", ignoreCase = true)) return false

        dateLtRegex.find(s)?.let { m ->
            val mo = m.groupValues[1].padStart(2, '0')
            val d = m.groupValues[2].padStart(2, '0')
            val y = m.groupValues[3]
            if (!(isoDate < "$y-$mo-$d")) return false
        }
        dateGeRegex.find(s)?.let { m ->
            val mo = m.groupValues[1].padStart(2, '0')
            val d = m.groupValues[2].padStart(2, '0')
            val y = m.groupValues[3]
            if (!(isoDate >= "$y-$mo-$d")) return false
        }

        val accs = accountEqRegex.findAll(s).map { it.groupValues[1].lowercase() }.toSet()
        return accs.contains(appAccount.lowercase())
    }

    private fun constFormula(formula: String?): String? {
        if (formula.isNullOrBlank()) return null
        return constNumRegex.matchEntire(formula.trim())?.groupValues?.get(1)
    }

    private fun uniqueId(): String {
        val bytes = ByteArray(4)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun nowBangkokFormatted(): String {
        val fmt = SimpleDateFormat("MM/dd/yyyy HH:mm:ss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("Asia/Bangkok")
        return fmt.format(Date())
    }

    fun parseSchemaColumns(columnsArray: JSONArray): List<SchemaColumn> {
        val list = ArrayList<SchemaColumn>(columnsArray.length())
        for (i in 0 until columnsArray.length()) {
            val o = columnsArray.getJSONObject(i)
            list.add(
                SchemaColumn(
                    idx = o.optInt("idx", i),
                    name = o.optString("name", ""),
                    type = o.optString("type", ""),
                    appFormula = if (o.isNull("appFormula")) null else o.optString("appFormula"),
                    showIf = if (o.isNull("showIf")) null else o.optString("showIf")
                )
            )
        }
        return list
    }

    fun build(
        schemaColumns: List<SchemaColumn>,
        report: ParsedStoreReport,
        mapping: SkuMapping,
        coordinates: String,
        sessionDistrict: String = "",
        exactStoreName: String = "",
        allowUnmapped: Boolean = false,
        rowNumberOverride: String = "",
        idServiceOverride: String? = null,
        timestampOverride: String? = null
    ): BuiltPayload {
        val arr = Array(schemaColumns.size) { "" }
        val piiArr = BooleanArray(schemaColumns.size) { false }
        var matchedSkus = 0
        val unknownCols = mutableListOf<String>()

        // Prefer the logged-in AppSheet account's district (e.g., CVSE20, GBKK_4, DB_GBKK4) if available,
        // falling back to whatever was parsed from the clipboard.
        val effectiveDistrict = sessionDistrict.trim().ifEmpty { report.district.trim() }

        val parts = report.isoDate.split("-")
        val appSheetDate = if (parts.size == 3) "${parts[1]}/${parts[2]}/${parts[0]}" else report.isoDate

        for (col in schemaColumns) {
            val name = col.name.trim()
            val lower = name.lowercase()
            when (lower) {
                "_rownumber" -> { arr[col.idx] = rowNumberOverride; continue }
                "id account" -> { arr[col.idx] = effectiveDistrict; continue }
                "id service" -> { arr[col.idx] = idServiceOverride ?: uniqueId(); continue }
                "time stamp" -> { arr[col.idx] = timestampOverride ?: nowBangkokFormatted(); continue }
                "date and time" -> { arr[col.idx] = appSheetDate; continue }
                "store type" -> { arr[col.idx] = report.storeType; continue }
                "เขต" -> { arr[col.idx] = effectiveDistrict; continue }
                "locate" -> { arr[col.idx] = effectiveDistrict; continue }
                "account" -> { arr[col.idx] = report.appAccount; continue }
                "ชื่อร้าน" -> {
                    val fallbackName = when (report.appAccount.lowercase()) {
                        "cj" -> {
                            val s = report.shopName.trim()
                            if (s.startsWith("CJ", ignoreCase = true)) s else "CJ $s".trim()
                        }
                        else -> "${report.rawBranch} ${report.shopName}".trim()
                    }
                    arr[col.idx] = exactStoreName.trim().ifEmpty { fallbackName }
                    continue
                }
                "รหัสสาขา" -> {
                    arr[col.idx] = report.normalizedBranch.toIntOrNull()?.toString() ?: report.normalizedBranch
                    continue
                }
                "location" -> { arr[col.idx] = coordinates.trim(); continue }
                "location2" -> { arr[col.idx] = ClipboardReportParser.DEFAULT_LOCATION_MODE; continue }
                "หมายเหตุ" -> { arr[col.idx] = ""; continue }
            }

            if (priceColRegex.containsMatchIn(name)) {
                constFormula(col.appFormula)?.let { arr[col.idx] = it }
                continue
            }

            val oosMatch = oosColRegex.matchEntire(name)
            val qtyMatch = qtyColRegex.matchEntire(name)
            if (oosMatch != null || qtyMatch != null) {
                if (!showIfApplies(col.showIf, report.appAccount, report.isoDate)) continue
                val rawLabel = (oosMatch ?: qtyMatch)!!.groupValues[1]
                val skuId = if (oosMatch != null) {
                    mapping.labels[ClipboardReportParser.labelKey(rawLabel)]
                } else {
                    mapping.qtyLabels[ClipboardReportParser.columnKey(rawLabel)]
                }
                if (skuId == null) {
                    if (oosMatch != null) unknownCols.add(name)
                    if (allowUnmapped) {
                        arr[col.idx] = if (oosMatch != null) ClipboardReportParser.NEVER else "0"
                    }
                    continue
                }
                if (oosMatch != null) {
                    arr[col.idx] = if (report.skuChecks[skuId] == true) {
                        ClipboardReportParser.YES
                    } else {
                        ClipboardReportParser.NEVER
                    }
                    matchedSkus++
                } else {
                    arr[col.idx] = (report.orderQuantities[skuId] ?: 0).toString()
                }
            }
        }

        val rowJson = JSONArray()
        arr.forEach { rowJson.put(it) }
        val piiJson = JSONArray()
        piiArr.forEach { piiJson.put(it) }

        return BuiltPayload(rowJson, piiJson, matchedSkus, unknownCols)
    }

    fun formatGps(raw: String?): String {
        val m = Regex("(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)").find(raw ?: "")
            ?: return ""
        return "${m.groupValues[1]}, ${m.groupValues[2]}"
    }
}
