package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bantuan mengetik rumus: daftar fungsi, bacaan rumus yang belum lengkap, penjelasan galat, tebakan format. */
class FxAssistTest {
    init { FxCatalog.load(File("src/main/assets/${FxCatalog.FILE}").readText()) }

    /** Tanda | = letak kursor. */
    private fun at(s: String): Pair<String, FxScan> { val k = s.indexOf('|'); val f = s.replace("|", ""); return f to FxScan.of(f, k) }

    @Test fun catalogMatchesEngine() {
        val doc = FxCatalog.all.map { it.name }.toSet()
        assertEquals("tanpa keterangan", emptySet<String>(), FxLib.names.toSet() - doc)
        assertEquals("keterangan tanpa fungsi", emptySet<String>(), doc - FxLib.names.toSet())
        for (d in FxCatalog.all) {
            val fn = FxLib.of(d.name)!!
            assertEquals("${d.name}: isian wajib", fn.min, d.min)
            if (d.endless) assertTrue("${d.name}: mesinnya punya batas ${fn.max}", fn.max > d.args.size) else assertEquals("${d.name}: isian terbanyak", fn.max, d.args.size)
            assertTrue("${d.name}: kelompok ${d.group}", FxCatalog.GROUPS.any { it.first == d.group })
            assertTrue("${d.name}: keterangan", d.note.length in 4..110 && !d.note.endsWith("."))
            if (d.sample.isNotEmpty()) { assertNull("${d.name}: contoh ${d.sample} → ${FxHint.problem(d.sample)}", FxHint.problem(d.sample)); assertTrue("${d.name}: contohnya tidak memakai fungsinya", d.sample.contains(d.name + "(")) }
        }
        for (n in FxCatalog.POPULAR) assertNotNull(n, FxCatalog.of(n))
    }

    @Test fun signatures() {
        assertEquals("SUM(angka1, [angka2], …)", FxCatalog.of("sum")!!.signature())
        val s = FxCatalog.of("SUMIFS")!!
        assertEquals("SUMIFS(rentang jumlah, rentang syarat1, syarat1, [rentang syarat2], [syarat2], [rentang syarat3], [syarat3], …)", s.signature(5))
        for (k in 0..40) { val v = s.shown(k); val i = s.index(k); assertEquals("isian ke-$k", if (k == 0) "rentang jumlah" else if (k % 2 == 1) "rentang syarat${(k + 1) / 2}" else "syarat${k / 2}", v[i]!!.label) }
        for (k in 0..30) { val d = FxCatalog.of("SUM")!!; assertEquals("angka${k + 1}", d.shown(k)[d.index(k)]!!.label) }
        assertEquals("ROUND(angka, banyak desimal)", FxCatalog.of("ROUND")!!.signature()); assertEquals(-1, FxCatalog.of("ROUND")!!.index(2))
        assertEquals("LET(nama1, nilai1, [nama2], [nilai2], …, perhitungan)", FxCatalog.of("LET")!!.signature())
        assertEquals("SORTBY(larik, urut menurut1, [urutan1], [urut menurut2], [urutan2], [urut menurut3], [urutan3], …)", FxCatalog.of("SORTBY")!!.signature(5))
        assertEquals("TODAY()", FxCatalog.of("TODAY")!!.signature())
    }

    @Test fun suggestions() {
        fun s(w: String) = FxCatalog.suggest(w).map { it.name }
        assertEquals(listOf("SUM", "SUMIF", "SUMIFS"), s("su").take(3)); assertEquals("SUM", s("sum")[0])
        assertEquals("COUNT", s("c")[0]); assertTrue("STDEV" !in s("std").take(2))
        assertEquals("SUM", s("jumlahkan")[0]); assertTrue(s("rata").contains("AVERAGE"))
        assertEquals(emptyList<String>(), s("")); assertEquals(emptyList<String>(), s("zzz"))
        fun q(w: String) = FxCatalog.search(w).map { it.name }
        assertTrue(q("hari kerja").containsAll(listOf("NETWORKDAYS", "WORKDAY"))); assertEquals("PMT", q("cicilan")[0]); assertEquals("VLOOKUP", q("vlook")[0])
        assertEquals(439, q("").size); assertEquals("SUM", q("")[0]); assertTrue(FxCatalog.search("", 'K').all { it.group == 'K' })
    }

