package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Grafik, gambar, dan bentuk yang tampil di editor Sheet, pratinjau, dan cetakan: dibaca dari berkasnya, mengikuti sel yang
 * diedit, dan ditata seperti Excel. Lebar huruf dari [FontWidths], jadi hasilnya sama di mesin mana pun.
 */
class SheetChartTest {
    private val th = StyleBook.theme(null)
    private val c = "xmlns:c=\"http://schemas.openxmlformats.org/drawingml/2006/chart\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""

    private fun num(v: List<Any?>, f: String = "") = "<c:numRef><c:f>$f</c:f><c:numCache><c:formatCode>General</c:formatCode><c:ptCount val=\"${v.size}\"/>" + v.withIndex().filter { it.value != null }.joinToString("") { (i, x) -> "<c:pt idx=\"$i\"><c:v>$x</c:v></c:pt>" } + "</c:numCache></c:numRef>"
    private fun str(v: List<String>) = "<c:strRef><c:f/><c:strCache><c:ptCount val=\"${v.size}\"/>" + v.withIndex().joinToString("") { (i, x) -> "<c:pt idx=\"$i\"><c:v>$x</c:v></c:pt>" } + "</c:strCache></c:strRef>"
    private fun ser(i: Int, v: List<Any?>, cats: List<String>, extra: String = "", cat: String = "cat", vals: String = "val") = "<c:ser><c:idx val=\"$i\"/><c:order val=\"$i\"/><c:tx>${str(listOf("Seri $i"))}</c:tx>$extra<c:$cat>${str(cats)}</c:$cat><c:$vals>${num(v)}</c:$vals></c:ser>"
    private fun axes(more: String = "") = "<c:catAx><c:axId val=\"1\"/><c:axPos val=\"b\"/><c:crossAx val=\"2\"/></c:catAx><c:valAx><c:axId val=\"2\"/><c:scaling>$more</c:scaling><c:axPos val=\"l\"/><c:majorGridlines/><c:crossAx val=\"1\"/></c:valAx>"
    private fun spec(plot: String): ChartSpec = ChartSpec.read(XmlEl.doc("<c:chartSpace $c><c:chart><c:plotArea>$plot</c:plotArea><c:legend><c:legendPos val=\"b\"/></c:legend></c:chart></c:chartSpace>").root, th)!!
    private fun bar(v: List<List<Any?>>, cats: List<String>, group: String = "clustered", ax: String = axes()) =
        spec("<c:barChart><c:barDir val=\"col\"/><c:grouping val=\"$group\"/>" + v.withIndex().joinToString("") { (i, x) -> ser(i, x, cats) } + "<c:axId val=\"1\"/><c:axId val=\"2\"/></c:barChart>$ax")
    private fun scene(s: ChartSpec, w: Double = 480.0, h: Double = 288.0, grow: Double = 1.0, was: ChartData? = null, t: Double = 1.0, d: ChartData = ChartData.of(s) { null }) = ChartScene.build(s, d, w, h, FontWidths, grow, was, t)
    private fun texts(s: Scene) = s.ops.filterIsInstance<Scene.Text>().map { it.s }
    private val bulan = listOf("Januari", "Februari", "Maret", "April")

    private fun finite(s: Scene) {
        for (o in s.ops) when (o) {
            is Scene.Area -> o.path.each({ x, y -> assertTrue(x.isFinite() && y.isFinite()) }, { x, y -> assertTrue(x.isFinite() && y.isFinite()) }, { a, b, c, d, x, y -> assertTrue(listOf(a, b, c, d, x, y).all { it.isFinite() }) }, {})
            is Scene.Text -> assertTrue(o.s, o.x.isFinite() && o.y.isFinite() && o.size > 0)
            else -> {}
        }
        XmlEl.doc(s.svg("x"))       // SVG-nya XML yang sah
        var depth = 0; for (o in s.ops) { if (o is Scene.Clip || o is Scene.Turn) depth++; if (o === Scene.Pop) depth--; assertTrue(depth >= 0) }; assertEquals(0, depth)
    }

