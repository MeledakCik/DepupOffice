package cloud.depup.office

import kotlin.math.abs

/** Huruf pada sebuah bagian grafik (turunan dari bagian di atasnya). Ukuran dalam piksel. */
internal class ChartFont(val size: Double, val argb: Int, val bold: Boolean, val italic: Boolean, val face: String) {
    companion object {
        /** [pr] = `defRPr` / `rPr`. */
        fun of(pr: XmlEl?, up: ChartFont, th: IntArray): ChartFont = if (pr == null) up else ChartFont(
            pr["sz"]?.toDoubleOrNull()?.let { it / 75.0 } ?: up.size, Dml.ink(pr, th)?.takeUnless { it.none }?.argb ?: up.argb,
            if (pr["b"] == null) up.bold else pr.on("b"), if (pr["i"] == null) up.italic else pr.on("i"), pr.child("latin")?.get("typeface")?.takeUnless { it.startsWith("+") } ?: up.face)
        fun body(tx: XmlEl?) = tx?.child("p")?.child("pPr")?.child("defRPr")
    }
}

internal class ChartTitle(val text: String?, val f: String?, val font: ChartFont, val over: Boolean, val at: DoubleArray?, val turn: Double?)
/** Label data: apa yang ditulis di tiap titik. */
internal class ChartLabels(val value: Boolean, val percent: Boolean, val cat: Boolean, val name: Boolean, val pos: String, val fmt: String?, val sep: String, val font: ChartFont) { val any get() = value || percent || cat || name }
internal class ChartMark(val kind: String, val size: Double, val fill: Ink?, val line: Pen?)

/** Rujukan data grafik: rumus asal ([f]) + nilai yang tersimpan di berkas. */
internal class ChartRef(val f: String?, val num: Boolean, val cache: List<Any?>, val fmt: String?, val levels: List<List<String?>> = emptyList())

internal class ChartSeries2(
    val index: Int, val order: Int, val name: ChartRef?, val cat: ChartRef?, val v: ChartRef?, val x: ChartRef?, val size: ChartRef?,
    val fill: Ink?, val line: Pen?, val mark: ChartMark?, val points: Map<Int, Pair<Ink?, Pen?>>, val burst: Map<Int, Double>, val labels: ChartLabels?, val smooth: Boolean,
    val trend: List<Pair<String, Pen>>, val invert: Boolean
)

/** Satu kelompok seri sejenis (grafik gabungan punya beberapa). */
internal class ChartGroup(
    val type: Int, val flat: Boolean, val stack: Int, val gap: Double, val overlap: Double, val vary: Boolean, val series: List<ChartSeries2>, val axes: List<String>,
    val hole: Double, val from: Double, val marks: Boolean, val radarFill: Boolean, val hiLow: Pen?, val upBar: Pair<Ink, Pen?>?, val downBar: Pair<Ink, Pen?>?, val bubble: Double
)

internal data class ChartAxis(
    val id: String, val kind: Int, val pos: Char, val min: Double?, val max: Double?, val major: Double?, val log: Double?, val reverse: Boolean, val gone: Boolean, val fmt: String?, val linked: Boolean,
    val labels: String, val grid: Pen?, val minor: Pen?, val line: Pen?, val font: ChartFont, val turn: Double?, val title: ChartTitle?, val cross: String?, val crosses: String, val crossAt: Double?,
    val between: Boolean, val skip: Int, val tick: String, val unit: Double, val unitName: String?
)

internal class ChartLegend(val pos: String, val over: Boolean, val at: DoubleArray?, val font: ChartFont, val hide: Set<Int>)

