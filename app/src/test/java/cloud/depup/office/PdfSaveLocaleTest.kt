package cloud.depup.office

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.util.Locale

/**
 * PDF yang disimpan harus sah di locale apa pun. Dulu tabel xref ditulis dengan String.format tanpa locale: di HP
 * berbahasa Arab/Persia/Bengali/Marathi, %d menghasilkan digit lokal (٠١٢…/۰۱۲…) sehingga offset xref tidak sah.
 */
class PdfSaveLocaleTest {
    private val original = Locale.getDefault()

    @After fun restore() = Locale.setDefault(original)

    @Test
    fun xrefUsesAsciiDigitsInEveryLocale() {
        for (tag in listOf("ar-EG", "fa", "bn", "mr", "id")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            val out = ByteArrayOutputStream()
            PdfSave.write(PdfFile.open(onePagePdf()), out)
            val text = out.toByteArray().toString(ISO_8859_1)
            // kata kunci "xref" di awal baris (bukan "startxref" di ujung berkas)
            val at = text.lastIndexOf("\nxref\n")
            assertTrue("$tag: tabel xref klasik tidak ditemukan", at >= 0)
            val xref = text.substring(at + 6, text.indexOf("trailer", at))
            val rows = xref.lines().drop(1).filter { it.isNotBlank() }
            assertTrue("$tag: tabel xref kosong", rows.isNotEmpty())
            for (row in rows) assertTrue("$tag: baris xref tidak sah: '$row'", Regex("^\\d{10} \\d{5} [nf]\r?$").matches(row) && row.all { it.code < 128 })
            // offset dalam xref menunjuk tepat ke "N 0 obj"
            val first = rows.first { it.endsWith("n") || it.endsWith("n\r") }
            val off = first.take(10).toInt()
            assertTrue("$tag: offset xref meleset", Regex("^\\d+ \\d+ obj").containsMatchIn(text.substring(off, off + 12)))
            assertEquals(1, PdfFile.open(out.toByteArray()).pages().size)
        }
    }

    private fun onePagePdf(): ByteArray {
        val content = "BT (QA) Tj ET".toByteArray(ISO_8859_1)
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>".toByteArray(ISO_8859_1),
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".toByteArray(ISO_8859_1),
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Resources << >> /Contents 4 0 R >>".toByteArray(ISO_8859_1),
            ("<< /Length ${content.size} >>\nstream\n".toByteArray(ISO_8859_1) + content + "\nendstream".toByteArray(ISO_8859_1))
        )
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(ISO_8859_1))
        val offsets = mutableListOf(0)
        objects.forEachIndexed { i, body ->
            offsets.add(out.size())
            out.write("${i + 1} 0 obj\n".toByteArray(ISO_8859_1)); out.write(body); out.write("\nendobj\n".toByteArray(ISO_8859_1))
        }
        val xref = out.size()
        out.write("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n".toByteArray(ISO_8859_1))
        for (o in offsets.drop(1)) out.write("%010d 00000 n \n".format(Locale.ROOT, o).toByteArray(ISO_8859_1))
        out.write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n".toByteArray(ISO_8859_1))
        return out.toByteArray()
    }
}
