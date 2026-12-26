package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Semua halaman formulir dalam satu kanvas: gulir, cubit, dan perbesar mulus; isian disorot dengan warna isi (tanpa garis
 * tepi), dan nilainya digambar langsung dari [FormState] memakai tata letak yang sama dengan hasil simpannya ([FormLook]).
 * Tampilan ini tidak pernah mengubah keadaan sendiri: ketukan dan geseran dilaporkan ke [Host].
 */
@SuppressLint("ViewConstructor")
class FormView(ctx: Context, private val st: FormState, private val pages: FormPages) : View(ctx) {

    interface Host {
        /** Isian diketuk; [cell] = petak ke berapa (isian berpetak), selain itu -1. */
        fun onField(x: PdfForm.Field, s: PdfForm.Spot, cell: Int)
        /** Tempat kosong di halaman diketuk (pt halaman). */
        fun onPaper(page: Int, x: Float, y: Float)
        /** Tempelan dipilih / dilepas (null). */
        fun onPick(m: FormMark?)
        /** Tempelan selesai digeser atau diubah ukurannya. */
        fun onMoved(from: FormMark, to: FormMark)
        /** Tempelan teks yang sudah terpilih diketuk lagi: ubah tulisannya. */
        fun onRetype(m: FormMark.Text)
        /** Alat tempel aktif dan ketukannya tepat di tempelan [m]. true = sudah ditangani (mis. dihapus). */
        fun onAgain(m: FormMark): Boolean
        /** Letak halaman di layar berubah. */
        fun onCamera()
        fun onVisible(first: Int, last: Int)
    }

    var host: Host? = null
    private val form = st.form
    private val d = resources.displayMetrics.density
    private fun px(v: Float) = v * d

    // ------------------------------------------------------------------ tata letak dokumen (pt)

    private val tops = FloatArray(form.pages.size); private val lefts = FloatArray(form.pages.size)
    private val wide = form.pages.maxOfOrNull { it.w } ?: 1f
    private val tall: Float
    init { var y = 0f; for ((i, p) in form.pages.withIndex()) { tops[i] = y; lefts[i] = (wide - p.w) / 2; y += p.h + GAP }; tall = max(1f, y - GAP) }

    // ------------------------------------------------------------------ kamera

    /** Skala layar (px per pt); [ox],[oy] = letak pojok dokumen di layar. */
    var k = 0f; private set
    private var ox = 0f; private var oy = 0f
    var fit = 0f; private set
    private val deep get() = max(fit * 6f, px(9f))
    private var insetTop = 0; private var insetBottom = 0

    /** Pegas teredam kritis dengan rumus tertutup: sama halusnya di 60 maupun 120 Hz, dan bisa dibelokkan kapan saja. */
    private class Spring(var x: Float = 0f) { var v = 0f; var to = x
        fun step(dt: Float, w: Float) { val q = x - to; val e = exp(-w * dt); val t = (v + w * q) * dt; v = (v - w * t) * e; x = to + (q + t) * e }
        fun rest(e: Float) = abs(x - to) < e && abs(v) < e * 8
        fun set(a: Float) { x = a; to = a; v = 0f }
    }
    private val zk = Spring(); private val zx = Spring(); private val zy = Spring()
    private var flying = false; private var lastFrame = 0L; private var pace = 13f
    private val scroller = OverScroller(ctx)

    fun insets(top: Int, bottom: Int) {
        if (top == insetTop && bottom == insetBottom) return
        val first = insetTop == 0 && insetBottom == 0 && k > 0f && oy == px(MARGIN)
        insetTop = top; insetBottom = bottom
        if (k <= 0f) return
        if (first) oy = insetTop + px(MARGIN)
        if (!flying && !touching) { val c = clamp(k, ox, oy); if (abs(c[0] - ox) > 0.5f || abs(c[1] - oy) > 0.5f) if (first) { ox = c[0]; oy = c[1] } else fly(k, c[0], c[1]) }
        invalidate(); host?.onCamera()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val f = max(0.05f, (w - 2 * px(MARGIN)) / wide)
        if (k <= 0f) { fit = f; k = f; ox = (w - wide * k) / 2; oy = insetTop + px(MARGIN) } else if (w != ow) {
            // HP dimiringkan: halaman yang sedang dibaca tetap di tempatnya
            val at = (insetTop + px(MARGIN) - oy) / k; val z = k / fit
            fit = f; k = (f * z).coerceIn(f, deep); ox = (w - wide * k) / 2; oy = insetTop + px(MARGIN) - at * k; pages.drop()
            flying = false
        }
        clamp(k, ox, oy).let { ox = it[0]; oy = it[1] }
        settle(); host?.onCamera()
    }

    private val lim = FloatArray(2)
    /** Letak terdekat yang masih memperlihatkan dokumen. */
    private fun clamp(z: Float, x: Float, y: Float): FloatArray {
        val m = px(MARGIN); val cw = wide * z; val ch = tall * z; val top = insetTop + m; val bottom = height - insetBottom - m
        lim[0] = if (cw + 2 * m <= width + 1f) (width - cw) / 2 else x.coerceIn(width - m - cw, m)
        lim[1] = if (ch <= bottom - top) top else y.coerceIn(bottom - ch, top)
        return lim
    }

    /** Terbang ke skala [z] dengan pojok dokumen di ([x],[y]); kecepatan yang sedang berjalan diteruskan. */
    private fun fly(z: Float, x: Float, y: Float, speed: Float = 13f) {
        if (!Motion.on()) { k = z; ox = x; oy = y; flying = false; settle(); host?.onCamera(); invalidate(); return }
        val mx = width / 2f; val my = height / 2f
        if (!flying) { zk.set(ln(k)); zx.set((mx - ox) / k); zy.set((my - oy) / k); lastFrame = 0L }
        scroller.forceFinished(true)
        zk.to = ln(z); zx.to = (mx - x) / z; zy.to = (my - y) / z; pace = speed; flying = true
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (flying) {
            val now = System.nanoTime(); val dt = if (lastFrame == 0L) 0.008f else ((now - lastFrame) / 1e9f).coerceIn(0f, 0.05f); lastFrame = now
            zk.step(dt, pace); zx.step(dt, pace); zy.step(dt, pace)
            if (zk.rest(1e-3f) && zx.rest(0.3f / k) && zy.rest(0.3f / k)) { zk.x = zk.to; zx.x = zx.to; zy.x = zy.to; flying = false }
            k = exp(zk.x); ox = width / 2f - zx.x * k; oy = height / 2f - zy.x * k
            if (!flying) settle()
            host?.onCamera(); postInvalidateOnAnimation()
        } else if (scroller.computeScrollOffset()) {
            ox = scroller.currX.toFloat(); oy = scroller.currY.toFloat()
            if (scroller.isFinished) settle()
            host?.onCamera(); postInvalidateOnAnimation()
        }
    }

