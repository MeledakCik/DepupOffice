package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper

/** Tipe huruf tampilan untuk nama font Word (Calibri, Times New Roman, ...). */
object DocFonts {
    private val cache = HashMap<String, Typeface>()
    // nama font Word → keluarga generik; dipanggil sangat sering saat mengukur teks, jadi tanpa alokasi string
    private val generic = HashMap<String?, String>()
    private val byName = HashMap<String?, Array<Typeface?>>()
    fun get(name: String?, bold: Boolean, italic: Boolean): Typeface {
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val slots = byName.getOrPut(name) { arrayOfNulls(4) }
        slots[style]?.let { return it }
        val g = generic.getOrPut(name) { Fonts2.generic(name) }
        val tf = cache.getOrPut("$g/$style") { Typeface.create(Typeface.create(g, Typeface.NORMAL), style) }
        slots[style] = tf
        return tf
    }
}

/** Satu rentang teks dengan format karakter Word. Tampilan = gaya paragraf + format ini. */
class FmtSpan(val fmt: CharFmt, private val host: ParaEdit) : MetricAffectingSpan() {
    // Hasil gabungan gaya dasar + format disimpan; dihitung ulang hanya bila gaya dasar / zoom berubah.
    // (Dipanggil untuk tiap potongan teks setiap kali diukur & digambar — termasuk tiap kedip kursor.)
    private var cBase: CharFmt? = null
    private var cPt = -1f
    private var cEff: CharFmt = CharFmt.EMPTY
    private var cSize = 0f
    private var cTf: Typeface = Typeface.DEFAULT

    private fun eff(): CharFmt {
        val b = host.base
        if (b !== cBase || host.ptPx != cPt) {
            cBase = b; cPt = host.ptPx
            val e = b.over(fmt.was?.takeIf { host.host.revs.view == RevView.ORIGINAL }?.old ?: fmt)
            cEff = e
            var size = cPt * (e.sz ?: 22) / 2f
            if (e.va == 1 || e.va == 2) size *= 0.68f
            cSize = size
            cTf = DocFonts.get(e.font, e.b == true, e.i == true)
        }
        return cEff
    }

    override fun updateMeasureState(tp: TextPaint) = metrics(tp)

    override fun updateDrawState(tp: TextPaint) {
        metrics(tp)
        val e = cEff
        val c = e.color
        tp.color = if (c == null || c == CharFmt.AUTO) host.autoColor else c
        val bg = e.bg
        tp.bgColor = if (bg == null || bg == CharFmt.NONE) 0 else bg
        tp.isUnderlineText = e.u == true
        tp.isStrikeThruText = e.s == true
        // tambahan bergaris bawah, yang dihapus dicoret, keduanya berwarna penulisnya
        val r = fmt.del ?: fmt.ins ?: return
        val revs = host.host.revs
        if (revs.view == RevView.ALL) { tp.color = revs.ink(r); if (fmt.ins != null) tp.isUnderlineText = true; if (fmt.del != null) tp.isStrikeThruText = true }
    }

    private fun metrics(tp: TextPaint) {
        val e = eff()
        tp.textSize = cSize
        tp.typeface = cTf
        if (e.va == 1) tp.baselineShift += (tp.ascent() / 2).toInt()
        if (e.va == 2) tp.baselineShift -= (tp.ascent() / 2).toInt()
    }
}

/** Teks yang tidak tampil di tampilan sekarang: yang dihapus di "Hasil akhir", yang ditambahkan di "Naskah asli". */
class HideSpan : android.text.style.ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int { if (fm != null) paint.getFontMetricsInt(fm); return 0 }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {}
}

/** Satu baris tabel. Yang ditambahkan atau dihapus secara terlacak berwarna tipis; yang dihapus juga bergaris coret. */
class MarkedRow(ctx: Context) : android.widget.LinearLayout(ctx) {
    /** [v]: selnya; null = seluruh baris. */
    private class Mark(val v: View?, val ink: Int, val cut: Boolean)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val marks = ArrayList<Mark>(0)
    init { orientation = HORIZONTAL }
    fun mark(ink: Int, cut: Boolean, cell: View? = null) { marks.add(Mark(cell, ink, cut)); invalidate() }
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        for (m in marks) wash(c, p, m.v?.left?.toFloat() ?: 0f, m.v?.top?.toFloat() ?: 0f, m.v?.right?.toFloat() ?: width.toFloat(), m.v?.bottom?.toFloat() ?: height.toFloat(), m.ink, m.cut, resources.displayMetrics.density)
    }
    companion object {
        /** Warna tipis penulisnya di atas satu bidang; yang dihapus diberi satu garis lurus. */
        fun wash(c: Canvas, p: Paint, l: Float, t: Float, r: Float, b: Float, ink: Int, cut: Boolean, den: Float) {
            p.color = (0x1C shl 24) or (ink and 0xFFFFFF); c.drawRect(l, t, r, b, p); if (!cut) return
            p.color = ink; p.strokeWidth = 1.2f * den; val y = (t + b) / 2f; c.drawLine(l + 3 * den, y, r - 3 * den, y, p)
        }
    }
}

/** Nomor catatan kaki/akhir: huruf penggantinya digambar sebagai nomor, dengan bentuk huruf dari [FmtSpan] di tempat yang sama. */
class NoteSpan(val ref: NoteRef, private val host: ParaEdit) : android.text.style.ReplacementSpan() {
    private fun label() = host.host.marks.label(ref)
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        val l = label()
        return if (l.isEmpty()) 0 else kotlin.math.ceil(paint.measureText(l) + host.ptPx * 0.6f).toInt()
    }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        canvas.drawText(label(), x + host.ptPx * 0.3f, y + ((paint as? TextPaint)?.baselineShift ?: 0).toFloat(), paint)
    }
}

/**
 * Editor satu paragraf Word.
 * - Enter = paragraf baru (dipecah oleh activity), tombol "Baris Baru" = pindah baris di paragraf yang sama.
 * - Backspace di awal paragraf = gabung dengan paragraf sebelumnya.
 */
@SuppressLint("ViewConstructor")
/** Ujung seleksi yang melintasi beberapa paragraf: [a]/[ao] awal, [b]/[bo] akhir (urutan dokumen). */
class SelEnds(val a: ParaEdit, val ao: Int, val b: ParaEdit, val bo: Int)

class ParaEdit(ctx: Context, val host: DocEditorActivity) : androidx.appcompat.widget.AppCompatEditText(ctx) {
    /** Kop/kaki yang memuat paragraf ini; null = isi dokumen. */
    internal var stage: DocEditorActivity.Stage? = null
    /** Perhentian tab efektif (px dari tepi kiri area tulis) dan lebar tiap tab; dihitung sekali per isi. */
    private var stopAt = HashMap<Int, Int>(); private var stopLead = HashMap<Int, Int>(); private var stopV = -1; private var stopW = 0

    /** Lebar tab/jarak lentur di huruf [k], supaya teks sesudahnya rata pada perhentiannya. Hanya untuk baris yang tidak melipat, seperti lazimnya kop. */
    fun stopWidth(k: Int): Int {
        if (stopV != version || stopW != host.roomOf(this) || k !in stopAt) solveStops()
        return stopAt[k] ?: (4 * ptPx).toInt()
    }

    private fun solveStops() {
        stopV = version; stopW = host.roomOf(this); stopAt = HashMap(); stopLead = HashMap()
        val s = text ?: return
        val room = stopW.toFloat(); val inset = host.insetOf(this)
        val stops = host.effOf(para).tabs.orEmpty().filter { it.kind != TabStop.CLEAR }.map { Triple(it.pos / 20f * ptPx - inset, it.kind, it.leader) }.sortedBy { it.first }
        val every = 36 * ptPx                       // perhentian bawaan Word: tiap 0,5 inci
        fun fld(i: Int) = if (s[i] == NOTE_CHAR) s.getSpans(i, i + 1, FieldSpan::class.java).firstOrNull()?.field?.takeIf { it.kind == DocField.Kind.GAP } else null
        fun isGap(i: Int) = s[i] == '\t' || fld(i) != null
        // lebar potongan teks selalu dihitung bersama inden baris pertamanya, padahal potongannya bisa di tengah baris
        val lead1 = if (firstLineSpan != null) firstLinePx else 0
        fun wide(a: Int, b: Int) = if (b > a) android.text.Layout.getDesiredWidth(s, a, b, paint) - lead1 else 0f
        var i = 0
        while (i < s.length) {
            var end = s.indexOf('\n', i).let { if (it < 0) s.length else it }
            // x = letak seharusnya, at = letak nyata (lebar tab harus bulat)
            var x = if (i == 0) firstLinePx.toFloat() else 0f; var at = x
            var a = i
            while (a < end) {
                var g = a; while (g < end && !isGap(g)) g++
                val text = wide(a, g); x += text; at += text
                if (g >= end) break
                var z = g + 1; while (z < end && !isGap(z)) z++
                val next = wide(g + 1, z)
                val p = fld(g)
                val kind: Int; val pos: Float; val lead: Int
                if (p != null) { kind = p.gapSide; pos = if (kind == 1) room / 2 else if (kind == 2) room else x; lead = p.gapLeader }
                else {
                    val st = stops.firstOrNull { it.first > x + 0.5f }
                    if (st != null) { kind = st.second; pos = minOf(st.first, room); lead = st.third }
                    else { kind = 0; pos = (kotlin.math.floor((x + inset + 0.5f) / every) + 1) * every - inset; lead = 0 }
                }
                val w = when (kind) { 1 -> pos - x - next / 2; 2, 3 -> pos - x - next; else -> pos - x }.coerceAtLeast(3 * ptPx).coerceAtMost(maxOf(3 * ptPx, room - x - next))
                // dibulatkan ke bawah menurut letaknya: selisihnya tidak menumpuk, baris yang pas sampai tepi tidak terlipat, dan
                // perhentian yang baru dilewati tidak terpilih lagi
                val n = kotlin.math.floor(x + w - at + 0.01f).toInt(); stopAt[g] = n; stopLead[g] = lead
                x += w; at += n
                a = g + 1
            }
            end++; i = end
        }
    }

    /** Pengisi tab (titik-titik, garis) dari [x]; [lead] -1 = menurut perhentian tabnya. */
    fun drawLeader(c: Canvas, k: Int, lead: Int, x: Float, y: Float, p: Paint) {
        val w = stopWidth(k).toFloat(); val l = if (lead >= 0) lead else stopLead[k] ?: 0
        if (l == 0) return
        val ch = when (l) { TabStop.HYPHEN -> "-"; TabStop.LINE -> "_"; TabStop.MID -> "·"; else -> "." }
        val one = p.measureText(ch).coerceAtLeast(1f); val n = ((w - one) / one).toInt()
        if (n > 0) c.drawText(ch.repeat(n), x + w - n * one - one / 2, y, p)
    }

    /** Halaman yang ditampilkan berganti: hasil isi otomatisnya diukur ulang. */
    fun reField() { if (fldCount > 0) { val was = dirty; version++; setFmts(readFmts()); dirty = was } }
    private var fldCount = 0
    val fieldsIn get() = fldCount
    /** Tinggi baris yang diinginkan (px), seperti Word; 0 = bawaan. Lihat applyParaLook. */
    var lineTarget = 0f
    /** Tinggi baris persis: paragraf kosong boleh lebih pendek dari hurufnya (pembawa garis kop, jarak tipis). */
    var lineExact = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val t = System.nanoTime()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Spasi antarbaris Android tidak ditambahkan ke baris TERAKHIR paragraf → baris terakhir (dan paragraf satu
        // baris / kosong) lebih pendek dari Word. Dilengkapi di sini sampai setinggi [lineTarget].
        val l = layout
        if (lineTarget > 0f && l != null && l.lineCount > 0 && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
            val last = l.lineCount - 1
            val fix = Math.round(lineTarget) - (l.getLineBottom(last) - l.getLineTop(last))
            if (fix > 0 || lineExact && l.text.isEmpty()) setMeasuredDimension(measuredWidth, (measuredHeight + fix).coerceAtLeast(1))
        }
        EdPerf.paraMeasureNs += System.nanoTime() - t; EdPerf.paraMeasures++
    }

