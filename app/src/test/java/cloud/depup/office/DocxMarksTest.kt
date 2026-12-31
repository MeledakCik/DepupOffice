package cloud.depup.office

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Tautan, komentar, dan catatan kaki dokumen Word: dibaca dari berkas buatan (tanpa data pengguna), diubah, disimpan,
 * lalu dibuka lagi. Berkas yang tidak diubah harus sama persis bita demi bita.
 */
class DocxMarksTest {
    // ------------------------------------------------------------------ berkas uji
    private val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\" xmlns:w15=\"http://schemas.microsoft.com/office/word/2012/wordml\""
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
    private fun r(t: String, p: String = "") = "<w:r>${if (p.isEmpty()) "" else "<w:rPr>$p</w:rPr>"}<w:t xml:space=\"preserve\">$t</w:t></w:r>"
    private fun p(vararg x: String) = "<w:p>${x.joinToString("")}</w:p>"
    private fun fld(ins: String, body: String) = "<w:r><w:fldChar w:fldCharType=\"begin\"/></w:r><w:r><w:instrText xml:space=\"preserve\"> $ins </w:instrText></w:r><w:r><w:fldChar w:fldCharType=\"separate\"/></w:r>$body<w:r><w:fldChar w:fldCharType=\"end\"/></w:r>"
    private fun from(i: Int) = "<w:commentRangeStart w:id=\"$i\"/>"
    private fun to(i: Int) = "<w:commentRangeEnd w:id=\"$i\"/><w:r><w:commentReference w:id=\"$i\"/></w:r>"
    private fun comment(i: Int, who: String, t: String, pid: String) = "<w:comment w:id=\"$i\" w:author=\"$who\" w:date=\"2026-01-02T03:04:05Z\" w:initials=\"${who.take(1)}\"><w:p w14:paraId=\"$pid\"><w:r><w:t>$t</w:t></w:r></w:p></w:comment>"
    private fun foot(i: Int, t: String) = "<w:footnote w:id=\"$i\"><w:p><w:r><w:footnoteRef/></w:r>${r(" $t")}</w:p></w:footnote>"

    private val body = p("<w:bookmarkStart w:id=\"50\" w:name=\"bab1\"/>", r("Bab satu"), "<w:bookmarkEnd w:id=\"50\"/>") +
        p(r("Buka "), "<w:hyperlink r:id=\"rIdL\" w:history=\"1\">${r("situs ini")}</w:hyperlink>", r(" atau ke "), "<w:hyperlink w:anchor=\"bab1\">${r("bab satu")}</w:hyperlink>", r(" saja.")) +
        p(r("Lewat "), fld("HYPERLINK \"https://contoh.id/f\"", r("field")), r(" juga.")) +
        p(r("Angka "), from(0), from(1), r("tujuh belas"), to(0), to(1), r(" dicek"), "<w:r><w:rPr><w:vertAlign w:val=\"superscript\"/></w:rPr><w:footnoteReference w:id=\"2\"/></w:r>", r(".")) +
        p(from(2), r("Awal rentang")) + p(r("tengah")) + p(r("akhir"), to(2), r(" sisa")) +
        p(r("Tanda sendiri"), "<w:r><w:footnoteReference w:customMarkFollows=\"1\" w:id=\"3\"/><w:t>*</w:t></w:r>", r(" lalu"), "<w:r><w:footnoteReference w:id=\"4\"/></w:r>")

