package cloud.depup.office

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Grafik yang dibuat dan disunting di Depup: susunan XML-nya, rujukan selnya, dan penyimpanannya. Semua datanya buatan. */
class ChartEditTest {
    private fun sheet(name: String, vararg rows: List<String>) = SheetData(name, cols = rows.maxOf { it.size }).also { s -> for (r in rows) s.rows.add(r.map { SheetCell(it) }.toMutableList()) }
    private fun book(l: List<SheetData>) = BookEngine({ l })
    private fun sales() = sheet(
        "Data Jual", listOf("Penjualan Uji"), listOf(), listOf("Bulan", "Kopi", "Teh", "Pengunjung"),
        listOf("Jan", "7600000", "3700000", "415"), listOf("Feb", "8300000", "4700000", "454"), listOf("Mar", "7200000", "5200000", "435"), listOf("Apr", "8900000", "3600000", "486"), listOf("Total", "=SUM(B4:B7)", "=SUM(C4:C7)", "=SUM(D4:D7)"))
    private val s = sales(); private val en = book(listOf(s))
    private val range = ChartMaker.guess(s, en, CellRange(4, 1, 4, 1), 4, 1)!!
    private fun fresh(k: ChartKind, g: ChartRange = range) = ChartMaker.fresh(s, en, if (k.round) g.copy(use = g.use.take(1)) else g, k)
    private fun XmlEl.deep(n: String): List<XmlEl> = els.flatMap { (if (it.local == n) listOf(it) else emptyList()) + it.deep(n) }

    @Test
    fun rangeIsFoundFromAnyCellInTheTable() {
        assertEquals("judul di atasnya dan baris total tidak ikut", CellRange(2, 0, 6, 3), range.area)
        assertEquals(listOf(1, 2, 3), range.use); assertEquals(0..0, range.cats); assertTrue(range.heads); assertFalse(range.across)
        assertEquals("pilihan pengguna dipakai apa adanya", CellRange(2, 0, 5, 2), ChartMaker.guess(s, en, CellRange(2, 0, 5, 2), 2, 0)!!.area)
        assertNull("sel kosong jauh dari tabel", ChartMaker.guess(sheet("X", listOf("")), book(listOf(s)), CellRange(0, 0, 0, 0), 0, 0))
        val year = sheet("T", listOf("Tahun", "Laba"), listOf("2023", "12"), listOf("2024", "18"), listOf("2025", "9")); val g = ChartMaker.guess(year, book(listOf(year)), CellRange(1, 1, 1, 1), 1, 1)!!
        assertEquals("tahun menjadi label, bukan seri", 0..0, g.cats); assertEquals(listOf(1), g.use)
    }

    @Test
    fun rangeSurvivesATripThroughItsReferences() {
        val l = range.lines(ChartKind.COLUMN, false); assertEquals("'Data Jual'!\$B\$4:\$B\$7", l[0].v); assertEquals("'Data Jual'!\$B\$3", l[0].name); assertEquals("'Data Jual'!\$A\$4:\$A\$7", l[0].cat!!.f)
        assertEquals(range, ChartRange.of(l)); val part = range.copy(use = listOf(1, 3)); assertEquals(part.use, ChartRange.of(part.lines(ChartKind.LINE, false))!!.use)
    }

    @Test
    fun everyKindIsReadBackAsItself() {
        for (k in ChartKind.entries) {
            val d = fresh(k); assertEquals("$k", k, d.kind); assertNotNull("$k tergambar", ChartSpec.read(XmlEl.parse(d.root.toString()), StyleBook.theme(null)))
            val made = d.root.deep("axId").filter { it.attrs.size == 1 }.groupBy { it["val"] }; for ((id, l) in made) assertTrue("$k sumbu $id dipakai dan ada", l.size >= 2)
            val order = d.series.map { it.child("order")!!["val"] }; assertEquals("$k", order.distinct(), order); assertEquals("$k", d.series.size, d.series.map { it.child("idx")!!["val"] }.distinct().size)
        }
    }

