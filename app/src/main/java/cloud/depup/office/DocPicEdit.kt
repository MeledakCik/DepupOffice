package cloud.depup.office

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Gambar hasil olahan editor (diputar, dibalik, diganti) yang ditulis sebagai berkas media baru saat disimpan. */
class PicMedia(
    val bytes: ByteArray, val ext: String, val wPx: Int, val hPx: Int,
    /** Warna yang sudah dioleskan, dan gambar sebelum diolesi (null = berkas asli di dokumen). */
    val tone: Tone = Tone.NONE, val src: PicMedia? = null
)

/** Titik pegangan seragam: cakram putih + titik aksen (tanpa cincin). */
internal class Knob(ctx: Context, accent: Int = C.ACCENT) {
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    val r = ctx.dp(8).toFloat()
    /** [k] = besar relatif (muncul/hilang). */
    fun draw(c: Canvas, x: Float, y: Float, k: Float = 1f) { if (k <= 0.01f) return; c.drawCircle(x, y, r * k, white); c.drawCircle(x, y, r * 0.66f * k, dot) }
}

/** Titik ke-0..7 di tepi kotak: sudut lalu tengah sisi, dengan sisi yang digerakkannya. */
internal val HANDLES = intArrayOf(
    CropDrag.L or CropDrag.T, CropDrag.R or CropDrag.T, CropDrag.R or CropDrag.B, CropDrag.L or CropDrag.B,
    CropDrag.T, CropDrag.R, CropDrag.B, CropDrag.L
)
internal fun hx(h: Int, l: Float, r: Float) = if (h and CropDrag.L != 0) l else if (h and CropDrag.R != 0) r else (l + r) / 2f
internal fun hy(h: Int, t: Float, b: Float) = if (h and CropDrag.T != 0) t else if (h and CropDrag.B != 0) b else (t + b) / 2f

/** Lukis gambar dengan bingkainya. Dipakai sama di halaman, pratinjau, dan saat ditarik. */
private class PicPainter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val m = Matrix()
    private val r = RectF()
    private var bmp: Bitmap? = null
    private var shader: android.graphics.BitmapShader? = null

    private fun shape(c: Canvas, b: RectF, st: PicStyle, p: Paint) {
        if (st.shape == PicStyle.OVAL) c.drawOval(b, p)
        else { val k = st.cornerOf(b.width(), b.height()); if (k > 0f) c.drawRoundRect(b, k, k, p) else c.drawRect(b, p) }
    }

    /** [unit] = px per pt; [inside] = garis seluruhnya di dalam [dst] (tampilan yang dipotong batasnya sendiri). */
    fun draw(c: Canvas, b: Bitmap, dst: RectF, st: PicStyle, unit: Float, filter: android.graphics.ColorFilter? = null, inside: Boolean = false) {
        if (bmp !== b) { bmp = b; shader = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP) }
        if (st.shadow && !inside && !b.hasAlpha() && st.alpha >= 1f) { shade.setShadowLayer(6 * unit, 0f, 3 * unit, 0x59000000); shape(c, dst, st, shade) }
        m.setScale(dst.width() / b.width, dst.height() / b.height); m.postTranslate(dst.left, dst.top)
        shader?.setLocalMatrix(m)
        fill.shader = shader; fill.colorFilter = filter; fill.alpha = (st.alpha * 255).toInt()
        shape(c, dst, st, fill)
        if (st.lineW > 0f) {
            val lw = (st.lineW * unit).coerceAtLeast(1f)
            line.strokeWidth = lw; line.color = st.lineColor or (0xFF shl 24)
            r.set(dst); if (inside) r.inset(lw / 2f, lw / 2f)
            shape(c, r, st, line)
        }
    }
}

