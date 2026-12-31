package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Format bersyarat: hitungan, letak saat baris/kolom berubah, bentuknya di berkas .xlsx (xlsx/aturan.xlsx, data sintetis), dan bahan layarnya. */
class SheetRulesTest {
    private val look = RuleLook(fill = 0xFFFFC7CE.toInt(), color = 0xFF9C0006.toInt())
    /** Satu lembar dari baris-baris berisi teks sel; "" = kosong. */
    private fun sheet(vararg rows: List<String>) = SheetData("S", cols = rows.maxOf { it.size }).also { s -> for (r in rows) s.rows.add(r.map { SheetCell(it) }.toMutableList()) }
    private fun column(vararg v: String) = sheet(*v.map { listOf(it) }.toTypedArray())
    private fun book(vararg s: SheetData): BookEngine { val l = s.toList(); return BookEngine({ l }) }
    private fun col(c: Int, n: Int) = listOf(CellRange(0, c, n - 1, c))
    private fun run(s: SheetData, vararg r: SheetRule, day: Double = FormulaEngine.serial(2026, 12, 30)): RuleRun { s.rules = r.toList(); return RuleRun(book(s), s, true, { day }) }
    /** Baris (mulai 1) di kolom [c] yang terkena salah satu aturan. */
    private fun hits(s: SheetData, vararg r: SheetRule, c: Int = 0): String { val run = run(s, *r); return s.rows.indices.filter { !run.at(it, c).none }.joinToString(" ") { (it + 1).toString() } }

    // ---------- syarat ----------

    @Test
    fun comparisonsFollowExcel() {
        val s = column("5", "10", "", "15", "abc", "=1/0", "'10"); val a = col(0, 7); fun cell(op: RuleOp, vararg v: String) = hits(s, SheetRule(RuleKind.CELL, a, look, op = op, args = v.toList()))
        assertEquals("4 5", cell(RuleOp.GT, "10").replace(" 7", ""))        // teks lebih besar dari angka mana pun; galat tidak pernah kena
        assertEquals("1 3", cell(RuleOp.LT, "10"))                           // sel kosong dianggap 0
        assertEquals("1 2", cell(RuleOp.BETWEEN, "10", "5"))                 // batas tertukar tetap sama artinya
        assertEquals("3 4 5", cell(RuleOp.OUTSIDE, "5", "10").replace(" 7", ""))
        assertEquals("5", cell(RuleOp.EQ, "\"ABC\""))
        assertEquals("2", cell(RuleOp.EQ, "10").replace(" 7", ""))
    }

    @Test
    fun relativeReferencesMoveWithTheCell() {
        val s = sheet(listOf("1", "2"), listOf("5", "2"), listOf("3", "9")); val a = listOf(CellRange(0, 0, 2, 0))
        assertEquals("2", hits(s, SheetRule(RuleKind.CELL, a, look, op = RuleOp.GT, args = listOf("B1"))))
        val r = SheetRule(RuleKind.FORMULA, listOf(CellRange(0, 0, 2, 1)), look, args = listOf("\$A1>=3")); assertEquals("2 3", hits(s, r, c = 1)); assertEquals("2 3", hits(s, r, c = 0))
    }

    @Test
    fun rankingAveragesAndDuplicates() {
        val s = column("4", "8", "8", "1", "teks", "10", "", "Teks"); val a = col(0, 8)
        assertEquals("2 3 6", hits(s, SheetRule(RuleKind.TOP, a, look, rank = 2)))       // nilai seri ikut
        assertEquals("4", hits(s, SheetRule(RuleKind.TOP, a, look, rank = 20, percent = true, low = true)))
        assertEquals("2 3 6", hits(s, SheetRule(RuleKind.AVERAGE, a, look))); assertEquals("1 4", hits(s, SheetRule(RuleKind.AVERAGE, a, look, low = true)))
        assertEquals("2 3 5 8", hits(s, SheetRule(RuleKind.TWICE, a, look))); assertEquals("1 4 6", hits(s, SheetRule(RuleKind.UNIQUE, a, look)))
        assertEquals("7", hits(s, SheetRule(RuleKind.BLANK, a, look)))
        val ids = column("3277012345678901", "3277012345678902", "3277012345678901"); assertEquals("nomor panjang dibandingkan utuh", "1 3", hits(ids, SheetRule(RuleKind.TWICE, col(0, 3), look)))
    }

