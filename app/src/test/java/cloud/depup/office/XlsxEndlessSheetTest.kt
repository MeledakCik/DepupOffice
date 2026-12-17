package cloud.depup.office

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Lembar dengan sejuta baris kosong berformat: dulu pembaca putih kosong tanpa pesan (editor normal). */
class XlsxEndlessSheetTest {
    private val ns = "http://schemas.openxmlformats.org"

    /** Buku kerja sintetis: 3 baris isi, lalu baris kosong berformat sampai [last]; tabel ditarik sampai dasar lembar. */
    private fun book(last: Int, tail: String = "", sheet: ((ZipOutputStream) -> Unit)? = null): File {
        val f = File.createTempFile("endless", ".xlsx")
        ZipOutputStream(f.outputStream().buffered()).use { z ->
            fun w(s: String) = z.write(s.toByteArray())
            fun part(n: String, s: String) { z.putNextEntry(ZipEntry(n)); w(s); z.closeEntry() }
            fun rels(vararg r: String) = "<Relationships>" + r.joinToString("") + "</Relationships>"
            fun rel(id: String, type: String, target: String) = "<Relationship Id=\"$id\" Type=\"$ns/officeDocument/2006/relationships/$type\" Target=\"$target\"/>"
            part("_rels/.rels", rels(rel("rId1", "officeDocument", "xl/workbook.xml")))
            part("xl/workbook.xml", "<workbook><sheets><sheet name=\"Data\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
            part("xl/_rels/workbook.xml.rels", rels(rel("rId1", "worksheet", "worksheets/sheet1.xml")))
            part("xl/worksheets/_rels/sheet1.xml.rels", rels(rel("rId1", "table", "../tables/table1.xml")))
            part("xl/tables/table1.xml", "<table ref=\"A1:B1048362\"><tableStyleInfo name=\"TableStyleMedium7\" showRowStripes=\"1\"/></table>")
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            if (sheet != null) sheet(z) else {
                w("<worksheet><sheetData>")
                for (r in 1..3) w("<row r=\"$r\"><c r=\"A$r\" t=\"inlineStr\"><is><t>Isi$r</t></is></c></row>")
                for (r in 4..last) w("<row r=\"$r\" spans=\"1:2\"><c r=\"B$r\" s=\"0\"/></row>")
                w(tail)
                w("</sheetData><tableParts count=\"1\"><tablePart r:id=\"rId1\"/></tableParts></worksheet>")
            }
            z.closeEntry()
        }
        return f
    }

    private fun html(f: File): String = try { XlsxHtml.render(OPackage(f), "uji").use { it.html } } finally { f.delete() }

    @Test
    fun millionBlankRowsStillShowContent() {
        val h = html(book(1_048_340))
        for (r in 1..3) assertTrue("Isi$r hilang", h.contains("Isi$r"))
        val rows = Regex("<tr ").findAll(h).count()
        assertTrue("baris kosong berlebihan: $rows", rows in 4..60)
        assertFalse("tidak ada isi yang terpotong", h.contains("baris pertama"))
    }

    @Test
    fun contentBeyondLimitIsReported() {
        val h = html(book(5000, "<row r=\"5001\"><c r=\"A5001\"><v>7</v></c></row>"))
        assertTrue(h.contains("Isi1"))
        assertTrue(h.contains("Menampilkan 3000 baris pertama"))
    }

    @Test
    fun unreadableSheetShowsMessageInsteadOfBlank() {
        // satu baris di dalam batas yang isinya melebihi jatah memori
        val h = html(book(0) { z ->
            z.write("<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>".toByteArray())
            val chunk = ByteArray(1 shl 20) { 'x'.code.toByte() }
            repeat((Files.ramCap() shr 20).toInt() + 1) { z.write(chunk) }
        })
        assertTrue(h.contains("tidak dapat dibaca"))
    }

    @Test
    fun trimKeepsEverythingButExtraRows() {
        fun trim(s: String, max: Int) = String(SheetTrim(max, 1L shl 20).read(s.byteInputStream()))
        val small = "<?xml version='1.0'?><x:worksheet><!-- it's --><x:sheetData><x:row r=\"1\" note=\"a>b\"><x:c/></x:row></x:sheetData><x:drawing/></x:worksheet>"
        assertArrayEquals(small.toByteArray(), trim(small, 1).toByteArray())
        // dengan awalan namespace, baris tanpa r, dan baris kosong yang menutup sendiri
        assertEquals("<s:sheetData><s:row/></s:sheetData><mergeCells/>", trim("<s:sheetData><s:row/><s:row><s:c/></s:row><s:row r='9'/></s:sheetData><mergeCells/>", 1))
    }

    @Test
    fun trimRejectsOversizedInput() {
        try {
            SheetTrim(10, 1000).read(("<sheetData>" + "x".repeat(5000)).byteInputStream())
            fail("harus melempar TooLargeException")
        } catch (_: Files.TooLargeException) {}
    }
}
