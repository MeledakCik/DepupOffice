package cloud.depup.office

import android.app.Dialog
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Layar grafik: pratinjaunya selalu tampak di atas, setelannya di bawah (jenis, data, judul, gaya, sumbu, dan tiap seri).
 * Semua ubahan langsung terlihat di pratinjau; lembarnya baru berubah saat "Sisipkan" atau "Terapkan" ditekan, sebagai
 * satu langkah Urungkan. [first] null = grafik baru untuk data [seed].
 */
internal class ChartUi(private val act: AppCompatActivity, private val host: Host, private val first: ChartBody?, seed: ChartRange?) {
    interface Host {
        val art: SheetArt
        val engine: BookEngine
        val currency: String
        val dateBase: Int
        /** Lembar tempat grafiknya, dan ukurannya di sana (satuan lembar). */
        val home: SheetData
        val size: DoubleArray
        fun sheetOf(name: String): SheetData?
        /** Pilih rentang langsung di kisi; layar ini ditutup dulu dan dibuka lagi sesudahnya. */
        fun pick(now: ChartRange?, done: (SheetData, CellRange) -> Unit, back: () -> Unit)
        /** Pasang hasilnya; [scene] sedang terlihat di [from] (letak layar). */
        fun commit(b: ChartBody, scene: Scene?, from: RectF?)
    }

    private val ui = Handler(Looper.getMainLooper())
    private val job = Executors.newSingleThreadExecutor { r -> Thread(null, r, "chart-thumbs", 2L * 1024 * 1024).apply { isDaemon = true } }
    private val ink = ScenePaint(act)
    private var gone = false
    /** Lembarnya ditutup sebentar supaya rentang bisa dipilih di kisi. */
    private var away = false

    private var now: ChartBody? = first
    private var doc: ChartDoc? = null
    private var spec: ChartSpec? = null
    private var data: ChartData? = null
    /** Rentang datanya; null = datanya tidak membentuk satu tabel yang rapi. */
    private var range: ChartRange? = null
    private var numeric = false
    /** Seri yang dipakai grafik lingkaran. */
    private var solo = -1
    private val spare = ChartDoc.Spare()
    private val pool = HashMap<String, XmlEl>()
    private var best: List<ChartKind> = emptyList()
    /** Naik tiap kali bentuknya berubah; gambar kecil yang lama dibuang. */
    private var stamp = 0

    private var dialog: Dialog? = null
    private var out: () -> Unit = {}
    private lateinit var body: LinearLayout
    private lateinit var holder: FrameLayout
    private lateinit var preview: ChartPreview
    private lateinit var empty: View
    private lateinit var foot: View
    private lateinit var apply: View
    private var pages = SheetPages(act) { out() }
    private lateinit var stage: FrameLayout
    private var tabs: ChipRow? = null
    private var tab = 0

    init {
        if (first != null) { read(first); range = doc?.lines()?.let { ChartRange.of(it) }?.takeIf { host.sheetOf(it.sheet) != null } }
        else if (seed != null) start(seed)
        range?.let { g -> learn(g) }
    }
    private fun sheet(g: ChartRange) = host.sheetOf(g.sheet) ?: host.home
    /** Jenisnya masih yang disarankan, belum dipilih sendiri. */
    private var free = first == null
    private fun learn(g: ChartRange) { val s = sheet(g); numeric = ChartMaker.numeric(s, host.engine, g); best = ChartMaker.best(s, host.engine, g); if (solo !in g.use) solo = g.use.firstOrNull() ?: -1 }
    private fun read(b: ChartBody) { now = b; doc = ChartDoc(XmlEl.parse(b.xml)); spec = b.spec(host.art.colors); data = spec?.let { host.art.data(it) } }
    private fun start(g: ChartRange) { range = g; learn(g); val k = best.firstOrNull() ?: ChartKind.COLUMN; read(ChartBody.of(ChartMaker.fresh(sheet(g), host.engine, used(g, k), k))) }
    /** Rentang [g] sebagaimana dipakai jenis [k]: lingkaran hanya menggambar satu seri. */
    private fun used(g: ChartRange, k: ChartKind) = if (k.round) g.copy(use = listOf(solo)) else g

    // ================= BUKA & TUTUP =================

