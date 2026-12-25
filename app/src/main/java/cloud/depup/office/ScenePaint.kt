package cloud.depup.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Menggambar [Scene] ke Canvas dan mengukur tulisannya dengan font yang sama seperti kisi. Garis luar, gradasi, dan pola
 * putus-putus disiapkan sekali per bentuk; kotak & garis lurus digambar langsung (paling murah untuk GPU).
 * Satu objek = satu thread.
 */
internal class ScenePaint(private val ctx: Context) : TextMeter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rf = RectF(); private val cut = Rect(); private val mx = Matrix()
    private val seen = HashMap<String, Double>()
    /** Kepekatan gambar berikutnya (memudar masuk saat baru selesai dimuat); diatur pemberi bitmapnya. */
    var veil = 1f

    override fun width(s: String, size: Double, bold: Boolean, italic: Boolean, font: String): Double {
        // selama animasi label yang sama diukur di tiap frame
        val k = (if (bold) "b" else "r") + (if (italic) "i" else "n") + font + "\u0000" + s
        val w = seen[k] ?: run { if (seen.size > 3000) seen.clear(); ink.typeface = SheetGridView.face(ctx, font, bold, italic); ink.textSize = 100f; ink.measureText(s).toDouble().also { seen[k] = it } }
        return w * size / 100.0
    }

    private class Ready(val path: Path?, val box: RectF?, val seg: FloatArray?, val shade: Shader?, val dash: DashPathEffect?)

    private fun path(o: Outline): Path {
        val p = Path()
        o.each({ x, y -> p.moveTo(x.toFloat(), y.toFloat()) }, { x, y -> p.lineTo(x.toFloat(), y.toFloat()) }, { a, b, c, d, x, y -> p.cubicTo(a.toFloat(), b.toFloat(), c.toFloat(), d.toFloat(), x.toFloat(), y.toFloat()) }, { p.close() })
        return p
    }

    private fun ready(o: Scene.Area): Ready {
        val q = o.path; val n = q.count()
        val dash = o.line?.dash?.let { d -> val k = max(1.0, o.line.width); DashPathEffect(FloatArray(d.size) { (d[it] * k).toFloat() }, 0f) }
        if (n == 2 && dash == null) return Ready(null, null, floatArrayOf(q.at(0).toFloat(), q.at(1).toFloat(), q.at(2).toFloat(), q.at(3).toFloat()), null, null)
        val square = n == 5 && q.code(4) == Outline.CLOSE && (1..3).all { q.code(it) == Outline.LINE } && q.at(1) == q.at(3) && q.at(2) == q.at(4) && q.at(5) == q.at(7) && q.at(0) == q.at(6)
        val p = if (square && dash == null) null else path(q)
        val box = if (square) RectF(q.at(0).toFloat(), q.at(1).toFloat(), q.at(2).toFloat(), q.at(5).toFloat()) else RectF().also { b -> @Suppress("DEPRECATION") p!!.computeBounds(b, true) }
        return Ready(p, box, null, o.fill?.colors?.let { shade(o.fill, box) }, dash)
    }

    private fun shade(f: Ink, b: RectF): Shader {
        if (f.radial) return RadialGradient(b.centerX(), b.centerY(), max(1f, max(b.width(), b.height()) / 2), f.colors!!, f.at, Shader.TileMode.CLAMP)
        val a = f.angle * PI / 180; val dx = cos(a); val dy = sin(a); val k = (abs(dx) + abs(dy)) / 2
        val x = (dx * k * b.width()).toFloat(); val y = (dy * k * b.height()).toFloat()
        return LinearGradient(b.centerX() - x, b.centerY() - y, b.centerX() + x, b.centerY() + y, f.colors!!, f.at, Shader.TileMode.CLAMP)
    }

    /** Gambar pada satuan [Scene] (kanvas sudah digeser & diskalakan). [bitmap] null = gambarnya belum siap. */
    fun draw(c: Canvas, sc: Scene, bitmap: (Scene.Picture) -> Bitmap?) {
        var depth = 0
        for (o in sc.ops) when (o) {
            is Scene.Area -> area(c, o)
            is Scene.Text -> {
                ink.typeface = SheetGridView.face(ctx, o.font, o.bold, o.italic); ink.textSize = o.size.toFloat(); ink.color = o.argb
                ink.isUnderlineText = o.underline; ink.isStrikeThruText = o.strike
                ink.textAlign = if (o.align == 1) Paint.Align.CENTER else if (o.align == 2) Paint.Align.RIGHT else Paint.Align.LEFT
                val x = o.x.toFloat(); val y = o.y.toFloat()
                if (o.turn == 0.0) c.drawText(o.s, x, y, ink) else { c.save(); c.rotate(o.turn.toFloat(), x, y); c.drawText(o.s, x, y, ink); c.restore() }
            }
            is Scene.Clip -> { c.save(); depth++; c.clipRect(o.l.toFloat(), o.t.toFloat(), o.r.toFloat(), o.b.toFloat()) }
            is Scene.Turn -> { c.save(); depth++; val x = o.cx.toFloat(); val y = o.cy.toFloat(); c.translate(x, y); c.rotate(o.deg.toFloat()); c.scale(if (o.flipX) -1f else 1f, if (o.flipY) -1f else 1f); c.translate(-x, -y) }
            is Scene.Picture -> { veil = 1f; val b = bitmap(o); if (veil < 1f) picture(c, o, null); picture(c, o, b); veil = 1f }
            Scene.Pop -> if (depth > 0) { depth--; c.restore() }
        }
        while (depth-- > 0) c.restore()
    }

    private fun area(c: Canvas, o: Scene.Area) {
        val k = o.cache as? Ready ?: ready(o).also { o.cache = it }
        o.fill?.let { f ->
            fill.shader = k.shade; fill.color = if (k.shade != null) 0xFF000000.toInt() else f.argb
            // tepi batang & bidang tegak lurus tidak perlu dihaluskan: rapat tanpa garis tipis di antaranya
            if (k.path == null && k.box != null) c.drawRect(k.box, fill) else k.path?.let { c.drawPath(it, fill) }
        }
        o.line?.let { p ->
            line.color = p.argb; line.strokeWidth = p.width.toFloat(); line.pathEffect = k.dash
            line.strokeCap = if (p.round) Paint.Cap.ROUND else Paint.Cap.BUTT; line.strokeJoin = if (p.round) Paint.Join.ROUND else Paint.Join.MITER
            val s = k.seg
            if (s != null) c.drawLine(s[0], s[1], s[2], s[3], line) else if (k.path == null && k.box != null) c.drawRect(k.box, line) else k.path?.let { c.drawPath(it, line) }
        }
    }

    private fun picture(c: Canvas, o: Scene.Picture, b: Bitmap?) {
        rf.set(o.l.toFloat(), o.t.toFloat(), o.r.toFloat(), o.b.toFloat())
        val m = o.mask?.let { q -> o.cache as? Path ?: path(q).also { o.cache = it } }
        if (b == null || b.isRecycled) { fill.shader = null; fill.color = WAIT; if (m != null) c.drawPath(m, fill) else c.drawRect(rf, fill); return }
        val k = o.cut; val l = (k?.get(0) ?: 0.0) * b.width; val t = (k?.get(1) ?: 0.0) * b.height; val r = b.width - (k?.get(2) ?: 0.0) * b.width; val bt = b.height - (k?.get(3) ?: 0.0) * b.height
        pic.alpha = (o.alpha * veil * 255).toInt().coerceIn(0, 255)
        // potongan negatif = ruang kosong di sekeliling gambar; penutup berbentuk = isian bergambar (tepinya halus)
        if (m == null && l >= 0 && t >= 0 && r <= b.width && bt <= b.height) { cut.set(l.toInt(), t.toInt(), max(l.toInt() + 1, r.toInt()), max(t.toInt() + 1, bt.toInt())); pic.shader = null; c.drawBitmap(b, cut, rf, pic); return }
        val w = max(1.0, r - l); val h = max(1.0, bt - t)
        mx.reset(); mx.postTranslate(-l.toFloat(), -t.toFloat()); mx.postScale((rf.width() / w).toFloat(), (rf.height() / h).toFloat()); mx.postTranslate(rf.left, rf.top)
        if (m == null) { c.save(); c.clipRect(rf); pic.shader = null; c.drawBitmap(b, mx, pic); c.restore(); return }
        pic.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(mx) }
        c.drawPath(m, pic); pic.shader = null
    }

    private companion object { const val WAIT = 0x14000000 }
}
