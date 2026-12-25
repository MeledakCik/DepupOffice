package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Grafik Excel di layar besar: tumbuh saat tampil; ketuk atau geser jari di atasnya untuk membaca nilai tiap titik.
 * Ukuran hurufnya mengikuti layar (bukan diperkecil seperti di kisi), jadi tetap terbaca di HP kecil.
 */
@SuppressLint("ViewConstructor")
internal class ChartView(ctx: Context, private val spec: ChartSpec, private val data: ChartData, private val ratio: Double, private val say: (String?) -> Unit) : View(ctx) {
    private val paint = ScenePaint(ctx); private val dens = resources.displayMetrics.density
    private var scene: Scene? = null; private var born = 0L; private var focus: Scene.Spot? = null; private var sw = 0; private var sh = 0

    init { contentDescription = describe(); isClickable = true }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val dp = w / dens
        val h = (dp / ratio).coerceIn(240.0, max(260.0, resources.displayMetrics.heightPixels / dens * 0.5))
        setMeasuredDimension(w, (h * dens).toInt())
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); if (born == 0L) born = if (Motion.on()) now else -1L
        val g = if (born < 0) 1.0 else ((now - born - 140L).coerceAtLeast(0L).toDouble() / SheetArt.GROW).coerceAtMost(1.0)
        if (scene == null || g < 1 || sw != width || sh != height) { scene = ChartScene.build(spec, data, (width / dens).toDouble(), (height / dens).toDouble(), paint, g, focus = focus); sw = width; sh = height }
        c.save(); c.scale(dens, dens); paint.draw(c, scene!!) { null }; c.restore()
        if (g < 1) { scene = null; postInvalidateOnAnimation() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true); aim(e.x / dens, e.y / dens) }
            MotionEvent.ACTION_UP -> performClick()
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    private fun aim(x: Float, y: Float) {
        val s = scene ?: return; val hit = s.spots.minByOrNull { it.far(x.toDouble(), y.toDouble()) }?.takeIf { it.far(x.toDouble(), y.toDouble()) < 90 }
        if (hit?.series == focus?.series && hit?.point == focus?.point) return
        focus = hit; scene = null; invalidate(); say(hit?.let { read(it.series, it.point) })
        if (hit != null) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun num(si: Int, v: Double) = data.fmt.getOrNull(si)?.show?.invoke(v) ?: NumFmt.general(v)
    private fun read(si: Int, i: Int): String {
        val v = data.v[si].getOrElse(i) { Double.NaN }; val x = data.x.getOrNull(si)?.getOrNull(i)
        val cat = if (x != null && !x.isNaN()) NumFmt.general(x) else data.cats.getOrElse(i) { "" }
        val name = if (data.names.size > 1 || cat.isEmpty()) data.names[si] else ""
        return listOf(cat.replace('\n', ' '), name).filter { it.isNotBlank() }.joinToString(" · ") + ": " + if (v.isNaN()) "kosong" else num(si, v)
    }
    /** Untuk pembaca layar: isi grafiknya dibacakan, bukan hanya "gambar". */
    private fun describe(): String {
        val sb = StringBuilder(spec.kindName); data.title?.let { sb.append(": ").append(it) }; sb.append(". ")
        for (i in 0 until min(12, data.points)) { sb.append(data.cats.getOrElse(i) { "${i + 1}" }).append(": ").append(data.names.indices.take(3).mapNotNull { k -> data.v[k].getOrNull(i)?.takeUnless { it.isNaN() }?.let { (if (data.names.size > 1) data.names[k] + " " else "") + num(k, it) } }.joinToString(", ")).append(". ") }
        if (data.points > 12) sb.append("Dan ${data.points - 12} kategori lainnya.")
        return sb.toString()
    }
}