    @Test
    fun colourNameAndAxisSettingsSurviveOtherKinds() {
        val d = fresh(ChartKind.COLUMN); d.paint(1, "#112233"); d.name(1, "Teh melati", null); d.axisTitle(ChartDoc.VALUES, "Rupiah")
        for (k in listOf(ChartKind.LINE, ChartKind.AREA_STACK, ChartKind.BAR, ChartKind.COLUMN_FULL, ChartKind.COLUMN)) { d.shape(k); assertEquals("$k", "#112233", d.toneOf(1)); assertEquals("$k", "Teh melati", d.name(1)); assertEquals("$k", "Rupiah", d.axisTitle(ChartDoc.VALUES)) }
        val spare = ChartDoc.Spare(); d.shape(ChartKind.PIE, spare, range.copy(use = listOf(1)).lines(ChartKind.PIE, false)); assertFalse(d.hasAxis(ChartDoc.VALUES))
        d.shape(ChartKind.COLUMN, spare, range.lines(ChartKind.COLUMN, false)); assertEquals("sumbunya kembali seperti semula", "Rupiah", d.axisTitle(ChartDoc.VALUES)); assertEquals(3, d.series.size)
    }

    @Test
    fun secondAxisIsAlwaysWrittenAfterTheFirst() {
        val d = fresh(ChartKind.COLUMN); d.assign(2, "lineChart", true); assertEquals(ChartKind.COMBO_TWO, d.kind)
        d.assign(0, "barChart", true); assertEquals("seri pertama di sumbu kedua", listOf(true, false, true), d.parts().map { it.second })
        val plot = d.root.child("chart")!!.child("plotArea")!!; val main = plot.els.first { it.local.endsWith("Chart") }; assertEquals("kelompok pertama memakai sumbu pertama", listOf(d.series[1].toString()), main.els.filter { it.local == "ser" }.map { it.toString() })
        d.assign(1, "barChart", true); assertTrue("tidak ada sumbu pertama yang kosong", d.parts().none { it.second }); assertEquals(2, plot.els.count { it.local.endsWith("Ax") })
    }

    @Test
    fun unitsFollowTheSeriesOnEachAxis() {
        val d = fresh(ChartKind.COMBO_TWO); assertEquals("millions", d.unit(ChartDoc.VALUES)); assertNull("pengunjung tidak dalam jutaan", d.unit(ChartDoc.SECOND))
        val free = ChartMaker.stock(d, s, en, range); d.assign(2, "lineChart", false); d.assign(0, "barChart", true); d.assign(1, "barChart", true); ChartMaker.refit(d, s, en, range, free)
        assertNull(d.unit(ChartDoc.VALUES)); assertEquals("millions", d.unit(ChartDoc.SECOND))
        d.unit(ChartDoc.SECOND, null); assertEquals("yang diubah pengguna dikenali", listOf(true, false), ChartMaker.stock(d, s, en, range))
    }

    @Test
    fun titleIsTypedLinkedAutomaticOrNone() {
        val d = fresh(ChartKind.COLUMN); assertEquals("teks di atas tabelnya", "'Data Jual'!\$A\$1", d.titleRef); assertFalse(d.autoTitle)
        d.title = "Omzet & <uji>"; assertEquals("Omzet & <uji>", ChartDoc(XmlEl.parse(d.root.toString())).title); assertNull(d.titleRef)
        d.title = null; assertNull(d.title); assertEquals("1", d.root.child("chart")!!.child("autoTitleDeleted")!!["val"])
        val one = fresh(ChartKind.COLUMN, range.copy(use = listOf(1))); assertTrue("satu seri: judulnya nama seri itu", one.autoTitle)
        d.titleFrom("'Data Jual'!\$A\$1"); ChartMaker.adapt(d, ChartKind.COLUMN, s, en, range.copy(area = CellRange(2, 0, 6, 2), use = listOf(1, 2)), s, range); assertEquals("judul bertaut tetap ada saat rentangnya dipersempit", "'Data Jual'!\$A\$1", d.titleRef)
    }

