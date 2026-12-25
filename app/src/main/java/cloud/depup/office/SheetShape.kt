package cloud.depup.office

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Gambar, bentuk, kotak teks, garis, dan kelompoknya di atas lembar Excel (`xdr:pic/sp/cxnSp/grpSp`) → [Scene].
 * Murni (tanpa Android). Bentuk yang tidak dikenal digambar sebagai kotaknya: tetap terlihat, tidak hilang.
 */
internal class SheetShape private constructor(private val th: IntArray, private val rel: (String) -> String?, private val m: TextMeter, private val out: Scene) {
    companion object {
        /** [anchor] = `xdr:twoCellAnchor` dsb.; null = isinya bukan gambar/bentuk. */
        fun scene(anchor: XmlEl, w: Double, h: Double, th: IntArray, m: TextMeter, rel: (String) -> String?): Scene? {
            val e = first(anchor) ?: return null
            val sc = Scene(w, h); SheetShape(th, rel, m, sc).draw(e, 0.0, 0.0, w, h, null)
            return sc.takeIf { it.ops.isNotEmpty() }
        }
        private val KINDS = setOf("pic", "sp", "cxnSp", "grpSp")
        private fun first(a: XmlEl): XmlEl? = a.els.firstOrNull { it.local in KINDS } ?: a.child("AlternateContent")?.let { ac -> (ac.els.firstOrNull { it.local == "Fallback" } ?: ac.els.firstOrNull())?.els?.firstOrNull { it.local in KINDS } }
        /** Bagian media semua gambar di jangkar ini. */
        fun media(anchor: XmlEl, rel: (String) -> String?): List<String> = anchor.all("blip").mapNotNull { it["r:embed"]?.let(rel) }
        private const val PX = 9525.0
    }

    private fun draw(e: XmlEl, l0: Double, t0: Double, r0: Double, b0: Double, up: Ink?) {
        val pr = e.child(if (e.local == "grpSp") "grpSpPr" else "spPr"); val xf = pr?.child("xfrm")
        val deg = (xf?.int("rot") ?: 0) / 60000.0; val fx = xf?.on("flipH") == true; val fy = xf?.on("flipV") == true
        var l = l0; var t = t0; var r = r0; var b = b0
        // kotak jangkar bentuk yang diputar ±90° menyimpan ukuran SETELAH diputar
        val side = ((deg % 180) + 180) % 180
        if (side >= 45 && side < 135) { val cx = (l + r) / 2; val cy = (t + b) / 2; val w = b - t; val h = r - l; l = cx - w / 2; r = cx + w / 2; t = cy - h / 2; b = cy + h / 2 }
        val turned = deg != 0.0 || fx || fy
        if (turned) out.ops.add(Scene.Turn(deg, (l + r) / 2, (t + b) / 2, fx, fy))
        when (e.local) {
            "pic" -> picture(e, pr, l, t, r, b)
            "grpSp" -> {
                val co = xf?.child("chOff"); val ce = xf?.child("chExt"); fun n(x: XmlEl?, k: String) = x?.get(k)?.toDoubleOrNull() ?: 0.0
                val cw = n(ce, "cx").takeIf { it > 0 } ?: 1.0; val chh = n(ce, "cy").takeIf { it > 0 } ?: 1.0; val kx = (r - l) / cw; val ky = (b - t) / chh
                val fill = Dml.ink(pr, th) ?: up
                for (k in e.els) if (k.local in KINDS) {
                    val x = k.child(if (k.local == "grpSp") "grpSpPr" else "spPr")?.child("xfrm") ?: continue; val o = x.child("off"); val s = x.child("ext")
                    var w = n(s, "cx") * kx; var h = n(s, "cy") * ky; val x0 = l + (n(o, "x") - n(co, "x")) * kx; val y0 = t + (n(o, "y") - n(co, "y")) * ky
                    // di dalam kelompok ukuran disimpan SEBELUM diputar — samakan dengan jangkar
                    val q = (((x.int("rot") ?: 0) / 60000.0 % 180) + 180) % 180; val cx = x0 + w / 2; val cy = y0 + h / 2; if (q >= 45 && q < 135) { val z = w; w = h; h = z }
                    draw(k, cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, fill)
                }
            }
            else -> shape(e, pr, l, t, r, b, up)
        }
        if (turned) out.ops.add(Scene.Pop)
        // tulisan ikut diputar tetapi tidak ikut terbalik
        if (e.local == "sp") e.child("txBody")?.let { tx -> if (deg != 0.0 || fy) { out.ops.add(Scene.Turn(deg + if (fy) 180.0 else 0.0, (l + r) / 2, (t + b) / 2)); words(tx, e, l, t, r, b); out.ops.add(Scene.Pop) } else words(tx, e, l, t, r, b) }
    }