/** Gambar di halaman editor. Diketuk → terpilih; pegangan ukurannya ada di lapisan [PicHandles]. */
class PicView(ctx: Context) : ImageView(ctx) {
    var resizable = true
    /** Letak gambar di baris: 0 kiri, 1 tengah, 2 kanan — menentukan sisi mana yang diam saat ditarik. */
    var align = 1
    var maxW = 0
    /** px per pt di halaman (tebal garis). */
    var unit = 1f
    var look: PicStyle = PicStyle.NONE
        set(v) {
            field = v
            // bayangan di halaman memakai elevasi (murah di GPU); bentuknya mengikuti bingkai
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(w: View, o: android.graphics.Outline) {
                    if (v.shape == PicStyle.OVAL) o.setOval(0, 0, w.width, w.height)
                    else o.setRoundRect(0, 0, w.width, w.height, v.cornerOf(w.width.toFloat(), w.height.toFloat()))
                }
            }
            elevation = if (v.shadow && v.alpha >= 1f) dp(5).toFloat() else 0f
            invalidate()
        }
    var onDrag: ((Boolean) -> Unit)? = null
    /** Ukuran baru (px halaman); [side] = ditarik dari sisi (proporsi berubah). */
    var onResize: ((w: Int, h: Int, side: Boolean) -> Unit)? = null
    val bitmap: Bitmap? get() = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
    private val painter = PicPainter()
    private val r = RectF()

    init { scaleType = ScaleType.FIT_XY }

    private var ink = 0; private var cut = false; private val wash by lazy { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    /** Gambar ini ditambahkan ([cut] = dihapus) secara terlacak oleh penulis berwarna [ink]. */
    fun mark(ink: Int, cut: Boolean) { this.ink = ink; this.cut = cut; invalidate() }

    override fun onDraw(c: Canvas) {
        val b = bitmap
        if (b == null || look.plain) super.onDraw(c)
        else { r.set(0f, 0f, width.toFloat(), height.toFloat()); painter.draw(c, b, r, look, unit, inside = true) }
        if (ink != 0) MarkedRow.wash(c, wash, 0f, 0f, width.toFloat(), height.toFloat(), ink, cut, resources.displayMetrics.density)
    }
}

/**
 * Pegangan ukuran gambar terpilih, di lapisan tersendiri di atas halaman: titiknya tepat di TEPI gambar (separuh di
 * luar, seperti aplikasi lain), tidak terpotong baris, dan besarnya tetap walau halaman diperbesar. Sudut = proporsional,
 * sisi = tarik bebas. Selama ditarik hanya pratinjau yang berubah; ukuran baru dipasang saat jari diangkat.
 */
internal class PicHandles(ctx: Context, private val v: PicView) : View(ctx), android.view.ViewTreeObserver.OnPreDrawListener {
    private val knob = Knob(ctx)
    private val painter = PicPainter()
    private val box = RectF()
    private val now = RectF()
    private var grab = 0
    private var sx = 0f; private var sy = 0f

