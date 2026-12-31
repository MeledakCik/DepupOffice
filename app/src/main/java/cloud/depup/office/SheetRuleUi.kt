package cloud.depup.office

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Layar format bersyarat: galeri siap pakai, pengaturan satu aturan, dan daftar semua aturan lembarnya. Setiap perubahan
 * langsung tampil di kisi di belakangnya dan di sel contoh; yang tersimpan baru saat "Terapkan" ditekan, sebagai satu
 * langkah Urungkan. Isi rentang dan hitungan sel yang terkena dikerjakan di latar.
 */
internal class SheetRuleUi(private val act: AppCompatActivity, private val host: Host) {
    interface Host : RuleStrip.Source {
        val sheet: SheetData
        /** Mesin rumus milik layar; hitungan di latar memakai yang baru ([fresh]). */
        val engine: BookEngine
        fun fresh(): BookEngine
        /** Rentang yang kemungkinan dimaksud, dan sel aktifnya. */
        val targets: List<RuleMaker.Target>
        val row: Int
        val col: Int
        val currency: String
        val names: Set<String>
        /** Tampilkan [rules] di kisi tanpa menyimpannya; null = kembali ke yang tersimpan. [wave] = mengalir dari atas. */
        fun trial(rules: List<SheetRule>?, wave: Boolean)
        fun commit(label: String, rules: List<SheetRule>)
        /** Layar dari [top] (px) ke bawah tertutup lembar ini; [at] = rentang yang sebaiknya tetap tampak di atasnya. */
        fun covered(top: Int, at: CellRange?)
        fun closed()
    }

    private val s get() = host.sheet
    private val base get() = host.engine.dateBase
    private val today get() = SheetFilters.today() - base
    private val ui = Handler(Looper.getMainLooper())
    private val job = Executors.newSingleThreadExecutor { r -> Thread(null, r, "sheet-rules", 4L * 1024 * 1024) }
    private val art = RulePaint(act)
    private var en: BookEngine? = null
    private var gone = false
    private var turn = 0
    private var ask = 0

    private var dialog: Dialog? = null
    private var out: () -> Unit = {}
    private lateinit var body: LinearLayout
    private lateinit var pane: FrameLayout
    private lateinit var title: TextView
    private lateinit var note: TextView
    private lateinit var badge: ImageView
    private lateinit var arrow: ImageView
    private val ground get() = if (C.dark) 0xFF121214.toInt() else C.BG

    // ================= BUKA & TUTUP =================

    private val known = HashMap<List<CellRange>, RuleMaker.Facts>()
    private var facts: RuleMaker.Facts? = null
    /** Isi [areas] dibaca di latar, lalu [then] dijalankan di layar; permintaan yang lebih baru membatalkannya. */
    private fun read(areas: List<CellRange>, then: (RuleMaker.Facts) -> Unit) {
        if (gone) return
        val me = ++ask; known[areas]?.let { then(it); return }
        job.execute {
            val e = en ?: host.fresh().also { en = it }
            val f = try { RuleMaker.facts(s, e, areas) { gone || me != ask } ?: return@execute } catch (_: Throwable) { RuleMaker.NOTHING }
            ui.post { if (!gone) { known[areas] = f; if (me == ask) then(f) } }
        }
    }

    fun open() {
        var shown = false
        fun start() { if (act.isFinishing) { gone = true; job.shutdownNow() } else { shown = true; show() } }
        read(host.targets[0].areas) { facts = it; if (shown) fill(true) else start() }
        ui.postDelayed({ if (!shown && !gone) start() }, 160L)
    }

