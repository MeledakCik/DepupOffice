package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.CRC32
import kotlin.math.max
import kotlin.math.min

/*
 * Lembar-lembar pilihan kop & kaki halaman: nomor halaman, garis, opsi, dan kop surat (lihat DocKopUi.kt).
 */

// =============================================================================================
// Baris pilihan
// =============================================================================================

/** Pilihan berkapsul yang membungkus ke baris berikutnya; satu yang terpilih. */
@SuppressLint("ViewConstructor")
internal class ChipFlow(ctx: Context, labels: List<String>, private var on: Int, private val pick: (Int) -> Unit) : FrameLayout(ctx) {
    private val chips = ArrayList<TextView>()
    init {
        val flow = FlowRow(ctx, dp(8), dp(8))
        labels.forEachIndexed { i, s ->
            val c = ctx.tv(s, 14f, C.TEXT, true).apply {
                gravity = Gravity.CENTER; minHeight = dp(40); setPadding(dp(14), 0, dp(14), 0); isClickable = true; isFocusable = true
                setOnClickListener { if (on != i) { haptic(this); on = i; paint(); boing(0.9f); pick(i) } }
                springPress(0.94f)
            }
            chips.add(c); flow.addView(c)
        }
        addView(flow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        paint()
    }
    private fun paint() {
        chips.forEachIndexed { i, c ->
            val sel = i == on
            c.fillTo(if (sel) C.PRIMARY else C.SURFACE, 100); c.setTextColor(if (sel) C.ON_PRIMARY else C.TEXT); c.isSelected = sel
            c.contentDescription = "${c.text}${if (sel) ", dipilih" else ""}"
        }
    }
    /** Contoh tulisannya berganti (mis. angka biasa menjadi romawi); pilihannya tetap. */
    fun relabel(labels: List<String>) { labels.forEachIndexed { i, s -> if (chips[i].text.toString() != s) chips[i].morphText(s) }; paint() }
}

/** Angka yang dinaik-turunkan; tombolnya ditahan = berjalan terus, makin lama makin cepat. */
internal fun Context.stepRow(title: String, sub: String, value: Int, min: Int, max: Int, show: (Int) -> String, onChange: (Int) -> Unit): View = hbox().apply {
    background = shape(C.SURFACE, 16); setPadding(dp(16), dp(8), dp(8), dp(8)); minimumHeight = dp(64)
    var now = value.coerceIn(min, max)
    val num = tv(show(now), 15f, C.TEXT, true).apply { gravity = Gravity.CENTER; minWidth = dp(58); maxLines = 1 }
    fun step(d: Int): Boolean { val x = (now + d).coerceIn(min, max); if (x == now) return false; now = x; num.text = show(x); return true }
    fun knob(icon: Int, name: String, d: Int) = iconBtn(icon, name, C.TEXT, 20) { if (step(d)) { haptic(it); num.boing(0.9f); onChange(now) } else it.shake(4) }.apply {
        setOnLongClickListener { v ->
            // ditahan: angkanya berjalan di layar, hasilnya diterapkan sekali saat dilepas
            var n = 0
            fun next() { if (!v.isPressed || !v.isAttachedToWindow) { onChange(now); return }; if (step(d)) { n++; if (n % 5 == 0) haptic(v) }; v.postDelayed({ next() }, if (n > 24) 24L else if (n > 8) 48L else 90L) }
            next(); true
        }
    }
    val col = vbox().apply { add(tv(title, 15f, C.TEXT, true)); add(tv(sub, 13f, C.MUTED), top = 1) }
    add(col, w = 0, weight = 1f)
    addView(hbox().apply { background = shape(C.SURFACE2, 100); addView(knob(R.drawable.ic_minus, "$title, kurangi", -1), LinearLayout.LayoutParams(dp(44), dp(44))); addView(num); addView(knob(R.drawable.ic_plus, "$title, tambah", 1), LinearLayout.LayoutParams(dp(44), dp(44))) })
}

/** Sakelar sebaris penuh: seluruh barisnya bisa diketuk dan dibacakan sebagai satu sakelar. */
internal fun Context.switchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
    val sw = androidx.appcompat.widget.SwitchCompat(this).apply {
        isChecked = checked
        val st = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        trackTintList = ColorStateList(st, intArrayOf((C.PRIMARY and 0x00FFFFFF) or 0x66000000, C.LINE_STRONG))
        thumbTintList = ColorStateList(st, intArrayOf(C.ACCENT, C.BG))
        isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    return hbox().apply {
        background = rippleBg(16, C.SURFACE); setPadding(dp(16), dp(10), dp(10), dp(10)); minimumHeight = dp(64); isClickable = true; isFocusable = true
        contentDescription = "$title. $sub"
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = "android.widget.Switch"; info.isCheckable = true; info.isChecked = sw.isChecked }
        }
        val col = vbox().apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; add(tv(title, 15f, C.TEXT, true)); add(tv(sub, 13f, C.MUTED), top = 1) }
        add(col, w = 0, weight = 1f); add(sw, w = -2, side = 10)
        setOnClickListener { haptic(this); sw.toggle(); onChange(sw.isChecked) }
    }
}

