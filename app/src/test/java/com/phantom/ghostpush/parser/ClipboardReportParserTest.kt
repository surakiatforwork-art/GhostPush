package com.phantom.ghostpush.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardReportParserTest {

    private val mockThaiMap = mapOf(
        "7-ELEVEN|${ClipboardReportParser.labelKey("SME โฟมเบบี้เฟช 2oz")}" to "sme_foam_baby_face_2oz",
        "7-ELEVEN|${ClipboardReportParser.labelKey("SME โฟมเขียวเบบี้เฟช 1.2oz")}" to "sme_foam_green_baby_face_1_2oz",
        "7-ELEVEN|${ClipboardReportParser.labelKey("SME เจลแต้มสิว 5G (แบบซอง)")}" to "sme_acne_gel_5g_sachet",
        "7-ELEVEN|${ClipboardReportParser.labelKey("DEN เดนทิสเต้ทูป 50G")}" to "den_tube_50g",
        "7-ELEVEN|${ClipboardReportParser.labelKey("DEN แปรงกู๊ดไนท์พาสเทล")}" to "den_goodnight_pastel"
    )

    @Test
    fun parsesThaiDateDistrictAccountAndOrders() {
        val clip = """
            วันที่ 21/12/69
            SME_CVS20
            แอคเคาท์ : 7-ELEVEN
            รหัสสาขา : 04257
            ชื่อสาขา : แยกสมรโกฏิ
            สาขาตั้งอยู่บริเวณ : ชุมชน
            กลุ่มลูกค้า : ทั่วไป

            📍สินค้าโฟม SMOOTHE
            SME โฟมเบบี้เฟช 2oz : ✅
            ⭐SME โฟมเขียวเบบี้เฟช 1.2oz : ✅
            SME เจลแต้มสิว 5G (แบบซอง) :

            📍สินค้ายาสีฟัน DENTISTE
            ⭐DEN เดนทิสเต้ทูป 50G : ✅
            DEN แปรงกู๊ดไนท์พาสเทล :

            🗒️รายการสินค้าที่สั่งเพิ่ม
            SME เจลแต้มสิว 5G (แบบซอง) : 6
            DEN แปรงกู๊ดไนท์พาสเทล : 6

            ⛔ปัญหาที่พบ
            - ทดสอบ
        """.trimIndent()

        val report = ClipboardReportParser.parse(clip) { acc, key -> mockThaiMap["$acc|$key"] }

        assertEquals("2026-12-21", report.isoDate)
        assertEquals("CVSE20", report.district)
        assertEquals("7-ELEVEN", report.account)
        assertEquals("7-Eleven", report.appAccount)
        assertEquals("04257", report.rawBranch)
        assertEquals("4257", report.normalizedBranch)
        assertEquals("แยกสมรโกฏิ", report.shopName)
        assertEquals("ชุมชน", report.storeType)
        assertEquals("คีย์ที่ร้าน", report.locationMode)
        assertEquals(3, report.availableCount)
        assertEquals(2, report.positiveOrderCount)
        assertEquals(12, report.totalOrderPieces)
        assertFalse(report.hasBlockingUnmappedOrders)
    }

    @Test
    fun supportsAnyDistrictNameAndTrailingClipboardGps() {
        val clip = """
            วันที่ 22/12/69
            GBKK_4
            แอคเคาท์ : 7-ELEVEN
            รหัสสาขา : 04257
            ชื่อสาขา : แยกสมรโกฏิ
            สาขาตั้งอยู่บริเวณ : ชุมชน

            📍สินค้าโฟม SMOOTHE
            SME โฟมเบบี้เฟช 2oz : ✅

            ⛔ปัญหาที่พบ
            - ไม่มี

            หมายเหตุ : ทดสอบ

            13.857366,100.498285
        """.trimIndent()

        val report = ClipboardReportParser.parse(clip) { acc, key -> mockThaiMap["$acc|$key"] }
        assertEquals("2026-12-22", report.isoDate)
        assertEquals("GBKK_4", report.district)
        assertEquals("13.857366, 100.498285", report.explicitGps)
        assertEquals(1, report.availableCount)

        val r2 = ClipboardReportParser.parse(clip.replace("GBKK_4", "DB_GBKK4")) { acc, key -> mockThaiMap["$acc|$key"] }
        assertEquals("DB_GBKK4", r2.district)
        assertEquals("13.857366, 100.498285", r2.explicitGps)

        val r3 = ClipboardReportParser.parse(clip.replace("GBKK_4", "")) { acc, key -> mockThaiMap["$acc|$key"] }
        assertEquals("", r3.district)
        assertEquals("13.857366, 100.498285", r3.explicitGps)
    }

    @Test
    fun blocksUnmappedSkuWithPositiveOrderAndMapsLotusExpress() {
        val clip = """
            วันที่ 22/12/69
            GBKK_4
            แอคเคาท์ : LOTUS'S GO FRESH
            รหัสสาขา : 1234
            ชื่อสาขา : ทดสอบ
            สาขาตั้งอยู่บริเวณ : ตีกสำนังาน

            📍สินค้า
            สินค้าใหม่ที่ไม่รู้จัก :

            🗒️รายการสินค้าที่สั่งเพิ่ม
            สินค้าใหม่ที่ไม่รู้จัก : 3
        """.trimIndent()

        val report = ClipboardReportParser.parse(clip) { _, _ -> null }
        assertEquals("2026-12-22", report.isoDate)
        assertEquals("GBKK_4", report.district)
        assertEquals("LotusEXPRESS", report.appAccount)
        assertEquals("ตึกสำนักงาน", report.storeType)
        assertTrue(report.hasBlockingUnmappedOrders)
    }
}
