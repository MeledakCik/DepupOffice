package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/*
 * Tampilan kop & kaki halaman di editor Word (pengaturannya di DocKopUi.kt). Isi kop memakai kolom teks yang sama dengan
 * isi dokumen; di sini hanya yang khas kop: nomor halaman, tab rata tengah/kanan, garis kop, dan gambar mengambang.
 */

/** Isi otomatis (nomor halaman, tanggal, …): huruf penggantinya digambar sebagai hasilnya di halaman yang sedang ditampilkan. */
class FieldSpan(val field: DocField, private val host: ParaEdit) : ReplacementSpan() {
    private fun label() = field.label(host.stage?.page ?: PageCtx(1))
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return if (field.kind == DocField.Kind.GAP) host.stopWidth(start) else ceil(paint.measureText(label())).toInt()
    }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        if (field.kind == DocField.Kind.GAP) { host.drawLeader(canvas, start, field.gapLeader, x, y.toFloat(), paint); return }
        val l = label()
        // selagi disunting: latar tipis menandai bahwa ini satu isi yang berubah sendiri, bukan teks biasa
        if (host.isAttachedToWindow) {
            val c = paint.color; val w = paint.measureText(l); val p = host.ptPx
            paint.color = C.ACCENT; paint.alpha = 34
            canvas.drawContinuousRect(x - p, y + paint.ascent(), x + w + p, y + paint.descent(), 2.5f * p, paint)
            paint.color = c
        }
        canvas.drawText(l, x, y + ((paint as? TextPaint)?.baselineShift ?: 0).toFloat(), paint)
    }
}

/** Tab di kop: teks sesudahnya rata kiri, tengah, atau kanan pada perhentiannya, dengan titik-titik pengisi bila ada. */
class StopSpan(private val host: ParaEdit) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return host.stopWidth(start)
    }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) = host.drawLeader(canvas, start, -1, x, y.toFloat(), paint)
}

/** Garis gaya Word (tunggal, ganda, tebal-tipis, putus-putus): tebalnya dan gambarnya. */
internal object WordLine {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun pair(e: ParaLine) = e.style.startsWith("thinThick") || e.style.startsWith("thickThin")
    private fun one(e: ParaLine, pt: Float) = max(1f, pt * e.sz / 8f)
    private fun thin(pt: Float) = max(1f, pt * 0.75f)
    private fun ink(e: ParaLine) { paint.color = e.color?.let { it or 0xFF000000.toInt() } ?: Color.BLACK }

    fun thick(e: ParaLine?, pt: Float): Float = if (e == null) 0f else one(e, pt).let { if (e.style == "double") it * 3 else if (pair(e)) it + thin(pt) * 2 else it }

    /** Garis mendatar dari [a] ke [b] dengan tepi atas di [y]. [first] = sisi atas kotaknya: urutan tebal-tipis dihitung dari luar ke dalam. */
    fun across(c: Canvas, e: ParaLine, a: Float, b: Float, y: Float, first: Boolean, pt: Float) {
        ink(e)
        val w = one(e, pt); val t = thin(pt)
        fun bar(at: Float, h: Float) = c.drawRect(a, at, b, at + h, paint)
        when {
            e.style == "double" -> { bar(y, w); bar(y + 2 * w, w) }
            pair(e) -> if (e.style.startsWith("thickThin") == first) { bar(y, w); bar(y + w + t, t) } else { bar(y, t); bar(y + 2 * t, w) }
            e.style.startsWith("dash") || e.style.startsWith("dot") -> {
                paint.style = Paint.Style.STROKE; paint.strokeWidth = w
                paint.pathEffect = DashPathEffect(floatArrayOf(if (e.style.startsWith("dash")) 4 * w else w, 2 * w), 0f)
                c.drawLine(a, y + w / 2, b, y + w / 2, paint)
                paint.pathEffect = null; paint.style = Paint.Style.FILL
            }
            else -> bar(y, w)
        }
    }
    /** Garis tegak berpusat di [x]. */
    fun down(c: Canvas, e: ParaLine, x: Float, t: Float, b: Float, pt: Float) { ink(e); val w = one(e, pt); c.drawRect(x - w / 2, t, x + w / 2, b, paint) }
}

