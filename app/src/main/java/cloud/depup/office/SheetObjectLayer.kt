package cloud.depup.office

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lapisan objek di atas kisi ([SheetGridView]): gambar, grafik, dan bentuk digambar di letaknya, bisa dipilih, digeser,
 * diubah ukurannya, dan dihapus.
 *
 * Sentuhan: ketuk = pilih (ketuk lagi = menunya); tekan lama lalu geser = langsung dipindah; objek terpilih digeser dari
 * dalamnya, titik di tepinya mengubah ukuran (sudut gambar = proporsional). Tepi yang mendekati garis sel menempel
 * padanya, dan lembar bergulir sendiri saat jari di pinggir layar.
 */
internal class SheetObjectLayer(ctx: Context, private val g: SheetGridView, val art: SheetArt, private val host: Host) {
    interface Host {
        fun sheet(): SheetData
        /** Pilihan berubah; [menu] = tampilkan menu aksinya. null = tidak ada yang terpilih. */
        fun picked(o: SheetObject?, menu: Boolean)
        /** Selesai dipindah / diubah ukurannya. */
        fun placed(was: SheetObject, now: SheetObject)
        /** Keterangan singkat selama diseret (null = selesai). */
        fun trail(text: String?)
        /** Rentang sumber grafik di lembar ini: jenis ([ChartSpec.VALUES]…) → rentang. */
        fun sources(o: SheetObject): List<Pair<Int, CellRange>>
    }

    /** Objek ditampilkan? (Tampilan → Gambar & grafik) */
    var shown = true
        set(v) { if (field != v) { field = v; veilAt = SystemClock.uptimeMillis(); if (!v) pick(null, false); g.invalidate() } }
    private var veilAt = 0L

    private val dens = ctx.resources.displayMetrics.density
    private fun px(v: Float) = v * dens
    private val knob = Knob(ctx, C.TEAL)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF(); private val rf = RectF()

    private var key: String? = null
    /** Objek yang sedang terbang dari layar pembuatnya ke tempatnya di lembar: belum digambar di sini. */
    var flying: String? = null
        set(v) { field = v; g.invalidate() }
    private var frameAt = 0L
    private var frameOut: RectF? = null; private var frameOutAt = 0L
    /** Rentang sumber grafik terpilih. */
    private var marks: List<Pair<Int, CellRange>> = emptyList()

    /** Hidup-matinya tiap objek: dihapus = mengecil & memudar, diurungkan = muncul memantul. */
    private class Life(var alive: Boolean, var at: Long, var last: SheetObject)
    private val lives = HashMap<String, Life>(); private var livesOf: SheetData? = null

    /** Letak yang sedang ditampilkan saat objek meluncur ke tempat barunya. */
    private class Glide(val from: DoubleArray, val at: Long)
    private val glides = HashMap<String, Glide>()

    private fun all() = host.sheet().objects
    val selected: SheetObject? get() = key?.let { k -> all().firstOrNull { !it.gone && SheetArt.key(it) == k } }

    // ---------- gambar ----------