/** Satu gaya garis, dicontohkan di atas atau di bawah sebaris teks. */
@SuppressLint("ViewConstructor")
internal class LineChoice(ctx: Context, name: String, line: ParaLine?, on: Boolean, above: Boolean, pick: () -> Unit) : LinearLayout(ctx) {
    private class Sample(ctx: Context, val line: ParaLine?, val above: Boolean) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val pt = 1.35f * resources.displayMetrics.density
            paint.color = Color.WHITE; c.drawContinuousRect(0f, 0f, w, h, dp(6).toFloat(), paint)
            val t = WordLine.thick(line, pt); val m = dp(10).toFloat(); val th = dp(4).toFloat(); val y0 = (h - th - (if (line == null) 0f else t + dp(5))) / 2
            val y = if (above && line != null) y0 + t + dp(5) else y0
            paint.color = 0xFFC9CED8.toInt(); c.drawRoundRect(m + w * 0.12f, y, w - m - w * 0.12f, y + th, th / 2, th / 2, paint)
            line?.let { WordLine.across(c, it, m, w - m, if (above) y0 else y0 + th + dp(5), above, pt) }
        }
    }
    init {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52); setPadding(dp(16), dp(8), dp(8), dp(8))
        background = context.rippleBg(14, if (on) C.PRIMARY_C else C.SURFACE); isClickable = true; isFocusable = true; isSelected = on
        contentDescription = name + if (on) ", dipilih" else ""
        val ink = if (on) C.ON_PRIMARY_C else C.TEXT
        add(ctx.tv(name, 15f, ink, true), w = 0, weight = 1f)
        if (on) add(ctx.icon(R.drawable.ic_check, ink, 18), w = dp(18), h = dp(18), side = 10)
        add(Sample(ctx, line, above), w = dp(112), h = dp(36))
        setOnClickListener { haptic(this); pick() }
        springPress(0.98f)
    }
}

/** Deretan warna bulat; yang terpilih bertanda centang. */
@SuppressLint("ViewConstructor")
internal class DotRow(ctx: Context, colors: List<Int>, private var on: Int, pick: (Int) -> Unit) : LinearLayout(ctx) {
    private val names = mapOf(0x000000 to "hitam", 0x5F6368 to "abu-abu", 0x1F3864 to "biru tua", 0x2F5496 to "biru", 0xC00000 to "merah", 0x0F7B3F to "hijau")
    private val dots: List<ImageView> = colors.mapIndexed { i, c ->
        ImageView(ctx).apply {
            background = ctx.shape(c or 0xFF000000.toInt(), 100); scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(10), dp(10), dp(10), dp(10)); setColorFilter(Color.WHITE); isClickable = true; isFocusable = true
            contentDescription = "Warna ${names[c] ?: "#%06X".format(c)}"
            setOnClickListener { if (on != i) { haptic(this); on = i; paint(); boing(0.7f); pick(i) } }
            springPress(0.86f)
        }
    }
    init { dots.forEachIndexed { i, d -> addView(d, LayoutParams(dp(40), dp(40)).apply { if (i > 0) marginStart = dp(12) }) }; paint() }
    private fun paint() { dots.forEachIndexed { i, d -> d.isSelected = i == on; if (i == on) d.setImageResource(R.drawable.ic_check) else d.setImageDrawable(null) } }
}

// =============================================================================================
// Letak nomor halaman
// =============================================================================================