/** Baris paragraf: garis tepi paragraf (mis. garis tebal di bawah kop surat) digambar dan mendapat tempatnya. Tanpa garis, sama dengan wadah biasa. */
class EdgeRow(ctx: Context) : LinearLayout(ctx) {
    private var edges: ParaEdges? = null
    private var pt = 1f
    private var l = 0; private var r = 0
    /** Garis samping berada di luar area teks: baris ini melebar sejauh [outL]/[outR] ke margin ([PagedBox]), teksnya tetap di tempat. */
    var outL = 0; private set
    var outR = 0; private set
    /** Paragrafnya tidak berisi apa pun. */
    var bare: () -> Boolean = { false }
    /** Inden kiri & kanan paragraf. */
    val insetL get() = l
    val insetR get() = r
    init { orientation = VERTICAL }

    fun inset(l: Int, r: Int) { if (l != this.l || r != this.r) { this.l = l; this.r = r; setPadding(l + outL, paddingTop, r + outR, paddingBottom) } }

    /** [free] = berada langsung di halaman, bukan di dalam sel tabel yang tidak punya tempat di luar teksnya. */
    fun edge(e: ParaEdges?, ptPx: Float, free: Boolean) {
        val x = e?.takeIf { it.any }
        if (x == edges && (x == null || ptPx == pt)) return
        edges = x; pt = ptPx
        fun room(l: ParaLine?) = if (l == null) 0 else ceil(WordLine.thick(l, pt) + l.space * pt).toInt()
        outL = if (free) room(x?.left) else 0; outR = if (free) room(x?.right) else 0
        setPadding(l + outL, room(x?.top), r + outR, room(x?.bottom))
        setWillNotDraw(x == null); requestLayout(); invalidate()
    }

    override fun onDraw(c: Canvas) {
        val e = edges ?: return
        val hl = e.left?.let { WordLine.thick(it, pt) } ?: 0f; val hr = e.right?.let { WordLine.thick(it, pt) } ?: 0f
        val x0 = max(0f, paddingLeft - (e.left?.let { it.space * pt + hl } ?: 0f)); val x1 = min(width.toFloat(), width - paddingRight + (e.right?.let { it.space * pt + hr } ?: 0f))
        e.top?.let { WordLine.across(c, it, x0, x1, 0f, true, pt) }
        e.bottom?.let { WordLine.across(c, it, x0, x1, height - WordLine.thick(it, pt), false, pt) }
        e.left?.let { WordLine.down(c, it, x0 + hl / 2, 0f, height.toFloat(), pt) }
        e.right?.let { WordLine.down(c, it, x1 - hr / 2, 0f, height.toFloat(), pt) }
    }
}

/** Satu sel tabel di kop: hanya garis yang memang ada di berkasnya, tanpa latar, jadi gambar di balik teksnya tetap terlihat. */
@SuppressLint("ViewConstructor")
class CellBox(ctx: Context, private val pt: Float, /** Atas, kiri, bawah, kanan. */ private val lines: Array<ParaLine?>, fill: Int?) : LinearLayout(ctx) {
    init { orientation = VERTICAL; if (fill != null) setBackgroundColor(fill); setWillNotDraw(lines.all { it == null }) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        lines[0]?.let { WordLine.across(c, it, 0f, w, 0f, true, pt) }
        lines[2]?.let { WordLine.across(c, it, 0f, w, h - WordLine.thick(it, pt), false, pt) }
        lines[1]?.let { WordLine.down(c, it, WordLine.thick(it, pt) / 2, 0f, h, pt) }
        lines[3]?.let { WordLine.down(c, it, w - WordLine.thick(it, pt) / 2, 0f, h, pt) }
    }
    companion object {
        /** Garis yang berlaku di tiap sisi [cell]: miliknya sendiri, lalu milik tabelnya. Garis antarsel digambar sekali saja. */
        fun linesOf(t: ETable, row: ERow, cell: ECell): Array<ParaLine?> {
            val r = t.rows.indexOf(row); val c = row.cells.indexOf(cell)
            val own = cell.lines; val all = t.look?.lines
            val std = if (all == null && t.bordered) ParaLine("single", 4, 0, 0) else null
            fun side(s: String, rim: Boolean, inner: String) = if (own != null && s in own) own[s] else if (all == null) std else all[if (rim) s else inner]
            return arrayOf(
                if (r == 0) side("top", true, "insideH") else own?.get("top"), if (c == 0) side("left", true, "insideV") else own?.get("left"),
                side("bottom", r == t.rows.lastIndex, "insideH"), side("right", c == row.cells.lastIndex, "insideV"))
        }
    }
}

/**
 * Isi satu kop/kaki: kotak paragrafnya, dan gambar mengambang di letak aslinya (logo di samping teks kop). Wadah yang sama
 * dipakai untuk gambar diam di tiap lembar dan untuk disunting, jadi tidak ada yang bergeser saat penyuntingan dimulai.
 */