    // ---------- skala sumbu ----------

    @Test fun langkahBulat() { assertEquals(listOf(1.0, 2.0, 5.0, 10.0, 0.2, 500.0), listOf(0.7, 1.3, 4.9, 5.1, 0.11, 333.0).map { ChartScene.nice(it) }) }

    @Test fun sumbuMulaiDariNolKecualiDatanyaRapat() {
        assertTrue("0" in texts(scene(bar(listOf(listOf(12, 40, 100, 55)), bulan))))
        val dekat = texts(scene(bar(listOf(listOf(95, 96, 97, 100)), bulan))); assertFalse("0" in dekat); assertTrue("100" in dekat)
    }

    @Test fun tumpukanPersenBerhentiDiSeratus() { val t = texts(scene(bar(listOf(listOf(1, 2, 3, 4), listOf(4, 3, 2, 1)), bulan, "percentStacked"))); assertTrue("100%" in t); assertFalse("120%" in t) }

    @Test fun batasBuatanPenggunaDipakai() { val t = texts(scene(bar(listOf(listOf(1, 2, 3, 4)), bulan, ax = axes("<c:max val=\"8\"/><c:min val=\"2\"/>")))); assertTrue("8" in t && "2" in t); assertFalse("0" in t || "10" in t) }

    /** openpyxl menulis axPos="l" untuk semua sumbu; Excel menentukan sisinya dari titik silang. */
    @Test fun sisiSumbuDariTitikSilang() {
        fun ax(cross: String, rev: String) = "<c:catAx><c:axId val=\"1\"/><c:scaling><c:orientation val=\"$rev\"/></c:scaling><c:axPos val=\"l\"/><c:crossAx val=\"2\"/></c:catAx><c:valAx><c:axId val=\"2\"/><c:axPos val=\"l\"/><c:crossAx val=\"1\"/><c:crosses val=\"$cross\"/></c:valAx>"
        fun pos(cross: String, rev: String) = bar(listOf(listOf(1, 2)), bulan.take(2), ax = ax(cross, rev)).axes.let { "${it["1"]!!.pos}${it["2"]!!.pos}" }
        assertEquals("bl", pos("autoZero", "minMax")); assertEquals("br", pos("max", "minMax")); assertEquals("br", pos("autoZero", "maxMin")); assertEquals("bl", pos("max", "maxMin"))
    }

    // ---------- semua jenis tergambar ----------

    @Test fun semuaJenisTergambarDanAman() {
        val v = listOf(listOf(3, null, -4, 9), listOf(2, 5, 6, 1)); val x = listOf(1, 2, 4, 7)
        val sc = "<c:scatterChart><c:scatterStyle val=\"lineMarker\"/><c:ser><c:idx val=\"0\"/><c:order val=\"0\"/><c:trendline><c:trendlineType val=\"poly\"/><c:order val=\"2\"/></c:trendline><c:xVal>${num(x)}</c:xVal><c:yVal>${num(v[1])}</c:yVal></c:ser><c:axId val=\"1\"/><c:axId val=\"2\"/></c:scatterChart>" +
            "<c:valAx><c:axId val=\"1\"/><c:axPos val=\"b\"/><c:crossAx val=\"2\"/></c:valAx><c:valAx><c:axId val=\"2\"/><c:axPos val=\"l\"/><c:crossAx val=\"1\"/></c:valAx>"
        fun g(n: String, more: String = "", end: String = "") = "<c:$n>$more${v.withIndex().joinToString("") { (i, q) -> ser(i, q, bulan) }}$end<c:axId val=\"1\"/><c:axId val=\"2\"/></c:$n>"
        val plots = listOf(
            g("barChart", "<c:barDir val=\"bar\"/><c:grouping val=\"stacked\"/>") + axes(), g("lineChart", "<c:grouping val=\"standard\"/>", "<c:marker val=\"1\"/>") + axes(), g("areaChart", "<c:grouping val=\"percentStacked\"/>") + axes(),
            g("radarChart", "<c:radarStyle val=\"filled\"/>") + axes(), g("pieChart"), g("doughnutChart", end = "<c:holeSize val=\"60\"/>"), sc, sc.replace("scatterChart", "bubbleChart"), g("bar3DChart", "<c:barDir val=\"col\"/>") + axes(),
            g("lineChart", end = "<c:hiLowLines/><c:upDownBars><c:upBars/><c:downBars/></c:upDownBars>") + axes("<c:logBase val=\"10\"/>"))
        for (p in plots) { val s = spec(p); for (k in listOf(0.0, 0.3, 1.0)) for ((w, h) in listOf(480.0 to 288.0, 60.0 to 40.0, 1.0 to 1.0)) { val r = scene(s, w, h, k); assertTrue(p.take(20), r.ops.isNotEmpty()); finite(r) } }
        assertNull("bentuk grafik lain ditolak, bukan digambar salah", ChartSpec.read(XmlEl.doc("<cx:chartSpace xmlns:cx=\"x\"><cx:chart/></cx:chartSpace>").root, th))
    }