    @Test fun caret() {
        at("=SUM(A1:A5,|B1)").let { (_, s) -> assertEquals("SUM", s.call!!.name); assertEquals(1, s.call!!.arg); assertEquals("", s.prefix) }
        at("=IF(SUM(A1:A3)>10,\"ya, betul\",|").let { (_, s) -> assertEquals("IF", s.call!!.name); assertEquals(2, s.call!!.arg) }
        at("=IF(SUM(A1:|A3)>10").let { (_, s) -> assertEquals("SUM", s.call!!.name); assertEquals(0, s.call!!.arg) }
        at("=IF((A1+B1|)>2,1)").let { (_, s) -> assertEquals("IF", s.call!!.name) }
        assertEquals("SU", at("=1+SU|").second.prefix); assertEquals("LOG1", at("=LOG1|").second.prefix); assertEquals("", at("=A1:B2|").second.prefix); assertEquals("", at("=12|").second.prefix)
        assertEquals("", at("=\"SU|").second.prefix); assertTrue(at("=\"SU|").second.inText); assertEquals("", at("=\$A\$1|").second.prefix)
        assertNull(at("=1+|2").second.call); assertEquals(0, FxScan.of("=TODAY()").calls[0].count); assertEquals(1, FxScan.of("=ABS(A1)").calls[0].count); assertEquals(3, FxScan.of("=IF(A1,,5)").calls[0].count)
        assertEquals(1, FxScan.of("=SUM({1,2;3,4})").calls[0].count)
    }

    @Test fun references() {
        fun r(f: String) = FxScan.of(f).refs.map { f.substring(it.from, it.to) + "=" + it.at.run { "$top,$left,$bottom,$right" } + (it.sheet?.let { s -> "@$s" } ?: "") }
        assertEquals(listOf("A1=0,0,0,0", "\$B\$2:C5=1,1,4,2"), r("=A1+SUM(\$B\$2:C5)"))
        assertEquals(listOf("'Data, 2026'!B2=1,1,1,1@Data, 2026", "Rekap!A1:A3=0,0,2,0@Rekap"), r("='Data, 2026'!B2*SUM(Rekap!A1:A3)"))
        assertEquals(listOf("A:C=0,0,${FormulaRefs.MAX_ROWS - 1},2", "2:3=1,0,2,${FormulaRefs.MAX_COLS - 1}"), r("=SUM(A:C,2:3)"))
        assertEquals(emptyList<String>(), r("=LOG10(5)+Harga+\"A1\"+1.5E3+ABCD12")); assertEquals(listOf("Tabel1[Harga]", "Harga"), FxScan.of("=SUM(Tabel1[Harga])*Harga").words.map { it.text })
        val s = FxScan.of("=A1+\$A\$1+B1").refs; assertEquals(s[0].key, s[1].key); assertTrue(s[0].key != s[2].key)
        assertEquals(listOf("B5:A1=0,0,4,1"), r("=SUM(B5:A1)"))
    }

    @Test fun editing() {
        fun i(s: String, n: String): String { val k = s.indexOf('|'); val t = FxEdit.insert(s.replace("|", ""), k, n); return t.text.substring(0, t.caret) + "|" + t.text.substring(t.caret) }
        assertEquals("=SUM(|", i("=su|", "SUM")); assertEquals("=1+SUMIF(|A1)", i("=1+su|(A1)", "SUMIF")); assertEquals("=TODAY()|", i("=tod|", "TODAY")); assertEquals("=SUM(|", i("|", "SUM")); assertEquals("=IF(A1>2,MAX(|,3)", i("=IF(A1>2,|,3)", "MAX"))
        fun l(s: String): String? { val k = s.indexOf('|'); return FxEdit.lock(s.replace("|", ""), k)?.let { it.text.substring(0, it.caret) + "|" + it.text.substring(it.caret) } }
        assertEquals("=\$A\$1|", l("=A1|")); assertEquals("=A\$1|", l("=\$A\$1|")); assertEquals("=\$A1|", l("=A\$1|")); assertEquals("=A1|", l("=\$A1|"))
        assertEquals("=SUM(\$B\$2:\$B\$9|)", l("=SUM(B2:B9|)")); assertEquals("=SUM(\$A:\$C|)", l("=SUM(A:C|)")); assertEquals("=Rekap!\$A\$1|+2", l("=Rekap!A1|+2")); assertNull(l("=1+2|"))
        assertEquals("=SUM(A1:A5)", FxEdit.close("=SUM(A1:A5")); assertEquals("=IF(A1>1,\"ya\")", FxEdit.close("=IF(A1>1,\"ya")); assertEquals("=ROUND(SUM(A1:A3),2)", FxEdit.close("=ROUND(SUM(A1:A3),2")); assertNull(FxEdit.close("=SUM(A1:A5))")); assertNull(FxEdit.close("=A1+"))
    }

