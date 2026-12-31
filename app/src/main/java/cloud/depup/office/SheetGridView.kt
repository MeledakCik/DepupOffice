package cloud.depup.office

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.GestureDetector
import android.view.ScaleGestureDetector
import android.graphics.DashPathEffect
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Grid spreadsheet gaya Excel tanpa batas baris/kolom buatan: hanya sel yang TERLIHAT yang digambar (langsung ke
 * kanvas), jadi ukuran tabel hanya dibatasi memori HP.
 *
 * Sentuhan:
 * - ketuk sel = pilih; ketuk dua kali = sunting; geser = gulir (terkunci ke sumbu dominan), lempar = gulir berinersia;
 * - TEKAN LAMA lalu geser = pilih rentang (layar ikut bergulir di tepi); lepas = menu aksi rentang;
 * - tarik bulatan di sudut seleksi = perluas/perkecil seleksi;
 * - ketuk / geser di judul kolom (A, B, …) atau nomor baris = pilih kolom/baris utuh; ketuk sudut kiri-atas = pilih semua;
 * - tarik tepi judul kolom/baris = ubah lebar/tinggi; ketuk dua kali tepinya = sesuaikan otomatis dengan isi.
 *
 * Tampilan: garis kisi, warna isi & teks, tebal/miring/garis bawah/coret, ukuran huruf, perataan (otomatis: angka
 * kanan, teks kiri), teks dibungkus, sel gabungan, teks panjang meluber ke sel kosong di sebelahnya (seperti Excel),
 * angka yang tidak muat tampil "###".
 */
@SuppressLint("ViewConstructor")
class SheetGridView(ctx: Context, private val src: Source) : View(ctx) {

    interface Source {
        fun sheet(): SheetData
        /** Teks tampilan (rumus sudah dihitung, format angka diterapkan); "" = kosong. */
        fun text(r: Int, c: Int): String
        /** Perataan efektif: [HAlign.LEFT], [HAlign.CENTER], atau [HAlign.RIGHT]. */
        fun align(r: Int, c: Int): Int
        fun numeric(r: Int, c: Int): Boolean
        fun selection(): CellRange
        fun activeRow(): Int
        fun activeCol(): Int
        fun gridlines(): Boolean
        /**
         * Seleksi berubah. [kind]: [KIND_CELLS], [KIND_ROWS], [KIND_COLS], [KIND_ALL]. [phase]: [PHASE_START],
         * [PHASE_MOVE], [PHASE_END]. [menu] = dibuat dengan tekan lama / bulatan (tampilkan menu aksi saat selesai).
         */
        fun select(kind: Int, ar: Int, ac: Int, r: Int, c: Int, phase: Int, menu: Boolean)
        fun doubleTap(r: Int, c: Int)
        /** Ukuran kolom/baris berubah (dp). [done] = jari diangkat (catat untuk Urungkan). */
        fun resized(col: Boolean, index: Int, from: Float, sizeDp: Float, done: Boolean)
        /** Tombol saring di judul tabel; daftar yang sama selama tidak berubah. */
        fun filters(): List<Heads> = emptyList()
        /** Tombol saring di sel judul (r, c) diketuk. */
        fun filterTap(r: Int, c: Int) {}
        /** Keterangan tombol saring untuk pembaca layar. */
        fun filterHint(r: Int, c: Int): String = "Saring"
        /** Rentang yang dirujuk rumus yang sedang diketik, dengan warnanya. */
        fun refs(): List<RefMark> = emptyList()
        /** Seleksi boleh ditarik lewat bulatannya; tidak selama sebuah sel sedang diketik. */
        fun knobs(): Boolean = true
        /** Format bersyarat lembar yang tampil; null = tidak ada. */
        fun rules(): RuleRun? = null
        /** Teks sel angka dengan format angka dari sebuah aturan. */
        fun textAs(r: Int, c: Int, fmt: String): String = text(r, c)
    }

    /** Baris judul sebuah saringan: tombol di kolom [left]… menurut [marks], datanya sampai baris [bottom]. */
    class Heads(val row: Int, val left: Int, val bottom: Int, val marks: IntArray, val active: Boolean) {
        companion object { const val NONE = 0; const val IDLE = 1; const val ACTIVE = 2; const val UP = 4; const val DOWN = 8 }
        fun at(r: Int, c: Int): Int = if (r == row) marks.getOrElse(c - left) { NONE } else NONE
    }
    /** [live] = rujukan yang baru dipilih: punya bulatan untuk ditarik, dan ketukan berikutnya menggantinya. */
    class RefMark(val at: CellRange, val color: Int, val live: Boolean = false)

    companion object {
        const val KIND_CELLS = 0; const val KIND_ROWS = 1; const val KIND_COLS = 2; const val KIND_ALL = 3
        const val PHASE_START = 0; const val PHASE_MOVE = 1; const val PHASE_END = 2
        private const val STRIDE = 4096
        /** Ukuran huruf sel (pt) → sp: 11 pt bawaan tampil 12 sp. */
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 3f
        /** Lembar digambar di atas "kertas" putih seperti pratinjau & Excel, di tema apa pun. */
        private const val PAPER = 0xFFFFFFFF.toInt()
        private const val GRID = 0xFFE1E3E6.toInt()   // = garis kisi pratinjau (XlsxHtml)
        private const val INK = 0xFF000000.toInt()
        private const val NOTE = 0xFFD93025.toInt()
        /** Tombol saring selalu di atas kertas putih, jadi warnanya tetap di tema apa pun. */
        private const val BUTTON = 0xFFECEEF1.toInt()
        private const val BUTTON_ICON = 0xFF5F6368.toInt()
        /** Bagian layar paling besar yang boleh ditempati baris/kolom beku. */
        private const val ICE = 0.62f
        /** Nomor simpul pembaca layar untuk objek (di atas semua nomor sel). */
        private const val OBJECTS = 1 shl 28
        /** Nomor simpul pembaca layar untuk tombol saring. */
        private const val BUTTONS = 1 shl 27

        /** Tombol semua saringan di lembar [s]. */
        fun heads(s: SheetData): List<Heads> = s.filters.mapNotNull { f ->
            val g = SheetFilters.range(s, f) ?: return@mapNotNull null
            Heads(g.top, g.left, g.bottom, IntArray(g.cols) { k -> if (k in f.plain) Heads.NONE else (if (k in f.rules) Heads.ACTIVE else Heads.IDLE) or (f.sort?.takeIf { it.first == k }?.let { if (it.second) Heads.DOWN else Heads.UP } ?: 0) }, f.active)
        }

        /** Font pengganti metrik-sama (sama dengan pratinjau), dibaca sekali per berkas. */
        private val faces = HashMap<String, Typeface>()
        fun face(ctx: Context, font: String, bold: Boolean, italic: Boolean): Typeface {
            val suf = when { bold && italic -> "BoldItalic"; bold -> "Bold"; italic -> "Italic"; else -> "Regular" }
            val file = "fonts/" + OxUtil.metricFont(font) + "-" + suf + ".ttf"
            return synchronized(faces) {
                faces.getOrPut(file) {
                    try { Typeface.createFromAsset(ctx.assets, file) }
                    catch (_: Exception) {
                        // gaya Typeface = salah satu konstanta (bukan gabungan flag) — lint WrongConstant
                        Typeface.create(Typeface.SANS_SERIF, when {
                            bold && italic -> Typeface.BOLD_ITALIC; bold -> Typeface.BOLD; italic -> Typeface.ITALIC; else -> Typeface.NORMAL
                        })
                    }
                }
            }
        }
    }

    private val density = resources.displayMetrics.density
    private fun px(v: Float) = v * density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val headH = px(28f)
    private var headW = px(40f)
    /** Jarak teks ke tepi sel = padding sel pratinjau (3 px Excel), ikut zoom. */
    private val textPad get() = 3f * unit
    private val edgeGrab = px(12f)
    private val handleR = px(7f)
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop

    /** Geser isi (piksel) — Double: tabel jutaan baris melampaui presisi Float. */
    private var offX = 0.0
    private var offY = 0.0
    private val scroller = OverScroller(ctx)

    private var pulse = 1f
    private var pulseAnim: ValueAnimator? = null

