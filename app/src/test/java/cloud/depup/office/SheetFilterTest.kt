package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Saring data & bekukan baris/kolom: aturan, daftar nilai, pergeseran, dan bentuknya di berkas .xlsx (xlsx/saring.xlsx, data sintetis). */
class SheetFilterTest {
    private val date = CellStyle(numFmt = CellNumFmt.DATE); private val group = CellStyle(numFmt = CellNumFmt.THOUSANDS)
    private fun day(y: Int, m: Int, d: Int) = SheetNumber.text(FormulaEngine.serial(y, m, d).toInt().toString())

    /** Kota | Jumlah | Tanggal | Catatan, 7 baris data. */
    private fun sales(): SheetData {
        val s = SheetData("S", cols = 4)
        fun row(vararg c: SheetCell) { s.rows.add(c.toMutableList()) }
        row(SheetCell("Kota"), SheetCell("Jumlah"), SheetCell("Tanggal"), SheetCell("Catatan"))
        fun data(k: String, n: String, y: Int, m: Int, d: Int, c: String, fill: Int = 0) = row(SheetCell(k, CellStyle(fill = fill)), SheetCell(n, group), SheetCell(day(y, m, d), date), SheetCell(c))
        data("Bandung", "1500", 2025, 1, 5, "lunas"); data("Cimahi", "700", 2025, 1, 20, "", 0xFFFFFF00.toInt()); data("bandung", "2500", 2025, 3, 2, "cicil"); data("Garut", "900", 2024, 12, 30, "Lunas awal")
        data("Cimahi", "3100", 2025, 3, 15, "lunas", 0xFFFFFF00.toInt()); data("Bandung", "400", 2024, 6, 1, "batal"); data("Garut", "900", 2025, 3, 2, "lunas")
        s.filters = listOf(SheetFilter(CellRange(0, 0, 7, 3))); return s
    }
    private fun book(vararg s: SheetData) = BookEngine({ s.toList() })
    /** Baris (nomor seperti di layar) yang tampak dengan aturan [r] di kolom [c]. */
    private fun shown(s: SheetData, c: Int, r: FilterRule?, today: Double = FormulaEngine.serial(2025, 3, 10)): String {
        s.filters = listOf(s.filters[0].with(c, r)); SheetFilters.apply(s, book(s), today); return (1 until s.rows.size).filter { s.rowState(it) == 0 }.joinToString(",") { (it + 1).toString() }
    }

    /** Lembar besar dihitung di latar: hasilnya baru dipasang sesudahnya, jadi menghitungnya tidak boleh mengubah lembarnya. */
    @Test
    fun computingLeavesTheSheetAlone() {
        val s = sales(); val was = s.filters; val next = listOf(was[0].with(0, FilterRule.Values(setOf("garut"))))
        val v = SheetFilters.veil(s, book(s), next)
        assertEquals("{1, 2, 3, 5, 6}", v.toString()); assertNull(s.rowH.veil); assertTrue(s.filters === was)
        s.filters = next; assertTrue(SheetFilters.apply(s, book(s))); assertEquals(v, s.rowH.veil); assertFalse(SheetFilters.apply(s, book(s)))
        assertTrue(SheetFilters.veil(s, book(s), was).isEmpty)
    }

