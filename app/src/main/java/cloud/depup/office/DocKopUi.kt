package cloud.depup.office

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Kop & kaki halaman di editor Word: tampil redup di tiap lembar seperti di Word, dan disunting langsung di tempatnya.
 *
 * Isi tiap kop adalah [DocxDocument] kecil dengan "panggung" sendiri ([DocEditorActivity.Stage]). Tampilannya dibangun
 * sekali dengan kolom teks yang sama seperti isi dokumen, lalu direkam ([RenderNode]) per isi halaman; menggulir ratusan
 * halaman tidak menata ulang apa pun. Saat disunting, tampilan itu sendiri yang dipasang di lembarnya.
 */
internal class DocKopUi(private val a: DocEditorActivity) : PageHeads {
    /** Keadaan semua kop untuk urungkan: susunannya dan isi beku tiap berkasnya. */
    class Snap(val state: KopState, val bodies: Map<String, List<EBlock>>)

    /** Satu rekaman: gambarnya, tinggi bingkainya, dan penggambaran lembar terakhir yang memakainya. */
    private class Shot(val node: RenderNode, val h: Int) { var pass = 0 }

    private class Shown(val key: String, val stage: DocEditorActivity.Stage, val frame: KopFrame) {
        var built = false; var width = 0
        /** Isi otomatis yang hasilnya bisa berbeda antarhalaman. */
        var fields: List<DocField> = emptyList()
        /** Hasil isi otomatis yang sedang tertata; dan rekaman gambarnya per hasil (yang terakhir dipakai saja). */
        var at: String? = null
        val shots = LinkedHashMap<String, Shot>(16, 0.75f, true)
        // rekamannya cukup dilepas: yang masih terpasang di layar dibersihkan sistem sesudah lembarnya digambar ulang
        fun stale() = shots.clear()
        /**
         * Rekaman untuk hasil [id], dibuat oleh [make] bila belum ada. Yang lama dilepas, tetapi tidak pernah yang dipakai
         * di penggambaran [pass] ini atau sebelumnya: dilihat dari jauh, belasan lembar tampil sekaligus.
         */
        fun take(id: String, pass: Int, make: () -> Shot): Shot {
            val s = shots[id]?.takeIf { it.node.hasDisplayList() } ?: make().also { shots[id] = it }
            s.pass = pass
            val i = shots.values.iterator()
            while (shots.size > KEEP && i.next().pass < pass - 1) i.remove()
            return s
        }
        /** Halaman-halaman dengan hasil yang sama memakai rekaman yang sama. */
        fun says(c: PageCtx) = if (fields.isEmpty()) "" else fields.joinToString("\n") { it.label(c) }
        fun count() { fields = stage.doc.allParas().flatMap { p -> p.fmts.mapNotNull { f -> f.fld?.let(DocField::of)?.takeIf { it.kind != DocField.Kind.GAP } } } }
    }

    private val book get() = a.book
    private lateinit var main: DocEditorActivity.Stage
    private val views = HashMap<String, Shown>()
    private val box get() = main.box
    private val stack get() = a.pageStack

    fun attach() {
        main = a.stage
        main.box.heads = this
        stack.onOutside = { finish() }
        stack.seat = ::seat; stack.border = ::border
        a.onBackPressedDispatcher.addCallback(a, back)
    }

    // =========================================================================================
    // Tampilan diam di tiap lembar
    // =========================================================================================

    private fun shown(key: String): Shown? {
        val d = book.story(key) ?: return null
        val v = views.getOrPut(key) {
            val b = PagedBox(a).apply { paged = false; spacing = book.spacing }
            val s = DocEditorActivity.Stage(d, b)
            Shown(key, s, KopFrame(a, b).also { s.frame = it })
        }
        if (!v.built || v.width != a.pageWpx()) {
            v.built = true; v.width = a.pageWpx(); v.stale(); v.at = null
            v.stage.box.setPadding(box.paddingLeft, 0, box.paddingRight, 0)
            v.frame.let { f -> f.pageW = v.width; f.pageH = box.pageH(v.width); f.mTop = box.mTop; f.mBottom = box.mBottom; f.emu = a.ptPxNow() / 12700f }
            if (v.stage.page == null) v.stage.page = PageCtx(1, name = a.docTitle())
            v.count()
            a.on(v.stage) { a.buildStage() }
            measure(v)
        }
        return v
    }

