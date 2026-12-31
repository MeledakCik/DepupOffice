package cloud.depup.office

import kotlin.math.max
import kotlin.math.min

/** Jenis grafik yang bisa dibuat di editor. */
internal enum class ChartKind(val family: String, val label: String) {
    COLUMN("Kolom", "Kolom"), COLUMN_STACK("Kolom", "Kolom bertumpuk"), COLUMN_FULL("Kolom", "Kolom 100%"),
    BAR("Batang", "Batang"), BAR_STACK("Batang", "Batang bertumpuk"), BAR_FULL("Batang", "Batang 100%"),
    LINE("Garis", "Garis"), LINE_MARK("Garis", "Garis bertitik"), LINE_STACK("Garis", "Garis bertumpuk"),
    AREA("Area", "Area"), AREA_STACK("Area", "Area bertumpuk"), AREA_FULL("Area", "Area 100%"),
    PIE("Lingkaran", "Lingkaran"), DONUT("Lingkaran", "Donat"),
    COMBO("Gabungan", "Kolom dan garis"), COMBO_TWO("Gabungan", "Dua sumbu"),
    SCATTER("Sebar", "Titik"), SCATTER_LINE("Sebar", "Titik dan garis"), SCATTER_CURVE("Sebar", "Titik dan lengkung"), BUBBLE("Sebar", "Gelembung"),
    RADAR("Radar", "Radar"), RADAR_MARK("Radar", "Radar bertitik"), RADAR_FILL("Radar", "Radar terisi");

    /** Kedua sumbunya angka. */
    val xy get() = family == "Sebar"
    val round get() = family == "Lingkaran"
    val radar get() = family == "Radar"
    val flat get() = family == "Batang"
    val combo get() = family == "Gabungan"
}

/** Bentuk satu kelompok seri di XML grafik: [el] = unsurnya, [group] = pengelompokannya, [mode] = ragam garis, sebar, atau radar. */
internal data class ChartPart(val el: String, val flat: Boolean = false, val group: String = "", val mode: String = "", val second: Boolean = false) {
    val round get() = el == "pieChart" || el == "doughnutChart"
    val xy get() = el == "scatterChart" || el == "bubbleChart"
    val radar get() = el == "radarChart"
    val piled get() = group == "stacked" || group == "percentStacked"
    /** Cara mewarnai serinya; yang sama tidak perlu didandani ulang saat jenisnya diganti. */
    val skin get() = when (el) { "pieChart", "doughnutChart" -> SLICE; "lineChart" -> LINE; "scatterChart" -> DOTS; "bubbleChart" -> GLASS; "radarChart" -> if (mode == "filled") GLASS else LINE; else -> if (el == "areaChart" && !piled) GLASS else FILL }
    companion object {
        const val FILL = 0; const val LINE = 1; const val DOTS = 2; const val SLICE = 3
        /** Isi tembus pandang: bidangnya saling menutupi. */
        const val GLASS = 4

        /** Bentuk seri ke-[i] dari [n] pada grafik berjenis [k]. */
        fun of(k: ChartKind, i: Int, n: Int): ChartPart {
            fun bar(g: String) = ChartPart("barChart", k.flat, g)
            return when (k) {
                ChartKind.COLUMN, ChartKind.BAR -> bar("clustered"); ChartKind.COLUMN_STACK, ChartKind.BAR_STACK -> bar("stacked"); ChartKind.COLUMN_FULL, ChartKind.BAR_FULL -> bar("percentStacked")
                ChartKind.LINE -> ChartPart("lineChart", group = "standard"); ChartKind.LINE_MARK -> ChartPart("lineChart", group = "standard", mode = "mark"); ChartKind.LINE_STACK -> ChartPart("lineChart", group = "stacked")
                ChartKind.AREA -> ChartPart("areaChart", group = "standard"); ChartKind.AREA_STACK -> ChartPart("areaChart", group = "stacked"); ChartKind.AREA_FULL -> ChartPart("areaChart", group = "percentStacked")
                ChartKind.PIE -> ChartPart("pieChart"); ChartKind.DONUT -> ChartPart("doughnutChart")
                ChartKind.COMBO, ChartKind.COMBO_TWO -> if (i < n - 1 || n == 1) bar("clustered") else ChartPart("lineChart", group = "standard", mode = "mark", second = k == ChartKind.COMBO_TWO)
                ChartKind.SCATTER -> ChartPart("scatterChart", mode = "dots"); ChartKind.SCATTER_LINE -> ChartPart("scatterChart", mode = "line"); ChartKind.SCATTER_CURVE -> ChartPart("scatterChart", mode = "curve"); ChartKind.BUBBLE -> ChartPart("bubbleChart")
                ChartKind.RADAR -> ChartPart("radarChart", mode = "standard"); ChartKind.RADAR_MARK -> ChartPart("radarChart", mode = "marker"); ChartKind.RADAR_FILL -> ChartPart("radarChart", mode = "filled")
            }
        }
    }
}

/**
 * Penyunting XML grafik Excel ([root] = chartSpace). Tiap ubahan hanya menyentuh unsurnya sendiri dan memasangnya di urutan
 * yang diminta skema, jadi bagian lain dari berkas asalnya, termasuk yang tidak dikenal, tetap ada. Murni, tanpa Android.
 */
internal class ChartDoc(val root: XmlEl) {
    private val c = root.pfx
    private val strict = root.attrs.values.any { it.startsWith("http://purl.oclc.org/ooxml/drawingml/chart") }
    private val a: String by lazy {
        val main = if (strict) "http://purl.oclc.org/ooxml/drawingml/main" else MAIN
        (root.attrs.entries.firstOrNull { it.key.startsWith("xmlns:") && it.value == main }?.key?.substring(6) ?: run { var n = "a"; while ("xmlns:$n" in root.attrs) n += "a"; root.attrs["xmlns:$n"] = main; n }) + ":"
    }
    private val chart get() = root.child("chart")!!
    private val plot get() = chart.child("plotArea")!!

    /** Potongan XML berawalan "c:" dan "a:" → unsur dengan awalan yang dipakai berkas ini. */
    private fun make(x: String): XmlEl { fun fix(e: XmlEl) { if (e.name.startsWith("c:")) e.name = c + e.local else if (e.name.startsWith("a:")) e.name = a + e.local; for (k in e.els) fix(k) }; return XmlEl.parse(x).also { fix(it) } }
    private fun XmlEl.add(e: XmlEl) { val o = ORDER[local] ?: SERIES; val rank = o.indexOf(e.local); var at = 0; kids.forEachIndexed { i, k -> if (k is XmlEl && o.indexOf(k.local) in 0..rank) at = i + 1 }; kids.add(at, e) }
    private fun XmlEl.put(e: XmlEl) { val i = kids.indexOfFirst { it is XmlEl && it.local == e.local }; if (i >= 0) kids[i] = e else add(e) }
    private fun XmlEl.drop(vararg n: String) { kids.removeAll { it is XmlEl && it.local in n } }
    private fun XmlEl.flag(n: String, v: String?) { if (v == null) drop(n) else { val e = child(n); if (e != null) e["val"] = v else add(XmlEl(c + n).also { it["val"] = v }) } }
    private fun XmlEl.flag(n: String) = child(n)?.let { it["val"] == null || it.on("val") } == true
    private fun XmlEl.of(n: String) = child(n)?.get("val")

    // ================= SERI & JENIS =================

    private val groups: List<XmlEl> get() = plot.els.filter { it.local.endsWith("Chart") }
    private val axes: List<XmlEl> get() = plot.els.filter { it.local.endsWith("Ax") }
    private fun XmlEl.sers() = els.filter { it.local == "ser" }
    val series: List<XmlEl> get() = groups.flatMap { it.sers() }.sortedBy { it.child("order")?.int("val") ?: 0 }
    private fun home(s: XmlEl) = groups.first { s in it.kids }
    private fun axesOf(g: XmlEl): List<XmlEl> { val all = axes; return g.els.filter { it.local == "axId" }.mapNotNull { i -> all.firstOrNull { it.of("axId") == i["val"] } } }

    private fun partOf(g: XmlEl, main: List<XmlEl>): ChartPart {
        val el = g.local.replace("3DChart", "Chart").let { if (it == "ofPieChart") "pieChart" else it }; val second = axesOf(g).let { x -> x.isNotEmpty() && main.isNotEmpty() && x.none { it in main } }
        val group = g.of("grouping")?.let { if (it == "standard" && el == "barChart") "clustered" else it } ?: if (el == "barChart") "clustered" else if (el == "lineChart" || el == "areaChart") "standard" else ""
        val s = g.sers()
        val mode = when (el) {
            "lineChart" -> if (s.any { dotted(it, g.flag("marker")) }) "mark" else ""
            "scatterChart" -> if (s.any { it.flag("smooth") }) "curve" else if (s.isNotEmpty() && s.all { x -> x.child("spPr")?.child("ln")?.child("noFill") != null }) "dots" else "line"
            "radarChart" -> g.of("radarStyle").let { if (it == "filled") "filled" else if (s.any { x -> dotted(x, it == "marker") }) "marker" else "standard" }
            else -> ""
        }
        return ChartPart(el, el == "barChart" && g.of("barDir") == "bar", group, mode, second)
    }
    private fun dotted(s: XmlEl, usual: Boolean) = s.child("marker")?.of("symbol")?.let { it != "none" } ?: usual

