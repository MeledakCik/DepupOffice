package cloud.depup.office

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CvTemplateTest {
    private fun build(fill: (DocxWriter) -> Unit, size: String = "A4", margin: Int = 0): DocxDocument {
        val f = File.createTempFile("templat", ".docx").apply { deleteOnExit() }
        val w = DocxWriter(f, size, margin)
        w.beginPage(); fill(w); w.finish()
        return DocxDocument.open(f) ?: error("docx tidak bisa dibuka")
    }

    @Test fun keduaTemplatTerbukaDiEditorDanTabelMuat() {
        for (fill in listOf(CvTemplate::fill, CvTemplate::fillTwoColumn)) for (m in 0..2) for (s in listOf("A4", "F4", "Letter")) {
            val d = build(fill, s, m)
            val room = d.page!!.textWidth
            val tables = d.body.filterIsInstance<ETable>()
            assertTrue(tables.isNotEmpty())
            tables.forEach { assertTrue("${it.grid.sum()} > $room", it.grid.sum() <= room + 2); assertTrue(it.simple) }
        }
    }

    @Test fun posisiTabelTerbacaDariDokumen() {
        val x = "<w:tbl><w:tblPr><w:jc w:val=\"center\"/></w:tblPr><w:tblGrid><w:gridCol w:w=\"900\"/></w:tblGrid><w:tr><w:tc><w:p><w:pPr><w:jc w:val=\"right\"/></w:pPr></w:p></w:tc></w:tr></w:tbl><w:p/>"
        assertEquals(1, build({ it.raw(x) }).body.filterIsInstance<ETable>().single().align)
    }
}
