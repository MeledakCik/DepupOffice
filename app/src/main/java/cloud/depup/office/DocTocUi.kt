package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Blok yang boleh dipotong antarbaris di batas lembar, seperti daftar isi yang panjang. */
interface Splits {
    /** Tinggi baris pertamanya: kurang dari ini, seluruh blok dimulai di lembar berikutnya. */
    val least: Int
    /** Jarak sesudah baris terakhirnya, sudah termasuk di tingginya. */
    val tail: Int
    /**
     * Susun baris-barisnya; [room] = sisa lembar ini (px). [next] membuka lembar berikutnya dan mengembalikan jarak dari
     * batas lembar ini ke area tulis lembar itu, serta tinggi areanya. Hasilnya tinggi seluruh blok termasuk loncatannya.
     */
    fun split(room: Int, next: () -> IntArray): Int
}

/**
 * Daftar isi di editor: satu blok yang barisnya mengikuti judul-judul dokumen, dengan titik-titik dan nomor halaman rata
 * kanan. Barisnya bisa berlanjut ke lembar berikutnya; baris yang berpindah meluncur dan nomor yang berubah bergulir.
 */
@SuppressLint("ViewConstructor")
internal class TocView(ctx: Context, private val look: (Int) -> Look, /** Jarak (px) dari nomor judul ke judulnya untuk tiap tingkat. */ private val gaps: (List<TocEntry>) -> IntArray, private val rule: SpaceRule = SpaceRule()) : View(ctx), Splits {
    /** Rupa satu tingkat, dari gaya "toc N" dokumen. */
    class Look(val paint: TextPaint, val left: Int, val right: Int, val before: Int, val after: Int, val line: Float)

    private class Row(val e: TocEntry, val k: Look, val text: StaticLayout, val x: Int, val pageW: Float) {
        var y = 0; var h = 0
        /** Letak & nomor sebelum perubahan terakhir; NaN = baris baru. */
        var fromY = Float.NaN; var fromPage = e.page
    }

    private var entries: List<TocEntry> = emptyList()
    private var spec = TocSpec()
    private var rows: List<Row> = emptyList()
    private var forW = -1
    private var t = 1f
    private var anim: android.animation.ValueAnimator? = null
    private var hot = -1; private var heat = 0f
    private val den = resources.displayMetrics.density
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    var onRow: (Int, RectF) -> Unit = { _, _ -> }

    val size get() = rows.size
    val note = "Belum ada judul di dokumen ini. Beri gaya Judul 1 pada sebuah baris, dan daftarnya terisi sendiri."