    /** Susunannya bisa disunting seri demi seri (bukan grafik saham atau permukaan). */
    val plain: Boolean get() = groups.all { (it.local.replace("3DChart", "Chart").let { n -> if (n == "ofPieChart") "pieChart" else n }) in FIELDS }

    /** Bentuk tiap seri sekarang, urut seri. */
    fun parts(): List<ChartPart> { val g = groups; val main = g.firstOrNull { it.sers().isNotEmpty() }?.let { axesOf(it) }.orEmpty(); val by = g.associateWith { partOf(it, main) }; return series.map { s -> by[home(s)]!! } }

    /** null = susunan yang tidak ada di daftar jenis (saham, gabungan lain). */
    val kind: ChartKind? get() {
        if (groups.any { it.local == "stockChart" || it.local.startsWith("surface") }) return null
        val p = parts().distinct(); if (p.isEmpty()) return null
        if (p.size == 1) return ChartKind.entries.firstOrNull { !it.combo && ChartPart.of(it, 0, 1) == p[0] } ?: ChartKind.entries.firstOrNull { !it.combo && ChartPart.of(it, 0, 1).copy(mode = "", group = p[0].group) == p[0].copy(mode = "") && it != ChartKind.LINE_MARK }
        val bar = p.singleOrNull { it.el == "barChart" && !it.flat && it.group == "clustered" }; val line = p.singleOrNull { it.el == "lineChart" && it.group == "standard" }
        return if (p.size != 2 || bar == null || line == null) null else if (line.second != bar.second) ChartKind.COMBO_TWO else ChartKind.COMBO
    }

    /** Sumbu dan legenda yang sempat tidak dipakai (grafik lingkaran tidak bersumbu), supaya setelannya kembali bersama jenis asalnya. */
    class Spare { internal val axes = HashMap<String, List<XmlEl>>() }

    /**
     * Ganti jenis seluruh grafik; [l] = serinya bila susunannya ikut berganti (lingkaran hanya memakai satu, grafik sebar
     * memakai angka sebagai labelnya). Pada grafik gabungan, seri yang sudah berupa garis tetap garis.
     */
    fun shape(k: ChartKind, spare: Spare = Spare(), l: List<ChartLine>? = null, pool: Map<String, XmlEl> = emptyMap()) {
        val had = parts(); val n = had.size; if (n == 0) return; val was = kind; val key = legend != null; val one = autoTitle
        if (l != null) data(l, k, pool, spare) else {
            val keep = k.combo && had.any { it.el == "lineChart" } && had.any { it.el == "barChart" }; val line = ChartPart.of(k, n - 1, max(n, 2)); val bar = ChartPart.of(k, 0, max(n, 2))
            build(series, had, List(n) { i -> if (keep) (if (had[i].el == "lineChart") line else bar) else ChartPart.of(k, i, n) }, spare)
        }
        val m = series.size
        // legenda dan judul bawaan jenis lama menjadi bawaan jenis baru
        if (was != null && key == keyed(was, n)) { val want = keyed(k, m); if (want && legend == null) legend = "b" else if (!want) legend = null }
        if (m > 1 && one) title = null else if (m == 1 && n > 1 && title == null) title = ""
    }
    private fun keyed(k: ChartKind, n: Int) = k.round || n > 1

    /** Jenis dan sumbu satu seri pada grafik gabungan. */
    fun assign(i: Int, el: String, second: Boolean) {
        val had = parts(); if (i !in had.indices || !plain) return; val old = had[i]
        val like = had.filterIndexed { j, p -> j != i && p.el == el && p.second == second }.firstOrNull()
        val now = like ?: if (el == old.el) old.copy(second = second) else when (el) { "lineChart" -> ChartPart(el, group = "standard", mode = "mark", second = second); "areaChart" -> ChartPart(el, group = "standard", second = second); else -> ChartPart("barChart", group = "clustered", second = second) }
        build(series, had, had.toMutableList().also { it[i] = now }, Spare())
    }

    private fun build(all: List<XmlEl>, had: List<ChartPart?>, want: List<ChartPart>, spare: Spare) {
        // sumbu pertama tidak boleh kosong
        val plan = if (want.all { it.second }) want.map { it.copy(second = false) } else want
        val old = groups.toMutableList(); val lead = old.firstOrNull { it.sers().isNotEmpty() }; val main = lead?.let { axesOf(it) }.orEmpty(); val rest = old.map { axesOf(it) }.firstOrNull { x -> x.isNotEmpty() && x.none { it in main } }.orEmpty()
        val was = had.firstOrNull { it != null }; if (was != null && main.size > 1) spare.axes[family(was)] = main
        val taken = (axes + spare.axes.values.flatten()).mapNotNullTo(HashSet()) { it.of("axId") }
        plot.kids.removeAll { it is XmlEl && (it.local.endsWith("Chart") || it.local.endsWith("Ax")) }
        chart.drop("view3D", "floor", "sideWall", "backWall")
        val to = plan[0]; if (to.round || to.radar) plot.drop("dTable")
        val pair = if (to.round) null else pair(family(to), if (was != null && family(was) == family(to)) main else spare.axes[family(to)] ?: main, false, was?.flat == true, to.flat, was?.xy == true, taken)
        val extra = if (plan.any { it.second }) pair("cat", rest, true, false, false, false, taken) else null
        pair?.second?.let { v ->
            // grafik area mulai tepat di sumbunya, yang lain diberi jarak setengah label; pilihan pengguna sendiri dibiarkan
            fun usual(p: List<ChartPart?>) = if (p.all { it?.xy == true || it?.el == "areaChart" }) "midCat" else "between"
            if (to.xy || fresh(had) || v.of("crossBetween").let { it == null || it == usual(had) }) v.flag("crossBetween", usual(plan))
            val pct = plan.filter { !it.second }.all { it.group == "percentStacked" }
            v.child("numFmt")?.takeIf { it.on("sourceLinked") }?.let { f -> if (pct || f["formatCode"] == "0%") f["formatCode"] = if (pct) "0%" else "General" }
            // batas dan satuan untuk angka utuh tidak berarti di skala persen, dan sebaliknya
            if (pct != (had.any { it != null } && had.filterNotNull().filter { !it.second }.all { it.group == "percentStacked" })) { v.drop("majorUnit", "minorUnit", "dispUnits"); v.child("scaling")?.drop("min", "max", "logBase") }
        }
        var at = plot.kids.indexOfFirst { it is XmlEl && it.local == "layout" } + 1
        // yang memakai sumbu pertama ditulis lebih dulu: dari urutan inilah pembaca lain mengenali sumbu utamanya
        for (p in plan.distinct().sortedWith(compareBy({ it.second }, { FRONT.indexOf(it.el) }))) {
            val g = old.firstOrNull { it.local == p.el }?.also { old.remove(it) } ?: XmlEl(c + p.el)
            g.drop("ser", "axId"); head(g, p)
            for ((i, s) in all.withIndex()) if (plan[i] == p) { dress(s, had[i], p); s.flag("order", i.toString()); g.add(s) }
            (if (p.second) extra else pair)?.toList()?.forEach { x -> g.add(XmlEl(c + "axId").also { it["val"] = x.of("axId") }) }
            plot.kids.add(at++, g)
        }
        for (x in listOfNotNull(pair?.first, pair?.second, extra?.second, extra?.first)) plot.kids.add(at++, x)
    }

    private fun fresh(had: List<ChartPart?>) = had.all { it == null || it.round }
    private fun family(p: ChartPart) = if (p.round) "" else if (p.xy) "xy" else if (p.radar) "radar" else "cat"