/** Grafik Excel (`xl/charts/chartN.xml`) yang sudah diuraikan; datanya terpisah ([ChartData]) supaya mengikuti sel yang diedit. */
internal class ChartSpec(
    val groups: List<ChartGroup>, val axes: Map<String, ChartAxis>, val title: ChartTitle?, val autoTitle: Boolean, val legend: ChartLegend?,
    val fill: Ink?, val line: Pen?, val rounded: Boolean, val plotFill: Ink?, val plotLine: Pen?, val plotAt: DoubleArray?, val plotInner: Boolean,
    val font: ChartFont, val visOnly: Boolean, val blanks: String, val th: IntArray, val solid: Boolean
) {
    val series: List<ChartSeries2> = groups.flatMap { it.series }
    /** Semua rujukan sel (untuk menyorot sumbernya): jenis → rumus. */
    val refs: List<Pair<Int, String>> get() = series.flatMap { s -> listOfNotNull(s.v?.f?.let { VALUES to it }, (s.cat ?: s.x)?.f?.let { CATS to it }, s.name?.f?.let { NAMES to it }, s.size?.f?.let { VALUES to it }) }.distinct()

    val kindName: String get() {
        val g = groups.firstOrNull() ?: return "Grafik"
        if (groups.map { it.type to it.flat }.distinct().size > 1) return "Grafik gabungan"
        return "Grafik " + when (g.type) {
            BAR -> if (g.flat) "batang" else "kolom"; LINE -> if (g.hiLow != null || g.upBar != null) "saham" else "garis"; PIE -> if (g.hole > 0) "donat" else "lingkaran"
            AREA -> "area"; SCATTER -> "sebar"; BUBBLE -> "gelembung"; RADAR -> "radar"; else -> "permukaan"
        }
    }

    companion object {
        const val BAR = 0; const val LINE = 1; const val PIE = 2; const val AREA = 3; const val SCATTER = 4; const val BUBBLE = 5; const val RADAR = 6
        const val PLAIN = 0; const val STACK = 1; const val PERCENT = 2
        const val CAT = 0; const val VAL = 1; const val DATE = 2
        const val VALUES = 0; const val CATS = 1; const val NAMES = 2

        /** null = bukan grafik yang bisa digambar di sini (mis. waterfall/treemap yang formatnya lain sama sekali). */
        fun read(root: XmlEl, th: IntArray): ChartSpec? {
            if (root.local != "chartSpace") return null
            val ch = root.child("chart") ?: return null; val plot = ch.child("plotArea") ?: return null
            val base = ChartFont.of(ChartFont.body(root.child("txPr")), ChartFont(10 / 0.75, 0xFF000000.toInt() or th[1], false, false, "Calibri"), th)
            val groups = ArrayList<ChartGroup>(); var solid = false
            for (g in plot.els) {
                val n = g.local.removeSuffix("Chart"); if (n == g.local) continue
                solid = solid || n.endsWith("3D")
                val type = when (n) { "bar", "bar3D" -> BAR; "line", "line3D", "stock" -> LINE; "pie", "pie3D", "doughnut", "ofPie" -> PIE; "area", "area3D" -> AREA; "scatter" -> SCATTER; "bubble" -> BUBBLE; "radar" -> RADAR; else -> return null }
                groups.add(group(g, n, type, base, th))
            }
            if (groups.none { it.series.isNotEmpty() }) return null
            val axes = plot.els.filter { it.local == "catAx" || it.local == "valAx" || it.local == "dateAx" || it.local == "serAx" }.map { axis(it, base, th) }.associateBy { it.id }.let { sides(it, groups) }
            val lg = ch.child("legend")
            val legend = lg?.let { l -> ChartLegend(l.child("legendPos")?.get("val") ?: "r", l.child("overlay")?.on("val") == true, place(l), ChartFont.of(ChartFont.body(l.child("txPr")), base, th),
                l.els.filter { it.local == "legendEntry" && it.child("delete")?.on("val") == true }.mapNotNullTo(HashSet()) { it.child("idx")?.int("val") }) }
            val sp = root.child("spPr"); val pp = plot.child("spPr"); val lay = place(plot)
            val mod = plot.child("layout")?.child("manualLayout")
            return ChartSpec(groups, axes, ch.child("title")?.let { title(it, base, th, 1.8, true) }, ch.child("autoTitleDeleted")?.on("val") != true, legend,
                Dml.ink(sp, th), Dml.pen(sp?.child("ln"), th), root.child("roundedCorners")?.let { it["val"] == null || it.on("val") } == true, Dml.ink(pp, th), Dml.pen(pp?.child("ln"), th), lay,
                mod?.child("layoutTarget")?.get("val") == "inner", base, ch.child("plotVisOnly")?.let { it["val"] != "0" && it["val"] != "false" } != false, ch.child("dispBlanksAs")?.get("val") ?: "zero", th, solid)
        }

        /**
         * Sisi tiap sumbu ditentukan titik silangnya, bukan `axPos` — sama seperti Excel. Pembuat berkas lain (openpyxl)
         * menulis `axPos="l"` untuk semua sumbu; dulu judul kedua sumbunya saling menimpa di kiri.
         */
        private fun sides(axes: Map<String, ChartAxis>, groups: List<ChartGroup>): Map<String, ChartAxis> {
            val out = LinkedHashMap(axes)
            for (g in groups) {
                if (g.type == PIE || g.type == RADAR) continue
                val ax = g.axes.mapNotNull { axes[it] }; val v = (if (g.type == SCATTER || g.type == BUBBLE) ax.lastOrNull { it.kind == VAL } else ax.firstOrNull { it.kind == VAL }) ?: continue; val c = ax.firstOrNull { it !== v } ?: continue
                val far = (v.crosses == "max") != c.reverse; val top = (c.crosses == "max") != v.reverse
                out[v.id] = v.copy(pos = if (g.flat) (if (far) 't' else 'b') else if (far) 'r' else 'l'); out[c.id] = c.copy(pos = if (g.flat) (if (top) 'r' else 'l') else if (top) 't' else 'b')
            }
            return out
        }

        /** Letak buatan pengguna: x, y, lebar, tinggi sebagai pecahan bidang grafik (NaN = tidak disebut). */
        private fun place(e: XmlEl): DoubleArray? {
            val m = e.child("layout")?.child("manualLayout") ?: return null
            fun d(n: String) = m.child(n)?.get("val")?.toDoubleOrNull() ?: Double.NaN
            // tanpa mode "edge" angkanya = geseran dari letak otomatis; hanya letak pasti yang dipakai
            if (m.child("xMode")?.get("val") != "edge" || m.child("yMode")?.get("val") != "edge") return null
            var w = d("w"); var h = d("h"); val x = d("x"); val y = d("y")
            if (m.child("wMode")?.get("val") == "edge") w -= x; if (m.child("hMode")?.get("val") == "edge") h -= y
            return doubleArrayOf(x, y, w, h)
        }

        private fun title(t: XmlEl, up: ChartFont, th: IntArray, grow: Double, bold: Boolean): ChartTitle {
            val rich = t.child("tx")?.child("rich"); val ref = t.child("tx")?.child("strRef")
            val def = ChartFont(up.size * grow, up.argb, bold, up.italic, up.face)
            val first = rich?.child("p")
            var font = ChartFont.of(ChartFont.body(t.child("txPr") ?: rich), def, th)
            font = ChartFont.of(first?.all("rPr")?.firstOrNull(), font, th)
            val turn = (rich ?: t.child("txPr"))?.child("bodyPr")?.int("rot")?.takeIf { abs(it) <= 5400000 }?.let { it / 60000.0 }
            val text = rich?.els?.filter { it.local == "p" }?.joinToString("\n") { p -> p.els.joinToString("") { r -> if (r.local == "br") "\n" else if (r.local == "r" || r.local == "fld") r.child("t")?.text.orEmpty() else "" } }?.trim()?.ifEmpty { null }
                ?: ref?.all("v")?.joinToString(" ") { it.text }
            return ChartTitle(text, ref?.child("f")?.text, font, t.child("overlay")?.on("val") == true, place(t), turn)
        }

        private fun ref(e: XmlEl?): ChartRef? {
            val r = e?.els?.firstOrNull { it.local in setOf("numRef", "strRef", "numLit", "strLit", "multiLvlStrRef") } ?: return e?.child("v")?.let { ChartRef(null, false, listOf(it.text), null) }
            val f = r.child("f")?.text?.trim()?.ifEmpty { null }
            if (r.local == "multiLvlStrRef") {
                val c = r.child("multiLvlStrCache"); val n = c?.child("ptCount")?.int("val")?.coerceIn(0, MAX) ?: 0
                val lv = c?.els?.filter { it.local == "lvl" }?.map { l -> arrayOfNulls<String>(n).also { a -> for (p in l.els) if (p.local == "pt") p.int("idx")?.takeIf { it in 0 until n }?.let { a[it] = p.child("v")?.text } }.toList() }.orEmpty()
                return ChartRef(f, false, lv.firstOrNull() ?: emptyList(), null, lv)
            }
            val c = if (r.local.endsWith("Lit")) r else r.els.firstOrNull { it.local.endsWith("Cache") }
            val num = r.local.startsWith("num"); val pts = c?.els?.filter { it.local == "pt" }.orEmpty()
            val n = (c?.child("ptCount")?.int("val") ?: ((pts.maxOfOrNull { it.int("idx") ?: -1 } ?: -1) + 1)).coerceIn(0, MAX)
            val out = arrayOfNulls<Any>(n)
            for (p in pts) { val i = p.int("idx") ?: continue; if (i in 0 until n) p.child("v")?.text?.let { v -> out[i] = if (num) v.trim().toDoubleOrNull() else v } }
            return ChartRef(f, num, out.toList(), c?.child("formatCode")?.text)
        }
        private const val MAX = 20_000

        private fun labels(d: XmlEl?, up: ChartFont, th: IntArray): ChartLabels? {
            if (d == null || d.child("delete")?.on("val") == true) return null
            fun on(n: String) = d.child(n)?.let { it["val"] == null || it.on("val") } == true
            val nf = d.child("numFmt")
            return ChartLabels(on("showVal"), on("showPercent"), on("showCatName"), on("showSerName"), d.child("dLblPos")?.get("val").orEmpty(), nf?.takeUnless { it.on("sourceLinked") }?.get("formatCode"), d.child("separator")?.text ?: ", ",
                ChartFont.of(ChartFont.body(d.child("txPr")), up, th)).takeIf { it.any }
        }

        private fun mark(m: XmlEl?, th: IntArray): ChartMark? {
            val sp = m?.child("spPr") ?: if (m == null) return null else null
            return ChartMark(m.child("symbol")?.get("val") ?: "auto", (m.child("size")?.int("val") ?: 5) / 0.75, Dml.ink(sp, th), Dml.pen(sp?.child("ln"), th))
        }

        private fun group(g: XmlEl, name: String, type: Int, base: ChartFont, th: IntArray): ChartGroup {
            val stack = when (g.child("grouping")?.get("val")) { "stacked" -> STACK; "percentStacked" -> PERCENT; else -> PLAIN }
            val own = labels(g.child("dLbls"), base, th)
            fun wrap(e: XmlEl?): Pair<Ink, Pen?>? = e?.child("spPr").let { sp -> if (e == null) null else (Dml.ink(sp, th) ?: Ink.of(if (e.local == "downBars") 0x404040 else 0xFFFFFF)) to (Dml.pen(sp?.child("ln"), th) ?: Pen(0xFF404040.toInt(), 1.0)) }
            val ud = g.child("upDownBars")
            val list = g.els.filter { it.local == "ser" }.map { s ->
                val sp = s.child("spPr"); val d = s.child("dLbls")
                val pts = s.els.filter { it.local == "dPt" }
                ChartSeries2(
                    s.child("idx")?.int("val") ?: 0, s.child("order")?.int("val") ?: 0, ref(s.child("tx")), ref(s.child("cat")), ref(s.child("val") ?: s.child("yVal")), ref(s.child("xVal")), ref(s.child("bubbleSize")),
                    Dml.ink(sp, th), Dml.pen(sp?.child("ln"), th, wide = if (type == LINE || type == SCATTER || type == RADAR) 3.0 else 0.75), mark(s.child("marker"), th),
                    pts.mapNotNull { p -> p.child("idx")?.int("val")?.let { i -> i to (Dml.ink(p.child("spPr"), th) to Dml.pen(p.child("spPr")?.child("ln"), th)) } }.toMap(),
                    pts.mapNotNull { p -> p.child("explosion")?.int("val")?.let { e -> p.child("idx")?.int("val")?.let { it to e / 100.0 } } }.toMap() + (s.child("explosion")?.int("val")?.let { mapOf(-1 to it / 100.0) } ?: emptyMap()),
                    if (d != null) labels(d, own?.font ?: base, th) else own, s.child("smooth")?.let { it["val"] == null || it.on("val") } == true,
                    s.els.filter { it.local == "trendline" }.map { t -> (t.child("trendlineType")?.get("val") ?: "linear") + ":" + (t.child(if (t.child("trendlineType")?.get("val") == "movingAvg") "period" else "order")?.get("val") ?: "2") to (Dml.pen(t.child("spPr")?.child("ln"), th) ?: Pen(0xFF000000.toInt(), 1.0)) },
                    s.child("invertIfNegative")?.on("val") == true)
            }.sortedBy { it.order }
            val style = g.child("scatterStyle")?.get("val")
            return ChartGroup(type, g.child("barDir")?.get("val") == "bar", stack, (g.child("gapWidth")?.int("val") ?: 150) / 100.0, (g.child("overlap")?.int("val") ?: if (stack != PLAIN && name == "bar") 100 else 0) / 100.0,
                g.child("varyColors")?.let { it["val"] == null || it.on("val") } ?: (type == PIE), list, g.els.filter { it.local == "axId" }.mapNotNull { it["val"] },
                if (name == "doughnut") (g.child("holeSize")?.int("val") ?: 50) / 100.0 else 0.0, (g.child("firstSliceAng")?.int("val") ?: 0).toDouble(),
                when (type) { LINE -> g.child("marker")?.let { it["val"] == null || it.on("val") } == true; SCATTER -> style != "line" && style != "smooth"; RADAR -> g.child("radarStyle")?.get("val") == "marker"; else -> false },
                g.child("radarStyle")?.get("val") == "filled", g.child("hiLowLines")?.let { Dml.pen(it.child("spPr")?.child("ln"), th) ?: Pen(0xFF404040.toInt(), 1.0) }, wrap(ud?.child("upBars")), wrap(ud?.child("downBars")), (g.child("bubbleScale")?.int("val") ?: 100) / 100.0)
        }

        private fun axis(a: XmlEl, up: ChartFont, th: IntArray): ChartAxis {
            val sc = a.child("scaling"); fun v(e: XmlEl?, n: String) = e?.child(n)?.get("val")
            val sp = a.child("spPr"); val nf = a.child("numFmt"); val soft = 0xFF868686.toInt()
            val du = a.child("dispUnits"); val built = v(du, "builtInUnit")
            val unit = du?.child("custUnit")?.get("val")?.toDoubleOrNull() ?: when (built) { "hundreds" -> 1e2; "thousands" -> 1e3; "tenThousands" -> 1e4; "hundredThousands" -> 1e5; "millions" -> 1e6; "tenMillions" -> 1e7; "hundredMillions" -> 1e8; "billions" -> 1e9; "trillions" -> 1e12; else -> 1.0 }
            val name = du?.child("dispUnitsLbl")?.let { l -> l.all("t").joinToString("") { it.text }.ifEmpty { when (built) { "hundreds" -> "Ratusan"; "thousands" -> "Ribuan"; "tenThousands" -> "Puluh ribuan"; "hundredThousands" -> "Ratus ribuan"; "millions" -> "Jutaan"; "tenMillions" -> "Puluh jutaan"; "hundredMillions" -> "Ratus jutaan"; "billions" -> "Miliaran"; "trillions" -> "Triliunan"; else -> null } } }
            fun grid(n: String) = a.child(n)?.let { g -> Dml.pen(g.child("spPr")?.child("ln"), th) ?: Pen(soft, 1.0) }
            return ChartAxis(v(a, "axId") ?: "", if (a.local == "valAx") VAL else if (a.local == "dateAx") DATE else CAT, (v(a, "axPos") ?: "l")[0], v(sc, "min")?.toDoubleOrNull(), v(sc, "max")?.toDoubleOrNull(), v(a, "majorUnit")?.toDoubleOrNull()?.takeIf { it > 0 },
                v(sc, "logBase")?.toDoubleOrNull()?.takeIf { it > 1 }, v(sc, "orientation") == "maxMin", a.child("delete")?.let { it["val"] == null || it.on("val") } == true, nf?.get("formatCode"), nf?.on("sourceLinked") ?: true,
                v(a, "tickLblPos") ?: "nextTo", grid("majorGridlines"), grid("minorGridlines"), Dml.pen(sp?.child("ln"), th) ?: Pen(soft, 1.0), ChartFont.of(ChartFont.body(a.child("txPr")), up, th),
                a.child("txPr")?.child("bodyPr")?.int("rot")?.takeIf { abs(it) <= 5400000 }?.let { it / 60000.0 }, a.child("title")?.let { title(it, up, th, 1.0, true) }, v(a, "crossAx"), v(a, "crosses") ?: "autoZero", v(a, "crossesAt")?.toDoubleOrNull(),
                v(a, "crossBetween") != "midCat", v(a, "tickLblSkip")?.toIntOrNull() ?: 0, v(a, "majorTickMark") ?: "cross", unit, name)
        }

        /** Warna seri bila berkas tidak menyebutkannya (urutan aksen tema, lalu variasinya). */
        fun auto(i: Int, th: IntArray): Int {
            val c = th[4 + i % 6]; val k = i / 6 % 5
            return (0xFF shl 24) or when (k) { 0 -> c; 1 -> OxUtil.lum(c, 0.6f, 0f); 2 -> OxUtil.lum(c, 0.8f, 0.2f); 3 -> OxUtil.lum(c, 0.8f, 0f); else -> OxUtil.lum(c, 0.6f, 0.4f) }
        }
    }
}

