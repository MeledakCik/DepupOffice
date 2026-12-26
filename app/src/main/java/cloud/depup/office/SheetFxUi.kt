package cloud.depup.office

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import kotlin.math.min

/** Warna rujukan rumus: sama di bilah rumus dan di selnya. Di tema gelap tulisannya dibuat lebih terang. */
internal object RefColors {
    private val ON_PAPER = intArrayOf(0xFF1A66D6.toInt(), 0xFFC2560A.toInt(), 0xFF8430CE.toInt(), 0xFF188038.toInt(), 0xFFC5221F.toInt(), 0xFF0B7C8A.toInt(), 0xFFB80672.toInt())
    private val ON_DARK = intArrayOf(0xFF8AB4F8.toInt(), 0xFFFCAD70.toInt(), 0xFFC58AF9.toInt(), 0xFF81C995.toInt(), 0xFFF28B82.toInt(), 0xFF78D9EC.toInt(), 0xFFFF8BCB.toInt())
    fun cell(i: Int) = ON_PAPER[i % ON_PAPER.size]
    fun text(i: Int) = if (C.dark) ON_DARK[i % ON_DARK.size] else cell(i)
}

/**
 * Panel yang menempati pita alat selama sebuah rumus diketik: petunjuk isian fungsi di kursor (isian yang sedang diketik
 * ditebalkan), hasil sementaranya, saran nama fungsi, dan tombol tanda yang susah dijangkau di keyboard HP.
 */
@SuppressLint("ViewConstructor")
internal class FormulaPanel(ctx: Context, private val host: Host) : LinearLayout(ctx) {
    interface Host {
        fun insertFunction(name: String)
        /** Nama rentang atau tabel menggantikan kata yang sedang diketik. */
        fun insertWord(word: String)
        /** Tanda [k] disisipkan di kursor; "$" mengunci rujukan, "←" dan "→" memindah kursor. */
        fun key(k: String)
        fun catalog()
        /** Nama fungsi yang salah tulis diganti dengan yang ditawarkan. */
        fun fix(x: FxHint.Fix)
        /** Nama rentang & tabel yang berawalan [prefix], dengan keterangannya. */
        fun words(prefix: String): List<Pair<String, String>>
    }