    fun draw(c: Canvas, calm: Boolean) {
        val s = host.sheet(); val list = s.objects
        val now = SystemClock.uptimeMillis(); val motion = Motion.on()
        if (livesOf !== s) { livesOf = s; lives.clear(); glides.clear(); for (o in list) lives[SheetArt.key(o)] = Life(!o.gone, 0L, o) }
        if (list.isEmpty()) return
        var more = false
        val v = if (veilAt == 0L || !motion) 1f else ((now - veilAt) / 180f).coerceAtMost(1f); val veil = if (shown) v else 1f - v
        if (v < 1f) more = true
        if (veil <= 0f) return
        val layered = veil < 1f; if (layered) c.saveLayerAlpha(0f, 0f, g.width.toFloat(), g.height.toFloat(), (veil * 255).toInt())
        val sel = key; val d = drag
        for (o in list) {
            val k = SheetArt.key(o); val l = lives.getOrPut(k) { Life(!o.gone, 0L, o) }
            if (l.alive == o.gone) { l.alive = !o.gone; l.at = if (motion) now else 0L }
            if (!o.gone) l.last = o
            val age = if (l.at == 0L) 1f else ((now - l.at) / (if (l.alive) Motion.SPRING_MS else 170L).toFloat()).coerceAtMost(1f)
            if (o.gone && age >= 1f || k == flying) continue
            place(if (o.gone) l.last else o, k, now, box)
            if (glides[k] != null) more = true
            if (box.right < g.headLeft || box.bottom < g.headTop || box.left > g.width || box.top > g.height) continue
            val lifted = d != null && k == sel && d.moved
            var z = 1f; var a = 255
            if (age < 1f) { more = true; if (l.alive) { z = 0.86f + 0.14f * Motion.SPRING.getInterpolation(age); a = (min(1f, age * 2.5f) * 255).toInt() } else { z = 1f - 0.16f * age; a = ((1f - age) * 255).toInt() } }
            if (lifted) shadow(c, box, 1f)
            val save = c.save()
            if (z != 1f) c.scale(z, z, box.centerX(), box.centerY())
            if (a < 255) c.saveLayerAlpha(box.left, box.top, box.right, box.bottom, a)
            if (art.draw(c, o, box, g.unitPx, calm && d == null, now)) more = true
            c.restoreToCount(save)
        }
        if (layered) c.restore()
        knobs(c, now).let { if (it) more = true }
        if (more) g.postInvalidateOnAnimation()
    }

    /** Rentang sumber grafik terpilih: isi lembut di belakang objek, di atas sel (biru = nilai, ungu = kategori, jingga = nama). */
    fun drawMarks(c: Canvas) {
        if (marks.isEmpty() || !shown) return
        val now = SystemClock.uptimeMillis(); val t = if (Motion.on()) ((now - frameAt) / 220f).coerceIn(0f, 1f) else 1f
        for ((kind, r) in marks) {
            g.cellsRect(r, rf); if (rf.right < g.headLeft || rf.bottom < g.headTop || rf.left > g.width || rf.top > g.height) continue
            shade.color = (when (kind) { ChartSpec.VALUES -> 0x4472C4; ChartSpec.CATS -> 0x8E44AD; else -> 0xE67E22 }) or ((0x2E * t).toInt() shl 24)
            rf.inset(px(1f), px(1f)); c.drawContinuousRect(rf, min(px(6f), min(rf.width(), rf.height()) / 2).coerceAtLeast(0f), shade)
        }
        if (t < 1f) g.postInvalidateOnAnimation()
    }

    private fun knobs(c: Canvas, now: Long): Boolean {
        var more = false
        val o = selected
        if (o != null && shown && key != flying) {
            place(o, SheetArt.key(o), now, box)
            val t = if (Motion.on()) ((now - frameAt) / Motion.SPRING_MS.toFloat()).coerceIn(0f, 1f) else 1f; if (t < 1f) more = true
            val k = if (t < 1f) Motion.SPRING.getInterpolation(t) else 1f
            for (h in HANDLES) if (shows(h, box)) knob.draw(c, hx(h, box.left, box.right), hy(h, box.top, box.bottom), k)
        }
        frameOut?.let { b -> val t = (now - frameOutAt) / 130f; if (t >= 1f || !Motion.on()) frameOut = null else { more = true; for (h in HANDLES) if (shows(h, b)) knob.draw(c, hx(h, b.left, b.right), hy(h, b.top, b.bottom), 1f - t) } }
        return more
    }

    /** Bayangan lembut saat terangkat (tiga lapis isi tembus pandang — tanpa bayangan mahal per frame). */
    private fun shadow(c: Canvas, b: RectF, k: Float) {
        for (i in 3 downTo 1) { val q = px(3f) * i; rf.set(b.left - q * 0.6f, b.top - q * 0.2f, b.right + q * 0.6f, b.bottom + q * 1.2f); shade.color = (0x12 * k).toInt() shl 24; c.drawRoundRect(rf, q, q, shade) }
    }

