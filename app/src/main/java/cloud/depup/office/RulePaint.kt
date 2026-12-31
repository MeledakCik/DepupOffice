package cloud.depup.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.LruCache
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Menggambar format bersyarat: bilah data, ikon, dan peralihannya. Di kisi, gradasi dan ikon berupa bitmap kecil yang
 * dibuat sekali, jadi ratusan bilah yang ikut digulir hanya menjadi salinan gambar. Setiap kali hasil sebuah sel berubah,
 * warnanya mengalir, bilahnya memanjang atau memendek dari letaknya sekarang, dan ikonnya berganti sambil memantul kecil.
 */
internal class RulePaint(private val ctx: Context, private val redraw: () -> Unit = {}) {
    private val p = Paint(); private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint().apply { style = Paint.Style.STROKE }
    private val src = Rect(); private val dst = RectF()
    private val vector by lazy(LazyThreadSafetyMode.NONE) { ScenePaint(ctx) }

    // ---------- peralihan ----------

    /** Satu sel yang sedang beralih dari [from] ke [to]; nilai tengahnya dihitung sekali per frame. */
    class Fade internal constructor(internal var from: RuleHit, internal var to: RuleHit, internal var at: Long) {
        /** Kemajuan warna, bilah, dan ikon. */
        var ink = 0f; internal set
        var grow = 0f; internal set
        var pop = 0f; internal set
        val done get() = ink >= 1f && grow >= 1f && pop >= 1f
        internal fun step(now: Long) {
            val e = (now - at).toFloat()
            ink = Motion.STANDARD.getInterpolation((e / INK_MS).coerceIn(0f, 1f)); grow = Motion.ENTER.getInterpolation((e / GROW_MS).coerceIn(0f, 1f)); pop = (e / POP_MS).coerceIn(0f, 1f)
            if (e >= GROW_MS) { ink = 1f; grow = 1f; pop = 1f }
        }
        /** Gaya yang berlaku sekarang (tebal, miring, garis berganti di tengah peralihan). */
        fun style(st: CellStyle): CellStyle = if (ink < 0.5f) from.on(st) else to.on(st)
        fun fill(st: CellStyle): Int { val a = from.on(st).fill; val b = to.on(st).fill; return if (a == b) a else RuleRun.mix(if (a == 0) PAPER else a, if (b == 0) PAPER else b, ink.toDouble()) }
        fun color(st: CellStyle): Int { val a = from.on(st).color.let { if (it == 0) INK else it }; val b = to.on(st).color.let { if (it == 0) INK else it }; return if (a == b) a else RuleRun.mix(a, b, ink.toDouble()) }
    }

    /** Hasil tiap sel pada frame ini dan frame sebelumnya: hanya sel yang tadi sudah tampak yang beralih, sisanya langsung jadi. */
    private var now = LongMap<RuleHit>(1024); private var was = LongMap<RuleHit>(1024)
    private var fades = LongMap<Fade>(256); private var live = 0
    private var clock = 0L; private var waveUntil = 0L
    private var moves = true; private var some = false
    /** Frame terakhir masih menampilkan format bersyarat: aturan yang baru dihapus memudar dulu, tidak hilang sekejap. */
    val busy get() = some

    /** Awal frame. [animate] false = baris sedang bergeser: tidak ada peralihan yang dimulai. */
    fun begin(animate: Boolean) {
        val t = was; was = now; now = t; now.clear(); clock = SystemClock.uptimeMillis(); live = 0; some = false; moves = animate && Motion.on()
        if (!moves) { fades.clear(); if (!animate) was.clear() }
        fresh = moves && was.size == 0 && clock < waveUntil
    }
    /** Aturan pertama di lembar ini baru saja dipasang: semua selnya beralih dari polos, bukan langsung jadi. */
    private var fresh = false
    /** Frame ini tanpa format bersyarat sama sekali. */
    fun idle() { if (now.size > 0 || was.size > 0) forget() }
    /** Akhir frame: true = masih ada yang bergerak. */
    fun end(): Boolean { if (live == 0) fades.clear(); return live > 0 }
    /** Perubahan berikutnya mengalir baris demi baris dari atas (aturan baru dipasang), bukan serentak. */
    fun wave() { waveUntil = SystemClock.uptimeMillis() + 220L }
    /** Sel-selnya bukan yang tadi lagi. */
    fun forget() { now.clear(); was.clear(); fades.clear(); some = false }