    fun show(list: List<TocEntry>, s: TocSpec, animate: Boolean) {
        val same = list.size == rows.size && list.size == entries.size && s == spec && list.indices.all { list[it].sameText(entries[it]) && list[it].page.length == entries[it].page.length }
        val was = rows; val old = was.associateBy { it.e.place.ifEmpty { it.e.title } }
        entries = list; spec = s
        if (forW > 0) build(forW)
        rows.forEachIndexed { i, r ->
            // hanya nomornya yang berganti: letak barisnya tetap, tidak perlu ditata ulang
            val o = if (same) was[i] else old[r.e.place.ifEmpty { r.e.title }] ?: return@forEachIndexed
            r.fromY = o.y.toFloat(); r.fromPage = o.e.page; if (same) { r.y = o.y; r.h = o.h }
        }
        if (!same) requestLayout()
        a11y.invalidateRoot()
        anim?.cancel(); t = 1f
        if (animate && Motion.on() && isAttachedToWindow && rows.isNotEmpty()) {
            t = 0f
            anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply { duration = Motion.SPRING_SOFT_MS; interpolator = Motion.STANDARD; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
        }
        invalidate()
    }

    private fun build(w: Int) {
        forW = w
        val keep = rows.associateBy { Triple(it.e.level, it.e.num, it.e.title) }; val gap = gaps(entries)
        // huruf yang lebih lebar dari perkiraan: kolomnya melebar untuk seluruh tingkat itu
        for (e in entries) if (e.num.isNotEmpty()) look(e.level).paint.let { p -> gap[e.level] = max(gap[e.level], (p.measureText(e.num) + p.textSize * 0.4f).roundToInt()) }
        rows = entries.map { e ->
            val k = look(e.level)
            val x = k.left + if (e.num.isEmpty()) 0 else gap[e.level]
            val pw = if (spec.pages) k.paint.measureText(e.page) else 0f
            val room = (w - x - k.right - if (spec.pages) max(k.paint.textSize * 2.2f, pw + k.paint.textSize) else 0f).toInt().coerceAtLeast(40)
            val had = keep[Triple(e.level, e.num, e.title)]?.takeIf { it.k === k && it.text.width == room }?.text
            val fm = k.paint.fontMetrics
            Row(e, k, had ?: StaticLayout.Builder.obtain(e.title, 0, e.title.length, k.paint, room).setIncludePad(false).setLineSpacing(k.line - (fm.descent - fm.ascent), 1f).build(), x, pw)
        }
        for (r in rows) r.h = (r.k.line * r.text.lineCount).roundToInt()
    }

    private val empty by lazy(LazyThreadSafetyMode.NONE) { TextPaint(look(1).paint).apply { color = 0xFF80868B.toInt() } }
    private var emptyText: StaticLayout? = null

    override val least get() = rows.firstOrNull()?.h ?: 0
    override val tail get() = rows.lastOrNull()?.k?.after ?: 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w != forW) build(w)
        if (rows.isEmpty()) emptyText = StaticLayout.Builder.obtain(note, 0, note.length, empty, w.coerceAtLeast(40)).setIncludePad(false).build()
        setMeasuredDimension(w, split(Int.MAX_VALUE / 4) { intArrayOf(0, Int.MAX_VALUE / 4) })
    }

    override fun split(room: Int, next: () -> IntArray): Int {
        if (rows.isEmpty()) return (emptyText?.height ?: 0).coerceAtLeast(1).also { setMeasuredDimension(measuredWidth, it) }
        var y = 0; var end = room; var last: Row? = null
        for (r in rows) {
            val from = y + (last?.let { rule.gap(it.k.after, r.k.before) - it.k.after } ?: 0)
            if (from + r.h > end && last != null) { val (jump, h) = next(); y = end + jump; end = y + h; r.y = y } else r.y = from
            y = r.y + r.h + r.k.after; last = r
        }
        // jarak sesudah baris terakhir ikut dihitung, tetapi tidak mendorong ke lembar baru
        y = min(y, max(end, rows.last().let { it.y + it.h }))
        if (y != measuredHeight) setMeasuredDimension(measuredWidth, y)
        return y
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        if (rows.isEmpty()) { emptyText?.draw(c); return }
        if (heat > 0.01f) rows.getOrNull(hot)?.let { r ->
            wash.color = (C.ACCENT and 0xFFFFFF) or ((36 * heat).toInt() shl 24); val m = 4 * den
            c.drawContinuousRect(-m, r.y - m / 2, w + m, r.y + r.h + m / 2, 5 * den, wash)
        }
        for (r in rows) {
            val fresh = r.fromY.isNaN() && t < 1f
            val y = if (fresh || t >= 1f) r.y.toFloat() else r.fromY + (r.y - r.fromY) * t
            if (c.quickReject(0f, y, w, y + r.h)) continue
            val p = r.k.paint; val a0 = p.alpha
            if (fresh) p.alpha = (a0 * t).toInt()
            val last = r.text.lineCount - 1; val base = y + r.text.getLineBaseline(last)
            if (r.e.num.isNotEmpty()) c.drawText(r.e.num, r.k.left.toFloat(), y + r.text.getLineBaseline(0), p)
            c.save(); c.translate(r.x.toFloat(), y); r.text.draw(c); c.restore()
            if (spec.pages) {
                val right = w - r.k.right
                if (t < 1f && !fresh && r.fromPage != r.e.page) {
                    // nomor lama bergulir ke atas, yang baru menyusul dari bawah
                    val d = r.k.line * 0.45f
                    p.alpha = (a0 * (1f - t)).toInt(); c.drawText(r.fromPage, right - p.measureText(r.fromPage), base - d * t, p)
                    p.alpha = (a0 * t).toInt(); c.drawText(r.e.page, right - r.pageW, base + d * (1f - t), p); p.alpha = a0
                } else c.drawText(r.e.page, right - r.pageW, base, p)
                val ch = when (spec.leader) { TabStop.HYPHEN -> "-"; TabStop.LINE -> "_"; TabStop.MID -> "·"; TabStop.DOT -> "."; else -> "" }
                if (ch.isNotEmpty()) {
                    val one = p.measureText(ch).coerceAtLeast(1f); val x0 = r.x + r.text.getLineWidth(last) + p.textSize * 0.3f; val x1 = right - r.pageW - p.textSize * 0.3f
                    val n = floor((x1 - x0) / one).toInt()
                    if (n > 0) c.drawText(ch.repeat(n), x1 - n * one, base, p)
                }
            }
            p.alpha = a0
        }
    }

    // ---- sentuhan
    private var downX = 0f; private var downY = 0f
    private fun rowAt(y: Float) = rows.indexOfFirst { y >= it.y - it.k.before / 2f && y <= it.y + it.h + it.k.after / 2f }
    fun area(i: Int): RectF = rows.getOrNull(i)?.let { RectF(0f, it.y.toFloat(), width.toFloat(), (it.y + it.h).toFloat()) } ?: RectF(0f, 0f, width.toFloat(), min(height, dp(40)).toFloat())

    /** Baris [i] tersorot (menunya terbuka); -1 = lepas. */
    fun glow(i: Int) {
        if (i >= 0) hot = i
        val to = if (i >= 0) 1f else 0f
        if (!Motion.on()) { heat = to; invalidate(); return }
        android.animation.ValueAnimator.ofFloat(heat, to).apply { duration = Motion.FAST; interpolator = Motion.STANDARD; addUpdateListener { heat = it.animatedValue as Float; invalidate() }; start() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; val i = rowAt(e.y); if (i < 0 && rows.isNotEmpty()) return false; glow(max(0, i)); return true }
            MotionEvent.ACTION_MOVE -> if (hot >= 0 && abs(e.x - downX) + abs(e.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) { glow(-1); hot = -1 }
            MotionEvent.ACTION_UP -> if (hot >= 0) { haptic(this); onRow(if (rows.isEmpty()) -1 else hot, area(hot)) }
            MotionEvent.ACTION_CANCEL -> glow(-1)
        }
        return true
    }

    // ---- pembaca layar: tiap baris satu butir, "1.2 Latar belakang, halaman 3"
    private val a11y = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int = rowAt(y).let { if (it < 0) HOST_ID else it }
        override fun getVisibleVirtualViews(ids: MutableList<Int>) { for (i in rows.indices) ids.add(i) }
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val r = rows.getOrNull(id)
            node.contentDescription = if (r == null) "" else (r.e.num + " " + r.e.title).trim() + if (r.e.page.isEmpty()) "" else ", halaman ${r.e.page}"
            val b = area(id); @Suppress("DEPRECATION") node.setBoundsInParent(Rect(b.left.toInt(), b.top.toInt(), max(b.right.toInt(), 1), max(b.bottom.toInt(), b.top.toInt() + 1)))
            node.isClickable = true
            node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, "Buka pilihan"))
        }
        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean { if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || id !in rows.indices) return false; hot = id; onRow(id, area(id)); return true }
        override fun onVirtualViewKeyboardFocusChanged(id: Int, has: Boolean) { if (has) glow(id) else if (hot == id) glow(-1) }
    }
    init { ViewCompat.setAccessibilityDelegate(this, a11y); contentDescription = "Daftar isi"; isFocusable = true; defaultFocusHighlightEnabled = false }
    override fun dispatchHoverEvent(e: MotionEvent): Boolean = a11y.dispatchHoverEvent(e) || super.dispatchHoverEvent(e)
    // papan ketik fisik: panah berpindah baris, Enter membuka pilihannya
    override fun dispatchKeyEvent(e: KeyEvent): Boolean = a11y.dispatchKeyEvent(e) || super.dispatchKeyEvent(e)
    override fun onFocusChanged(on: Boolean, dir: Int, prev: Rect?) { super.onFocusChanged(on, dir, prev); a11y.onFocusChanged(on, dir, prev) }
}