/**
 * Halaman contoh yang disobek di tengah: tepi atas dan bawahnya tampil besar supaya keenam tempat nomor mudah diketuk.
 * Nomornya meluncur ke tempat baru, dengan tulisan yang benar-benar akan tercetak.
 */
@SuppressLint("ViewConstructor")
internal class PageNoPreview(ctx: Context) : ViewGroup(ctx) {
    var onPick: (foot: Boolean, side: Int) -> Unit = { _, _ -> }
    private var no = PageNo()
    private val den = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * resources.displayMetrics.scaledDensity; typeface = Fonts.label(ctx) }
    private val path = Path()
    private val names = listOf("kiri", "tengah", "kanan")
    private val spots = (0 until 6).map { i ->
        View(ctx).apply { background = ctx.rippleBg(10); isClickable = true; isFocusable = true; setOnClickListener { haptic(this); onPick(i >= 3, i % 3) } }.also { addView(it) }
    }
    /** Letak nomor yang tampil: 0..1 mendatar, 0 = kop, 1 = kaki; beranimasi. */
    private var px = 0.5f; private var py = 1f; private var tw = 0f
    private var words = ""; private var old = ""; private var mix = 1f
    private var anim: android.animation.ValueAnimator? = null

    init { setWillNotDraw(false) }

    fun set(n: PageNo, animate: Boolean) {
        no = n
        // halaman pertamanya disembunyikan: yang dicontohkan halaman kedua
        val t = PageNo.sample(n.pattern, n.fmt, if (n.skipFirst) n.start + 1 else n.start)
        if (t != words) { old = words; words = t; mix = 0f }
        val x1 = n.side / 2f; val y1 = if (n.foot) 1f else 0f; val w1 = text.measureText(t)
        spots.forEachIndexed { i, v -> val on = i == n.side + if (n.foot) 3 else 0; v.isSelected = on; v.contentDescription = (if (i >= 3) "Kaki halaman, " else "Kop halaman, ") + names[i % 3] + if (on) ", dipilih" else "" }
        anim?.cancel()
        if (!animate || !Motion.on() || width == 0) { px = x1; py = y1; tw = w1; mix = 1f; invalidate(); return }
        val x0 = px; val y0 = py; val w0 = tw; val m0 = mix
        anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.SPRING_SOFT_MS; interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val r = it.animatedValue as Float; val s = Motion.SPRING_SOFT.getInterpolation(r)
                px = x0 + (x1 - x0) * s; py = y0 + (y1 - y0) * s; tw = w0 + (w1 - w0) * s; mix = min(1f, m0 + r * 2.2f); invalidate()
            }
            start()
        }
    }

    private val edge get() = 12 * den
    private fun paperL() = width * 0.09f
    private fun paperR() = width * 0.91f
    private val zone get() = 46 * den
    private fun midY() = height / 2f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x0 = paperL(); val w = (paperR() - x0) / 3
        spots.forEachIndexed { i, v ->
            val m = 3 * den; val x = x0 + (i % 3) * w; val y = if (i < 3) edge else height - edge - zone
            v.layout((x + m).toInt(), (y + m).toInt(), (x + w - m).toInt(), (y + zone - m).toInt())
        }
    }

    override fun onDraw(c: Canvas) {
        val x0 = paperL(); val x1 = paperR(); val r = 8 * den; val cut = midY(); val gap = 7 * den
        paint.color = C.CANVAS; c.drawContinuousRect(0f, 0f, width.toFloat(), height.toFloat(), 18 * den, paint)
        // dua potong kertas dengan tepi sobekan bergelombang
        paint.color = Color.WHITE
        piece(x0, edge, x1, cut - gap, r, true); c.drawPath(path, paint)
        piece(x0, cut + gap, x1, height - edge, r, false); c.drawPath(path, paint)
        paint.color = 0xFFE6E9EF.toInt()
        val lx = x0 + 18 * den; val rx = x1 - 18 * den; val h = 4 * den
        var y = edge + zone + 2 * den
        while (y + h < cut - gap - 6 * den) { c.drawRoundRect(lx, y, rx, y + h, h / 2, h / 2, paint); y += 11 * den }
        y = height - edge - zone - 2 * den - h
        while (y > cut + gap + 6 * den) { c.drawRoundRect(lx, y, rx, y + h, h / 2, h / 2, paint); y -= 11 * den }
        // tempat lain yang bisa dipilih
        paint.color = 0xFFEFF1F6.toInt()
        for (i in 0 until 6) if (i != no.side + if (no.foot) 3 else 0) { val cx = at(i % 3 / 2f, 26 * den); val cy = if (i < 3) edge + zone / 2 else height - edge - zone / 2; c.drawRoundRect(cx, cy - 6 * den, cx + 26 * den, cy + 6 * den, 6 * den, 6 * den, paint) }
        // nomornya
        val w = tw + 16 * den; val nx = at(px, w); val cy = (edge + zone / 2) + (height - 2 * edge - zone) * py; val hh = 13 * den
        paint.color = (C.ACCENT and 0xFFFFFF) or 0x2E000000
        c.drawContinuousRect(nx, cy - hh, nx + w, cy + hh, hh, paint)
        val base = cy - (text.ascent() + text.descent()) / 2
        c.save(); c.clipRect(nx, cy - hh, nx + w, cy + hh)
        if (mix < 1f && old.isNotEmpty()) { text.color = Color.BLACK; text.alpha = (255 * (1f - mix)).toInt(); c.drawText(old, nx + w / 2 - text.measureText(old) / 2, base, text) }
        text.color = Color.BLACK; text.alpha = (255 * mix).toInt(); c.drawText(words, nx + w / 2 - text.measureText(words) / 2, base, text)
        c.restore()
    }
    /** Tepi kiri benda selebar [w] pada letak mendatar [f]: rata margin kiri, tengah, atau kanan. */
    private fun at(f: Float, w: Float): Float { val l = paperL() + 18 * den; val r = paperR() - 18 * den; return l + (r - l - w) * f }

    private fun piece(l: Float, t: Float, r: Float, b: Float, rad: Float, top: Boolean) {
        path.reset()
        val n = 14; val step = (r - l) / n; val amp = 2.4f * den
        if (top) {
            path.moveTo(l, b); path.lineTo(l, t + rad); path.quadTo(l, t, l + rad, t); path.lineTo(r - rad, t); path.quadTo(r, t, r, t + rad); path.lineTo(r, b)
            for (i in 0 until n) { val x = r - i * step; path.quadTo(x - step / 2, b + if (i % 2 == 0) amp else -amp, x - step, b) }
        } else {
            path.moveTo(r, t); path.lineTo(r, b - rad); path.quadTo(r, b, r - rad, b); path.lineTo(l + rad, b); path.quadTo(l, b, l, b - rad); path.lineTo(l, t)
            for (i in 0 until n) { val x = l + i * step; path.quadTo(x + step / 2, t + if (i % 2 == 0) amp else -amp, x + step, t) }
        }
        path.close()
    }
}