    @Test
    fun rulesMatchLikeExcel() {
        val s = sales(); val v = FilterRule.Custom(FilterCond(FilterCond.GT, "800")); fun c(op: String, x: String) = FilterRule.Custom(FilterCond(op, x))
        assertEquals("2,4,7", shown(s, 0, FilterRule.Values(setOf("Bandung")))); assertEquals("2,3,4,5,6,7,8", shown(s, 0, null))
        // angka: cocok menurut nilainya, apa pun pemisah ribuan yang tertulis di berkas
        assertEquals("2", shown(s, 1, FilterRule.Values(setOf("1,500")))); assertEquals("2", shown(s, 1, FilterRule.Values(setOf("1.500")))); assertEquals("5,8", shown(s, 1, FilterRule.Values(setOf("900"))))
        assertEquals("2,4,5,6,8", shown(s, 1, v)); assertEquals("5,8", shown(s, 1, FilterRule.Custom(FilterCond(FilterCond.GE, "800"), FilterCond(FilterCond.LE, "1000")))); assertEquals("4,6,7", shown(s, 1, FilterRule.Custom(FilterCond(FilterCond.LT, "500"), FilterCond(FilterCond.GT, "2.000"), false)))
        assertEquals("4,6", shown(s, 1, FilterRule.Top(true, false, 2))); assertEquals("3,7", shown(s, 1, FilterRule.Top(false, false, 2))); assertEquals("6", shown(s, 1, FilterRule.Top(true, true, 15))); assertEquals("2,4,6", shown(s, 1, FilterRule.Dynamic("aboveAverage")))
        s.filters = listOf(SheetFilter(CellRange(0, 0, 7, 3)))
        assertEquals("2,5,6,8", shown(s, 3, c(FilterCond.EQ, "*lunas*"))); assertEquals("3,4,7", shown(s, 3, c(FilterCond.NE, "*lunas*"))); assertEquals("5", shown(s, 3, c(FilterCond.EQ, "*awal"))); assertEquals("3", shown(s, 3, FilterRule.Values(emptySet(), true))); assertEquals("3", shown(s, 3, c(FilterCond.EQ, ""))); assertEquals("2,4,5,6,7,8", shown(s, 3, c(FilterCond.NE, "")))
        s.filters = listOf(SheetFilter(CellRange(0, 0, 7, 3)))
        assertEquals("4,6,8", shown(s, 2, FilterRule.Dynamic("thisMonth"))); assertEquals("2,3", shown(s, 2, FilterRule.Dynamic("M1"))); assertEquals("5,7", shown(s, 2, FilterRule.Dynamic("lastYear"))); assertEquals("4,8", shown(s, 2, FilterRule.Dynamic("lastWeek"))); assertEquals("6", shown(s, 2, FilterRule.Dynamic("thisWeek")))
        assertEquals("2,3,7", shown(s, 2, FilterRule.Values(emptySet(), dates = setOf(FilterDate(2025, 1), FilterDate(2024, 6, 1))))); assertEquals("6", shown(s, 2, c(FilterCond.GT, "02/03/2025")))
        s.filters = listOf(SheetFilter(CellRange(0, 0, 7, 3)))
        assertEquals("3,6", shown(s, 0, FilterRule.Color(0xFFFFFF00.toInt(), false))); assertEquals("2,4,5,7,8", shown(s, 0, FilterRule.Color(0, false)))
        // dua kolom sekaligus: keduanya harus terpenuhi
        shown(s, 0, FilterRule.Values(setOf("Garut", "Bandung"))); assertEquals("4,8", shown(s, 2, FilterRule.Dynamic("thisMonth"))); assertEquals(2 to 7, SheetFilters.tally(s, s.filters[0]))
    }

    @Test
    fun listFollowsOtherColumns() {
        val s = sales(); val en = book(s); fun text(l: List<FilterItem>): String = l.joinToString(" ") { it.label + ":" + it.count + (if (it.kids.isEmpty()) "" else "(" + text(it.kids) + ")") }
        val a = SheetFilters.list(s, en, s.filters[0], 0); assertEquals("Bandung:3 Cimahi:2 Garut:2", text(a.items)); assertEquals(SheetFilters.TEXT, a.kind); assertEquals(2, a.fills.size); assertEquals(0, a.fonts.size)
        assertEquals("400:1 700:1 900:2 1.500:1 2.500:1 3.100:1", text(SheetFilters.list(s, en, s.filters[0], 1).items)); assertEquals(SheetFilters.NUMBER, SheetFilters.list(s, en, s.filters[0], 1).kind)
        val d = SheetFilters.list(s, en, s.filters[0], 2); assertEquals(SheetFilters.DATE, d.kind); assertEquals("2025:5(Januari:2(5 Januari:1 20 Januari:1) Maret:3(2 Maret:2 15 Maret:1)) 2024:2(Juni:1(1 Juni:1) Desember:1(30 Desember:1))", text(d.items))
        assertEquals("batal:1 cicil:1 lunas:3 Lunas awal:1 (Kosong):1", text(SheetFilters.list(s, en, s.filters[0], 3).items))
        // hanya nilai yang masih mungkin menurut kolom lain, tapi aturan kolomnya sendiri tidak mempersempit daftarnya
        val f = s.filters[0].with(0, FilterRule.Values(setOf("garut"))); assertEquals("2024:1(Desember:1(30 Desember:1))", text(SheetFilters.list(s, en, f, 2).items.drop(1))); assertEquals(3, SheetFilters.list(s, en, f, 0).items.size)
    }

