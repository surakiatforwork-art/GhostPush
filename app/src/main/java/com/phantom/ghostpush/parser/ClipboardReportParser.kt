package com.phantom.ghostpush.parser

import java.text.Normalizer

data class UnmappedLine(
    val section: String,
    val rawLabel: String,
    val rawValue: String
)

data class ParsedStoreReport(
    val isoDate: String,
    val district: String,
    val account: String,
    val appAccount: String,
    val rawBranch: String,
    val normalizedBranch: String,
    val shopName: String,
    val storeType: String,
    val locationMode: String = ClipboardReportParser.DEFAULT_LOCATION_MODE,
    val explicitGps: String? = null,
    val skuChecks: Map<String, Boolean>,
    val orderQuantities: Map<String, Int>,
    val skuDisplayNames: Map<String, String> = emptyMap(),
    val unmappedLines: List<UnmappedLine>
) {
    val availableCount: Int get() = skuChecks.values.count { it }
    val positiveOrderCount: Int get() = orderQuantities.values.count { it > 0 }
    val totalOrderPieces: Int get() = orderQuantities.values.sum()
    val hasBlockingUnmappedOrders: Boolean
        get() = unmappedLines.any { it.section == "order" && (it.rawValue.toIntOrNull() ?: 0) > 0 }
}

object ClipboardReportParser {
    const val YES = "มีสินค้า"
    const val NEVER = "ไม่เคยมีสินค้าชนิดนี้ขาย"
    const val DEFAULT_LOCATION_MODE = "คีย์ที่ร้าน"

    val ACCOUNT_MAP = mapOf(
        "7-ELEVEN" to "7-Eleven",
        "CJ MORE" to "CJ",
        "CJ" to "CJ",
        "MINI BIG C" to "BIGCMINI",
        "BIGCMINI" to "BIGCMINI",
        "TOPS DAILY" to "Tops daily",
        "TOPSDAILY" to "Tops daily",
        "TOP DAILY" to "Tops daily",
        "TOPDAILY" to "Tops daily",
        "LOTUS'S GO FRESH" to "LotusEXPRESS",
        "LOTUS GO FRESH" to "LotusEXPRESS",
        "LOTUSEXPRESS" to "LotusEXPRESS",
        "LAWSON" to "LAWSON",
        "JIFFY" to "JIFFY"
    )

    private val ACCOUNT_CANONICAL = mapOf(
        "CJ" to "CJ MORE",
        "BIGCMINI" to "MINI BIG C",
        "LOTUS GO FRESH" to "LOTUS'S GO FRESH",
        "LOTUSEXPRESS" to "LOTUS'S GO FRESH",
        "TOPS DAILY" to "TOPS DAILY",
        "TOPSDAILY" to "TOPS DAILY",
        "TOP DAILY" to "TOPS DAILY",
        "TOPDAILY" to "TOPS DAILY",
        "7-ELEVEN" to "7-ELEVEN",
        "CJ MORE" to "CJ MORE",
        "MINI BIG C" to "MINI BIG C",
        "LOTUS'S GO FRESH" to "LOTUS'S GO FRESH",
        "LAWSON" to "LAWSON",
        "JIFFY" to "JIFFY"
    )

    val STORE_TYPE_MAP = mapOf(
        "ตีกสำนังาน" to "ตึกสำนักงาน",
        "โรงเรียน/มหาวิทยาลัย(สถานศึกษา)" to "โรงเรียน มหาวิทยาลัย"
    )

    // Matches a standalone GPS line anywhere in clipboard (e.g. "13.857366,100.498285" appended by CVS)
    private val standaloneGpsRegex = Regex("^(-?\\d{1,2}\\.\\d{3,})\\s*,\\s*(-?\\d{1,3}\\.\\d{3,})$")

