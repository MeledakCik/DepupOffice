package cloud.depup.office

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** Kotak centang tiga keadaan tanpa garis tepi: isinya mengembang berpegas dari tengah, lalu tandanya tergambar. */
internal class TickView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path(); private val part = Path(); private val pm = PathMeasure()
    private var t = 0f
    private var mark = FilterPick.ON
    private var anim: ValueAnimator? = null
    var state = FilterPick.OFF; private set

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun set(s: Int, animate: Boolean) {
        if (s == state) return
        val swap = s != FilterPick.OFF && state != FilterPick.OFF
        state = s; if (s != FilterPick.OFF) mark = s
        anim?.cancel(); val to = if (s == FilterPick.OFF) 0f else 1f
        if (!animate || !Motion.on() || !isAttachedToWindow) { t = to; invalidate(); return }
        anim = ValueAnimator.ofFloat(if (swap) 0.45f else t, to).apply { duration = if (to > 0f) 300L else 130L; interpolator = Motion.STANDARD; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.cancel(); t = if (state == FilterPick.OFF) 0f else 1f }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val s = min(w, h); if (s <= 0f) return
        val l = (w - s) / 2; val o = (h - s) / 2
        p.color = C.SURFACE3; c.drawContinuousRect(l, o, l + s, o + s, s * 0.32f, p)
        if (t <= 0f) return
        val k = (t / 0.6f).coerceAtMost(1f); val z = s * (0.35f + 0.65f * k) / 2; val cx = w / 2; val cy = h / 2
        p.color = C.TEAL; p.alpha = (255 * (k * 1.6f).coerceAtMost(1f)).toInt(); c.drawContinuousRect(cx - z, cy - z, cx + z, cy + z, z * 0.64f, p); p.alpha = 255
        val q = ((t - 0.4f) / 0.6f).coerceIn(0f, 1f); if (q <= 0f) return
        ink.color = C.ON_TEAL; ink.strokeWidth = s * 0.125f; path.rewind()
        if (mark == FilterPick.SOME) { path.moveTo(cx - s * 0.2f, cy); path.lineTo(cx + s * 0.2f, cy) } else { path.moveTo(cx - s * 0.22f, cy + s * 0.01f); path.lineTo(cx - s * 0.06f, cy + s * 0.17f); path.lineTo(cx + s * 0.23f, cy - s * 0.15f) }
        pm.setPath(path, false); part.rewind(); part.rLineTo(0f, 0f); pm.getSegment(0f, pm.length * q, part, true); c.drawPath(part, ink)
    }
}

/** Isi lembar bawah yang bisa digulir sendiri: menarik ke bawah menggulir isinya dulu, baru menutup lembarnya. */
internal fun View.ownScroll(): View = apply {
    isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(22))
    @SuppressLint("ClickableViewAccessibility")
    if (this is RecyclerView) addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN && rv.canScrollVertically(-1)) rv.parent?.requestDisallowInterceptTouchEvent(true); return false }
    })
}

/** Kontrol segmen dengan warna aksen editor lembar. */
internal fun Context.sheetSegments(labels: List<String>, on: Int, pick: (Int) -> Unit): LinearLayout = segmented(labels, on, onPick = pick).apply { (this as PillRow).let { it.textOn = C.ON_TEAL; it.pillColor = C.TEAL } }

/** [ScrollView] di dalam lembar bawah (lihat [ownScroll]). */
internal class PaneScroll(ctx: Context) : ScrollView(ctx) {
    init { isVerticalScrollBarEnabled = false; clipToPadding = false; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(ctx.dp(22)) }
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && canScrollVertically(-1)) parent?.requestDisallowInterceptTouchEvent(true)
        return super.onInterceptTouchEvent(e)
    }
}

/**
 * Lembar saringan satu kolom, seperti menu tombol saring di Excel: urutkan, centang nilai (tanggal per tahun/bulan/hari, bisa
 * dicari), syarat, dan warna. Semua hitungan berjalan di latar dengan mesinnya sendiri, jadi seratus ribu baris pun tidak
 * menahan layar; jumlah baris yang cocok tampil langsung di tombol Terapkan.
 */
