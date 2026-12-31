package cloud.depup.office

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.max
import kotlin.math.min

/** Kertas kecil bersudut halus yang isinya tergambar berurutan ([play]); dasar gambar contoh format bersyarat. */
@SuppressLint("ViewConstructor")
internal abstract class RulePaper(ctx: Context, private val round: Int) : View(ctx) {
    protected val p = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    protected val den = resources.displayMetrics.density
    private val clip = Path(); private var t = 1f; private var anim: ValueAnimator? = null
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Digambar ulang dari awal: bilahnya memanjang, warnanya menyala satu per satu. */
    fun play(delay: Long = 0L) {
        anim?.cancel(); if (!Motion.on()) { t = 1f; return }
        t = 0f; invalidate()
        anim = ValueAnimator.ofFloat(0f, 1f).apply { startDelay = delay; duration = 620L; interpolator = null; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.cancel(); t = 1f }

    /** Kemajuan bagian ke-[i] dari [n]; tiap bagian mulai sedikit setelah yang sebelumnya. */
    protected fun part(i: Int, n: Int): Float { if (t >= 1f) return 1f; val d = 0.55f / max(1, n); return Motion.ENTER.getInterpolation(((t - i * d) / (1f - (n - 1) * d)).coerceIn(0f, 1f)) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { clip.rewind(); clip.addContinuousRect(0f, 0f, w.toFloat(), h.toFloat(), round * den) }
    /** Tanpa kertas putihnya: digambar langsung di atas alasnya. */
    protected open val bare get() = false
    final override fun onDraw(c: Canvas) { if (width == 0 || height == 0) return; c.save(); c.clipPath(clip); if (!bare) c.drawColor(PAPER); paper(c, width.toFloat(), height.toFloat()); c.restore() }
    protected abstract fun paper(c: Canvas, w: Float, h: Float)

    /** Teks [s] di tengah (x, y) dengan gaya [l]. */
    protected fun word(c: Canvas, s: String, x: Float, y: Float, size: Float, l: RuleLook, color: Int, alpha: Float = 1f) {
        ink.typeface = if (l.bold == true) Fonts.head(context) else Fonts.body(context); ink.textSkewX = if (l.italic == true) -0.22f else 0f; ink.isUnderlineText = l.underline == true; ink.isStrikeThruText = l.strike == true
        ink.textSize = size; ink.color = color; ink.alpha = (255 * alpha).toInt(); c.drawText(s, x, y - (ink.descent() + ink.ascent()) / 2, ink)
    }

    companion object { const val PAPER = 0xFFFFFFFF.toInt(); const val INK = 0xFF202124.toInt(); const val DIM = 0xFF6B6F76.toInt(); const val RULE = 0xFFE7E9EC.toInt() }
}

/** Gambar kecil sebuah aturan: bilah, skala warna, ikon, atau contoh tulisan dengan gayanya. */
@SuppressLint("ViewConstructor")
internal class RuleThumb(ctx: Context, private val art: RulePaint, rule: SheetRule, round: Int = 9, /** Mengisi seluruh [PickTile]: bilah dan ikonnya di atas warna alasnya. */ private val tile: Boolean = false) : RulePaper(ctx, round) {
    override val bare get() = tile && (rule.kind == RuleKind.BAR || rule.kind == RuleKind.ICONS)
    var rule: SheetRule = rule
        set(v) { if (field !== v) { field = v; invalidate() } }

    override fun paper(c: Canvas, w: Float, h: Float) {
        val r = rule
        when (r.kind) {
            RuleKind.BAR -> { val b = r.bar ?: return; val m = (if (tile) 9 else 4) * den; val bh = (h - 2 * m) / 4
                for (i in 0..3) { val k = LONG[i] * part(i, 4); art.bar(c, m, m + i * bh, w - 2 * m, bh, den, RuleHit(RuleLook.NONE, RuleHit.Bar(b.color, b.border, b.gradient, if (b.back) 1 - k else 0f, if (b.back) 1f else k, -1f, 0, b.back), -1, true), null) } }
            RuleKind.SCALE -> { val l = r.colors; if (l.isEmpty()) return; val cw = w / 4; val ch = h / 3
                for (y in 0..2) for (x in 0..3) { val i = y * 4 + x; val v = 1.0 - (y + x * 0.5) / 3.5; val at = v * (l.size - 1); val a = min(at.toInt(), l.size - 1); p.color = RuleRun.mix(l[a], l[min(a + 1, l.size - 1)], at - a); p.alpha = (255 * part(i, 12)).toInt(); c.drawRect(x * cw, y * ch, (x + 1) * cw + 0.5f, (y + 1) * ch + 0.5f, p) } }
            RuleKind.ICONS -> { val g = glyphs(r); if (g.isEmpty()) return; val m = (if (tile) 9 else 5) * den; val gap = (if (g.size > 3) 2 else 4) * den; val s = min(if (tile) 19 * den else h * 0.46f, (w - 2 * m - gap * (g.size - 1)) / g.size); var x = (w - s * g.size - gap * (g.size - 1)) / 2
                for ((i, k) in g.withIndex()) { val q = part(i, g.size); art.stamp(c, k, x, (h - s) / 2, s, 0.4f + 0.6f * q, min(1f, q * 1.6f)); x += s + gap } }
            else -> { val l = r.look; if (l.fill != 0) c.drawColor(l.fill); val q = part(0, 1); word(c, "Aa", w / 2, h / 2, min(h * 0.44f, 17 * den), if (l.bold == null) l.copy(bold = true) else l, if (l.color != 0) l.color else INK, q)
                // garis tepi sel milik aturannya ikut terlihat
                fun edge(b: Int, x0: Float, y0: Float, x1: Float, y1: Float) { if (b == RuleLook.KEEP || b == 0) return; p.color = Border.rgb(b) or 0xFF000000.toInt(); c.drawRect(x0, y0, x1, y1, p) }
                val z = 2 * den; edge(l.bL, 0f, 0f, z, h); edge(l.bR, w - z, 0f, w, h); edge(l.bT, 0f, 0f, w, z); edge(l.bB, 0f, h - z, w, h) }
        }
    }

    companion object {
        private val LONG = floatArrayOf(0.94f, 0.56f, 0.78f, 0.32f)
        /** Ikon-ikon aturan [r] dari batas terendah ke tertinggi, sudah dibalik bila aturannya terbalik. */
        fun glyphs(r: SheetRule): List<Int> = r.glyphs ?: RuleGlyphs.of(r.icons)?.glyphs?.toList()?.let { if (r.reverse) it.reversed() else it }.orEmpty()
    }
}

/** Satu ikon format bersyarat; -2 dan -3 = bilah pendek dan panjang berwarna [color]. */
@SuppressLint("ViewConstructor")
internal class RuleGlyph(ctx: Context, private val art: RulePaint, private val glyph: Int, private val color: Int = 0) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (glyph >= 0) { val s = min(w, h); art.stamp(c, glyph, (w - s) / 2, (h - s) / 2, s); return }
        val t = 12 * resources.displayMetrics.density; val r = t * 0.3f; val y = (h - t) / 2; val x = w * 0.08f; p.color = C.SURFACE2; c.drawContinuousRect(x, y, w - x, y + t, r, p)
        p.color = color; c.drawContinuousRect(x, y, x + (w - 2 * x) * (if (glyph == -2) 0.28f else 1f), y + t, r, p)
    }
}

