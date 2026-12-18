package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Editor Sheet tampil sama dengan pratinjau: rupa Tabel Excel bersama, satuan ukuran Excel, garis tepi, pemetaan
 * font pengganti, dan format baru ikut tersimpan ke .xlsx.
 */
class SheetFidelityTest {

    // ---------- rupa Tabel Excel (satu sumber untuk pratinjau & editor) ----------

    private val theme = mapOf(1 to 0x000000, 4 to 0x4472C4, 9 to 0x70AD47)

    @Test
    fun mediumTableHeaderAndStripesUseAccent() {
        val look = XlsxTableLook.of("TableStyleMedium7") { theme[it] }!!
        assertEquals(0x70AD47, look.header.fill)          // Medium7 = accent6
        assertEquals(0xFFFFFF, look.header.color)
        assertTrue(look.header.bold)
        assertEquals(OxUtil.tint(0x70AD47, 0.8f), look.band!!.fill)
        // baris 1 isi = belang, baris 2 isi = tanpa belang
        val band = XlsxTableLook.partFor(look, 1, 0, 10, 1, 0, true)
        val plain = XlsxTableLook.partFor(look, 2, 0, 10, 1, 0, true)
        assertEquals(look.band!!.fill, band.fill)
        assertNull(plain.fill)
        assertTrue(XlsxTableLook.partFor(look, 0, 0, 10, 1, 0, true).bold)
    }

    @Test
    fun tableCssKeepsPreviewRules() {
        val light = XlsxTableLook.of("TableStyleLight1") { theme[it] }!!
        assertEquals("font-weight:bold;border-bottom:1px solid #000000;", light.header.css())
        val medium = XlsxTableLook.of("TableStyleMedium2") { theme[it] }!!
        assertEquals("font-weight:bold;color:#ffffff;background:#4472c4;", medium.header.css())
        // baris total: garis ganda di atas, tebal
        assertEquals("font-weight:bold;border-top:2px double #4472c4;", XlsxTableLook.partFor(medium, 10, 0, 10, 1, 1, true).css())
        assertNull(XlsxTableLook.of("Gaya Saya") { theme[it] })
    }

    @Test
    fun previewRendersTableColorsFromSharedLook() {
        val f = File.createTempFile("tabel", ".xlsx")
        try {
            XlsxWriter.writeBook(f, listOf(XlsxWriter.Sheet("Data", listOf(listOf("Nama", "Nilai"), listOf("A", "1"), listOf("B", "2")))))
            // tambahkan tabel bergaya Medium2 ke berkas hasil penulis
            val g = File.createTempFile("tabel2", ".xlsx")
            ZipFile(f).use { z ->
                java.util.zip.ZipOutputStream(g.outputStream().buffered()).use { out ->
                    for (e in z.entries()) {
                        var b = z.getInputStream(e).readBytes()
                        if (e.name == "xl/worksheets/sheet1.xml") b = String(b).replace("</worksheet>", "<tableParts count=\"1\"><tablePart r:id=\"rT\"/></tableParts></worksheet>").toByteArray()
                        out.putNextEntry(java.util.zip.ZipEntry(e.name)); out.write(b); out.closeEntry()
                    }
                    out.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/_rels/sheet1.xml.rels"))
                    out.write("<Relationships><Relationship Id=\"rT\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/table\" Target=\"../tables/table1.xml\"/></Relationships>".toByteArray())
                    out.closeEntry()
                    out.putNextEntry(java.util.zip.ZipEntry("xl/tables/table1.xml"))
                    out.write("<table ref=\"A1:B3\"><tableStyleInfo name=\"TableStyleMedium2\" showRowStripes=\"1\"/></table>".toByteArray())
                    out.closeEntry()
                }
            }
            val html = XlsxHtml.render(OPackage(g), "uji").use { it.html }
            g.delete()
            assertTrue("kepala tabel berwarna aksen", html.contains("background:#4472c4"))
            assertTrue("baris belang", html.contains("background:" + OxUtil.hex(OxUtil.tint(0x4472C4, 0.8f))))
        } finally { f.delete() }
    }

    // ---------- satuan Excel (= pratinjau) ----------