/**
 * Satu judul di daftar judul, di editor maupun mode baca. [on] = yang sedang dibaca: disorot, disebut [here] oleh pembaca
 * layar, dan digulirkan ke dalam pandangan. [more] = tombol di ujungnya.
 */
internal fun Context.headingRow(level: Int, text: String, page: String, on: Boolean, here: String, more: View?, open: () -> Unit): View = hbox().apply {
    minimumHeight = dp(48); setPadding(dp(14 + 16 * (level - 1).coerceIn(0, 4)), dp(4), dp(if (more == null) 14 else 4), dp(4))
    background = rippleBg(12, if (on) C.PRIMARY_C else C.SURFACE); isClickable = true; isFocusable = true
    contentDescription = "Judul tingkat $level: $text" + (if (page.isEmpty()) "" else ", halaman $page") + if (on) ", $here" else ""
    add(tv(text, if (level == 1) 15f else 14f, if (on) C.ON_PRIMARY_C else C.TEXT, level == 1).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, w = 0, weight = 1f)
    if (page.isNotEmpty()) add(tv(page, 13f, if (on) C.ON_PRIMARY_C else C.MUTED), w = -2, side = 10)
    if (more != null) add(more, w = dp(40), h = dp(40))
    setOnClickListener { haptic(this); open() }
    springPress(0.98f)
    if (on) post { if (isAttachedToWindow) requestRectangleOnScreen(android.graphics.Rect(0, -dp(120), width, height + dp(120)), true) }
}