    fun labelKey(value: String?): String {
        return (value ?: "").trim()
            .let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            .uppercase()
            .replace(Regex("(\\d)[._,](?=\\d)"), "$1.")
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}.]"), "")
            .replace(Regex("\\.(?!\\d)"), "")
    }

    fun columnKey(value: String?): String {
        return (value ?: "").trim()
            .let { Normalizer.normalize(it, Normalizer.Form.NFC) }
            .uppercase()
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}]"), "")
    }

    fun stripDecorations(value: String): String {
        return value.trim().replace(Regex("^[⭐🌟✨•\\-\\s]+"), "").trim()
    }

    fun branchKey(value: String?): String {
        return (value ?: "").trim().replace(Regex("^0+(?=\\d)"), "")
    }

    fun canonicalAccount(raw: String): String {
        val up = raw.trim().uppercase().replace("’", "'")
        return ACCOUNT_CANONICAL[up] ?: up
    }

    fun appAccountFor(account: String): String {
        val up = account.trim().uppercase().replace("’", "'")
        return ACCOUNT_MAP[up] ?: account.trim()
    }

    fun extractTrailingOrLabeledGps(text: String): String? {
        val lines = text.split(Regex("\\r?\\n")).map { it.trim() }.filter { it.isNotEmpty() }
        // Prefer the last standalone lat,lng line (CVS appends "\n\nlat,lng" at the bottom)
        for (i in lines.indices.reversed()) {
            val m = standaloneGpsRegex.matchEntire(lines[i])
            if (m != null) {
                val lat = m.groupValues[1].toDoubleOrNull()
                val lng = m.groupValues[2].toDoubleOrNull()
                if (lat != null && lng != null && kotlin.math.abs(lat) <= 90 && kotlin.math.abs(lng) <= 180) {
                    return "${m.groupValues[1]}, ${m.groupValues[2]}"
                }
            }
        }
        // Fallback: labeled GPS line ("พิกัด : ...", "GPS : ...", "Location : ...")
        val labeled = Regex("^(?:พิกัด|GPS|LOCATION)\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
        for (line in lines) {
            val m = labeled.matchEntire(line)
            if (m != null) {
                val formatted = PayloadBuilder.formatGps(m.groupValues[1])
                if (formatted.isNotEmpty()) return formatted
            }
        }
        return null
    }

    fun parse(
        clipboardText: String,
        dateOverride: String? = null,
        accountOverride: String? = null,
        branchOverride: String? = null,
        shopOverride: String? = null,
        gpsOverride: String? = null,
        thaiNameToSkuId: (account: String, normalizedLabel: String) -> String?
    ): ParsedStoreReport {
        val lines = clipboardText.split(Regex("\\r?\\n")).map { it.trim() }
        var isoDate = dateOverride?.takeIf { Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(it) }.orEmpty()
        var district = ""
        var account = accountOverride?.takeIf { it.isNotBlank() }?.let { canonicalAccount(it) }.orEmpty()
        var rawBranch = branchOverride?.trim().orEmpty()
        var shopName = shopOverride?.trim().orEmpty()
        var storeType = ""
        val explicitGps = gpsOverride?.let { PayloadBuilder.formatGps(it) }?.ifEmpty { null }
            ?: extractTrailingOrLabeledGps(clipboardText)

        val checks = linkedMapOf<String, Boolean>()
        val orders = linkedMapOf<String, Int>()
        val displayNames = linkedMapOf<String, String>()
        val unmapped = mutableListOf<UnmappedLine>()

        var section = "header"
        val dateRegex = Regex("^วันที่\\s+(\\d{1,2})/(\\d{1,2})/(\\d{2,4})$")
        val cvseRegex = Regex("^(?:SME_|PHANTOM_)?CVSE?(\\d{1,2})$", RegexOption.IGNORE_CASE)
        val genericZoneRegex = Regex("^[A-Za-z][A-Za-z0-9_\\-]{1,24}$")
        val kvRegex = Regex("^([^:]+?)\\s*:\\s*(.*)$")
        val orderKvRegex = Regex("^(.+?)\\s*:\\s*(\\d+)$")

        for (line in lines) {
            if (line.isEmpty()) continue
            if (standaloneGpsRegex.matches(line)) continue
            if (line.startsWith("📍")) {
                section = "sku"
                continue
            }
            if (line.startsWith("🗒") || line.contains("รายการสินค้าที่สั่งเพิ่ม")) {
                section = "order"
                continue
            }
            if (line.startsWith("⛔") || line.startsWith("หมายเหตุ")) {
                break
            }

            when (section) {
                "header" -> {
                    val dm = dateRegex.matchEntire(line)
                    if (dm != null) {
                        if (isoDate.isEmpty()) {
                            val d = dm.groupValues[1].padStart(2, '0')
                            val mo = dm.groupValues[2].padStart(2, '0')
                            var y = dm.groupValues[3].toInt()
                            if (y < 100) y = 2500 + y - 543
                            else if (y > 2400) y -= 543
                            isoDate = "$y-$mo-$d"
                        }
                        continue
                    }
                    val kv = kvRegex.matchEntire(line)
                    if (kv != null) {
                        val k = kv.groupValues[1].trim()
                        val v = kv.groupValues[2].trim()
                        when (k) {
                            "แอคเคาท์", "Account" -> if (account.isEmpty()) account = canonicalAccount(v)
                            "รหัสสาขา" -> if (rawBranch.isEmpty()) rawBranch = v
                            "ชื่อสาขา" -> if (shopName.isEmpty()) shopName = v
                            "สาขาตั้งอยู่บริเวณ" -> storeType = STORE_TYPE_MAP[v] ?: v
                        }
                        continue
                    }
                    // Optional zone line: normalize SME_CVS20 -> CVSE20, or accept any zone (GBKK_4, DB_GBKK4, etc.)
                    if (district.isEmpty()) {
                        val cvse = cvseRegex.matchEntire(line)
                        if (cvse != null) {
                            district = "CVSE${cvse.groupValues[1]}"
                        } else if (genericZoneRegex.matches(line)) {
                            district = line.uppercase()
                        }
                    }
                }
                "sku" -> {
                    val kv = Regex("^(.+?)\\s*:\\s*(.*)$").matchEntire(line) ?: continue
                    val rawName = kv.groupValues[1].trim()
                    val rawVal = kv.groupValues[2].trim()
                    val cleanName = stripDecorations(rawName)
                    val key = labelKey(cleanName)
                    val skuId = if (account.isNotEmpty()) thaiNameToSkuId(account, key) else null
                    if (skuId == null) {
                        unmapped.add(UnmappedLine("sku", rawName, rawVal))
                        continue
                    }
                    checks[skuId] = rawVal.contains("✅") || rawVal.contains("✔")
                    displayNames.putIfAbsent(skuId, cleanName)
                }
                "order" -> {
                    val kv = orderKvRegex.matchEntire(line) ?: continue
                    val rawName = kv.groupValues[1].trim()
                    val qty = kv.groupValues[2].toInt()
                    val cleanName = stripDecorations(rawName)
                    val key = labelKey(cleanName)
                    val skuId = if (account.isNotEmpty()) thaiNameToSkuId(account, key) else null
                    if (skuId == null) {
                        unmapped.add(UnmappedLine("order", rawName, qty.toString()))
                        continue
                    }
                    orders[skuId] = qty
                    displayNames.putIfAbsent(skuId, cleanName)
                }
            }
        }

        if (isoDate.isEmpty()) throw IllegalArgumentException("ไม่พบวันที่ในข้อความ (เช่น วันที่ 21/12/69)")
        if (account.isEmpty()) throw IllegalArgumentException("ไม่พบแอคเคาท์ในข้อความ (เช่น แอคเคาท์ : 7-ELEVEN)")
        if (rawBranch.isEmpty()) throw IllegalArgumentException("ไม่พบรหัสสาขาในข้อความ")

        return ParsedStoreReport(
            isoDate = isoDate,
            district = district, // optional — falls back to logged-in AppSheet User Login on submit
            account = account,
            appAccount = appAccountFor(account),
            rawBranch = rawBranch,
            normalizedBranch = branchKey(rawBranch),
            shopName = shopName,
            storeType = storeType,
            locationMode = DEFAULT_LOCATION_MODE,
            explicitGps = explicitGps,
            skuChecks = checks,
            orderQuantities = orders,
            skuDisplayNames = displayNames,
            unmappedLines = unmapped
        )
    }
}