    /** Gambar berhenti bergerak (gulir, zoom, atau keyboard selesai) → menunya muncul di tempat yang baru. */
    private val settled = Runnable { if (grab == 0) v.onDrag?.invoke(false) }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnPreDrawListener(this) }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnPreDrawListener(this); removeCallbacks(settled); v.alpha = 1f; super.onDetachedFromWindow() }

    /** Ikuti gambar saat halaman digulir / diperbesar. */
    override fun onPreDraw(): Boolean {
        if (grab == 0) {
            // gambarnya dibangun ulang / dilepas dari layar: titiknya tidak boleh tertinggal di halaman
            if (!v.isAttachedToWindow) now.setEmpty()
            else { now.set(0f, 0f, v.width.toFloat(), v.height.toFloat()); SelectionKit.localToSc(v, this).mapRect(now) }
            if (now != box) {
                box.set(now); invalidate()
                removeCallbacks(settled); if (!box.isEmpty) postDelayed(settled, 320L)
            }
        }
        return true
    }

    /** Gambar kecil: titik tengah sisi disembunyikan supaya tidak bertumpuk. */
    private fun shown(h: Int): Boolean = if (box.isEmpty) false else when (h) {
        CropDrag.T, CropDrag.B -> box.width() >= dp(64)
        CropDrag.L, CropDrag.R -> box.height() >= dp(64)
        else -> true
    }

    private fun handleAt(x: Float, y: Float): Int {
        var best = 0; var bd = dp(24).toFloat()
        for (h in HANDLES) if (shown(h)) {
            val hxv = hx(h, box.left, box.right); val hyv = hy(h, box.top, box.bottom)
            // di dalam gambar kecil jangkauannya menyempit: tengah gambar tetap bisa diketuk
            val reach = if (box.contains(x, y)) min(dp(24).toFloat(), min(box.width(), box.height()) / 3f) else dp(24).toFloat()
            val d = hypot(x - hxv, y - hyv)
            if (d < reach && d < bd) { bd = d; best = h }
        }
        return best
    }

    /** Titik layar ini mengenai salah satu pegangan? */
    fun hit(rawX: Float, rawY: Float): Boolean {
        val at = IntArray(2); getLocationOnScreen(at)
        return handleAt(rawX - at[0], rawY - at[1]) != 0
    }

    override fun onDraw(c: Canvas) {
        if (grab != 0) v.bitmap?.let { b -> painter.draw(c, b, box, v.look, v.unit * now.width() / v.width.coerceAtLeast(1)) }
        for (h in HANDLES) if (shown(h)) knob.draw(c, hx(h, box.left, box.right), hy(h, box.top, box.bottom))
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                grab = handleAt(e.x, e.y)
                if (grab == 0) return false
                now.set(box); sx = e.x; sy = e.y
                v.alpha = 0.25f
                v.onDrag?.invoke(true)
            }
            MotionEvent.ACTION_MOVE -> if (grab != 0) stretch(e.x - sx, e.y - sy)
            MotionEvent.ACTION_UP -> if (grab != 0) {
                val g = grab; grab = 0; v.alpha = 1f
                val zoom = (now.width() / v.width.coerceAtLeast(1)).coerceAtLeast(0.01f)
                if (abs(box.width() - now.width()) >= 1f || abs(box.height() - now.height()) >= 1f)
                    v.onResize?.invoke((box.width() / zoom).toInt(), (box.height() / zoom).toInt(), g == CropDrag.L || g == CropDrag.R || g == CropDrag.T || g == CropDrag.B)
                else v.onDrag?.invoke(false)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> if (grab != 0) { grab = 0; v.alpha = 1f; box.set(now); v.onDrag?.invoke(false); invalidate() }
        }
        return true
    }

    private fun stretch(dx: Float, dy: Float) {
        val w = now.width(); val h = now.height()
        val zoom = w / v.width.coerceAtLeast(1)
        val least = dp(24).toFloat(); val most = ((if (v.maxW > 0) v.maxW else v.width) * zoom).coerceAtLeast(least)
        val f = if (v.align == 1) 2f else 1f      // rata tengah: melebar ke dua arah, pegangan tetap di bawah jari
        val horizontal = grab and (CropDrag.L or CropDrag.R) != 0
        val nw = if (!horizontal) w else (w + (if (grab and CropDrag.L != 0) -dx else dx) * f).coerceIn(least, most)
        val nh = when {
            horizontal && grab and (CropDrag.T or CropDrag.B) != 0 -> h * nw / w
            horizontal -> h
            else -> (h + if (grab and CropDrag.T != 0) -dy else dy).coerceIn(least, maxOf(h, most * 2f))
        }
        val l = when (v.align) { 0 -> now.left; 2 -> now.right - nw; else -> now.centerX() - nw / 2f }
        val t = if (grab and CropDrag.T != 0) now.bottom - nh else now.top
        box.set(l, t, l + nw, t + nh)
        invalidate()
    }
}

/** Kanvas potong: sudut & sisi digeser bebas, bagian dalam menggeser seluruh kotak; luar kotak diredupkan. */
private class CropBox(ctx: Context, private val bmp: Bitmap, start: Crop) : View(ctx) {
    var crop = start; private set
    /** Perbandingan yang dijaga, dalam pecahan gambar; 0 = bebas. */
    private var ratio = 0f
    var onChange: (() -> Unit)? = null
    private val img = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dim = Paint().apply { color = (C.BG and 0xFFFFFF) or (0xB8 shl 24) }
    private val grid = Paint().apply { color = 0x80FFFFFF.toInt(); strokeWidth = ctx.dp(1).toFloat() }
    private val knob = Knob(ctx)
    private var grab = -1          // -1 tidak ada, 0 geser semua, selain itu gabungan sisi
    private var lx = 0f; private var ly = 0f
    private var from = start
    private var anim: ValueAnimator? = null

    init { contentDescription = "Area potong gambar. Geser sudut atau sisi untuk memotong."; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val pad = dp(24).toFloat()
        val s = min((w - 2 * pad) / bmp.width, (h - 2 * pad) / bmp.height).coerceAtLeast(0.001f)
        val iw = bmp.width * s; val ih = bmp.height * s
        img.set((w - iw) / 2f, (h - ih) / 2f, (w + iw) / 2f, (h + ih) / 2f)
    }

    /** Kunci perbandingan lebar:tinggi (px); 0 = bebas (kotak sekarang tetap). */
    fun lock(px: Float) {
        ratio = if (px <= 0f) 0f else px * bmp.height / bmp.width
        if (ratio > 0f) glideTo(CropDrag.fit(crop, ratio))
    }