    @Test fun tanpaDataTidakGagal() { finite(scene(bar(listOf(emptyList()), emptyList()))); finite(scene(bar(listOf(listOf(null, null)), bulan.take(2)))); finite(scene(spec("<c:pieChart>${ser(0, listOf(0, 0), bulan.take(2))}</c:pieChart>"))) }

    @Test fun labelPanjangTidakMenumpuk() {
        val cats = (1..40).map { "Kategori nomor $it" }; val r = scene(bar(listOf((1..40).toList()), cats)); val t = r.ops.filterIsInstance<Scene.Text>().filter { it.s.startsWith("Kat") }
        assertTrue(t.isNotEmpty() && t.all { it.turn != 0.0 }); val x = t.map { it.x }.sorted(); assertTrue(x.zipWithNext().all { (a, b) -> b - a >= t[0].size * 0.95 })
    }

    // ---------- gerak ----------

    @Test fun batangTumbuhBertahapLaluDiam() {
        val s = bar(listOf(listOf(4, 8, 6, 10)), bulan)
        fun top(k: Double) = scene(s, grow = k).spots.map { it.b - it.t }
        val a = top(0.2); val b = top(0.6); val z = top(1.0); for (i in z.indices) assertTrue(a[i] <= b[i] + 1e-6 && b[i] <= z[i] + 1e-6)
        assertTrue("bergelombang dari kiri", a[0] / z[0] > a[3] / z[3])
    }

    @Test fun nilaiLamaMengalirKeNilaiBaru() {
        val s = bar(listOf(listOf(4, 8, 6, 10)), bulan); val o = ChartData.of(s) { null }
        val n = ChartData(o.names, o.cats, o.levels, o.catNum, listOf(doubleArrayOf(40.0, 8.0, 6.0, 10.0)), o.x, o.size, o.fmt, o.title, o.axisTitle)
        assertTrue(n.near(o)); assertFalse(n.same(o)); assertTrue(o.same(ChartData.of(s) { null }))
        fun h(t: Double) = scene(s, was = o, t = t, d = n).spots.map { it.b - it.t }
        val mulai = scene(s).spots.map { it.b - it.t }; val awal = h(0.0); for (i in mulai.indices) assertEquals("mulai persis dari bentuk lama", mulai[i], awal[i], 0.6)
        val akhir = h(1.0); assertEquals(scene(s, d = n).spots.map { it.t }, scene(s, was = o, t = 1.0, d = n).spots.map { it.t }); assertTrue(h(0.5)[1] < awal[1] && h(0.5)[1] > akhir[1])
    }

