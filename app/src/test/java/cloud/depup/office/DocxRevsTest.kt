package cloud.depup.office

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
 * Lacak perubahan dokumen Word: dibaca dari berkas buatan (tanpa data pengguna), disunting, diterima atau ditolak,
 * disimpan, lalu dibuka lagi. Paragraf yang tidak disentuh harus tertulis persis seperti semula.
 */
class DocxRevsTest {
    private val ns = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
    private var id = 100
    private fun by(who: String) = "w:id=\"${id++}\" w:author=\"$who\" w:date=\"2026-01-02T03:04:00Z\""
    private fun r(t: String, p: String = "") = "<w:r>${if (p.isEmpty()) "" else "<w:rPr>$p</w:rPr>"}<w:t xml:space=\"preserve\">$t</w:t></w:r>"
    private fun d(t: String) = "<w:r><w:delText xml:space=\"preserve\">$t</w:delText></w:r>"
    private fun ins(who: String, x: String) = "<w:ins ${by(who)}>$x</w:ins>"
    private fun del(who: String, x: String) = "<w:del ${by(who)}>$x</w:del>"
    private fun p(vararg x: String, pr: String = "") = "<w:p>${if (pr.isEmpty()) "" else "<w:pPr>$pr</w:pPr>"}${x.joinToString("")}</w:p>"
    private fun cell(t: String) = "<w:tc><w:tcPr><w:tcW w:w=\"3000\" w:type=\"dxa\"/></w:tcPr>${p(r(t))}</w:tc>"
    private fun row(a: String, b: String, pr: String = "") = "<w:tr>$pr${cell(a)}${cell(b)}</w:tr>"

    private val body = p(r("Harga "), del("Budi", d("lama")), ins("Budi", r("baru")), r(" berlaku besok.")) +
        p(ins("Budi", r("Kalimat Budi ") + del("Sari", d("dicoret Sari ")) + r("tetap.")), r(" Ekor.")) +
        p(r("Biasa "), r("dulu miring", "<w:b/><w:rPrChange ${by("Sari")}><w:rPr><w:i/></w:rPr></w:rPrChange>"), r(" lagi.")) +
        p(r("Satu"), pr = "<w:rPr><w:del ${by("Budi")}/></w:rPr>") + p(r("dua")) +
        p(r("Tiga"), pr = "<w:rPr><w:ins ${by("Budi")}/></w:rPr>") + p(r("empat"), pr = "<w:jc w:val=\"center\"/><w:pPrChange ${by("Sari")}><w:pPr/></w:pPrChange>") +
        "<w:tbl><w:tblPr><w:tblW w:w=\"6000\" w:type=\"dxa\"/></w:tblPr><w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>${row("a", "b")}${row("c", "d", "<w:trPr><w:ins ${by("Budi")}/></w:trPr>")}${row("e", "f", "<w:trPr><w:del ${by("Sari")}/></w:trPr>")}</w:tbl>" +
        p(r("Penutup."))

