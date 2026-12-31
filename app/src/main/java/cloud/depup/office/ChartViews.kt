package cloud.depup.office

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pratinjau grafik yang sedang disusun, digambar seukuran aslinya lalu diperkecil, jadi rupanya sama dengan di lembar.
 * Ubahannya mengalir: jenis baru tumbuh, nilai berpindah, ubahan rupa memudar. Bagian yang diketuk dilaporkan ke [tapped]
 * sebagai nomor seri dan titiknya, atau salah satu [Scene.Zone].
 */
@SuppressLint("ViewConstructor")
internal class ChartPreview(ctx: Context, private val w: Double, private val h: Double, private val tapped: (Int, Int) -> Unit) : View(ctx) {
    private val paint = ScenePaint(ctx); private val den = resources.displayMetrics.density
    private val card = Paint(Paint.ANTI_ALIAS_FLAG); private val clip = Path(); private val at = RectF()
    private var spec: ChartSpec? = null; private var data: ChartData? = null; private var was: ChartData? = null
    private var scene: Scene? = null; private var old: Scene? = null; private var turned = 0L; private var born = 0L; private var flow = 0L
    /** Seri yang sedang diatur: yang lain meredup. */
    private var focus = -1; private var dot = -1

    init { isClickable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    /** [calm] = langsung berganti tanpa peralihan. */
    fun show(s: ChartSpec?, d: ChartData?, grow: Boolean, calm: Boolean = false) {
        val now = SystemClock.uptimeMillis(); val move = Motion.on() && isAttachedToWindow && !calm; val a = data
        if (spec != null && s != null && move) { old = scene; turned = now } else old = null
        was = if (!grow && move && a != null && d != null && d.near(a) && !d.v.indices.all { d.v[it].contentEquals(a.v[it]) }) a else null; flow = now
        // ketikan yang datang selagi grafiknya masih tumbuh tidak memotong tumbuhnya
        if (grow && move || spec == null && Motion.on()) born = now else if (!calm) born = -1L
        spec = s; data = d; scene = null; invalidate()
    }
    fun focus(i: Int, point: Int = -1) { if (focus == i && dot == point) return; if (Motion.on() && isAttachedToWindow) { old = scene; turned = SystemClock.uptimeMillis() }; focus = i; dot = point; scene = null; invalidate() }

    /** Letak gambarnya di layar. */
    fun place(out: RectF) { fit(); val q = IntArray(2); getLocationOnScreen(q); out.set(at); out.offset(q[0].toFloat(), q[1].toFloat()) }
    val drawn: Scene? get() = spec?.let { s -> data?.let { ChartScene.build(s, it, w, h, paint) } }

    private fun fit() { val k = min(width / w, height / h).toFloat(); val fw = (w * k).toFloat(); val fh = (h * k).toFloat(); at.set((width - fw) / 2, (height - fh) / 2, (width + fw) / 2, (height + fh) / 2) }

    override fun onDraw(c: Canvas) {
        val s = spec ?: return; val d = data ?: return; if (width == 0 || height == 0) return
        val now = SystemClock.uptimeMillis(); fit(); val k = at.width() / w.toFloat()
        val g = if (born < 0) 1.0 else ((now - born) / SheetArt.GROW.toDouble()).coerceIn(0.0, 1.0); val t = if (was == null) 1.0 else ((now - flow) / SheetArt.FLOW.toDouble()).coerceIn(0.0, 1.0)
        val sc = scene?.takeIf { g >= 1 && t >= 1 } ?: ChartScene.build(s, d, w, h, paint, g, was, 1 - (1 - t) * (1 - t) * (1 - t), if (focus >= 0) Scene.Spot(focus, dot, 0.0, 0.0, 0.0, 0.0) else null, true)
        if (g >= 1 && t >= 1) { scene = sc; was = null }
        val f = if (old == null) 1f else ((now - turned) / SheetArt.TURN.toFloat()).coerceIn(0f, 1f); if (f >= 1f) old = null
        clip.rewind(); clip.addContinuousRect(at.left, at.top, at.right, at.bottom, 4 * den)
        c.save(); c.clipPath(clip); c.drawColor(RulePaper.PAPER); c.translate(at.left, at.top); c.scale(k, k)
        old?.let { q -> paint.draw(c, q) { null }; c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), (f * 255).toInt()) }
        paint.draw(c, sc) { null }; if (old != null) c.restore()
        c.restore(); if (g < 1 || t < 1 || f < 1f) postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { dx = e.x; dy = e.y }
        if (e.actionMasked == MotionEvent.ACTION_UP && hypot(e.x - dx, e.y - dy) < 14 * den) { hit(e.x, e.y)?.let { (a, b) -> performClick(); tapped(a, b) } }
        return super.onTouchEvent(e)
    }
    override fun performClick(): Boolean = super.performClick()
    private var dx = 0f; private var dy = 0f
    private fun hit(x: Float, y: Float): Pair<Int, Int>? {
        val s = scene ?: return null; val k = at.width() / w; val px = (x - at.left) / k; val py = (y - at.top) / k; val reach = 16 * den / k
        s.zones.firstOrNull { px >= it.l - 4 && px <= it.r + 4 && py >= it.t - 4 && py <= it.b + 4 }?.let { return it.kind to -1 }
        return s.spots.minByOrNull { it.far(px, py) }?.takeIf { it.far(px, py) <= reach }?.let { it.series to it.point } ?: (Scene.PLOT to -1)
    }
}

