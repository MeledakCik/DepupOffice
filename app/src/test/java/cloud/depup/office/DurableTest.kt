package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files as NioFiles

/** Modul 11 (fault injection ringan): berkas lama tak pernah rusak/hilang bila hasil baru tidak valid. */
class DurableTest {
    private fun dir(): File = NioFiles.createTempDirectory("durable").toFile()

    @Test fun validResultReplacesOriginalAndRemovesPart() {
        val d = dir(); val out = File(d, "a.txt").apply { writeText("lama") }
        val tmp = File(d, "a.txt" + Durable.PART).apply { writeText("baru") }
        Durable.commit(tmp, out)
        assertEquals("baru", out.readText()); assertFalse(tmp.exists())
    }

    @Test fun invalidResultKeepsOriginalIntact() {
        val d = dir(); val out = File(d, "a.docx").apply { writeText("asli") }
        val tmp = File(d, "a.docx" + Durable.PART).apply { writeText("bukan zip") }   // serialisasi terputus / rusak
        try { Durable.commit(tmp, out, Durable.validZip("word/document.xml")); fail("harus ditolak") } catch (_: java.io.IOException) {}
        assertEquals("asli", out.readText()); assertFalse(tmp.exists())
    }

    @Test fun emptyResultRejected() {
        val d = dir(); val out = File(d, "a.json").apply { writeText("{\"x\":1}") }
        val tmp = File(d, "a.json" + Durable.PART).apply { writeText("") }   // disk penuh: berkas kosong
        try { Durable.commit(tmp, out); fail("harus ditolak") } catch (_: java.io.IOException) {}
        assertEquals("{\"x\":1}", out.readText())
    }

    @Test fun pdfValidationNeedsHeaderAndEof() {
        val d = dir()
        val ok = File(d, "ok.pdf").apply { writeText("%PDF-1.7\n1 0 obj\n<<>>\nendobj\ntrailer\n%%EOF\n") }
        val cut = File(d, "cut.pdf").apply { writeText("%PDF-1.7\n1 0 obj\n<<>>\nendobj\n") }   // terpotong
        assertTrue(Durable.validPdf(ok)); assertFalse(Durable.validPdf(cut))
    }

    @Test fun cleanupRemovesOnlyStaleParts() {
        val d = dir()
        val stale = File(d, "x.docx.part").apply { writeText("s"); setLastModified(1000L) }
        val fresh = File(d, "y.docx.part").apply { writeText("f") }
        val keep = File(d, "z.docx").apply { writeText("k"); setLastModified(1000L) }
        Durable.cleanupParts(d, System.currentTimeMillis() - 60_000L)
        assertFalse(stale.exists()); assertTrue(fresh.exists()); assertTrue(keep.exists())
    }
}