    @Test fun explanations() {
        assertNull(FxHint.problem("=SUM(A1:A5)")); assertNull(FxHint.problem("=IF(A1>1;\"ya\";\"tidak\")")); assertNull(FxHint.problem("=Diskon(A1)", setOf("diskon"))); assertNull(FxHint.problem("=LET(f,LAMBDA(x,x*2),f(A1))"))
        fun fixed(f: String) = FxHint.fix(f)?.let { f.replaceRange(it.from, it.to, it.name) }
        assertEquals("=1+SUM(A1:A3)*2", fixed("=1+jumlah(A1:A3)*2")); assertEquals("=IF(A1>1,VLOOKUP(A1,B:C,2),0)", fixed("=IF(A1>1,VLOKUP(A1,B:C,2),0)")); assertNull(fixed("=SUM(A1)")); assertNull(fixed("=XYZABC(1)")); assertNull(FxHint.fix("=Diskon(A1)", setOf("diskon")))
        assertEquals("Fungsi SUMM tidak dikenal. Maksudnya SUM?", FxHint.problem("=SUMM(A1)")); assertEquals("Fungsi jumlah tidak dikenal. Maksudnya SUM?", FxHint.problem("=jumlah(A1:A3)"))
        assertEquals("ROUND butuh 2 isian: angka, banyak desimal", FxHint.problem("=ROUND(A1)")); assertEquals("VLOOKUP butuh paling sedikit 3 isian: yang dicari, tabel, nomor kolom", FxHint.problem("=VLOOKUP(A1,B1:C9)")); assertEquals("ABS paling banyak 1 isian", FxHint.problem("=ABS(A1,B1)")); assertEquals("TODAY tidak memakai isian", FxHint.problem("=TODAY(A1)"))
        assertEquals("Kurang 1 tanda kurung tutup", FxHint.problem("=SUM(A1")); assertEquals("Ada tanda kurung tutup yang berlebih", FxHint.problem("=SUM(A1))")); assertEquals("Tanda kutip belum ditutup", FxHint.problem("=IF(A1=\"ya,1,2)")); assertEquals("Rumus berakhir dengan tanda +", FxHint.problem("=A1+"))
    }

    @Test fun formats() {
        val money = CellStyle(numFmt = CellNumFmt.CURRENCY); val date = CellStyle(numFmt = CellNumFmt.DATE); val pct = CellStyle(numFmt = CellNumFmt.PERCENT)
        // kolom A tanggal, B uang, C persen, D umum
        fun g(f: String) = FxFormat.guess(f) { _, r, c -> if (r == 0) CellStyle.DEFAULT else when (c) { 0 -> date; 1 -> money; 2 -> pct; else -> CellStyle.DEFAULT } }
        assertEquals(money, g("=B2+B3")); assertEquals(money, g("=SUM(B1:B9)")); assertEquals(money, g("=B2*D2")); assertEquals(money, g("=D2*B2*(1-C2)")); assertEquals(money, g("=IF(D2>1,B2,0)")); assertEquals(money, g("=VLOOKUP(D2,A2:C9,2,FALSE)")); assertEquals(money, g("=SUMIF(D2:D9,1,B2:B9)")); assertEquals(money, g("=PMT(1%,12,-5)"))
        assertEquals(date, g("=A2+7")); assertEquals(date, g("=TODAY()")); assertEquals(date, g("=EDATE(A2,1)")); assertEquals(date, g("=MAX(A2:A9)")); assertNull(g("=A3-A2")); assertNull(g("=TODAY()-A2"))
        assertNull(g("=B2/B3")); assertNull(g("=D2+D3")); assertNull(g("=B2>5")); assertNull(g("=COUNT(B2:B9)")); assertNull(g("=B2&\"x\"")); assertNull(g("=SUM(")); assertEquals(pct, g("=C2")); assertEquals(money, g("=B2/D2"))
    }
}