    override fun requestLayout() {
        EdPerf.paraRequests++
        // contoh siapa yang meminta ukur ulang (diagnosis): ambil sesekali, buang bingkai framework yang tak berguna
        if (EdPerf.paraRequests % 40 == 1) EdPerf.reqWho = Throwable().stackTrace.drop(1)
            .filter { !it.className.startsWith("android.widget.TextView") && !it.className.startsWith("android.view.View") }
            .take(4).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName }
        super.requestLayout()
    }

    override fun onDraw(canvas: Canvas) {
        val t = System.nanoTime()
        if (flashF > 0f) drawFlash(canvas)
        if (hasCm) drawComments(canvas)            // teks yang dikomentari, di bawah sorotan seleksi
        if (selPhase != 0) drawSelAnim(canvas)     // sorotan beranimasi di BAWAH teks (seperti sorotan bawaan)
        if (spanFrom >= 0) drawSpan(canvas)        // bagian dari seleksi lintas paragraf
        super.onDraw(canvas)
        if (host.showMarks) drawMarks(canvas)
        if (::para.isInitialized && (para.markIns != null || para.markDel != null)) drawEnd(canvas)
        drawCaret(canvas)
        EdPerf.paraDrawNs += System.nanoTime() - t; EdPerf.paraDraws++
    }

    // =========================================================================================
    // Teks berkomentar: diarsir warna penulisnya. Percakapan yang sedang dibuka lebih pekat, komentar baru menyapu
    // dari kiri, dan yang sudah selesai tidak diarsir. Kotaknya dihitung sekali per tata letak.
    // =========================================================================================
    private class Hl(val id: Int, val from: Int, val to: Int) { val path = android.graphics.Path() }
    internal var hasCm = false; private set
    private var hl: List<Hl>? = null
    private var hlW = 0; private var hlV = -1
    private val hlPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hlPart = android.graphics.Path()

    private fun drawComments(c: Canvas) {
        val l = layout ?: return
        val list = hl?.takeIf { hlW == l.width && hlV == version } ?: run {
            hlW = l.width; hlV = version
            val f = readFmts()
            val out = ArrayList<Hl>()
            for (id in f.flatMapTo(LinkedHashSet<Int>()) { it.cm ?: emptyList() }) {
                var k = 0
                while (k < f.size) {
                    if (f[k].cm?.contains(id) != true) { k++; continue }
                    var j = k; while (j < f.size && f[j].cm?.contains(id) == true) j++
                    out.add(Hl(id, k, j).also { l.getSelectionPath(k, j, it.path) })
                    k = j
                }
            }
            hl = out; out
        }
        if (list.isEmpty()) return
        c.save()
        c.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
        for (h in list) {
            val color = host.marks.wash(h.id)
            if (color == 0) continue
            hlPaint.color = color
            val g = host.marks.grown(h.id)
            if (g >= 1f) { c.drawPath(h.path, hlPaint); continue }
            val to = h.from + ((h.to - h.from) * g).toInt()
            if (to > h.from) { hlPart.reset(); l.getSelectionPath(h.from, to, hlPart); c.drawPath(hlPart, hlPaint) }
        }
        c.restore()
    }

    /** Tanda letak spasi (·), tab (→), baris baru (↵) & akhir paragraf (¶). Hanya digambar, bukan isi teks. */
    private fun drawMarks(c: Canvas) {
        val l = layout ?: return
        val s = text ?: return
        marks.textSize = paint.textSize * 0.9f
        marks.color = C.ACCENT; marks.alpha = 170
        val ox = compoundPaddingLeft.toFloat(); val oy = extendedPaddingTop.toFloat()
        fun put(mark: String, x: Float, line: Int) = c.drawText(mark, x + ox, l.getLineBaseline(line) + oy, marks)
        for (ln in 0 until l.lineCount) for (i in l.getLineStart(ln) until l.getLineEnd(ln)) when (s[i]) {
            ' ', '\u00A0' -> {
                val a = l.getPrimaryHorizontal(i)
                val b = if (i + 1 < l.getLineEnd(ln)) l.getPrimaryHorizontal(i + 1) else a + paint.measureText(" ")
                put("·", (a + b - marks.measureText("·")) / 2f, ln)
            }
            '\t' -> put("→", l.getPrimaryHorizontal(i), ln)
            '\n' -> put("↵", l.getPrimaryHorizontal(i), ln)
        }
        val last = l.lineCount - 1
        // baris penuh: ¶ digeser masuk supaya tidak terpotong tepi kolom
        if (last >= 0 && (!::para.isInitialized || para.markIns == null && para.markDel == null || host.revs.view != RevView.ALL)) put("¶", minOf(l.getPrimaryHorizontal(s.length), width - ox - marks.measureText("¶")).coerceAtLeast(0f), last)
    }
    private val marks by lazy { Paint(Paint.ANTI_ALIAS_FLAG) }

    /** Akhir paragraf yang ditambahkan atau dihapus: ¶ bergaris bawah atau dicoret, berwarna penulisnya. */
    private fun drawEnd(c: Canvas) {
        val r = para.markDel ?: para.markIns ?: return; val l = layout ?: return; if (host.revs.view != RevView.ALL) return
        val p = marks; p.textSize = paint.textSize * 0.9f; p.color = host.revs.ink(r); val ox = compoundPaddingLeft.toFloat(); val w = p.measureText("¶"); val ln = l.lineCount - 1; if (ln < 0) return
        val x = ox + minOf(l.getPrimaryHorizontal(length()) + p.textSize * 0.12f, width - ox - w).coerceAtLeast(0f); val y = l.getLineBaseline(ln) + extendedPaddingTop.toFloat()
        c.drawText("¶", x, y, p); p.strokeWidth = (p.textSize / 14f).coerceAtLeast(1f); val at = if (para.markDel != null) y - p.textSize * 0.32f else y + p.textSize * 0.14f; c.drawLine(x - w * 0.12f, at, x + w * 1.12f, at, p)
    }

    // =========================================================================================
    // Kursor sendiri: garis aksen 2dp yang berkedip MEMUDAR (bukan hilang-muncul) dan MELUNCUR ke posisi baru saat
    // dipindah dengan ketukan; saat mengetik langsung menempel. Kursor bawaan dimatikan (isCursorVisible = false) —
    // itu juga mematikan pegangan & kaca pembesar kursor bawaan Android (diganti [SelectionKit]).
    // =========================================================================================
    internal var caretOn = true
    internal var caretA = 1f
    private var caretFadeAnim: android.animation.ValueAnimator? = null
    private var caretMove: android.animation.ValueAnimator? = null
    private var caretF = 1f
    private var caretFromX = 0f; private var caretFromT = 0f; private var caretFromB = 0f
    private var caretShownX = Float.NaN; private var caretShownT = 0f; private var caretShownB = 0f
    private val caretPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    internal val blink: Runnable = object : Runnable {
        override fun run() {
            // jendela tak berfokus (aplikasi di latar / layar mati / dialog): berhenti berkedip — tidak membangunkan
            // thread UI tiap ±0,5 dtk tanpa ada yang melihat; dilanjutkan lagi di onWindowFocusChanged
            if (!isFocused || !isAttachedToWindow || !hasWindowFocus()) return
            caretOn = !caretOn
            fadeCaret(if (caretOn) 1f else 0f)
            postDelayed(this, if (caretOn) 530L else 380L)
        }
    }

    private fun fadeCaret(to: Float) {
        caretFadeAnim?.cancel()
        if (!Motion.on()) { caretA = to; invalidate(); return }
        caretFadeAnim = android.animation.ValueAnimator.ofFloat(caretA, to).apply {
            duration = 150; interpolator = Motion.STANDARD
            addUpdateListener { caretA = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** Kursor terlihat penuh lagi (diketik / dipindah) dan kedip dimulai ulang. */
    private fun wakeCaret() {
        caretFadeAnim?.cancel(); caretA = 1f; caretOn = true
        removeCallbacks(blink); if (isFocused) postDelayed(blink, 530)
    }

    /** Kursor pindah karena ketukan: meluncur dari posisi yang tampil sekarang. */
    private fun glideCaret() {
        if (!Motion.on() || caretShownX.isNaN()) return
        caretMove?.cancel()
        caretFromX = caretShownX; caretFromT = caretShownT; caretFromB = caretShownB
        caretF = 0f
        caretMove = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.MED; interpolator = Motion.STANDARD
            addUpdateListener { caretF = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun drawCaret(c: Canvas) {
        if (spanFrom >= 0 || !isFocused || selectionStart != selectionEnd || selectionStart < 0 || !hasWindowFocus()) { caretShownX = Float.NaN; return }
        val l = layout ?: return
        val off = selectionStart.coerceIn(0, text?.length ?: 0)
        val line = l.getLineForOffset(off)
        val ox = compoundPaddingLeft.toFloat(); val oy = extendedPaddingTop.toFloat()
        val tx = l.getPrimaryHorizontal(off) + ox
        val tt = l.getLineTop(line) + oy; val tb = l.getLineBottom(line) + oy
        val f = if (caretMove?.isRunning == true) caretF else 1f
        val x = caretFromX + (tx - caretFromX) * f
        val t = caretFromT + (tt - caretFromT) * f
        val b = caretFromB + (tb - caretFromB) * f
        caretShownX = x; caretShownT = t; caretShownB = b
        if (caretA <= 0.01f) return
        caretPaint.color = C.ACCENT
        caretPaint.alpha = (255 * caretA).toInt()
        val w = 2f * resources.displayMetrics.density
        // Di awal / akhir baris yang menempel tepi paragraf, separuh kursor jatuh di luar tampilan & terpotong
        // (garis tinggal separuh, terlepas dari butirnya) → digeser masuk. [SelectionKit] memakai batas yang sama.
        val cx = x.coerceIn(scrollX + w / 2f, maxOf(scrollX + w / 2f, scrollX + width - w / 2f))
        c.drawContinuousRect(cx - w / 2f, t + w * 0.5f, cx + w / 2f, b - w * 0.5f, w / 2f, caretPaint)
    }

    // =========================================================================================
    // Seleksi lintas paragraf: tiap paragraf yang tercakup menyorot bagiannya sendiri (seleksi bawaan hanya bisa
    // hidup di satu kolom teks). [spanTail] = baris baru di akhir paragraf ikut terpilih -> kotak kecil penanda.
    // =========================================================================================
    private var spanFrom = -1
    private var spanTo = -1
    private var spanTail = false
    private val spanPath = android.graphics.Path()
    private val spanPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Sorot [from]..[to] sebagai bagian seleksi lintas paragraf; from < 0 = padam. */
    fun spanLight(from: Int, to: Int, tail: Boolean) {
        if (from == spanFrom && to == spanTo && tail == spanTail) return
        spanFrom = from; spanTo = to; spanTail = tail
        invalidate()
    }

    private fun drawSpan(c: Canvas) {
        val l = layout ?: return
        val n = text?.length ?: 0
        val a = spanFrom.coerceIn(0, n); val b = spanTo.coerceIn(a, n)
        spanPaint.color = SEL_COLOR
        c.save()
        c.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
        if (b > a) { spanPath.reset(); l.getSelectionPath(a, b, spanPath); c.drawPath(spanPath, spanPaint) }
        if (spanTail && b == n) {
            val line = l.getLineForOffset(n)
            val x = l.getPrimaryHorizontal(n)
            c.drawRect(x, l.getLineTop(line).toFloat(), x + textSize * 0.35f, l.getLineBottom(line).toFloat(), spanPaint)
        }
        c.restore()
    }

    // =========================================================================================
    // Animasi seleksi. Selama animasi, sorotan bawaan disembunyikan (highlightColor transparan) dan digambar sendiri;
    // setelahnya sorotan bawaan kembali — pegangan & menu tetap milik Android.
    //  1 = muncul: sorotan meletup lembut (membesar sedikit lalu mengendap) sambil menebal
    //  2 = mengalir: rentang lama → rentang baru (kata → kalimat, Pilih semua) dengan pegas lembut
    //  3 = hilang: sorotan lama memudar & menyusut sedikit
    // Menggeser pegangan (perubahan beruntun < 140 ms) TIDAK dianimasikan: sorotan harus menempel di jari.
    // =========================================================================================
    private var selPhase = 0
    private var selF = 0f
    private var selFromA = 0; private var selFromB = 0
    private var selToA = 0; private var selToB = 0
    private var selAnim: android.animation.ValueAnimator? = null
    private var baseHl = 0
    private var lastSelA = 0; private var lastSelB = 0
    private var lastSelAt = 0L
    private val selPath = android.graphics.Path()
    private val selBounds = RectF()
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawSelAnim(c: Canvas) {
        val l = layout ?: return
        val n = text?.length ?: 0
        val (a, b) = when (selPhase) {
            2 -> (selFromA + (selToA - selFromA) * selF).toInt().coerceIn(0, n) to (selFromB + (selToB - selFromB) * selF).toInt().coerceIn(0, n)
            3 -> selFromA.coerceIn(0, n) to selFromB.coerceIn(0, n)
            else -> selToA.coerceIn(0, n) to selToB.coerceIn(0, n)
        }
        if (a == b) return
        selPath.reset()
        l.getSelectionPath(minOf(a, b), maxOf(a, b), selPath)
        selPath.computeBounds(selBounds, true)
        val alpha = when (selPhase) {
            1 -> (selF / 0.55f).coerceIn(0f, 1f)
            3 -> 1f - selF.coerceIn(0f, 1f)
            else -> 1f
        }
        val scale = when (selPhase) {
            1 -> 1.06f - 0.06f * selF      // pegas: sedikit melewati 1 lalu mengendap
            3 -> 1f - 0.03f * selF
            else -> 1f
        }
        selPaint.color = baseHl
        selPaint.alpha = (Color.alpha(baseHl) * alpha).toInt().coerceIn(0, 255)
        c.save()
        c.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
        c.scale(scale, scale, selBounds.centerX(), selBounds.centerY())
        c.drawPath(selPath, selPaint)
        c.restore()
    }

    private fun animateSel(phase: Int, fromA: Int, fromB: Int, toA: Int, toB: Int) {
        selAnim?.cancel()
        if (highlightColor != Color.TRANSPARENT) baseHl = highlightColor
        if (baseHl == 0) return
        selPhase = phase
        selFromA = fromA; selFromB = fromB; selToA = toA; selToB = toB
        selF = 0f
        highlightColor = Color.TRANSPARENT
        val a = android.animation.ValueAnimator.ofFloat(0f, 1f)
        when (phase) {
            1 -> { a.duration = Motion.SPRING_MS; a.interpolator = Motion.SPRING }
            2 -> { a.duration = Motion.SPRING_SOFT_MS; a.interpolator = Motion.SPRING_SOFT }
            else -> { a.duration = Motion.FAST + 40L; a.interpolator = Motion.STANDARD }
        }
        a.addUpdateListener { selF = it.animatedValue as Float; invalidate() }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true; endSelAnim() }
            override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) endSelAnim() }
        })
        selAnim = a
        a.start()
    }

    private fun endSelAnim() {
        selPhase = 0
        if (baseHl != 0) highlightColor = baseHl
        invalidate()
    }

    /** Dipanggil dari [onSelectionChanged]: pilih jenis animasi dari perubahan rentang. */
    private fun selChangedAnim(s: Int, e: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        val wasRange = lastSelA != lastSelB
        val isRange = s != e
        val dragging = now - lastSelAt < 140      // pegangan / tekan-lama sedang digeser
        val fa = lastSelA; val fb = lastSelB
        lastSelA = s; lastSelB = e; lastSelAt = now
        if (!Motion.on() || !isAttachedToWindow || layout == null) return
        when {
            !wasRange && isRange -> animateSel(1, s, e, s, e)
            wasRange && !isRange && isFocused -> animateSel(3, fa, fb, fa, fb)
            wasRange && isRange && !dragging && (fa != s || fb != e) -> animateSel(2, fa, fb, s, e)
            // sedang digeser: sorotan yang masih meletup ikut ke rentang baru; animasi lain dihentikan — tanpa jeda
            dragging && selPhase == 1 -> { selToA = s; selToB = e; invalidate() }
            dragging && selPhase != 0 -> selAnim?.cancel()
        }
    }

    companion object Follow {
        private const val MARK_ACTION = 0x7E000100      // rentang id aplikasi; 0x01… milik sistem
        /** Warna sorotan seleksi (sama dengan highlightColor). */
        const val SEL_COLOR = 0x553B5BFF
        const val BASE_TYPE = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        /** Saat terakhir teks/kursor paragraf mana pun berubah (uptime ms) — lihat [EditorScroll]. */
        @JvmStatic var lastChange = 0L
        /** Uji performa: ejaan aktif di semua paragraf (perilaku lama). */
        @JvmStatic var spellAll = false
        /**
         * Perbaikan lag gulir (lihat [onCheckIsTextEditor]). false = perilaku lama, hanya untuk uji A/B.
         */
        @JvmStatic var trackGuard = true
    }

    /**
     * PENYEBAB LAG: Android 15 melacak SETIAP kolom teks yang mengaku "editor" untuk tulisan-tangan stylus
     * (TextView.shouldTrackHandwritingArea → onCheckIsTextEditor, tetap aktif walau tulisan-tangan dimatikan, demi
     * pesan "tidak didukung"). Kolom yang dilacak dipasangi pendengar posisi RenderNode: tiap kali bergeser satu
     * piksel, ia memposting pembaruan → ViewRootImpl memeriksa ulang SEMUA kolom terlacak (MSG 30 & 35, gesture
     * exclusion + keep-clear). Ratusan paragraf/sel × ratusan pesan per frame = kuadratik → < 1 fps saat digulir.
     *
     * Paragraf yang tidak sedang diketik tidak perlu dianggap editor: keyboard (IMM) hanya bertanya pada kolom yang
     * fokus, dan ketukan memakai isTextEditable(), bukan fungsi ini.
     */
    override fun requestFocus(direction: Int, previouslyFocusedRect: android.graphics.Rect?): Boolean {
        if (!isAttachedToWindow) ensureAttached(this)
        return super.requestFocus(direction, previouslyFocusedRect)
    }

    override fun onCheckIsTextEditor(): Boolean {
        // CATATAN: TextView.isTextEditable() → textCanBeSelected() JUGA memakai fungsi ini. Dulu paragraf yang belum
        // fokus selalu menjawab false → tekan-lama / ketuk-ganda tidak bisa memilih kata. Selama jari menyentuh
        // paragraf ini, ia mengaku editor seperti biasa (pelacakan tulisan-tangan hanya sebentar, dilepas saat blur).
        if (trackGuard && !isFocused && !touching) { EdPerf.editorChecks++; return false }
        return super.onCheckIsTextEditor()
    }

    /** Jari sedang menyentuh paragraf ini (seleksi kata saat tekan-lama/ketuk-ganda harus diizinkan). */
    private var touching = false

    // =========================================================================================
    // Seleksi milik Depup (lihat [SelectionKit]): kursor digambar sendiri (isCursorVisible = false mematikan
    // pegangan & kaca pembesar kursor bawaan), tekan-lama / ketuk-ganda / ketuk-tiga ditangani di sini, pegangan &
    // loupe kaca digambar SelectionKit. Pengendali seleksi bawaan tidak dinyalakan lagi.
    // =========================================================================================
    private var tapCount = 0
    private var lastTapUp = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var downX = 0f
    private var downY = 0f
    private var swallow = false           // ketuk-ganda/tiga: seluruh gerakan ditangani sendiri
    private var longDrag = false          // sesudah tekan-lama: geser jari memperluas seleksi
    private var anchorA = 0
    private var anchorB = 0
    private var dragActive = false        // pegangan / tekan-lama sedang digeser (menu kaca menunggu)
    private var focusedAtDown = false
    private var selAtDown = -1

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        val vc = android.view.ViewConfiguration.get(context)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                touching = true
                host.clearSpan()                    // ketukan baru melepas seleksi lintas paragraf
                downX = event.x; downY = event.y
                focusedAtDown = isFocused
                selAtDown = if (selectionStart == selectionEnd) selectionStart else -1
                val near = kotlin.math.hypot(event.x - lastTapX, event.y - lastTapY) < vc.scaledDoubleTapSlop
                val soon = event.eventTime - lastTapUp < android.view.ViewConfiguration.getDoubleTapTimeout()
                tapCount = if (near && soon) tapCount + 1 else 1
                if (tapCount >= 2) {
                    // ketuk dua kali = satu kata, tiga kali = satu kalimat — ditangani sendiri, tidak ke Editor
                    swallow = true
                    val off = getOffsetForPosition(event.x, event.y)
                    val n = tapCount
                    if (tapCount >= 3) tapCount = 0
                    post { if (n >= 3) selectSentence(off) else selectWord(off, true) }
                    return true
                }
                swallow = false
            }
        }
        if (swallow) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                touching = false; swallow = false
                lastTapUp = event.eventTime; lastTapX = event.x; lastTapY = event.y
            }
            return true
        }
        if (longDrag) {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!dragAcross(event.x, event.y)) {
                        val off = getOffsetForPosition(event.x, event.y)
                        if (host.spanActive()) {
                            host.clearSpan()
                            if (!isFocused) { SelectionKit.retarget(this); requestFocus() }
                            SelectionKit.showSelection(this)
                        }
                        setSelection(minOf(anchorA, off), maxOf(anchorB, off))
                        loupeAt(off, event.x)
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    longDrag = false; touching = false
                    tapCount = 0
                    SelectionKit.hideLoupe()
                    // Editor/View melepas status tekan dengan CANCEL (tanpa memindah kursor)
                    val c = android.view.MotionEvent.obtain(event); c.action = android.view.MotionEvent.ACTION_CANCEL
                    super.onTouchEvent(c); c.recycle()
                    // seleksi meluas ke paragraf lain: pegangan & menu milik paragraf yang kini memegang fokus
                    val f = host.spanEnds()?.a ?: this
                    if (f !== this) handleDragging(false, quiet = true)
                    f.handleDragging(false)
                }
            }
            return true
        }
        val r = super.onTouchEvent(event)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_UP -> {
                touching = false
                val quick = event.eventTime - event.downTime < android.view.ViewConfiguration.getLongPressTimeout()
                lastTapUp = if (quick) event.eventTime else 0L
                lastTapX = event.x; lastTapY = event.y
                if (quick && isFocused && selectionStart == selectionEnd) {
                    val hit = if (marked) charAt(event.x, event.y) else -1
                    val f = if (hit >= 0) fmtAt(hit) else null
                    if (f?.note != null) { host.marks.openNote(f.note); return r }     // nomor catatan: buka catatannya
                    // ketukan tunggal: pegangan kursor kaca muncul; mengetuk kursor yang sama = menu Tempel
                    SelectionKit.showCaret(this)
                    // di atas tautan / teks berkomentar: menunya langsung tampil
                    tapped = if (f?.link != null || f?.cm != null || f?.tracked == true && host.revs.view == RevView.ALL) hit else -1
                    if (tapped >= 0 || focusedAtDown && selAtDown == selectionStart) showSelectionMenu()
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> { touching = false; tapCount = 0 }
        }
        return r
    }

    /** Huruf bertautan/berkomentar yang terakhir diketuk (menu kaca menampilkan tindakannya); -1 = bukan. */
    private var tapped = -1
    private var hopFrom = 0

    /** Huruf tepat di bawah titik [x],[y]; nomor catatan (kecil) menerima ketukan sedikit di luar hurufnya. -1 = bukan teks. */
    private fun charAt(x: Float, y: Float): Int {
        val l = layout ?: return -1
        val s = text ?: return -1
        val lx = x - totalPaddingLeft + scrollX; val ly = y - totalPaddingTop + scrollY
        if (ly < 0 || ly > l.height || s.isEmpty()) return -1
        val line = l.getLineForVertical(ly.toInt())
        val slop = 10 * resources.displayMetrics.density
        for (k in l.getLineStart(line) until l.getLineEnd(line)) if (s[k] == NOTE_CHAR) {
            val a = l.getPrimaryHorizontal(k); val b = if (k + 1 < l.getLineEnd(line)) l.getPrimaryHorizontal(k + 1) else l.getLineRight(line)
            if (lx >= minOf(a, b) - slop && lx <= maxOf(a, b) + slop) return k
        }
        if (lx < l.getLineLeft(line) || lx > l.getLineRight(line)) return -1
        val o = l.getOffsetForHorizontal(line, lx)
        val k = if (lx >= l.getPrimaryHorizontal(o)) o else o - 1
        return if (k in l.getLineStart(line) until l.getLineEnd(line)) k else -1
    }

    /** Format huruf ke-[k] (termasuk tautan, komentar, dan nomor catatannya). */
    fun fmtAt(k: Int): CharFmt? {
        val e = text ?: return null
        if (k < 0 || k >= e.length) return null
        return e.getSpans(k, k + 1, FmtSpan::class.java).filter { e.getSpanEnd(it) > k && e.getSpanStart(it) <= k }.maxByOrNull { e.getSpanStart(it) }?.fmt ?: CharFmt.EMPTY
    }

    /** Huruf pertama yang dikomentari [id] di paragraf ini; null = sudah tidak ada. */
    fun firstOf(id: Int): Int? {
        val e = text ?: return null
        return e.getSpans(0, e.length, FmtSpan::class.java).filter { it.fmt.cm?.contains(id) == true && e.getSpanEnd(it) > e.getSpanStart(it) }.minOfOrNull { e.getSpanStart(it) }
    }

    // kilatan sesaat pada teks yang dituju (lompat dari tautan, daftar komentar, atau catatan)
    private var flashA = 0; private var flashB = 0; private var flashF = 0f
    private val flashPath = android.graphics.Path()
    fun flash(from: Int, to: Int) {
        val n = length()
        flashA = from.coerceIn(0, n); flashB = to.coerceIn(flashA, n)
        if (flashA == flashB) return
        if (!Motion.on()) { flashF = 1f; invalidate(); postDelayed({ flashF = 0f; invalidate() }, 900); return }
        android.animation.ValueAnimator.ofFloat(0f, 1f, 1f, 0f).apply {
            duration = 1100; interpolator = Motion.STANDARD
            addUpdateListener { flashF = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    private fun drawFlash(c: Canvas) {
        val l = layout ?: return
        val n = length()
        flashPath.reset(); l.getSelectionPath(flashA.coerceIn(0, n), flashB.coerceIn(0, n), flashPath)
        spanPaint.color = C.ACCENT; spanPaint.alpha = (64 * flashF).toInt()
        c.save(); c.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat()); c.drawPath(flashPath, spanPaint); c.restore()
    }

    /** Rentang huruf di sekitar [k] yang memenuhi [same] (mis. satu tautan utuh). */
    fun runAround(k: Int, same: (CharFmt) -> Boolean): IntRange? {
        val f = readFmts()
        if (k !in f.indices || !same(f[k])) return null
        var a = k; while (a > 0 && same(f[a - 1])) a--
        var b = k; while (b + 1 < f.size && same(f[b + 1])) b++
        return a..b
    }

    override fun performLongClick(): Boolean {
        // tekan-lama = pilih kata, lalu geser jari untuk memperluas (TANPA pengendali Editor bawaan)
        if (!touching) return super.performLongClick()       // aksesibilitas / keyboard: perilaku bawaan
        val off = getOffsetForPosition(downX, downY)
        if (!selectWord(off, false)) return super.performLongClick()
        anchorA = selectionStart; anchorB = selectionEnd
        longDrag = true
        parent?.requestDisallowInterceptTouchEvent(true)   // geser jari memperluas seleksi, BUKAN menggulir halaman
        handleDragging(true)
        loupeAt(off, downX)
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        return true
    }

    /**
     * Tekan-lama lalu geser: jari keluar ke paragraf lain -> seleksi melintas dari kata awal sampai titik di paragraf
     * itu. false = jari masih di paragraf ini.
     */
    private fun dragAcross(x: Float, y: Float): Boolean {
        val sc = SelectionKit.scaffoldOf(this) ?: return false
        val sp = SelectionKit.map(SelectionKit.localToSc(this, sc), x, y)
        val t = host.editorAt(this, sc, sp[0], sp[1])
        if (t == null || t === this) return false
        val inv = android.graphics.Matrix(); SelectionKit.localToSc(t, sc).invert(inv)
        val lp = SelectionKit.map(inv, sp[0], sp[1])
        val off = t.getOffsetForPosition(lp[0], lp[1])
        host.setSpan(this, if (host.isBefore(t, this)) anchorB else anchorA, t, off)
        host.spanEnds()?.a?.let { SelectionKit.showSelection(it) }
        t.loupeAt(off, lp[0])
        return true
    }

    /** Kaca pembesar di posisi jari [x], tegak dikunci ke tengah baris [off]. */
    private fun loupeAt(off: Int, x: Float) {
        val l = layout ?: return
        val line = l.getLineForOffset(off.coerceIn(0, text?.length ?: 0))
        SelectionKit.showLoupe(this, x, (l.getLineTop(line) + l.getLineBottom(line)) / 2f + totalPaddingTop - scrollY)
    }

    /** Pilih kata di sekitar [off]. [menu] = langsung tampilkan menu kaca. false bila tidak ada teks. */
    private fun selectWord(off: Int, menu: Boolean): Boolean {
        val t = text ?: return false
        if (t.isEmpty()) return false
        val o = off.coerceIn(0, t.length)
        val bi = java.text.BreakIterator.getWordInstance()
        bi.setText(t.toString())
        var s = if (bi.isBoundary(o)) o else bi.preceding(o)
        var e = bi.following(s).let { if (it == java.text.BreakIterator.DONE) t.length else it }
        // di spasi / tanda baca: ambil kata sebelumnya (seperti Android)
        if (e <= s || t.substring(s, e).isBlank()) {
            val p = bi.preceding(s.coerceAtLeast(1)).coerceAtLeast(0)
            if (p < s) { e = s; s = p }
        }
        while (e > s && t[e - 1].isWhitespace()) e--
        if (e <= s) return false
        if (!isFocused) requestFocus()
        setSelection(s, e)
        SelectionKit.showSelection(this)
        if (menu) showSelectionMenu()
        return true
    }

    /** Pegangan / tekan-lama sedang digeser: menu kaca menyingkir; dilepas → menu kembali. */
    fun handleDragging(on: Boolean, quiet: Boolean = false) {
        dragActive = on
        if (quiet) return
        if (on) { removeCallbacks(glassShow); SelectionGlass.hide(this) }
        else if (selectionStart != selectionEnd || host.spanActive()) { SelectionKit.showSelection(this); showSelectionMenu() }
    }

    val dragging get() = dragActive

    /** Seleksi lintas paragraf baru dibuat (Pilih semua): pegangan & menu kaca tampil di paragraf ini. */
    fun spanShown() { SelectionKit.showSelection(this); showSelectionMenu() }

    /** Pilih satu kalimat di sekitar [off]: dari sesudah tanda akhir kalimat sebelumnya sampai titik/!/? berikutnya. */
    private fun selectSentence(off: Int) {
        val t = text ?: return
        if (t.isEmpty() || off < 0) return
        val o = off.coerceIn(0, t.length)
        fun end(c: Char) = c == '.' || c == '!' || c == '?' || c == '\n'
        var s = o
        while (s > 0 && !end(t[s - 1])) s--
        while (s < t.length && t[s].isWhitespace()) s++
        var en = o
        while (en < t.length && !end(t[en])) en++
        if (en < t.length && t[en] != '\n') en++       // titiknya ikut terpilih
        if (en <= s) return
        if (!isFocused) requestFocus()
        setSelection(s, en)
        SelectionKit.showSelection(this)
        showSelectionMenu()
    }

    // ---- menu kaca ----
    private var sysMode: android.view.ActionMode? = null      // mode seleksi/sisip Android yang sedang hidup
    private var manualGlass = false                            // menu dibuka sendiri (ketuk tiga kali)
    private var glassSelAt = 0L
    private val glassShow = Runnable { showGlass() }

    private fun glassCallback(insertion: Boolean) = object : android.view.ActionMode.Callback {
        override fun onCreateActionMode(m: android.view.ActionMode, menu: android.view.Menu): Boolean {
            menu.clear(); sysMode = m
            removeCallbacks(glassShow); postDelayed(glassShow, 40)
            return true
        }
        override fun onPrepareActionMode(m: android.view.ActionMode, menu: android.view.Menu): Boolean { menu.clear(); return true }
        override fun onActionItemClicked(m: android.view.ActionMode, item: android.view.MenuItem) = false
        override fun onDestroyActionMode(m: android.view.ActionMode) {
            if (sysMode === m) sysMode = null
            if (!manualGlass) { removeCallbacks(glassShow); SelectionGlass.hide(this@ParaEdit) }
        }
    }

    private fun canPaste(): Boolean = try {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).hasPrimaryClip()
    } catch (_: Throwable) { false }

    /** Tampilkan / pindahkan menu kaca ke seleksi (atau kursor) saat ini. */
    private fun showGlass() {
        if ((sysMode == null && !manualGlass) || dragActive || !isFocused || !isAttachedToWindow) return
        if (host.spanActive()) { host.showSpanMenu(this); return }
        val l = layout ?: return
        val n = text?.length ?: 0
        val a = selectionStart.coerceIn(0, n); val b = selectionEnd.coerceIn(0, n)
        val sel = a != b
        val r = RectF()
        if (sel) {
            selPath.reset(); l.getSelectionPath(minOf(a, b), maxOf(a, b), selPath); selPath.computeBounds(r, true)
        } else {
            val line = l.getLineForOffset(a); val x = l.getPrimaryHorizontal(a)
            r.set(x - 1f, l.getLineTop(line).toFloat(), x + 1f, l.getLineBottom(line).toFloat())
        }
        r.offset((totalPaddingLeft - scrollX).toFloat(), (totalPaddingTop - scrollY).toFloat())
        val items = ArrayList<SelectionGlass.Item>()
        fun act(id: Int, keep: Boolean = false): () -> Unit = {
            onTextContextMenuItem(id)
            if (!keep) { manualGlass = false; sysMode?.finish(); SelectionGlass.hide(this) }
        }
        fun close(then: () -> Unit): () -> Unit = { manualGlass = false; sysMode?.finish(); SelectionGlass.hide(this); then() }
        if (!sel && tapped >= 0) host.marks.tapItems(this, tapped, ::close).let { if (it.isEmpty()) tapped = -1 else items.addAll(it) }
        if (sel && !host.secureMode) {
            items.add(SelectionGlass.Item("Potong", act(android.R.id.cut), R.drawable.ic_cut))
            items.add(SelectionGlass.Item("Salin", act(android.R.id.copy), R.drawable.ic_copy))
        }
        if (canPaste()) items.add(SelectionGlass.Item("Tempel", act(android.R.id.paste), R.drawable.ic_paste))
        if (sel) items.addAll(host.marks.selectionItems(this, ::close))
        if (host.canSelectMore(this)) items.add(SelectionGlass.Item("Pilih semua", act(android.R.id.selectAll, keep = true), R.drawable.ic_full))
        SelectionGlass.reshow = { showGlass() }
        SelectionGlass.show(this, r, items)
    }

    /** Menu kaca untuk seleksi yang dibuat sendiri (ketuk tiga kali). */
    fun showSelectionMenu() {
        manualGlass = true
        removeCallbacks(glassShow)
        if (host.zoomMoving) postDelayed(glassShow, 320) else post(glassShow)
    }

    /** Seleksi berubah: menu menyingkir selama pegangan digeser, lalu kembali ke posisi baru. */
    private fun glassOnSelChanged(s: Int, e: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        val rapid = now - glassSelAt < 140
        glassSelAt = now
        if (manualGlass && s == e) { manualGlass = false; if (sysMode == null) { removeCallbacks(glassShow); SelectionGlass.hide(this); return } }
        if (s != e || s != tapped && s != tapped + 1) tapped = -1
        if (sysMode == null && !manualGlass) return
        removeCallbacks(glassShow)
        if (rapid) { SelectionGlass.hide(this); postDelayed(glassShow, 280) } else postDelayed(glassShow, 30)
    }


    lateinit var para: EPara
    var base: CharFmt = CharFmt(sz = 22)
    var ptPx = 1f
    var autoColor = Color.BLACK
    var suppress = false
    /** Isi editor berbeda dari [para] (perlu sync). Editor bersih tidak disalin ulang saat membuat titik urungkan. */
    var dirty = false
    /** Naik setiap isi berubah — dipakai untuk cache hitungan kata. */
    var version = 0
    private var binding = false
    /** Inden baris pertama yang diterapkan ulang setiap kali teks diikat. */
    private var firstLinePx = 0
    private var insStart = 0
    private var insCount = 0
    /** Paragraf ini memuat tautan, komentar, atau nomor catatan; jumlah nomor catatannya. */
    internal var marked = false; private set
    /** Paragraf ini memuat huruf yang ditambahkan, dihapus, atau diganti formatnya secara terlacak. */
    internal var revised = false; private set
    private var noteCount = 0
    /** Teks & format yang sedang digantikan (hanya bila [marked]). */
    private var cutText = ""
    private var cutFmts: Array<CharFmt>? = null
    /** Kursor tepat sebelum isi berubah (-1 = seleksi): membedakan hapus mundur dari hapus maju. */
    private var caretWas = -1
    /** Paragraf ini memuat teks yang sedang disembunyikan ([HideSpan]). */
    private var hides = false
    private var firstLineSpan: LeadingMarginSpan.Standard? = null

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            if (suppress || !::para.isInitialized) return
            host.beforeEdit(this@ParaEdit)
            caretWas = if (selectionStart == selectionEnd) selectionStart else -1
            cutFmts = if ((marked || host.revs.on) && s != null) readFmts().copyOfRange(start, start + count) else null
            cutText = if (cutFmts != null) s!!.subSequence(start, start + count).toString() else ""
        }

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            insStart = start; insCount = count
        }

        override fun afterTextChanged(e: Editable) {
            if (!binding) { dirty = true; version++; lastChange = android.os.SystemClock.uptimeMillis(); SelectionKit.typed(this@ParaEdit) }
            if (suppress || !::para.isInitialized) return
            val was = marked       // dibaca sebelum dirapikan: teks berkomentar yang habis dihapus membuatnya tidak bertanda lagi
            val pd = host.pending?.takeIf { it.editor === this@ParaEdit && insCount > 0 }
            val track = host.revs.on && cutFmts != null
            // teks yang dihapus orang lain tetapi sedang disembunyikan tidak boleh ikut hilang diam-diam
            if (track || hides && cutFmts?.any { it.del != null } == true) retrack(e, if (track) host.revs.me() else null)
            else if (pd != null || marked && insCount > 0) {
                val f = readFmts()
                val n = minOf(insCount, f.size - insStart)
                if (pd != null) { for (k in insStart until insStart + n) f[k] = pd.fmt; host.pending = null }
                val moved = marked && MarkRules.mend(e, f, insStart, n, cutText, cutFmts, host.marks.linkLook, pd?.fmt, host.marks.edge(this@ParaEdit, false), host.marks.edge(this@ParaEdit, true))
                if (pd != null || moved) setFmts(f)
            }
            cutFmts = null
            normalize()
            if (stage != null) dressStops(e)
            else if (noteCount > 0 && e.count { it == NOTE_CHAR } != noteCount) { recount(); host.marks.notesEdited(this@ParaEdit) }
            val end = minOf(e.length, insStart + insCount)
            val hasNl = insCount > 0 && (insStart until end).any { e[it] == '\n' }
            if (hasNl) {
                if (host.softBreak) host.softBreak = false
                else { val s0 = insStart; val c0 = insCount; post { host.splitAtNewlines(this@ParaEdit, s0, c0) } }
            } else if (insCount > 0 && end > 0 && e[end - 1].isWhitespace() && e[end - 1] != '\t') host.marks.typedSpace(this@ParaEdit, end - 1)
            // paragraf yang tadinya kosong bisa berada di tengah teks yang dikomentari
            if (stage == null && (was || marked || insCount > 0 && insCount == e.length && host.marks.any)) host.marks.refreshSoon()
            host.afterEdit(this@ParaEdit)
        }
    }

    /** Ubahan barusan dicatat sebagai perubahan terlacak milik [me]; null = hanya menjaga coretan yang sudah ada. */
    private fun retrack(e: Editable, me: Rev?) {
        val pd = host.pending?.takeIf { it.editor === this && insCount > 0 }; val cut = cutFmts ?: return
        val f = readFmts(); val n = minOf(insCount, f.size - insStart)
        if (pd != null) { for (k in insStart until insStart + n) f[k] = pd.fmt; host.pending = null }
        MarkRules.mend(e, f, insStart, n, cutText, cut, host.marks.linkLook, pd?.fmt, host.marks.edge(this, false), host.marks.edge(this, true))
        val back = caretWas > insStart; val x = RevRules.edit(e, f, insStart, n, cutText, cut, me, back)
        val was = suppress; suppress = true
        if (x.text.isNotEmpty()) e.insert(x.at, x.text)
        setFmts(x.all); if (x.caret >= 0) setSelection(x.caret.coerceAtMost(e.length))
        suppress = was
        // yang terhapus barusan memang sudah dicoret dan tidak tampak: tombol hapusnya diteruskan ke huruf yang tampak
        if (hides && back && x.count == 0 && x.text.isNotEmpty() && cut.all { it.del != null }) { var j = x.at; while (j > 0 && x.all[j - 1].del != null) j--; if (j > 0) { val to = j; post { text?.let { t -> if (to in 1..t.length) { setSelection(to); t.delete(if (to > 1 && t[to - 1].isLowSurrogate()) to - 2 else to - 1, to) } } } } else setSelection(0) }
        insStart = x.from; insCount = x.count
    }

    init {
        background = null
        // Menu seleksi = kapsul KACA kita ([SelectionGlass]). Bilah mengambang bawaan dikosongkan (menu tanpa item
        // tidak ditampilkan), sementara mode seleksi Android tetap hidup: pegangan, tahan-geser & kaca pembesar jalan.
        // Dokumen terkunci: Salin/Potong tidak pernah ada di menu kaca (dan tetap ditolak di onTextContextMenuItem).
        customSelectionActionModeCallback = glassCallback(false)
        customInsertionActionModeCallback = glassCallback(true)
        // kursor & pegangan bawaan mati (kursor digambar sendiri, pegangan & loupe oleh SelectionKit)
        isCursorVisible = false
        val none = android.graphics.drawable.GradientDrawable().apply { setColor(Color.TRANSPARENT); setSize(1, 1) }
        setTextSelectHandle(none); setTextSelectHandleLeft(none); setTextSelectHandleRight(none)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        // lanskap: keyboard tidak mengambil alih layar penuh — dokumen tetap terlihat saat mengetik
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSingleLine = false
        setHorizontallyScrolling(false)
        // Pemeriksa ejaan HANYA untuk paragraf yang sedang diketik. Setiap EditText yang tampil otomatis mengirim
        // seluruh teksnya ke pemeriksa ejaan keyboard (Gboard) — dokumen 600-an paragraf = ratusan sesi pemeriksaan,
        // lalu garis bawah hasilnya terus menempel → tata letak dihitung ulang tanpa henti: editor patah-patah parah
        // bahkan untuk berkas ratusan KB. Saran keyboard tetap jalan normal saat paragraf difokuskan.
        setRawInputType(if (spellAll) BASE_TYPE else BASE_TYPE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        // Android 13+: tiap kolom teks didaftarkan ke pelacak tulisan-tangan stylus dan posisinya diperbarui setiap
        // kali bergeser — ratusan paragraf/sel ⇒ kerja besar di thread UI pada SETIAP frame gulir. Tidak dipakai di sini.
        if (android.os.Build.VERSION.SDK_INT >= 33) isAutoHandwritingEnabled = false
        minLines = 1
        setPadding(0, 0, 0, 0)
        highlightColor = 0x553B5BFF
        // huruf pengganti nomor catatan hanya boleh masuk lewat aplikasi: dari tempelan/keyboard ia tidak menunjuk apa pun
        filters = arrayOf(android.text.InputFilter { src, a, b, d, s, z ->
            if (!binding && !suppress && host.revs.locked) { host.revs.refuse(); return@InputFilter d.subSequence(s, z) }
            if (binding || suppress || (a until b).none { src[it] == NOTE_CHAR }) null
            else SpannableStringBuilder(src, a, b).also { sb -> for (k in sb.length - 1 downTo 0) if (sb[k] == NOTE_CHAR) sb.delete(k, k + 1) }
        })
        addTextChangedListener(watcher)
        setOnKeyListener { _, kc, ev ->
            if (host.spanActive() && ev.action == KeyEvent.ACTION_DOWN && !ev.isCtrlPressed &&
                (kc == KeyEvent.KEYCODE_DEL || kc == KeyEvent.KEYCODE_FORWARD_DEL || ev.isPrintingKey || kc == KeyEvent.KEYCODE_ENTER)) {
                host.spanDelete()
                kc == KeyEvent.KEYCODE_DEL || kc == KeyEvent.KEYCODE_FORWARD_DEL
            } else if (kc == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && selectionStart == 0 && selectionEnd == 0) {
                host.backspaceAtStart(this); true
            } else false
        }
    }

    fun bind(p: EPara) {
        para = p
        suppress = true; binding = true
        val sb = SpannableStringBuilder(p.text)
        setText(sb, BufferType.EDITABLE)
        setFmts(p.fmts.copyOf())
        applyFirstLine()
        suppress = false; binding = false
        dirty = false; version++
    }

    /** Format per karakter dari span (span yang mulai paling akhir menang bila tumpang tindih). */
    fun readFmts(): Array<CharFmt> {
        val e = text ?: return emptyArray()
        val out = Array(e.length) { CharFmt.EMPTY }
        val spans = e.getSpans(0, e.length, FmtSpan::class.java).sortedBy { e.getSpanStart(it) }
        for (s in spans) {
            val a = e.getSpanStart(s); val b = e.getSpanEnd(s)
            for (k in a until minOf(b, out.size)) out[k] = s.fmt
        }
        return out
    }

    /** Teks [from]..<[to] tanpa yang sudah dihapus secara terlacak. */
    fun liveText(from: Int = 0, to: Int = length()): String {
        val t = text ?: return ""; val z = to.coerceIn(0, t.length); val a = from.coerceIn(0, z); if (!revised) return t.substring(a, z)
        val f = readFmts(); return buildString { for (k in a until z) if (f[k].del == null) append(t[k]) }
    }
    /** Teks untuk pencarian: huruf yang sudah dihapus diganti [NOTE_CHAR], yang dilewati [MarkRules.find]. */
    fun findable(): String { val t = text?.toString().orEmpty(); if (!revised) return t; val f = readFmts(); return String(CharArray(t.length) { if (f[it].del != null) NOTE_CHAR else t[it] }) }

    /** Ganti semua span format dengan segmen-segmen dari [f]. */
    fun setFmts(f: Array<CharFmt>, keepEmpty: CharFmt? = null) {
        val e = text ?: return
        val wasSuppress = suppress
        suppress = true
        if (!binding) { dirty = true; version++ }
        e.getSpans(0, e.length, FmtSpan::class.java).forEach { e.removeSpan(it) }
        if (noteCount > 0) e.getSpans(0, e.length, NoteSpan::class.java).forEach { e.removeSpan(it) }
        if (hides) { e.getSpans(0, e.length, HideSpan::class.java).forEach { e.removeSpan(it) }; hides = false }
        if (stage != null) e.getSpans(0, e.length, android.text.style.ReplacementSpan::class.java).forEach { e.removeSpan(it) }
        var k = 0; var notes = 0; var flds = 0
        marked = false; hasCm = false; revised = false
        val n = minOf(f.size, e.length)
        while (k < n) {
            val g = f[k]
            var j = k + 1
            while (j < n && f[j] == g) j++
            if (g.link != null || g.cm != null || g.note != null || g.fld != null || g.tracked) { marked = true; if (g.cm != null) hasCm = true; if (g.tracked) revised = true }
            if (g.tracked && host.revs.hides(g)) {
                hides = true; if (g.note != null) notes++
                e.setSpan(FmtSpan(g, this), k, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); e.setSpan(HideSpan(), k, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (g.note != null) {
                notes++
                e.setSpan(FmtSpan(g, this), k, k + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                e.setSpan(NoteSpan(g.note, this).also { it.contentDescription = host.marks.spoken(g.note) }, k, k + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (g.fld != null) {
                // huruf bersebelahan dengan isi yang sama tetap isi yang berbeda-beda
                j = k + 1
                e.setSpan(FmtSpan(g, this), k, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                DocField.of(g.fld)?.let { d -> flds++; e.setSpan(FieldSpan(d, this).also { it.contentDescription = d.spoken }, k, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            } else if (g != CharFmt.EMPTY) e.setSpan(FmtSpan(g, this), k, j,
                if (k == 0) Spanned.SPAN_INCLUSIVE_INCLUSIVE else Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            k = j
        }
        noteCount = notes; fldCount = flds
        if (stage != null) dressStops(e)
        if (e.isEmpty() && keepEmpty != null && keepEmpty != CharFmt.EMPTY) e.setSpan(FmtSpan(keepEmpty, this), 0, 0, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        suppress = wasSuppress
    }

    /** Setiap tab di kop mengikuti perhentian tabnya. */
    private fun dressStops(e: android.text.Editable) {
        var k = android.text.TextUtils.indexOf(e, '\t')
        while (k in 0 until e.length) {
            if (e.getSpans(k, k + 1, StopSpan::class.java).none { e.getSpanStart(it) == k && e.getSpanEnd(it) == k + 1 }) e.setSpan(StopSpan(this), k, k + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            k = android.text.TextUtils.indexOf(e, '\t', k + 1)
        }
        fldCount = e.getSpans(0, e.length, FieldSpan::class.java).count { e.getSpanEnd(it) > e.getSpanStart(it) }
    }

    private fun recount() { noteCount = text?.count { it == NOTE_CHAR } ?: 0 }

    /** Nomor catatan di paragraf ini berubah: lebar nomornya diukur ulang. */
    fun renumber() { if (noteCount > 0) { val was = dirty; setFmts(readFmts()); dirty = was } }
    /** Format huruf yang sudah diubah di modelnya ([f] = isi [para]) ditampilkan di sini. */
    fun restyle(f: Array<CharFmt>) { if (f.size == length()) { setFmts(f.copyOf()); dirty = false } }
    val notesIn get() = noteCount

    /** Rapikan span yang tumpang tindih / kosong setelah pengetikan. */
    private fun normalize() {
        val e = text ?: return
        val spans = e.getSpans(0, e.length, FmtSpan::class.java).sortedBy { e.getSpanStart(it) }
        var need = false
        var lastEnd = -1
        for (s in spans) {
            val a = e.getSpanStart(s); val b = e.getSpanEnd(s)
            if ((a == b && e.isNotEmpty()) || a < lastEnd) { need = true; break }
            lastEnd = b
        }
        if (!need) return
        val keep = if (e.isEmpty()) spans.lastOrNull()?.fmt else null
        setFmts(readFmts(), keep)
    }

    fun sync() {
        para.text = text?.toString().orEmpty()
        para.fmts = readFmts()
        dirty = false
    }

    /** Inden baris pertama positif (gantung ditangani oleh label daftar / padding). */
    fun updateFirstLine(px: Int) {
        firstLinePx = px
        applyFirstLine()
    }

    private fun applyFirstLine() {
        val px = firstLinePx
        val e = text ?: return
        firstLineSpan?.let { e.removeSpan(it) }
        firstLineSpan = null
        if (px > 0) {
            val s = LeadingMarginSpan.Standard(px, 0)
            firstLineSpan = s
            val was = suppress; suppress = true
            e.setSpan(s, 0, e.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            suppress = was
        }
    }

    /** Ukur ulang setelah gaya dasar paragraf berubah. */
    fun relayout() {
        val s = selectionStart; val en = selectionEnd
        val was = suppress; suppress = true
        val cur = text
        setText(cur, BufferType.EDITABLE)
        if (s >= 0) runCatching { setSelection(s.coerceAtMost(length()), en.coerceAtMost(length())) }
        suppress = was
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        // kursor dipindah pengguna (panah keyboard, dsb.) -> seleksi lintas paragraf lepas
        if (!suppress && !binding && ::para.isInitialized && host.spanActive() && !host.spanSetting) host.clearSpan()
        if (!suppress && !binding) {
            val tapMove = selStart == selEnd && lastSelA == lastSelB && selStart != lastSelA && touching
            selChangedAnim(selStart, selEnd); glassOnSelChanged(selStart, selEnd)
            if (tapMove) glideCaret()
        } else { lastSelA = selStart; lastSelB = selEnd }
        SelectionKit.refresh()       // pegangan mengikuti (seleksi lepas → pegangan seleksi tidak digambar)
        wakeCaret()
        // kursor tidak pernah berhenti di tengah teks yang disembunyikan
        if (hides && !suppress && !binding && selStart == selEnd) text?.let { t ->
            t.getSpans(selStart, selStart, HideSpan::class.java).firstOrNull { t.getSpanStart(it) < selStart && t.getSpanEnd(it) > selStart }?.let { h -> val to = if (selStart > hopFrom) t.getSpanEnd(h) else t.getSpanStart(h); hopFrom = to; setSelection(to); return }
        }
        hopFrom = selStart
        if (::para.isInitialized && !suppress) {
            // hanya kursor yang sedang dipakai: paragraf yang baru DIBUAT saat dokumen dimuat bertahap juga lewat sini,
            // dan dulu dianggap "kursor pindah" sehingga halaman terus ditarik balik ke kursor
            if (isFocused) lastChange = android.os.SystemClock.uptimeMillis()
            host.onSel(this)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && isFocused) { caretOn = true; caretA = 1f; removeCallbacks(blink); postDelayed(blink, 530); invalidate() }
        else if (!hasWindowFocus) removeCallbacks(blink)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        // fokus: saran & ejaan keyboard aktif; lepas fokus: dimatikan lagi (lihat init) dan garis ejaannya dibuang
        setRawInputType(if (focused || spellAll) BASE_TYPE else BASE_TYPE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        if (!focused && !spellAll) text?.let { t -> for (sp in t.getSpans(0, t.length, android.text.style.SuggestionSpan::class.java)) t.removeSpan(sp) }
        if (!focused) { manualGlass = false; removeCallbacks(glassShow); SelectionGlass.hide(this) }
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        if (focused) { caretOn = true; caretA = 1f; removeCallbacks(blink); postDelayed(blink, 530) } else { removeCallbacks(blink); SelectionKit.hide(this) }
        // lepas fokus: hitung ulang pelacakan (menyetel ini memanggil updatePositionUpdateListener) → pendengar dibuang
        if (!focused && trackGuard && android.os.Build.VERSION.SDK_INT >= 33) isAutoHandwritingEnabled = false
        if (focused && ::para.isInitialized) host.onSel(this)
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        // dokumen terkunci: salin / potong / bagikan / asisten teks ditolak (termasuk dari keyboard & Ctrl+C)
        if (host.secureMode && (id == android.R.id.copy || id == android.R.id.cut || id == android.R.id.shareText || id == android.R.id.textAssist)) {
            host.secureBlocked(); return true
        }
        // seleksi lintas paragraf: aksi bekerja pada seluruh rentang (juga Ctrl+C / Ctrl+X / Ctrl+V)
        if (host.spanActive()) when (id) {
            android.R.id.copy -> { host.spanCopy(); return true }
            android.R.id.cut -> { host.spanCut(); return true }
            android.R.id.paste, android.R.id.pasteAsPlainText -> { host.spanPaste(); return true }
        }
        if (id == android.R.id.selectAll && host.selectAllFrom(this)) return true
        // teks yang sudah dihapus tidak ikut tersalin
        if (revised && (id == android.R.id.copy || id == android.R.id.cut)) {
            val a = minOf(selectionStart, selectionEnd).coerceAtLeast(0); val b = maxOf(selectionStart, selectionEnd).coerceAtLeast(a); val t = DocMarksUi.plain(liveText(a, b))
            if (t.isNotEmpty()) (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("DepUp", t))
            if (id == android.R.id.cut) text?.delete(a, b) else setSelection(b)
            return true
        }
        // nomor catatan tidak ikut tersalin sebagai huruf pengganti
        if ((noteCount > 0 || fldCount > 0) && (id == android.R.id.copy || id == android.R.id.cut)) {
            val a = minOf(selectionStart, selectionEnd); val b = maxOf(selectionStart, selectionEnd)
            var t = text?.substring(a.coerceAtLeast(0), b.coerceAtLeast(0)).orEmpty()
            if (t.indexOf(NOTE_CHAR) >= 0) {
                // isi otomatis tersalin sebagai hasilnya ("Halaman 3")
                if (fldCount > 0) t = buildString { t.forEachIndexed { i, c -> append(if (c == NOTE_CHAR) fmtAt(a + i)?.fld?.let(DocField::of)?.label(stage?.page ?: PageCtx(1)).orEmpty() else c.toString()) } }
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("DepUp", t.replace(NOTE_CHAR.toString(), "")))
                if (id == android.R.id.cut) text?.delete(a, b) else setSelection(b)
                return true
            }
        }
        return if (id == android.R.id.paste) super.onTextContextMenuItem(android.R.id.pasteAsPlainText) else super.onTextContextMenuItem(id)
    }

    // ---- pembaca layar: tautan, komentar, dan catatan paragraf ini sebagai tindakan ----
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (marked && ::para.isInitialized) host.marks.spokenActions(this).forEachIndexed { i, a ->
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(MARK_ACTION + i, a.first))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action in MARK_ACTION until MARK_ACTION + 64) { host.marks.spokenActions(this).getOrNull(action - MARK_ACTION)?.second?.invoke(); return true }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs) ?: return null
        // seleksi lintas paragraf + mengetik: rentang dihapus dulu (jadi satu paragraf), ketikan masuk di posisinya
        return object : InputConnectionWrapper(ic, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (host.spanActive()) host.spanDelete()
                return super.commitText(text, newCursorPosition)
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (host.spanActive()) host.spanDelete()
                return super.setComposingText(text, newCursorPosition)
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (host.spanActive()) { host.spanDelete(); return true }
                if (beforeLength > 0 && selectionStart == 0 && selectionEnd == 0) { host.backspaceAtStart(this@ParaEdit); return true }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
                if (host.spanActive()) { host.spanDelete(); return true }
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (host.spanActive() && event.action == KeyEvent.ACTION_DOWN && !event.isCtrlPressed) {
                    if (event.keyCode == KeyEvent.KEYCODE_DEL || event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL) { host.spanDelete(); return true }
                    if (event.isPrintingKey || event.keyCode == KeyEvent.KEYCODE_ENTER) host.spanDelete()
                }
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DEL && selectionStart == 0 && selectionEnd == 0) {
                    host.backspaceAtStart(this@ParaEdit); return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }
}

/** Ikon garis sederhana untuk pita menu (rata, daftar, inden, spasi, halaman, tabel...). */
class GlyphIcon(ctx: Context, private val kind: Int, private val tint: Int = C.TEXT) : View(ctx) {
    companion object {
        const val ALIGN_L = 0; const val ALIGN_C = 1; const val ALIGN_R = 2; const val ALIGN_J = 3
        const val BULLET = 4; const val NUMBER = 5; const val INDENT_IN = 6; const val INDENT_OUT = 7
        const val SPACING = 8; const val MARGIN = 9; const val PAGE = 10; const val ORIENT = 11
        const val TABLE = 12; const val BREAK = 13; const val ROW_ADD = 14; const val ROW_DEL = 15
        const val COL_ADD = 16; const val COL_DEL = 17; const val PARA_SPACE = 18; const val STYLE = 19
    }

    private val d = ctx.resources.displayMetrics.density
    private val drawRect = RectF()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint; strokeWidth = 1.8f * d; strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint; style = Paint.Style.FILL; textSize = 7.5f * d; typeface = Typeface.DEFAULT_BOLD }
    private val dashPaint = Paint(p).apply { pathEffect = DashPathEffect(floatArrayOf(2 * d, 2 * d), 0f); strokeWidth = 1.2f * d }
    private val actionPaint = Paint(fill).apply { textSize = 11f * d }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val l = w * 0.12f; val r = w * 0.88f; val t = h * 0.2f; val b = h * 0.8f
        val ys = (0 until 4).map { t + (b - t) * it / 3f }
        fun line(x1: Float, y: Float, x2: Float) = c.drawLine(x1, y, x2, y, p)
        when (kind) {
            ALIGN_L -> listOf(1f, .6f, 1f, .7f).forEachIndexed { i, f -> line(l, ys[i], l + (r - l) * f) }
            ALIGN_R -> listOf(1f, .6f, 1f, .7f).forEachIndexed { i, f -> line(r - (r - l) * f, ys[i], r) }
            ALIGN_C -> listOf(1f, .6f, .85f, .5f).forEachIndexed { i, f -> val m = (l + r) / 2; val hw = (r - l) * f / 2; line(m - hw, ys[i], m + hw) }
            ALIGN_J -> ys.forEach { line(l, it, r) }
            BULLET -> listOf(ys[0], (ys[1] + ys[2]) / 2, ys[3]).forEach { y -> c.drawCircle(l + 1.5f * d, y, 1.6f * d, fill); line(l + w * 0.25f, y, r) }
            NUMBER -> listOf(ys[0], (ys[1] + ys[2]) / 2, ys[3]).forEachIndexed { i, y -> c.drawText("${i + 1}", l - 1f * d, y + 2.6f * d, fill); line(l + w * 0.25f, y, r) }
            INDENT_IN, INDENT_OUT -> {
                line(l, ys[0], r); line(l + w * 0.38f, ys[1], r); line(l + w * 0.38f, ys[2], r); line(l, ys[3], r)
                val my = (ys[1] + ys[2]) / 2; val ax = l; val bx = l + w * 0.26f
                if (kind == INDENT_IN) { line(ax, my, bx); c.drawLine(bx, my, bx - 3 * d, my - 3 * d, p); c.drawLine(bx, my, bx - 3 * d, my + 3 * d, p) }
                else { line(ax, my, bx); c.drawLine(ax, my, ax + 3 * d, my - 3 * d, p); c.drawLine(ax, my, ax + 3 * d, my + 3 * d, p) }
            }
            SPACING, PARA_SPACE -> {
                ys.forEach { line(l + w * 0.32f, it, r) }
                val x = l + w * 0.1f
                c.drawLine(x, t - 1 * d, x, b + 1 * d, p)
                c.drawLine(x, t - 1 * d, x - 2.5f * d, t + 2 * d, p); c.drawLine(x, t - 1 * d, x + 2.5f * d, t + 2 * d, p)
                c.drawLine(x, b + 1 * d, x - 2.5f * d, b - 2 * d, p); c.drawLine(x, b + 1 * d, x + 2.5f * d, b - 2 * d, p)
            }
            MARGIN -> {
                drawRect.set(w * .22f, h * .1f, w * .78f, h * .9f); c.drawRect(drawRect, p)
                drawRect.set(w * .32f, h * .22f, w * .68f, h * .78f); c.drawRect(drawRect, dashPaint)
            }
            PAGE -> { drawRect.set(w * .25f, h * .1f, w * .75f, h * .9f); c.drawRect(drawRect, p); line(w * .34f, h * .35f, w * .66f); line(w * .34f, h * .5f, w * .66f); line(w * .34f, h * .65f, w * .56f) }
            ORIENT -> { drawRect.set(w * .12f, h * .3f, w * .7f, h * .75f); c.drawRect(drawRect, p); drawRect.set(w * .45f, h * .12f, w * .88f, h * .62f); c.drawRect(drawRect, p) }
            TABLE, ROW_ADD, ROW_DEL, COL_ADD, COL_DEL -> {
                drawRect.set(l, t, r, b)
                c.drawRect(drawRect, p)
                line(l, t + (b - t) / 3, r); line(l, t + 2 * (b - t) / 3, r)
                c.drawLine(l + (r - l) / 3, t, l + (r - l) / 3, b, p); c.drawLine(l + 2 * (r - l) / 3, t, l + 2 * (r - l) / 3, b, p)
                actionPaint.color = if (kind == ROW_DEL || kind == COL_DEL) C.RED else C.TEAL
                when (kind) {
                    ROW_ADD, COL_ADD -> c.drawText("+", r - 6 * d, b + 2 * d, actionPaint)
                    ROW_DEL, COL_DEL -> c.drawText("−", r - 6 * d, b + 2 * d, actionPaint)
                }
            }
            BREAK -> {
                drawRect.set(w * .25f, h * .05f, w * .75f, h * .4f); c.drawRect(drawRect, p)
                drawRect.set(w * .25f, h * .6f, w * .75f, h * .95f); c.drawRect(drawRect, p)
                c.drawLine(w * .1f, h * .5f, w * .9f, h * .5f, dashPaint)
            }
            STYLE -> { fill.textSize = 13f * d; c.drawText("Aa", l, b, fill) }
        }
    }
}


/**
 * Gulir dokumen editor. Kolom teks yang sedang fokus meminta "tampilkan kursor" setiap kali tata letaknya dihitung
 * ulang (gambar selesai dimuat, blok lanjutan dibangun, kedip pratinjau…) — dulu halaman terus MELOMPAT kembali ke
 * paragraf yang fokus saat digulir, terasa sangat patah-patah bahkan di dokumen ratusan KB. Permintaan itu kini hanya
 * dituruti bila memang ada ketikan / perpindahan kursor barusan, dan tidak pernah selagi jari menggulir atau halaman
 * masih meluncur.
 */
class EditorScroll(ctx: Context) : GlassScrollView(ctx) {
    private var touching = false
    private var lastMove = 0L

    /** Wadah zoom visual; bila dipasang, cubit dua jari memperbesar/memperkecil halaman. */
    var zoomFrame: ZoomFrame? = null
    private var pinching = false
    private val scaleDet = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
            zoomFrame?.zoomBy(d.scaleFactor, d.focusX, d.focusY); SelectionKit.refresh(); return true
        }
    }).apply { isQuickScaleEnabled = false }

    /**
     * Cubit ditangani DI SINI sebelum sampai ke paragraf / gulir: begitu jari kedua turun, isi menerima CANCEL
     * (tidak ada kursor pindah / teks terpilih / gulir tak sengaja), dan semua gerakan sampai jari terakhir
     * terangkat dipakai untuk zoom.
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) glide?.cancel()
        val zf = zoomFrame ?: return super.dispatchTouchEvent(ev)
        scaleDet.onTouchEvent(ev)
        val m = ev.actionMasked
        if (!pinching && m == android.view.MotionEvent.ACTION_POINTER_DOWN) {
            pinching = true; touching = true
            val c = android.view.MotionEvent.obtain(ev); c.action = android.view.MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(c); c.recycle()
        }
        if (pinching) {
            if (m == android.view.MotionEvent.ACTION_UP || m == android.view.MotionEvent.ACTION_CANCEL) {
                pinching = false; touching = false; lastMove = android.os.SystemClock.uptimeMillis()
                zf.settle()
            }
            return true
        }
        val r = super.dispatchTouchEvent(ev)
        // geseran mendatar diambil alih ZoomHScroll, jadi "jari terangkat" tidak pernah sampai ke track()
        if (touching && (m == android.view.MotionEvent.ACTION_UP || m == android.view.MotionEvent.ACTION_CANCEL)) movedByUser()
        return r
    }

    /** Halaman baru saja digeser (termasuk mendatar, lihat [ZoomHScroll]): jangan langsung ditarik balik ke kursor. */
    fun movedByUser(lifted: Boolean = true) {
        if (lifted) touching = false
        lastMove = android.os.SystemClock.uptimeMillis()
    }

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean { track(ev); return super.onInterceptTouchEvent(ev) }
    override fun onTouchEvent(ev: android.view.MotionEvent): Boolean { track(ev); return super.onTouchEvent(ev) }
    private var downX = 0f; private var downY = 0f; private var moved = false
    /** Ketukan terakhir (bukan geser/cubit): posisi di layar gulir & waktunya — untuk zoom otomatis saat mengedit. */
    var tapX = 0f; private set
    var tapY = 0f; private set
    var tapAt = 0L; private set
    /** Ketukan sudah dipakai (mis. untuk zoom otomatis) — tidak dipakai dua kali. */
    fun tapAtConsumed() { tapAt = 0L }
    private fun track(ev: android.view.MotionEvent) {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { touching = true; downX = ev.x; downY = ev.y; moved = false }
            android.view.MotionEvent.ACTION_MOVE -> {
                val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                if (Math.abs(ev.x - downX) > slop || Math.abs(ev.y - downY) > slop) moved = true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                touching = false; lastMove = android.os.SystemClock.uptimeMillis()
                // ketukan = singkat & tidak bergeser. Tekan-lama (memilih kata) BUKAN ketukan: dulu memicu zoom otomatis
                // 200% yang langsung menghapus seleksi yang baru dibuat.
                val short = ev.eventTime - ev.downTime < android.view.ViewConfiguration.getLongPressTimeout()
                if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && !moved && short) { tapX = ev.x; tapY = ev.y; tapAt = lastMove }
            }
        }
    }

    /** Boleh menggulir otomatis ke kursor: bukan selagi jari menggulir / halaman meluncur, dan memang ada ketikan/pindah kursor. */
    fun autoScrollAllowed(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (touching || led) return false
        if (now - ParaEdit.lastChange > 700) return false
        if (now - lastMove < 250 && ParaEdit.lastChange < lastMove) return false
        return true
    }

    private val zoomed get() = zoomFrame?.let { it.zoom != 1f } ?: false
    private var keepOnLayout = false

    private var glide: android.animation.ValueAnimator? = null
    /** Halaman sedang digulir atas perintah: permintaan gulir otomatis dari kolom teks tidak dilayani sampai tiba. */
    private var led = false

    /**
     * Gulir mulus sejauh [dy]; [end] dijalankan setibanya. Bukan [smoothScrollBy]: yang itu meloncat bila diminta lagi dalam
     * 250 md, dan kolom teks yang baru difokuskan selalu memintanya di frame berikutnya. Permintaan baru di tengah jalan
     * berbelok ke tujuan barunya, sentuhan menghentikannya. Tujuan yang jauh didekati dulu, supaya puluhan halaman di
     * antaranya tidak ikut digambar. [command]: perintah pengguna (buka kop, lompat ke judul), bukan sekadar mengikuti kursor.
     */
    fun glideBy(dy: Int, command: Boolean = true, end: () -> Unit = {}) {
        glide?.cancel()
        // dua kali: permintaan kedua dalam 250 md menghentikan luncuran bawaan yang masih berjalan
        smoothScrollBy(0, 0); smoothScrollBy(0, 0)
        val view = height - paddingTop - paddingBottom
        val to = (scrollY + dy).coerceIn(0, maxOf(0, (getChildAt(0)?.height ?: 0) - view))
        if (to == scrollY || view <= 0 || !Motion.on()) { scrollTo(scrollX, to); end(); return }
        if (Math.abs(to - scrollY) > 2.5f * view) scrollTo(scrollX, if (to > scrollY) to - view else to + view)
        val from = scrollY
        led = command
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L + (140 * minOf(1.5f, Math.abs(to - from) / view.toFloat())).toLong(); interpolator = Motion.STANDARD
            addUpdateListener { scrollTo(scrollX, from + Math.round((to - from) * (it.animatedValue as Float))) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var off = false
                override fun onAnimationCancel(a: android.animation.Animator) { off = true; glide = null; led = false }
                override fun onAnimationEnd(a: android.animation.Animator) { if (off) return; glide = null; led = false; end() }
            })
            start()
        }
    }

    /**
     * Saat diperbesar, gulir otomatis bawaan ScrollView (saat fokus pindah / keyboard muncul) menghitung posisi TANPA
     * skala zoom → layar melompat ke tempat acak ketika teks diketuk. Posisi gulir dipertahankan; kursor ditampilkan
     * oleh [ZoomFrame] dengan perhitungan yang memperhitungkan zoom.
     */
    override fun requestChildFocus(child: View?, focused: View?) {
        if (!zoomed && !led) { super.requestChildFocus(child, focused); return }
        val sx = scrollX; val sy = scrollY
        keepOnLayout = isLayoutRequested
        super.requestChildFocus(child, focused)
        if (scrollX != sx || scrollY != sy) scrollTo(sx, sy)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val zf = zoomFrame
        if (zf == null || zf.zoom == 1f && !led) { super.onSizeChanged(w, h, oldw, oldh); return }
        val sx = scrollX; val sy = scrollY
        val smooth = isSmoothScrollingEnabled
        isSmoothScrollingEnabled = false
        super.onSizeChanged(w, h, oldw, oldh)
        isSmoothScrollingEnabled = smooth
        scrollTo(sx, sy)
        // keyboard muncul / layar diputar: tampilkan kursor dengan hitungan yang benar. Keyboard MENUTUP (layar meninggi)
        // tidak menggulir: dulu halaman meloncat ke kursor yang jauh, mis. saat gambar diketuk selagi mengetik
        if ((h < oldh || w != oldw) && !led) post { zf.revealFocus() }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        lastMove = android.os.SystemClock.uptimeMillis()   // termasuk luncuran (fling) setelah jari lepas
        if (t != oldt || l != oldl) SelectionGlass.scrolled(this)   // menu kaca menyingkir, kembali saat gulir berhenti
        if (t != oldt) Cull.scrolled()
    }

    override fun draw(canvas: Canvas) {
        val t = System.nanoTime()
        super.draw(canvas)
        EdPerf.drawNs += System.nanoTime() - t; EdPerf.draws++
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val t0 = System.nanoTime()
        val sx = scrollX; val sy = scrollY
        val keep = keepOnLayout && (zoomed || led)
        keepOnLayout = false
        super.onLayout(changed, l, t, r, b)
        if (keep) {
            val c = getChildAt(0)
            val maxY = if (c == null) 0 else maxOf(0, c.height - (height - paddingTop - paddingBottom))
            scrollTo(sx, sy.coerceIn(0, maxY))
        }
        EdPerf.layoutNs += System.nanoTime() - t0; EdPerf.layouts++
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val t0 = System.nanoTime()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        EdPerf.measureNs += System.nanoTime() - t0; EdPerf.measures++
    }

    override fun requestChildRectangleOnScreen(child: View, rectangle: android.graphics.Rect, immediate: Boolean): Boolean {
        // diperbesar: kotak yang sampai ke sini belum diskala (Android tidak memperhitungkan zoom) — sudah ditangani ZoomFrame
        if (zoomed) return false
        if (!autoScrollAllowed()) return false
        return super.requestChildRectangleOnScreen(child, rectangle, immediate)
    }
}

/**
 * Tata letak per lembar seperti Word: blok dokumen disusun ke lembar berukuran kertas ASLI (rasio & margin dari
 * dokumen) dengan jarak antarlembar. Blok yang tidak muat di sisa lembar pindah utuh ke lembar berikutnya; blok yang
 * lebih tinggi dari satu lembar (tabel/paragraf sangat panjang) dibiarkan melintas. Lembar putih digambar sendiri.
 * Margin kiri/kanan = padding; margin atas/bawah = [mTop]/[mBottom].
 */
class PagedBox(ctx: Context) : android.widget.LinearLayout(ctx), VirtHost {
    /** tinggi ÷ lebar kertas */
    var ratio = 16838f / 11906f
    var mTop = 0
    var mBottom = 0
    var gap = (14 * ctx.resources.displayMetrics.density).toInt()
    /** Mulai di lembar baru sebelum view ini (paragraf "pemisah halaman sebelum"). */
    val breakBefore: MutableSet<View> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
    /** Lembar baru sesudah view ini (blok pemisah halaman). */
    val breakAfter: MutableSet<View> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())
    /** Blok penutup sebuah bagian dokumen: lembar sesudahnya memakai kop & nomor bagian berikutnya. */
    val sectAfter: MutableSet<View> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    /** Satu lembar: bagian dokumennya, nomor yang tampil, dan ruang (px) di atas/bawah area tulisnya. */
    class Sheet { var section = 0; var first = false; var number = 1; var top = 0; var bottom = 0 }
    val sheets = ArrayList<Sheet>()
    var heads: PageHeads? = null
    /** Penggambaran ke berapa: lembar-lembar yang digambar sekaligus memakai angka yang sama. */
    var passes = 0; private set
    /** Tanpa kertas: isi kop digambar di atas lembar dokumennya. */
    var clear = false
    var spacing = SpaceRule()
    /** Letak keterangan "Pemisah Halaman" (tengahnya, px): di lembar yang ditinggalkan, supaya tidak memakan tempat di lembar barunya. */
    private class Cut(val y: Int, val by: View?)
    private val cuts = ArrayList<Cut>()
    /** Ganti halaman milik baris ini terlacak: warna penulisnya, dan apakah ia dihapus. */
    val breakTone: MutableMap<View, Pair<Int, Boolean>> = java.util.WeakHashMap()
    fun seen(t: Float, b: Float) = cull.near(t, b)
    /** Lembar tempat tepi atas blok ke-[i] berada. */
    fun pageOf(i: Int): Int = if (i !in 0 until childCount) 0 else (tops.getOrElse(i) { 0 } / (pageH() + gap)).coerceIn(0, pages - 1)
    fun pageAt(y: Float): Int = (y / (pageH() + gap)).toInt().coerceIn(0, pages - 1)
    var pages = 1
        private set
    var onPages: (Int) -> Unit = {}
    /** Lembar-lembarnya selesai ditata ulang. */
    var onLaid: () -> Unit = {}
    /** false = tanpa pemenggalan lembar (satu kolom panjang) — untuk pengujian performa. */
    var paged = true
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }
    private var tops = IntArray(64)
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val edge = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = 0x24000000 }
    private val shade = Paint().apply { color = 0x12000000 }

    init { orientation = VERTICAL; setWillNotDraw(false) }
    private val cull = CullHelper(this)

    // =========================================================================================
    // Catatan kaki di kaki lembar tempat nomornya berada, catatan akhir sesudah blok terakhir, dan gelembung komentar di
    // margin kanan. Semuanya digambar langsung (bukan view anak): indeks anak = indeks blok dokumen tetap berlaku.
    // =========================================================================================
    /** Satu catatan siap gambar: nomor + isinya. */
    class Foot(val ref: NoteRef, val text: android.text.Layout) { var y = 0; var glow = 0f }
    /** Catatan kaki per blok, urut nomornya; null = dokumen tanpa catatan kaki. */
    var feet: Map<View, List<Foot>>? = null
        set(v) { field = v; requestLayout(); invalidate() }
    var endnotes: List<Foot> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    private val shownFeet = ArrayList<Foot>()
    private val rules = ArrayList<Int>()
    private val den = ctx.resources.displayMetrics.density
    private val ruleH = (9 * den).toInt()
    private val footPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Blok yang memuat perubahan terlacak: bergaris tegak di margin kirinya. */
    private val bars = java.util.IdentityHashMap<View, Long>()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    fun setBars(now: Collection<View>) {
        val set = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>()).also { it.addAll(now) }; if (set.size == bars.size && bars.keys.all { it in set }) return
        val t = if (Motion.on() && isAttachedToWindow) android.os.SystemClock.uptimeMillis() else 0L; bars.keys.retainAll(set); for (v in set) if (v !in bars.keys) bars[v] = t; invalidate()
    }
    private fun drawBars(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis(); val x = (paddingLeft - 9 * den).coerceAtLeast(3 * den); var more = false; barPaint.strokeWidth = 2 * den; barPaint.strokeCap = Paint.Cap.ROUND; barPaint.color = C.ERROR
        for ((v, t0) in bars) {
            if (v.parent !== this || v.visibility == GONE || !cull.near(v.top.toFloat(), v.bottom.toFloat())) continue
            val f = ((now - t0) / 260f).coerceIn(0f, 1f); if (f < 1f) more = true; val e = Motion.STANDARD.getInterpolation(f); val m = (v.top + v.bottom) / 2f; val h = ((v.bottom - v.top) / 2f - 3 * den).coerceAtLeast(2 * den) * e
            barPaint.alpha = (190 * e).toInt(); c.drawLine(x, m - h, x, m + h, barPaint)
        }
        if (more) postInvalidateOnAnimation()
    }

    /** Percakapan komentar di margin: [y] = tengah baris yang dikomentari (dihitung [place]). */
    class Bubble(val root: Int, val tone: Int, val label: String, val done: Boolean) { var y = 0f; var s = 1f; var on = 0f; var seen = false }
    var bubbles: List<Bubble> = emptyList()
        set(v) { field = v; placed = false; invalidate() }
    /** Tinggi tengah baris yang dikomentari, dalam koordinat kotak ini; null = belum tertata. */
    var place: (Bubble) -> Float? = { null }
    private var placed = false
    private val bubble = android.graphics.Path()
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = try { Fonts.head(ctx) } catch (_: Throwable) { Typeface.DEFAULT_BOLD } }
    var onNote: (NoteRef) -> Unit = {}
    var onBubble: (Int) -> Unit = {}

    /** Lebar gelembung: mengikuti margin kanan kertas. */
    private fun bubbleW() = (paddingRight - 6 * den).coerceIn(15 * den, 24 * den)
    private fun bubbleX(): Float = width - maxOf(paddingRight / 2f, bubbleW() / 2f + 2 * den)

    private fun placeBubbles() {
        placed = true
        val gapY = bubbleW() * 1.08f
        var last = -1e9f
        for (b in bubbles.onEach { b -> place(b).let { b.seen = it != null; if (it != null) b.y = it } }.filter { it.seen }.sortedBy { it.y }) {
            if (b.y < last + gapY) b.y = last + gapY
            last = b.y
        }
    }

    /** Tata letak teks berubah tanpa mengubah ukuran kotak ini (mis. baris terpecah lain): posisi gelembung dihitung ulang. */
    fun replaceBubbles() { if (bubbles.isNotEmpty()) { placed = false; invalidate() } }

    private fun drawBubble(c: Canvas, b: Bubble) {
        val w = bubbleW() * b.s * (1f + 0.12f * b.on); val h = w * 0.86f
        if (w < 1f) return
        val x = bubbleX(); val y = b.y
        if (b.on > 0.01f) { footPaint.color = b.tone; footPaint.alpha = (46 * b.on).toInt(); c.drawCircle(x, y, w * 0.86f, footPaint) }
        val l = x - w / 2f; val t = y - h / 2f; val r = h * 0.38f
        bubble.reset()
        bubble.addContinuousRect(l, t, l + w, t + h, r, r, r, h * 0.08f)      // sudut kiri bawah lancip = ekor gelembung
        footPaint.color = if (b.done) 0xFF8A8F99.toInt() else b.tone
        c.drawPath(bubble, footPaint)
        if (b.done) {
            footPaint.color = Color.WHITE; footPaint.style = Paint.Style.STROKE; footPaint.strokeWidth = w * 0.09f; footPaint.strokeCap = Paint.Cap.ROUND; footPaint.strokeJoin = Paint.Join.ROUND
            bubble.reset(); bubble.moveTo(x - w * 0.2f, y + h * 0.02f); bubble.lineTo(x - w * 0.05f, y + h * 0.18f); bubble.lineTo(x + w * 0.22f, y - h * 0.16f)
            c.drawPath(bubble, footPaint); footPaint.style = Paint.Style.FILL
        } else {
            bubbleText.textSize = w * if (b.label.length > 1) 0.42f else 0.5f
            c.drawText(b.label, x, y - (bubbleText.ascent() + bubbleText.descent()) / 2f, bubbleText)
        }
    }

    private var hitFoot: Foot? = null
    private var hitBubble: Bubble? = null
    private var hitX = 0f; private var hitY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                hitX = e.x; hitY = e.y
                val reach = maxOf(bubbleW() * 0.75f, 20 * den)
                hitBubble = if (e.x > width - paddingRight - 6 * den || e.x > bubbleX() - reach) bubbles.filter { it.seen }.minByOrNull { kotlin.math.abs(it.y - e.y) }?.takeIf { kotlin.math.abs(it.y - e.y) < reach } else null
                hitFoot = if (hitBubble != null) null else shownFeet.firstOrNull { e.y >= it.y && e.y < it.y + it.text.height && e.x >= paddingLeft - 8 * den && e.x <= width - paddingRight + 8 * den }
                hitFoot?.let { glow(it, 1f) }
                hitBubble?.let { grow(it, 1f) }
                hitHead = -1
                if (hitFoot == null && hitBubble == null && heads != null && paged) {
                    val p = pageAt(e.y); val s = sheets.getOrNull(p); val at = e.y - p * (pageH() + gap)
                    if (s != null && at >= 0) { if (at < s.top - 2 * den) hitHead = p * 2 else if (at > pageH() - s.bottom + 2 * den && at <= pageH()) hitHead = p * 2 + 1 }
                }
                return hitFoot != null || hitBubble != null || hitHead >= 0
            }
            android.view.MotionEvent.ACTION_MOVE -> if (kotlin.math.hypot(e.x - hitX, e.y - hitY) > android.view.ViewConfiguration.get(context).scaledTouchSlop) letGo()
            android.view.MotionEvent.ACTION_UP -> {
                val f = hitFoot; val b = hitBubble; val h = hitHead
                letGo()
                if (h >= 0) { heads?.tapped(h / 2, h % 2 == 1, e.x, e.y); return true }
                if (f != null) { haptic(this); onNote(f.ref) } else if (b != null) { haptic(this); onBubble(b.root) }
            }
            android.view.MotionEvent.ACTION_CANCEL -> letGo()
        }
        return hitFoot != null || hitBubble != null || e.actionMasked != android.view.MotionEvent.ACTION_DOWN
    }
    private var hitHead = -1
    private fun letGo() { hitHead = -1; hitFoot?.let { glow(it, 0f) }; hitBubble?.let { if (it.root != activeBubble) grow(it, 0f) }; hitFoot = null; hitBubble = null }

    private fun run(from: Float, to: Float, ms: Long, ip: android.view.animation.Interpolator, set: (Float) -> Unit) {
        if (!Motion.on()) { set(to); invalidate(); return }
        android.animation.ValueAnimator.ofFloat(from, to).apply { duration = ms; interpolator = ip; addUpdateListener { set(it.animatedValue as Float); invalidate() }; start() }
    }
    private fun glow(f: Foot, to: Float) = run(f.glow, to, Motion.MED, Motion.STANDARD) { f.glow = it }
    private fun grow(b: Bubble, to: Float) = run(b.on, to, Motion.SPRING_MS, Motion.SPRING) { b.on = it }

    /** Percakapan yang sedang dibuka (gelembungnya membesar); -1 = tidak ada. */
    var activeBubble = -1
        set(v) { if (field != v) { val old = field; field = v; bubbles.forEach { if (it.root == v) grow(it, 1f) else if (it.root == old) grow(it, 0f) } } }
    /** Gelembung [root] muncul memantul (komentar baru) atau mengempis (dihapus) lalu [then]. */
    fun popBubble(root: Int, show: Boolean = true, then: () -> Unit = {}) {
        val b = bubbles.firstOrNull { it.root == root } ?: return then()
        if (!Motion.on()) { b.s = if (show) 1f else 0f; then(); invalidate(); return }
        run(if (show) 0f else b.s, if (show) 1f else 0f, if (show) Motion.SPRING_SOFT_MS else Motion.FAST, if (show) Motion.SPRING_SOFT else Motion.EXIT) { b.s = it }
        if (!show) postDelayed({ then() }, Motion.FAST)
    }
    /** Sorot sebentar catatan [ref] di kaki lembar (baru ditulis atau baru diubah). */
    fun flashFoot(ref: NoteRef) { shownFeet.firstOrNull { it.ref == ref }?.let { f -> glow(f, 1f); postDelayed({ glow(f, 0f) }, 700) } }
    /** Tinggi catatan [ref] di kotak ini; null = tidak tampil. */
    fun footY(ref: NoteRef): Int? = shownFeet.firstOrNull { it.ref == ref }?.y

    override fun virtDetach(i: Int) {
        val c = getChildAt(i); val lp = c.layoutParams
        detachViewFromParent(i); removeDetachedView(c, false); attachViewToParent(c, i, lp)
    }
    override fun virtAttach(i: Int) {
        val c = getChildAt(i); val lp = c.layoutParams
        detachViewFromParent(i); addViewInLayout(c, i, lp, true)
    }
    override fun virtDrop(i: Int) { detachViewFromParent(i); requestLayout(); invalidate() }
    // Anak yang sedang terlepas (virtualisasi) sudah menerima "lepas dari jendela": buang tanpa melepasnya dua kali.
    override fun removeViewAt(index: Int) {
        val c = getChildAt(index)
        if (c != null && !c.isAttachedToWindow && isAttachedToWindow) virtDrop(index) else super.removeViewAt(index)
    }
    override fun removeView(view: View) {
        val i = indexOfChild(view)
        if (i >= 0 && !view.isAttachedToWindow && isAttachedToWindow) virtDrop(i) else super.removeView(view)
    }
    override fun removeViewInLayout(view: View) {
        val i = indexOfChild(view)
        if (i >= 0 && !view.isAttachedToWindow && isAttachedToWindow) { detachViewFromParent(i) } else super.removeViewInLayout(view)
    }
    override fun addFocusables(views: java.util.ArrayList<View>, direction: Int, focusableMode: Int) {
        super.addFocusables(views, direction, focusableMode)
        views.removeAll { !it.isAttachedToWindow && isAttachedToWindow }
    }
    override fun addChildrenForAccessibility(outChildren: java.util.ArrayList<View>) {
        super.addChildrenForAccessibility(outChildren)
        if (isAttachedToWindow) outChildren.removeAll { !it.isAttachedToWindow }
    }
    override fun removeAllViews() { cull.dropDetached(); super.removeAllViews() }

    override fun dispatchDraw(canvas: Canvas) {
        val t = System.nanoTime()
        cull.begin()
        super.dispatchDraw(canvas)
        if (bars.isNotEmpty()) drawBars(canvas)
        if (bubbles.isNotEmpty()) {
            if (!placed) placeBubbles()
            for (b in bubbles) if (b.seen && cull.near(b.y - 40 * den, b.y + 40 * den)) drawBubble(canvas, b)
        }
        EdPerf.boxDrawNs += System.nanoTime() - t; EdPerf.boxDraws++
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (cull.skip(child)) { EdPerf.culled++; return false }
        EdPerf.drawnKids++
        return super.drawChild(canvas, child, drawingTime)
    }

    fun pageH(w: Int = width): Int = Math.round(w * ratio)

    private val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10 * ctx.resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER; typeface = try { Fonts.body(ctx) } catch (_: Throwable) { Typeface.DEFAULT } }
    private fun drawCut(c: Canvas, y: Float, tone: Pair<Int, Boolean>?) {
        val l = paddingLeft.toFloat(); val r = (width - paddingRight).toFloat(); val m = (l + r) / 2; val s = "Pemisah Halaman"; val half = cutPaint.measureText(s) / 2 + 8 * den; val t = maxOf(1f, den / 2)
        cutPaint.color = tone?.first ?: 0xFFC9CDD3.toInt()
        if (m - half > l) { c.drawRect(l, y - t / 2, m - half, y + t / 2, cutPaint); c.drawRect(m + half, y - t / 2, r, y + t / 2, cutPaint) }
        if (tone == null) cutPaint.color = 0xFF80868B.toInt(); cutPaint.isUnderlineText = tone?.second == false; cutPaint.isStrikeThruText = tone?.second == true; c.drawText(s, m, y - (cutPaint.ascent() + cutPaint.descent()) / 2, cutPaint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val ph = if (paged) pageH(w) else Int.MAX_VALUE / 4; val stride = ph + gap
        val hd = if (paged) heads else null
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (tops.size < childCount) tops = IntArray(childCount + 64)
        var page = 0
        var y = 0
        var force = false; var marked = false; var by: View? = null
        var sec = 0; var newSec = false
        var topPx = mTop; var botPx = mBottom
        /** Lembar [page] dibuka: bagiannya, nomornya, dan ruang untuk kop & kakinya. */
        fun open(first: Boolean) {
            if (!paged) return
            while (sheets.size <= page) sheets.add(Sheet())
            val s = sheets[page]
            s.section = sec; s.first = first; s.number = page + 1; s.top = mTop; s.bottom = mBottom
            hd?.frame(s, sheets.getOrNull(page - 1))
            topPx = s.top; botPx = s.bottom
        }
        open(true)
        y = topPx
        fun top() = page * stride + topPx
        fun limit() = page * stride + ph - botPx
        // catatan kaki: [here] duduk di kaki lembar ini setinggi [foot]; [wait] mulai [head] menunggu tempat, urut nomornya
        val notes = if (paged) feet else null
        shownFeet.clear(); rules.clear(); cuts.clear(); placed = false
        var foot = 0; var head = 0
        val here = ArrayList<Foot>(); val wait = ArrayList<Foot>()
        fun cost(f: Foot) = f.text.height + if (here.isEmpty()) ruleH else 0
        /** Lembar ini selesai: tetapkan letak catatannya, lalu buka lembar baru. */
        fun closePage() {
            if (here.isNotEmpty()) {
                var fy = limit() - foot
                rules.add(fy + ruleH / 3); fy += ruleH
                for (f in here) { f.y = fy; shownFeet.add(f); fy += f.text.height }
                here.clear()
            }
            foot = 0
        }
        fun nextPage(first: Boolean = false) { closePage(); page++; open(first) }
        /** Isi berakhir di [y]: yang melintasi lembar dilanjutkan dari lembar tempat ia berakhir. */
        fun settle() { while (y > limit()) nextPage(); if (y < top()) y = top() }
        // jarak sesudah paragraf terakhir, sudah termasuk di y
        var tail = 0
        /** Catatan yang menunggu duduk selama muat di bawah isi lembar ini; sisanya menunggu lembar sesudahnya. */
        fun seat() {
            while (head < wait.size) {
                val f = wait[head]
                if (f.text.height + ruleH > ph - topPx - botPx) {        // lebih tinggi dari satu lembar: mengalir seperti isi dokumen
                    if (here.isNotEmpty()) { nextPage(); y = top() }
                    rules.add(y + ruleH / 3); f.y = y + ruleH; shownFeet.add(f)
                    y = f.y + f.text.height; settle()
                } else if (y + foot + cost(f) <= limit()) { foot += cost(f); here.add(f) } else return
                head++
            }
        }
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            measureChildWithMargins(c, widthMeasureSpec, if (c is EdgeRow) -c.outL - c.outR else 0, unspec, 0)
            val lp = c.layoutParams as LayoutParams
            val tall = c.measuredHeight; var meant = false
            // bagian baru: dimulai di halaman baru dengan kop & nomornya sendiri, kecuali yang menyambung
            if (newSec) {
                newSec = false
                if (hd?.opensPage(sec) == true) { if (y == top() && here.isEmpty()) open(true) else nextPage(true); y = top(); tail = 0; force = false; meant = true }
            }
            val bodyH = (ph - topPx - botPx).coerceAtLeast(1)
            val fresh = y == top() && here.isEmpty()
            /** Jarak di atas blok ini: hilang di puncak lembar, dan tidak dijumlahkan dengan jarak sesudah paragraf di atasnya. */
            fun lead() = if (y == top() && here.isEmpty() && page > 0) (if (spacing.keepTop && meant) lp.topMargin else 0) else spacing.gap(tail, lp.topMargin) - tail
            val own = notes?.get(c)?.takeIf { it.isNotEmpty() }
            // tempat untuk catatannya: semuanya bila satu lembar memuat blok beserta catatannya, kalau tidak cukup yang pertama
            val need = if (own == null) 0 else own.sumOf { it.text.height }.let { if (tall + it + ruleH <= bodyH) it + (if (here.isEmpty()) ruleH else 0) else cost(own[0]) }
            val parts = if (paged) c as? Splits else null; val up = lead()
            // baris yang hanya berisi ganti halaman tinggal di lembar lama, walau lembar itu sudah penuh
            val begins = paged && c in breakBefore
            val cut = paged && c in breakAfter && c !is EdgeRow || begins && (c as? EdgeRow)?.bare?.invoke() == true && i < childCount - 1
            // jarak sesudah paragraf boleh jatuh di luar area tulis: yang harus muat hanya tulisannya
            val full = if (parts != null) y + up + parts.least > limit() - foot else if (tall > bodyH) here.isNotEmpty() else y + up + tall + need > limit() - foot || own != null && head < wait.size
            if (!fresh && (force || !cut && (begins || full))) {
                if (marked || begins) cuts.add(Cut(minOf(y + (10 * den).toInt(), limit() - foot + (6 * den).toInt()), if (marked) by else c))
                meant = meant || begins
                nextPage(); y = top(); tail = 0
            }
            tops[i] = y + lead()
            if (cut) { tops[i] = maxOf(minOf(tops[i], limit() - foot - tall), top()); if (c is EdgeRow) cuts.add(Cut(tops[i] + tall / 2, c)) }
            // daftar isi yang tidak muat berlanjut di lembar berikutnya, baris demi baris
            y = tops[i] + if (parts != null) parts.split(limit() - foot - tops[i]) { val end = limit() - foot; nextPage(); intArrayOf(top() - end, limit() - top()) } else tall
            settle()
            tail = if (parts != null) parts.tail else if (c is EdgeRow) lp.bottomMargin else 0
            y = minOf(y + lp.bottomMargin, limit())
            force = paged && c in breakAfter || cut
            // paragraf yang diakhiri ganti halaman: keterangannya di bawahnya (blok pemisah membawa keterangannya sendiri)
            marked = force && c is EdgeRow && !cut; by = c
            if (hd != null && c in sectAfter) { sec++; newSec = true }
            if (own != null) wait.addAll(own)
            seat()
        }
        while (head < wait.size) { nextPage(); y = top(); seat() }
        // catatan akhir: mengalir sesudah blok terakhir
        if (paged && endnotes.isNotEmpty()) {
            y += ruleH
            if (y + ruleH + endnotes[0].text.height > limit() - foot) { nextPage(); y = top() }
            rules.add(y); y += ruleH
            for (f in endnotes) {
                val h = f.text.height
                if (y + h > limit() - foot && (h <= ph - topPx - botPx || here.isNotEmpty())) { nextPage(); y = top() }
                f.y = y; shownFeet.add(f); y += h
                settle()
            }
        }
        closePage()
        val had = pages
        pages = page + 1
        while (sheets.size > pages) sheets.removeAt(sheets.lastIndex)
        if (had != pages) onPages(pages)
        setMeasuredDimension(w, if (paged) pages * stride - gap else y + mBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val inner = r - l - paddingLeft - paddingRight
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as LayoutParams
            val cw = c.measuredWidth
            val x = when ((if (lp.gravity >= 0) lp.gravity else 0) and android.view.Gravity.HORIZONTAL_GRAVITY_MASK) {
                android.view.Gravity.CENTER_HORIZONTAL -> paddingLeft + (inner - cw) / 2 + lp.leftMargin - lp.rightMargin
                android.view.Gravity.RIGHT, android.view.Gravity.END -> paddingLeft + inner - cw - lp.rightMargin
                else -> paddingLeft + lp.leftMargin - if (c is EdgeRow) c.outL else 0
            }
            c.layout(x, tops[i], x + cw, tops[i] + c.measuredHeight)
        }
        onLaid()
    }

    override fun onDraw(canvas: Canvas) {
        if (!paged) { if (!clear) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paper); return }
        val ph = pageH(); val stride = ph + gap
        val w = width.toFloat()
        for (p in 0 until pages) {
            val top = (p * stride).toFloat()
            canvas.drawRect(1f, top + 2f, w + 1f, top + ph + 2f, shade)
            canvas.drawRect(0f, top, w, top + ph, paper)
            canvas.drawRect(0.5f, top + 0.5f, w - 0.5f, top + ph - 0.5f, edge)
        }
        val hd = heads
        if (shownFeet.isEmpty() && hd == null && cuts.isEmpty()) return
        passes++
        cull.begin()
        for (x in cuts) if (cull.near(x.y - 12 * den, x.y + 12 * den)) drawCut(canvas, x.y.toFloat(), x.by?.let { breakTone[it] })
        if (hd != null) for (p in 0 until minOf(pages, sheets.size)) { val t = (p * stride).toFloat(); if (cull.near(t, t + ph)) hd.draw(canvas, p, sheets[p], t) }
        if (shownFeet.isEmpty()) return
        footPaint.color = 0xFF3C4043.toInt()
        val line = maxOf(1f, 0.6f * den)
        for (r in rules) if (cull.near(r.toFloat(), r.toFloat())) canvas.drawRect(paddingLeft.toFloat(), r.toFloat(), paddingLeft + (width - paddingLeft - paddingRight) * 0.33f, r + line, footPaint)
        for (f in shownFeet) {
            if (!cull.near(f.y.toFloat(), (f.y + f.text.height).toFloat())) continue
            if (f.glow > 0.01f) {
                footPaint.color = C.ACCENT; footPaint.alpha = (30 * f.glow).toInt()
                val m = 5 * den
                canvas.drawContinuousRect(paddingLeft - m, f.y - 1f, width - paddingRight + m, f.y + f.text.height + 1f, 5 * den, footPaint)
            }
            canvas.save(); canvas.translate(paddingLeft.toFloat(), f.y.toFloat()); f.text.draw(canvas); canvas.restore()
        }
    }
}