/** Tabel mini berisi [words]; sel ke-[hits] terkena syaratnya dan menyala berurutan. */
@SuppressLint("ViewConstructor")
internal class RuleArt(ctx: Context, private val words: List<String>, private val cols: Int, private val hits: Set<Int>, private val look: RuleLook, round: Int = 10) : RulePaper(ctx, round) {
    override fun paper(c: Canvas, w: Float, h: Float) {
        val rows = (words.size + cols - 1) / cols; val cw = w / cols; val ch = h / rows; var n = 0
        for ((i, s) in words.withIndex()) {
            val x = i % cols * cw; val y = i / cols * ch; val on = i in hits; val q = if (on) part(n++, hits.size) else 0f
            if (on && look.fill != 0) { p.color = look.fill; p.alpha = (255 * q).toInt(); c.drawRect(x, y, x + cw, y + ch, p) }
            if (s.isNotEmpty()) word(c, s, x + cw / 2, y + ch / 2, min(ch * 0.62f, 11.5f * den), if (on && q > 0.5f) look else RuleLook.NONE, if (on && look.color != 0) RuleRun.mix(DIM, look.color, q.toDouble()) else DIM)
        }
        p.color = RULE; for (i in 1 until rows) c.drawRect(0f, i * ch - 0.5f, w, i * ch + 0.5f, p); for (i in 1 until cols) c.drawRect(i * cw - 0.5f, 0f, i * cw + 0.5f, h, p)
    }
}