    private fun picture(e: XmlEl, pr: XmlEl?, l: Double, t: Double, r: Double, b: Double) {
        val f = e.child("blipFill"); val blip = f?.child("blip"); val part = blip?.get("r:embed")?.let(rel); val sr = f?.child("srcRect")
        fun c(n: String) = (sr?.int(n) ?: 0) / 100000.0
        val cut = doubleArrayOf(c("l"), c("t"), c("r"), c("b")).takeIf { q -> q.any { it != 0.0 } }
        val g = pr?.child("prstGeom")?.get("prst"); val mask = if (g == null || g == "rect") null else geometry(pr, l, t, r, b)?.first
        Dml.ink(pr, th)?.let { out.area(mask ?: Outline().rect(l, t, r, b), it) }
        if (part != null) out.ops.add(Scene.Picture(part, l, t, r, b, cut, mask, blip.child("alphaModFix")?.int("amt")?.let { it / 100000.0 } ?: 1.0))
        out.area(mask ?: Outline().rect(l, t, r, b), null, Dml.pen(pr?.child("ln"), th))
    }

    private fun shape(e: XmlEl, pr: XmlEl?, l: Double, t: Double, r: Double, b: Double, up: Ink?) {
        val st = e.child("style"); val fr = st?.child("fillRef"); val lr = st?.child("lnRef")
        val own = Dml.ink(pr, th); val open = e.local == "cxnSp"
        val fill = if (open) null else own ?: (if (pr?.child("grpFill") != null) up else null) ?: fr?.takeIf { (it.int("idx") ?: 0) > 0 }?.let { Dml.color(it, th) }?.let { Ink(it) }
        val lc = lr?.takeIf { (it.int("idx") ?: 0) > 0 }?.let { Dml.color(it, th) }; val lw = when (lr?.int("idx")) { 2 -> 1.33; 3 -> 2.0; else -> 0.75 }
        val pen = Dml.pen(pr?.child("ln"), th, def = lc, wide = lw) ?: lc?.let { Pen(it, lw) }
        val (path, line) = geometry(pr, l, t, r, b) ?: return
        out.area(path, if (line) null else fill, pen)
        if (pen != null && !pen.none && (pen.head || pen.tail)) tips(path, pen)
    }

    /** Mata panah di ujung garis. */
    private fun tips(p: Outline, pen: Pen) {
        val x = ArrayList<Double>(); val y = ArrayList<Double>()
        p.each({ a, b -> x.add(a); y.add(b) }, { a, b -> x.add(a); y.add(b) }, { a, b, c, d, e, f -> x.add(a); y.add(b); x.add(c); y.add(d); x.add(e); y.add(f) }, {})
        if (x.size < 2) return
        fun tip(i: Int, j: Int) {
            var k = j; while (k in x.indices && abs(x[k] - x[i]) + abs(y[k] - y[i]) < 0.01) k += if (j > i) 1 else -1; if (k !in x.indices) return
            val a = atan2(y[i] - y[k], x[i] - x[k]); val s = max(4.0, pen.width * 3); val w = s * 0.5
            fun q(d: Double, o: Double) = (x[i] - cos(a) * d - sin(a) * o) to (y[i] - sin(a) * d + cos(a) * o)
            val (x1, y1) = q(s, w); val (x2, y2) = q(s, -w)
            out.area(Outline().move(x[i], y[i]).line(x1, y1).line(x2, y2).close(), Ink(pen.argb))
        }
        if (pen.head) tip(0, 1); if (pen.tail) tip(x.size - 1, x.size - 2)
    }