/**
 * Gambar hanya anak yang dekat layar. Dokumen ratusan paragraf = ribuan view; tanpa ini SETIAP frame gulir merekam
 * dan menyinkronkan seluruh pohon RenderNode ke GPU (thread UI menunggu), padahal yang tampil ± sepersepuluhnya.
 * Anak yang dilewati tetap ada & tetap ditata (kursor, fokus, ukuran lembar tidak berubah) — hanya tidak digambar.
 * Jendela gambar = layar ± 1 layar; begitu gulir mendekati tepi jendela, wadah digambar ulang dengan jendela baru.
 */
object Cull {
    @JvmStatic var on = true
    private val hosts = java.util.WeakHashMap<CullHelper, Boolean>()
    fun register(h: CullHelper) { hosts[h] = true }
    fun scrolled() { if (on) for (h in hosts.keys.toList()) h.recheck() }
    fun invalidateAll() { for (h in hosts.keys.toList()) { h.v.invalidate(); h.scheduleSync() } }
    /** Activity selesai: buang anak terlepas dulu supaya pembongkaran jendela tidak "melepas" mereka dua kali. */
    fun releaseAll() { for (h in hosts.keys.toList()) try { h.dropDetached() } catch (_: Throwable) {} }
    /** Jumlah anak terlepas (diagnosis). */
    fun detachedCount(): Int = hosts.keys.toList().sumOf { h -> (0 until h.v.childCount).count { !h.v.getChildAt(it).isAttachedToWindow } }
}