/**
 * Beberapa sel sungguhan dari rentang yang sedang diatur, dengan hasil aturannya sekarang. Tetap tampak saat papan ketik
 * terbuka dan kisi di belakangnya tertutup; peralihan warna, bilah, dan ikonnya sama dengan di kisi.
 */
@SuppressLint("ViewConstructor")
internal class RuleStrip(ctx: Context, private val from: Source) : View(ctx) {
    interface Source {
        fun text(r: Int, c: Int): String
        fun textAs(r: Int, c: Int, fmt: String): String
        fun look(r: Int, c: Int): CellStyle
        fun numeric(r: Int, c: Int): Boolean
        fun run(): RuleRun?
    }
    private val paint = RulePaint(ctx); private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path(); private val den = resources.displayMetrics.density
    private var cells: List<Long> = emptyList(); private var slide = 1f; private var anim: ValueAnimator? = null
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Sel yang dicontohkan; yang baru masuk dari bawah. */
    fun show(l: List<Long>) {
        if (l == cells) { invalidate(); return }
        val first = cells.isEmpty(); cells = l; paint.forget(); anim?.cancel(); slide = 1f
        if (!first && Motion.on() && isAttachedToWindow) { slide = 0f; anim = ValueAnimator.ofFloat(0f, 1f).apply { duration = Motion.MED; interpolator = Motion.ENTER; addUpdateListener { slide = it.animatedValue as Float; invalidate() }; start() } }
        invalidate()
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.cancel(); slide = 1f }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { clip.rewind(); clip.addContinuousRect(0f, 0f, w.toFloat(), h.toFloat(), 14 * den) }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w <= 0f || h <= 0f) return
        c.save(); c.clipPath(clip); c.drawColor(RulePaper.PAPER)
        if (cells.isEmpty()) {
            ink.typeface = Fonts.body(context); ink.textSize = 13.5f * den; ink.color = RulePaper.DIM; ink.textSkewX = 0f; ink.isUnderlineText = false; ink.isStrikeThruText = false; ink.textAlign = Paint.Align.CENTER
            c.drawText("Rentang ini masih kosong", w / 2, h / 2 - (ink.ascent() + ink.descent()) / 2, ink); c.restore(); return
        }
        val run = from.run(); run?.frame(3f); paint.begin(true); val cells = fitting(run, w)
        for ((i, k) in cells.withIndex()) paint.follow(k, run?.at((k shr 32).toInt(), k.toInt()) ?: RuleHit.NONE, i)
        val cw = w / cells.size; val dy = (1 - slide) * h * 0.4f
        for ((i, k) in cells.withIndex()) cell(c, (k shr 32).toInt(), k.toInt(), paint.hit(k) ?: RuleHit.NONE, paint.fade(k), i * cw, cw, h, dy)
        p.color = RulePaper.RULE; for (i in 1 until cells.size) c.drawRect(i * cw - den / 2, 0f, i * cw + den / 2, h, p)
        c.restore(); if (paint.end() or (run?.waiting == true)) postInvalidateOnAnimation()
    }

    private var few: List<Long> = emptyList(); private var fewOf: List<Long>? = null; private var fewIcon = false
    /** Lima sel, atau kurang bila tulisannya tidak akan terbaca di kolom selebar itu; yang pertama dan terakhir selalu ada. */
    private fun fitting(run: RuleRun?, w: Float): List<Long> {
        val icon = cells.any { k -> run != null && run.at((k shr 32).toInt(), k.toInt()).let { it.icon >= 0 && it.show } }; if (fewOf === cells && icon == fewIcon) return few
        ink.typeface = Fonts.body(context); ink.textSize = 11.5f * den; ink.textSkewX = 0f; val need = (cells.maxOfOrNull { ink.measureText(from.text((it shr 32).toInt(), it.toInt())) } ?: 0f) + (if (icon) 23 * den else 0f) + 9 * den
        val n = min(cells.size, max(3, (w / need).toInt())); few = if (n >= cells.size) cells else List(n) { cells[it * (cells.size - 1) / (n - 1)] }; fewOf = cells; fewIcon = icon; return few
    }

    private fun cell(c: Canvas, r: Int, k: Int, hit: RuleHit, f: RulePaint.Fade?, x: Float, w: Float, h: Float, dy: Float) {
        val own = from.look(r, k); val st = f?.style(own) ?: hit.on(own); val fill = f?.fill(own) ?: st.fill
        if (fill != 0) { p.color = fill; c.drawRect(x, 0f, x + w, h, p) }
        if (hit.bar != null || f != null) paint.bar(c, x, 0f, w, h, den, hit, f)
        val s = 17 * den; val num = from.numeric(r, k); val iconed = hit.icon >= 0 || f != null && f.from.icon >= 0
        if (iconed) paint.icon(c, if (hit.show) x + 5 * den else x + (w - s) / 2, (h - s) / 2 + dy, s, hit, f)
        if (!hit.show && num) return
        val t = if (hit.look.fmt.isNotEmpty() && num) from.textAs(r, k, hit.look.fmt) else from.text(r, k); if (t.isEmpty()) return
        val left = if (iconed) s + 6 * den else 0f; val room = w - left - 9 * den; if (room <= 0f) return
        ink.typeface = if (st.bold) Fonts.head(context) else Fonts.body(context); ink.textSkewX = if (st.italic) -0.22f else 0f; ink.isUnderlineText = st.underline; ink.isStrikeThruText = st.strike; ink.textAlign = Paint.Align.LEFT
        ink.color = f?.color(own) ?: if (st.color != 0) st.color else RulePaper.INK; ink.textSize = 14 * den
        var tw = ink.measureText(t); if (tw > room) { ink.textSize = max(9.5f * den, 14 * den * room / tw * 0.985f); tw = ink.measureText(t) }
        val shown = if (tw > room + 0.5f) TextUtils.ellipsize(t, ink, room, TextUtils.TruncateAt.END).toString().also { tw = ink.measureText(it) } else t
        ink.alpha = (ink.alpha * slide).toInt()
        c.drawText(shown, if (num) x + w - 5 * den - tw else x + left + (w - left - tw) / 2, h / 2 - (ink.ascent() + ink.descent()) / 2 + dy, ink)
    }
}