    // ---------- garis luar bentuk ----------

    /** Garis luar + apakah hanya garis (tanpa isi). */
    private fun geometry(pr: XmlEl?, l: Double, t: Double, r: Double, b: Double): Pair<Outline, Boolean>? {
        val w = r - l; val h = b - t; val s = min(w, h); val cx = (l + r) / 2; val cy = (t + b) / 2; val o = Outline()
        pr?.child("custGeom")?.let { g -> return custom(g, l, t, w, h)?.let { it to false } }
        val g = pr?.child("prstGeom"); val gd = g?.child("avLst")?.els.orEmpty().associate { it["name"].orEmpty() to (it["fmla"]?.removePrefix("val ")?.trim()?.toDoubleOrNull() ?: 0.0) / 100000.0 }
        fun a(n: String, d: Double) = gd[n] ?: gd["adj"]?.takeIf { n == "adj1" } ?: d
        fun poly(vararg p: Double): Outline { o.move(l + p[0] * w, t + p[1] * h); var i = 2; while (i < p.size) { o.line(l + p[i] * w, t + p[i + 1] * h); i += 2 }; return o.close() }
        when (val k = g?.get("prst") ?: "rect") {
            "rect", "flowChartProcess", "actionButtonBlank", "textNoShape" -> o.rect(l, t, r, b)
            "roundRect", "flowChartAlternateProcess" -> o.round(l, t, r, b, s * a("adj1", 0.16667))
            "flowChartTerminator" -> o.round(l, t, r, b, s / 2)
            "ellipse", "flowChartConnector", "donut", "noSmoking", "smileyFace" -> { o.oval(l, t, r, b); if (k == "donut") { val q = s * a("adj1", 0.25); o.arc(cx, cy, w / 2 - q, h / 2 - q, 360.0, -360.0).close() } }
            "triangle", "flowChartExtract" -> { val q = a("adj1", 0.5); poly(q, 0.0, 1.0, 1.0, 0.0, 1.0) }
            "flowChartMerge" -> poly(0.0, 0.0, 1.0, 0.0, 0.5, 1.0)
            "rtTriangle" -> poly(0.0, 0.0, 1.0, 1.0, 0.0, 1.0)
            "diamond", "flowChartDecision" -> poly(0.5, 0.0, 1.0, 0.5, 0.5, 1.0, 0.0, 0.5)
            "parallelogram", "flowChartInputOutput" -> { val q = if (k == "parallelogram") a("adj1", 0.25) * s / w else 0.2; poly(q, 0.0, 1.0, 0.0, 1 - q, 1.0, 0.0, 1.0) }
            "trapezoid" -> { val q = a("adj1", 0.25) * s / w; poly(q, 0.0, 1 - q, 0.0, 1.0, 1.0, 0.0, 1.0) }
            "flowChartManualOperation" -> poly(0.0, 0.0, 1.0, 0.0, 0.8, 1.0, 0.2, 1.0)
            "pentagon" -> poly(0.5, 0.0, 1.0, 0.382, 0.809, 1.0, 0.191, 1.0, 0.0, 0.382)
            "hexagon", "flowChartPreparation" -> { val q = if (k == "hexagon") a("adj1", 0.25) * s / w else 0.2; poly(q, 0.0, 1 - q, 0.0, 1.0, 0.5, 1 - q, 1.0, q, 1.0, 0.0, 0.5) }
            "octagon" -> { val q = a("adj1", 0.29289) * s; val x = q / w; val y = q / h; poly(x, 0.0, 1 - x, 0.0, 1.0, y, 1.0, 1 - y, 1 - x, 1.0, x, 1.0, 0.0, 1 - y, 0.0, y) }
            "homePlate" -> { val q = a("adj1", 0.5) * s / w; poly(0.0, 0.0, 1 - q, 0.0, 1.0, 0.5, 1 - q, 1.0, 0.0, 1.0) }
            "chevron" -> { val q = a("adj1", 0.5) * s / w; poly(0.0, 0.0, 1 - q, 0.0, 1.0, 0.5, 1 - q, 1.0, 0.0, 1.0, q, 0.5) }
            "plus", "mathPlus", "flowChartSummingJunction" -> { val q = a("adj1", 0.25) * s; val x = q / w; val y = q / h; poly(x, 0.0, 1 - x, 0.0, 1 - x, y, 1.0, y, 1.0, 1 - y, 1 - x, 1 - y, 1 - x, 1.0, x, 1.0, x, 1 - y, 0.0, 1 - y, 0.0, y, x, y) }
            "rightArrow", "notchedRightArrow", "stripedRightArrow" -> { val q = a("adj1", 0.5); val z = 1 - a("adj2", 0.5) * s / w; val y0 = (1 - q) / 2; poly(0.0, y0, z, y0, z, 0.0, 1.0, 0.5, z, 1.0, z, 1 - y0, 0.0, 1 - y0) }
            "leftArrow" -> { val q = a("adj1", 0.5); val z = a("adj2", 0.5) * s / w; val y0 = (1 - q) / 2; poly(1.0, y0, z, y0, z, 0.0, 0.0, 0.5, z, 1.0, z, 1 - y0, 1.0, 1 - y0) }
            "downArrow" -> { val q = a("adj1", 0.5); val z = 1 - a("adj2", 0.5) * s / h; val x0 = (1 - q) / 2; poly(x0, 0.0, 1 - x0, 0.0, 1 - x0, z, 1.0, z, 0.5, 1.0, 0.0, z, x0, z) }
            "upArrow" -> { val q = a("adj1", 0.5); val z = a("adj2", 0.5) * s / h; val x0 = (1 - q) / 2; poly(x0, 1.0, 1 - x0, 1.0, 1 - x0, z, 1.0, z, 0.5, 0.0, 0.0, z, x0, z) }
            "leftRightArrow" -> { val q = a("adj1", 0.5); val z = a("adj2", 0.5) * s / w; val y0 = (1 - q) / 2; poly(0.0, 0.5, z, 0.0, z, y0, 1 - z, y0, 1 - z, 0.0, 1.0, 0.5, 1 - z, 1.0, 1 - z, 1 - y0, z, 1 - y0, z, 1.0) }
            "star4", "star5", "star6", "star7", "star8", "star10", "star12", "star16", "star24", "star32" -> {
                val n = k.removePrefix("star").toInt(); val q = if (n == 5) 0.382 else if (n == 6) 0.577 else 2 * a("adj1", if (n == 4) 0.125 else 0.375)
                for (i in 0 until 2 * n) { val z = if (i % 2 == 0) 1.0 else q; val g0 = -PI / 2 + PI * i / n; val x = cx + w / 2 * z * cos(g0); val y = cy + h / 2 * z * sin(g0); if (i == 0) o.move(x, y) else o.line(x, y) }
                o.close()
            }
            "wedgeRectCallout", "wedgeRoundRectCallout" -> {
                // kotak dengan ekor yang menyatu di sisi yang menghadap ujungnya
                val dx = a("adj1", -0.20833); val dy = a("adj2", 0.625); val px = cx + w * dx; val py = cy + h * dy; val q = if (k == "wedgeRectCallout") 0.0 else s * 0.16667; val c = q * (1 - Outline.KAPPA)
                val side = if (abs(dy) >= abs(dx)) (if (dy < 0) 0 else 2) else if (dx > 0) 1 else 3
                val lo = if ((if (side % 2 == 0) dx else dy) > 0) 7.0 / 12 else 2.0 / 12; val hi = lo + 3.0 / 12
                o.move(l + q, t); if (side == 0) o.line(l + w * lo, t).line(px, py).line(l + w * hi, t); o.line(r - q, t); if (q > 0) o.cubic(r - c, t, r, t + c, r, t + q)
                if (side == 1) o.line(r, t + h * lo).line(px, py).line(r, t + h * hi); o.line(r, b - q); if (q > 0) o.cubic(r, b - c, r - c, b, r - q, b)
                if (side == 2) o.line(l + w * hi, b).line(px, py).line(l + w * lo, b); o.line(l + q, b); if (q > 0) o.cubic(l + c, b, l, b - c, l, b - q)
                if (side == 3) o.line(l, t + h * hi).line(px, py).line(l, t + h * lo); o.line(l, t + q); if (q > 0) o.cubic(l, t + c, l + c, t, l + q, t); o.close()
            }
            "wedgeEllipseCallout", "cloudCallout" -> { val px = cx + w * a("adj1", -0.20833); val py = cy + h * a("adj2", 0.625); val g0 = atan2((py - cy) / h, (px - cx) / w) * 180 / PI; o.move(px, py).arc(cx, cy, w / 2, h / 2, g0 + 11, 338.0, true).close() }
            "can", "flowChartMagneticDisk" -> { val q = min(h * 0.25, s * a("adj1", 0.25) / 2); o.move(l, t + q).arc(cx, t + q, w / 2, q, 180.0, 180.0, true).line(r, b - q).arc(cx, b - q, w / 2, q, 0.0, 180.0, true).close(); o.arc(cx, t + q, w / 2, q, 0.0, 180.0) }
            "flowChartDocument" -> o.move(l, t).line(r, t).line(r, b - h * 0.12).cubic(cx + w * 0.2, b - h * 0.25, cx - w * 0.05, b + h * 0.12, l, b - h * 0.05).close()
            "heart" -> { o.move(cx, t + h * 0.25).cubic(cx + w * 0.2, t - h * 0.12, r + w * 0.12, t + h * 0.35, cx, b).cubic(l - w * 0.12, t + h * 0.35, cx - w * 0.2, t - h * 0.12, cx, t + h * 0.25).close() }
            "cloud" -> { val n = 9; fun q(i: Double, z: Double) = (cx + cos(2 * PI * i / n) * w / 2 * z) to (cy + sin(2 * PI * i / n) * h / 2 * z)
                val (x0, y0) = q(0.0, 0.82); o.move(x0, y0); for (i in 0 until n) { val (x1, y1) = q(i + 0.05, 1.2); val (x2, y2) = q(i + 0.95, 1.2); val (x3, y3) = q(i + 1.0, 0.82); o.cubic(x1, y1, x2, y2, x3, y3) }; o.close() }
            "line", "straightConnector1" -> return o.move(l, t).line(r, b) to true
            "bentConnector2" -> return o.move(l, t).line(r, t).line(r, b) to true
            "bentConnector3", "bentConnector4", "bentConnector5" -> { val x = l + w * a("adj1", 0.5); return o.move(l, t).line(x, t).line(x, b).line(r, b) to true }
            "curvedConnector2" -> return o.move(l, t).cubic(cx, t, r, cy, r, b) to true
            "curvedConnector3", "curvedConnector4", "curvedConnector5" -> { val x = l + w * a("adj1", 0.5); return o.move(l, t).cubic((l + x) / 2, t, x, t + h * 0.25, x, cy).cubic(x, b - h * 0.25, (x + r) / 2, b, r, b) to true }
            "leftBracket" -> return o.move(r, t).cubic(l + w * 0.4, t, l, t, l, t + s * 0.1).line(l, b - s * 0.1).cubic(l, b, l + w * 0.4, b, r, b) to true
            "rightBracket" -> return o.move(l, t).cubic(l + w * 0.6, t, r, t, r, t + s * 0.1).line(r, b - s * 0.1).cubic(r, b, l + w * 0.6, b, l, b) to true
            "leftBrace" -> return o.move(r, t).cubic(cx, t, cx, t, cx, t + s * 0.1).line(cx, cy - s * 0.1).cubic(cx, cy, cx, cy, l, cy).cubic(cx, cy, cx, cy, cx, cy + s * 0.1).line(cx, b - s * 0.1).cubic(cx, b, cx, b, r, b) to true
            "rightBrace" -> return o.move(l, t).cubic(cx, t, cx, t, cx, t + s * 0.1).line(cx, cy - s * 0.1).cubic(cx, cy, cx, cy, r, cy).cubic(cx, cy, cx, cy, cx, cy + s * 0.1).line(cx, b - s * 0.1).cubic(cx, b, cx, b, l, b) to true
            "arc" -> { val from = (gd["adj1"] ?: -54.0) * 100000 / 60000; val to = (gd["adj2"] ?: 0.0) * 100000 / 60000; return o.arc(cx, cy, w / 2, h / 2, from, ((to - from) % 360 + 360) % 360) to true }
            else -> o.rect(l, t, r, b)
        }
        return o to false
    }