@SuppressLint("ViewConstructor")
class KopFrame(ctx: Context, val box: PagedBox) : FrameLayout(ctx) {
    class Float(val view: View, val anchor: PicAnchor, val w: Int, val h: Int, val row: View)
    private val floats = LinkedHashMap<Any, List<Float>>()
    /** Letak bingkai ini di lembarnya & ukuran lembarnya (px); 1 EMU = [emu] px. */
    var pageTop = 0; var pageW = 0; var pageH = 0; var mTop = 0; var mBottom = 0; var emu = 0f
    var plain = true
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Kepucatan 0..1 selagi beralih ke atau dari tampilan diam. Bukan [setAlpha], yang memotong gambar yang menonjol ke luar bingkainya. */
    var pale = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    private val paper = Paint().apply { color = Color.WHITE }
    private val mist = Paint().apply { color = Color.WHITE }
    private val shape = Path()

    init { clipChildren = false; clipToPadding = false; box.clear = true; addView(box); setWillNotDraw(false) }

    fun setFloats(key: Any, list: List<Float>) {
        floats.remove(key)?.forEach { removeView(it.view) }
        if (list.isEmpty()) return
        floats[key] = list
        for (f in list) if (f.anchor.behind) addView(f.view, 0) else addView(f.view)
    }
    fun clearFloats() { floats.values.flatten().forEach { removeView(it.view) }; floats.clear() }
    val floating get() = floats.values.flatten()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        box.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        for (f in floating) f.view.measure(MeasureSpec.makeMeasureSpec(f.w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(f.h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, box.measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        box.layout(0, 0, r - l, box.measuredHeight)
        for (f in floating) {
            val a = f.anchor; val left = box.paddingLeft; val right = width - box.paddingRight
            val (x0, x1) = when (a.hRel) { "page" -> 0 to pageW; "leftMargin", "insideMargin" -> 0 to left; "rightMargin", "outsideMargin" -> right to pageW; else -> left to right }
            val x = when (a.hAlign) { "center" -> (x0 + x1 - f.w) / 2; "right", "outside" -> x1 - f.w; "left", "inside" -> x0; else -> x0 + (a.hOff * emu).toInt() }
            val rowY = f.row.top + (f.row.parent as? View)?.let { if (it === box) 0 else offsetIn(it) }.let { it ?: 0 }
            val (y0, y1) = when (a.vRel) { "page" -> -pageTop to pageH - pageTop; "margin" -> mTop - pageTop to pageH - mBottom - pageTop; "topMargin" -> -pageTop to mTop - pageTop
                "bottomMargin" -> pageH - mBottom - pageTop to pageH - pageTop; else -> rowY to rowY }
            val y = when (a.vAlign) { "center" -> (y0 + y1 - f.h) / 2; "bottom", "outside" -> y1 - f.h; "top", "inside" -> y0; else -> y0 + (a.vOff * emu).toInt() }
            f.view.layout(x, y, x + f.w, y + f.h)
        }
    }
    private fun offsetIn(v: View): Int { var n = 0; var c: View? = v; while (c != null && c !== box) { n += c.top; c = c.parent as? View }; return n }

    override fun onDraw(canvas: Canvas) { if (!plain) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paper) }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (pale <= 0.004f) return
        // satu bentuk untuk semuanya, jadi bagian yang bertumpuk tidak memucat dua kali
        shape.reset(); shape.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        for (f in floating) shape.addRect(f.view.left.toFloat(), f.view.top.toFloat(), f.view.right.toFloat(), f.view.bottom.toFloat(), Path.Direction.CW)
        mist.alpha = (255 * pale).toInt(); canvas.drawPath(shape, mist)
    }

    /** Kotak yang memuat seluruh isinya, termasuk gambar yang lebih tinggi atau lebih lebar daripada bingkai ini. */
    fun reach(out: Rect): Rect { out.set(0, 0, width, height); for (f in floating) out.union(f.view.left, f.view.top, f.view.right, f.view.bottom); return out }

    /** Titik ([x], [y]) di bingkai ini mengenai isinya atau gambar mengambangnya. */
    fun holds(x: kotlin.Float, y: kotlin.Float, slop: kotlin.Float): Boolean = x >= 0 && x <= width && y >= -slop && y <= height + slop ||
        floating.any { x >= it.view.left - slop && x <= it.view.right + slop && y >= it.view.top - slop && y <= it.view.bottom + slop }
}

