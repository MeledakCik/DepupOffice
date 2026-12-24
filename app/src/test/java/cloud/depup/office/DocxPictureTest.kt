package cloud.depup.office

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Gambar editor Word: potongan & ukuran harus selamat dari simpan → buka → ubah lagi, tanpa merusak gambar aslinya. */
class DocxPictureTest {
    private fun tmp() = File.createTempFile("gambar", ".docx").apply { deleteOnExit() }
    private fun DocxDocument.saved(): Pair<File, DocxDocument> { val f = tmp(); save(f); return f to (DocxDocument.open(f) ?: error("tidak bisa dibuka lagi")) }
    private fun xml(f: File) = ZipFile(f).use { z -> String(z.getInputStream(z.getEntry("word/document.xml")).readBytes()) }
    private fun media(f: File) = ZipFile(f).use { z -> z.entries().toList().filter { it.name.startsWith("word/media/") }.map { z.getInputStream(it).readBytes() } }
    private fun para(d: DocxDocument) = d.allParas().single { it.images.isNotEmpty() }

    private val original = byteArrayOf(1, 2, 3, 4)
    private val crop = Crop(0.1f, 0.2f, 0.3f, 0f)

    private fun inserted(): Pair<File, DocxDocument> {
        val f = tmp()
        val w = DocxWriter(f); w.beginPage(); w.finish()
        val d = DocxDocument.open(f)!!
        d.body.add(EImage(original, "png", 400, 200, 0.5f, crop, 1f, 2))
        return d.saved()
    }

    @Test fun croppedPictureStaysWholeAndEditableAfterReopen() {
        val (f, d) = inserted()
        val p = para(d); val im = p.images.single()
        assertTrue(im.editable && im.bakeable)
        assertEquals(0.1f, im.crop.l, 1e-4f); assertEquals(0.2f, im.crop.t, 1e-4f); assertEquals(0.3f, im.crop.r, 1e-4f)
        assertEquals(d.page!!.textWidth * 635L / 2, im.cx)
        assertEquals((200 * 0.8) / (400 * 0.6), im.cy.toDouble() / im.cx, 1e-3)   // proporsi bagian yang tampil
        assertEquals(2, p.pf.align)
        assertArrayEquals(original, media(f).single())
    }

    @Test fun editingExistingPictureWritesOnlyWhatChanged() {
        val (f0, d) = inserted()
        val p = para(d); val im = p.images.single()
        p.images[0] = im.with(cx = im.cx / 2, cy = im.cy / 2, crop = Crop(0f, 0.5f, 0f, 0f))
        val (f1, d1) = d.saved()
        val now = para(d1).images.single()
        assertEquals(im.cx / 2, now.cx); assertEquals(im.cy / 2, now.cy); assertEquals(0.5f, now.crop.t, 1e-4f); assertEquals(0f, now.crop.l, 1e-4f)
        assertEquals(1, Regex("<a:srcRect").findAll(xml(f1)).count())
        assertTrue("xfrm ikut", xml(f1).contains("<a:ext cx=\"${im.cx / 2}\""))
        assertArrayEquals(media(f0).single(), media(f1).single())
        // potongan dibatalkan
        para(d1).images[0] = now.with(crop = Crop.NONE)
        assertTrue(para(d1.saved().second).images.single().crop.none)
    }

    @Test fun addingCropToUncroppedPictureKeepsSchemaOrder() {
        val f = tmp(); val w = DocxWriter(f); w.beginPage(); w.finish()
        val d = DocxDocument.open(f)!!
        d.body.add(EImage(original, "png", 400, 200))
        val d1 = d.saved().second
        para(d1).images.let { it[0] = it[0].with(crop = crop) }
        val x = xml(d1.saved().first)
        assertTrue(x.indexOf("<a:blip") < x.indexOf("<a:srcRect") && x.indexOf("<a:srcRect") < x.indexOf("<a:stretch"))
    }

    private val framed = PicStyle(PicStyle.ROUND, 0.25f, 3f, 0x1F5EFF, true, 0.6f)

    @Test fun frameAndAltTextSurviveSaveForNewPicture() {
        val f = tmp(); val w = DocxWriter(f); w.beginPage(); w.finish()
        val d = DocxDocument.open(f)!!
        d.body.add(EImage(original, "png", 400, 200, style = framed, alt = "Foto \"tim\" & ketua"))
        val im = para(d.saved().second).images.single()
        assertEquals(framed, im.style); assertEquals("Foto \"tim\" & ketua", im.alt)
    }

    @Test fun frameIsAddedChangedAndRemovedOnExistingPicture() {
        var d = inserted().second
        fun set(s: PicStyle): String { para(d).images.let { it[0] = it[0].with(style = s) }; val (f, n) = d.saved(); d = n; assertEquals(s, para(n).images.single().style); return xml(f) }
        val x = set(framed)
        // urutan skema: geometri → garis → efek; tiap elemen tepat satu
        val order = listOf("<a:prstGeom", "<a:ln ", "<a:effectLst>", "</pic:spPr>").map { x.indexOf(it) }
        assertEquals(order.sorted(), order); assertTrue(order.all { it > 0 })
        assertTrue(x.indexOf("<wp:extent ") < x.indexOf("<wp:effectExtent ") && x.indexOf("<wp:effectExtent ") < x.indexOf("<wp:docPr "))
        val y = set(PicStyle(PicStyle.OVAL, lineW = 1.5f, lineColor = 0xE5484D))
        for (e in listOf("<a:prstGeom", "<a:ln ", "<wp:effectExtent ")) assertEquals(e, 1, y.split(e).size - 1)
        assertTrue("alphaModFix" !in y && "outerShdw" !in y)
        assertEquals(0.1f, para(d).images.single().crop.l, 1e-4f)      // potongan tidak ikut berubah
        set(PicStyle.NONE)
        set(framed)                                                    // bisa dipasang lagi
    }

    @Test fun replacedPictureIsWrittenAndUntouchedOneIsNot() {
        val (f0, d) = inserted()
        assertEquals(xml(f0), xml(d.saved().first))      // tidak diubah → XML sama persis
        para(d).images.let { it[0] = it[0].with(media = PicMedia(byteArrayOf(9, 9), "jpeg", 10, 10)) }
        val (f1, d1) = d.saved()
        assertTrue(media(f1).any { it.contentEquals(byteArrayOf(9, 9)) })
        val rid = para(d1).images.single().rId
        assertTrue(rid != para(DocxDocument.open(f0)!!).images.single().rId)
        assertTrue(ZipFile(f1).use { z -> String(z.getInputStream(z.getEntry("word/_rels/document.xml.rels")).readBytes()) }.contains("Id=\"$rid\""))
    }
}