/** Nilai yang sedang digambar. Kosong = NaN. */
internal class ChartData(val names: List<String>, val cats: List<String>, val levels: List<List<String?>>, val catNum: DoubleArray?, val v: List<DoubleArray>, val x: List<DoubleArray?>, val size: List<DoubleArray?>, val fmt: List<Fmt?>, val title: String?, val axisTitle: Map<String, String?>) {
    /** Format angka sel sumbernya. */
    class Fmt(val key: String, val show: (Double) -> String)
    val points = v.maxOfOrNull { it.size } ?: 0

    /** Bisa bergerak halus dari [o] ke data ini (bentuknya sama). */
    fun near(o: ChartData) = v.size == o.v.size && v.indices.all { v[it].size == o.v[it].size } && x.indices.all { x[it]?.size == o.x[it]?.size } && points * v.size <= 600
    fun same(o: ChartData) = names == o.names && cats == o.cats && fmt.map { it?.key } == o.fmt.map { it?.key } && title == o.title && axisTitle == o.axisTitle && levels == o.levels && v.size == o.v.size && v.indices.all { v[it].contentEquals(o.v[it]) } &&
        x.indices.all { (x[it] ?: NONE).contentEquals(o.x.getOrNull(it) ?: NONE) } && size.indices.all { (size[it] ?: NONE).contentEquals(o.size.getOrNull(it) ?: NONE) }