    /** Catat hasil [h] sel [key] di baris tampak ke-[line]; mulai peralihannya bila berbeda dari frame sebelumnya. */
    fun follow(key: Long, h: RuleHit, line: Int) {
        now[key] = h; if (!h.none) some = true
        val old = was[key] ?: if (fresh) RuleHit.NONE else null; var f = if (fades.size == 0) null else fades[key]
        if (moves && old != null && old !== h && old != h) {
            val start = clock + if (clock < waveUntil) min(line * 11L, 210L) else 0L
            if (f == null || f.done) { f = Fade(old, h, start); fades[key] = f } else { f.step(clock); f.from = between(f); f.to = h; f.at = start }
        }
        if (f != null && !f.done) { f.step(clock); if (!f.done) { live++; some = true } }
    }
    fun hit(key: Long): RuleHit? = now[key]
    fun fade(key: Long): Fade? = if (fades.size == 0) null else fades[key]?.takeIf { !it.done }

    /** Keadaan di tengah peralihan yang dipotong peralihan baru. */
    private fun between(f: Fade): RuleHit {
        val a = f.from; val b = f.to; val t = f.ink; val x = if (t < 0.5f) a.look else b.look
        fun mid(p: Int, q: Int, none: Int) = if (p == q) p else RuleRun.mix(if (p == 0) none else p, if (q == 0) none else q, t.toDouble())
        return RuleHit(x.copy(fill = mid(a.look.fill, b.look.fill, PAPER), color = mid(a.look.color, b.look.color, INK)), if (a.bar == null && b.bar == null) null else bar(a.bar, b.bar, f.grow), if (f.pop < 0.5f) a.icon else b.icon, b.show)
    }
    /** Bilah di antara [a] dan [b]; yang belum ada tumbuh dari pangkalnya, yang hilang menyusut ke sana. */
    private fun bar(a: RuleHit.Bar?, b: RuleHit.Bar?, t: Float): RuleHit.Bar? {
        if (a == b) return b
        if (a == null) { b!!; val o = if (b.back) b.b else b.a; return b.copy(a = o + (b.a - o) * t, b = o + (b.b - o) * t) }
        if (b == null) { val o = if (a.back) a.b else a.a; return if (t >= 1f) null else a.copy(a = a.a + (o - a.a) * t, b = a.b + (o - a.b) * t) }
        return b.copy(color = if (a.color == b.color) b.color else RuleRun.mix(a.color, b.color, t.toDouble()), edge = if (a.edge == 0 || b.edge == 0 || a.edge == b.edge) b.edge else RuleRun.mix(a.edge, b.edge, t.toDouble()),
            a = a.a + (b.a - a.a) * t, b = a.b + (b.b - a.b) * t, axis = if (a.axis < 0f || b.axis < 0f) b.axis else a.axis + (b.axis - a.axis) * t)
    }

    // ---------- bilah data ----------

    private val strips = LruCache<Int, Bitmap>(24)
    /** Gradasi satu warna selebar 64 titik; diregangkan selebar bilahnya. */
    private fun strip(c: Int): Bitmap = strips.get(c) ?: Bitmap.createBitmap(IntArray(64) { RuleRun.mix(c, pale(c), it / 63.0) }, 64, 1, Bitmap.Config.ARGB_8888).also { strips.put(c, it) }