    /** Kotak objek di layar (sedang meluncur bila baru dipindahkan lewat Urungkan / menempel). */
    private fun place(o: SheetObject, k: String, now: Long, out: RectF) {
        val b = o.box(host.sheet())
        glides[k]?.let { q ->
            val t = ((now - q.at) / 260.0).coerceIn(0.0, 1.0)
            if (t >= 1.0 || !Motion.on()) glides.remove(k) else { val e = 1 - (1 - t) * (1 - t) * (1 - t); for (i in 0..3) b[i] = q.from[i] + (b[i] - q.from[i]) * e }
        }
        g.sheetRect(b[0], b[1], b[2], b[3], out)
    }

    /** Objek [k] pindah tanpa jari (Urungkan/Ulangi): meluncur dari letak lamanya. */
    fun glide(was: SheetObject) { if (Motion.on()) glides[SheetArt.key(was)] = Glide(was.box(host.sheet()), SystemClock.uptimeMillis()); g.invalidate() }

    private fun shows(h: Int, b: RectF) = when (h) { CropDrag.T, CropDrag.B -> b.width() >= px(72f); CropDrag.L, CropDrag.R -> b.height() >= px(72f); else -> true }

    // ---------- pilih ----------

    private fun at(x: Float, y: Float): SheetObject? {
        if (!shown || x < g.headLeft || y < g.headTop) return null
        val slop = px(10f); val s = host.sheet()
        for (o in all().asReversed()) {
            if (o.gone) continue
            val b = o.box(s); g.sheetRect(b[0], b[1], b[2], b[3], rf)
            // garis tipis tetap mudah diketuk
            if (rf.width() < slop * 2) rf.inset(rf.width() / 2 - slop, 0f); if (rf.height() < slop * 2) rf.inset(0f, rf.height() / 2 - slop)
            if (rf.contains(x, y)) return o
        }
        return null
    }

    fun pick(o: SheetObject?, menu: Boolean) {
        val k = o?.let { SheetArt.key(it) }; val old = key
        if (k != old) {
            val now = SystemClock.uptimeMillis()
            if (old != null) selected?.let { place(it, old, now, box); frameOut = RectF(box); frameOutAt = now }
            key = k; frameAt = now; marks = if (o != null) host.sources(o) else emptyList()
        } else if (o == null) return
        host.picked(o, menu); g.invalidate()
    }

    /** Sumber grafik terpilih bisa bergeser (baris disisipkan, urungkan). Dipanggil saat struktur berubah. */
    fun refresh() { val o = selected; if (o == null) { if (key != null) pick(null, false) } else marks = host.sources(o) }

    /** Ketukan di kisi: true = mengenai objek (sel di bawahnya tidak ikut terpilih). */
    fun tap(x: Float, y: Float): Boolean {
        val o = at(x, y)
        if (o == null) { if (key != null) pick(null, false); return false }
        g.playSoundEffect(android.view.SoundEffectConstants.CLICK)
        pick(o, true); return true
    }
    fun hits(x: Float, y: Float) = at(x, y) != null

    // ---------- seret ----------

    private class Drag(val was: SheetObject, val part: Int, val x0: Float, val y0: Float, val b: DoubleArray) { var moved = false; var snapX = Double.NaN; var snapY = Double.NaN; var x = x0; var y = y0; var ox = 0.0; var oy = 0.0 }
    private var drag: Drag? = null
    val dragging get() = drag != null

    private fun knobAt(x: Float, y: Float): Int {
        val o = selected ?: return 0; val b = o.box(host.sheet()); g.sheetRect(b[0], b[1], b[2], b[3], rf)
        val reach = if (rf.contains(x, y)) min(px(22f), min(rf.width(), rf.height()) / 3f) else px(22f); var best = 0; var bd = reach
        for (h in HANDLES) if (shows(h, rf)) { val q = hypot(x - hx(h, rf.left, rf.right), y - hy(h, rf.top, rf.bottom)); if (q < bd) { bd = q; best = h } }
        return best
    }