    /** Paling banyak [n] titik yang tersebar rata: untuk gambar kecil. */
    fun thin(n: Int): ChartData {
        if (points <= n) return this
        val at = IntArray(n) { (it * (points - 1L) / (n - 1)).toInt() }; fun cut(a: DoubleArray?) = a?.let { DoubleArray(n) { i -> it.getOrElse(at[i]) { Double.NaN } } }
        return ChartData(names, at.map { cats.getOrElse(it) { "" } }, emptyList(), cut(catNum), v.map { cut(it)!! }, x.map { cut(it) }, size.map { cut(it) }, fmt, title, axisTitle)
    }

    fun mix(o: ChartData, t: Double): ChartData {
        fun m(a: DoubleArray?, b: DoubleArray?): DoubleArray? = if (a == null || b == null || a.size != b.size) b else DoubleArray(b.size) { i -> val p = if (a[i].isNaN()) 0.0 else a[i]; if (b[i].isNaN()) Double.NaN else p + (b[i] - p) * t }
        return ChartData(names, cats, levels, catNum, v.indices.map { m(o.v[it], v[it])!! }, x.indices.map { m(o.x[it], x[it]) }, size.indices.map { m(o.size.getOrNull(it), size[it]) }, fmt, title, axisTitle)
    }

    /** Sumber nilai: isi rentang sebuah rumus, atau null bila tidak bisa dibaca dari buku kerja ini (pakai simpanan berkas). */
    fun interface Feed { fun read(f: String): Cells? }
    /** [v] = nilai per sel (Double, String, Boolean, galat, null); [text] = teks tampilannya; [rows]×[cols]. */
    class Cells(val v: List<Any?>, val text: (Int) -> String, val rows: Int, val cols: Int, val fmt: Fmt?)