/** Gambar kecil sebuah grafik tanpa tulisan; muncul membesar saat isinya siap ([show]). */
@SuppressLint("ViewConstructor")
internal class ChartThumb(ctx: Context, private val paint: ScenePaint, private val pad: Int = 7, /** Gambarnya memenuhi ubinnya, sudutnya ikut membulat. */ private val round: Int = 0) : View(ctx) {
    private var scene: Scene? = null; private var t = 1f; private var anim: ValueAnimator? = null; private val clip = Path()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { clip.rewind(); clip.addContinuousRect(0f, 0f, w.toFloat(), h.toFloat(), round * resources.displayMetrics.density) }
    fun show(s: Scene?) {
        val first = scene == null; scene = s; anim?.cancel(); t = 1f
        if (first && s != null && Motion.on() && isAttachedToWindow) { t = 0f; anim = ValueAnimator.ofFloat(0f, 1f).apply { duration = Motion.MED + 60L; interpolator = Motion.ENTER; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() } }
        invalidate()
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.cancel(); t = 1f }
    override fun onDraw(c: Canvas) {
        val s = scene ?: return; val p = pad * resources.displayMetrics.density; val fw = width - 2 * p; val fh = height - 2 * p; if (fw <= 0 || fh <= 0) return
        val k = (if (round > 0) max(fw / s.w, fh / s.h) else min(fw / s.w, fh / s.h)).toFloat(); val z = if (round > 0) 1f else 0.9f + 0.1f * t; c.save(); if (round > 0) c.clipPath(clip)
        c.translate(width / 2f, height / 2f); c.scale(k * z, k * z); c.translate(-s.w.toFloat() / 2, -s.h.toFloat() / 2)
        if (t < 1f) c.saveLayerAlpha(0f, 0f, s.w.toFloat(), s.h.toFloat(), (t * 255).toInt())
        paint.draw(c, s) { null }; if (t < 1f) c.restore(); c.restore()
    }
}

/** Beberapa warna berdampingan di dalam satu ubin. */
@SuppressLint("ViewConstructor")
internal class ToneStrip(ctx: Context, private val tones: List<Int>, private val pad: Int = 9) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val clip = Path()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { val m = pad * resources.displayMetrics.density; clip.rewind(); clip.addContinuousRect(m, m, w - m, h - m, 6 * resources.displayMetrics.density) }
    override fun onDraw(c: Canvas) {
        if (tones.isEmpty() || width == 0) return; val m = pad * resources.displayMetrics.density; val cw = (width - 2 * m) / tones.size
        c.save(); c.clipPath(clip); for ((i, x) in tones.withIndex()) { p.color = x; c.drawRect(m + i * cw - 0.5f, m, m + (i + 1) * cw + 0.5f, height - m, p) }; c.restore()
    }
}

/**
 * Grafik [scene] terbang dari pratinjaunya ([from]) ke tempatnya di lembar. [to] dibaca di tiap bingkai karena lembarnya
 * bisa masih bergulir. Koordinatnya layar.
 */