internal class SheetFilterUi(
    private val act: AppCompatActivity, private val s: SheetData, private val f: SheetFilter, private val k: Int, private val title: String, private val col: Int,
    private val fresh: () -> BookEngine, private val onSort: (desc: Boolean) -> Unit, private val onApply: (FilterRule?) -> Unit
) {
    private val ui = Handler(Looper.getMainLooper())
    private val job = Executors.newSingleThreadExecutor { r -> Thread(null, r, "sheet-filter", 4L * 1024 * 1024) }
    private var turn = 0
    private var en: BookEngine? = null
    private var got: SheetFilters.Listing? = null
    private var dialog: Dialog? = null
    private var gone = false

    private lateinit var body: LinearLayout
    private lateinit var pane: FrameLayout
    private lateinit var apply: TextView
    private lateinit var applyBox: View
    private lateinit var sorts: LinearLayout
    private val now = f.rules[k]
    private var tab = 0
    private var pick = FilterPick(emptyList(), null)
    private lateinit var draft: FilterDraft
    private var paint: FilterRule.Color? = now as? FilterRule.Color
    private val panes = arrayOfNulls<View>(3)
    private var paneH = 0

    /** Hitung dulu di latar; yang selesai cepat langsung tampil utuh, yang lama tampil dengan kerangka memuat. */
    fun open() {
        var shown = false
        job.execute {
            val e = fresh(); en = e
            val l = try { SheetFilters.list(s, e, f, k) { gone } } catch (_: Throwable) { null }
            ui.post { got = l ?: SheetFilters.Listing(emptyList(), SheetFilters.TEXT, 0, emptyList(), emptyList()); if (gone || act.isFinishing) return@post; if (!shown) { shown = true; show() } else fill() }
        }
        ui.postDelayed({ if (!shown && !gone && !act.isFinishing) { shown = true; show() } }, 140L)
    }

    private fun close() { dismiss() }
    private var dismiss: () -> Unit = {}

    private fun show() {
        dialog = act.sheet { b, out ->
            body = b; dismiss = out
            act.sheetHeader(b, R.drawable.ic_filter, C.TEAL, C.TEAL_BG, title, "Kolom ${CellRange.colName(col)}" + (now?.let { " · disaring: ${SheetFilters.describe(it)}" } ?: ""), out)
            sorts = act.hbox().apply { setPadding(act.dp(16), 0, act.dp(16), act.dp(12)) }; b.add(sorts)
            pane = FrameLayout(act); val h = act.resources.displayMetrics.heightPixels
            paneH = min((h * 0.42f).toInt(), act.dp(380)).coerceAtLeast(act.dp(200))
            b.addView(pane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, paneH))
            val foot = act.hbox().apply { setPadding(act.dp(12), act.dp(10), act.dp(12), act.dp(18)) }
            if (now != null) foot.add(act.btn("Hapus", false, C.TEXT, R.drawable.ic_filter_off) { out(); onApply(null) }, w = ViewGroup.LayoutParams.WRAP_CONTENT, side = 4)
            applyBox = act.btn("Terapkan", true, C.TEAL) { done() }; apply = (applyBox as ViewGroup).getChildAt(0) as TextView
            foot.add(applyBox, w = 0, weight = 1f, side = 4); b.add(foot)
            if (got != null) fill() else pane.addView(waiting(), FrameLayout.LayoutParams(-1, -1))
        }
        dialog?.setOnDismissListener { gone = true; turn++; job.shutdownNow() }
        fitPane(dialog ?: return, body, pane) { paneH }
    }

    /** Baris abu yang berdenyut selama isi kolomnya dibaca. */
    private fun waiting(): View = act.vbox().apply {
        setPadding(act.dp(20), act.dp(8), act.dp(20), 0)
        for (i in 0 until 6) add(View(act).apply { background = act.shape(C.SURFACE2, 10) }, top = if (i == 0) 0 else 12, h = act.dp(if (i == 0) 44 else 26), w = if (i == 0) -1 else act.dp(220 - i * 18))
        if (Motion.on()) { val v = this; ValueAnimator.ofFloat(1f, 0.45f).apply { duration = 700; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; addUpdateListener { if (!v.isAttachedToWindow && v.parent == null) cancel() else v.alpha = it.animatedValue as Float }; start() } }
        contentDescription = "Membaca isi kolom"
    }

    private fun fill() {
        val l = got ?: return
        pick = FilterPick(l.items, now); draft = FilterDraft.of(l.kind, now)
        val (up, down) = SheetFilters.sortWords(l.kind)
        for ((i, w) in listOf(up, down).withIndex()) {
            val on = f.sort == (k to (i == 1))
            sorts.add(act.pressable(w, if (i == 0) R.drawable.ic_sort_up else R.drawable.ic_sort_down, if (on) C.TEAL else C.TEXT, act.shape(if (on) C.TEAL_SOFT else C.SURFACE, 100)) { close(); onSort(i == 1) }
                .apply { minimumHeight = act.dp(46); setPadding(act.dp(10), act.dp(6), act.dp(10), act.dp(6)); contentDescription = "Urutkan $w" + if (on) ", sedang dipakai" else ""; ((getChildAt(1)) as TextView).apply { textSize = 13.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }, w = 0, weight = 1f, side = 4)
        }
        val colors = l.fills.isNotEmpty() || l.fonts.isNotEmpty()
        tab = when { now is FilterRule.Color && colors -> 2; now == null || now is FilterRule.Values -> 0; else -> 1 }
        val bar = act.sheetSegments(if (colors) listOf("Nilai", "Syarat", "Warna") else listOf("Nilai", "Syarat"), tab) { go(it) }
        val at = body.indexOfChild(pane); body.addView(bar, at, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dp(20), 0, act.dp(20), act.dp(8)) })
        val rows = if (l.items.size + 1 > 5 || l.items.any { it.kids.isNotEmpty() }) paneH else max(act.dp(248), act.dp(64) + (l.items.size + 1) * act.dp(ROW))
        paneH = min(paneH, rows); pane.layoutParams.height = paneH
        val old = if (pane.childCount > 0) pane.getChildAt(0) else null
        pane.addView(view(tab), FrameLayout.LayoutParams(-1, -1)); old?.let { o -> if (Motion.on()) o.animate().alpha(0f).setDuration(Motion.FAST).withEndAction { pane.removeView(o) }.start() else pane.removeView(o) }
        count()
    }

    private fun view(i: Int): View = panes[i] ?: (when (i) { 0 -> values(); 1 -> terms(); else -> colors() }).also { panes[i] = it }

    /** Pindah tab: isi lama menyingkir ke arah asalnya, yang baru masuk dari arah tujuannya. */
    private fun go(i: Int) {
        if (i == tab) return
        val dir = if (i > tab) 1 else -1; val a = panes[tab]; tab = i; hideKeys()
        val b = view(i); if (b.parent == null) pane.addView(b, FrameLayout.LayoutParams(-1, -1))
        b.visibility = View.VISIBLE; a?.animate()?.cancel(); b.animate().cancel()
        if (Motion.on()) {
            val d = act.dp(28).toFloat()
            a?.animate()?.translationX(-d * dir)?.alpha(0f)?.setDuration(Motion.FAST)?.setInterpolator(Motion.STANDARD)?.withEndAction { if (tab != panes.indexOf(a)) a.visibility = View.GONE }?.start()
            b.translationX = d * dir; b.alpha = 0f; b.animate().translationX(0f).alpha(1f).setDuration(Motion.MED).setInterpolator(Motion.ENTER).withEndAction(null).start()
        } else { a?.visibility = View.GONE; b.translationX = 0f; b.alpha = 1f }
        count()
    }

    // ================= NILAI =================

    private lateinit var list: RecyclerView
    private var rows: List<FilterPick.Row> = emptyList()
    private val ROW = 46

    private inner class Cell(val box: LinearLayout, val tick: TickView, val label: TextView, val count: TextView, val chev: ImageView) : RecyclerView.ViewHolder(box) {
        var row: FilterPick.Row? = null
        fun bind(r: FilterPick.Row, animate: Boolean) {
            val x = r.item; val same = row?.item === x && row != null; row = r
            label.text = if (x == null) (if (pick.searching) "Semua hasil pencarian" else "Semua") else if (pick.searching) SheetFilters.full(x) else x.label
            label.setTextColor(if (x?.kind == FilterItem.BLANK) C.MUTED else C.TEXT); label.typeface = if (x == null || x.kids.isNotEmpty()) Fonts.head(act) else Fonts.body(act)
            count.text = if (x == null) "${pick.marked()} dari ${pick.total()}" else x.count.toString()
            box.setPadding(act.dp(20 + r.depth * 26), 0, act.dp(8), 0)
            val fold = x != null && x.kids.isNotEmpty() && !pick.searching; chev.visibility = if (fold) View.VISIBLE else View.GONE
            (count.layoutParams as LinearLayout.LayoutParams).marginEnd = act.dp(if (fold) 0 else 12)
            if (fold) { val z = if (pick.isOpen(x!!)) 90f else 0f; if (same && animate && Motion.on()) chev.animate().rotation(z).setDuration(Motion.MED).setInterpolator(Motion.STANDARD).start() else { chev.animate().cancel(); chev.rotation = z } }
            tick.set(pick.state(x), same && animate)
        }
    }

    private inner class Rows : RecyclerView.Adapter<Cell>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Cell {
            val b = act.hbox().apply { layoutParams = RecyclerView.LayoutParams(-1, act.dp(ROW)); background = act.rippleBg(0); isClickable = true; isFocusable = true }
            val t = TickView(act); b.addView(t, LinearLayout.LayoutParams(act.dp(22), act.dp(22)))
            val l = act.tv("", 15f, C.TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }; b.add(l, w = 0, weight = 1f, side = 12)
            val n = act.tv("", 13f, C.MUTED); b.addView(n, LinearLayout.LayoutParams(-2, -2))
            val ch = act.icon(R.drawable.ic_chev, C.MUTED, 20).apply { scaleType = ImageView.ScaleType.CENTER; background = act.rippleBg(100); contentDescription = "Buka rinciannya" }; b.addView(ch, LinearLayout.LayoutParams(act.dp(44), act.dp(44)))
            val c = Cell(b, t, l, n, ch)
            b.setOnClickListener { c.row?.let { r -> pick.toggle(r.item); sync() } }
            b.setOnLongClickListener { c.row?.item?.let { x -> haptic(b); pick.only(x); sync() }; true }
            ch.setOnClickListener { c.row?.item?.let { fold(it) } }
            b.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info); val r = c.row ?: return
                    info.className = "android.widget.CheckBox"; info.isCheckable = true; info.isChecked = pick.state(r.item) == FilterPick.ON
                    info.contentDescription = l.text.toString() + (if (r.item != null) ", ${r.item.count} baris" else "") + if (pick.state(r.item) == FilterPick.SOME) ", tercentang sebagian" else ""
                }
            }
            return c
        }
        override fun onBindViewHolder(h: Cell, i: Int) = h.bind(rows[i], false)
    }

    /** Centang berubah: hanya baris yang tampak yang digambar ulang, dengan centangnya bergerak. */
    private fun sync() { for (i in 0 until list.childCount) (list.getChildViewHolder(list.getChildAt(i)) as Cell).let { c -> c.row?.let { c.bind(it, true) } }; count() }

    private fun fold(x: FilterItem) {
        val was = rows; val at = was.indexOfFirst { it.item === x }; if (at < 0) return
        pick.flip(x); rows = pick.rows(); val d = rows.size - was.size
        list.adapter!!.let { a -> if (d > 0) a.notifyItemRangeInserted(at + 1, d) else if (d < 0) a.notifyItemRangeRemoved(at + 1, -d) }
        (list.findViewHolderForAdapterPosition(at) as? Cell)?.bind(rows[at], true)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun values(): View {
        val v = act.vbox()
        val find = act.field("Cari di kolom ini").apply { textSize = 15f; setSingleLine(); minHeight = act.dp(44); setPadding(act.dp(14), act.dp(8), act.dp(44), act.dp(8)); leadingIcon(R.drawable.ic_search, C.MUTED, 17); imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        val clear = act.icon(R.drawable.ic_close, C.MUTED, 18).apply { scaleType = ImageView.ScaleType.CENTER; background = act.rippleBg(100); contentDescription = "Hapus pencarian"; visibility = View.GONE; setOnClickListener { find.setText("") } }
        val row = FrameLayout(act).apply { addView(find, FrameLayout.LayoutParams(-1, -2)); addView(clear, FrameLayout.LayoutParams(act.dp(44), act.dp(44), Gravity.END or Gravity.CENTER_VERTICAL)) }
        val few = pick.leaves.size <= 6
        if (!few) v.addView(row, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dp(20), act.dp(2), act.dp(20), act.dp(4)) })
        val add = act.hbox().apply { setPadding(act.dp(20), 0, act.dp(12), 0); background = act.rippleBg(0); visibility = View.GONE; minimumHeight = act.dp(42); isClickable = true }
        val addTick = TickView(act); add.addView(addTick, LinearLayout.LayoutParams(act.dp(20), act.dp(20))); add.add(act.tv("Tambahkan ke saringan sekarang", 14f, C.TEXT), w = 0, weight = 1f, side = 12)
        add.setOnClickListener { pick.add = !pick.add; addTick.set(if (pick.add) FilterPick.ON else FilterPick.OFF, true); add.contentDescription = "Tambahkan ke saringan sekarang" + if (pick.add) ", aktif" else ""; count() }
        v.add(add)
        val none = act.tv("", 14f, C.MUTED).apply { gravity = Gravity.CENTER; setPadding(act.dp(28), act.dp(28), act.dp(28), 0); visibility = View.GONE }; v.add(none)
        rows = pick.rows()
        list = RecyclerView(act).apply {
            layoutManager = LinearLayoutManager(act); adapter = Rows(); setHasFixedSize(true); clipToPadding = false; setPadding(0, 0, 0, act.dp(6)); overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            itemAnimator = (itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)?.apply { addDuration = Motion.MED; removeDuration = Motion.FAST; moveDuration = Motion.MED; supportsChangeAnimations = false }?.takeIf { Motion.on() }
            ownScroll()
        }
        v.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        if (pick.items.isEmpty()) { none.text = "Tidak ada baris data di kolom ini."; none.visibility = View.VISIBLE }
        var ask = 0
        find.onText { q ->
            clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            val me = ++ask
            job.execute {
                val l = pick.find(q) { me != ask || gone }
                ui.post {
                    if (me != ask || gone) return@post
                    pick.show(q, l); rows = pick.rows(); list.adapter!!.notifyDataSetChanged(); list.scrollToPosition(0)
                    none.text = "Tidak ada yang cocok dengan “${q.trim()}”."; none.visibility = if (pick.searching && l.isEmpty()) View.VISIBLE else View.GONE
                    if (pick.had) add.showIf(pick.searching && l.isNotEmpty()); count()
                }
            }
        }
        find.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { hideKeys(); true } else false }
        // sedang mencari: tombol urut menyingkir supaya hasilnya mendapat tempat
        val was = find.onFocusChangeListener; find.setOnFocusChangeListener { x, has -> was?.onFocusChange(x, has); sorts.showIf(!has) }
        return v
    }

    // ================= SYARAT =================

    private fun terms(): View {
        val scroll = PaneScroll(act); val v = act.vbox().apply { setPadding(act.dp(20), act.dp(4), act.dp(20), act.dp(16)) }; scroll.addView(v)
        if (now is FilterRule.Foreign) v.add(act.tv("Kolom ini disaring dengan aturan dari Excel (${SheetFilters.describe(now)}). Aturan itu tetap berlaku sampai diganti.", 13f, C.MUTED).apply { background = act.shape(C.SURFACE, 14); setPadding(act.dp(14), act.dp(10), act.dp(14), act.dp(10)) })
        val chips = FlowRow(act, act.dp(8), act.dp(8)); val views = HashMap<String, TextView>()
        val top = act.hbox().apply { setPadding(0, act.dp(12), 0, 0) }
        val own = act.vbox()
        lateinit var paintAll: () -> Unit
        fun chip(q: String, w: String) = act.tv(w, 13.5f, C.TEXT, true).apply {
            gravity = Gravity.CENTER; minHeight = act.dp(38); setPadding(act.dp(14), 0, act.dp(14), 0); isClickable = true; isFocusable = true
            setOnClickListener { hideKeys(); draft.quick = if (draft.quick == q) null else q; if (draft.quick != null) boing(0.9f); paintAll(); count() }; springPress(0.94f)
            views[q] = this
        }
        for ((q, w) in draft.quicks()) chips.addView(chip(q, w))
        v.add(chips)

        // N teratas / terbawah: berapa, dan baris atau persen
        val num = act.tv(draft.n.toString(), 16f, C.TEXT, true).apply { gravity = Gravity.CENTER; minWidth = act.dp(46) }
        fun step(d: Int) { val x = (draft.n + d).coerceIn(1, if (draft.percent) 100 else 500); if (x == draft.n) return; draft.n = x; num.rollTo(x); count() }
        fun knob(icon: Int, w: String, d: Int) = act.iconBtn(icon, w, C.TEXT, 20) { step(d) }.apply { background = act.rippleBg(100); setOnLongClickListener { step(d * 10); true } }
        top.addView(act.hbox().apply { background = act.shape(C.SURFACE, 100); addView(knob(R.drawable.ic_minus, "Kurangi", -1), LinearLayout.LayoutParams(act.dp(44), act.dp(44))); addView(num); addView(knob(R.drawable.ic_plus, "Tambah", 1), LinearLayout.LayoutParams(act.dp(44), act.dp(44))) })
        top.addView(act.sheetSegments(listOf("Baris", "Persen"), if (draft.percent) 1 else 0) { draft.percent = it == 1; if (draft.percent && draft.n > 100) { draft.n = 100; num.rollTo(100) }; count() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = act.dp(10) })
        top.visibility = View.GONE; v.add(top)

        v.add(act.tv("Syarat sendiri", 13f, C.MUTED, true), top = 18); v.add(own, top = 6)
        val opA = pill(); val opB = pill(); val inA = value(draft.av); val inB = value(draft.bv)
        val rowA = line(opA, inA); val rowB = line(opB, inB)
        val join = act.sheetSegments(listOf("Dan", "Atau"), if (draft.and) 0 else 1) { draft.and = it == 0; count() }
        val more = act.tv("Tambah syarat kedua", 13.5f, C.TEAL, true).apply { minHeight = act.dp(42); gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(12), 0, act.dp(12), 0); background = act.rippleBg(100); isClickable = true; isFocusable = true; springPress(0.96f) }
        own.add(rowA); own.addView(join, LinearLayout.LayoutParams(act.dp(168), -2).apply { topMargin = act.dp(8) }); own.add(rowB, top = 8); own.add(more, top = 4, w = -2)
        fun two(on: Boolean, animate: Boolean) { if (animate) { join.showIf(on); rowB.showIf(on) } else { join.visibility = if (on) View.VISIBLE else View.GONE; rowB.visibility = join.visibility }; more.text = if (on) "Hapus syarat kedua" else "Tambah syarat kedua" }
        paintAll = {
            for ((q, t) in views) { val on = draft.quick == q; t.background = act.rippleBg(100, if (on) C.TEAL else C.SURFACE); t.setTextColor(if (on) C.ON_TEAL else C.TEXT); t.isSelected = on }
            top.showIf(draft.quick == FilterDraft.TOP || draft.quick == FilterDraft.BOTTOM)
            opA.text = FilterDraft.label(draft.a, draft.kind); draft.b?.let { opB.text = FilterDraft.label(it, draft.kind) }
            own.animate().alpha(if (draft.quick == null) 1f else 0.5f).setDuration(Motion.FAST).start()
        }
        fun menu(p: TextView, first: Boolean) = p.setOnClickListener {
            val m = android.widget.PopupMenu(act, p); draft.ops().forEachIndexed { i, o -> m.menu.add(0, i, i, FilterDraft.label(o, draft.kind)) }
            if (first && draft.kind != SheetFilters.TEXT) m.menu.add(0, 99, 99, "Antara…")
            m.setOnMenuItemClickListener { e -> draft.quick = null; if (e.itemId == 99) { draft.between(); two(true, true) } else if (first) draft.a = draft.ops()[e.itemId] else draft.b = draft.ops()[e.itemId]; paintAll(); count(); true }; m.show()
        }
        menu(opA, true); menu(opB, false)
        inA.onText { draft.av = it; if (it.isNotBlank() && draft.quick != null) { draft.quick = null; paintAll() }; count(260L) }; inB.onText { draft.bv = it; count(260L) }
        more.setOnClickListener { if (draft.b == null) { draft.b = if (draft.kind == SheetFilters.TEXT) FilterDraft.Op.HAS else FilterDraft.Op.LE; draft.quick = null; two(true, true) } else { draft.b = null; two(false, true) }; paintAll(); count() }
        two(draft.b != null, false); paintAll(); top.visibility = if (draft.quick == FilterDraft.TOP || draft.quick == FilterDraft.BOTTOM) View.VISIBLE else View.GONE; own.alpha = if (draft.quick == null) 1f else 0.5f
        return scroll
    }

    /** Pemilih jenis syarat: kapsul dengan segitiga kecil. */
    private fun pill(): TextView = act.tv("", 14f, C.TEXT, true).apply {
        gravity = Gravity.CENTER_VERTICAL; minHeight = act.dp(48); maxLines = 1; setPadding(act.dp(16), 0, act.dp(12), 0); background = act.rippleBg(100, C.SURFACE); isClickable = true; isFocusable = true
        androidx.core.content.ContextCompat.getDrawable(act, R.drawable.ic_down)?.mutate()?.let { d -> d.setBounds(0, 0, act.dp(16), act.dp(16)); setCompoundDrawablesRelative(null, null, d, null); compoundDrawablePadding = act.dp(6); compoundDrawableTintList = android.content.res.ColorStateList.valueOf(C.MUTED) }
        springPress(0.96f)
    }
    private fun value(v: String): EditText = act.field(if (draft.kind == SheetFilters.DATE) "tgl/bln/thn" else if (draft.kind == SheetFilters.NUMBER) "Angka" else "Teks").apply {
        setSingleLine(); setText(v); textSize = 15f; imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType = when (draft.kind) { SheetFilters.TEXT -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; SheetFilters.DATE -> InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE; else -> InputType.TYPE_CLASS_PHONE }
        setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { hideKeys(); if (applyBox.isEnabled) done(); true } else false }
    }
    private fun line(op: TextView, v: EditText): View = act.hbox().apply {
        addView(op, LinearLayout.LayoutParams(-2, -2)); addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = act.dp(8) })
        if (draft.kind == SheetFilters.DATE) addView(act.iconBtn(R.drawable.ic_calendar, "Pilih tanggal", C.TEAL, 22) { date(v) }.apply { background = act.rippleBg(100) }, LinearLayout.LayoutParams(act.dp(48), act.dp(48)))
    }
    private fun date(v: EditText) {
        val q = CellEntry.serialOf(v.text.toString())?.let { FormulaEngine.dateParts(it) } ?: FormulaEngine.dateParts(SheetFilters.today())
        android.app.DatePickerDialog(act, { _, y, m, d -> v.setText(String.format(java.util.Locale.ROOT, "%02d/%02d/%04d", d, m + 1, y)); v.setSelection(v.text.length) }, q[0], q[1] - 1, q[2]).show()
    }

    // ================= WARNA =================

    private fun colors(): View {
        val l = got!!; val scroll = PaneScroll(act); val v = act.vbox().apply { setPadding(0, 0, 0, act.dp(12)) }; scroll.addView(v); val ticks = ArrayList<Pair<FilterRule.Color, TickView>>()
        fun part(name: String, items: List<FilterItem>, font: Boolean) {
            if (items.isEmpty()) return
            v.addView(act.tv(name, 13f, C.MUTED, true).apply { setPadding(act.dp(20), act.dp(if (v.childCount == 0) 4 else 14), act.dp(20), act.dp(2)) })
            for (x in items) {
                val r = FilterRule.Color(x.rgb, font); val w = SheetFilters.colorName(x.rgb) + if (x.rgb == 0 && font) " khusus" else ""
                val b = act.hbox().apply { setPadding(act.dp(20), 0, act.dp(20), 0); minimumHeight = act.dp(48); background = act.rippleBg(0); isClickable = true; isFocusable = true; contentDescription = "$name: $w, ${x.count} baris" }
                b.addView(View(act).apply { background = act.shape(if (x.rgb == 0) C.SURFACE3 else x.rgb, 100) }, LinearLayout.LayoutParams(act.dp(26), act.dp(26)))
                b.add(act.tv(w, 15f, C.TEXT), w = 0, weight = 1f, side = 12); b.addView(act.tv(x.count.toString(), 13f, C.MUTED))
                val t = TickView(act).apply { set(if (paint == r) FilterPick.ON else FilterPick.OFF, false) }; ticks.add(r to t); b.addView(t, LinearLayout.LayoutParams(act.dp(22), act.dp(22)).apply { marginStart = act.dp(12) })
                b.setOnClickListener { paint = if (paint == r) null else r; for ((q, k) in ticks) k.set(if (q == paint) FilterPick.ON else FilterPick.OFF, true); count() }
                v.add(b)
            }
        }
        part("Warna isi sel", l.fills, false); part("Warna teks", l.fonts, true)
        return scroll
    }

    // ================= TERAPKAN =================

    private var ready: FilterRule? = null
    /** true = pilihannya berarti "tampilkan semua". */
    private var all = false

    /** Aturan tab yang sedang tampak dan banyaknya baris yang cocok, untuk tombol Terapkan. */
    private fun count(wait: Long = 0L) {
        if (got == null) { enable(false, "Terapkan"); return }
        val me = ++turn; all = false
        if (tab == 0) {
            if (pick.items.isEmpty() || pick.none) { ready = null; enable(false, "Terapkan"); return }
            ready = pick.rule(); all = ready == null; enable(true, if (!all) "Terapkan · ${rows(pick.count())}" else if (now == null) "Selesai" else "Tampilkan semua"); return
        }
        val r = if (tab == 1) draft.rule() else paint
        ready = r; if (r == null) { enable(false, "Terapkan"); return }
        ui.postDelayed({
            if (me != turn || gone) return@postDelayed
            job.execute {
                val e = en ?: return@execute; val g = f.with(k, r)
                val n = try { val h = SheetFilters.hidden(s, e, g); (SheetFilters.range(s, g)?.rows ?: 1) - 1 - h.cardinality() } catch (_: Throwable) { -1 }
                ui.post { if (me == turn && !gone) enable(true, if (n < 0) "Terapkan" else "Terapkan · ${rows(n)}") }
            }
        }, wait)
        if (!applyBox.isEnabled) enable(true, "Terapkan")
    }
    private fun rows(n: Int) = java.text.NumberFormat.getIntegerInstance(java.util.Locale("id", "ID")).format(n) + " baris"
    private fun enable(on: Boolean, w: String) {
        apply.morphText(w); applyBox.contentDescription = w
        if (applyBox.isEnabled != on) { applyBox.isEnabled = on; applyBox.animate().alpha(if (on) 1f else 0.4f).setDuration(Motion.FAST).start() }
    }
    private fun done() {
        if (!applyBox.isEnabled) return
        val r = ready; if (r == null && !all) return
        hideKeys(); close(); if (r != now) onApply(r)
    }
    private fun hideKeys() {
        val v = dialog?.currentFocus ?: return
        (act.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0); v.clearFocus()
    }
}