    fun reset() { ratio = 0f; glideTo(Crop.NONE) }

    private fun glideTo(to: Crop) {
        anim?.cancel()
        if (!Motion.on()) { crop = to; changed(); return }
        val a = crop
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L; interpolator = Motion.STANDARD
            addUpdateListener { crop = a.lerp(to, it.animatedValue as Float); changed() }
            start()
        }
    }

    /** Hasil akhir juga bila animasi masih berjalan. */
    fun settle() { anim?.end() }

    private fun changed() { invalidate(); onChange?.invoke() }

    override fun onDraw(c: Canvas) {
        c.drawBitmap(bmp, null, img, paint)
        val l = img.left + crop.l * img.width(); val r = img.right - crop.r * img.width()
        val t = img.top + crop.t * img.height(); val b = img.bottom - crop.b * img.height()
        c.drawRect(img.left, img.top, img.right, t, dim); c.drawRect(img.left, b, img.right, img.bottom, dim)
        c.drawRect(img.left, t, l, b, dim); c.drawRect(r, t, img.right, b, dim)
        if (grab >= 0) for (k in 1..2) {
            val x = l + (r - l) * k / 3f; val y = t + (b - t) * k / 3f
            c.drawLine(x, t, x, b, grid); c.drawLine(l, y, r, y, grid)
        }
        for (h in HANDLES) knob.draw(c, hx(h, l, r), hy(h, t, b))
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val w = img.width(); val h = img.height()
        if (w <= 0f) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                settle()
                val l = img.left + crop.l * w; val r = img.right - crop.r * w; val t = img.top + crop.t * h; val b = img.bottom - crop.b * h
                grab = -1
                var bd = dp(32).toFloat()
                for (k in HANDLES) { val d = hypot(e.x - hx(k, l, r), e.y - hy(k, t, b)); if (d < bd) { bd = d; grab = k } }
                if (grab < 0 && e.x in l..r && e.y in t..b) grab = 0
                if (grab < 0) return false
                lx = e.x; ly = e.y; from = crop
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (grab >= 0) {
                // dihitung dari posisi awal, bukan ditumpuk per kejadian: tidak bergeser walau jari melewati batas lalu kembali
                val dx = (e.x - lx) / w; val dy = (e.y - ly) / h
                crop = if (grab == 0) CropDrag.move(from, dx, dy)
                    else CropDrag.resize(from, grab, dx, dy, ratio, min(0.5f, dp(40) / w), min(0.5f, dp(40) / h))
                changed()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { grab = -1; invalidate() }
        }
        return true
    }
}