// =============================================================================================
// Kop surat
// =============================================================================================

/** Secarik kertas contoh yang isinya digambar dari benda sesungguhnya: yang terlihat di sini sama persis dengan hasilnya. */
@SuppressLint("ViewConstructor")
internal class PaperPeek(ctx: Context) : View(ctx) {
    private var paintIt: ((Canvas) -> Unit)? = null
    private var srcW = 1; private var srcH = 0; private var offX = 0; private var pale = 1f; private var more = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shownH = -1f; private var forW = 0
    private var anim: android.animation.ValueAnimator? = null
    private val den = resources.displayMetrics.density

    private fun scale(w: Int) = (w - 2 * PAD * den) / srcW
    private fun want(w: Int): Float = 2 * PAD * den + srcH * scale(w) + if (more) 0f else 20 * den

    /** Isi selebar [w] × [h] px mulai dari [left], sepekat [ink]. [cut]: isinya masih berlanjut, tepi bawahnya memudar. */
    fun show(w: Int, h: Int, left: Int, ink: Float, cut: Boolean, draw: (Canvas) -> Unit) {
        paintIt = draw; srcW = w.coerceAtLeast(1); srcH = h; offX = left; pale = ink; more = cut
        invalidate()
        if (width == 0) { requestLayout(); return }
        val to = want(width); val from = shownH
        anim?.cancel()
        if (!Motion.on()) { shownH = to; requestLayout(); return }
        if (kotlin.math.abs(from - to) < 1f) return
        anim = android.animation.ValueAnimator.ofFloat(from, to).apply { duration = Motion.MED; interpolator = Motion.STANDARD; addUpdateListener { shownH = it.animatedValue as Float; requestLayout() }; start() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w != forW && paintIt != null) { shownH = want(w); forW = w }
        setMeasuredDimension(w, (if (shownH < 0f) 120 * den else shownH).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = 14 * den
        paint.shader = null; paint.color = Color.WHITE; c.drawContinuousRect(0f, 0f, w, h, r, paint)
        val go = paintIt ?: return
        val k = scale(width); val m = PAD * den
        val n = c.save(); c.clipRect(0, 0, width, height)
        c.translate(m, m); c.scale(k, k); c.translate(-offX.toFloat(), 0f)
        if (pale < 1f) c.saveLayerAlpha(0f, 0f, (srcW + 2 * offX).toFloat(), srcH.toFloat(), (255 * pale).toInt())
        go(c)
        c.restoreToCount(n)
        if (more) {
            val y0 = h - 46 * den
            paint.shader = android.graphics.LinearGradient(0f, y0, 0f, h - 4 * den, 0x00FFFFFF, Color.WHITE, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(m, y0, w - m, h - 4 * den, paint); paint.shader = null
        } else {
            // awal isi dokumen sesudahnya
            paint.color = 0xFFE6E9EF.toInt(); val y = h - m - 8 * den
            c.drawRoundRect(m, y, w * 0.62f, y + 4 * den, 2 * den, 2 * den, paint)
        }
    }
    private companion object { const val PAD = 14f }
}

/** Kop surat yang pernah dipasang, tersimpan di ruang pribadi aplikasi supaya tidak perlu diketik ulang. */
internal object KopStore {
    private const val MOST = 12
    private fun dir(c: Context) = File(c.filesDir, "kop").apply { mkdirs() }

    fun load(c: Context): List<LetterHead> = try {
        val d = dir(c); val f = File(d, "kop.json")
        if (!f.isFile) emptyList() else JSONArray(f.readText()).let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                fun logo(k: String) = o.optJSONObject(k)?.let { g -> File(d, g.optString("file")).takeIf { it.isFile }?.let { LetterHead.Logo(it.readBytes(), it.extension, g.optInt("w", 1), g.optInt("h", 1)) } }
                LetterHead(o.optString("parent"), o.optString("name"), o.optString("address"), o.optString("contact"), logo("logo"), logo("logo2"), o.optInt("line", 3))
            }
        }
    } catch (_: Exception) { emptyList() }

