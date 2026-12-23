package com.phantom.ghostpush

import com.phantom.ghostpush.parser.ClipboardReportParser
import com.phantom.ghostpush.parser.PayloadBuilder
import com.phantom.ghostpush.parser.SchemaColumn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopsDailyReportTest {

    @Test
    fun parsesTopsDailyClipboardAndBuildsPayloadCleanly() {
        val sample = """
            วันที่ 23/12/69
            SME_CVS20
            แอคเคาท์ : TOPS DAILY
            รหัสสาขา : 120
            ชื่อสาขา : Tops Daily ศูนย์ราชการ
            สาขาตั้งอยู่บริเวณ : สถานที่ราชการ
            กลุ่มลูกค้า : ทั่วไป

            📍สินค้าโฟม SMOOTHE
            ⭐SME ไวท์เบบี้เฟซสปอตเคลียร์ 40 มล. : ✅
            ⭐SME โฟมขาวไวท์ 4oz : ✅
            SME เบบี้เฟชเจลล้างหน้า 3.3oz : 
            SME แอคเน่คลีนซิ่งเจล 1oz : 

            📍สินค้าครีม SMOOTHE
            ⭐SME สมูทอี กลูต้า บี3. 5G. (ซอง) : ✅
            SME ครีมเขียว 40g : 
            SME ครีมเขียว 5g : 

            📍สินค้ายาสีฟัน DENTISTE
            ⭐DEN เดนทิสเต้พรีเมี่ยม&แนทเชอรัลไวท์ 50 g : ✅
            DEN เดนทิสเต้อัลตร้าเซนซิทีฟ 45G : 
            DEN เดนทิสเต้ทูปเซ็ท 160G x 2 : 

            📍สินค้าแปรงสีฟัน DENTISTE
            ⭐DEN แปรง ITALY 3 แอ็คชั่น(80 บาท) : ✅
            DEN เดนทิสเต้ Travel Pack (ชุดพกพา) : 

            13.8807787,100.565794
        """.trimIndent()

        val labelToId = mapOf(
            ClipboardReportParser.labelKey("SME ไวท์เบบี้เฟซสปอตเคลียร์ 40 มล.") to "sme_white_baby_face_spot_clear_40ml",
            ClipboardReportParser.labelKey("SME โฟมขาวไวท์ 4oz") to "sku_mwu7i3iq_fzes2",
            ClipboardReportParser.labelKey("SME เบบี้เฟชเจลล้างหน้า 3.3oz") to "cj_sme_baby_face_gel_3_3oz",
            ClipboardReportParser.labelKey("SME แอคเน่คลีนซิ่งเจล 1oz") to "appsheet_sme_acne_cleansing_gel_1oz",
            ClipboardReportParser.labelKey("SME สมูทอี กลูต้า บี3. 5G. (ซอง)") to "sme_gluta_b3_5g_sachet",
            ClipboardReportParser.labelKey("SME ครีมเขียว 40g") to "cj_sme_cream_40g",
            ClipboardReportParser.labelKey("SME ครีมเขียว 5g") to "appsheet_sme_cream_5g",
            ClipboardReportParser.labelKey("DEN เดนทิสเต้พรีเมี่ยม&แนทเชอรัลไวท์ 50 g") to "den_premium_natural_white_50g",
            ClipboardReportParser.labelKey("DEN เดนทิสเต้อัลตร้าเซนซิทีฟ 45G") to "appsheet_den_ultra_sensitive_45g",
            ClipboardReportParser.labelKey("DEN เดนทิสเต้ทูปเซ็ท 160G x 2") to "appsheet_den_tube_2x160g",
            ClipboardReportParser.labelKey("DEN แปรง ITALY 3 แอ็คชั่น(80 บาท)") to "den_italy_3_action_80",
            ClipboardReportParser.labelKey("DEN เดนทิสเต้ Travel Pack (ชุดพกพา)") to "appsheet_den_travel_pack"
        )

        val report = ClipboardReportParser.parse(sample) { _, norm -> labelToId[norm] }
        assertEquals("TOPS DAILY", report.account)
        assertEquals("Tops daily", report.appAccount)
        assertEquals("120", report.normalizedBranch)
        assertEquals("13.8807787, 100.565794", report.explicitGps)
        assertEquals(5, report.availableCount)
        assertTrue(report.unmappedLines.isEmpty())

        val schema = listOf(
            SchemaColumn(0, "_RowNumber", "Number", null, null),
            SchemaColumn(1, "Account", "Enum", null, null),
            SchemaColumn(2, "SMOOTH E WHITE BABY FACE FOAM 4 OZ: OOS", "Enum", null, "=([account] = \"Tops daily\")"),
            SchemaColumn(3, "SMOOTH E GLUTA B3 CELLULAR BRIGHT 5 GM:OOS", "Enum", null, "=OR([Account]=\"CJ\",[Account]=\"Tops daily\")"),
            SchemaColumn(4, "DENTISTE T/P TUBE 2X160 GM.:OOS", "Enum", null, "=([account] = \"Tops daily\")")
        )
        val tsv = """
            TOPS DAILY	sku_mwu7i3iq_fzes2	SMOOTH E WHITE BABY FACE FOAM 4 OZ
            TOPS DAILY	sme_gluta_b3_5g_sachet	SMOOTH E GLUTA B3 CELLULAR BRIGHT 5 GM
            TOPS DAILY	appsheet_den_tube_2x160g	DENTISTE T/P TUBE 2X160 GM
        """.trimIndent()
        val mapping = PayloadBuilder.parseTsvMappings(tsv, report.account)
        val built = PayloadBuilder.build(schema, report, mapping, report.explicitGps!!, allowUnmapped = true)

        assertEquals("Tops daily", built.row.getString(1))
        assertEquals(ClipboardReportParser.YES, built.row.getString(2))
        assertEquals(ClipboardReportParser.YES, built.row.getString(3))
        assertEquals(ClipboardReportParser.NEVER, built.row.getString(4))
        assertTrue(built.unknownSkuColumns.isEmpty())
    }
}