    // ---------- mengikuti buku kerja ----------

    private fun rich(): Pair<XlsxBook.Book, File> { val f = File.createTempFile("grafik", ".xlsx"); f.deleteOnExit(); f.writeBytes(javaClass.getResourceAsStream("/xlsx/rich.xlsx")!!.readBytes()); return XlsxBook.read(f)!! to f }

    @Test fun datanyaMengikutiSelYangBergeserDanBerubah() {
        val (b, f) = rich(); val sheets = b.sheets.toMutableList(); val was = sheets.map { it.origin!! }; val en = BookEngine({ sheets }, { "Rp" }, { b.names })
        XlsxPackage(f).use { pk ->
            val s = sheets.first { it.name == "Penjualan" }; val o = s.objects.first { it.kind == SheetObject.CHART }; val spec = ChartSpec.read(pk.doc(o.media!!)!!.root, XlsxBook.theme(pk))!!
            fun data(): ChartData { en.clear(); return ChartData.of(spec, SheetFeed(sheets, was, b.defs, en).feed(spec.visOnly)) }
            val a = data(); assertEquals(8, a.cats.size); assertEquals("Kopi", a.cats[0]); assertEquals(12.0, a.v[0][0], 0.0)
            SheetOps.insertRows(sheets, s, 0, 2); SheetOps.rename(sheets, s, "Jual"); assertTrue("letak & nama lembar berubah, isinya sama", data().same(a))
            s.type(3, 1, "99"); assertEquals(99.0, data().v[0][0], 0.0)
            SheetOps.deleteRows(sheets, s, 4, 2); assertEquals(6, data().cats.size)
            s.rowH.set(3, 0f); assertEquals("baris tersembunyi tidak digambar", 5, data().cats.size); s.rowH.set(3, 20f)
            val at = SheetFeed(sheets, was, b.defs, en).areas(spec.series[0].v!!.f!!)!!.single(); assertEquals("Jual", at.first.name); assertEquals(6, at.second.rows)
            sheets.remove(s); SheetOps.dropped(sheets, "Jual"); assertNull(SheetFeed(sheets, was, b.defs, en).areas(spec.series[0].v!!.f!!)); assertEquals("sumbernya hilang: pakai nilai tersimpan", a.v[0].toList(), data().v[0].toList())
        }
    }

    @Test fun pratinjauMenggambarGrafikDanLembarGrafik() {
        val (_, f) = rich(); val html = XlsxHtml.render(OPackage(f), "uji").use { it.html }
        assertTrue(Regex("<svg ").findAll(html).count() >= 4); assertFalse(">Grafik<" in html); assertFalse("tidak dapat ditampilkan" in html); assertTrue("Jumlah per produk" in html)
        val ids = Regex(" id=\"(o\\d+_\\d+)\"").findAll(html).map { it.groupValues[1] }.toList(); assertEquals(ids.size, ids.toSet().size)
    }

    // ---------- bentuk ----------