/** Jalankan [f] sekali, segera setelah ukuran dan letak isinya diketahui. */
internal fun View.onceLaid(f: () -> Unit) {
    if (isLaidOut && width > 0 && !isLayoutRequested) { f(); return }
    addOnLayoutChangeListener(object : View.OnLayoutChangeListener { override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) { if (r - l > 0) { removeOnLayoutChangeListener(this); f() } } })
}

/** Dua isian dalam satu baris: yang kedua masuk dari kanan saat dibutuhkan ([split]), yang pertama memberi tempat. */
@SuppressLint("ViewConstructor")
internal class SplitRow(ctx: Context, private val a: View, private val b: View, private val gap: Int, private var two: Boolean) : ViewGroup(ctx) {
    private var t = if (two) 1f else 0f; private var anim: ValueAnimator? = null
    init { addView(a); addView(b); b.visibility = if (two) VISIBLE else INVISIBLE; clipChildren = false }

    fun split(on: Boolean) {
        if (on == two) return
        two = on; b.visibility = VISIBLE; anim?.cancel(); val to = if (on) 1f else 0f
        fun end() { t = to; b.visibility = if (on) VISIBLE else INVISIBLE; b.alpha = 1f; requestLayout() }
        if (!Motion.on() || !isAttachedToWindow) { end(); return }
        anim = ValueAnimator.ofFloat(t, to).apply {
            duration = Motion.MED + 40L; interpolator = Motion.STANDARD; addUpdateListener { t = it.animatedValue as Float; b.alpha = t; requestLayout() }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(x: android.animation.Animator) { if (two == on && t == to) end() } }); start()
        }
    }
    private fun half(w: Int) = (w - gap) / 2
    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val un = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED); val h = half(w)
        a.measure(MeasureSpec.makeMeasureSpec(w - ((w - h) * t).toInt(), MeasureSpec.EXACTLY), un); b.measure(MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY), un)
        setMeasuredDimension(w, max(a.measuredHeight, b.measuredHeight))
    }
    override fun onLayout(ch: Boolean, l: Int, o: Int, r: Int, z: Int) { a.layout(0, 0, a.measuredWidth, a.measuredHeight); val x = a.measuredWidth + gap; b.layout(x, 0, x + b.measuredWidth, b.measuredHeight) }
}