@SuppressLint("ViewConstructor")
internal class ChartFlight(ctx: Context, private val scene: Scene, private val from: RectF, private val to: (RectF) -> Boolean, private val done: () -> Unit) : View(ctx) {
    private val paint = ScenePaint(ctx); private val den = resources.displayMetrics.density; private val clip = Path(); private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val goal = RectF(from); private val now = RectF(); private var t = 0f; private val q = IntArray(2); private var over = false
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply { duration = 460L; interpolator = null; addUpdateListener { t = it.animatedValue as Float; invalidate(); if (t >= 1f) end() } }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim.cancel(); end() }
    private fun end() { if (over) return; over = true; done(); post { (parent as? android.view.ViewGroup)?.removeView(this) } }

    override fun onDraw(c: Canvas) {
        to(goal); getLocationOnScreen(q); val e = Motion.STANDARD.getInterpolation(t)
        fun mix(a: Float, b: Float) = a + (b - a) * e
        // sedikit terangkat di tengah jalan, lalu mendarat rata
        val lift = 4 * t * (1 - t); val grow = 1f + 0.03f * lift
        now.set(mix(from.left, goal.left), mix(from.top, goal.top), mix(from.right, goal.right), mix(from.bottom, goal.bottom)); now.offset(-q[0].toFloat(), -q[1].toFloat()); now.inset(-now.width() * (grow - 1) / 2, -now.height() * (grow - 1) / 2)
        for (i in 3 downTo 1) { val m = 3 * den * i * lift; if (m < 0.5f) break; shade.color = (0x12 * lift).toInt() shl 24; c.drawRoundRect(now.left - m * 0.6f, now.top - m * 0.2f, now.right + m * 0.6f, now.bottom + m * 1.2f, m + 6 * den, m + 6 * den, shade) }
        val r = 12 * den * (1 - e); c.save(); if (r > 0.5f) { clip.rewind(); clip.addContinuousRect(now.left, now.top, now.right, now.bottom, min(r, min(now.width(), now.height()) / 2)); c.clipPath(clip) }
        c.translate(now.left, now.top); c.scale(max(0.001f, now.width() / scene.w.toFloat()), max(0.001f, now.height() / scene.h.toFloat())); paint.draw(c, scene) { null }; c.restore()
    }
}

/**
 * Bilah di bawah kisi selama pengguna memilih rentang data langsung di lembarnya: rentangnya sekarang, seluruh tabel di
 * sekitarnya ([table]), batal, dan pakai.
 */
internal class RangeBar(private val ctx: Context, private val table: (CellRange) -> CellRange?, private val widen: (CellRange) -> Unit, private val use: (CellRange) -> Unit, private val quit: () -> Unit) {
    private val name = ctx.tv("", 18f, C.TEXT, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val note = ctx.tv("", 13f, C.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val whole = ctx.tv("Seluruh tabel", 13.5f, C.TEAL, true).apply { gravity = android.view.Gravity.CENTER; minHeight = ctx.dp(40); setPadding(ctx.dp(14), 0, ctx.dp(14), 0); background = ctx.rippleBg(100, C.TEAL_SOFT); isClickable = true; isFocusable = true; visibility = View.GONE; springPress(0.94f) }
    private var at: CellRange? = null; private var over = false
    val view: android.widget.LinearLayout = ctx.vbox().apply {
        background = ctx.raised(C.SURFACE, 24, 8f); setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(12), ctx.dp(12)); isClickable = true
        add(ctx.hbox().apply { add(ctx.vbox().apply { add(name); add(note, top = 1) }, w = 0, weight = 1f); addView(whole, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = ctx.dp(8) }) })
        add(ctx.hbox().apply { add(ctx.btn("Batal", false, C.TEXT) { cancel() }, w = 0, weight = 1f); add(ctx.btn("Pakai rentang ini", true, C.TEAL) { at?.let { g -> leave(); use(g) } }, w = 0, weight = 1.6f, side = 8) }, top = 12)
    }

    fun show(s: SheetData, g: CellRange) {
        if (over) return
        at = g; name.text = g.ref(); note.text = "${s.name} · " + (if (g.isSingle) "Seret titik di sudutnya untuk melebarkan" else "${g.rows} baris × ${g.cols} kolom")
        val t = table(g); whole.setOnClickListener { haptic(whole); table(at ?: g)?.let { widen(it) } }; whole.showIf(t != null)
    }
    fun enter() { if (!Motion.on()) return; view.alpha = 0f; view.translationY = ctx.dp(56).toFloat(); view.animate().alpha(1f).translationY(0f).setDuration(Motion.SPRING_SOFT_MS).setInterpolator(Motion.SPRING_SOFT).start() }
    fun cancel() { if (over) return; leave(); quit() }
    private fun leave() {
        over = true; val p = view.parent as? android.view.ViewGroup ?: return; if (!Motion.on()) { p.removeView(view); return }
        view.animate().alpha(0f).translationY(ctx.dp(40).toFloat()).setDuration(Motion.FAST + 40L).setInterpolator(Motion.EXIT).withEndAction { p.removeView(view) }.start()
    }
}