/** Wadah yang bisa melepas anak dari jendela tanpa mengeluarkannya dari daftar anak (lihat [CullHelper.syncAttach]). */
interface VirtHost {
    fun virtDetach(i: Int)
    fun virtAttach(i: Int)
    /** Keluarkan anak yang SUDAH terlepas dari daftar anak, tanpa pemberitahuan "lepas" kedua. */
    fun virtDrop(i: Int)
}

/**
 * Pasang ulang [v] (dan leluhurnya yang terlepas) ke jendela — sebelum fokus/kursor dipindah ke sana.
 */
fun ensureAttached(v: View) {
    var c: View = v
    var p = c.parent
    while (p is View) {
        if (p is VirtHost && p is android.view.ViewGroup && p.isAttachedToWindow && !c.isAttachedToWindow) {
            val i = p.indexOfChild(c)
            if (i >= 0) { p.virtAttach(i); c.requestLayout() }
        }
        c = p; p = c.parent
    }
}

class CullHelper(val v: android.view.ViewGroup) {
    private var lo = 0; private var hi = -1; private var active = false
    private val loc = IntArray(2)
    init { Cull.register(this) }

    /** Skala total (zoom visual) dari [v] ke layar. */
    private fun scale(): Float {
        var s = 1f; var c: View = v
        while (true) { s *= c.scaleY; c = c.parent as? View ?: break }
        return if (s > 0.01f) s else 1f
    }
    private var marginLocal = 0

