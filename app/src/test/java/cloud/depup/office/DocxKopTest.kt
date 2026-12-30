package cloud.depup.office

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.GregorianCalendar
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Kop & kaki halaman, nomor halaman, kop surat, dan daftar isi dokumen Word: dibaca dari berkas buatan (tanpa data
 * pengguna), diubah, disimpan, lalu dibuka lagi. Berkas yang tidak diubah harus sama persis bita demi bita.
 */
class DocxKopTest {
    // ------------------------------------------------------------------ berkas uji
    private val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
    private val ct = "application/vnd.openxmlformats-officedocument.wordprocessingml."
    private fun r(t: String) = "<w:r><w:t xml:space=\"preserve\">$t</w:t></w:r>"
    private fun p(vararg x: String, ppr: String = "") = "<w:p>${if (ppr.isEmpty()) "" else "<w:pPr>$ppr</w:pPr>"}${x.joinToString("")}</w:p>"
    private fun ch(k: String) = "<w:r><w:fldChar w:fldCharType=\"$k\"/></w:r>"
    private fun fld(ins: String, body: String = "1") = ch("begin") + "<w:r><w:instrText xml:space=\"preserve\"> $ins </w:instrText></w:r>" + ch("separate") + r(body) + ch("end")
    private fun head(l: Int, mark: String, id: Int, t: String, brk: Boolean = false) =
        p("<w:bookmarkStart w:id=\"$id\" w:name=\"$mark\"/>", if (brk) "<w:r><w:br w:type=\"page\"/></w:r>" else "", r(t), "<w:bookmarkEnd w:id=\"$id\"/>", ppr = "<w:pStyle w:val=\"Heading$l\"/>")
    private fun ref(kind: String, type: String, id: Int) = "<w:${kind}Reference w:type=\"$type\" r:id=\"rIdK$id\"/>"
    private fun sect(refs: String = "", tail: String = "", type: String = "") =
        "<w:sectPr>$refs${if (type.isEmpty()) "" else "<w:type w:val=\"$type\"/>"}<w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>$tail</w:sectPr>"

    private val styles = "<w:styles $w><w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val=\"22\"/></w:rPr></w:rPrDefault></w:docDefaults>" +
        "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" +
        (1..3).joinToString("") { "<w:style w:type=\"paragraph\" w:styleId=\"Heading$it\"><w:name w:val=\"heading $it\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:outlineLvl w:val=\"${it - 1}\"/></w:pPr><w:rPr><w:b/></w:rPr></w:style>" } +
        "<w:style w:type=\"paragraph\" w:styleId=\"Header\"><w:name w:val=\"header\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:tabs><w:tab w:val=\"center\" w:pos=\"4513\"/><w:tab w:val=\"right\" w:pos=\"9026\"/></w:tabs></w:pPr></w:style></w:styles>"

    /** [kop]: "header1.xml" → isinya; id relasinya rIdK1, rIdK2, … menurut urutannya. */
    private fun file(body: String, kop: Map<String, String> = emptyMap(), settings: String = ""): File {
        fun kind(n: String) = if (n.startsWith("header")) "header" else "footer"
        val parts = LinkedHashMap<String, String>()
        parts["[Content_Types].xml"] = "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"${ct}document.main+xml\"/><Override PartName=\"/word/styles.xml\" ContentType=\"${ct}styles+xml\"/><Override PartName=\"/word/settings.xml\" ContentType=\"${ct}settings+xml\"/>" +
            kop.keys.joinToString("") { "<Override PartName=\"/word/$it\" ContentType=\"$ct${kind(it)}+xml\"/>" } + "</Types>"
        parts["_rels/.rels"] = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"${rel}officeDocument\" Target=\"word/document.xml\"/></Relationships>"
        parts["word/_rels/document.xml.rels"] = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rIdS\" Type=\"${rel}styles\" Target=\"styles.xml\"/><Relationship Id=\"rIdT\" Type=\"${rel}settings\" Target=\"settings.xml\"/>" +
            kop.keys.withIndex().joinToString("") { (i, n) -> "<Relationship Id=\"rIdK${i + 1}\" Type=\"$rel${kind(n)}\" Target=\"$n\"/>" } + "</Relationships>"
        parts["word/document.xml"] = "<w:document $w><w:body>$body</w:body></w:document>"
        parts["word/styles.xml"] = styles
        parts["word/settings.xml"] = "<w:settings $w>$settings</w:settings>"
        for ((n, x) in kop) (if (n.startsWith("header")) "hdr" else "ftr").let { parts["word/$n"] = "<w:$it $w>$x</w:$it>" }
        val f = File.createTempFile("kop", ".docx").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z -> for ((n, x) in parts) { z.putNextEntry(ZipEntry(n)); z.write(("<?xml version=\"1.0\" encoding=\"UTF-8\"?>$x").toByteArray()); z.closeEntry() } }
        return f
    }
    private fun open(f: File) = DocxDocument.open(f) ?: error("tidak bisa dibuka")
    private fun DocxDocument.saved(): File = File.createTempFile("kop", ".docx").apply { deleteOnExit() }.also { save(it) }
    private fun parts(f: File) = ZipFile(f).use { z -> z.entries().toList().associate { it.name to z.getInputStream(it).readBytes() } }
    private fun xml(f: File, n: String = "word/document.xml") = String(parts(f)[n] ?: error("tidak ada $n"))
    /** Isi kop dengan field-nya: `Halaman {PAGE}`. */
    private fun show(d: DocxDocument?) = d?.allParas()?.joinToString("/") { e -> e.text.indices.joinToString("") { i -> if (e.text[i] == NOTE_CHAR) "{${e.fmts[i].fld}}" else e.text[i].toString() } }
    private fun EPara.write(t: String) { text = t; fmts = Array(t.length) { CharFmt.EMPTY } }
    private fun rows(t: EToc) = t.entries.map { "${it.level} ${it.num}|${it.title}|${it.page}" }

    private val three = p(r("Isi satu"), ppr = sect(ref("header", "default", 1) + ref("header", "first", 2) + ref("footer", "default", 3), "<w:pgNumType w:fmt=\"lowerRoman\" w:start=\"1\"/><w:titlePg/>")) +
        p(r("Isi dua"), ppr = sect("", "<w:pgNumType w:start=\"1\"/>")) + p(r("Isi tiga")) + sect(ref("header", "default", 4), type = "oddPage")
    private val threeKop = linkedMapOf("header1.xml" to p(r("Laporan")), "header2.xml" to p(r("Sampul")), "footer1.xml" to p(r("Halaman "), fld("PAGE"), r(" dari "), fld("NUMPAGES", "9")), "header3.xml" to p(r("Lampiran")))

    // ------------------------------------------------------------------ isi otomatis
    @Test fun nomor_halaman_mengikuti_bentuk_angka_bagiannya_kecuali_ditentukan_sendiri() {
        val c = PageCtx(4, "lowerRoman", 12, 2, 3)
        fun of(s: String) = DocField.of(s)!!.label(c)
        assertEquals("iv", of("PAGE")); assertEquals("IV", of("PAGE \\* ROMAN")); assertEquals("4", of(" PAGE   \\* Arabic  \\* MERGEFORMAT "))
        assertEquals("d", of("PAGE \\* alphabetic")); assertEquals("- 4 -", of("PAGE \\* ArabicDash"))
        assertEquals("12", of("NUMPAGES")); assertEquals("3", of("SECTIONPAGES")); assertEquals("2", of("SECTION"))
        assertNull(DocField.of("TITLE")); assertNull(DocField.of("PAGEREF _Toc1 \\h")); assertNull(DocField.of("FILENAME \\p"))
    }

    @Test fun tanggal_mengikuti_pola_word() {
        val d = GregorianCalendar(2026, 7, 17, 9, 5).time
        assertEquals("17 Agustus 2026", DocField.date(d, "d MMMM yyyy"))
        assertEquals("Senin, 17 Agustus 2026", DocField.date(d, "dddd, d MMMM yyyy"))
        assertEquals("August 17, 2026", DocField.date(d, "MMMM d, yyyy"))
        assertEquals("17/08/26 09.05", DocField.date(d, "dd/MM/yy HH.mm"))
        assertEquals("pukul 9", DocField.date(d, "'pukul' H"))
    }

    // ------------------------------------------------------------------ susunan kop
    @Test fun kop_diwarisi_dan_nomor_dihitung_per_bagian() {
        val d = open(file(three, threeKop)); val k = d.kop
        assertEquals("Laporan", show(d.storyAt(0, KopSlot.HEAD))); assertEquals("Sampul", show(d.storyAt(0, KopSlot.HEAD_FIRST)))
        assertEquals("Laporan", show(d.storyAt(1, KopSlot.HEAD))); assertTrue(k.follows(1, KopSlot.HEAD)); assertEquals("Lampiran", show(d.storyAt(2, KopSlot.HEAD)))
        assertEquals("Halaman {PAGE} dari {NUMPAGES}", show(d.storyAt(2, KopSlot.FOOT)))
        assertEquals(KopSlot.HEAD_FIRST, k.slot(0, true, 1, false)); assertEquals(KopSlot.HEAD, k.slot(1, true, 1, false))
        // tanpa pengaturan ganjil/genap, halaman genap memakai kop biasa
        assertEquals(KopSlot.HEAD, k.slot(0, false, 2, false)); assertEquals(KopSlot.HEAD_EVEN, k.copy(evenOdd = true).slot(0, false, 2, false))
        // bagian dua mulai lagi dari 1; bagian tiga selalu di halaman ganjil
        assertEquals(1, k.number(0, null, true)); assertEquals(2, k.number(0, 1, false)); assertEquals(1, k.number(1, 2, true))
        assertEquals(3, k.number(2, 1, true)); assertEquals(5, k.number(2, 4, true)); assertEquals(6, k.number(2, 5, false))
    }

    @Test fun berkas_yang_tidak_diubah_tetap_sama_persis() {
        val src = file(toc() + three, threeKop, "<w:zoom w:percent=\"100\"/>"); val a = parts(src); val b = parts(open(src).saved())
        assertEquals(a.keys, b.keys); for (n in a.keys) assertArrayEquals(n, a.getValue(n), b.getValue(n))
    }

    @Test fun menyunting_satu_kop_tidak_menyentuh_yang_lain() {
        val src = file(three, threeKop); val d = open(src)
        d.storyAt(0, KopSlot.HEAD)!!.allParas()[0].write("Laporan Akhir")
        val f = d.saved(); val a = parts(src); val b = parts(f)
        assertTrue(xml(f, "word/header1.xml").contains("Laporan Akhir"))
        for (n in a.keys - "word/header1.xml") assertArrayEquals(n, a.getValue(n), b.getValue(n))
        assertEquals("Laporan Akhir", show(open(f).storyAt(1, KopSlot.HEAD)))
    }

    @Test fun kop_bagian_kedua_dipisah_tanpa_mengubah_bagian_lain() {
        val d = open(file(three, threeKop))
        val key = KopEdit.own(d, 1, KopSlot.HEAD, alone = true); d.story(key)!!.allParas()[0].write("Bagian dua")
        val e = open(d.saved())
        assertEquals(listOf("Laporan", "Bagian dua", "Lampiran"), (0..2).map { show(e.storyAt(it, KopSlot.HEAD)) })
        assertFalse(e.kop.follows(1, KopSlot.HEAD))
    }

    // ------------------------------------------------------------------ nomor halaman
    @Test fun nomor_halaman_dipasang_diganti_dan_dilepas() {
        val d = open(file(p(r("Isi")) + sect()))
        assertNull(KopEdit.numberOf(d))
        val no = PageNo(foot = true, side = 2, pattern = 2, fmt = "upperRoman", start = 3, skipFirst = true)
        KopEdit.setNumber(d, no)
        val e = open(d.saved())
        assertEquals(no, KopEdit.numberOf(e)); assertEquals("Halaman {PAGE} dari {NUMPAGES}", show(e.storyAt(0, KopSlot.FOOT))); assertTrue(e.kop.sects[0].titlePg)
        KopEdit.setNumber(e, PageNo(foot = false, side = 1, pattern = 0))
        val g = open(e.saved())
        assertEquals("{PAGE}", show(g.storyAt(0, KopSlot.HEAD))); assertFalse(show(g.storyAt(0, KopSlot.FOOT)).orEmpty().contains("PAGE"))
        KopEdit.clearNumber(g); assertNull(KopEdit.numberOf(open(g.saved())))
    }

    @Test fun nomor_dilepas_tanpa_menghapus_tulisan_lain() {
        val d = open(file(p(r("Isi")) + sect(ref("footer", "default", 1)), mapOf("footer1.xml" to p(r("PT Contoh | Halaman "), fld("PAGE"), r(" dari "), fld("NUMPAGES"), r(" | Rahasia")))))
        KopEdit.clearNumber(d)
        assertEquals("PT Contoh |  | Rahasia", show(d.storyAt(0, KopSlot.FOOT)))
    }

    // ------------------------------------------------------------------ kop surat
    @Test fun kop_surat_dipasang_di_halaman_pertama_saja() {
        val d = open(file(p(r("Isi")) + sect(ref("footer", "default", 1)), mapOf("footer1.xml" to p(fld("PAGE")))))
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        KopEdit.setLetter(d, LetterHead("PEMERINTAH KOTA CONTOH", "KARANG TARUNA & REMAJA", "Jl. Contoh No. 1", "Telp. 000", LetterHead.Logo(png, "png", 100, 100)), firstOnly = true)
        val f = d.saved(); val e = open(f)
        val t = show(e.storyAt(0, KopSlot.HEAD_FIRST)).orEmpty()
        assertTrue(t, t.contains("KARANG TARUNA & REMAJA") && t.contains("Jl. Contoh No. 1"))
        assertNull(e.storyAt(0, KopSlot.HEAD)); assertTrue(e.kop.sects[0].titlePg)
        // nomor di kaki halaman pertama tidak ikut hilang
        assertEquals("{PAGE}", show(e.storyAt(0, KopSlot.FOOT_FIRST)))
        val kop = parts(f).keys.first { it.startsWith("word/header") }
        assertTrue(xml(f, "[Content_Types].xml").contains("PartName=\"/$kop\"")); assertTrue(parts(f).keys.any { it.startsWith("word/media/") && it.endsWith(".png") })
        assertNotNull(parts(f)["word/_rels/${kop.removePrefix("word/")}.rels"])
    }

    // ------------------------------------------------------------------ daftar isi
    private fun row(l: Int, num: String, t: String, mark: String, page: String, first: Boolean = false) = p(
        if (first) ch("begin") + "<w:r><w:instrText xml:space=\"preserve\"> TOC \\o \"1-3\" \\h \\z \\u </w:instrText></w:r>" + ch("separate") else "",
        "<w:hyperlink w:anchor=\"$mark\" w:history=\"1\">", if (num.isEmpty()) "" else r(num) + "<w:r><w:tab/></w:r>", r(t), "<w:r><w:tab/></w:r>", fld("PAGEREF $mark \\h", page), "</w:hyperlink>", ppr = "<w:pStyle w:val=\"TOC$l\"/>")
    private fun toc() = row(1, "BAB I", "Pendahuluan", "_Toc1", "1", true) + row(2, "", "Latar Belakang", "_Toc2", "1") + row(1, "BAB II", "Penutup", "_Toc3", "4") + p(ch("end"))
    private fun book(tail: String = "") = toc() + head(1, "_Toc1", 1, "BAB I Pendahuluan") + p(r("Isi")) + head(2, "_Toc2", 2, "Latar Belakang") + p(r("Isi")) + head(1, "_Toc3", 3, "BAB II Penutup", brk = true) + p(r("Isi")) + tail

    @Test fun daftar_isi_dikenali_sebagai_satu_blok() {
        val d = open(file(book())); val t = d.tocs.single()
        assertEquals(listOf("1 BAB I|Pendahuluan|1", "2 |Latar Belakang|1", "1 BAB II|Penutup|4"), rows(t)); assertTrue(d.tocFresh(t))
        // teksnya masih sama: pembagian nomor & judul seperti di berkasnya, hanya halamannya yang diperbarui
        assertEquals(listOf("1 BAB I|Pendahuluan|7", "2 |Latar Belakang|7", "1 BAB II|Penutup|7"), d.tocEntries(t.spec, t.entries) { _, _ -> "7" }.map { "${it.level} ${it.num}|${it.title}|${it.page}" })
        assertNull(TocSpec.of("TOC \\h \\z \\c \"Gambar\"")); assertNull(TocSpec.of("TOC \\t \"Gaya;1\"")); assertEquals(2, TocSpec.of("TOC \\o \"1-2\" \\h")!!.to)
    }

    @Test fun daftar_isi_mengikuti_judul_yang_berubah_dan_tersimpan() {
        val d = open(file(book())); val t = d.tocs.single()
        d.allParas().first { it.text == "Latar Belakang" }.write("Latar & Alasan")
        assertFalse(d.tocFresh(t))
        t.entries = d.tocEntries(t.spec, t.entries) { _, _ -> null }
        val f = d.saved(); val e = open(f)
        assertEquals(listOf("1 BAB I|Pendahuluan|1", "2 |Latar & Alasan|1", "1 BAB II|Penutup|4"), rows(e.tocs.single()))
        assertEquals(1, Regex("TOC \\\\o").findAll(xml(f)).count()); assertEquals(3, Regex("PAGEREF _Toc").findAll(xml(f)).count())
    }

    @Test fun daftar_isi_baru_memakai_field_word_dan_menandai_judulnya() {
        val body = p(r("Judul satu"), ppr = "<w:pStyle w:val=\"Heading1\"/>") + p(r("Isi")) + p(r("Judul dua"), ppr = "<w:pStyle w:val=\"Heading2\"/>") + sect()
        val d = open(file(body)); val spec = TocSpec(1, 3); var n = 1
        d.body.add(0, EToc(-1, d.tocEntries(spec) { _, _ -> "${n++}" }, spec))
        val f = d.saved(); val x = xml(f); val e = open(f)
        assertEquals(listOf("1 |Judul satu|1", "2 |Judul dua|2"), rows(e.tocs.single()))
        for (en in e.tocs.single().entries) { assertTrue(x.contains("PAGEREF ${en.place} \\h")); assertEquals(en.place, 1, Regex("bookmarkStart [^>]*w:name=\"${en.place}\"").findAll(x).count()) }
        assertTrue(x.contains("w:docPartGallery w:val=\"Table of Contents\"")); assertTrue(e.tocFresh(e.tocs.single()))
        // dihapus lagi: tidak ada sisa field-nya
        e.body.remove(e.tocs.single()); assertFalse(xml(e.saved()).contains("TOC \\o"))
    }

    @Test fun penanda_pindah_bersama_judulnya() {
        val d = open(file(book())); val h = d.allParas().first { it.text == "Latar Belakang" }; val at = d.body.indexOf(h)
        // Enter di awal judul: teks dan penandanya turun ke paragraf baru, yang lama menjadi baris kosong
        val n = EPara(-1, h.text, h.fmts, h.pf, h.origin).also { it.marks = h.marks }
        h.write(""); h.marks = emptyList(); d.body.add(at + 1, n)
        val f = d.saved(); val x = xml(f); val e = open(f)
        assertEquals(1, Regex("w:name=\"_Toc2\"").findAll(x).count())
        assertEquals("Latar Belakang", e.allParas().single { "_Toc2" in it.marks }.text)
        assertEquals(Regex("bookmarkStart ").findAll(x).count(), Regex("bookmarkEnd ").findAll(x).count())
    }

    @Test fun nomor_bawaan_berkas_bertahan_sampai_judulnya_pindah_lembar() {
        val t = TocNumbers(); val at = mapOf("a" to 0, "b" to 2, "c" to 5)
        val l = listOf(TocEntry(1, "", "A", "1", "a"), TocEntry(1, "", "B", "4", "b"), TocEntry(1, "", "C", "8", "c"))
        t.learn(l, { at[it.place] }, { it + 1 }, { "decimal" })
        assertEquals("4", t.label("b", 2, 3, "decimal", listOf("a")))                  // tidak pindah: angka Word dipertahankan
        assertEquals("5", t.label("b", 3, 4, "decimal", listOf("a")))                  // mundur selembar: ikut mundur satu
        assertEquals("6", t.label("baru", 4, 5, "decimal", listOf("a", "b")))          // judul baru: pergeseran terdekat di atasnya
        assertEquals("iv", TocNumbers().label("x", 3, 4, "lowerRoman", emptyList()))
        assertEquals(4, TocNumbers.numberIn("iv", "lowerRoman")); assertEquals(28, TocNumbers.numberIn("bb", "lowerLetter")); assertNull(TocNumbers.numberIn("?", "decimal"))
    }

    @Test fun kolom_nomor_cukup_untuk_nomor_terlebarnya() {
        // Times New Roman 12: "BAB III" selebar ±45 pt; perhentian yang kurang lebar melempar judulnya ke tepi kanan
        assertTrue(TocGap.twips(1, TocGap.em("BAB III"), 12f) >= 45 * 20 + 60); assertEquals(440, TocGap.twips(1, TocGap.em("1"), 11f)); assertEquals(660, TocGap.twips(2, TocGap.em("1.1"), 11f))
        val d = open(file(book())); val g = d.tocGaps(d.tocs.single().entries)
        assertTrue(g[1] % 220 == 0 && g[1] >= 880); assertEquals(0, g[2])
    }

    // ------------------------------------------------------------------ apa yang jatuh di halaman mana
    private val brk = "<w:r><w:br w:type=\"page\"/></w:r>"

    @Test fun ganti_halaman_dibedakan_menurut_letaknya() {
        val d = open(file(p(r("Penutup bab."), brk) + p(brk) + p(brk, r("BAB II")) + p(r("Format"), ppr = "<w:pageBreakBefore/>") + p(r("Biasa")) + sect()))
        assertEquals(listOf("false true null", "true false null", "true false null", "false false true", "false false null"), d.allParas().map { "${it.pageBreak} ${it.breakAfter} ${it.pf.newPage}" })
    }

    @Test fun ganti_halaman_dihapus_dan_dipindah_tanpa_menyentuh_teksnya() {
        val src = file(p(r("Penutup bab."), brk) + p(brk, r("BAB II")) + p(r("Format"), ppr = "<w:pageBreakBefore/>") + p(r("Akhir")) + sect()); val d = open(src); val (a, b, c, e) = d.allParas()
        a.breakAfter = false; b.pageBreak = false; c.pf = c.pf.copy(newPage = null); e.breakAfter = true
        val f = d.saved(); val x = xml(f); val g = open(f).allParas()
        assertEquals(1, Regex("w:br ").findAll(x).count()); assertFalse(x.contains("pageBreakBefore"))
        assertEquals(listOf("Penutup bab.", "BAB II", "Format", "Akhir"), g.map { it.text }); assertEquals(listOf(false, false, false, true), g.map { it.breakAfter }); assertTrue(g.none { it.pageBreak })
        assertTrue(x.indexOf("Akhir") < x.indexOf("w:br "))
    }

    @Test fun jarak_antarparagraf_menurut_versi_dokumennya() {
        fun of(s: String) = SpaceRule.of("<w:settings $w><w:compat>$s</w:compat></w:settings>")
        val mode = { v: Int -> "<w:compatSetting w:name=\"compatibilityMode\" w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"$v\"/>" }
        assertEquals(SpaceRule(sums = false, keepTop = false), of(mode(15))); assertEquals(SpaceRule(sums = false, keepTop = true), of(mode(14))); assertEquals(SpaceRule(sums = false, keepTop = true), of(""))
        assertEquals(SpaceRule(sums = true, keepTop = false), of("<w:doNotUseHTMLParagraphAutoSpacing/>" + mode(15))); assertFalse(of("<w:doNotUseHTMLParagraphAutoSpacing w:val=\"0\"/>").sums)
        assertEquals(400, SpaceRule().gap(400, 240)); assertEquals(640, SpaceRule(sums = true).gap(400, 240))
    }

    @Test fun mode_baca_tidak_menyisakan_baris_kosong_sesudah_ganti_halaman() {
        val h = DocxHtml.render(file(p(r("Penutup bab."), brk) + p(r("BAB II")) + sect(), settings = "<w:compat><w:compatSetting w:name=\"compatibilityMode\" w:uri=\"x\" w:val=\"15\"/></w:compat>").readBytes(), "uji").html
        val body = h.substring(h.indexOf("<div id=\"flow\">"), h.indexOf("<script>"))
        assertEquals(2, Regex("<div class=\"p[ \"]").findAll(body).count()); assertTrue(body.indexOf("class=\"pb\"") in body.indexOf("Penutup bab.")..body.indexOf("BAB II"))
        assertTrue(h.contains("var SUM=false;var KEEP=false;"))
    }

    @Test fun tinggi_baris_dan_jarak_sel_tabel_dibaca() {
        fun c(t: String) = "<w:tc><w:tcPr><w:tcW w:w=\"4000\" w:type=\"dxa\"/></w:tcPr>${p(r(t))}</w:tc>"
        val t = "<w:tbl><w:tblPr><w:tblW w:w=\"4000\" w:type=\"dxa\"/><w:tblCellMar><w:top w:w=\"55\" w:type=\"dxa\"/><w:left w:w=\"70\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w=\"4000\"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:val=\"700\"/></w:trPr>${c("A")}</w:tr><w:tr>${c("B")}</w:tr></w:tbl>"
        val b = open(file(t + p(r("x")) + sect())).body.filterIsInstance<ETable>().single()
        assertEquals(listOf(700, 0), b.rows.map { it.minH }); assertEquals(listOf(55, 70, 0, 108), b.look!!.let { listOf(it.padT, it.padL, it.padB, it.padR) })
    }

    // ------------------------------------------------------------------ judul
    @Test fun judul_tanpa_gaya_ditebak_dari_rupanya() {
        fun l(t: String, bold: Boolean = true, size: Int = 28, center: Boolean = true) = HeadingGuess.Line(t, bold, size, center, false, false)
        val isi = HeadingGuess.Line("Kegiatan dilaksanakan bertahap supaya setiap bagian dapat diperiksa sebelum dilanjutkan.", false, 24, false, false, false)
        val lines = listOf(l("LAPORAN PRAKTIK KERJA", size = 40), l("Budi Santoso"), l("KATA PENGANTAR"), isi, l("BAB I"), l("PENDAHULUAN"), l("A. Latar Belakang", size = 24, center = false), isi, l("BAB II"), l("PENUTUP"), isi, l("DAFTAR PUSTAKA"), isi)
        assertEquals(listOf("KATA PENGANTAR 1 false", "BAB I 1 true", "A. Latar Belakang 2 false", "BAB II 1 true", "DAFTAR PUSTAKA 1 false"), HeadingGuess.find(lines).map { "${lines[it.at].text} ${it.level} ${it.joinNext}" })
        assertTrue(HeadingGuess.find(listOf(isi, isi)).isEmpty())
    }

    @Test fun tingkat_judul_diubah_tanpa_mengganti_rupanya() {
        val d = open(file(p(r("Tebal saja")) + p(r("Bergaya"), ppr = "<w:pStyle w:val=\"Heading1\"/>") + sect())); val (a, b) = d.allParas()
        d.setLevel(a, 2); d.setLevel(b, 3)
        assertNull(a.pf.style); assertEquals(2, d.levelOf(a)); assertEquals("Heading3", b.pf.style)
        assertEquals(listOf(2 to "Tebal saja", 3 to "Bergaya"), open(d.saved()).headings().map { it.level to it.title })
        d.setLevel(b, 0); assertEquals(0, d.levelOf(b)); assertEquals(listOf("Tebal saja"), open(d.saved()).headings().map { it.title })
    }

    // ------------------------------------------------------------------ mode baca
    @Test fun mode_baca_menghitung_nomor_menurut_bagiannya() {
        val h = DocxHtml.render(file(three, threeKop, "<w:evenAndOddHeaders/>").readBytes(), "uji.docx").html
        assertTrue(h.contains("\"st\":1,\"nf\":\"lowerRoman\"")); assertTrue(h.contains("\"type\":\"oddPage\",\"st\":null,\"nf\":\"decimal\"")); assertTrue(h.contains("var EVEN=true"))
        assertTrue(h.contains("<span class=\"fl\" data-k=\"P\">1</span>") && h.contains("<span class=\"fl\" data-k=\"N\">1</span>"))
        assertFalse("hasil lama NUMPAGES tidak ikut tampil", h.contains(">9</span>"))
    }

    @Test fun mode_baca_menautkan_daftar_isi_dan_mendaftar_judulnya() {
        val doc = DocxHtml.render(file(book(p(fld("FILENAME", "lama.docx"), ch("begin") + "<w:r><w:instrText> IF </w:instrText></w:r>" + fld("PAGE", "77") + "<w:r><w:instrText> = 1 \"a\" \"b\" </w:instrText></w:r>" + ch("separate") + r("hasil") + ch("end")))).readBytes(), "uji.docx"); val h = doc.html
        assertTrue(h.contains("<span class=\"pr\" data-b=\"_Toc3\" data-i=\"2\">4</span>"))
        assertEquals(listOf("1 BAB I Pendahuluan", "2 Latar Belakang", "1 BAB II Penutup"), doc.marks!!.heads.map { "${it.level} ${it.title}" })
        // judul yang diawali ganti halaman: penandanya berada di halaman teksnya
        assertTrue(h.indexOf("id=\"b-_Toc3\"") > h.indexOf("class=\"pb\""))
        assertTrue(h.contains("uji.docx") && !h.contains("lama.docx")); assertTrue(h.contains("hasil") && !h.contains(">77<"))
    }
}