    /** Jari turun: true = lapisan ini mengambil alih geraknya (titik ukuran atau bagian dalam objek terpilih). */
    fun down(x: Float, y: Float): Boolean {
        val o = selected ?: return false
        if (!shown) return false
        val h = knobAt(x, y); if (h == 0 && at(x, y)?.let { SheetArt.key(it) } != key) return false
        begin(o, h, x, y); return true
    }

    /** Tekan lama di atas objek: terpilih dan langsung menempel di jari. */
    fun hold(x: Float, y: Float): Boolean {
        val o = at(x, y) ?: return false
        pick(o, false); begin(o, 0, x, y); drag?.moved = true; g.invalidate(); return true
    }

    private fun begin(o: SheetObject, part: Int, x: Float, y: Float) { glides.remove(SheetArt.key(o)); drag = Drag(o, part, x, y, o.box(host.sheet())).also { it.ox = g.scrollXPx; it.oy = g.scrollYPx } }

    fun move(x: Float, y: Float) {
        val d = drag ?: return; d.x = x; d.y = y
        if (!d.moved) { if (hypot(x - d.x0, y - d.y0) < g.slop) return; d.moved = true; host.picked(d.was, false) }
        update(d); edge()
    }

    private fun update(d: Drag) {
        val s = host.sheet(); val u = g.unitPx.toDouble()
        val dx = (d.x - d.x0 + (g.scrollXPx - d.ox)) / u; val dy = (d.y - d.y0 + (g.scrollYPx - d.oy)) / u
        var l = d.b[0]; var t = d.b[1]; var r = d.b[2]; var b = d.b[3]; val w = r - l; val h = b - t
        if (d.part == 0) {
            l = max(0.0, l + dx); t = max(0.0, t + dy)
            l = snap(s.colW, l, l + w, u, d, true); t = snap(s.rowH, t, t + h, u, d, false); r = l + w; b = t + h
        } else {
            val least = 12.0; val left = d.part and CropDrag.L != 0; val top = d.part and CropDrag.T != 0; val right = d.part and CropDrag.R != 0; val low = d.part and CropDrag.B != 0
            if (left) l = snap(s.colW, (l + dx).coerceIn(0.0, max(0.0, r - least)), null, u, d, true).coerceAtMost(r - least); if (right) r = snap(s.colW, max(l + least, r + dx), null, u, d, true).coerceAtLeast(l + least)
            if (top) t = snap(s.rowH, (t + dy).coerceIn(0.0, max(0.0, b - least)), null, u, d, false).coerceAtMost(b - least); if (low) b = snap(s.rowH, max(t + least, b + dy), null, u, d, false).coerceAtLeast(t + least)
            // gambar: sudut menjaga perbandingan; sisi menarik bebas
            if (d.was.kind == SheetObject.IMAGE && (left || right) && (top || low) && w > 0 && h > 0) {
                val k = max((r - l) / w, (b - t) / h).let { q -> var z = q; if (left) z = min(z, d.b[2] / w); if (top) z = min(z, d.b[3] / h); max(z, least / min(w, h).coerceAtLeast(least)) }
                if (left) l = r - w * k else r = l + w * k; if (top) t = b - h * k else b = t + h * k
            }
        }
        put(d.was.placed(s, l, t, r, b)); g.invalidate()
        host.trail(CellRange(s.rowH.indexAt(t + 0.5), s.colW.indexAt(l + 0.5), s.rowH.indexAt(b - 0.5), s.colW.indexAt(r - 0.5)).norm().ref())
    }