    fun open() {
        away = false; pages = SheetPages(act) { out() }; tabs = null
        val d = act.sheet { b, dismiss ->
            body = b; out = dismiss
            pages.head(b, R.drawable.ic_chart, NAME, dismiss)
            holder = FrameLayout(act).apply { background = act.shape(C.SURFACE2, 22) }
            val m = act.resources.displayMetrics; val (top, low) = split(m.heightPixels - act.dp(220), min(m.widthPixels, act.dp(640)))
            preview = ChartPreview(act, host.size[0], host.size[1]) { zone, point -> tapped(zone, point) }
            holder.addView(preview, FrameLayout.LayoutParams(-1, -1).apply { val m = act.dp(10); setMargins(m, m, m, m) })
            empty = blank(); holder.addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            b.addView(holder, LinearLayout.LayoutParams(-1, top).apply { setMargins(act.dp(16), 0, act.dp(16), act.dp(10)) })
            b.addView(pages.pane, LinearLayout.LayoutParams(-1, low))
            apply = act.btn(if (first == null) "Sisipkan grafik" else "Terapkan", true, C.TEAL) { done() }
            foot = act.vbox().apply { setPadding(act.dp(16), act.dp(8), act.dp(16), act.dp(16)); add(apply) }; b.add(foot)
        }
        dialog = d; d.setOnDismissListener { if (!away) { gone = true; job.shutdownNow() } }
        pages.attach(d); fit(d)
        stage = FrameLayout(act)
        val home = act.vbox().apply { setBackgroundColor(ground) }
        val names = TABS.filterIndexed { i, _ -> now != null || i == DATA }
        tab = if (now == null) DATA else tab
        tabs = ChipRow(act, names, names.indexOf(TABS[tab]), before = { pages.hideKeys() }) { i -> turn(TABS.indexOf(names[i])) }
        home.addView(tabs!!.view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dp(6) }); home.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        pages.push(SheetPages.Page(home, NAME, { note() }) { preview.focus(-1); fill(false) })
        fill(false); preview.show(spec, data, true); refresh()
    }
    private val NAME get() = if (first == null) "Grafik baru" else "Ubah grafik"
    private val ground get() = if (C.dark) 0xFF121214.toInt() else C.BG

    /** Pratinjau setinggi mungkin; saat papan ketik terbuka ia mengecil supaya isiannya tetap terlihat. */
    private fun fit(d: Dialog) {
        val root = d.window?.decorView ?: return
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val r = Rect(); root.getWindowVisibleDisplayFrame(r); if (body.height == 0 || body.width == 0) return@addOnGlobalLayoutListener
            val pane = pages.pane; val (top, low) = split(r.height() - (body.height - pane.height - holder.height) - act.dp(8), body.width)
            if (holder.layoutParams.height != top || pane.layoutParams.height != low) { holder.layoutParams.height = top; pane.layoutParams.height = low; holder.requestLayout(); pane.requestLayout() }
        }
    }

    /** Bagi tinggi [free] untuk pratinjau dan halaman setelannya pada lembar selebar [wide]. */
    private fun split(free: Int, wide: Int): Pair<Int, Int> {
        val pad = act.dp(20); val full = min(((wide - act.dp(32) - pad) * host.size[1] / host.size[0]).toInt() + pad, (act.resources.displayMetrics.heightPixels * 0.34f).toInt())
        val top = if (free >= full + act.dp(190)) full else max(act.dp(88), min(full, (free * 0.42f).toInt())); return top to max(act.dp(120), min(act.dp(310), free - top))
    }

    private fun blank(): View = act.vbox(0).apply {
        gravity = Gravity.CENTER_HORIZONTAL; setPadding(act.dp(20), 0, act.dp(20), 0)
        add(act.icon(R.drawable.ic_chart, C.MUTED, 30), w = act.dp(30), h = act.dp(30)); add(act.tv("Belum ada angka di sekitar sel ini", 15f, C.TEXT, true).apply { gravity = Gravity.CENTER }, top = 8)
        add(act.btn("Pilih di lembar", true, C.TEAL, R.drawable.ic_grid) { choose() }, w = -2, top = 12)
    }

    private fun done() {
        val b = now ?: return
        if (b != first) { val r = RectF(); preview.place(r); host.commit(b, preview.drawn, r) }
        pages.hideKeys(); out()
    }

    // ================= UBAHAN =================

    /** [calm] = tanpa peralihan (ketikan yang sedang berjalan); [grow] = jenisnya berganti. */
    private fun edit(grow: Boolean = false, calm: Boolean = false, f: (ChartDoc) -> Unit) { val b = now ?: return; val n = try { b.edit(f) } catch (_: Exception) { return }; if (n != b) put(n, grow, calm) }
    private fun put(b: ChartBody, grow: Boolean, calm: Boolean = false) {
        if (gone) return
        val had = now; read(b); stamp++; preview.show(spec, data, grow, calm); if (had == null) rebuild(); refresh()
    }
    private fun refresh() {
        val on = spec != null; empty.visibility = if (on) View.GONE else View.VISIBLE; preview.visibility = if (on) View.VISIBLE else View.INVISIBLE; preview.contentDescription = describe()
        if (apply.isEnabled != on) { apply.isEnabled = on; apply.animate().alpha(if (on) 1f else 0.4f).setDuration(Motion.FAST).start() }
        if (pages.depth <= 1) pages.say(note())
        tabs?.show(AXES, doc?.let { d -> d.parts().any { !it.round } } != false)
    }
    private fun note(): String { val s = spec ?: return "Pilih datanya dulu"; val n = data?.names?.size ?: 0; return s.kindName + (range?.let { g -> " · " + where(g) } ?: "") + if (n > 1) " · $n seri" else "" }
    private fun where(g: ChartRange) = (if (g.sheet.equals(host.home.name, true)) "" else FormulaRefs.prefix(g.sheet)) + g.area.ref()
    private fun describe(): String { val s = spec ?: return "Pratinjau kosong"; return "Pratinjau. ${s.kindName}" + (data?.title?.let { ": $it" } ?: "") + (data?.let { d -> ", ${d.names.size} seri, ${d.points} titik" } ?: "") }

    /** Halaman setelan dibuka ulang karena datanya baru ada. */
    private fun rebuild() { if (away || dialog?.isShowing != true) return; away = true; val d = dialog; open(); d?.dismiss() }

    private fun kind() = doc?.kind
    /** Grafik [b] bila jenisnya menjadi [k]. */
    private fun turned(b: ChartBody, k: ChartKind, keep: ChartDoc.Spare): ChartBody = b.edit { d ->
        val g = range; val was = d.kind; val swap = was == null || was.xy != k.xy || (was == ChartKind.BUBBLE) != (k == ChartKind.BUBBLE) || was.round != k.round
        units(d) { if (g != null && swap) d.shape(k, keep, used(g, k).lines(k, numeric), pool) else d.shape(k, keep) }
        if (k.round && was?.round != true && d.labels() == 0 && (g?.points ?: 9) in 2..8) d.labels(-1, ChartDoc.PERCENT, null)
        if (g != null && was != null && was.family != k.family) { val s = sheet(g); if (!k.round && !k.xy && !k.radar) d.timed = ChartMaker.spaced(s, host.engine, g, k) }
    }
    /** Ubah [d] lewat [f]; satuan sumbunya yang masih bawaan ikut disesuaikan. */
    private fun units(d: ChartDoc, f: () -> Unit) { val g = range; val had = g?.let { ChartMaker.stock(d, sheet(it), host.engine, it) }; f(); if (g != null) ChartMaker.refit(d, sheet(g), host.engine, g, had!!) }
    private fun choose(k: ChartKind) { val b = now ?: return; free = false; doc?.let { pool.putAll(it.styles()) }; put(turned(b, k, spare), true) }

    /** Data grafiknya menjadi [g]; gaya tiap serinya tetap. */
    private fun move(g: ChartRange, calm: Boolean = false) {
        val b = now; val was = range; val ws = was?.let { sheet(it) }; if (g.use.isEmpty()) return
        if (b == null) { range = g; start(g); val x = now ?: return; now = null; put(x, true); return }
        doc?.let { pool.putAll(it.styles()) }; range = g; learn(g); val k = kind() ?: ChartKind.COLUMN
        var n = b.edit { d ->
            val had = if (ws == null || was == null) null else ChartMaker.stock(d, ws, host.engine, was)
            d.data(used(g, k).lines(k, numeric), k, pool, spare); ChartMaker.adapt(d, k, sheet(g), host.engine, g, ws, was); if (had != null) ChartMaker.refit(d, sheet(g), host.engine, g, had)
            val n = d.series.size; if (n > 1 && d.autoTitle) d.title = null; if (n == 1 && d.title == null && (was?.use?.size ?: 1) > 1) d.title = ""
            if (!k.round) if (n > 1 && (was?.use?.size ?: 2) == 1 && d.legend == null) d.legend = "b" else if (n == 1 && (was?.use?.size ?: 1) > 1 && d.legend == "b") d.legend = null }
        // jenis yang belum dipilih sendiri mengikuti saran untuk datanya yang baru
        val t = best.firstOrNull(); val turn = free && t != null && t != k && (k !in best || was?.area != g.area || was.sheet != g.sheet); if (turn) n = turned(n, t!!, spare)
        put(n, turn, calm)
    }

    // ================= HALAMAN UTAMA =================

    private fun turn(i: Int) { if (i == tab) return; val right = i > tab; tab = i; fill(true, right) }
    /** Isi halaman setelan yang terpilih; yang baru masuk dari arah tujuannya. */
    private fun fill(animate: Boolean, right: Boolean = true) {
        val roll = PaneScroll(act); val v = act.vbox().apply { setPadding(0, act.dp(2), 0, act.dp(18)) }; roll.addView(v)
        when (tab) { KIND -> kinds(v); DATA -> source(v); TITLE -> titles(v); STYLE -> style(v); else -> axes(v) }
        val old = (0 until stage.childCount).map { stage.getChildAt(it) }; stage.addView(roll, FrameLayout.LayoutParams(-1, -1))
        if (!animate || !Motion.on() || stage.width == 0) { old.forEach { stage.removeView(it) }; return }
        val w = act.dp(56).toFloat() * if (right) 1 else -1
        roll.alpha = 0f; roll.translationX = w; roll.animate().alpha(1f).translationX(0f).setDuration(Motion.MED).setInterpolator(Motion.ENTER).start()
        for (o in old) { o.animate().cancel(); o.animate().alpha(0f).translationX(-w * 0.6f).setDuration(Motion.FAST).setInterpolator(Motion.EXIT).withEndAction { stage.removeView(o) }.start() }
    }
    private fun jump(i: Int) { while (pages.depth > 1) pages.pop(); if (tab != i) { tabs?.set(TABS.indexOf(TABS[i])); turn(i) } }

    /** Bagian pratinjau yang diketuk membuka setelannya. */
    private fun tapped(zone: Int, point: Int) {
        if (now == null) return
        haptic(preview)
        when {
            zone >= 0 -> doc?.series?.size?.let { n -> if (zone < n) { while (pages.depth > 1) pages.pop(); one(zone, point) } }
            zone == Scene.TITLE || zone == Scene.LEGEND -> jump(TITLE)
            zone == Scene.VALUES || zone == Scene.CATS -> jump(AXES)
        }
    }

    private fun LinearLayout.side(v: View, top: Int = 0) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dp(16), act.dp(top), act.dp(16), 0) })
    private fun LinearLayout.wide(v: View, top: Int = 0) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = act.dp(top) })
    private fun LinearLayout.label(t: String, top: Int = if (childCount == 0) 2 else 18) = side(act.tv(t, 13f, C.MUTED, true).apply { markHeading() }, top)
    private fun chips(l: List<String>, on: Int, flow: Boolean = false, pick: (Int) -> Unit) = ChipRow(act, l, on, flow, { pages.hideKeys() }, pick = pick)
    private fun hint(t: String) = act.tv(t, 12.5f, C.MUTED)
    private var quiet = false
    private fun box(hint: String, start: String, type: Int, say: String, then: (String) -> Unit): EditText = act.field(hint).apply {
        setSingleLine(); setText(start); textSize = 15.5f; inputType = type; imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI; contentDescription = say
        onText { if (!quiet) then(it) }; setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { pages.hideKeys(); true } else false }
    }
    private fun EditText.fillWith(t: String) { quiet = true; setText(t); setSelection(text.length); quiet = false }

    // ---------- jenis ----------

    private fun kinds(v: LinearLayout) {
        val groups = ArrayList<Pair<String, List<ChartKind>>>(); if (best.isNotEmpty()) groups.add("Disarankan" to best)
        for ((n, l) in ChartKind.entries.groupBy { it.family }) groups.add(n to l)
        val is0 = kind(); var on = if (best.isNotEmpty() && (is0 == null || is0 in best)) 0 else groups.indexOfFirst { it.first == is0?.family }.coerceAtLeast(0)
        val box = act.vbox()
        fun fillKinds(animate: Boolean) { val go = { box.removeAllViews(); tiles(box, groups[on].second) }; if (animate) box.swapContent(dyDp = 5, rebuild = go) else go() }
        v.wide(chips(groups.map { it.first }, on) { i -> on = i; fillKinds(true) }.view); v.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = act.dp(10) }); fillKinds(false)
        if (is0 == null && doc?.plain == false) v.side(hint("Jenisnya sekarang ${spec?.kindName?.lowercase()}. Memilih jenis lain mengganti susunannya."), 12)
    }
    private fun wideDp() = (min(body.width.takeIf { it > 0 } ?: act.resources.displayMetrics.widthPixels, act.resources.displayMetrics.widthPixels) / act.resources.displayMetrics.density).toInt()

    private fun tiles(box: LinearLayout, l: List<ChartKind>) {
        val per = if (wideDp() > 560) 5 else 3; val tw = (wideDp() - 32 - 8 * (per - 1)) / per; val all = ArrayList<Pair<ChartKind, PickTile>>(); val b = now ?: return; val mine = stamp
        for (row in l.chunked(per)) {
            val line = act.hbox(Gravity.TOP).apply { setPadding(act.dp(16), 0, act.dp(16), 0) }; box.addView(line, LinearLayout.LayoutParams(-1, -2).apply { if (box.childCount > 0) topMargin = act.dp(10) })
            for ((i, k) in row.withIndex()) {
                val t = ChartThumb(act, ink); val tile = PickTile(act, t, tw, (tw * 0.62f).toInt(), k.label) { choose(k); for ((q, x) in all) x.on = q == k }; tile.on = kind() == k; all.add(k to tile); t.layoutParams.width = -1
                line.addView(act.vbox().apply { addView(tile, LinearLayout.LayoutParams(-1, -2)); add(caption(k.label, tile), top = 1) }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = act.dp(8) })
                if (i == row.size - 1) repeat(per - row.size) { line.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = act.dp(8) }) }
                thumb(t, mine, k.xy, few = if (k.family == "Garis" || k.family == "Area") 12 else 7) { turned(b, k, ChartDoc.Spare()).edit { it.bare() } }
            }
        }
    }
    /** Nama di bawah ubin [t]; ikut bisa diketuk. */
    private fun caption(w: String, t: View) = act.tv(w, 12.5f, C.TEXT).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(0, act.dp(4), 0, act.dp(2)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setOnClickListener { t.performClick() } }

    /** Gambar kecil disusun di latar satu per satu, lalu muncul. */
    private fun thumb(t: ChartThumb, mine: Int, xy: Boolean, w: Double = 150.0, h: Double = 93.0, few: Int = 7, make: () -> ChartBody) {
        val th = host.art.colors
        try { job.execute {
            if (gone) return@execute
            val s = try { make().spec(th) } catch (_: Exception) { null } ?: return@execute
            ui.post { if (!gone && mine <= stamp) try { val d = host.art.data(s).let { if (it.points > few && !xy) it.thin(few) else if (it.points > 40) it.thin(40) else it }; t.show(ChartScene.build(s, d, w, h, ink)) } catch (_: Exception) {} }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    // ---------- data ----------

    private fun source(v: LinearLayout) {
        val g = range; val warn = act.tv("", 13f, C.ERROR).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun say(w: String?) { if (w != null) warn.text = w; warn.showIf(w != null) }
        // rentang yang baru saja dipilih di lembar ternyata tidak berisi angka
        missed?.let { w -> warn.text = "$w belum berisi angka, jadi grafiknya tetap memakai data sebelumnya.".let { if (now == null) "$w belum berisi angka." else it }; warn.visibility = View.VISIBLE }; missed = null
        v.label("Rentang data")
        val e = box("mis. A1:D13", g?.let { where(it) }.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, "Rentang data") { t ->
            val q = typed(t); if (q == null) say(if (t.isBlank()) null else "Tulis seperti A1:D13, atau 'Nama Sheet'!A1:D13") else { val n = ChartMaker.read(q.first, host.engine, q.second, null); if (n == null) say("Belum ada angka di rentang itu.") else { say(null); move(n, true); lanes?.invoke() } }
        }
        val pick = act.iconBtn(R.drawable.ic_grid, "Pilih di lembar", C.ON_TEAL, 22) { choose() }.apply { background = act.rippleBg(16, C.TEAL) }
        v.side(act.hbox().apply { add(e, w = 0, weight = 1f); addView(pick, LinearLayout.LayoutParams(act.dp(52), act.dp(52)).apply { marginStart = act.dp(8) }) }, 8); v.side(warn, 6)
        v.side(hint("Ketuk tombol kisi untuk memilih langsung di lembarnya."), 6)
        if (g == null && now != null) v.side(hint("Data grafik ini berasal dari beberapa tempat, jadi tiap serinya diatur sendiri-sendiri."), 8)
        val rest = act.vbox(); v.addView(rest, LinearLayout.LayoutParams(-1, -2))
        lanes = { rest.removeAllViews(); lanes(rest) }; lanes(rest)
    }
    private var lanes: (() -> Unit)? = null
    private var missed: String? = null
    private fun typed(t: String): Pair<SheetData, CellRange>? {
        val (s, g) = if (t.contains('!')) ChartRange.at(t)?.let { (n, g) -> (host.sheetOf(n) ?: return null) to g } ?: return null else (range?.let { sheet(it) } ?: host.home) to (RuleMaker.reach(t)?.singleOrNull() ?: return null)
        return s to CellRange(g.top, g.left, min(g.bottom, s.rows.size - 1), min(g.right, s.cols - 1)).also { if (it.bottom < it.top || it.right < it.left) return null }
    }
    private fun choose() {
        pages.hideKeys(); away = true; tab = DATA; val d = dialog
        host.pick(range, { s, g -> val n = ChartMaker.read(s, host.engine, g, null); missed = if (n == null) (if (s === host.home) "" else FormulaRefs.prefix(s.name)) + g.ref() else null; if (n == null) Unit else if (now == null) start(n) else { val b = now; quietly { move(n) }; if (now == null) now = b }; open() }, { open() })
        d?.dismiss()
    }
    /** Data diganti selagi layarnya tertutup: pratinjaunya digambar saat dibuka lagi. */
    private fun quietly(f: () -> Unit) { val g = gone; f(); gone = g }

    private fun lanes(v: LinearLayout) {
        val g = range
        if (g != null) {
            val s = sheet(g)
            v.label("Seri diambil dari", 18)
            v.side(act.sheetSegments(listOf("Kolom", "Baris"), if (g.across) 1 else 0) { i -> ChartMaker.read(s, host.engine, g.area, i == 1)?.let { move(it); redo() } }, 8)
            v.side(act.switchRow(if (g.across) "Kolom pertama berisi nama seri" else "Baris pertama berisi nama seri", "Dipakai di legenda dan label", g.heads, C.TEAL) { x -> range?.let { move(it.copy(heads = x)) }; redo() }, 10)
            val lane = g.cats?.first ?: g.slots.firstOrNull()
            if (lane != null && (g.cats != null || g.slots.size > 1)) v.side(act.switchRow(if (g.across) "Baris pertama berisi label" else "Kolom pertama berisi label", "Tertulis di sepanjang sumbunya", g.cats != null, C.TEAL) { x -> range?.let { q -> move(if (x) { val c = q.slots.first(); q.copy(cats = c..c, use = q.use.filter { it != c }.ifEmpty { q.slots.filter { it != c } }) } else q.copy(cats = null)) }; redo() }, 8)
            v.label(if (kind()?.round == true) "Seri yang digambar" else "Seri")
            for (k in g.slots) v.side(lane(g, k), 8)
        } else if (now != null) { v.label("Seri", 18); data?.names?.forEachIndexed { i, n -> v.side(serRow(n, "", toneOf(i), true, null) { one(i) }, 8) } }
    }
    private fun redo() { val x = lanes ?: return; ui.post { if (!gone && !away) x() } }
    private fun toneOf(i: Int): Int { val s = spec?.series?.getOrNull(i) ?: return C.MUTED; return s.line?.takeUnless { it.none || spec!!.groups.any { g -> g.type == ChartSpec.BAR && s in g.series } }?.argb ?: s.fill?.takeUnless { it.none }?.argb ?: s.mark?.fill?.argb ?: ((0xFF shl 24) or ChartSpec.auto(s.index, host.art.colors)) }

    private fun lane(g: ChartRange, k: Int): View {
        val s = sheet(g); val round = kind()?.round == true; val at = doc?.lines()?.indexOfFirst { it.v == g.ref(g.cells(k)) || it.size == g.ref(g.cells(k)) } ?: -1; val on = if (round) k == solo else k in g.use
        val name = g.head(k)?.let { host.engine.text(s, it.top, it.left) }?.replace('\n', ' ')?.ifBlank { null } ?: if (g.across) "Baris ${k + 1}" else "Kolom ${CellRange.colName(k)}"
        return serRow(name, g.cells(k).ref(), if (at >= 0) toneOf(at) else 0, on, { x ->
            val q = range ?: return@serRow
            if (round) { solo = k; if (k !in q.use) range = q.copy(use = (q.use + k).sorted()); move(range!!) } else { val l = if (x) (q.use + k).sorted() else q.use - k; if (l.isEmpty()) act.toast("Grafik butuh paling sedikit satu seri") else move(q.copy(use = l)) }
            redo()
        }) { if (at >= 0) one(at) }
    }
    /** Sebaris seri: warnanya, namanya, dan centangnya; diketuk = setelan serinya. */
    private fun serRow(name: String, sub: String, tone: Int, on: Boolean, check: ((Boolean) -> Unit)?, open: () -> Unit): View = act.hbox().apply {
        background = act.shape(C.SURFACE, 16); minimumHeight = act.dp(56)
        val main = act.hbox().apply { background = act.rippleBg(16, 0); setPadding(act.dp(12), act.dp(7), act.dp(8), act.dp(7)); isClickable = on; isFocusable = true; contentDescription = "$name${if (on) ". Atur" else ", tidak dipakai"}"; if (on) setOnClickListener { haptic(this); open() } }
        main.addView(ColorWell(act, if (on) tone else 0), LinearLayout.LayoutParams(act.dp(24), act.dp(24)))
        main.add(act.vbox().apply { add(act.tv(name, 15f, if (on) C.TEXT else C.MUTED, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }); if (sub.isNotEmpty()) add(act.tv(sub, 12.5f, C.MUTED).apply { maxLines = 1 }, top = 1) }, w = 0, weight = 1f, side = 12)
        if (on) main.addView(act.icon(R.drawable.ic_chev, C.MUTED, 18), LinearLayout.LayoutParams(act.dp(18), act.dp(18)))
        addView(main, LinearLayout.LayoutParams(0, -1, 1f))
        if (check != null) addView(FrameLayout(act).apply {
            isClickable = true; isFocusable = true; contentDescription = "$name, ${if (on) "dipakai" else "tidak dipakai"}"; background = act.rippleBg(100, 0)
            addView(ImageView(act).apply { background = act.shape(if (on) C.TEAL else C.SURFACE3, 100); if (on) { setImageResource(R.drawable.ic_check); setColorFilter(C.ON_TEAL) }; setPadding(act.dp(4), act.dp(4), act.dp(4), act.dp(4)) }, FrameLayout.LayoutParams(act.dp(24), act.dp(24), Gravity.CENTER))
            setOnClickListener { haptic(this); check(!on) }; springPress(0.88f)
        }, LinearLayout.LayoutParams(act.dp(52), act.dp(52)))
    }

    // ---------- judul, legenda, label ----------

    private fun titles(v: LinearLayout) {
        val d = doc ?: return; val g = range; val round = d.parts().any { it.round }
        v.label("Judul grafik")
        val auto = if (d.series.size == 1) data?.names?.firstOrNull() else null; val linked = d.titleRef != null
        val e = box(if (linked) data?.title.orEmpty() else if (d.autoTitle && auto != null) auto else "Tanpa judul", d.title?.takeIf { it.isNotEmpty() }.orEmpty(), TEXT, "Judul grafik") { t -> edit(calm = true) { it.title = t.ifEmpty { null } } }
        fun pickTitle(t: String?) { edit { it.title = t }; e.fillWith(t.orEmpty()); e.hint = if (t == "") auto.orEmpty() else "Tanpa judul"; e.boing(0.97f) }
        v.side(e, 8)
        val l = ArrayList<Pair<String, () -> Unit>>()
        if (auto != null) l.add("Nama seri" to { pickTitle("") })
        if (g != null) { val s = sheet(g); ChartMaker.caption(s, host.engine, g.area)?.let { (r, c) -> val t = host.engine.text(s, r, c); l.add(t to { edit { it.titleFrom(g.ref(CellRange(r, c, r, c))) }; e.fillWith(""); e.hint = t; e.boing(0.97f) }) }; l.add(s.name to { pickTitle(s.name) }) }
        l.add("Tanpa judul" to { pickTitle(null) }); v.wide(act.hintRow(l), 10)

        v.label("Legenda"); val at = listOf(null, "b", "r", "t", "l")
        v.wide(chips(listOf("Tanpa", "Bawah", "Kanan", "Atas", "Kiri"), at.indexOf(d.legend?.let { if (it == "tr") "r" else it })) { i -> edit { it.legend = at[i] } }.view, 8)

        v.label("Label data"); val kinds = if (round) listOf("Tanpa" to 0, "Persen" to ChartDoc.PERCENT, "Nilai" to ChartDoc.VALUE, "Label" to ChartDoc.CAT, "Label dan persen" to (ChartDoc.CAT or ChartDoc.PERCENT)) else listOf("Tanpa" to 0, "Nilai" to ChartDoc.VALUE, "Nama seri" to ChartDoc.NAME)
        val spots = d.parts().map { ChartDoc.places(it) }.reduce { a, b -> a.filter { it in b } }; val spotBox = act.vbox()
        v.wide(chips(kinds.map { it.first }, kinds.indexOfFirst { it.second == d.labels() }) { i -> edit { it.labels(-1, kinds[i].second, it.labelAt()) }; spotBox.showIf(i > 0 && spots.size > 1) }.view, 8)
        spotBox.wide(chips(spots.map { SPOTS[it] ?: it }, spots.indexOf(d.labelAt())) { i -> edit { it.labels(-1, it.labels(), spots[i]) } }.view, 8); spotBox.visibility = if (d.labels() != 0 && spots.size > 1) View.VISIBLE else View.GONE; v.addView(spotBox, LinearLayout.LayoutParams(-1, -2))

        if (d.hasAxis(ChartDoc.VALUES)) {
            v.label("Judul sumbu")
            for ((w, n) in listOf(ChartDoc.CATS to "Sumbu label", ChartDoc.VALUES to "Sumbu nilai", ChartDoc.SECOND to "Sumbu nilai kedua")) if (d.hasAxis(w)) v.side(box(n, d.axisTitle(w).orEmpty(), TEXT, "Judul ${n.lowercase()}") { t -> edit(calm = true) { it.axisTitle(w, t.ifEmpty { null }) } }, 8)
        }
    }

    // ---------- gaya ----------

    private fun style(v: LinearLayout) {
        val d = doc ?: return; val b = now ?: return; val mine = stamp; val parts = d.parts(); val th = host.art.colors
        v.label("Rupa")
        val points = data?.points ?: 0; val looks = ArrayList<PickTile>()
        v.wide(act.rolling(ChartLook.entries.map { k -> val t = ChartThumb(act, ink, 0, 14); thumb(t, mine, parts.any { it.xy }, 400.0, 240.0) { b.edit { it.look(k, points) } }
            act.vbox().apply { addView(PickTile(act, t, 116, 70, "Rupa ${k.label}") { x -> edit { it.look(k, points) }; looks.forEach { q -> q.on = q === x } }.also { looks.add(it) }); add(caption(k.label, looks.last()), top = 1) } }), 8)
        v.label("Warna"); val n = max(1, if (parts.any { it.round } || d.varied) data?.points ?: 1 else parts.size); val tiles = ArrayList<PickTile>()
        v.wide(act.rolling(ChartMaker.palettes.map { p -> PickTile(act, ToneStrip(act, p.tones.take(5).map { rgb(it, th) }), 78, 52, "Warna ${p.name}") { t -> edit { it.palette(p.tones, n) }; tiles.forEach { x -> x.on = x === t } }.also { tiles.add(it) } }), 8)
        if (parts.size == 1 && (parts[0].el == "barChart" || parts[0].el == "bubbleChart")) v.side(act.switchRow("Warna berbeda tiap batang", "Setiap label mendapat warnanya sendiri", d.varied, C.TEAL) { x -> edit { q -> q.varied = x; if (x) q.palette(ChartMaker.palettes[0].tones, data?.points ?: 1) } }, 12)
        d.gap?.let { gap -> v.label("Jarak batang"); val l = listOf(30, 80, 150, 250); v.wide(chips(listOf("Rapat", "Sedang", "Renggang", "Tipis"), l.indices.minBy { i -> kotlin.math.abs(l[i] - gap) }) { i -> edit { it.gap = l[i] } }.view, 8) }
        d.hole?.let { hole -> v.label("Lubang di tengah"); val l = listOf(35, 58, 75); v.wide(chips(listOf("Kecil", "Sedang", "Besar"), l.indices.minBy { i -> kotlin.math.abs(l[i] - hole) }) { i -> edit { it.hole = l[i] } }.view, 8) }
        if (parts.any { it.el == "lineChart" || it.el == "scatterChart" && it.mode != "dots" }) v.side(act.switchRow("Garis melengkung", "Titik-titiknya dihubungkan dengan lengkung halus", d.smooth, C.TEAL) { x -> edit { it.smooth = x } }, 12)
        v.label("Latar"); val backs = listOf<String?>("bg1", null, "bg1/95000/0", "#FFF8E8", "#EEF4FF", "#26282C"); val names = listOf("Putih", "Tembus pandang", "Abu muda", "Krem", "Biru muda", "Gelap")
        v.wide(chips(names, backs.indexOf(d.back)) { i -> edit { it.back = backs[i] } }.view, 8)
        v.side(act.switchRow("Bingkai tipis", "Garis di sekeliling grafik", d.frame, C.TEAL) { x -> edit { it.frame = x } }, 12)
    }
    private fun rgb(t: String, th: IntArray): Int = (Dml.color(XmlEl.parse("<x>${ChartDoc.clr(t)}</x>"), th) ?: 0xFF888888.toInt())

    // ---------- sumbu ----------

    private fun axes(v: LinearLayout) {
        val d = doc ?: return
        if (!d.hasAxis(ChartDoc.VALUES)) { v.side(hint("Grafik lingkaran dan donat tidak memakai sumbu."), 10); return }
        fun bounds(w: Int, name: String) {
            v.label(name); val pct = d.parts().any { it.group == "percentStacked" }
            fun num(part: String, say: String) = box("Otomatis", d.bound(w, part)?.let { RuleMaker.typed(SheetNumber.file(if (pct) it * 100 else it), false, 0) }.orEmpty(), InputType.TYPE_CLASS_PHONE, "$say $name") { t -> val x = if (t.isBlank()) null else SheetNumber.parse(t, host.currency); if (t.isBlank() || x != null) edit(calm = true) { it.bound(w, part, x?.let { q -> if (pct && q > 1) q / 100 else q }) } }
            fun cell(say: String, e: View) = act.vbox().apply { add(act.tv(say, 12.5f, C.MUTED)); add(e, top = 4) }
            v.side(act.hbox().apply { for ((i, x) in listOf("Terendah" to "min", "Tertinggi" to "max", "Langkah" to "majorUnit").withIndex()) add(cell(x.first, num(x.second, x.first)), w = 0, weight = 1f, side = if (i > 0) 8 else 0) }, 8)
            if (!pct) { v.side(act.tv("Ditulis dalam", 12.5f, C.MUTED), 12); val l = listOf(null, "thousands", "millions", "billions"); v.wide(chips(listOf("Angka utuh", "Ribuan", "Jutaan", "Miliaran"), l.indexOf(d.unit(w))) { i -> edit { it.unit(w, l[i]) } }.view, 6) }
        }
        bounds(ChartDoc.VALUES, "Sumbu nilai")
        v.side(act.switchRow("Garis bantu", "Garis tipis di setiap langkah", d.grid(ChartDoc.VALUES), C.TEAL) { x -> edit { it.grid(ChartDoc.VALUES, x) } }, 12)
        v.side(act.switchRow("Tampilkan angkanya", "Matikan bila nilainya sudah tertulis di label data", d.axisOn(ChartDoc.VALUES), C.TEAL) { x -> edit { it.axisOn(ChartDoc.VALUES, x) } }, 8)
        v.side(act.switchRow("Skala logaritma", "Untuk nilai yang rentangnya sangat lebar", d.log(ChartDoc.VALUES), C.TEAL) { x -> edit { it.log(ChartDoc.VALUES, x) } }, 8)
        if (d.hasAxis(ChartDoc.SECOND)) bounds(ChartDoc.SECOND, "Sumbu nilai kedua")
        val xy = d.parts().any { it.xy }; if (xy) { bounds(ChartDoc.CATS, "Sumbu mendatar"); return }
        v.label("Sumbu label")
        v.side(act.switchRow("Tampilkan labelnya", "Nama di sepanjang sumbu", d.axisOn(ChartDoc.CATS), C.TEAL) { x -> edit { it.axisOn(ChartDoc.CATS, x) } }, 8)
        if (d.parts().none { it.radar }) {
            val flat = d.parts().any { it.flat }
            v.side(act.switchRow(if (flat) "Urut dari atas" else "Balik urutannya", if (flat) "Baris pertama datanya berada paling atas" else "Label terakhir berada paling kiri", d.reverse, C.TEAL) { x -> edit { it.reverse = x } }, 8)
            v.side(act.switchRow("Garis bantu tegak lurus", "Garis tipis di antara labelnya", d.grid(ChartDoc.CATS), C.TEAL) { x -> edit { it.grid(ChartDoc.CATS, x) } }, 8)
            if (range?.let { ChartMaker.dated(sheet(it), host.engine, it) } == true) v.side(act.switchRow("Jarak menurut tanggal", "Hari yang tidak ada datanya tetap diberi tempat", d.timed, C.TEAL) { x -> edit { it.timed = x } }, 8)
        }
    }

    // ================= SATU SERI =================

    /** Setelan seri ke-[i]; pada grafik lingkaran, potongan [at] yang diatur. */
    private fun one(i: Int, at: Int = -1) {
        val d = doc ?: return; val s = d.series.getOrNull(i) ?: return; val parts = d.parts(); val p = parts[i]; val slices = p.round || d.varied; var point = if (slices) max(0, at) else -1; val th = host.art.colors
        val roll = PaneScroll(act).apply { setBackgroundColor(ground); isClickable = true }; val v = act.vbox().apply { setPadding(0, act.dp(2), 0, act.dp(18)) }; roll.addView(v); preview.focus(i, point)
        val name = data?.names?.getOrNull(i).orEmpty(); val ref = s.child("tx")?.child("strRef")?.child("f")?.text ?: range?.let { g -> d.lines()?.getOrNull(i)?.v?.let { x -> g.slots.firstOrNull { g.ref(g.cells(it)) == x } }?.let { g.head(it) }?.let { g.ref(it) } }
        if (!p.round) { v.label("Nama"); v.side(box(name.ifEmpty { "Nama seri" }, d.name(i).orEmpty(), TEXT, "Nama seri") { t -> edit(calm = true) { it.name(i, t.ifBlank { null }, ref) }; pages.rename(data?.names?.getOrNull(i).orEmpty()) }, 8) }
        lateinit var dots: List<PickTile>; var pull: View? = null
        fun mark() { val t = doc?.let { if (slices) it.toneAt(i, point) else it.toneOf(i) }; dots.forEachIndexed { k, x -> x.on = ChartMaker.tones[k] == t } }
        if (slices) {
            v.label(if (p.round) "Potongan" else if (p.el == "bubbleChart") "Gelembung" else "Batang"); val cats = data?.cats.orEmpty().take(ChartDoc.MOST)
            v.wide(chips(cats.mapIndexed { k, c -> c.replace('\n', ' ').take(18).ifBlank { "${k + 1}" } }, point) { k -> point = k; preview.focus(i, k); mark(); (pull as? ViewGroup)?.let { q -> (q.getChildAt(1) as android.widget.CompoundButton).isChecked = (doc?.pulled(i, k) ?: 0) > 0 } }.view, 8)
        }
        v.label("Warna")
        fun tint(t: String) { edit { it.paint(i, t, point) }; mark() }
        dots = ChartMaker.tones.map { t -> PickTile(act, ColorWell(act, rgb(t, th)).apply { setPadding(0, 0, 0, 0) }, 44, 44, "Warna ${SheetFilters.colorName(rgb(t, th))}") { tint(t) }.also { x -> x.setPadding(act.dp(8), act.dp(8), act.dp(8), act.dp(8)) } }
        mark()
        val more = PickTile(act, ImageView(act).apply { setImageResource(R.drawable.ic_palette); setColorFilter(C.TEXT); scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(act.dp(12), act.dp(12), act.dp(12), act.dp(12)) }, 60, 60, "Warna lain") { ColorPicker.show(act, "Warna", toneOf(i), null) { c -> if (c != 0) tint("#%06X".format(c and 0xFFFFFF)) } }
        v.wide(act.rolling(dots.map { it.apply { layoutParams = LinearLayout.LayoutParams(-2, -2) } } + more), 8)
        if (p.round) { pull = act.switchRow("Tarik keluar", "Potongan ini sedikit terpisah dari yang lain", d.pulled(i, point) > 0, C.TEAL) { x -> edit { it.pull(i, point, if (x) 12 else 0) } }; v.side(pull, 14) }

        val cat = !p.round && !p.xy && !p.radar && !p.flat && parts.none { it.piled } && d.plain
        if (cat && parts.size > 1) {
            v.label("Digambar sebagai"); val els = listOf("barChart", "lineChart", "areaChart"); var el = p.el; var two = p.second
            v.wide(chips(listOf("Kolom", "Garis", "Area"), els.indexOf(el)) { k -> el = els[k]; edit { d -> units(d) { d.assign(i, el, two) } } }.view, 8)
            v.side(act.switchRow("Pakai sumbu kedua", "Untuk seri yang satuannya berbeda dari yang lain", two, C.TEAL) { x -> two = x; edit { d -> units(d) { d.assign(i, el, x) } } }, 12)
        }
        if (!p.round && parts.size > 1) { v.label("Label data"); val l = listOf("Tanpa" to 0, "Nilai" to ChartDoc.VALUE, "Nama seri" to ChartDoc.NAME); v.wide(chips(l.map { it.first }, l.indexOfFirst { it.second == d.labels(i) }) { k -> edit { it.labels(i, l[k].second, it.labelAt(i)) } }.view, 8) }
        if (d.trendable(i)) { v.label("Garis tren"); val l = listOf(null to "Tanpa", "linear" to "Lurus", "exp" to "Eksponensial", "log" to "Logaritma", "movingAvg" to "Rata-rata bergerak"); v.wide(chips(l.map { it.second }, l.indexOfFirst { it.first == d.trend(i) }) { k -> edit { it.trend(i, l[k].first) } }.view, 8) }
        if (parts.size > 1 && d.plain) {
            v.label("Urutan")
            fun shift(n: Int) { val to = i + n; if (to in parts.indices) { edit { it.move(i, to) }; pages.pop(); one(to) } }
            v.side(act.hbox().apply { add(act.btn("Lebih dulu", false, C.TEXT) { shift(-1) }.apply { isEnabled = i > 0; alpha = if (i > 0) 1f else 0.4f }, w = 0, weight = 1f); add(act.btn("Lebih akhir", false, C.TEXT) { shift(1) }.apply { isEnabled = i < parts.size - 1; alpha = if (isEnabled) 1f else 0.4f }, w = 0, weight = 1f, side = 8) }, 8)
            v.side(act.btn("Keluarkan dari grafik", false, C.ERROR, R.drawable.ic_trash) {
                val g = range; val lane = g?.let { q -> d.lines()?.getOrNull(i)?.v?.let { x -> q.use.firstOrNull { q.ref(q.cells(it)) == x } } }
                pages.pop(); if (g != null && lane != null && g.use.size > 1) move(g.copy(use = g.use - lane)) else edit { it.remove(i) }; fill(false)
            }, 14)
        }
        pages.push(SheetPages.Page(roll, name.ifEmpty { "Seri ${i + 1}" }, { if (slices) if (p.round) "Atur tiap potongan" else "Atur satu per satu" else (d.lines()?.getOrNull(i)?.v?.substringAfterLast('!')?.replace("$", "") ?: "Setelan seri") }))
    }

    private companion object {
        const val KIND = 0; const val DATA = 1; const val TITLE = 2; const val STYLE = 3; const val AXES = 4
        val TABS = listOf("Jenis", "Data", "Judul dan label", "Gaya", "Sumbu")
        const val TEXT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val SPOTS = mapOf("outEnd" to "Di luar", "inEnd" to "Di ujung dalam", "ctr" to "Di tengah", "inBase" to "Di pangkal", "t" to "Di atas", "b" to "Di bawah", "l" to "Di kiri", "r" to "Di kanan", "bestFit" to "Otomatis")
    }
}