/** Panggil [f] tiap isi berubah. */
internal fun EditText.onText(f: (String) -> Unit) = addTextChangedListener(object : android.text.TextWatcher {
    override fun afterTextChanged(e: android.text.Editable?) = f(e?.toString().orEmpty())
    override fun beforeTextChanged(x: CharSequence?, a: Int, b: Int, c: Int) {}
    override fun onTextChanged(x: CharSequence?, a: Int, b: Int, c: Int) {}
})

// ================= BEKUKAN =================

/** Gambar kecil sebuah lembar: baris/kolom beku berwarna, sisanya bergulir sekali untuk menunjukkan maksudnya. */
internal class FreezeArt(ctx: Context, private val rows: Int, private val cols: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private var t = 0f; private var anim: ValueAnimator? = null
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun play(delay: Long) {
        if (!Motion.on()) return
        anim?.cancel(); anim = ValueAnimator.ofFloat(0f, 1f).apply { startDelay = delay; duration = 1500L; interpolator = null; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() }
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.cancel(); t = 0f }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w <= 0f || h <= 0f) return
        val cw = w / 4.4f; val ch = h / 5f; val go = kotlin.math.sin(t * Math.PI).toFloat().let { it * it }      // pergi lalu kembali, halus di kedua ujung
        val dy = if (rows > 0 || cols == 0) go * ch * 1.6f else 0f; val dx = if (cols > 0) go * cw * 1.3f else 0f
        val save = c.save(); val r = dpf(10f); val clip = Path().apply { addContinuousRect(0f, 0f, w, h, r) }; c.clipPath(clip)
        p.color = 0xFFFFFFFF.toInt(); c.drawRect(0f, 0f, w, h, p)
        val bx = cols * cw; val by = rows * ch
        fun cells(l: Float, o: Float, rr: Float, b: Float, ox: Float, oy: Float, head: Boolean) {
            if (rr - l < 1f || b - o < 1f) return
            val k = c.save(); c.clipRect(l, o, rr, b)
            if (head) { p.color = 0xFFD8F0E0.toInt(); c.drawRect(l, o, rr, b, p) }
            for (i in 0..7) for (j in 0..6) {
                val x = j * cw - ox; val y = i * ch - oy; if (x > rr || y > b || x + cw < l || y + ch < o) continue
                p.color = if (head) 0xFF15703A.toInt() else 0xFFC9CDD2.toInt(); val m = 0.46f + ((i * 7 + j * 5) % 4) * 0.1f
                c.drawRoundRect(x + cw * 0.16f, y + ch * 0.36f, x + cw * (0.16f + m * 0.75f), y + ch * 0.64f, ch * 0.14f, ch * 0.14f, p)
            }
            p.color = 0xFFE7E9EC.toInt(); for (i in 1..7) c.drawRect(l, i * ch - oy - 0.5f, rr, i * ch - oy + 0.5f, p); for (j in 1..6) c.drawRect(j * cw - ox - 0.5f, o, j * cw - ox + 0.5f, b, p)
            c.restoreToCount(k)
        }
        cells(bx, by, w, h, dx, dy, false); cells(bx, 0f, w, by, dx, 0f, true); cells(0f, by, bx, h, 0f, dy, true); cells(0f, 0f, bx, by, 0f, 0f, true)
        p.color = 0xFF15703A.toInt(); val q = dpf(1.5f); if (rows > 0) c.drawRect(0f, by - q / 2, w, by + q / 2, p); if (cols > 0) c.drawRect(bx - q / 2, 0f, bx + q / 2, h, p)
        c.restoreToCount(save)
    }
    private fun dpf(v: Float) = v * resources.displayMetrics.density
}