    /** Rentang layar dalam koordinat [v]: [top, bottom]; false bila belum terpasang. */
    private fun span(out: IntArray): Boolean {
        if (!v.isAttachedToWindow) return false
        v.getLocationInWindow(loc)
        val h = v.rootView.height
        if (h <= 0) return false
        val s = scale()
        out[0] = (-loc[1] / s).toInt(); out[1] = ((h - loc[1]) / s).toInt()
        marginLocal = (h / s).toInt()
        return true
    }
    private val tmp = IntArray(2)

    /** Dipanggil di awal dispatchDraw: tetapkan jendela gambar untuk rekaman ini. */
    fun begin() {
        scheduleSync()
        active = false
        if (!Cull.on || !span(tmp)) return
        val m = marginLocal
        lo = tmp[0] - m; hi = tmp[1] + m
        active = true
    }

    /** Rentang [t]..[b] jatuh di jendela gambar rekaman ini. */
    fun near(t: Float, b: Float) = !active || b >= lo && t <= hi

    fun skip(c: View): Boolean {
        if (!c.isAttachedToWindow && v.isAttachedToWindow) { scheduleSync(); return true }   // terlepas: tak ada isi untuk digambar
        if (!active) return false
        val t = c.top + c.translationY; val b = c.bottom + c.translationY
        return b < lo || t > hi
    }