    private val fillP = Paint().apply { style = Paint.Style.FILL }
    private val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lineP = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val selP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cellP = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val headP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(11f); textAlign = Paint.Align.CENTER }
    private val rf = RectF()
    private val selRect = RectF()
    private val corner = Path()
    private val cornerFx = android.graphics.CornerPathEffect(px(2.5f))
    private val headTf = Fonts.head(ctx)

    init {
        headP.typeface = headTf
        isFocusable = true
        isClickable = true
    }

    private val sheet get() = src.sheet()

    // ---------- zoom ----------

    /** Perbesaran tampilan (1 = 100%: satu satuan [SheetUnits] = 1 dp). */
    var zoom = 1f
        private set
    /** Dipanggil tiap zoom berubah (penunjuk persen di bilah alat). */
    var onZoom: ((Float) -> Unit)? = null
    /** Piksel layar per satuan ukuran lembar. */
    private val unit get() = density * zoom

    /** Ubah zoom dengan titik [fx],[fy] (koordinat view) tetap di tempat — seperti mencubit di Excel/Sheets. */
    fun setZoom(z: Float, fx: Float = headW + (width - headW) / 2f, fy: Float = headH + (height - headH) / 2f) {
        val nz = z.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (abs(nz - zoom) < 0.0005f) return
        if (width == 0) { zoom = nz; onZoom?.invoke(zoom); return }   // belum diukur: tanpa titik tumpu
        endMorph(); metrics()
        // titik tumpu di bagian beku: yang dijaga tetap di tempat adalah tepi bagian yang bisa digulir
        val px0 = max(fx, headW + bandW); val py0 = max(fy, headH + bandH)
        val cx = (homeX + offX + (px0 - headW)) / unit
        val cy = (homeY + offY + (py0 - headH)) / unit
        zoom = nz; metrics()
        offX = cx * unit - homeX - (max(fx, headW + bandW) - headW)
        offY = cy * unit - homeY - (max(fy, headH + bandH) - headH)
        scroller.forceFinished(true)
        clamp(); snapSel = true
        wrapCache.evictAll()
        onZoom?.invoke(zoom)
        invalidate()
        a11y.invalidateRoot()
    }

    fun zoomBy(f: Float) = setZoom(zoom * f)

    // ---------- geometri (piksel; ukuran disimpan dalam satuan SheetUnits) ----------

    private fun colX(c: Int): Double = morphX?.pos(c) ?: (sheet.colW.pos(c) * unit)
    private fun rowY(r: Int): Double = morphY?.pos(r) ?: (sheet.rowH.pos(r) * unit)
    private fun colWpx(c: Int): Float = morphX?.size(c) ?: (sheet.colW.size(c) * unit)
    private fun rowHpx(r: Int): Float = morphY?.size(r) ?: (sheet.rowH.size(r) * unit)
    /** Letak sel menurut nomornya: diam saat isinya sedang berpindah (diurutkan, disisipkan). Untuk seleksi dan warna rujukan. */
    private fun slotX(c: Int): Double = if (morphX?.moved == true) sheet.colW.pos(c) * unit else colX(c)
    private fun slotY(r: Int): Double = if (morphY?.moved == true) sheet.rowH.pos(r) * unit else rowY(r)
    private fun colAt(x: Double): Int = sheet.colW.indexAt(x / unit)
    private fun rowAt(y: Double): Int = sheet.rowH.indexAt(y / unit)

    // ---------- baris & kolom beku ----------

    /** Bekuan yang sedang tampil; saat dilepas ia tetap digambar sampai animasinya selesai. */
    private var ice = Freeze.NONE
    private var iceOf: SheetData? = null
    /** 0 = belum terpasang (bagian beku berada di letak gulirnya), 1 = terpasang. */
    private var iceT = 1f
    private var iceAnim: ValueAnimator? = null
    /** Baris/kolom pertama yang bisa digulir. Di layar sempit lebih sedikit daripada yang dibekukan. */
    private var iceRow = 0; private var iceCol = 0
    /** Awal isi (piksel): bukan 0 hanya bila lembarnya dibekukan saat sudah tergulir. */
    private var homeX = 0.0; private var homeY = 0.0
    /** Ukuran bagian beku (piksel). */
    private var bandW = 0f; private var bandH = 0f

    /** Geseran isi untuk bagian yang sedang digambar/disentuh. */
    private var panX = 0.0; private var panY = 0.0
    /** Bagian beku yang masih meluncur masuk ditarik sejauh ini dari tempatnya. */
    private val slideX get() = if (iceT >= 1f) 0.0 else (1 - iceT) * min(offX, bandW.toDouble())
    private val slideY get() = if (iceT >= 1f) 0.0 else (1 - iceT) * min(offY, bandH.toDouble())
    private val edgeX get() = headW + bandW - slideX.toFloat()
    private val edgeY get() = headH + bandH - slideY.toFloat()

    private fun metrics() {
        val s = sheet
        headW = max(px(40f), headP.measureText(s.rows.size.coerceAtLeast(1).toString()) + px(16f))
        if (iceOf !== s) { iceOf = s; iceAnim?.cancel(); iceT = 1f; ice = s.freeze } else if (iceAnim == null && ice != s.freeze) ice = s.freeze
        val f = ice
        if (f.none) { iceRow = 0; iceCol = 0; homeX = 0.0; homeY = 0.0; bandW = 0f; bandH = 0f; return }
        homeX = if (f.cols > 0) s.colW.pos(f.left) * unit else 0.0; homeY = if (f.rows > 0) s.rowH.pos(f.top) * unit else 0.0
        // yang tidak muat di layar ini tetap tersimpan, hanya tidak ditahan di tempat
        fun fit(ax: Axis, from: Int, to: Int, home: Double, room: Float): Int { if (to <= from || room <= 0) return from; return if (ax.pos(to) * unit - home <= room) to else ax.indexAt((home + room) / unit).coerceIn(from, to) }
        iceRow = if (f.rows > 0) fit(s.rowH, f.top, min(f.row, s.rows.size), homeY, (height - headH) * ICE) else 0
        iceCol = if (f.cols > 0) fit(s.colW, f.left, min(f.col, s.cols), homeX, (width - headW) * ICE) else 0
        bandH = if (f.rows > 0) (s.rowH.pos(iceRow) * unit - homeY).toFloat() else 0f
        bandW = if (f.cols > 0) (s.colW.pos(iceCol) * unit - homeX).toFloat() else 0f
    }

    /** Baris/kolom yang benar-benar tertahan di layar ini (bisa lebih sedikit daripada yang dibekukan). */
    fun heldRows(): Int = if (ice.rows == 0) 0 else iceRow - ice.top
    fun heldCols(): Int = if (ice.cols == 0) 0 else iceCol - ice.left

    /** Bekuan lembar baru saja diubah: garisnya tergambar dan bagian beku meluncur ke tempatnya (dilepas = kebalikannya). */
    fun freezeChanged() {
        iceAnim?.cancel(); iceAnim = null
        val now = sheet.freeze; val was = ice; iceOf = sheet
        if (now == was) { invalidate(); return }
        val off = now.none
        if (!Motion.on() || width == 0) { ice = now; iceT = 1f; metrics(); clamp(); snapSel = true; requestLayout(); invalidate(); return }
        if (!off) { ice = now; iceT = 0f; metrics(); clamp() }
        iceAnim = ValueAnimator.ofFloat(if (off) iceT else 0f, if (off) 0f else 1f).apply {
            duration = if (off) Motion.MED else Motion.SLOW; interpolator = if (off) Motion.STANDARD else Motion.ENTER
            addUpdateListener { iceT = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { iceAnim = null; ice = sheet.freeze; iceT = 1f; metrics(); clamp(); snapSel = true; invalidate(); a11y.invalidateRoot() }
            })
            start()
        }
    }

    /** Pilih geseran menurut titik sentuh: bagian beku tidak ikut tergulir. */
    private fun aim(x: Float, y: Float) { panX = homeX + if (x < edgeX && bandW > 0f) slideX else offX; panY = homeY + if (y < edgeY && bandH > 0f) slideY else offY }
    private fun aimMain() { panX = homeX + offX; panY = homeY + offY }
    /** Tepi kiri kolom / tepi atas baris di layar, di bagian mana pun letaknya. */
    private fun xOf(c: Int): Float = (headW + colX(c) - homeX - (if (c < iceCol) slideX else offX)).toFloat()
    private fun yOf(r: Int): Float = (headH + rowY(r) - homeY - (if (r < iceRow) slideY else offY)).toFloat()
    private fun colUnder(x: Float): Int = colAt(homeX + (if (x < edgeX && bandW > 0f) slideX else offX) + (x - headW).coerceAtLeast(0f))
    private fun rowUnder(y: Float): Int = rowAt(homeY + (if (y < edgeY && bandH > 0f) slideY else offY) + (y - headH).coerceAtLeast(0f))

    private fun contentW(): Double = sheet.colW.pos(sheet.cols.coerceAtLeast(1)) * unit - homeX
    private fun contentH(): Double = sheet.rowH.pos(sheet.rows.size) * unit - homeY
    private fun maxX(): Double = max(0.0, headW + contentW() + px(24f) - width)
    private fun maxY(): Double = max(0.0, headH + contentH() + px(24f) + cover - height)

    private fun clamp() {
        offX = offX.coerceIn(0.0, maxX())
        offY = offY.coerceIn(0.0, maxY())
    }

    // ---------- baris & kolom yang bergeser ----------

    /**
     * Baris/kolom mengalir dari letak lamanya ke letak barunya. Hanya yang tampak sebelum atau sesudahnya yang dihitung, jadi
     * seratus ribu baris pun ringan.
     *
     * Disaring, disisipkan, disembunyikan: semuanya tetap berurutan rapat; yang berasal dari jauh berbaris di tepi layar.
     * Diurutkan ([strips]): yang tetap tampak meluncur ke tempat barunya melewati yang lain, yang datang dari jauh muncul
     * sambil bergeser sedikit dari arahnya, yang pergi memudar di tempat.
     */
    private inner class Morph(val axis: Axis, was: Axis.View, val lines: IntArray, source: ((Int) -> Int)?, shift: Double, private val strips: Boolean, low: Double, high: Double, private val ice: Int) {
        /** Isinya berpindah nomor: nomor baris, seleksi, dan warna rujukan tetap diam di tempatnya. */
        val moved = source != null
        val sorting get() = strips
        var t = 0f
        private val n = lines.size
        private val s0 = FloatArray(n); private val s1 = FloatArray(n)
        private val p0 = DoubleArray(n); private val p1 = DoubleArray(n)
        private val kind = IntArray(if (strips) n else 0)
        private val late = FloatArray(if (strips) n else 0)
        /** Urutan menggambar: yang pergi di bawah, yang datang, lalu yang meluncur di atas. */
        val order: IntArray
        init {
            val from = IntArray(n) { source?.invoke(lines[it]) ?: lines[it] }
            for (k in 0 until n) { val f = from[k]; s0[k] = if (f < 0) 0f else was.size(f) * unit; p0[k] = was.pos(if (f < 0) -1 - f else f) * unit + shift; s1[k] = axis.size(lines[k]) * unit; p1[k] = axis.pos(lines[k]) * unit }
            if (strips) {
                val reach = min(px(64f).toDouble(), (high - low) / 4)
                for (k in 0 until n) {
                    val a = p0[k] + s0[k] > low && p0[k] < high; val b = p1[k] + s1[k] > low && p1[k] < high
                    kind[k] = if (a && b) 2 else if (b) 1 else if (a) 0 else -1
                    if (kind[k] == 1) { p0[k] = p1[k] + if (p0[k] > p1[k]) reach else -reach; s0[k] = s1[k] } else if (kind[k] == 0) { p1[k] = p0[k]; s1[k] = s0[k] }
                    late[k] = if (kind[k] < 1) 0f else (0.3 * (p1[k] - low) / (high - low)).toFloat().coerceIn(0f, 0.3f)
                }
                order = (0 until n).filter { kind[it] >= 0 }.sortedBy { kind[it] }.toIntArray()
            } else {
                val old = if (source == null) null else (0 until n).sortedBy { val f = from[it]; if (f < 0) (-1 - f) * 2L else f * 2L + 1 }.toIntArray()
                queue(p0, s0, old, low, high); queue(p1, s1, null, low, high)
                order = IntArray(n) { it }
            }
        }
        /** Yang di luar layar dirapatkan ke tepinya, berurutan. */
        private fun queue(p: DoubleArray, s: FloatArray, order: IntArray?, low: Double, high: Double) {
            var end = high; var k = 0
            while (k < n) { val i = order?.get(k) ?: k; if (p[i] + s[i] > low) { if (p[i] >= high) { p[i] = end; end += s[i] } else end = max(end, p[i] + s[i]) }; k++ }
            var top = low; k = n - 1
            while (k >= 0) { val i = order?.get(k) ?: k; if (p[i] + s[i] <= low) { top -= s[i]; p[i] = top } else top = min(top, p[i]); k-- }
        }
        private fun step(k: Int): Float = if (!strips) t else Motion.STANDARD.getInterpolation(((t - late[k]) / 0.7f).coerceIn(0f, 1f))
        /** Ujung bawah/kanan yang terakhir digambar. */
        fun tail(): Double = if (n == 0) 0.0 else at(n - 1) + sizeAt(n - 1)
        fun at(k: Int): Double = p0[k] + (p1[k] - p0[k]) * step(k)
        fun sizeAt(k: Int): Float = s0[k] + (s1[k] - s0[k]) * step(k)
        fun inkAt(k: Int): Float = if (strips) (when (kind[k]) { 0 -> 1f - t * 2.4f; 1 -> step(k) * 1.25f; else -> 1f }).coerceIn(0f, 1f) else inkOf(sizeAt(k), (if (axis === sheet.rowH) axis.natural(lines[k]) else max(s0[k], s1[k]) / unit) * unit)
        fun pos(i: Int): Double {
            if (i < ice || n == 0 || strips) return axis.pos(i) * unit
            val k = java.util.Arrays.binarySearch(lines, i); if (k >= 0) return at(k)
            val j = -1 - k      // tidak digambar: letaknya menurut tetangga terdekat yang digambar
            return if (j == 0) at(0) - (axis.pos(lines[0]) - axis.pos(i)) * unit else at(j - 1) + sizeAt(j - 1) + (if (j == n) (axis.pos(i) - axis.pos(lines[j - 1] + 1)) * unit else 0.0)
        }
        fun size(i: Int): Float { if (i < ice || strips) return axis.size(i) * unit; val k = java.util.Arrays.binarySearch(lines, i); return if (k >= 0) sizeAt(k) else axis.size(i) * unit }
    }
    private fun inkOf(h: Float, full: Float): Float = if (full <= 0f) 1f else ((h / full - 0.25f) / 0.55f).coerceIn(0f, 1f)
    private var morphX: Morph? = null; private var morphY: Morph? = null
    private var morphAnim: ValueAnimator? = null
    private fun endMorph() { if (morphX == null && morphY == null) return; morphX = null; morphY = null; morphAnim?.cancel(); snapSel = true; cardDone() }

    /**
     * Kartu di sekitar kisi ikut mengalir saat tinggi isinya berubah: diberi tinggi tampaknya (piksel) tiap frame, lalu -1
     * bila sudah sama dengan tinggi tampilan ini. Tata letaknya sendiri hanya dihitung sekali.
     */
    var onCard: ((Float) -> Unit)? = null
    /** Ruang yang tersedia saat terakhir diukur, dan tinggi yang ditahan selama baris-barisnya masih menutup. */
    private var roomH = 0; private var holdH = 0
    private var cardFrom = 0; private var cardTo = 0
    private fun wantH(): Int = (headH + contentH() + px(8f)).coerceAtMost(1e9).toInt()
    private fun card(m: Morph) { if (cardFrom != cardTo) onCard?.invoke((headH + m.tail() - homeY - offY + px(8f)).toFloat().coerceIn(min(cardFrom, cardTo).toFloat(), max(cardFrom, cardTo).toFloat())) }
    private fun cardDone() { if (cardFrom == cardTo) return; cardFrom = 0; cardTo = 0; onCard?.invoke(-1f); if (holdH != 0) { holdH = 0; requestLayout() } }

    /**
     * Jalankan [change] (mengubah ukuran/urutan baris bila [rows], kolom bila tidak), lalu alirkan ke keadaan barunya.
     * [source] = indeks baru → indeks lamanya; negatif = baru disisipkan di indeks lama -1 - n. [strips] = urutannya
     * berubah: baris-baris saling menyusul.
     */
    fun flow(rows: Boolean = true, source: ((Int) -> Int)? = null, strips: Boolean = false, change: () -> Unit) {
        endMorph()
        if (!Motion.on() || width == 0 || height == 0 || !isShown) { change(); structureChanged(); return }
        metrics(); val s0 = sheet
        val ax = if (rows) s0.rowH else s0.colW
        val h0 = height; var room = if (rows) (height - headH).toDouble() else (width - headW).toDouble()
        fun home() = if (rows) homeY + offY else homeX + offX
        fun seen(): IntArray { val top = home() + if (rows) bandH else bandW; val l = Lines(); fill(l, ax, if (rows) rowAt(top) else colAt(top), if (rows) sheet.rows.size else sheet.cols, home() + room); return l.i.copyOf(l.n) }
        val was = ax.view(); val from = home(); val before = seen()
        change()
        if (sheet !== s0) { structureChanged(); return }
        structureChanged()
        val h1 = if (rows && roomH > 0) min(wantH(), roomH) else h0; if (h1 > h0) room = (h1 - headH).toDouble()
        val count = if (rows) sheet.rows.size else sheet.cols; val held = if (rows) iceRow else iceCol
        val set = java.util.TreeSet<Int>()
        for (k in seen()) set.add(k)
        if (source == null) { for (k in before) if (k < count) set.add(k) }
        else { val old = before.toHashSet(); val end = min(count, max(4000, (before.lastOrNull() ?: 0) + 64)); for (k in 0 until end) if (source(k) in old) set.add(k) }
        val list = set.tailSet(held).toIntArray(); if (list.isEmpty()) return
        val m = Morph(ax, was, list, source, home() - from, strips, home() + if (rows) bandH else bandW, home() + room, held)
        if (rows) morphY = m else morphX = m
        if (h1 != h0) { cardFrom = h0; cardTo = h1; if (h1 < h0) holdH = h0; card(m) }
        morphAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (strips) 520L else Motion.SLOW; interpolator = if (strips) null else Motion.STANDARD
            addUpdateListener { if (morphY === m || morphX === m) { m.t = it.animatedValue as Float; card(m); snapSel = true; invalidate() } }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { if (morphY === m || morphX === m) { morphY = null; morphX = null; cardDone() }; snapSel = true; invalidate(); a11y.invalidateRoot() } })
            start()
        }
        invalidate()
    }

    /** Tabel pendek tidak mengisi seluruh layar: tinggi mengikuti isi, paling tinggi sebesar ruang yang ada. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) roomH = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, resolveSize(max(wantH(), holdH), heightMeasureSpec))
    }

    // bertambah tinggi karena barisnya sedang membuka = gerakannya diteruskan
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { if (w != oldw || morphY == null || h != cardTo) endMorph(); metrics(); clamp() }

    /** Struktur berubah (baris/kolom/ukuran/sheet): ukur ulang & gambar ulang. */
    fun structureChanged() {
        endMorph()
        snapSel = true
        metrics(); clamp()
        requestLayout(); invalidate()
        a11y.invalidateRoot()
    }

    fun scrollToOrigin() { scroller.forceFinished(true); offX = 0.0; offY = 0.0; invalidate() }

    // ---------- objek di atas sel (gambar, grafik, bentuk) ----------

    /** null = buku kerja tanpa objek. */
    internal var layer: SheetObjectLayer? = null
        set(v) { field = v; invalidate(); a11y.invalidateRoot() }
    internal val headLeft get() = headW
    internal val headTop get() = headH
    internal val unitPx get() = unit
    internal val slop get() = touchSlop
    internal val scrollXPx get() = offX
    internal val scrollYPx get() = offY
    /** Kotak dalam satuan lembar → koordinat tampilan. */
    internal fun sheetRect(l: Double, t: Double, r: Double, b: Double, out: RectF) { val y0 = flowed(t); val y1 = y0 + (b - t) * unit; out.set(sx(l * unit), sy(y0), sx(r * unit), sy(y1)) }
    /** Letak tegak (satuan lembar) → piksel, ikut baris yang sedang bergeser. */
    private fun flowed(t: Double): Double { if (morphY.let { it == null || it.sorting }) return t * unit; val r = rowAt(t * unit); return rowY(r) + (t - sheet.rowH.pos(r)) * unit }
    /** Kotak rentang di layar, juga bila sebagian atau seluruhnya di bagian beku. */
    internal fun screenRect(r: CellRange, out: RectF) = out.set(xOf(r.left), yOf(r.top), xOf(r.right) + colWpx(r.right), yOf(r.bottom) + rowHpx(r.bottom))
    internal fun cellsRect(r: CellRange, out: RectF) = out.set(sx(colX(r.left)), sy(rowY(r.top)), sx(colX(r.right + 1)), sy(rowY(r.bottom + 1)))
    /** Geser lembar; false = sudah di ujung. */
    internal fun pan(dx: Float, dy: Float): Boolean { val x = offX; val y = offY; offX += dx; offY += dy; clamp(); if (x == offX && y == offY) return false; invalidate(); return true }
    /** Lembar sedang meluncur / digulir. */
    private val rolling get() = !scroller.isFinished || (mode == Mode.CELLS && axis != 0)

    /** Gulir supaya kotak (satuan lembar) tampak — sudut kiri-atasnya diutamakan bila tidak muat. */
    internal fun reveal(l: Double, t: Double, r: Double, b: Double) {
        if (width == 0 || height == 0) { post { reveal(l, t, r, b) }; return }
        metrics()
        val vw = (width - headW - bandW).toDouble(); val vh = (height - headH - bandH).toDouble(); val m = px(16f)
        fun to(off: Double, a: Double, z: Double, v: Double) = if (a - m < off || z - a + 2 * m > v) a - m else if (z + m > off + v) z + m - v else off
        val x0 = homeX + bandW; val y0 = homeY + bandH
        glideTo(to(offX, l * unit - x0, r * unit - x0, vw).coerceIn(0.0, maxX()), to(offY, t * unit - y0, b * unit - y0, vh).coerceIn(0.0, maxY()), true)
    }

    // ---------- gambar ----------

    /** Baris atau kolom yang tampak di satu bagian layar: nomor, letak (piksel isi), ukuran. Dipakai ulang tiap frame. */
    private class Lines {
        var i = IntArray(64); var p = DoubleArray(64); var s = FloatArray(64); var a = FloatArray(64); var n = 0
        var first = 0; var last = 0
        fun add(k: Int, pos: Double, size: Float, ink: Float = 1f) {
            if (n == i.size) { i = i.copyOf(n * 2); p = p.copyOf(n * 2); s = s.copyOf(n * 2); a = a.copyOf(n * 2) }
            if (n == 0) { first = k; last = k } else { if (k < first) first = k; if (k > last) last = k }
            i[n] = k; p[n] = pos; s[n] = size; a[n] = ink; n++
        }
        val end get() = p[n - 1] + s[n - 1]
    }
    private val rowsMain = Lines(); private val rowsIce = Lines(); private val colsMain = Lines(); private val colsIce = Lines(); private val oneRow = Lines()
    /** Nomor baris / huruf kolom yang tampak: sama dengan isinya, kecuali saat isi berpindah sementara nomornya diam. */
    private val rowsHead = Lines(); private val colsHead = Lines()

    /** Baris/kolom tampak mulai [from] sampai letak [end]; ribuan yang tersembunyi dilompati sekaligus. */
    private fun fill(out: Lines, ax: Axis, from: Int, limit: Int, end: Double) {
        out.n = 0
        var k = ax.next(from.coerceAtLeast(0), limit)
        while (k < limit) { val p = ax.pos(k) * unit; if (p >= end) return; out.add(k, p, ax.size(k) * unit); k = ax.next(k + 1, limit) }
    }
    private fun fill(out: Lines, m: Morph, from: Double, end: Double) {
        out.n = 0
        for (k in m.order) { val h = m.sizeAt(k); if (h < 0.4f) continue; val p = m.at(k); if (p + h > from && p < end) out.add(m.lines[k], p, h, m.inkAt(k)) }
    }

    private val mergesInView = ArrayList<CellRange>()

    // ---------- format bersyarat ----------

    private val rulePaint = RulePaint(ctx)
    /** Hitungan format bersyarat frame ini; null = lembar tanpa aturan. */
    private var run: RuleRun? = null
    /** Aturan baru saja dipasang atau diubah: perubahannya mengalir dari atas ke bawah. */
    fun waveRules() { rulePaint.wave(); invalidate() }
    /** Baris atau kolomnya berpindah nomor tanpa animasi: warna lama bukan milik sel yang sama lagi. */
    fun forgetRules() = rulePaint.forget()
    private var ruled: SheetData? = null
    private fun hit(r: Int, c: Int): RuleHit? { val q = run ?: return null; return rulePaint.hit(SheetData.cellKey(r, c)) ?: q.at(r, c) }
    private fun fade(r: Int, c: Int): RulePaint.Fade? = if (run == null) null else rulePaint.fade(SheetData.cellKey(r, c))
    /** Gaya sel yang tampak: gayanya sendiri, Tabel Excel, lalu format bersyarat di atas keduanya. */
    private fun look(r: Int, c: Int): CellStyle { val st = sheet.look(r, c); return hit(r, c)?.on(st) ?: st }
    private fun fillOf(r: Int, c: Int): Int { val st = sheet.look(r, c); if (run == null) return st.fill; return fade(r, c)?.fill(st) ?: hit(r, c)!!.on(st).fill }
    /** Hasil semua sel yang akan digambar disiapkan dulu, supaya warna isi, garis, dan teks sebuah sel selalu dari hasil yang sama. */
    private fun follow(rows: Lines, cols: Lines) {
        val q = run ?: return
        for (a in 0 until rows.n) for (b in 0 until cols.n) { val r = rows.i[a]; val c = cols.i[b]; if (!covered(r, c)) rulePaint.follow(SheetData.cellKey(r, c), q.at(r, c), a) }
        for (m in mergesInView) rulePaint.follow(SheetData.cellKey(m.top, m.left), q.at(m.top, m.left), 0)
    }
    /** Bilah data sel (r, c) di kotaknya. */
    private fun bar(canvas: Canvas, r: Int, c: Int, x: Float, y: Float, w: Float, h: Float) {
        val q = hit(r, c) ?: return; val f = fade(r, c)
        if (q.bar != null || f != null) rulePaint.bar(canvas, x, y, w, h, unit, q, f, ink)
    }
    private fun iconSize(st: CellStyle, w: Float, h: Float): Float = min(min(h - 2f * unit, w - 2f * unit), SheetUnits.ofPt(if (st.size > 0f) st.size else CellStyle.BASE_SIZE) * unit * 1.1f)

    /** Tata letak sel teks terbungkus (gaya sel di-intern, jadi identitasnya stabil). */
    private val wrapCache = android.util.LruCache<String, StaticLayout>(256)

    override fun onDraw(canvas: Canvas) {
        metrics()
        val rows = sheet.rows.size; val cols = sheet.cols
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawColor(C.SURFACE)
        if (cols <= 0) return
        val ex = edgeX; val ey = edgeY
        val top = homeY + offY + (ey - headH); val left = homeX + offX + (ex - headW)
        morphY.let { if (it != null) fill(rowsMain, it, top, top + h - ey) else fill(rowsMain, sheet.rowH, max(iceRow, rowAt(top)), rows, top + h - ey) }
        morphX.let { if (it != null) fill(colsMain, it, left, left + w - ex) else fill(colsMain, sheet.colW, max(iceCol, colAt(left)), cols, left + w - ex) }
        if (morphY?.moved == true) fill(rowsHead, sheet.rowH, max(iceRow, rowAt(top)), rows, top + h - ey)
        if (morphX?.moved == true) fill(colsHead, sheet.colW, max(iceCol, colAt(left)), cols, left + w - ex)
        rowsIce.n = 0; colsIce.n = 0
        if (bandH > 0f) fill(rowsIce, sheet.rowH, ice.top, iceRow, homeY + bandH)
        if (bandW > 0f) fill(colsIce, sheet.colW, ice.left, iceCol, homeX + bandW)
        prepareSelection()
        heads = src.filters(); marks = src.refs()
        handleTL.set(-9999f, -9999f); handleBR.set(-9999f, -9999f)
        grip = null; for (m in marks) if (m.live) grip = m
        ownKnobs = grip == null && src.knobs()
        if (ruled !== sheet) { ruled = sheet; rulePaint.forget() }
        run = src.rules()?.takeIf { !it.empty || rulePaint.busy }
        if (run == null) rulePaint.idle() else run?.frame(if (rolling) 2.5f else 7f)
        if (run != null) rulePaint.begin(morphY == null && morphX == null)

        pane(canvas, rowsMain, colsMain, ex, ey, w, h, offX, offY)
        if (bandH > 0f) pane(canvas, rowsIce, colsMain, ex, headH, w, ey, offX, slideY)
        if (bandW > 0f) pane(canvas, rowsMain, colsIce, headW, ey, ex, h, slideX, offY)
        if (bandH > 0f && bandW > 0f) pane(canvas, rowsIce, colsIce, headW, headH, ex, ey, slideX, slideY)
        aimMain()
        run?.let { if (rulePaint.end() or it.waiting) postInvalidateOnAnimation() }
        drawHeaders(canvas, w, h)
        drawIce(canvas, w, h)
        drawKnobs(canvas, w, h)
    }

    /** Satu bagian lembar (yang digulir, atau salah satu bagian beku), dipotong tepat di kotaknya. */
    private fun pane(canvas: Canvas, rows: Lines, cols: Lines, l: Float, t: Float, r: Float, b: Float, x: Double, y: Double) {
        if (r - l < 1f || b - t < 1f) return
        panX = homeX + x; panY = homeY + y; paneBox.set(l, t, r, b)
        canvas.save()
        canvas.clipRect(l, t, r, b)
        canvas.drawColor(PAPER)
        if (rows.n > 0 && cols.n > 0) {
            mergesInView.clear()
            // tanpa objek baru per frame (lint DrawAllocation)
            for (m in sheet.merges) if (m.bottom >= rows.first && m.top <= rows.last && m.right >= cols.first && m.left <= cols.last) mergesInView.add(m)
            val m = morphY
            if (m != null && rows === rowsMain) {
                // tiap baris lembaran sendiri: menyempit/melebar tanpa isinya keluar, dan bisa meluncur melewati yang lain
                for (k in 0 until rows.n) {
                    oneRow.n = 0; oneRow.add(rows.i[k], rows.p[k], rows.s[k]); val yy = sy(rows.p[k]); ink = rows.a[k]
                    canvas.save(); canvas.clipRect(l, yy, r, yy + rows.s[k])
                    if (m.sorting) { fillP.color = inked(PAPER); canvas.drawRect(l, yy, r, yy + rows.s[k], fillP) }
                    drawCells(canvas, oneRow, cols); canvas.restore()
                }
                ink = 1f
            } else drawCells(canvas, rows, cols)
            if (sheet.notes.isNotEmpty()) drawNotes(canvas, rows, cols)
            layer?.drawMarks(canvas)
            drawRefs(canvas, rows, cols)
            // seleksi & sel aktif
            drawSelection(canvas, rows, cols)
            // gambar, grafik, bentuk — di atas sel, seperti di Excel
            layer?.draw(canvas, !rolling)
        }
        canvas.restore()
    }

    private fun inked(c: Int): Int = if (ink >= 1f) c else (c and 0xFFFFFF) or (((c ushr 24) * ink).toInt() shl 24)

    private fun drawCells(canvas: Canvas, rows: Lines, cols: Lines) {
        follow(rows, cols)
        // 1) warna isi sel
        for (a in 0 until rows.n) {
            val r = rows.i[a]; val y = sy(rows.p[a]); val rh = rows.s[a]
            for (b in 0 until cols.n) {
                val c = cols.i[b]
                if (covered(r, c)) continue
                val fill = fillOf(r, c); val x = sx(cols.p[b])
                if (fill != 0) { fillP.color = if (morphY?.sorting == true) inked(fill) else fill; canvas.drawRect(x, y, x + cols.s[b], y + rh, fillP) }
                if (run != null) bar(canvas, r, c, x, y, cols.s[b], rh)
            }
        }
        // 2) garis kisi
        if (src.gridlines()) {
            lineP.color = GRID
            val x0 = sx(cols.p[0]); val x1 = sx(cols.end); val y0 = sy(rows.p[0]); val y1 = sy(rows.end)
            canvas.drawLine(x0, y0, x0, y1, lineP); if (ink > 0.05f) canvas.drawLine(x0, y0, x1, y0, lineP)
            for (b in 0 until cols.n) { val x = sx(cols.p[b] + cols.s[b]); canvas.drawLine(x, y0, x, y1, lineP) }
            if (ink > 0.05f) for (a in 0 until rows.n) { val y = sy(rows.p[a] + rows.s[a]); canvas.drawLine(x0, y, x1, y, lineP) }
        }
        // sel gabungan: satu kotak utuh (menutup garis kisi di dalamnya)
        for (m in mergesInView) {
            if (m.bottom < rows.first || m.top > rows.last) continue
            mergeRect(m)
            val fill = fillOf(m.top, m.left)
            fillP.color = if (fill != 0) fill else PAPER
            canvas.drawRect(rf.left + 1, rf.top + 1, rf.right - 1, rf.bottom - 1, fillP)
            if (run != null) bar(canvas, m.top, m.left, rf.left, rf.top, rf.width(), rf.height())
            if (src.gridlines()) { lineP.color = GRID; canvas.drawRect(rf, lineP) }
        }
        // garis tepi sel (format sel & gaya Tabel Excel)
        drawBorders(canvas, rows, cols)
        // 3) teks
        for (a in 0 until rows.n) {
            val r = rows.i[a]; val y = sy(rows.p[a]); val rh = rows.s[a]
            drawIncoming(canvas, r, y, rh, cols)
            for (b in 0 until cols.n) {
                val c = cols.i[b]
                if (covered(r, c)) continue
                val button = headAt(r, c)
                val room = if (button == Heads.NONE) 0f else buttonSize(cols.s[b], rh) + 4f * unit
                drawText(canvas, r, c, sx(cols.p[b]), y, cols.s[b], rh, if (room > 0f) c - 1 else cols.last, if (cols.s[b] > room * 1.6f) room else 0f)
            }
        }
        for (m in mergesInView) {
            if (m.bottom < rows.first || m.top > rows.last) continue
            mergeRect(m)
            val x = rf.left; val y = rf.top; val ww = rf.width(); val hh = rf.height()
            drawText(canvas, m.top, m.left, x, y, ww, hh, m.left)
        }
        if (heads.isNotEmpty()) for (a in 0 until rows.n) for (b in 0 until cols.n) {
            val k = headAt(rows.i[a], cols.i[b]); if (k == Heads.NONE) continue
            drawButton(canvas, rows.i[a], cols.i[b], k, sx(cols.p[b]), sy(rows.p[a]), cols.s[b], rows.s[a])
        }
    }

    /** Teks panjang dari sel di kiri yang sudah lewat dari layar tetap menyambung ke sel kosong yang tampak. */
    private fun drawIncoming(canvas: Canvas, r: Int, y: Float, rh: Float, cols: Lines) {
        val c0 = cols.first; if (c0 == 0 || src.text(r, c0).isNotEmpty() || covered(r, c0)) return
        var c = c0 - 1; var x = sx(cols.p[0]); var left = 24
        while (c >= 0 && left-- > 0) {
            val cw = colWpx(c); x -= cw
            if (sheet.mergeAt(r, c) != null) return
            if (src.text(r, c).isNotEmpty()) { if (cw > 0f && !src.numeric(r, c) && src.align(r, c) == HAlign.LEFT && !sheet.look(r, c).wrap) drawText(canvas, r, c, x, y, cw, rh, cols.last); return }
            c--
        }
    }

    private fun sx(x: Double) = (headW + x - panX).toFloat()
    private fun sy(y: Double) = (headH + y - panY).toFloat()

    private fun mergeRect(m: CellRange) {
        rf.set(sx(colX(m.left)), sy(rowY(m.top)), sx(colX(m.right + 1)), sy(rowY(m.bottom + 1)))
    }

    /** Sel tertutup sel gabungan yang tampak (termasuk sel kiri-atasnya — digambar terpisah). */
    private fun covered(r: Int, c: Int): Boolean {
        for (m in mergesInView) if (m.contains(r, c)) return true
        return false
    }

    private val noteP = Path()
    /** Segitiga merah kecil di sudut kanan atas sel yang berkomentar. */
    private fun drawNotes(canvas: Canvas, rows: Lines, cols: Lines) {
        val k = 7f * unit
        dotP.color = NOTE
        for (a in 0 until rows.n) for (b in 0 until cols.n) {
            val r = rows.i[a]; val c = cols.i[b]
            if (sheet.noteAt(r, c) == null) continue
            val m = sheet.mergeAt(r, c); if (m != null && (m.top != r || m.left != c)) continue
            if (m != null) mergeRect(m) else { val x = sx(cols.p[b]); val y = sy(rows.p[a]); rf.set(x, y, x + cols.s[b], y + rows.s[a]) }
            val q = min(k, min(rf.width(), rf.height())); if (q <= 0f) continue
            noteP.reset(); noteP.moveTo(rf.right - q, rf.top); noteP.lineTo(rf.right, rf.top); noteP.lineTo(rf.right, rf.top + q); noteP.close()
            canvas.drawPath(noteP, dotP)
        }
    }

    // ---------- rujukan rumus yang sedang diketik ----------

    private var marks: List<RefMark> = emptyList()
    private var marksWas: List<RefMark> = emptyList(); private var marksAt = 0L

    /** Sel yang dirujuk rumus diwarnai lembut, senada dengan warna rujukannya di bilah rumus. */
    /** Rujukan yang bulatannya sedang tampil; null = bulatannya milik seleksi. */
    private var grip: RefMark? = null
    private var ownKnobs = true

    private fun drawRefs(canvas: Canvas, rows: Lines, cols: Lines) {
        if (marks !== marksWas) { if (marks.size != marksWas.size) marksAt = SystemClock.uptimeMillis(); marksWas = marks }
        if (marks.isEmpty()) return
        val t = if (Motion.on()) ((SystemClock.uptimeMillis() - marksAt) / 180f).coerceIn(0f, 1f) else 1f
        fillP.isAntiAlias = true
        for (m in marks) {
            val top = m.at.top.coerceIn(0, sheet.rows.size); val left = m.at.left.coerceIn(0, sheet.cols); val bottom = min(m.at.bottom, sheet.rows.size - 1); val right = min(m.at.right, sheet.cols - 1)
            if (bottom < top || right < left) continue
            rf.set(sx(slotX(left)), sy(slotY(top)), sx(slotX(right + 1)), sy(slotY(bottom + 1))); rf.inset(px(1f), px(1f))
            if (rf.width() <= 0f || rf.height() <= 0f || rf.right < 0f || rf.bottom < 0f || rf.left > width || rf.top > height) continue
            fillP.color = (m.color and 0xFFFFFF) or (((if (m.live) 0x52 else 0x38) * t).toInt() shl 24); roundBox(canvas, rf, px(6f), fillP)
            if (m.live) { rf.inset(-px(1f), -px(1f)); place(rows, cols, top, left, bottom, right, rf) }
        }
        fillP.isAntiAlias = false
        if (t < 1f) postInvalidateOnAnimation()
    }

    // ---------- tombol saring ----------

    private var heads: List<Heads> = emptyList()
    private val funnel = Path()
    /** Tombol yang baru ditekan / baru berganti keadaan memantul sebentar: kunci sel → waktu mulai. */
    private val bumps = HashMap<Long, Long>()
    private val states = HashMap<Long, Int>()

    private fun headAt(r: Int, c: Int): Int { for (h in heads) { val k = h.at(r, c); if (k != Heads.NONE) return k }; return Heads.NONE }
    private fun buttonSize(cw: Float, rh: Float): Float = min(min(18f * unit, max(px(15f), 15f * unit)), min(rh - 2f * unit, cw - 2f * unit)).coerceAtLeast(0f)
    private fun buttonBox(x: Float, y: Float, cw: Float, rh: Float, out: RectF) { val q = buttonSize(cw, rh); val g = 1.5f * unit; out.set(x + cw - g - q, y + rh - g - q, x + cw - g, y + rh - g) }

    /** Kotak kecil membulat di kanan bawah sel judul: segitiga = belum menyaring, corong berwarna = sedang menyaring. */
    private fun drawButton(canvas: Canvas, r: Int, c: Int, state: Int, x: Float, y: Float, cw: Float, rh: Float) {
        buttonBox(x, y, cw, rh, rf); if (rf.width() < px(6f)) return
        val key = SheetData.cellKey(r, c); val now = SystemClock.uptimeMillis()
        val was = states.put(key, state); if (was != null && was != state) bumps[key] = now
        var z = 1f
        bumps[key]?.let { at -> val t = (now - at) / Motion.SPRING_MS.toFloat(); if (t >= 1f || !Motion.on()) bumps.remove(key) else { z = 0.72f + 0.28f * Motion.SPRING.getInterpolation(t); postInvalidateOnAnimation() } }
        val on = state and Heads.ACTIVE != 0
        canvas.save(); if (z != 1f) canvas.scale(z, z, rf.centerX(), rf.centerY())
        dotP.color = if (on) C.TEAL else BUTTON
        val q = rf.width()
        canvas.drawContinuousRect(rf, q * 0.28f, dotP)
        dotP.color = if (on) C.ON_TEAL else BUTTON_ICON
        val cx = rf.centerX(); val cy = rf.centerY(); val k = q / 18f; val sorted = state and (Heads.UP or Heads.DOWN) != 0
        val ox = if (sorted) -2.4f * k else 0f
        funnel.reset()
        if (on) {
            funnel.moveTo(cx + ox - 4.8f * k, cy - 4.4f * k); funnel.lineTo(cx + ox + 4.8f * k, cy - 4.4f * k); funnel.lineTo(cx + ox + 1.3f * k, cy + 0.2f * k); funnel.lineTo(cx + ox + 1.3f * k, cy + 3.4f * k); funnel.lineTo(cx + ox - 1.3f * k, cy + 4.8f * k); funnel.lineTo(cx + ox - 1.3f * k, cy + 0.2f * k)
        } else { funnel.moveTo(cx + ox - 4.2f * k, cy - 1.9f * k); funnel.lineTo(cx + ox + 4.2f * k, cy - 1.9f * k); funnel.lineTo(cx + ox, cy + 2.8f * k) }
        funnel.close(); dotP.pathEffect = cornerFx; canvas.drawPath(funnel, dotP); dotP.pathEffect = null
        if (sorted) {
            // panah tipis: arah urutan kolom ini
            val ax = cx + 5.2f * k; val up = state and Heads.UP != 0; val d = if (up) -1f else 1f
            canvas.drawRect(ax - 0.6f * k, cy - 4.2f * k, ax + 0.6f * k, cy + 4.2f * k, dotP)
            funnel.reset(); funnel.moveTo(ax - 2.1f * k, cy + d * 2.1f * k); funnel.lineTo(ax + 2.1f * k, cy + d * 2.1f * k); funnel.lineTo(ax, cy + d * 4.9f * k); funnel.close(); canvas.drawPath(funnel, dotP)
        }
        canvas.restore()
    }

    /** Sel judul yang tombol saringnya tersentuh di (x, y); area sentuhnya lebih lebar daripada gambarnya. */
    private fun buttonUnder(x: Float, y: Float): Pair<Int, Int>? {
        if (heads.isEmpty() || x < headW || y < headH) return null
        val c = colUnder(x); val r = rowUnder(y)
        for (rr in intArrayOf(r, r - 1)) {     // jari sering mendarat sedikit di bawah tombolnya
            if (rr < 0 || headAt(rr, c) == Heads.NONE) continue
            val l = xOf(c); val t = yOf(rr); buttonBox(l, t, colWpx(c), rowHpx(rr), rf)
            val reach = max(px(20f), rf.width()); val cx = rf.centerX(); val cy = rf.centerY()
            if (rf.width() >= px(6f) && x >= max(cx - reach, l + colWpx(c) * 0.35f) && x <= l + colWpx(c) && y >= t && y <= max(t + rowHpx(rr), cy + px(16f))) return rr to c
        }
        return null
    }

    private val borderP = Paint().apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.SQUARE }
    private var dashFx: DashPathEffect? = null; private var dotFx: DashPathEffect? = null; private var fxUnit = 0f

    /** Satu sisi garis tepi dari ([x1],[y1]) ke ([x2],[y2]). */
    private fun edge(canvas: Canvas, b: Int, x1: Float, y1: Float, x2: Float, y2: Float) {
        if (b == 0) return
        if (fxUnit != unit) { fxUnit = unit; dashFx = DashPathEffect(floatArrayOf(4f * unit, 2f * unit), 0f); dotFx = DashPathEffect(floatArrayOf(unit, unit), 0f) }
        val k = Border.kind(b)
        val wpx = max(1f, Border.width(b) * unit)
        borderP.color = (0xFF shl 24) or Border.rgb(b)
        borderP.pathEffect = when (k) { Border.DASHED, Border.MEDIUM_DASHED -> dashFx; Border.DOTTED, Border.HAIR -> dotFx; else -> null }
        if (k == Border.DOUBLE) {
            // dua garis tipis berjarak (seperti Excel)
            borderP.strokeWidth = max(1f, unit * 0.75f)
            val d = wpx / 2f
            if (y1 == y2) { canvas.drawLine(x1, y1 - d, x2, y2 - d, borderP); canvas.drawLine(x1, y1 + d, x2, y2 + d, borderP) }
            else { canvas.drawLine(x1 - d, y1, x2 - d, y2, borderP); canvas.drawLine(x1 + d, y1, x2 + d, y2, borderP) }
            return
        }
        borderP.strokeWidth = wpx
        canvas.drawLine(x1, y1, x2, y2, borderP)
    }

    /** Garis tepi semua sel tampak; sisi di DALAM sel gabungan tidak digambar (Excel juga tidak). */
    private fun drawBorders(canvas: Canvas, rows: Lines, cols: Lines) {
        val sh = sheet
        for (a in 0 until rows.n) {
            val r = rows.i[a]; val rh = rows.s[a]
            val row = sh.rows.getOrNull(r) ?: continue
            val y = sy(rows.p[a])
            for (b in 0 until cols.n) {
                val c = cols.i[b]
                // garis Tabel Excel juga ada di sel yang belum pernah diisi
                if (c >= row.size && sh.tables.isEmpty() && run == null) break
                val st = look(r, c)
                if (!st.hasBorder) continue
                val cw = cols.s[b]; val x = sx(cols.p[b])
                var m: CellRange? = null
                for (mm in mergesInView) if (mm.contains(r, c)) { m = mm; break }
                if (m == null || c == m.left) edge(canvas, st.bL, x, y, x, y + rh)
                if (m == null || r == m.top) edge(canvas, st.bT, x, y, x + cw, y)
                if (m == null || c == m.right) edge(canvas, st.bR, x + cw, y, x + cw, y + rh)
                if (m == null || r == m.bottom) edge(canvas, st.bB, x, y + rh, x + cw, y + rh)
            }
        }
    }


    /**
     * Gaya teks sel — sama dengan pratinjau: font pengganti metrik-sama untuk nama font dokumen, ukuran pt × 4/3 piksel
     * Excel (ikut zoom), warna asli di atas kertas putih (tidak dibalik di tema gelap).
     */
    private fun applyStyle(st: CellStyle) {
        cellP.typeface = face(context, st.font, st.bold, st.italic)
        cellP.textSkewX = 0f
        cellP.isUnderlineText = st.underline
        cellP.isStrikeThruText = st.strike
        cellP.textSize = SheetUnits.ofPt(if (st.size > 0f) st.size else CellStyle.BASE_SIZE) * unit
        // warna otomatis Excel = hitam (juga di atas isi gelap) — sama dengan pratinjau
        cellP.color = if (st.color != 0) st.color else INK
    }

    /** Kepekatan teks: baris yang sedang menyempit/melebar isinya ikut memudar. */
    private var ink = 1f

    /** [cut] = tempat tombol saring di kanan sel; angka yang tidak muat lagi boleh berada di baliknya daripada menjadi ###. */
    private fun drawText(canvas: Canvas, r: Int, c: Int, x0: Float, y: Float, full0: Float, rh: Float, lastVisibleCol: Int, cut: Float = 0f) {
        val h = hit(r, c); val f = fade(r, c)
        val own = sheet.look(r, c); val st = if (f != null) f.style(own) else h?.on(own) ?: own
        var x = x0; var full = full0
        if (h != null && (h.icon >= 0 || f != null && f.from.icon >= 0)) {
            val s = iconSize(st, full0, rh)
            if (s > 3f * unit) {
                val tall = SheetUnits.ofPt(if (st.size > 0f) st.size else CellStyle.BASE_SIZE) * unit * 1.17f
                val mid = when (st.vAlign) { VAlign.TOP -> y + unit + tall / 2; VAlign.CENTER -> y + rh / 2; else -> y + rh - unit - tall / 2 }.coerceIn(y + s / 2 + min(unit, (rh - s) / 2), y + rh - s / 2)
                // tanpa angkanya, ikon mengikuti perataan selnya; selain itu ia di tepi kiri
                val own1 = if (h.show) HAlign.LEFT else st.align
                val ix = when (own1) { HAlign.CENTER -> x0 + (full0 - s) / 2; HAlign.RIGHT -> x0 + full0 - s - 2f * unit; else -> x0 + 2f * unit }
                canvas.save(); canvas.clipRect(x0, y, x0 + full0, y + rh); rulePaint.icon(canvas, ix, mid - s / 2, s, h, f, ink); canvas.restore()
                if (h.icon >= 0 && src.align(r, c) == HAlign.LEFT) { x += s + 2f * unit; full -= s + 2f * unit }
            }
        }
        if (h != null && !h.show && src.numeric(r, c) && !(f != null && f.from.show && f.ink < 0.5f)) return
        val text = if (h == null || h.look.fmt.isEmpty() || !src.numeric(r, c)) src.text(r, c) else src.textAs(r, c, h.look.fmt)
        if (text.isEmpty()) return
        applyStyle(st); if (f != null) cellP.color = f.color(own)
        if (ink < 1f) { if (ink <= 0.02f) return; cellP.alpha = (cellP.alpha * ink).toInt() }
        val align = src.align(r, c)
        val cw = if (cut > 0f && src.numeric(r, c) && cellP.measureText(text) > full - cut - textPad * 2) full else full - cut
        val inner = cw - textPad * 2
        if (inner <= 0f) return
        canvas.save()
        if (st.wrap) {
            canvas.clipRect(x, y, x + cw, y + rh)
            val la = when (align) { HAlign.CENTER -> Layout.Alignment.ALIGN_CENTER; HAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
            val w = inner.toInt().coerceAtLeast(1)
            val k = "$text\u0000$w\u0000${System.identityHashCode(st)}\u0000${la.ordinal}\u0000${cellP.textSize}"
            // tata letak teks terbungkus disimpan: dulu dibuat ulang tiap frame untuk tiap sel terbungkus yang tampak
            val sl = wrapCache.get(k) ?: StaticLayout.Builder.obtain(text, 0, text.length, cellP, w).setAlignment(la).build()
                .also { wrapCache.put(k, it) }
            val ty = when (st.vAlign) {
                VAlign.TOP -> y + unit
                VAlign.CENTER -> y + max(unit, (rh - sl.height) / 2f)
                else -> y + max(unit, rh - sl.height - unit)
            }
            canvas.translate(x + textPad, ty)
            sl.draw(canvas)
            canvas.restore()
            return
        }
        var shown: String = text
        val tw = cellP.measureText(shown)
        var left = x; var right = x + cw
        if (tw > inner) {
            if (src.numeric(r, c)) {
                shown = "###"
            } else if (align == HAlign.LEFT) {
                // teks meluber ke sel kosong di kanan (berhenti di sel berisi / sel gabungan)
                var cc = c + 1
                while (right - x - textPad * 2 < tw && cc < sheet.cols && cc <= lastVisibleCol + 1) {
                    if (src.text(r, cc).isNotEmpty() || covered(r, cc)) break
                    right += colWpx(cc); cc++
                }
            } else if (align == HAlign.RIGHT) {
                var cc = c - 1
                while (right - left - textPad * 2 < tw && cc >= 0) {
                    if (src.text(r, cc).isNotEmpty() || covered(r, cc)) break
                    left -= colWpx(cc); cc--
                }
            }
        }
        canvas.clipRect(left, y, right, y + rh)
        val w2 = cellP.measureText(shown)
        val tx = when (align) {
            HAlign.RIGHT -> right - textPad - w2
            HAlign.CENTER -> x + (cw - w2) / 2f
            else -> left + textPad
        }
        val base = when (st.vAlign) {
            VAlign.TOP -> y + unit - cellP.ascent()
            VAlign.CENTER -> y + rh / 2f - (cellP.descent() + cellP.ascent()) / 2f
            else -> y + rh - unit - cellP.descent()      // bawah = bawaan Excel & pratinjau
        }
        canvas.drawText(shown, tx, base, cellP)
        canvas.restore()
    }

    // ---------- seleksi beranimasi ----------
    // Kotak seleksi & sel aktif tidak melompat: tepinya mengalir ke posisi baru (peluruhan eksponensial per frame,
    // jadi saat jari menyeret seleksi pun tetap menempel tanpa jeda). Disimpan dalam koordinat isi (tanpa geseran),
    // sehingga menggulir tidak ikut dianimasikan.

    /** Tampil sekarang: [0..3] = seleksi (kiri, atas, kanan, bawah), [4..7] = sel aktif. */
    private val shown = DoubleArray(8)
    private val goal = DoubleArray(8)
    private var shownInit = false
    private var lastFrame = 0L
    /** Lewati animasi pada gambar berikutnya (ukuran kolom/baris berubah, ganti sheet). */
    private var snapSel = true

    private fun settle(): Boolean {
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(1L, 48L)
        lastFrame = now
        var far = 0.0
        for (i in 0 until 8) far = max(far, abs(goal[i] - shown[i]))
        val snap = !shownInit || snapSel || !Motion.on() || mode == Mode.RESIZE_COL || mode == Mode.RESIZE_ROW ||
            far > 4.0 * max(width, height)
        shownInit = true; snapSel = false
        if (snap) { System.arraycopy(goal, 0, shown, 0, 8); return false }
        val k = 1.0 - kotlin.math.exp(-dt / 55.0)
        var moving = false
        for (i in 0 until 8) {
            val d = goal[i] - shown[i]
            if (abs(d) < 0.5) shown[i] = goal[i] else { shown[i] += d * k; moving = true }
        }
        return moving
    }

    private fun roundBox(canvas: Canvas, r: RectF, radius: Float, p: Paint) {
        val rr = min(radius, min(r.width(), r.height()) / 2f).coerceAtLeast(0f)
        canvas.drawContinuousRect(r, rr, p)
    }

    /** Seleksi yang dipotong ke isi lembar, dihitung sekali per frame sebelum semua bagian layar digambar. */
    private var selTop = 0; private var selLeft = 0; private var selBottom = -1; private var selRight = -1
    private var selMulti = false; private var selActive: CellRange? = null

    private fun prepareSelection() {
        val rows = sheet.rows.size; val cols = sheet.cols
        if (rows == 0 || cols == 0) { selBottom = -1; return }
        val sel = src.selection(); val ar = src.activeRow(); val ac = src.activeCol()
        if (sel.top < 0) { selBottom = -1; return }       // lembar lain yang dibuka hanya untuk memilih rujukan
        selTop = sel.top.coerceIn(0, rows - 1); selBottom = sel.bottom.coerceIn(0, rows - 1)
        selLeft = sel.left.coerceIn(0, cols - 1); selRight = sel.right.coerceIn(0, cols - 1)
        val am = sheet.mergeAt(ar, ac); selActive = am
        goal[0] = slotX(selLeft); goal[1] = slotY(selTop); goal[2] = slotX(selRight + 1); goal[3] = slotY(selBottom + 1)
        val al = am?.left ?: ac; val at = am?.top ?: ar
        goal[4] = slotX(al); goal[5] = slotY(at); goal[6] = slotX((am?.right ?: ac) + 1); goal[7] = slotY((am?.bottom ?: ar) + 1)
        if (settle()) postInvalidateOnAnimation()
        val one = sheet.mergeAt(selTop, selLeft)
        selMulti = !(selTop == selBottom && selLeft == selRight) &&
            !(one != null && one.top == selTop && one.left == selLeft && one.bottom == selBottom && one.right == selRight)
    }

    /** Baris/kolom [k] berada di bagian layar yang sama dengan daftar [l] (beku atau yang digulir). */
    private fun holds(l: Lines, k: Int, row: Boolean): Boolean = (l === (if (row) rowsIce else colsIce)) == (k < (if (row) iceRow else iceCol))
    /** Rentang [a]..[b] menyentuh bagian layar itu. */
    private fun meets(l: Lines, a: Int, b: Int, row: Boolean): Boolean { val z = if (row) iceRow else iceCol; return if (l === (if (row) rowsIce else colsIce)) a < z else b >= z }

    private fun drawSelection(canvas: Canvas, rows: Lines, cols: Lines) {
        if (selBottom < 0 || !meets(rows, selTop, selBottom, true) || !meets(cols, selLeft, selRight, false)) return
        // seluruh seleksi tersaring / tersembunyi: tidak ada yang ditandai
        if (goal[3] - goal[1] <= 0.5 || goal[2] - goal[0] <= 0.5) return
        val ar = src.activeRow(); val ac = src.activeCol(); val am = selActive; val multi = selMulti
        val rad = px(6f)
        selRect.set(sx(shown[0]), sy(shown[1]), sx(shown[2]), sy(shown[3]))
        val activeShown = goal[7] - goal[5] > 0.5 && goal[6] - goal[4] > 0.5
        if (multi) {
            fillP.color = (C.TEAL and 0x00FFFFFF) or 0x26000000
            fillP.isAntiAlias = true
            roundBox(canvas, selRect, rad, fillP)
            if (activeShown) {
                // sel aktif di dalam seleksi tetap polos (warna isinya sendiri) — di posisi aslinya, bukan yang mengalir
                val tr = am?.top ?: ar; val tc = am?.left ?: ac
                rf.set(sx(goal[4]), sy(goal[5]), sx(goal[6]), sy(goal[7]))
                val fill = fillOf(tr, tc)
                // sel aktif = warna selnya sendiri / kertas putih (dulu C.SURFACE: hitam di tema gelap)
                fillP.color = if (fill != 0) fill else PAPER
                rf.inset(1f, 1f)
                roundBox(canvas, rf, px(4f), fillP)
                rf.inset(-1f, -1f)
                if (run != null) bar(canvas, tr, tc, rf.left, rf.top, rf.width(), rf.height())
                drawText(canvas, tr, tc, rf.left, rf.top, rf.width(), rf.height(), tc)
            }
            fillP.isAntiAlias = false
        }
        rf.set(sx(shown[4]), sy(shown[5]), sx(shown[6]), sy(shown[7]))
        if (pulse != 1f && !multi) {
            val cx = rf.centerX(); val cy = rf.centerY(); val hw = rf.width() / 2f * pulse; val hh = rf.height() / 2f * pulse
            rf.set(cx - hw, cy - hh, cx + hw, cy + hh)
        }
        val box = if (multi) selRect else rf
        selP.color = C.TEAL
        selP.strokeWidth = px(2f)
        roundBox(canvas, box, rad, selP)
        if (multi && activeShown) {
            selP.strokeWidth = px(1.25f)
            rf.inset(px(1f), px(1f))
            roundBox(canvas, rf, px(4f), selP)
        }
        if (ownKnobs) place(rows, cols, selTop, selLeft, selBottom, selRight, box)
    }
    /** Bulatan penarik di sudut kiri-atas & kanan-bawah [box], hanya di bagian layar tempat sudut itu berada. */
    private fun place(rows: Lines, cols: Lines, top: Int, left: Int, bottom: Int, right: Int, box: RectF) {
        if (holds(rows, top, true) && holds(cols, left, false) && inPane(box.left, box.top)) handleTL.set(box.left, box.top)
        if (holds(rows, bottom, true) && holds(cols, right, false) && inPane(box.right, box.bottom)) handleBR.set(box.right, box.bottom)
    }
    private val paneBox = RectF()
    private fun inPane(x: Float, y: Float): Boolean { val e = px(1.5f); return x >= paneBox.left - e && x <= paneBox.right + e && y >= paneBox.top - e && y <= paneBox.bottom + e }
    private fun drawKnobs(canvas: Canvas, w: Float, h: Float) {
        if (handleTL.x < -9000f && handleBR.x < -9000f) return
        canvas.save(); canvas.clipRect(headW, headH, w, h)
        if (handleTL.x > -9000f) knob(canvas, handleTL.x, handleTL.y)
        if (handleBR.x > -9000f) knob(canvas, handleBR.x, handleBR.y)
        canvas.restore()
    }
    private fun knob(canvas: Canvas, x: Float, y: Float) {
        dotP.color = grip?.color ?: C.TEAL; canvas.drawCircle(x, y, handleR, dotP)
        dotP.color = C.SURFACE; canvas.drawCircle(x, y, handleR * 0.45f, dotP)
    }

    private val handleTL = PointF(-9999f, -9999f)
    private val handleBR = PointF(-9999f, -9999f)

    private fun drawHeaders(canvas: Canvas, w: Float, h: Float) {
        val sel = src.selection()
        val rows = sheet.rows.size
        val fullCols = rows > 0 && sel.top <= 0 && sel.bottom >= rows - 1
        val fullRows = sel.left <= 0 && sel.right >= sheet.cols - 1
        val ex = edgeX; val ey = edgeY
        // kolom nomor baris
        fillP.color = C.SURFACE2
        canvas.drawRect(0f, headH, headW, h, fillP)
        val rh = if (morphY?.moved == true) rowsHead else rowsMain; val ch = if (morphX?.moved == true) colsHead else colsMain
        if (rh.n > 0) { panY = homeY + offY; rowHeads(canvas, rh, ey, h, sel, fullRows) }
        if (rowsIce.n > 0) { panY = homeY + slideY; rowHeads(canvas, rowsIce, headH, ey, sel, fullRows) }
        // baris judul kolom
        fillP.color = C.SURFACE2
        canvas.drawRect(0f, 0f, w, headH, fillP)
        if (ch.n > 0) { panX = homeX + offX; colHeads(canvas, ch, ex, w, sel, fullCols) }
        if (colsIce.n > 0) { panX = homeX + slideX; colHeads(canvas, colsIce, headW, ex, sel, fullCols) }
        aimMain()
        // sudut kiri-atas: pilih semua
        fillP.color = C.SURFACE2
        canvas.drawRect(0f, 0f, headW, headH, fillP)
        dotP.color = C.MUTED
        dotP.pathEffect = cornerFx
        corner.reset()
        corner.moveTo(headW - px(6f), headH - px(16f)); corner.lineTo(headW - px(6f), headH - px(6f)); corner.lineTo(headW - px(16f), headH - px(6f)); corner.close()
        canvas.drawPath(corner, dotP)
        dotP.pathEffect = null
        lineP.color = C.LINE
        canvas.drawLine(0f, headH, w, headH, lineP)
        canvas.drawLine(headW, 0f, headW, h, lineP)
    }

    private fun rowHeads(canvas: Canvas, rows: Lines, t: Float, b: Float, sel: CellRange, full: Boolean) {
        if (b - t < 1f) return
        canvas.save()
        canvas.clipRect(0f, t, headW, b)
        // penanda seleksi di judul = satu pil membulat yang ikut mengalir bersama kotak seleksi
        if (shownInit && selBottom >= 0 && meets(rows, selTop, selBottom, true) && goal[3] - goal[1] > 0.5) {
            fillP.color = if (full) C.TEAL else C.TEAL_SOFT; fillP.isAntiAlias = true
            rf.set(px(4f), sy(shown[1]) + px(2f), headW - px(4f), sy(shown[3]) - px(2f))
            if (rf.height() > 0f) roundBox(canvas, rf, px(8f), fillP)
            fillP.isAntiAlias = false
        }
        // nomor baris mengecil bila baris sangat pendek (zoom jauh) supaya tidak saling menumpuk
        headP.textSize = min(sp(11f), max(px(7f), sheet.rowH.def * unit * 0.72f))
        val base = (headP.descent() + headP.ascent()) / 2f
        for (k in 0 until rows.n) {
            val r = rows.i[k]; val y = sy(rows.p[k]); val rh = rows.s[k]
            // nomor biru = barisnya sedang disaring, seperti di Excel
            headP.color = if (r in sel.top..sel.bottom) (if (full) C.ON_TEAL else C.TEAL) else if (filtered(r)) C.INFO_TEXT else C.MUTED
            if (rows.a[k] < 1f) headP.alpha = (255 * rows.a[k]).toInt()
            canvas.drawText((r + 1).toString(), headW / 2f, y + rh / 2f - base, headP)
            // ada baris yang disembunyikan sendiri tepat di atasnya: dua garis pendek
            if (r > 0 && (if (k > 0) rows.i[k - 1] != r - 1 else r > (if (rows === rowsIce) ice.top else iceRow)) && sheet.rowState(r - 1) == 1) gap(canvas, headW / 2f - px(9f), y, true)
        }
        canvas.restore()
        headP.textSize = sp(11f)
    }

    private fun colHeads(canvas: Canvas, cols: Lines, l: Float, r: Float, sel: CellRange, full: Boolean) {
        if (r - l < 1f) return
        canvas.save()
        canvas.clipRect(l, 0f, r, headH)
        if (shownInit && selBottom >= 0 && meets(cols, selLeft, selRight, false) && goal[2] - goal[0] > 0.5) {
            fillP.color = if (full) C.TEAL else C.TEAL_SOFT; fillP.isAntiAlias = true
            rf.set(sx(shown[0]) + px(2f), px(4f), sx(shown[2]) - px(2f), headH - px(4f))
            if (rf.width() > 0f) roundBox(canvas, rf, px(8f), fillP)
            fillP.isAntiAlias = false
        }
        val base = headH / 2f - (headP.descent() + headP.ascent()) / 2f
        for (k in 0 until cols.n) {
            val c = cols.i[k]; val x = sx(cols.p[k]); val cw = cols.s[k]
            headP.color = if (c in sel.left..sel.right) (if (full) C.ON_TEAL else C.TEAL) else C.MUTED
            canvas.drawText(CellRange.colName(c), x + cw / 2f, base, headP)
            // batas kolom: garis pendek membulat di tengah (tetap jelas tempat menarik lebar kolom)
            lineP.color = C.LINE
            canvas.drawLine(x + cw, headH * 0.3f, x + cw, headH * 0.7f, lineP)
            if (c > 0 && (if (k > 0) cols.i[k - 1] != c - 1 else c > (if (cols === colsIce) ice.left else iceCol)) && sheet.colW.size(c - 1) <= 0f) gap(canvas, headH / 2f - px(6f), x, false)
        }
        canvas.restore()
    }
    /** Tanda ada baris/kolom tersembunyi di batas [at]: dua garis pendek sejajar. */
    private fun gap(canvas: Canvas, from: Float, at: Float, row: Boolean) {
        fillP.color = C.MUTED; val d = px(1.5f); val th = max(1f, px(1f)); val len = if (row) px(18f) else px(12f)
        for (q in floatArrayOf(-d, d)) if (row) canvas.drawRect(from, at + q - th / 2, from + len, at + q + th / 2, fillP) else canvas.drawRect(at + q - th / 2, from, at + q + th / 2, from + len, fillP)
    }
    private fun filtered(r: Int): Boolean { for (h in heads) if (h.active && r > h.row && r <= h.bottom) return true; return false }

    private val shadeP = Paint()
    private var shadeV: android.graphics.LinearGradient? = null; private var shadeH: android.graphics.LinearGradient? = null
    private val shift = android.graphics.Matrix()

    /** Garis batas bagian beku, dengan bayangan lembut yang muncul begitu isi lain bergulir ke bawahnya. */
    private fun drawIce(canvas: Canvas, w: Float, h: Float) {
        if (bandW <= 0f && bandH <= 0f) return
        val len = px(10f); val ex = edgeX; val ey = edgeY
        if (shadeV == null) { shadeV = android.graphics.LinearGradient(0f, 0f, 0f, len, 0x2A000000, 0, android.graphics.Shader.TileMode.CLAMP); shadeH = android.graphics.LinearGradient(0f, 0f, len, 0f, 0x2A000000, 0, android.graphics.Shader.TileMode.CLAMP) }
        val th = max(1f, px(1.25f))
        fun strength(off: Double) = (min(1.0, off / px(28f)) * 255 * iceT).toInt()
        // garisnya tergambar dari sudut saat bekuan dipasang, dan kembali ke sudut saat dilepas
        if (bandH > 0f) {
            strength(offY).let { a -> if (a > 0) { shift.setTranslate(0f, ey); shadeV!!.setLocalMatrix(shift); shadeP.shader = shadeV; shadeP.alpha = a; canvas.drawRect(headW, ey, w, ey + len, shadeP) } }
            fillP.color = C.MUTED; canvas.drawRect(0f, ey - th / 2, w * iceT, ey + th / 2, fillP)
        }
        if (bandW > 0f) {
            strength(offX).let { a -> if (a > 0) { shift.setTranslate(ex, 0f); shadeH!!.setLocalMatrix(shift); shadeP.shader = shadeH; shadeP.alpha = a; canvas.drawRect(ex, headH, ex + len, h, shadeP) } }
            fillP.color = C.MUTED; canvas.drawRect(ex - th / 2, 0f, ex + th / 2, h * iceT, fillP)
        }
    }

    // ---------- sentuhan ----------

    private enum class Mode { NONE, CELLS, SELECT, COL_HEAD, ROW_HEAD, RESIZE_COL, RESIZE_ROW, CORNER, OBJECT }
    private var mode = Mode.NONE
    private var axis = 0
    private var stopTap = false
    private var downX = 0f; private var downY = 0f
    private var anchorR = 0; private var anchorC = 0
    private var lastR = -1; private var lastC = -1
    private var resizeIdx = -1; private var resizeFrom = 0f; private var resizeStart = 0f
    private var lastResizeTap = 0L; private var lastResizeIdx = -1; private var lastResizeCol = false
    private var lastX = 0f; private var lastY = 0f
    private var selectMenu = false
    private var headMoved = false

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            // ketukan yang menghentikan guliran yang masih meluncur hanya berhenti, tidak ikut memilih sel
            stopTap = !scroller.isFinished
            scroller.forceFinished(true); axis = 0
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (mode != Mode.CELLS) return false
            if (axis == 0) axis = when { abs(dx) > abs(dy) * 2f -> 1; abs(dy) > abs(dx) * 2f -> 2; else -> 3 }
            parent?.requestDisallowInterceptTouchEvent(true)
            if (axis != 2) offX += dx
            if (axis != 1) offY += dy
            clamp(); invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (mode != Mode.CELLS) return false
            scroller.fling(
                offX.toInt(), offY.toInt(), if (axis == 2) 0 else -vx.toInt(), if (axis == 1) 0 else -vy.toInt(),
                0, maxX().coerceAtMost(Int.MAX_VALUE.toDouble()).toInt(), 0, maxY().coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
            )
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (mode != Mode.CELLS || stopTap) return true
            aim(e.x, e.y); val took = layer?.tap(e.x, e.y) == true; aimMain()
            if (took) return true
            buttonUnder(e.x, e.y)?.let { (r, c) -> playSoundEffect(SoundEffectConstants.CLICK); bumps[SheetData.cellKey(r, c)] = SystemClock.uptimeMillis(); invalidate(); src.filterTap(r, c); return true }
            val hit = cellAt(e.x, e.y) ?: return false
            playSoundEffect(SoundEffectConstants.CLICK)
            src.select(KIND_CELLS, hit.first, hit.second, hit.first, hit.second, PHASE_END, false)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (mode != Mode.CELLS || onLayer(e.x, e.y) || buttonUnder(e.x, e.y) != null) return false
            val hit = cellAt(e.x, e.y) ?: return false
            src.doubleTap(hit.first, hit.second)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (mode != Mode.CELLS || axis != 0) return
            aim(e.x, e.y)
            if (layer?.hold(e.x, e.y) == true) { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); mode = Mode.OBJECT; parent?.requestDisallowInterceptTouchEvent(true); return }
            aimMain()
            val hit = cellAt(e.x, e.y) ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            mode = Mode.SELECT; selectMenu = true
            anchorR = hit.first; anchorC = hit.second; lastR = hit.first; lastC = hit.second
            lastX = e.x; lastY = e.y
            parent?.requestDisallowInterceptTouchEvent(true)
            src.select(KIND_CELLS, anchorR, anchorC, lastR, lastC, PHASE_START, true)
        }
    })

    /** Mencubit (dua jari) di area sel = zoom; titik di antara jari tetap di tempat. */
    private var pinched = false
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            if (mode != Mode.CELLS && mode != Mode.NONE) return false
            pinched = true; scroller.forceFinished(true)
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        override fun onScale(d: ScaleGestureDetector): Boolean { setZoom(zoom * d.scaleFactor, d.focusX, d.focusY); return true }
    }).apply { isQuickScaleEnabled = false }   // ketuk-ganda tetap = sunting sel

    /**
     * Roda mouse / trackpad (keyboard + mouse, DeX, Chromebook, cermin layar): gulir lembar seperti di Excel —
     * roda = turun/naik, Shift+roda atau geser mendatar = kiri/kanan, Ctrl+roda = zoom di titik penunjuk.
     * Sebelumnya lembar diam saja saat roda diputar.
     */
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL || !e.isFromSource(android.view.InputDevice.SOURCE_CLASS_POINTER)) return super.onGenericMotionEvent(e)
        val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
        if (v == 0f && h == 0f) return super.onGenericMotionEvent(e)
        if (e.metaState and android.view.KeyEvent.META_CTRL_ON != 0) {
            if (v != 0f) setZoom(zoom * (if (v > 0f) 1.1f else 1f / 1.1f), e.x, e.y)
            return true
        }
        val vc = ViewConfiguration.get(context)
        scroller.forceFinished(true)
        if (e.metaState and android.view.KeyEvent.META_SHIFT_ON != 0 && h == 0f) offX -= v * vc.scaledHorizontalScrollFactor
        else { offY -= v * vc.scaledVerticalScrollFactor; offX += h * vc.scaledHorizontalScrollFactor }
        clamp(); invalidate()
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { pinched = false; endMorph() }
        if (mode == Mode.OBJECT && e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && layer?.dragging == true) { layer?.up(true); mode = Mode.CELLS }   // dua jari = zoom, bukan menyeret
        if (mode == Mode.CELLS || mode == Mode.NONE) {
            scaler.onTouchEvent(e)
            if (pinched || e.pointerCount > 1) {
                // jari kedua: batalkan ketuk/gulir/tekan-lama yang sedang dikenali — ini gerakan zoom
                if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                    val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                    gestures.onTouchEvent(cancel); cancel.recycle()
                }
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { pinched = false; endGesture() }
                return true
            }
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
            headMoved = false; selectMenu = false
            mode = classifyDown(e.x, e.y)
            if (mode != Mode.CELLS) {
                scroller.forceFinished(true)
                parent?.requestDisallowInterceptTouchEvent(true)
                if (mode == Mode.OBJECT) { scaler.onTouchEvent(e); return true }
                if (mode == Mode.SELECT) src.select(KIND_CELLS, anchorR, anchorC, lastR, lastC, PHASE_START, selectMenu)
                else startHeaderGesture(e)
                if (mode != Mode.SELECT) headerMove(e)
                return true
            }
        }
        if (e.actionMasked == MotionEvent.ACTION_MOVE) { lastX = e.x; lastY = e.y }
        return when (mode) {
            Mode.CELLS -> {
                val handled = gestures.onTouchEvent(e)
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) endGesture()
                handled || super.onTouchEvent(e)
            }
            Mode.SELECT -> {
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> { dragSelect(e.x, e.y); startAutoScroll() }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        src.select(KIND_CELLS, anchorR, anchorC, lastR, lastC, PHASE_END, selectMenu)
                        endGesture()
                    }
                }
                true
            }
            Mode.OBJECT -> {
                when (e.actionMasked) {
                    MotionEvent.ACTION_MOVE -> { aim(downX, downY); layer?.move(e.x, e.y); aimMain() }
                    MotionEvent.ACTION_UP -> { aim(downX, downY); layer?.up(false); aimMain(); endGesture() }
                    MotionEvent.ACTION_CANCEL -> { layer?.up(true); endGesture() }
                }
                true
            }
            Mode.NONE -> super.onTouchEvent(e)
            else -> { headerMove(e); true }
        }
    }

    private fun endGesture() {
        mode = Mode.NONE
        parent?.requestDisallowInterceptTouchEvent(false)
        a11y.invalidateRoot()
    }

    private fun onLayer(x: Float, y: Float): Boolean { val l = layer ?: return false; aim(x, y); val hit = l.hits(x, y); aimMain(); return hit }

    private fun classifyDown(x: Float, y: Float): Mode {
        if (y > headH && x > headW) {
            aim(x, y); val grabbed = layer?.down(x, y) == true; aimMain()
            if (grabbed) return Mode.OBJECT
            // objek menutupi bulatan seleksi di bawahnya
            if (onLayer(x, y)) return Mode.CELLS
            // bulatan penarik seleksi, atau rujukan yang baru dipilih
            val sel = grip?.at ?: src.selection(); val menu = grip == null
            val grab = handleR * 3.2f
            if (abs(x - handleBR.x) < grab && abs(y - handleBR.y) < grab) {
                anchorR = sel.top; anchorC = sel.left; lastR = sel.bottom; lastC = sel.right
                selectMenu = menu; return Mode.SELECT
            }
            if (abs(x - handleTL.x) < grab && abs(y - handleTL.y) < grab) {
                anchorR = sel.bottom; anchorC = sel.right; lastR = sel.top; lastC = sel.left
                selectMenu = menu; return Mode.SELECT
            }
            return Mode.CELLS
        }
        if (x <= headW && y <= headH) return Mode.CORNER
        if (y <= headH) {
            // dekat tepi kolom → ubah lebar
            val c = colUnder(x)
            val left = xOf(c); val right = left + colWpx(c)
            val idx = when {
                abs(x - right) < edgeGrab -> c
                abs(x - left) < edgeGrab && c > 0 -> prevVisible(c, true)
                else -> -1
            }
            if (idx in 0 until sheet.cols) { resizeIdx = idx; return Mode.RESIZE_COL }
            return Mode.COL_HEAD
        }
        val r = rowUnder(y)
        val top = yOf(r); val bottom = top + rowHpx(r)
        val idx = when {
            abs(y - bottom) < edgeGrab -> r
            abs(y - top) < edgeGrab && r > 0 -> prevVisible(r, false)
            else -> -1
        }
        if (idx in 0 until sheet.rows.size) { resizeIdx = idx; return Mode.RESIZE_ROW }
        return Mode.ROW_HEAD
    }

    private fun prevVisible(i: Int, col: Boolean): Int {
        var k = i - 1
        while (k > 0 && (if (col) sheet.colW.size(k) else sheet.rowH.size(k)) <= 0f) k--
        return k
    }

    private fun startHeaderGesture(e: MotionEvent) {
        when (mode) {
            Mode.RESIZE_COL, Mode.RESIZE_ROW -> {
                val col = mode == Mode.RESIZE_COL
                resizeFrom = if (col) sheet.colW.size(resizeIdx) else sheet.rowH.size(resizeIdx)
                resizeStart = if (col) e.x else e.y
            }
            Mode.COL_HEAD -> { val c = colUnder(e.x).coerceIn(0, (sheet.cols - 1).coerceAtLeast(0)); anchorC = c; lastC = -1 }
            Mode.ROW_HEAD -> { val r = rowUnder(e.y).coerceIn(0, (sheet.rows.size - 1).coerceAtLeast(0)); anchorR = r; lastR = -1 }
            else -> {}
        }
    }

    private fun headerMove(e: MotionEvent) {
        val act = e.actionMasked
        if (abs(e.x - downX) > touchSlop || abs(e.y - downY) > touchSlop) headMoved = true
        val end = act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL
        when (mode) {
            Mode.RESIZE_COL, Mode.RESIZE_ROW -> {
                val col = mode == Mode.RESIZE_COL
                if (headMoved) {
                    val delta = ((if (col) e.x else e.y) - resizeStart) / unit
                    val size = (resizeFrom + delta).coerceIn(if (col) 6f else 8f, if (col) 800f else 400f)
                    if (col) sheet.colW.set(resizeIdx, size) else sheet.rowH.set(resizeIdx, size)
                    structureChanged()
                    src.resized(col, resizeIdx, resizeFrom, size, end)
                }
                if (end) {
                    if (!headMoved) {
                        // ketuk dua kali tepi judul = sesuaikan otomatis dengan isi
                        val now = SystemClock.uptimeMillis()
                        if (now - lastResizeTap < 400 && lastResizeIdx == resizeIdx && lastResizeCol == col) {
                            val fit = if (col) fitColumn(resizeIdx) else fitRow(resizeIdx)
                            if (col) sheet.colW.set(resizeIdx, fit) else sheet.rowH.set(resizeIdx, fit)
                            structureChanged()
                            src.resized(col, resizeIdx, resizeFrom, fit, true)
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            lastResizeTap = 0
                        } else { lastResizeTap = now; lastResizeIdx = resizeIdx; lastResizeCol = col }
                    }
                    endGesture()
                }
            }
            Mode.COL_HEAD -> {
                if (sheet.cols <= 0 || sheet.rows.isEmpty()) { if (end) endGesture(); return }
                val c = colUnder(e.x.coerceAtLeast(headW)).coerceIn(0, sheet.cols - 1)
                val phase = if (end) PHASE_END else if (act == MotionEvent.ACTION_DOWN) PHASE_START else PHASE_MOVE
                if (c != lastC || end) { lastC = c; src.select(KIND_COLS, 0, anchorC, sheet.rows.size - 1, c, phase, false) }
                if (!end) edgeScrollX(e.x) else endGesture()
            }
            Mode.ROW_HEAD -> {
                if (sheet.rows.isEmpty()) { if (end) endGesture(); return }
                val r = rowUnder(e.y.coerceAtLeast(headH)).coerceIn(0, sheet.rows.size - 1)
                val phase = if (end) PHASE_END else if (act == MotionEvent.ACTION_DOWN) PHASE_START else PHASE_MOVE
                if (r != lastR || end) { lastR = r; src.select(KIND_ROWS, anchorR, 0, r, sheet.cols - 1, phase, false) }
                if (!end) edgeScrollY(e.y) else endGesture()
            }
            Mode.CORNER -> if (end) {
                if (!headMoved && sheet.rows.isNotEmpty()) src.select(KIND_ALL, 0, 0, sheet.rows.size - 1, sheet.cols - 1, PHASE_END, false)
                endGesture()
            }
            else -> if (end) endGesture()
        }
    }

    private fun edgeScrollX(x: Float) {
        val zone = px(36f)
        val d = when { x > width - zone -> px(14f); x < edgeX + zone && offX > 0 -> -px(14f); else -> 0f }
        if (d != 0f) { offX += d; clamp(); invalidate() }
    }

    private fun edgeScrollY(y: Float) {
        val zone = px(36f)
        val d = when { y > height - zone -> px(14f); y < edgeY + zone && offY > 0 -> -px(14f); else -> 0f }
        if (d != 0f) { offY += d; clamp(); invalidate() }
    }

    private fun dragSelect(x: Float, y: Float) {
        val rows = sheet.rows.size; val cols = sheet.cols
        if (rows == 0 || cols == 0) return
        val r = rowUnder(y.coerceAtLeast(headH)).coerceIn(0, rows - 1)
        val c = colUnder(x.coerceAtLeast(headW)).coerceIn(0, cols - 1)
        if (r != lastR || c != lastC) {
            lastR = r; lastC = c
            src.select(KIND_CELLS, anchorR, anchorC, r, c, PHASE_MOVE, selectMenu)
        }
    }

    /** Selama menyeleksi, jari di dekat tepi = layar ikut bergulir. */
    private val autoScroll = object : Runnable {
        override fun run() {
            if (mode != Mode.SELECT) { scrolling = false; return }
            val zone = px(40f); val step = px(16f)
            var dx = 0f; var dy = 0f
            if (lastX > width - zone) dx = step else if (lastX < edgeX + zone && offX > 0) dx = -step
            if (lastY > height - zone) dy = step else if (lastY < edgeY + zone && offY > 0) dy = -step
            if (dx != 0f || dy != 0f) {
                offX += dx; offY += dy; clamp()
                dragSelect(lastX, lastY)
                invalidate()
                postOnAnimation(this)
            } else scrolling = false
        }
    }
    private var scrolling = false
    private fun startAutoScroll() { if (!scrolling) { scrolling = true; postOnAnimation(autoScroll) } }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toDouble(); offY = scroller.currY.toDouble()
            clamp()
            postInvalidateOnAnimation()
            if (scroller.isFinished) a11y.invalidateRoot()
        }
    }

    private fun cellAt(x: Float, y: Float): Pair<Int, Int>? {
        if (x < headW || y < headH) return null
        val c = colUnder(x)
        val r = rowUnder(y)
        if (r !in 0 until sheet.rows.size || c !in 0 until sheet.cols) return null
        val m = sheet.mergeAt(r, c)
        return if (m != null) m.top to m.left else r to c
    }

    // ---------- ukur isi (sesuaikan otomatis) ----------

    /** Lebar kolom yang pas dengan isi terpanjang (dp). Lembar besar: 5.000 baris pertama + yang tampak. */
    fun fitColumn(c: Int): Float {
        var widest = 0f
        val n = sheet.rows.size
        val visTop = rowAt(homeY + offY + bandH); val limit = 5000; val icons = sheet.rules.filter { u -> u.kind == RuleKind.ICONS && u.show && u.areas.any { c in it.left..it.right } }
        fun measure(r: Int) {
            val m = sheet.mergeAt(r, c); if (m != null) return
            val t = src.text(r, c); if (t.isEmpty()) return
            val st = sheet.look(r, c)
            if (st.wrap) return
            applyStyle(st)
            widest = max(widest, cellP.measureText(t) + if (icons.any { it.has(r, c) }) iconSize(st, 1e6f, rowHpx(r)) + 3f * unit else 0f)
        }
        for (r in 0 until min(n, limit)) measure(r)
        for (r in max(visTop, limit) until min(n, visTop + 60)) measure(r)
        return if (widest == 0f) SheetData.DEFAULT_COL_W else ((widest + textPad * 2 + 4f * unit) / unit).coerceIn(8f, 800f)
    }

    /** Tinggi baris yang pas: teks dibungkus / huruf besar (dp). */
    fun fitRow(r: Int): Float {
        var tallest = 0f
        for (c in 0 until sheet.cols) {
            val t = src.text(r, c); if (t.isEmpty()) continue
            val st = sheet.look(r, c)
            applyStyle(st)
            val h = if (st.wrap) {
                val inner = (colWpx(c) - textPad * 2).toInt().coerceAtLeast(1)
                StaticLayout.Builder.obtain(t, 0, t.length, cellP, inner).build().height.toFloat()
            } else cellP.fontMetrics.let { it.descent - it.ascent }
            tallest = max(tallest, h)
        }
        return if (tallest == 0f) SheetData.DEFAULT_ROW_H else max(SheetData.DEFAULT_ROW_H, (tallest + 4f * unit) / unit)
    }

    // ---------- gulir terprogram ----------

    /** Gulir seperlunya supaya sel (r, c) tampak utuh. */
    fun ensureVisible(r: Int, c: Int, animate: Boolean = true) {
        if (width == 0 || height == 0) { post { ensureVisible(r, c, false) }; return }
        metrics()
        // yang beku selalu tampak; selebihnya digulir ke bagian yang bisa digulir
        val viewW = width - headW - bandW; val viewH = height - headH - bandH
        val left = sheet.colW.pos(c) * unit - homeX - bandW; val top = sheet.rowH.pos(r) * unit - homeY - bandH
        val cw = sheet.colW.size(c) * unit; val rh = sheet.rowH.size(r) * unit
        val m = handleR + px(2f)      // bulatan di sudutnya ikut tampak
        var nx = offX; var ny = offY
        if (c >= iceCol) { if (left < nx) nx = left - m else if (left + cw + m > nx + viewW) nx = min(left, left + cw + m - viewW) }
        if (r >= iceRow) { if (top < ny) ny = top - m else if (top + rh + m > ny + viewH) ny = min(top, top + rh + m - viewH) }
        glideTo(nx.coerceIn(0.0, maxX()), ny.coerceIn(0.0, maxY()), animate)
    }

    /** Bagian bawah kisi yang tertutup lembar pengaturan (px): baris terakhir pun masih bisa digulir ke atasnya. */
    private var cover = 0f
    /** Rentang [g] dibawa ke bagian kisi yang masih tampak di atas penutup setinggi [px]; null = penutupnya sudah pergi. */
    fun reveal(g: CellRange?, px: Float) {
        cover = px.coerceIn(0f, max(0f, height - headH)); if (width == 0 || height == 0) return
        metrics(); var nx = offX; var ny = offY
        if (g != null) {
            val viewW = width - headW - bandW; val viewH = height - headH - bandH - cover; val m = px(6f)
            val r = sheet.rowH.next(g.top.coerceIn(0, max(0, sheet.rows.size - 1)), sheet.rows.size).coerceAtMost(max(0, sheet.rows.size - 1)); val c = g.left.coerceIn(0, max(0, sheet.cols - 1)); val e = g.right.coerceIn(c, max(0, sheet.cols - 1))
            val top = sheet.rowH.pos(r) * unit - homeY - bandH; val left = sheet.colW.pos(c) * unit - homeX - bandW; val wide = min(sheet.colW.pos(e + 1) * unit - homeX - bandW - left, viewW - m * 2.0)
            // cukup beberapa baris pertamanya yang tampak; yang sudah tampak tidak digeser
            val need = min((sheet.rowH.pos(min(g.bottom, sheet.rows.size - 1) + 1) * unit - homeY - bandH - top), viewH * 0.8)
            if (r >= iceRow && (top < ny || top + need > ny + viewH)) ny = top - m
            if (c >= iceCol) { if (left < nx) nx = left - m else if (left + wide > nx + viewW) nx = left + wide + m - viewW }
        }
        glideTo(nx.coerceIn(0.0, maxX()), ny.coerceIn(0.0, maxY()), true)
    }

    private fun glideTo(nx: Double, ny: Double, animate: Boolean) {
        if (nx == offX && ny == offY) return
        endMorph(); scroller.forceFinished(true)
        if (animate && Motion.on() && abs(nx - offX) + abs(ny - offY) < height * 4.0) {
            scroller.startScroll(offX.toInt(), offY.toInt(), (nx - offX).toInt(), (ny - offY).toInt(), 260)
            postInvalidateOnAnimation()
        } else {
            offX = nx; offY = ny; invalidate()
            a11y.invalidateRoot()
        }
    }

    /** Posisi (dalam view) sudut kanan-bawah rentang — untuk menu aksi. */
    fun rangeCorner(r: Int, c: Int): Pair<Float, Float> =
        (if (c < 0) headW else xOf(c) + colWpx(c)).coerceIn(headW, width.toFloat()) to (if (r < 0) headH else yOf(r) + rowHpx(r)).coerceIn(headH, height.toFloat())

    /** Sel aktif "mendarat" memantul kecil. */
    fun pulseActive(from: Float = 0.92f) {
        pulseAnim?.cancel()
        if (!Motion.on()) { pulse = 1f; invalidate(); return }
        pulseAnim = ValueAnimator.ofFloat(from, 1f).apply {
            duration = Motion.SPRING_MS
            interpolator = Motion.SPRING
            addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        pulseAnim?.cancel(); iceAnim?.cancel(); endMorph(); scroller.forceFinished(true); removeCallbacks(autoScroll)
        super.onDetachedFromWindow()
    }

    // ---------- aksesibilitas: sel tampak = simpul virtual ----------

    /** Baris & kolom yang tampak saat simpul terakhir dibagikan; nomor simpul = urutannya di sini, bukan nomor barisnya. */
    private var winRows = IntArray(0)
    private var winCols = IntArray(0)

    private fun snapshotWindow(): Boolean {
        val rows = sheet.rows.size; val cols = sheet.cols
        if (rows <= 0 || cols <= 0 || width == 0 || height == 0) return false
        metrics()
        fun list(ax: Axis, ice: Int, from: Int, home: Double, band: Float, off: Double, limit: Int, room: Float): IntArray {
            val a = Lines(); if (band > 0f) fill(a, ax, from, ice, home + band); val b = Lines(); fill(b, ax, max(ice, ax.indexAt((home + off + band) / unit)), limit, home + off + room)
            return a.i.copyOf(a.n) + b.i.copyOf(b.n)
        }
        winRows = list(sheet.rowH, iceRow, ice.top, homeY, bandH, offY, rows, height - headH); winCols = list(sheet.colW, iceCol, ice.left, homeX, bandW, offX, cols, width - headW)
        return winRows.isNotEmpty() && winCols.isNotEmpty()
    }
    private fun nodeOf(r: Int, c: Int): Int { val a = java.util.Arrays.binarySearch(winRows, r); val b = java.util.Arrays.binarySearch(winCols, c); return if (a < 0 || b < 0 || b >= STRIDE) -1 else a * STRIDE + b }
    private fun cellOf(id: Int): Pair<Int, Int>? { val r = winRows.getOrNull(id / STRIDE) ?: return null; val c = winCols.getOrNull(id % STRIDE) ?: return null; return if (r < sheet.rows.size && c < sheet.cols) r to c else null }

    private val a11y = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            layer?.let { l -> l.visible().lastOrNull { o -> l.boundsOf(o, rf); rf.contains(x, y) }?.let { return OBJECTS + sheet.objects.indexOf(it) } }
            if (!snapshotWindow()) return INVALID_ID
            buttonUnder(x, y)?.let { (r, c) -> nodeOf(r, c).let { if (it >= 0) return BUTTONS + it } }
            val hit = cellAt(x, y) ?: return INVALID_ID
            return nodeOf(hit.first, hit.second).let { if (it < 0) INVALID_ID else it }
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            if (!snapshotWindow()) return
            for (a in winRows.indices) for (b in 0 until min(winCols.size, STRIDE)) { ids.add(a * STRIDE + b); if (headAt(winRows[a], winCols[b]) != Heads.NONE) ids.add(BUTTONS + a * STRIDE + b) }
            layer?.visible()?.forEach { ids.add(OBJECTS + sheet.objects.indexOf(it)) }
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            if (id >= OBJECTS) {
                val l = layer; val o = sheet.objects.getOrNull(id - OBJECTS); val b = Rect(0, 0, 1, 1)
                if (l != null && o != null) { l.boundsOf(o, rf); rf.roundOut(b); if (!b.intersect(headW.toInt(), headH.toInt(), width, height)) b.set(0, 0, 1, 1) }
                node.contentDescription = if (l != null && o != null) l.describe(o) else ""
                node.isSelected = o != null && l?.selected === o; node.isClickable = true
                node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, "Pilih dan buka menunya"))
                @Suppress("DEPRECATION") node.setBoundsInParent(b)
                return
            }
            val cell = cellOf(if (id >= BUTTONS) id - BUTTONS else id)
            if (cell == null) {
                node.contentDescription = ""
                @Suppress("DEPRECATION") node.setBoundsInParent(Rect(0, 0, 1, 1))
                return
            }
            val (r, c) = cell
            if (id >= BUTTONS) {
                node.contentDescription = src.filterHint(r, c); node.className = "android.widget.Button"; node.isClickable = true
                node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, "Buka saringan"))
                buttonBox(xOf(c), yOf(r), colWpx(c), rowHpx(r), rf); val b = Rect(); rf.roundOut(b)
                if (!b.intersect(headW.toInt(), headH.toInt(), width, height)) b.set(0, 0, 1, 1)
                @Suppress("DEPRECATION") node.setBoundsInParent(b)
                return
            }
            // Modul 13: koordinat, nilai, dan judul kolom (baris 1) agar sel bisa dipahami tanpa melihat layar
            val headRow = heads.firstOrNull { r > it.row && r <= it.bottom && c >= it.left && c < it.left + it.marks.size }?.row ?: 0
            val head = if (r > headRow) src.text(headRow, c).trim().take(40) else ""
            node.contentDescription = "${CellRange.a1(r, c)}" + (if (head.isNotEmpty()) ", kolom $head" else "") +
                ": ${src.text(r, c).ifBlank { "kosong" }}" + (src.rules()?.at(r, c)?.let { say(it) } ?: "") + (sheet.noteAt(r, c)?.let { ". Komentar${if (it.author.isEmpty()) "" else " dari ${it.author}"}: ${it.text.take(300)}" } ?: "")
            node.isSelected = src.selection().contains(r, c)
            node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, "Pilih sel"))
            node.isClickable = true
            val x = xOf(c).toInt(); val y = yOf(r).toInt()
            val b = Rect(x, y, x + colWpx(c).toInt().coerceAtLeast(1), y + rowHpx(r).toInt().coerceAtLeast(1))
            if (!b.intersect(headW.toInt(), headH.toInt(), width, height)) b.set(0, 0, 1, 1)
            @Suppress("DEPRECATION") node.setBoundsInParent(b)
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            if (id >= OBJECTS) { val o = sheet.objects.getOrNull(id - OBJECTS) ?: return false; layer?.pick(o, true); invalidateVirtualView(id); return true }
            val (r, c) = cellOf(if (id >= BUTTONS) id - BUTTONS else id) ?: return false
            if (id >= BUTTONS) { src.filterTap(r, c); return true }
            src.select(KIND_CELLS, r, c, r, c, PHASE_END, false)
            invalidateVirtualView(id)
            return true
        }
    }

    /** Format bersyarat yang tampak di sel, untuk pembaca layar. */
    private fun say(h: RuleHit): String = when {
        h.none -> ""
        h.icon >= 0 -> ", " + RuleGlyphs.say(h.icon)
        h.bar != null -> ", bilah ${((h.bar.b - h.bar.a) * 100).toInt()} persen"
        h.look.fill != 0 -> ", disorot ${SheetFilters.colorName(h.look.fill and 0xFFFFFF)}"
        h.look.color != 0 -> ", teks ${SheetFilters.colorName(h.look.color and 0xFFFFFF)}"
        else -> ", disorot"
    }

    init { ViewCompat.setAccessibilityDelegate(this, a11y) }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        a11y.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)
}