    private fun show() {
        val h = min((act.resources.displayMetrics.heightPixels * 0.52f).toInt(), act.dp(470)).coerceAtLeast(act.dp(240))
        val d = act.sheet(0.16f) { b, dismiss ->
            body = b; out = dismiss
            act.sheetHeader(b, R.drawable.ic_rules, C.TEAL, C.TEAL_BG, "Format bersyarat", " ", dismiss)
            val head = b.getChildAt(b.childCount - 1) as LinearLayout; val box = head.getChildAt(0) as FrameLayout; val words = head.getChildAt(1) as LinearLayout
            title = words.getChildAt(0) as TextView; title.maxLines = 1; title.ellipsize = TextUtils.TruncateAt.END; note = tail(words); badge = box.getChildAt(0) as ImageView
            arrow = act.icon(R.drawable.ic_back, C.TEAL, 22).apply { alpha = 0f; box.addView(this, FrameLayout.LayoutParams(act.dp(22), act.dp(22), Gravity.CENTER)) }
            box.setOnClickListener { if (stack.size > 1) pop() }; box.isClickable = false; box.isFocusable = false
            pane = FrameLayout(act); b.addView(pane, LinearLayout.LayoutParams(-1, h))
        }
        dialog = d
        d.setOnDismissListener { gone = true; turn++; job.shutdownNow(); host.trial(null, false); host.closed() }
        fitPane(d, body, pane) { h }
        (d as? ComponentDialog)?.let { it.onBackPressedDispatcher.addCallback(it, back) }
        body.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> ui.removeCallbacks(cover); ui.post(cover) }
        push(gallery())
    }
    private fun tail(v: LinearLayout): TextView = (if (v.childCount > 1) v.getChildAt(1) as TextView else act.tv("", 13f, C.MUTED).also { v.add(it, top = 2) }).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

    private var covered = Int.MIN_VALUE
    private val cover = Runnable { cover() }
    /** Kisi menggeser rentangnya ke bagian yang masih tampak di atas lembar ini. */
    private fun cover(again: Boolean = false) {
        if (gone || body.height == 0) return
        val at = IntArray(2); body.getLocationOnScreen(at); val y = at[1] - body.translationY.toInt(); if (!again && kotlin.math.abs(y - covered) < act.dp(6)) return
        covered = y; host.covered(y, (draft?.areas ?: host.targets[0].areas).firstOrNull())
    }

    // ================= HALAMAN =================

    /** Satu halaman di dalam lembar; [back] dijalankan saat halaman di atasnya ditutup. */
    private class Page(val view: View, val name: String, val note: () -> String, val back: () -> Unit = {})
    private val stack = ArrayList<Page>()

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackProgressed(e: BackEventCompat) {
            val w = pane.width.toFloat(); val p = stack.last().view; val q = stack[stack.size - 2].view; q.visibility = View.VISIBLE
            p.animate().cancel(); q.animate().cancel(); p.translationX = w * 0.32f * e.progress; q.translationX = -w * UNDER * (1f - 0.4f * e.progress)
        }
        override fun handleOnBackCancelled() { slide(stack.last().view, 0f, Motion.MED); slide(stack[stack.size - 2].view, -pane.width * UNDER, Motion.MED) }
        override fun handleOnBackPressed() = pop()
    }
    private fun slide(v: View, x: Float, ms: Long, then: () -> Unit = {}) { if (!Motion.on()) { v.translationX = x; then(); return }; v.animate().translationX(x).setStartDelay(0).setDuration(ms).setInterpolator(Motion.ENTER).withEndAction(then).start() }

    private fun push(p: Page) {
        val old = stack.lastOrNull(); stack.add(p); hideKeys(); pane.addView(p.view, FrameLayout.LayoutParams(-1, -1)); header(p)
        if (old == null) return
        old.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (Motion.on()) p.view.translationX = pane.width.toFloat()
        slide(p.view, 0f, Motion.SLOW); slide(old.view, -pane.width * UNDER, Motion.SLOW) { if (stack.lastOrNull() !== old) old.view.visibility = View.INVISIBLE }
    }
    private fun pop() {
        if (stack.size < 2) { out(); return }
        val p = stack.removeAt(stack.size - 1); val q = stack.last(); hideKeys()
        q.view.animate().cancel(); q.view.visibility = View.VISIBLE; q.view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO; q.back(); header(q)
        slide(q.view, 0f, Motion.MED + 60L); slide(p.view, pane.width.toFloat(), Motion.MED + 60L) { pane.removeView(p.view) }
    }
    /** Judul berganti bersama halamannya; ikonnya berputar menjadi panah kembali. */
    private fun header(p: Page) {
        val deep = stack.size > 1; val box = badge.parent as View; back.isEnabled = deep
        title.morphText(p.name); note.morphText(p.note())
        fun turn(v: View, on: Boolean, r: Float) { if (!Motion.on() || stack.size == 1 && !on) { v.alpha = if (on) 1f else 0f; v.rotation = 0f; return }; v.animate().alpha(if (on) 1f else 0f).rotation(if (on) 0f else r).setDuration(Motion.MED).setInterpolator(Motion.STANDARD).start() }
        turn(badge, !deep, 90f); if (deep && arrow.alpha == 0f) arrow.rotation = -90f; turn(arrow, deep, -90f)
        box.isClickable = deep; box.isFocusable = deep; box.contentDescription = if (deep) "Kembali" else null; box.importantForAccessibility = if (deep) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // ================= GALERI =================

    private lateinit var home: LinearLayout
    private var shownRules: List<SheetRule>? = null

    private fun gallery(): Page {
        val roll = PaneScroll(act); home = act.vbox().apply { setPadding(0, act.dp(2), 0, act.dp(22)) }; roll.addView(home); fill(false)
        return Page(roll, "Format bersyarat", { place(host.targets[0]) }) { host.trial(null, false); draft = null; was = null; if (shownRules !== s.rules) fill(true) }
    }
    private fun place(t: RuleMaker.Target) = t.label + RuleMaker.ref(t.areas).let { if (t.label.endsWith(it) || t.label.startsWith("Sel ")) "" else " · $it" }

    private fun fill(animate: Boolean) {
        shownRules = s.rules
        val build = {
            home.removeAllViews(); val f = facts; val here = s.rules.filter { r -> r.areas.any { a -> host.targets[0].areas.any { it.intersects(a) } } }
            if (s.rules.isNotEmpty()) mine(here)
            val text = f != null && f.numbers == 0 && f.kind == RuleMaker.TEXT
            if (!text) graded()
            marks(text)
            if (text) home.side(act.tv("Bilah data, skala warna, dan ikon tersedia untuk rentang yang berisi angka.", 13f, C.MUTED), 16)
        }
        if (animate) home.swapContent(dyDp = 6, rebuild = build) else build()
    }

    /** Aturan yang sudah berlaku di rentang ini, dan jalan ke semua aturan lembarnya. */
    private fun mine(here: List<SheetRule>) {
        if (here.isNotEmpty()) {
            home.label("Berlaku di sini", 4)
            val card = act.vbox().apply { background = act.shape(C.SURFACE, 18) }; home.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dp(16), act.dp(8), act.dp(16), 0) })
            for ((i, r) in here.take(3).withIndex()) card.add(row(r, i))
            if (here.size > 3) card.add(act.tv("dan ${here.size - 3} aturan lagi", 13f, C.MUTED).apply { setPadding(act.dp(76), 0, act.dp(12), act.dp(12)) })
        }
        val line = act.hbox().apply { setPadding(act.dp(12), act.dp(6), act.dp(12), 0) }
        fun link(w: String, icon: Int, go: () -> Unit) = act.hbox().apply {
            minimumHeight = act.dp(44); setPadding(act.dp(12), 0, act.dp(14), 0); background = act.rippleBg(100); isClickable = true; isFocusable = true; contentDescription = w
            addView(act.icon(icon, C.TEAL, 18), LinearLayout.LayoutParams(act.dp(18), act.dp(18))); add(act.tv(w, 14f, C.TEAL, true), w = -2, side = 8); setOnClickListener { haptic(this); go() }; springPress(0.96f)
        }
        line.addView(link(if (here.isEmpty()) "Aturan di lembar ini (${s.rules.size})" else if (s.rules.size > here.size) "Semua aturan (${s.rules.size})" else "Atur urutan", R.drawable.ic_checklist) { manage() })
        if (here.isNotEmpty()) line.addView(link("Lepas dari sini", R.drawable.ic_format_clear) {
            var l = s.rules; for (a in host.targets[0].areas) l = SheetRules.cleared(l, a); host.commit("Hapus format bersyarat", l); fill(true)
        })
        home.add(line)
    }

    /** Sebaris aturan: gambarnya, artinya, dan rentangnya. */
    private fun row(r: SheetRule, i: Int): View = act.hbox().apply {
        background = act.rippleBg(18, 0); setPadding(act.dp(10), act.dp(9), act.dp(8), act.dp(9)); isClickable = true; isFocusable = true; minimumHeight = act.dp(58)
        val pic = RuleThumb(act, art, r, 8); addView(pic, LinearLayout.LayoutParams(act.dp(54), act.dp(38))); pic.play(220L + i * 70L)
        val t = act.vbox(); val w = SheetRules.describe(r, dated(r), base); t.add(act.tv(w, 15f, C.TEXT, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }); t.add(act.tv(RuleMaker.ref(r.areas), 12.5f, C.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, top = 1)
        add(t, w = 0, weight = 1f, side = 12); addView(act.icon(R.drawable.ic_chev, C.MUTED, 20), LinearLayout.LayoutParams(act.dp(20), act.dp(20)))
        contentDescription = "$w, di ${RuleMaker.ref(r.areas)}. Ubah"; setOnClickListener { edit(r) }; springPress(0.98f)
    }
    /** Rentang [r] berisi tanggal, jadi pembandingnya dibaca sebagai tanggal. */
    private fun dated(r: SheetRule): Boolean { val a = r.areas.firstOrNull() ?: return false; for (i in a.top..min(a.bottom, min(a.top + 20, s.rows.size - 1))) { val c = s.cell(i, a.left) ?: continue; if (c.valStr.isNotEmpty() && c.style.numFmt == CellNumFmt.DATE) return true }; return false }

    private fun graded() {
        val a = target(false).areas; var n = 0
        fun tiles(name: String, l: List<Pair<String, SheetRule>>) {
            home.label(name, if (home.childCount == 0) 4 else 18)
            home.wide(rolling(l.map { (w, r) -> val t = RuleThumb(act, art, r, 14, true); t.play(160L + n++ * 34L); PickTile(act, t, 72, 52, w) { begin(r) } }), 8)
        }
        tiles("Bilah data", RuleMaker.BARS.mapIndexed { i, c -> "Bilah data ${RuleMaker.BAR_NAMES[i]}" to RuleMaker.bar(a, c) })
        tiles("Skala warna", RuleMaker.SCALES.mapIndexed { i, l -> "Skala warna ${RuleMaker.SCALE_NAMES[i].lowercase()}" to RuleMaker.scale(a, l) })
        tiles("Set ikon", COMMON.map { "Set ikon ${RuleGlyphs.of(it)?.label}" to RuleMaker.icons(a, it) })
    }
    /** Deretan yang digulir mendatar sampai ke tepi lembar. */
    private fun rolling(l: List<View>, gap: Int = 8): HorizontalScrollView = HorizontalScrollView(act).apply {
        isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; clipToPadding = false
        addView(act.hbox().apply { setPadding(act.dp(16), 0, act.dp(16 - gap).coerceAtLeast(0), 0); clipChildren = false; for (v in l) addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = act.dp(gap) }) })
    }

    /** Syarat ya/tidak: tiap kartu mencontohkan artinya dalam tabel kecil. */
    private fun marks(text: Boolean) {
        home.label("Sorot sel", if (home.childCount == 0) 4 else 18)
        val order = if (text) listOf(1, 0, 2, 3, 4, 5, 6, 7, 8, 9, 10).map { listOf(RuleMaker.Family.SAME, RuleMaker.Family.WORDS, RuleMaker.Family.TWICE, RuleMaker.Family.STATE, RuleMaker.Family.FORMULA, RuleMaker.Family.PERIOD, RuleMaker.Family.MORE, RuleMaker.Family.LESS, RuleMaker.Family.WITHIN, RuleMaker.Family.TOP, RuleMaker.Family.AVERAGE)[it] }
            else if (facts?.kind == RuleMaker.DATE) listOf(RuleMaker.Family.PERIOD) + (RuleMaker.Family.entries - RuleMaker.Family.PERIOD) else RuleMaker.Family.entries.toList()
        val shown = if (text) order.take(6) else order; var line: LinearLayout? = null
        shown.forEachIndexed { i, k ->
            if (i % 3 == 0) line = act.hbox(Gravity.TOP).apply { setPadding(act.dp(12), 0, act.dp(12), 0) }.also { home.add(it, top = 8) }
            val pic = example(k); val card = act.vbox(8).apply {
                background = act.rippleBg(18, C.SURFACE); isClickable = true; isFocusable = true; contentDescription = "Sorot sel: ${k.label}"
                addView(pic, LinearLayout.LayoutParams(-1, act.dp(48))); add(act.tv(k.label, 13f, C.TEXT, true).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, top = 7)
                setOnClickListener { haptic(this); family(k) }; springPress(0.95f)
            }
            line!!.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = act.dp(4); marginEnd = act.dp(4) }); pic.play(260L + i * 70L)
        }
        for (i in 0 until (3 - shown.size % 3) % 3) line!!.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = act.dp(4); marginEnd = act.dp(4) })
    }
    private fun example(k: RuleMaker.Family): RuleArt {
        val n = listOf("12", "48", "63", "7", "35", "9"); val r = RuleMaker.RED; val g = RuleMaker.GREEN; val y = RuleMaker.YELLOW
        return when (k) {
            RuleMaker.Family.MORE -> RuleArt(act, n, 3, setOf(1, 2, 4), g)
            RuleMaker.Family.LESS -> RuleArt(act, n, 3, setOf(0, 3, 5), r)
            RuleMaker.Family.WITHIN -> RuleArt(act, n, 3, setOf(0, 4, 5), y)
            RuleMaker.Family.SAME -> RuleArt(act, listOf("A", "B", "A", "C", "A", "B"), 3, setOf(0, 2, 4), y)
            RuleMaker.Family.WORDS -> RuleArt(act, listOf("Kopi susu", "Teh manis", "Es kopi"), 1, setOf(0, 2), y)
            RuleMaker.Family.PERIOD -> { val t = SheetFilters.today(); RuleArt(act, (-1..4).map { FormulaEngine.dateParts(t + it)[2].toString() }, 3, setOf(1), y) }
            RuleMaker.Family.TWICE -> RuleArt(act, listOf("K3", "K7", "K1", "K5", "K3", "K9"), 3, setOf(0, 4), r)
            RuleMaker.Family.TOP -> RuleArt(act, listOf("9", "71", "58", "80", "15", "64"), 3, setOf(1, 3, 5), g)
            RuleMaker.Family.AVERAGE -> RuleArt(act, listOf("−", "+", "+", "+", "−", "−"), 3, setOf(1, 2, 3), g)
            RuleMaker.Family.STATE -> RuleArt(act, listOf("12", "", "7", "", "#N/A", "3"), 3, setOf(1, 3, 4), RuleLook(fill = r.fill, color = r.color))
            RuleMaker.Family.FORMULA -> RuleArt(act, List(9) { if (it % 3 == 0) "=" else "" }, 3, setOf(3, 4, 5), y)
        }
    }

    // ================= SATU ATURAN =================

    /** Aturan yang sedang disusun, asalnya bila menyunting, dan rentang barisnya bila mewarnai sebaris penuh. */
    private var draft: SheetRule? = null
    private var was: SheetRule? = null
    private var span: CellRange? = null
    private lateinit var strip: RuleStrip
    private lateinit var form: LinearLayout
    private lateinit var apply: TextView
    private lateinit var applyBox: View

    /** Rentang bawaan: rumus sendiri biasanya untuk seluruh tabel, selain itu kolom (atau pilihan) di sekitar selnya. */
    private fun target(formula: Boolean): RuleMaker.Target = host.targets.let { l -> if (formula && l.last().label.startsWith("Sel ")) l.firstOrNull { it.label == "Seluruh tabel" } ?: l[0] else l[0] }

    private fun family(k: RuleMaker.Family) { val a = target(k == RuleMaker.Family.FORMULA).areas; read(a) { facts = it; begin(RuleMaker.start(k, a, it, today, base)) } }
    private fun edit(r: SheetRule) = read(r.areas) { facts = it; begin(r, r) }

    private fun begin(r: SheetRule, from: SheetRule? = null) {
        if (gone || stack.size > 2) return
        draft = r; was = from; span = null; for (i in raw.indices) raw[i] = r.args.getOrNull(i)?.let { typed(it) }.orEmpty()
        val v = act.vbox().apply { setBackgroundColor(ground); isClickable = true }
        strip = RuleStrip(act, host); v.addView(strip, LinearLayout.LayoutParams(-1, act.dp(50)).apply { setMargins(act.dp(20), act.dp(2), act.dp(20), act.dp(4)) })
        val roll = PaneScroll(act); form = act.vbox().apply { setPadding(0, act.dp(8), 0, act.dp(20)) }; roll.addView(form); v.addView(roll, LinearLayout.LayoutParams(-1, 0, 1f))
        when (r.kind) {
            RuleKind.CELL -> compare(); RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS -> words(); RuleKind.PERIOD -> period(); RuleKind.TWICE, RuleKind.UNIQUE -> twice(); RuleKind.TOP -> top(); RuleKind.AVERAGE -> average()
            RuleKind.BLANK, RuleKind.FILLED, RuleKind.ERROR, RuleKind.SOUND -> state(); RuleKind.FORMULA -> formula(); RuleKind.SCALE -> scale(); RuleKind.BAR -> bar(); RuleKind.ICONS -> icons()
        }
        if (!r.kind.graded) looks()
        where()
        if (!r.kind.graded) form.side(act.switchRow("Berhenti di sini", "Aturan di bawahnya tidak diperiksa lagi untuk sel yang memenuhi syarat ini", r.stop) { x -> change { it.copy(stop = x) } }, 18)
        val foot = act.hbox().apply { setPadding(act.dp(12), act.dp(8), act.dp(12), act.dp(16)) }
        if (from != null) foot.add(act.btn("Hapus", false, C.TEXT, R.drawable.ic_trash) { drop(from) }, w = ViewGroup.LayoutParams.WRAP_CONTENT, side = 4)
        applyBox = act.btn("Terapkan", true, C.TEAL) { done() }; apply = (applyBox as ViewGroup).getChildAt(0) as TextView; foot.add(applyBox, w = 0, weight = 1f, side = 4); v.add(foot)
        push(Page(v, nameOf(r), { placeNow() }))
        changed(true); cover(true)
    }
    /** Judul halaman mengikuti syarat yang sedang dipilih. */
    private fun nameOf(r: SheetRule): String = when (r.kind) {
        RuleKind.BAR -> "Bilah data"; RuleKind.SCALE -> "Skala warna"; RuleKind.ICONS -> "Set ikon"
        RuleKind.CELL -> SheetRules.word(r.op, facts?.kind == RuleMaker.DATE).let { SHORT[it] ?: it }
        RuleKind.HAS -> "Teks berisi"; RuleKind.LACKS -> "Teks tidak berisi"; RuleKind.BEGINS -> "Teks diawali"; RuleKind.ENDS -> "Teks diakhiri"
        RuleKind.UNIQUE -> "Hanya sekali"; RuleKind.TOP -> if (r.low) "Terbawah" else "Teratas"; RuleKind.AVERAGE -> if (r.low) "Di bawah rata-rata" else "Di atas rata-rata"
        RuleKind.BLANK -> "Sel kosong"; RuleKind.FILLED -> "Sel berisi"; RuleKind.ERROR -> "Rumus galat"; RuleKind.SOUND -> "Tanpa galat"
        else -> RuleMaker.family(r).label
    }
    private fun placeNow(): String { val d = draft ?: return ""; val t = host.targets.firstOrNull { it.areas == d.areas && it.row == span }; return if (t != null) place(t) else RuleMaker.ref(d.areas) }

    /** Aturan yang siap dipasang: sudah lengkap, dan sudah berupa rumus bila mewarnai sebaris penuh. */
    private fun ready(): SheetRule? {
        val d = draft ?: return null; if (!RuleMaker.complete(d)) return null
        val r = span?.let { RuleMaker.rowed(d, it.left, it.right) ?: return null } ?: d
        return was?.let { RuleMaker.edited(it, r) } ?: r
    }

    private fun change(wave: Boolean = false, wait: Long = 0L, f: (SheetRule) -> SheetRule) { draft = f(draft ?: return); changed(wave, wait) }
    /** Rancangannya berubah: kisi, sel contoh, dan hitungan selnya mengikuti. */
    private fun changed(wave: Boolean = false, wait: Long = 0L) {
        if (gone) return
        val d = draft ?: return; val r = ready(); val old = was; val l = if (r != null) RuleMaker.put(s.rules, r, old?.id ?: 0) else if (old != null) s.rules.filter { it.id != old.id } else s.rules
        host.trial(l, wave); facts?.let { strip.show(it.sample(d, today)) }; count(r, l, wait); title.morphText(nameOf(d))
    }

    private fun count(r: SheetRule?, l: List<SheetRule>, wait: Long) {
        val me = ++turn; if (r == null) { enable(false, "Terapkan"); return }
        if (r.kind.graded) { enable(true, facts?.let { "Terapkan · ${nf(it.numbers)} sel" } ?: "Terapkan"); return }
        if (!applyBox.isEnabled) enable(true, "Terapkan")
        ui.postDelayed({
            if (me != turn || gone) return@postDelayed
            job.execute {
                val e = en ?: host.fresh().also { en = it }; val wide = if (span != null) r.areas[0].cols else 0
                val n = try { RuleRun(e, s, true, rules = { l }).tally(l.indexOfFirst { it.id == r.id }) { gone || me != turn } } catch (_: Throwable) { -1 }
                ui.post { if (me == turn && !gone) enable(true, if (n < 0) "Terapkan" else if (wide > 0) "Terapkan · ${nf(n / wide)} baris" else "Terapkan · ${nf(n)} sel") }
            }
        }, wait)
    }
    private fun nf(n: Int): String = java.text.NumberFormat.getIntegerInstance(java.util.Locale("id", "ID")).format(n)
    private fun enable(on: Boolean, w: String) {
        apply.morphText(w); applyBox.contentDescription = w
        if (applyBox.isEnabled != on) { applyBox.isEnabled = on; applyBox.animate().alpha(if (on) 1f else 0.4f).setDuration(Motion.FAST).start() }
    }
    private fun done() {
        val r = ready() ?: return; val old = was; if (!applyBox.isEnabled) return
        if (r !== old) host.commit(if (old == null) "Format bersyarat" else "Ubah format bersyarat", RuleMaker.put(s.rules, r, old?.id ?: 0)); hideKeys(); leave()
    }
    private fun drop(r: SheetRule) { host.commit("Hapus format bersyarat", s.rules.filter { it.id != r.id }); leave() }
    /** Dibuka dari daftar aturan: kembali ke sana; selain itu lembarnya ditutup supaya hasilnya terlihat. */
    private fun leave() { if (stack.size > 2) pop() else out() }

    // ---------- potongan formulir ----------

    private fun LinearLayout.side(v: View, top: Int = 0) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dp(20), act.dp(top), act.dp(20), 0) })
    private fun LinearLayout.wide(v: View, top: Int = 0) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = act.dp(top) })
    private fun LinearLayout.label(t: String, top: Int) = side(act.tv(t, 13f, C.MUTED, true).apply { markHeading() }, top)

    /** Deretan pilihan berupa kapsul; yang terpilih berwarna dan digulir ke tengah. */
    private inner class Chips(private val labels: List<String>, private var on: Int, flow: Boolean = false, private val pick: (Int) -> Unit) {
        private val chips = labels.mapIndexed { i, w ->
            act.tv(w, 13.5f, C.TEXT, true).apply { gravity = Gravity.CENTER; minHeight = act.dp(40); setPadding(act.dp(14), 0, act.dp(14), 0); isClickable = true; isFocusable = true; maxLines = 1; setOnClickListener { haptic(this); hideKeys(); set(i); pick(i) }; springPress(0.94f) }
        }
        val view: View = if (flow) FlowRow(act, act.dp(8), act.dp(8)).also { f -> chips.forEach { f.addView(it) } } else rolling(chips).also { r -> r.onceLaid { center(r, false) } }
        init { paint() }
        fun set(i: Int) { on = i; paint(); (view as? HorizontalScrollView)?.let { center(it, true) } }
        private fun paint() { chips.forEachIndexed { i, t -> val x = i == on; t.fillTo(if (x) C.TEAL else C.SURFACE, 100); t.setTextColor(if (x) C.ON_TEAL else C.TEXT); t.isSelected = x; t.contentDescription = labels[i] + if (x) ", dipilih" else "" } }
        private fun center(r: HorizontalScrollView, smooth: Boolean) { val v = chips.getOrNull(on) ?: return; val x = (v.left - (r.width - v.width) / 2).coerceAtLeast(0); if (smooth && Motion.on()) r.smoothScrollTo(x, 0) else r.scrollTo(x, 0) }
    }
    /** Saran yang langsung mengisi kotaknya. */
    private fun hints(l: List<Pair<String, () -> Unit>>): View = rolling(l.map { (w, go) ->
        act.tv(w, 13f, C.TEAL, true).apply { gravity = Gravity.CENTER; minHeight = act.dp(36); maxWidth = act.dp(180); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(act.dp(13), 0, act.dp(13), 0); background = act.rippleBg(100, C.TEAL_SOFT); isClickable = true; isFocusable = true; contentDescription = "Isi dengan $w"; setOnClickListener { haptic(this); go() }; springPress(0.94f) }
    }, 6)
    private fun warning() = act.tv("", 13f, C.ERROR).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private fun TextView.say(w: String?) { if (w != null && text.toString() != w) text = w; showIf(w != null) }
    private fun menu(p: View, l: List<String>, pick: (Int) -> Unit) { val m = android.widget.PopupMenu(act, p); l.forEachIndexed { i, w -> m.menu.add(0, i, i, w) }; m.setOnMenuItemClickListener { pick(it.itemId); true }; m.show() }

    private var quiet = false
    private fun EditText.fillWith(t: String) { quiet = true; setText(t); setSelection(text.length); quiet = false }
    private val raw = arrayOf("", "")
    private fun typed(a: String) = RuleMaker.typed(a, facts?.kind == RuleMaker.DATE, base)
    private fun operand(t: String): String? = RuleMaker.operand(t, host.currency, base, host.names)
    /** Kenapa ketikan [t] belum bisa dipakai; null = tidak ada masalah (yang masih kosong juga). */
    private fun trouble(t: String): String? { val x = t.trim(); if (!x.startsWith("=") || x.length < 2 || RuleMaker.formula(x, host.names) != null) return null; return FxHint.problem(FxEdit.close(x) ?: x, host.names) }

    private fun box(hint: String, start: String, type: Int, say: String, then: (String) -> Unit): EditText = act.field(hint).apply {
        setSingleLine(); setText(start); textSize = 15.5f; inputType = if (start.startsWith("=")) TEXT else type; imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI; contentDescription = say
        onText { if (!quiet) then(it) }; setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { hideKeys(); true } else false }
    }
    /** Kotak ini diisi rumus: papan ketiknya kembali ke huruf dan "=" sudah tertulis. */
    private fun EditText.toFormula() { inputType = TEXT; if (!text.startsWith("=")) { setText("="); setSelection(text.length) }; keys(this) }

    // ---------- syarat ----------

    private fun compare() {
        val ops = listOf(RuleOp.GT, RuleOp.GE, RuleOp.LT, RuleOp.LE, RuleOp.BETWEEN, RuleOp.OUTSIDE, RuleOp.EQ, RuleOp.NE); val f = facts ?: RuleMaker.NOTHING; val date = f.kind == RuleMaker.DATE; val warn = warning()
        val type = if (f.kind == RuleMaker.TEXT || f.kind == RuleMaker.EMPTY) TEXT else InputType.TYPE_CLASS_PHONE; val hint = if (date) "tgl/bln/thn" else if (f.kind == RuleMaker.TEXT) "Teks atau angka" else "Angka"
        fun sync(wait: Long) { warn.say(trouble(raw[0]) ?: if (draft!!.op.two) trouble(raw[1]) else null); change(wait = wait) { d -> d.copy(args = if (d.op.two) listOf(operand(raw[0]).orEmpty(), operand(raw[1]).orEmpty()) else listOf(operand(raw[0]).orEmpty())) } }
        val a = box(hint, raw[0], type, "Pembanding") { raw[0] = it; sync(220L) }; val b = box(hint, raw[1], type, "Batas kedua") { raw[1] = it; sync(220L) }
        val pair = SplitRow(act, a, b, act.dp(8), draft!!.op.two)
        fun put(t: String) { val e = if (draft!!.op.two && b.isFocused) b else a; e.fillWith(t); raw[if (e === b) 1 else 0] = t; sync(0L); e.boing(0.97f) }
        form.wide(Chips(ops.map { SheetRules.word(it, date).let { w -> SHORT[w] ?: w } }, ops.indexOf(draft!!.op)) { i ->
            val o = ops[i]; if (o.two && raw[1].isBlank()) { raw[1] = if (date) "=TODAY()+7" else if (f.numbers > 0) typed(SheetNumber.file(RuleMaker.beyond(operand(raw[0])?.toDoubleOrNull(), f))) else ""; b.fillWith(raw[1]) }
            draft = draft!!.copy(op = o); pair.split(o.two); sync(0L)
        }.view)
        form.side(pair, 10); form.side(warn, 6)
        val l = ArrayList<Pair<String, () -> Unit>>()
        when {
            date -> { l.add("Hari ini" to { put("=TODAY()") }); l.add("7 hari lagi" to { put("=TODAY()+7") }); l.add("30 hari lalu" to { put("=TODAY()-30") }); l.add("Pilih tanggal…" to { val e = if (draft!!.op.two && b.isFocused) b else a; pickDate(e.text.toString()) { put(it) } }) }
            f.kind == RuleMaker.TEXT -> for (w in f.words) l.add(w to { put(w) })
            f.numbers > 0 -> { l.add("Rata-rata" to { put(typed(SheetNumber.file(RuleMaker.nice(f.mean, f)))) }); l.add("Nilai tengah" to { put(typed(SheetNumber.file(f.part(0.5)))) }); if (f.least < 0 && f.most > 0) l.add("Nol" to { put("0") }) }
        }
        l.add("Sel atau rumus" to { (if (draft!!.op.two && b.isFocused) b else a).toFormula() }); form.wide(hints(l), 10)
    }
    private fun pickDate(t: String, then: (String) -> Unit) {
        val q = FormulaEngine.dateParts((CellEntry.serialOf(t, base) ?: today) + base)
        android.app.DatePickerDialog(act, { _, y, m, d -> then(String.format(java.util.Locale.ROOT, "%02d/%02d/%04d", d, m + 1, y)) }, q[0], q[1] - 1, q[2]).show()
    }

    private fun words() {
        val kinds = listOf(RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS); val warn = warning(); lateinit var e: EditText
        fun put(t: String) { warn.say(trouble(t)); change(wait = 200L) { d -> d.copy(text = if (t.trim().startsWith("=")) RuleMaker.formula(t, host.names)?.let { "=$it" }.orEmpty() else t) } }
        form.wide(Chips(listOf("Berisi", "Tidak berisi", "Diawali", "Diakhiri"), kinds.indexOf(draft!!.kind)) { i -> change { it.copy(kind = kinds[i]) } }.view)
        e = box("Teks yang dicari", draft!!.text, TEXT, "Teks yang dicari") { put(it) }; form.side(e, 10); form.side(warn, 6)
        val l = facts?.words.orEmpty().map { w -> w to { e.fillWith(w); put(w); e.boing(0.97f) } }; if (l.isNotEmpty()) form.wide(hints(l), 10)
        form.side(act.tv("Huruf besar dan kecil dianggap sama. Tanda * mewakili huruf apa saja.", 12.5f, C.MUTED), 8)
    }

    private fun period() { val l = SheetRules.periods().entries.toList(); form.side(Chips(l.map { it.value.replaceFirstChar { c -> c.uppercase() } }, l.indexOfFirst { it.key == draft!!.period }, true) { i -> change { it.copy(period = l[i].key) } }.view); form.side(act.tv("Ikut berganti setiap hari sesuai tanggal di ponsel.", 12.5f, C.MUTED), 10) }

    private fun twice() = form.side(act.sheetSegments(listOf("Nilai berulang", "Hanya sekali"), if (draft!!.kind == RuleKind.UNIQUE) 1 else 0) { i -> change { it.copy(kind = if (i == 1) RuleKind.UNIQUE else RuleKind.TWICE) } })

    private fun top() {
        form.side(act.sheetSegments(listOf("Teratas", "Terbawah"), if (draft!!.low) 1 else 0) { i -> change { it.copy(low = i == 1) } })
        lateinit var step: View; val box = act.vbox()
        fun steps() { val p = draft!!.percent; box.removeAllViews(); step = act.stepRow("Banyaknya", if (p) "Persen dari semua angkanya" else "Nilai yang seri ikut tersorot", draft!!.rank, 1, if (p) 100 else 1000, { if (p) "$it%" else "$it" }) { n -> change { it.copy(rank = n) } }; box.add(step) }
        steps(); form.side(box, 10)
        form.side(act.sheetSegments(listOf("Nilai", "Persen"), if (draft!!.percent) 1 else 0) { i -> change { it.copy(percent = i == 1, rank = if (i == 1) min(it.rank, 100) else it.rank) }; steps() }, 10)
    }

    private fun average() {
        form.side(act.sheetSegments(listOf("Di atas", "Di bawah"), if (draft!!.low) 1 else 0) { i -> change { it.copy(low = i == 1) } })
        val same = act.switchRow("Termasuk yang tepat sama", "Nilai yang sama dengan rata-rata ikut tersorot", draft!!.equal) { x -> change { it.copy(equal = x) } }
        form.side(act.stepRow("Jarak dari rata-rata", "Dalam simpangan baku; 0 = tepat dari rata-ratanya", draft!!.dev, 0, 3, { "$it" }) { n -> change { it.copy(dev = n) }; same.showIf(n == 0) }, 10)
        form.side(same, 8); if (draft!!.dev > 0) same.visibility = View.GONE
    }

    private fun state() { val l = listOf(RuleKind.BLANK, RuleKind.FILLED, RuleKind.ERROR, RuleKind.SOUND); form.side(Chips(listOf("Sel kosong", "Sel berisi", "Rumus galat", "Tanpa galat"), l.indexOf(draft!!.kind), true) { i -> change { it.copy(kind = l[i]) } }.view) }

    private var formulaBox: EditText? = null
    private var formulaNote: TextView? = null
    private fun formula() {
        val warn = warning()
        fun put(t: String, wait: Long) { warn.say(trouble(if (t.trim().startsWith("=")) t else "=$t")); change(wait = wait) { it.copy(args = listOf(RuleMaker.formula(t, host.names).orEmpty())) } }
        val e = box("=\$${CellRange.colName(host.col)}${draft!!.top + 1}>100", draft!!.args.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { "=$it" }.orEmpty(), TEXT, "Rumus") { put(it, 260L) }.apply { typeface = Typeface.MONOSPACE; textSize = 15f }
        formulaBox = e; form.side(e); form.side(warn, 6); val tip = act.tv(tip(), 12.5f, C.MUTED); formulaNote = tip; form.side(tip, 8)
        val g = draft!!.areas[0]; form.wide(hints(RuleMaker.recipes(s, host.engine, g, host.row, host.col).map { (w, f) -> w to { val x = SheetRules.placed(SheetRule(RuleKind.FORMULA, listOf(g), args = listOf(f)), draft!!.areas).args[0]; e.fillWith("=$x"); put("=$x", 0L); e.boing(0.97f) } }), 10)
    }
    private fun tip() = "Ditulis untuk sel ${CellRange.a1(draft!!.top, draft!!.left)}; sel lain menyesuaikan sendiri. Sel diwarnai bila hasilnya benar."

    // ---------- gaya ----------

    private fun looks() {
        form.label("Gaya", 18); val tiles = ArrayList<PickTile>(); lateinit var own: View; lateinit var paint: () -> Unit
        fun pick(l: RuleLook) { change { it.copy(look = l) }; paint() }
        for ((n, l) in RuleMaker.LOOKS) tiles.add(PickTile(act, RuleThumb(act, art, SheetRule(RuleKind.FILLED, emptyList(), l), 14, true), 54, 46, "Gaya $n") { pick(l) })
        val more = PickTile(act, ImageView(act).apply { setImageResource(R.drawable.ic_palette); setColorFilter(C.TEXT); scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(act.dp(12), act.dp(12), act.dp(12), act.dp(12)) }, 54, 46, "Atur gaya sendiri") { own.showIf(own.visibility != View.VISIBLE) }
        form.wide(rolling(tiles + more), 8)
        own = custom { pick(it) }; own.visibility = View.GONE; form.side(own, 10)
        paint = { val x = draft!!.look; tiles.forEachIndexed { i, t -> t.on = RuleMaker.LOOKS[i].second == x }; more.on = tiles.none { it.on }; redraw() }; paint()
        if (more.on) own.visibility = View.VISIBLE
    }
    private var redraw: () -> Unit = {}
    /** Tebal, miring, garis, warna isi, dan warna teks satu per satu. */
    private fun custom(put: (RuleLook) -> Unit): View {
        val v = act.vbox(); val a = act.hbox(); val all = ArrayList<() -> Unit>()
        fun toggle(w: String, say: String, on: (RuleLook) -> Boolean, set: (RuleLook, Boolean?) -> RuleLook, dress: TextView.() -> Unit) {
            val t = act.tv(w, 16f, C.TEXT, true).apply { gravity = Gravity.CENTER; isClickable = true; isFocusable = true; dress(); setOnClickListener { haptic(this); val l = draft!!.look; put(set(l, if (on(l)) null else true)); boing(0.9f) } }
            all.add { val x = on(draft!!.look); t.fillTo(if (x) C.TEAL else C.SURFACE, 14); t.setTextColor(if (x) C.ON_TEAL else C.TEXT); t.isSelected = x; t.contentDescription = say + if (x) ", aktif" else "" }
            a.addView(t, LinearLayout.LayoutParams(0, act.dp(44), 1f).apply { if (a.childCount > 0) marginStart = act.dp(8) })
        }
        toggle("B", "Tebal", { it.bold == true }, { l, x -> l.copy(bold = x) }) {}
        toggle("I", "Miring", { it.italic == true }, { l, x -> l.copy(italic = x) }) { setTypeface(typeface, Typeface.ITALIC) }
        toggle("U", "Garis bawah", { it.underline == true }, { l, x -> l.copy(underline = x) }) { paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG }
        toggle("S", "Coret", { it.strike == true }, { l, x -> l.copy(strike = x) }) { paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG }
        val b = act.hbox()
        b.addView(tint("Warna isi", { draft!!.look.fill }, "Tanpa warna isi", all) { c -> put(draft!!.look.copy(fill = c)) }, LinearLayout.LayoutParams(0, -2, 1f))
        b.addView(tint("Warna teks", { draft!!.look.color }, "Warna teks aslinya", all) { c -> put(draft!!.look.copy(color = c)) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = act.dp(8) })
        v.add(a); v.add(b, top = 8); redraw = { all.forEach { it() } }; redraw(); return v
    }
    /** Tombol warna: bulatan warnanya sekarang dan namanya. */
    private fun tint(name: String, now: () -> Int, none: String?, all: MutableList<() -> Unit>, put: (Int) -> Unit): View = act.hbox().apply {
        background = act.rippleBg(14, C.SURFACE); minimumHeight = act.dp(46); setPadding(act.dp(12), 0, act.dp(12), 0); isClickable = true; isFocusable = true
        val dot = ColorWell(act, now()); addView(dot, LinearLayout.LayoutParams(act.dp(26), act.dp(26))); add(act.tv(name, 14f, C.TEXT, true).apply { maxLines = 1 }, w = 0, weight = 1f, side = 10)
        all.add { val c = now(); dot.color = c; contentDescription = "$name, ${if (c == 0) "bawaan" else SheetFilters.colorName(c)}" }
        setOnClickListener { hideKeys(); ColorPicker.show(act, name, now(), none) { c -> put(c); dot.boing(0.6f) } }; springPress(0.97f)
    }

    // ---------- bilah, skala, ikon ----------

    private fun presets(l: List<Pair<String, SheetRule>>, on: (SheetRule) -> Boolean, w: Int = 72, h: Int = 52, rows: Int = 1, more: List<View> = emptyList(), pick: (SheetRule) -> Unit): () -> Unit {
        val tiles = ArrayList<Pair<PickTile, SheetRule>>(); fun paint() { for ((t, r) in tiles) t.on = on(r) }
        for ((n, r) in l) tiles.add(PickTile(act, RuleThumb(act, art, r, 14, true), w, h, n) { pick(r); paint() } to r)
        val v = tiles.map { it.first }
        val roll = rolling(if (rows == 1) v + more else v.chunked(rows).map { c -> act.vbox().apply { for (t in c) addView(t, LinearLayout.LayoutParams(-2, -2).apply { if (childCount > 0) topMargin = act.dp(8) }) } })
        form.wide(roll); paint()
        // yang terpilih langsung tampak, walau letaknya di ujung deretan
        roll.onceLaid { v.firstOrNull { it.on }?.let { t -> val x = t.left + (if (rows == 1) 0 else (t.parent as View).left); roll.scrollTo((x - (roll.width - t.width) / 2).coerceAtLeast(0), 0) } }
        return { paint() }
    }
    private lateinit var points: LinearLayout
    private fun points(top: Int, name: String) { form.label(name, top); points = act.vbox(); form.side(points, 8); fillPoints(false) }
    private fun fillPoints(animate: Boolean) {
        val build = { points.removeAllViews(); val n = draft!!.points.size; for (i in if (draft!!.kind == RuleKind.ICONS) (n - 1 downTo 0) else (0 until n)) points.add(point(i), top = if (points.childCount == 0) 0 else 8) }
        if (animate) points.swapContent(dyDp = 4, rebuild = build) else build()
    }

    private fun scale() {
        val a = draft!!.areas
        val paint = presets(RuleMaker.SCALES.mapIndexed { i, l -> "Skala warna ${RuleMaker.SCALE_NAMES[i].lowercase()}" to RuleMaker.scale(a, l) }, { it.colors == draft!!.colors }) { r -> tones(r.colors); mid?.invoke() }
        points(18, "Titik warna"); repaint = paint
        val sw = act.switchRow("Warna tengah", "Tiga warna, dengan warna ketiga di antara keduanya", draft!!.colors.size > 2) { x -> val c = draft!!.colors; tones(if (x) listOf(c[0], 0xFFFFEB84.toInt(), c.last()) else listOf(c[0], c.last())); paint() }
        val knob = (sw as ViewGroup).getChildAt(1) as android.widget.CompoundButton; mid = { knob.isChecked = draft!!.colors.size > 2 }; form.side(sw, 10)
    }
    private var mid: (() -> Unit)? = null
    private var repaint: () -> Unit = {}
    /** Ganti warnanya; batasnya dipertahankan selama banyaknya titik sama. */
    private fun tones(l: List<Int>) { change { d -> val p = d.points; d.copy(colors = l, points = if (p.size == l.size) p else if (l.size > 2) listOf(p.first(), RulePoint(RulePoint.Type.PERCENTILE, "50"), p.last()) else listOf(p.first(), p.last())) }; fillPoints(true) }

    private fun bar() {
        val a = draft!!.areas; val own = act.hbox(); val all = ArrayList<() -> Unit>()
        fun put(wave: Boolean = false, f: (RuleBar) -> RuleBar) = change(wave) { it.copy(bar = f(it.bar!!)) }
        val pick = PickTile(act, ImageView(act).apply { setImageResource(R.drawable.ic_palette); setColorFilter(C.TEXT); scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(act.dp(16), act.dp(15), act.dp(16), act.dp(15)) }, 56, 52, "Warna bilah lain") { ColorPicker.show(act, "Warna bilah", draft!!.bar!!.color, null) { c -> put { it.copy(color = c, border = if (it.border != 0) c else 0) }; repaint() } }
        val tint = presets(RuleMaker.BARS.mapIndexed { i, c -> "Bilah ${RuleMaker.BAR_NAMES[i]}" to RuleMaker.bar(a, c) }, { it.bar!!.color == draft!!.bar!!.color }, more = listOf(pick)) { r -> put { it.copy(color = r.bar!!.color, border = if (it.border != 0) r.bar.color else 0) }; pick.on = false }
        repaint = { tint(); pick.on = RuleMaker.BARS.none { it == draft!!.bar!!.color } }; repaint()
        form.side(act.sheetSegments(listOf("Gradasi", "Polos"), if (draft!!.bar!!.gradient) 0 else 1) { i -> put { it.copy(gradient = i == 0) } }, 12)
        form.side(act.switchRow("Hanya bilahnya", "Angkanya disembunyikan, isinya tetap ada", !draft!!.show) { x -> change { it.copy(show = !x) } }, 10)
        points(18, "Panjang bilah")
        form.label("Nilai negatif", 18)
        own.addView(tint("Warna negatif", { draft!!.bar!!.negative }, null, all) { c -> put { it.copy(negative = c, old = false) }; all.forEach { it() } }, LinearLayout.LayoutParams(-1, -2)); all.forEach { it() }; form.side(own, 8)
        val axis = listOf(RuleBar.Axis.AUTO, RuleBar.Axis.MIDDLE, RuleBar.Axis.NONE); form.label("Sumbu nol", 18)
        form.side(act.sheetSegments(listOf("Otomatis", "Di tengah", "Tidak ada"), if (draft!!.bar!!.old) 2 else axis.indexOf(draft!!.bar!!.axis)) { i -> put { it.copy(axis = axis[i], old = false) } }, 8)
        form.label("Arah bilah", 18)
        form.side(act.sheetSegments(listOf("Ke kanan", "Ke kiri"), if (draft!!.bar!!.back) 1 else 0) { i -> put { it.copy(back = i == 1, old = false) } }, 8)
    }

    private fun icons() {
        val a = draft!!.areas
        val paint = presets(RuleGlyphs.sets.map { "Set ikon ${it.label}" to RuleMaker.icons(a, it.name) }, { draft!!.glyphs == null && it.icons == draft!!.icons }, rows = 2) { r -> change { d -> d.copy(icons = r.icons, glyphs = null, points = if (r.points.size == d.points.size) d.points else r.points) }; fillPoints(true) }; repaint = paint
        form.side(act.switchRow("Balik urutannya", "Ikon untuk nilai tertinggi dipakai untuk yang terendah", draft!!.reverse) { x -> change { it.copy(reverse = x) }; fillPoints(true) }, 12)
        form.side(act.switchRow("Hanya ikonnya", "Angkanya disembunyikan, isinya tetap ada", !draft!!.show) { x -> change { it.copy(show = !x) } }, 8)
        points(18, "Batas tiap ikon")
    }

    private fun name(t: RulePoint.Type) = when (t) {
        RulePoint.Type.MIN -> "Nilai terendah"; RulePoint.Type.MAX -> "Nilai tertinggi"; RulePoint.Type.NUM -> "Angka"; RulePoint.Type.PERCENT -> "Persen"; RulePoint.Type.PERCENTILE -> "Persentil"; RulePoint.Type.FORMULA -> "Rumus"
        RulePoint.Type.AUTO_MIN, RulePoint.Type.AUTO_MAX -> "Otomatis"
    }
    /** Satu titik acuan: warna atau ikonnya, jenis batasnya, dan angkanya bila perlu. */
    private fun point(i: Int): View {
        val d = draft!!; val q = d.points[i]; val last = d.points.size - 1; val kind = d.kind; val floor = kind == RuleKind.ICONS && i == 0
        val row = act.hbox().apply { background = act.shape(C.SURFACE, 16); setPadding(act.dp(10), act.dp(6), act.dp(8), act.dp(6)); minimumHeight = act.dp(58) }
        fun put(p: RulePoint) = change(wait = 0L) { x -> x.copy(points = x.points.mapIndexed { k, o -> if (k == i) p else o }) }
        when (kind) {
            RuleKind.SCALE -> row.addView(ColorWell(act, d.colors[i]).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; isClickable = true; isFocusable = true; contentDescription = "Warna ${listOf("terendah", "tengah", "tertinggi")[if (i == last) 2 else i]}, ${SheetFilters.colorName(d.colors[i])}"
                setOnClickListener { ColorPicker.show(act, "Warna titik", draft!!.colors[i], null) { c -> change { x -> x.copy(colors = x.colors.mapIndexed { k, o -> if (k == i) c else o }) }; color = c; boing(0.6f); repaint() } }; springPress(0.88f)
            }, LinearLayout.LayoutParams(act.dp(38), act.dp(38)))
            RuleKind.ICONS -> row.addView(RuleGlyph(act, art, RuleThumb.glyphs(d).getOrElse(i) { -1 }), LinearLayout.LayoutParams(act.dp(26), act.dp(26)).apply { marginStart = act.dp(4); marginEnd = act.dp(4) })
            else -> row.addView(RuleGlyph(act, art, if (i == 0) BAR_SHORT else BAR_LONG, d.bar!!.color), LinearLayout.LayoutParams(act.dp(34), act.dp(26)))
        }
        if (floor) { row.add(act.tv("Selebihnya", 15f, C.TEXT), w = 0, weight = 1f, side = 12); return row }
        if (kind == RuleKind.ICONS) row.addView(act.tv(if (q.gte) "≥" else ">", 18f, C.TEXT, true).apply {
            gravity = Gravity.CENTER; background = act.rippleBg(12, C.SURFACE2); isClickable = true; isFocusable = true; contentDescription = if (q.gte) "Paling sedikit" else "Lebih dari"
            setOnClickListener { haptic(this); val p = draft!!.points[i]; put(p.copy(gte = !p.gte)); morphText(if (p.gte) ">" else "≥"); contentDescription = if (p.gte) "Lebih dari" else "Paling sedikit" }; springPress(0.92f)
        }, LinearLayout.LayoutParams(act.dp(42), act.dp(42)).apply { marginStart = act.dp(8) })
        val words = act.vbox().apply { background = act.rippleBg(12); setPadding(act.dp(10), act.dp(5), act.dp(6), act.dp(5)); isClickable = true; isFocusable = true }
        val top = if (kind == RuleKind.SCALE) (if (i == 0) "Terendah" else if (i == last) "Tertinggi" else "Tengah") else if (kind == RuleKind.BAR) (if (i == 0) "Bilah terpendek" else "Bilah terpanjang") else null
        if (top != null) words.add(act.tv(top, 12.5f, C.MUTED)); words.add(drop(name(q.type))); words.contentDescription = (top?.let { "$it, " } ?: "") + "jenis batas ${name(q.type)}"
        val types = types(kind, i, last)
        words.setOnClickListener { hideKeys(); menu(words, types.map { name(it) }) { k -> val t = types[k]; if (t != draft!!.points[i].type) { put(RulePoint(t, first(t, i, last), draft!!.points[i].gte)); fillPoints(true) } } }
        val value = if (!q.asks) null else box(if (q.type == RulePoint.Type.FORMULA) "=G1" else "0", if (q.type == RulePoint.Type.FORMULA && q.value.isNotEmpty()) "=" + q.value.removePrefix("=") else typed(q.value).let { if (facts?.kind == RuleMaker.DATE && q.type != RulePoint.Type.NUM) RuleMaker.typed(q.value, false, 0) else it }, if (q.type == RulePoint.Type.FORMULA) TEXT else InputType.TYPE_CLASS_PHONE, name(q.type)) { t ->
            val p = draft!!.points[i]; val x = t.trim()
            put(if (x.startsWith("=") || p.type == RulePoint.Type.FORMULA) RulePoint(RulePoint.Type.FORMULA, RuleMaker.formula(x, host.names).orEmpty(), p.gte) else p.copy(value = operand(x)?.takeIf { it.toDoubleOrNull() != null }.orEmpty()))
        }.apply { gravity = Gravity.CENTER; minHeight = act.dp(42); setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(6)) }
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = act.dp(4) })
        if (value != null) row.addView(value, LinearLayout.LayoutParams(act.dp(if (q.type == RulePoint.Type.NUM || q.type == RulePoint.Type.FORMULA) 116 else 76), -2))
        return row
    }
    /** Pilihan dengan segitiga kecil di ujungnya. */
    private fun drop(w: String) = act.tv(w, 15f, C.TEXT, true).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        androidx.core.content.ContextCompat.getDrawable(act, R.drawable.ic_down)?.mutate()?.let { d -> d.setBounds(0, 0, act.dp(15), act.dp(15)); setCompoundDrawablesRelative(null, null, d, null); compoundDrawablePadding = act.dp(4); compoundDrawableTintList = ColorStateList.valueOf(C.MUTED) }
    }
    private fun types(k: RuleKind, i: Int, last: Int): List<RulePoint.Type> {
        val own = listOf(RulePoint.Type.NUM, RulePoint.Type.PERCENT, RulePoint.Type.PERCENTILE, RulePoint.Type.FORMULA)
        return if (k == RuleKind.BAR) listOf(if (i == 0) RulePoint.Type.AUTO_MIN else RulePoint.Type.AUTO_MAX, if (i == 0) RulePoint.Type.MIN else RulePoint.Type.MAX) + own else if (k == RuleKind.SCALE && (i == 0 || i == last)) listOf(if (i == 0) RulePoint.Type.MIN else RulePoint.Type.MAX) + own else own
    }
    /** Angka awal untuk jenis batas [t] di titik ke-[i]. */
    private fun first(t: RulePoint.Type, i: Int, last: Int): String {
        val at = if (last == 0) 0.0 else i.toDouble() / last; val f = facts ?: RuleMaker.NOTHING; val icon = draft!!.kind == RuleKind.ICONS
        return when (t) {
            RulePoint.Type.NUM -> SheetNumber.file(RuleMaker.nice(if (icon) f.least + (f.most - f.least) * i / (last + 1) else f.least + (f.most - f.least) * at, f))
            RulePoint.Type.PERCENT, RulePoint.Type.PERCENTILE -> if (icon) RuleMaker.steps(last + 1)[i].value else if (t == RulePoint.Type.PERCENT) (at * 100).toInt().toString() else (10 + at * 80).toInt().toString()
            else -> ""
        }
    }

    // ---------- rentang ----------

    private fun where() {
        form.label("Berlaku di", 18); val d = draft!!; val fixed = d.kind.graded || d.kind == RuleKind.FORMULA
        val l = ArrayList(host.targets.filter { it.row == null || !fixed && it.areas[0].cols == 1 }); if (l.none { it.areas == d.areas && it.row == null }) l.add(0, RuleMaker.Target(RuleMaker.ref(d.areas), d.areas))
        val cap = act.tv(RuleMaker.ref(d.areas), 13f, C.MUTED); val warn = warning(); val at = l.indexOfFirst { it.areas == d.areas && it.row == null }
        val e = box("mis. D2:D41", RuleMaker.ref(d.areas), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, "Rentang") { t ->
            val g = RuleMaker.reach(t); warn.say(if (g != null || t.isBlank()) null else "Tulis seperti D2:D41, D:D, atau beberapa rentang dipisah koma"); if (g != null) { move(g, null); cap.text = RuleMaker.ref(g) } else enable(false, "Terapkan")
        }
        form.wide(Chips(l.map { it.label } + "Rentang lain…", at) { i -> val t = l.getOrNull(i); e.showIf(t == null); warn.say(null); if (t != null) { move(t.areas, t.row); cap.morphText(if (t.row != null) RuleMaker.ref(listOf(CellRange(t.areas[0].top, t.row.left, t.areas[0].bottom, t.row.right))) + ", diperiksa dari kolom ${CellRange.colName(t.areas[0].left)}" else RuleMaker.ref(t.areas)) } else { e.fillWith(RuleMaker.ref(draft!!.areas)); keys(e) } }.view, 8)
        e.visibility = View.GONE; form.side(e, 8); form.side(warn, 6); form.side(cap, 8)
    }
    /** Rancangannya dipindah ke [areas]; rumusnya bergeser bersama sel acuannya. */
    private fun move(areas: List<CellRange>, row: CellRange?) {
        val d = draft ?: return; span = row
        if (areas != d.areas) { draft = SheetRules.placed(d, areas); if (d.kind == RuleKind.FORMULA) { formulaBox?.fillWith(draft!!.args.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { "=$it" }.orEmpty()); formulaNote?.text = tip() } }
        note.morphText(placeNow()); changed(true); cover(true); read(areas) { facts = it; changed() }
    }

    // ================= SEMUA ATURAN =================

    private lateinit var list: RecyclerView
    private var rows = ArrayList<SheetRule>()

    @SuppressLint("NotifyDataSetChanged")
    private fun manage() {
        rows = ArrayList(s.rules)
        val v = FrameLayout(act).apply { setBackgroundColor(ground); isClickable = true }
        val none = act.tv("Belum ada format bersyarat di lembar ini.", 14f, C.MUTED).apply { gravity = Gravity.CENTER; setPadding(act.dp(28), act.dp(48), act.dp(28), 0); visibility = View.GONE }; v.addView(none, FrameLayout.LayoutParams(-1, -2))
        list = RecyclerView(act).apply { layoutManager = LinearLayoutManager(act); adapter = Rules { none.showIf(rows.isEmpty()) }; clipToPadding = false; setPadding(act.dp(16), act.dp(2), act.dp(16), act.dp(20)); overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; ownScroll() }
        (list.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)?.apply { removeDuration = Motion.FAST; moveDuration = Motion.MED; supportsChangeAnimations = false }; if (!Motion.on()) list.itemAnimator = null
        v.addView(list, FrameLayout.LayoutParams(-1, -1)); drag.attachToRecyclerView(list)
        push(Page(v, "Semua aturan", { if (rows.isEmpty()) "Lembar ${s.name}" else "${rows.size} aturan · yang teratas didahulukan" }) { host.trial(null, false); draft = null; was = null; rows = ArrayList(s.rules); list.adapter!!.notifyDataSetChanged(); none.showIf(rows.isEmpty()) })
    }
    /** Simpan urutan atau isi daftar yang baru. */
    private fun keep(label: String) { host.commit(label, ArrayList(rows)); note.morphText(stack.last().note()) }
    private fun shift(from: Int, to: Int) { if (from !in rows.indices || to !in rows.indices) return; rows.add(to, rows.removeAt(from)); list.adapter!!.notifyItemMoved(from, to) }

    private var held = -1
    private val drag = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun isLongPressDragEnabled() = true
        override fun onMove(v: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean { val x = a.bindingAdapterPosition; val y = b.bindingAdapterPosition; if (x < 0 || y < 0) return false; shift(x, y); haptic(a.itemView); return true }
        override fun onSwiped(h: RecyclerView.ViewHolder, d: Int) {}
        override fun onSelectedChanged(h: RecyclerView.ViewHolder?, state: Int) { super.onSelectedChanged(h, state); if (h != null && state == ItemTouchHelper.ACTION_STATE_DRAG) { held = h.bindingAdapterPosition; haptic(h.itemView); h.itemView.animate().scaleX(1.03f).scaleY(1.03f).setDuration(Motion.FAST).start() } }
        override fun clearView(v: RecyclerView, h: RecyclerView.ViewHolder) { super.clearView(v, h); h.itemView.animate().scaleX(1f).scaleY(1f).setDuration(Motion.MED).start(); val now = h.bindingAdapterPosition; if (held >= 0 && now >= 0 && now != held) keep("Urutkan aturan"); held = -1 }
    })

    private inner class Line(v: View, val pic: RuleThumb, val name: TextView, val place: TextView) : RecyclerView.ViewHolder(v)
    private inner class Rules(private val changed: () -> Unit) : RecyclerView.Adapter<Line>() {
        override fun getItemCount() = rows.size
        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Line {
            val b = act.hbox().apply { layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = act.dp(8) }; background = act.rippleBg(18, C.SURFACE); setPadding(act.dp(4), act.dp(9), act.dp(4), act.dp(9)); isClickable = true; isFocusable = true; minimumHeight = act.dp(60) }
            val grip = act.icon(R.drawable.ic_drag, C.MUTED, 20).apply { scaleType = ImageView.ScaleType.CENTER }; b.addView(grip, LinearLayout.LayoutParams(act.dp(40), act.dp(44)))
            val pic = RuleThumb(act, art, rows.first(), 8); b.addView(pic, LinearLayout.LayoutParams(act.dp(54), act.dp(38)))
            val t = act.vbox(); val n = act.tv("", 15f, C.TEXT, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }; val w = act.tv("", 12.5f, C.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }; t.add(n); t.add(w, top = 1); b.add(t, w = 0, weight = 1f, side = 12)
            val del = act.iconBtn(R.drawable.ic_trash, "Hapus aturan", C.MUTED, 20) {}.apply { background = act.rippleBg(100) }; b.addView(del, LinearLayout.LayoutParams(act.dp(44), act.dp(44)))
            val h = Line(b, pic, n, w)
            grip.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) drag.startDrag(h); false }
            b.setOnClickListener { rows.getOrNull(h.bindingAdapterPosition)?.let { edit(it) } }
            fun gone(i: Int) { if (i !in rows.indices) return; rows.removeAt(i); notifyItemRemoved(i); keep("Hapus format bersyarat"); changed() }
            del.setOnClickListener { haptic(del); gone(h.bindingAdapterPosition) }
            b.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(x: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(x, info); val i = h.bindingAdapterPosition; info.contentDescription = say(h, i); if (i > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.reveal_anim, "Dahulukan")); if (i in 0 until rows.size - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.reveal_h, "Kemudiankan")) }
                override fun performAccessibilityAction(x: View, a: Int, args: Bundle?): Boolean { val i = h.bindingAdapterPosition; val to = if (a == R.id.reveal_anim) i - 1 else if (a == R.id.reveal_h) i + 1 else return super.performAccessibilityAction(x, a, args); if (to !in rows.indices) return false; shift(i, to); keep("Urutkan aturan"); return true }
            }
            return h
        }
        override fun onBindViewHolder(h: Line, i: Int) {
            val r = rows[i]; h.pic.rule = r; val w = SheetRules.describe(r, dated(r), base); h.name.text = w; h.place.text = RuleMaker.ref(r.areas) + if (r.stop) " · berhenti di sini" else ""
            h.itemView.contentDescription = say(h, i)
        }
        /** Nomornya dibaca dari letaknya sekarang, karena baris yang bergeser tidak diisi ulang. */
        private fun say(h: Line, i: Int) = "Aturan ${i + 1} dari ${rows.size}: ${h.name.text}, di ${h.place.text}. Ubah"
    }

    // ================= PAPAN KETIK =================

    private fun imm() = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private fun hideKeys() { val v = dialog?.currentFocus ?: return; imm().hideSoftInputFromWindow(v.windowToken, 0); v.clearFocus() }
    private fun keys(e: EditText) { e.requestFocus(); e.post { imm().restartInput(e); imm().showSoftInput(e, 0) } }

    private companion object {
        /** Halaman di bawahnya bergeser sejauh ini saat yang baru menutupinya. */
        const val UNDER = 0.22f
        const val TEXT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        const val BAR_SHORT = -2; const val BAR_LONG = -3
        val COMMON = listOf("3Arrows", "3TrafficLights1", "3Symbols", "3Triangles", "3Flags", "3Stars", "5Rating", "5Quarters")
        val SHORT = mapOf("Lebih dari atau sama dengan" to "Paling sedikit", "Kurang dari atau sama dengan" to "Paling banyak", "Tidak sama dengan" to "Bukan")
    }
}
