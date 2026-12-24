package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Isian satu baris daftar centang. Tombol hapus (⌫) di awal baris diteruskan ke [onBackAtStart] — dari papan ketik
 * layar (lewat InputConnection, karena banyak papan ketik tidak mengirim tombol hapus sebagai KeyEvent) maupun fisik.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
private class ItemEdit(ctx: Context) : GlassEdit(ctx) {
    /** true = sudah ditangani (baris digabung/dihapus). */
    var onBackAtStart: (() -> Boolean)? = null

    private fun atStart() = selectionStart == 0 && selectionEnd == 0

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(ic, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && afterLength == 0 && atStart() && onBackAtStart?.invoke() == true) return true
                return super.deleteSurroundingText(beforeLength, afterLength)
            }
            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && afterLength == 0 && atStart() && onBackAtStart?.invoke() == true) return true
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DEL && atStart() && onBackAtStart?.invoke() == true) return true
        return super.onKeyDown(keyCode, event)
    }

    // Enter (papan ketik fisik) ditangani saat ditekan; saat dilepas fokus sudah di item baru — jangan pindah fokus lagi.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) return true
        return super.onKeyUp(keyCode, event)
    }
}

/** Isi catatan teks (menu seleksi kaca dari [GlassEdit]; onSel menyalakan tombol Tebal/Miring). */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
private class BodyEdit(ctx: Context) : GlassEdit(ctx)

private val BULLET_LINE = Regex("""^(\s*)\u2022 (.*)$""")
private val NUMBER_LINE = Regex("""^(\s*)(\d{1,3})([.)]) (.*)$""")
private val BULLET_PREFIX = Regex("""^\s*\u2022 """)
private val NUMBER_PREFIX = Regex("""^\s*\d{1,3}[.)] """)

private fun watch(f: (String) -> Unit) = object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
    override fun afterTextChanged(s: Editable?) = f(s?.toString() ?: "")
}

/**
 * Editor catatan: judul + teks bebas, atau daftar centang (Enter = item baru, hapus di awal item = gabung ke item
 * sebelumnya). Tersimpan otomatis (offline) beberapa saat setelah berhenti mengetik dan saat layar ditinggalkan;
 * widget di layar utama ikut diperbarui. Catatan baru yang tetap kosong tidak disimpan.
 */
class NoteEditActivity : AppCompatActivity() {

    /** Tutup = mengecil kembali ke ikon/kartu asalnya ([Hero]); tanpa asal → tutup biasa. */
    override fun finish() { if (!Hero.close(this)) super.finish() }
    companion object {
        const val EXTRA_ID = "depup_note_id"
        const val EXTRA_CHECKLIST = "depup_note_checklist"
        /** Buka langsung dengan papan ketik (catatan kosong yang baru dibuat dari widget). */
        const val EXTRA_FOCUS = "depup_note_focus"
        private const val SAVE_DELAY = 600L
        private const val STATE_NOTE = "depup_note_state"
        private const val STATE_ID = "depup_note_state_id"
        private const val STATE_FRESH = "depup_note_fresh"
        private const val STATE_SAVED = "depup_note_saved"
    }

    private class Row(val item: NoteItem, val view: LinearLayout, val box: ImageView, val et: ItemEdit, val del: ImageView)

    private lateinit var note: Note
    /** Catatan baru dari layar ini: selama masih kosong tidak disimpan (dan dibuang saat ditutup). */
    private var fresh = false
    /** Waktu ubah versi tersimpan yang sedang ditampilkan (0 = belum pernah tersimpan) — pembanding perubahan dari widget. */
    private var savedAt = 0L
    private var dirty = false
    private var touched = false
    private var deleted = false
    /** Teks diubah oleh kode (bukan pengguna): pengamat teks tidak bereaksi. */
    private var muting = false

    private lateinit var scroll: ScrollView
    private lateinit var titleEt: EditText
    private lateinit var meta: TextView
    private lateinit var pinBtn: ImageView
    private var bodyEt: EditText? = null
    private var itemsBox: LinearLayout? = null
    private val rows = ArrayList<Row>()
    private val handler = Handler(Looper.getMainLooper())
    private val saver = Runnable { saveNow() }