    private var seen = -1 to -1
    /** Kamera berhenti: bagian yang terlihat digambar tajam, halaman berikutnya disiapkan. */
    private val sharp = Runnable {
        if (width == 0 || k <= 0f || touching || flying) return@Runnable
        val want = HashMap<Int, RectF>()
        for (i in form.pages.indices) {
            if (k <= fit * 1.12f && pages.full(i, baseWidth(i))) continue
            val p = form.pages[i]; val l = ox + lefts[i] * k; val t = oy + tops[i] * k
            val r = RectF(max(0f, -l / k), max(0f, -t / k), min(p.w, (width - l) / k), min(p.h, (height - t) / k))
            if (r.width() > 1f && r.height() > 1f) want[i] = r
        }
        pages.sharpen(want, k)
    }
    private fun settle() {
        removeCallbacks(sharp); postDelayed(sharp, 90L)
        val a = pageAt(insetTop.toFloat()); val b = pageAt((height - insetBottom).toFloat())
        if (a to b != seen) { seen = a to b; host?.onVisible(a, b); a11y.invalidateRoot() }
        pages.warm(b + 1, baseWidth(min(b + 1, form.pages.size - 1)))
    }
    private fun pageAt(y: Float): Int { val v = (y - oy) / k; var i = 0; while (i < tops.size - 1 && tops[i + 1] - GAP / 2 < v) i++; return i }
    /** Halaman yang paling banyak terlihat. */
    val page: Int get() = if (k <= 0f) 0 else pageAt((insetTop + height - insetBottom) / 2f)
    private fun baseWidth(i: Int) = max(1, (form.pages[i].w * fit).toInt())

    /** Kotak halaman [i] (pt) di layar. */
    fun onScreen(i: Int, b: FloatArray, out: RectF): RectF { val l = ox + lefts[i] * k; val t = oy + tops[i] * k; out.set(l + b[0] * k, t + b[1] * k, l + b[2] * k, t + b[3] * k); return out }

    fun goPage(i: Int) { val c = clamp(k, ox, insetTop + px(MARGIN) - tops[i.coerceIn(0, tops.size - 1)] * k); fly(k, c[0], c[1], 10f) }

    /**
     * Bawa kotak [b] di halaman [i] ke tempat yang enak diisi: tulisan berukuran [size] pt cukup besar untuk dibaca, dan
     * kotaknya di atas papan ketik. Skala hanya berganti bila tulisannya terlalu kecil atau kotaknya terpotong padahal
     * bisa utuh, jadi berpindah isian cukup menggeser, tidak naik-turun skala. [whole] = kotak lebar yang perlu terlihat
     * utuh (berbaris banyak, berpetak): boleh sedikit lebih kecil. [lean] = keterangannya di sebelah kiri, jadi
     * kotaknya ditaruh agak ke kanan supaya keterangan itu ikut terlihat.
     */
    fun show(i: Int, b: FloatArray, size: Float, whole: Boolean = false, lean: Boolean = false) {
        if (width == 0) return
        val free = height - insetTop - insetBottom; val bw = b[2] - b[0]; val bh = b[3] - b[1]; val pt = size.coerceAtLeast(4f)
        val all = (width - px(40f)) / bw.coerceAtLeast(1f)
        val best = max(min(px(13.5f) / pt, all), px(if (whole) 8f else 9f) / pt).coerceIn(fit, deep)
        val small = k * pt < px(9.5f) && k < best * 0.92f; val cut = bw * k > width - px(16f) && best < k * 0.97f
        val z = (if (small || cut || k > max(best, fit) * 2.4f) best else k).coerceIn(fit, deep)
        val l = lefts[i] + b[0]; val t = tops[i] + b[1]
        val aim = if (lean) width - px(24f) - (l + bw) * z else width / 2f - (l + min(bw, (width - px(40f)) / z) / 2) * z
        var x = if (z == k) ox else aim
        var y = if (z == k) oy else insetTop + free * 0.42f - (t + bh / 2) * z
        val m = px(20f)
        if (l * z + x < m || bw * z > width - 2 * m) x = if (lean && bw * z < width * 0.8f) aim else m - l * z else if ((l + bw) * z + x > width - m) x = width - m - (l + bw) * z
        val top = insetTop + px(24f); val low = insetTop + free - px(20f)
        if (t * z + y < top || bh * z > low - top) y = top - t * z else if ((t + bh) * z + y > low) y = min(low - bh * z, insetTop + free * 0.46f) - t * z
        val c = clamp(z, x, y)
        if (abs(c[0] - ox) < 1f && abs(c[1] - oy) < 1f && abs(z - k) < 1e-3f) return
        fly(z, c[0], c[1], if (abs(ln(z / k)) > 0.2f) 11f else 14f)
    }

    /** Geser sedikit supaya titik ([sx] di layar) tetap terlihat saat ketikan memanjang. */
    fun follow(sx: Float) { val m = px(24f); val dx = if (sx > width - m) width - m - sx else if (sx < m) m - sx else return; val c = clamp(k, ox + dx, oy); fly(k, c[0], c[1], 18f) }

    fun fitPage() { val c = clamp(fit, (width - wide * fit) / 2, height / 2f - (height / 2f - oy) / k * fit); fly(fit, c[0], c[1], 11f) }

    // ------------------------------------------------------------------ sentuhan