/**
 * Daftar isi & daftar judul di editor Word. Daftar isi mengikuti judul dan halamannya sendiri; yang di berkasnya memang
 * berbeda dari judul-judulnya (disunting tangan, atau lupa diperbarui) dibiarkan sampai pengguna memintanya diperbarui.
 */
internal class DocTocUi(private val a: DocEditorActivity) {
    private val main = Handler(Looper.getMainLooper())
    private val book get() = a.book
    private val box get() = a.pageStack.main
    private val views = IdentityHashMap<EToc, TocView>()
    /** Daftar yang ikut berubah bersama judulnya. */
    private val live = IdentityHashMap<EToc, Boolean>()
    private val numbers = TocNumbers()
    private var learned = false
    private val tick = Runnable { refresh() }
    /** Tempat tiap judul pada penyegaran terakhir: mengetik di paragraf biasa tidak menghitung ulang apa pun selama tak satu judul pun berpindah lembar. */
    private class Seat(val p: EPara, val sheet: Int?, val number: Int, val fmt: String)
    private var seats: List<Seat> = emptyList()
    private var stale = true

    fun attach() { box.onLaid = { if ((stale || moved()) && book.body.any { it is EToc }) soon() } }
    private fun moved() = seats.any { val s = a.sheetOf(it.p); s != it.sheet || s != null && (number(s) != it.number || fmt(s) != it.fmt) }

    /** Susunan dokumen berubah. */
    fun poke() { stale = true; if (book.body.any { it is EToc }) soon() }

    /** Judul atau halamannya mungkin berubah: daftar isi disegarkan setelah semuanya tenang. */
    private fun soon(ms: Long = 160) { main.removeCallbacks(tick); main.postDelayed(tick, ms) }
    fun edited(p: EPara) { if (book.tocs.isNotEmpty() && (book.levelOf(p) > 0 || book.tocs.any { t -> t.entries.any { it.place in p.marks } })) { stale = true; soon(320) } }