    private fun file(doc: String = body, settings: String? = null): File {
        val parts = linkedMapOf(
            "[Content_Types].xml" to "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                (if (settings == null) "" else "<Override PartName=\"/word/settings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml\"/>") + "</Types>",
            "_rels/.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"${rel}officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            "word/document.xml" to "<w:document $ns><w:body>$doc<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr></w:body></w:document>")
        if (settings != null) { parts["word/settings.xml"] = "<w:settings $ns>$settings</w:settings>"; parts["word/_rels/document.xml.rels"] = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rIdS\" Type=\"${rel}settings\" Target=\"settings.xml\"/></Relationships>" }
        val f = File.createTempFile("lacak", ".docx").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z -> for ((n, x) in parts) { z.putNextEntry(ZipEntry(n)); z.write(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>$x").toByteArray()); z.closeEntry() } }
        return f
    }
    private fun open(f: File) = DocxDocument.open(f) ?: error("tidak bisa dibuka")
    private fun DocxDocument.saved(): File = File.createTempFile("lacak", ".docx").apply { deleteOnExit() }.also { save(it) }
    private fun xml(f: File, n: String = "word/document.xml") = ZipFile(f).use { z -> String(z.getInputStream(z.getEntry(n)).readBytes()) }

    /** Teks dengan tandanya: `+B(tambahan)`, `-S(hapusan)`, `*S(format)`; `¶+B` dan `¶-B` = akhir paragrafnya. */
    private fun show(e: EPara): String {
        val sb = StringBuilder(); var on = ""
        fun mark(f: CharFmt?) = if (f == null) "" else (f.ins?.let { "+" + it.author[0] } ?: "") + (f.del?.let { "-" + it.author[0] } ?: "") + (f.was?.let { "*" + it.rev.author[0] } ?: "")
        for (i in e.text.indices) { val k = mark(e.fmts[i]); if (k != on) { if (on.isNotEmpty()) sb.append(')'); if (k.isNotEmpty()) sb.append(k).append('('); on = k }; sb.append(e.text[i]) }
        if (on.isNotEmpty()) sb.append(')')
        e.markIns?.let { sb.append("¶+").append(it.author[0]) }; e.markDel?.let { sb.append("¶-").append(it.author[0]) }; e.pfWas?.let { sb.append("¶*").append(it.rev.author[0]) }
        return sb.toString()
    }
    private fun all(d: DocxDocument) = d.allParas().map(::show)
    private val first = listOf("Harga -B(lama)+B(baru) berlaku besok.", "+B(Kalimat Budi )+B-S(dicoret Sari )+B(tetap.) Ekor.", "Biasa *S(dulu miring) lagi.", "Satu¶-B", "dua", "Tiga¶+B", "empat¶*S", "a", "b", "c", "d", "e", "f", "Penutup.")
    private val me = Rev("Ival", "2026-12-31T10:00:00Z")

    /** Mengetik lewat editor: [n] huruf [new] menggantikan [cut] huruf di [at]. */
    private fun type(e: EPara, at: Int, cut: Int, new: String, back: Boolean = true, who: Rev = me): Int {
        val old = e.text.substring(at, at + cut); val of = e.fmts.copyOfRange(at, at + cut)
        val t = e.text.replaceRange(at, at + cut, new); val near = e.fmts.getOrNull(at - 1) ?: CharFmt.EMPTY
        val f = e.fmts.copyOfRange(0, at) + Array(new.length) { near } + e.fmts.copyOfRange(at + cut, e.fmts.size)
        MarkRules.mend(t, f, at, new.length, old, of, CharFmt.EMPTY)
        val x = RevRules.edit(t, f, at, new.length, old, of, who, back); e.text = t.substring(0, x.at) + x.text + t.substring(x.at); e.fmts = x.all; return x.caret
    }

    // ------------------------------------------------------------------ baca & simpan

    @Test fun readsEveryKindOfChange() {
        val d = open(file()); assertEquals(first, all(d)); assertFalse(d.tracking)
        assertEquals("Harga baru berlaku besok.", d.allParas()[0].live); assertEquals(true, d.allParas()[2].fmts[8].was!!.old.i)
        val t = d.body.filterIsInstance<ETable>().single(); assertEquals(listOf(null, "Budi", null), t.rows.map { it.ins?.author }); assertEquals(listOf(null, null, "Sari"), t.rows.map { it.del?.author })
        val again = open(d.saved()); assertEquals(first, all(again)); assertEquals("berkas yang tidak diubah tetap sama", xml(file().also { id = 100 }).length, xml(d.saved()).length)
    }

    @Test fun untouchedParagraphsKeepTheirXml() {
        val f = file(); val d = open(f); type(d.allParas()[4], 3, 0, "!"); val a = xml(f); val b = xml(d.saved())
        fun ps(x: String) = Regex("<w:p>.*?</w:p>").findAll(x).map { it.value }.toList()
        val pa = ps(a); val pb = ps(b); assertEquals(pa.size, pb.size); for (k in pa.indices) if (k != 4) assertEquals("paragraf $k", pa[k], pb[k])
        assertTrue(pb[4], pb[4].contains("<w:ins ") && pb[4].contains(">!</w:t>"))
    }

    @Test fun textInsideDeletionsUsesItsOwnElement() {
        val d = open(file()); type(d.allParas()[13], 0, 4, ""); type(d.allParas()[0], 0, 6, ""); val x = xml(d.saved())
        assertTrue(Regex("<w:del [^>]*><w:r><w:delText[^>]*>Penu</w:delText></w:r></w:del>").containsMatchIn(x))
        for (m in Regex("<w:del [^/>]*>(.*?)</w:del>").findAll(x)) assertFalse(m.value, m.value.contains("<w:t>") || m.value.contains("<w:t "))
        assertEquals(listOf("-I(Harga )-B(lama)+B(baru) berlaku besok.", "-I(Penu)tup."), all(open(d.saved())).let { listOf(it[0], it[13]) })
    }

    @Test fun idsStayUnique() {
        val d = open(file()); type(d.allParas()[0], 2, 1, "X"); type(d.allParas()[13], 2, 0, "Y"); d.allParas()[4].markDel = me
        val ids = Regex("<w:(?:ins|del|rPrChange|pPrChange) w:id=\"(\\d+)\"").findAll(xml(d.saved())).map { it.groupValues[1] }.toList(); assertEquals(ids.size, ids.toSet().size)
    }

    // ------------------------------------------------------------------ mengetik

    @Test fun typingMarksOnlyWhatChanged() {
        fun e(t: String) = EPara(-1, t, Array(t.length) { CharFmt.EMPTY }, ParaFmt())
        e("rumah").let { type(it, 0, 5, "rumahn"); assertEquals("papan ketik menulis ulang katanya", "rumah+I(n)", show(it)); type(it, 0, 6, "ruma"); assertEquals("tambahan sendiri hilang, huruf asli dicoret", "ruma-I(h)", show(it)) }
        e("satu dua").let { assertEquals(5, type(it, 5, 3, "")); assertEquals("satu -I(dua)", show(it)); assertEquals("coretan yang dihapus lagi hanya dilewati", 4, type(it, 4, 1, "")); assertEquals("satu-I( dua)", show(it)) }
        e("satu dua").let { assertEquals("hapus maju: kursor sesudah coretannya", 4, type(it, 0, 4, "", back = false)); assertEquals("-I(satu) dua", show(it)) }
        e("satu dua").let { type(it, 0, 4, "tiga"); assertEquals("yang baru sesudah yang dihapus", "-I(satu)+I(tiga) dua", show(it)); type(it, 8, 0, "x"); assertEquals("-I(satu)+I(tigax) dua", show(it)); assertEquals("ketikan yang bersambung tetap satu perubahan", 1, it.fmts.mapNotNull { f -> f.ins }.distinct().size) }
        e("a😀b").let { type(it, 1, 2, ""); assertEquals("a-I(😀)b", show(it)) }
    }

    @Test fun othersInsertionsAreStruckNotErased() {
        val e = open(file()).allParas()[1]; type(e, 0, 8, ""); assertEquals("+B-I(Kalimat )+B(Budi )+B-S(dicoret Sari )+B(tetap.) Ekor.", show(e))
        type(e, 0, 0, "Isi "); assertEquals("+I(Isi )+B-I(Kalimat )+B(Budi )+B-S(dicoret Sari )+B(tetap.) Ekor.", show(e))
    }

    @Test fun formatChangesRememberTheOriginal() {
        val a = CharFmt(i = true); val b = RevRules.restyle(a, a.copy(b = true), me); assertEquals(a, b.was!!.old)
        assertNull("kembali ke semula", RevRules.restyle(b, b.copy(b = null), me).was); assertEquals(a, RevRules.restyle(b, b.copy(sz = 30), me).was!!.old)
        assertNull("tambahan sendiri tidak perlu jejak format", RevRules.restyle(CharFmt(ins = me), CharFmt(ins = me, b = true), me).was)
        val d = open(file()); val e = d.allParas()[13]; e.fmts = Array(e.fmts.size) { RevRules.restyle(e.fmts[it], e.fmts[it].copy(b = true), me) }; e.pfWas = ParaRev(me, e.pf); e.pf = e.pf.copy(align = 2)
        val x = xml(d.saved()); assertTrue(x, Regex("<w:rPr><w:b/><w:bCs/><w:rPrChange [^>]*><w:rPr/></w:rPrChange></w:rPr><w:t[^>]*>Penutup").containsMatchIn(x)); assertTrue(x, Regex("<w:pPr><w:jc w:val=\"right\"/><w:pPrChange [^>]*><w:pPr/></w:pPrChange></w:pPr>").containsMatchIn(x))
        val o = open(d.saved()).allParas()[13]; assertEquals("*I(Penutup.)¶*I", show(o)); assertNull(o.pfWas!!.old.align)
    }

    // ------------------------------------------------------------------ daftar, terima, tolak

    @Test fun listsChangesInReadingOrder() {
        val d = open(file()); val l = Revs.of(d.body, d)
        assertEquals(listOf("SWAP lama>baru", "INS Kalimat Budi >", "DEL dicoret Sari >", "INS tetap.>", "LOOK dulu miring>tebal, tidak miring", "DEL ¶>", "INS ¶>", "PARA empat>rata tengah", "ROW_INS c · d>", "ROW_DEL e · f>"), l.map { "${it.kind} ${it.text}>${it.more}" })
        assertTrue(l[0].has(d.allParas()[0], 7) && l[0].has(d.allParas()[0], 11) && !l[0].has(d.allParas()[0], 2))
    }

    private fun settled(accept: Boolean): DocxDocument { val d = open(file()); Revs.settle(d.body, Revs.of(d.body, d), accept); assertTrue(Revs.of(d.body, d).filter { it.kind != RevItem.Kind.INS }.isEmpty()); while (Revs.of(d.body, d).isNotEmpty()) Revs.settle(d.body, Revs.of(d.body, d), accept); return d }

    @Test fun acceptingEverythingLeavesTheFinalText() {
        val d = settled(true); val want = listOf("Harga baru berlaku besok.", "Kalimat Budi tetap. Ekor.", "Biasa dulu miring lagi.", "Satudua", "Tiga", "empat", "a", "b", "c", "d", "Penutup.")
        assertEquals(want, all(d)); assertEquals(true, d.allParas()[2].fmts[8].b); val f = d.saved(); assertEquals(want, all(open(f))); val x = xml(f)
        for (t in listOf("<w:ins", "<w:del", "Change", "delText")) assertFalse(t, x.contains(t))
    }

    @Test fun rejectingEverythingRestoresTheOriginal() {
        val d = settled(false); val want = listOf("Harga lama berlaku besok.", " Ekor.", "Biasa dulu miring lagi.", "Satu", "dua", "Tigaempat", "a", "b", "e", "f", "Penutup.")
        assertEquals(want, all(d)); d.allParas()[2].fmts[8].let { assertEquals(true, it.i); assertTrue(it.b != true) }; val f = d.saved(); val o = open(f); assertEquals(want, all(o)); assertNull(o.allParas()[5].pf.align)
        for (t in listOf("<w:ins", "<w:del", "Change", "delText")) assertFalse(t, xml(f).contains(t))
    }

    @Test fun oneDecisionLeavesTheOthers() {
        val d = open(file()); val l = Revs.of(d.body, d); Revs.settle(d.body, listOf(l[2]), false); Revs.settle(d.body, listOf(l[0]), true)
        assertEquals(listOf("Harga baru berlaku besok.", "+B(Kalimat Budi dicoret Sari tetap.) Ekor."), all(open(d.saved())).take(2))
    }

    @Test fun emptiedParagraphsDisappearWhenAccepted() {
        val d = open(file(p(r("satu")) + p(del("Budi", d("hapus")), pr = "<w:rPr><w:del ${by("Budi")}/></w:rPr>") + p(r("tiga"), pr = "<w:jc w:val=\"center\"/>")))
        assertTrue(d.allParas()[1].erased); Revs.settle(d.body, Revs.of(d.body), true); assertEquals(listOf("satu", "tiga"), all(d)); assertEquals(1, d.allParas()[1].pf.align); assertEquals(listOf("satu", "tiga"), all(open(d.saved())))
    }

    @Test fun movedTextIsOneChange() {
        val doc = p("<w:moveFromRangeStart ${by("Budi")} w:name=\"m1\"/>", "<w:moveFrom ${by("Budi")}>${r("pindah")}</w:moveFrom>", "<w:moveFromRangeEnd w:id=\"${id - 2}\"/>", r(" sisa")) + p(r("Ke "), "<w:moveToRangeStart ${by("Budi")} w:name=\"m1\"/>", "<w:moveTo ${by("Budi")}>${r("pindah")}</w:moveTo>", "<w:moveToRangeEnd w:id=\"${id - 2}\"/>")
        val f = file(doc); val d = open(f); val l = Revs.of(d.body, d); assertEquals(listOf("MOVE pindah"), l.map { "${it.kind} ${it.text}" }); Revs.settle(d.body, l, true)
        assertEquals(listOf(" sisa", "Ke pindah"), all(d)); assertFalse(xml(d.saved()).contains("move")); val b = open(f); Revs.settle(b.body, Revs.of(b.body, b), false); assertEquals(listOf("pindah sisa", "Ke "), all(open(b.saved())))
    }

    // ------------------------------------------------------------------ pengaturan

    @Test fun trackingSwitchIsStoredInTheFile() {
        val d = open(file()); d.tracking = true; val f = d.saved(); assertTrue(open(f).tracking); assertTrue(xml(f, "word/settings.xml").contains("<w:trackRevisions/>"))
        val g = open(file(settings = "<w:zoom w:percent=\"100\"/><w:trackRevisions/><w:defaultTabStop w:val=\"708\"/>")); assertTrue(g.tracking); g.tracking = false; val s = xml(g.saved(), "word/settings.xml"); assertTrue(s, s.contains("<w:zoom w:percent=\"100\"/><w:defaultTabStop w:val=\"708\"/>"))
        val h = open(file(settings = "<w:zoom w:percent=\"100\"/><w:defaultTabStop w:val=\"708\"/>")); h.tracking = true; assertTrue(xml(h.saved(), "word/settings.xml").contains("<w:zoom w:percent=\"100\"/><w:trackRevisions/><w:defaultTabStop"))
        assertFalse(open(file(settings = "<w:trackRevisions w:val=\"0\"/>")).tracking); assertTrue(open(file(settings = "<w:documentProtection w:edit=\"trackedChanges\" w:enforcement=\"1\"/>")).trackingForced)
    }

    @Test fun replacedWordsAreStruckWhole() {
        val me = Rev("Ival", "2026-01-03T00:00:00Z"); val plain = Array(5) { CharFmt.EMPTY }
        // "kata." menjadi "frasa.": huruf akhir yang kebetulan sama tidak memecah coretannya
        val x = RevRules.edit("frasa.", Array(6) { CharFmt.EMPTY }, 0, 6, "kata.", plain, me, false)
        assertEquals("kata", x.text); assertEquals(0, x.at); assertEquals(5, x.count); assertNull(x.all.last().ins)
        // yang hanya bertambah tetap dicatat sehuruf
        val y = RevRules.edit("katan.", Array(6) { CharFmt.EMPTY }, 0, 6, "kata.", plain, me, false)
        assertEquals("", y.text); assertEquals(1, y.count)
    }

    private val br = "<w:br w:type=\"page\"/>"
    @Test fun pageBreaksAreChangesToo() {
        val f = file(p(r("Satu")) + p(ins("Budi", "<w:r>$br</w:r>"), pr = "<w:rPr><w:ins ${by("Budi")}/></w:rPr>") + p("<w:r>$br<w:t>Serumah</w:t></w:r>") + p(r("Ekor"), del("Sari", "<w:r>$br</w:r>")) + p(r("Akhir")))
        val d = open(f); assertEquals(listOf("BRK_INS", "BRK_DEL"), Revs.of(d.body, d).map { it.kind.name })
        // ganti halaman yang serumah dengan huruf ditandai tanpa membawa hurufnya
        val e = d.allParas().first { it.text == "Serumah" }; e.brkDel = Rev("Ival", "2026-01-03T00:00:00Z")
        val o = open(d.saved()); val q = o.allParas().first { it.text == "Serumah" }; assertTrue(q.pageBreak); assertEquals("Ival", q.brkDel?.author); assertTrue(q.fmts.none { it.tracked })
        Revs.settle(o.body, Revs.of(o.body, o), true); val x = xml(o.saved())
        assertEquals(1, Regex("w:type=\"page\"").findAll(x).count()); assertFalse(x.contains("<w:ins ") || x.contains("<w:del "))
        val back = open(f); Revs.settle(back.body, Revs.of(back.body, back), false); val z = open(back.saved())
        assertEquals(listOf("Satu", "Serumah", "Ekor", "Akhir"), z.allParas().map { it.text }); assertTrue(z.allParas()[2].breakAfter)
    }

    @Test fun columnsAreChangesToo() {
        fun c(t: String, m: String = "") = "<w:tc><w:tcPr><w:tcW w:w=\"2000\" w:type=\"dxa\"/>$m</w:tcPr>${p(r(t))}</w:tc>"
        fun rw(k: Int) = "<w:tr>${c("a$k")}${c("b$k", "<w:cellIns ${by("Budi")}/>")}${c("c$k", "<w:cellDel ${by("Sari")}/>")}</w:tr>"
        val f = file("<w:tbl><w:tblPr/><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"1000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>${rw(1)}${rw(2)}</w:tbl>" + p(r("Akhir")))
        val d = open(f); val l = Revs.of(d.body, d); assertEquals(listOf("COL_INS" to "b1 · b2", "COL_DEL" to "c1 · c2"), l.map { it.kind.name to it.text })
        fun grid(x: DocxDocument) = (x.body[0] as ETable).let { t -> t.grid.toList() to t.rows.map { q -> q.cells.joinToString("") { it.paras[0].text } } }
        Revs.settle(d.body, l, true); assertEquals(listOf(2000, 4000) to listOf("a1b1", "a2b2"), grid(open(d.saved()))); assertFalse(xml(d.saved()).contains("cellIns"))
        val e = open(f); Revs.settle(e.body, Revs.of(e.body, e), false); assertEquals(listOf(3000, 3000) to listOf("a1c1", "a2c2"), grid(open(e.saved())))
        // satu sel hanya memuat satu tanda
        val g = open(f); for (q in (g.body[0] as ETable).rows) q.cells[1].del = Rev("Ival"); val x = xml(g.saved()); assertFalse(x.contains("cellIns")); assertEquals(4, Regex("<w:cellDel ").findAll(x).count())
    }

    @Test fun changesOutsideTheModelStayUntilDecided() {
        val box = "<w:r><w:pict><w:txbxContent>${p(r("Isi "), ins("Budi", r("kotak")), del("Sari", d("lama")), pr = "<w:rPr><w:del ${by("Sari")}/></w:rPr>")}</w:txbxContent></w:pict></w:r>"
        val f = file(p(r("Paragraf "), ins("Budi", r("berkotak ")), box, r("akhir.")) + "<w:tbl><w:tblPr><w:tblPrChange ${by("Budi")}><w:tblPr/></w:tblPrChange></w:tblPr><w:tblGrid><w:gridCol w:w=\"3000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>${row("a", "b")}</w:tbl>" + p(r("Akhir")))
        val d = open(f); assertTrue(d.restForm && d.restText); val e = d.allParas()[0]; assertNull(e.markDel); assertEquals(1, Revs.of(d.body, d).size)
        // paragraf tempat kotaknya menempel disunting: tanda di dalam kotaknya tidak ikut dibongkar
        e.text = "X" + e.text; e.fmts = arrayOf(CharFmt.EMPTY) + e.fmts; Revs.settle(d.body, Revs.of(d.body, d), true); val x = xml(d.saved())
        assertTrue(x.contains(Regex("<w:ins [^>]*Budi[^>]*><w:r><w:t[^>]*>kotak</w:t></w:r></w:ins>"))); assertTrue(x.contains(Regex("<w:del [^>]*Sari[^>]*><w:r><w:delText[^>]*>lama</w:delText></w:r></w:del>"))); assertTrue(x.contains("tblPrChange"))
        d.flat = true; assertFalse(d.restForm); assertFalse(xml(d.saved()).contains("PrChange"))
    }

    @Test fun untracedEditsAreNoticed() {
        val me = Rev("Ival", "2026-01-03T00:00:00Z"); val d = open(file()); val was = Revs.core(d.body, me); val e = d.allParas().last { it.text == "Penutup." }
        val x = RevRules.edit("Penutup!.", Array(9) { CharFmt.EMPTY }, 7, 1, "", emptyArray(), me, false); e.text = "Penutup!."; e.fmts = x.all; assertEquals(was, Revs.core(d.body, me))
        e.fmts = Array(9) { CharFmt.EMPTY }; assertFalse(was == Revs.core(d.body, me))
    }

    @Test fun protectedFilesAlwaysTrack() {
        val d = open(file(settings = "<w:documentProtection w:edit=\"trackedChanges\" w:enforcement=\"1\"/>")); assertTrue(d.trackingForced && d.tracking); assertFalse(d.lock!!.hasPassword)
        assertTrue(xml(d.saved(), "word/settings.xml").contains("documentProtection")); d.freeTracking(); assertFalse(d.trackingForced)
        assertFalse(open(file(settings = "<w:documentProtection w:edit=\"readOnly\" w:enforcement=\"1\"/>")).trackingForced)
    }
}