    private var touching = false; private var pinching = false
    /** Alat tempel sedang aktif: ketukan pertama langsung menempel, tidak menunggu ketuk ganda. */
    var placing = false

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        private var used = false
        override fun onDown(e: MotionEvent): Boolean { used = false; return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean { used = tap(e.x, e.y, placing); return used }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (!used) tap(e.x, e.y, true); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (used || tap(e.x, e.y, false)) return true
            val z = if (k > fit * 1.5f) fit else min(deep, max(fit * 2.4f, px(1.5f)))
            val x = e.x - (e.x - ox) / k * z; val y = e.y - (e.y - oy) / k * z
            val c = clamp(z, x, y); fly(z, c[0], c[1], 11f)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (pinching || drag != 0) return false
            val c = clamp(k, ox - dx, oy - dy)
            if (c[0] == ox && c[1] == oy) return false
            ox = c[0]; oy = c[1]; host?.onCamera(); invalidate(); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (pinching || drag != 0) return false
            val a = clamp(k, -1e7f, -1e7f); val x0 = a[0]; val y0 = a[1]; val b = clamp(k, 1e7f, 1e7f)
            scroller.fling(ox.toInt(), oy.toInt(), vx.toInt(), vy.toInt(), x0.toInt(), b[0].toInt(), y0.toInt(), b[1].toInt())
            postInvalidateOnAnimation(); return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (drag != 0 || pinching) return
            markUnder(e.x, e.y)?.let { m -> pick(m); drag = 1; grab(e.x, e.y); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
        }
    })

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var fx = 0f; private var fy = 0f
        override fun onScaleBegin(g: ScaleGestureDetector): Boolean { if (drag != 0) return false; pinching = true; fx = g.focusX; fy = g.focusY; return true }
        override fun onScale(g: ScaleGestureDetector): Boolean {
            val z = (k * g.scaleFactor).coerceIn(fit * 0.72f, deep * 1.15f)
            ox = g.focusX - (fx - ox) * z / k; oy = g.focusY - (fy - oy) * z / k; k = z; fx = g.focusX; fy = g.focusY
            if (k >= fit) { val c = clamp(k, ox, oy); ox = c[0]; oy = c[1] }
            host?.onCamera(); invalidate(); return true
        }
        override fun onScaleEnd(g: ScaleGestureDetector) {
            pinching = false
            val z = k.coerceIn(fit, deep)
            if (z != k) { val x = g.focusX - (g.focusX - ox) / k * z; val y = g.focusY - (g.focusY - oy) / k * z; val c = clamp(z, x, y); fly(z, c[0], c[1]) }
        }
    }).apply { isQuickScaleEnabled = false }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (k <= 0f) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                touching = true; flying = false; scroller.forceFinished(true); drag = 0
                picked?.let { m -> val w = knob(m); if (hypot(e.x - w.right, e.y - w.bottom) < px(26f)) { drag = 2; grab(e.x, e.y) } else if (w.contains(e.x, e.y) || near(w, e.x, e.y) < px(8f)) { drag = 1; grab(e.x, e.y) } }
            }
            MotionEvent.ACTION_MOVE -> if (drag != 0 && picked != null) { move(e.x, e.y); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (drag != 0) { val moved = drop(e.actionMasked == MotionEvent.ACTION_UP); drag = 0; if (moved) { val c = MotionEvent.obtain(e); c.action = MotionEvent.ACTION_CANCEL; taps.onTouchEvent(c); c.recycle(); settle(); return true } }
            }
        }
        pinch.onTouchEvent(e)
        if (!pinching) taps.onTouchEvent(e)
        if (!touching && scroller.isFinished && !flying) settle()
        return true
    }

    private fun near(r: RectF, x: Float, y: Float) = hypot(max(0f, max(r.left - x, x - r.right)), max(0f, max(r.top - y, y - r.bottom)))

    private val tmp = RectF()
    /** Isian di bawah jari: yang memuat titiknya, atau yang terdekat dalam jangkauan jari. */
    private fun spotUnder(x: Float, y: Float): Pair<PdfForm.Field, PdfForm.Spot>? {
        var best: Pair<PdfForm.Field, PdfForm.Spot>? = null; var score = Float.MAX_VALUE
        for (i in max(0, seen.first)..min(form.pages.size - 1, max(0, seen.second))) for (q in form.spots(i)) {
            if (!q.first.fillable && !q.first.auto && q.first.action.isEmpty()) continue
            onScreen(i, q.second.box, tmp); val far = near(tmp, x, y)
            val reach = if (q.first.kind == PdfForm.Kind.CHECK || q.first.kind == PdfForm.Kind.RADIO) max(px(8f), px(24f) - min(tmp.width(), tmp.height()) / 2) else max(px(4f), px(20f) - tmp.height() / 2)
            val s = if (far == 0f) -1e6f + tmp.width() * tmp.height() * 1e-6f else if (far < reach) far else continue
            if (s < score) { score = s; best = q }
        }
        return best
    }

    private fun tap(x: Float, y: Float, sure: Boolean): Boolean {
        // alat tempel aktif: hanya ketukan tepat di tempelan yang dianggap menyentuhnya, supaya baris rapat bisa ditandai berurutan
        val m = markUnder(x, y, placing)
        if (m != null && placing && host?.onAgain(m) == true) return true
        if (m != null) { if (m === picked && m is FormMark.Text) host?.onRetype(m) else pick(m); return true }
        spotUnder(x, y)?.let { (f, s) ->
            pick(null)
            onScreen(s.page, s.box, tmp)
            val cell = if (f.comb) (((x - tmp.left) / tmp.width()) * f.maxLen).toInt().coerceIn(0, f.maxLen - 1) else -1
            host?.onField(f, s, cell); return true
        }
        if (!sure) return false
        if (picked != null) { pick(null); return true }
        val i = pageAt(y); val px = (x - ox) / k - lefts[i]; val py = (y - oy) / k - tops[i]
        if (px in 0f..form.pages[i].w && py in 0f..form.pages[i].h) host?.onPaper(i, px, py) else host?.onPaper(-1, 0f, 0f)
        return true
    }

    // ------------------------------------------------------------------ tempelan bebas

    var picked: FormMark? = null; private set
    private var ghost: FormMark? = null
    private var drag = 0; private var gx = 0f; private var gy = 0f; private var slid = false
    private var pickAt = 0L

    fun pick(m: FormMark?) { if (m === picked) return; picked = m; ghost = null; pickAt = SystemClock.uptimeMillis(); invalidate(); a11y.invalidateRoot(); host?.onPick(m) }
    /** Tempelan terpilih diganti dengan salinannya yang baru (setelah diubah lewat bilah). */
    fun repick(m: FormMark?) { picked = m; ghost = null; invalidate() }

    private fun grab(x: Float, y: Float) { gx = x; gy = y; slid = false; ghost = null }

    private fun move(x: Float, y: Float) {
        val m = picked ?: return
        if (!slid) { if (hypot(x - gx, y - gy) < px(5f)) return; slid = true; gx = x; gy = y }
        val dx = (x - gx) / k; val dy = (y - gy) / k; val p = form.pages[m.page]; val b = bounds(m)
        ghost = if (drag == 1) shift(m, dx.coerceIn(-b[0], max(-b[0], p.w - b[2])), dy.coerceIn(-b[1], max(-b[1], p.h - b[3]))) else {
            val w = b[2] - b[0]; val h = b[3] - b[1]; val s = max((w + dx) / w, (h + dy) / h)
            when (m) {
                is FormMark.Text -> { val z = (m.size * s).coerceIn(5f, 96f); FormMark.Text(m.page, m.id, m.x, b[1] + z * m.face.asc, m.text, z, m.color, m.face) }
                is FormMark.Tick -> if (m.kind == '-' || m.kind == 'o') FormMark.Tick(m.page, m.id, m.kind, floatArrayOf(b[0], b[1], max(b[0] + 8f, b[2] + dx), max(b[1] + 4f, b[3] + dy)), m.color)
                    else { val z = max(6f, w * s); FormMark.Tick(m.page, m.id, m.kind, floatArrayOf(b[0], b[1], b[0] + z, b[1] + z), m.color) }
                is FormMark.Pic -> { val z = max(12f / w, s); FormMark.Pic(m.page, m.id, m.ink, floatArrayOf(b[0], b[1], b[0] + w * z, b[1] + h * z)) }
            }
        }
        invalidate()
    }

    private fun drop(ok: Boolean): Boolean { val a = picked; val b = ghost; ghost = null; invalidate(); if (!slid || a == null || b == null) return slid; if (ok) { picked = b; host?.onMoved(a, b) }; return true }

    private fun shift(m: FormMark, dx: Float, dy: Float): FormMark = when (m) {
        is FormMark.Text -> FormMark.Text(m.page, m.id, m.x + dx, m.y + dy, m.text, m.size, m.color, m.face)
        is FormMark.Tick -> FormMark.Tick(m.page, m.id, m.kind, floatArrayOf(m.box[0] + dx, m.box[1] + dy, m.box[2] + dx, m.box[3] + dy), m.color)
        is FormMark.Pic -> FormMark.Pic(m.page, m.id, m.ink, floatArrayOf(m.box[0] + dx, m.box[1] + dy, m.box[2] + dx, m.box[3] + dy))
    }

    /** Kotak tempelan di halaman (pt). */
    fun bounds(m: FormMark): FloatArray = when (m) {
        is FormMark.Text -> { val l = m.text.split('\n'); floatArrayOf(m.x, m.y - m.size * m.face.asc, m.x + max(4f, l.maxOf { FormLook.measure(it, m.face, PEN) } * m.size), m.y + m.size * (m.face.desc + FormLook.LEAD * (l.size - 1))) }
        is FormMark.Tick -> m.box
        is FormMark.Pic -> m.box
    }

    private val hold = RectF()
    private fun knob(m: FormMark): RectF { onScreen(m.page, bounds(m), hold); hold.inset(-px(6f), -px(5f)); return hold }

    private fun markUnder(x: Float, y: Float, tight: Boolean = false): FormMark? {
        for (m in st.marks.asReversed()) { onScreen(m.page, bounds(m), tmp); if (near(tmp, x, y) < if (tight) px(2f) else max(px(3f), px(16f) - tmp.height() / 2)) return if (m.id == picked?.id) picked else m }
        return null
    }

    // ------------------------------------------------------------------ fokus

    /** Isian yang sedang diisi. [typing] = nilainya sedang ditampilkan oleh kolom ketik di atas kanvas. */
    var focus: Pair<PdfForm.Field, PdfForm.Spot>? = null; private set
    var typing = false
    /** Ketikan langsung untuk isian berpetak: huruf dan letak kursornya. */
    private var live: String? = null; private var caret = 0
    private val plate = Array(5) { Spring() }; private val glow = Spring(); private var plateOn = false
    private val beam = Spring()

    fun focus(q: Pair<PdfForm.Field, PdfForm.Spot>?, typing: Boolean = false) {
        this.typing = typing; if (q == null || !q.first.comb) live = null
        val was = focus; focus = q
        if (q == null) { glow.to = 0f } else {
            val s = q.second; val g = 1.6f
            val t = floatArrayOf(lefts[s.page] + s.box[0] - g, tops[s.page] + s.box[1] - g, lefts[s.page] + s.box[2] + g, tops[s.page] + s.box[3] + g, 0f)
            val round = q.first.kind == PdfForm.Kind.RADIO && s.mark == 'l'
            if (round) { val z = min(s.w, s.h) / 2 + g; val cx = (t[0] + t[2]) / 2; val cy = (t[1] + t[3]) / 2; t[0] = cx - z; t[1] = cy - z; t[2] = cx + z; t[3] = cy + z; t[4] = z } else t[4] = min(4f, (s.h + 2 * g) * 0.26f)
            // dekat: pelat meluncur dari isian sebelumnya; jauh atau baru: mendarat dari sedikit lebih besar
            val hop = was != null && glow.x > 0.3f && abs(plate[1].x - t[1]) * k < height * 0.9f
            for (i in 0..4) { if (!hop) { plate[i].set(t[i] + (if (i < 2) -5f else 5f)) }; plate[i].to = t[i] }
            if (!hop) glow.x = 0f
            glow.to = 1f
        }
        // yang ditinggalkan tetap digambar langsung sampai pelatnya selesai pergi
        if (was != null && was.first !== q?.first) stir(was.first.id, 600L); hotRev++
        if (!Motion.on()) { for (p in plate) p.set(p.to); glow.set(glow.to) }
        plateOn = true; plateAt = 0L; invalidate(); a11y.invalidateRoot()
    }
    private var plateAt = 0L

    fun live(text: String?, at: Int) { if (text != null && live == null) beam.set(at.toFloat()); live = text; caret = at; beam.to = at.toFloat(); plateOn = true; plateAt = 0L; if (!Motion.on()) beam.set(beam.to); invalidate() }

    // ------------------------------------------------------------------ gerak isian

    private val flash = HashMap<Int, Long>(); private val shakes = HashMap<Int, Long>()
    /** Isian yang baru terisi sendiri (urung, data diri, hitungan) muncul lembut, bergiliran bila banyak. */
    fun pulse(ids: Collection<Int>, step: Long = 0L) {
        if (!Motion.on()) { invalidate(); return }
        val at = SystemClock.uptimeMillis(); var t = at
        val l = if (step == 0L || ids.size < 2) ids else { val a = HashSet(ids); (st.todo().filter { it.id in a } + form.order.filter { it.id in a }).map { it.id }.distinct() }
        for (id in l) { flash[id] = t; stir(id, t - at + 760L); t += step }
        invalidate()
    }
    fun shake(x: PdfForm.Field) { if (Motion.on()) { shakes[x.id] = SystemClock.uptimeMillis(); stir(x.id, 480L) }; invalidate() }

    // ---- lapisan diam

    /**
     * Isian yang sedang diam direkam sekali per halaman; saat digulir, dicubit, atau layar terbang ke isian lain, GPU cukup
     * memutar ulang rekamannya. Yang digambar tiap bingkai hanya isian yang sedang diisi atau bergerak ([hot]).
     */
    private class Still { val node = RenderNode("form"); var stamp = -1; var rev = -1; var skip: List<Int> = emptyList() }
    private val stills = HashMap<Int, Still>()
    private val hot = HashMap<Int, Long>()
    /** [hotRev] naik saat daftar [hot] berganti; [stamp] naik saat semua rekaman harus dibuat ulang. */
    private var hotRev = 0; private var stamp = 0
    private fun stir(id: Int, ms: Long) { val t = SystemClock.uptimeMillis() + ms; val a = hot.put(id, t); if (a == null) hotRev++ else if (a > t) hot[id] = a }
    private fun cool(now: Long) {
        for (id in st.news()) stir(id, 320L)
        if (hot.isEmpty()) return
        val i = hot.entries.iterator(); while (i.hasNext()) if (i.next().value <= now) { i.remove(); hotRev++ }
        if (hot.isNotEmpty()) more = true
    }
    private fun loose(i: Int): List<Int> {
        val f = focus; if (hot.isEmpty() && f == null) return emptyList()
        return form.page(i).filter { it.id in hot || it === f?.first }.map { it.id }
    }

    private fun still(c: Canvas, i: Int, now: Long): List<Int> {
        val a = stills.getOrPut(i) { Still() }
        val skip = if (a.rev == hotRev) a.skip else loose(i)
        if (a.stamp != stamp || skip != a.skip || !a.node.hasDisplayList()) {
            val p = form.pages[i]; val w = ceil(p.w).toInt(); val h = ceil(p.h).toInt()
            a.node.setPosition(0, 0, w, h); val r = a.node.beginRecording(w, h)
            taping = true
            try { val q = form.spots(i); for ((x, s) in q) if (x.id !in skip && shows(x)) back(r, x, s, hint.x, now); for ((x, s) in q) if (x.id !in skip && shows(x)) value(r, x, s, now) } finally { taping = false; a.node.endRecording() }
            a.stamp = stamp; a.skip = skip
        }
        a.rev = hotRev; c.drawRenderNode(a.node)
        if (stills.size > 7) stills.keys.maxByOrNull { abs(it - i) }?.let { stills.remove(it)?.node?.discardDisplayList() }
        return skip
    }
    private fun shows(x: PdfForm.Field) = !x.real || FormSave.drawn(x)
    /** Sedang merekam: pelat fokus tidak ikut terekam. */
    private var taping = false

    /** Sorotan isian menyala (0..1, beranimasi). */
    var glowing = true
        set(v) { if (field != v) { field = v; stamp++; hint.to = if (v) 1f else 0f; hintAt = 0L; if (!Motion.on()) hint.set(hint.to); invalidate() } }
    private val hint = Spring(1f); private var hintAt = 0L
    private var bornAt = 0L
    /** Isian baru dikenali di halaman [i]: sorotannya mengalir dari atas ke bawah. */
    private val waves = HashMap<Int, Long>()
    fun reveal(i: Int) { waves[i] = SystemClock.uptimeMillis(); stills.remove(i)?.node?.discardDisplayList(); invalidate(); a11y.invalidateRoot() }

    private class Mark(val from: Float, val to: Float, val at: Long, val kind: Char)
    private val ticks = HashMap<Int, Mark>()
    private fun tickAt(key: Int, on: Boolean, kind: Char, now: Long): Float {
        val a = ticks[key]; val to = if (on) 1f else 0f
        if (a == null) { ticks[key] = Mark(to, to, 0L, kind); return to }
        val t = if (Motion.on()) ((now - a.at) / 240f).coerceIn(0f, 1f) else 1f; val v = a.from + (a.to - a.from) * t
        if (a.to != to || on && a.kind != kind) { ticks[key] = Mark(if (on && a.kind != kind) 0f else v, to, now, if (on) kind else a.kind); more = true; return if (on && a.kind != kind) 0f else v }
        if (t < 1f) more = true
        return v
    }

    private class Look(val value: String, val text: String, val red: Boolean, val plan: FormLook.Plan?, val rows: FormRows?)
    private val looks = HashMap<Int, Look>()
    private fun key(x: PdfForm.Field, s: PdfForm.Spot) = x.id * 32 + x.spots.indexOf(s).coerceIn(0, 31)
    private fun look(x: PdfForm.Field, s: PdfForm.Spot): Look {
        val v = st[x]; val id = key(x, s); looks[id]?.let { if (it.value == v) return it }
        val l = if (x.kind == PdfForm.Kind.LIST) Look(v, v, false, null, FormRows.of(x, s, v)) else {
            val t = st.shown(x); val text = if (x.secret) "•".repeat(t.text.length) else t.text
            Look(v, text, t.red, FormLook.plan(x, s, text, PEN), null)
        }
        looks[id] = l
        return l
    }
    /** Label isian baru ditemukan: beri tahu pembaca layar. */
    fun renamed() = a11y.invalidateRoot()

    // ------------------------------------------------------------------ gambar

    private val paper = Paint().apply { color = Color.WHITE }
    private val bmp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val dst = RectF(); private val r = RectF(); private val src = Rect()
    private var more = false

    override fun onDraw(c: Canvas) {
        if (k <= 0f) return
        val now = SystemClock.uptimeMillis(); more = false
        if (bornAt == 0L) bornAt = now
        cool(now)
        c.drawColor(C.CANVAS)
        for (i in form.pages.indices) {
            val p = form.pages[i]; val l = ox + lefts[i] * k; val t = oy + tops[i] * k
            dst.set(l, t, l + p.w * k, t + p.h * k)
            if (dst.bottom < 0f || dst.top > height) continue
            // bayangan kertas: dua lapis isi tipis, tanpa blur (murah untuk GPU kelas bawah)
            fill.color = 0x0F000000; c.drawRect(dst.left - d, dst.top, dst.right + d, dst.bottom + 2.5f * d, fill); c.drawRect(dst.left, dst.top, dst.right, dst.bottom + 1.2f * d, fill)
            c.drawRect(dst, paper)
            pages.base(i, baseWidth(i))?.let { b -> c.drawBitmap(b, null, dst, bmp) }
            pages.patch(i)?.let { q ->
                r.set(l + q.area.left * k, t + q.area.top * k, l + q.area.right * k, t + q.area.bottom * k)
                val a = if (Motion.on()) ((now - q.born) / 110f).coerceIn(0f, 1f) else 1f
                bmp.alpha = (a * 255).toInt(); c.drawBitmap(q.bmp, null, r, bmp); bmp.alpha = 255; if (a < 1f) more = true
            }
            c.save(); c.clipRect(dst); c.translate(l, t); c.scale(k, k)
            layer(c, i, now)
            c.restore()
        }
        if (plateOn && !flying && !scroller.isFinished) more = true
        drawPick(c, now)
        if (more) postInvalidateOnAnimation()
    }

    /** Semua yang digambar di atas halaman [i], dalam pt halaman. */
    private fun layer(c: Canvas, i: Int, now: Long) {
        if (hintAt == 0L) hintAt = now else { hint.step(min(0.05f, (now - hintAt) / 1000f), 16f); hintAt = now }
        if (!hint.rest(0.004f)) more = true else hint.x = hint.to
        val h = form.pages[i].h; val since = (now - (waves[i] ?: bornAt)) / 1000f
        val calm = (since > 0.9f || !Motion.on()) && hint.x == hint.to
        if (calm && c.isHardwareAccelerated) {
            val live = still(c, i, now)
            if (live.isEmpty()) drawPlate(c, i, now) else {
                val q = form.spots(i)
                for ((x, s) in q) if (x.id in live && shows(x)) back(c, x, s, hint.x, now)
                drawPlate(c, i, now)
                for ((x, s) in q) if (x.id in live && shows(x)) value(c, x, s, now)
            }
        } else {
            val q = form.spots(i)
            for ((x, s) in q) {
                if (!shows(x)) continue
                // gelombang pembuka: sorotan menyala dari atas ke bawah
                val a = if (!Motion.on()) 1f else ((since - 0.1f - 0.5f * s.box[1] / h) / 0.3f).coerceIn(0f, 1f); if (a < 1f) more = true
                back(c, x, s, a * a * (3 - 2 * a) * hint.x, now)
            }
            drawPlate(c, i, now)
            for ((x, s) in q) if (shows(x)) value(c, x, s, now)
        }
        for (m in st.marks) if (m.page == i) mark(c, if (m.id == picked?.id) ghost ?: m else m)
    }

    private fun wiggle(x: PdfForm.Field, now: Long): Float {
        val at = shakes[x.id] ?: return 0f; val t = (now - at) / 420f
        if (t >= 1f) { shakes.remove(x.id); return 0f }
        more = true; return (Math.sin(t * Math.PI * 6) * (1 - t) * 4 / max(0.6f, k / d)).toFloat()
    }

    private fun back(c: Canvas, x: PdfForm.Field, s: PdfForm.Spot, a: Float, now: Long) {
        r.set(s.box[0], s.box[1], s.box[2], s.box[3]); val dx = wiggle(x, now); if (dx != 0f) r.offset(dx, 0f)
        val round = x.kind == PdfForm.Kind.RADIO && s.mark == 'l'
        // latar & tepi asli dari berkasnya (bagian dokumen, bukan antarmuka); [own] = sudah ada di gambar halamannya
        if (!s.own && s.back != 0) { fill.color = s.back; if (round) c.drawCircle(r.centerX(), r.centerY(), min(r.width(), r.height()) / 2, fill) else c.drawRect(r, fill) }
        if (!s.own && s.edge != 0 && s.edgeW > 0f) {
            pen.color = s.edge; pen.strokeWidth = s.edgeW; val e = s.edgeW / 2
            if (round) c.drawCircle(r.centerX(), r.centerY(), min(r.width(), r.height()) / 2 - e, pen)
            else if (s.edgeStyle == 'U') c.drawLine(r.left, r.bottom - e, r.right, r.bottom - e, pen) else c.drawRect(r.left + e, r.top + e, r.right - e, r.bottom - e, pen)
            if (x.comb && s.turn == 0) for (n in 1 until x.maxLen) { val gx = r.left + r.width() * n / x.maxLen; c.drawLine(gx, r.top, gx, r.bottom, pen) }
        }
        if (a <= 0f) return
        val empty = st.empty(x)
        val base = if (x.auto) 0x16746F66 else if (problem(x) != null) 0x33C0262D else if (!empty) 0x101652F6 else if (x.required) 0x38F5A524 else 0x211652F6
        var alpha = (base ushr 24) * a * (1 - under(s))
        flash[x.id]?.let { at -> val t = (now - at) / 700f; if (t >= 1f) flash.remove(x.id) else { more = true; if (t > 0f) alpha += 70 * (1 - t) * (1 - t) } }
        fill.color = (base and 0xFFFFFF) or (alpha.toInt().coerceIn(0, 255) shl 24)
        if (round) c.drawCircle(r.centerX(), r.centerY(), min(r.width(), r.height()) / 2 + 1f, fill)
        else { val q = if (x.kind == PdfForm.Kind.CHECK) 1f else 0.6f; r.inset(-q, -q); val rad = min(3f, r.height() * 0.24f); c.drawRoundRect(r, rad, rad, fill) }
        if (x.kind == PdfForm.Kind.COMBO && s.turn == 0 && s.h > 7f) {
            // panah kecil: isian ini dipilih, bukan diketik
            val z = min(3.2f, s.h * 0.2f); val gx = s.box[2] - z * 2.6f + dx; val gy = (s.box[1] + s.box[3]) / 2
            fill.color = 0x1652F6 or ((150 * a).toInt() shl 24); path.reset(); path.moveTo(gx - z, gy - z * 0.55f); path.lineTo(gx + z, gy - z * 0.55f); path.lineTo(gx, gy + z * 0.65f); path.close(); c.drawPath(path, fill)
        }
        if (x.kind == PdfForm.Kind.SIGN && empty) sayHere(c, s, a)
    }
    private val path = Path()

    /** 0..1: seberapa jauh pelat fokus sudah menutupi isian [s]; warnanya sendiri menyurut supaya kedua warna tidak bercampur keruh. */
    private fun under(s: PdfForm.Spot): Float {
        if (taping || !plateOn || glow.x <= 0f) return 0f
        val l = lefts[s.page] + s.box[0]; val t = tops[s.page] + s.box[1]
        val w = min(plate[2].x, l + s.w) - max(plate[0].x, l); val h = min(plate[3].x, t + s.h) - max(plate[1].x, t)
        return if (w <= 0f || h <= 0f || s.w <= 0f || s.h <= 0f) 0f else (w * h / (s.w * s.h) * glow.x).coerceIn(0f, 1f)
    }

    /** "Tanda tangani di sini" di kotak tanda tangan yang masih kosong (tidak ikut tersimpan). */
    private fun sayHere(c: Canvas, s: PdfForm.Spot, a: Float) {
        val t = if (form.local) "Tanda tangani di sini" else "Sign here"; val f = FormFont.get(0, bold = true)
        val size = min(s.across / (FormLook.measure(t, f, null) * 1.25f), min(11f, s.down * 0.3f)); if (size < 4f) return
        ink.typeface = face(context, f); ink.textSize = size; ink.color = 0x1652F6 or ((215 * a).toInt() shl 24)
        turned(c, s) { c.drawText(t, (s.across - FormLook.measure(t, f, null) * size) / 2, (s.down + size * f.cap) / 2, ink) }
    }

    fun problem(x: PdfForm.Field): String? { val v = st[x]; if (v.isEmpty() || x.format == null && x.range == null) return null; return FormScript.accept(FormScript.edit(v, x.format), x.format, x.range, form.local).error }

    private fun drawPlate(c: Canvas, i: Int, now: Long) {
        val q = focus; if (!plateOn || q == null && glow.x < 0.01f) return
        if (plateAt == 0L) plateAt = now
        val dt = min(0.05f, (now - plateAt) / 1000f); if (dt > 0f) { for (p in plate) p.step(dt, 22f); glow.step(dt, 18f); beam.step(dt, 30f); plateAt = now }
        if (glow.rest(0.01f) && plate.all { it.rest(0.05f) } && beam.rest(0.01f)) { for (p in plate) p.x = p.to; glow.x = glow.to; beam.x = beam.to; if (q == null) plateOn = false } else more = true
        c.save(); c.translate(-lefts[i], -tops[i])
        r.set(plate[0].x, plate[1].x, plate[2].x, plate[3].x); val a = glow.x.coerceIn(0f, 1f)
        val rad = plate[4].x.coerceIn(0f, r.height() / 2)
        fill.color = 0x1652F6 or ((0x2E * a).toInt() shl 24); c.drawRoundRect(r, rad, rad, fill)
        // garis lurus di dasar isian: penanda fokus yang tidak hanya mengandalkan warna
        val tick = q?.first?.kind == PdfForm.Kind.CHECK || q?.first?.kind == PdfForm.Kind.RADIO
        if (!tick) { fill.color = 0x1652F6 or ((255 * a).toInt() shl 24); val w = 1.9f * d / k; c.drawRect(r.left + rad * 0.6f, r.bottom - w, r.right - rad * 0.6f, r.bottom, fill) }
        val t = live
        if (t != null && q != null && q.first.comb && q.second.turn == 0) {
            val cw = (q.second.box[2] - q.second.box[0]) / q.first.maxLen; val at = beam.x.coerceIn(0f, q.first.maxLen - 1f)
            val x0 = lefts[q.second.page] + q.second.box[0] + at * cw; val y0 = tops[q.second.page] + q.second.box[1]; val g = cw * 0.06f
            fill.color = 0x1652F6 or ((0x40 * a).toInt() shl 24); r.set(x0 + g, y0 + g, x0 + cw - g, y0 + q.second.h - g); val z = min(2.6f, cw * 0.2f); c.drawRoundRect(r, z, z, fill)
        }
        c.restore()
    }

    private inline fun turned(c: Canvas, s: PdfForm.Spot, draw: () -> Unit) {
        c.save()
        when (s.turn) { 90 -> { c.translate(s.box[0], s.box[3]); c.rotate(-90f) }; 180 -> { c.translate(s.box[2], s.box[3]); c.rotate(180f) }; 270 -> { c.translate(s.box[2], s.box[1]); c.rotate(90f) }; else -> c.translate(s.box[0], s.box[1]) }
        draw(); c.restore()
    }

    private fun value(c: Canvas, x: PdfForm.Field, s: PdfForm.Spot, now: Long) {
        val here = focus?.let { it.first === x && it.second === s } == true
        val dx = wiggle(x, now)
        if (x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO) {
            val v = st[x]; val on = if (x.real) v.isNotEmpty() && v == s.on else v.isNotEmpty()
            val kind = if (x.real) s.stamp?.kind ?: s.mark else v.firstOrNull() ?: '4'
            val p = tickAt(key(x, s), on, kind, now); if (p <= 0f) return
            val g = s.stamp
            if (g != null) {
                // berkasnya punya gambar tanda sendiri: bentuk, letak, dan warnanya disamakan
                val a = FormLook.span(g.kind); val side = s.turn % 180 != 0; val bw = g.box[2] - g.box[0]; val bh = g.box[3] - g.box[1]
                val w = (if (side) bh else bw) / (a[2] - a[0]); val h = (if (side) bw else bh) / (a[3] - a[1])
                c.save(); c.translate((g.box[0] + g.box[2]) / 2 + dx, (g.box[1] + g.box[3]) / 2); if (s.turn != 0) c.rotate(-s.turn.toFloat())
                tick(c, g.kind, -(a[0] + a[2]) / 2 * w, -(a[1] + a[3]) / 2 * h, w, h, g.color, p); c.restore(); return
            }
            val z = min(s.w, s.h) * (if (x.real) 1f else 1.06f) - 2 * s.edgeW * (if (x.real) 1f else 0f)
            c.save(); c.translate((s.box[0] + s.box[2]) / 2 + dx, (s.box[1] + s.box[3]) / 2); if (s.turn != 0) c.rotate(-s.turn.toFloat())
            tick(c, ticks[key(x, s)]?.kind ?: kind, -z / 2, -z / 2, z, z, x.ink.color, p); c.restore()
            return
        }
        if (x.kind == PdfForm.Kind.SIGN) { st.inks[st[x]]?.let { sign(c, st[x], it, s.box, flashIn(x, now), s.turn) }; return }
        if (here && typing && !x.comb) return
        val t = if (here && live != null) live!! else null
        val l = if (t != null) null else look(x, s)
        if (t == null && l!!.text.isEmpty() && l.rows == null) return
        val a = flashIn(x, now)
        turned(c, s) {
            c.clipRect(0f, 0f, s.across, s.down + if (x.real) 0f else s.down * 0.2f)
            ink.typeface = face(context, x.ink.face); ink.color = if (l?.red == true) 0xFFD00000.toInt() else x.ink.color; ink.alpha = (255 * a).toInt()
            if (l?.rows != null) {
                val w = l.rows; ink.textSize = w.size
                for (n in w.first until min(x.opts.size, w.first + w.shown + 1)) {
                    val top = w.pad + (n - w.first) * w.row
                    if (x.opts[n].value in w.picks) { fill.color = 0xFF99C1DA.toInt(); c.drawRect(w.pad / 2, top, s.across - w.pad / 2, top + w.row, fill) }
                    c.drawText(x.opts[n].label, w.pad, top + w.row * 0.76f, ink)
                }
            } else {
                val p = if (t != null) FormLook.plan(x, s, t, PEN) else l!!.plan!!
                ink.textSize = p.size; val rise = (1 - a) * p.size * 0.35f
                for (q in p.lines) c.drawText(q.text, q.x + dx, q.base + rise, ink)
            }
        }
        ink.alpha = 255
    }

    /** 0..1: isian yang baru terisi sendiri muncul dari bawah garisnya. */
    private fun flashIn(x: PdfForm.Field, now: Long): Float { val at = flash[x.id] ?: return 1f; val t = ((now - at) / 260f).coerceIn(0f, 1f); more = true; return 1 - (1 - t) * (1 - t) }

    private val seg = Path(); private val meter = PathMeasure()
    private fun tick(c: Canvas, kind: Char, x: Float, y: Float, w: Float, h: Float, color: Int, p: Float) {
        if (kind == '-') { fill.color = color; val t = max(0.8f, min(1.6f, h * 0.5f)); c.drawRect(x, y + h / 2 - t / 2, x + w * p, y + h / 2 + t / 2, fill); return }
        if (kind == 'o') { pen.color = color; pen.strokeWidth = 1.2f; r.set(x, y, x + w, y + h); c.drawArc(r, -90f, 360f * p, false, pen); return }
        val a = FormLook.art(kind)
        c.save(); c.translate(x, y); c.scale(w, h)
        if (a.width > 0f) {
            // goresannya "ditulis": garis demi garis, bukan sekadar muncul
            pen.color = color; pen.strokeWidth = a.width
            val n = a.lines.size
            for ((i, l) in a.lines.withIndex()) {
                val t = ((p * (1 + (n - 1) * 0.5f)) - i * 0.5f).coerceIn(0f, 1f); if (t <= 0f) continue
                line(l); if (t >= 1f) c.drawPath(path, pen) else { meter.setPath(path, false); seg.reset(); meter.getSegment(0f, meter.length * (1 - (1 - t) * (1 - t)), seg, true); c.drawPath(seg, pen) }
            }
        } else {
            val z = if (p >= 1f) 1f else if (Motion.on()) 0.4f + 0.6f * Motion.SPRING.getInterpolation(p) else 1f
            fill.color = (color and 0xFFFFFF) or ((255 * min(1f, p * 2.5f)).toInt() shl 24); c.scale(z, z, 0.5f, 0.5f)
            for (l in a.lines) { line(l); path.close(); c.drawPath(path, fill) }
        }
        c.restore()
    }
    private fun line(l: FloatArray) { path.reset(); path.moveTo(l[0], l[1]); var i = 2; while (i + 1 < l.size) { path.lineTo(l[i], l[i + 1]); i += 2 } }

    private val inkArt = HashMap<String, Any>()
    private fun sign(c: Canvas, id: String, g: FormInk, b: FloatArray, a: Float, turn: Int = 0) {
        val side = turn % 180 != 0; val bw = b[2] - b[0]; val bh = b[3] - b[1]
        val z = min((if (side) bh else bw) / g.w, (if (side) bw else bh) / g.h)
        c.save(); c.translate((b[0] + b[2]) / 2, (b[1] + b[3]) / 2); if (turn != 0) c.rotate(-turn.toFloat()); c.scale(z, z); c.translate(-g.w / 2, -g.h / 2)
        val art = inkArt.getOrPut(id) { if (g.rgb != null) picture(g) else g.strokes.map { s -> Path().also { smooth(it, s.pts) } } }
        if (art is Bitmap) { bmp.alpha = (255 * a).toInt(); r.set(0f, 0f, g.w, g.h); c.drawBitmap(art, null, r, bmp); bmp.alpha = 255 }
        else for ((i, s) in g.strokes.withIndex()) { @Suppress("UNCHECKED_CAST") val p = (art as List<Path>)[i]; pen.color = s.color; pen.alpha = (255 * a).toInt(); pen.strokeWidth = s.width; c.drawPath(p, pen); pen.alpha = 255 }
        c.restore()
    }

    private fun mark(c: Canvas, m: FormMark) {
        when (m) {
            is FormMark.Text -> if (m.id != hidden) { ink.typeface = face(context, m.face); ink.textSize = m.size; ink.color = m.color; m.text.split('\n').forEachIndexed { i, l -> c.drawText(l, m.x, m.y + i * m.size * FormLook.LEAD, ink) } }
            is FormMark.Tick -> tick(c, m.kind, m.box[0], m.box[1], m.box[2] - m.box[0], m.box[3] - m.box[1], m.color, tickAt(-1000 - m.id, true, m.kind, SystemClock.uptimeMillis()))
            is FormMark.Pic -> st.inks[m.ink]?.let { sign(c, m.ink, it, m.box, 1f) }
        }
    }
    /** Tempelan baru: tandanya digambar goresan demi goresan. */
    fun born(m: FormMark) { if (m is FormMark.Tick) ticks[-1000 - m.id] = Mark(0f, 1f, SystemClock.uptimeMillis(), m.kind); invalidate() }
    /** Tempelan teks yang sedang diketik ulang tidak digambar dobel. */
    var hidden = -1
        set(v) { field = v; invalidate() }

    /** Tempelan terpilih: wadah biru lembut dan satu pegangan ukuran. */
    private fun drawPick(c: Canvas, now: Long) {
        val m = ghost ?: picked ?: return; if (m.id == hidden) return
        val a = if (Motion.on()) ((now - pickAt) / 160f).coerceIn(0f, 1f) else 1f; if (a < 1f) more = true
        val w = knob(m); val g = (1 - a) * px(5f)
        fill.color = 0x1652F6 or ((0x24 * a).toInt() shl 24); r.set(w.left - g, w.top - g, w.right + g, w.bottom + g); val rad = min(px(8f), r.height() * 0.3f)
        c.drawRoundRect(r, rad, rad, fill)
        val z = Motion.SPRING.getInterpolation(a)
        fill.color = 0x30000000; c.drawCircle(w.right, w.bottom + px(1f), px(10f) * z, fill); fill.color = Color.WHITE; c.drawCircle(w.right, w.bottom, px(9.5f) * z, fill)
        fill.color = 0xFF1652F6.toInt(); c.drawCircle(w.right, w.bottom, px(5f) * z, fill)
    }

    // ------------------------------------------------------------------ pembaca layar

    private fun nodes(): List<Any> {
        val a = max(0, seen.first); val b = min(form.pages.size - 1, max(0, seen.second))
        return (a..b).flatMap { i -> form.spots(i).filter { it.first.fillable || it.first.auto || it.first.action.isNotEmpty() } + st.marks.filter { it.page == i } }
    }
    @Suppress("UNCHECKED_CAST") private fun pair(n: Any) = n as Pair<PdfForm.Field, PdfForm.Spot>
    private fun boxOf(n: Any, out: RectF): RectF = if (n is FormMark) onScreen(n.page, bounds(n), out) else pair(n).second.let { onScreen(it.page, it.box, out) }

    private val a11y = object : ExploreByTouchHelper(this) {
        private var list: List<Any> = emptyList()
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            list = nodes()
            markUnder(x, y)?.let { m -> list.indexOfFirst { it is FormMark && it.id == m.id }.let { if (it >= 0) return it } }
            val q = spotUnder(x, y) ?: return INVALID_ID
            return list.indexOfFirst { it is Pair<*, *> && it.first === q.first && it.second === q.second }.let { if (it < 0) INVALID_ID else it }
        }
        override fun getVisibleVirtualViews(ids: MutableList<Int>) { list = nodes(); for (i in list.indices) { boxOf(list[i], tmp); if (tmp.bottom > insetTop && tmp.top < height - insetBottom) ids.add(i) } }
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val n = list.getOrNull(id); val b = Rect(0, 0, 1, 1)
            if (n == null) { node.contentDescription = ""; @Suppress("DEPRECATION") node.setBoundsInParent(b); return }
            boxOf(n, tmp).roundOut(b); if (!b.intersect(0, 0, width, height)) b.set(0, 0, 1, 1)
            @Suppress("DEPRECATION") node.setBoundsInParent(b)
            node.isClickable = true
            fun act(s: String) = node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, s))
            if (n is FormMark) {
                node.contentDescription = when (n) { is FormMark.Text -> "Teks tempelan: ${n.text}"; is FormMark.Tick -> when (n.kind) { '4' -> "Tempelan centang"; '8' -> "Tempelan silang"; else -> "Tempelan tanda" }; is FormMark.Pic -> "Tempelan tanda tangan" }
                node.isSelected = n.id == picked?.id; act("Pilih"); return
            }
            val (x, s) = pair(n)
            node.contentDescription = describe(x, s)
            when (x.kind) {
                PdfForm.Kind.CHECK -> { node.className = "android.widget.CheckBox"; node.isCheckable = true; node.isChecked = st[x].isNotEmpty(); act(if (st[x].isEmpty()) "Centang" else "Hapus centang") }
                PdfForm.Kind.RADIO -> { node.className = "android.widget.RadioButton"; node.isCheckable = true; node.isChecked = st[x] == s.on; act("Pilih") }
                PdfForm.Kind.COMBO, PdfForm.Kind.LIST -> { node.className = "android.widget.Spinner"; act("Buka pilihan") }
                PdfForm.Kind.TEXT -> { node.className = "android.widget.EditText"; act("Isi") }
                else -> { node.className = "android.widget.Button"; act(if (x.kind == PdfForm.Kind.SIGN) "Buat tanda tangan" else "Tekan") }
            }
            node.isEnabled = x.fillable || x.action.isNotEmpty()
        }
        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            val n = list.getOrNull(id) ?: return false
            if (n is FormMark) { if (picked?.id == n.id && n is FormMark.Text) host?.onRetype(n) else pick(n) } else { val (x, s) = pair(n); host?.onField(x, s, -1) }
            invalidateVirtualView(id); return true
        }
    }
    init { ViewCompat.setAccessibilityDelegate(this, a11y); isFocusable = true }
    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = a11y.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    override fun onFocusChanged(on: Boolean, dir: Int, prev: Rect?) { super.onFocusChanged(on, dir, prev); a11y.onFocusChanged(on, dir, prev) }

    /** Dibacakan: label, wajib atau tidak, isinya, dan masalahnya bila ada. */
    fun describe(x: PdfForm.Field, s: PdfForm.Spot): String {
        val name = x.label.ifEmpty { "Isian ${x.id + 1}" }; val option = if (x.kind == PdfForm.Kind.RADIO) ", " + s.option.ifEmpty { s.on } else ""
        val v = when { x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO -> ""; x.kind == PdfForm.Kind.SIGN -> if (st.empty(x)) ", belum ditandatangani" else ", sudah ditandatangani"; x.secret -> if (st.empty(x)) ", kosong" else ", terisi"; else -> ", " + st.shown(x).text.ifBlank { "kosong" } }
        return name + option + (if (x.required) ", wajib" else "") + v + (if (x.auto) ", dihitung otomatis" else "") + (problem(x)?.let { ". $it" } ?: "")
    }

    fun released() { for (a in stills.values) a.node.discardDisplayList(); stills.clear(); removeCallbacks(sharp); scroller.forceFinished(true); flying = false }

    companion object {
        private const val GAP = 12f
        private const val MARGIN = 10f

        private val NAMES = arrayOf("Arial", "Times New Roman", "Courier New")
        /** Huruf layar yang lebarnya sama dengan huruf baku PDF [f]. */
        fun face(ctx: Context, f: FormFont): Typeface = SheetGridView.face(ctx, NAMES[f.family], f.bold, f.italic)

        /** Pengukur huruf di luar WinAnsi; diisi sekali karena butuh Context untuk membaca huruf bawaan. */
        @Volatile var PEN: FormPen? = null

        /** Goresan halus lewat titik tengah tiap ruas (sama dengan yang ditulis [FormSave]). */
        fun smooth(p: Path, v: FloatArray) {
            if (v.size < 2) return
            p.moveTo(v[0], v[1]); val n = v.size / 2
            if (n == 1) { p.lineTo(v[0] + 0.01f, v[1]); return }
            for (i in 1 until n) { val last = i == n - 1; val ex = if (last) v[2 * i] else (v[2 * i] + v[2 * i + 2]) / 2; val ey = if (last) v[2 * i + 1] else (v[2 * i + 1] + v[2 * i + 3]) / 2; p.quadTo(v[2 * i], v[2 * i + 1], ex, ey) }
        }

        fun picture(g: FormInk): Bitmap {
            val px = IntArray(g.pw * g.ph) { i -> (g.alpha!![i].toInt() and 255 shl 24) or (g.rgb!![3 * i].toInt() and 255 shl 16) or (g.rgb[3 * i + 1].toInt() and 255 shl 8) or (g.rgb[3 * i + 2].toInt() and 255) }
            return Bitmap.createBitmap(px, g.pw, g.ph, Bitmap.Config.ARGB_8888)
        }
    }
}