/** Layar potong penuh. [srcW]×[srcH] = ukuran asli gambar (untuk keterangan hasil); [onDone] hanya bila ada perubahan. */
internal fun AppCompatActivity.cropPicture(bmp: Bitmap, srcW: Int, srcH: Int, start: Crop, onDone: (Crop) -> Unit) {
    val d = Dialog(this, androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
    val root = vbox().apply { setBackgroundColor(C.BG) }
    val box = CropBox(this, bmp, start)
    val info = tv("", 13f, C.MUTED).apply { gravity = Gravity.CENTER }
    fun show() { info.text = "${Math.round(srcW * box.crop.w)} × ${Math.round(srcH * box.crop.h)} piksel" }
    box.onChange = { show() }

    root.add(tv("Potong gambar", 17f, C.TEXT, true).apply { gravity = Gravity.CENTER }, top = 14)
    root.add(info, top = 2)
    root.add(box, w = MATCH, h = 0, weight = 1f)

    val ratios = listOf("Bebas" to 0f, "Asli" to srcW.toFloat() / srcH.coerceAtLeast(1), "1:1" to 1f, "4:3" to 4f / 3f,
        "3:4" to 3f / 4f, "16:9" to 16f / 9f, "9:16" to 9f / 16f)
    val chips = hbox().apply { setPadding(dp(16), 0, dp(16), 0) }
    fun paint(sel: Int) {
        chips.removeAllViews()
        ratios.forEachIndexed { i, (name, v) -> chips.add(filterChip(name, i == sel) { box.lock(v); paint(i) }, w = WRAP, side = 4) }
    }
    paint(0)
    root.add(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, top = 4)

    val row = hbox().apply { setPadding(dp(16), dp(10), dp(16), dp(14)) }
    row.add(btn("Batal", false) { d.dismiss() }, w = 0, weight = 1f)
    row.add(btn("Utuh", false) { box.reset(); paint(0) }, w = 0, weight = 1f, side = 8)
    row.add(btn("Selesai", true) {
        box.settle()
        val c = if (box.crop.attrs().isEmpty()) Crop.NONE else box.crop
        d.dismiss()
        if (c != start) onDone(c)
    }, w = 0, weight = 1.2f)
    root.add(row)
    show()

    fullScreen(d, root)
    if (Motion.on()) { box.shiftIn(dyDp = 24); chips.cascadeIn(dyDp = 14); row.shiftIn(dyDp = 24) }
}

/** Hasil layar edit: warna, bingkai, dan keterangan. */
internal class PicLook(val tone: Tone, val style: PicStyle, val alt: String)

private class PicPreview(ctx: Context, private val bmp: Bitmap, private val aspect: Float, private val widthPt: Float) : View(ctx) {
    var tone = Tone.NONE
        set(v) { field = v; filter = if (v.none) null else android.graphics.ColorMatrixColorFilter(v.matrix()); invalidate() }
    var style = PicStyle.NONE
        set(v) { field = v; invalidate() }
    private var filter: android.graphics.ColorFilter? = null
    private val painter = PicPainter()
    private val r = RectF()
    init { contentDescription = "Pratinjau gambar" }
    override fun onDraw(c: Canvas) {
        val pad = dp(28)
        val s = min((width - 2f * pad) / aspect, height - 2f * pad).coerceAtLeast(1f)
        val w = s * aspect
        r.set((width - w) / 2f, (height - s) / 2f, (width + w) / 2f, (height + s) / 2f)
        painter.draw(c, bmp, r, style, w / widthPt.coerceAtLeast(1f), filter)
    }
}

/**
 * Layar edit gambar: Filter, Warna, Bentuk, Garis, Lainnya. [bmp] = bagian yang tampil, SEBELUM diberi warna.
 * [aspect] = lebar ÷ tinggi yang tampil; [widthPt] = lebar di kertas. [canTone] = isi gambarnya boleh ditulis ulang.
 */
internal fun AppCompatActivity.editPicture(bmp: Bitmap, aspect: Float, widthPt: Float, start: PicLook, canTone: Boolean, onDone: (PicLook) -> Unit) {
    val d = Dialog(this, androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
    val root = vbox().apply { setBackgroundColor(C.BG) }
    var tone = start.tone; var style = start.style; var alt = start.alt
    val pv = PicPreview(this, bmp, aspect, widthPt).apply { this.tone = tone; this.style = style }
    fun tone(t: Tone) { tone = t; pv.tone = t }
    fun style(s: PicStyle) { style = s; pv.style = s }

    root.add(tv("Edit gambar", 17f, C.TEXT, true).apply { gravity = Gravity.CENTER }, top = 14)
    root.add(pv, w = MATCH, h = 0, weight = 1f)
    val panel = vbox().apply { setPadding(dp(16), dp(6), dp(16), dp(6)) }

    fun slider(label: String, min: Int, max: Int, value: Int, unit: String = "", on: (Int) -> Unit): View {
        val shown = tv("$value$unit", 13f, C.MUTED)
        return vbox().apply {
            add(hbox().apply { add(tv(label, 14f, C.TEXT, true), w = 0, weight = 1f); add(shown, w = WRAP) })
            add(android.widget.SeekBar(this@editPicture).apply {
                this.max = max - min; progress = value - min
                contentDescription = label
                progressTintList = android.content.res.ColorStateList.valueOf(C.ACCENT)
                thumbTintList = android.content.res.ColorStateList.valueOf(C.ACCENT)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(C.LINE)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: android.widget.SeekBar?, p: Int, user: Boolean) { shown.text = "${p + min}$unit"; if (user) on(p + min) }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
                })
            }, top = 2)
        }
    }
    fun strip(build: (LinearLayout) -> Unit): View = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(hbox().also(build)) }

    val names = listOf("Filter", "Warna", "Bentuk", "Garis", "Lainnya")
    val tabs = hbox().apply { setPadding(dp(12), 0, dp(12), 0) }
    var tab = if (canTone) 0 else 2
    // contoh filter dari gambar yang sama, kecil dan dibuat sekali
    val small by lazy(LazyThreadSafetyMode.NONE) {
        val k = dp(56).toFloat() / min(bmp.width, bmp.height)
        Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
    }

    fun paint() {
        tabs.removeAllViews()
        names.forEachIndexed { i, n -> if (canTone || i >= 2) tabs.add(filterChip(n, i == tab) { tab = i; paint(); if (Motion.on()) panel.cascadeIn(dyDp = 8) }, w = WRAP, side = 4) }
        panel.removeAllViews()
        when (tab) {
            0 -> {
                panel.add(strip { row ->
                    Tone.FILTERS.forEachIndexed { i, (n, _) ->
                        val on = tone.filter == i
                        row.add(vbox().apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                            setPadding(dp(6), dp(6), dp(6), dp(6))
                            background = shape(if (on) C.PRIMARY_C else Color.TRANSPARENT, 14)
                            add(ImageView(this@editPicture).apply {
                                setImageBitmap(small); scaleType = ImageView.ScaleType.CENTER_CROP
                                if (i > 0) colorFilter = android.graphics.ColorMatrixColorFilter(Tone(i).matrix())
                                clipToOutline = true
                                outlineProvider = object : android.view.ViewOutlineProvider() {
                                    override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(concentric(14, 6)).toFloat()) }
                                }
                            }, w = dp(56), h = dp(56))
                            add(tv(n, 12f, if (on) C.TEXT else C.MUTED, on).apply { gravity = Gravity.CENTER }, top = 4, w = WRAP)
                            isClickable = true; isFocusable = true; isSelected = on; contentDescription = "Filter $n"
                            setOnClickListener { tone(tone.copy(filter = i, strength = 100)); paint() }
                            springPress(0.94f)
                        }, w = WRAP)
                    }
                })
                if (tone.filter != 0) panel.add(slider("Kekuatan filter", 0, 100, tone.strength, "%") { tone(tone.copy(strength = it)) }, top = 8)
            }
            1 -> {
                panel.add(slider("Kecerahan", -100, 100, tone.bright) { tone(tone.copy(bright = it)) })
                panel.add(slider("Kontras", -100, 100, tone.contrast) { tone(tone.copy(contrast = it)) }, top = 6)
                panel.add(slider("Saturasi", -100, 100, tone.sat) { tone(tone.copy(sat = it)) }, top = 6)
                panel.add(slider("Kehangatan", -100, 100, tone.warm) { tone(tone.copy(warm = it)) }, top = 6)
            }
            2 -> {
                panel.add(strip { row ->
                    listOf("Kotak" to PicStyle.RECT, "Sudut membulat" to PicStyle.ROUND, "Oval" to PicStyle.OVAL).forEach { (n, k) ->
                        row.add(filterChip(n, style.shape == k) { style(style.copy(shape = k)); paint() }, w = WRAP, side = 4)
                    }
                })
                if (style.shape == PicStyle.ROUND)
                    panel.add(slider("Kebulatan sudut", 0, 100, Math.round(style.radius * 200), "%") { style(style.copy(radius = it / 200f)) }, top = 10)
            }
            3 -> {
                panel.add(slider("Tebal garis", 0, 24, Math.round(style.lineW * 2)) { style(style.copy(lineW = it / 2f)) })
                panel.add(tv("Satu langkah = 0,5 pt. 0 = tanpa garis.", 12f, C.MUTED), top = 2)
                panel.add(strip { row ->
                    val base = listOf("Hitam" to 0x000000, "Putih" to 0xFFFFFF, "Abu" to 0x8A8F99, "Biru" to 0x1F5EFF, "Merah" to 0xE5484D, "Kuning" to 0xF5B800, "Hijau" to 0x2E9E5B)
                    fun set(c: Int) { style(style.copy(lineColor = c and 0xFFFFFF, lineW = if (style.lineW > 0f) style.lineW else 2f)); paint() }
                    base.forEach { (n, c) ->
                        val on = style.lineW > 0f && style.lineColor == c
                        row.add(android.widget.FrameLayout(this).apply {
                            background = shape(c or (0xFF shl 24), 100)
                            if (on) addView(icon(R.drawable.ic_check, C.on(c or (0xFF shl 24)), 18), android.widget.FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                            isClickable = true; isFocusable = true; isSelected = on; contentDescription = "Garis $n"
                            setOnClickListener { set(c) }
                            springPress(0.88f)
                        }, w = dp(36), h = dp(36), side = 6)
                    }
                    row.add(filterChip("Warna lain", style.lineW > 0f && base.none { it.second == style.lineColor }) {
                        ColorPicker.show(this, "Warna garis", style.lineColor or (0xFF shl 24), null) { c -> set(c) }
                    }, w = WRAP, side = 6)
                }, top = 8)
            }
            else -> {
                panel.add(slider("Transparansi", 0, 90, Math.round((1f - style.alpha) * 100), "%") { style(style.copy(alpha = 1f - it / 100f)) })
                panel.add(strip { row -> row.add(filterChip("Bayangan", style.shadow) { style(style.copy(shadow = !style.shadow)); paint() }, w = WRAP) }, top = 8)
                panel.add(field("Keterangan gambar untuk pembaca layar").apply {
                    setText(alt); maxLines = 2
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun afterTextChanged(s: android.text.Editable?) { alt = s?.toString().orEmpty().take(500) }
                    })
                }, top = 10)
            }
        }
    }
    paint()
    root.add(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, top = 4)
    // tinggi panel tetap: pratinjau tidak melompat saat berpindah tab
    root.add(android.widget.ScrollView(this).apply { addView(panel) }, h = dp(232), top = 6)

    val row = hbox().apply { setPadding(dp(16), dp(8), dp(16), dp(14)) }
    row.add(btn("Batal", false) { d.dismiss() }, w = 0, weight = 1f)
    row.add(btn("Reset", false) { tone(Tone.NONE); style(PicStyle.NONE); paint() }, w = 0, weight = 1f, side = 8)
    row.add(btn("Selesai", true) {
        d.dismiss()
        if (tone != start.tone || style != start.style || alt != start.alt) onDone(PicLook(if (tone.none) Tone.NONE else tone, style, alt.trim()))
    }, w = 0, weight = 1.2f)
    root.add(row)
    fullScreen(d, root)
    if (Motion.on()) { pv.shiftIn(dyDp = 24); tabs.cascadeIn(dyDp = 14); row.shiftIn(dyDp = 24) }
}

