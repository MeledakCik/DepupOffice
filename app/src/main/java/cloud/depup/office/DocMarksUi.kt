package cloud.depup.office

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tautan, komentar, dan catatan kaki di layar editor Word: tindakan di menu teks, lembar-lembarnya, arsiran teks yang
 * dikomentari, gelembung di margin, dan catatan di kaki halaman. Isi & penyimpanannya di [DocxDocument]; di sini hanya
 * tampilan dan perintahnya. Semua perubahan lewat [DocEditorActivity.command], jadi bisa diurungkan.
 */
internal class DocMarksUi(private val a: DocEditorActivity) {
    private val main = Handler(Looper.getMainLooper())
    private val doc get() = a.doc

    // =========================================================================================
    // Nomor catatan, catatan di kaki halaman, dan gelembung komentar
    // =========================================================================================

    private var labels: Map<NoteRef, String> = emptyMap()
    private var link: CharFmt? = null
    /** Bentuk huruf tautan di dokumen ini. */
    val linkLook: CharFmt get() = link ?: doc.linkLook().also { link = it }

    fun label(r: NoteRef): String = labels[r] ?: "•"
    fun spoken(r: NoteRef) = (if (r.end) "catatan akhir " else "catatan kaki ") + label(r)

    private class FootKey(val label: String, val text: String, val width: Int, val pt: Float)
    private val feet = HashMap<NoteRef, Pair<FootKey, PagedBox.Foot>>()
    /** Awal teks yang dikomentari tiap percakapan (untuk gelembung & lompatan). */
    private val anchor = HashMap<Int, Pair<EPara, Int>>()
    private var liveIds: Set<Int> = emptySet()
    private var counted = false

    private val soon = Runnable { refresh() }
    val any get() = doc.comments.isNotEmpty()
    /** Teks berkomentar/bercatatan baru saja diketik: hitung ulang setelah ketikan mereda. */
    fun refreshSoon() { main.removeCallbacks(soon); main.postDelayed(soon, 160) }

    fun notesEdited(ed: ParaEdit) {
        main.removeCallbacks(soon); main.post(soon)
        val gone = labels.keys - a.allNotesNow()
        val r = gone.singleOrNull() ?: return
        if (r in shownRefs) a.toast("${spoken(r).replaceFirstChar { it.uppercase() }} ikut dihapus. Ketuk panah Urungkan di atas untuk mengembalikan.")
    }
    private var shownRefs: Set<NoteRef> = emptySet()

    /**
     * Susunan dokumen, catatan, atau komentarnya berubah: nomor catatan dihitung ulang, kaki halaman dan gelembung margin
     * diperbarui. Dokumen tanpa keduanya langsung selesai.
     */
    fun refresh() {
        main.removeCallbacks(soon)
        if (a.stage.isKop) return        // komentar & catatan hanya di isi dokumen; dihitung ulang sesudah kopnya ditutup
        if (doc.notes.isEmpty() && doc.comments.isEmpty() && labels.isEmpty() && anchor.isEmpty()) return
        a.syncAll()
        for (p in doc.joinComments()) a.editorOf(p)?.restyle(p.fmts)
        val now = doc.noteLabels()
        if (now != labels) { labels = now; for (e in a.allEditors()) if (e.notesIn > 0) e.renumber() }
        shownRefs = now.keys
        layFeet()
        layBubbles()
    }

    private fun layFeet() {
        val box = a.pageBox
        if (labels.isEmpty()) { if (box.feet != null) box.feet = null; if (box.endnotes.isNotEmpty()) box.endnotes = emptyList(); feet.clear(); return }
        val map = java.util.IdentityHashMap<View, List<PagedBox.Foot>>()
        doc.body.forEachIndexed { i, b ->
            val refs = when (b) {
                is EPara -> b.anno().notes
                is ETable -> b.rows.flatMap { r -> r.cells.flatMap { c -> c.paras.flatMap { it.anno().notes } } }
                else -> emptyList()
            }.filter { !it.end }
            if (refs.isNotEmpty()) box.getChildAt(i)?.let { v -> map[v] = refs.mapNotNull(::foot) }
        }
        val ends = labels.keys.filter { it.end }.mapNotNull(::foot)
        feet.keys.retainAll(labels.keys)
        if (box.feet == null || !sameFeet(box.feet!!, map)) box.feet = map
        if (box.endnotes != ends) box.endnotes = ends
    }

    private fun sameFeet(x: Map<View, List<PagedBox.Foot>>, y: Map<View, List<PagedBox.Foot>>) = x.size == y.size && y.all { (v, l) -> x[v] == l }