/** Bulatan warna di dalam cekungan abu, supaya putih pun terlihat di atas kartu putih; 0 = belum berwarna. */
@SuppressLint("ViewConstructor")
internal class ColorWell(ctx: Context, color: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private var from = color; private var t = 1f; private var anim: ValueAnimator? = null
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    var color: Int = color
        set(v) {
            if (field == v) return
            from = if (field == 0) v else field; field = v; anim?.cancel(); t = 1f
            if (Motion.on() && isAttachedToWindow) { t = 0f; anim = ValueAnimator.ofFloat(0f, 1f).apply { duration = Motion.MED; interpolator = Motion.STANDARD; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() } }
            invalidate()
        }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.cancel(); t = 1f }
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = height / 2f; val r = min(x, y); p.color = C.SURFACE3; c.drawCircle(x, y, r, p); if (color == 0) { p.color = C.SURFACE; c.drawCircle(x, y, r * 0.8f, p); return }
        p.color = RuleRun.mix(from, color, t.toDouble()); c.drawCircle(x, y, r * 0.8f, p)
    }
}

/** Contoh yang bisa dipilih: [art] memenuhi alasnya; yang terpilih alasnya berwarna dan bertanda centang. */
@SuppressLint("ViewConstructor")
internal class PickTile(ctx: Context, val art: View, wDp: Int, hDp: Int, name: String, pick: (PickTile) -> Unit) : FrameLayout(ctx) {
    private val side = if (wDp < 60) 15 else 18
    private val tick = ImageView(ctx).apply { setImageResource(R.drawable.ic_check); setColorFilter(C.ON_TEAL); background = ctx.shape(C.TEAL, 100); setPadding(dp(3), dp(3), dp(3), dp(3)); visibility = GONE; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    init {
        background = ctx.shape(C.SURFACE, 14); setTag(R.id.fill_color, C.SURFACE); isClickable = true; isFocusable = true; contentDescription = name
        addView(art, LayoutParams(dp(wDp), dp(hDp))); addView(tick, LayoutParams(dp(side), dp(side), Gravity.END or Gravity.BOTTOM).apply { val m = dp(if (side < 18) 3 else 4); setMargins(0, 0, m, m) })
        setOnClickListener { haptic(this); pick(this) }; springPress(0.93f)
    }
    var on = false
        set(v) { if (field == v) return; field = v; isSelected = v; fillTo(if (v) C.TEAL_SOFT else C.SURFACE, 14); tick.animate().cancel(); tick.visibility = if (v) VISIBLE else GONE; if (v) tick.boing(0.3f) }
}