    @Test
    fun ticksBecomeRulesAndBack() {
        val s = sales(); val en = book(s); val l = SheetFilters.list(s, en, s.filters[0], 2).items; val all = SheetFilters.leaves(l)
        assertNull(SheetFilters.rule(l, all.toSet())); assertEquals(all.toSet(), SheetFilters.checked(l, null))
        val on = all.filter { it.date!!.year == 2024 || it.date.month == 1 }.toSet(); val r = SheetFilters.rule(l, on)!!
        assertEquals(setOf(FilterDate(2024), FilterDate(2025, 1)), r.dates); assertEquals(on, SheetFilters.checked(l, r))
        val t = SheetFilters.list(s, en, s.filters[0], 3).items; val k = SheetFilters.rule(t, t.filter { it.label == "lunas" || it.kind == FilterItem.BLANK }.toSet())!!; assertEquals(FilterRule.Values(setOf("lunas"), true), k); assertEquals(2, SheetFilters.checked(t, k)!!.size)
        assertEquals("2 nilai", SheetFilters.describe(k)); assertEquals("berisi “lunas”", SheetFilters.describe(FilterRule.Custom(FilterCond(FilterCond.EQ, "*lunas*")))); assertEquals("10% teratas", SheetFilters.describe(FilterRule.Top(true, true, 10))); assertEquals("bulan ini", SheetFilters.describe(FilterRule.Dynamic("thisMonth"))); assertEquals("1 Juni 2024", SheetFilters.describe(FilterRule.Values(emptySet(), dates = setOf(FilterDate(2024, 6, 1)))))
    }

    @Test
    fun regionAndSortingRespectWhatIsVisible() {
        val s = sales(); val en = book(s); assertEquals("A1:D8", SheetFilters.region(s, 3, 1)!!.ref()); s.rows.add(mutableListOf()); s.rows.add(mutableListOf(SheetCell("lain"))); assertEquals("A1:D8", SheetFilters.region(s, 0, 0)!!.ref()); assertNull(SheetFilters.region(s, 9, 0))
        assertEquals(listOf(6, 2, 4, 7, 1, 3, 5), SheetFilters.order(s, en, s.filters[0].at, 1, false).map { it.second })
        shown(s, 0, FilterRule.Values(setOf("Bandung"))); assertEquals(listOf(1 to 3, 3 to 1, 6 to 6), SheetFilters.order(s, en, s.filters[0].at, 1, true))      // yang tersaring tetap di tempatnya
        val f = s.filters[0]; s.rows[8].add(SheetCell("Subang")); assertEquals("A1:D10", SheetFilters.extended(s, f).at.ref())
    }

    @Test
    fun hiddenRowsKeepTheirHeightAndScrollFast() {
        val a = Axis(20f); a.set(3, 50f); a.veil = java.util.BitSet().also { it.set(1); it.set(3); it.set(5, 100_000) }
        assertEquals(0f, a.size(3)); assertEquals(50f, a.natural(3)); assertEquals(40.0, a.pos(4), 0.0); assertEquals(60.0, a.pos(100_000), 0.0); assertEquals(0, a.indexAt(5.0)); assertEquals(2, a.indexAt(20.0)); assertEquals(4, a.indexAt(45.0)); assertEquals(100_000, a.indexAt(60.0)); assertEquals(100_000, a.next(5, 200_000)); assertEquals(99, a.next(5, 99))
        a.shift(2, 2); assertEquals(0f, a.size(5)); assertEquals(20f, a.size(3)); assertEquals(0f, a.size(1)); a.shift(1, -1); assertEquals(20f, a.size(1)); a.veil = null; assertEquals(50f, a.size(4))
    }

    @Test
    fun subtotalFollowsTheFilter() {
        val s = sales(); s.rows.add(mutableListOf(SheetCell("Total"), SheetCell("=SUBTOTAL(9,B2:B8)"), SheetCell("=SUM(B2:B8)"))); val en = book(s)
        assertEquals(10000.0, en.value(s, 8, 1)); s.filters = listOf(s.filters[0].with(0, FilterRule.Values(setOf("Garut")))); SheetFilters.apply(s, en); en.clear(); assertEquals(1800.0, en.value(s, 8, 1)); assertEquals(10000.0, en.value(s, 8, 2))
    }