    private fun custom(g: XmlEl, l: Double, t: Double, w: Double, h: Double): Outline? {
        val o = Outline()
        for (p in g.child("pathLst")?.els ?: return null) {
            val pw = p["w"]?.toDoubleOrNull()?.takeIf { it > 0 } ?: (w * PX); val ph = p["h"]?.toDoubleOrNull()?.takeIf { it > 0 } ?: (h * PX)
            val named = mapOf("l" to 0.0, "t" to 0.0, "r" to pw, "b" to ph, "w" to pw, "h" to ph, "hc" to pw / 2, "vc" to ph / 2, "wd2" to pw / 2, "hd2" to ph / 2)
            fun n(s: String?): Double? = s?.toDoubleOrNull() ?: named[s]
            var x = 0.0; var y = 0.0
            for (c in p.els) {
                val q = c.els.filter { it.local == "pt" }.map { (n(it["x"]) ?: return null) to (n(it["y"]) ?: return null) }
                fun sx(i: Int) = l + q[i].first / pw * w
                fun sy(i: Int) = t + q[i].second / ph * h
                when (c.local) {
                    "moveTo" -> if (q.isNotEmpty()) o.move(sx(0), sy(0)); "lnTo" -> if (q.isNotEmpty()) o.line(sx(0), sy(0))
                    "cubicBezTo" -> if (q.size >= 3) o.cubic(sx(0), sy(0), sx(1), sy(1), sx(2), sy(2))
                    "quadBezTo" -> if (q.size >= 2) { val x0 = l + x / pw * w; val y0 = t + y / ph * h; o.cubic(x0 + (sx(0) - x0) * 2 / 3, y0 + (sy(0) - y0) * 2 / 3, sx(1) + (sx(0) - sx(1)) * 2 / 3, sy(1) + (sy(0) - sy(1)) * 2 / 3, sx(1), sy(1)) }
                    "arcTo" -> { val rw = n(c["wR"]) ?: return null; val rh = n(c["hR"]) ?: return null; val a = (n(c["stAng"]) ?: return null) / 60000; val s = (n(c["swAng"]) ?: return null) / 60000; val cx = x - rw * cos(a * PI / 180); val cy = y - rh * sin(a * PI / 180)
                        o.arc(l + cx / pw * w, t + cy / ph * h, rw / pw * w, rh / ph * h, a, s, true); x = cx + rw * cos((a + s) * PI / 180); y = cy + rh * sin((a + s) * PI / 180) }
                    "close" -> o.close()
                }
                q.lastOrNull()?.let { x = it.first; y = it.second }
            }
        }
        return o.takeIf { it.size > 0 }
    }