    private fun level(n: Int): TocView.Look = looks.getOrPut(n) {
        val id = book.styles.builtin("toc $n"); val pf = book.effPara(ParaFmt(style = id)); val rb = book.styles.runBase(id)
        val px = a.ptPxNow(); val size = px * (rb.sz ?: 22) / 2f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = DocFonts.get(rb.font, rb.b == true, rb.i == true); color = rb.color?.takeIf { it != CharFmt.AUTO } ?: Color.BLACK }
        val single = size * DocxHtml.lineFactor(rb.font).toFloat(); val ln = pf.line ?: 240
        val line = when (pf.lineRule) { null, "auto" -> single * ln / 240f; "exact" -> ln / 20f * px; else -> max(single, ln / 20f * px) }
        TocView.Look(paint, a.twPx(pf.left), a.twPx(pf.right), a.twPx(pf.before), a.twPx(pf.after), line)
    }
    private fun gaps(l: List<TocEntry>) = book.tocGaps(l).let { g -> IntArray(g.size) { a.twPx(g[it]) } }
    private val looks = HashMap<Int, TocView.Look>()
    /** Ukuran kertas atau margin berubah. */
    fun reflow() { looks.clear() }

    fun view(t: EToc): View = TocView(a, ::level, ::gaps, book.spacing).apply {
        show(t.entries, t.spec, false)
        onRow = { i, r -> menu(t, i, r) }
        views[t] = this
    }

    // =========================================================================================
    // Mengikuti judul & halamannya
    // =========================================================================================

    private fun number(sheet: Int) = box.sheets.getOrNull(sheet)?.number ?: (sheet + 1)
    private fun fmt(sheet: Int) = box.sheets.getOrNull(sheet)?.let { book.kop.sects.getOrNull(it.section)?.fmt } ?: "decimal"

    private fun refresh() {
        val ts = book.tocs
        if (ts.isEmpty() || a.isFinishing) return
        // dokumen masih dibangun, atau kopnya sedang disunting: lembarnya belum tetap. Keduanya berakhir dengan tata letak baru ([attach]).
        if (a.building || a.stage.isKop) return
        a.syncAll()
        views.keys.retainAll(ts.toSet()); live.keys.retainAll(ts.toSet())
        // daftar yang masih kosong di berkasnya (dibuat program lain, menunggu diisi Word) langsung diisi
        for (t in ts) if (t !in live) live[t] = t.entries.isEmpty() || book.tocFresh(t)
        if (!learned) {
            learned = true
            val at = HashMap<String, EPara>(); for (h in book.headings()) for (m in h.para.marks) at.putIfAbsent(m, h.para)
            for (t in ts) if (t.origin >= 0) numbers.learn(t.entries, { e -> at[e.place]?.let(a::sheetOf) }, ::number, ::fmt)
        }
        for (t in ts) if (live[t] == true) fill(t, true)
        stale = false
        seats = book.headings().map { h -> val s = a.sheetOf(h.para); Seat(h.para, s, if (s == null) 0 else number(s), if (s == null) "" else fmt(s)) }
    }

    /** [counted]: nomor halaman menurut lembar di sini, bukan nomor bawaan berkasnya yang digeser. */
    private fun entries(spec: TocSpec, old: List<TocEntry>, counted: Boolean): List<TocEntry> {
        val before = ArrayList<String>()
        return book.tocEntries(spec, old) { h, m -> a.sheetOf(h.para)?.let { s -> if (counted) DocField.number(number(s), fmt(s)) else numbers.label(m, s, number(s), fmt(s), before) }.also { before.add(m) } }
    }

    private fun fill(t: EToc, animate: Boolean) {
        val next = entries(t.spec, t.entries, t.counted)
        if (next == t.entries) return
        t.entries = next
        views[t]?.show(next, t.spec, animate)
    }

    /** Daftar isi dikembalikan ke keadaan [f] oleh urungkan. */
    fun put(t: EToc, f: EToc) { t.counted = f.counted; if (t.same(f)) return; t.entries = f.entries; t.spec = f.spec; views[t]?.show(t.entries, t.spec, true); poke() }

    private fun update(t: EToc) {
        a.command { live[t] = true; t.counted = true; fill(t, true) }
        a.toast(if (t.entries.isEmpty()) "Belum ada judul di dokumen ini" else "Daftar isi diperbarui: ${t.entries.size} judul")
    }

    // =========================================================================================
    // Menu & lembar daftar isi
    // =========================================================================================

    /** Baris [i] diketuk (-1 = daftarnya kosong). */
    fun menu(t: EToc, i: Int, r: RectF? = null) {
        val v = views[t] ?: return
        a.rest(); a.clearSpan()
        val e = t.entries.getOrNull(i)
        val items = ArrayList<SelectionGlass.Item>()
        fun item(s: String, icon: Int, run: () -> Unit) = items.add(SelectionGlass.Item(s, { a.dropOffer(); run() }, icon))
        val stale = live[t] == false
        if (stale) item("Perbarui", R.drawable.ic_refresh) { update(t) }
        if (e != null) item("Buka" + if (e.page.isEmpty()) "" else " hal. ${e.page}", R.drawable.ic_next) { jump(e) }
        if (!stale) item("Perbarui", R.drawable.ic_refresh) { update(t) }
        item("Ubah", R.drawable.ic_tune) { sheet(t) }
        item("Hapus", R.drawable.ic_trash) { remove(t) }
        v.glow(max(0, i))
        a.offer(v, r ?: v.area(max(0, i)), items) { v.glow(-1) }
    }

    private fun jump(e: TocEntry) {
        val p = book.placeOf("#" + e.place) ?: book.headings().firstOrNull { it.title == e.title }?.para
        if (p == null) a.toast("Judul itu sudah tidak ada. Perbarui daftar isinya.") else a.marks.jump(p, 0, a.lengthOf(p))
    }

    private fun title(t: EToc): EPara? = (book.body.getOrNull(book.body.indexOf(t) - 1) as? EPara)?.takeIf { book.styles.name(it.pf.style).equals("TOC Heading", true) }

    private fun remove(t: EToc) {
        a.command { title(t)?.let(a::dropBlock); a.dropBlock(t) }
        a.toast("Daftar isi dihapus. Ketuk panah Urungkan di atas untuk mengembalikan.")
    }

    private fun toText(t: EToc) {
        a.command { a.syncAll(); val at = book.body.indexOf(t); a.dropBlock(t); a.putBlocks(at, book.tocTexts(t)) }
        a.toast("Daftar isi menjadi teks biasa dan tidak lagi berubah sendiri")
    }

    /** "Daftar Isi" di pita: ubah yang sudah ada, atau sisipkan yang baru. */
    fun open() { a.kop.finishNow(); a.ensureRendered(); a.syncAll(); sheet(book.tocs.firstOrNull()) }

    /** [t] null = daftar isi baru. */
    private fun sheet(t: EToc?) { a.sheet { body, dismiss ->
        val heads = book.headings(1, 3)
        a.sheetHeader(body, R.drawable.ic_toc, C.ACCENT, C.BLUE_BG, "Daftar Isi",
            if (t != null) "Isinya mengikuti judul di dokumen ini" else if (heads.isEmpty()) "Tandai dulu judul-judulnya" else "Disusun dari ${heads.size} judul di dokumen ini", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        if (t == null && heads.isEmpty()) { guess(pad, "Tandai dan lanjutkan") { dismiss(); a.scroll.postDelayed({ if (!a.isFinishing) sheet(null) }, if (Motion.on()) 260 else 0) }; body.add(pad); return@sheet }
        var spec = t?.spec ?: TocSpec(1, heads.maxOfOrNull { it.level }?.coerceIn(1, 3) ?: 3)
        var named = t == null || title(t) != null; var alone = false
        val peek = PaperPeek(a)
        fun paint() {
            val all = entries(spec, t?.entries.orEmpty(), t?.counted ?: true)
            val v = TocView(a, ::level, ::gaps, book.spacing); v.show(all.take(7), spec, false)
            val w = a.pageWpx() - box.paddingLeft - box.paddingRight
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); v.layout(0, 0, w, v.measuredHeight)
            peek.show(w, v.measuredHeight, 0, 1f, all.size > 7) { v.draw(it) }
        }
        pad.add(peek)
        pad.add(a.tv("Nomor halaman", 13f, C.MUTED, true), top = 16)
        pad.add(a.segmented(listOf("Titik-titik", "Polos", "Tanpa nomor"), if (!spec.pages) 2 else if (spec.leader == 0) 1 else 0) { spec = spec.copy(pages = it < 2, leader = if (it == 0) TabStop.DOT else if (it == 1) 0 else spec.leader); paint() }, top = 8)
        pad.add(a.tv("Tingkat judul", 13f, C.MUTED, true), top = 16)
        pad.add(a.segmented(listOf("1", "1 sampai 2", "1 sampai 3"), (spec.to - 1).coerceIn(0, 2)) { spec = spec.copy(from = 1, to = it + 1); paint() }, top = 8)
        if (t == null) {
            pad.add(a.switchRow("Tulisan “Daftar Isi” di atasnya", "Bisa diubah seperti teks biasa", true) { named = it }, top = 16)
            pad.add(a.switchRow("Di halaman sendiri", "Isi dokumen mulai di halaman sesudahnya", false) { alone = it }, top = 8)
        }
        pad.add(a.btn(if (t == null) "Sisipkan di kursor" else "Simpan perubahan", true, C.PRIMARY, R.drawable.ic_check) {
            dismiss()
            if (t == null) insert(spec, named, alone) else if (spec != t.spec) a.command { t.spec = spec; live[t] = true; fill(t, true); views[t]?.show(t.entries, spec, true) }
        }, top = 18)
        if (t != null) pad.add(LinearLayout(a).apply {
            add(a.btn("Jadikan teks", false, C.ACCENT, R.drawable.ic_note) { dismiss(); toText(t) }, w = 0, weight = 1f, side = 4)
            add(a.btn("Hapus", false, C.RED, R.drawable.ic_trash) { dismiss(); remove(t) }, w = 0, weight = 1f, side = 4)
        }, top = 8)
        body.add(pad)
        paint()
    } }

    private fun insert(spec: TocSpec, named: Boolean, alone: Boolean) {
        a.command {
            a.syncAll()
            val cur = a.cur()?.para
            val here = a.blockOf(cur)
            // baris kosong tempat kursor berada digantikan daftarnya; selain itu daftar jatuh sesudah bloknya
            val blank = cur != null && here >= 0 && book.body[here] === cur && cur.text.isBlank() && cur.images.isEmpty() && !cur.hasObject && !cur.locked && !cur.pageBreak && !cur.breakAfter && book.body.size > 1
            var at = book.freeSpot(if (here < 0) 0 else if (blank) here else here + 1)
            if (blank && at == here) { a.dropBlock(cur!!); at = min(at, book.body.size) }
            val t = EToc(-1, emptyList(), spec)
            t.entries = entries(spec, emptyList(), true); live[t] = true
            val put = ArrayList<EBlock>()
            if (alone && at > 0 && book.body[at - 1] !is EBreak) put.add(EBreak())
            if (named) put.add(EPara.blank(-1, ParaFmt(style = book.styles.use("TOC Heading")), text = "Daftar Isi"))
            put.add(t)
            if (alone) put.add(EBreak())
            a.putBlocks(at, put)
            a.reveal(views[t] ?: return@command)
        }
        soon()
    }

    // =========================================================================================
    // Daftar judul
    // =========================================================================================

    /** Kerangka dokumen: ketuk untuk ke sana, ketuk tingkatnya untuk menaikkan atau menurunkan. */
    fun outline(): Unit {
        a.ensureRendered(); a.syncAll()
        a.sheet { body, dismiss ->
            val list = a.vbox(); val pad = a.vbox().apply { setPadding(a.dp(16), 0, a.dp(16), a.dp(20)) }
            val hs = book.headings()
            a.sheetHeader(body, R.drawable.ic_outline, C.ACCENT, C.BLUE_BG, "Daftar Judul", if (hs.isEmpty()) "Belum ada judul yang ditandai" else "${hs.size} judul, ketuk untuk membukanya", dismiss)
            body.add(pad)
            if (hs.isEmpty()) { guess(pad, "Tandai sebagai judul") { dismiss(); a.scroll.postDelayed({ if (!a.isFinishing) outline() }, if (Motion.on()) 260 else 0) }; return@sheet }
            val ps = book.allParas(); val at = ps.indexOf(a.cur()?.para); val now = if (at < 0) null else hs.lastOrNull { ps.indexOf(it.para) <= at }?.para
            var all = hs.associateBy { it.para }
            val rows = HashMap<EPara, View>()
            // tingkat berubah: hanya baris yang ikut berubah (nomor bab sesudahnya bisa bergeser) yang diganti di tempat
            fun redo() {
                val was = all; all = book.headings().associateBy { it.para }
                for ((p, v) in rows.entries.toList()) {
                    val h = all[p]; val o = was[p]
                    if (h == null) { rows.remove(p); v.collapseOut { list.removeView(v) }; continue }
                    if (o != null && o.level == h.level && o.num == h.num) continue
                    val i = list.indexOfChild(v); if (i < 0) continue
                    val lp = v.layoutParams; list.removeViewAt(i); rows.remove(p)
                    val n = row(h, p === now, { dismiss(); a.marks.jump(p, 0, a.lengthOf(p)) }) { k -> relevel(p, k); redo() }
                    rows[p] = n; list.addView(n, i, lp); n.boing(0.96f)
                }
            }
            a.fillSlow(list, hs, 4) { h -> row(all[h.para] ?: h, h.para === now, { dismiss(); a.marks.jump(h.para, 0, a.lengthOf(h.para)) }) { n -> relevel(h.para, n); redo() }.also { rows[h.para] = it } }
            pad.add(list)
            pad.add(a.btn(if (book.tocs.isEmpty()) "Buat daftar isi" else "Ubah daftar isi", false, C.ACCENT, R.drawable.ic_toc) { dismiss(); open() }, top = 14)
        }
    }

    private fun relevel(p: EPara, n: Int) = a.command { a.editorOf(p)?.sync(); book.setLevel(p, n); a.relook(p) }

    private fun row(h: Heading, on: Boolean, open: () -> Unit, set: (Int) -> Unit): View {
        val page = a.sheetOf(h.para)?.let { DocField.number(number(it), fmt(it)) }.orEmpty()
        val more = a.iconBtn(R.drawable.ic_more, "Tingkat ${h.title}", if (on) C.ON_PRIMARY_C else C.TEXT, 18) {
            a.sheetActionsPublic(h.title, (1..3).filter { it != h.level }.map { n -> "Jadikan tingkat $n" to { set(n) } } + ("Jadikan teks biasa" to { set(0) }))
        }
        return a.headingRow(h.level, (h.num + " " + h.title).trim(), page, on, "kursor di sini", more, open)
    }

    /** Dokumen tanpa gaya Judul: baris-baris yang tampaknya judul ditawarkan untuk ditandai, rupanya tidak berubah. */
    private fun guess(pad: LinearLayout, go: String, done: () -> Unit) {
        val found = book.guessHeadings()
        if (found.isEmpty()) {
            pad.add(a.emptyState(R.drawable.ic_outline, "Belum ada judul", "Taruh kursor di sebuah judul, lalu pilih Beranda, Gaya, Judul 1. Sesudah itu daftar isi bisa dibuat dari sini."))
            return
        }
        class Pick(val p: EPara, var level: Int, val join: Boolean) { var on = true }
        val picks = found.map { (p, h) -> Pick(p, h.level, h.joinNext) }
        pad.add(a.tv("${picks.size} baris ini tampaknya judul. Lepas centang yang bukan, ketuk angkanya untuk mengganti tingkat. Rupa tulisannya tidak berubah.", 14f, C.MUTED))
        lateinit var ok: View
        val ps = book.allParas()
        for (k in picks) {
            val text = k.p.text.replace('\n', ' ').trim() + if (k.join) " " + ps.getOrNull(ps.indexOf(k.p) + 1)?.text.orEmpty().trim() else ""
            pad.add(a.hbox().apply {
                minimumHeight = a.dp(48); background = a.rippleBg(12, C.SURFACE); isClickable = true; isFocusable = true
                val box = a.icon(R.drawable.ic_checkbox_on, C.ACCENT, 22); val t = a.tv(text, 14.5f, C.TEXT, k.level == 1).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
                val lv = a.tv("${k.level}", 14f, C.ACCENT, true).apply { gravity = Gravity.CENTER; background = a.rippleBg(100, C.SURFACE2); isClickable = true; isFocusable = true }
                fun paint() {
                    setPadding(a.dp(12 + 14 * (k.level - 1)), a.dp(4), a.dp(4), a.dp(4))
                    box.setImageResource(if (k.on) R.drawable.ic_checkbox_on else R.drawable.ic_checkbox); box.setColorFilter(if (k.on) C.ACCENT else C.MUTED); t.setTextColor(if (k.on) C.TEXT else C.MUTED)
                    contentDescription = text + if (k.on) ", judul tingkat ${k.level}" else ", bukan judul"; lv.contentDescription = "Tingkat ${k.level}, ketuk untuk mengganti"
                }
                add(box, w = a.dp(22), h = a.dp(22)); add(t, w = 0, weight = 1f, side = 10); add(lv, w = a.dp(40), h = a.dp(40))
                lv.setOnClickListener { haptic(lv); k.level = k.level % 3 + 1; (lv as TextView).rollTo(k.level); k.on = true; paint() }
                setOnClickListener { haptic(this); k.on = !k.on; box.boing(0.7f); paint(); ok.isEnabled = picks.any { it.on }; ok.alpha = if (ok.isEnabled) 1f else 0.5f }
                paint()
            }, top = 6)
        }
        ok = a.btn(go, true, C.PRIMARY, R.drawable.ic_check) {
            a.command {
                a.syncAll()
                for (k in picks) if (k.on) { if (k.join) a.joinNext(k.p); book.setLevel(k.p, k.level); a.relook(k.p) }
            }
            a.toast("${picks.count { it.on }} judul ditandai. Ketuk panah Urungkan kalau tidak jadi.")
            done()
        }
        pad.add(ok, top = 16)
    }
}