    /** Tata letak satu catatan, dengan gaya "teks catatan kaki" dokumen (bawaan Word: 10 pt). */
    private fun foot(r: NoteRef): PagedBox.Foot? {
        val n = doc.notes[r] ?: return null
        val pt = a.ptPxNow()
        val w = (a.pageWpx() - a.pageBox.paddingLeft - a.pageBox.paddingRight).coerceAtLeast(40)
        val lb = label(r)
        feet[r]?.let { (k, f) -> if (k.label == lb && k.text == n.text && k.width == w && k.pt == pt) return f }
        val base = doc.styles.runBase(doc.styles.byName(if (r.end) "endnote text" else "footnote text", "paragraph"))
        val size = pt * (if (doc.styles.byName(if (r.end) "endnote text" else "footnote text", "paragraph") != null) base.sz ?: 20 else 20) / 2f
        val p = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = size; typeface = DocFonts.get(base.font, base.b == true, base.i == true) }
        val sb = SpannableStringBuilder()
        if (lb.isNotEmpty()) { sb.append(lb); sb.setSpan(Sup, 0, lb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); sb.append(' ') }
        sb.append(n.text)
        val l = StaticLayout.Builder.obtain(sb, 0, sb.length, p, w).setIncludePad(false).setLineSpacing(size * 0.06f, 1f).build()
        return PagedBox.Foot(r, l).also { feet[r] = FootKey(lb, n.text, w, pt) to it }
    }

    private object Sup : android.text.style.MetricAffectingSpan() {
        override fun updateMeasureState(tp: TextPaint) = updateDrawState(tp)
        override fun updateDrawState(tp: TextPaint) { val up = tp.ascent() * 0.4f; tp.textSize *= 0.68f; tp.baselineShift += up.toInt() }
    }

    private fun layBubbles() {
        val box = a.pageBox
        val live = doc.liveComments()
        val roots = live.filter { it.parent < 0 }
        anchor.clear()
        if (roots.isNotEmpty()) for (e in doc.allParas()) {
            for (id in e.points) anchor.putIfAbsent(id, e to e.text.length)
            for (id in e.anno().cms) if (id !in anchor) anchor[id] = e to e.fmts.indexOfFirst { it.cm?.contains(id) == true }
        }
        val ids = roots.mapTo(HashSet()) { it.id }
        // teksnya dihapus: komentarnya ikut pergi (kembali bersama teksnya saat diurungkan)
        val lost = liveIds.filter { id -> id !in ids && doc.comments.any { it.id == id } }
        if (counted && lost.isNotEmpty()) a.toast(if (lost.size == 1) "Komentar ikut terhapus bersama teksnya. Ketuk panah Urungkan di atas untuk mengembalikan." else "${lost.size} komentar ikut terhapus bersama teksnya. Ketuk panah Urungkan di atas untuk mengembalikan.")
        liveIds = ids; counted = true
        val next = roots.filter { it.id in anchor }.map { c -> PagedBox.Bubble(c.id, tone(c.author), initials(c), c.done) }
        val old = box.bubbles
        if (old.size == next.size && old.indices.all { old[it].root == next[it].root && old[it].done == next[it].done && old[it].label == next[it].label && old[it].tone == next[it].tone }) { box.replaceBubbles(); return }
        for (b in next) old.firstOrNull { it.root == b.root }?.let { b.s = it.s; b.on = it.on }
        box.bubbles = next
    }

    /** Dipanggil sekali setelah tata letak dibuat. */
    fun attach() {
        val box = a.pageBox
        box.onNote = { openNote(it) }
        box.onBubble = { openThread(it) }
        val main = a.stage
        box.place = { b -> anchor[b.root]?.let { (p, off) -> a.on(main) { lineY(p, off, b.root) } } }
    }

    private fun lineY(p: EPara, off: Int, id: Int): Float? {
        val ed = a.editorOf(p) ?: return null
        val l = ed.layout ?: return null
        if (ed.width == 0) return null
        val at = if (id >= 0 && ed.dirty) ed.firstOf(id) ?: return null else off
        val line = l.getLineForOffset(at.coerceIn(0, ed.length()))
        val r = Rect(0, l.getLineTop(line) + ed.totalPaddingTop, 1, l.getLineBottom(line) + ed.totalPaddingTop)
        return try { a.pageBox.offsetDescendantRectToMyCoords(ed, r); r.exactCenterY() } catch (_: IllegalArgumentException) { null }
    }

    /** Huruf di paragraf tetangga (akhir paragraf sebelumnya / awal sesudahnya), untuk komentar yang melintasi paragraf. */
    fun edge(ed: ParaEdit, after: Boolean): CharFmt? {
        if (!ed.hasCm) return null
        val ps = a.siblings(ed) ?: return null
        val i = ps.indexOf(ed.para)
        return (if (after) ps.getOrNull(i + 1)?.fmts?.firstOrNull() else ps.getOrNull(i - 1)?.fmts?.lastOrNull())
    }

    // =========================================================================================
    // Warna penulis & arsiran
    // =========================================================================================

    private val authors = LinkedHashMap<String, Int>()
    fun tone(author: String): Int {
        if (authors.isEmpty()) authors.putAll(CommentTones.of(doc.comments))
        return CommentTones.next(authors, author)
    }
    private fun initials(c: DocComment): String = CommentTones.initials(c.author, c.initials)

    /** Percakapan yang sedang dibuka, dan seberapa pekat arsirannya (0..1, beranimasi). */
    private var active = -1
    private var heat = 0f
    private var cooling = -1
    private var newId = -1
    private var growth = 1f
    private val roots = HashMap<Int, DocComment>()
    private var rootsOf: List<DocComment>? = null

    private fun root(id: Int): DocComment? {
        if (rootsOf !== doc.comments) { rootsOf = doc.comments; roots.clear(); for (c in doc.comments) if (c.parent < 0) roots[c.id] = c }
        return roots[id]
    }

    /** Warna arsiran teks yang dikomentari [id]; 0 = tidak diarsir (sudah selesai atau komentarnya dihapus). */
    fun wash(id: Int): Int {
        val c = root(id) ?: return 0
        val h = if (id == active || id == cooling) heat else 0f
        val alpha = (if (c.done) 0f else 40f) + 62f * h
        return if (alpha < 1f) 0 else (tone(c.author) and 0xFFFFFF) or (alpha.toInt() shl 24)
    }
    fun grown(id: Int) = if (id == newId) growth else 1f

    private fun repaint(id: Int) { for (e in a.allEditors()) if (e.hasCm && e.para.let { p -> e.dirty || id in p.anno().cms }) e.invalidate() }

    private fun focusThread(id: Int) {
        if (active == id) return
        val was = active
        active = id; cooling = if (id < 0) was else -1
        a.pageBox.activeBubble = id
        if (was >= 0) repaint(was)
        val to = if (id >= 0) 1f else 0f
        anim(if (id >= 0) 0f else heat, to, Motion.MED) { heat = it; if (id >= 0) repaint(id) else if (was >= 0) repaint(was) }
    }

    private fun anim(from: Float, to: Float, ms: Long, set: (Float) -> Unit) {
        if (!Motion.on()) { set(to); return }
        android.animation.ValueAnimator.ofFloat(from, to).apply { duration = ms; interpolator = Motion.STANDARD; addUpdateListener { set(it.animatedValue as Float) }; start() }
    }

    // =========================================================================================
    // Menu di teks
    // =========================================================================================

    /** Tindakan untuk huruf ke-[k] yang diketuk: tujuan tautannya, dan komentarnya. */
    fun tapItems(ed: ParaEdit, k: Int, close: (() -> Unit) -> () -> Unit): List<SelectionGlass.Item> {
        val f = ed.fmtAt(k) ?: return emptyList()
        val out = ArrayList<SelectionGlass.Item>()
        f.link?.let { url ->
            out.add(SelectionGlass.Item(openLabel(url), close { openLink(url) }, linkIcon(url)))
            if (DocLinks.kind(url) != DocLinks.Kind.PLACE) out.add(SelectionGlass.Item("Salin alamat", close { copyLink(url) }, R.drawable.ic_copy))
            out.add(SelectionGlass.Item("Ubah", close { editLinkAt(ed, k) }, R.drawable.ic_edit))
            out.add(SelectionGlass.Item("Lepas tautan", close { removeLink(ed, k) }, R.drawable.ic_link_off))
        }
        f.cm?.lastOrNull { root(it) != null }?.let { id ->
            val n = 1 + doc.comments.count { it.parent == id }
            out.add(0, SelectionGlass.Item(if (n > 1) "Komentar ($n)" else "Komentar", close { openThread(id) }, R.drawable.ic_chat))
        }
        out.addAll(0, a.revs.tapItems(ed, k, close))
        return out
    }

    fun selectionItems(ed: ParaEdit, close: (() -> Unit) -> () -> Unit): List<SelectionGlass.Item> = a.revs.selectionItems(ed, close) + listOfNotNull(
        if (a.stage.isKop) null else SelectionGlass.Item("Komentar", close { addComment() }, R.drawable.ic_comment_add),
        SelectionGlass.Item(if (ed.fmtAt(minOf(ed.selectionStart, ed.selectionEnd))?.link != null) "Ubah tautan" else "Tautan", close { insertLink() }, R.drawable.ic_link))

    private fun linkIcon(url: String) = when (DocLinks.kind(url)) {
        DocLinks.Kind.MAIL -> R.drawable.ic_mail; DocLinks.Kind.PHONE -> R.drawable.ic_phone; DocLinks.Kind.PLACE -> R.drawable.ic_bookmark; else -> R.drawable.ic_link
    }

    /** Nama tindakan yang menyebut tujuan SEBENARNYA — teks tautan bisa saja menulis alamat lain. */
    private fun openLabel(url: String): String {
        fun cut(s: String, n: Int = 24) = if (s.length > n) s.take(n - 1) + "…" else s
        return when (DocLinks.kind(url)) {
            DocLinks.Kind.WEB -> "Buka " + cut(DocLinks.pretty(url).substringBefore('/').substringBefore('?'))
            DocLinks.Kind.MAIL -> "Email " + cut(DocLinks.pretty(url))
            DocLinks.Kind.PHONE -> "Telepon " + cut(DocLinks.pretty(url))
            DocLinks.Kind.PLACE -> a.book.placeOf(url)?.let { p -> plain(p.live).trim().ifEmpty { null } }?.let { "Ke “${cut(it, 20)}”" } ?: "Ke bagian dokumen"
            else -> "Lihat alamat"
        }
    }

    /** Tindakan paragraf untuk pembaca layar. */
    fun spokenActions(ed: ParaEdit): List<Pair<String, () -> Unit>> {
        val f = ed.readFmts()
        val out = ArrayList<Pair<String, () -> Unit>>()
        f.mapNotNullTo(LinkedHashSet()) { it.link }.forEach { u -> out.add("${openLabel(u)}, tautan" to { openLink(u) }) }
        f.flatMapTo(LinkedHashSet<Int>()) { it.cm ?: emptyList() }.forEach { id -> root(id)?.let { c -> out.add("Buka komentar ${c.author}" to { openThread(id) }) } }
        f.mapNotNullTo(LinkedHashSet()) { it.note }.forEach { r -> out.add("Buka ${spoken(r)}" to { openNote(r) }) }
        out.addAll(a.revs.spoken(ed))
        return out.take(60)
    }

    // =========================================================================================
    // Tautan
    // =========================================================================================

    fun openLink(url: String) {
        when (DocLinks.kind(url)) {
            DocLinks.Kind.PLACE -> a.book.placeOf(url)?.let { a.kop.finishNow(); jump(it, 0, a.lengthOf(it)) } ?: a.toast("Bagian yang dituju sudah tidak ada di dokumen ini.")
            DocLinks.Kind.OTHER -> a.sheetActionsPublic(url, listOf("Salin alamat" to { copyLink(url) }))
            else -> try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) { a.toast("Tidak ada aplikasi di HP ini untuk membuka alamat itu.") } catch (_: SecurityException) { a.toast("Alamat ini tidak bisa dibuka.") }
        }
    }

    private fun copyLink(url: String) {
        (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("DepUp", if (DocLinks.kind(url) == DocLinks.Kind.OTHER) url else url.removePrefix("mailto:").removePrefix("tel:")))
        a.toast("Alamat disalin")
    }

    /** Sisipkan tautan di seleksi / kata / posisi kursor; kursor di dalam tautan = ubah tautan itu. */
    fun insertLink() {
        if (a.spanActive()) { a.toast("Tautan hanya bisa dipasang di satu paragraf. Pilih teksnya sekali lagi."); return }
        val ed = a.cur() ?: run { a.toast("Ketuk dulu posisi di dokumen"); return }
        val s = minOf(ed.selectionStart, ed.selectionEnd).coerceAtLeast(0); val e = maxOf(ed.selectionStart, ed.selectionEnd)
        val inside = listOf(s, s - 1).firstOrNull { ed.fmtAt(it)?.link != null && (s != e || ed.fmtAt(s)?.link == ed.fmtAt(s - 1)?.link) }
        if (inside != null) { editLinkAt(ed, inside); return }
        val r = a.targetRange(ed) ?: (s until s)
        linkSheet(ed, r.first, r.last + 1, null)
    }

    private fun editLinkAt(ed: ParaEdit, k: Int) {
        val url = ed.fmtAt(k)?.link ?: return
        val r = ed.runAround(k) { it.link == url } ?: return
        linkSheet(ed, r.first, r.last + 1, url)
    }

    private fun removeLink(ed: ParaEdit, k: Int) {
        val url = ed.fmtAt(k)?.link ?: return
        val r = ed.runAround(k) { it.link == url } ?: return
        a.command {
            val f = ed.readFmts()
            for (i in r) f[i] = MarkRules.unlinked(f[i], linkLook)
            ed.setFmts(f); ed.relayout()
        }
        a.toast("Tautan dilepas, teksnya tetap")
    }

    /** [dest] dihitung di dalam perintahnya: penanda tujuan yang baru dibuat ikut terurungkan. */
    private fun applyLink(ed: ParaEdit, from: Int, to: Int, text: String?, dest: () -> String) {
        a.command {
            val url = dest()
            var end = to
            if (text != null && text != ed.text?.substring(from, to)) { ed.text?.replace(from, to, text); end = from + text.length }
            val f = ed.readFmts()
            for (i in from until minOf(end, f.size)) f[i] = MarkRules.linked(f[i], url, linkLook)
            ed.setFmts(f); ed.relayout()
            runCatching { ed.setSelection(end) }
        }
        ed.flash(from, from + (text?.length ?: (to - from)))
    }

    private fun linkSheet(ed: ParaEdit, from: Int, to: Int, old: String?) = a.sheet { body, dismiss ->
        val shown = ed.text?.substring(from, to).orEmpty()
        // nomor catatan di dalam teksnya: teks tidak diubah dari sini (nomornya bisa ikut terhapus)
        val fixed = shown.indexOf(NOTE_CHAR) >= 0
        a.sheetHeader(body, R.drawable.ic_link, C.ACCENT, C.BLUE_BG, if (old == null) "Sisipkan tautan" else "Ubah tautan", if (shown.isBlank()) "Di posisi kursor" else "“${plain(shown).trim()}”", dismiss)
        val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
        val kinds = listOf(DocLinks.Kind.WEB, DocLinks.Kind.MAIL, DocLinks.Kind.PHONE, DocLinks.Kind.PLACE)
        // teks terpilih yang memang sebuah alamat langsung mengisi alamatnya
        val guess = if (old == null) DocLinks.normalize(plain(shown), DocLinks.Kind.WEB) else null
        var kind = kinds.indexOf(DocLinks.kind(old ?: guess ?: "https://")).coerceAtLeast(0)
        val ft = a.field("Teks yang tampil").apply { setText(plain(shown)); isSingleLine = true }
        if (!fixed) { pad.add(a.tv("Teks", 12f, C.MUTED)); pad.add(ft, top = 4) }
        val area = a.vbox()
        val fields = HashMap<Int, EditText>()
        val hint = a.tv("", 13f, C.MUTED)
        var picked: EPara? = old?.takeIf { it.startsWith("#") }?.let { a.book.placeOf(it) }
        var top = old.equals("#_top", true)
        /** Alamat siap pakai; null = belum sah. Untuk bagian dokumen: teks judulnya (penandanya dibuat saat disimpan). */
        fun value(): String? = when (kinds[kind]) {
            DocLinks.Kind.PLACE -> if (top) "Awal dokumen" else picked?.let { plain(it.live).trim() }
            else -> DocLinks.normalize(fields[kind]?.text?.toString().orEmpty(), kinds[kind]) ?: old?.takeIf { it == fields[kind]?.text?.toString() }
        }
        fun tell(err: Boolean = false) {
            val v = value(); val raw = fields[kind]?.text?.toString().orEmpty()
            hint.setTextColor(if (err) C.ERROR else C.MUTED)
            hint.text = when {
                kinds[kind] == DocLinks.Kind.PLACE -> if (err) "Pilih dulu bagian yang dituju." else "Judul yang diketuk pembaca akan membuka bagian itu."
                v != null && raw.isNotBlank() -> "Membuka $v"
                err -> when (kinds[kind]) { DocLinks.Kind.MAIL -> "Tulis alamat email lengkap, misalnya nama@contoh.id."; DocLinks.Kind.PHONE -> "Tulis nomor telepon dengan angka, misalnya 0812 3456 7890."; else -> "Tulis alamat web lengkap, misalnya contoh.id/halaman." }
                else -> when (kinds[kind]) { DocLinks.Kind.MAIL -> "Penerima email saat tautan diketuk."; DocLinks.Kind.PHONE -> "Nomor yang ditelepon saat tautan diketuk."; else -> "https:// ditambahkan otomatis." }
            }
        }
        fun build() {
            area.removeAllViews()
            if (kinds[kind] == DocLinks.Kind.PLACE) {
                val places = a.book.places()
                val list = a.vbox().apply { background = a.shape(C.SURFACE, 16); setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(6)) }
                fun row(title: String, level: Int, on: Boolean, tap: () -> Unit) = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = a.dp(46); setPadding(a.dp(12 + 14 * (level - 1).coerceIn(0, 4)), a.dp(6), a.dp(12), a.dp(6))
                    background = if (on) a.shape(C.PRIMARY_C, 10) else a.rippleBg(10)
                    contentDescription = title + if (on) ", dipilih" else ""
                    add(a.tv(title, if (level <= 1) 15f else 14f, if (on) C.ON_PRIMARY_C else C.TEXT, level <= 1).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, w = 0, weight = 1f)
                    if (on) add(a.icon(R.drawable.ic_check, C.ON_PRIMARY_C, 18), w = a.dp(18), h = a.dp(18), side = 8)
                    setOnClickListener { haptic(this); tap() }
                }
                fun fill() {
                    list.removeAllViews()
                    list.add(row("Awal dokumen", 1, top) { top = true; picked = null; fill(); tell() })
                    for (p in places) list.add(row(p.title, p.level, !top && picked === p.para) { top = false; picked = p.para; fill(); tell() })
                }
                fill()
                area.add(list)
                if (places.isEmpty()) area.add(a.tv("Belum ada judul di dokumen ini. Beri gaya Judul 1 pada sebuah baris supaya bisa dituju.", 13f, C.MUTED), top = 8)
            } else {
                val f = fields.getOrPut(kind) {
                    a.field(when (kinds[kind]) { DocLinks.Kind.MAIL -> "nama@contoh.id"; DocLinks.Kind.PHONE -> "0812 3456 7890"; else -> "contoh.id/halaman" }).apply {
                        inputType = when (kinds[kind]) {
                            DocLinks.Kind.MAIL -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                            DocLinks.Kind.PHONE -> InputType.TYPE_CLASS_PHONE
                            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                        }
                        val from0 = (old ?: guess)?.takeIf { DocLinks.kind(it) == kinds[kind] || old != null && kinds[kind] == DocLinks.Kind.WEB && DocLinks.kind(it) == DocLinks.Kind.OTHER }
                        if (from0 != null) setText(if (kinds[kind] == DocLinks.Kind.WEB) from0 else DocLinks.pretty(from0))
                        addTextChangedListener(object : android.text.TextWatcher {
                            override fun afterTextChanged(s: android.text.Editable?) = tell()
                            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, n: Int) {}
                            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                        })
                    }
                }
                area.add(a.tv(when (kinds[kind]) { DocLinks.Kind.MAIL -> "Alamat email"; DocLinks.Kind.PHONE -> "Nomor telepon"; else -> "Alamat web" }, 12f, C.MUTED))
                area.add(f, top = 4)
            }
            tell()
        }
        pad.add(a.segmented(listOf("Web", "Email", "Telepon", "Bagian"), kind) { i ->
            val d = if (i > kind) 1 else -1
            kind = i
            area.swapContent(d * Motion.SHIFT_DP, 0) { build() }
            fields[i]?.let { showKeys(it) }
        }, top = if (fixed) 0 else 16)
        build()
        pad.add(area, top = 14)
        pad.add(hint, top = 6)
        fun done() {
            val v = value()
            if (v == null) { tell(true); (fields[kind] ?: area).shake(); return }
            val place = kinds[kind] == DocLinks.Kind.PLACE
            val t = if (fixed) null else ft.text.toString().trim().ifEmpty { if (place) v else DocLinks.pretty(v) }
            dismiss()
            applyLink(ed, from, to, t) { if (!place) v else if (top) "#_top" else a.book.linkTo(picked!!) }
        }
        pad.add(a.btn(if (old == null) "Sisipkan" else "Simpan", true, C.PRIMARY, R.drawable.ic_check) { done() }, top = 16)
        if (old != null) pad.add(a.btn("Lepas tautan", false, C.ACCENT, R.drawable.ic_link_off) { dismiss(); removeLink(ed, from) }, top = 8)
        body.add(pad)
        if (kinds[kind] != DocLinks.Kind.PLACE) showKeys(if (shown.isBlank() && old == null && !fixed) ft else fields[kind] ?: ft)
    }.keysUp()

    // ---- tautan otomatis

    /** Spasi baru saja diketik di posisi [at]: alamat web/email tepat sebelumnya menjadi tautan (langkah urungkan sendiri). */
    fun typedSpace(ed: ParaEdit, at: Int) {
        val t = ed.text ?: return
        val (r, url) = DocLinks.typed(t, at) ?: return
        if (r.any { k -> ed.fmtAt(k).let { it?.link != null || it?.note != null } }) return
        val word = t.substring(r.first, r.last + 1)
        ed.post {
            val now = ed.text ?: return@post
            if (r.last >= now.length || now.substring(r.first, r.last + 1) != word || a.isFinishing) return@post
            a.command {
                val f = ed.readFmts()
                for (k in r) f[k] = MarkRules.linked(f[k], url, linkLook)
                ed.setFmts(f)
            }
            val sp = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!sp.getBoolean("autolink", false)) { sp.edit().putBoolean("autolink", true).apply(); a.toast("Alamat dijadikan tautan. Ketuk panah Urungkan kalau tidak perlu.") }
        }
    }

    // =========================================================================================
    // Komentar
    // =========================================================================================

    private class Part(val p: EPara, val from: Int, val to: Int)

    /** Teks yang akan dikomentari: seleksi (boleh lintas paragraf), atau kata terdekat. */
    private fun target(): List<Part> {
        val span = a.spanParts()
        if (span != null) return span.map { (p, f, t) -> Part(p, f, t) }.filter { it.to > it.from }
        val ed = a.cur() ?: return emptyList()
        val s = minOf(ed.selectionStart, ed.selectionEnd); val e = maxOf(ed.selectionStart, ed.selectionEnd)
        if (e > s) return listOf(Part(ed.para, s, e))
        a.targetRange(ed)?.let { return listOf(Part(ed.para, it.first, it.last + 1)) }
        val t = ed.text?.toString().orEmpty()
        val b = t.substring(0, s.coerceIn(0, t.length)).indexOfLast { !it.isWhitespace() && it != NOTE_CHAR }
        if (b < 0) return if (t.isBlank()) emptyList() else listOf(Part(ed.para, 0, t.length))
        var f = b; while (f > 0 && !t[f - 1].isWhitespace() && t[f - 1] != NOTE_CHAR) f--
        return listOf(Part(ed.para, f, b + 1))
    }

    fun addComment() {
        val at = target()
        if (at.isEmpty()) { a.toast("Ketuk atau pilih dulu teks yang ingin dikomentari"); return }
        val quote = at.joinToString(" ") { plain(a.textOf(it.p).substring(it.from, it.to)) }
        a.sheet { body, dismiss ->
            a.sheetHeader(body, R.drawable.ic_comment_add, C.ACCENT, C.BLUE_BG, "Komentar baru", "“${quote.trim()}”", dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            val f = a.field("Tulis komentar", multi = true).apply { minLines = 3; maxLines = 8 }
            pad.add(f)
            val who = authorRow()
            pad.add(who.first, top = 10)
            pad.add(a.btn("Simpan komentar", true, C.PRIMARY, R.drawable.ic_check) {
                val t = f.text.toString().trim()
                if (t.isEmpty()) { f.shake(); return@btn }
                val name = who.second()
                dismiss()
                val c = DocComment(doc.newCommentId(), -1, name, CommentTones.initials(name), stamp(), t)
                a.command {
                    for (x in at) a.editorOf(x.p)?.let { ed -> val g = ed.readFmts(); for (k in x.from until minOf(x.to, g.size)) g[k] = g[k].plusCm(c.id); ed.setFmts(g) }
                    doc.comments = doc.comments + c
                    newId = c.id; growth = 0f
                }
                anim(0f, 1f, Motion.SLOW + 100L) { growth = it; repaint(c.id); if (it >= 1f) newId = -1 }
                a.pageBox.popBubble(c.id)
            }, top = 14)
            body.add(pad)
            showKeys(f)
        }.keysUp()
    }

    /** Nama yang tercatat sebagai penulis; pertama kali diminta, sesudahnya cukup satu baris yang bisa diketuk. */
    fun authorRow(hint: String = "Nama Anda, tampil di komentar"): Pair<View, () -> String> {
        val saved = author()
        val box = a.vbox()
        var field: EditText? = null
        fun ask(start: String) {
            box.removeAllViews()
            val f = a.field(hint).apply { setText(start); isSingleLine = true }
            field = f
            box.add(f)
        }
        if (saved == null) {
            ask("")
            // nama yang pernah diisi di "Data diri" formulir ditawarkan sebagai isian awal (terlihat, bisa diganti)
            val ctx = a.applicationContext
            Thread { val n = FormVault.load(ctx)["nama"].orEmpty(); if (n.isNotEmpty()) main.post { field?.let { if (it.isAttachedToWindow && it.text.isEmpty()) it.setText(n) } } }.start()
        } else box.add(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = a.dp(44)
            background = a.rippleBg(12)
            add(a.commentAvatar(CommentTones.initials(saved), tone(saved), 28), w = a.dp(28), h = a.dp(28))
            add(a.tv("Sebagai $saved", 14f, C.TEXT).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, w = 0, weight = 1f, side = 10)
            add(a.tv("Ganti", 13f, C.ACCENT, true), w = WRAP, side = 8)
            contentDescription = "Menulis sebagai $saved. Ketuk untuk mengganti nama"
            setOnClickListener { box.swapContent(0, 4) { ask(saved) }; field?.let { showKeys(it) } }
        })
        return box to {
            val n = field?.text?.toString()?.trim() ?: saved.orEmpty()
            if (n.isNotEmpty()) prefs().edit().putString("author", n.take(60)).apply()
            n.take(60).ifEmpty { "Pengguna DepUp" }
        }
    }
    private fun prefs() = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** Nama yang tercatat di komentar dan perubahan; belum pernah diisi = "Pengguna DepUp". */
    fun authorName(): String = author() ?: "Pengguna DepUp"
    val named get() = author() != null
    private fun author(): String? = prefs().getString("author", null)?.takeIf { it.isNotBlank() }

    private fun quoteOf(id: Int): String {
        val sb = StringBuilder()
        for (e in doc.allParas()) if (id in e.anno().cms) { if (sb.isNotEmpty()) sb.append(' '); e.fmts.forEachIndexed { k, f -> if (f.cm?.contains(id) == true && sb.length < 200) sb.append(e.text[k]) } }
        return plain(sb.toString()).replace('\n', ' ').trim()
    }

    private fun setComments(list: List<DocComment>) = a.command { doc.comments = list }

    /** Hapus percakapan [id] beserta sorotannya. */
    private fun deleteThread(id: Int) {
        a.pageBox.popBubble(id, show = false) {
            a.command {
                a.syncAll()
                doc.comments = doc.comments.filter { it.id != id && it.parent != id }
                for (e in doc.allParas()) {
                    if (id in e.points) e.points = e.points - id
                    if (id in e.anno().cms) a.editorOf(e)?.let { ed -> val g = ed.readFmts(); for (k in g.indices) g[k] = g[k].minusCm(id); ed.setFmts(g) }
                }
            }
            a.toast("Komentar dihapus. Ketuk panah Urungkan di atas untuk mengembalikan.")
        }
    }

    fun openThread(id: Int) {
        a.syncAll()
        val order = doc.liveComments().filter { it.parent < 0 }.map { it.id }
        if (id !in order) return
        a.hideKeys()
        focusThread(id)
        var cur = id
        val seat = { x: Int -> anchor[x]?.let { (p, off) -> reveal(p, off, 0.12f) } }
        seat(id)
        val d = a.sheet(dim = 0.18f) { body, dismiss ->
            val pad = a.vbox().apply { setPadding(a.dp(20), a.dp(4), a.dp(20), a.dp(16)) }
            lateinit var head: TalkHead
            val list = a.vbox()
            val reply = a.field("Balas", multi = true).apply { minLines = 1; maxLines = 5 }
            val send = a.iconBtn(R.drawable.ic_send, "Kirim balasan", C.ON_PRIMARY, 20) {}.apply { background = a.rippleBg(100, C.PRIMARY) }
            val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
            bar.add(reply, w = 0, weight = 1f); bar.addLast(send, 8, a.dp(48), a.dp(48))
            pad.add(bar, top = 12)
            // belum pernah menulis komentar: namanya diminta dulu, supaya tidak tercatat atas nama yang keliru
            val who = if (author() == null) authorRow().also { pad.add(it.first, top = 8) } else null
            val state = a.vbox()
            pad.add(state, top = 10)
            var editing = -1
            fun fill() {
                val root = doc.comments.firstOrNull { it.id == cur } ?: run { dismiss(); return }
                val k = order.indexOf(cur)
                val q = quoteOf(cur)
                head.show(k, order.size, when { doc.isFar(cur) -> "Menempel di kotak teks atau catatan"; q.isEmpty() -> "Menempel di paragraf ini"; else -> "“$q”" })
                list.removeAllViews()
                val thread = listOf(root) + doc.comments.filter { it.parent == cur }
                for (c in thread) list.add(message(c, thread.size, editing == c.id, { editing = if (editing == c.id) -1 else c.id; list.swapContent(0, 4) { fill() } }, {
                    if (c.parent < 0) { dismiss(); main.postDelayed({ deleteThread(c.id) }, 180) }
                    else { setComments(doc.comments.filter { it.id != c.id }); list.swapContent(0, 4) { fill() }; a.toast("Balasan dihapus. Ketuk panah Urungkan di atas untuk mengembalikan.") }
                }, { t -> editing = -1; if (t != c.text) setComments(doc.comments.map { if (it.id == c.id) it.copy(text = t) else it }); list.swapContent(0, 4) { fill() } }), top = if (c.parent < 0) 0 else 4)
                state.removeAllViews()
                state.add(a.btn(if (root.done) "Buka lagi" else "Tandai selesai", false, if (root.done) C.ACCENT else C.SUCCESS, if (root.done) R.drawable.ic_undo else R.drawable.ic_check) {
                    val on = !root.done
                    setComments(doc.comments.map { if (it.id == cur || it.parent == cur) it.copy(done = on) else it })     // seperti Word: seluruh percakapan
                    if (on) dismiss() else state.swapContent(0, 4) { fill() }
                })
                bar.visibility = if (root.done) View.GONE else View.VISIBLE
                who?.first?.visibility = if (root.done || author() != null) View.GONE else View.VISIBLE
            }
            fun go(step: Int) {
                val n = order.getOrNull(order.indexOf(cur) + step) ?: return
                cur = n; editing = -1
                focusThread(n); seat(n)
                pad.swapContent(0, step * 6) { fill(); }
            }
            head = TalkHead(a, order.size > 1, dismiss, ::go)
            pad.addView(head.view, 0); pad.addView(list, 1, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = a.dp(10) })
            send.setOnClickListener {
                val t = reply.text.toString().trim()
                if (t.isEmpty()) { reply.shake(); return@setOnClickListener }
                haptic(send); send.boing(0.7f)
                val name = who?.second?.invoke() ?: author().orEmpty()
                who?.first?.visibility = View.GONE
                setComments(doc.comments + DocComment(doc.newCommentId(), cur, name, CommentTones.initials(name), stamp(), t))
                reply.setText("")
                fill()
                (list.getChildAt(list.childCount - 1))?.shiftIn(0, Motion.SHIFT_DP)
            }
            fill()
            body.add(pad)
        }
        d.setOnDismissListener { focusThread(-1) }
    }

    /** Satu pesan di percakapan: penulis, waktu, isi; tombol titik tiga membuka Ubah & Hapus. */
    private fun message(c: DocComment, count: Int, edit: Boolean, toggle: () -> Unit, delete: () -> Unit, save: (String) -> Unit): View {
        val tools = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        val dots = if (edit) null else a.iconBtn(R.drawable.ic_more, "Tindakan untuk komentar ${c.author.ifBlank { "Tanpa nama" }}", C.MUTED, 20) { tools.showIf(tools.visibility != View.VISIBLE) }
        return a.commentRow(c, tone(c.author), dots) {
            if (edit) {
                val f = a.field("Isi komentar", multi = true).apply { minLines = 2; maxLines = 8; setText(c.text); setSelection(text.length) }
                add(f, top = 6)
                val acts = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                acts.add(a.btn("Simpan", true, C.PRIMARY) { val t = f.text.toString().trim(); if (t.isEmpty()) f.shake() else save(t) }, w = 0, weight = 1f)
                acts.addLast(a.btn("Batal", false) { toggle() }, 8, weight = 1f)
                add(acts, top = 8)
                f.post { showKeys(f) }
            } else {
                add(a.markText(c.text, selectable = !a.secureMode), top = 2)
                if (!c.rich) tools.add(a.smallAction("Ubah", R.drawable.ic_edit, C.TEXT) { toggle() }, w = WRAP)
                tools.add(a.smallAction(if (c.parent < 0 && count > 1) "Hapus percakapan" else "Hapus", R.drawable.ic_trash, C.ERROR) { delete() }, w = WRAP, side = if (c.rich) 0 else 8)
                if (c.rich) add(a.tv("Memuat tabel atau gambar: isinya diubah di Word.", 12f, C.MUTED), top = 4)
                add(tools, top = 4)
            }
        }
    }

    private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())

    /** Semua komentar dokumen: disaring terbuka / selesai, ketuk untuk menuju teksnya. */
    fun listComments() {
        a.syncAll()
        val all = doc.liveComments()
        val roots = all.filter { it.parent < 0 }
        a.sheet { body, dismiss ->
            val open = roots.count { !it.done }
            a.sheetHeader(body, R.drawable.ic_chat, C.ACCENT, C.BLUE_BG, "Komentar", if (roots.isEmpty()) "" else "$open terbuka, ${roots.size - open} selesai", dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            if (roots.isEmpty()) {
                pad.add(a.emptyState(R.drawable.ic_chat, "Belum ada komentar", "Pilih sebagian teks, lalu tulis komentar untuk Anda sendiri atau rekan yang membaca.", "Tulis komentar") { dismiss(); main.postDelayed({ addComment() }, 200) })
                body.add(pad); return@sheet
            }
            val list = a.vbox()
            var which = if (open > 0) 1 else 0
            fun fill() {
                list.removeAllViews()
                val show = roots.filter { which == 0 || (which == 1) == !it.done }
                if (show.isEmpty()) { list.add(a.tv(if (which == 1) "Semua komentar sudah selesai." else "Belum ada komentar yang selesai.", 14f, C.MUTED).apply { gravity = Gravity.CENTER; setPadding(0, a.dp(20), 0, a.dp(20)) }); return }
                a.fillSlow(list, show) { c -> a.commentCard(c, tone(c.author), quoteOf(c.id), all.count { it.parent == c.id }) { dismiss(); main.postDelayed({ openThread(c.id) }, 220) } }
            }
            if (open in 1 until roots.size) pad.add(a.segmented(listOf("Semua", "Terbuka", "Selesai"), which) { i -> val s = if (i > which) 1 else -1; which = i; list.swapContent(s * Motion.SHIFT_DP, 0) { fill() } })
            else which = 0
            fill()
            pad.add(list, top = 12)
            pad.add(a.btn("Komentar baru", false, C.ACCENT, R.drawable.ic_comment_add) { dismiss(); main.postDelayed({ addComment() }, 200) }, top = 14)
            body.add(pad)
        }
    }

    // =========================================================================================
    // Catatan kaki & akhir
    // =========================================================================================

    fun insertNote() {
        if (a.spanActive()) a.clearSpan()
        val ed = a.cur() ?: run { a.toast("Ketuk dulu posisi nomor catatannya di dokumen"); return }
        val at = maxOf(ed.selectionStart, ed.selectionEnd).coerceIn(0, ed.length())
        val before = ed.text?.substring(maxOf(0, at - 60), at)?.let(::plain)?.trim().orEmpty()
        a.sheet { body, dismiss ->
            a.sheetHeader(body, R.drawable.ic_footnote, C.ACCENT, C.BLUE_BG, "Catatan baru", if (before.isEmpty()) "Nomornya di posisi kursor" else "Nomornya sesudah “…${before.takeLast(32)}”", dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            var end = false
            val hint = a.tv("Ditulis di kaki halaman tempat nomornya berada.", 13f, C.MUTED)
            pad.add(a.segmented(listOf("Kaki halaman", "Akhir dokumen"), 0) { i -> end = i == 1; hint.morphText(if (end) "Dikumpulkan sesudah teks terakhir dokumen." else "Ditulis di kaki halaman tempat nomornya berada.") })
            pad.add(hint, top = 8)
            val f = a.field("Isi catatan", multi = true).apply { minLines = 3; maxLines = 8 }
            pad.add(f, top = 12)
            pad.add(a.btn("Sisipkan catatan", true, C.PRIMARY, R.drawable.ic_check) {
                val t = f.text.toString().trim()
                if (t.isEmpty()) { f.shake(); return@btn }
                dismiss()
                val r = doc.newNoteRef(end)
                a.command {
                    ed.sync()
                    val p = ed.para
                    val i = at.coerceIn(0, p.text.length)
                    val near = p.fmts.getOrNull(i - 1)
                    // bentuk nomornya mengikuti teks di sebelahnya, tanpa warna tautan
                    val look = (if (near == null || near.note != null || near.link != null) MarkRules.plainLook(p.fmts, i, i, linkLook) else near.look).copy(va = 1, note = r)
                    val cm = p.fmts.getOrNull(i - 1)?.cm?.filter { p.fmts.getOrNull(i)?.cm?.contains(it) == true }?.ifEmpty { null }
                    doc.notes = doc.notes + (r to DocNote(r, t))
                    p.text = p.text.substring(0, i) + NOTE_CHAR + p.text.substring(i)
                    p.fmts = p.fmts.copyOfRange(0, i) + look.copy(cm = cm) + p.fmts.copyOfRange(i, p.fmts.size)
                    ed.bind(p)
                    runCatching { ed.setSelection(i + 1) }
                }
                a.toast(if (end) "Catatan akhir ${label(r)} ditambahkan di akhir dokumen" else "Catatan kaki ${label(r)} ditambahkan di kaki halaman")
                a.pageBox.post { a.pageBox.flashFoot(r) }
            }, top = 14)
            body.add(pad)
            showKeys(f)
        }.keysUp()
    }

    /** Baca & ubah catatan [r]. */
    fun openNote(r: NoteRef) {
        val n = doc.notes[r] ?: run { a.toast("Isi catatan ini tidak ada di berkas"); return }
        a.hideKeys()
        a.sheet { body, dismiss ->
            val name = spoken(r).replaceFirstChar { it.uppercase() }.trim()
            a.sheetHeader(body, R.drawable.ic_footnote, C.ACCENT, C.BLUE_BG, name, if (n.rich) "Memuat tabel atau gambar: isinya diubah di Word" else "Ketuk teksnya untuk mengubah", dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            val f = a.field("Isi catatan", multi = true).apply { minLines = 3; maxLines = 12; setText(n.text) }
            if (n.rich) pad.add(a.tv(n.text, 15f, C.TEXT)) else pad.add(f)
            val save = a.btn("Simpan", true, C.PRIMARY, R.drawable.ic_check) {
                val t = f.text.toString().trim()
                if (t.isEmpty()) { f.shake(); return@btn }
                dismiss()
                if (t != n.text) { a.command { doc.notes = doc.notes + (r to n.copy(text = t)) }; a.pageBox.post { a.pageBox.flashFoot(r) } }
            }
            if (!n.rich) pad.add(save, top = 14)
            val more = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            more.add(a.btn("Ke nomor", false, C.ACCENT, R.drawable.ic_search) { dismiss(); findNote(r)?.let { (p, k) -> jump(p, k, k + 1) } }, w = 0, weight = 1f)
            more.addLast(a.btn("Hapus", false, C.ERROR, R.drawable.ic_trash) { dismiss(); deleteNote(r) }, 8, weight = 1f)
            pad.add(more, top = 8)
            body.add(pad)
        }.keysUp()
    }

    private fun findNote(r: NoteRef): Pair<EPara, Int>? {
        a.syncAll()
        for (e in doc.allParas()) if (r in e.anno().notes) return e to e.fmts.indexOfFirst { it.note == r }
        return null
    }

    private fun deleteNote(r: NoteRef) {
        val (p, k) = findNote(r) ?: return
        val ed = a.editorOf(p) ?: return
        a.command { ed.text?.delete(k, k + 1) }      // pemberitahuannya dari [notesEdited]
    }

    /** Daftar semua catatan dokumen. */
    fun listNotes() {
        refresh()
        val refs = labels.keys.toList()
        a.sheet { body, dismiss ->
            a.sheetHeader(body, R.drawable.ic_footnote, C.ACCENT, C.BLUE_BG, "Catatan kaki dan akhir", if (refs.isEmpty()) "" else "${refs.size} catatan", dismiss)
            val pad = a.vbox().apply { setPadding(a.dp(20), 0, a.dp(20), a.dp(20)) }
            if (refs.isEmpty()) pad.add(a.emptyState(R.drawable.ic_footnote, "Belum ada catatan", "Taruh kursor sesudah kata yang ingin diberi sumber atau penjelasan, lalu sisipkan catatan.", "Sisipkan catatan") { dismiss(); main.postDelayed({ insertNote() }, 200) })
            else {
                val list = a.vbox()
                a.fillSlow(list, refs) { r -> a.noteCard(label(r), doc.notes[r]?.text.orEmpty(), r.end, spoken(r)) { dismiss(); main.postDelayed({ openNote(r) }, 220) } }
                pad.add(list)
                pad.add(a.btn("Catatan baru", false, C.ACCENT, R.drawable.ic_plus) { dismiss(); main.postDelayed({ insertNote() }, 200) }, top = 14)
            }
            body.add(pad)
        }
    }

    // =========================================================================================
    // Lompat & papan ketik
    // =========================================================================================

    /** Gulir ke huruf [from] paragraf [p], lalu kilatkan [from]..[to]. */
    fun jump(p: EPara, from: Int, to: Int) {
        reveal(p, from, 0.3f) { a.editorOf(p)?.flash(from, to) }
    }

    /** Gulir sehingga baris huruf [off] berada di [frac] tinggi layar tulis; [end] dijalankan setibanya. */
    private fun reveal(p: EPara, off: Int, frac: Float, again: Boolean = true, end: () -> Unit = {}) {
        a.ensureRendered()
        a.editorOf(p)?.let { ensureAttached(it) }
        // paragrafnya baru dibangun: tunggu tata letaknya sekali
        val y = lineY(p, off, -1) ?: run { if (again) a.pageBox.post { reveal(p, off, frac, false, end) }; return }
        a.bring(a.pageBox, y, frac, end)
    }

    private fun showKeys(f: EditText) = f.postDelayed({
        if (!f.isAttachedToWindow) return@postDelayed
        f.requestFocus(); f.setSelection(f.text.length)
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(f, 0)
    }, if (Motion.on()) 260 else 60)

    private fun android.app.Dialog.keysUp() { window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }

    companion object {
        private const val PREFS = "depup_doc_marks"
        fun plain(s: CharSequence): String = if (s.indexOf(NOTE_CHAR) < 0) s.toString() else s.toString().replace(NOTE_CHAR.toString(), "")
    }
}

/** Tindakan kecil di dalam percakapan: ikon + label, setinggi target sentuh. */
internal fun Context.smallAction(label: String, icon: Int, color: Int, onClick: () -> Unit): TextView = tv(label, 13f, color, true).apply {
    leadingIcon(icon, color, 16)
    gravity = Gravity.CENTER_VERTICAL
    minHeight = dp(40)
    setPadding(dp(10), 0, dp(12), 0)
    background = rippleBg(100, C.SURFACE2)
    isClickable = true; isFocusable = true
    setOnClickListener { haptic(this); onClick() }
    springPress(0.94f)
}