    @Test
    fun textAndPeriods() {
        val s = column("Belum lunas", "Lunas", "lunas", "Batal"); val a = col(0, 4); fun t(k: RuleKind, x: String) = hits(s, SheetRule(k, a, look, text = x))
        assertEquals("1 2 3", t(RuleKind.HAS, "LUNAS")); assertEquals("4", t(RuleKind.LACKS, "lunas")); assertEquals("2 3", t(RuleKind.BEGINS, "lun")); assertEquals("1 2 3", t(RuleKind.ENDS, "nas")); assertEquals("1 4", t(RuleKind.HAS, "b*l"))
        fun day(y: Int, m: Int, d: Int) = FormulaEngine.serial(y, m, d).toInt().toString()
        val d = column(day(2026, 12, 30), day(2026, 12, 27), day(2026, 12, 26), day(2027, 1, 2), day(2027, 1, 3)); fun p(x: String) = hits(d, SheetRule(RuleKind.PERIOD, col(0, 5), look, period = x))
        assertEquals("1", p("today")); assertEquals("minggu mulai hari Minggu", "1 2 4", p("thisWeek")); assertEquals("5", p("nextWeek")); assertEquals("1 2 3", p("thisMonth"))
    }

    @Test
    fun firstRuleWinsUntilStopped() {
        val s = column("9"); val a = col(0, 1); val red = SheetRule(RuleKind.CELL, a, RuleLook(fill = 1), op = RuleOp.GT, args = listOf("5")); val bold = SheetRule(RuleKind.CELL, a, RuleLook(fill = 2, bold = true), op = RuleOp.GT, args = listOf("1"))
        run(s, red, bold).at(0, 0).look.let { assertEquals(1, it.fill); assertEquals(true, it.bold) }
        run(s, red.copy(stop = true), bold).at(0, 0).look.let { assertEquals(1, it.fill); assertNull(it.bold) }
    }

    // ---------- bilah, skala, ikon ----------