    /** Menempel ke garis sel terdekat (≤ 6 dp) dari tepi [a] (atau tepi seberangnya [z]); bergetar sekali saat menempel. */
    private fun snap(axis: Axis, a: Double, z: Double?, u: Double, d: Drag, x: Boolean): Double {
        val lim = px(6f) / u
        fun near(p: Double): Double { val i = axis.indexAt(p); val lo = axis.pos(i); val hi = axis.pos(i + 1); return if (p - lo <= hi - p) lo else hi }
        val e = near(a); var best = if (abs(e - a) <= lim) e else Double.NaN; var out = if (best.isNaN()) a else best
        if (z != null && best.isNaN()) { val q = near(z); if (abs(q - z) <= lim) { best = q; out = a + (q - z) } }
        val was = if (x) d.snapX else d.snapY
        if (!best.isNaN() && best != was) g.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (x) d.snapX = best else d.snapY = best
        return max(0.0, out)
    }

    private fun put(o: SheetObject) { val s = host.sheet(); val k = SheetArt.key(o); s.objects = s.objects.map { if (SheetArt.key(it) == k) o else it } }

    /** Jari dekat pinggir: lembar bergulir dan objeknya ikut. */
    private val roll = object : Runnable {
        override fun run() {
            val d = drag ?: return; if (!d.moved) return
            val zone = px(36f); val step = px(11f)
            val dx = if (d.x > g.width - zone) step else if (d.x < g.headLeft + zone) -step else 0f; val dy = if (d.y > g.height - zone) step else if (d.y < g.headTop + zone) -step else 0f
            if ((dx != 0f || dy != 0f) && g.pan(dx, dy)) { update(d); g.postOnAnimation(this); rolling = true } else rolling = false
        }
    }
    private var rolling = false
    private fun edge() { if (!rolling) { rolling = true; g.postOnAnimation(roll) } }

    fun up(cancel: Boolean) {
        val d = drag ?: return; drag = null; rolling = false; g.removeCallbacks(roll)
        val o = selected
        if (cancel) { put(d.was); host.trail(null); g.invalidate(); return }
        if (!d.moved) { if (o != null && d.part == 0) { g.playSoundEffect(android.view.SoundEffectConstants.CLICK); pick(o, true) }; return }
        host.trail(null)
        if (o != null && o != d.was) host.placed(d.was, o)
        host.picked(o, true); g.invalidate()
    }

    /** Kotak objek terpilih dalam koordinat kisi (untuk menunya). */
    fun frame(out: RectF): Boolean { val o = selected ?: return false; val b = o.box(host.sheet()); g.sheetRect(b[0], b[1], b[2], b[3], out); return true }

    // ---------- pembaca layar ----------

    fun visible(): List<SheetObject> { if (!shown) return emptyList(); val s = host.sheet(); return all().filter { o -> !o.gone && run { val b = o.box(s); g.sheetRect(b[0], b[1], b[2], b[3], rf); rf.right > g.headLeft && rf.bottom > g.headTop && rf.left < g.width && rf.top < g.height } } }
    fun describe(o: SheetObject): String {
        val it = art.item(o); val spec = it?.chart
        if (spec != null) { val d = art.data(o); return spec.kindName + (d?.title?.let { t -> ": $t" } ?: "") + (d?.let { x -> ", ${x.names.size} seri: ${x.names.take(4).joinToString(", ")}" } ?: "") }
        val name = o.alt.ifEmpty { o.text.replace('\n', ' ').take(120).ifEmpty { o.name } }
        return (when (o.kind) { SheetObject.IMAGE -> "Gambar"; SheetObject.CHART -> "Grafik"; SheetObject.SHAPE -> if (o.text.isNotEmpty()) "Kotak teks" else "Bentuk"; else -> "Objek" }) + if (name.isEmpty()) "" else ": $name"
    }
    fun boundsOf(o: SheetObject, out: RectF) { val b = o.box(host.sheet()); g.sheetRect(b[0], b[1], b[2], b[3], out) }

    fun release() { drag = null; g.removeCallbacks(roll); art.close() }
}