    @Test
    fun slicesKeepTheirOrderWhenPainted() {
        val d = fresh(ChartKind.DONUT); d.paint(0, "#FF0000", 3); d.paint(0, "#00FF00", 1); d.pull(0, 1, 12)
        assertEquals(listOf("1", "3"), d.series[0].els.filter { it.local == "dPt" }.map { it.child("idx")!!["val"] }); assertEquals("#00FF00", d.toneAt(0, 1)); assertEquals("warna bawaan", "accent1", d.toneAt(0, 0)); assertEquals(12, d.pulled(0, 1)); assertEquals(0, d.pulled(0, 3))
    }

    @Test
    fun labelsOnlyUsePlacesTheKindAllows() {
        val d = fresh(ChartKind.COLUMN); d.labels(-1, ChartDoc.VALUE, "outEnd"); assertEquals("outEnd", d.labelAt(0))
        d.shape(ChartKind.COLUMN_STACK); assertTrue("bertumpuk tidak punya letak di luar batang: Excel menolak berkasnya", d.root.deep("dLblPos").none { it["val"] == "outEnd" })
        d.shape(ChartKind.LINE); assertTrue(d.root.deep("dLblPos").all { it["val"] in setOf("t", "b", "l", "r", "ctr") }); assertEquals(ChartDoc.VALUE, d.labels())
        assertTrue(d.trendable(0)); d.trend(0, "linear"); d.shape(ChartKind.LINE_STACK); assertTrue("garis tren tidak boleh ada pada grafik bertumpuk", d.root.deep("trendline").isEmpty())
    }

    @Test
    fun referencesFollowTheSheet() {
        val t = sales(); val all = mutableListOf(t, sheet("Lain", listOf("x"))); val e = book(all); val b = ChartBody.of(fresh(ChartKind.COLUMN)); fun refs(q: SheetData) = ChartDoc(XmlEl.parse(q.objects[0].own!!.xml)).lines()!!.map { it.v }
        t.objects = listOf(SheetObject.chart(t, 1, "Grafik 1", b, 400.0, 40.0)); all[1].objects = listOf(SheetObject.chart(all[1], 1, "Grafik 1", b, 10.0, 10.0))
        SheetOps.insertRows(all, t, 5, 2); assertEquals("'Data Jual'!\$B\$4:\$B\$9", refs(t)[0]); assertEquals("grafik di lembar lain ikut", refs(t), refs(all[1]))
        SheetOps.deleteCols(all, t, 1, 1); assertTrue("seri yang kolomnya dihapus: ${refs(t)[0]}", refs(t)[0].endsWith("#REF!")); assertEquals("'Data Jual'!\$B\$4:\$B\$9", refs(t)[1])
        SheetOps.rename(all, t, "Omzet"); assertEquals("Omzet!\$B\$4:\$B\$9", refs(all[1])[1]); assertNotNull(e)
    }

    @Test
    fun emptyPlaceIsFoundBesideTheData() {
        val t = sales(); t.cols = 12; val x = ChartMaker.spot(t, range.area, 4, 1, 480.0, 288.0); assertTrue("di kanan datanya", x[0] >= t.colW.pos(4)); assertEquals(t.rowH.pos(2).toDouble(), x[1], 0.01)
        t.objects = listOf(SheetObject.chart(t, 1, "A", ChartBody.of(fresh(ChartKind.LINE)), x[0], x[1])); val y = ChartMaker.spot(t, range.area, 4, 1, 480.0, 288.0); val b = t.objects[0].box(t)
        assertTrue("tidak menimpa grafik yang sudah ada", y[0] >= b[2] || y[1] >= b[3] || y[0] + 480 <= b[0] || y[1] + 288 <= b[1])
    }