    // ---- virtualisasi: lepas dari jendela anak yang jauh dari layar ----
    // Android memasang pendengar posisi (Editor.PositionListener) pada SETIAP kolom teks yang terpasang di jendela;
    // tiap frame ia menghitung posisi kolom itu menelusuri ±20 tingkat view — 662 paragraf ⇒ ±20 ms/frame terbuang
    // (hasilnya hanya dipakai untuk kolom yang sedang diketik). Anak yang terlepas tetap di daftar anak (indeks &
    // tata letak tak berubah, kode penyuntingan tak terganggu), hanya tidak terdaftar di jendela.
    private var pending = false
    private val syncRun = Runnable { pending = false; syncAttach() }
    fun scheduleSync() { if (!pending && v.isAttachedToWindow) { pending = true; v.postOnAnimation(syncRun) } }

    fun syncAttach() {
        val host = v as? VirtHost ?: return
        if (!v.isAttachedToWindow) return
        var attached = 0
        if (!Cull.on) {
            for (i in 0 until v.childCount) if (!v.getChildAt(i).isAttachedToWindow) { host.virtAttach(i); v.getChildAt(i).requestLayout(); attached++ }
            if (attached > 0) v.invalidate()
            return
        }
        if (!span(tmp)) return
        // Jendela terpasang dengan HISTERESIS: pasang bila ≤ 0,6 layar dari tepi layar, lepas baru bila > 1,2 layar.
        // Biaya Editor.PositionListener (tiap frame, per kolom teks terpasang) sebanding dengan jumlah kolom terpasang;
        // jendela lama (±1,5 layar di kedua sisi) memasang ±2× lebih banyak paragraf dari yang perlu. Histeresis
        // mencegah paragraf di tepi jendela dipasang-lepas berulang saat gulir bolak-balik.
        val attachM = marginLocal * 3 / 5; val keepM = marginLocal + marginLocal / 5
        val loA = tmp[0] - attachM; val hiA = tmp[1] + attachM
        val loK = tmp[0] - keepM; val hiK = tmp[1] + keepM
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val on = c.isAttachedToWindow
            if (!on && c.bottom >= loA && c.top <= hiA) {
                host.virtAttach(i)
                // ukur ulang hanya bila anak memang meminta tata letak selama terlepas (mis. isinya diubah lewat kode);
                // bila tidak, posisi & ukurannya masih sah — tanpa ini tiap pemasangan menata ulang SELURUH dokumen
                if (c.isLayoutRequested) c.requestLayout()
                attached++; EdPerf.virtAttach++
            } else if (on && (c.bottom < loK || c.top > hiK) && !c.hasFocus() && c.isLaidOut) {
                host.virtDetach(i); EdPerf.virtDetach++
            }
        }
        if (attached > 0) v.invalidate()
    }

    /** Sebelum seluruh anak dibuang: keluarkan dulu anak yang terlepas dengan aman (tanpa "lepas" dua kali). */
    fun dropDetached() {
        val host = v as? VirtHost
        for (i in v.childCount - 1 downTo 0) {
            val c = v.getChildAt(i)
            if (!c.isAttachedToWindow) { if (host != null && v.isAttachedToWindow) host.virtDrop(i) else v.removeViewInLayout(c) }
        }
    }

    /** Setelah gulir: bila layar tinggal setengah layar dari tepi jendela yang terekam, rekam ulang. */
    fun recheck() {
        if (!active || !v.isShown || !span(tmp)) return
        val half = marginLocal / 2
        val hgt = v.height
        val needLo = (tmp[0] - half).coerceIn(0, hgt); val needHi = (tmp[1] + half).coerceIn(0, hgt)
        if (needLo < lo.coerceIn(0, hgt) || needHi > hi.coerceIn(0, hgt)) { EdPerf.cullRedraws++; v.invalidate() }
        scheduleSync()
    }
}