/** Dialog sepenuh layar bertema aplikasi, isi aman dari bilah sistem & papan ketik. */
private fun AppCompatActivity.fullScreen(d: Dialog, root: View) {
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
        val b = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
        v.setPadding(b.left, b.top, b.right, b.bottom); ins
    }
    d.setContentView(root)
    d.inheritSecure(this)
    d.window?.let { w ->
        w.setLayout(MATCH, MATCH)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
        androidx.core.view.WindowCompat.getInsetsController(w, root).apply { isAppearanceLightStatusBars = !C.dark; isAppearanceLightNavigationBars = !C.dark }
        @Suppress("DEPRECATION") run { w.statusBarColor = Color.TRANSPARENT; w.navigationBarColor = Color.TRANSPARENT }
    }
    d.show()
}

internal object PicBake {
    /** Oleskan warna [t]; gambar asalnya ikut dibawa supaya bisa disetel ulang. */
    fun tint(b: Bitmap, t: Tone, src: PicMedia?): PicMedia {
        val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(o).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(t.matrix()) })
        o.setHasAlpha(b.hasAlpha())
        val m = encode(o)
        return PicMedia(m.bytes, m.ext, m.wPx, m.hPx, t, src)
    }

    fun encode(b: Bitmap): PicMedia {
        val png = b.hasAlpha()
        val out = ByteArrayOutputStream()
        b.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, out)
        return PicMedia(out.toByteArray(), if (png) "png" else "jpeg", b.width, b.height)
    }

    /** Putar searah jarum jam / balik. */
    fun turn(b: Bitmap, deg: Float, flipH: Boolean, flipV: Boolean): PicMedia {
        val m = Matrix().apply { postScale(if (flipH) -1f else 1f, if (flipV) -1f else 1f); postRotate(deg) }
        return encode(Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true))
    }

    /** Bagian yang tampil menurut [c] dari gambar yang sudah didekode. */
    fun cut(b: Bitmap, c: Crop): Bitmap {
        if (c.none) return b
        val x = (b.width * c.l).toInt().coerceIn(0, b.width - 1); val y = (b.height * c.t).toInt().coerceIn(0, b.height - 1)
        return Bitmap.createBitmap(b, x, y, Math.round(b.width * c.w).coerceIn(1, b.width - x), Math.round(b.height * c.h).coerceIn(1, b.height - y))
    }
}