    private fun file(doc: String = body, authorA: String = "Budi", target: String = "https://contoh.id/halaman"): File {
        val parts = linkedMapOf(
            "[Content_Types].xml" to "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
            "_rels/.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"${rel}officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            "word/_rels/document.xml.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rIdC\" Type=\"${rel}comments\" Target=\"comments.xml\"/><Relationship Id=\"rIdX\" Type=\"http://schemas.microsoft.com/office/2011/relationships/commentsExtended\" Target=\"commentsExtended.xml\"/><Relationship Id=\"rIdF\" Type=\"${rel}footnotes\" Target=\"footnotes.xml\"/><Relationship Id=\"rIdL\" Type=\"${rel}hyperlink\" Target=\"$target\" TargetMode=\"External\"/></Relationships>",
            "word/document.xml" to "<w:document $w><w:body>$doc<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>",
            "word/comments.xml" to "<w:comments $w>${comment(0, authorA, "Cek angkanya", "0A000001")}${comment(1, "Siti", "Sudah benar", "0A000002")}${comment(2, authorA, "Terlalu panjang", "0A000003")}</w:comments>",
            "word/commentsExtended.xml" to "<w15:commentsEx $w><w15:commentEx w15:paraId=\"0A000001\" w15:done=\"0\"/><w15:commentEx w15:paraId=\"0A000002\" w15:paraIdParent=\"0A000001\" w15:done=\"0\"/><w15:commentEx w15:paraId=\"0A000003\" w15:done=\"1\"/></w15:commentsEx>",
            "word/footnotes.xml" to "<w:footnotes $w><w:footnote w:type=\"separator\" w:id=\"0\"><w:p><w:r><w:separator/></w:r></w:p></w:footnote><w:footnote w:type=\"continuationSeparator\" w:id=\"1\"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>${foot(2, "Sumber: BPS.")}${"<w:footnote w:id=\"3\"><w:p>${r("* Tanda buatan.")}</w:p></w:footnote>"}${foot(4, "Catatan ketiga.")}</w:footnotes>"
        )
        val f = File.createTempFile("tanda", ".docx").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z -> for ((n, x) in parts) { z.putNextEntry(ZipEntry(n)); z.write(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>$x").toByteArray()); z.closeEntry() } }
        return f
    }
    private fun open(f: File) = DocxDocument.open(f) ?: error("tidak bisa dibuka")
    private fun DocxDocument.saved(): File = File.createTempFile("tanda", ".docx").apply { deleteOnExit() }.also { save(it) }
    private fun parts(f: File) = ZipFile(f).use { z -> z.entries().toList().associate { it.name to z.getInputStream(it).readBytes() } }
    private fun xml(f: File, n: String = "word/document.xml") = String(parts(f)[n] ?: error("tidak ada $n"))
    private fun DocxDocument.para(t: String) = allParas().first { it.text.contains(t) }
    /** Teks dengan tandanya: `[alamat|teks]`, `{0,1:teks}`, `<k1>`. */
    private fun show(d: DocxDocument, e: EPara): String {
        val lb = d.noteLabels(); val sb = StringBuilder(); var on = ""
        for (i in e.text.indices) {
            val f = e.fmts[i]; val k = (f.link?.let { "[$it|" } ?: "") + (f.cm?.let { "{${it.joinToString(",")}:" } ?: "")
            if (k != on) { sb.append("}".repeat(on.count { it == '{' })).append("]".repeat(on.count { it == '[' })).append(k); on = k }
            sb.append(f.note?.let { "<${if (it.end) "a" else "k"}${lb[it]}>" } ?: e.text[i])
        }
        return sb.append("}".repeat(on.count { it == '{' })).append("]".repeat(on.count { it == '[' })).toString()
    }
    private fun all(d: DocxDocument) = d.allParas().map { show(d, it) }
    private fun EPara.each(from: Int, to: Int, f: (CharFmt) -> CharFmt) { fmts = Array(fmts.size) { if (it in from until to) f(fmts[it]) else fmts[it] } }

    // ------------------------------------------------------------------ baca & simpan

    @Test fun readsLinksCommentsAndNotes() {
        val d = open(file())
        assertEquals(listOf(
            "Bab satu", "Buka [https://contoh.id/halaman|situs ini] atau ke [#bab1|bab satu] saja.", "Lewat [https://contoh.id/f|field] juga.",
            "Angka {0:tujuh belas} dicek<k1>.", "{2:Awal rentang}", "{2:tengah}", "{2:akhir} sisa", "Tanda sendiri<k>* lalu<k2>"), all(d))
        assertEquals(listOf("Budi -1 false", "Siti 0 false", "Budi -1 true"), d.comments.map { "${it.author} ${it.parent} ${it.done}" })
        assertTrue(d.notes[NoteRef(false, 3)]!!.custom)
        assertEquals("Sumber: BPS.", d.notes[NoteRef(false, 2)]!!.text)
    }

    @Test fun untouchedDocumentStaysByteIdentical() {
        val f = file(); val a = parts(f); val b = parts(open(f).saved())
        assertEquals(a.keys, b.keys)
        for ((n, x) in a) assertArrayEquals(n, x, b.getValue(n))
    }

    @Test fun editsSurviveSaveAndReopen() {
        val d = open(file())
        // tautan baru, komentar baru + balasan, catatan baru di depan yang lama (nomor bergeser)
        d.para("Lewat").each(0, 5) { MarkRules.linked(it, "mailto:halo@contoh.id", d.linkLook()) }
        val id = d.newCommentId()
        d.para("Bab satu").each(4, 8) { it.plusCm(id) }
        d.comments = d.comments + DocComment(id, -1, "Ani & Co", "AC", "2026-02-03T04:05:06Z", "Judul \"baru\"?\nBaris dua") + DocComment(d.newCommentId(), 0, "Ani & Co", "AC", null, "Setuju")
        val n = d.newNoteRef(false); val e = d.para("Angka")
        d.notes = d.notes + (n to DocNote(n, "Paling depan\nparagraf kedua"))
        e.text = "Angka$NOTE_CHAR" + e.text.substring(5); e.fmts = e.fmts.copyOfRange(0, 5) + CharFmt(va = 1, note = n) + e.fmts.copyOfRange(5, e.fmts.size)
        val f = d.saved(); val x = open(f)
        assertEquals(all(d), all(x))
        assertEquals("Angka<k1> {0:tujuh belas} dicek<k2>.", show(x, x.para("Angka")))
        assertEquals(d.liveComments().map { "${it.author}|${it.text}|${it.done}|${it.parent < 0}" }, x.liveComments().map { "${it.author}|${it.text}|${it.done}|${it.parent < 0}" })
        assertEquals(d.noteLabels().map { (r, l) -> l to d.notes[r]!!.text }, x.noteLabels().map { (r, l) -> l to x.notes[r]!!.text })
        // yang tidak disentuh tetap: tanda buatan sendiri & isi catatan lamanya
        assertTrue(xml(f).contains("w:customMarkFollows=\"1\""))
        assertTrue(xml(f, "word/footnotes.xml").contains("* Tanda buatan."))
    }

    @Test fun splittingAParagraphCarriesItsMarksAlong() {
        val d = open(file()); val e = d.para("Tanda sendiri"); val at = 6
        val rest = EPara.blank(-1, ParaFmt()).also { it.text = e.text.substring(at); it.fmts = e.fmts.copyOfRange(at, e.fmts.size) }
        e.text = e.text.substring(0, at); e.fmts = e.fmts.copyOf(at).requireNoNulls()
        d.body.add(d.body.indexOf(e) + 1, rest)
        val f = d.saved(); val x = open(f)
        assertEquals("sendiri<k>* lalu<k2>", show(x, x.para("sendiri")))      // tanda buatan sendiri tetap tidak ikut dinomori
        assertEquals(all(d), all(x))
    }

    @Test fun removingMarksCleansTheFile() {
        val d = open(file())
        for (e in d.allParas()) { e.each(0, e.fmts.size) { f -> f.minusCm(0).minusCm(2).let { if (it.link != null) MarkRules.unlinked(it, d.linkLook()) else it } } }
        d.comments = emptyList()
        val e = d.para("dicek"); val k = e.text.indexOf(NOTE_CHAR)
        e.fmts = e.fmts.copyOfRange(0, k) + e.fmts.copyOfRange(k + 1, e.fmts.size); e.text = e.text.removeRange(k, k + 1)
        val f = d.saved(); val x = xml(f)
        for (t in listOf("commentRange", "commentReference", "w:hyperlink", "HYPERLINK")) assertFalse(t, x.contains(t))
        assertFalse("relasi tautan", xml(f, "word/_rels/document.xml.rels").contains("contoh.id"))
        assertFalse("isi catatan", xml(f, "word/footnotes.xml").contains("Sumber: BPS."))
        val r = open(f)
        assertEquals("Buka situs ini atau ke bab satu saja.", show(r, r.para("Buka"))); assertTrue(r.comments.isEmpty())
        assertEquals("Tanda sendiri<k>* lalu<k1>", show(r, r.para("Tanda sendiri")))
    }

    @Test fun firstNoteAfterRemovingAllNeverTakesASeparatorsNumber() {
        // garis pemisah berkas ini bernomor 0 dan 1; dulu catatan pertama sesudah semuanya dihapus memakai nomor 1 dan isinya hilang
        val d = open(file())
        for (e in d.allParas()) { val keep = e.text.indices.filter { e.fmts[it].note == null }; e.fmts = Array(keep.size) { e.fmts[keep[it]] }; e.text = keep.joinToString("") { e.text[it].toString() } }
        val x = open(d.saved()); assertTrue(x.notes.isEmpty())
        val n = x.newNoteRef(false); val e = x.para("Bab satu")
        x.notes = x.notes + (n to DocNote(n, "Catatan pertama lagi")); e.text += NOTE_CHAR; e.fmts = e.fmts + CharFmt(note = n)
        val y = open(x.saved())
        assertEquals("Bab satu<k1>", show(y, y.para("Bab satu"))); assertEquals("Catatan pertama lagi", y.notes.values.single().text)
    }

    @Test fun textPutInsideACommentBelongsToIt() {
        val d = open(file()); val e = d.para("tengah")
        val n = d.newNoteRef(false); d.notes = d.notes + (n to DocNote(n, "di tengah"))
        e.text = "${NOTE_CHAR}tengah"; e.fmts = arrayOf(CharFmt(note = n)) + e.fmts
        d.body.add(d.body.indexOf(e), EPara.blank(-1, ParaFmt()).also { it.text = "sisipan"; it.fmts = Array(7) { CharFmt.EMPTY } })
        assertEquals(listOf(d.para("sisipan"), e), d.joinComments())
        assertEquals(emptyList<EPara>(), d.joinComments())
        assertEquals("{2:sisipan}", show(d, d.para("sisipan")))
        assertEquals(all(d), all(open(d.saved())))
    }

    // ------------------------------------------------------------------ aturan menulis & alamat

    @Test fun typingInsideALinkExtendsItButNotAtItsEdge() {
        val look = CharFmt(color = 0x0563C1, u = true)
        val on = MarkRules.linked(CharFmt.EMPTY, "https://a.id", look)
        fun typed(t: String, at: Int, vararg f: CharFmt) = arrayOf(*f).also { MarkRules.mend(t, it, at, 1, "", null, look) }
        assertEquals("https://a.id", typed("abXcd", 2, on, on, on, on, on)[2].link)
        typed("abcX", 3, on, on, on, on)[3].let { assertNull(it.link); assertNull(it.color) }
        assertNull(typed("Xabc", 0, on, on, on, on)[0].link)
    }

    @Test fun addressesAreNormalizedAndUnsafeOnesNeverOpen() {
        assertEquals("https://contoh.id/a?b=1", DocLinks.normalize(" contoh.id/a?b=1 ", DocLinks.Kind.WEB))
        assertEquals("mailto:halo@contoh.id", DocLinks.normalize("halo@contoh.id", DocLinks.Kind.MAIL))
        assertNull(DocLinks.normalize("bukan alamat", DocLinks.Kind.WEB))
        assertFalse(DocLinks.canOpen("javascript:alert(1)")); assertFalse(DocLinks.canOpen("file:///sdcard/x")); assertTrue(DocLinks.canOpen("https://contoh.id"))
        assertEquals("https://contoh.id/x#bagian", DocLinks.ofField("HYPERLINK \"https://contoh.id/x\" \\l \"bagian\" \\o \"tip\""))
        assertEquals("#bab1", DocLinks.ofField(" HYPERLINK \\l \"bab1\" ")); assertNull(DocLinks.ofField("PAGE"))
        val t = "lihat (www.contoh.id/a). "
        val (at, url) = DocLinks.typed(t, t.length - 1)!!
        assertEquals("www.contoh.id/a", t.substring(at.first, at.last + 1)); assertEquals("https://www.contoh.id/a", url)
    }

    // ------------------------------------------------------------------ mode baca

    private fun page(f: File) = DocxHtml.render(f.readBytes(), "uji")

    @Test fun readingModePlacesNotesCommentsAndLinks() {
        val d = page(file()); val h = d.html
        assertTrue(h.contains("<a href=\"https://contoh.id/halaman\">")); assertTrue(h.contains("<a href=\"https://contoh.id/f\">"))
        assertTrue(h.contains("<a class=\"go\" href=\"#b-bab1\">") && h.contains("id=\"b-bab1\""))
        // catatan kaki disusun terpisah untuk ditaruh di kaki halamannya; yang bertanda sendiri tidak ikut dinomori
        val foot = h.substringAfter("<div id=\"fnotes\">")
        assertTrue(foot.contains("data-n=\"f:2\"") && foot.contains("Sumber: BPS."))
        assertEquals(listOf("f:2" to "1", "f:3" to "", "f:4" to "2"), d.marks!!.notes.map { it.key to it.value.label })
        assertEquals(mapOf(0 to "tujuh belas", 2 to "Awal rentang tengah akhir"), d.marks!!.quotes)
        assertEquals(listOf(0, 1, 2), d.marks!!.comments.map { it.id })
        d.close()
    }

    @Test fun documentTextCannotBreakOutOfThePageScript() {
        val h = page(file(authorA = "&lt;/script&gt;&lt;script&gt;alert(1)&lt;/script&gt;\\&quot;")).html
        assertFalse(h.contains("<script>alert(1)"))
        assertEquals(1, Regex("<script>").findAll(h).count()); assertEquals(1, Regex("</script>").findAll(h).count())
        // alamat yang bisa menjalankan skrip tidak pernah menjadi tautan
        val js = page(file(target = "javascript:alert(1)")).html
        assertFalse(js.contains("javascript:")); assertTrue(js.contains("situs ini"))
    }

    @Test fun searchingBackwardsNeverReturnsWhatLiesAhead() {
        // nomor catatan tepat sebelum hasilnya: dulu hasil yang sama terus ditemukan lagi, dan "ganti semua" tidak pernah selesai
        val t = "a${NOTE_CHAR}ab"; assertEquals(2..2, MarkRules.find(t, "a", t.length, true, last = true))
        assertEquals(0..0, MarkRules.find(t, "a", 1, true, last = true)); assertEquals(null, MarkRules.find("${NOTE_CHAR}ab", "a", 0, true, last = true))
        assertEquals(0..3, MarkRules.find(t, "aab", 0, true, last = true))
    }
}