/** Gulir mendatar halaman: saat diperbesar, gulir otomatis bawaan (tanpa skala zoom) dimatikan — lihat [EditorScroll]. */
class ZoomHScroll(ctx: Context) : android.widget.HorizontalScrollView(ctx) {
    var zoomFrame: ZoomFrame? = null
    private val zoomed get() = zoomFrame?.let { it.zoom != 1f } ?: false
    private var keepOnLayout = false

    override fun requestChildRectangleOnScreen(child: View, rectangle: android.graphics.Rect, immediate: Boolean): Boolean =
        if (zoomed) false else super.requestChildRectangleOnScreen(child, rectangle, immediate)

    override fun requestChildFocus(child: View?, focused: View?) {
        if (!zoomed) { super.requestChildFocus(child, focused); return }
        val sx = scrollX
        keepOnLayout = isLayoutRequested
        super.requestChildFocus(child, focused)
        if (scrollX != sx) scrollTo(sx, 0)
    }

    /**
     * Tinggi tampilan ini = tinggi dokumen, jadi berubah setiap kali blok baru dimuat (atau baris bertambah saat
     * mengetik). Bawaan Android lalu meluncurkan halaman ke tampilan yang fokus, dihitung TANPA skala zoom → halaman
     * yang sedang digeser selalu kembali ke kiri. Saat diperbesar posisi mendatar dipertahankan.
     */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (!zoomed) { super.onSizeChanged(w, h, oldw, oldh); return }
        val sx = scrollX
        val smooth = isSmoothScrollingEnabled
        isSmoothScrollingEnabled = false          // tanpa luncuran yang menyusul sesudah posisi dikembalikan
        super.onSizeChanged(w, h, oldw, oldh)
        isSmoothScrollingEnabled = smooth
        if (scrollX != sx) scrollTo(sx, 0)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l != oldl) { (zoomFrame?.vScroll as? EditorScroll)?.movedByUser(lifted = false); zoomFrame?.panned() }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val sx = scrollX
        val keep = keepOnLayout && zoomed
        keepOnLayout = false
        super.onLayout(changed, l, t, r, b)
        if (keep) {
            val c = getChildAt(0)
            val maxX = if (c == null) 0 else maxOf(0, c.width - (width - paddingLeft - paddingRight))
            scrollTo(sx.coerceIn(0, maxX), 0)
        }
    }
}

/**
 * Zoom VISUAL seperti tampilan cetak Word: halaman ditata SEKALI pada 100% lalu hanya diperbesar/diperkecil sebagai
 * gambar (scale RenderNode). Dulu zoom menata & membangun ulang seluruh dokumen (ribuan view) setiap kali → macet.
 * Ukuran wadah = isi × zoom, jadi gulir tegak & mendatar ([hScroll]) tetap pas. Titik di bawah jari tetap di bawah
 * jari selama dicubit.
 */
class ZoomFrame(ctx: Context) : android.widget.FrameLayout(ctx) {
    var zoom = 1f
        private set
    var minZoom = 0.5f
    var maxZoom = 4f
    var onZoom: ((Float) -> Unit)? = null
    var vScroll: android.widget.ScrollView? = null
    var hScroll: android.widget.HorizontalScrollView? = null
    /** Bagian isi yang tampak mendatar berubah: tepi kiri & kanannya dalam koordinat isi (belum diperbesar). */
    var onPan: ((Float, Float) -> Unit)? = null
    internal fun panned() { val s = hScroll ?: return; val c = getChildAt(0) ?: return; onPan?.invoke((s.scrollX - c.left) / zoom, (s.scrollX - c.left + s.width) / zoom) }
    /** cx, cy (koordinat isi) dan fx, fy (posisi di layar gulir) yang harus tetap berimpit sesudah tata letak. */
    private var anchor: FloatArray? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val c = getChildAt(0)
        if (c == null) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); return }
        val un = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        c.measure(un, un)                 // spesifikasi selalu sama → hasil ukur di-cache, zoom tidak mengukur ulang isi
        val cw = c.measuredWidth; val ch = c.measuredHeight
        var w = Math.round(cw * zoom); var h = Math.round(ch * zoom)
        w = maxOf(w, if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else cw)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) h = maxOf(h, MeasureSpec.getSize(heightMeasureSpec))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val c = getChildAt(0) ?: return
        val cw = c.measuredWidth; val ch = c.measuredHeight
        val sw = cw * zoom
        val x = if (sw < width) ((width - sw) / 2f).toInt() else 0
        c.pivotX = 0f; c.pivotY = 0f; c.scaleX = zoom; c.scaleY = zoom
        c.layout(x, 0, x + cw, ch)
        anchor?.let { a ->
            anchor = null
            hScroll?.scrollTo(Math.round(c.left + a[0] * zoom - a[2]), 0)
            vScroll?.scrollTo(0, Math.round(c.top + a[1] * zoom - a[3]))
        }
        Cull.scrolled()
        panned()
    }

    /** Ubah zoom dengan faktor [f]; (fx, fy) = titik fokus relatif terhadap layar gulir. */
    fun zoomBy(f: Float, fx: Float, fy: Float) = zoomTo(zoom * f, fx, fy)

    fun zoomTo(z: Float, fx: Float, fy: Float) {
        SelectionKit.refresh()   // pegangan seleksi ikut posisi baru
        val nz = z.coerceIn(minZoom, maxZoom)
        if (Math.abs(nz - zoom) < 1e-4f) return
        val c = getChildAt(0) ?: return
        // titik di layar gulir → titik di wadah ini: bilah atas menambah jarak di awal isi gulir. Tanpa ini halaman
        // melompat setinggi bilah itu setiap kali diperbesar.
        val px = fx - edgeIn(hScroll, true); val py = fy - edgeIn(vScroll, false)
        val fxAbs = (hScroll?.scrollX ?: 0) + px; val fyAbs = (vScroll?.scrollY ?: 0) + py
        anchor = floatArrayOf((fxAbs - c.left) / zoom, (fyAbs - c.top) / zoom, px, py)
        zoom = nz
        requestLayout(); invalidate()
        onZoom?.invoke(zoom)
    }

    /** Jarak tepi wadah ini dari awal isi layar gulir [s]. */
    private fun edgeIn(s: View?, across: Boolean): Int {
        var n = 0; var v: View = this
        while (v !== s) { n += if (across) v.left else v.top; v = v.parent as? View ?: return 0 }
        return n
    }

    /**
     * Kotak [r] (koordinat isi, belum diskala) dibuat terlihat: dikali zoom, lalu layar gulir tegak & mendatar
     * digeser seperlunya (dengan sedikit ruang). Dipanggil untuk kursor saat mengetik / mengetuk.
     */
    fun reveal(r: android.graphics.RectF, smooth: Boolean = true) {
        val c = getChildAt(0) ?: return
        val vs = vScroll ?: return; val hs = hScroll
        val l = c.left + r.left * zoom; val t = c.top + r.top * zoom
        val rr = c.left + r.right * zoom; val b = c.top + r.bottom * zoom
        val mx = 24f * resources.displayMetrics.density; val my = 40f * resources.displayMetrics.density
        // tegak
        val vh = vs.height - vs.paddingTop - vs.paddingBottom
        var ny = vs.scrollY
        if (b - t + 2 * my > vh) ny = (t - my).toInt()
        else if (t - my < ny) ny = (t - my).toInt()
        else if (b + my > ny + vh) ny = (b + my - vh).toInt()
        ny = ny.coerceIn(0, maxOf(0, height - vh))
        // mendatar
        var nx = hs?.scrollX ?: 0
        if (hs != null) {
            val vw = hs.width
            if (rr - l + 2 * mx > vw) nx = (l - mx).toInt()
            else if (l - mx < nx) nx = (l - mx).toInt()
            else if (rr + mx > nx + vw) nx = (rr + mx - vw).toInt()
            nx = nx.coerceIn(0, maxOf(0, width - vw))
        }
        if (smooth) { if (ny != vs.scrollY) (vs as? EditorScroll)?.glideBy(ny - vs.scrollY, false) ?: vs.smoothScrollTo(0, ny); if (hs != null && nx != hs.scrollX) hs.smoothScrollTo(nx, 0) }
        else { vs.scrollTo(0, ny); hs?.scrollTo(nx, 0) }
    }

    /** Ubah kotak [r] dalam koordinat [v] ke koordinat isi (anak langsung wadah ini); false bila [v] bukan keturunannya. */
    private fun toContent(v: View, r: android.graphics.RectF): Boolean {
        val c = getChildAt(0) ?: return false
        var x: View = v
        while (x !== c) {
            r.offset((x.left - x.scrollX).toFloat(), (x.top - x.scrollY).toFloat())
            x = x.parent as? View ?: return false
        }
        return true
    }

    /** Tampilkan kursor kolom teks yang sedang fokus (mis. sesudah keyboard muncul / zoom berubah). */
    fun revealFocus(smooth: Boolean = true) {
        val f = findFocus() ?: return
        val r = android.graphics.RectF()
        val tv = f as? android.widget.TextView
        val lay = tv?.layout
        if (tv != null && lay != null) {
            val off = tv.selectionEnd.coerceIn(0, tv.text.length)
            val line = lay.getLineForOffset(off)
            val x = lay.getPrimaryHorizontal(off) + tv.totalPaddingLeft
            r.set(x - 2f, (lay.getLineTop(line) + tv.totalPaddingTop).toFloat(), x + 2f, (lay.getLineBottom(line) + tv.totalPaddingTop).toFloat())
        } else r.set(0f, 0f, f.width.toFloat(), f.height.toFloat())
        if (toContent(f, r)) reveal(r, smooth)
    }

    /** Permintaan "tampilkan kotak ini" dari kolom teks (kursor): saat diperbesar, dihitung di sini dengan skala zoom. */
    override fun requestChildRectangleOnScreen(child: View, rectangle: android.graphics.Rect, immediate: Boolean): Boolean {
        if (zoom == 1f) return false                      // 100%: jalur bawaan (sudah benar)
        if ((vScroll as? EditorScroll)?.autoScrollAllowed() == false) return true
        reveal(android.graphics.RectF(rectangle), !immediate)
        return true
    }

    private var anim: android.animation.ValueAnimator? = null
    /** Zoom halus sedang berjalan: menu teks menunggu, supaya tidak berkedip saat halaman bergeser. */
    val moving: Boolean get() = anim?.isRunning == true

    /** Zoom halus ke [z] dengan titik (fx, fy) di layar gulir tetap di tempatnya; lalu kursor ditampilkan. */
    fun animateZoomTo(z: Float, fx: Float, fy: Float) {
        anim?.cancel()
        val from = zoom
        val to = z.coerceIn(minZoom, maxZoom)
        if (Math.abs(to - from) < 1e-3f) { revealFocus(); return }
        anim = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = 220
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { zoomTo(it.animatedValue as Float, fx, fy) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { post { revealFocus() } }
            })
            start()
        }
    }

    /** Jari terangkat: dekat 100% → pas 100%. */
    fun settle() {
        if (zoom != 1f && Math.abs(zoom - 1f) < 0.06f) {
            val vs = vScroll
            zoomTo(1f, (vs?.width ?: 0) / 2f, (vs?.height ?: 0) / 2f)
        }
    }
}