    private fun head(g: XmlEl, p: ChartPart) {
        val had = g.of("grouping")
        if (p.el == "barChart") g.flag("barDir", if (p.flat) "bar" else "col")
        if (p.group.isNotEmpty()) g.flag("grouping", p.group)
        when (p.el) {
            "scatterChart" -> g.flag("scatterStyle", "lineMarker")
            "radarChart" -> g.flag("radarStyle", if (p.mode == "filled") "filled" else "marker")
            "barChart" -> { if (g.child("gapWidth") == null) g.flag("gapWidth", if (p.piled) "80" else if (p.flat) "90" else "100"); if (p.piled) g.flag("overlap", "100") else if (had != p.group || g.child("overlap") == null) g.flag("overlap", "-10"); if (!p.piled) g.drop("serLines") }
            "lineChart" -> { g.flag("marker", "1"); g.drop("hiLowLines", "upDownBars") }
            "doughnutChart" -> { if (g.child("holeSize") == null) g.flag("holeSize", "58"); if (g.child("firstSliceAng") == null) g.flag("firstSliceAng", "0") }
            "pieChart" -> if (g.child("firstSliceAng") == null) g.flag("firstSliceAng", "0")
            "bubbleChart" -> { if (g.child("bubbleScale") == null) g.flag("bubbleScale", "70"); g.flag("showNegBubbles", "0") }
        }
        if (g.child("varyColors") == null) g.flag("varyColors", if (p.round) "1" else "0")
        // label tingkat kelompok dipindah ke serinya ([labels]) supaya tiap jenis punya aturan letaknya sendiri
        g.drop("dLbls")
    }

    /** Seri [s] disesuaikan dengan bentuk [p]: unsur yang tidak berlaku dilepas, warnanya dipertahankan. */
    private fun dress(s: XmlEl, was: ChartPart?, p: ChartPart) {
        fun rename(x: String, y: String) { if (s.child(y) == null) s.child(x)?.let { e -> s.kids.remove(e); e.name = c + y; s.add(e) } }
        if (p.xy) { rename("cat", "xVal"); rename("val", "yVal") } else { rename("xVal", "cat"); rename("yVal", "val") }
        val tone = tone(s); s.kids.removeAll { it is XmlEl && it.local !in BASE && it.local !in FIELDS[p.el]!! }
        if (was == null || was.skin != p.skin) { s.drop("dPt", "explosion"); skin(s, p, tone) } else if (was.mode != p.mode) dots(s, p, tone)
        if (p.el == "barChart" && s.child("invertIfNegative") == null) s.flag("invertIfNegative", "0")
        if (p.el == "bubbleChart") { s.flag("invertIfNegative", "0"); s.flag("bubble3D", "0"); if (s.child("bubbleSize") == null) s.add(make("<c:bubbleSize>$ONE</c:bubbleSize>")) }
        if (p.piled) s.drop("trendline")
        s.child("dLbls")?.let { tidy(it, p, was) }
    }