    fun save(c: Context, list: List<LetterHead>) {
        try {
            val d = dir(c); val keep = hashSetOf("kop.json"); val arr = JSONArray()
            fun logo(g: LetterHead.Logo?): JSONObject? {
                if (g == null) return null
                val name = "logo_%08x_%d.%s".format(CRC32().apply { update(g.bytes) }.value, g.bytes.size, g.ext); val f = File(d, name)
                if (!f.isFile) { val t = File(d, "$name${Durable.PART}"); t.writeBytes(g.bytes); Durable.commit(t, f) }
                keep.add(name)
                return JSONObject().put("file", name).put("w", g.w).put("h", g.h)
            }
            for (l in list.take(MOST)) arr.put(JSONObject().put("parent", l.parent).put("name", l.name).put("address", l.address).put("contact", l.contact).put("line", l.line)
                .also { o -> logo(l.logo)?.let { o.put("logo", it) }; logo(l.logo2)?.let { o.put("logo2", it) } })
            val t = File(d, "kop.json${Durable.PART}"); t.writeText(arr.toString()); Durable.commit(t, File(d, "kop.json"))
            d.listFiles()?.forEach { if (it.name !in keep) it.delete() }
        } catch (_: Exception) {}
    }

    /** [l] menjadi yang teratas; yang bernama sama diganti. */
    fun merged(list: List<LetterHead>, l: LetterHead): List<LetterHead> = listOf(l) + list.filter { it.title != l.title }
}

/** Lembar kop surat: identitas organisasi diisi sekali, contohnya hidup di atasnya, lalu dipasang di halaman pertama atau semua halaman. */
internal class KopLetterSheet(private val a: DocEditorActivity, private val done: (LetterHead, Boolean) -> Unit) {
    private var l = draft ?: LetterHead()
    private var saved: List<LetterHead> = emptyList()
    private var firstOnly = true
    private lateinit var paper: PaperPeek
    private lateinit var kept: LinearLayout
    private lateinit var keptBox: View
    private val fields = ArrayList<EditText>()
    private val slots = ArrayList<LogoSlot>()
    private lateinit var lines: View
    private var filling = false
    private val again = Runnable { preview() }