/** Wadah baris tabel yang ikut di-cull (tabel panjang bisa setinggi beberapa layar). */
class CullLinear(ctx: Context) : android.widget.LinearLayout(ctx), VirtHost {
    private val cull = CullHelper(this)
    override fun virtDetach(i: Int) {
        val c = getChildAt(i); val lp = c.layoutParams
        detachViewFromParent(i); removeDetachedView(c, false); attachViewToParent(c, i, lp)
    }
    override fun virtAttach(i: Int) {
        val c = getChildAt(i); val lp = c.layoutParams
        detachViewFromParent(i); addViewInLayout(c, i, lp, true)
    }
    override fun virtDrop(i: Int) { detachViewFromParent(i); requestLayout(); invalidate() }
    // Anak yang sedang terlepas (virtualisasi) sudah menerima "lepas dari jendela": buang tanpa melepasnya dua kali.
    override fun removeViewAt(index: Int) {
        val c = getChildAt(index)
        if (c != null && !c.isAttachedToWindow && isAttachedToWindow) virtDrop(index) else super.removeViewAt(index)
    }
    override fun removeView(view: View) {
        val i = indexOfChild(view)
        if (i >= 0 && !view.isAttachedToWindow && isAttachedToWindow) virtDrop(i) else super.removeView(view)
    }
    override fun removeViewInLayout(view: View) {
        val i = indexOfChild(view)
        if (i >= 0 && !view.isAttachedToWindow && isAttachedToWindow) { detachViewFromParent(i) } else super.removeViewInLayout(view)
    }
    override fun addFocusables(views: java.util.ArrayList<View>, direction: Int, focusableMode: Int) {
        super.addFocusables(views, direction, focusableMode)
        views.removeAll { !it.isAttachedToWindow && isAttachedToWindow }
    }
    override fun addChildrenForAccessibility(outChildren: java.util.ArrayList<View>) {
        super.addChildrenForAccessibility(outChildren)
        if (isAttachedToWindow) outChildren.removeAll { !it.isAttachedToWindow }
    }
    override fun removeAllViews() { cull.dropDetached(); super.removeAllViews() }

    override fun dispatchDraw(canvas: Canvas) { cull.begin(); super.dispatchDraw(canvas) }
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (cull.skip(child)) { EdPerf.culled++; return false }
        EdPerf.drawnKids++
        return super.drawChild(canvas, child, drawingTime)
    }
}

/**
 * Profiler sampling (diagnosis): utas latar memotret tumpukan panggilan thread UI tiap [intervalMs] dan menghitung
 * fungsi mana yang paling sering sedang berjalan (daun) / ada di tumpukan (inklusif). Menunjukkan PERSIS kode
 * framework mana yang memakan waktu, tanpa perlu Android Studio.
 */
class StackSampler(private val intervalMs: Long = 2) {
    private val leaf = HashMap<String, Int>()
    private val incl = HashMap<String, Int>()
    private val chains = HashMap<String, Int>()
    private var n = 0
    @Volatile private var running = false
    private var th: Thread? = null

    private fun fmt(f: StackTraceElement) = f.className.substringAfterLast('.') + "." + f.methodName

    fun start() {
        running = true
        val main = android.os.Looper.getMainLooper().thread
        th = Thread {
            while (running) {
                val st = try { main.stackTrace } catch (_: Throwable) { emptyArray<StackTraceElement>() }
                if (st.isNotEmpty()) synchronized(this) {
                    n++
                    val l = fmt(st[0]); leaf[l] = (leaf[l] ?: 0) + 1
                    val seen = HashSet<String>()
                    for (f in st) { val k = fmt(f); if (seen.add(k)) incl[k] = (incl[k] ?: 0) + 1 }
                    val c = st.take(9).joinToString(" < ") { fmt(it) }
                    chains[c] = (chains[c] ?: 0) + 1
                }
                try { Thread.sleep(intervalMs) } catch (_: InterruptedException) { break }
            }
        }.apply { name = "depup-sampler"; priority = Thread.MAX_PRIORITY; isDaemon = true; start() }
    }

    fun stop() { running = false; try { th?.join(300) } catch (_: Exception) {} }

    private val ROOTS = setOf("ZygoteInit.main", "RuntimeInit\$MethodAndArgsCaller.run", "Method.invoke", "ActivityThread.main",
        "Looper.loop", "Looper.loopOnce", "Handler.dispatchMessage", "Handler.handleCallback",
        "Choreographer\$FrameDisplayEventReceiver.run", "Choreographer.doFrame", "Choreographer.doCallbacks",
        "Choreographer\$CallbackRecord.run", "ViewRootImpl\$TraversalRunnable.run", "ViewRootImpl.doTraversal")

    @Synchronized fun report(): String {
        if (n == 0) return "sampel: 0 (gagal membaca tumpukan)\n"
        fun pc(c: Int) = "%.0f%%".format(c * 100.0 / n)
        val sb = StringBuilder("sampel tumpukan thread UI: $n\n daun teratas:\n")
        leaf.entries.sortedByDescending { it.value }.take(8).forEach { sb.append("  ${pc(it.value)} ${it.key}\n") }
        sb.append(" inklusif teratas:\n")
        incl.entries.filter { it.key !in ROOTS }.sortedByDescending { it.value }.take(14).forEach { sb.append("  ${pc(it.value)} ${it.key}\n") }
        sb.append(" jalur terpanas:\n")
        chains.entries.sortedByDescending { it.value }.take(4).forEach { sb.append("  ${pc(it.value)} ${it.key}\n") }
        return sb.toString()
    }
}

/** Penghitung performa editor (sementara, untuk diagnosis di HP pengguna). Semua di thread UI. */
object EdPerf {
    var measureNs = 0L; var measures = 0
    var layoutNs = 0L; var layouts = 0
    var drawNs = 0L; var draws = 0
    var paraMeasureNs = 0L; var paraMeasures = 0
    var paraDrawNs = 0L; var paraDraws = 0
    var paraRequests = 0
    var slowMsgMs = 0L; var slowMsg = ""
    var reqWho = ""
    var editorChecks = 0
    var msgAllMs = 0L
    var boxDrawNs = 0L; var boxDraws = 0; var culled = 0; var drawnKids = 0; var cullRedraws = 0
    var virtAttach = 0; var virtDetach = 0
    var glassRecNs = 0L; var glassRecs = 0; var glassBarNs = 0L; var glassBars = 0
    var rootMeasureNs = 0L; var rootMeasures = 0; var rootLayoutNs = 0L; var rootLayouts = 0
    // pemecahan waktu frame di thread UI (ns, dijumlah): mulai pesan → anim selesai → onDraw → pesan selesai
    var frameMsgStart = 0L; var stampAnim = 0L; var stampPre = 0L; var stampDraw = 0L
    var stampPreLast = 0L; var stampScroll = 0L
    var phN = 0; var phAnim = 0L; var phLayout = 0L; var phPre = 0L; var phDraw = 0L
    var phPreRest = 0L; var phPreN = 0; var phScroll = 0L; var phScrollN = 0; var phToDraw = 0L
    /** Dipanggil saat pesan frame Choreographer selesai. */
    fun frameDone(end: Long) {
        val s0 = frameMsgStart
        if (s0 != 0L && stampDraw > s0) {
            val a = if (stampAnim > s0) stampAnim else s0
            val p = if (stampPre > a) stampPre else stampDraw
            phN++; phAnim += a - s0; phLayout += p - a; phPre += stampDraw - p; phDraw += end - stampDraw
            // pecahan preDraw: [preDraw kita → preDraw terakhir] · [→ sesudah pendengar gulir] · [→ onDraw]
            if (stampPreLast in p..stampDraw) {
                phPreN++; phPreRest += stampPreLast - p
                if (stampScroll in stampPreLast..stampDraw) { phScrollN++; phScroll += stampScroll - stampPreLast; phToDraw += stampDraw - stampScroll }
            }
        }
        frameMsgStart = 0L
    }
    /** TOTAL_DURATION tiap frame (ns) — untuk persentil. */
    val frameTotals = ArrayList<Long>()
    /** Total waktu thread UI per jenis pesan (ms) & jumlahnya. */
    val msgTotal = HashMap<String, LongArray>()
    fun addMsg(name: String, ms: Long) { val a = msgTotal.getOrPut(name) { LongArray(2) }; a[0] += ms; a[1]++; msgAllMs += ms }

    private val VRI = mapOf(1 to "INVALIDATE", 2 to "INVALIDATE_RECT", 4 to "RESIZED", 5 to "RESIZED_REPORT",
        6 to "WINDOW_FOCUS_CHANGED", 7 to "DISPATCH_INPUT_EVENT", 13 to "CHECK_FOCUS", 19 to "PROCESS_INPUT_EVENTS",
        21 to "CLEAR_A11Y_FOCUS", 24 to "SYNTHESIZE_INPUT", 29 to "INSETS_CONTROL_CHANGED",
        30 to "SYSTEM_GESTURE_EXCLUSION_CHANGED", 35 to "KEEP_CLEAR_RECTS_CHANGED", 36 to "REPORT_KEEP_CLEAR_RECTS")

    /** ">>>>> Dispatching to Handler (kelas) {hash} callback: what" → nama ringkas yang bisa dibaca. */
    fun msgKey(line: String): String {
        val h = line.substringAfter("Handler (", "").substringBefore(')')
        val rest = line.substringAfter("} ", line)
        val cb = rest.substringBeforeLast(": ").substringBefore('@')
        val what = rest.substringAfterLast(": ").trim().toIntOrNull()
        val hs = h.substringAfterLast('.')
        return if (cb != "null" && cb.isNotEmpty()) "${cb.substringAfterLast('.')} [$hs]"
        else if (h.endsWith("ViewRootImpl\$ViewRootHandler")) "ViewRoot#$what ${VRI[what] ?: ""}"
        else "$hs#$what"
    }
    // FrameMetrics (ns): jumlah & maks per fase
    private val sum = LongArray(9); private val mx = LongArray(9); private var fm = 0
    fun addFrame(vararg v: Long) { fm++; frameTotals.add(v[8]); for (i in v.indices) { sum[i] += v[i]; if (v[i] > mx[i]) mx[i] = v[i] } }
    val frames get() = fm
    fun reset() {
        measureNs = 0; measures = 0; layoutNs = 0; layouts = 0; drawNs = 0; draws = 0; paraMeasureNs = 0; paraMeasures = 0
        paraDrawNs = 0; paraDraws = 0; paraRequests = 0; slowMsgMs = 0; slowMsg = ""; reqWho = ""; msgTotal.clear()
        editorChecks = 0; msgAllMs = 0; frameTotals.clear()
        boxDrawNs = 0; boxDraws = 0; culled = 0; drawnKids = 0; cullRedraws = 0; virtAttach = 0; virtDetach = 0
        glassRecNs = 0; glassRecs = 0; glassBarNs = 0; glassBars = 0
        rootMeasureNs = 0; rootMeasures = 0; rootLayoutNs = 0; rootLayouts = 0
        phN = 0; phAnim = 0; phLayout = 0; phPre = 0; phDraw = 0
        phPreRest = 0; phPreN = 0; phScroll = 0; phScrollN = 0; phToDraw = 0
        java.util.Arrays.fill(sum, 0); java.util.Arrays.fill(mx, 0); fm = 0
    }
    fun summary(): String {
        fun ms(ns: Long) = ns / 1_000_000
        val names = arrayOf("tunda", "input", "anim", "ukur", "gambar", "sinkron", "GPU-cmd", "swap", "TOTAL")
        val sb = StringBuilder()
        sb.append("ukur ${measures}x ${ms(measureNs)}ms tata ${layouts}x ${ms(layoutNs)}ms gbr ${draws}x ${ms(drawNs)}ms\n")
        sb.append("para-ukur ${paraMeasures}x ${ms(paraMeasureNs)}ms minta ${paraRequests}x\n")
        if (fm > 0) {
            sb.append("frame $fm, rata/maks ms:\n")
            for (i in names.indices) sb.append(names[i]).append(' ').append(ms(sum[i] / fm)).append('/').append(ms(mx[i])).append(if (i % 3 == 2) "\n" else "  ")
        }
        if (slowMsgMs > 0) sb.append("pesan terlama ${slowMsgMs}ms: $slowMsg\n")
        msgTotal.entries.sortedByDescending { it.value[0] }.take(3).forEach { (k, v) -> sb.append("Σ ${v[0]}ms ${v[1]}x: ${k.take(60)}\n") }
        if (reqWho.isNotEmpty()) sb.append("peminta ukur: $reqWho")
        return sb.toString()
    }

    /** Laporan lengkap satu putaran uji (wall = lama putaran, ns). */
    fun report(wallNs: Long, callbacks: Int, scrolledPx: Int, gcN: Long, gcMs: Long): String {
        fun ms(ns: Long) = ns / 1_000_000
        val sec = wallNs / 1e9
        val sb = StringBuilder()
        sb.append("frame digambar $fm (%.1f fps) · callback $callbacks · gulir ${scrolledPx}px\n".format(fm / sec))
        if (frameTotals.isNotEmpty()) {
            val s = frameTotals.sorted()
            fun pc(q: Double) = ms(s[((s.size - 1) * q).toInt()])
            val jank = s.count { it > 16_700_000L }
            sb.append("frame ms p50 ${pc(0.5)} · p90 ${pc(0.9)} · p99 ${pc(0.99)} · maks ${ms(s.last())} · >16ms ${jank}x\n")
            val names = arrayOf("tunda", "input", "anim", "ukur", "gambar", "sinkron", "GPU", "swap")
            sb.append("fase rata: ")
            for (i in names.indices) sb.append(names[i]).append(' ').append("%.1f".format(sum[i] / fm / 1e6)).append(if (i == 3) "\n  " else " ")
            sb.append('\n')
        }
        sb.append("thread UI sibuk ${msgAllMs}ms (%.0f%%) · GC ${gcN}x ${gcMs}ms\n".format(msgAllMs / 10.0 / sec))
        sb.append("traversal: ukur ${measures}x ${ms(measureNs)}ms · tata ${layouts}x ${ms(layoutNs)}ms · gambar ${draws}x ${ms(drawNs)}ms\n")
        if (phN > 0) sb.append("thread UI per frame ($phN): anim %.1f · ukur+tata %.1f · preDraw %.1f · rekam+sinkron %.1f ms\n"
            .format(phAnim / phN / 1e6, phLayout / phN / 1e6, phPre / phN / 1e6, phDraw / phN / 1e6))
        if (phPreN > 0) sb.append("  preDraw dipecah ($phPreN): pendengar-preDraw lain %.1f".format(phPreRest / phPreN / 1e6) +
            (if (phScrollN > 0) " · scrollToFocus+pendengar-gulir %.1f · sisa→onDraw %.1f ms ($phScrollN)".format(phScroll / phScrollN / 1e6, phToDraw / phScrollN / 1e6) else " · (gulir tak terpicu)") + "\n")
        sb.append("akar: ukur ${rootMeasures}x ${ms(rootMeasureNs)}ms · tata ${rootLayouts}x ${ms(rootLayoutNs)}ms\n")
        sb.append("lembar: rekam ${boxDraws}x ${ms(boxDrawNs)}ms · anak digambar ${drawnKids} · dilewati ${culled} · rekam-ulang-cull ${cullRedraws} · pasang ${virtAttach} · lepas ${virtDetach} · terlepas kini ${Cull.detachedCount()}\n")
        sb.append("kaca: rekam isi ${glassRecs}x ${ms(glassRecNs)}ms · gambar bilah ${glassBars}x ${ms(glassBarNs)}ms\n")
        sb.append("ParaEdit: ukur ${paraMeasures}x ${ms(paraMeasureNs)}ms · gambar ${paraDraws}x ${ms(paraDrawNs)}ms · minta-ukur ${paraRequests}x · cek-editor ${editorChecks}x\n")
        sb.append("pesan thread UI (total ms · jumlah · rata):\n")
        msgTotal.entries.sortedByDescending { it.value[0] }.take(6).forEach { (k, v) ->
            sb.append("  ${v[0]} · ${v[1]}x · %.2f  ".format(v[0].toDouble() / v[1])).append(k.take(56)).append('\n')
        }
        if (reqWho.isNotEmpty()) sb.append("peminta ukur: $reqWho\n")
        return sb.toString()
    }
}