    private fun skin(s: XmlEl, p: ChartPart, tone: XmlEl) {
        val x = tone.toString()
        s.put(make(when (p.skin) {
            ChartPart.LINE -> "<c:spPr><a:ln w=\"28575\" cap=\"rnd\"><a:solidFill>$x</a:solidFill><a:round/></a:ln></c:spPr>"
            ChartPart.DOTS -> if (p.mode == "dots") "<c:spPr><a:ln w=\"19050\" cap=\"rnd\"><a:noFill/></a:ln></c:spPr>" else "<c:spPr><a:ln w=\"19050\" cap=\"rnd\"><a:solidFill>$x</a:solidFill><a:round/></a:ln></c:spPr>"
            ChartPart.SLICE -> "<c:spPr><a:ln w=\"19050\"><a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill></a:ln></c:spPr>"
            ChartPart.GLASS -> "<c:spPr><a:solidFill>${make(x).also { t -> t.kids.add(make("<a:alpha val=\"70000\"/>")) }}</a:solidFill><a:ln><a:noFill/></a:ln></c:spPr>"
            else -> "<c:spPr><a:solidFill>$x</a:solidFill><a:ln><a:noFill/></a:ln></c:spPr>"
        }))
        dots(s, p, tone)
    }
    private fun dots(s: XmlEl, p: ChartPart, tone: XmlEl) {
        s.drop("marker", "smooth"); val x = tone.toString()
        if (p.skin != ChartPart.LINE && p.skin != ChartPart.DOTS) return
        if (p.skin == ChartPart.DOTS) s.child("spPr")?.put(make(if (p.mode == "dots") "<a:ln w=\"19050\" cap=\"rnd\"><a:noFill/></a:ln>" else "<a:ln w=\"19050\" cap=\"rnd\"><a:solidFill>$x</a:solidFill><a:round/></a:ln>"))
        s.put(make(if (p.skin == ChartPart.LINE && p.mode != "mark" && p.mode != "marker") "<c:marker><c:symbol val=\"none\"/></c:marker>"
            else "<c:marker><c:symbol val=\"circle\"/><c:size val=\"${if (p.mode == "dots") 7 else 5}\"/><c:spPr><a:solidFill>$x</a:solidFill><a:ln w=\"9525\"><a:solidFill>$x</a:solidFill></a:ln></c:spPr></c:marker>"))
        if (!p.radar) s.flag("smooth", if (p.mode == "curve") "1" else "0")
    }

    /** Warna utama seri sebagai unsur warna; yang tidak disebut = urutan aksen tema, seperti Excel. */
    private fun tone(s: XmlEl): XmlEl {
        val sp = s.child("spPr")
        fun of(f: XmlEl?) = f?.let { it.child("solidFill") ?: it.child("gradFill")?.child("gsLst")?.els?.lastOrNull() }?.els?.firstOrNull { it.local.endsWith("Clr") }
        val e = of(sp) ?: s.child("marker")?.child("spPr")?.let { of(it) } ?: of(sp?.child("ln"))?.takeIf { it["val"] != "bg1" }
        return (e?.let { XmlEl.parse(it.toString()) } ?: make(clr(auto(s.child("idx")?.int("val") ?: 0)))).also { it.kids.removeAll { k -> k is XmlEl && k.local == "alpha" } }
    }

    // ================= DATA =================

    /** Seri-serinya diganti [l]; yang rentang nilainya sama (juga di [pool]) memakai gayanya semula, selebihnya menurut urutan. */
    fun data(l: List<ChartLine>, k: ChartKind, pool: Map<String, XmlEl> = emptyMap(), spare: Spare = Spare()) {
        val now = series; val had = parts(); val left = now.indices.toMutableList(); val n = l.size
        fun key(s: XmlEl) = ((s.child("val") ?: s.child("yVal"))?.all("f")?.firstOrNull()?.text ?: "")
        val same = l.map { x -> left.firstOrNull { key(now[it]) == x.v }?.also { left.remove(it) } }
        val spares = pool.toMutableMap(); val got = l.mapIndexed { i, x -> same[i]?.let { now[it] to had[it] } ?: spares.remove(x.v)?.let { XmlEl.parse(it.toString()) to null } }
        val used = got.mapNotNullTo(HashSet()) { it?.first?.child("idx")?.int("val") }; for (i in left) used.add(now[i].child("idx")?.int("val") ?: 0)
        val all = ArrayList<XmlEl>(); val from = ArrayList<ChartPart?>()
        for ((i, x) in l.withIndex()) {
            val (s, p) = got[i] ?: left.removeFirstOrNull()?.let { now[it] to had[it] } ?: run { var id = i; while (!used.add(id)) id++; make("<c:ser><c:idx val=\"$id\"/><c:order val=\"$i\"/></c:ser>") to null }
            fill(s, x, k); all.add(s); from.add(p)
        }
        if (all.isEmpty()) return
        val lines = from.any { it?.el == "lineChart" }
        build(all, from, List(n) { i -> val p = ChartPart.of(k, i, n); if (k.combo && lines) (if (from[i]?.el == "lineChart") ChartPart.of(k, 1, 2) else ChartPart.of(k, 0, 2)) else p }, spare)
    }
    /** Gaya tiap seri menurut rujukan nilainya, untuk dipakai lagi ([data]) bila serinya kembali. */
    fun styles(): Map<String, XmlEl> = series.mapNotNull { s -> (s.child("val") ?: s.child("yVal"))?.all("f")?.firstOrNull()?.text?.let { it to XmlEl.parse(s.toString()) } }.toMap()
    private fun fill(s: XmlEl, x: ChartLine, k: ChartKind) {
        fun num(f: String) = "<c:numRef><c:f>${XmlEl.escText(f)}</c:f></c:numRef>"
        fun ref(r: ChartLine.Ref) = when (r.kind) { ChartLine.NUMBER -> num(r.f); ChartLine.LEVELS -> "<c:multiLvlStrRef><c:f>${XmlEl.escText(r.f)}</c:f></c:multiLvlStrRef>"; else -> "<c:strRef><c:f>${XmlEl.escText(r.f)}</c:f></c:strRef>" }
        s.drop("cat", "val", "xVal", "yVal", "bubbleSize")
        // nama yang diketik sendiri tidak ditimpa nama kolomnya
        if (x.name != null && s.child("tx")?.child("v") == null) s.put(make("<c:tx><c:strRef><c:f>${XmlEl.escText(x.name)}</c:f></c:strRef></c:tx>")) else if (x.name == null && s.child("tx")?.child("strRef") != null) s.drop("tx")
        val c0 = x.x ?: x.cat
        if (c0 != null) s.add(make(if (k.xy) "<c:xVal>${ref(c0)}</c:xVal>" else "<c:cat>${ref(c0)}</c:cat>"))
        s.add(make(if (k.xy) "<c:yVal>${num(x.v)}</c:yVal>" else "<c:val>${num(x.v)}</c:val>"))
        if (k == ChartKind.BUBBLE) s.add(make("<c:bubbleSize>${x.size?.let { num(it) } ?: ONE}</c:bubbleSize>"))
    }

    /** Data tiap seri; null = ada seri yang nilainya bukan rujukan sel. */
    fun lines(): List<ChartLine>? = series.mapIndexed { i, s ->
        fun f(n: String) = s.child(n)?.els?.firstOrNull { it.local in ChartBody.REFS }?.let { r -> r.child("f")?.text?.trim()?.ifEmpty { null }?.let { ChartLine.Ref(it, when (r.local) { "numRef" -> ChartLine.NUMBER; "strRef" -> ChartLine.TEXT; else -> ChartLine.LEVELS }) } }
        val x = f("xVal"); ChartLine(i, (f("val") ?: f("yVal") ?: return null).f, s.child("tx")?.child("strRef")?.child("f")?.text?.trim(), f("cat"), x, f("bubbleSize")?.f)
    }

    /** Nama seri [i]: yang diketik, atau null bila mengikuti sel. */
    fun name(i: Int): String? = series[i].child("tx")?.child("v")?.text
    fun name(i: Int, v: String?, ref: String?) { val s = series[i]; if (v != null) s.put(make("<c:tx><c:v>${XmlEl.escText(v)}</c:v></c:tx>")) else if (ref != null) s.put(make("<c:tx><c:strRef><c:f>${XmlEl.escText(ref)}</c:f></c:strRef></c:tx>")) else s.drop("tx") }
    /** Seri [i] dipindah ke urutan [to]. */
    fun move(i: Int, to: Int) { val l = series.toMutableList(); if (i !in l.indices || to !in l.indices) return; l.add(to, l.removeAt(i)); val by = groups.associateWith { it.sers() }; l.forEachIndexed { k, s -> s.flag("order", k.toString()) }; for ((g, m) in by) { g.drop("ser"); for (s in l) if (s in m) g.add(s) } }
    fun remove(i: Int) { val s = series.getOrNull(i)?.takeIf { plain } ?: return; val g = home(s); g.kids.remove(s); val left = series; if (left.isNotEmpty()) build(left, parts(), parts(), Spare()) }

    // ================= WARNA =================

    /** Warna seri [i], atau titik [point] di dalamnya. [t]: "accent1", "accent1/75000/0" (lumMod/lumOff), atau "#RRGGBB". */
    fun paint(i: Int, t: String, point: Int = -1) {
        val s = series.getOrNull(i) ?: return; val p = parts()[i]
        if (point < 0) { skin2(s, p, make(clr(t))); return }
        val d = s.els.firstOrNull { it.local == "dPt" && it.child("idx")?.int("val") == point } ?: make("<c:dPt><c:idx val=\"$point\"/></c:dPt>").also { e -> val next = s.kids.indexOfFirst { it is XmlEl && it.local == "dPt" && (it.child("idx")?.int("val") ?: 0) > point }; if (next >= 0) s.kids.add(next, e) else s.add(e) }
        if (d.child("bubble3D") == null) d.add(make("<c:bubble3D val=\"0\"/>"))
        val line = if (p.round) "<a:ln w=\"19050\"><a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill></a:ln>" else "<a:ln><a:noFill/></a:ln>"
        d.put(make("<c:spPr><a:solidFill>${clr(t)}</a:solidFill>$line</c:spPr>"))
    }
    /** Hanya warnanya yang berganti: tebal garis, putus-putus, dan gradasinya tetap. */
    private fun skin2(s: XmlEl, p: ChartPart, tone: XmlEl) {
        fun swap(f: XmlEl?) { if (f == null) return; f.kids.removeAll { it is XmlEl && it.local.endsWith("Clr") }; f.kids.add(XmlEl.parse(tone.toString())) }
        val sp = s.child("spPr"); val lined = p.skin == ChartPart.LINE || p.skin == ChartPart.DOTS
        val f = (if (lined) sp?.child("ln") else sp); val solid = f?.child("solidFill")
        if (!lined && sp?.child("gradFill") != null) shade(s, tone) else if (p.skin == ChartPart.GLASS) skin(s, p, tone) else if (solid != null) swap(solid) else if (!(p.skin == ChartPart.DOTS && f?.child("noFill") != null)) skin(s, p, tone)
        s.child("marker")?.child("spPr")?.let { m -> swap(m.child("solidFill")); swap(m.child("ln")?.child("solidFill")) } ?: if (p.skin == ChartPart.DOTS) dots(s, p, tone) else Unit
        s.drop("dPt"); for (t in s.els) if (t.local == "trendline") swap(t.child("spPr")?.child("ln")?.child("solidFill"))
    }
    private fun shade(s: XmlEl, tone: XmlEl) {
        val lite = XmlEl.parse(tone.toString()).also { it.kids.add(make("<a:lumMod val=\"60000\"/>")); it.kids.add(make("<a:lumOff val=\"40000\"/>")) }
        (s.child("spPr") ?: make("<c:spPr/>").also { s.add(it) }).let { sp -> sp.drop("solidFill", "noFill", "pattFill"); sp.put(make("<a:gradFill rotWithShape=\"1\"><a:gsLst><a:gs pos=\"0\">$lite</a:gs><a:gs pos=\"100000\">$tone</a:gs></a:gsLst><a:lin ang=\"5400000\" scaled=\"0\"/></a:gradFill>")) }
    }

    /** Warnai semuanya dengan [l]; [points] = banyaknya titik (untuk grafik lingkaran dan batang yang warnanya berbeda-beda). */
    fun palette(l: List<String>, points: Int) {
        val p = parts(); val vary = varied
        series.forEachIndexed { i, s -> if (p[i].round || vary) { s.drop("dPt"); if (vary && !p[i].round) skin2(s, p[i], make(clr(l[0]))); for (k in 0 until min(points, MOST)) paint(i, spin(l, k), k) } else skin2(s, p[i], make(clr(spin(l, i)))) }
    }
    /** Tiap batang (gelembung) berbeda warna; hanya untuk satu seri. */
    var varied: Boolean
        get() = groups.singleOrNull()?.let { (it.local == "barChart" || it.local == "bubbleChart") && it.sers().size == 1 && it.flag("varyColors") } == true
        set(v) { val g = groups.singleOrNull()?.takeIf { it.local == "barChart" || it.local == "bubbleChart" } ?: return; g.flag("varyColors", if (v) "1" else "0"); for (s in g.sers()) if (!v) s.drop("dPt") }
    /** Warna tema atau #RRGGBB yang sedang dipakai seri [i]; null = tidak sesederhana itu. */
    fun toneOf(i: Int): String? = tag(tone(series[i]))
    /** Warna potongan (batang) ke-[k] pada seri [i] yang tiap titiknya berbeda warna. */
    fun toneAt(i: Int, k: Int): String? = series.getOrNull(i)?.els?.firstOrNull { it.local == "dPt" && it.child("idx")?.int("val") == k }?.child("spPr").let { p -> if (p == null) "accent${k + 1}".takeIf { k < 6 } else p.child("solidFill")?.els?.firstOrNull()?.let { tag(it) } }
    private fun tag(e: XmlEl): String? { return when (e.local) { "srgbClr" -> "#" + e["val"]; "schemeClr" -> { val m = e.child("lumMod")?.int("val"); val o = e.child("lumOff")?.int("val"); if (e.els.any { it.local != "lumMod" && it.local != "lumOff" }) null else e["val"] + if (m == null && o == null) "" else "/${m ?: 100000}/${o ?: 0}" }; else -> null } }

    // ================= JUDUL & LEGENDA =================

    /** null = tanpa judul; "" = otomatis (nama satu-satunya seri). */
    var title: String?
        get() = chart.child("title")?.let { words(it) ?: "" } ?: if (series.size == 1 && !chart.flag("autoTitleDeleted")) "" else null
        set(v) {
            if (v == null) { chart.drop("title"); chart.flag("autoTitleDeleted", "1"); return }
            chart.flag("autoTitleDeleted", "0")
            val t = chart.child("title") ?: make("<c:title><c:overlay val=\"0\"/>${text(1400, soft = true)}</c:title>").also { chart.add(it) }
            say(t, v.ifEmpty { null }, 1400)
        }
    /** Judulnya mengikuti sebuah sel. */
    /** Judulnya otomatis: nama satu-satunya seri. */
    val autoTitle: Boolean get() = title == "" && titleRef == null
    val titleRef: String? get() = chart.child("title")?.child("tx")?.child("strRef")?.child("f")?.text
    fun titleFrom(f: String) { title = ""; chart.child("title")!!.let { t -> t.drop("tx"); t.add(make("<c:tx><c:strRef><c:f>${XmlEl.escText(f)}</c:f></c:strRef></c:tx>")) } }
    private fun words(t: XmlEl): String? = t.child("tx")?.child("rich")?.let { r -> r.els.filter { it.local == "p" }.joinToString("\n") { p -> p.els.joinToString("") { x -> if (x.local == "br") "\n" else x.child("t")?.text.orEmpty() } } }
    /** Tulisan judul [t] menjadi [v] dengan huruf yang sudah dipakainya; null = otomatis. */
    private fun say(t: XmlEl, v: String?, size: Int) {
        val rich = t.child("tx")?.child("rich"); val box = t.child("txPr") ?: rich
        val body = box?.child("bodyPr")?.toString(); val def = (rich?.child("p")?.child("pPr") ?: box?.child("p")?.child("pPr"))?.child("defRPr")
        if (v == null) { t.drop("tx"); if (t.child("txPr") == null) t.add(make(text(size, soft = true)).also { x -> if (def != null) { val q = x.child("p")!!.child("pPr")!!; q.kids.clear(); q.kids.add(def) }; if (body != null) x.put(XmlEl.parse(body)) }); return }
        val run = rich?.all("rPr")?.firstOrNull() ?: def?.let { d -> XmlEl.parse(d.toString()).also { it.name = a + "rPr" } } ?: make(text(size, soft = true)).all("defRPr").first().also { it.name = a + "rPr" }
        run["lang"] = run["lang"] ?: "id-ID"
        val ps = v.split('\n').joinToString("") { q -> "<a:p>${def?.let { "<a:pPr>$it</a:pPr>" }.orEmpty()}<a:r>$run<a:t>${XmlEl.escText(q)}</a:t></a:r></a:p>" }
        t.drop("tx", "txPr"); t.add(make("<c:tx><c:rich>${body ?: "<a:bodyPr/>"}<a:lstStyle/>$ps</c:rich></c:tx>"))
    }

    /** Letak legenda: r, b, t, l, atau tr; null = tanpa legenda. */
    var legend: String?
        get() = chart.child("legend")?.let { it.of("legendPos") ?: "r" }
        set(v) {
            if (v == null) { chart.drop("legend"); return }
            val l = chart.child("legend") ?: make("<c:legend><c:legendPos val=\"$v\"/><c:overlay val=\"0\"/>${text(900, soft = true)}</c:legend>").also { chart.add(it) }
            l.flag("legendPos", v); l.drop("layout"); l.flag("overlay", "0")
        }

    // ================= LABEL DATA & GARIS TREN =================

    /** Yang ditulis di label seri [i]: gabungan [VALUE], [PERCENT], [CAT], [NAME]; 0 = tanpa label. */
    fun labels(i: Int = 0): Int {
        val s = series.getOrNull(i) ?: return 0; val d = s.child("dLbls") ?: home(s).child("dLbls") ?: return 0; if (d.flag("delete")) return 0
        return (if (d.flag("showVal")) VALUE else 0) or (if (d.flag("showPercent")) PERCENT else 0) or (if (d.flag("showCatName")) CAT else 0) or (if (d.flag("showSerName")) NAME else 0)
    }
    fun labelAt(i: Int = 0): String? = series.getOrNull(i)?.let { s -> (s.child("dLbls") ?: home(s).child("dLbls"))?.of("dLblPos") }
    /** Label data seri [i] (−1 = semuanya) menjadi [f] di letak [at]; null = letak bawaan jenisnya. */
    fun labels(i: Int, f: Int, at: String?) {
        val p = parts()
        series.forEachIndexed { k, s ->
            if (i >= 0 && k != i) { if (s.child("dLbls") == null) home(s).child("dLbls")?.let { s.add(XmlEl.parse(it.toString())) } }
            else if (f == 0) s.drop("dLbls") else {
                val q = p[k]; val spots = places(q); val pos = at?.takeIf { it in spots } ?: usual(q)
                val inside = pos == "ctr" || pos == "inEnd" || pos == "inBase" || q.el == "doughnutChart" || q.el == "areaChart"
                val d = s.child("dLbls")?.takeIf { it.child("txPr") != null && labelAt(k) == pos } ?: make("<c:dLbls><c:spPr><a:noFill/><a:ln><a:noFill/></a:ln></c:spPr>${text(900, soft = !inside, light = inside && q.skin != ChartPart.LINE)}</c:dLbls>")
                d.kids.removeAll { it is XmlEl && (it.local == "dLbl" || it.local == "delete") }
                d.flag("dLblPos", pos); d.flag("showLegendKey", "0"); d.flag("showVal", bit(f, VALUE)); d.flag("showCatName", bit(f, CAT)); d.flag("showSerName", bit(f, NAME)); d.flag("showPercent", if (q.round) bit(f, PERCENT) else "0"); d.flag("showBubbleSize", "0")
                if (q.round && Integer.bitCount(f) > 1) { if (d.child("separator") == null) d.add(make("<c:separator>\n</c:separator>")) } else d.drop("separator")
                if (q.round) d.flag("showLeaderLines", "1") else d.drop("showLeaderLines", "leaderLines")
                s.put(d)
            }
        }
        for (g in groups) g.drop("dLbls")
    }
    private fun bit(f: Int, b: Int) = if (f and b != 0) "1" else "0"
    private fun usual(p: ChartPart): String? = when (p.el) { "barChart" -> if (p.piled) "ctr" else "outEnd"; "lineChart", "scatterChart" -> "t"; "bubbleChart" -> "ctr"; "pieChart" -> "inEnd"; else -> null }
    /** Label di jenis baru: letak yang tidak dikenal jenisnya membuat Excel menawarkan perbaikan berkas. */
    private fun tidy(d: XmlEl, p: ChartPart, was: ChartPart?) {
        val ok = places(p); val round = p.round
        for (x in listOf(d) + d.els.filter { it.local == "dLbl" }) {
            val at = x.child("dLblPos"); if (at != null && at["val"] !in ok) { x.drop("dLblPos"); if (x === d) usual(p)?.let { x.flag("dLblPos", it) } }
            if (!round) { if (x.flag("showPercent")) { x.flag("showPercent", "0"); if (!x.flag("showCatName") && !x.flag("showSerName")) x.flag("showVal", "1") }; x.drop("showLeaderLines", "leaderLines", "separator") }
        }
        if (was != null && was.skin != p.skin) { val f = labels2(d); if (f != 0) { val pos = d.of("dLblPos"); val inside = pos == "ctr" || pos == "inEnd" || pos == "inBase" || p.el == "doughnutChart" || p.el == "areaChart"; d.put(make(text(900, soft = !inside, light = inside && p.skin != ChartPart.LINE))) } }
    }
    private fun labels2(d: XmlEl) = if (d.flag("showVal") || d.flag("showPercent") || d.flag("showCatName") || d.flag("showSerName")) 1 else 0

    /** Garis tren seri [i]: "linear", "exp", "log", "movingAvg", …; null = tanpa. */
    fun trend(i: Int): String? = series.getOrNull(i)?.child("trendline")?.of("trendlineType")
    fun trend(i: Int, v: String?) {
        val s = series.getOrNull(i) ?: return; s.drop("trendline"); if (v == null) return
        s.add(make("<c:trendline><c:spPr><a:ln w=\"19050\" cap=\"rnd\"><a:solidFill>${tone(s)}</a:solidFill><a:prstDash val=\"sysDot\"/></a:ln></c:spPr><c:trendlineType val=\"$v\"/>${if (v == "movingAvg") "<c:period val=\"3\"/>" else ""}<c:dispRSqr val=\"0\"/><c:dispEq val=\"0\"/></c:trendline>"))
    }
    fun trendable(i: Int) = parts().getOrNull(i)?.let { !it.round && !it.radar && !it.piled } == true

    // ================= BENTUK SERI =================

    var smooth: Boolean
        get() = series.any { it.flag("smooth") }
        set(v) { val p = parts(); series.forEachIndexed { i, s -> if (p[i].el == "lineChart" || p[i].el == "scatterChart") s.flag("smooth", if (v) "1" else "0") } }
    var gap: Int?
        get() = groups.firstOrNull { it.local == "barChart" }?.child("gapWidth")?.int("val")
        set(v) { for (g in groups) if (g.local == "barChart") g.flag("gapWidth", v?.coerceIn(0, 500)?.toString()) }
    var hole: Int?
        get() = groups.firstOrNull { it.local == "doughnutChart" }?.child("holeSize")?.int("val")
        set(v) { for (g in groups) if (g.local == "doughnutChart") g.flag("holeSize", v?.coerceIn(10, 90)?.toString()) }
    /** Potongan [point] grafik lingkaran ditarik keluar sejauh [v] persen (0 = menempel lagi). */
    fun pull(i: Int, point: Int, v: Int) {
        val s = series.getOrNull(i) ?: return; s.drop("explosion")
        val d = s.els.firstOrNull { it.local == "dPt" && it.child("idx")?.int("val") == point } ?: if (v == 0) return else make("<c:dPt><c:idx val=\"$point\"/><c:bubble3D val=\"0\"/></c:dPt>").also { e -> val next = s.kids.indexOfFirst { it is XmlEl && it.local == "dPt" && (it.child("idx")?.int("val") ?: 0) > point }; if (next >= 0) s.kids.add(next, e) else s.add(e) }
        d.flag("explosion", v.takeIf { it > 0 }?.toString()); if (d.els.none { it.local != "idx" && it.local != "bubble3D" }) s.kids.remove(d)
    }
    fun pulled(i: Int, point: Int): Int = series.getOrNull(i)?.els?.firstOrNull { it.local == "dPt" && it.child("idx")?.int("val") == point }?.child("explosion")?.int("val") ?: series.getOrNull(i)?.child("explosion")?.int("val") ?: 0

    // ================= SUMBU =================

    /** Sumbu grafik: label ([CATS]), nilai ([VALUES]), dan nilai kedua ([SECOND]). null = tidak ada di grafik ini. */
    private fun axis(w: Int): XmlEl? {
        val main = groups.firstOrNull { it.sers().isNotEmpty() }?.let { axesOf(it) }.orEmpty(); if (main.size < 2) return null; val xy = groups.any { it.local == "scatterChart" || it.local == "bubbleChart" }
        val v = if (xy) main.last { it.local == "valAx" } else main.firstOrNull { it.local == "valAx" } ?: return null
        return when (w) { VALUES -> v; CATS -> main.first { it !== v }; else -> groups.map { axesOf(it) }.firstOrNull { x -> x.isNotEmpty() && x.none { it in main } }?.firstOrNull { it.local == "valAx" } }
    }
    fun hasAxis(w: Int) = axis(w) != null
    fun axisOn(w: Int) = axis(w)?.let { !it.flag("delete") } == true
    fun axisOn(w: Int, on: Boolean) { axis(w)?.flag("delete", if (on) "0" else "1") }
    fun axisTitle(w: Int): String? = axis(w)?.child("title")?.let { words(it) ?: "" }
    fun axisTitle(w: Int, v: String?) { val x = axis(w) ?: return; if (v.isNullOrEmpty()) { x.drop("title"); return }; val t = x.child("title") ?: make("<c:title><c:overlay val=\"0\"/>${text(1000, soft = true, turn = if (tall(x)) "-5400000" else "0")}</c:title>").also { x.add(it) }; say(t, v, 1000) }
    private fun tall(x: XmlEl) = x.of("axPos").let { it == "l" || it == "r" }
    fun grid(w: Int) = axis(w)?.child("majorGridlines") != null
    fun grid(w: Int, on: Boolean) { val x = axis(w) ?: return; if (!on) x.drop("majorGridlines", "minorGridlines") else if (x.child("majorGridlines") == null) x.add(make(LINES)) }
    /** Batas dan langkah sumbu nilai: [part] = min, max, atau majorUnit; null = otomatis. */
    fun bound(w: Int, part: String): Double? = axis(w)?.let { (if (part == "majorUnit") it else it.child("scaling"))?.of(part)?.toDoubleOrNull() }
    fun bound(w: Int, part: String, v: Double?) { val x = axis(w) ?: return; (if (part == "majorUnit") x else x.child("scaling") ?: make("<c:scaling/>").also { x.add(it) }).flag(part, v?.let { SheetNumber.file(it) }) }
    fun log(w: Int) = axis(w)?.child("scaling")?.child("logBase") != null
    fun log(w: Int, on: Boolean) { axis(w)?.child("scaling")?.flag("logBase", if (on) "10" else null) }
    /** Satuan yang ditampilkan: "thousands", "millions", "billions"; null = angka utuh. */
    fun unit(w: Int): String? = axis(w)?.child("dispUnits")?.of("builtInUnit")
    fun unit(w: Int, v: String?) { val x = axis(w) ?: return; x.drop("dispUnits"); if (v != null) x.add(make("<c:dispUnits><c:builtInUnit val=\"$v\"/><c:dispUnitsLbl>${text(900, soft = true, turn = if (tall(x)) "-5400000" else "0")}</c:dispUnitsLbl></c:dispUnits>")) }
    /** Label pertama di atas (grafik batang) atau di kanan. Sumbu nilainya tetap di tempatnya. */
    var reverse: Boolean
        get() = axis(CATS)?.child("scaling")?.of("orientation") == "maxMin"
        set(v) { turn(axis(CATS) ?: return, axis(VALUES) ?: return, v) }
    private fun turn(cat: XmlEl, value: XmlEl, v: Boolean) { (cat.child("scaling") ?: make("<c:scaling/>").also { cat.add(it) }).flag("orientation", if (v) "maxMin" else "minMax"); if (value.child("crossesAt") == null) value.flag("crosses", if (v) "max" else "autoZero") }
    /** Label tanggal berjarak menurut waktunya, bukan sama rata. */
    var timed: Boolean
        get() = axis(CATS)?.local == "dateAx"
        set(v) {
            val x = axis(CATS) ?: return; if (x.local == "valAx" || (x.local == "dateAx") == v) return
            x.name = c + if (v) "dateAx" else "catAx"; x.drop("lblAlgn", "noMultiLvlLbl", "tickLblSkip", "tickMarkSkip", "baseTimeUnit", "majorUnit", "majorTimeUnit", "minorUnit", "minorTimeUnit"); x.flag("auto", if (v) "1" else "0"); if (!v) { x.flag("lblAlgn", "ctr"); x.flag("noMultiLvlLbl", "0") }
        }

    private fun pair(f: String, old: List<XmlEl>, second: Boolean, wasFlat: Boolean, flat: Boolean, wasXy: Boolean, taken: MutableSet<String>): Pair<XmlEl, XmlEl> {
        val fresh = old.isEmpty()
        fun id(k: Int): String { var n = (if (second) 520000000 else 510000000) + k; while (!taken.add(n.toString())) n += 10; return n.toString() }
        val v0 = if (f == "xy" || wasXy && old.all { it.local == "valAx" }) old.lastOrNull { it.local == "valAx" } else old.firstOrNull { it.local == "valAx" }; val c0 = old.firstOrNull { it !== v0 }
        val fits = c0 != null && (c0.local == "valAx") == (f == "xy") && (f == "radar") == (c0.child("majorGridlines") != null && v0?.of("crossBetween") == "between" && v0.child("majorTickMark")?.get("val") == "cross")
        val value = v0?.takeIf { f != "radar" || fits } ?: axisOf("valAx", id(2), f, second)
        val cat = c0?.takeIf { fits || f == "cat" && it.local != "valAx" } ?: axisOf(if (f == "xy") "valAx" else "catAx", id(1), f, second).also { n -> c0?.child("title")?.let { t -> n.put(XmlEl.parse(t.toString())) } }
        cat.flag("crossAx", value.of("axId")); value.flag("crossAx", cat.of("axId"))
        cat.flag("axPos", if (flat) "l" else "b"); value.flag("axPos", if (second) "r" else if (flat) "b" else "l")
        if (second) { cat.flag("delete", "1"); value.flag("crosses", "max"); value.drop("majorGridlines") }
        else if (f == "cat" && flat != wasFlat || fresh && flat) turn(cat, value, flat)
        for (x in listOf(cat, value)) x.child("title")?.all("bodyPr")?.forEach { b -> if (b["rot"] == null || b["rot"] == "0" || b["rot"] == "-5400000" || b["rot"] == "-60000000") b["rot"] = if (tall(x)) "-5400000" else "0" }
        return cat to value
    }
    private fun axisOf(el: String, id: String, f: String, second: Boolean): XmlEl {
        val value = el == "valAx"; val across = value && f == "xy" && id.endsWith("1")
        return make("<c:$el><c:axId val=\"$id\"/><c:scaling><c:orientation val=\"minMax\"/></c:scaling><c:delete val=\"0\"/><c:axPos val=\"${if (value && !across) "l" else "b"}\"/>${if ((value || f == "radar") && !second) LINES else ""}<c:numFmt formatCode=\"General\" sourceLinked=\"1\"/>" +
            "<c:majorTickMark val=\"${if (f == "radar" && value) "cross" else "none"}\"/><c:minorTickMark val=\"none\"/><c:tickLblPos val=\"nextTo\"/><c:spPr><a:noFill/><a:ln w=\"9525\"><a:${if (value && !across) "noFill/>" else "solidFill>${clr(EDGE)}</a:solidFill>"}</a:ln></c:spPr>${text(900, soft = true, turn = "-60000000")}<c:crossAx val=\"0\"/><c:crosses val=\"autoZero\"/>" +
            (if (value) "<c:crossBetween val=\"${if (f == "xy") "midCat" else "between"}\"/>" else "<c:auto val=\"0\"/><c:lblAlgn val=\"ctr\"/><c:lblOffset val=\"100\"/><c:noMultiLvlLbl val=\"0\"/>") + "</c:$el>")
    }

    // ================= RUPA KESELURUHAN =================

    /** Warna latar grafik; null = tembus pandang. */
    var back: String?
        get() = root.child("spPr")?.let { sp -> if (sp.child("noFill") != null) null else sp.child("solidFill")?.els?.firstOrNull()?.let { e -> if (e.local == "srgbClr") "#" + e["val"] else e["val"] } ?: "bg1" } ?: "bg1"
        set(v) { val sp = root.child("spPr") ?: make("<c:spPr/>").also { root.add(it) }; sp.drop("noFill", "solidFill", "gradFill", "pattFill", "blipFill"); sp.kids.add(0, make(if (v == null) "<a:noFill/>" else "<a:solidFill>${clr(v)}</a:solidFill>")) }
    var frame: Boolean
        get() = root.child("spPr")?.child("ln")?.child("noFill") == null
        set(v) { val sp = root.child("spPr") ?: make("<c:spPr/>").also { root.add(it) }; sp.drop("ln"); sp.add(make(if (v) "<a:ln w=\"9525\"><a:solidFill>${clr(EDGE)}</a:solidFill></a:ln>" else "<a:ln><a:noFill/></a:ln>")) }

    /**
     * Rupa siap pakai: latar, huruf, garis bantu, jarak batang, dan cara mengisi serinya; warnanya sendiri tidak diubah.
     * [points] = banyaknya titik per seri: label nilai hanya dipasang bila masih terbaca.
     */
    fun look(k: ChartLook, points: Int = 0) {
        val p = parts(); val dark = k == ChartLook.DARK; val piled = p.all { it.piled } || p.any { it.round }
        back = when (k) { ChartLook.DARK -> "#26282C"; ChartLook.SOFT -> "bg1/95000/0"; else -> "bg1" }; frame = k == ChartLook.PLAIN || k == ChartLook.SHADE
        val ink = if (dark) "bg1/95000/0" else SOFT; val edge = if (dark) "bg1/50000/0" else EDGE
        for (e in listOfNotNull(chart.child("title"), chart.child("legend")) + axes) for (r in e.all("defRPr") + e.all("rPr")) { r.drop("solidFill", "noFill", "gradFill"); r.add(make("<a:solidFill>${clr(ink)}</a:solidFill>")) }
        val clean = k == ChartLook.CLEAN && p.none { it.round || it.radar || it.xy }; val told = clean && points * p.size <= 16
        for (x in axes) {
            val value = x.local == "valAx"; val wide = p.any { it.xy }
            if (x.child("majorGridlines") != null || value && !clean && x === axis(VALUES)) { x.drop("majorGridlines"); if (!clean) x.add(make("<c:majorGridlines><c:spPr><a:ln w=\"9525\"><a:solidFill>${clr(if (dark) "bg1/35000/0" else if (k == ChartLook.SOFT) "bg1" else GRID)}</a:solidFill></a:ln></c:spPr></c:majorGridlines>")) }
            if (!value || wide) x.child("spPr")?.put(make("<a:ln w=\"${if (k == ChartLook.BOLD) 19050 else 9525}\"><a:solidFill>${clr(if (k == ChartLook.BOLD) "tx1/75000/25000" else edge)}</a:solidFill></a:ln>"))
        }
        if (!p.any { it.round || it.xy || it.radar }) axisOn(VALUES, !told)
        if (told && labels() == 0) labels(-1, VALUE, null)
        gap?.let { gap = when (k) { ChartLook.BOLD -> 45; ChartLook.CLEAN -> 60; else -> if (piled) 80 else 100 } }
        series.forEachIndexed { i, s ->
            if (p[i].skin == ChartPart.FILL) { val t = tone(s); if (k == ChartLook.SHADE) shade(s, t) else s.child("spPr")?.let { sp -> if (sp.child("gradFill") != null) { sp.drop("gradFill"); sp.kids.add(0, make("<a:solidFill>$t</a:solidFill>")) } } }
            if (p[i].round) for (x in listOf(s) + s.els.filter { it.local == "dPt" }) x.child("spPr")?.put(make("<a:ln w=\"19050\"><a:solidFill>${clr(back ?: "bg1")}</a:solidFill></a:ln>"))
            // label di luar isinya mengikuti warna huruf; yang di dalam tetap terang
            s.child("dLbls")?.let { d -> val at = d.of("dLblPos"); if (at == "outEnd" || at == "t" || at == "b" || at == "l" || at == "r" || at == "bestFit") for (r in d.all("defRPr")) { r.drop("solidFill"); r.add(make("<a:solidFill>${clr(ink)}</a:solidFill>")) } }
        }
        chart.child("title")?.let { t -> for (r in t.all("defRPr") + t.all("rPr")) { r["b"] = if (k == ChartLook.BOLD) "1" else "0"; r["sz"] = if (k == ChartLook.BOLD) "1600" else "1400" } }
    }

    /** Hanya bentuk datanya, tanpa tulisan, sumbu, dan latar: untuk gambar kecil. */
    fun bare() {
        chart.drop("title", "legend"); chart.flag("autoTitleDeleted", "1"); back = null; frame = false
        for (x in axes) { x.flag("delete", "1"); x.drop("majorGridlines", "minorGridlines", "title", "dispUnits") }
        for (g in groups) { g.drop("dLbls"); if (g.child("gapWidth") != null) g.flag("gapWidth", "45"); for (s in g.sers()) s.drop("dLbls", "trendline", "errBars") }
    }

    // ================= POTONGAN XML =================

    private fun text(size: Int, soft: Boolean, light: Boolean = false, turn: String = "0") = "<c:txPr><a:bodyPr rot=\"$turn\" vert=\"horz\"/><a:lstStyle/><a:p><a:pPr><a:defRPr sz=\"$size\" b=\"0\"><a:solidFill>${clr(if (light) "bg1" else if (soft) SOFT else "tx1")}</a:solidFill><a:latin typeface=\"+mn-lt\"/></a:defRPr></a:pPr><a:endParaRPr lang=\"id-ID\"/></a:p></c:txPr>"

    companion object {
        const val VALUE = 1; const val PERCENT = 2; const val CAT = 4; const val NAME = 8
        const val CATS = 0; const val VALUES = 1; const val SECOND = 2
        const val MOST = 60
        /** Ukuran gelembung bila datanya tidak punya kolom ukuran. */
        private const val ONE = "<c:numLit><c:ptCount val=\"1\"/><c:pt idx=\"0\"><c:v>1</c:v></c:pt></c:numLit>"
        private const val MAIN = "http://schemas.openxmlformats.org/drawingml/2006/main"
        private const val SOFT = "tx1/65000/35000"; private const val EDGE = "tx1/15000/85000"; private const val GRID = "tx1/15000/85000"
        private val LINES = "<c:majorGridlines><c:spPr><a:ln w=\"9525\"><a:solidFill>${clr(GRID)}</a:solidFill></a:ln></c:spPr></c:majorGridlines>"
        /** Urutan kelompok di dalam bidang grafik. */
        private val FRONT = listOf("areaChart", "barChart", "lineChart", "scatterChart", "bubbleChart", "radarChart", "pieChart", "doughnutChart")

        /** Grafik baru berjenis [k] dengan data [l]. */
        fun fresh(k: ChartKind, l: List<ChartLine>): ChartDoc {
            val d = ChartDoc(XmlEl.parse("<c:chartSpace xmlns:c=\"http://schemas.openxmlformats.org/drawingml/2006/chart\" xmlns:a=\"$MAIN\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><c:date1904 val=\"0\"/><c:roundedCorners val=\"0\"/>" +
                "<c:chart><c:autoTitleDeleted val=\"1\"/><c:plotArea><c:layout/><c:spPr><a:noFill/><a:ln><a:noFill/></a:ln></c:spPr></c:plotArea><c:plotVisOnly val=\"1\"/><c:dispBlanksAs val=\"gap\"/></c:chart>" +
                "<c:spPr><a:solidFill><a:schemeClr val=\"bg1\"/></a:solidFill><a:ln w=\"9525\"><a:solidFill>${clr(EDGE)}</a:solidFill></a:ln></c:spPr><c:txPr><a:bodyPr/><a:lstStyle/><a:p><a:pPr><a:defRPr/></a:pPr><a:endParaRPr lang=\"id-ID\"/></a:p></c:txPr></c:chartSpace>"))
            d.data(l, k); if (l.size == 1) d.title = ""; if (d.keyed(k, l.size)) d.legend = "b"
            return d
        }

        /** Warna "accent1", "accent1/lumMod/lumOff", atau "#RRGGBB" → unsur warna. */
        fun clr(t: String): String {
            if (t.startsWith("#")) return "<a:srgbClr val=\"${t.substring(1)}\"/>"
            val q = t.split('/'); val m = q.getOrNull(1)?.toInt() ?: 100000; val o = q.getOrNull(2)?.toInt() ?: 0
            return "<a:schemeClr val=\"${q[0]}\"" + if (m == 100000 && o == 0) "/>" else ">" + (if (m != 100000) "<a:lumMod val=\"$m\"/>" else "") + (if (o != 0) "<a:lumOff val=\"$o\"/>" else "") + "</a:schemeClr>"
        }
        /** Warna ke-[i] menurut urutan Excel: enam aksen tema, lalu variasinya. */
        fun auto(i: Int) = "accent${i % 6 + 1}" + when (i / 6 % 5) { 0 -> ""; 1 -> "/60000/0"; 2 -> "/80000/20000"; 3 -> "/80000/0"; else -> "/60000/40000" }
        /** Warna ke-[i] dari daftar [l]; putaran berikutnya lebih tua lalu lebih muda. */
        fun spin(l: List<String>, i: Int): String {
            val t = l[i % l.size]; val k = i / l.size % 3; if (k == 0) return t
            if (t.startsWith("#")) { val v = t.substring(1).toInt(16); return "#%06X".format(OxUtil.lum(v, if (k == 1) 0.75f else 0.6f, if (k == 1) 0f else 0.4f) and 0xFFFFFF) }
            val q = t.split('/'); val m = q.getOrNull(1)?.toInt() ?: 100000; val o = q.getOrNull(2)?.toInt() ?: 0
            return if (k == 1) "${q[0]}/${m * 3 / 4}/${o * 3 / 4}" else "${q[0]}/${m * 3 / 5}/${min(100000, o * 3 / 5 + 40000)}"
        }
        /** Letak label yang dikenal jenis [p]; yang pertama = yang paling umum. Kosong = tidak bisa dipilih. */
        fun places(p: ChartPart): List<String> = when (p.el) {
            "barChart" -> if (p.piled) listOf("ctr", "inEnd", "inBase") else listOf("outEnd", "inEnd", "ctr", "inBase")
            "lineChart", "scatterChart", "bubbleChart" -> listOf("t", "b", "r", "l", "ctr"); "pieChart" -> listOf("inEnd", "outEnd", "ctr", "bestFit"); else -> emptyList()
        }

        // urutan unsur menurut skema DrawingML Chart
        private val HEAD = listOf("axId", "scaling", "delete", "axPos", "majorGridlines", "minorGridlines", "title", "numFmt", "majorTickMark", "minorTickMark", "tickLblPos", "spPr", "txPr", "crossAx", "crosses", "crossesAt")
        private val SERIES = listOf("idx", "order", "tx", "spPr", "invertIfNegative", "pictureOptions", "marker", "explosion", "dPt", "dLbls", "trendline", "errBars", "cat", "xVal", "val", "yVal", "shape", "smooth", "bubbleSize", "bubble3D", "extLst")
        private val FILLS = listOf("noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill")
        private val ORDER = mapOf(
            "chartSpace" to listOf("date1904", "lang", "roundedCorners", "AlternateContent", "style", "clrMapOvr", "pivotSource", "protection", "chart", "spPr", "txPr", "externalData", "printSettings", "userShapes", "extLst"),
            "chart" to listOf("title", "autoTitleDeleted", "pivotFmts", "view3D", "floor", "sideWall", "backWall", "plotArea", "legend", "plotVisOnly", "dispBlanksAs", "showDLblsOverMax", "extLst"),
            "barChart" to listOf("barDir", "grouping", "varyColors", "ser", "dLbls", "gapWidth", "overlap", "serLines", "axId", "extLst"),
            "lineChart" to listOf("grouping", "varyColors", "ser", "dLbls", "dropLines", "hiLowLines", "upDownBars", "marker", "smooth", "axId", "extLst"),
            "areaChart" to listOf("grouping", "varyColors", "ser", "dLbls", "dropLines", "axId", "extLst"),
            "pieChart" to listOf("varyColors", "ser", "dLbls", "firstSliceAng", "extLst"),
            "doughnutChart" to listOf("varyColors", "ser", "dLbls", "firstSliceAng", "holeSize", "extLst"),
            "scatterChart" to listOf("scatterStyle", "varyColors", "ser", "dLbls", "axId", "extLst"),
            "bubbleChart" to listOf("varyColors", "ser", "dLbls", "bubble3D", "bubbleScale", "showNegBubbles", "sizeRepresents", "axId", "extLst"),
            "radarChart" to listOf("radarStyle", "varyColors", "ser", "dLbls", "axId", "extLst"),
            "ser" to SERIES,
            "dPt" to listOf("idx", "invertIfNegative", "marker", "bubble3D", "explosion", "spPr", "pictureOptions", "extLst"),
            "dLbls" to listOf("dLbl", "delete", "numFmt", "spPr", "txPr", "dLblPos", "showLegendKey", "showVal", "showCatName", "showSerName", "showPercent", "showBubbleSize", "separator", "showLeaderLines", "leaderLines", "extLst"),
            "dLbl" to listOf("idx", "delete", "layout", "tx", "numFmt", "spPr", "txPr", "dLblPos", "showLegendKey", "showVal", "showCatName", "showSerName", "showPercent", "showBubbleSize", "separator", "extLst"),
            "catAx" to HEAD + listOf("auto", "lblAlgn", "lblOffset", "tickLblSkip", "tickMarkSkip", "noMultiLvlLbl", "extLst"),
            "dateAx" to HEAD + listOf("auto", "lblOffset", "baseTimeUnit", "majorUnit", "majorTimeUnit", "minorUnit", "minorTimeUnit", "extLst"),
            "valAx" to HEAD + listOf("crossBetween", "majorUnit", "minorUnit", "dispUnits", "extLst"),
            "serAx" to HEAD + listOf("tickLblSkip", "tickMarkSkip", "extLst"),
            "scaling" to listOf("logBase", "orientation", "max", "min", "extLst"),
            "legend" to listOf("legendPos", "legendEntry", "layout", "overlay", "spPr", "txPr", "extLst"),
            "title" to listOf("tx", "layout", "overlay", "spPr", "txPr", "extLst"),
            "spPr" to listOf("xfrm", "custGeom", "prstGeom") + FILLS + listOf("ln", "effectLst", "effectDag", "scene3d", "sp3d", "extLst"),
            "defRPr" to listOf("ln") + FILLS + listOf("effectLst", "effectDag", "highlight", "uLnTx", "uLn", "uFillTx", "uFill", "latin", "ea", "cs", "sym", "hlinkClick", "hlinkMouseOver", "rtl", "extLst"),
            "rPr" to listOf("ln") + FILLS + listOf("effectLst", "effectDag", "highlight", "uLnTx", "uLn", "uFillTx", "uFill", "latin", "ea", "cs", "sym", "hlinkClick", "hlinkMouseOver", "rtl", "extLst"),
            "txPr" to listOf("bodyPr", "lstStyle", "p"))
        private val BASE = setOf("idx", "order", "tx", "spPr", "dLbls", "extLst")
        /** Unsur seri yang dikenal tiap jenis, selain [BASE]. */
        private val FIELDS = mapOf(
            "barChart" to setOf("invertIfNegative", "pictureOptions", "dPt", "trendline", "errBars", "cat", "val"), "lineChart" to setOf("marker", "dPt", "trendline", "errBars", "cat", "val", "smooth"), "areaChart" to setOf("pictureOptions", "dPt", "trendline", "errBars", "cat", "val"),
            "pieChart" to setOf("explosion", "dPt", "cat", "val"), "doughnutChart" to setOf("explosion", "dPt", "cat", "val"), "scatterChart" to setOf("marker", "dPt", "trendline", "errBars", "xVal", "yVal", "smooth"),
            "bubbleChart" to setOf("invertIfNegative", "dPt", "trendline", "errBars", "xVal", "yVal", "bubbleSize", "bubble3D"), "radarChart" to setOf("marker", "dPt", "cat", "val"))
    }
}

/** Rupa siap pakai. */
internal enum class ChartLook(val label: String) { PLAIN("Polos"), CLEAN("Ringkas"), SOFT("Lembut"), BOLD("Tegas"), SHADE("Gradasi"), DARK("Gelap") }
