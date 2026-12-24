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
class PicMedia(val bytes: ByteArray, val ext: String, val wPx: Int, val hPx: Int)

/** Titik pegangan seragam: cakram putih + titik aksen (tanpa cincin). */
private class Knob(ctx: Context) {
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.ACCENT }
    val r = ctx.dp(8).toFloat()
    fun draw(c: Canvas, x: Float, y: Float) { c.drawCircle(x, y, r, white); c.drawCircle(x, y, r * 0.66f, dot) }
}

/** Titik ke-0..7 di tepi kotak: sudut lalu tengah sisi, dengan sisi yang digerakkannya. */
private val HANDLES = intArrayOf(
    CropDrag.L or CropDrag.T, CropDrag.R or CropDrag.T, CropDrag.R or CropDrag.B, CropDrag.L or CropDrag.B,
    CropDrag.T, CropDrag.R, CropDrag.B, CropDrag.L
)
private fun hx(h: Int, l: Float, r: Float) = if (h and CropDrag.L != 0) l else if (h and CropDrag.R != 0) r else (l + r) / 2f
private fun hy(h: Int, t: Float, b: Float) = if (h and CropDrag.T != 0) t else if (h and CropDrag.B != 0) b else (t + b) / 2f

/**
 * Gambar di halaman editor. Diketuk → terpilih & muncul 8 pegangan: sudut = ukuran (proporsi tetap), sisi = tarik bebas.
 * Selama ditarik hanya diskalakan (halaman tidak ditata ulang tiap frame); ukuran baru dipasang saat jari diangkat.
 */
class PicView(ctx: Context) : ImageView(ctx) {
    var picked = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var resizable = true
    /** Letak gambar di baris: 0 kiri, 1 tengah, 2 kanan — menentukan sisi mana yang diam saat ditarik. */
    var align = 1
    var maxW = 0
    var onDrag: ((Boolean) -> Unit)? = null
    /** Ukuran baru (px halaman); [side] = ditarik dari sisi (proporsi berubah). */
    var onResize: ((w: Int, h: Int, side: Boolean) -> Unit)? = null

    private val knob = Knob(ctx)
    private var grab = 0
    private var sx = 0f; private var sy = 0f
    private var zoom = 1f
    private var nw = 0f; private var nh = 0f
    private val unclipped = ArrayList<ViewGroup>()

    init { scaleType = ScaleType.FIT_XY }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!picked || !resizable) return
        val i = knob.r
        for (h in HANDLES) knob.draw(c, hx(h, i, width - i), hy(h, i, height - i))
    }

    private fun handleAt(x: Float, y: Float): Int {
        val i = knob.r
        var best = 0; var bd = min(dp(26).toFloat(), min(width, height) / 3f + i)
        for (h in HANDLES) { val d = hypot(x - hx(h, i, width - i), y - hy(h, i, height - i)); if (d < bd) { bd = d; best = h } }
        return best
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                grab = if (picked && resizable) handleAt(e.x, e.y) else 0
                if (grab != 0) {
                    sx = e.rawX; sy = e.rawY; nw = width.toFloat(); nh = height.toFloat()
                    zoom = 1f
                    var p = parent
                    while (p is View) { zoom *= (p as View).scaleX; p = (p as View).parent }
                    zoom = zoom.coerceAtLeast(0.05f)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    free(true); onDrag?.invoke(true)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> if (grab != 0) { stretch((e.rawX - sx) / zoom, (e.rawY - sy) / zoom); return true }
            MotionEvent.ACTION_UP -> if (grab != 0) {
                val g = grab; done()
                if (abs(nw - width) >= 1f || abs(nh - height) >= 1f) {
                    val side = g == CropDrag.L || g == CropDrag.R || g == CropDrag.T || g == CropDrag.B
                    onResize?.invoke(nw.toInt(), nh.toInt(), side)
                } else onDrag?.invoke(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (grab != 0) { done(); onDrag?.invoke(false); return true }
        }
        return super.onTouchEvent(e)
    }

    private fun stretch(dx: Float, dy: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        val least = dp(24).toFloat(); val most = (if (maxW > 0) maxW else width).toFloat().coerceAtLeast(least)
        val f = if (align == 1) 2f else 1f      // rata tengah: melebar ke dua arah, pegangan tetap di bawah jari
        val horizontal = grab and (CropDrag.L or CropDrag.R) != 0
        nw = if (!horizontal) w else (w + (if (grab and CropDrag.L != 0) -dx else dx) * f).coerceIn(least, most)
        nh = when {
            horizontal && grab and (CropDrag.T or CropDrag.B) != 0 -> h * nw / w
            horizontal -> h
            else -> (h + if (grab and CropDrag.T != 0) -dy else dy).coerceIn(least, maxOf(h, most * 2f))
        }
        pivotX = when (align) { 0 -> 0f; 2 -> w; else -> w / 2f }
        pivotY = 0f
        scaleX = nw / w; scaleY = nh / h
    }

    private fun done() { grab = 0; scaleX = 1f; scaleY = 1f; free(false) }

    /** Gambar yang membesar tidak terpotong barisnya selama ditarik; keadaan semula dipulihkan sesudahnya. */
    private fun free(on: Boolean) {
        if (!on) { unclipped.forEach { it.clipChildren = true }; unclipped.clear(); return }
        var p = parent
        while (p is ViewGroup && p !is EditorScroll) { if (p.clipChildren) { p.clipChildren = false; unclipped.add(p) }; p = p.parent }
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

    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
        val b = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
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
    if (Motion.on()) { box.shiftIn(dyDp = 24); chips.cascadeIn(dyDp = 14); row.shiftIn(dyDp = 24) }
}

internal object PicBake {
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