    @Test
    fun unitsMatchPreviewGeometry() {
        assertEquals(64f, SheetUnits.ofChars(8.43f))     // ⌊8,43 × 7 + 5⌋ seperti XlsxHtml
        assertEquals(20f, SheetUnits.ofPt(15f))
        assertEquals(8.43f, SheetUnits.toChars(64f))
        assertEquals(15f, SheetUnits.toPt(20f))
        assertEquals(0f, SheetUnits.ofChars(0f))         // kolom tersembunyi tetap 0
        assertEquals(SheetData.DEFAULT_COL_W, SheetUnits.ofChars(8.43f))
        assertEquals(SheetData.DEFAULT_ROW_H, SheetUnits.ofPt(15f))
        // lebar bulat dari berkas bolak-balik tanpa bergeser
        for (w in listOf(6.14f, 22.86f, 31f, 19.14f)) assertEquals(SheetUnits.ofChars(w), SheetUnits.ofChars(SheetUnits.toChars(SheetUnits.ofChars(w))))
    }

    @Test
    fun borderPacking() {
        val b = Border.of(Border.MEDIUM, 0x123456)
        assertEquals(Border.MEDIUM, Border.kind(b)); assertEquals(0x123456, Border.rgb(b)); assertEquals(2f, Border.width(b))
        assertEquals(Border.DASHED, Border.kindOf("dashDot"))
        assertEquals(Border.NONE, Border.kindOf("none"))
        assertEquals("thin", Border.nameOf(Border.kindOf("thin")))
        assertEquals(0, Border.of(Border.NONE, 0xFF0000))
        val st = CellStyle(bB = Border.of(Border.THIN, 0))
        assertTrue(st.hasBorder && st.visibleWhenEmpty)
        assertFalse(CellStyle(font = "Tahoma").visibleWhenEmpty)   // font saja di sel kosong tidak tampak
    }

    @Test
    fun fontsMapLikePreview() {
        assertEquals("DpMetricA", OxUtil.metricFont("Calibri"))
        assertEquals("DpMetricA", OxUtil.metricFont(""))
        assertEquals("DpMetricSans", OxUtil.metricFont("Tahoma"))     // pratinjau: 'Tahoma',Arial → Liberation Sans
        assertEquals("DpMetricA", OxUtil.metricFont("Nama Font Lain"))
        assertEquals("DpMetricB", OxUtil.metricFont("Cambria"))
        assertEquals("DpMetricSans", OxUtil.metricFont("Arial"))
        assertEquals("DpMetricSans", OxUtil.metricFont("Verdana"))
        assertEquals("DpMetricSerif", OxUtil.metricFont("Times New Roman"))
        assertEquals("DpMetricSerif", OxUtil.metricFont("Georgia"))
        assertEquals("DpMetricMono", OxUtil.metricFont("Consolas"))
    }

    // ---------- format baru ikut tersimpan ----------

    @Test
    fun writerKeepsBordersFontAlignmentAndFormatCode() {
        val st = CellStyle(
            font = "Tahoma", vAlign = VAlign.TOP, bL = Border.of(Border.THIN, 0x112233), bB = Border.of(Border.DOUBLE, 0),
            fmt = "#,##0.00;[Red]-#,##0.00"
        )
        val pct = CellStyle(fmt = "0.00%")
        val f = File.createTempFile("gaya", ".xlsx")
        try {
            XlsxWriter.writeBook(f, listOf(XlsxWriter.Sheet("S", listOf(listOf("1234.5", "0.5")), emptySet(),
                styleOf = { _, c -> if (c == 0) st else pct })))
            val xml = ZipFile(f).use { z -> String(z.getInputStream(z.getEntry("xl/styles.xml")).readBytes()) }
            assertTrue(xml, xml.contains("<name val=\"Tahoma\"/>"))
            assertTrue(xml, xml.contains("<left style=\"thin\"><color rgb=\"FF112233\"/></left>"))
            assertTrue(xml, xml.contains("<bottom style=\"double\">"))
            assertTrue(xml, xml.contains("vertical=\"top\""))
            assertTrue(xml, xml.contains("formatCode=\"#,##0.00;[Red]-#,##0.00\""))
            assertTrue("format bawaan Excel dipakai ulang (10 = 0.00%)", xml.contains("numFmtId=\"10\""))
            assertTrue(xml, xml.contains("applyBorder=\"1\""))
            assertFalse("rata bawah = bawaan, tidak dipaksa tengah", xml.contains("vertical=\"center\""))
        } finally { f.delete() }
    }
}