    @Test
    fun barsScalesAndIcons() {
        val s = column("0", "50", "100"); val a = col(0, 3)
        val bar = run(s, RuleMaker.bar(a, 0xFF638EC6.toInt())); assertEquals(0.5f, bar.at(1, 0).bar!!.b, 0.001f); assertEquals(1f, bar.at(2, 0).bar!!.b, 0.001f)
        val scale = run(s, RuleMaker.scale(a, listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt()))); assertEquals(0xFFFF0000.toInt(), scale.at(0, 0).look.fill); assertEquals(0xFF00FF00.toInt(), scale.at(2, 0).look.fill)
        val g = RuleGlyphs.of("3Arrows")!!.glyphs; val icons = run(s, RuleMaker.icons(a, "3Arrows")); assertEquals(listOf(g[0], g[1], g[2]), (0..2).map { icons.at(it, 0).icon })
        assertEquals(listOf(g[2], g[1], g[0]), run(s, RuleMaker.icons(a, "3Arrows").copy(reverse = true)).let { r -> (0..2).map { r.at(it, 0).icon } })
        val minus = run(column("-10", "10"), RuleMaker.bar(col(0, 2), 0xFF638EC6.toInt())); assertEquals(0.5f, minus.at(0, 0).bar!!.axis, 0.001f); assertEquals(0xFFFF0000.toInt(), minus.at(0, 0).bar!!.color); assertEquals(0f, minus.at(0, 0).bar!!.a, 0.001f)
    }

    /** Dihitung sedikit demi sedikit pun hasilnya lengkap dan sama, sekecil apa pun jatah tiap framenya. */
    @Test
    fun smallTimeSlicesStillFinish() {
        val s = SheetData("S", cols = 1); val rnd = java.util.Random(3); repeat(5000) { s.rows.add(mutableListOf(SheetCell(rnd.nextInt(900).toString()))) }
        s.rules = listOf(SheetRule(RuleKind.TWICE, col(0, 5000), RuleLook(bold = true)), RuleMaker.icons(col(0, 5000), "5Arrows").let { r -> r.copy(points = r.points.map { it.copy(type = RulePoint.Type.PERCENTILE) }) }, RuleMaker.bar(col(0, 5000), 1))
        val whole = RuleRun(book(s), s, true); val slow = RuleRun(book(s), s); var frames = 0
        do { slow.frame(0.02f); for (r in 0 until 40) slow.at(r, 0) } while (slow.waiting && ++frames < 200_000)
        assertFalse("tidak pernah selesai", slow.waiting); for (r in 0 until 40) assertEquals(whole.at(r, 0), slow.at(r, 0))
    }

    // ---------- baris & kolom ----------

    @Test
    fun rulesFollowRowsAndColumns() {
        val s = sheet(*Array(10) { listOf("$it", "", "", "") }); s.rules = listOf(SheetRule(RuleKind.CELL, listOf(CellRange(2, 0, 5, 0)), look, op = RuleOp.GT, args = listOf("\$C\$9")))
        val l = listOf(s); SheetOps.insertRows(l, s, 3, 2); assertEquals("A3:A8", s.rules[0].ref()); assertEquals(listOf("\$C\$11"), s.rules[0].args)
        SheetOps.deleteRows(l, s, 0, 3); assertEquals("A1:A5", s.rules[0].ref()); assertEquals(listOf("\$C\$8"), s.rules[0].args)
        SheetOps.insertCols(l, s, 0, 1); assertEquals("B1:B5", s.rules[0].ref()); SheetOps.deleteCols(l, s, 1, 1); assertTrue(s.rules.isEmpty())
    }

    @Test
    fun clearingAndPastingSplitRanges() {
        val r = listOf(SheetRule(RuleKind.CELL, listOf(CellRange(0, 0, 9, 2)), look, op = RuleOp.GT, args = listOf("D1")))
        val c = SheetRules.cleared(r, CellRange(3, 1, 4, 1)); val left = c.single().areas; assertFalse(left.any { it.contains(3, 1) || it.contains(4, 1) }); assertEquals(28, left.sumOf { it.rows * it.cols })
        assertTrue(SheetRules.cleared(r, CellRange(0, 0, 20, 5)).isEmpty())
        val p = SheetRules.pasted(emptyList(), r, CellRange(0, 0, 0, 0), CellRange(4, 6, 4, 6), 4, 6); assertEquals("G5", p.single().ref()); assertEquals(listOf("J5"), p.single().args)
    }

    @Test
    fun draftKeepsEveryField() {
        val l = listOf(SheetRule(RuleKind.CELL, listOf(CellRange(0, 0, 3, 0), CellRange(5, 2, 9, 4)), look.copy(bold = true, italic = false, bT = 3, fmt = "0.0\"|;,\""), stop = true, op = RuleOp.BETWEEN, args = listOf("\"a,b;|\"", "\$D\$2")), RuleMaker.bar(col(1, 4), 7).copy(show = false), RuleMaker.icons(col(1, 4), "5Quarters").copy(reverse = true), RuleMaker.scale(col(2, 9), listOf(1, 2, 3)),
            SheetRule(RuleKind.TOP, col(0, 2), look, rank = 7, percent = true, low = true), SheetRule(RuleKind.AVERAGE, col(0, 2), look, equal = true, dev = 2), SheetRule(RuleKind.PERIOD, col(0, 2), look, period = "last7Days"), SheetRule(RuleKind.HAS, col(0, 2), look, text = "x\"|\n;"))
        for (r in l) { val b = SheetRules.decode(SheetRules.encode(r))!!; assertTrue(r.kind.name, r.sameAs(b)); assertEquals(r.areas, b.areas) }
        assertNull(SheetRules.decode("rusak"))
    }

    // ---------- berkas ----------

    private fun open(): Pair<File, MutableList<SheetData>> {
        val f = File.createTempFile("aturan", ".xlsx"); f.deleteOnExit(); javaClass.getResourceAsStream("/xlsx/aturan.xlsx")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        val b = XlsxBook.read(f)!!; for (s in b.sheets) s.rules = s.rulesFrom; return f to b.sheets.toMutableList()
    }
    private fun save(f: File, l: List<SheetData>): File { val out = File.createTempFile("hasil", ".xlsx"); out.deleteOnExit(); XlsxPatch.save(f, out, l, BookEngine({ l })); return out }
    private fun xml(f: File, n: String) = ZipFile(f).use { z -> String(z.getInputStream(z.getEntry(n)).readBytes()) }
    private val part = "xl/worksheets/sheet1.xml"
    /** Semua `cfRule` di bagian [x], tanpa nomor keutamaannya. */
    private fun raw(x: String) = Regex("<(?:x14:)?cfRule.*?(?:</(?:x14:)?cfRule>|/>)", RegexOption.DOT_MATCHES_ALL).findAll(x).map { it.value.replace(Regex(" priority=\"[0-9]+\""), "") }.toList()

    @Test
    fun newRulesAreWrittenAndReadBack() {
        val (f, l) = open(); val s = l[0]; val a = listOf(CellRange(0, 7, 19, 7)); val old = raw(xml(f, part))
        val more = listOf(SheetRule(RuleKind.CELL, a, look.copy(bold = true), op = RuleOp.BETWEEN, args = listOf("3", "\$A\$1")), SheetRule(RuleKind.HAS, a, look, text = "a\"<&"), SheetRule(RuleKind.FORMULA, a, RuleLook(italic = true, strike = true), stop = true, args = listOf("AND(\$A1>1,Batas!\$A\$1>0)")),
            RuleMaker.bar(a, 0xFF8E63CE.toInt()), RuleMaker.scale(a, RuleMaker.SCALES[2]), RuleMaker.icons(a, "3Stars"), RuleMaker.icons(a, "4Rating").copy(show = false), SheetRule(RuleKind.TWICE, a, look), SheetRule(RuleKind.TOP, a, look, rank = 3, percent = true), SheetRule(RuleKind.PERIOD, a, look, period = "nextMonth"))
        s.rules = more + s.rules; val out = save(f, l); val got = XlsxBook.read(out)!!.sheets[0].rulesFrom
        assertEquals(s.rules.size, got.size); for ((w, g) in s.rules.zip(got)) { assertTrue("${w.kind} $w ≠ $g", w.alike(g)); assertEquals(w.areas.toSet(), g.areas.toSet()) }
        val now = raw(xml(out, part)); for (r in old) assertTrue("aturan asli berubah: $r", r in now)
        // letaknya menurut skema: sesudah sheetData, sebelum pageMargins dan extLst
        val x = xml(out, part); val at = x.indexOf("<conditionalFormatting"); assertTrue(at > x.indexOf("</sheetData>")); for (t in listOf("<pageMargins", "<extLst", "<dataValidations")) x.indexOf(t).let { if (it >= 0) assertTrue(t, x.lastIndexOf("</conditionalFormatting>", it.coerceAtLeast(0)) < it && at < it) }
    }

    @Test
    fun reorderingChangesOnlyPriorities() {
        val (f, l) = open(); val old = raw(xml(f, part)).sorted(); l[0].rules = l[0].rules.reversed(); val out = save(f, l)
        assertEquals(old, raw(xml(out, part)).sorted()); assertEquals(l[0].rules.map { it.kind to it.ref() }, XlsxBook.read(out)!!.sheets[0].rulesFrom.map { it.kind to it.ref() })
        val (g, m) = open(); m[0].rules = emptyList(); val none = xml(save(g, m), part); assertFalse(none.contains("cfRule"))
    }

    /** Kolom baru di tepi rentang, lalu kolom terakhirnya dihapus: letak di editor lain dengan peta kolomnya, dan dulu berkasnya ditolak saat disimpan. */
    @Test
    fun edgeInsertThenDeleteStillSaves() {
        for (c in 0..5) { val (f, l) = open(); val s = l[0]; SheetOps.insertCols(l, s, c, 1); SheetOps.deleteCols(l, s, c + 1, 1); SheetOps.insertRows(l, s, 19, 2); SheetOps.deleteRows(l, s, 21, 1)
            val got = XlsxBook.read(save(f, l))!!.sheets[0].rulesFrom; assertEquals(s.rules.map { it.kind to it.areas.toSet() }, got.map { it.kind to it.areas.toSet() }) }
    }

    // ---------- bahan layar ----------

    @Test
    fun typedOperandsRoundTrip() {
        fun op(t: String) = RuleMaker.operand(t, "Rp", 0)
        assertEquals("1500000", op("1.500.000")); assertEquals("0.125", op("12,5%")); assertEquals(SheetNumber.file(FormulaEngine.serial(2026, 12, 25)), op("25/12/2026")); assertEquals("\"Lunas\"", op("Lunas")); assertEquals("SUM(A1,A2)", op("=sum(A1;A2")); assertNull(op("")); assertNull(op("=1+")); assertNull(op("=TIDAKADA(1)"))
        for (a in listOf("1500000", "0.125", "1.125", "-7.5", "\"Lunas\"", "\"a \"\"b\"\"\"", "\"123\"", "\$D\$2", "TODAY()+7")) assertEquals(a, op(RuleMaker.typed(a, false, 0)))
        assertEquals("25/12/2026", RuleMaker.typed(SheetNumber.file(FormulaEngine.serial(2026, 12, 25)), true, 0))
    }

    @Test
    fun typedRangesAreUnderstood() {
        fun r(t: String) = RuleMaker.reach(t)?.let { RuleMaker.ref(it) }
        assertEquals("D2:D41", r("d2:d41")); assertEquals("A:A, C2", r("A:A; c2")); assertEquals("2:5", r("2:5")); assertEquals("A1:B2", r("\$B\$2:\$A\$1")); assertNull(r("Sheet!A1")); assertNull(r("A0")); assertNull(r("")); assertNull(r("XFE1"))
    }

    @Test
    fun oneCellMeansItsWholeColumn() {
        val s = sheet(listOf("Barang", "Jumlah"), listOf("Teh", "5"), listOf("Kopi", "9"), listOf("Gula", "4"), listOf("Total", "=SUM(B2:B4)")).also { it.cols = 3 }; val l = RuleMaker.targets(s, book(s), CellRange(2, 1, 2, 1), 2, 1)
        assertEquals("Kolom Jumlah", l[0].label); assertEquals("tanpa judul dan baris jumlahnya", "B2:B4", RuleMaker.ref(l[0].areas)); assertEquals("A2:B4", RuleMaker.ref(l.first { it.label == "Seluruh tabel" }.areas)); assertEquals("B3", RuleMaker.ref(l.last().areas))
        assertEquals("Pilihan", RuleMaker.targets(s, book(s), CellRange(1, 0, 2, 1), 1, 0)[0].label); assertEquals("B:B", RuleMaker.ref(RuleMaker.targets(s, book(s), CellRange(0, 1, 4, 1), 0, 1)[0].areas))
    }

    /** "Sebaris penuh" menulis syarat satu kolom sebagai rumus: hasilnya di kolom itu harus sama. */
    @Test
    fun wholeRowRulesMeanTheSame() {
        val s = sheet(*listOf("5", "10", "", "15", "abc", "10", "Lunas", "-3").map { listOf("x", it, "y") }.toTypedArray()); val a = listOf(CellRange(0, 1, 7, 1)); val l = ArrayList<SheetRule>()
        for (o in RuleOp.entries) { l.add(SheetRule(RuleKind.CELL, a, look, op = o, args = if (o.two) listOf("10", "5") else listOf("10"))); l.add(SheetRule(RuleKind.CELL, a, look, op = o, args = if (o.two) listOf("\"b\"", "\"a\"") else listOf("\"abc\""))) }
        for (low in listOf(true, false)) { l.add(SheetRule(RuleKind.TOP, a, look, rank = 2, low = low)); l.add(SheetRule(RuleKind.TOP, a, look, rank = 40, percent = true, low = low)); for (d in 0..1) l.add(SheetRule(RuleKind.AVERAGE, a, look, low = low, dev = d, equal = true)) }
        for (k in listOf(RuleKind.TWICE, RuleKind.UNIQUE, RuleKind.BLANK, RuleKind.FILLED, RuleKind.ERROR, RuleKind.SOUND)) l.add(SheetRule(k, a, look)); for (k in listOf(RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS)) l.add(SheetRule(k, a, look, text = "a"))
        for (r in l) { val w = RuleMaker.rowed(r, 0, 2)!!; val want = hits(s, r, c = 1); for (c in 0..2) assertEquals("${SheetRules.describe(r)} → ${w.args[0]}", want, hits(s, w, c = c)) }
        assertNull(RuleMaker.rowed(RuleMaker.bar(a, 1), 0, 2))
    }

    @Test
    fun secondBarReplacesTheFirst() {
        val a = col(0, 4); val one = RuleMaker.bar(a, 1); val cell = SheetRule(RuleKind.CELL, a, look, op = RuleOp.GT, args = listOf("1")); val l = listOf(cell, one)
        assertEquals(listOf(cell.id, 2), RuleMaker.put(l, RuleMaker.bar(a, 2), 0).let { listOf(it[0].id, it[1].bar!!.color) }); assertEquals(3, RuleMaker.put(l, RuleMaker.bar(col(1, 4), 2), 0).size); assertEquals(3, RuleMaker.put(l, cell.copy(id = 999_999), 0).size)
        assertTrue(RuleMaker.edited(one, one.copy()) === one); assertNotEquals(SheetRule.SAME, RuleMaker.edited(one, one.copy(show = false)).state)
    }
}