    private fun shape(inner: String, w: Double = 200.0, h: Double = 100.0) = SheetShape.scene(XmlEl.doc("<xdr:twoCellAnchor xmlns:xdr=\"d\" xmlns:a=\"a\" xmlns:r=\"r\">$inner</xdr:twoCellAnchor>").root, w, h, th, FontWidths) { if (it == "rId1") "xl/media/foto.png" else null }
    private fun sp(geom: String, body: String = "", xf: String = "", fill: String = "<a:solidFill><a:srgbClr val=\"FF0000\"/></a:solidFill>") = "<xdr:sp><xdr:spPr>$xf<a:prstGeom prst=\"$geom\"/>$fill</xdr:spPr>${if (body.isEmpty()) "" else "<xdr:txBody><a:bodyPr anchor=\"ctr\"/><a:p><a:pPr algn=\"ctr\"/><a:r><a:rPr sz=\"1200\" b=\"1\"/><a:t>$body</a:t></a:r></a:p></xdr:txBody>"}</xdr:sp>"

    @Test fun bentukDanTulisannya() {
        for (g in listOf("rect", "roundRect", "ellipse", "star5", "wedgeRoundRectCallout", "cloud", "can", "leftBrace", "bentConnector3", "bentukYangBelumAda")) finite(shape(sp(g, "Halo"))!!)
        val s = shape(sp("rect", "Harga belum termasuk ongkos kirim ke luar pulau"))!!; val t = s.ops.filterIsInstance<Scene.Text>(); assertTrue("terbungkus", t.size >= 2); assertTrue(t.all { it.bold && it.size == 16.0 })
        assertTrue(shape("<xdr:graphicFrame/>") == null)
    }

    @Test fun gambarDipotongDiputarDanKelompok() {
        val p = shape("<xdr:pic><xdr:blipFill><a:blip r:embed=\"rId1\"/><a:srcRect l=\"10000\" b=\"25000\"/></xdr:blipFill><xdr:spPr><a:xfrm rot=\"5400000\"/><a:prstGeom prst=\"ellipse\"/></xdr:spPr></xdr:pic>")!!
        val pic = p.ops.filterIsInstance<Scene.Picture>().single(); assertEquals("xl/media/foto.png", pic.media); assertEquals(listOf(0.1, 0.0, 0.0, 0.25), pic.cut!!.toList()); assertNotNull(pic.mask)
        assertEquals("kotak jangkar bentuk yang diputar 90° menyimpan ukuran sesudah diputar", 100.0, pic.r - pic.l, 0.01); finite(p)
        val k = shape("<xdr:grpSp><xdr:grpSpPr><a:xfrm><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"200\" cy=\"100\"/></a:xfrm></xdr:grpSpPr>" + sp("rect", xf = "<a:xfrm><a:off x=\"100\" y=\"50\"/><a:ext cx=\"100\" cy=\"50\"/></a:xfrm>") + "</xdr:grpSp>", 400.0, 200.0)!!
        val q = k.ops.filterIsInstance<Scene.Area>().single().path; assertEquals(200.0, q.at(0), 0.01); assertEquals(100.0, q.at(1), 0.01)
    }

    // ---------- cetak ----------

    @Test fun gambarDisusunDiBawahTabel() {
        val m = SheetLayout.Measure { t, _ -> t.length * 5f }; fun fig(w: Float, h: Float) = SheetLayout.Figure(w, h, "", Scene(w.toDouble(), h.toDouble()))
        fun grid(n: Int, f: List<SheetLayout.Figure>) = SheetLayout.Grid("L", (0 until n).map { r -> listOf(SheetLayout.Cell("baris $r")) }).also { it.figures = f }
        val a = SheetLayout.plan(listOf(grid(5, listOf(fig(200f, 150f), fig(200f, 100f), fig(300f, 150f)))), m); assertEquals(1, a.pages.size)
        val s = a.pages[0].figures; assertEquals(3, s.size); assertEquals("dua yang muat sebaris", s[0].y, s[1].y, 0.01f); assertTrue(s[2].y > s[0].y + 150f); assertTrue(s[0].y > SheetLayout.TITLE_H + 5 * a.rowH[0][0]); assertTrue(s.all { it.x + it.w <= 523f })
        val b = SheetLayout.plan(listOf(grid(40, listOf(fig(2000f, 900f)))), m); assertEquals("tidak muat di sisa halaman", 2, b.pages.size); assertTrue(b.pages[1].figures.single().let { it.w <= 523.1f && it.h < 750f && Math.abs(it.w / it.h - 2000f / 900f) < 0.01f }); assertTrue(b.pages[0].figures.isEmpty())
        val z = SheetLayout.plan(listOf(grid(0, listOf(fig(100f, 100f)))), m); assertEquals(1, z.pages.size); assertTrue(z.pages[0].title && z.pages[0].figures.size == 1)
    }
}