    /** Bilah sel di kotak (x, y, w, h); [u] = piksel per satuan lembar, [ink] = kepekatan (baris yang sedang menutup). */
    fun bar(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float, hit: RuleHit, f: Fade?, ink: Float = 1f) {
        val b = (if (f == null) hit.bar else bar(f.from.bar, f.to.bar, f.grow)) ?: return
        val m = min(1.5f * u, min(w, h) * 0.12f); val l = x + m; val r = x + w - m; val t = y + m; val z = y + h - m - max(1f, 0.5f * u); if (r <= l || z <= t) return
        val a = l + (r - l) * b.a.coerceIn(0f, 1f); val e = l + (r - l) * b.b.coerceIn(0f, 1f); val alpha = (255 * ink).toInt()
        if (e - a > 0.3f) {
            if (b.gradient) {
                pic.alpha = alpha
                // memanjang ke kiri: gradasinya dibalik dengan kotak sumber dari kanan ke kiri tidak didukung, jadi kanvasnya yang dicerminkan
                src.set(0, 0, 64, 1); dst.set(a, t, e, z)
                if (b.back) { c.save(); c.scale(-1f, 1f, (a + e) / 2, 0f); c.drawBitmap(strip(b.color), src, dst, pic); c.restore() } else c.drawBitmap(strip(b.color), src, dst, pic)
            } else { p.color = b.color; p.alpha = alpha; c.drawRect(a, t, e, z, p) }
            if (b.edge != 0) { val k = max(1f, u * 0.75f); line.color = b.edge; line.alpha = alpha; line.strokeWidth = k; if (e - a > k) c.drawRect(a + k / 2, t + k / 2, e - k / 2, z - k / 2, line) }
        }
        if (b.axis >= 0f) {
            // sumbu nol: garis putus-putus yang menyambung antar baris
            val q = l + (r - l) * b.axis.coerceIn(0f, 1f); val k = max(1f, u * 0.75f); p.color = b.axisColor; p.alpha = alpha * 3 / 4; val step = max(3f, 3.4f * u); var v = y
            while (v < y + h) { c.drawRect(q - k / 2, v, q + k / 2, min(v + step * 0.6f, y + h), p); v += step }
        }
    }

    // ---------- ikon ----------

    private val icons = LruCache<Int, Bitmap>(96)
    private fun icon(g: Int, px: Int): Bitmap = icons.get(g * 1024 + px) ?: Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { b ->
        val k = Canvas(b); k.scale(px / 16f, px / 16f); vector.draw(k, RuleGlyphs.scene(g)) { null }; b.prepareToDraw(); icons.put(g * 1024 + px, b)
    }
    /** Ikon sel di kotak bersisi [s]. */
    fun icon(c: Canvas, x: Float, y: Float, s: Float, hit: RuleHit, f: Fade?, ink: Float = 1f) {
        if (f == null || f.from.icon == f.to.icon) { stamp(c, hit.icon, x, y, s, 1f, ink); return }
        // yang lama mengecil habis dulu, yang baru muncul memantul
        val t = f.pop
        if (t < 0.35f) stamp(c, f.from.icon, x, y, s, 1f - t / 0.35f * 0.5f, ink * (1f - t / 0.35f))
        else { val q = (t - 0.35f) / 0.65f; stamp(c, f.to.icon, x, y, s, 0.5f + 0.5f * Motion.SPRING.getInterpolation(q), ink * min(1f, q * 3f)) }
    }
    /** Ikon [g] di kotak bersisi [s], diperbesar [k] kali dari tengahnya. */
    fun stamp(c: Canvas, g: Int, x: Float, y: Float, s: Float, k: Float = 1f, ink: Float = 1f) {
        if (g < 0 || ink <= 0f) return
        val px = s.roundToInt().coerceIn(6, 400); val b = icon(g, px); val d = s * k / 2; val cx = x + s / 2; val cy = y + s / 2
        pic.alpha = (255 * min(1f, ink)).toInt(); if (k == 1f) c.drawBitmap(b, x.roundToInt().toFloat(), y.roundToInt().toFloat(), pic) else { dst.set(cx - d, cy - d, cx + d, cy + d); c.drawBitmap(b, null, dst, pic) }
    }