    // ---------- tulisan di dalam bentuk ----------

    private class Bit(val s: String, val f: ChartFont, val u: Boolean, val k: Boolean, val w: Double)

    private fun words(tx: XmlEl, e: XmlEl, l: Double, t: Double, r: Double, b: Double) {
        val bp = tx.child("bodyPr"); fun ins(n: String, d: Double) = bp?.get(n)?.toDoubleOrNull()?.div(PX) ?: d
        val x0 = l + ins("lIns", 9.6); val x1 = r - ins("rIns", 9.6); val y0 = t + ins("tIns", 4.8); val y1 = b - ins("bIns", 4.8)
        val lim = if (bp?.get("wrap") == "none") 1e6 else max(6.0, x1 - x0)
        val base = ChartFont(11 / 0.75, e.child("style")?.child("fontRef")?.let { Dml.color(it, th) } ?: (0xFF000000.toInt() or th[1]), false, false, "Calibri")
        val shrink = bp?.child("normAutofit")?.int("fontScale")?.let { it / 100000.0 } ?: 1.0
        class Row(val bits: List<Bit>, val algn: String, val size: Double, val lh: Double)
        val rows = ArrayList<Row>(); var no = 0
        for (p in tx.els) {
            if (p.local != "p") continue
            val pp = p.child("pPr"); val algn = pp?.get("algn") ?: "l"; val sp = pp?.child("lnSpc")?.child("spcPct")?.int("val")?.let { it / 100000.0 } ?: 1.0
            val pf = ChartFont.of(pp?.child("defRPr"), base, th); var cur = ArrayList<Bit>(); var used = 0.0; var big = 0.0
            fun flush(size: Double) { val z = if (big > 0) big else size; rows.add(Row(cur, algn, z, z * 1.22 * sp)); cur = ArrayList(); used = 0.0; big = 0.0 }
            val bullet = pp?.child("buChar")?.get("char") ?: if (pp?.child("buAutoNum") != null) "${++no}." else { no = 0; null }
            var last = pf
            fun put(s: String, f: ChartFont, u: Boolean, k: Boolean) {
                val w = m.width(s, f.size, f.bold, f.italic, f.face)
                if (used + w > lim && cur.isNotEmpty() && s.isNotBlank()) flush(f.size)
                if (cur.isEmpty() && s.isBlank() && rows.isNotEmpty()) return
                cur.add(Bit(s, f, u, k, w)); used += w; big = max(big, f.size)
            }
            if (bullet != null && p.els.any { it.local == "r" }) put("$bullet ", ChartFont.of(p.child("r")?.child("rPr"), pf, th), false, false)
            for (q in p.els) when (q.local) {
                "r", "fld" -> {
                    val rp = q.child("rPr"); var f = ChartFont.of(rp, pf, th); if (shrink != 1.0) f = ChartFont(f.size * shrink, f.argb, f.bold, f.italic, f.face); last = f
                    val u = rp?.get("u").let { it != null && it != "none" }; val k = rp?.get("strike").let { it != null && it != "noStrike" }; val s = q.child("t")?.text.orEmpty().replace("\t", "    ")
                    var i = 0; while (i < s.length) { val sp1 = s.indexOf(' ', i); if (sp1 == i) { put(" ", f, u, k); i++ } else { val end = if (sp1 < 0) s.length else sp1; put(s.substring(i, end), f, u, k); i = end } }
                }
                "br" -> flush(last.size)
            }
            flush(ChartFont.of(p.child("endParaRPr"), last, th).size)
        }
        val total = rows.sumOf { it.lh }; if (rows.all { q -> q.bits.all { it.s.isBlank() } }) return
        var y = when (bp?.get("anchor")) { "ctr" -> (y0 + y1 - total) / 2; "b" -> y1 - total; else -> y0 }
        val inset = if (bp?.on("anchorCtr") == true && lim < 1e5) max(0.0, (x1 - x0 - rows.maxOf { q -> q.bits.dropLastWhile { it.s.isBlank() }.sumOf { it.w } }) / 2) else 0.0
        out.clip(l, if (bp?.get("vertOverflow") == "overflow" || bp?.get("vertOverflow") == null) min(t, y) - 1 else t, r, if (bp?.get("vertOverflow") == "clip") b else max(b, y + total) + 1) {
            for (q in rows) {
                val ww = q.bits.dropLastWhile { it.s.isBlank() }.sumOf { it.w }
                var x = when (q.algn) { "ctr" -> (x0 + x1 - ww) / 2; "r" -> x1 - ww - inset; else -> x0 + inset }; val by = y + q.lh / 2 + q.size * 0.3
                // potongan bergaya sama digabung supaya jarak hurufnya wajar
                var i = 0
                while (i < q.bits.size) { val a = q.bits[i]; val sb = StringBuilder(a.s); var w = a.w; var j = i + 1; while (j < q.bits.size && q.bits[j].f === a.f && q.bits[j].u == a.u && q.bits[j].k == a.k) { sb.append(q.bits[j].s); w += q.bits[j].w; j++ }
                    if (sb.isNotBlank()) out.ops.add(Scene.Text(sb.toString(), x, by, a.f.size, a.f.argb, a.f.bold, a.f.italic, a.f.face, 0, 0.0, a.u, a.k)); x += w; i = j }
                y += q.lh
            }
        }
    }
}