    private fun measure(v: Shown) {
        if (v.frame.isAttachedToWindow) return
        v.frame.measure(View.MeasureSpec.makeMeasureSpec(v.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.frame.layout(0, 0, v.width, v.frame.measuredHeight)
    }

    private fun slot(s: PagedBox.Sheet, foot: Boolean) = book.kop.slot(s.section, s.first, s.number, foot)
    private fun keyAt(s: PagedBox.Sheet, foot: Boolean) = book.kop.ref(s.section, slot(s, foot))
    private fun sect(s: PagedBox.Sheet) = book.kop.sects.getOrElse(s.section) { book.kop.sects.last() }
    private fun dist(s: PagedBox.Sheet, foot: Boolean) = a.twPx(sect(s).let { if (foot) it.foot else it.head })

    override fun frame(s: PagedBox.Sheet, before: PagedBox.Sheet?) {
        s.number = book.kop.number(s.section, before?.number, before?.section != s.section)
        // kop lebih tinggi dari margin: isi halaman terdorong, sama seperti di Word & mode baca. Margin negatif = jangan didorong.
        val pg = book.page
        fun room(foot: Boolean, m: Int, exact: Boolean): Int {
            if (exact) return m
            val v = keyAt(s, foot)?.let(::shown) ?: return m
            return max(m, dist(s, foot) + v.frame.measuredHeight)
        }
        var t = room(false, box.mTop, (pg?.top ?: 0) < 0); var b = room(true, box.mBottom, (pg?.bottom ?: 0) < 0)
        // kop raksasa tidak menghabiskan halaman: paling sedikit separuh area tulis tetap untuk isi dokumen
        val ph = box.pageH(a.pageWpx()); val room = ph - box.mTop - box.mBottom; val more = t - box.mTop + b - box.mBottom
        if (more > 0 && ph - t - b < room / 2) { val k = max(0f, (room - room / 2).toFloat() / more); t = box.mTop + ((t - box.mTop) * k).toInt(); b = box.mBottom + ((b - box.mBottom) * k).toInt() }
        s.top = t; s.bottom = b
    }

    override fun opensPage(section: Int) = book.kop.sects.getOrNull(section)?.cont == false

    private fun ctx(s: PagedBox.Sheet): PageCtx {
        val inSect = if (book.kop.sects.size < 2) box.pages else box.sheets.count { it.section == s.section }
        return PageCtx(s.number, sect(s).fmt, box.pages, s.section + 1, inSect, a.docTitle())
    }

    /** Isi otomatis di tampilan [v] menunjukkan halaman [c]; diukur ulang hanya bila hasilnya berbeda. */
    private fun turn(v: Shown, c: PageCtx) {
        val now = v.says(c)
        if (v.at == now) return
        v.at = now; v.stage.page = c
        v.stage.rows.values.forEach { it.editor.reField() }
        measure(v)
    }

    override fun draw(c: Canvas, index: Int, s: PagedBox.Sheet, top: Float) {
        for (foot in FEET) {
            if (stack.live != null && index == page && foot == this.foot) continue
            val key = keyAt(s, foot) ?: continue
            if (book.story(key)?.blank != false) continue
            val v = shown(key) ?: continue
            val k = ctx(s); val id = v.says(k)
            fun at(h: Int) = if (foot) top + box.pageH() - dist(s, true) - h else top + dist(s, false)
            if (stack.live === v.frame) {
                // kop yang sama di lembar lain selagi disunting: rekaman terakhirnya, tampilan yang sedang diketik tidak disentuh
                (v.shots[id] ?: v.shots.values.lastOrNull())?.takeIf { it.node.hasDisplayList() && c.isHardwareAccelerated }?.let { stamp(c, it, at(it.h)) }
                continue
            }
            if (!c.isHardwareAccelerated) {
                turn(v, k)
                val y = at(v.frame.measuredHeight); v.frame.pageTop = (y - top).toInt()
                c.saveLayerAlpha(0f, top, v.width.toFloat(), top + box.pageH(), (255 * DIM).toInt()); c.translate(0f, y); v.frame.draw(c); c.restore()
                continue
            }
            v.take(id, box.passes) { record(v, k, foot, s) }.let { stamp(c, it, at(it.h)) }
        }
    }

    private fun stamp(c: Canvas, s: Shot, y: Float) { c.save(); c.translate(0f, y); c.drawRenderNode(s.node); c.restore() }

    /**
     * Rekam tampilan [v] untuk halaman [k]. Tampilannya tidak terpasang di jendela, jadi seluruh isinya tersalin ke rekaman:
     * rekaman halaman lain tidak ikut berubah saat tampilannya dipakai untuk nomor berikutnya.
     */
    private fun record(v: Shown, k: PageCtx, foot: Boolean, s: PagedBox.Sheet): Shot {
        turn(v, k)
        val h = v.frame.measuredHeight.coerceAtLeast(1)
        v.frame.pageTop = if (foot) box.pageH() - dist(s, true) - h else dist(s, false)
        if (v.frame.floating.isNotEmpty()) { v.frame.requestLayout(); measure(v) }
        val r = v.frame.reach(Rect())
        val node = RenderNode("kop").apply {
            // batasnya memuat gambar yang menonjol dari kopnya: lapisan tembus pandang dipotong tepat di batas ini
            setPosition(r); clipToBounds = false; alpha = DIM
            // tanpa gambar di balik teks tidak ada yang bertumpuk: tidak perlu lapisan tambahan di tiap frame
            setHasOverlappingRendering(v.frame.floating.any { it.anchor.behind })
            val rec = beginRecording(r.width(), r.height())
            rec.translate(-r.left.toFloat(), -r.top.toFloat())
            try { v.frame.draw(rec) } finally { endRecording() }
        }
        return Shot(node, h)
    }

    /** Susun contoh kop surat [l] tanpa memasangnya; [ready] dipanggil lagi begitu logonya selesai dimuat. */
    fun loose(l: LetterHead, ready: (KopFrame) -> Unit) {
        val (xml, media) = KopXml.letter(l, book.page?.textWidth ?: 9026, book.styles.builtin("header"))
        val b = PagedBox(a).apply { paged = false; spacing = book.spacing }
        val s = DocEditorActivity.Stage(book.looseStory(xml, media), b); val f = KopFrame(a, b)
        s.frame = f
        b.setPadding(box.paddingLeft, 0, box.paddingRight, 0)
        a.on(s) { a.buildStage() }
        f.measure(View.MeasureSpec.makeMeasureSpec(a.pageWpx(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        f.layout(0, 0, a.pageWpx(), f.measuredHeight)
        sample = s to { ready(f) }
        ready(f)
    }
    private var sample: Pair<DocEditorActivity.Stage, () -> Unit>? = null

    /** Gambar di [s] selesai dimuat: rekamannya diperbarui. */
    fun pictureReady(s: DocEditorActivity.Stage) { if (!s.isKop) return; sample?.let { (q, again) -> if (q === s) { again(); return } }; views.values.firstOrNull { it.stage === s }?.stale(); box.invalidate() }

    /** Ukuran kertas atau margin berubah: semua kop ditata ulang. */
    fun reflow() { views.values.forEach { it.built = false; it.stale() } }

    /** Nama dokumen berubah: isi otomatis yang memuatnya ikut. */
    fun retitle() {
        for (v in views.values) if (v.fields.any { it.kind == DocField.Kind.FILENAME }) { v.stale(); if (v === now) box.sheets.getOrNull(page)?.let { turn(v, ctx(it)) } }
        box.invalidate()
    }

    /** Susunan kop berubah; [bodies]: isinya juga. */
    private fun refresh(bodies: Boolean = true) { if (bodies) reflow(); box.requestLayout(); box.invalidate() }

    // =========================================================================================
    // Urungkan
    // =========================================================================================

    fun snap(): Snap = Snap(book.kop, book.kop.used.mapNotNull { k -> book.story(k)?.let { d -> k to d.body.map { it.freeze() } } }.toMap())

    private fun same(d: DocxDocument, b: List<EBlock>): Boolean = d.body.size == b.size && d.body.indices.all { d.body[it].freeze() === b[it] }

    fun restore(s: Snap) {
        if (on) { ending = null; leave(false) }
        var changed = book.kop != s.state
        book.kop = s.state
        for ((k, b) in s.bodies) {
            val d = book.story(k) ?: continue
            if (same(d, b)) continue
            d.body.clear(); d.body.addAll(b.map { it.deepCopy() }); changed = true
        }
        if (changed) refresh()
    }

    // =========================================================================================
    // Menyunting di tempatnya
    // =========================================================================================

    var on = false; private set
    private var page = 0
    private var foot = false
    private var now: Shown? = null
    private var before: DocEditorActivity.Snap? = null
    private var anim: android.animation.ValueAnimator? = null
    /** Penutupan yang sedang beranimasi; null = tidak sedang ditutup. */
    private var ending: (() -> Unit)? = null
    val editingFoot get() = foot

    /** Tombol Kembali menutup kopnya dulu, bukan dokumennya. Dengan gestur, isi dokumen terang mengikuti ibu jari. */
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackProgressed(backEvent: BackEventCompat) { if (ending == null && Motion.on()) { anim?.cancel(); tint(1f - 0.5f * backEvent.progress) } }
        override fun handleOnBackCancelled() { if (ending == null) play(1f) }
        override fun handleOnBackPressed() = finish()
    }

    private fun seat(): Int {
        val s = box.sheets.getOrNull(page) ?: return 0; val v = now ?: return 0
        val top = page * (box.pageH() + box.gap)
        return (if (foot) top + box.pageH() - dist(s, true) - v.frame.measuredHeight else top + dist(s, false)).also { v.frame.pageTop = it - top }
    }
    private fun border(): Int {
        val s = box.sheets.getOrNull(page) ?: return 0
        return page * (box.pageH() + box.gap) + if (foot) box.pageH() - s.bottom else s.top
    }

    override fun tapped(index: Int, foot: Boolean, x: Float, y: Float) {
        val s = box.sheets.getOrNull(index) ?: return
        // margin kosong sering tersentuh tanpa sengaja: tawarkan dulu, baru dibuka
        if (book.story(keyAt(s, foot))?.blank != false) { a.offerKop(index, foot); return }
        haptic(box)
        edit(index, foot, x, y)
    }

    fun open(foot: Boolean) = edit(if (on) page else a.pageInView(), foot)

    /** Sunting kop/kaki lembar [index]. ([x], [y]) = titik yang diketuk di wadah lembar: kursor jatuh di sana. */
    fun edit(index: Int, foot: Boolean, x: Float = Float.NaN, y: Float = Float.NaN) {
        ending?.let { finishNow() }
        a.ensureRendered()
        if (on) { if (index == page && foot == this.foot) return; leave(true); enter(index, foot, x, y); a.refreshRibbon(); return }
        SelectionGlass.hide()
        before = a.snapMain()
        if (enter(index, foot, x, y)) a.kopRibbon(true) else before = null
    }

    private fun enter(index: Int, foot: Boolean, x: Float, y: Float, again: Boolean = false): Boolean {
        val at = index.coerceIn(0, (box.sheets.size - 1).coerceAtLeast(0))
        val s = box.sheets.getOrNull(at) ?: return false
        val slot = slot(s, foot)
        val key = KopEdit.own(book, s.section, slot)
        val v = shown(key) ?: return false
        page = at; this.foot = foot; now = v; on = true; back.isEnabled = true
        turn(v, ctx(s))
        a.switchTo(v.stage)
        stack.foot = foot
        stack.label = slot.label + if (book.kop.sects.size > 1) " · Bagian ${s.section + 1}" else ""
        stack.note = if (book.kop.follows(s.section, slot)) "Sama dengan sebelumnya" else ""
        stack.show(v.frame)
        play(1f)
        if (v.stage.doc.allParas().any { it.hasObject }) a.toast("Ada kotak teks atau bentuk di sini. Tetap tersimpan, dan terlihat di mode baca.")
        stack.announceForAccessibility("Menyunting ${slot.label.lowercase()}, halaman ${s.number}")
        stack.onSeated = seated@{
            if (now !== v || a.isFinishing) return@seated
            // sesudah lembarnya tertata ulang, halaman ini bisa memakai kop lain (nomor genap/ganjil bergeser)
            val real = box.sheets.getOrNull(page)
            if (real == null || !again && keyAt(real, foot) != key) { leave(true); enter(page, foot, x, y, true); return@seated }
            // kursor ke titik yang diketuk, atau ke akhir isinya
            val near = if (y.isNaN()) null else v.stage.rows.values.map { it.editor }.minByOrNull { e -> val r = a.boundsIn(e, stack); max(0f, max(r.top - y, y - r.bottom)) + 0.2f * max(0f, max(r.left - x, x - r.right)) }
            val e = near ?: v.stage.doc.allParas().lastOrNull { !it.hasObject && it.pf.lineRule != "exact" }?.let { v.stage.rows[it]?.editor } ?: v.stage.rows.values.firstOrNull()?.editor ?: return@seated
            val r = a.boundsIn(e, stack)
            // digulir dulu, baru difokuskan: dengan begitu kolom teksnya tidak menarik layar dengan caranya sendiri
            if (near == null) a.bring(stack, r.centerY(), if (foot) 0.5f else 0.3f) { a.showCursor() }
            a.focusIn(e, if (near == null) e.length() else e.getOffsetForPosition(x - r.left, y - r.top))
        }
        return true
    }

    /** Sejauh mana penyuntingannya terbuka: 0 = tampilan diam, 1 = isi dokumen redup dan kopnya terang. */
    private fun tint(t: Float) { stack.veil = t; now?.frame?.pale = (1f - DIM) * (1f - t) }

    private fun play(to: Float, then: () -> Unit = {}) {
        anim?.cancel(); anim = null
        if (!Motion.on()) { tint(to); then(); return }
        if (stack.veil == to) { then(); return }
        anim = android.animation.ValueAnimator.ofFloat(stack.veil, to).apply {
            duration = if (to > 0f) Motion.SPRING_SOFT_MS else Motion.MED; interpolator = if (to > 0f) Motion.STANDARD else Motion.EXIT
            addUpdateListener { tint(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var off = false
                override fun onAnimationCancel(x: android.animation.Animator) { off = true }
                override fun onAnimationEnd(x: android.animation.Animator) { if (!off) then() }
            })
            start()
        }
    }

    /** Lepas kop yang sedang disunting dari lembarnya. [stay]: langsung pindah ke kop lain. */
    private fun leave(stay: Boolean) {
        val v = now ?: return
        a.syncAll()
        a.switchTo(main)
        anim?.cancel(); anim = null; v.frame.pale = 0f
        stack.hide()
        now = null; on = false; back.isEnabled = false; v.count(); v.at = null; v.stale(); measure(v)
        if (!stay) { stack.veil = 0f; a.kopRibbon(false); a.marks.refresh(); a.toc.poke() }
        box.requestLayout(); box.invalidate()
    }

    /** Selesai: isi dokumen kembali terang. Seluruh perubahan kop menjadi satu langkah urungkan. */
    fun finish() {
        if (!on || ending != null) return
        a.syncAll(); a.rest(); stack.closing = true
        ending = {
            ending = null
            leave(false)
            val b = before; before = null
            if (b?.kop != null) {
                // kop yang dibuka lalu ditinggal kosong tidak ditinggalkan di dokumen
                val made = book.kop.used - b.kop.state.used
                for (x in made) if (book.story(x)?.blank != false) {
                    val rest = book.kop.copy(sects = book.kop.sects.map { s -> s.copy(own = s.own.filterValues { it != x }) })
                    // yang sengaja dikosongkan supaya tidak mengikuti bagian sebelumnya tetap dipertahankan
                    if (book.kop.sects.indices.all { k -> KopSlot.entries.all { q -> book.kop.ref(k, q) != x || rest.ref(k, q) == null } }) book.kop = rest
                }
                if (book.kop != b.kop.state || b.kop.bodies.any { (k, x) -> book.story(k)?.let { !same(it, x) } == true }) a.pushMain(b)
            }
        }
        play(0f) { ending?.invoke() }
    }

    /** Tutup penyuntingan seketika, mis. sebelum kopnya diganti. */
    fun finishNow() {
        if (!on) return
        val q = Motion.quiet; Motion.quiet = true
        try { if (ending == null) finish() else { anim?.cancel(); anim = null; ending?.invoke() } } finally { Motion.quiet = q }
    }

    fun status(): String {
        val s = box.sheets.getOrNull(page) ?: return ""
        return "${slot(s, foot).label} · halaman ${page + 1} dari ${box.pages}" + if (stack.note.isNotEmpty()) " · sama dengan bagian sebelumnya" else ""
    }

    // =========================================================================================
    // Pilihan: isi otomatis, nomor halaman, garis, kop surat, opsi
    // =========================================================================================

    private var lastGroup: Any? = null
    private var lastSnap: DocEditorActivity.Snap? = null

    /**
     * Ubah kop dari luar maupun dari dalam penyuntingannya, sebagai satu langkah urungkan. Perubahan beruntun dari lembar
     * pilihan yang sama ([group]) digabung menjadi satu langkah.
     */
    private fun change(group: Any? = null, bodies: Boolean = true, block: () -> Unit) {
        ending?.let { finishNow() }
        if (on) {
            val p = page; val f = foot
            leave(true); block(); refresh(bodies); a.touch(); enter(p, f, Float.NaN, Float.NaN); a.refreshRibbon()
            return
        }
        a.ensureRendered()
        val join = group != null && group === lastGroup && a.lastUndo() === lastSnap
        val s = if (join) null else a.snapMain()
        block()
        refresh(bodies)
        if (s == null) a.touch() else { a.pushMain(s); lastGroup = group; lastSnap = s }
    }

    /** Sisipkan [parts] di kursor kop: teks biasa berselang-seling dengan instruksi isi otomatis (diawali `=`). */
    private fun insert(parts: List<String>) {
        val e = a.cur() ?: run { a.toast("Ketuk dulu posisi di kop halaman"); return }
        a.command {
            e.sync()
            val p = e.para; val i = e.selectionStart.coerceIn(0, p.text.length); val j = e.selectionEnd.coerceIn(i, p.text.length)
            val old = p.fmts.toList()
            val look = MarkRules.plainLook(p.fmts, i - 1, i, a.marks.linkLook)
            val t = StringBuilder(); val f = ArrayList<CharFmt>()
            for (s in parts) if (s.startsWith("=")) { t.append(NOTE_CHAR); f.add(look.copy(fld = s.drop(1))) } else { t.append(s); repeat(s.length) { f.add(look) } }
            p.text = p.text.substring(0, i) + t + p.text.substring(j)
            p.fmts = (old.subList(0, i) + f + old.subList(j, old.size)).toTypedArray()
            e.bind(p); a.focusIn(e, i + t.length)
        }
        now?.count()
    }

    fun fieldSheet() = a.sheet { body, dismiss ->
        a.sheetHeader(body, R.drawable.ic_spark, C.ACCENT, C.BLUE_BG, "Isi Otomatis", "Masuk di kursor, lalu berubah sendiri mengikuti halamannya", dismiss)
        val c = now?.stage?.page ?: PageCtx(1, name = a.docTitle())
        val items = arrayListOf("Nomor halaman" to listOf("=PAGE"), "Halaman dan jumlahnya" to listOf("Halaman ", "=PAGE", " dari ", "=NUMPAGES"), "Jumlah halaman" to listOf("=NUMPAGES"),
            "Tanggal hari ini" to listOf("=" + DocField.DATE_LONG), "Jam" to listOf("=TIME \\@ \"HH:mm\""), "Nama dokumen" to listOf("=FILENAME"))
        if (book.kop.sects.size > 1) { items.add("Nomor bagian" to listOf("=SECTION")); items.add("Jumlah halaman bagian ini" to listOf("=SECTIONPAGES")) }
        val list = a.vbox().apply { setPadding(a.dp(16), 0, a.dp(16), a.dp(20)) }
        for ((name, parts) in items) {
            val sample = parts.joinToString("") { p -> if (p.startsWith("=")) DocField.of(p.drop(1))?.label(c).orEmpty() else p }
            list.add(a.hbox().apply {
                minimumHeight = a.dp(52); setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8)); background = a.rippleBg(12, C.SURFACE); isClickable = true; isFocusable = true
                contentDescription = "$name, sekarang $sample"
                add(a.tv(name, 15f, C.TEXT, true), w = 0, weight = 1f)
                add(a.tv(sample, 14f, C.MUTED).apply { maxLines = 1; maxWidth = a.dp(170); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }, w = -2, side = 10)
                setOnClickListener { haptic(this); dismiss(); insert(parts) }
                springPress(0.98f)
            }, top = 6)
        }
        body.add(list)
        if (Motion.on()) list.cascadeIn()
    }

    fun numberSheet(at: Boolean? = null) = a.sheet { body, dismiss ->
        val had = KopEdit.numberOf(book)
        var no = had ?: PageNo(foot = at ?: if (on) foot else true)
        if (had != null && at != null) no = had.copy(foot = at)
        a.sheetHeader(body, R.drawable.ic_page_number, C.ACCENT, C.BLUE_BG, "Nomor Halaman", if (had == null) "Ketuk tempatnya di halaman contoh" else "Sudah terpasang, ubah sesukamu", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        val view = PageNoPreview(a).apply { set(no, false) }
        pad.add(view, h = a.dp(188))
        fun put(n: PageNo) { no = n; view.set(no, true) }
        view.onPick = { f, s -> put(no.copy(foot = f, side = s)) }
        pad.add(a.tv("Bentuk", 13f, C.MUTED, true), top = 16)
        val chips = ChipFlow(a, PageNo.PATTERNS.indices.map { PageNo.sample(it, no.fmt) }, no.pattern) { put(no.copy(pattern = it)) }
        pad.add(chips, top = 8)
        pad.add(a.tv("Angka", 13f, C.MUTED, true), top = 16)
        pad.add(a.segmented(listOf("1, 2", "i, ii", "I, II", "a, b", "A, B"), PageNo.FORMATS.indexOf(no.fmt).coerceAtLeast(0)) { i ->
            put(no.copy(fmt = PageNo.FORMATS[i])); chips.relabel(PageNo.PATTERNS.indices.map { PageNo.sample(it, no.fmt) }) }, top = 8)
        pad.add(a.stepRow("Mulai dari", "Halaman pertama bernomor ini", no.start, 0, 999, { "$it" }) { put(no.copy(start = it)) }, top = 16)
        pad.add(a.switchRow("Sembunyikan di halaman pertama", "Cocok untuk halaman sampul", no.skipFirst) { put(no.copy(skipFirst = it)) }, top = 8)
        pad.add(a.btn(if (had == null) "Pasang nomor halaman" else "Simpan perubahan", true, C.PRIMARY, R.drawable.ic_check) {
            dismiss()
            change { KopEdit.setNumber(book, no) }
            a.toast(if (no.foot) "Nomor halaman terpasang di kaki halaman" else "Nomor halaman terpasang di kop halaman")
        }, top = 18)
        if (had != null) pad.add(a.btn("Hapus nomor halaman", false, C.RED, R.drawable.ic_trash) { dismiss(); change { KopEdit.clearNumber(book) }; a.toast("Nomor halaman dihapus. Ketuk panah Urungkan untuk mengembalikan.") }, top = 8)
        body.add(pad)
    }

    /** Garis di atas atau di bawah baris yang ditunjuk kursor. */
    fun ruleSheet() {
        val e = a.cur() ?: run { a.toast("Ketuk dulu barisnya"); return }
        a.sheet { body, dismiss ->
            a.sheetHeader(body, R.drawable.ic_minus, C.ACCENT, C.BLUE_BG, "Garis", "Untuk baris tempat kursor berada", dismiss)
            val had = a.effOf(e.para).edges ?: ParaEdges()
            var above = if (had.top == null && had.bottom == null) foot else had.top != null
            fun line() = if (above) had.top else had.bottom
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            var color = line()?.color ?: 0
            val styles = listOf(null, ParaLine("single", 6, 1, 0), ParaLine("single", 18, 1, 0), ParaLine("double", 6, 1, 0), ParaLine("thickThinSmallGap", 24, 1, 0), ParaLine("dashed", 6, 1, 0))
            val names = listOf("Tanpa garis", "Tipis", "Tebal", "Ganda", "Tebal dan tipis", "Putus-putus")
            var pick = line()?.let { l -> styles.indexOfFirst { it != null && it.style.take(5) == l.style.take(5) && (it.style != "single" || (it.sz > 10) == (l.sz > 10)) }.takeIf { it > 0 } ?: 1 } ?: 0
            val rows = a.vbox()
            fun paint() {
                rows.removeAllViews()
                styles.forEachIndexed { i, l -> rows.add(LineChoice(a, names[i], l?.copy(color = color), i == pick, above) { pick = i; paint() }, top = if (i == 0) 0 else 6) }
            }
            pad.add(a.segmented(listOf("Di atas baris", "Di bawah baris"), if (above) 0 else 1) { above = it == 0; paint() })
            paint()
            pad.add(rows, top = 14)
            pad.add(a.tv("Warna", 13f, C.MUTED, true), top = 16)
            pad.add(DotRow(a, INKS, INKS.indexOf(color).coerceAtLeast(0)) { color = INKS[it]; if (pick == 0) pick = 1; paint() }, top = 8)
            pad.add(a.btn("Terapkan", true, C.PRIMARY, R.drawable.ic_check) {
                dismiss()
                val l = styles[pick]?.copy(color = color)
                a.setLine(e) { it.copy(edges = if (above) had.copy(top = l) else had.copy(bottom = l)) }
            }, top = 18)
            body.add(pad)
        }
    }

    fun optionSheet() = a.sheet { body, dismiss ->
        val k = box.sheets.getOrNull(if (on) page else a.pageInView())?.section?.coerceIn(0, book.kop.sects.lastIndex) ?: 0
        val many = book.kop.sects.size > 1
        val group = Any()
        a.sheetHeader(body, R.drawable.ic_tune, C.ACCENT, C.BLUE_BG, "Opsi Kop & Kaki", if (many) "Bagian ${k + 1} dari ${book.kop.sects.size}" else "Berlaku untuk seluruh dokumen", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        fun s() = book.kop.sects[k]
        pad.add(a.switchRow("Halaman pertama berbeda", "Kop halaman pertama diisi sendiri atau dikosongkan", s().titlePg) { v -> change(group) { book.kop = book.kop.with(k, s().copy(titlePg = v)) } })
        pad.add(a.switchRow("Halaman ganjil dan genap berbeda", "Untuk dokumen yang dicetak bolak-balik", book.kop.evenOdd) { v -> change(group) {
            book.kop = book.kop.copy(evenOdd = v)
            // halaman genap mulai dari isi yang sama, bukan tiba-tiba kosong
            if (v) for (f in FEET) {
                val even = KopSlot.of(f, "even"); val d = book.kop.ref(0, KopSlot.of(f, "default"))
                if (d != null && book.kop.ref(0, even) == null && book.story(d)?.blank == false) { val n = book.copyStory(d); book.kop = book.kop.with(0, book.kop.sects[0].let { it.copy(own = it.own + (even to n)) }) }
            }
        } }, top = 8)
        fun cm(mm: Int) = "%.1f cm".format(Locale("id"), mm / 10f)
        fun mm(tw: Int) = (tw / MM).roundToInt()
        pad.add(a.stepRow("Jarak kop", "Dari tepi atas kertas", mm(s().head), 0, 60, ::cm) { v -> change(group, false) { book.kop = book.kop.with(k, s().copy(head = (v * MM).roundToInt())) } }, top = 8)
        pad.add(a.stepRow("Jarak kaki", "Dari tepi bawah kertas", mm(s().foot), 0, 60, ::cm) { v -> change(group, false) { book.kop = book.kop.with(k, s().copy(foot = (v * MM).roundToInt())) } }, top = 8)
        if (on && many && k > 0) {
            val slot = slot(box.sheets[page], foot)
            if (book.kop.follows(k, slot)) pad.add(a.btn("Pisahkan dari bagian sebelumnya", false, C.ACCENT, R.drawable.ic_split) { dismiss(); change { KopEdit.own(book, k, slot, true) }; a.toast("${slot.label} bagian ${k + 1} kini berdiri sendiri") }, top = 16)
            else if (slot in s().own) pad.add(a.btn("Samakan dengan bagian sebelumnya", false, C.ACCENT, R.drawable.ic_link) { dismiss(); change { book.kop = book.kop.with(k, s().copy(own = s().own - slot)) }; a.toast("${slot.label} bagian ${k + 1} mengikuti bagian sebelumnya") }, top = 16)
        }
        val full = FEET.filter { f -> book.kop.used.any { x -> book.story(x)?.let { !it.blank } == true && book.kop.sects.any { q -> q.own.any { it.key.foot == f && it.value == x } } } }
        if (full.isNotEmpty()) pad.add(LinearLayout(a).apply {
            gravity = Gravity.CENTER
            for (f in full) add(a.btn(if (f) "Hapus kaki" else "Hapus kop", false, C.RED, R.drawable.ic_trash) { dismiss(); remove(f) }, w = 0, weight = 1f, side = 4)
        }, top = 16)
        body.add(pad)
    }

    /** Hapus semua kop ([foot] = kaki) di dokumen. */
    fun remove(foot: Boolean) {
        finishNow()
        change { book.kop = book.kop.copy(sects = book.kop.sects.map { s -> s.copy(own = s.own.filterKeys { it.foot != foot }) }) }
        a.toast((if (foot) "Kaki halaman" else "Kop halaman") + " dihapus. Ketuk panah Urungkan untuk mengembalikan.")
    }

    fun letterSheet() = KopLetterSheet(a) { l, first ->
        finishNow()
        change { KopEdit.setLetter(book, l, first) }
        a.toast(if (first) "Kop surat terpasang di halaman pertama" else "Kop surat terpasang di semua halaman")
        a.showPage(0)
    }.show()

    companion object {
        /** Kepekatan kop selagi isi dokumen yang disunting. */
        private const val DIM = 0.55f
        /** Rekaman per kop yang tetap disimpan walaupun lembarnya sudah jauh. */
        private const val KEEP = 8
        /** Twip per milimeter. */
        private const val MM = 56.7f
        private val FEET = booleanArrayOf(false, true)
        private val INKS = listOf(0x000000, 0x5F6368, 0x1F3864, 0x2F5496, 0xC00000, 0x0F7B3F)
    }
}