    private val sign = ctx.tv("", 14f, C.MUTED).apply { includeFontPadding = false; setSingleLine(); setHorizontallyScrolling(true); ellipsize = null }
    private val signRoll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(ctx.dp(18)); overScrollMode = View.OVER_SCROLL_NEVER; addView(sign) }
    private val note = ctx.tv("", 12.5f, C.MUTED).apply { includeFontPadding = false; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val result = ctx.tv("", 14f, C.TEAL, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = ctx.dp(168); gravity = Gravity.CENTER_VERTICAL; minHeight = ctx.dp(34); setPadding(ctx.dp(13), 0, ctx.dp(13), 0); visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val info = ctx.hbox()
    private val chips = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val chipRoll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(ctx.dp(20)); clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(chips) }
    private val row = ctx.hbox()
    private val keys = ArrayList<View>()
    private val pool = ArrayList<TextView>()
    /** Isi baris kapsul sekarang: "" = tanda-tanda, selain itu awalan sarannya. */
    private var chipsFor: String? = null
    private var signFor = ""
    private var lockKey: View? = null
    private var error = false

    init {
        orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(4)); isClickable = true
        val text = ctx.vbox(); text.add(signRoll); text.add(note, top = 3)
        info.add(text, w = 0, weight = 1f); info.addView(result, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = ctx.dp(10) })
        addView(info, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        row.addView(ctx.icon(R.drawable.ic_fx, C.ON_TEAL, 20).apply { scaleType = ImageView.ScaleType.CENTER; background = ctx.rippleBg(100, C.TEAL); contentDescription = "Semua fungsi"; isClickable = true; isFocusable = true; setOnClickListener { host.catalog() }; springPress(0.88f) }, LayoutParams(ctx.dp(40), ctx.dp(40)))
        row.addView(chipRoll, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ctx.dp(8) })
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        for ((k, label, desc) in KEYS) keys.add(key(k, label, desc))
        result.setOnClickListener { fix?.let { performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); host.fix(it) } }; result.isClickable = false; result.springPress(0.94f)
    }

    private fun key(k: String, label: String, desc: String): View = context.tv(label, 17f, C.TEXT, true).apply {
        gravity = Gravity.CENTER; includeFontPadding = false; background = context.rippleBg(100, C.SURFACE); isClickable = true; contentDescription = desc; tooltipText = desc
        layoutParams = LayoutParams(dp(44), dp(40)).apply { marginEnd = dp(6) }
        setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); host.key(k) }; springPress(0.86f)
        if (k == "$") lockKey = this
    }

    /** Layar pendek (HP dimiringkan dengan keyboard): cukup satu baris. */
    var compact = false
        set(v) { if (field != v) { field = v; arrange() } }
    private fun arrange() { val busy = !chipsFor.isNullOrEmpty(); info.visibility = if (compact && busy) View.GONE else View.VISIBLE; row.visibility = if (compact && !busy) View.GONE else View.VISIBLE; info.minimumHeight = if (compact) dp(40) else 0 }

    /** Rumus atau kursornya berubah. [live] = sel yang baru saja dipilih dan masih bisa ditarik bulatannya. */
    fun update(f: String, caret: Int, live: CellRange? = null) {
        val s = FxScan.of(f, caret)
        val word = if (s.inText) "" else s.prefix
        val list = if (word.isEmpty()) emptyList() else FxCatalog.suggest(word)
        val names = if (word.isEmpty()) emptyList() else host.words(word)
        val want = if (list.isEmpty() && names.isEmpty()) "" else word
        if (want != chipsFor) { val first = chipsFor == null; if (want.isEmpty()) showKeys(!first) else showWords(list, names, chipsFor.isNullOrEmpty() && !first); chipsFor = want; arrange() }
        lockKey?.let { k -> val on = FxEdit.lock(f, caret) != null; k.alpha = if (on) 1f else 0.4f }
        var k = caret.coerceAtMost(f.length); while (k > 0 && f[k - 1] == ' ') k--
        hint(s, list.firstOrNull(), !s.inText && k > 0 && f[k - 1] in "=(+-*/^,;:&<>", live)
    }

    private fun hint(s: FxScan, top: FxDoc?, waiting: Boolean, live: CellRange?) {
        val c = s.call; val d = if (c != null) FxCatalog.of(c.name) else null
        if (c == null || d == null) {
            val t = if (c != null) c.name + "(…)" else if (top != null) top.signature() else if (live != null) (if (live.isSingle) "Sel ${live.ref()}" else "${live.ref()} · ${live.rows} × ${live.cols} sel") else if (waiting) "Ketuk sel untuk memasukkannya" else if (s.inText) "Menulis teks" else if (error) WRONG else READY
            if (signFor != t) { signFor = t; sign.setTextColor(if (c == null && top == null) C.TEXT else C.MUTED); sign.text = if (top != null && c == null) paint(top, -1) else t; signRoll.scrollTo(0, 0) }
            say(if (top != null && c == null) top.note else if (c != null) "Fungsi buatan sendiri" else if (live != null) "Tarik bulatannya untuk memperluas" else if (waiting) "Tahan lalu geser untuk memilih beberapa sel" else if (s.inText) "Tutup dengan tanda kutip" else "atau lanjutkan dengan tanda hitung")
            return
        }
        val key = d.name + "/" + c.arg + "/" + c.from
        if (key != signFor) {
            val same = signFor.startsWith(d.name + "/"); signFor = key; val t = paint(d, d.index(c.arg)); sign.setTextColor(C.MUTED); sign.text = t
            // isian yang sedang diketik selalu tampak
            sign.post { val a = t.getSpans(0, t.length, Here::class.java).firstOrNull(); val l = sign.layout; val x = if (a == null || l == null) 0 else (l.getPrimaryHorizontal(t.getSpanStart(a)) - dp(64)).toInt(); if (same && Motion.on()) signRoll.smoothScrollTo(max(0, x), 0) else signRoll.scrollTo(max(0, x), 0) }
        }
        say(if (d.index(c.arg) < 0 && d.args.isNotEmpty()) "${d.name} paling banyak ${d.args.size} isian" else d.note)
    }
    private class Here : StyleSpan(Typeface.BOLD)

    private fun paint(d: FxDoc, at: Int): SpannableStringBuilder {
        val b = SpannableStringBuilder(d.name + "("); b.setSpan(ForegroundColorSpan(C.TEXT), 0, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); b.setSpan(StyleSpan(Typeface.BOLD), 0, d.name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val arg = if (at < 0) 0 else at
        d.shown(arg).forEachIndexed { i, x -> if (i > 0) b.append(", "); val a = b.length; b.append(x?.toString() ?: "…"); if (i == at) { b.setSpan(ForegroundColorSpan(C.TEAL), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); b.setSpan(Here(), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
        val z = b.length; b.append(")"); b.setSpan(ForegroundColorSpan(C.TEXT), z, z + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); return b
    }

    /** Petunjuk terakhir; kembali tampil begitu penjelasan kesalahannya tidak berlaku lagi. */
    private var said = ""
    private fun say(t: String) { said = t; if (!error && note.text.toString() != t) { note.setTextColor(C.MUTED); note.text = t } }

    private var fix: FxHint.Fix? = null
    /** Hasil sementara; null = belum ada. [bad] = penjelasan bila rumusnya belum benar; [fix] = perbaikannya, cukup diketuk. */
    fun result(value: String?, bad: String?, problem: Boolean, fix: FxHint.Fix? = null) {
        error = bad != null && problem; this.fix = fix; val text = if (fix != null) "Pakai ${fix.name}" else value
        result.isClickable = fix != null; result.isFocusable = fix != null
        if (bad != null) { note.setTextColor(if (problem) C.ERROR else C.MUTED); note.text = if (fix != null) bad.removeSuffix(". Maksudnya ${fix.name}?") else bad } else say(said)
        if (signFor == READY || signFor == WRONG) { val t = if (error) WRONG else READY; if (signFor != t) { signFor = t; sign.text = t } }
        if (text == null) { if (result.visibility == View.VISIBLE) { if (Motion.on()) result.animate().alpha(0f).setDuration(Motion.FAST).withEndAction { result.visibility = View.GONE }.start() else result.visibility = View.GONE }; return }
        result.animate().cancel(); result.alpha = 1f
        if (fix != null) { result.setTextColor(C.ON_TEAL); result.background = context.rippleBg(100, C.TEAL) }
        else { result.setTextColor(if (bad != null) C.ERROR_T else C.TEAL_DARK); result.background = context.shape(if (bad != null) C.ERROR_C else C.TEAL_SOFT, 100) }
        if (result.visibility != View.VISIBLE) { result.text = text; result.visibility = View.VISIBLE; result.pop(0.86f) } else if (result.text.toString() != text) result.text = text
        result.contentDescription = if (fix != null) "Ganti dengan ${fix.name}" else "Hasil sementara: $text"
    }

    private fun showKeys(move: Boolean) = fill(move) { for (k in keys) chips.addView(k) }

    private fun showWords(list: List<FxDoc>, names: List<Pair<String, String>>, move: Boolean) = fill(move) {
        var n = 0
        fun chip(w: String, sub: String, go: () -> Unit) {
            val t = pool.getOrNull(n) ?: context.tv("", 14f, C.TEXT).apply { gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(260); setPadding(dp(15), 0, dp(15), 0); background = context.rippleBg(100, C.SURFACE); isClickable = true; layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(6) }; springPress(0.95f) }.also { pool.add(it) }
            n++
            t.text = SpannableStringBuilder(w).apply { setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); if (sub.isNotEmpty()) { val a = length; append("  ").append(sub); setSpan(ForegroundColorSpan(C.MUTED), a, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(android.text.style.RelativeSizeSpan(0.88f), a, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
            t.contentDescription = "$w. $sub"; t.setOnClickListener { t.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); go() }; chips.addView(t)
        }
        for ((w, sub) in names) chip(w, sub) { host.insertWord(w) }
        for (d in list) chip(d.name, d.note) { host.insertFunction(d.name) }
    }
    /** Tiap ketikan hanya mengganti isi kapsulnya; berpindah antara tanda dan saran barulah bergerak. */
    private fun fill(move: Boolean, add: () -> Unit) {
        chips.removeAllViews(); chipRoll.scrollTo(0, 0); add()
        if (move && Motion.on() && isShown) { chips.animate().cancel(); chips.alpha = 0f; chips.translationX = dp(14).toFloat(); chips.animate().alpha(1f).translationX(0f).setDuration(Motion.MED).setInterpolator(Motion.ENTER).start() }
    }

    fun reset() { chipsFor = null; fix = null; signFor = ""; error = false; said = ""; note.text = ""; result.visibility = View.GONE }

    companion object {
        private const val READY = "Ketuk centang untuk menyimpan"; private const val WRONG = "Rumusnya belum benar"
        private val KEYS = listOf(Triple(":", ":", "Titik dua, sampai"), Triple(",", ",", "Koma, pemisah isian"), Triple("(", "(", "Kurung buka"), Triple(")", ")", "Kurung tutup"), Triple("\"", "\"", "Tanda kutip"), Triple("$", "$", "Kunci rujukan"),
            Triple("+", "+", "Tambah"), Triple("-", "−", "Kurang"), Triple("*", "×", "Kali"), Triple("/", "÷", "Bagi"), Triple("=", "=", "Sama dengan"), Triple(">", ">", "Lebih dari"), Triple("<", "<", "Kurang dari"), Triple("&", "&", "Gabung teks"), Triple("%", "%", "Persen"), Triple("^", "^", "Pangkat"), Triple("←", "←", "Kursor ke kiri"), Triple("→", "→", "Kursor ke kanan"))
    }
}

/** Isi tengah lembar bawah setinggi [most] yang menyusut saat keyboard tampil, supaya bagian bawahnya tetap terlihat. */
internal fun fitPane(d: Dialog, body: View, pane: View, most: () -> Int) {
    val root = d.window?.decorView ?: return
    root.viewTreeObserver.addOnGlobalLayoutListener {
        val r = android.graphics.Rect(); root.getWindowVisibleDisplayFrame(r); if (body.height == 0) return@addOnGlobalLayoutListener
        val want = min(most(), max(root.context.dp(132), r.height() - (body.height - pane.height) - root.context.dp(8)))
        if (want != pane.layoutParams.height) { pane.layoutParams.height = want; pane.requestLayout() }
    }
}

/** Daftar semua fungsi: hitungan cepat untuk sel terpilih, pencarian, kelompok, dan rincian tiap fungsi. */
internal class SheetFxSheet(private val act: AppCompatActivity, private val cell: String, private val quick: List<Quick>, private val onQuick: (Quick) -> Unit, private val onPick: (String) -> Unit) {
    /** Hitungan siap pakai: [formula] sudah lengkap, [value] = hasilnya sekarang. */
    class Quick(val label: String, val value: String, val formula: String)

    private lateinit var pane: FrameLayout
    private lateinit var list: RecyclerView
    private var rows: List<FxDoc> = emptyList()
    private var group: Char? = null
    private var recent = false
    private var word = ""
    private var out: () -> Unit = {}
    private val used = SheetSettings.recentFx(act).mapNotNull { FxCatalog.of(it) }
    private var back: (() -> Unit)? = null

    fun show() {
        lateinit var body: LinearLayout
        val h = min((act.resources.displayMetrics.heightPixels * 0.46f).toInt(), act.dp(430))
        val d = act.sheet { b, dismiss ->
            body = b; out = dismiss
            act.sheetHeader(b, R.drawable.ic_fx, C.TEAL, C.TEAL_BG, "Rumus", "Untuk sel $cell", dismiss)
            val top = act.vbox(); b.add(top)
            if (quick.isNotEmpty()) {
                val r = act.hbox().apply { setPadding(act.dp(20), 0, act.dp(12), 0) }
                for (q in quick) r.addView(act.vbox().apply {
                    background = act.rippleBg(18, C.SURFACE); setPadding(act.dp(14), act.dp(9), act.dp(14), act.dp(10)); isClickable = true; isFocusable = true; contentDescription = "${q.label} ${q.value}, sisipkan ${q.formula}"; minimumWidth = act.dp(92)
                    add(act.tv(q.label, 12.5f, C.MUTED)); add(act.tv(q.value, 16f, C.TEXT, true).apply { maxLines = 1 }, top = 1); setOnClickListener { dismiss(); onQuick(q) }; springPress(0.95f)
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = act.dp(8) })
                top.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(r) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dp(12) })
            }
            val find = act.field("Cari: jumlah, rata-rata, tanggal…").apply { textSize = 15f; setSingleLine(); minHeight = act.dp(46); setPadding(act.dp(14), act.dp(8), act.dp(14), act.dp(8)); leadingIcon(R.drawable.ic_search, C.MUTED, 17); imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
            top.addView(find, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dp(20), 0, act.dp(20), act.dp(10)) })
            val gr = act.hbox().apply { setPadding(act.dp(20), 0, act.dp(12), 0) }; val chips = ArrayList<Pair<TextView, () -> Boolean>>()
            fun paint() { for ((t, on) in chips) { val o = on(); t.isSelected = o; t.background = act.rippleBg(100, if (o) C.TEAL else C.SURFACE); t.setTextColor(if (o) C.ON_TEAL else C.TEXT) } }
            fun chip(w: String, on: () -> Boolean, go: () -> Unit) { val t = act.tv(w, 13.5f, C.TEXT, true).apply { gravity = Gravity.CENTER; minHeight = act.dp(38); setPadding(act.dp(14), 0, act.dp(14), 0); isClickable = true; isFocusable = true; setOnClickListener { go(); if (word.isNotEmpty()) find.setText("") else refill(true); paint(); boing(0.92f) }; springPress(0.94f) }; chips.add(t to on); gr.addView(t, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = act.dp(8) }) }
            // mencari selalu di semua fungsi: selama ada yang dicari tidak ada kelompok yang terpilih
            chip("Sering dipakai", { word.isBlank() && group == null && !recent }) { group = null; recent = false }
            if (used.isNotEmpty()) chip("Terakhir", { word.isBlank() && recent }) { recent = true; group = null }
            for ((g, w) in FxCatalog.GROUPS) chip(w, { word.isBlank() && group == g }) { group = g; recent = false }
            paint(); top.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(gr) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dp(6) })
            pane = FrameLayout(act); b.addView(pane, LinearLayout.LayoutParams(-1, h))
            rows = FxCatalog.search("")
            list = RecyclerView(act).apply { layoutManager = LinearLayoutManager(act); adapter = Rows(); setHasFixedSize(true); itemAnimator = null; clipToPadding = false; setPadding(0, 0, 0, act.dp(18)); overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS; ownScroll() }
            pane.addView(list, FrameLayout.LayoutParams(-1, -1))
            val none = act.tv("", 14f, C.MUTED).apply { gravity = Gravity.CENTER; setPadding(act.dp(28), act.dp(30), act.dp(28), 0) }; pane.addView(none, FrameLayout.LayoutParams(-1, -2))
            find.onText { val was = word.isBlank(); word = it; if (it.isBlank() != was) paint(); back?.invoke(); refill(it.isBlank() != was); none.text = if (rows.isEmpty()) "Tidak ada fungsi untuk “${it.trim()}”." else "" }
        }
        fitPane(d, body, pane) { h }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun refill(move: Boolean) {
        rows = if (recent && word.isBlank()) used else FxCatalog.search(word, group.takeIf { word.isBlank() }); list.adapter!!.notifyDataSetChanged(); list.scrollToPosition(0)
        if (move && Motion.on()) list.shiftIn(dyDp = 10, duration = Motion.MED)
    }

    private class Cell(v: View, val name: TextView, val note: TextView) : RecyclerView.ViewHolder(v)
    private inner class Rows : RecyclerView.Adapter<Cell>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Cell {
            val b = act.hbox().apply { layoutParams = RecyclerView.LayoutParams(-1, -2); setPadding(act.dp(20), act.dp(8), act.dp(8), act.dp(8)); background = act.rippleBg(0); isClickable = true; isFocusable = true }
            val t = act.vbox(); val n = act.tv("", 15f, C.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }; val s = act.tv("", 13f, C.MUTED).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
            t.add(n); t.add(s, top = 1); b.add(t, w = 0, weight = 1f)
            val i = act.icon(R.drawable.ic_chev, C.MUTED, 20).apply { scaleType = ImageView.ScaleType.CENTER; background = act.rippleBg(100); isClickable = true }; b.addView(i, LinearLayout.LayoutParams(act.dp(46), act.dp(46)))
            val c = Cell(b, n, s)
            b.setOnClickListener { rows.getOrNull(c.bindingAdapterPosition)?.let { use(it) } }; i.setOnClickListener { rows.getOrNull(c.bindingAdapterPosition)?.let { detail(it) } }
            return c
        }
        override fun onBindViewHolder(h: Cell, i: Int) {
            val d = rows[i]; h.note.text = d.note
            h.name.text = SpannableStringBuilder(d.signature()).apply { setSpan(StyleSpan(Typeface.BOLD), 0, d.name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(ForegroundColorSpan(C.TEAL), 0, d.name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            h.itemView.contentDescription = "${d.name}. ${d.note}"; (h.itemView as ViewGroup).getChildAt(1).contentDescription = "Rincian ${d.name}"
        }
    }

    private fun use(d: FxDoc) { SheetSettings.addRecentFx(act, d.name); out(); onPick(d.name) }

    /** Rincian satu fungsi masuk dari kanan, menutupi daftarnya; "Kembali" mengembalikannya. */
    private fun detail(d: FxDoc) {
        val roll = PaneScroll(act).apply { setBackgroundColor(if (C.dark) 0xFF121214.toInt() else C.BG); isClickable = true }; val v = act.vbox().apply { setPadding(act.dp(20), act.dp(4), act.dp(20), act.dp(20)) }; roll.addView(v)
        val head = act.hbox(); head.addView(act.iconBtn(R.drawable.ic_back, "Kembali ke daftar", C.TEXT, 20) { back?.invoke() }.apply { background = act.rippleBg(100, C.SURFACE) }, LinearLayout.LayoutParams(act.dp(44), act.dp(44)))
        head.add(act.headingTv(d.name, 21f), w = 0, weight = 1f, side = 12); v.add(head)
        v.add(act.tv(d.note, 15f, C.TEXT), top = 10)
        if (d.args.isNotEmpty()) {
            val box = act.vbox().apply { background = act.shape(C.SURFACE, 18); setPadding(act.dp(16), act.dp(6), act.dp(16), act.dp(6)) }
            for ((i, a) in d.args.withIndex()) box.add(act.hbox().apply { minimumHeight = act.dp(40); add(act.tv("${i + 1}", 13f, C.TEAL, true), w = act.dp(24)); add(act.tv(a.label, 15f, C.TEXT), w = 0, weight = 1f); add(act.tv(if (a.optional) "boleh kosong" else "wajib", 12.5f, C.MUTED), w = -2) })
            v.add(box, top = 14); if (d.endless) v.add(act.tv("Isian terakhir boleh diulang sebanyak yang diperlukan.", 12.5f, C.MUTED), top = 6)
        }
        if (d.sample.isNotEmpty()) { v.add(act.tv("Contoh", 13f, C.MUTED, true), top = 16); v.add(act.tv(d.sample, 14f, C.TEXT).apply { typeface = Typeface.MONOSPACE; background = act.shape(C.SURFACE, 14); setPadding(act.dp(14), act.dp(11), act.dp(14), act.dp(11)); setTextIsSelectable(true) }, top = 6) }
        v.add(act.btn("Sisipkan ${d.name}", true, C.TEAL) { use(d) }, top = 18)
        pane.addView(roll, FrameLayout.LayoutParams(-1, -1))
        fun away() { back = null; if (!Motion.on()) { pane.removeView(roll); return }; roll.animate().translationX(roll.width.toFloat()).setDuration(Motion.MED).setInterpolator(Motion.EXIT).withEndAction { pane.removeView(roll) }.start(); list.animate().translationX(0f).setDuration(Motion.MED).setInterpolator(Motion.STANDARD).start() }
        back = { away() }
        if (Motion.on()) { roll.translationX = pane.width.toFloat(); roll.animate().translationX(0f).setDuration(Motion.SLOW).setInterpolator(Motion.ENTER).start(); list.animate().translationX(-pane.width * 0.22f).setDuration(Motion.SLOW).setInterpolator(Motion.ENTER).start() }
    }
}
