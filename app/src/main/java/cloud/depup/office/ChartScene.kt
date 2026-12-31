package cloud.depup.office

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tata letak grafik Excel → [Scene] (murni, tanpa Android). Aturannya meniru Excel: skala sumbu otomatis, jarak batang,
 * warna bawaan, letak legenda & judul, label kategori yang dibungkus/dimiringkan/dilompati saat sempit.
 *
 * Bergerak: [grow] 0..1 = grafik tumbuh saat pertama tampil; [was] + [t] = nilai lama mengalir ke nilai baru (skala
 * sumbunya ikut mengalir, jadi tidak ada yang meloncat).
 */
internal class ChartScene private constructor(
    private val s: ChartSpec, private val goal: ChartData, private val was: ChartData?, private val t: Double, private val grow: Double,
    private val w: Double, private val h: Double, private val m: TextMeter, private val focus: Scene.Spot?, private val still: Boolean
) {
    companion object {
        /** [still] = potongan yang disorot tidak ditarik keluar, hanya yang lain yang meredup (letaknya harus tetap seperti hasilnya). */
        fun build(s: ChartSpec, d: ChartData, w: Double, h: Double, m: TextMeter, grow: Double = 1.0, was: ChartData? = null, t: Double = 1.0, focus: Scene.Spot? = null, still: Boolean = false): Scene =
            ChartScene(s, d, was?.takeIf { t < 1.0 && d.near(it) }, t, grow, max(w, 1.0), max(h, 1.0), m, focus, still).run()

        private const val LINE = 1.22
        private const val LAG = 0.35
        private val PCT = ChartData.code("0%")
        /** Langkah "bulat" terkecil (1, 2, 5 × 10ⁿ) yang ≥ [x]. */
        fun nice(x: Double): Double {
            if (x <= 0 || x.isNaN() || x.isInfinite()) return 1.0
            val p = 10.0.pow(floor(Math.log10(x) + 1e-9)); val f = x / p
            return p * (if (f <= 1 + 1e-9) 1.0 else if (f <= 2 + 1e-9) 2.0 else if (f <= 5 + 1e-9) 5.0 else 10.0)
        }
    }

    private class Span(val min: Double, val max: Double, val step: Double, val log: Double?) {
        val ticks: List<Double> by lazy {
            if (log != null) generateSequence(min) { it * log }.takeWhile { it <= max * 1.0001 }.take(60).toList()
            else { val out = ArrayList<Double>(); val n = floor((max - min) / step + 1e-6).toInt().coerceIn(0, 400); for (i in 0..n) { val v = min + i * step; out.add(if (abs(v) < step * 1e-9) 0.0 else v) }; out }
        }
        fun at(v: Double): Double = if (log != null) (ln(max(v, 1e-300)) - ln(min)) / (ln(max) - ln(min)) else (v - min) / (max - min)
        fun mix(o: Span, t: Double) = if (log != null || o.log != null) this else Span(o.min + (min - o.min) * t, o.max + (max - o.max) * t, step, null).also { n -> n.fixed = ticks }
        var fixed: List<Double>? = null
        val marks get() = fixed ?: ticks
    }
    private class Box(var l: Double, var t: Double, var r: Double, var b: Double) { val w get() = r - l; val h get() = b - t }

    private val d = if (was != null) goal.mix(was, t) else goal
    private val sc = Scene(w, h)
    private val all = s.series
    private var base = 0
    private fun wide(x: String, f: ChartFont) = m.width(x, f.size, f.bold, f.italic, f.face)
    private fun text(x: String, px: Double, py: Double, f: ChartFont, align: Int = 0, turn: Double = 0.0, argb: Int = f.argb) { if (x.isNotEmpty()) sc.ops.add(Scene.Text(x, px, py, f.size, argb, f.bold, f.italic, f.face, align, turn)) }
    private fun ease(x: Double) = 1 - (1 - x.coerceIn(0.0, 1.0)).pow(3)
    /** Kemajuan titik ke-[i] dari [n]: bergelombang dari kiri ke kanan. */
    private fun step(i: Int, n: Int) = if (grow >= 1) 1.0 else ease((grow - LAG * i / max(1, n - 1)) / (1 - LAG))
    private fun fade(argb: Int): Int { if (grow >= 1) return argb; val a = ((grow - 0.55) / 0.45).coerceIn(0.0, 1.0); return (((argb ushr 24) * a).toInt() shl 24) or (argb and 0xFFFFFF) }

    private fun run(): Scene {
        val ln = s.line ?: Pen(0xFFD0D0D0.toInt(), 1.0); val in2 = if (ln.none) 0.0 else ln.width / 2
        sc.area(if (s.rounded) Outline().round(in2, in2, w - in2, h - in2, min(w, h) * 0.05) else Outline().rect(in2, in2, w - in2, h - in2), s.fill ?: Ink.of(s.th[0]), ln)
        if (w < 36 || h < 28) return sc      // sudah terlalu kecil untuk isi apa pun
        val room = Box(8.0, 8.0, w - 8, h - 8)
        title(room); legend(room)
        room.r = max(room.r, room.l + 1); room.b = max(room.b, room.t + 1)
        val g = s.groups.first { it.series.isNotEmpty() }
        when (g.type) {
            ChartSpec.PIE -> pie(room)
            ChartSpec.RADAR -> radar(room)
            else -> plane(room)
        }
        return sc
    }

    // ---------- judul & legenda ----------

    private fun wrap(x: String, f: ChartFont, lim: Double, most: Int): List<String> {
        val out = ArrayList<String>()
        for (p in x.split('\n')) {
            var line = ""
            for (q in p.split(' ')) { val c = if (line.isEmpty()) q else "$line $q"; if (line.isEmpty() || wide(c, f) <= lim) line = c else { out.add(line); line = q } }
            out.add(line)
        }
        if (out.size > most) { val cut = out.subList(0, most).toMutableList(); cut[most - 1] = cut[most - 1] + " …"; out.clear(); out.addAll(cut) }
        return out.map { short(it, f, lim) }
    }
    private fun short(x: String, f: ChartFont, lim: Double): String {
        if (wide(x, f) <= lim) return x
        var lo = 0; var hi = x.length
        while (lo < hi) { val k = (lo + hi + 1) / 2; if (wide(x.substring(0, k) + "…", f) <= lim) lo = k else hi = k - 1 }
        return x.substring(0, lo).trimEnd() + "…"
    }

    private fun title(room: Box) {
        val one = all.size == 1
        val tt = s.title; val x = if (tt != null) d.title ?: (if (one && all[0].name != null) d.names[0] else "Judul grafik") else if (s.autoTitle && one && all[0].name != null) d.names[0] else return
        val f = tt?.font ?: ChartFont(s.font.size * 1.8, s.font.argb, true, false, s.font.face)
        val lines = wrap(x, f, w * 0.86, 3); val hh = lines.size * f.size * LINE
        val at = tt?.at; val left = at?.get(0)?.takeUnless { it.isNaN() }; val top = at?.get(1)?.takeUnless { it.isNaN() }?.let { it * h } ?: room.t
        val wd = lines.maxOf { wide(it, f) }; val cx = if (left != null) left * w + wd / 2 + 6 else w / 2
        lines.forEachIndexed { i, q -> text(q, cx, top + f.size * 0.9 + i * f.size * LINE, f, 1) }
        sc.zones.add(Scene.Zone(Scene.TITLE, cx - wd / 2, top, cx + wd / 2, top + hh))
        if (tt?.over != true) room.t = max(room.t, top + hh + 5)
    }

    private class Key(val name: String, val fill: Ink?, val line: Pen?, val mark: ChartMark?, val long: Boolean)

    private fun keys(): List<Key> {
        val hide = s.legend?.hide.orEmpty()
        val solo = s.groups.filter { it.series.isNotEmpty() }.let { it.size == 1 && it[0].vary && (it[0].series.size == 1 || it[0].type == ChartSpec.PIE) && it[0].type != ChartSpec.LINE && it[0].type != ChartSpec.AREA }
        if (solo) { val q = all[0]; return (0 until (d.v.firstOrNull()?.size ?: 0)).filter { it !in hide }.map { i -> Key(d.cats.getOrElse(i) { "" }, fill(q, i, true), pen(q, i), null, false) } }
        val out = ArrayList<Key>(); var k = 0
        for (g in s.groups) {
            val part = g.series.map { q ->
                val i = k++; val thin = g.type == ChartSpec.LINE || g.type == ChartSpec.SCATTER || (g.type == ChartSpec.RADAR && !g.radarFill)
                q.index to Key(d.names[i], if (thin) null else fill(q, -1, false), if (thin) stroke(q) else pen(q, -1), if (thin) mark(q, g) else null, thin)
            }.filter { it.first !in hide }.map { it.second }
            out.addAll(if (g.stack != ChartSpec.PLAIN && !g.flat && s.legend?.pos in setOf("r", "l", "tr")) part.reversed() else part)
        }
        for ((i, q) in all.withIndex()) for ((kind, p) in q.trend) out.add(Key((if (kind.startsWith("movingAvg")) "Rata-rata bergerak (" else if (kind.startsWith("linear")) "Linear (" else "Tren (") + d.names[i] + ")", null, p, null, true))
        return out
    }

    private fun legend(room: Box) {
        val lg = s.legend ?: return; val list = keys(); if (list.isEmpty()) return
        val f = lg.font; val lh = f.size * 1.5
        val box = f.size * 0.6; val long = list.any { it.long }; val kw = if (long) f.size * 2.2 else box; val gap = f.size * 0.4; val sp = f.size * 1.1
        fun draw(k: Key, x: Double, cy: Double, lim: Double) {
            if (k.long) { sc.line(x, cy, x + kw, cy, k.line); k.mark?.let { dot(it, x + kw / 2, cy, 1.0, k.line?.argb ?: 0) } }
            else { val o = (kw - box) / 2; sc.area(Outline().rect(x + o, cy - box / 2, x + o + box, cy + box / 2), k.fill, k.line) }
            text(short(k.name, f, lim), x + kw + gap, cy + f.size * 0.32, f)
        }
        val at = lg.at; val side = lg.pos == "r" || lg.pos == "l" || lg.pos == "tr"
        val big = list.maxOf { wide(it.name, f) }
        if (side) {
            val lim = min(big, w * 0.38 - kw - gap); val ww = kw + gap + lim
            val fit = max(1, min(list.size, floor((room.h) / lh).toInt()))
            val y0 = at?.get(1)?.takeUnless { it.isNaN() }?.let { it * h } ?: if (lg.pos == "tr") room.t else room.t + (room.h - fit * lh) / 2
            val x0 = at?.get(0)?.takeUnless { it.isNaN() }?.let { it * w + 3 } ?: if (lg.pos == "l") room.l + 2 else room.r - ww - 2
            for (i in 0 until fit) draw(list[i], x0, y0 + lh * (i + 0.5), lim)
            sc.zones.add(Scene.Zone(Scene.LEGEND, x0, y0, x0 + ww, y0 + lh * fit))
            if (!lg.over) if (lg.pos == "l") room.l = max(room.l, x0 + ww + 8) else room.r = min(room.r, x0 - 10)
            return
        }
        // mendatar: mengalir ke baris berikutnya bila tidak muat
        val span = at?.get(2)?.takeUnless { it.isNaN() }?.let { it * w } ?: room.w
        val lim = min(big, span - kw - gap - 4)
        val rows = ArrayList<ArrayList<Pair<Key, Double>>>(); var cur = ArrayList<Pair<Key, Double>>(); var used = 0.0
        for (k in list) { val q = kw + gap + min(wide(k.name, f), lim); if (cur.isNotEmpty() && used + sp + q > span) { rows.add(cur); cur = ArrayList(); used = 0.0 }; used += q + if (cur.isEmpty()) 0.0 else sp; cur.add(k to q) }
        rows.add(cur)
        val fit = min(rows.size, max(1, floor(h * 0.3 / lh).toInt())); val hh = fit * lh
        val y0 = at?.get(1)?.takeUnless { it.isNaN() }?.let { it * h } ?: if (lg.pos == "t") room.t else room.b - hh
        val left = at?.get(0)?.takeUnless { it.isNaN() }?.let { it * w } ?: room.l
        for (i in 0 until fit) { var x = left + (span - rows[i].sumOf { it.second } - sp * (rows[i].size - 1)) / 2; for ((k, q) in rows[i]) { draw(k, x, y0 + lh * (i + 0.5), lim); x += q + sp } }
        rows.take(fit).maxOf { r -> r.sumOf { it.second } + sp * (r.size - 1) }.let { q -> sc.zones.add(Scene.Zone(Scene.LEGEND, left + (span - q) / 2, y0, left + (span + q) / 2, y0 + hh)) }
        if (!lg.over) if (lg.pos == "t") room.t = max(room.t, y0 + hh + 5) else room.b = min(room.b, y0 - 5)
    }

    // ---------- gaya seri ----------

    private fun fill(q: ChartSeries2, i: Int, vary: Boolean): Ink = q.points[i]?.first ?: (if (vary && i >= 0) null else q.fill) ?: if (vary && i >= 0) q.fill?.takeIf { q.points.isEmpty() } ?: Ink(ChartSpec.auto(i, s.th)) else Ink(ChartSpec.auto(q.index, s.th))
    private fun pen(q: ChartSeries2, i: Int): Pen? = q.points[i]?.second ?: q.line
    private fun stroke(q: ChartSeries2): Pen = q.line ?: Pen(ChartSpec.auto(q.index, s.th), 3.0, null, true)
    private fun mark(q: ChartSeries2, g: ChartGroup): ChartMark? {
        val k = q.mark?.kind ?: if (g.marks) "auto" else return null
        if (k == "none") return null
        val c = q.line?.takeUnless { it.none }?.argb ?: q.fill?.takeUnless { it.none }?.argb ?: ChartSpec.auto(q.index, s.th)
        return ChartMark(if (k == "auto") AUTO[q.index % AUTO.size] else k, q.mark?.size ?: 6.7, q.mark?.fill ?: Ink(c), q.mark?.line ?: Pen(c, 1.0))
    }
    private val AUTO = listOf("circle", "square", "diamond", "triangle", "x", "star", "circle", "plus", "dash")

    private fun dot(k: ChartMark, x: Double, y: Double, z: Double, argb: Int) {
        val r = k.size / 2 * z; if (r < 0.2) return
        val p = Outline(); var open = false
        when (k.kind) {
            "square" -> p.rect(x - r, y - r, x + r, y + r)
            "diamond" -> p.move(x, y - r).line(x + r, y).line(x, y + r).line(x - r, y).close()
            "triangle" -> p.move(x, y - r).line(x + r, y + r).line(x - r, y + r).close()
            "x", "star", "plus" -> { open = true; if (k.kind != "plus") p.move(x - r, y - r).line(x + r, y + r).move(x + r, y - r).line(x - r, y + r); if (k.kind != "x") p.move(x, y - r).line(x, y + r); if (k.kind == "plus") p.move(x - r, y).line(x + r, y) }
            "dash" -> p.rect(x - r, y - r / 4, x + r, y + r / 4)
            "dot" -> p.rect(x - r / 2, y - r / 4, x + r / 2, y + r / 4)
            else -> p.oval(x - r, y - r, x + r, y + r)
        }
        sc.area(p, if (open) null else k.fill, k.line ?: Pen(argb, 1.0))
    }

    /** Label data (boleh beberapa baris). [up] = letak bloknya: −1 di atas titik, 0 di tengah, 1 di bawah. */
    private fun note(x: String, px: Double, y: Double, f: ChartFont, align: Int, up: Int = 0) {
        val l = x.split('\n'); val lh = f.size * 1.1; val y0 = y - (l.size - 1) * lh * (if (up < 0) 1.0 else if (up == 0) 0.5 else 0.0)
        l.forEachIndexed { i, q -> text(q.trim(), px, y0 + i * lh, f, align, argb = fade(f.argb)) }
    }

    private fun label(l: ChartLabels, si: Int, i: Int, v: Double, share: Double): String {
        val out = ArrayList<String>(4)
        if (l.name) out.add(d.names[si]); if (l.cat) out.add(d.cats.getOrElse(i) { "" })
        if (l.value && !v.isNaN()) out.add(l.fmt?.let { ChartData.show(v, it) } ?: d.fmt[si]?.show?.invoke(v) ?: NumFmt.general(v))
        if (l.percent && !share.isNaN()) out.add(ChartData.show(share, l.fmt?.takeIf { '%' in it } ?: "0%"))
        return out.filter { it.isNotEmpty() }.joinToString(l.sep)
    }

    // ---------- lingkaran & donat ----------

    private fun pie(room: Box) {
        val g = s.groups.first { it.series.isNotEmpty() }; val at = s.plotAt
        val area = if (at != null && at.none { it.isNaN() }) Box(at[0] * w, at[1] * h, (at[0] + at[2]) * w, (at[1] + at[3]) * h) else room
        val outer = g.series.any { q -> q.labels?.let { it.pos == "outEnd" || ((it.pos.isEmpty() || it.pos == "bestFit") && g.hole == 0.0) } == true }
        val pop = g.series.maxOf { q -> q.burst.values.maxOrNull() ?: 0.0 }
        val pad = if (outer && at == null) (g.series.mapNotNull { it.labels?.font?.size }.maxOrNull() ?: 12.0) * 1.7 else 3.0
        val r = max(4.0, (min(area.w, area.h) / 2 - pad) / (1 + pop)); val cx = (area.l + area.r) / 2; val cy = (area.t + area.b) / 2
        val rings = if (g.hole > 0) g.series.size else 1; val r0 = r * g.hole; val band = (r - r0) / rings
        val later = ArrayList<() -> Unit>()
        for (k in 0 until rings) {
            val q = g.series[k]; val v = d.v[k].map { if (it.isNaN()) 0.0 else abs(it) }; val sum = v.sum(); if (sum <= 0) continue
            val ri = if (g.hole > 0) r0 + band * k else 0.0; val ro = if (g.hole > 0) ri + band else r
            var a = g.from - 90; val open = if (grow >= 1) 1.0 else ease(grow)
            for (i in v.indices) {
                val full = v[i] / sum * 360; val sw = full * open; if (sw <= 0) { continue }
                val mid = (a + sw / 2) * PI / 180; val out = (q.burst[i] ?: q.burst[-1] ?: 0.0) * r * open; val hit = focus != null && focus.series == k && focus.point == i; val lift = if (hit && !still) r * 0.045 else 0.0
                val ox = cx + cos(mid) * (out + lift); val oy = cy + sin(mid) * (out + lift)
                val p = Outline()
                if (sw >= 359.99) { p.oval(ox - ro, oy - ro, ox + ro, oy + ro); if (ri > 0) p.arc(ox, oy, ri, ri, 360.0, -360.0).close() }
                else if (ri > 0) p.arc(ox, oy, ro, ro, a, sw).arc(ox, oy, ri, ri, a + sw, -sw, true).close()
                else p.move(ox, oy).arc(ox, oy, ro, ro, a, sw, true).close()
                sc.area(p, fill(q, i, g.vary).let { if (still && focus != null && focus.point >= 0 && !hit) soft(it) else it }, pen(q, i) ?: Pen((0xFF shl 24) or s.th[0], 1.0))
                val rm = if (ri > 0) (ri + ro) / 2 else ro * 0.62
                sc.spots.add(Scene.Spot(k, i, ox + cos(mid) * rm - 3, oy + sin(mid) * rm - 3, ox + cos(mid) * rm + 3, oy + sin(mid) * rm + 3))
                val lb = q.labels
                if (lb != null && v[i] > 0) {
                    val x = label(lb, k, i, d.v[k][i], v[i] / sum); val f = lb.font; val ww = x.split('\n').maxOf { wide(it, f) }
                    val arc = full * PI / 180 * ro * 0.72
                    val inside = ri > 0 || lb.pos == "ctr" || lb.pos == "inEnd" || lb.pos != "outEnd" && arc > ww * 0.95 && ro > ww * 1.35
                    val rr = if (ri > 0) (ri + ro) / 2 else if (lb.pos == "ctr") ro * 0.5 else if (inside) ro * 0.72 else ro + f.size * 0.55
                    val lx = ox + cos(mid) * rr; val ly = oy + sin(mid) * rr
                    val rows = x.count { it == '\n' }
                    later.add { note(x, if (inside) lx else lx + cos(mid) * ww * 0.02, ly + f.size * 0.32 + if (inside) 0.0 else sin(mid) * f.size * (0.25 + rows * 0.55), f, if (inside || abs(cos(mid)) < 0.25) 1 else if (cos(mid) > 0) 0 else 2) }
                }
                a += sw
            }
        }
        later.forEach { it() }
    }

    // ---------- radar ----------

    private fun radar(room: Box) {
        val g = s.groups.first { it.series.isNotEmpty() }; val n = max(3, d.points); val va = g.axes.mapNotNull { s.axes[it] }.firstOrNull { it.kind == ChartAxis_VAL } ?: PLAIN_AXIS
        val ca = g.axes.mapNotNull { s.axes[it] }.firstOrNull { it.kind != ChartAxis_VAL }; val f = ca?.font ?: s.font
        val r = max(6.0, min(room.w, room.h) / 2 - f.size * 1.6); val cx = (room.l + room.r) / 2; val cy = (room.t + room.b) / 2
        fun span(x: ChartData) = range(va, x.v.flatMap { it.toList() }.filter { !it.isNaN() }, r, true, false, d.fmt.firstOrNull())
        val sp = was?.let { span(goal).mix(span(it), t) } ?: span(goal)
        fun px(i: Int, q: Double) = cx + r * q * sin(2 * PI * i / n)
        fun py(i: Int, q: Double) = cy - r * q * cos(2 * PI * i / n)
        val pen = va.grid ?: Pen(0xFFD9D9D9.toInt(), 1.0)
        for (k in sp.marks) { val q = sp.at(k); if (q > 1.001 || q < 0) continue; val p = Outline().move(px(0, q), py(0, q)); for (i in 1 until n) p.line(px(i, q), py(i, q)); sc.area(p.close(), null, pen) }
        if (!va.gone && va.line?.none != true) for (i in 0 until n) sc.line(cx, cy, px(i, 1.0), py(i, 1.0), va.line)
        val open = if (grow >= 1) 1.0 else ease(grow)
        g.series.forEachIndexed { k, q ->
            val p = Outline(); var on = false; val v = d.v[k]
            for (i in 0 until n) { val a = v.getOrElse(i) { Double.NaN }; if (a.isNaN()) continue; val z = sp.at(a).coerceIn(0.0, 1.0) * open; if (on) p.line(px(i, z), py(i, z)) else p.move(px(i, z), py(i, z)); on = true; sc.spots.add(Scene.Spot(k, i, px(i, z), py(i, z), px(i, z), py(i, z))) }
            if (on) sc.area(p.close(), if (g.radarFill) fill(q, -1, false).let { if (dim(k)) soft(it) else it } else null, if (g.radarFill) q.line else stroke(q).let { if (dim(k)) soft(it) else it })
            mark(q, g)?.let { mk -> for (i in 0 until n) { val a = v.getOrElse(i) { Double.NaN }; if (!a.isNaN()) { val z = sp.at(a).coerceIn(0.0, 1.0) * open; dot(mk, px(i, z), py(i, z), open, stroke(q).argb) } } }
        }
        if (!va.gone && va.labels != "none") for (k in sp.marks) { val q = sp.at(k); if (q in 0.0..1.001) text(num(va, k, d.fmt.firstOrNull()), cx - 5, cy - r * q + va.font.size * 0.32, va.font, 2) }
        for (i in 0 until min(n, d.cats.size)) { val c = sin(2 * PI * i / n); text(short(d.cats[i], f, room.w * 0.3), px(i, 1.0) + c * 6, py(i, 1.0) + f.size * 0.32 - cos(2 * PI * i / n) * f.size * 0.85, f, if (abs(c) < 0.1) 1 else if (c > 0) 0 else 2) }
    }

    // ---------- bidang bersumbu ----------

    private val ChartAxis_VAL = ChartSpec.VAL
    private val PLAIN_AXIS = ChartAxis("", ChartSpec.VAL, 'l', null, null, null, null, false, true, null, true, "nextTo", null, null, null, s.font, null, null, null, "autoZero", null, true, 0, "none", 1.0, null)

    private fun num(a: ChartAxis, v0: Double, own: ChartData.Fmt? = null): String { val v = if (a.unit == 1.0) v0 else v0 / a.unit; return if (a.linked && own != null) own.show(v) else ChartData.show(v, a.fmt) }

    /** Skala otomatis Excel: mulai dari nol kecuali datanya rapat di atas; ruang 5% di ujung. */
    private fun range(a: ChartAxis, v: List<Double>, len: Double, zero: Boolean, across: Boolean, code: ChartData.Fmt? = null): Span {
        val hi0 = v.maxOrNull() ?: 1.0; val lo0 = v.minOrNull() ?: 0.0
        if (a.log != null) {
            val lo = a.min ?: a.log.pow(floor(ln(max(v.filter { it > 0 }.minOrNull() ?: 1.0, 1e-12)) / ln(a.log) + 1e-9)); val hi = a.max ?: a.log.pow(ceil(ln(max(hi0, 1e-12)) / ln(a.log) - 1e-9))
            return Span(max(lo, 1e-12), max(hi, max(lo, 1e-12) * a.log), 1.0, a.log)
        }
        var lo = lo0; var hi = hi0
        if (lo >= 0) lo = if (zero || hi <= 0 || (hi - lo) / hi > 1 / 6.0) 0.0 else lo - (hi - lo) / 2
        else if (hi <= 0) hi = if (zero || (hi - lo) / -lo > 1 / 6.0) 0.0 else hi + (hi - lo) / 2
        val gap = 0.05 * (hi - lo)
        if (hi > 0 && hi == hi0) hi += gap; if (lo < 0 && lo == lo0) lo -= gap
        lo = a.min ?: lo; hi = a.max ?: hi
        if (hi <= lo) { if (a.max == null) hi = lo + (if (lo == 0.0) 1.0 else abs(lo) * 0.1) else lo = hi - 1 }
        val e = 1e-9
        fun low(z: Double) = a.min ?: (floor(lo / z + e) * z)
        fun high(z: Double) = a.max ?: (ceil(hi / z - e) * z)
        a.major?.takeIf { (hi - lo) / it <= 200 }?.let { return Span(low(it), high(it), it, null) }
        // langkah bulat terkecil yang labelnya masih berjarak: setinggi tulisan (tegak) atau selebar tulisannya (mendatar)
        val f = a.font; var step = nice((hi - lo) / 12)
        repeat(8) {
            val l = low(step); val r = high(step)
            val need = if (across) max(wide(num(a, l, code), f), wide(num(a, r, code), f)) + f.size * 0.7 else f.size * 1.85
            if (len * step / (r - l) >= need || step >= hi - lo) return Span(l, r, step, null)
            step = nice(step * 1.01)
        }
        return Span(low(step), high(step), step, null)
    }

    /** Nilai per kelompok yang menentukan skala sumbunya (tumpukan dijumlahkan). */
    private fun extent(g: ChartGroup, x: ChartData, first: Int): List<Double> {
        val rows = g.series.indices.map { x.v[first + it] }
        if (g.stack == ChartSpec.PERCENT) return listOf(if (rows.any { r -> r.any { it < 0 } }) -1.0 else 0.0, 1.0)
        if (g.stack == ChartSpec.STACK) {
            val n = rows.maxOfOrNull { it.size } ?: 0; val out = ArrayList<Double>()
            for (i in 0 until n) if (g.type == ChartSpec.BAR) { out.add(rows.sumOf { max(0.0, it.getOrElse(i) { 0.0 }.nz()) }); out.add(rows.sumOf { min(0.0, it.getOrElse(i) { 0.0 }.nz()) }) }
            else { var c = 0.0; for (r in rows) { c += r.getOrElse(i) { 0.0 }.nz(); out.add(c) } }
            return out
        }
        return rows.flatMap { r -> r.filter { !it.isNaN() } }
    }
    private fun Double.nz() = if (isNaN()) 0.0 else this

    private class Axis2(val a: ChartAxis, val up: Boolean) { lateinit var span: Span; var code: ChartData.Fmt? = null }

    private fun plane(room: Box) {
        val groups = ArrayList<Triple<ChartGroup, Int, Int>>(); var k = 0
        for (g in s.groups) { if (g.series.isNotEmpty() && g.type != ChartSpec.PIE && g.type != ChartSpec.RADAR) groups.add(Triple(g, k, groups.size)); k += g.series.size }
        val flat = groups.any { it.first.flat }
        val scat = groups.first().first.type.let { it == ChartSpec.SCATTER || it == ChartSpec.BUBBLE }
        // sumbu nilai per kelompok; sumbu kategori (atau X) bersama
        val vals = LinkedHashMap<String, Axis2>(); val xs = LinkedHashMap<String, ChartAxis>()
        val own = groups.map { (g, _, _) ->
            val ax = g.axes.mapNotNull { s.axes[it] }
            val v = if (scat || g.type == ChartSpec.SCATTER || g.type == ChartSpec.BUBBLE) ax.lastOrNull { it.kind == ChartSpec.VAL } else ax.firstOrNull { it.kind == ChartSpec.VAL }
            val c = ax.firstOrNull { it !== v }
            val va = v ?: PLAIN_AXIS; val ca = c ?: ChartAxis("-", ChartSpec.CAT, if (flat) 'l' else 'b', null, null, null, null, false, true, null, true, "nextTo", null, null, null, s.font, null, null, null, "autoZero", null, true, 0, "none", 1.0, null)
            vals.getOrPut(va.id) { Axis2(va, !flat) }; xs.getOrPut(ca.id) { ca }
            va to ca
        }
        for ((id, x) in vals) x.code = groups.withIndex().firstOrNull { own[it.index].first.id == id }?.let { (_, g) -> if (g.first.stack == ChartSpec.PERCENT) PCT else d.fmt[g.second] }
        val at = s.plotAt?.takeIf { p -> p.none { it.isNaN() } }
        val box = if (at != null) Box(at[0] * w, at[1] * h, min(w, (at[0] + at[2]) * w), min(h, (at[1] + at[3]) * h)) else Box(room.l, room.t, room.r, room.b)

        fun spans(b: Box) {
            for ((id, x) in vals) {
                val mine = groups.filter { own[it.third].first.id == id }
                val len = if (x.up) b.h else b.w
                fun of(dd: ChartData): Span {
                    val v = mine.flatMap { extent(it.first, dd, it.second) }
                    if (mine.all { it.first.stack == ChartSpec.PERCENT }) { val z = range(x.a, listOf(v.min() * 0.95, 0.95), len, true, !x.up, x.code); return if (z.max > 1.0 && x.a.max == null && z.min < 1.0) Span(z.min, 1.0, z.step, null) else z }
                    return range(x.a, v, len, mine.any { it.first.stack != ChartSpec.PLAIN || it.first.type == ChartSpec.AREA }, !x.up, x.code)
                }
                x.span = was?.let { of(goal).mix(of(it), t) } ?: of(goal)
            }
        }
        val xa = own.first().second
        fun xRange(b: Box): Span? {
            if (!scat) return null
            fun of(dd: ChartData): Span { val v = groups.flatMap { g -> g.first.series.indices.flatMap { i -> xOf(dd, g.second + i).filter { !it.isNaN() } } }; return range(xa, v, b.w, false, true, null) }
            return was?.let { of(goal).mix(of(it), t) } ?: of(goal)
        }
        val n = max(1, max(d.points, if (scat) 1 else d.cats.size.coerceAtMost(max(d.points, 1))))

        // ruang label sumbu: hitung dua kali (skala bergantung panjang sumbu, panjang bergantung lebar label)
        val plot = Box(box.l, box.t, box.r, box.b); var cat: CatText? = null; var xs2: Span? = null
        val bottom = xs.values.firstOrNull { !it.gone && (it.pos == 'b' || it.pos == 't') }
        repeat(2) {
            spans(plot); xs2 = xRange(plot)
            if (at != null && s.plotInner) { cat = if (scat) null else catText(xa, n, if (flat) plot.h else plot.w, flat, max(20.0, if (flat) plot.l - 6 else h - plot.b - 4)); return@repeat }
            val b = Box(box.l, box.t, box.r, box.b)
            // judul sumbu
            for (a in s.axes.values) if (!a.gone || a.title != null) a.title?.let { tt -> if (tt.over) return@let; val q = tt.font.size * LINE + 4; when (a.pos) { 'l' -> b.l += q; 'r' -> b.r -= q; 't' -> b.t += q; else -> b.b -= q } }
            // satuan di ujung atas sumbunya butuh sebaris tempat, juga bila grafiknya tanpa judul
            for (x in vals.values) if (x.a.unitName != null && !x.a.gone) if (x.up) b.t = max(b.t + x.a.font.size * 0.4, x.a.font.size * 1.9)
            for (x in vals.values) if (!x.a.gone && x.a.labels != "none") {
                val f = x.a.font
                if (x.up) { val q = x.span.marks.maxOf { wide(num(x.a, it, x.code), f) } + 9; if (onLeft(x.a)) b.l += q else b.r -= q; b.t = max(b.t, box.t + f.size * 0.45); b.b = min(b.b, box.b - f.size * 0.45) }
                else { val q = f.size * LINE + 5; if (x.a.pos == 't') b.t += q else b.b -= q; b.r = min(b.r, box.r - wide(num(x.a, x.span.max, x.code), f) / 2) }
            }
            if (scat) { if (!xa.gone && xa.labels != "none") { b.b -= xa.font.size * LINE + 5; b.r = min(b.r, box.r - wide(num(xa, xs2!!.max), xa.font) / 2) } }
            else if (!xa.gone && xa.labels != "none") {
                cat = catText(xa, n, if (flat) b.h else b.w, flat, if (flat) box.w * 0.4 else box.h * 0.42)
                if (flat) { if (xa.pos == 'r') b.r -= cat!!.need else b.l += cat!!.need } else if (xa.pos == 't') b.t += cat!!.need else b.b -= cat!!.need
                // label miring menjulur ke kiri: jangan sampai terpotong tepi grafik
                if (!flat && cat!!.turn < 0) { val k = cos(cat!!.turn * PI / 180); val bw = b.w / n; var out = 0.0; for (i in 0 until min(n, 6) step cat!!.every) out = max(out, wide(cat!!.lines[i][0], xa.font) * k - bw * (i + 0.5) - (b.l - box.l)); b.l += min(out, box.w * 0.25) }
            } else cat = null
            if (b.w < 12) { b.l = box.l; b.r = box.r }; if (b.h < 12) { b.t = box.t; b.b = box.b }
            plot.l = b.l; plot.t = b.t; plot.r = max(b.r, b.l + 1); plot.b = max(b.b, b.t + 1)
        }
        spans(plot); xs2 = xRange(plot)

        // letak
        fun vPos(x: Axis2, v: Double): Double { val q = x.span.at(v).let { if (x.a.reverse) 1 - it else it }; return if (x.up) plot.b - q * plot.h else plot.l + q * plot.w }
        val between = scat || groups.any { it.first.type == ChartSpec.BAR } || own.any { it.first.between }
        val days = if (xa.kind == ChartSpec.DATE && !scat) dates() else null
        val slots = days?.let { it.maxOrNull()!! + 1 } ?: n.toDouble()
        val catLen = if (flat) plot.h else plot.w; val band = if (between) catLen / slots else if (slots > 1) catLen / (slots - 1) else catLen
        fun cPos(i: Int): Double {      // titik tengah kategori
            var q = (days?.getOrNull(i) ?: i.toDouble()); q = if (between) (q + 0.5) * band else if (slots > 1) q * band else catLen / 2
            if (xa.reverse) q = catLen - q
            return if (flat) plot.b - q else plot.l + q
        }
        fun xPos(v: Double): Double { val q = xs2!!.at(v).let { if (xa.reverse) 1 - it else it }; return plot.l + q * plot.w }

        // label sumbu bisa disentuh: di kiri (kanan) dan di bawah bidangnya
        sc.zones.add(Scene.Zone(if (flat) Scene.CATS else Scene.VALUES, box.l, plot.t, plot.l - 2, plot.b)); sc.zones.add(Scene.Zone(if (flat) Scene.VALUES else Scene.CATS, plot.l, plot.b + 2, plot.r, box.b))
        if (plot.r < box.r - 12) sc.zones.add(Scene.Zone(Scene.VALUES, plot.r + 2, plot.t, box.r, plot.b))
        // latar & garis bantu
        sc.area(Outline().rect(plot.l, plot.t, plot.r, plot.b), s.plotFill, s.plotLine)
        fun grid(x: Axis2, pen: Pen?, at: List<Double>) { for (v in at) { val p = vPos(x, v); if (x.up) { if (p in plot.t - 0.5..plot.b + 0.5) sc.line(plot.l, p, plot.r, p, pen) } else if (p in plot.l - 0.5..plot.r + 0.5) sc.line(p, plot.t, p, plot.b, pen) } }
        for (x in vals.values) { if (x.a.minor != null && x.a.log == null) grid(x, x.a.minor, (0 until 5 * x.span.marks.size).map { x.span.min + it * x.span.step / 5 }.filter { it <= x.span.max }); grid(x, x.a.grid, x.span.marks) }
        if (scat) xa.grid?.let { g -> for (v in xs2!!.marks) { val p = xPos(v); if (p in plot.l - 0.5..plot.r + 0.5) sc.line(p, plot.t, p, plot.b, g) } }
        else xa.grid?.let { g -> val lines = if (between) slots.toInt() else slots.toInt() - 1; for (i in 0..min(lines, 400)) { val q = i * band; if (flat) sc.line(plot.l, plot.b - q, plot.r, plot.b - q, g) else sc.line(plot.l + q, plot.t, plot.l + q, plot.b, g) } }

        // seri: area → batang → garis → titik
        val notes = ArrayList<() -> Unit>()
        for (type in listOf(ChartSpec.AREA, ChartSpec.BAR, ChartSpec.LINE, ChartSpec.SCATTER, ChartSpec.BUBBLE)) for ((g, first, gi) in groups) if (g.type == type) {
            val x = vals[own[gi].first.id]!!; val zero = zeroOf(x)
            sc.clip(plot.l - 3, plot.t - 3, plot.r + 3, plot.b + 3) {
                when (type) {
                    ChartSpec.BAR -> bars(g, first, x, zero, n, band, flat, plot, ::vPos, ::cPos, notes)
                    ChartSpec.AREA -> areas(g, first, x, zero, n, plot, ::vPos, ::cPos, notes)
                    ChartSpec.LINE -> lines(g, first, x, n, band, plot, ::vPos, ::cPos, notes)
                    else -> dots(g, first, x, plot, ::vPos, ::xPos, notes)
                }
            }
            for ((i, q) in g.series.withIndex()) if (q.trend.isNotEmpty() && grow >= 1) sc.clip(plot.l, plot.t, plot.r, plot.b) { trend(q, d.v[first + i], if (scat) xOf(d, first + i) else null, x, ::vPos, { v -> if (scat) xPos(v) else { val a = cPos(0); a + (cPos(1) - a) * (v - 1) } }, plot) }
        }

        // sumbu
        val lead = vals[own.first().first.id]!!
        for (x in vals.values) {
            val a = x.a; if (a.gone) { axisTitle(a, box, plot); continue }
            val left = onLeft(a)
            // sumbu nilai menyilang sumbu kategori di tepi (atau di titik yang diminta)
            val on = if (scat) crossX(xs2!!, a, ::xPos, plot, left) else if (x.up) (if (left) plot.l else plot.r) else (if (a.pos == 't') plot.t else plot.b)
            if (x.up) {
                sc.line(on, plot.t, on, plot.b, a.line)
                var last = Double.NaN
                for (v in x.span.marks) { val p = vPos(x, v); if (p < plot.t - 0.5 || p > plot.b + 0.5) continue; tick(a, on, p, left, true); if (!last.isNaN() && abs(p - last) < a.font.size * 0.9) continue; last = p; if (a.labels != "none") text(num(a, v, x.code), if (left) (if (a.labels == "low") plot.l else on) - 6 else (if (a.labels == "high") plot.r else on) + 6, p + a.font.size * 0.32, a.font, if (left) 2 else 0) }
                a.unitName?.let { text(it, if (left) plot.l - 6 else plot.r + 6, plot.t - a.font.size * 0.7, a.font, if (left) 1 else 1) }
            } else {
                sc.line(plot.l, on, plot.r, on, a.line)
                for (v in x.span.marks) { val p = vPos(x, v); if (p < plot.l - 0.5 || p > plot.r + 0.5) continue; tick(a, p, on, a.pos != 't', false); if (a.labels != "none") text(num(a, v, x.code), p, if (a.pos == 't') on - 6 else on + 3 + a.font.size, a.font, 1) }
            }
            axisTitle(a, box, plot)
        }
        if (scat) {
            if (!xa.gone) {
                val y = zeroOf(lead).let { z -> vPos(lead, z) }.coerceIn(plot.t, plot.b)
                sc.line(plot.l, y, plot.r, y, xa.line)
                if (xa.labels != "none") for (v in xs2!!.marks) { val p = xPos(v); if (p < plot.l - 0.5 || p > plot.r + 0.5) continue; tick(xa, p, y, true, false); text(num(xa, v), p, (if (xa.labels == "low") plot.b else y) + 3 + xa.font.size, xa.font, 1) }
            }
            axisTitle(xa, box, plot)
        } else {
            if (!xa.gone) {
                val z = vPos(lead, zeroOf(lead))
                if (flat) { val x = z.coerceIn(plot.l, plot.r); sc.line(x, plot.t, x, plot.b, xa.line) } else { val y = z.coerceIn(plot.t, plot.b); sc.line(plot.l, y, plot.r, y, xa.line) }
                val low = xa.labels == "low"; val high = xa.labels == "high"
                cat?.let { catDraw(it, xa, if (flat) (if (high || xa.pos == 'r') plot.r else if (low) plot.l else z.coerceIn(plot.l, plot.r)) else (if (high || xa.pos == 't') plot.t else if (low) plot.b else z.coerceIn(plot.t, plot.b)), flat, ::cPos, band, plot) }
            }
            axisTitle(xa, box, plot)
        }
        notes.forEach { it() }
    }

    private fun xOf(dd: ChartData, i: Int): DoubleArray = dd.x[i]?.takeIf { a -> a.any { !it.isNaN() } } ?: DoubleArray(dd.v[i].size) { it + 1.0 }
    private fun onLeft(a: ChartAxis) = a.pos != 'r'
    private fun zeroOf(x: Axis2): Double { val cross = s.axes.values.firstOrNull { it.cross == x.a.id && it.id == x.a.cross } ?: s.axes[x.a.cross ?: ""]; return when { cross?.crossAt != null -> cross.crossAt; cross?.crosses == "max" -> x.span.max; cross?.crosses == "min" -> x.span.min; x.span.log != null -> x.span.min; else -> 0.0 }.coerceIn(x.span.min, x.span.max) }
    private fun crossX(xs: Span, a: ChartAxis, xPos: (Double) -> Double, plot: Box, left: Boolean): Double = if (!left) plot.r else xPos((a.crossAt ?: when (a.crosses) { "max" -> xs.max; "min" -> xs.min; else -> 0.0 }).coerceIn(xs.min, xs.max))

    private fun tick(a: ChartAxis, x: Double, y: Double, near: Boolean, up: Boolean) {
        val q = when (a.tick) { "out" -> 4.0 to 0.0; "in" -> 0.0 to 4.0; "cross" -> 4.0 to 4.0; else -> return }
        val (o, i) = if (near) q else q.second to q.first
        if (up) sc.line(x - o, y, x + i, y, a.line) else sc.line(x, y - i, x, y + o, a.line)
    }

    private fun axisTitle(a: ChartAxis, box: Box, plot: Box) {
        val tt = a.title ?: return; val x = d.axisTitle[a.id]?.ifBlank { null } ?: "Judul sumbu"; val f = tt.font
        val at = tt.at?.takeIf { !it[0].isNaN() && !it[1].isNaN() }; val lx = short(x.replace('\n', ' '), f, if (a.pos == 'l' || a.pos == 'r') h * 0.8 else w * 0.8); val ww = wide(lx, f)
        when (a.pos) {
            'l', 'r' -> { val turn = tt.turn ?: -90.0; val cx = at?.let { it[0] * w + f.size * 0.6 } ?: if (a.pos == 'l') box.l + f.size * 0.6 + 1 else box.r - f.size * 0.6 - 1; val cy = at?.let { it[1] * h + ww / 2 } ?: ((plot.t + plot.b) / 2)
                val rad = turn * PI / 180; text(lx, cx - sin(rad) * f.size * 0.32, cy + cos(rad) * f.size * 0.32, f, 1, turn) }
            't' -> text(lx, at?.let { it[0] * w + ww / 2 } ?: ((plot.l + plot.r) / 2), at?.let { it[1] * h + f.size } ?: (box.t + f.size), f, 1)
            else -> text(lx, at?.let { it[0] * w + ww / 2 } ?: ((plot.l + plot.r) / 2), at?.let { it[1] * h + f.size } ?: (box.b - f.size * 0.25), f, 1)
        }
    }

    // ---------- label kategori ----------

    /** [turn] 0 = mendatar (boleh beberapa baris), −45 = miring, −90 = tegak; [every] = hanya tiap label ke-n. */
    private class CatText(val lines: List<List<String>>, val turn: Double, val every: Int, val need: Double, val extra: Int, val extraW: Double)

    private fun catText(a: ChartAxis, n: Int, len: Double, flat: Boolean, cap: Double): CatText {
        val f = a.font; val lh = f.size * LINE; val band = len / n; val cats = (0 until n).map { d.cats.getOrElse(it) { "" } }
        val up = d.levels.size - 1
        if (flat) {
            val upW = if (up > 0) (1..up).sumOf { k -> min(w * 0.14, d.levels[k].filterNotNull().maxOfOrNull { wide(it, f) } ?: 0.0) + 10 } else 0.0
            val lim = max(20.0, cap - upW); val every = if (a.skip > 0) a.skip else max(1, ceil(lh * 0.92 / band).toInt())
            val lines = cats.map { wrap(it, f, lim, max(1, floor(band * every / lh).toInt())) }
            return CatText(lines, 0.0, every, (lines.maxOfOrNull { l -> l.maxOfOrNull { wide(it, f) } ?: 0.0 } ?: 0.0) + 8 + upW, max(0, up), upW)
        }
        val upH = max(0, up) * (lh + 3)
        val turn = a.turn
        if (turn == null || turn == 0.0) {
            var every = if (a.skip > 0) a.skip else 1
            val word = cats.filterIndexed { i, _ -> i % every == 0 }.maxOfOrNull { c -> if (d.catNum != null) wide(c, f) else c.split(' ', '\n').maxOf { wide(it, f) } } ?: 0.0
            val most = max(1, floor((cap - upH) / lh).toInt().coerceAtMost(4))
            if (word <= band * every - 3) { val l = cats.map { wrap(it, f, band * every - 3, most) }; return CatText(l, 0.0, every, l.maxOf { it.size } * lh + 5 + upH, max(0, up), 0.0) }
            // terlalu rapat untuk dimiringkan: tanggal & angka dilompati
            val flatten = turn == 0.0 || band < f.size * 0.9
            if (flatten && a.skip == 0) {
                val big = cats.maxOf { wide(it, f) } + f.size * 0.6
                every = max(1, ceil(big / band).toInt())
                if (turn == 0.0 || d.catNum != null) return CatText(cats.map { listOf(short(it, f, max(big, band))) }, 0.0, every, lh + 5 + upH, max(0, up), 0.0)
            }
        }
        val ang = turn?.takeIf { it != 0.0 } ?: if (band >= f.size * 0.9 && up <= 0) -45.0 else -90.0
        val every = if (a.skip > 0) a.skip else max(1, ceil(f.size * 1.05 / band).toInt())
        val s0 = abs(sin(ang * PI / 180)); val lim = max(24.0, (cap - upH - f.size) / max(s0, 0.2))
        val l = cats.map { listOf(short(it.replace('\n', ' '), f, lim)) }
        return CatText(l, ang, every, l.maxOf { wide(it[0], f) } * s0 + f.size * (1 - s0 * 0.3) + 5 + upH, max(0, up), 0.0)
    }

    private fun catDraw(c: CatText, a: ChartAxis, on: Double, flat: Boolean, cPos: (Int) -> Double, band: Double, plot: Box) {
        val f = a.font; val lh = f.size * LINE; val n = c.lines.size
        for (i in 0 until n step c.every) {
            val p = cPos(i); val l = c.lines[i]
            if (flat) { val far = a.pos == 'r'; l.forEachIndexed { k, q -> text(q, if (far) on + 6 else on - 6, p + f.size * 0.32 + (k - (l.size - 1) / 2.0) * lh, f, if (far) 0 else 2) } }
            else if (c.turn == 0.0) l.forEachIndexed { k, q -> text(q, p, if (a.pos == 't') on - 6 - (l.size - 1 - k) * lh else on + 4 + f.size + k * lh, f, 1) }
            else { val r = c.turn * PI / 180; text(l[0], p - sin(r) * f.size * 0.32 * (if (c.turn < 0) 1 else -1).let { abs(it) }, on + 5 + (if (c.turn == -90.0 || c.turn == 90.0) 0.0 else f.size * 0.55), f, if (c.turn < 0) 2 else 0, c.turn) }
        }
        if (c.extra == 0) return
        // tingkat kategori berikutnya: satu nama untuk beberapa kategori, dipisah garis pendek
        for (k in 1..c.extra) {
            val lv = d.levels[k]; var i = 0
            while (i < n) {
                var j = i + 1; while (j < n && lv.getOrNull(j) == null) j++
                val x = lv.getOrNull(i)
                val p0 = cPos(i); val p1 = cPos(j - 1); val lo = min(p0, p1) - band / 2; val hi = max(p0, p1) + band / 2
                if (flat) { val x1 = plot.l - c.need + c.extraW - (k - 1) * c.extraW / c.extra; if (x != null) text(short(x, f, hi - lo), x1 - c.extraW / c.extra / 2, (lo + hi) / 2, f, 1, -90.0); sc.line(x1 - c.extraW / c.extra, hi, plot.l, hi, a.line); sc.line(x1 - c.extraW / c.extra, lo, plot.l, lo, a.line) }
                else { val y = plot.b + c.need - (c.extra - k + 1) * (lh + 3); if (x != null) text(short(x, f, hi - lo - 4), (lo + hi) / 2, y + f.size, f, 1); sc.line(lo, plot.b, lo, y + lh, a.line); sc.line(hi, plot.b, hi, y + lh, a.line) }
                i = j
            }
        }
    }

    /** Sumbu tanggal: letak tiap titik dalam satuan hari/bulan/tahun sejak yang pertama. */
    private fun dates(): DoubleArray? {
        val c = d.catNum ?: return null; val v = c.filter { !it.isNaN() }.distinct().sorted(); if (v.size < 2) return null
        val gap = (1 until v.size).minOf { v[it] - v[it - 1] }
        fun unit(x: Double): Double { if (x.isNaN()) return 0.0; if (gap < 27.5) return floor(x); val p = FormulaEngine.dateParts(x); return if (gap >= 364) p[0].toDouble() else p[0] * 12.0 + p[1] }
        val u = DoubleArray(c.size) { unit(c[it]) }; val lo = v.minOf { unit(it) }; val out = DoubleArray(u.size) { max(0.0, u[it] - lo) }
        return if (out.max() > 2000) null else out
    }

    // ---------- seri ----------

    private fun bars(g: ChartGroup, first: Int, x: Axis2, zero: Double, n: Int, band: Double, flat: Boolean, plot: Box, vPos: (Axis2, Double) -> Double, cPos: (Int) -> Double, notes: MutableList<() -> Unit>) {
        val m0 = if (g.stack == ChartSpec.PLAIN) g.series.size else 1; val lap = if (g.stack == ChartSpec.PLAIN) g.overlap.coerceIn(-1.0, 1.0) else 1.0
        val bw = band / (m0 - (m0 - 1) * lap + g.gap); val full = bw * (m0 - (m0 - 1) * lap); val rev = s.axes[g.axes.firstOrNull() ?: ""]?.reverse == true
        val pos = DoubleArray(n); val neg = DoubleArray(n)
        val total = if (g.stack == ChartSpec.PERCENT) DoubleArray(n) { i -> g.series.indices.sumOf { abs(d.v[first + it].getOrElse(i) { 0.0 }.nz()) } } else null
        for ((k, q) in g.series.withIndex()) {
            val v = d.v[first + k]; val lb = q.labels
            for (i in 0 until min(n, v.size)) {
                var a = v[i]; if (a.isNaN()) continue
                val raw = a; if (total != null) a = if (total[i] == 0.0) 0.0 else a / total[i]
                val go = step(i, n)
                val from: Double; val to: Double
                if (g.stack == ChartSpec.PLAIN) { from = zero; to = zero + (a - zero) * go } else if (a >= 0) { from = pos[i] * go; pos[i] += a; to = pos[i] * go } else { from = neg[i] * go; neg[i] += a; to = neg[i] * go }
                val p0 = vPos(x, from); val p1 = vPos(x, to)
                var off = if (g.stack == ChartSpec.PLAIN) k * bw * (1 - lap) else 0.0
                if (flat != rev) off = full - bw - off      // batang mendatar: seri pertama paling bawah
                val c0 = cPos(i) - full / 2 + off
                val l = if (flat) min(p0, p1) else c0; val r = if (flat) max(p0, p1) else c0 + bw; val t0 = if (flat) c0 else min(p0, p1); val b0 = if (flat) c0 + bw else max(p0, p1)
                val hit = focus != null && focus.series == first + k && focus.point == i
                var ink = if (raw < 0 && q.invert && q.points[i] == null) Ink.of(0xFFFFFF) else fill(q, i, g.vary && s.series.size == 1)
                if (dim(first + k) || focus != null && focus.point >= 0 && !hit) ink = soft(ink)
                if (r - l > 0.05 && b0 - t0 > 0.05) sc.area(Outline().rect(l, t0, r, b0), ink, pen(q, i) ?: if (raw < 0 && q.invert) Pen((fill(q, -1, false).argb), 1.0) else null)
                sc.spots.add(Scene.Spot(first + k, i, l, t0, max(r, l + 1), max(b0, t0 + 1)))
                if (lb != null) {
                    val tx = label(lb, first + k, i, raw, total?.get(i)?.let { if (it == 0.0) 0.0 else abs(raw) / it } ?: Double.NaN); val f = lb.font; val where = lb.pos.ifEmpty { if (g.stack == ChartSpec.PLAIN) "outEnd" else "ctr" }; val down = to < from
                    notes.add {
                        if (flat) { val cy = (t0 + b0) / 2 + f.size * 0.32; when (where) { "ctr" -> note(tx, (l + r) / 2, cy, f, 1); "inEnd" -> if (down) note(tx, l + 4, cy, f, 0) else note(tx, r - 4, cy, f, 2); "inBase" -> if (down) note(tx, r - 4, cy, f, 2) else note(tx, l + 4, cy, f, 0); else -> if (down) note(tx, l - 4, cy, f, 2) else note(tx, r + 4, cy, f, 0) } }
                        else { val cx = (l + r) / 2; when (where) { "ctr" -> note(tx, cx, (t0 + b0) / 2 + f.size * 0.32, f, 1); "inEnd" -> if (down) note(tx, cx, b0 - 4, f, 1, -1) else note(tx, cx, t0 + f.size, f, 1, 1); "inBase" -> if (down) note(tx, cx, t0 + f.size, f, 1, 1) else note(tx, cx, b0 - 4, f, 1, -1); else -> if (down) note(tx, cx, b0 + f.size + 1, f, 1, 1) else note(tx, cx, t0 - 4, f, 1, -1) } }
                    }
                }
            }
        }
    }
    /** Hanya satu seri yang disorot (titiknya tidak disebut) dan ini bukan serinya. */
    private fun dim(si: Int) = focus != null && focus.point < 0 && focus.series != si
    private fun soft(p: Pen) = Pen((((p.argb ushr 24) * 0.3).toInt() shl 24) or (p.argb and 0xFFFFFF), p.width, p.dash, p.round)
    private fun soft(i: Ink) = Ink((((i.argb ushr 24) * 0.38).toInt() shl 24) or (i.argb and 0xFFFFFF), i.at, i.colors?.map { (((it ushr 24) * 0.38).toInt() shl 24) or (it and 0xFFFFFF) }?.toIntArray(), i.angle, i.radial)

    /** Nilai tumpukan sampai seri ke-[k] (untuk garis & area). */
    private fun piled(g: ChartGroup, first: Int, n: Int): List<DoubleArray> {
        if (g.stack == ChartSpec.PLAIN) return g.series.indices.map { d.v[first + it] }
        val sum = DoubleArray(n); val total = DoubleArray(n) { i -> g.series.indices.sumOf { abs(d.v[first + it].getOrElse(i) { 0.0 }.nz()) } }
        return g.series.indices.map { k -> DoubleArray(n) { i -> val a = d.v[first + k].getOrElse(i) { 0.0 }.nz(); sum[i] += if (g.stack == ChartSpec.PERCENT) (if (total[i] == 0.0) 0.0 else a / total[i]) else a; sum[i] } }
    }

    private inline fun reveal(plot: Box, body: () -> Unit) { if (grow >= 1) body() else sc.clip(plot.l - 6, plot.t - 6, plot.l + plot.w * ease(grow) + 3, plot.b + 6, body) }

    private fun areas(g: ChartGroup, first: Int, x: Axis2, zero: Double, n: Int, plot: Box, vPos: (Axis2, Double) -> Double, cPos: (Int) -> Double, notes: MutableList<() -> Unit>) {
        val pile = piled(g, first, n)
        reveal(plot) {
            for (k in g.series.indices.let { if (g.stack == ChartSpec.PLAIN) it.toList() else it.reversed() }) {
                val v = pile[k]; if (v.isEmpty()) continue
                val p = Outline(); val edge = Outline(); val base = if (g.stack != ChartSpec.PLAIN && k > 0) pile[k - 1] else null; val z = vPos(x, zero)
                for (i in v.indices) { val px = cPos(i); val py = vPos(x, v[i].nz()); if (i == 0) { p.move(px, py); edge.move(px, py) } else { p.line(px, py); edge.line(px, py) }; sc.spots.add(Scene.Spot(first + k, i, px, py, px, py)) }
                if (base == null) p.line(cPos(v.size - 1), z).line(cPos(0), z) else for (i in v.indices.reversed()) p.line(cPos(i), vPos(x, base[i]))
                sc.area(p.close(), fill(g.series[k], -1, false).let { if (dim(first + k)) soft(it) else it }, null); sc.area(edge, null, g.series[k].line)
            }
        }
        for ((k, q) in g.series.withIndex()) q.labels?.let { lb -> val v = pile[k]; for (i in v.indices) { val a = d.v[first + k].getOrElse(i) { Double.NaN }; if (a.isNaN()) continue; val lo = if (k > 0 && g.stack != ChartSpec.PLAIN) vPos(x, pile[k - 1][i]) else vPos(x, zero); val y = (vPos(x, v[i]) + lo) / 2; notes.add { note(label(lb, first + k, i, a, Double.NaN), cPos(i), y + lb.font.size * 0.32, lb.font, 1) } } }
    }

    private fun lines(g: ChartGroup, first: Int, x: Axis2, n: Int, band: Double, plot: Box, vPos: (Axis2, Double) -> Double, cPos: (Int) -> Double, notes: MutableList<() -> Unit>) {
        val pile = piled(g, first, n)
        if (g.hiLow != null || g.upBar != null) for (i in 0 until n) {
            val v = g.series.indices.mapNotNull { d.v[first + it].getOrNull(i)?.takeUnless { q -> q.isNaN() } }; if (v.size < 2) continue
            val px = cPos(i); val go = step(i, n); val mid = (v.max() + v.min()) / 2; fun y(a: Double) = vPos(x, mid + (a - mid) * go)
            sc.line(px, y(v.max()), px, y(v.min()), g.hiLow)
            val op = v.first(); val cl = v.last(); val q = (if (cl >= op) g.upBar else g.downBar) ?: continue; val bw = band / 5
            sc.area(Outline().rect(px - bw, y(max(op, cl)), px + bw, max(y(min(op, cl)), y(max(op, cl)) + 1)), q.first, q.second)
        }
        for ((k, q) in g.series.withIndex()) {
            val v = pile[k]; val pts = ArrayList<DoubleArray>()
            for (i in v.indices) { val a = if (v[i].isNaN() && s.blanks == "zero") 0.0 else v[i]; if (a.isNaN()) { if (s.blanks == "gap") pts.add(DoubleArray(0)); continue }; pts.add(doubleArrayOf(cPos(i), vPos(x, a), i.toDouble())) }
            stringOf(q, g, first + k, pts, plot, notes, "r", x)
        }
    }

    /** Garis + penanda + label sebuah seri; larik kosong di [pts] = garis terputus. */
    private fun stringOf(q: ChartSeries2, g: ChartGroup, si: Int, pts: List<DoubleArray>, plot: Box, notes: MutableList<() -> Unit>, side: String, x: Axis2) {
        val pen = (if (q.line == null && g.type == ChartSpec.SCATTER && !g.marks && q.mark == null) Pen(ChartSpec.auto(q.index, s.th), 3.0, null, true) else stroke(q)).let { if (dim(si)) soft(it) else it }
        reveal(plot) {
            val o = Outline(); var prev: List<DoubleArray> = emptyList(); val runs = ArrayList<List<DoubleArray>>(); var cur = ArrayList<DoubleArray>()
            for (p in pts) if (p.isEmpty()) { if (cur.isNotEmpty()) runs.add(cur); cur = ArrayList() } else cur.add(p)
            if (cur.isNotEmpty()) runs.add(cur)
            for (r in runs) { prev = r; if (r.size < 2) continue; o.move(r[0][0], r[0][1]); if (q.smooth && r.size > 2) smooth(o, r) else for (i in 1 until r.size) o.line(r[i][0], r[i][1]) }
            if (o.size > 0) sc.area(o, null, pen)
            // titik tunggal tanpa penanda tetap terlihat
            if (prev.size == 1 && runs.size == 1 && mark(q, g) == null && !pen.none) sc.area(Outline().oval(prev[0][0] - pen.width, prev[0][1] - pen.width, prev[0][0] + pen.width, prev[0][1] + pen.width), Ink(pen.argb))
        }
        val mk = mark(q, g)?.let { m -> if (dim(si)) ChartMark(m.kind, m.size, m.fill?.let { soft(it) }, m.line?.let { soft(it) }) else m }; val n = pts.size
        for ((j, p) in pts.withIndex()) {
            if (p.isEmpty()) continue
            val i = p[2].toInt(); val hit = focus != null && focus.series == si && focus.point == i
            val z = if (grow >= 1) 1.0 else ease((ease(grow) * 1.02 - (p[0] - plot.l) / max(1.0, plot.w)) / 0.08)
            if (mk != null) dot(q.points[i]?.let { ChartMark(mk.kind, mk.size, it.first ?: mk.fill, it.second ?: mk.line) } ?: mk, p[0], p[1], z * if (hit) 1.6 else 1.0, pen.argb)
            else if (hit) dot(ChartMark("circle", 10.0, Ink(pen.argb), Pen(0xFFFFFFFF.toInt(), 1.5)), p[0], p[1], 1.0, pen.argb)
            sc.spots.add(Scene.Spot(si, i, p[0], p[1], p[0], p[1]))
            q.labels?.let { lb ->
                val tx = label(lb, si, i, d.v[si].getOrElse(i) { Double.NaN }, Double.NaN); val f = lb.font; val r = (mk?.size ?: 4.0) / 2 + 3
                notes.add { when (lb.pos.ifEmpty { side }) { "t" -> note(tx, p[0], p[1] - r, f, 1, -1); "b" -> note(tx, p[0], p[1] + r + f.size * 0.8, f, 1, 1); "l" -> note(tx, p[0] - r, p[1] + f.size * 0.32, f, 2); "ctr" -> note(tx, p[0], p[1] + f.size * 0.32, f, 1); else -> note(tx, p[0] + r, p[1] + f.size * 0.32, f, 0) } }
            }
        }
    }

    /** Lengkung halus lewat semua titik (Catmull-Rom, tegangan seperti Excel). */
    private fun smooth(o: Outline, p: List<DoubleArray>) {
        for (i in 0 until p.size - 1) {
            val a = p[max(0, i - 1)]; val b = p[i]; val c = p[i + 1]; val e = p[min(p.size - 1, i + 2)]
            o.cubic(b[0] + (c[0] - a[0]) / 6, b[1] + (c[1] - a[1]) / 6, c[0] - (e[0] - b[0]) / 6, c[1] - (e[1] - b[1]) / 6, c[0], c[1])
        }
    }

    private fun dots(g: ChartGroup, first: Int, x: Axis2, plot: Box, vPos: (Axis2, Double) -> Double, xPos: (Double) -> Double, notes: MutableList<() -> Unit>) {
        if (g.type == ChartSpec.BUBBLE) {
            val big = g.series.indices.maxOf { k -> d.size[first + k]?.filter { !it.isNaN() }?.maxOrNull() ?: 1.0 }; val rm = min(plot.w, plot.h) * 0.125 * g.bubble
            for ((k, q) in g.series.withIndex()) { val v = d.v[first + k]; val xv = xOf(d, first + k)
                for (i in v.indices) { if (v[i].isNaN() || i >= xv.size || xv[i].isNaN()) continue; val z = d.size[first + k]?.getOrNull(i)?.nz() ?: big; if (z <= 0) continue
                    val r = rm * sqrt(z / big) * step(i, v.size); val px = xPos(xv[i]); val py = vPos(x, v[i]); sc.area(Outline().oval(px - r, py - r, px + r, py + r), fill(q, i, g.vary && g.series.size == 1).let { if (dim(first + k)) soft(it) else it }, pen(q, i)); sc.spots.add(Scene.Spot(first + k, i, px - r, py - r, px + r, py + r))
                    q.labels?.let { lb -> notes.add { note(label(lb, first + k, i, v[i], Double.NaN), px, py + lb.font.size * 0.32, lb.font, 1) } } } }
            return
        }
        for ((k, q) in g.series.withIndex()) {
            val v = d.v[first + k]; val xv = xOf(d, first + k); val pts = ArrayList<DoubleArray>()
            for (i in v.indices) if (!v[i].isNaN() && i < xv.size && !xv[i].isNaN()) pts.add(doubleArrayOf(xPos(xv[i]), vPos(x, v[i]), i.toDouble())) else if (s.blanks == "gap") pts.add(DoubleArray(0))
            stringOf(q, g, first + k, pts, plot, notes, "r", x)
        }
    }

    /** Garis tren: regresi linear / eksponensial / logaritma / pangkat / polinomial, atau rata-rata bergerak. */
    private fun trend(q: ChartSeries2, v: DoubleArray, xv: DoubleArray?, x: Axis2, vPos: (Axis2, Double) -> Double, xPos: (Double) -> Double, plot: Box) {
        val pts = v.indices.mapNotNull { i -> val a = xv?.getOrNull(i) ?: (i + 1.0); if (v[i].isNaN() || a.isNaN()) null else a to v[i] }.let { if (xv != null) it.sortedBy { p -> p.first } else it }; if (pts.size < 2) return
        for ((spec, pen) in q.trend) {
            val (kind, arg) = spec.split(':'); val o = Outline()
            if (kind == "movingAvg") {
                val n = (arg.toIntOrNull() ?: 2).coerceIn(2, pts.size); for (i in n - 1 until pts.size) { val y = vPos(x, (i - n + 1..i).sumOf { pts[it].second } / n); val px = xPos(pts[i].first); if (i == n - 1) o.move(px, y) else o.line(px, y) }
            } else {
                val lx = kind == "log" || kind == "power"; val ly = kind == "exp" || kind == "power"; val deg = if (kind == "poly") (arg.toIntOrNull() ?: 2).coerceIn(2, 6) else 1
                val use = pts.filter { (!lx || it.first > 0) && (!ly || it.second > 0) }.map { (if (lx) ln(it.first) else it.first) to (if (ly) ln(it.second) else it.second) }
                val c = fit(use, min(deg, use.size - 1)) ?: continue
                val a = pts.first().first; val b = pts.last().first; val steps = if (deg == 1 && !lx && !ly) 1 else 48
                for (i in 0..steps) { val u = a + (b - a) * i / steps; if (lx && u <= 0) continue; val z = if (lx) ln(u) else u; var y = 0.0; for (k in c.indices.reversed()) y = y * z + c[k]; if (ly) y = Math.exp(y); val py = vPos(x, y); if (o.size == 0) o.move(xPos(u), py) else o.line(xPos(u), py) }
            }
            sc.area(o, null, pen)
        }
    }
    private fun fit(p: List<Pair<Double, Double>>, deg: Int): DoubleArray? {
        val n = deg + 1; if (p.size < n || deg < 1) return null
        val a = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) p.sumOf { it.first.pow(r + c) } else p.sumOf { it.second * it.first.pow(r) } } }
        for (i in 0 until n) { val m1 = (i until n).maxBy { abs(a[it][i]) }; if (abs(a[m1][i]) < 1e-12) return null; val s1 = a[i]; a[i] = a[m1]; a[m1] = s1; for (r in 0 until n) if (r != i) { val f = a[r][i] / a[i][i]; for (c in i..n) a[r][c] -= f * a[i][c] } }
        return DoubleArray(n) { a[it][n] / a[it][it] }
    }
}