internal object SheetFreezeUi {
    /** Pilihan bekuan. [r], [c] = sel aktif: "sampai sel ini" menahan semua baris di atasnya dan kolom di kirinya. */
    fun show(act: AppCompatActivity, now: Freeze, r: Int, c: Int, pick: (Freeze) -> Unit) = act.sheet { body, dismiss ->
        fun words(f: Freeze) = listOfNotNull(if (f.rows > 0) "${f.rows} baris" else null, if (f.cols > 0) "${f.cols} kolom" else null).joinToString(" dan ")
        act.sheetHeader(body, R.drawable.ic_freeze, C.TEAL, C.TEAL_BG, "Bekukan", if (now.none) "Baris atau kolom yang tetap terlihat saat digulir" else "Sekarang: ${words(now)} tetap terlihat", dismiss)
        val pad = act.vbox().apply { setPadding(act.dp(14), 0, act.dp(14), act.dp(20)) }; body.add(pad)
        val all = ArrayList<Triple<String, String, Freeze>>()
        all.add(Triple("Baris judul", "Baris 1", Freeze(1, 0))); all.add(Triple("Kolom pertama", "Kolom A", Freeze(0, 1))); all.add(Triple("Keduanya", "Baris 1 dan kolom A", Freeze(1, 1)))
        val here = Freeze(r, c); val a1 = CellRange.a1(r, c)
        if (!here.none && all.none { it.third == here }) all.add(Triple("Sampai sel $a1", words(here).replace(" dan ", ", "), here))
        var line: LinearLayout? = null
        all.forEachIndexed { i, (name, sub, f) ->
            if (i % 2 == 0) line = act.hbox().also { pad.add(it, top = if (i == 0) 0 else 10) }
            val on = now == f; val art = FreezeArt(act, f.rows.coerceAtMost(2), f.cols.coerceAtMost(2))
            val card = act.vbox(10).apply {
                background = act.rippleBg(20, if (on) C.TEAL_SOFT else C.SURFACE); isClickable = true; isFocusable = true; isSelected = on; contentDescription = "Bekukan $name, $sub" + if (on) ", sedang dipakai" else ""
                addView(art, LinearLayout.LayoutParams(-1, act.dp(76))); val t = act.hbox(); t.add(act.tv(name, 14.5f, if (on) C.TEAL else C.TEXT, true), w = 0, weight = 1f); if (on) t.addView(act.icon(R.drawable.ic_check, C.TEAL, 18), LinearLayout.LayoutParams(act.dp(18), act.dp(18)))
                add(t, top = 10); add(act.tv(sub, 12.5f, C.MUTED).apply { maxLines = 2 }, top = 1)
                setOnClickListener { dismiss(); if (!on) pick(f) }; springPress(0.96f)
            }
            line!!.addView(card, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = act.dp(5); marginEnd = act.dp(5) }); art.play(420L + i * 160L)
        }
        if (all.size % 2 == 1) line!!.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = act.dp(5); marginEnd = act.dp(5) })
        if (!now.none) pad.add(act.btn("Lepas bekuan", false, C.TEXT, R.drawable.ic_close) { dismiss(); pick(Freeze.NONE) }, top = 14, side = 5)
        else if (here.none) pad.add(act.tv("Pilih sebuah sel lebih dulu untuk membekukan lebih banyak baris atau kolom sampai sel itu.", 12.5f, C.MUTED).apply { gravity = Gravity.CENTER }, top = 14, side = 8)
    }
}