    private fun ready() = ::note.isInitialized

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restored = savedInstanceState?.getString(STATE_NOTE)?.let { s ->
            try { NoteCodec.decode(s).firstOrNull() } catch (_: Exception) { null }
        } ?: savedInstanceState?.getLong(STATE_ID, -1L)?.takeIf { it >= 0 }?.let { Notes.get(this, it) }
        var focus = intent.getBooleanExtra(EXTRA_FOCUS, false)
        if (restored != null && savedInstanceState != null) {
            note = restored
            fresh = savedInstanceState.getBoolean(STATE_FRESH)
            savedAt = savedInstanceState.getLong(STATE_SAVED)
            focus = false
        } else {
            val id = intent.getLongExtra(EXTRA_ID, -1L)
            if (id >= 0) {
                val n = Notes.get(this, id)
                if (n == null) { toast("Catatan ini sudah dihapus"); finish(); return }
                note = n
                savedAt = n.updated
            } else {
                note = Note(Notes.newId(this), checklist = intent.getBooleanExtra(EXTRA_CHECKLIST, false))
                if (note.checklist) note.items.add(NoteItem(""))
                fresh = true
                focus = true
            }
        }
        onBackPressedDispatcher.addCallback(this, PreviewBack(this) { close() })
        window.setSoftInputMode(
            (if (focus) WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE else WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN) or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        build(focus)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!ready()) return
        outState.putLong(STATE_ID, note.id)
        outState.putBoolean(STATE_FRESH, fresh)
        outState.putLong(STATE_SAVED, savedAt)
        val s = NoteCodec.encode(listOf(note))
        if (s.length < 200_000) outState.putString(STATE_NOTE, s)   // catatan raksasa: dibaca ulang dari penyimpanan
    }

    override fun onResume() {
        super.onResume()
        if (!ready() || deleted || savedAt == 0L) return
        // Item bisa dicentang dari widget selama layar ini di belakang: tampilkan versi terbaru.
        val cur = Notes.get(this, note.id)
        if (cur == null) { toast("Catatan ini sudah dihapus"); deleted = true; finish(); return }
        if (cur.updated != savedAt && !dirty) {
            note = cur
            savedAt = cur.updated
            build(focus = false)
        }
    }

    override fun onPause() {
        super.onPause()
        if (ready()) saveNow()
    }

    override fun onDestroy() {
        handler.removeCallbacks(saver)
        super.onDestroy()
    }

    private fun close() {
        if (ready()) {
            saveNow()
            if (fresh && note.blank && touched && !deleted) toast("Catatan kosong tidak disimpan")
        }
        finish()
    }

    // ------------------------------------------------------------------ simpan

    private fun changed() {
        dirty = true
        touched = true
        handler.removeCallbacks(saver)
        handler.postDelayed(saver, SAVE_DELAY)
    }

    private fun saveNow() {
        handler.removeCallbacks(saver)
        if (!dirty || deleted) return
        dirty = false
        if (fresh && note.blank) {
            // catatan baru yang dikosongkan lagi: jangan tinggalkan catatan kosong
            if (savedAt != 0L) { Notes.delete(this, note.id); savedAt = 0L }
            paintMeta()
            return
        }
        savedAt = Notes.save(this, note)
        note.updated = savedAt
        paintMeta()
    }

    // ------------------------------------------------------------------ tampilan

    private fun build(focus: Boolean) {
        rows.clear(); bodyEt = null; itemsBox = null
        val pageColor = NoteViews.page(note.color)
        val mu = NoteViews.muted(note.color)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pageColor) }

        // bilah atas: kapsul kaca melayang
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        bar.add(icon(R.drawable.ic_back, C.TEXT, 24).asButton("Kembali").apply { setOnClickListener { close() } }, w = dp(48), h = dp(48))
        bar.add(View(this), w = 0, h = dp(1), weight = 1f)
        pinBtn = icon(R.drawable.ic_pin, C.TEXT, 24).asButton("Sematkan").apply { setOnClickListener { togglePin() } }
        bar.add(pinBtn, w = dp(48), h = dp(48))
        paintPin()
        bar.add(icon(R.drawable.ic_palette, C.TEXT, 24).asButton("Warna catatan").apply { setOnClickListener { colorSheet() } },
            w = dp(48), h = dp(48))
        bar.add(icon(if (note.checklist) R.drawable.ic_note else R.drawable.ic_checklist, C.TEXT, 24)
            .asButton(if (note.checklist) "Jadikan teks biasa" else "Jadikan daftar centang").apply { setOnClickListener { toggleMode() } },
            w = dp(48), h = dp(48))
        bar.add(icon(R.drawable.ic_more, C.TEXT, 22).asButton("Opsi lain").apply { setOnClickListener { more() } }, w = dp(48), h = dp(48))
        root.add(bar)

        val col = vbox().apply { setPadding(dp(22), dp(4), dp(22), dp(40)) }
        titleEt = plainEdit("Judul", 22f, bold = true).apply {
            setText(note.title)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setHorizontallyScrolling(false)
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, action, ev ->
                if (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE ||
                    (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) { focusContent(start = true); true }
                else false
            }
            addTextChangedListener(watch { t -> if (!muting) { note.title = t; changed() } })
        }
        col.add(titleEt)
        meta = tv("", 12f, mu).apply { maxLines = 1 }
        col.add(meta, top = 0)
        if (note.checklist) buildItems(col) else buildBody(col)

        scroll = ScrollView(this).apply {
            isFillViewport = true; addView(col)
            setOnScrollChangeListener { v, _, _, _, _ -> SelectionGlass.scrolled(v) }   // menu seleksi kaca menyingkir
        }
        root.add(scroll, h = 0, weight = 1f)
        if (!note.checklist) root.add(formatBar())   // jadi bilah kaca bawah (di atas papan ketik)
        setContentView(Glass.scaffold(root, floatTop = true))
        paintFormat()
        // jendela & bilah sistem berwarna kertas catatan (bilah status/navigasi transparan di Android 15+)
        paintBars(pageColor)
        paintMeta()
        if (focus) focusContent(start = false)
    }

    /** Jendela & bilah sistem berwarna kertas catatan (di Android 15+ bilahnya transparan: latar jendela yang tampil). */
    @Suppress("DEPRECATION")
    private fun paintBars(c: Int) {
        window.setBackgroundDrawable(ColorDrawable(c))
        Theme.apply(this, c)
        if (!Edge.on(this)) window.navigationBarColor = c
    }

    private fun plainEdit(hint: String, sp: Float, bold: Boolean = false, edit: EditText = GlassEdit(this)): EditText = edit.apply {
        this.hint = hint
        setHintTextColor(NoteViews.muted(note.color))
        setTextColor(C.TEXT)
        textSize = sp
        typeface = if (bold) Fonts.head(this@NoteEditActivity) else Fonts.body(this@NoteEditActivity)
        background = null
        setPadding(0, dp(8), 0, dp(8))
        setLineSpacing(0f, 1.2f)
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }

    private fun buildBody(col: LinearLayout) {
        val body = BodyEdit(this)
        val et = plainEdit("Tulis catatan…", 16f, edit = body).apply {
            // isi + format tebal/miring tersimpan
            val sb = android.text.SpannableStringBuilder(note.body)
            for (m in note.marks) {
                val a = m[0].coerceIn(0, sb.length); val b = m[1].coerceIn(a, sb.length)
                if (b <= a) continue
                if (m[2] and Note.BOLD != 0) sb.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
                if (m[2] and Note.ITALIC != 0) sb.setSpan(StyleSpan(Typeface.ITALIC), a, b, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            }
            setText(sb)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            gravity = Gravity.TOP or Gravity.START
            minHeight = dp(160)
            addTextChangedListener(BodyWatcher())
        }
        body.onSel = { paintFormat() }
        bodyEt = et
        col.add(et, top = 8, h = 0, weight = 1f)
    }

    // ------------------------------------------------------------------ format teks: poin, nomor, tebal, miring

    private var fmtBold: View? = null
    private var fmtItalic: View? = null

    /**
     * Daftar otomatis: "- " / "* " di awal baris → "• "; Enter di baris berpoin/bernomor ("1. ", "2) ") melanjutkan
     * poin / nomor berikutnya; Enter di poin kosong mengakhiri daftar.
     */
    private inner class BodyWatcher : TextWatcher {
        private var at = -1
        private var count = 0
        override fun beforeTextChanged(s: CharSequence?, start: Int, c: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, c: Int) { if (!muting) { at = start; count = c } }
        override fun afterTextChanged(e: Editable?) {
            if (e == null || muting) return
            if (count == 1 && at in 0 until e.length) {
                muting = true
                try { if (e[at] == ' ') autoBullet(e, at) else if (e[at] == '\n') autoContinue(e, at) } finally { muting = false }
            }
            at = -1
            syncBody(e)
        }
    }

    private fun syncBody(e: Editable) {
        note.body = e.toString()
        note.marks = collectMarks(e)
        changed()
    }

    private fun autoBullet(e: Editable, sp: Int) {
        val ls = e.lastIndexOf('\n', sp - 1) + 1
        val pre = e.subSequence(ls, sp + 1).toString()
        if (pre.trimStart() == "- " || pre.trimStart() == "* ") {
            val ind = pre.length - pre.trimStart().length
            e.replace(ls + ind, sp + 1, "\u2022 ")
        }
    }

    private fun autoContinue(e: Editable, nl: Int) {
        val ls = e.lastIndexOf('\n', nl - 1) + 1
        val line = e.subSequence(ls, nl).toString()
        val b = BULLET_LINE.matchEntire(line)
        val n = NUMBER_LINE.matchEntire(line)
        val (ind, rest, next) = when {
            b != null -> Triple(b.groupValues[1], b.groupValues[2], "\u2022 ")
            n != null -> Triple(n.groupValues[1], n.groupValues[4], "${(n.groupValues[2].toIntOrNull() ?: 0) + 1}${n.groupValues[3]} ")
            else -> return
        }
        if (rest.isBlank()) e.delete(ls, nl + 1)          // poin kosong + Enter = selesai daftar
        else e.insert(nl + 1, ind + next)
    }

    /** Poin / nomor untuk baris-baris yang dipilih (atau baris kursor): dipasang, atau dilepas bila sudah. */
    private fun toggleList(numbered: Boolean) {
        val et = bodyEt ?: return
        val e = et.text
        val a = minOf(et.selectionStart, et.selectionEnd).coerceAtLeast(0)
        val z = maxOf(et.selectionStart, et.selectionEnd).coerceAtLeast(0)
        val start = e.lastIndexOf('\n', a - 1) + 1
        val lines = ArrayList<Int>()
        var p = start
        while (true) {
            lines.add(p)
            val nl = e.indexOf('\n', p)
            if (nl < 0 || nl >= z) break
            p = nl + 1
        }
        fun lineText(ls: Int) = e.subSequence(ls, e.indexOf('\n', ls).let { if (it < 0) e.length else it }).toString()
        val already = lines.all { lt -> if (numbered) NUMBER_LINE.matches(lineText(lt)) else BULLET_LINE.matches(lineText(lt)) }
        muting = true
        try {
            // dari baris terakhir ke pertama: posisi baris sebelumnya tidak bergeser oleh perubahan
            for ((k, ls) in lines.withIndex().reversed()) {
                val t = lineText(ls)
                val old = (BULLET_PREFIX.find(t) ?: NUMBER_PREFIX.find(t))?.value?.length ?: 0
                val ind = t.length - t.trimStart().length
                val repl = if (already) "" else if (numbered) "${k + 1}. " else "\u2022 "
                if (old > 0) e.replace(ls + ind, ls + old, repl) else e.insert(ls + ind, repl)
            }
        } finally { muting = false }
        haptic(et)
        syncBody(e)
    }

    private fun hasStyle(e: Spanned, at: Int, style: Int): Boolean =
        e.getSpans(maxOf(0, at - 1), at, StyleSpan::class.java).any {
            it.style == style && e.getSpanStart(it) <= maxOf(0, at - 1) && e.getSpanEnd(it) >= at &&
                (e.getSpanEnd(it) > e.getSpanStart(it) || e.getSpanFlags(it) and Spanned.SPAN_INCLUSIVE_INCLUSIVE == Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        } || e.getSpans(at, at, StyleSpan::class.java).any { it.style == style && e.getSpanStart(it) == at && e.getSpanEnd(it) == at }

    /** Tebal / miring: untuk teks terpilih (dipasang, atau dilepas bila seluruhnya sudah), atau untuk ketikan berikutnya. */
    private fun toggleStyle(style: Int) {
        val et = bodyEt ?: return
        val e = et.text
        val a = minOf(et.selectionStart, et.selectionEnd)
        val z = maxOf(et.selectionStart, et.selectionEnd)
        if (a < 0) return
        val spans = e.getSpans(a, z, StyleSpan::class.java).filter { it.style == style }
        if (a == z) {
            val on = hasStyle(e, a, style)
            if (on) {
                // pisah span di kursor: ketikan berikutnya tidak lagi bergaya ini
                for (sp in e.getSpans(a, a, StyleSpan::class.java).filter { it.style == style }) {
                    val s0 = e.getSpanStart(sp); val e0 = e.getSpanEnd(sp)
                    e.removeSpan(sp)
                    if (s0 < a) e.setSpan(StyleSpan(style), s0, a, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (e0 > a) e.setSpan(StyleSpan(style), a, e0, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
                }
            } else e.setSpan(StyleSpan(style), a, a, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        } else {
            val covered = BooleanArray(z - a)
            for (sp in spans) for (i in maxOf(a, e.getSpanStart(sp)) until minOf(z, e.getSpanEnd(sp))) covered[i - a] = true
            val all = covered.all { it }
            for (sp in spans) {
                val s0 = e.getSpanStart(sp); val e0 = e.getSpanEnd(sp)
                e.removeSpan(sp)
                if (s0 < a) e.setSpan(StyleSpan(style), s0, a, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (e0 > z) e.setSpan(StyleSpan(style), z, e0, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
            }
            if (!all) e.setSpan(StyleSpan(style), a, z, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
        }
        haptic(et)
        syncBody(e)
        paintFormat()
    }

    private fun collectMarks(e: Spanned): MutableList<IntArray> {
        // per karakter → rentang bergaya sama (tumpang tindih / bersebelahan digabung)
        val n = e.length
        if (n == 0) return mutableListOf()
        val f = IntArray(n)
        for (sp in e.getSpans(0, n, StyleSpan::class.java)) {
            val bit = when (sp.style) { Typeface.BOLD -> Note.BOLD; Typeface.ITALIC -> Note.ITALIC; Typeface.BOLD_ITALIC -> Note.BOLD or Note.ITALIC; else -> 0 }
            if (bit == 0) continue
            for (i in e.getSpanStart(sp).coerceAtLeast(0) until e.getSpanEnd(sp).coerceAtMost(n)) f[i] = f[i] or bit
        }
        val out = mutableListOf<IntArray>()
        var i = 0
        while (i < n) {
            if (f[i] == 0) { i++; continue }
            var j = i
            while (j < n && f[j] == f[i]) j++
            out.add(intArrayOf(i, j, f[i]))
            i = j
        }
        return out
    }

    /**
     * Keadaan tombol format mencerminkan PILIHAN sebenarnya (Modul 10): 2 = seluruh teks terpilih bergaya, 1 = campuran
     * (sebagian), 0 = tidak. Tanpa pilihan → gaya di kursor (ketikan berikutnya).
     */
    private fun styleState(e: Spanned, a: Int, z: Int, style: Int): Int {
        if (a >= z) return if (hasStyle(e, a, style)) 2 else 0
        var covered = 0; var total = 0
        val spans = e.getSpans(a, z, StyleSpan::class.java).filter { it.style == style }
        for (i in a until z) {
            if (e[i] == '\n') continue
            total++
            if (spans.any { e.getSpanStart(it) <= i && e.getSpanEnd(it) > i }) covered++
        }
        return when { total == 0 || covered == 0 -> 0; covered == total -> 2; else -> 1 }
    }

    private fun paintFormat() {
        val et = bodyEt ?: return
        val a = maxOf(0, minOf(et.selectionStart, et.selectionEnd)); val z = maxOf(et.selectionStart, et.selectionEnd)
        fun paint(v: View?, state: Int) {
            v ?: return
            val on = state == 2
            if (on && !v.isActivated && v.isShown) v.boing(0.8f)   // tombol menyala: memantul kecil
            // campuran: wadah netral + huruf biru (tidak hanya warna: wadahnya berbeda dari aktif & mati)
            v.background = rippleBg(100, when (state) { 2 -> C.PRIMARY_C; 1 -> C.SURFACE3; else -> null })
            v.isActivated = on
            v.isSelected = on   // pembaca layar: terpilih / tidak
            if (android.os.Build.VERSION.SDK_INT >= 30)
                v.stateDescription = when (state) { 2 -> "Aktif"; 1 -> "Sebagian"; else -> "Tidak aktif" }
            (v as? TextView)?.setTextColor(if (state > 0) C.PRIMARY else C.TEXT)
        }
        paint(fmtBold, styleState(et.text, a, z, Typeface.BOLD))
        paint(fmtItalic, styleState(et.text, a, z, Typeface.ITALIC))
    }

    /** Bilah format di bawah (kaca, di atas papan ketik): tebal, miring, poin, nomor. */
    private fun formatBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Space.SM), dp(Space.XXS), dp(Space.SM), dp(Space.XXS))   // Modul 09: token jarak
        }
        fun glyph(t: String, desc: String, style: Int, serif: Boolean = false, onClick: () -> Unit): TextView = TextView(this).apply {
            text = t; textSize = 18f; setTextColor(C.TEXT); gravity = Gravity.CENTER
            typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, style)
            includeFontPadding = false
            contentDescription = desc; tooltipText = desc
            background = rippleBg(100)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
        }
        fmtBold = glyph("B", "Tebal", Typeface.BOLD) { toggleStyle(Typeface.BOLD) }
        fmtItalic = glyph("I", "Miring", Typeface.BOLD_ITALIC, serif = true) { toggleStyle(Typeface.ITALIC) }
        bar.add(fmtBold!!, w = dp(Space.TOUCH), h = dp(Space.TOUCH))
        bar.add(fmtItalic!!, w = dp(Space.TOUCH), h = dp(Space.TOUCH))
        bar.add(View(this).apply { setBackgroundColor(C.LINE) }, w = dp(1), h = dp(22), side = Space.XS)
        bar.add(glyph("\u2022", "Daftar berpoin", Typeface.BOLD) { toggleList(false) }, w = dp(Space.TOUCH), h = dp(Space.TOUCH))
        bar.add(glyph("1.", "Daftar bernomor", Typeface.BOLD) { toggleList(true) }, w = dp(Space.TOUCH), h = dp(Space.TOUCH))
        return bar
    }

    private fun buildItems(col: LinearLayout) {
        if (note.items.isEmpty()) note.items.add(NoteItem(""))
        val box = vbox()
        itemsBox = box
        col.add(box, top = 6)
        note.items.forEach { addRowView(it, rows.size) }
        val mu = NoteViews.muted(note.color)
        val add = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            background = rippleBg(14)
            isClickable = true; isFocusable = true
            contentDescription = "Tambah item"
            setOnClickListener {
                val r = insertItem(rows.size, "")
                r.et.requestFocus()
                showIme(r.et)
            }
        }
        add.add(icon(R.drawable.ic_plus, mu, 22).apply { setPadding(dp(11), dp(11), dp(11), dp(11)) }, w = dp(44), h = dp(44))
        add.add(tv("Tambah item", 16f, mu).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, w = WRAP, side = 4)
        col.add(add, top = 2)
        // ruang kosong di bawah daftar: ketuk = item baru (seperti mengetuk kertas kosong)
        col.add(View(this).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener {
                val last = rows.lastOrNull()
                if (last != null && last.et.length() == 0) { last.et.requestFocus(); showIme(last.et) }
                else { val r = insertItem(rows.size, ""); r.et.requestFocus(); showIme(r.et) }
            }
        }, h = 0, weight = 1f)
    }

    private fun addRowView(item: NoteItem, at: Int): Row {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
        val box = ImageView(this).apply {
            val p = dp(11); setPadding(p, p, p, p)
            background = rippleBg(100)
            isClickable = true; isFocusable = true
        }
        val et = ItemEdit(this)
        plainEdit("Item", 16f, edit = et)
        et.setPadding(dp(4), dp(10), dp(4), dp(10))
        et.setText(item.text)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        et.setHorizontallyScrolling(false)
        et.maxLines = Int.MAX_VALUE
        et.imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        val del = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(NoteViews.muted(note.color))
            val p = dp(13); setPadding(p, p, p, p)
            background = rippleBg(100)
            contentDescription = "Hapus item"
            isClickable = true; isFocusable = true
            visibility = View.INVISIBLE
        }
        row.add(box, w = dp(44), h = dp(44))
        row.add(et, w = 0, weight = 1f)
        row.add(del, w = dp(44), h = dp(44))
        val r = Row(item, row, box, et, del)
        box.setOnClickListener { toggleItem(r); box.boing(if (r.item.done) 0.6f else 0.8f) }
        del.setOnClickListener { removeRow(r) }
        et.onBackAtStart = { backAtStart(r) }
        et.setOnEditorActionListener { _, action, ev ->
            if (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE ||
                (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) { splitAtCursor(r); true }
            else false
        }
        et.setOnFocusChangeListener { _, has -> del.visibility = if (has) View.VISIBLE else View.INVISIBLE }
        et.addTextChangedListener(watch { t -> if (!muting) itemTyped(r, t) })
        // posisi tampilan dihitung dari tetangganya: baris yang sedang dilipat keluar ([dropRow]) masih ada di wadah
        // sampai animasinya selesai, jadi indeks data ≠ indeks tampilan selama itu
        val holder = itemsBox
        val viewAt = if (holder == null) 0 else rows.getOrNull(at)?.let { holder.indexOfChild(it.view) }?.takeIf { it >= 0 } ?: holder.childCount
        rows.add(at, r)
        holder?.addView(row, viewAt, LinearLayout.LayoutParams(MATCH, WRAP))
        paintRow(r)
        return r
    }

    private fun paintRow(r: Row) {
        val mu = NoteViews.muted(note.color)
        val done = r.item.done
        r.box.setImageResource(if (done) R.drawable.ic_checkbox_on else R.drawable.ic_checkbox)
        r.box.setColorFilter(if (done) mu else C.TEXT)
        r.box.contentDescription = if (done) "Lepas centang" else "Centang"
        r.et.setTextColor(if (done) mu else C.TEXT)
        r.et.paintFlags = if (done) r.et.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else r.et.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
    }

    private fun paintPin() {
        pinBtn.setColorFilter(if (note.pinned) C.PRIMARY else C.TEXT)
        pinBtn.background = rippleBg(100, if (note.pinned) C.PRIMARY_C else null)
        val d = if (note.pinned) "Lepas sematan" else "Sematkan"
        pinBtn.contentDescription = d
        pinBtn.tooltipText = d
    }

    private fun paintMeta() {
        if (!::meta.isInitialized) return
        val parts = ArrayList<String>()
        if (note.checklist) {
            val (done, total) = note.progress()
            if (total > 0) parts.add("$done/$total selesai")
        }
        parts.add(if (savedAt == 0L) "Belum tersimpan" else NoteViews.edited(note))
        meta.text = parts.joinToString(" · ")
    }

    /** Fokus ke isi: awal (dari judul) atau akhir (membuka catatan baru). */
    private fun focusContent(start: Boolean) {
        val target: EditText = bodyEt ?: rows.firstOrNull()?.et ?: titleEt
        target.requestFocus()
        target.setSelection(if (start) 0 else target.length())
        showIme(target)
    }

    private fun showIme(v: View) {
        v.postDelayed({
            if (isFinishing || !v.isAttachedToWindow) return@postDelayed
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
        }, 120L)
    }

    // ------------------------------------------------------------------ daftar centang

    private fun setRowText(r: Row, t: String) {
        muting = true
        try { r.et.setText(t) } finally { muting = false }
        r.item.text = t
    }

    private fun itemTyped(r: Row, t: String) {
        if (t.contains('\n')) {
            // tempel beberapa baris / papan ketik yang mengirim baris baru: tiap baris jadi item sendiri
            val parts = t.split('\n')
            setRowText(r, parts[0])
            var at = rows.indexOf(r)
            var last = r
            val rest = parts.drop(1)
            rest.forEachIndexed { k, p ->
                val item = Note.parseLine(p)
                if (item.text.isEmpty() && k < rest.lastIndex) return@forEachIndexed   // baris kosong di tengah tempelan
                at++
                last = insertItem(at, item.text, item.done)
            }
            last.et.requestFocus()
            last.et.setSelection(last.et.length())
            changed()
            return
        }
        r.item.text = t
        changed()
    }

    private fun insertItem(at: Int, text: String, done: Boolean = false): Row {
        val item = NoteItem(text, done)
        val i = at.coerceIn(0, note.items.size)
        note.items.add(i, item)
        val r = addRowView(item, i)
        // item baru membuka seperti akordeon: baris di bawahnya turun mulus, bukan melompat (animasi mati → langsung)
        r.view.visibility = View.GONE
        r.view.showIf(true)
        changed()
        return r
    }

    private fun splitAtCursor(r: Row) {
        val e = r.et
        val t = e.text.toString()
        val pos = e.selectionStart.coerceIn(0, t.length)
        if (t.isBlank() && rows.indexOf(r) == rows.lastIndex) {
            // Enter di item kosong terakhir: selesai menulis daftar
            hideIme(e)
            return
        }
        val head = t.substring(0, pos).trimEnd()
        val tail = t.substring(pos).trimStart()
        if (head != t) setRowText(r, head)
        val nr = insertItem(rows.indexOf(r) + 1, tail)
        nr.et.requestFocus()
        nr.et.setSelection(0)
    }

    private fun hideIme(v: View) {
        v.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    /** Hapus di awal item: item kosong dihapus, item berisi digabung ke item sebelumnya. */
    private fun backAtStart(r: Row): Boolean {
        val i = rows.indexOf(r)
        if (i <= 0) return false
        scroll.post {
            val j = rows.indexOf(r)
            if (j <= 0) return@post
            val prev = rows[j - 1]
            val t = r.et.text.toString()
            val join = prev.et.length()
            prev.et.requestFocus()
            if (t.isNotEmpty()) prev.et.append(t)
            prev.et.setSelection(join.coerceAtMost(prev.et.length()))
            dropRow(j)
        }
        return true
    }

    private fun removeRow(r: Row) {
        val i = rows.indexOf(r)
        if (i < 0) return
        if (rows.size == 1) {
            // daftar tidak pernah kosong sama sekali: item terakhir dikosongkan saja
            setRowText(r, "")
            r.item.done = false
            paintRow(r)
            changed()
            return
        }
        val target = rows.getOrNull(i - 1) ?: rows.getOrNull(i + 1)
        if (r.et.hasFocus() && target != null) { target.et.requestFocus(); target.et.setSelection(target.et.length()) }
        dropRow(i)
    }

    private fun dropRow(i: Int) {
        val r = rows.removeAt(i)
        note.items.removeAt(i)
        // data langsung terhapus; tampilannya meluncur keluar lalu melipat sehingga baris di bawahnya naik mulus
        r.box.isEnabled = false; r.del.isEnabled = false
        val holder = itemsBox
        r.view.collapseOut { holder?.removeView(r.view) }
        changed()
        paintMeta()
    }

    private fun toggleItem(r: Row) {
        r.item.done = !r.item.done
        haptic(r.box)
        r.box.boing(0.8f)
        paintRow(r)
        changed()
        paintMeta()
    }

    // ------------------------------------------------------------------ aksi bilah atas

    private fun togglePin() {
        note.pinned = !note.pinned
        haptic(pinBtn)
        paintPin()
        toast(if (note.pinned) "Disematkan di atas" else "Sematan dilepas")
        changed()
    }

    private fun toggleMode() {
        if (note.checklist) note.toText() else note.toChecklist()
        changed()
        build(focus = true)
    }

    private fun colorSheet() {
        sheet { body, dismiss ->
            sheetHeader(body, R.drawable.ic_palette, C.AMBER, C.AMBER_BG, "Warna catatan", "Warna kertas di aplikasi & widget", dismiss)
            val pad = vbox().apply { setPadding(dp(20), dp(4), dp(20), dp(8)) }
            pad.add(noteSwatches(note.color) { c ->
                dismiss()
                if (c != note.color) {
                    note.color = c
                    changed()
                    val y = scroll.scrollY
                    build(focus = false)
                    scroll.post { scroll.scrollTo(0, y) }
                }
            })
            body.add(pad)
            body.add(View(this), h = dp(16))
        }
    }

    private fun more() {
        sheet { body, dismiss ->
            sheetHeader(body, if (note.checklist) R.drawable.ic_checklist else R.drawable.ic_note, C.AMBER, C.AMBER_BG,
                NoteViews.headline(note), if (savedAt == 0L) "Belum tersimpan" else NoteViews.edited(note), dismiss)
            val pad = vbox().apply { setPadding(dp(20), dp(4), dp(20), dp(8)) }
            pad.add(actionRow(R.drawable.ic_widget, "Pasang di layar utama", "Jadikan widget, daftar centang bisa dicentang dari sana",
                C.AMBER, C.AMBER_BG) {
                dismiss()
                saveNow()
                if (note.blank) toast("Tulis sesuatu dulu") else pinNoteToHome(note.id)
            })
            pad.add(actionRow(R.drawable.ic_share, "Bagikan", "Kirim sebagai teks", C.PRIMARY, C.PRIMARY_C) { dismiss(); shareNote(note) }, top = 8)
            pad.add(actionRow(R.drawable.ic_copy, "Salin teks", "Tempel di aplikasi lain", C.PRIMARY, C.PRIMARY_C) { dismiss(); copyNote(note) }, top = 8)
            pad.add(actionRow(R.drawable.ic_trash, "Hapus", "Hapus catatan dari HP ini", C.ERROR, C.ERROR_C) {
                dismiss()
                if (savedAt == 0L && fresh) { deleted = true; finish(); return@actionRow }
                confirmDeleteNote(note) { deleted = true; dirty = false; toast("Catatan dihapus"); finish() }
            }, top = 8)
            body.add(pad)
            body.add(View(this), h = dp(12))
        }
    }
}