    companion object {
        private val NONE = DoubleArray(0)

        fun of(spec: ChartSpec, feed: Feed): ChartData {
            val seen = HashMap<String, Cells?>()
            fun cells(r: ChartRef?): Cells? = r?.f?.let { f -> seen.getOrPut(f) { feed.read(f) } }
            fun nums(r: ChartRef?): DoubleArray? {
                if (r == null) return null
                val c = cells(r) ?: return DoubleArray(r.cache.size) { i -> when (val q = r.cache[i]) { is Double -> q; is String -> q.toDoubleOrNull() ?: Double.NaN; else -> Double.NaN } }
                // teks pada kolom nilai digambar sebagai nol, sel kosong & galat sebagai kosong — seperti Excel
                return DoubleArray(c.v.size) { i -> when (val q = c.v[i]) { is Double -> q; is Boolean -> if (q) 1.0 else 0.0; is String -> 0.0; else -> Double.NaN } }
            }
            fun text(r: ChartRef?): String? = if (r == null) null else cells(r)?.let { c -> c.v.indices.map { c.text(it) }.filter { it.isNotEmpty() }.joinToString(" ") } ?: r.cache.filterNotNull().joinToString(" ") { show(it, r.fmt) }
            val all = spec.series; val cr = all.firstOrNull { it.cat != null }?.cat
            val v = all.map { nums(it.v) ?: NONE }; val n = v.maxOfOrNull { it.size } ?: 0
            var levels: List<List<String?>> = emptyList(); var cats: List<String> = emptyList(); var catNum: DoubleArray? = null
            if (cr != null) {
                val c = cells(cr)
                if (c != null && c.rows > 1 && c.cols > 1) {
                    // kategori bertingkat: kolom paling kanan = tingkat terdalam
                    val along = if (cr.levels.isNotEmpty()) (cr.levels[0].size == c.rows) || c.rows >= c.cols else c.rows >= c.cols
                    val deep = if (along) c.cols else c.rows; val len = if (along) c.rows else c.cols
                    levels = (deep - 1 downTo 0).map { d -> (0 until len).map { i -> c.text(if (along) i * c.cols + d else d * c.cols + i).ifEmpty { null } } }
                    cats = levels[0].map { it.orEmpty() }
                } else {
                    cats = c?.v?.indices?.map { c.text(it) } ?: cr.cache.map { if (it == null) "" else show(it, cr.fmt) }
                    levels = if (c == null) cr.levels.takeIf { it.size > 1 } ?: emptyList() else emptyList()
                    val raw = c?.v ?: cr.cache
                    if (raw.isNotEmpty() && raw.all { it is Double || it == null } && raw.any { it is Double }) catNum = DoubleArray(raw.size) { (raw[it] as? Double) ?: Double.NaN }
                }
            }
            if (cats.size < n) cats = cats + (cats.size until n).map { if (cr == null) "${it + 1}" else "" }
            return ChartData(
                all.mapIndexed { i, s -> text(s.name)?.ifBlank { null } ?: "Series${i + 1}" }, cats, levels, catNum, v, all.map { nums(it.x) }, all.map { nums(it.size) },
                all.map { s -> val c = cells(s.v); if (c != null) c.fmt else s.v?.fmt?.let { code(it) } }, title(spec, spec.title, feed), spec.axes.mapValues { (_, a) -> title(spec, a.title, feed) })
        }

        private fun title(spec: ChartSpec, t: ChartTitle?, feed: Feed): String? {
            if (t == null) return null
            t.f?.let { f -> feed.read(f)?.let { c -> return c.v.indices.map { c.text(it) }.filter { it.isNotEmpty() }.joinToString(" ") } }
            return t.text
        }

        fun code(f: String): Fmt? = if (f.isEmpty() || f.equals("General", true)) null else Fmt(f) { v -> show(v, f) }
        fun show(v: Any, code: String?): String = when (v) {
            is Double -> if (code.isNullOrEmpty() || code.equals("General", true)) NumFmt.general(v) else try { NumFmt.format(v, code, false).first } catch (_: Exception) { NumFmt.general(v) }
            else -> v.toString()
        }
    }
}
