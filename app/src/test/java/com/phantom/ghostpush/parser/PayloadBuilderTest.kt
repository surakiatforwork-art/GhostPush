package com.phantom.ghostpush.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayloadBuilderTest {

    @Test
    fun showIfFiltersByAccountAndDate() {
        val rule = """=OR(([account] = "7-Eleven"),([account] = "CJ"),[account]="LotusEXPRESS")"""
        assertTrue(PayloadBuilder.showIfApplies(rule, "7-Eleven", "2026-12-21"))
        assertTrue(PayloadBuilder.showIfApplies(rule, "LotusEXPRESS", "2026-12-21"))
        assertFalse(PayloadBuilder.showIfApplies(rule, "LAWSON", "2026-12-21"))

        val retired = """=AND([Date and Time]<"7/1/2025",[Account]="7-Eleven")"""
        assertFalse(PayloadBuilder.showIfApplies(retired, "7-Eleven", "2026-12-21"))
        assertTrue(PayloadBuilder.showIfApplies(retired, "7-Eleven", "2025-06-30"))
    }

    @Test
    fun buildsDynamicRowMatchingColumnNamesAndDotPriceTypo() {
        val schema = listOf(
            SchemaColumn(0, "_RowNumber", "Number", null, null),
            SchemaColumn(1, "id account", "Ref", null, null),
            SchemaColumn(2, "id service", "Text", null, null),
            SchemaColumn(3, "Time stamp", "DateTime", null, null),
            SchemaColumn(4, "Date and Time", "Date", null, null),
            SchemaColumn(5, "Account", "Enum", null, null),
            SchemaColumn(6, "ชื่อร้าน", "Enum", null, null),
            SchemaColumn(7, "รหัสสาขา", "Enum", null, null),
            SchemaColumn(8, "SMOOTH E FOAM: OOS", "Ref", null, """=[account]="7-Eleven""""),
            SchemaColumn(9, "SMOOTH E FOAM.ราคา", "Price", "=165", null),
            SchemaColumn(10, "SMOOTH E FOAM: ยอดขายชิ้น", "Number", null, """=[account]="7-Eleven""""),
            SchemaColumn(11, "LOCATION", "LatLong", null, null),
            SchemaColumn(12, "LOCATION2", "Enum", null, null)
        )
        val report = ParsedStoreReport(
            isoDate = "2026-12-21",
            district = "CVSE20",
            account = "7-ELEVEN",
            appAccount = "7-Eleven",
            rawBranch = "04257",
            normalizedBranch = "4257",
            shopName = "แยกสมรโกฏิ",
            storeType = "ชุมชน",
            skuChecks = mapOf("foam" to true),
            orderQuantities = mapOf("foam" to 6),
            unmappedLines = emptyList()
        )
        val mapping = PayloadBuilder.parseTsvMappings("7-ELEVEN\tfoam\tSMOOTH E FOAM", "7-ELEVEN")
        val built = PayloadBuilder.build(
            schemaColumns = schema,
            report = report,
            mapping = mapping,
            coordinates = PayloadBuilder.formatGps("13.857366,100.498285"),
            idServiceOverride = "abcd1234",
            timestampOverride = "12/21/2026 18:00:00"
        )

        assertEquals(13, built.row.length())
        assertEquals("CVSE20", built.row.getString(1))
        assertEquals("abcd1234", built.row.getString(2))
        assertEquals("12/21/2026", built.row.getString(4))
        assertEquals("7-Eleven", built.row.getString(5))
        assertEquals("04257 แยกสมรโกฏิ", built.row.getString(6))
        assertEquals("4257", built.row.getString(7))
        assertEquals("มีสินค้า", built.row.getString(8))
        assertEquals("165", built.row.getString(9))
        assertEquals("6", built.row.getString(10))
        assertEquals("13.857366, 100.498285", built.row.getString(11))
        assertEquals("คีย์ที่ร้าน", built.row.getString(12))
        assertEquals(1, built.matchedSkuCount)
        assertTrue(built.unknownSkuColumns.isEmpty())
    }

    @Test
    fun formatsCjStoreNameAndPrefersExactAppSheetStoreName() {
        val schema = listOf(
            SchemaColumn(0, "Account", "Enum", null, null),
            SchemaColumn(1, "ชื่อร้าน", "Enum", null, null),
            SchemaColumn(2, "รหัสสาขา", "Enum", null, null)
        )
        val cjReport = ParsedStoreReport(
            isoDate = "2026-12-22",
            district = "CVSE20",
            account = "CJ MORE",
            appAccount = "CJ",
            rawBranch = "1597",
            normalizedBranch = "1597",
            shopName = "ซอยดวงมณี",
            storeType = "ชุมชน",
            skuChecks = emptyMap(),
            orderQuantities = emptyMap(),
            unmappedLines = emptyList()
        )
        val emptyMap = SkuMapping(emptyMap(), emptyMap())

        val fallback = PayloadBuilder.build(schema, cjReport, emptyMap, "13.8, 100.5")
        assertEquals("CJ ซอยดวงมณี", fallback.row.getString(1))
        assertEquals("1597", fallback.row.getString(2))

        val exact = PayloadBuilder.build(
            schema, cjReport, emptyMap, "13.8, 100.5",
            exactStoreName = "CJ ซอยดวงมณี (Official)"
        )
        assertEquals("CJ ซอยดวงมณี (Official)", exact.row.getString(1))
    }
}
