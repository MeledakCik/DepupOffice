package cloud.depup.office

import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lacak perubahan di layar editor Word: sakelarnya, tampilan coretannya, bilah tinjauan yang berpindah dari satu perubahan
 * ke perubahan berikutnya, dan daftarnya. Tanda di teksnya sendiri dibuat [ParaEdit] lewat [RevRules]; menerima dan menolak
 * dikerjakan [Revs]. Semuanya lewat [DocEditorActivity.command], jadi bisa diurungkan.
 */
internal class DocRevUi(private val a: DocEditorActivity) {
    private val main = Handler(Looper.getMainLooper())
    var view = RevView.ALL; private set
    /** Ketikan berikutnya dilacak. */
    val on: Boolean get() = a.tracks && view != RevView.ORIGINAL
    val locked: Boolean get() = view == RevView.ORIGINAL
    /** Perintah yang sedang berjalan memutuskan perubahan, bukan membuatnya. */
    private var deciding = false

    // ---- penulis & warna

    private var last: Rev? = null
    fun me(): Rev { val n = a.marks.authorName(); val t = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:00'Z'", Locale.US).format(Date()); last?.let { if (it.author == n && it.date == t) return it }; return Rev(n, t).also { last = it } }
    fun ink(r: Rev): Int = a.marks.tone(r.author)

    fun hides(f: CharFmt): Boolean = when (view) { RevView.FINAL -> f.del != null; RevView.ORIGINAL -> f.ins != null; else -> false }
    /** Paragraf yang seluruhnya tidak ada di tampilan sekarang. */
    fun hides(p: EPara): Boolean = when (view) {
        RevView.FINAL -> p.erased
        RevView.ORIGINAL -> p.markIns != null && !p.hasObject && p.images.all { it.ins != null } && (p.text.isEmpty() || p.fmts.all { it.ins != null })
        else -> false
    }
    /** Baris, kolom, gambar, atau ganti halaman bertanda [ins] dan [del] tidak ada di tampilan sekarang. */
    fun hides(ins: Rev?, del: Rev?): Boolean = view == RevView.FINAL && del != null || view == RevView.ORIGINAL && ins != null
    /** Blok ini (bukan paragraf) memuat tanda perubahan pada susunannya. */
    fun traced(b: EBlock): Boolean = when (b) { is ETable -> b.rows.any { r -> r.ins != null || r.del != null || r.cells.any { it.ins != null || it.del != null } }; is EImage -> b.ins != null || b.del != null; is EBreak -> b.ins != null || b.del != null; else -> false }

    // =========================================================================================
    // Sakelar & tampilan
    // =========================================================================================

    fun toggle() {
        if (a.tracks && a.book.trackingForced) { guarded { set(false) }; return }
        if (!a.tracks && !a.marks.named) { name(); return }
        set(!a.tracks)
    }
    private fun set(on: Boolean) {
        a.endTypingNow(); a.book.tracking = on; if (on && view == RevView.ORIGINAL) show(RevView.ALL)
        a.touch(); a.refreshRibbon(); refresh()
        a.toast(if (on) "Perubahan dilacak. Yang diketik dan dihapus diberi tanda sampai diterima." else "Pelacakan berhenti. Tanda yang sudah ada tetap di dokumen.")
    }
    /**
     * Berkas yang pemiliknya hanya mengizinkan perubahan terlacak: menghentikan pelacakan, menerima, dan menolak menunggu
     * proteksinya dibuka. [go] jalan sesudah itu, atau langsung bila berkasnya tidak dilindungi.
     */
    private fun guarded(go: () -> Unit) {
        if (!a.book.trackingForced) { go(); return }
        val lock = a.book.lock?.takeIf { it.hasPassword }
        a.sheet { body, dismiss ->
            a.sheetHeader(body, R.drawable.ic_lock, C.ACCENT, C.BLUE_BG, "Dokumen dilindungi", "Pemiliknya meminta setiap ubahan dilacak", dismiss)
            val say = a.tv(if (lock != null) "Masukkan password pemiliknya untuk menerima, menolak, atau berhenti melacak. Tanpa itu kamu tetap bisa menyunting, dan setiap ubahanmu ditandai." else "Proteksinya tanpa password. Buka bila kamu memang berhak memutuskan perubahannya.", 14f, C.MUTED)
            val f = lock?.let { a.field("Password").apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD } }
            fun open() { a.book.freeTracking(); dismiss(); a.refreshRibbon(); go() }
            val b = a.btn("Buka proteksi", true, C.ACCENT, R.drawable.ic_lock) {}
            b.setOnClickListener {
                if (lock == null) { open(); return@setOnClickListener }
                val pw = f!!.text.toString(); if (pw.isEmpty()) { f.boing(0.98f); return@setOnClickListener }
                b.isEnabled = false; b.alpha = 0.6f
                Thread { val ok = lock.check(pw); main.post { if (a.isFinishing) return@post; b.isEnabled = true; b.alpha = 1f; if (ok) open() else { say.text = "Password salah. Coba lagi."; say.setTextColor(C.ERROR); f.text?.clear() } } }.start()
            }
            body.add(a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)); add(say); f?.let { add(it, top = 12) }; add(b, top = 14) })
        }
    }

    /** Pertama kali melacak: nama yang akan tercatat di setiap perubahan. */
    private fun name() = a.sheet { body, dismiss ->
        a.sheetHeader(body, R.drawable.ic_track, C.ACCENT, C.BLUE_BG, "Lacak perubahan", "Rekanmu melihat siapa yang mengubah apa", dismiss)
        val (row, get) = a.marks.authorRow("Nama kamu di setiap perubahan")
        body.add(a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)); add(row); add(a.btn("Mulai melacak", true, C.ACCENT, R.drawable.ic_track) { get(); dismiss(); set(true) }, top = 14) })
    }

    fun options() { var name: () -> String = { "" }; val d = a.sheet { body, dismiss -> name = options(body, dismiss) }; d.setOnDismissListener { name() } }
    private fun options(body: LinearLayout, dismiss: () -> Unit): () -> String {
        a.sheetHeader(body, R.drawable.ic_track, C.ACCENT, C.BLUE_BG, "Lacak perubahan", if (count > 0) "$count perubahan belum diputuskan" else "Belum ada perubahan yang ditandai", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        if (a.book.trackingForced) pad.add(a.tv("Pemilik dokumen ini meminta setiap ubahan dilacak, jadi pelacakannya selalu menyala.", 14f, C.MUTED))
        else pad.add(a.switchRow("Lacak perubahan", "Yang diketik dan dihapus ditandai sampai diterima", a.tracks) { x -> if (x != a.tracks) set(x) })
        pad.add(a.tv("Tampilan", 13f, C.MUTED, true), top = 16)
        val rows = ArrayList<View>()
        for (v in RevView.entries) {
            val tick = a.icon(R.drawable.ic_check, C.ACCENT, 20).apply { alpha = if (v == view) 1f else 0f }
            val r = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = a.dp(60); setPadding(a.dp(16), a.dp(8), a.dp(14), a.dp(8)); background = a.rippleBg(16, if (v == view) C.BLUE_BG else C.SURFACE)
                add(a.vbox().apply { add(a.tv(v.label, 15f, C.TEXT, true)); add(a.tv(v.note, 13f, C.MUTED), top = 1) }, w = 0, weight = 1f); add(tick, w = a.dp(22), h = a.dp(22), side = 8)
                contentDescription = "${v.label}. ${v.note}" + if (v == view) ". Dipakai sekarang" else ""; springPress(0.985f)
                setOnClickListener { haptic(this); show(v); dismiss() }
            }
            rows.add(r); pad.add(r, top = 6)
        }
        val (who, get) = a.marks.authorRow("Nama kamu di setiap perubahan"); pad.add(who, top = 14); body.add(pad)
        return get
    }

    fun show(v: RevView) {
        if (v == view) return
        a.endTypingNow(); a.syncAll(); view = v; if (v != RevView.ALL) close()
        a.restyleAll(); refresh()
        if (v == RevView.ORIGINAL) a.hideKeys()
    }

    private var refusedAt = 0L
    fun refuse() { val t = android.os.SystemClock.uptimeMillis(); if (t - refusedAt > 2500) { refusedAt = t; a.toast("Naskah asli hanya untuk dibaca. Pilih “Semua coretan” untuk menyunting.") } }

    // =========================================================================================
    // Garis di margin, jumlahnya, dan kapsul di bilah status
    // =========================================================================================

    var count = 0; private set
    /** Dokumen utama memuat perubahan terlacak (dihitung [refresh]). */
    val any get() = count > 0
    private val soon = Runnable { refresh() }
    fun refreshSoon() { main.removeCallbacks(soon); main.postDelayed(soon, 220) }

    fun refresh() {
        main.removeCallbacks(soon); if (a.isFinishing) return
        val box = a.homeBox ?: return; val bars = ArrayList<View>(); var some = false
        for ((p, r) in a.homeRows) {
            val rev = r.editor.revised || p.markIns != null || p.markDel != null || p.pfWas != null || p.brkIns != null || p.brkDel != null || p.images.any { it.ins != null || it.del != null }
            val gone = rev && hides(p); if ((r.root.visibility == View.GONE) != gone) { r.root.visibility = if (gone) View.GONE else View.VISIBLE }
            if (!rev) continue; some = true; if (gone) continue
            var v: View = r.root; while (v.parent !== box) v = v.parent as? View ?: break; if (v.parent === box) bars.add(v)
        }
        for ((_, v) in a.homeBlocks) { some = true; if (v.visibility != View.GONE) bars.add(v) }
        box.setBars(bars)
        count = if (some || stories().isNotEmpty()) items().size else 0
        a.trackPill(); if (!some && bar != null && !a.stage.isKop) finished()
    }
    /** Isi kop dan kaki yang memuat perubahan. */
    private fun stories(): List<DocxDocument> = a.book.kop.used.mapNotNull { a.book.story(it) }.filter { d -> d.allParas().any { it.revised } }

    /** Keterangan singkat keadaannya; null = tidak perlu ditampilkan. */
    fun pill(): Pair<Int, String>? = if (view != RevView.ALL) R.drawable.ic_eye to view.label else if (count > 0) R.drawable.ic_track to "$count perubahan" else if (a.tracks) R.drawable.ic_track to "Dilacak" else null

    private class Item(val doc: DocxDocument, val r: RevItem)
    private fun items(): List<Item> { a.syncAll(); return Revs.of(a.book.body, a.book).map { Item(a.book, it) } + stories().flatMap { d -> Revs.of(d.body, d).map { Item(d, it) } } }

    // =========================================================================================
    // Terima & tolak
    // =========================================================================================

    private fun settle(l: List<Item>, accept: Boolean, then: () -> Unit = {}) { if (l.isNotEmpty()) guarded { settled(l, accept); then() } }
    private fun settled(l: List<Item>, accept: Boolean) {
        val here = l.singleOrNull()?.r?.at
        a.command {
            deciding = true
            try {
                for ((d, g) in l.groupBy { it.doc }) { val go = { Revs.settle(d.body, g.map { it.r }, accept) }; if (d === a.book) a.settling(go) else { go(); a.kop.reflow() } }
            } finally { deciding = false }
        }
        refresh()
        // teks yang tetap ada berkedip sebentar, supaya terlihat apa yang baru diputuskan
        val x = l.singleOrNull()?.r ?: return
        if (here != null && a.editorOf(here.first) != null) for (q in x.parts) { val e = q.p?.let { a.editorOf(it) } ?: continue; if (q.letters && q.from < e.length() && (x.kind != RevItem.Kind.DEL || !accept) && (x.kind != RevItem.Kind.INS || accept)) e.flash(q.from, minOf(q.to, e.length())) }
    }

    /** Terima atau tolak semuanya sekaligus, satu langkah urungkan. */
    private fun all(accept: Boolean) = guarded { every(accept) }
    private fun every(accept: Boolean) {
        val l = items(); val form = accept && a.book.restForm; if (l.isEmpty() && !form) return; close()
        // yang tadinya berlapis (tambahan yang dicoret orang lain) selesai dalam beberapa putaran
        a.command {
            deciding = true; if (accept) a.book.flat = true
            try {
                fun rest(d: DocxDocument, first: List<RevItem>): Revs.Done { var sum = Revs.Done(emptySet(), emptySet()); var left = first; var n = 0; while (left.isNotEmpty() && n++ < 6) { sum += Revs.settle(d.body, left, accept); left = Revs.of(d.body, d) }; return sum }
                val by = l.groupBy({ it.doc }, { it.r }); a.settling { rest(a.book, by[a.book].orEmpty()) }
                for ((d, g) in by) if (d !== a.book) rest(d, g); a.kop.reflow()
            } finally { deciding = false }
        }
        refresh(); a.toast("${if (l.isEmpty()) "Perubahan format" else "${l.size} perubahan"} ${if (accept) "diterima" else "ditolak"}. Ketuk panah Urungkan untuk mengembalikan.")
    }

    /** Tindakan untuk huruf ke-[k] yang diketuk. */
    fun tapItems(ed: ParaEdit, k: Int, close: (() -> Unit) -> () -> Unit): List<SelectionGlass.Item> {
        if (view != RevView.ALL || a.stage.isKop || ed.fmtAt(k)?.tracked != true) return emptyList()
        fun one(go: (Item) -> Unit): () -> Unit = close { items().firstOrNull { it.r.has(ed.para, k) }?.let(go) }
        return listOf(SelectionGlass.Item("Terima", one { settle(listOf(it), true) }, R.drawable.ic_check), SelectionGlass.Item("Tolak", one { settle(listOf(it), false) }, R.drawable.ic_close), SelectionGlass.Item("Rincian", one { open(it) }, R.drawable.ic_track))
    }
    /** "Terima" dan "Tolak" untuk yang bukan huruf (gambar, ganti halaman) bertanda [ins] dan [del]; [hit] mengenali bagiannya. */
    fun acts(ins: Rev?, del: Rev?, hit: (RevItem.Part) -> Boolean): List<Pair<String, () -> Unit>> {
        if (ins == null && del == null || view != RevView.ALL || a.stage.isKop) return emptyList()
        fun one(yes: Boolean): () -> Unit = { items().firstOrNull { x -> x.r.parts.any(hit) }?.let { settle(listOf(it), yes) } }
        return listOf("Terima" to one(true), "Tolak" to one(false))
    }
    /** Seleksi yang memuat perubahan bisa diputuskan sekaligus. */
    fun selectionItems(ed: ParaEdit, close: (() -> Unit) -> () -> Unit): List<SelectionGlass.Item> {
        if (view != RevView.ALL || a.stage.isKop) return emptyList(); val s = minOf(ed.selectionStart, ed.selectionEnd); val e = maxOf(ed.selectionStart, ed.selectionEnd)
        val f = if (ed.revised) ed.readFmts() else return emptyList(); if ((s until minOf(e, f.size)).none { f[it].tracked }) return emptyList()
        fun some(yes: Boolean): () -> Unit = close { settle(items().filter { x -> x.r.parts.any { it.p === ed.para && it.letters && it.from < e && it.to > s } }, yes) }
        return listOf(SelectionGlass.Item("Terima", some(true), R.drawable.ic_check), SelectionGlass.Item("Tolak", some(false), R.drawable.ic_close))
    }
    /** Tindakan paragraf untuk pembaca layar. */
    fun spoken(ed: ParaEdit): List<Pair<String, () -> Unit>> = if (view != RevView.ALL || a.stage.isKop || !ed.revised) emptyList() else { val l = items().filter { x -> x.r.parts.any { it.p === ed.para } }; l.take(12).flatMap { x -> val w = say(x.r); listOf("Terima: $w" to { settle(listOf(x), true) }, "Tolak: $w" to { settle(listOf(x), false) }) } }

    // =========================================================================================
    // Perubahan format & blok baru oleh satu perintah
    // =========================================================================================

    /** Perintah yang baru selesai mengubah isi dokumen tanpa meninggalkan jejak. */
    fun untraced(was: DocEditorActivity.Snap): Boolean { if (deciding) return false; a.syncAll(); val me = me(); return a.doc.page != was.page || Revs.core(a.doc.body, me) != Revs.core(was.body, me) }

    /** Perintah yang baru selesai dijalankan dicatat; [was] = isi beku dokumen sebelum perintahnya. */
    fun stamp(was: List<EBlock>) {
        if (!on || deciding) return
        val me = me(); val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()); val pairs = ArrayList<Pair<EPara, EPara>>()
        fun pair(f: EPara) { val p = f.src as? EPara ?: return; seen.add(p); pairs.add(p to f) }
        for (b in was) when (b) { is EPara -> pair(b); is ETable -> { b.src?.let { seen.add(it) }; for (r in b.rows) for (c in r.cells) c.paras.forEach(::pair) }; else -> b.src?.let { seen.add(it) } }
        a.syncAll()
        for ((p, f) in pairs) {
            if (p.sameAs(f) || !a.hasRow(p)) continue
            if (p.pf != f.pf && p.pfWas == f.pfWas && !(p.markIns != null && me.by(p.markIns))) p.pfWas = (p.pfWas ?: ParaRev(me, f.pf)).takeIf { it.old != p.pf }
            if (p.text == f.text && p.fmts !== f.fmts && p.fmts.size == f.fmts.size) {
                val n = Array(p.fmts.size) { k -> val o = f.fmts[k]; val x = p.fmts[k]; if (x.was == o.was && x.ins == o.ins && x.del == null) RevRules.restyle(o, x, me) else x }
                if (!n.contentEquals(p.fmts)) { p.fmts = n; a.editorOf(p)?.restyle(n) }
            }
        }
        for (b in a.doc.body) when (b) {
            is EPara -> if (b !in seen && b.markIns == null) { b.markIns = me; a.editorOf(b)?.invalidate() }
            is ETable -> { val fresh = b !in seen; for (r in b.rows) if (fresh && r.ins == null) { r.ins = me; for (c in r.cells) for (p in c.paras) if (p.markIns == null && c.paras.size > 1) p.markIns = me } }
            else -> {}
        }
    }

    // =========================================================================================
    // Bilah tinjauan: satu perubahan demi satu
    // =========================================================================================

    private var bar: LinearLayout? = null
    private var cur: Item? = null
    private lateinit var info: LinearLayout
    private val back = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() { close() } }
    private var hooked = false
    /** Bilah bawah berganti tinggi atau menghilang: bilah tinjauannya ikut. */
    private val follow = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> main.post { relay() } }

    /** Tinjau mulai dari [x], atau dari perubahan pertama sesudah kursor. */
    private fun open(x: Item? = null) {
        if (view != RevView.ALL) show(RevView.ALL)
        a.hideKeys(); val l = items(); if (l.isEmpty()) { a.toast("Tidak ada perubahan yang belum diputuskan."); return }
        val at = if (x != null) l.indexOfFirst { same(it, x) }.coerceAtLeast(0) else near(l)
        if (bar == null) build(); go(l, at, 0)
    }
    private fun same(p: Item, q: Item) = p.r.kind == q.r.kind && p.r.parts.size == q.r.parts.size && p.r.parts.zip(q.r.parts).all { (u, v) -> u.same(v) }
    private fun near(l: List<Item>): Int { val e = a.cur()?.para ?: return 0; val ps = a.book.allParas(); val k = ps.indexOf(e); if (k < 0) return 0; val o = java.util.IdentityHashMap<EPara, Int>(); ps.forEachIndexed { i, p -> o[p] = i }; return l.indexOfFirst { (it.r.at?.first?.let { p -> o[p] } ?: -1) >= k }.coerceAtLeast(0) }

    private fun build() {
        if (!hooked) { hooked = true; a.onBackPressedDispatcher.addCallback(a, back) }; back.isEnabled = true
        info = a.vbox()
        fun round(icon: Int, w: String, go: () -> Unit) = a.iconBtn(icon, w, C.TEXT, 20) { go() }.apply { background = a.rippleBg(100, C.SURFACE2); springPress(0.92f) }
        val b = a.vbox().apply {
            background = a.raised(C.SURFACE, 24, 8f); setPadding(a.dp(16), a.dp(14), a.dp(12), a.dp(12)); isClickable = true
            add(info)
            add(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                add(round(R.drawable.ic_up, "Perubahan sebelumnya") { step(-1) }, w = a.dp(44), h = a.dp(44)); add(round(R.drawable.ic_down, "Perubahan berikutnya") { step(1) }, w = a.dp(44), h = a.dp(44), side = 6)
                add(a.btn("Tolak", false, C.ERROR) { decide(false) }, w = 0, weight = 1f, side = 10); addLast(a.btn("Terima", true, C.ACCENT) { decide(true) }, 8, weight = 1f)
            }, top = 12)
        }
        a.lowBar?.addOnLayoutChangeListener(follow)
        bar = b; a.docArea.addView(b, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { leftMargin = a.dp(10); rightMargin = a.dp(10); bottomMargin = a.lowInset() + a.dp(10) })
        if (Motion.on()) { b.alpha = 0f; b.translationY = a.dp(56).toFloat(); b.animate().alpha(1f).translationY(0f).setDuration(Motion.SPRING_SOFT_MS).setInterpolator(Motion.SPRING_SOFT).start() }
    }

    private fun go(l: List<Item>, k: Int, dir: Int) {
        val x = l[k]; cur = x
        fun fill() { info.removeAllViews(); info.add(head(x, side = "${k + 1} dari ${l.size}")) }
        if (dir == 0 || !Motion.on()) fill() else info.swapContent(dir * Motion.SHIFT_DP, 0) { fill() }
        a.docArea.announceForAccessibility("Perubahan ${k + 1} dari ${l.size}. ${say(x.r)}")
        x.r.parts.firstNotNullOfOrNull { it.block }?.let { b -> a.homeBlocks.firstOrNull { it.first === b }?.let { a.bring(it.second, 0f, 0.3f) {} }; return }
        val (p, at) = x.r.at ?: return; val e = a.editorOf(p) ?: return
        val ln = e.layout?.let { it.getLineTop(it.getLineForOffset(at.coerceIn(0, e.length()))) } ?: 0
        a.bring(e, ln.toFloat(), 0.3f) { for (q in x.r.parts) q.p?.let { a.editorOf(it) }?.let { v -> if (q.to > q.from) v.flash(q.from, q.to) } }
    }
    private fun step(d: Int) { val l = items(); if (l.isEmpty()) { finished(); return }; val i = cur?.let { c -> l.indexOfFirst { same(it, c) } } ?: -1; go(l, ((if (i < 0) 0 else i + d) + l.size) % l.size, d) }
    private fun decide(accept: Boolean) {
        val x = cur ?: return; val i = items().indexOfFirst { same(it, x) }; if (i < 0) { step(1); return }
        settle(listOf(x), accept) { val l = items(); if (l.isEmpty()) finished() else go(l, i.coerceAtMost(l.size - 1), 1) }
    }
    /** Semua sudah diputuskan: ucapan singkat, lalu bilahnya pergi. */
    private fun finished() {
        val b = bar ?: return; cur = null; val say = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; minimumHeight = a.dp(72); add(a.icon(R.drawable.ic_check_ok, C.SUCCESS_T, 24).also { it.boing(0.6f, 60) }, w = a.dp(24), h = a.dp(24)); add(a.tv("Semua perubahan sudah diputuskan", 15f, C.TEXT, true), w = WRAP, side = 10) }
        b.removeAllViews(); b.addView(say, LinearLayout.LayoutParams(MATCH, WRAP)); a.docArea.announceForAccessibility("Semua perubahan sudah diputuskan"); main.postDelayed({ if (bar === b) close() }, 1700)
    }
    fun close() {
        val b = bar ?: return; bar = null; cur = null; back.isEnabled = false; a.lowBar?.removeOnLayoutChangeListener(follow); val host = b.parent as? ViewGroup ?: return
        if (!Motion.on()) { host.removeView(b); return }
        b.animate().alpha(0f).translationY(a.dp(40).toFloat()).setDuration(Motion.FAST + 40L).setInterpolator(Motion.EXIT).withEndAction { host.removeView(b) }.start()
    }
    private fun relay() { bar?.let { b -> val m = a.lowInset() + a.dp(10); val lp = b.layoutParams as? FrameLayout.LayoutParams ?: return; if (lp.bottomMargin != m) { lp.bottomMargin = m; b.layoutParams = lp } } }
    fun review() = open()

    // ---- kata-kata satu perubahan

    private fun who(r: Rev) = r.author.ifBlank { "Tanpa nama" }
    private fun cut(s: String, n: Int = 160) = s.replace('\n', ' ').replace(NOTE_CHAR.toString(), "").trim().let { if (it.length > n) it.take(n - 1) + "…" else it }
    private fun say(x: RevItem): String = "${x.kind.label} oleh ${who(x.rev)}. " + when (x.kind) { RevItem.Kind.SWAP -> "${cut(x.text, 80)} menjadi ${cut(x.more, 80)}"; RevItem.Kind.LOOK, RevItem.Kind.PARA -> "${x.more}: ${cut(x.text, 80)}"; else -> if (x.text == "¶") "batas paragraf" else cut(x.text, 80).ifEmpty { if (x.kind.name.startsWith("ROW") || x.columns) "kosong" else "" } }
    /** Isinya dengan coretan dan garis bawah seperti di halamannya. */
    private fun quote(x: RevItem, tone: Int): CharSequence {
        val sb = SpannableStringBuilder()
        fun put(t: String, vararg s: Any) { val i = sb.length; sb.append(t); for (q in s) sb.setSpan(q, i, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val t = cut(x.text).ifEmpty { if (x.columns || x.kind.name.startsWith("ROW")) "Tanpa isi" else "spasi" }; val dark = if (C.dark) mix(tone, 0xFFFFFFFF.toInt(), 0.45f) else tone
        when (x.kind) {
            RevItem.Kind.SWAP -> { put(t, StrikethroughSpan(), ForegroundColorSpan(dark)); put("  "); put(cut(x.more).ifEmpty { "spasi" }, UnderlineSpan(), ForegroundColorSpan(dark)) }
            RevItem.Kind.DEL, RevItem.Kind.ROW_DEL, RevItem.Kind.COL_DEL -> if (x.text == "¶") put("Batas paragraf: menyatu dengan paragraf sesudahnya") else put(t, StrikethroughSpan(), ForegroundColorSpan(dark))
            RevItem.Kind.INS, RevItem.Kind.ROW_INS, RevItem.Kind.COL_INS, RevItem.Kind.MOVE -> if (x.text == "¶") put("Batas paragraf baru") else put(t, UnderlineSpan(), ForegroundColorSpan(dark))
            RevItem.Kind.LOOK, RevItem.Kind.PARA -> { put(x.more.replaceFirstChar { it.uppercase() }); if (x.text.isNotBlank()) put(" · $t", ForegroundColorSpan(C.MUTED)) }
            RevItem.Kind.BRK_INS, RevItem.Kind.BRK_DEL -> put(if (x.cuts) "Isi sesudahnya menyambung di halaman yang sama" else "Isi sesudahnya mulai di halaman baru")
            else -> put(x.text.ifBlank { "Gambar" })
        }
        return sb
    }
    private fun mix(p: Int, q: Int, f: Float): Int {
        fun c(s: Int) = (((p ushr s) and 255) * (1 - f) + ((q ushr s) and 255) * f).toInt()
        return (0xFF shl 24) or (c(16) shl 16) or (c(8) shl 8) or c(0)
    }
    private fun head(x: Item, lines: Int = 3, side: String = ""): LinearLayout = LinearLayout(a).apply {
        val tone = ink(x.r.rev); orientation = LinearLayout.HORIZONTAL
        add(a.commentAvatar(CommentTones.initials(who(x.r.rev)), tone, 34), w = a.dp(34), h = a.dp(34))
        addLast(a.vbox().apply {
            val top = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.add(a.tv(listOf(who(x.r.rev), x.r.kind.label, commentWhen(x.r.rev.date), if (x.doc === a.book) "" else if (x.doc.isFoot) "Kaki halaman" else "Kop halaman").filter { it.isNotEmpty() }.joinToString(" · "), 12f, C.MUTED).apply { maxLines = if (side.isEmpty()) 2 else 1; ellipsize = TextUtils.TruncateAt.END }, w = 0, weight = 1f)
            if (side.isNotEmpty()) top.add(a.tv(side, 12f, C.TEXT, true), w = WRAP, side = 8); add(top)
            add(a.tv("", 15f, C.TEXT).apply { text = quote(x.r, tone); maxLines = lines; ellipsize = TextUtils.TruncateAt.END }, top = 2)
        }, 12, weight = 1f)
    }

    // =========================================================================================
    // Daftar perubahan
    // =========================================================================================

    fun list() {
        a.endTypingNow(); val l = items()
        a.sheet { body, dismiss ->
            val people = l.map { who(it.r.rev) }.distinct(); val left = ArrayList(l); var only = -1
            fun sub() = if (left.isEmpty()) "Semuanya sudah diputuskan" else "${left.size} perubahan" + if (people.size > 1) " oleh ${people.size} orang" else " oleh ${people.first()}"
            a.sheetHeader(body, R.drawable.ic_track, C.ACCENT, C.BLUE_BG, "Perubahan", if (l.isEmpty()) "" else sub(), dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }; body.add(pad)
            // yang tidak punya tempat di daftar ini tetap disebut, supaya tidak dikira sudah habis
            val form = a.book.restForm; val far = a.book.restText
            val extra = if (!form && !far) null else a.tv(when { form && far -> "Berkas ini juga memuat perubahan format tabel atau halaman, dan perubahan di kotak teks, catatan, atau sel gabungan. Formatnya ikut diterima lewat Terima semua; sisanya diputuskan di Word."
                form -> "Berkas ini juga memuat perubahan format tabel atau halaman. Semuanya ikut diterima lewat Terima semua; menolaknya hanya bisa di Word."
                else -> "Berkas ini juga memuat perubahan di kotak teks, catatan, atau sel gabungan. Perubahan itu tetap tersimpan dan diputuskan di Word." }, 13f, C.MUTED)
            if (l.isEmpty() && extra != null) { pad.add(extra); if (form) pad.add(a.btn("Terima semua", true, C.ACCENT) { dismiss(); all(true) }, top = 14); return@sheet }
            if (l.isEmpty()) { pad.add(a.emptyState(R.drawable.ic_track, "Belum ada perubahan", if (a.tracks) "Yang kamu ketik dan hapus akan muncul di sini, lengkap dengan nama dan waktunya." else "Nyalakan pelacakan supaya setiap tambahan dan hapusan ditandai, lalu diterima atau ditolak satu per satu.", if (a.tracks) null else "Lacak perubahan") { dismiss(); main.postDelayed({ toggle() }, 200) }); return@sheet }
            val box = a.vbox(); val foot = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; add(a.btn("Tolak semua", false, C.ERROR) { dismiss(); all(false) }, w = 0, weight = 1f); addLast(a.btn("Terima semua", true, C.ACCENT) { dismiss(); all(true) }, 8, weight = 1f) }
            fun fill() { box.removeAllViews(); a.fillSlow(box, left.filter { only < 0 || who(it.r.rev) == people[only] }) { x -> card(x, dismiss) { left.remove(x); if (left.isEmpty()) { foot.collapseOut { (foot.parent as? ViewGroup)?.removeView(foot) }; box.add(a.emptyState(R.drawable.ic_check_ok, "Semuanya sudah diputuskan", "Ketuk panah Urungkan di atas bila ada yang ingin dikembalikan.")) } } } }
            if (people.size > 1) body.addView(ChipRow(a, listOf("Semua") + people, 0, tint = C.PRIMARY, onTint = C.ON_PRIMARY) { i -> val s = if (i - 1 > only) 1 else -1; only = i - 1; box.swapContent(s * Motion.SHIFT_DP, 0) { fill() } }.view, body.indexOfChild(pad))
            if (people.size > 1) pad.setPadding(a.dp(20), a.dp(10), a.dp(20), a.dp(20)); fill(); pad.add(box); extra?.let { pad.add(it, top = 12) }
            pad.add(foot, top = 14)
        }
    }
    private fun card(x: Item, dismiss: () -> Unit, done: () -> Unit): View = LinearLayout(a).apply {
        val me = this; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(14), a.dp(12), a.dp(8), a.dp(12)); background = a.rippleCard(16)
        add(head(x, 2), w = 0, weight = 1f); var over = false
        fun act(yes: Boolean) {
            if (over) return; val go = { over = true; me.collapseOut { (me.parent as? ViewGroup)?.removeView(me); done() } }
            val now = items().firstOrNull { same(it, x) }; if (now != null) settle(listOf(now), yes, go) else go()
        }
        fun b(icon: Int, w: String, tint: Int, yes: Boolean) = a.iconBtn(icon, "$w: ${say(x.r)}", tint, 20) { act(yes) }.apply { springPress(0.9f) }
        add(b(R.drawable.ic_close, "Tolak", C.ERROR, false), w = a.dp(44), h = a.dp(44), side = 4); add(b(R.drawable.ic_check, "Terima", C.ACCENT, true), w = a.dp(44), h = a.dp(44))
        contentDescription = say(x.r); springPress(0.985f); setOnClickListener { haptic(this); dismiss(); if (x.doc === a.book) main.postDelayed({ open(x) }, 220) }
    }
}