    private fun zip(f: File) = ZipFile(f).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes() } }
    private fun charts(b: XlsxBook.Book) = b.sheets.flatMap { it.objects }.filter { it.kind == SheetObject.CHART }

    @Test
    fun newChartIsWrittenAndReadBack() {
        val t = sales(); t.objects = listOf(SheetObject.chart(t, 1, "Grafik 1", ChartBody.of(fresh(ChartKind.COMBO_TWO)), 420.0, 40.0), SheetObject.chart(t, 2, "Grafik 2", ChartBody.of(fresh(ChartKind.DONUT)), 420.0, 360.0))
        val f = File.createTempFile("grafik", ".xlsx"); XlsxPatch.create(f, listOf(t), book(listOf(t))); val z = zip(f)
        assertEquals(listOf("xl/charts/chart1.xml", "xl/charts/chart2.xml"), z.keys.filter { it.startsWith("xl/charts/") }.sorted()); val x = String(z["xl/charts/chart1.xml"]!!)
        assertTrue("angkanya ikut disimpan untuk aplikasi yang tidak menghitung ulang", x.contains("<c:v>7600000</c:v>") && x.contains("<c:v>Jan</c:v>") && x.contains("<c:v>Penjualan Uji</c:v>"))
        val types = String(z["[Content_Types].xml"]!!); assertEquals(2, Regex("drawingml\\.chart\\+xml").findAll(types).count()); assertTrue(types.contains("drawing+xml")); assertTrue(String(z.entries.first { it.key.startsWith("xl/worksheets/sheet") }.value).contains("<drawing "))
        val b = charts(XlsxBook.read(f)!!); assertEquals(listOf("Grafik 1", "Grafik 2"), b.map { it.name }); assertEquals(t.objects.map { it.r0 to it.c0 }, b.map { it.r0 to it.c0 })
        val d = ChartDoc(XmlEl.parse(x)); assertEquals(ChartKind.COMBO_TWO, d.kind); assertEquals(range, ChartRange.of(d.lines()!!))
    }

    @Test
    fun editingOneChartLeavesTheRestOfTheFileAlone() {
        val t = sales(); t.objects = listOf(SheetObject.chart(t, 1, "Grafik 1", ChartBody.of(fresh(ChartKind.COLUMN)), 420.0, 40.0), SheetObject.chart(t, 2, "Grafik 2", ChartBody.of(fresh(ChartKind.LINE)), 420.0, 360.0))
        val f = File.createTempFile("asal", ".xlsx"); XlsxPatch.create(f, listOf(t), book(listOf(t))); val was = zip(f)
        val b = XlsxBook.read(f)!!; val q = b.sheets[0]; val o = q.objects[0]; val body = ChartBody.adopt(XmlEl.parse(String(was["xl/charts/chart1.xml"]!!)), { it }, { true }).edit { it.shape(ChartKind.BAR); it.title = "Ganti" }
        q.objects = listOf(o.copy(own = body), q.objects[1]); val out = File.createTempFile("hasil", ".xlsx"); XlsxPatch.save(f, out, b.sheets, book(b.sheets)); val now = zip(out)
        assertEquals("tidak ada bagian yang bertambah atau hilang", was.keys, now.keys); // docProps/core.xml memuat waktu simpannya
        for (n in was.keys) if (n != "xl/charts/chart1.xml" && n != "docProps/core.xml") assertArrayEquals(n, was[n], now[n])
        val d = ChartDoc(XmlEl.parse(String(now["xl/charts/chart1.xml"]!!))); assertEquals(ChartKind.BAR, d.kind); assertEquals("Ganti", d.title); assertTrue(String(now["xl/charts/chart1.xml"]!!).contains("<c:v>7600000</c:v>"))
    }

    @Test
    fun deletedNewChartLeavesNoTrace() {
        val t = sales(); val f0 = File.createTempFile("polos", ".xlsx"); XlsxPatch.create(f0, listOf(t), book(listOf(t)))
        t.objects = listOf(SheetObject.chart(t, 1, "Grafik 1", ChartBody.of(fresh(ChartKind.COLUMN)), 420.0, 40.0).copy(gone = true)); val f = File.createTempFile("bekas", ".xlsx"); XlsxPatch.create(f, listOf(t), book(listOf(t)))
        assertEquals(zip(f0).keys, zip(f).keys); assertTrue(charts(XlsxBook.read(f)!!).isEmpty())
    }
}