    fun show() {
        val dialog = a.sheet { body, dismiss -> build(body, dismiss) }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        Perf.io.execute { val list = KopStore.load(a.applicationContext); a.runOnUiThread { if (!a.isFinishing) { saved = list; if (draft == null && l.empty) list.firstOrNull()?.let { put(it) }; paintSaved() } } }
    }

    private fun change(n: LetterHead) { l = n; draft = n; paper.removeCallbacks(again); paper.postDelayed(again, 60) }

    private fun build(body: LinearLayout, dismiss: () -> Unit) {
        a.sheetHeader(body, R.drawable.ic_letterhead, C.ACCENT, C.BLUE_BG, "Kop Surat", "Diisi sekali, tersimpan untuk surat berikutnya", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        paper = PaperPeek(a)
        pad.add(paper)
        kept = a.hbox()
        keptBox = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; addView(kept); visibility = View.GONE }
        pad.add(keptBox, top = 14)
        fun input(label: String, hint: String, get: () -> String, max: Int = 1, set: (String) -> LetterHead) {
            pad.add(a.tv(label, 13f, C.MUTED, true), top = if (fields.isEmpty()) 16 else 12)
            pad.add(a.field(hint).apply {
                setText(get()); contentDescription = label
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or if (max > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
                if (max > 1) maxLines = max
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) { if (!filling) change(set(s?.toString().orEmpty())) }
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, n: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                })
                fields.add(this)
            }, top = 6)
        }
        input("Nama organisasi", "Contoh: Karang Taruna Harapan", { l.name }) { l.copy(name = it) }
        input("Induk organisasi", "Boleh dikosongkan", { l.parent }) { l.copy(parent = it) }
        input("Alamat", "Jalan, kelurahan, kota, kode pos", { l.address }, 3) { l.copy(address = it) }
        input("Kontak", "Telepon, email, atau web", { l.contact }, 2) { l.copy(contact = it) }
        pad.add(a.tv("Logo", 13f, C.MUTED, true), top = 16)
        pad.add(a.hbox().apply {
            for (right in listOf(false, true)) add(LogoSlot(right).also { slots.add(it) }.view, w = 0, h = a.dp(84), weight = 1f, side = 0).also { if (right) (getChildAt(1).layoutParams as LinearLayout.LayoutParams).marginStart = a.dp(10) }
        }, top = 6)
        pad.add(a.tv("Garis di bawah kop", 13f, C.MUTED, true), top = 16)
        val lineBox = FrameLayout(a); lines = lineBox
        fun seg() { lineBox.removeAllViews(); lineBox.addView(a.segmented(listOf("Tanpa", "Tipis", "Tebal", "Ganda"), l.line.coerceIn(0, 3)) { change(l.copy(line = it)) }, FrameLayout.LayoutParams(-1, -2)) }
        seg(); reline = ::seg
        pad.add(lineBox, top = 6)
        pad.add(a.tv("Tampil di", 13f, C.MUTED, true), top = 16)
        pad.add(a.segmented(listOf("Halaman pertama", "Semua halaman"), if (firstOnly) 0 else 1) { firstOnly = it == 0 }, top = 6)
        if (listOf(KopSlot.HEAD, KopSlot.HEAD_FIRST).any { a.book.storyAt(0, it)?.blank == false })
            pad.add(a.tv("Kop yang sekarang ada di dokumen ini akan diganti. Bisa diurungkan.", 13f, C.MUTED), top = 12)
        pad.add(a.btn("Pasang kop surat", true, C.PRIMARY, R.drawable.ic_check) {
            if (l.empty) { fields[0].shake(); fields[0].requestFocus(); return@btn }
            val use = l; draft = null
            val list = KopStore.merged(saved, use); val app = a.applicationContext
            Perf.io.execute { KopStore.save(app, list) }
            dismiss(); done(use, firstOnly)
        }, top = 18)
        body.add(pad)
        preview()
    }
    private var reline: () -> Unit = {}

    /** Isi lembar dengan kop [n] yang tersimpan. */
    private fun put(n: LetterHead) {
        l = n; draft = null; filling = true
        listOf(n.name, n.parent, n.address, n.contact).forEachIndexed { i, s -> if (fields[i].text.toString() != s) fields[i].setText(s) }
        filling = false
        slots.forEach { it.paint() }; reline(); preview()
    }

    private fun paintSaved() {
        if (saved.isEmpty()) { keptBox.visibility = View.GONE; return }
        kept.removeAllViews()
        fun chip(s: String, on: Boolean, icon: Int = 0, tap: () -> Unit) = kept.add(a.filterChip(s, on, icon, tap), w = -2, side = 0).also { kept.getChildAt(kept.childCount - 1).let { v -> (v.layoutParams as LinearLayout.LayoutParams).marginEnd = a.dp(8) } }
        val now = saved.firstOrNull { it == l }
        for (s in saved) chip(s.title.let { if (it.length > 28) it.take(27) + "…" else it }, s === now) { put(s); paintSaved() }
        chip("Kop baru", false, R.drawable.ic_plus) { put(LetterHead()); paintSaved(); fields[0].requestFocus() }
        if (now != null) chip("Hapus dari daftar", false, R.drawable.ic_trash) {
            saved = saved.filter { it !== now }; val list = saved; val app = a.applicationContext
            Perf.io.execute { KopStore.save(app, list) }
            put(LetterHead()); paintSaved(); a.toast("Dihapus dari daftar. Dokumen yang memakainya tidak berubah.")
        }
        if (keptBox.visibility != View.VISIBLE) keptBox.showIf(true)
    }

    private fun preview() {
        if (a.isFinishing) return
        val sample = l.empty
        a.kop.loose(if (sample) LetterHead("", "NAMA ORGANISASI", "Jalan, kelurahan, kota, kode pos", "Telepon · Email · Web", null, null, l.line) else l) { f -> f.box.let { b -> paper.show(b.width - b.paddingLeft - b.paddingRight, f.measuredHeight, b.paddingLeft, if (sample) 0.32f else 1f, false) { f.draw(it) } } }
    }

    private inner class LogoSlot(val right: Boolean) {
        private val name = if (right) "Logo kanan" else "Logo kiri"
        private val pic = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        private val add = a.hbox(Gravity.CENTER).apply { add(a.icon(R.drawable.ic_img_add, C.ACCENT, 20), w = a.dp(20), h = a.dp(20)); add(a.tv(name, 14f, C.TEXT, true), w = -2, side = 8); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        private val off = a.navCircle(R.drawable.ic_close, "Lepas ${name.lowercase()}") { set(null) }
        val view = FrameLayout(a).apply {
            isClickable = true; isFocusable = true
            addView(pic, FrameLayout.LayoutParams(-1, -1).apply { setMargins(a.dp(10), a.dp(10), a.dp(10), a.dp(10)) })
            addView(add, FrameLayout.LayoutParams(-1, -1))
            addView(off, FrameLayout.LayoutParams(a.dp(36), a.dp(36), Gravity.TOP or Gravity.END).apply { setMargins(0, a.dp(6), a.dp(6), 0) })
            setOnClickListener { a.pickPicture { im -> set(LetterHead.Logo(im.bytes, im.ext, im.wPx, im.hPx)) } }
            springPress(0.97f)
        }
        private fun now() = if (right) l.logo2 else l.logo
        private fun set(g: LetterHead.Logo?) { change(if (right) l.copy(logo2 = g) else l.copy(logo = g)); paint(); if (g != null) pic.boing(0.8f) }
        fun paint() {
            val g = now()
            add.visibility = if (g == null) View.VISIBLE else View.GONE; off.visibility = if (g == null) View.GONE else View.VISIBLE
            view.background = a.rippleBg(16, if (g == null) C.SURFACE else Color.WHITE)
            view.contentDescription = if (g == null) "Tambah ${name.lowercase()}" else "$name, ketuk untuk mengganti"
            pic.setImageDrawable(null)
            if (g != null) Perf.io.execute { val b: Bitmap? = try { OfficeBitmap.decode(g.bytes, 300) } catch (_: Throwable) { null }; a.runOnUiThread { if (now() === g) pic.setImageBitmap(b) } }
        }
        init { paint() }
    }

    private companion object {
        /** Isian yang belum dipasang; lembarnya tertutup tanpa sengaja tidak membuang ketikan. */
        var draft: LetterHead? = null
    }
}