    // ---------- cetak ----------

    private val shades = HashMap<Int, LinearGradient>(); private val mx = Matrix()
    /**
     * Bilah & ikon sel [k] di kotak [r] pada halaman cetak. [px] = piksel per satuan halaman di layar: memakai gambar siap
     * pakai supaya halaman penuh ikon tetap ringan digulir; 0 = vektor, untuk PDF.
     */
    fun print(c: Canvas, k: SheetLayout.Cell, r: RectF, px: Float = 0f) {
        val s = SheetLayout.ICON; val x = r.left + SheetLayout.PAD_X - 1
        val left = if (!k.bare) x else when (k.align) { HAlign.CENTER -> r.centerX() - s / 2; HAlign.RIGHT -> r.right - SheetLayout.PAD_X - s; else -> x }
        if (px > 0f) {
            if (k.bar != null) bar(c, r.left, r.top, r.width(), r.height(), 0.75f, RuleHit(RuleLook.NONE, k.bar, -1, true), null)
            if (k.icon >= 0) { val need = s * px; pic.alpha = 255; dst.set(left, r.centerY() - s / 2, left + s, r.centerY() + s / 2); c.drawBitmap(icon(k.icon, SIZES.firstOrNull { it >= need } ?: SIZES.last()), null, dst, pic) }
        } else print(c, r.left, r.top, r.width(), r.height(), k.bar, k.icon, s, left)
    }

    /** Bilah & ikon sebagai vektor. */
    fun print(c: Canvas, x: Float, y: Float, w: Float, h: Float, bar: RuleHit.Bar?, icon: Int, size: Float, left: Float) {
        if (bar != null) {
            val m = 1f; val l = x + m; val r = x + w - m; val a = l + (r - l) * bar.a; val e = l + (r - l) * bar.b; val t = y + m; val z = y + h - m
            if (e - a > 0.1f) {
                p.color = bar.color; p.alpha = 255
                if (bar.gradient) { val g = shades.getOrPut(bar.color) { LinearGradient(0f, 0f, 1f, 0f, bar.color, pale(bar.color), Shader.TileMode.CLAMP) }; mx.setScale(if (bar.back) a - e else e - a, 1f); mx.postTranslate(if (bar.back) e else a, 0f); g.setLocalMatrix(mx); p.shader = g }
                c.drawRect(a, t, e, z, p); p.shader = null
                if (bar.edge != 0) { line.color = bar.edge; line.alpha = 255; line.strokeWidth = 0.6f; c.drawRect(a, t, e, z, line) }
            }
            if (bar.axis >= 0f) { val q = l + (r - l) * bar.axis; p.color = bar.axisColor; p.alpha = 190; var v = y; while (v < y + h) { c.drawRect(q - 0.3f, v, q + 0.3f, min(v + 1.8f, y + h), p); v += 3f } }
        }
        if (icon >= 0) { c.save(); c.translate(left, y + (h - size) / 2); c.scale(size / 16f, size / 16f); vector.draw(c, RuleGlyphs.scene(icon)) { null }; c.restore() }
    }

    companion object {
        const val INK_MS = 240f; const val GROW_MS = 420f; const val POP_MS = 380f
        /** Ukuran ikon halaman cetak: beberapa saja, supaya memperbesar halaman tidak membuat gambar baru terus-menerus. */
        private val SIZES = intArrayOf(16, 24, 36, 54, 80, 120, 180)
        private const val PAPER = 0xFFFFFFFF.toInt(); private const val INK = 0xFF000000.toInt()
        /** Ujung terang gradasi bilah. */
        fun pale(c: Int) = RuleRun.mix(c, PAPER, 0.8)
    }
}