/**
 * Kartu di sekitar [grid]: tepi setebal [pad] dengan sudut yang sejajar dengan sudut kisinya. Selama baris-barisnya menutup
 * atau membuka, tepi bawahnya ([cut]) mengikuti baris terakhir tanpa menghitung ulang tata letak.
 */
@SuppressLint("ViewConstructor")
class SheetCard(ctx: Context, private val back: android.graphics.drawable.Drawable, private val grid: View, radius: Float, pad: Int) : android.widget.FrameLayout(ctx) {
    /** Tinggi kisi yang tampak; negatif = seluruhnya. */
    var cut = -1f
        set(v) { if (field != v) { field = v; fit() } }

    init {
        setWillNotDraw(false); setPadding(pad, pad, pad, pad)
        // busur biasa, bukan jalur sudut kontinu: dipotong tiap frame saat digulir, dan bedanya tidak kelihatan di sudut sekecil ini
        grid.clipToOutline = true
        grid.outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, shown(v.height), max(0f, radius - pad)) }
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private fun shown(h: Int): Int = if (cut < 0f) h else min(h, cut.toInt())
    private fun fit() {
        back.setBounds(0, 0, width, height - grid.height + shown(grid.height)); grid.invalidateOutline(); invalidate()
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); if (changed || cut >= 0f) fit() }
    override fun onDraw(canvas: Canvas) = back.draw(canvas)
}