/**
 * Lembar-lembar dokumen ([main]) dan, selagi disunting, kop/kaki satu lembar di atasnya. Isi dokumen meredup di balik
 * selubung putih, dan garis putus-putus dengan labelnya menandai batas kopnya.
 */
@SuppressLint("ViewConstructor")
class PageStack(ctx: Context, val main: PagedBox) : FrameLayout(ctx) {
    var live: KopFrame? = null; private set
    var onOutside: () -> Unit = {}
    /** Dijalankan sekali, sesudah kop yang baru dipasang benar-benar duduk di lembarnya. */
    var onSeated: (() -> Unit)? = null
    /** Letak tepi atas kop yang disunting (px dari atas wadah), dihitung sesudah tata letak lembarnya diketahui. */
    var seat: () -> Int = { 0 }
    /** Batas area kop (px dari atas wadah) tempat garis putus-putusnya digambar. */
    var border: () -> Int = { 0 }
    var foot = false
    /** Sedang ditutup: sentuhan ditahan sampai kopnya kembali menjadi gambar diam. */
    var closing = false
    var label = ""
        set(v) { field = v; contentDescription = null; invalidate() }
    var note = ""
        set(v) { field = v; invalidate() }

    /** 0 = isi dokumen biasa, 1 = kop sedang disunting. */
    var veil = 0f
        set(v) { field = v; invalidate() }
    /** Perbesaran halaman: garis batas dan labelnya tetap seukuran di layar. */
    var zoom = 1f
        set(v) { if (field != v) { field = v; if (veil > 0f) invalidate() } }
    private var seeL = 0f; private var seeR = Float.MAX_VALUE
    /** Bagian mendatar halaman yang tampak ([l]..[r], px halaman): label tidak ikut hilang saat halaman digeser ke samping. */
    fun window(l: Float, r: Float) { if (seeL == l && seeR == r) return; seeL = l; seeR = r; if (veil > 0f) invalidate() }
    private val den = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sp = resources.displayMetrics.scaledDensity
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = try { Fonts.head(ctx) } catch (_: Throwable) { android.graphics.Typeface.DEFAULT_BOLD } }
    private val line = Path()
    private var liveH = -1

    init { clipChildren = false; clipToPadding = false; addView(main, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    /** Pasang [f] di atas lembarnya. Isi dokumen di bawahnya tidak lagi bisa disentuh, difokuskan, atau dibacakan sampai [hide]. */
    fun show(f: KopFrame) {
        hide(); live = f; f.plain = false; liveH = -1
        addView(f, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        main.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; main.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }
    fun hide() {
        val f = live ?: return
        live = null; closing = false; f.plain = true; onSeated = null; removeView(f)
        main.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO; main.descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val ws = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY); val hs = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        live?.let { f ->
            f.measure(ws, hs)
            // kop bertambah tinggi: isi dokumen terdorong, jadi lembarnya ditata ulang di putaran yang sama
            if (f.measuredHeight != liveH) { liveH = f.measuredHeight; main.forceLayout() }
        }
        main.measure(ws, hs)
        setMeasuredDimension(w, main.measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        main.layout(0, 0, r - l, main.measuredHeight)
        live?.let { f -> val y = seat(); f.layout(0, y, r - l, y + f.measuredHeight) }
        onSeated?.let { onSeated = null; post(it) }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val more = super.drawChild(canvas, child, drawingTime)
        if (child === main && veil > 0.004f) curtain(canvas)
        return more
    }
    override fun dispatchDraw(canvas: Canvas) { super.dispatchDraw(canvas); if (veil > 0.004f) rim(canvas) }

    /** Selubung putih di atas isi dokumen, di bawah kop yang disunting. */
    private fun curtain(c: Canvas) {
        val w = width.toFloat(); val ph = main.pageH(); val stride = ph + main.gap
        paint.color = Color.WHITE; paint.alpha = (168 * veil).toInt()
        for (p in 0 until main.pages) { val t = (p * stride).toFloat(); if (main.seen(t, t + ph)) c.drawRect(0f, t, w, t + ph, paint) }
    }

    /** Garis batas dan labelnya, paling atas: logo yang menonjol ke isi dokumen tidak menutupinya. */
    private fun rim(c: Canvas) {
        val w = width.toFloat(); val y = border().toFloat(); val u = den / zoom.coerceAtLeast(0.2f)
        dash.strokeWidth = 1.2f * u; dash.pathEffect = DashPathEffect(floatArrayOf(5 * u, 4 * u), 0f)
        // garis tumbuh dari kiri, labelnya menyusul: menempel di sisi isi dokumen seperti di Word
        dash.color = C.ACCENT; dash.alpha = (255 * min(1f, veil * 1.4f)).toInt()
        line.reset(); line.moveTo(0f, y); line.lineTo(w * veil, y); c.drawPath(line, dash)
        val a = ((veil - 0.35f) / 0.65f).coerceIn(0f, 1f)
        if (a <= 0f || label.isEmpty()) return
        var l = max(main.paddingLeft.toFloat(), seeL + 12 * u); var r = min(w - main.paddingRight, seeR - 12 * u)
        // logo yang menonjol ke isi dokumen: labelnya pindah ke sebelahnya, selama ada tempat
        live?.let { f -> for (x in f.floating) {
            val t = f.top + x.view.top; val a0 = f.left + x.view.left - 8 * u; val a1 = f.left + x.view.right + 8 * u
            if (t > y + (if (foot) 0f else 20 * u) || t + x.view.height < y - (if (foot) 20 * u else 0f)) continue
            if (a0 < l + wide(label, u) && a1 > l && a1 + wide(label, u) <= r) l = a1
            if (note.isNotEmpty() && a1 > r - wide(note, u) && a0 < r && a0 - wide(note, u) >= l) r = a0
        } }
        // dua label tidak muat di antara margin: melebar sampai tepi yang tampak; tetap tidak muat = keterangannya cukup di bilah bawah
        val need = wide(label, u) + 8 * u + wide(note, u)
        if (note.isNotEmpty() && r - l < need) { l = max(0f, seeL) + 8 * u; r = min(w, seeR) - 8 * u }
        chip(c, label, l, y, a, C.ACCENT, Color.WHITE, false, u)
        if (note.isNotEmpty() && r - l >= need) chip(c, note, r, y, a, 0xFFE3E8F5.toInt(), 0xFF3A4256.toInt(), true, u)
    }

    private fun wide(s: String, u: Float): Float { text.textSize = 11f * sp / den * u; return text.measureText(s) + 16 * u }

    private fun chip(c: Canvas, s: String, x: Float, y: Float, a: Float, fill: Int, ink: Int, right: Boolean, u: Float) {
        text.textSize = 11f * sp / den * u
        val h = 20 * u; val pad = 8 * u; val tw = text.measureText(s)
        val l = if (right) x - tw - 2 * pad else x
        val slide = (1f - a) * 8 * u
        val t = if (foot) y - h + slide else y - slide
        val r = 6 * u
        paint.color = fill; paint.alpha = (255 * a).toInt()
        line.reset()
        // sisi yang menempel di garis lurus, sisi luarnya membulat
        if (foot) line.addContinuousRect(l, t, l + tw + 2 * pad, t + h, r, r, 0f, 0f) else line.addContinuousRect(l, t, l + tw + 2 * pad, t + h, 0f, 0f, r, r)
        c.drawPath(line, paint)
        text.color = ink; text.alpha = (255 * a).toInt()
        c.drawText(s, l + pad, t + h / 2 - (text.ascent() + text.descent()) / 2, text)
    }

    // ---- sentuhan di luar kop yang disunting: kembali ke isi dokumen
    private var downX = 0f; private var downY = 0f; private var out = false
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        val f = live ?: return false
        if (closing) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN) out = !f.holds(e.x - f.left, e.y - f.top, 10 * den)
        return out
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (live == null) return false
        if (closing) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; out = true }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) + abs(e.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) out = false
            MotionEvent.ACTION_UP -> if (out) { haptic(this); onOutside() }
            MotionEvent.ACTION_CANCEL -> out = false
        }
        return true
    }
}

/** Kop, kaki, dan nomor halaman tiap lembar untuk [PagedBox]. */
interface PageHeads {
    /** Lengkapi [s]: nomornya dan ruang atas/bawah lembarnya, sesudah bagian ([PagedBox.Sheet.section]) & [PagedBox.Sheet.first] diketahui. */
    fun frame(s: PagedBox.Sheet, before: PagedBox.Sheet?)
    /** Bagian [section] dimulai di halaman baru. */
    fun opensPage(section: Int): Boolean
    /** Gambar kop & kaki lembar ke-[index] yang tepi atasnya di [top]. */
    fun draw(c: Canvas, index: Int, s: PagedBox.Sheet, top: Float)
    /** Area kop ([foot] = kaki) lembar ke-[index] diketuk. */
    fun tapped(index: Int, foot: Boolean, x: Float, y: Float)
}