    @Test
    fun editsShiftFiltersAndFreeze() {
        val s = sales(); val all = listOf(s); s.freeze = Freeze(1, 2); s.filters = listOf(s.filters[0].with(0, FilterRule.Values(setOf("Garut"))).with(2, FilterRule.Dynamic("thisMonth")))
        SheetOps.insertRows(all, s, 0, 2); assertEquals(Freeze(3, 2), s.freeze); assertEquals("A3:D10", s.filters[0].at.ref())
        SheetOps.insertCols(all, s, 1, 1); assertEquals(Freeze(3, 3), s.freeze); assertEquals("A3:E10", s.filters[0].at.ref()); assertEquals(setOf(0, 3), s.filters[0].rules.keys)
        SheetOps.deleteCols(all, s, 3, 1); assertEquals(setOf(0), s.filters[0].rules.keys); SheetOps.deleteCols(all, s, 0, 2); assertEquals(Freeze(3, 1), s.freeze); assertEquals("A3:B10", s.filters[0].at.ref()); assertFalse(s.filters[0].active)
        SheetOps.deleteRows(all, s, 0, 3); assertEquals(Freeze(0, 1), s.freeze); assertTrue(s.filters.isEmpty())
        assertEquals(Freeze(2, 0, 7), Freeze(2, 0, 5).shifted(true, 1, 2)); assertEquals(Freeze(2, 0, 4), Freeze(2, 0, 5).shifted(true, 0, -1)); assertEquals(Freeze(1, 0, 3), Freeze(2, 0, 5).shifted(true, 3, -3))
    }

    // ---------- berkas ----------

