package cloud.depup.office

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import cloud.depup.office.FormUi.doOnText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Isi formulir PDF: isian asli (AcroForm), tempat mengisi yang dikenali di PDF biasa, dan tempelan bebas (teks, centang,
 * tanggal, tanda tangan). Ketik langsung di kotaknya; papan bawah menemani dari isian ke isian. Berkas asli tidak pernah
 * diubah: hasilnya berkas baru ([FormSave]). Ketikan yang belum disimpan dijaga sebagai draf ([FormDrafts]).
 */
@SuppressLint("ClickableViewAccessibility")
class PdfFormActivity : AppCompatActivity(), OwnsKeyboard, FormView.Host {
    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_DRAFT = "form_draft"
        const val EXTRA_PAGE = "page"
        private const val STATE_DRAFT = "form_draft"
        /** Halaman yang dikenali di latar sejak awal; sisanya saat dilihat (dokumen ratusan halaman tetap cepat terbuka). */
        private const val AHEAD = 40
        private val COLORS = intArrayOf(0xFF111111.toInt(), 0xFF1D4ED8.toInt(), 0xFFC0262D.toInt())
        private val COLOR_NAMES = arrayOf("hitam", "biru", "merah")
    }

    /** Alasan yang bisa dijelaskan ke pengguna (bukan kerusakan). */
    private class Denied(val title: String, msg: String) : Exception(msg)

    /** Semua kerja [PdfFile] di satu thread: pembacanya menyimpan cache yang tidak aman dipakai bersamaan. */
    private val reader = Executors.newSingleThreadExecutor { r -> Thread(null, r, "form-read", 8L shl 20) }
    private var data: ByteArray? = null
    private var password = ""
    private var name = "Formulir"
    private var uri: Uri? = null
    private var draftId = java.util.UUID.randomUUID().toString()
    private var draft: DraftStore.Draft? = null

    private lateinit var st: FormState
    private val form get() = st.form
    private lateinit var view: FormView
    private lateinit var pages: FormPages
    private lateinit var stage: FrameLayout
    private lateinit var pen: GlassEdit
    private lateinit var strip: HorizontalScrollView
    private lateinit var chips: LinearLayout
    private lateinit var dock: LinearLayout
    private lateinit var counter: TextView
    private lateinit var fillLine: View
    private lateinit var undoBtn: View
    private lateinit var redoBtn: View
    private var scaffold: GlassScaffold? = null
    private val texts = HashMap<Int, FormGuess.Text>()
    private val asked = HashSet<Int>()
    private var profile: Map<String, String> = emptyMap()
    private var ready = false

    override fun finish() { if (!Hero.close(this)) super.finish() }

    // ------------------------------------------------------------------ buka

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FormView.PEN == null) FormView.PEN = AndroidPen(applicationContext)
        onBackPressedDispatcher.addCallback(this, PreviewBack(this) { askClose() })
        onBackPressedDispatcher.addCallback(this, fieldBack)
        val sid = savedInstanceState?.getString(STATE_DRAFT)
        draft = (sid ?: intent.getStringExtra(EXTRA_DRAFT))?.let { FormDrafts.get(this, it) }
        draftId = draft?.id ?: sid ?: draftId
        FormDrafts.markLive(draftId, true)
        uri = intent.getStringExtra(EXTRA_URI)?.let { Uri.parse(it) }
        if (uri == null && draft == null) { finish(); return }
        name = draft?.name ?: uri?.let { Files.nameOf(this, it) } ?: name
        setContentView(loadingShell("Menyiapkan $name…", SHELL_PDF, C.CANVAS))
        load("")
    }

    private class Opened(val st: FormState, val fd: ParcelFileDescriptor, val texts: Map<Int, FormGuess.Text>, val profile: Map<String, String>, val page: Int)

    private fun load(pw: String) = reader.execute {
        val r = runCatching { open(pw) }
        Hero.awaitOpen(this)
        runOnUiThread {
            if (isFinishing || isDestroyed) { r.getOrNull()?.let { try { it.fd.close() } catch (_: Exception) {} }; return@runOnUiThread }
            r.onSuccess { password = pw; build(it) }.onFailure { e ->
                val odd = e is PdfPasswordException && e.message?.contains("belum didukung") == true   // password apa pun tidak akan membukanya
                when {
                    e is PdfPasswordException && !odd -> askPassword(pw.isNotEmpty())
                    odd -> AlertDialog.Builder(this).setTitle("Kuncinya belum didukung").setMessage("PDF ini memakai jenis penguncian yang belum bisa dibuka di sini. Mintalah versi tanpa kunci ke pengirimnya.").setPositiveButton("Tutup") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
                    e is Denied -> AlertDialog.Builder(this).setTitle(e.title).setMessage(e.message).setPositiveButton("Tutup") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
                    else -> { val k = Failure.kind(e); AlertDialog.Builder(this).setTitle(Failure.title(k)).setMessage(Failure.message(k)).setPositiveButton("Tutup") { _, _ -> finish() }.setOnCancelListener { finish() }.show() }
                }
            }
        }
    }

    private fun open(pw: String): Opened {
        val d = draft
        val bytes = data ?: (if (d != null && uri == null || d != null && FormDrafts.source(this, d.id).isFile) FormDrafts.source(this, d!!.id).takeIf { it.isFile }?.readBytes() else Files.readOrNull(this, uri!!))
            ?.also { data = it } ?: throw Denied("Tidak bisa dibuka", "Berkasnya tidak bisa dibaca, atau terlalu besar untuk diisi di HP ini. Berkas aslinya tidak diubah.")
        val f = PdfFile.open(bytes, pw)
        if (!f.canFill) throw Denied("Tidak boleh diisi", "Pemilik PDF ini mengunci formulirnya, jadi isian tidak bisa ditambahkan. Mintalah versi yang boleh diisi.")
        val fm = PdfForm.of(f)
        if (fm.pages.isEmpty()) throw PdfException("PDF tidak berisi halaman")
        if (fm.xfa == 2) throw Denied("Formulir khusus Adobe", "Formulir ini memakai format XFA yang hanya bisa diisi di Adobe Acrobat versi komputer. Mintalah versi PDF biasa ke pembuatnya.")
        val s = FormState(fm)
        val j = d?.let { try { JSONObject(it.file.readText()) } catch (_: Exception) { null } }
        val first = (j?.optInt("page") ?: intent.getIntExtra(EXTRA_PAGE, 0)).coerceIn(0, fm.pages.size - 1)
        // halaman pertama (dan halaman yang isiannya ada di draf) dikenali sebelum layar tampil
        val got = HashMap<Int, FormGuess.Text>()
        val need = sortedSetOf(0, first)
        j?.optJSONArray("vals")?.let { a -> for (i in 0 until a.length()) { val k = a.getJSONObject(i).optString("k"); if (k.startsWith("g:")) k.split(':').getOrNull(1)?.toIntOrNull()?.let { if (it in fm.pages.indices) need.add(it) } } }
        for (i in need) read(fm, i)?.let { (t, l) -> got[i] = t; if (l != null) fm.add(l) else FormGuess.label(fm, i, t) }
        got[0]?.let { fm.tongue(it.plain()) }
        j?.let { revive(s, it) }
        return Opened(s, paper(fm), got, if (f.encrypted) emptyMap() else FormVault.load(this), first)
    }

    /** Teks halaman, dan isian yang dikenali bila formulirnya memang tidak punya isian sendiri. */
    private fun read(fm: PdfForm, i: Int): Pair<FormGuess.Text, List<(Int) -> PdfForm.Field>?>? = try {
        val t = FormGuess.text(fm.f, fm.pages[i].page)
        t to if (fm.askable) null else FormGuess.find(t, i)
    } catch (_: Exception) { null }

    /** Gambar halaman tanpa isiannya; berkas sementaranya langsung dilepas dari penyimpanan (terkunci: hanya di memori). */
    private fun paper(fm: PdfForm): ParcelFileDescriptor {
        if (fm.f.encrypted) try {
            val o = java.io.ByteArrayOutputStream(); FormSave.canvas(fm, o, FormView.PEN)
            val n = IntegrityNative.createSealedMemfd(o.toByteArray()); if (n >= 0) return ParcelFileDescriptor.adoptFd(n)
        } catch (_: Throwable) {}
        val tmp = File(File(cacheDir, "form").apply { mkdirs() }, "$draftId.pdf")
        try {
            FileOutputStream(tmp).buffered(1 shl 16).use { FormSave.canvas(fm, it, FormView.PEN) }
            return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally { tmp.delete() }
    }

    private fun askPassword(wrong: Boolean) {
        val f = field("Password PDF").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val d = AlertDialog.Builder(this).setTitle(if (wrong) "Password belum tepat" else "Formulir ini terkunci")
            .setMessage(if (wrong) "Coba lagi. Perhatikan huruf besar dan kecilnya." else "Masukkan password untuk mengisinya. Hasilnya tetap terkunci dengan password yang sama.")
            .setView(vbox(20).apply { add(f) }).setPositiveButton("Buka") { _, _ -> load(f.text.toString()) }.setNegativeButton("Batal") { _, _ -> finish() }.setOnCancelListener { finish() }.create()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); d.inheritSecure(this); d.show(); f.requestFocus()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    // ------------------------------------------------------------------ susunan layar

    private fun build(o: Opened) {
        st = o.st; texts.putAll(o.texts); asked.addAll(o.texts.keys); profile = o.profile
        if (form.f.encrypted) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        pages = try { FormPages(o.fd) { if (::view.isInitialized) view.invalidate() } } catch (e: Throwable) { AlertDialog.Builder(this).setTitle("PDF tidak bisa ditampilkan").setMessage("Halamannya rusak atau memakai fitur yang belum didukung HP ini.").setPositiveButton("Tutup") { _, _ -> finish() }.setOnCancelListener { finish() }.show(); return }
        pages.sizes = form.pages.map { it.w to it.h }
        view = FormView(this, st, pages).also { it.host = this }

        val root = vbox().apply { setBackgroundColor(C.CANVAS) }
        root.add(topBar())
        val line = FrameLayout(this).apply { setBackgroundColor(C.TRACK); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        fillLine = View(this).apply { setBackgroundColor(C.ACCENT); pivotX = 0f; scaleX = 0f }
        line.addView(fillLine, FrameLayout.LayoutParams(MATCH, MATCH)); root.add(line, h = max(3, dp(1) * 2))

        stage = Stage(this)
        stage.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
        pen = GlassEdit(this).apply {
            background = null; setPadding(0, 0, 0, 0); includeFontPadding = false; gravity = Gravity.TOP or Gravity.START; visibility = View.GONE; pivotX = 0f; pivotY = 0f
            paintFlags = paintFlags or android.graphics.Paint.SUBPIXEL_TEXT_FLAG or android.graphics.Paint.LINEAR_TEXT_FLAG
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE; hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO; highlightColor = 0x401652F6
            doOnText { if (!setting) typed() }; onSel = { if (!setting) caretMoved() }
            setOnEditorActionListener { _, id, e -> if (id == EditorInfo.IME_ACTION_NEXT || id == EditorInfo.IME_ACTION_DONE || e?.keyCode == KeyEvent.KEYCODE_ENTER && e.action == KeyEvent.ACTION_DOWN) { step(1, id == EditorInfo.IME_ACTION_DONE); true } else false }
            setOnKeyListener { _, code, e -> keys(code, e) }
        }
        stage.addView(pen, FrameLayout.LayoutParams(1, WRAP))
        chips = hbox().apply { setPadding(dp(8), dp(6), dp(8), dp(8)); clipToPadding = false; clipChildren = false }
        strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false; clipChildren = false; addView(chips); visibility = View.GONE }
        stage.addView(strip, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        root.add(stage, w = MATCH, h = 0, weight = 1f)

        dock = hbox().apply { setBackgroundColor(C.SURFACE); setPadding(dp(12), dp(6), dp(12), dp(6)); minimumHeight = dp(60) }
        root.add(dock)
        val screen = Glass.scaffold(root); scaffold = screen as? GlassScaffold
        setContentView(screen)
        followKeyboard()
        ready = true
        idleDock(false); paintAll(false)
        if (o.page > 0) view.post { view.goPage(o.page) }
        if (draft != null) { toast("Isian terakhir dipulihkan"); view.pulse(form.fields.filter { st.touched(it) }.map { it.id }) }
        view.postDelayed({ if (!isDestroyed && mode == IDLE) offerProfile() }, 700L)
        for (i in 0 until minOf(form.pages.size, if (Perf.low) AHEAD / 3 else AHEAD)) look(i, first = false)
        readNext()
        if (form.frozen) AlertDialog.Builder(this).setTitle("Sudah ditandatangani digital").setMessage("Penandatangan melarang perubahan pada dokumen ini. Isianmu tetap bisa disimpan sebagai salinan, tetapi tanda tangan digitalnya menjadi tidak sah.").setPositiveButton("Mengerti", null).show()
    }

    /** Wadah kanvas: halaman lewat di balik bilah kaca, jarak amannya diteruskan ke [FormView]. */
    private inner class Stage(ctx: Context) : FrameLayout(ctx), GlassInsetAware {
        override fun glassInsets(top: Int, bottom: Int) { if (glassTop == top && glassBottom == bottom) return; glassTop = top; glassBottom = bottom; room() }
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { room() } }
    }
    private var glassTop = 0; private var glassBottom = 0; private var board = 0; private var lift = 0f
    private fun room() { if (!ready) return; view.insets(glassTop, glassBottom + board + if (strip.visibility == View.VISIBLE) strip.height else 0); raise(if (sliding) lift else board.toFloat()) }

    private fun topBar(): View {
        val bar = hbox().apply { setBackgroundColor(C.SURFACE); setPadding(dp(12), dp(6), dp(12), dp(6)) }
        bar.add(navCircle(R.drawable.ic_back, "Kembali") { askClose() }, w = dp(40), h = dp(40))
        val col = vbox()
        col.add(tv(Files.baseName(name), 15f, C.TEXT, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        counter = tv("", 12f, C.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }
        col.add(counter); bar.add(col, w = 0, weight = 1f, side = 10)
        val caps = navCapsule()
        undoBtn = capsuleBtn(R.drawable.ic_undo, "Urungkan") { undo() }; redoBtn = capsuleBtn(R.drawable.ic_redo, "Ulangi") { redo() }
        caps.add(undoBtn, w = dp(38), h = dp(40)); caps.add(redoBtn, w = dp(38), h = dp(40))
        caps.add(capsuleBtn(R.drawable.ic_more, "Opsi lain") { menu(it) }, w = dp(38), h = dp(40))
        bar.addView(caps, LinearLayout.LayoutParams(WRAP, dp(42)))
        bar.addView(navPrimary("Simpan") { save() }, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginStart = dp(8) })
        return bar
    }

    private fun menu(v: View) {
        val pm = android.widget.PopupMenu(this, v)
        fun item(id: Int, s: String, ic: Int) = pm.menu.add(0, id, id, withIcon(s, ic, C.TEXT, 18, end = false))
        if (form.fields.isNotEmpty()) item(1, if (view.glowing) "Sembunyikan sorotan" else "Tampilkan sorotan", if (view.glowing) R.drawable.ic_eye_off else R.drawable.ic_eye)
        if (!form.f.encrypted) item(2, "Data diri…", R.drawable.ic_user)
        if (form.pages.size > 1) item(3, "Lompat ke halaman…", R.drawable.ic_doc)
        item(4, "Kosongkan formulir", R.drawable.ic_refresh)
        pm.setOnMenuItemClickListener { m ->
            when (m.itemId) {
                1 -> view.glowing = !view.glowing
                2 -> FormUi.profile(this, profile) { keepProfile(it) }
                3 -> { val f = field("Nomor halaman (1–${form.pages.size})", number = true); AlertDialog.Builder(this).setTitle("Lompat ke halaman").setView(vbox(20).apply { add(f) }).setPositiveButton("Buka") { _, _ -> f.text.toString().toIntOrNull()?.let { leave(); view.goPage(it - 1) } }.setNegativeButton("Batal", null).show() }
                4 -> wipe()
            }
            true
        }
        pm.show()
    }

    private fun wipe() = confirm("Kosongkan formulir?", "Semua isian dan tempelan dihapus. Kamu masih bisa mengurungkannya.", "Kosongkan") { leave(); if (st.reset()) { view.pick(null); after() } else toast("Formulir masih kosong") }

    // ------------------------------------------------------------------ papan ketik

    private var sliding = false
    /** Bilah bawah menempel pada tepi atas papan ketik di setiap frame, bukan melompat setelah papan ketik sampai. */
    private fun followKeyboard() {
        val c = findViewById<View>(android.R.id.content)
        fun over(i: WindowInsetsCompat) = (i.getInsets(WindowInsetsCompat.Type.ime()).bottom - i.getInsets(WindowInsetsCompat.Type.systemBars()).bottom).coerceAtLeast(0)
        ViewCompat.setWindowInsetsAnimationCallback(c, object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(a: WindowInsetsAnimationCompat) { if (a.typeMask and WindowInsetsCompat.Type.ime() != 0) sliding = true }
            override fun onProgress(i: WindowInsetsCompat, l: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat { if (sliding) raise(over(i).toFloat()); return i }
            override fun onEnd(a: WindowInsetsAnimationCompat) { if (a.typeMask and WindowInsetsCompat.Type.ime() != 0) { sliding = false; raise(board.toFloat()) } }
        })
        ViewCompat.requestApplyInsets(c)
    }

    override fun onKeyboard(px: Int) {
        if (px == board) return
        val was = board; board = px; room()
        if (px > 0 && was == 0) target?.let { (x, s) -> view.post { aim(x, s) } }
        // papan ketik ditutup dari tombolnya sendiri: isian selesai, bukan menggantung tanpa papan ketik
        if (px == 0 && was > 0 && mode == FIELD && typingNow && !stepping) view.postDelayed({ if (board == 0 && mode == FIELD && typingNow && !isDestroyed) leave() }, 60L)
    }

    private fun raise(y: Float) { lift = y; scaffold?.bottomBar?.translationY = -y; if (::strip.isInitialized) strip.translationY = -(y + glassBottom) }

    // ------------------------------------------------------------------ mengenali halaman

    /** Halaman yang menunggu dikenali: yang sedang dilihat didahulukan, sisanya menyusul satu per satu di latar. */
    private val queue = ArrayDeque<Int>(); private var reading = false; private var saving = false
    private fun look(i: Int, first: Boolean) {
        if (i !in form.pages.indices || i in asked) return
        queue.remove(i); if (first) queue.addFirst(i) else queue.addLast(i)
    }

    /** Kenali halaman berikutnya; isian barunya menyala mengalir dari atas ke bawah. Berhenti selama menyimpan. */
    private fun readNext() {
        if (reading || saving || isDestroyed) return
        val i = queue.removeFirstOrNull() ?: return; if (!asked.add(i)) return readNext()
        val fm = form; val spots = fm.spots(i); reading = true
        try {
            reader.execute {
                val r = read(fm, i); val names = if (r != null && r.second == null) try { FormGuess.names(spots, r.first) } catch (_: Exception) { null } else null
                runOnUiThread {
                    reading = false; if (isDestroyed) return@runOnUiThread
                    if (r != null) {
                        texts[i] = r.first; names?.invoke()
                        if (names != null) { view.renamed(); if (mode == FIELD && target?.second?.page == i) fieldDock(false) }
                        r.second?.let { l -> if (l.isNotEmpty()) { fm.add(l); view.reveal(i); paintAll(true); if (mode == IDLE) paintNext() } }
                    }
                    readNext()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { reading = false }
    }
    override fun onVisible(first: Int, last: Int) { for (i in last + 1 downTo first) look(i, first = true); readNext() }

    // ------------------------------------------------------------------ mengisi

    private val IDLE = 0; private val FIELD = 1; private val MARK = 2
    private var mode = IDLE
    /** Isian yang sedang dikerjakan. */
    private var target: Pair<PdfForm.Field, PdfForm.Spot>? = null
    private var typingNow = false; private var setting = false; private var stepping = false
    /** Teks bebas yang sedang diketik. */
    private class Loose(val page: Int, val x: Float, val y: Float, val size: Float, val color: Int, val face: FormFont, val old: FormMark.Text?)
    private var loose: Loose? = null
    /** Skala dan letak sebelum isian didekati, untuk kembali setelah selesai. */
    private var zoomed = false
    private var tool: Char? = null
    private var ids = 1

    override fun onField(x: PdfForm.Field, s: PdfForm.Spot, cell: Int) {
        if (x.auto) { toast("${x.label.ifEmpty { "Isian ini" }} dihitung otomatis dari isian lain"); view.shake(x); return }
        if (x.kind == PdfForm.Kind.BUTTON) { press(x); return }
        if (loose != null) closeLoose()
        when (x.kind) {
            PdfForm.Kind.CHECK, PdfForm.Kind.RADIO -> {
                val panel = mode == FIELD; if (panel) commit()
                toggle(x, s); if (panel) enter(x, s) else haptic(view)
            }
            PdfForm.Kind.SIGN -> { commit(); if (mode == FIELD) enter(x, s); signFor(x, s) }
            PdfForm.Kind.COMBO, PdfForm.Kind.LIST -> { enter(x, s); if (!x.editable && (x.opts.size > 6 || x.many)) choose(x) }
            else -> { enter(x, s); if (cell >= 0) pen.setSelection(cell.coerceAtMost(pen.text?.length ?: 0)) }
        }
    }

    private fun toggle(x: PdfForm.Field, s: PdfForm.Spot) {
        val now = st[x]
        val v = if (x.kind == PdfForm.Kind.RADIO) (if (now == s.on && !x.stay && !x.required) "" else s.on) else if (now == s.on || !x.real && now.isNotEmpty()) "" else s.on
        if (st.edit(mapOf(x to v))) after(quiet = x.id)
    }

    private fun press(x: PdfForm.Field) = when {
        x.action == "reset" -> wipe()
        x.action.startsWith("url:") -> { val u = x.action.substring(4); confirm("Buka tautan?", u, "Buka") { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).also { require(u.startsWith("http://") || u.startsWith("https://")) }) } catch (_: Exception) { toast("Tautan ini tidak bisa dibuka") } } }
        x.action == "kirim" -> AlertDialog.Builder(this).setTitle("Kirim formulir").setMessage("Depup tidak mengirim isianmu lewat internet. Simpan dulu, lalu kirim berkasnya sendiri lewat WhatsApp atau email.").setPositiveButton("Simpan sekarang") { _, _ -> save() }.setNegativeButton("Nanti", null).show()
        else -> Unit
    }

    /** Mulai mengisi [x]: pelat fokus meluncur ke sana, layar mendekat bila perlu, papan bawah menyesuaikan. */
    private fun enter(x: PdfForm.Field, s: PdfForm.Spot) {
        if (loose != null) closeLoose()
        if (target?.first === x && target?.second === s && mode == FIELD) { if (typingNow) keyboard(true) else suggest(x, s); return }
        commit(); pickTool(null)
        val first = mode != FIELD; if (first) zoomed = view.k > view.fit * 1.05f
        mode = FIELD; target = x to s; fieldBack.isEnabled = true
        val text = x.kind == PdfForm.Kind.TEXT || x.editable
        stepping = true
        view.focus(x to s, text)
        if (text) {
            typingNow = true
            val v = st[x]; val shown = if (x.kind == PdfForm.Kind.COMBO) x.labelOf(v) else FormScript.edit(v, x.format)
            opened = shown; prepare(x, shown); keyboard(true)
        } else { typingNow = false; hidePen(); keyboard(false) }
        fieldDock(!first); suggest(x, s)
        aim(x, s)
        view.post { stepping = false }
        view.announceForAccessibility(view.describe(x, s))
    }

    private fun aim(x: PdfForm.Field, s: PdfForm.Spot) {
        val size = if (x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO) max(8f, s.h) else if (x.kind == PdfForm.Kind.SIGN) 14f else FormLook.plan(x, s, st.shown(x).text.ifEmpty { "Ag" }, FormView.PEN).size
        view.show(s.page, s.box, size, x.multi || x.comb, lean = x.kind != PdfForm.Kind.CHECK && x.kind != PdfForm.Kind.RADIO && x.kind != PdfForm.Kind.SIGN)
    }

    /** Kolom ketik disamakan dengan hurufnya di PDF. */
    private fun prepare(x: PdfForm.Field, value: String) {
        setting = true
        val hint = if (x.multi) PdfForm.Hint.LONG else x.hint
        val type = if (x.secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else FormUi.input(hint)
        // nomor yang ditempel dengan spasi atau tanda hubung ("3277 0126 …") dirapikan supaya pas di petaknya
        val tidy = InputFilter { src, a, b, _, _, _ -> val t = src.subSequence(a, b); if (t.any { it.isWhitespace() || it == '-' || it == '.' }) t.filterNot { it.isWhitespace() || it == '-' || it == '.' } else null }
        val cap = InputFilter.LengthFilter(if (x.maxLen > 0) x.maxLen else 20_000)
        pen.filters = if (x.comb && x.hint == PdfForm.Hint.NUMBER) arrayOf(tidy, cap) else arrayOf<InputFilter>(cap)
        // papan ketik angka, tetapi huruf dari papan ketik fisik atau tempelan tetap diterima
        pen.isSingleLine = !x.multi; pen.inputType = InputType.TYPE_CLASS_TEXT or (if (x.multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0) or (if (x.secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
        pen.setRawInputType(if (letters) FormUi.input(PdfForm.Hint.PLAIN) else type)
        pen.imeOptions = (if (x.multi) EditorInfo.IME_ACTION_NONE else if (next(1) == null) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT) or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        pen.typeface = FormView.face(this, x.ink.face); pen.setTextColor(if (x.comb) Color.TRANSPARENT else x.ink.color); pen.isCursorVisible = !x.comb
        pen.gravity = Gravity.TOP or when (x.align) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }
        pen.contentDescription = x.label.ifEmpty { "Isian ${x.id + 1}" }
        pen.setText(value); pen.setSelection(pen.text?.length ?: 0)
        pen.visibility = View.VISIBLE; pen.alpha = 1f
        setting = false
        if (x.comb) view.live(value, value.length)
        laid = 0f; place()
    }
    private var letters = false

    private fun hidePen() { if (pen.visibility != View.GONE) { pen.clearFocus(); pen.visibility = View.GONE }; view.typing = false }

    private fun keyboard(on: Boolean) {
        val im = getSystemService(InputMethodManager::class.java)
        if (on) { pen.requestFocus(); im?.restartInput(pen); pen.post { if (typingNow || loose != null) im?.showSoftInput(pen, InputMethodManager.SHOW_IMPLICIT) } } else im?.hideSoftInputFromWindow(stage.windowToken, 0)
    }

    private fun typed() {
        val t = pen.text?.toString().orEmpty()
        target?.first?.let { x -> if (typingNow && x.comb) { view.live(t, pen.selectionStart.coerceAtLeast(0)); if (t.length == x.maxLen) nudge() } }
        place(); follow(); if (typingNow) hintNow()
    }
    private fun caretMoved() { target?.first?.let { if (typingNow && it.comb) view.live(pen.text?.toString().orEmpty(), pen.selectionStart.coerceAtLeast(0)) }; pen.post { follow() } }

    private fun follow() {
        if (target?.first?.comb == true || target?.first?.multi == true || pen.visibility != View.VISIBLE) return
        val l = pen.layout ?: return; val at = pen.selectionStart; if (at < 0 || at > l.text.length || pen.rotation != 0f) return
        view.follow(pen.translationX + (l.getPrimaryHorizontal(at) - pen.scrollX) * pen.scaleX)
    }

    // ---------------- letak kolom ketik

    private val box = RectF(); private var laid = 0f; private var laidSize = 0f; private var laidW = 0
    private val relay = Runnable { if (pen.visibility == View.VISIBLE && laid != view.k) { laid = 0f; place() } }

    override fun onCamera() { if (ready && pen.visibility == View.VISIBLE) place() }

    /** Kolom ketik ditaruh tepat di atas kotaknya. Selama dicubit hanya diskalakan; dihitung ulang saat berhenti. */
    private fun place() {
        val z = view.k; if (z <= 0f) return
        val q = loose
        if (q != null) {
            view.onScreen(q.page, floatArrayOf(q.x, q.y - q.size * q.face.asc, q.x, q.y), box)
            val w = ((form.pages[q.page].w - q.x - 4f) * z).toInt().coerceAtLeast(dp(40))
            lay(z, q.size, w, q.size * FormLook.LEAD, 1); pen.rotation = 0f; pen.translationX = box.left; pen.translationY = box.top; return
        }
        val (x, s) = target ?: return; if (!typingNow) return
        view.onScreen(s.page, s.box, box)
        if (x.comb) { lay(z, 1f, 1, 0f, 0); pen.translationX = box.left; pen.translationY = box.top; return }
        val p = FormLook.plan(x, s, pen.text?.toString().orEmpty(), FormView.PEN)
        lay(z, p.size, ((s.across - 2 * p.pad) * z).roundToInt() + dp(2), if (x.multi) p.lead else 0f, if (x.multi) 1 else 0)
        val base = p.lines.firstOrNull()?.base ?: s.down; val u = p.pad * z - (if (x.align == 1) dp(1) else 0); val v = (base - p.size * x.ink.face.asc) * z
        when (s.turn) {
            90 -> { pen.rotation = -90f; pen.translationX = box.left + v; pen.translationY = box.bottom - u }
            180 -> { pen.rotation = 180f; pen.translationX = box.right - u; pen.translationY = box.bottom - v }
            270 -> { pen.rotation = 90f; pen.translationX = box.right - v; pen.translationY = box.top + u }
            else -> { pen.rotation = 0f; pen.translationX = box.left + u; pen.translationY = box.top + v }
        }
    }

    private fun lay(z: Float, size: Float, w: Int, lead: Float, multi: Int) {
        if (laid == 0f || abs(size - laidSize) > 0.05f) {
            laid = z; laidSize = size; laidW = -1
            pen.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * z)
            if (multi == 1 && lead > 0f) { val m = pen.paint.fontMetricsInt; pen.setLineSpacing(lead * z - (m.descent - m.ascent), 1f) } else pen.setLineSpacing(0f, 1f)
        }
        val want = max(1, (w * laid / z).roundToInt())
        if (want != laidW) { laidW = want; pen.layoutParams = (pen.layoutParams as FrameLayout.LayoutParams).also { it.width = want; it.height = WRAP } }
        val k = z / laid; pen.scaleX = k; pen.scaleY = k
        if (k != 1f) { pen.removeCallbacks(relay); pen.postDelayed(relay, 90L) }
    }

    // ---------------- selesai & berpindah

    /** Simpan ketikan ke keadaan formulir. Nilai yang formatnya keliru tetap disimpan apa adanya dan ditandai. */
    private fun commit() {
        val (x, _) = target ?: return; if (!typingNow) return
        val t = pen.text?.toString().orEmpty().let { if (x.multi) it.trimEnd() else it.trim() }
            .let { if (x.maxLen > 0) it.take(x.maxLen) else it }
        val v = if (x.kind == PdfForm.Kind.COMBO) x.opts.firstOrNull { it.label.equals(t, true) }?.value ?: t else FormScript.accept(t, x.format, x.range, form.local).raw
        typingNow = false; view.live(null, 0)
        if (st.edit(mapOf(x to v))) after(quiet = x.id)
    }

    /** Berhenti mengisi: papan ketik turun, layar kembali ke ukuran semula. */
    private fun leave() {
        if (loose != null) { closeLoose(); return }
        if (mode != FIELD) return
        commit(); target = null; hidePen(); keyboard(false); view.focus(null); mode = IDLE; fieldBack.isEnabled = false; letters = false
        hideStrip(); idleDock(true)
        if (!zoomed && view.k > view.fit * 1.02f) view.postDelayed({ if (mode == IDLE && !isDestroyed) view.fitPage() }, 40L)
    }

    private val fieldBack = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() { if (loose != null || mode == FIELD) leave() else if (mode == MARK) view.pick(null) else isEnabled = false } }

    /** Isian ke-[d] dari yang sekarang (1 = berikutnya). */
    private fun next(d: Int): Pair<PdfForm.Field, PdfForm.Spot>? {
        val l = st.todo(); val i = l.indexOf(target?.first); if (i < 0) return null
        return l.getOrNull(i + d)?.let { x -> x to (x.spots.firstOrNull { s -> s.shown && st[x] == s.on && x.kind == PdfForm.Kind.RADIO } ?: x.spots.first { it.shown }) }
    }
    private fun step(d: Int, end: Boolean = false) { val q = next(d); if (q == null || end) { if (d > 0) leave() else dock.shake(4) } else { letters = false; enter(q.first, q.second) } }

    /** Isian kosong berikutnya mulai dari halaman yang sedang dilihat; yang wajib didahulukan bila hanya itu yang tersisa. */
    private fun nextEmpty() {
        val l = st.todo().filter { st.empty(it) }; if (l.isEmpty()) { save(); return }
        val x = l.firstOrNull { it.spots.any { s -> s.page >= view.page } } ?: l[0]
        enter(x, x.spots.first { it.shown })
    }

    private fun keys(code: Int, e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return code == KeyEvent.KEYCODE_TAB
        return when {
            code == KeyEvent.KEYCODE_TAB -> { step(if (e.isShiftPressed) -1 else 1); true }
            code == KeyEvent.KEYCODE_ESCAPE -> { leave(); true }
            e.isCtrlPressed && code == KeyEvent.KEYCODE_S -> { save(); true }
            else -> false
        }
    }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (!ready) return super.onKeyDown(code, e)
        when {
            code == KeyEvent.KEYCODE_TAB -> { if (mode == FIELD) step(if (e.isShiftPressed) -1 else 1) else nextEmpty(); return true }
            e.isCtrlPressed && code == KeyEvent.KEYCODE_Z -> { if (e.isShiftPressed) redo() else undo(); return true }
            e.isCtrlPressed && code == KeyEvent.KEYCODE_Y -> { redo(); return true }
            e.isCtrlPressed && code == KeyEvent.KEYCODE_S -> { save(); return true }
            code == KeyEvent.KEYCODE_ESCAPE && mode != IDLE -> { leave(); return true }
            code == KeyEvent.KEYCODE_SPACE && mode == FIELD -> target?.let { (x, s) -> if (x.kind == PdfForm.Kind.CHECK || x.kind == PdfForm.Kind.RADIO) { toggle(x, s); suggest(x, s); return true } }
            (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL) && mode == MARK -> { drop(); return true }
        }
        return super.onKeyDown(code, e)
    }

    /** Dipanggil setelah keadaan berubah: gambar, hitungan, tombol, draf. [quiet] = isian yang perubahannya sudah terlihat. */
    private fun after(quiet: Int = -1) {
        view.pulse(st.changed - quiet); paintAll(true); keepSoon()
        view.picked?.let { p -> val m = st.marks.firstOrNull { it.id == p.id }; if (m == null) view.pick(null) else view.repick(m) }
        if (mode == IDLE) paintNext()
    }

    private fun undo() { if (mode == FIELD && typingNow) commit(); if (!st.undo()) { undoBtn.shake(3); return }; back() }
    private fun redo() { if (mode == FIELD && typingNow) commit(); if (!st.redo()) { redoBtn.shake(3); return }; back() }
    private fun back() {
        after()
        val (x, s) = target ?: return
        if (mode != FIELD) return
        // tetap di isian yang sama, dengan nilainya yang baru
        if (x.kind == PdfForm.Kind.TEXT || x.editable) { typingNow = true; view.focus(x to s, true); opened = if (x.kind == PdfForm.Kind.COMBO) x.labelOf(st[x]) else FormScript.edit(st[x], x.format); prepare(x, opened) }
        fieldDock(true)
    }

    // ------------------------------------------------------------------ hitungan & tombol

    private var filled = -1; private var total = -1
    /** Layar sempit (atau huruf sistem besar): bilah atas hanya cukup untuk angkanya. */
    private val slim get() = resources.configuration.let { it.screenWidthDp / it.fontScale < 345f }
    private fun paintAll(animate: Boolean) {
        val l = st.todo(); val n = l.count { !st.empty(it) }
        val t = if (l.isEmpty()) (if (st.marks.isEmpty()) "Ketuk halaman untuk menulis" else "${st.marks.size} tempelan") else if (n == l.size) "Semua ${l.size} isian terisi" else "$n dari ${l.size} terisi"
        val short = if (slim && l.isNotEmpty()) "$n/${l.size}" else t
        if (animate) counter.morphText(short) else counter.text = short
        counter.contentDescription = t
        if (n != filled || l.size != total) {
            val f = if (l.isEmpty()) 0f else n / l.size.toFloat()
            if (animate && Motion.on()) fillLine.animate().scaleX(f).setDuration(Motion.SPRING_SOFT_MS).setInterpolator(Motion.STANDARD).start() else fillLine.scaleX = f
            if (n == l.size && l.isNotEmpty() && filled in 0 until l.size && animate) { haptic(view); counter.boing(0.9f) }
            filled = n; total = l.size
        }
        fun dim(v: View, on: Boolean) { val a = if (on) 1f else 0.35f; if (v.alpha != a) if (animate && Motion.on()) v.animate().alpha(a).setDuration(Motion.FAST).start() else v.alpha = a }
        dim(undoBtn, st.canUndo); dim(redoBtn, st.canRedo)
    }

    // ---------------- papan bawah: alat, isian, tempelan

    private var nextBtn: TextView? = null
    private val toolViews = LinkedHashMap<Char, LinearLayout>()

    private fun idleDock(animate: Boolean) = swap(animate) {
        toolViews.clear()
        val row = hbox()
        fun t(id: Char, ic: Int, label: String) {
            val v = vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(3), 0, 0); minimumWidth = dp(56)
                add(FrameLayout(context).apply { addView(icon(ic, C.TEXT, 21), FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER)) }, w = dp(46), h = dp(28))
                add(tv(label, 11f, C.MUTED).apply { gravity = Gravity.CENTER; maxLines = 1 }, w = WRAP, top = 1)
                tappable(label) { useTool(id) }; background = null; springPress(0.9f)
            }
            toolViews[id] = v; row.add(v, w = dp(56), h = dp(48))
        }
        t('T', R.drawable.ic_edit, "Teks"); t('S', R.drawable.ic_sign, "TTD"); t('D', R.drawable.ic_calendar, "Tanggal"); t('4', R.drawable.ic_check, "Centang"); t('8', R.drawable.ic_close, "Silang"); t('o', R.drawable.ic_shapes, "Lingkari")
        val sv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dp(20)); addView(row) }
        dock.add(sv, w = 0, weight = 1f)
        nextBtn = navPrimary("Lanjut") { nextEmpty() }
        dock.addView(nextBtn, LinearLayout.LayoutParams(WRAP, dp(44)).apply { marginStart = dp(8) })
        paintNext(); paintTools()
    }

    private fun paintNext() {
        val b = nextBtn ?: return; val l = st.todo(); val left = l.count { st.empty(it) }
        b.visibility = if (l.isEmpty()) View.GONE else View.VISIBLE
        val t = if (left == 0) "Simpan PDF" else if (left == l.size) "Mulai isi" else "Lanjut"
        if (b.text.toString() != t) if (b.isShown) b.morphText(t) else b.text = t
        b.contentDescription = if (left == 0) t else "$t, $left isian masih kosong"
    }

    private fun paintTools() = toolViews.forEach { (id, v) ->
        val on = tool == id; val f = v.getChildAt(0) as FrameLayout; val had = f.background != null
        f.background = if (on) shape(C.PRIMARY_C, 100) else null; (f.getChildAt(0) as ImageView).setColorFilter(if (on) C.ON_PRIMARY_C else C.TEXT)
        (v.getChildAt(1) as TextView).setTextColor(if (on) C.ON_PRIMARY_C else C.MUTED); v.isSelected = on
        if (on && !had) f.boing(0.8f)
    }

    private fun pickTool(c: Char?) { if (tool == c) return; tool = c; if (::view.isInitialized) view.placing = c != null; paintTools() }

    private fun useTool(c: Char) {
        if (loose != null) closeLoose()
        view.pick(null)
        if (tool == c) { pickTool(null); return }
        when (c) {
            'S' -> FormUi.sign(this, "Tanda Tangan", ::photo, !form.f.encrypted) { g -> stick(g) }
            'D' -> { val p = view.page; val (x, y) = middle(p, 90f, 12f); add(FormMark.Text(p, ids++, x, y, today("d mmmm yyyy"), textSize(p), COLORS[0], texts[p]?.face ?: FormFont.SANS)) }
            else -> { pickTool(c); toast(if (c == 'T') "Ketuk tempat menulisnya" else if (c == 'o') "Ketuk yang ingin dilingkari" else "Ketuk tempat yang ingin ditandai") }
        }
    }

    private fun fieldDock(animate: Boolean) {
        val (x, s) = target ?: return
        swap(animate) {
            nextBtn = null; toolViews.clear()
            val caps = navCapsule()
            caps.add(capsuleBtn(R.drawable.ic_up, "Isian sebelumnya") { step(-1) }.also { if (next(-1) == null) it.alpha = 0.35f }, w = dp(40), h = dp(42))
            caps.add(capsuleBtn(R.drawable.ic_down, "Isian berikutnya") { step(1) }, w = dp(40), h = dp(42))
            dock.add(caps, w = WRAP, h = dp(44))
            val col = vbox(); val l = st.todo()
            col.add(tv(x.label.ifEmpty { "Isian ${l.indexOf(x) + 1}" }, 14f, C.TEXT, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            note = tv("", 12f, C.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
            col.add(note!!); dock.add(col, w = 0, weight = 1f, side = 10)
            if (x.kind == PdfForm.Kind.TEXT && !x.multi && (x.hint == PdfForm.Hint.NUMBER || x.hint == PdfForm.Hint.DATE || x.hint == PdfForm.Hint.TIME || x.hint == PdfForm.Hint.PHONE) && x.format == null)
                dock.add(tv(if (letters) "123" else "ABC", 13f, C.TEXT, true).apply { gravity = Gravity.CENTER; background = rippleBg(100, C.SURFACE2); tappable(if (letters) "Papan ketik angka" else "Papan ketik huruf") { letters = !letters; val at = pen.selectionStart; prepare(x, pen.text?.toString().orEmpty()); pen.setSelection(at.coerceIn(0, pen.text?.length ?: 0)); keyboard(true); (this as TextView).morphText(if (letters) "123" else "ABC") } }, w = dp(48), h = dp(40))
            dock.addView(navPrimary("Selesai") { leave() }, LinearLayout.LayoutParams(WRAP, dp(44)).apply { marginStart = dp(8) })
            hintNow()
        }
    }
    private var note: TextView? = null
    /** Isi kolom ketik saat dibuka: yang tersimpan keliru langsung dijelaskan, yang sedang diketik ditunggu dulu. */
    private var opened = ""
    /** Baris kecil di papan bawah: masalah ketikan bila ada, selain itu urutan & keterangannya. */
    private fun hintNow() {
        val (x, _) = target ?: return; val v = note ?: return
        val l = st.todo(); val t = if (typingNow) pen.text?.toString().orEmpty() else ""
        val err = if (typingNow && t.isNotBlank() && (x.format != null || x.range != null)) FormScript.accept(t, x.format, x.range, form.local).error else null
        // baru setengah diketik: beri contohnya saja; ditegur setelah lengkap tetapi keliru
        val bad = err?.takeIf { t == opened || !FormScript.partway(t, x.format, x.range) }; val tip = if (typingNow && (t.isBlank() || err != null)) FormScript.sample(x.format, form.local) else ""
        val s = bad ?: ("${l.indexOf(x) + 1} dari ${l.size}" + (if (x.required) " · wajib" else "") + if (tip.isNotEmpty()) " · $tip" else if (typingNow && x.maxLen > 0 && (x.maxLen <= 32 || t.length > x.maxLen * 0.8f)) " · ${t.length}/${x.maxLen}" else "")
        if (v.text.toString() != s) { v.maxLines = if (bad != null) 2 else 1; v.text = s; v.setTextColor(if (bad != null) C.ERROR else C.MUTED) }
    }
    private fun nudge() { ((dock.getChildAt(0) as? LinearLayout)?.getChildAt(1))?.boing(0.8f) }

    /** Isi papan bawah berganti; tingginya tetap, jadi halaman di belakangnya tidak ikut melompat. */
    private fun swap(animate: Boolean, build: () -> Unit) { if (animate && Motion.on() && dock.isLaidOut) dock.swapContent(dyDp = 6) { dock.removeAllViews(); build() } else { dock.removeAllViews(); build() } }

    // ---------------- saran di atas papan bawah

    private fun chip(label: String, ic: Int = 0, on: Boolean = false, strong: Boolean = false, run: () -> Unit) {
        val v = filterChip(label.replace('\n', ' ').let { if (it.length > 34) it.take(33) + "…" else it }, on, ic) { run() }
        if (strong && v is LinearLayout) {
            v.background = rippleBg(100, C.PRIMARY_C)
            for (i in 0 until v.childCount) when (val c = v.getChildAt(i)) { is TextView -> c.setTextColor(C.ON_PRIMARY_C); is ImageView -> c.setColorFilter(C.ON_PRIMARY_C) }
        }
        v.elevation = dp(3).toFloat(); v.outlineAmbientShadowColor = 0x33000000; v.outlineSpotShadowColor = 0x44000000
        chips.add(v, w = WRAP, h = dp(40), side = 4)
    }

    private fun suggest(x: PdfForm.Field, s: PdfForm.Spot) {
        chips.removeAllViews()
        fun put(v: String) { setText(x, v) }
        when {
            x.kind == PdfForm.Kind.CHECK -> chip("Centang", on = !st.empty(x)) { val on = st.empty(x); toggle(x, s); haptic(view); suggest(x, s); if (on) view.postDelayed({ if (target?.first === x) step(1) }, 320L) }
            x.kind == PdfForm.Kind.SIGN -> {
                chip(if (st.empty(x)) "Tanda tangani" else "Ganti tanda tangan", R.drawable.ic_sign) { signFor(x, s) }
                if (!st.empty(x)) chip("Hapus", R.drawable.ic_trash) { if (st.edit(mapOf(x to ""))) after(); haptic(view); suggest(x, s) }
            }
            x.kind == PdfForm.Kind.RADIO -> x.spots.filter { it.shown }.forEach { q -> chip(q.option.ifEmpty { q.on }, on = st[x] == q.on) { if (st.edit(mapOf(x to q.on))) after(quiet = x.id); haptic(view); view.postDelayed({ if (target?.first === x) step(1) }, 220L) } }
            x.kind == PdfForm.Kind.COMBO || x.kind == PdfForm.Kind.LIST && !x.many -> {
                x.opts.take(8).forEach { o -> chip(o.label.ifBlank { "(kosong)" }, on = st[x] == o.value) { pickOption(x, o.value) } }
                if (x.opts.size > 8) chip("Semua ${x.opts.size} pilihan", R.drawable.ic_checklist) { choose(x) }
            }
            x.kind == PdfForm.Kind.LIST -> chip("Pilih…", R.drawable.ic_checklist) { choose(x) }
            x.kind == PdfForm.Kind.TEXT -> {
                FormProfile.value(form, x, profile)?.takeIf { it != st[x] }?.let { v -> chip(FormScript.show(v, x.format, form.local).text, R.drawable.ic_user) { put(v) } }
                if (x.hint == PdfForm.Hint.DATE) { chip("Kalender", R.drawable.ic_calendar) { calendar(x) }; if (FormProfile.match(x)?.id != "lahir") chip("Hari ini", R.drawable.ic_clock) { putDate(x, moment()) } }
                if (x.hint == PdfForm.Hint.TIME) chip("Sekarang", R.drawable.ic_clock) { val p = (x.format as? FormScript.Format.Date)?.pattern ?: "HH:MM"; put(FormScript.print(moment(), p, form.local)) }
                // jawaban untuk pertanyaan yang sama di bagian lain formulir ini
                val key = x.label.lowercase(); val same = st.todo().filter { y -> y !== x && y.kind == PdfForm.Kind.TEXT && !st.empty(y) && (key.isNotEmpty() && y.label.lowercase() == key || x.hint == PdfForm.Hint.NAME && y.hint == PdfForm.Hint.NAME) }.map { st[it] }.distinct().filter { it != st[x] && (x.maxLen == 0 || it.length <= x.maxLen) }.take(3)
                for (v in same) chip(v, R.drawable.ic_copy) { put(v) }
            }
        }
        if (chips.childCount == 0) { hideStrip(); return }
        val was = strip.visibility == View.VISIBLE
        strip.visibility = View.VISIBLE; strip.scrollX = 0; strip.alpha = 1f; strip.animate().cancel()
        chips.cascadeIn(dyDp = if (was) 0 else 14, dxDp = if (was) 12 else 0, fade = true)
        if (!was) { raise(lift); strip.post { room() } }
    }
    private fun hideStrip() { if (strip.visibility != View.VISIBLE) return; strip.visibility = View.GONE; room() }

    /** Isi [x] dari saran, lalu lanjut ke isian berikutnya. */
    private fun setText(x: PdfForm.Field, v: String) {
        if (typingNow) { setting = true; pen.setText(FormScript.edit(v, x.format)); pen.setSelection(pen.text?.length ?: 0); setting = false; typed() }
        haptic(view); step(1)
    }
    private fun pickOption(x: PdfForm.Field, v: String) {
        if (typingNow) { setting = true; pen.setText(x.labelOf(v)); setting = false; commit() } else if (st.edit(mapOf(x to v))) after()
        haptic(view); view.postDelayed({ if (target?.first === x) step(1) }, 200L)
    }
    private fun choose(x: PdfForm.Field) = FormUi.choose(this, x, st[x]) { v -> if (st.edit(mapOf(x to v))) after(); if (target?.first === x) { fieldDock(true); suggest(x, target!!.second) } }

    private fun moment(): FormScript.Moment { val c = Calendar.getInstance(); return FormScript.Moment(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND)) }
    private fun today(p: String) = FormScript.print(moment(), p, form.local)

    private fun putDate(x: PdfForm.Field, t: FormScript.Moment) {
        val m = FormGuess.date(form, x, t); typingNow = false; view.live(null, 0)
        if (st.edit(m)) after()
        haptic(view); step(m.size)
    }

    private fun calendar(x: PdfForm.Field) {
        val now = moment(); val t = FormScript.moment(pen.text?.toString().orEmpty(), (x.format as? FormScript.Format.Date)?.pattern ?: "dd/mm/yyyy")?.takeIf { it.y > 0 } ?: now
        keyboard(false); stepping = true
        android.app.DatePickerDialog(this, { _, y, m, d -> putDate(x, FormScript.Moment(y, m + 1, d, now.h, now.min)) }, t.y, t.m - 1, t.d).apply {
            setOnDismissListener { stepping = false; if (target?.first === x && typingNow) keyboard(true) }
            inheritSecure(this@PdfFormActivity); show()
        }
    }

    // ------------------------------------------------------------------ tanda tangan

    private var onPhoto: ((Uri) -> Unit)? = null
    private val photoPick = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { u -> val f = onPhoto; onPhoto = null; if (u != null) f?.invoke(u) }
    private fun photo(done: (Uri) -> Unit) { onPhoto = done; photoPick.launch("image/*") }

    private fun signFor(x: PdfForm.Field, s: PdfForm.Spot) {
        if (mode == FIELD) view.show(s.page, s.box, 14f)
        FormUi.sign(this, x.label.ifEmpty { "Tanda Tangan" }, ::photo, !form.f.encrypted) { g -> if (st.edit(mapOf(x to keepInk(g)))) after(); haptic(view); if (target?.first === x) step(1) }
    }
    private fun keepInk(g: FormInk): String { val id = "ttd${st.inks.size + 1}"; st.inks[id] = g; return id }

    /** Tanda tangan bebas di tengah bagian yang sedang dilihat, langsung terpilih untuk digeser. */
    private fun stick(g: FormInk) {
        val p = view.page; val w = 130f; val h = w * g.h / g.w; val (x, y) = middle(p, w, h)
        add(FormMark.Pic(p, ids++, keepInk(g), floatArrayOf(x, y, x + w, y + h)))
    }

    /** Pojok kotak [w]×[h] (pt) di tengah bagian halaman [p] yang terlihat. */
    private fun middle(p: Int, w: Float, h: Float): Pair<Float, Float> {
        view.onScreen(p, floatArrayOf(0f, 0f, 1f, 1f), box); val k = view.k
        val cx = (view.width / 2f - box.left) / k; val cy = ((glassTop + view.height - glassBottom - board) / 2f - box.top) / k
        val pg = form.pages[p]; return (cx - w / 2).coerceIn(2f, max(2f, pg.w - w - 2f)) to (cy - h / 2).coerceIn(2f, max(2f, pg.h - h - 2f))
    }

    // ------------------------------------------------------------------ tempelan bebas

    private fun textSize(p: Int) = (texts[p]?.size ?: 11f).coerceIn(8f, 14f)
    private fun add(m: FormMark, pick: Boolean = true) { pickTool(if (m is FormMark.Tick) tool else null); if (st.edit(marks1 = st.marks + m)) { view.born(m); after(); haptic(view); if (pick) view.pick(m) } }

    override fun onPaper(page: Int, x: Float, y: Float) {
        if (loose != null) { closeLoose(); return }
        if (mode == FIELD) { leave(); return }
        if (page < 0) return
        val t = tool ?: if (st.todo().isEmpty()) 'T' else return
        val size = textSize(page)
        when (t) {
            'T' -> write(page, x, y)
            'o' -> add(FormMark.Tick(page, ids++, 'o', floatArrayOf(x - size * 2.2f, y - size * 0.85f, x + size * 2.2f, y + size * 0.85f), COLORS[0])).also { pickTool(null) }
            else -> { val z = size * 0.62f; add(FormMark.Tick(page, ids++, t, floatArrayOf(x - z, y - z, x + z, y + z), COLORS[0]), pick = false) }
        }
    }

    /** Menulis bebas di titik yang diketuk; garis dasarnya diluruskan dengan teks di sebelahnya. */
    private fun write(page: Int, x: Float, y: Float, old: FormMark.Text? = null) {
        val size = old?.size ?: textSize(page); val face = old?.face ?: texts[page]?.face ?: FormFont.SANS
        val base = old?.y ?: (y + size * 0.32f).let { b -> texts[page]?.baseline(b) ?: b }
        pickTool(null); view.pick(null)
        loose = Loose(page, old?.x ?: x, base, size, old?.color ?: COLORS[0], face, old); fieldBack.isEnabled = true
        if (mode != FIELD) zoomed = view.k > view.fit * 1.05f
        setting = true
        pen.filters = emptyArray(); pen.isSingleLine = false; pen.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        pen.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI; pen.typeface = FormView.face(this, face); pen.setTextColor(old?.color ?: COLORS[0]); pen.isCursorVisible = true; pen.gravity = Gravity.TOP or Gravity.START
        pen.contentDescription = "Teks tempelan"; pen.setText(old?.text.orEmpty()); pen.setSelection(pen.text?.length ?: 0); pen.visibility = View.VISIBLE
        setting = false; old?.let { view.hidden = it.id }
        laid = 0f; place(); stepping = true; keyboard(true); view.post { stepping = false }
        view.show(page, floatArrayOf(loose!!.x, base - size, loose!!.x + 120f, base + size * 0.3f), size)
        swap(true) {
            nextBtn = null; toolViews.clear()
            dock.add(tv("Tulis di halaman", 14f, C.TEXT, true), w = 0, weight = 1f, side = 6)
            dock.addView(navPrimary("Selesai") { closeLoose() }, LinearLayout.LayoutParams(WRAP, dp(44)).apply { marginStart = dp(8) })
        }
    }

    private fun closeLoose() {
        val q = loose ?: return
        // baris yang dipenggal kolom ketik menjadi baris sungguhan supaya hasilnya sama dengan yang terlihat
        val l = pen.layout; val raw = pen.text?.toString().orEmpty()
        val t = (if (l == null || l.text.toString() != raw) raw else (0 until l.lineCount).joinToString("\n") { raw.substring(l.getLineStart(it), l.getLineEnd(it)).trimEnd('\n', ' ') }).trimEnd()
        loose = null; view.hidden = -1; hidePen(); keyboard(false); fieldBack.isEnabled = false
        val m = if (t.isBlank()) null else FormMark.Text(q.page, q.old?.id ?: ids++, q.x, q.y, t, q.size, q.color, q.face)
        val list = if (q.old != null) st.marks.mapNotNull { if (it.id == q.old.id) m else it } else if (m != null) st.marks + m else st.marks
        val same = q.old != null && m != null && q.old.text == m.text
        if (!same && st.edit(marks1 = list)) after()
        mode = IDLE; idleDock(true)
        if (!zoomed && view.k > view.fit * 1.02f) view.postDelayed({ if (mode == IDLE && loose == null && !isDestroyed) view.fitPage() }, 40L)
    }

    override fun onRetype(m: FormMark.Text) = write(m.page, m.x, m.y, m)
    /** Centang/silang yang diketuk lagi dengan alat yang sama: dihapus, seperti kotak centang biasa. */
    override fun onAgain(m: FormMark): Boolean {
        if (m !is FormMark.Tick || m.kind != tool) return false
        if (st.edit(marks1 = st.marks.filter { it.id != m.id })) after(); haptic(view); return true
    }

    override fun onMoved(from: FormMark, to: FormMark) { if (st.edit(marks1 = st.marks.map { if (it.id == from.id) to else it })) after() }

    override fun onPick(m: FormMark?) {
        if (m == null) { if (mode == MARK) { mode = IDLE; fieldBack.isEnabled = false; idleDock(true) }; return }
        if (mode == FIELD) { commit(); target = null; hidePen(); keyboard(false); view.focus(null); hideStrip() }
        pickTool(null); mode = MARK; fieldBack.isEnabled = true
        swap(true) {
            nextBtn = null; toolViews.clear()
            val row = hbox()
            val caps = navCapsule()
            caps.add(capsuleBtn(R.drawable.ic_minus, "Perkecil") { scale(1 / 1.12f) }, w = dp(38), h = dp(42)); caps.add(capsuleBtn(R.drawable.ic_plus, "Perbesar") { scale(1.12f) }, w = dp(38), h = dp(42))
            row.add(caps, w = WRAP, h = dp(44))
            // hapus paling dekat ke ujung kiri: tetap terjangkau tanpa menggeser bilah di layar sempit
            row.add(iconBtn(R.drawable.ic_trash, "Hapus", C.RED) { drop() }, w = dp(40), h = dp(44), side = 2)
            if (m !is FormMark.Pic || st.inks[m.ink]?.rgb == null) COLORS.forEachIndexed { i, c -> row.add(View(this).apply { background = shape(if (C.dark && i == 0) 0xFF3A3A38.toInt() else c, 100); tappable("Warna ${COLOR_NAMES[i]}") { tint(c); boing(0.7f) }; springPress(0.86f) }, w = dp(28), h = dp(28), side = 4) }
            row.add(iconBtn(R.drawable.ic_copy, "Gandakan") { twin() }, w = dp(40), h = dp(44))
            dock.add(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, w = 0, weight = 1f)
            dock.addView(navPrimary("Selesai") { view.pick(null) }, LinearLayout.LayoutParams(WRAP, dp(44)).apply { marginStart = dp(8) })
        }
    }

    private fun change(f: (FormMark) -> FormMark) { val p = view.picked ?: return; val m = st.marks.firstOrNull { it.id == p.id } ?: return; if (st.edit(marks1 = st.marks.map { if (it.id == m.id) f(m) else it })) after() }
    private fun scale(k: Float) = change { m -> val b = view.bounds(m); when (m) {
        is FormMark.Text -> FormMark.Text(m.page, m.id, m.x, b[1] + (m.size * k).coerceIn(5f, 96f) * m.face.asc, m.text, (m.size * k).coerceIn(5f, 96f), m.color, m.face)
        is FormMark.Tick -> FormMark.Tick(m.page, m.id, m.kind, grow(b, k), m.color)
        is FormMark.Pic -> FormMark.Pic(m.page, m.id, m.ink, grow(b, k)) } }
    private fun grow(b: FloatArray, k: Float): FloatArray { val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2; val w = (b[2] - b[0]) / 2 * k; val h = (b[3] - b[1]) / 2 * k; return floatArrayOf(cx - w, cy - h, cx + w, cy + h) }
    private fun tint(c: Int) = change { m -> when (m) {
        is FormMark.Text -> FormMark.Text(m.page, m.id, m.x, m.y, m.text, m.size, c, m.face); is FormMark.Tick -> FormMark.Tick(m.page, m.id, m.kind, m.box, c)
        is FormMark.Pic -> { val g = st.inks.getValue(m.ink); FormMark.Pic(m.page, m.id, keepInk(FormInk(g.w, g.h, g.strokes.map { FormInk.Stroke(it.pts, it.width, c) })), m.box) } } }
    private fun drop() { val p = view.picked ?: return; view.pick(null); if (st.edit(marks1 = st.marks.filter { it.id != p.id })) after() }
    private fun twin() { val m = view.picked ?: return; val d = 12f; val n = when (m) { is FormMark.Text -> FormMark.Text(m.page, ids++, m.x + d, m.y + d, m.text, m.size, m.color, m.face); is FormMark.Tick -> FormMark.Tick(m.page, ids++, m.kind, FloatArray(4) { m.box[it] + d }, m.color); is FormMark.Pic -> FormMark.Pic(m.page, ids++, m.ink, FloatArray(4) { m.box[it] + d }) }; if (st.edit(marks1 = st.marks + n)) { after(); view.pick(n) } }

    // ------------------------------------------------------------------ data diri

    private fun offerProfile() {
        if (profile.isEmpty() || strip.visibility == View.VISIBLE) return
        val m = FormProfile.fill(st, profile); if (m.size < 2) return
        chips.removeAllViews()
        chip("Isi ${m.size} isian dari data diri", R.drawable.ic_wand, strong = true) {
            hideStrip(); val now = FormProfile.fill(st, profile)
            if (st.edit(now)) { paintAll(true); keepSoon(); paintNext(); view.pulse(now.keys.map { it.id }, step = 70L); haptic(view); toast("${now.size} isian terisi. Periksa lagi sebelum disimpan.") }
        }
        strip.visibility = View.VISIBLE; raise(lift); chips.cascadeIn(dyDp = 18, fade = true); strip.post { room() }
    }

    private fun keepProfile(m: Map<String, String>) {
        Perf.io.execute { val ok = FormVault.save(applicationContext, m); runOnUiThread { if (isDestroyed) return@runOnUiThread; if (ok) { profile = m; toast(if (m.isEmpty()) "Data diri dihapus" else "Data diri disimpan"); if (mode == IDLE) { hideStrip(); offerProfile() } } else toast("Data diri tidak bisa disimpan di HP ini") } }
    }

    // ------------------------------------------------------------------ simpan

    private var out: File? = null; private var lockedOut = false

    private fun save() {
        if (!ready) return
        leave(); view.pick(null)
        if (st.marks.isEmpty() && st.edits().isEmpty()) { toast("Belum ada yang diisi"); return }
        val lack = st.missing(); val odd = st.todo().filter { view.problem(it) != null }
        val x = odd.firstOrNull() ?: lack.firstOrNull()
        if (x == null) { ask(); return }
        val msg = listOfNotNull(if (lack.isEmpty()) null else "${lack.size} isian wajib masih kosong", if (odd.isEmpty()) null else "${odd.size} isian belum sesuai formatnya").joinToString(" dan ")
        AlertDialog.Builder(this).setTitle("Periksa dulu?").setMessage("$msg. Mulai dari \"${x.label.ifEmpty { "Isian ${x.id + 1}" }}\".")
            .setPositiveButton("Lengkapi") { _, _ -> enter(x, x.spots.first { it.shown }); view.shake(x) }.setNegativeButton("Tetap simpan") { _, _ -> ask() }.setNeutralButton("Batal", null).show()
    }

    private fun ask() {
        val real = form.askable
        val opts = if (!real) null else listOf(SaveOption("Masih bisa diubah", "Isiannya bisa diganti lagi di Depup, Acrobat, atau peramban"), SaveOption("Dikunci", "Isian menyatu dengan halaman, jadi terbaca sama di semua aplikasi", tag = "Untuk dikirim"))
        val base = Files.baseName(name).removeSuffix("_terisi")
        saveSheet("Simpan Formulir", "Berkas aslinya tidak berubah", base + "_terisi", opts, if (lockedOut) 1 else 0, "Simpan PDF", heading = "Isian di hasilnya") { n, opt -> store(n, !real || opt == 1) }
    }

    private fun store(title: String, locked: Boolean) {
        val f = out?.takeIf { Files.baseName(it.name) == title } ?: Files.namedOut(this, title, "pdf")
        val s = st; val pw = password; saving = true
        work("Menyimpan formulir…", { reader.submit(Callable { produce(s, f, locked, pw) }).get() }) { r ->
            saving = false; readNext()
            r.onSuccess { out = f; lockedOut = locked; st.saved(); FormDrafts.markLive(draftId, false); FormDrafts.clear(this, draftId); FormDrafts.markLive(draftId, true); keptSource = false; saved(f, locked) }
                .onFailure { fail(it.cause ?: it) { store(title, locked) } }
        }
    }

    /** Ditulis ke berkas sementara, dibaca ulang & diperiksa, baru menggantikan hasil sebelumnya. */
    private fun produce(s: FormState, f: File, locked: Boolean, pw: String): File {
        val tmp = File(f.parentFile, f.name + ".part")
        try {
            FileOutputStream(tmp).buffered(1 shl 16).use { FormSave.write(s, it, locked, FormView.PEN) }
            FormSave.check(s, tmp.readBytes(), locked, pw)?.let { throw PdfException("Hasil simpan belum benar: $it") }
            Durable.commit(tmp, f)
        } finally { tmp.delete() }
        return f
    }

    private fun saved(f: File, locked: Boolean) {
        val u = Files.uriFor(this, f); Recent.add(this, u, f.name, PDF); Meta.setLastJob(this, "Formulir disimpan", f)
        val real = form.askable
        val acts = ArrayList<SheetAction>()
        if (real && !locked) acts.add(SheetAction(R.drawable.ic_lock, "Buat versi terkunci untuk dikirim") { store(Files.baseName(f.name).removeSuffix("_terisi") + "_terkunci", true) })
        acts.add(SheetAction(R.drawable.ic_chat, "Kirim via WhatsApp", C.TEAL, C.TEAL_BG) { Files.share(this, u, PDF, true) })
        acts.add(SheetAction(R.drawable.ic_share, "Bagikan ke aplikasi lain") { Files.share(this, u, PDF, false) })
        val learn = if (form.f.encrypted) emptyMap() else FormProfile.learn(st, profile)
        val card = if (learn.size < 2) null else vbox(14).apply {
            background = shape(C.PRIMARY_C, 16)
            add(tv("Simpan data diri ini untuk formulir berikutnya?", 14f, C.TEXT, true))
            add(tv(learn.keys.mapNotNull { FormProfile.key(it)?.title }.joinToString(", ") + ". Terenkripsi, hanya di HP ini.", 12f, C.MUTED), top = 3)
            add(btn("Simpan data diri", true, C.ACCENT) { keepProfile(profile + learn); collapseOut {} }, top = 10, w = WRAP)
        }
        resultSheet("Formulir disimpan", "${f.name} · ${Files.fmtSize(f.length())}", if (real && !locked) "Bila penerima melihat isiannya kosong, kirim versi terkunci." else "", "Buka Dokumen", { Files.open(this, u, PDF) }, acts, card)
    }

    private fun askClose() {
        if (!ready) { finish(); return }
        leave()
        if (!st.dirty) { finish(); return }
        AlertDialog.Builder(this).setTitle("Simpan isian?").setMessage("Isian formulir ini belum disimpan.")
            .setPositiveButton("Simpan") { _, _ -> save() }.setNegativeButton("Jangan simpan") { _, _ -> st.saved(); finish() }.setNeutralButton("Batal", null).show()
    }

    // ------------------------------------------------------------------ draf

    private val keepNow = Runnable { keep() }
    private fun keepSoon() { if (form.f.encrypted) return; view.removeCallbacks(keepNow); view.postDelayed(keepNow, 1_200L) }
    private var keptSource = false

    /** Isian yang belum disimpan ditulis ke penyimpanan privat, supaya tidak hilang bila Android mematikan aplikasi. */
    private fun keep() {
        if (!ready || form.f.encrypted || !st.dirty) return
        val json = try { json() } catch (_: Throwable) { return }
        val src = if (keptSource) null else data; keptSource = true; val id = draftId; val t = name; val c = applicationContext
        Perf.writer.execute {
            if (src != null) try { val f = FormDrafts.source(c, id); if (!f.isFile || f.length() != src.size.toLong()) { val tmp = File(f.parentFile, f.name + ".part"); tmp.writeBytes(src); Durable.commit(tmp, f) } } catch (_: Throwable) { return@execute }
            FormDrafts.write(c, id, t, null) { f -> val tmp = File(f.parentFile, f.name + ".part"); tmp.writeText(json); Durable.commit(tmp, f, { it.length() > 0L && it.readText().endsWith("}") }) }
        }
    }

    private fun tag(x: PdfForm.Field): String = if (x.real) "r:${x.kind}:${x.name}" else x.spots[0].let { "g:${it.page}:${x.kind}:${it.box[0].roundToInt()}:${it.box[1].roundToInt()}" }

    private fun json(): String {
        val j = JSONObject().put("v", 1).put("page", view.page)
        j.put("vals", JSONArray().also { a -> for ((x, v) in st.edits()) a.put(JSONObject().put("k", tag(x)).put("v", v)) })
        fun nums(v: FloatArray) = JSONArray().also { a -> for (n in v) a.put((n * 100).roundToInt() / 100.0) }
        j.put("marks", JSONArray().also { a -> for (m in st.marks) a.put(when (m) {
            is FormMark.Text -> JSONObject().put("t", "T").put("b", nums(floatArrayOf(m.x, m.y, m.size))).put("s", m.text).put("c", m.color).put("f", m.face.family)
            is FormMark.Tick -> JSONObject().put("t", m.kind.toString()).put("b", nums(m.box)).put("c", m.color)
            is FormMark.Pic -> JSONObject().put("t", "P").put("b", nums(m.box)).put("s", m.ink)
        }.put("p", m.page)) })
        val used = st.marks.filterIsInstance<FormMark.Pic>().map { it.ink } + st.edits().filter { it.key.kind == PdfForm.Kind.SIGN }.values
        j.put("inks", JSONObject().also { o -> for (id in used.toSet()) { val g = st.inks[id] ?: continue
            val q = JSONObject().put("w", g.w.toDouble()).put("h", g.h.toDouble())
            if (g.rgb != null && g.alpha != null) q.put("pw", g.pw).put("ph", g.ph).put("rgb", pack(g.rgb)).put("a", pack(g.alpha))
            q.put("s", JSONArray().also { a -> for (s in g.strokes) a.put(JSONObject().put("w", s.width.toDouble()).put("c", s.color).put("p", nums(s.pts))) }); o.put(id, q) } })
        return j.toString()
    }
    private fun pack(b: ByteArray) = Base64.encodeToString(PdfAppend.deflate(b), Base64.NO_WRAP)
    private fun unpack(s: String, n: Int): ByteArray { val i = java.util.zip.Inflater(); try { i.setInput(Base64.decode(s, Base64.NO_WRAP)); val o = ByteArray(n); var at = 0; while (at < n) { val k = i.inflate(o, at, n - at); if (k <= 0) break; at += k }; return o } finally { i.end() } }

    private fun revive(s: FormState, j: JSONObject) {
        val by = s.form.fields.associateBy { tag(it) }; val vals = HashMap<PdfForm.Field, String>()
        j.optJSONArray("vals")?.let { a -> for (i in 0 until a.length()) { val o = a.getJSONObject(i); by[o.optString("k")]?.let { vals[it] = o.optString("v") } } }
        fun nums(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
        val marks = ArrayList<FormMark>()
        j.optJSONArray("marks")?.let { a -> for (i in 0 until a.length()) { val o = a.getJSONObject(i); val p = o.optInt("p"); if (p !in s.form.pages.indices) continue; val b = nums(o.getJSONArray("b")); val t = o.optString("t")
            marks.add(when (t) { "T" -> FormMark.Text(p, ids++, b[0], b[1], o.optString("s"), b[2], o.optInt("c"), FormFont.get(o.optInt("f"))); "P" -> FormMark.Pic(p, ids++, o.optString("s"), b); else -> FormMark.Tick(p, ids++, t.firstOrNull() ?: '4', b, o.optInt("c")) }) } }
        val inks = HashMap<String, FormInk>()
        j.optJSONObject("inks")?.let { o -> for (id in o.keys()) { val q = o.getJSONObject(id); val pw = q.optInt("pw"); val ph = q.optInt("ph"); val a = q.optJSONArray("s") ?: JSONArray()
            inks[id] = FormInk(q.getDouble("w").toFloat(), q.getDouble("h").toFloat(), (0 until a.length()).map { n -> a.getJSONObject(n).let { FormInk.Stroke(nums(it.getJSONArray("p")), it.getDouble("w").toFloat(), it.getInt("c")) } },
                if (pw in 1..2000 && ph in 1..2000) unpack(q.getString("rgb"), pw * ph * 3) else null, if (pw in 1..2000 && ph in 1..2000) unpack(q.getString("a"), pw * ph) else null, pw, ph) } }
        s.revive(vals, marks, inks)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString(STATE_DRAFT, draftId) }

    override fun onStop() {
        super.onStop()
        if (isFinishing) { FormDrafts.markLive(draftId, false); val c = applicationContext; val id = draftId; Perf.writer.execute { FormDrafts.clear(c, id) }; return }
        if (ready) { if (typingNow) { val q = target; commit(); target = q; if (q != null && (q.first.kind == PdfForm.Kind.TEXT || q.first.editable)) { typingNow = true; view.focus(q, true); if (q.first.comb) view.live(pen.text?.toString().orEmpty(), pen.selectionStart.coerceAtLeast(0)) } }; view.removeCallbacks(keepNow); keep() }
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); if (ready) { laid = 0f; view.post { if (!isDestroyed) { place(); target?.let { (x, s) -> aim(x, s) } } } } }

    override fun onDestroy() {
        FormDrafts.markLive(draftId, false)
        if (::view.isInitialized) { view.removeCallbacks(keepNow); view.released() }
        if (::pages.isInitialized) pages.close()
        reader.shutdown()
        data = null
        super.onDestroy()
    }
}