/** Huruf di luar WinAnsi (Arab, Jawa, Mandarin, emoji satu warna, …) diukur & diubah jadi garis luar dengan huruf HP. */
class AndroidPen(private val ctx: Context) : FormPen {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { textSize = 200f }
    override fun width(s: String, face: FormFont): Float = synchronized(p) { p.typeface = FormView.face(ctx, face); p.measureText(s) / 200f }
    override fun outline(s: String, face: FormFont): List<FloatArray> = synchronized(p) {
        p.typeface = FormView.face(ctx, face)
        val path = Path(); p.getTextPath(s, 0, s.length, 0f, 0f, path)
        val out = ArrayList<FloatArray>(); val m = PathMeasure(path, true)
        // tiap kontur diperkirakan sampai 0,0015 em: tak terlihat bedanya, dan ukurannya tetap kecil
        do {
            if (m.length <= 0f) continue
            val one = Path(); m.getSegment(0f, m.length, one, true); one.close()
            val a = one.approximate(0.3f); val v = FloatArray(a.size / 3 * 2)
            for (i in 0 until a.size / 3) { v[2 * i] = a[3 * i + 1] / 200f; v[2 * i + 1] = -a[3 * i + 2] / 200f }
            if (v.size >= 6) out.add(v)
        } while (m.nextContour())
        out
    }
}