    private class Work(name: String) {
        val src = File.createTempFile("asal", ".xlsx").also { f -> f.deleteOnExit(); f.writeBytes(Work::class.java.getResourceAsStream("/xlsx/$name")!!.readBytes()) }
        val sheets = XlsxBook.read(src)!!.sheets.toMutableList(); val engine = BookEngine({ sheets })
        var parts = emptyMap<String, String>()
        operator fun get(n: String) = sheets.first { it.name == n }
        fun save(): List<SheetData> {
            engine.clear(); val f = File.createTempFile("hasil", ".xlsx"); f.deleteOnExit(); XlsxPatch.save(src, f, sheets, engine)
            parts = ZipFile(f).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes().toString(Charsets.UTF_8) } }
            return XlsxBook.read(f)!!.sheets
        }
        fun original(n: String) = ZipFile(src).use { z -> z.getInputStream(z.getEntry(n)).readBytes().toString(Charsets.UTF_8) }
        fun part(n: String) = parts[n] ?: throw AssertionError(n)
    }
    private fun visible(s: SheetData, to: Int = 6) = (1..to).filter { s.rowState(it) == 0 }.map { it + 1 }

    @Test
    fun filtersAndFreezeAreReadFromTheFile() {
        val w = Work("saring.xlsx"); val s = w["Penjualan"]; val f = s.filters.single()
        assertEquals(Freeze(1, 1), s.freeze); assertEquals("A1:D7", f.at.ref()); assertEquals(FilterRule.Values(setOf("Bandung", "Garut")), f.rules[0]); assertEquals(FilterRule.Custom(FilterCond(FilterCond.GT, "500")), f.rules[1]); assertEquals(listOf(2, 4, 5), visible(s))
        assertEquals(40f, s.rowH.natural(4)); assertEquals(4900.0, w.engine.value(s, 9, 1))
        val t = w["Tabel"]; assertEquals(Freeze(3, 0), t.freeze); assertEquals("Stok", t.filters.single().table); assertEquals("A3:C6", SheetFilters.range(t, t.filters[0])!!.ref()); assertTrue(w["Polos"].filters.isEmpty())
        // tanpa suntingan: lembarnya sama persis
        w.save(); for (n in 1..3) assertEquals(w.original("xl/worksheets/sheet$n.xml"), w.part("xl/worksheets/sheet$n.xml")); assertEquals(w.original("xl/tables/table1.xml"), w.part("xl/tables/table1.xml"))
    }

    @Test
    fun changedFiltersAreWrittenBack() {
        val w = Work("saring.xlsx"); val s = w["Penjualan"]
        s.filters = listOf(SheetFilter(s.filters[0].at, mapOf(0 to FilterRule.Color(0xFFFFFF00.toInt(), false), 2 to FilterRule.Values(emptySet(), dates = setOf(FilterDate(2025, 1), FilterDate(2024, 6, 1))), 1 to FilterRule.Top(true, false, 3)), sort = 1 to true)); SheetFilters.apply(s, w.engine); s.freeze = Freeze(2, 0)
        val t = w["Tabel"]; t.filters = listOf(t.filters[0].with(1, FilterRule.Values(setOf("28")))); SheetFilters.apply(t, w.engine); t.freeze = Freeze.NONE
        val p = w["Polos"]; p.freeze = Freeze(0, 1); p.filters = listOf(SheetFilter(CellRange(0, 0, 2, 1), mapOf(0 to FilterRule.Values(setOf("3"))))); SheetFilters.apply(p, w.engine)
        val b = w.save(); val q = b[0]
        assertEquals(s.filters[0], q.filters.single()); assertEquals(Freeze(2, 0), q.freeze); assertEquals(visible(s), visible(q)); assertEquals(40f, q.rowH.natural(4))
        assertEquals(FilterRule.Values(setOf("28")), b[1].filters.single().rules[1]); assertEquals(listOf(5), visible(b[1], 5).filter { it > 3 }); assertEquals(Freeze.NONE, b[1].freeze); assertEquals(28.0, BookEngine({ b }).value(b[1], 6, 1))
        assertEquals(p.filters[0], b[2].filters.single()); assertEquals(Freeze(0, 1), b[2].freeze); assertEquals(2, b[2].rowState(1))
        val x = w.part("xl/worksheets/sheet3.xml"); assertTrue(x, x.contains("<sheetPr filterMode=\"1\"/><dimension")); assertTrue(x, x.contains("<pane xSplit=\"1\" topLeftCell=\"B1\" activePane=\"topRight\" state=\"frozen\"/>")); assertTrue(x, x.indexOf("<autoFilter") in x.indexOf("</sheetData>") until x.indexOf("<pageMargins"))
        val wb = w.part("xl/workbook.xml"); assertTrue(wb, wb.contains("localSheetId=\"2\" hidden=\"1\">Polos!\$A\$1:\$B\$3</definedName>")); assertEquals(2, Regex("_xlnm._FilterDatabase").findAll(wb).count()); assertTrue(w.part("xl/worksheets/sheet1.xml").contains("dateTimeGrouping=\"month\"")); assertTrue(w.part("xl/tables/table1.xml").contains("<filter val=\"28\"/>"))
    }

    @Test
    fun removedFiltersShowEverythingAgain() {
        val w = Work("saring.xlsx"); val s = w["Penjualan"]; s.filters = emptyList(); SheetFilters.apply(s, w.engine); w["Tabel"].filters = emptyList(); val b = w.save()
        assertEquals(listOf(2, 3, 4, 5, 6, 7), visible(b[0])); assertTrue(b[0].filters.isEmpty()); assertTrue(b[1].filters.isEmpty()); assertFalse(w.part("xl/workbook.xml").contains("_FilterDatabase")); assertFalse(w.part("xl/worksheets/sheet1.xml").contains("filterMode")); assertFalse(w.part("xl/tables/table1.xml").contains("autoFilter")); assertEquals(Freeze(1, 1), b[0].freeze)
    }

    @Test
    fun rowsInsertedInsideAFilteredListSurviveSaving() {
        val w = Work("saring.xlsx"); val s = w["Penjualan"]; SheetOps.insertRows(w.sheets, s, 3, 1); SheetOps.deleteCols(w.sheets, s, 1, 1); SheetFilters.apply(s, w.engine); val b = w.save()[0]
        assertEquals("A1:C8", b.filters[0].at.ref()); assertEquals(setOf(0), b.filters[0].rules.keys); assertEquals(listOf(2, 5, 6, 8), visible(b, 7)); assertEquals(Freeze(1, 1), b.freeze)
    }

    @Test
    fun newBooksCarryFilterAndFreeze() {
        val s = sales(); s.freeze = Freeze(1, 1); s.filters = listOf(s.filters[0].with(0, FilterRule.Values(setOf("Garut")))); val en = book(s); SheetFilters.apply(s, en); val f = File.createTempFile("baru", ".xlsx"); XlsxPatch.create(f, listOf(s), en)
        val b = XlsxBook.read(f)!!.sheets[0]; assertEquals(Freeze(1, 1), b.freeze); assertEquals(s.filters, b.filters); assertEquals(listOf(5, 8), visible(b, 7))
        val d = SheetOps.detached(s); assertEquals(s.freeze, d.freeze); assertEquals(2, d.rowState(1)); assertEquals(0, d.rowState(4))
    }

    @Test
    fun pickListBehavesLikeExcel() {
        val s = sales(); val en = book(s); val city = SheetFilters.list(s, en, s.filters[0], 0).items
        val p = FilterPick(city, null); fun rows() = p.rows().joinToString("|") { (it.item?.label ?: "Semua") + "=" + p.state(it.item) }
        assertEquals("Semua=1|Bandung=1|Cimahi=1|Garut=1", rows()); assertNull(p.rule()); assertEquals(7, p.count())
        p.toggle(city[0]); assertEquals("Semua=2|Bandung=0|Cimahi=1|Garut=1", rows()); assertEquals(setOf("Cimahi", "Garut"), p.rule()!!.texts); assertEquals(4, p.count())
        p.toggle(null); assertEquals(7, p.count()); p.toggle(null); assertTrue(p.none); p.only(city[1]); assertEquals(setOf("Cimahi"), p.rule()!!.texts)
        // mencari: hasilnya tercentang semua, dan hanya itu yang dipakai — kecuali ditambahkan ke saringan sekarang
        val q = FilterPick(city, FilterRule.Values(setOf("garut"))); assertEquals(1, q.marked()); assertTrue(q.had)
        q.show("ban", q.find("ban")); assertEquals("Semua=1|Bandung=1", q.rows().joinToString("|") { (it.item?.label ?: "Semua") + "=" + q.state(it.item) }); assertEquals(setOf("Bandung"), q.rule()!!.texts)
        q.add = true; assertEquals(setOf("Bandung", "Garut"), q.rule()!!.texts); assertEquals(5, q.count()); q.show("", emptyList()); assertEquals(setOf("Garut"), q.rule()!!.texts); q.show("xyz", q.find("xyz")); assertEquals(0, q.rows().size); q.add = false; assertTrue(q.none)
        // tanggal: kelompok tahun & bulan, terbuka bila tercentang sebagian
        val d = SheetFilters.list(s, en, s.filters[0], 2).items; val t = FilterPick(d, FilterRule.Values(emptySet(), dates = setOf(FilterDate(2025, 1))))
        assertEquals(listOf("Semua", "2025", "Januari", "Maret", "2024"), t.rows().map { it.item?.label ?: "Semua" }); assertEquals(listOf(2, 2, 1, 0, 0), t.rows().map { t.state(it.item) })
        t.flip(d[0].kids[0]); assertEquals(7, t.rows().size); t.toggle(d[1]); assertEquals(setOf(FilterDate(2025, 1), FilterDate(2024)), t.rule()!!.dates)
        assertEquals(listOf("2 Maret 2025", "15 Maret 2025"), t.find("maret").map { SheetFilters.full(it) }); assertEquals(listOf("15 Maret 2025"), t.find("15/03").map { SheetFilters.full(it) }); assertEquals(2, t.find("2024").size)
    }

    @Test
    fun draftsRoundTrip() {
        fun back(kind: Int, r: FilterRule) = assertEquals(r, FilterDraft.of(kind, r).rule())
        for (x in listOf("*lunas*", "lunas*", "*awal", "lunas")) { back(SheetFilters.TEXT, FilterRule.Custom(FilterCond(FilterCond.EQ, x))) }
        back(SheetFilters.TEXT, FilterRule.Custom(FilterCond(FilterCond.NE, "*a*"), FilterCond(FilterCond.EQ, "b*"), false)); back(SheetFilters.NUMBER, FilterRule.Custom(FilterCond(FilterCond.GE, "800"), FilterCond(FilterCond.LE, "1000")))
        back(SheetFilters.NUMBER, FilterRule.Top(false, true, 15)); back(SheetFilters.NUMBER, FilterRule.Dynamic("aboveAverage")); back(SheetFilters.DATE, FilterRule.Dynamic("lastMonth")); back(SheetFilters.DATE, FilterRule.Custom(FilterCond(FilterCond.GT, "02/03/2025"))); back(SheetFilters.TEXT, FilterRule.Custom(FilterCond(FilterCond.NE, " ")))
        val d = FilterDraft(SheetFilters.NUMBER); assertNull(d.rule()); d.av = "abc"; assertNull(d.rule()); d.av = "1.500"; assertEquals(FilterRule.Custom(FilterCond(FilterCond.EQ, "1.500")), d.rule())
        d.between(); d.av = "1"; d.bv = "x"; assertNull(d.rule()); d.bv = "9"; assertEquals(FilterRule.Custom(FilterCond(FilterCond.GE, "1"), FilterCond(FilterCond.LE, "9")), d.rule()); d.quick = FilterDraft.BLANK; assertEquals(FilterRule.Values(emptySet(), blank = true), d.rule())
        val t = FilterDraft(SheetFilters.DATE); t.av = "31/02/2026"; assertNull(t.rule()); t.av = "28/02/2026"; assertTrue(t.rule() != null)
        for (k in 0..2) for ((q, _) in FilterDraft(k).quicks()) { val x = FilterDraft(k); x.quick = q; assertTrue(q, x.rule() != null) }
    }

    @Test
    fun colorNames() {
        fun n(c: Long) = SheetFilters.colorName(c.toInt())
        assertEquals("Kuning", n(0xFFFFFF00)); assertEquals("Hijau muda", n(0xFFD9EAD3)); assertEquals("Merah", n(0xFFFF0000)); assertEquals("Biru tua", n(0xFF1F3864)); assertEquals("Abu-abu muda", n(0xFFD9D9D9)); assertEquals("Hitam", n(0xFF000000)); assertEquals("Putih", n(0xFFFFFFFF)); assertEquals("Tanpa warna", SheetFilters.colorName(0)); assertEquals("Jingga", n(0xFFF4B183).let { if (it == "Jingga muda") "Jingga" else it })
    }

    @Test
    fun draftTextRoundTrips() {
        val f = SheetFilter(CellRange(2, 1, 90, 6), linkedMapOf(0 to FilterRule.Values(linkedSetOf("Bandung", "a,b-c", ""), true, setOf(FilterDate(2025, 1), FilterDate(2024))), 1 to FilterRule.Custom(FilterCond(FilterCond.GE, "1,5"), FilterCond(FilterCond.LT, "*x*"), false),
            2 to FilterRule.Top(false, true, 7), 3 to FilterRule.Dynamic("Q2"), 4 to FilterRule.Color(0xFFD9EAD3.toInt(), true), 5 to FilterRule.Foreign("<iconFilter iconSet=\"3Arrows\" iconId=\"1\"/>")), "Tabel 1", setOf(2, 5), 3 to true)
        assertEquals(f, SheetFilter.decode(f.encode())); val g = SheetFilter(CellRange(0, 0, 5, 2)); assertEquals(g, SheetFilter.decode(g.encode())); assertNull(SheetFilter.decode("rusak"))
        val x = SheetFilter(CellRange(0, 0, 5, 2), mapOf(1 to FilterRule.Custom(FilterCond(FilterCond.EQ, "lunas")))); assertEquals(x, SheetFilter.decode(x.encode()))
        val a = Axis(20f); a.veilOf("2-5,9"); assertEquals("2-5,9", a.veilText()); assertEquals(5, a.veil!!.cardinality()); a.veilOf(""); assertNull(a.veil); assertEquals("", a.veilText())
    }

    @Test
    fun headerRowIsRecognised() {
        val s = sales(); val en = book(s); assertTrue(SheetFilters.headed(s, en, CellRange(0, 0, 7, 3))); assertFalse(SheetFilters.headed(s, en, CellRange(1, 0, 7, 3)))
        val t = SheetData("T", cols = 2); for (x in listOf("Ani", "Budi", "Citra")) t.rows.add(mutableListOf(SheetCell(x), SheetCell("Kota $x"))); assertFalse(SheetFilters.headed(t, book(t), CellRange(0, 0, 2, 1)))
        t.rows[0].forEach { it.style = CellStyle(bold = true) }; assertTrue(SheetFilters.headed(t, book(t), CellRange(0, 0, 2, 1)))
    }
}
