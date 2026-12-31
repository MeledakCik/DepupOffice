package cloud.depup.office

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.InputType
import android.text.SpannableString
import android.annotation.SuppressLint
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StrikethroughSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Editor dokumen Word ala Microsoft Word, tetap sederhana:
 *  - Pita menu berlabel: Beranda · Sisipkan · Tata Letak · Tinjau (+ Tabel saat kursor di tabel).
 *  - Format karakter (font, ukuran, tebal, miring, garis bawah, coret, superskrip/subskrip, warna, stabilo),
 *    format paragraf (gaya judul, rata, daftar poin/nomor, inden, spasi), tabel, gambar, tanda tangan,
 *    pemisah halaman, simbol, tanggal, ukuran kertas/orientasi/margin, cari & ganti, jumlah kata,
 *    bacakan, cetak/PDF, urungkan/ulangi.
 *  - Semua perubahan ditulis ke berkas .docx asli lewat [DocxDocument] tanpa merusak bagian lain.
 */
class DocEditorActivity : AppCompatActivity() {

    /** Tutup = mengecil kembali ke ikon/kartu asalnya ([Hero]); tanpa asal → tutup biasa. */
    override fun finish() { if (!Hero.close(this)) super.finish() }

    companion object {
        /** Ukuran cepat gambar: bagian dari lebar area tulis. */
        private val PIC_SIZES = listOf("Ukuran kecil (30%)" to 0.3f, "Ukuran sedang (50%)" to 0.5f, "Ukuran besar (75%)" to 0.75f, "Selebar halaman (100%)" to 1f)
        private const val TAB_KOP = 5
        /** Jumlah baris tabel per potongan pembangunan bertahap. */
        private const val TABLE_CHUNK = 8
        /** Anggaran membangun tampilan maks. per frame (ms) di 60 Hz — sisa frame untuk ukur/gambar & masukan pengguna. */
        private const val FRAME_BUDGET_MS = 6L
        /** Anggaran per frame selama editor masih tertutup layar memuat (frame tak terlihat; animasi memuat tetap jalan). */
        private const val COVER_BUDGET_MS = 24L
        /** Batas lama layar memuat menutup editor — lebih dari ini, halaman dibuka & sisa blok menyusul bertahap. */
        private const val COVER_MAX_MS = 2500L
        const val EXTRA_URI = "uri"
        const val EXTRA_TEMPLATE = "template"
        /** Nomor komentar yang langsung dibuka (dari "Balas di editor" di mode baca). */
        const val EXTRA_COMMENT = "comment"
        /** Buka dari draf pemulihan [DocDrafts] (id draf). */
        const val EXTRA_DRAFT = "draft"
        private const val STATE_DRAFT = "depup.draftId"
        private const val STATE_SAVED = "depup.savedFile"
        const val TEMPLATE_SURAT = "surat"
        const val TEMPLATE_CV = "cv"
        const val TEMPLATE_BLANK = "blank"

        private val TEXT_COLORS = listOf(
            0xFF000000, 0xFF404040, 0xFF7F7F7F, 0xFFC00000, 0xFFFF0000, 0xFFFFC000, 0xFFFFFF00,
            0xFF92D050, 0xFF00B050, 0xFF00B0F0, 0xFF0070C0, 0xFF002060, 0xFF7030A0, 0xFF833C0B
        ).map { it.toInt() }
        private val HIGHLIGHTS = listOf("yellow", "green", "cyan", "magenta", "red", "blue", "lightGray", "darkYellow")
        private val FONTS = listOf(
            "Calibri", "Arial", "Times New Roman", "Cambria", "Georgia", "Verdana", "Tahoma",
            "Segoe UI", "Garamond", "Book Antiqua", "Century Gothic", "Courier New"
        )
        private val SIZES = listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 22, 24, 26, 28, 36, 48, 72)
        private val SYMBOLS = listOf(
            "©", "®", "™", "°", "±", "×", "÷", "≈", "≠", "≤", "≥", "√", "∞", "π", "Σ", "Ω",
            "€", "£", "¥", "Rp", "•", "…", "—", "–", "«", "»", "“", "”", "¼", "½", "¾", "²", "³",
            "→", "←", "↑", "↓", "✓", "✗", "★", "☎", "✉", "§", "¶", "†", "‰"
        )
        private class Paper(val label: String, val w: Int, val h: Int)
        private val PAPERS = listOf(
            Paper("A4", 11906, 16838), Paper("F4 / Folio", 12189, 18709), Paper("Letter", 12240, 15840),
            Paper("Legal", 12240, 20160), Paper("A5", 8391, 11906)
        )
        private class Margins(val label: String, val desc: String, val t: Int, val r: Int, val b: Int, val l: Int)
        private val MARGINS = listOf(
            Margins("Normal", "2,54 cm semua sisi", 1440, 1440, 1440, 1440),
            Margins("Sempit", "1,27 cm semua sisi", 720, 720, 720, 720),
            Margins("Sedang", "atas/bawah 2,54 · kiri/kanan 1,91 cm", 1440, 1080, 1440, 1080),
            Margins("Lebar", "atas/bawah 2,54 · kiri/kanan 5,08 cm", 1440, 2880, 1440, 2880),
            Margins("Skripsi / Surat Resmi", "kiri 4 · atas 4 · kanan 3 · bawah 3 cm", 2268, 1701, 1701, 2268)
        )
    }

    class Pending(val editor: ParaEdit, val pos: Int, val fmt: CharFmt)
    internal class Owner(val list: MutableList<EBlock>, val box: LinearLayout, val cell: ECell?, val row: ERow?, val table: ETable?,
        /** Lebar isi sel (px); 0 = selebar area tulis halaman. */
        val cellW: Int = 0)
    internal class Snap(val body: List<EBlock>, val page: PageSetup?, val focusIdx: Int, val focusPos: Int, val comments: List<DocComment>, val notes: Map<NoteRef, DocNote>,
        /** Kop & kaki halaman; null = titik urungkan di dalam penyuntingan kop itu sendiri. */
        val kop: DocKopUi.Snap? = null, val flat: Boolean = false)
    internal class ParaRow(val root: EdgeRow, val label: TextView, val editor: ParaEdit, val images: LinearLayout)


    /**
     * Satu lembar sunting: isi dokumen, atau satu kop/kaki halaman ([DocKopUi]). Penyuntingnya sama (paragraf, tabel,
     * gambar, seleksi, urungkan); yang berganti hanya dokumennya, kotaknya, dan peta barisnya.
     */
    internal class Stage(val doc: DocxDocument, val box: PagedBox) {
        val rows = HashMap<EPara, ParaRow>()
        val owners = HashMap<EPara, Owner>()
        var current: ParaEdit? = null
        val undo = ArrayDeque<Snap>()
        val redo = ArrayDeque<Snap>()
        /** Halaman yang isi otomatisnya (nomor halaman, …) sedang ditampilkan; hanya untuk kop & kaki. */
        var page: PageCtx? = null
        /** Wadah kop ini beserta gambar mengambangnya; null = isi dokumen. */
        var frame: KopFrame? = null
        val isKop get() = doc.host != null
    }
    private lateinit var st: Stage
    /** Panggung isi dokumen. */
    private lateinit var home: Stage
    /** Dokumen utama, juga selagi kopnya yang disunting. */
    internal lateinit var book: DocxDocument
        private set
    /** Dokumen yang sedang disunting: [book], atau isi salah satu kopnya. */
    internal val doc: DocxDocument get() = st.doc
    internal val stage: Stage get() = st
    /** Jalankan [run] seolah-olah [s] yang sedang disunting. */
    internal fun <T> on(s: Stage, run: () -> T): T { val old = st; st = s; try { return run() } finally { st = old } }
    internal fun switchTo(s: Stage) { unpick(); clearSpan(); typing = false; handler.removeCallbacks(endTyping); pending = null; st = s; updateUndoButtons(); updateTableTab() }
    internal val kop = DocKopUi(this)
    internal val toc = DocTocUi(this)
    /** Tautan, komentar, dan catatan kaki (lihat [DocMarksUi]). */
    internal val marks = DocMarksUi(this)
    /** Lacak perubahan (lihat [DocRevUi]). */
    internal val revs = DocRevUi(this)
    internal val tracks: Boolean get() = ::book.isInitialized && book.tracking
    private var docName = "Dokumen"
    private var savedFile: File? = null
    /**
     * Revisi (Modul 06): tiap edit menaikkan revisi ([Revision]); revisi tersimpan hanya naik setelah simpan SUKSES, dan hanya ke
     * revisi yang benar-benar ditulis. "Ada perubahan" diturunkan dari keduanya — edit yang masuk selama penyimpanan
     * berjalan tetap dianggap belum tersimpan (draf pemulihannya tidak dibuang).
     */
    private val rv = Revision()
    private val dirty get() = rv.dirty
    /** Id draf pemulihan sesi editor ini ([DocDrafts]). */
    private var draftId = java.util.UUID.randomUUID().toString()
    /** Draf yang akan/telah dipulihkan saat membuka. */
    private var restoreDraft: DraftStore.Draft? = null
    /** Simpan manual (latar) & tulis draf (onStop) tidak boleh membaca model bersamaan. */
    private val saveLock = Any()

    internal lateinit var scroll: ScrollView
        private set
    private lateinit var pageCard: LinearLayout
    internal val pageBox: PagedBox get() = st.box
    internal lateinit var pageStack: PageStack
        private set
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var tabRow: PillRow
    private lateinit var ribbonScroll: HorizontalScrollView
    private lateinit var ribbon: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var topBarV: View
    private lateinit var tabsBarV: View
    private lateinit var statusBarV: View
    /** Baris status di bawah judul (titik + teks); disembunyikan saat HP dimiringkan. */
    private lateinit var statusRow: View
    private lateinit var statusDot: View
    /** Keyboard sedang tampil (diperkirakan dari tinggi area tampak jendela). */
    private var imeShown = false
    private lateinit var zoomTv: TextView
    private lateinit var undoBtn: View
    private lateinit var redoBtn: View
    private var findBar: View? = null
    private var glass: GlassScaffold? = null

    private val rows get() = st.rows
    private val owners get() = st.owners
    private var current: ParaEdit? get() = st.current; set(v) { st.current = v }
    private var tab = 0
    private var tableTabShown = false
    private lateinit var zoomFrame: ZoomFrame

    var pending: Pending? = null
    var softBreak = false

    private val undo get() = st.undo
    private val redo get() = st.redo
    private var typing = false
    private var inCommand = false
    private val handler = Handler(Looper.getMainLooper())
    private val endTyping = Runnable { typing = false }
    private val statusTick = Runnable { updateStatus() }

    private val toolStates = ArrayList<() -> Unit>()
    /**
     * Bitmap gambar dokumen, LRU berbatas byte. Dulu HashMap tanpa batas: dokumen penuh foto menumpuk puluhan MB
     * bitmap → GC berat (ketikan tersendat) sampai kehabisan memori (gambar berikutnya gagal tampil).
     */
    private val imgCache = object : android.util.LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).coerceIn(8L shl 20, 48L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Memori menipis / aplikasi ke latar: bitmap gambar dilepas (dibaca ulang saat dibutuhkan lagi). */
    private val trimImages: () -> Unit = { runOnUiThread { imgCache.evictAll() } }
    /** Gambar yang memang tidak bisa dibaca (tidak dicoba ulang tiap render). */
    private val imgFailed = HashSet<String>()
    private var printView: WebView? = null

    private var onImgPickCb: ((Uri) -> Unit)? = null
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        // dibatalkan pun tujuannya dilupakan: "Gambar" berikutnya harus menyisipkan, bukan mengganti gambar lama
        val cb = onImgPickCb
        onImgPickCb = null
        if (uri != null) {
            if (cb != null) cb(uri) else insertImageFrom(uri)
        }
    }

    // =========================================================================================
    // Siklus hidup
    // =========================================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Perf.onTrim(trimImages)
        Theme.apply(this)
        // Membaca & mengurai .docx bisa makan waktu (dokumen puluhan halaman) — dikerjakan di latar,
        // layar memuat tampil seketika alih-alih aplikasi terlihat membeku.
        // Kerangka halaman tampil seketika; putaran hanya bila memuat > 300 ms (lihat loadingShell).
        setContentView(loadingShell("Membuka dokumen…", SHELL_DOC))
        // Pulihkan: (1) Android mematikan aplikasi saat di latar lalu membuat ulang layar ini → draf sesi ini;
        // (2) dari layar utama ("Pulihkan dokumen?") → EXTRA_DRAFT.
        val sid = savedInstanceState?.getString(STATE_DRAFT)
        val want = sid ?: intent.getStringExtra(EXTRA_DRAFT)
        want?.let { id -> DocDrafts.get(this, id)?.let { d -> draftId = id; restoreDraft = d } }
        if (restoreDraft == null && sid != null) {
            draftId = sid
            savedInstanceState.getString(STATE_SAVED)?.let { p -> File(p).takeIf { it.isFile }?.let { savedFile = it } }
        }
        DocDrafts.markLive(draftId, true)
        startOpen()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DRAFT, draftId)
        savedFile?.let { outState.putString(STATE_SAVED, it.path) }
    }

    /**
     * Ke latar dengan perubahan belum tersimpan → tulis draf pemulihan (Android bisa mematikan aplikasi kapan saja
     * setelah ini). Ditutup (finish) → draf dibuang: pengguna sudah memilih Simpan / Jangan Simpan.
     */
    override fun onStop() {
        super.onStop()
        if (isFinishing) { clearDraft(); return }
        if (!dirty || !::book.isInitialized || secureMode || lockedProt != null) return
        try { syncAll() } catch (_: Throwable) {}
        // Modul 08: draf ditulis di penulis serial (bukan thread UI — dokumen besar bisa ratusan ms; tidak menunggu
        // kunci simpan di thread UI). Revisi yang sama tidak ditulis dua kali.
        val rev = rv.current
        if (rev == draftRev) return
        val name = docName; val saved = savedFile?.path; val app = applicationContext
        Perf.writer.execute {
            val ok = Perf.traced("depup:draft") {
                DocDrafts.write(app, draftId, name, saved) { f -> synchronized(saveLock) { book.save(f) } }
            }
            if (ok) draftRev = rev
        }
    }
    @Volatile private var draftRev = -1L

    /** Buang draf lewat penulis serial yang SAMA — draf yang masih antre ditulis tidak bisa "hidup lagi" setelahnya. */
    private fun clearDraft() {
        draftRev = -1L
        val app = applicationContext; val id = draftId
        Perf.writer.execute { DocDrafts.clear(app, id) }
    }

    // ---------------- dokumen terkunci (Batasi Pengeditan Word): mengedit butuh password
    private var lockedProt: DocxProtect.Prot? = null
    private var editUnlocked = false
    /** Dokumen terkunci (dibuka dengan password): tanpa tangkapan layar, salin, cetak, simpan sebagai, bagikan. */
    var secureMode = false; private set
    private val guard = SecureGuard(this)

    fun secureBlocked() = toast("Dokumen terkunci: menyalin tidak diizinkan")

    /** Papan ketik fisik: pintasan yang sama dengan Word (Ctrl+K tautan, Ctrl+Alt+M komentar, Ctrl+Alt+F catatan kaki). */
    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (event.isCtrlPressed && ::st.isInitialized) {
            if (keyCode == KeyEvent.KEYCODE_K && !event.isAltPressed) { marks.insertLink(); return true }
            if (st.isKop && event.isAltPressed) return super.onKeyShortcut(keyCode, event)
            if (keyCode == KeyEvent.KEYCODE_M && event.isAltPressed) { marks.addComment(); return true }
            if (keyCode == KeyEvent.KEYCODE_F && event.isAltPressed) { marks.insertNote(); return true }
        }
        return super.onKeyShortcut(keyCode, event)
    }

    override fun onPause() { super.onPause(); if (guard.on) guard.onPause() }
    override fun onResume() { super.onResume(); if (guard.on) guard.onResume() }
    override fun onMultiWindowModeChanged(inMulti: Boolean, cfg: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(inMulti, cfg); if (guard.on) guard.onMultiWindow()
    }

    private fun startOpen() {
        Thread(null, {
            val opened = try { openDocument() } catch (_: Throwable) { null }
            Hero.awaitOpen(this)   // editor dibangun setelah animasi buka selesai
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                lockedProt?.let { guard.enable(); askEditPassword(it, false); return@runOnUiThread }
                if (editUnlocked) { secureMode = true; guard.enable() }
                if (opened == null) { toast("Dokumen tidak dapat dibuka."); finish(); return@runOnUiThread }
                if (openedFlat) toast("Format dokumen tidak dikenali penuh; hanya teks yang dimuat.")
                book = opened
                buildUi()
                intent.getIntExtra(EXTRA_COMMENT, -1).takeIf { it >= 0 }?.let { id ->
                    intent.removeExtra(EXTRA_COMMENT)      // sekali saja, tidak terulang saat layar dibuat ulang
                    handler.postDelayed({ if (!isFinishing && !isDestroyed) marks.openThread(id) }, if (Motion.on()) 420 else 60)
                }
                restoreDraft?.let { d ->
                    d.savedPath?.let { p -> File(p).takeIf { it.isFile }?.let { savedFile = it } }
                    markDirty()
                    toast("Perubahan yang belum disimpan telah dipulihkan.")
                }
            }
        }, "doc-open", 16L * 1024 * 1024).start()
    }

    /** Dokumen dikunci "hanya-baca + password": minta password; tanpa itu hanya bisa dilihat. */
    private fun askEditPassword(p: DocxProtect.Prot, wrong: Boolean) {
        val f = field("Password").apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val box = vbox(20)
        box.add(tv(if (wrong) "Password salah. Coba lagi." else "Dokumen ini dikunci untuk diedit. Masukkan password (sama dengan password PDF asalnya) untuk mengedit, atau buka untuk dilihat saja.", 13f, if (wrong) C.RED else C.MUTED))
        box.add(f, top = 8)
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Dokumen terkunci").setView(box).setCancelable(false)
            .setPositiveButton("Edit") { _, _ ->
                val pw = f.text.toString()
                Thread {
                    val ok = p.check(pw)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (ok) { editUnlocked = true; lockedProt = null; startOpen() } else askEditPassword(p, true)
                    }
                }.start()
            }
            .setNeutralButton("Lihat saja") { _, _ ->
                intent.getStringExtra(EXTRA_URI)?.let { u ->
                    startActivity(Integrity.internal(android.content.Intent(this, ViewerActivity::class.java)).setData(Uri.parse(u)).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
                finish()
            }
            .setNegativeButton("Batal") { _, _ -> finish() }
            .show()
    }

    private var openedFlat = false

    private fun buildUi() {

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.SURFACE2) }
        root.add(topBar().also { topBarV = it })
        root.add(tabsBar().also { tabsBarV = it })
        ribbonScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(C.SURFACE)
        }
        ribbon = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        ribbonScroll.addView(ribbon)
        root.add(ribbonScroll)
        root.add(View(this).apply { setBackgroundColor(C.LINE) }, h = dp(1))

        docArea = FrameLayout(this)
        scroll = EditorScroll(this).apply {
            isFillViewport = true
            setBackgroundColor(C.CANVAS)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        // tata letak per lembar seperti Word (kertas asli, lembar demi lembar); zoom > 100% → bisa digeser mendatar
        val hsv = ZoomHScroll(this).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val pad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(10), dp(8), dp(80))
        }
        // fokus awal jatuh ke wadah halaman, bukan paragraf pertama: kursor tak "menarik" layar saat dokumen digulir
        pageCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
        st = Stage(book, PagedBox(this).apply {
            // ratusan kolom teks: jangan dilacak Autofill / Content Capture sistem tiap kali digulir
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            spacing = book.spacing
        })
        home = st
        pageStack = PageStack(this, pageBox)
        pageCard.add(pageStack)
        pad.addView(pageCard, LinearLayout.LayoutParams(WRAP, WRAP))
        // zoom visual (cubit): halaman tidak pernah ditata ulang saat diperbesar/diperkecil
        zoomFrame = ZoomFrame(this).apply {
            vScroll = scroll; hScroll = hsv
            onZoom = { z -> if (::zoomTv.isInitialized) zoomTv.rollTo((z * 100).roundToInt(), "%"); pageStack.zoom = z }
            onPan = { l, r -> val x = (pageCard.left + pageStack.left).toFloat(); pageStack.window(l - x, r - x) }
            addView(pad, FrameLayout.LayoutParams(WRAP, WRAP))
        }
        (scroll as EditorScroll).zoomFrame = zoomFrame
        hsv.zoomFrame = zoomFrame
        hsv.addView(zoomFrame)
        scroll.addView(hsv)
        // Ketuk area kosong di bawah halaman -> kursor ke akhir dokumen
        pad.setOnClickListener { if (kop.on) kop.finish() else focusEnd() }
        docArea.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
        // Diagnostic controls install global frame/looper listeners and must never ship to production.
        if (BuildConfig.DEBUG) installPerfHud(docArea)
        root.add(docArea, h = 0, weight = 1f)
        root.add(statusBar().also { statusBarV = it })
        val screen = Glass.scaffold(root)
        glass = screen as? GlassScaffold
        setContentView(screen)
        // ES-02: isi dokumen dibangun DI BALIK layar memuat (kerangka halaman tetap tampil), bukan di depan mata
        // pengguna — penurunan FPS selama paragraf ditambahkan & diukur tidak terlihat. Layar memuat dibuka begitu
        // seluruh blok siap, atau paling lambat [COVER_MAX_MS] (dokumen sangat besar: sisanya menyusul bertahap).
        cover = loadingShell("Menyiapkan halaman…", SHELL_DOC).apply { isClickable = true; isFocusable = true }
        addContentView(cover, android.view.ViewGroup.LayoutParams(MATCH, MATCH))
        window.decorView.postDelayed({ uncover() }, COVER_MAX_MS)
        pageCard.post { pageCard.requestFocus() }

        onBackPressedDispatcher.addCallback(this, PreviewBack(this) { askClose() })

        kop.attach(); toc.attach()
        applyPageLook()
        marks.attach()
        renderAll()
        showTab(0)
        applyDensity()
        window.decorView.viewTreeObserver.addOnGlobalLayoutListener(imeWatch)
        updateUndoButtons()
        pageBox.post { focusFirst() }
    }

    /**
     * Pengukur performa SEMENTARA (diagnosis lag di HP pengguna): FPS, frame terlama, waktu ukur/tata letak/gambar
     * per detik, jumlah paragraf yang minta diukur ulang — plus sakelar untuk mematikan kaca / lembar / ejaan satu
     * per satu, supaya penyebabnya ketahuan pasti.
     */
    private fun installPerfHud(host: FrameLayout) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(0xE6111111.toInt(), 12)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(6).toFloat()
        }
        val txt = TextView(this).apply { setTextColor(Color.WHITE); textSize = 10.5f; typeface = Typeface.MONOSPACE }
        box.addView(txt)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun chip(label: () -> String, act: () -> Unit) = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            background = shape(0xFF3A3A3A.toInt(), 100); setPadding(dp(10), dp(6), dp(10), dp(6))
            text = label(); setOnClickListener { act(); text = label(); EdPerf.reset() }
        }
        val lp = { LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) } }
        row.addView(chip({ "Uji otomatis" }) { autoBench(txt) })
        row.addView(chip({ "Kaca: " + if (glass?.forceDirect == true) "MATI" else "nyala" }) { glass?.let { it.forceDirect = !it.forceDirect } }, lp())
        row.addView(chip({ "Cull: " + if (Cull.on) "nyala" else "MATI" }) { Cull.on = !Cull.on; Cull.invalidateAll() }, lp())
        row.addView(chip({ "Lembar: " + if (pageBox.paged) "nyala" else "MATI" }) { pageBox.paged = !pageBox.paged }, lp())
        row.addView(chip({ "Perbaikan: " + if (ParaEdit.trackGuard) "nyala" else "MATI" }) { setGuard(!ParaEdit.trackGuard) }, lp())
        row.addView(chip({ "×" }) { box.visibility = View.GONE }, lp())
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
        host.addView(box, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, dp(8), dp(64)) })

        // fase tiap frame dari sistem (termasuk kerja RenderThread/GPU yang tak terlihat di thread UI)
        window.addOnFrameMetricsAvailableListener({ _, fm, _ ->
            fun g(id: Int) = fm.getMetric(id)
            EdPerf.addFrame(
                g(android.view.FrameMetrics.UNKNOWN_DELAY_DURATION), g(android.view.FrameMetrics.INPUT_HANDLING_DURATION),
                g(android.view.FrameMetrics.ANIMATION_DURATION), g(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION),
                g(android.view.FrameMetrics.DRAW_DURATION), g(android.view.FrameMetrics.SYNC_DURATION),
                g(android.view.FrameMetrics.COMMAND_ISSUE_DURATION), g(android.view.FrameMetrics.SWAP_BUFFERS_DURATION),
                g(android.view.FrameMetrics.TOTAL_DURATION))
        }, android.os.Handler(android.os.Looper.getMainLooper()))
        // pesan thread UI yang paling lama (di luar penggambaran frame): pemeriksa ejaan, aksesibilitas, dsb.
        var msgStart = 0L; var msgName = ""
        android.os.Looper.getMainLooper().setMessageLogging { line ->
            if (line.startsWith(">>>")) {
                msgStart = System.nanoTime(); msgName = line
                if (line.contains("FrameDisplayEventReceiver")) EdPerf.frameMsgStart = msgStart
            }
            else if (line.startsWith("<<<") && msgStart != 0L) {
                val endNs = System.nanoTime()
                if (msgName.contains("FrameDisplayEventReceiver")) EdPerf.frameDone(endNs)
                val d = (endNs - msgStart) / 1_000_000
                val nm = EdPerf.msgKey(msgName)
                EdPerf.addMsg(nm, d)
                if (!msgName.contains("Choreographer") && d > EdPerf.slowMsgMs) { EdPerf.slowMsgMs = d; EdPerf.slowMsg = nm }
                msgStart = 0L
            }
        }
        // cap waktu fase frame di thread UI: sesudah ukur/tata (preDraw) & awal penggambaran (onDraw)
        window.decorView.viewTreeObserver.addOnPreDrawListener {
            if (EdPerf.stampPre < EdPerf.frameMsgStart) EdPerf.stampPre = System.nanoTime(); true
        }
        window.decorView.viewTreeObserver.addOnDrawListener { EdPerf.stampDraw = System.nanoTime() }
        var frames = 0; var worst = 0L; var lastNs = 0L
        val cb = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (lastNs != 0L) { worst = max(worst, now - lastNs); frames++ }
                lastNs = now
                if (!isFinishing) android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
        android.view.Choreographer.getInstance().postFrameCallback(cb)
        val tick = object : Runnable {
            override fun run() {
                if (isFinishing) return
                // selama uji otomatis penghitung TIDAK boleh di-reset (dulu terjadi → hasil hanya ±1 detik terakhir)
                if (!benching) {
                    txt.text = "FPS ${frames}  terlama ${worst / 1_000_000}ms  paragraf ${rows.size}\n" + EdPerf.summary()
                    EdPerf.reset()
                }
                frames = 0; worst = 0
                host.postDelayed(this, 1000)
            }
        }
        host.postDelayed(tick, 1000)
    }

    private var benching = false

    /** Gulir otomatis 2,5 dtk di tiap kombinasi kaca/lembar, ukur FPS & fase frame, lalu tampilkan hasilnya. */
    /** A/B perbaikan pelacakan editor: susun ulang semua paragraf agar aturan baru berlaku sejak awal. */
    private fun setGuard(on: Boolean) {
        if (ParaEdit.trackGuard == on) return
        syncAll()
        val f = cur()?.para
        ParaEdit.trackGuard = on
        renderAll(f)
        ensureRendered()
    }

    private fun gcStat(k: String) = try { android.os.Debug.getRuntimeStat(k)?.toLongOrNull() ?: 0L } catch (_: Exception) { 0L }

    /** Isi daftar pendengar ViewTreeObserver (refleksi; bisa diblokir Android) — siapa yang jalan tiap frame. */
    private fun listenerCensus(): String {
        val vto = window.decorView.viewTreeObserver
        val sb = StringBuilder()
        for ((label, field) in listOf("preDraw" to "mOnPreDrawListeners", "gulir" to "mOnScrollChangedListeners",
                "onDraw" to "mOnDrawListeners", "tataGlobal" to "mOnGlobalLayoutListeners")) {
            try {
                val f = android.view.ViewTreeObserver::class.java.getDeclaredField(field).apply { isAccessible = true }
                val arr = f.get(vto)
                if (arr == null) { sb.append("$label: 0\n"); continue }
                val items: List<Any?> = when (arr) {
                    is Collection<*> -> arr.toList()
                    else -> {
                        val size = arr.javaClass.getDeclaredMethod("size").apply { isAccessible = true }.invoke(arr) as Int
                        val get = arr.javaClass.getDeclaredMethod("get", Int::class.javaPrimitiveType).apply { isAccessible = true }
                        (0 until size).map { get.invoke(arr, it) }
                    }
                }
                val hist = items.groupingBy { it?.javaClass?.name?.substringAfterLast('.') ?: "null" }.eachCount()
                sb.append("$label: ${items.size} → ").append(hist.entries.sortedByDescending { it.value }.take(5).joinToString(", ") { "${it.key}×${it.value}" }).append('\n')
            } catch (e: Throwable) { sb.append("$label: tak terbaca (${e.javaClass.simpleName})\n") }
        }
        return sb.toString()
    }

    /** Info HP & pohon view — konteks teknis untuk hasil uji. */
    private fun benchHeader(): String {
        var views = 0; var edits = 0; var depth = 0
        fun walk(v: View, d: Int) {
            views++; if (v is android.widget.EditText) edits++; if (d > depth) depth = d
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), d + 1)
        }
        walk(window.decorView, 0)
        val hz = try { (if (android.os.Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay)?.refreshRate ?: 0f } catch (_: Exception) { 0f }
        val b = android.os.Build.VERSION.SDK_INT
        val hw = window.decorView.isHardwareAccelerated
        return "HP ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API $b) · %.0f Hz · HW $hw\n".format(hz) +
            "dokumen: ${doc.body.size} blok · ${rows.size} paragraf · view $views · EditText $edits (terpasang ${rows.values.count { it.editor.isAttachedToWindow }}) · kedalaman $depth\n" +
            "tinggi isi ${pageBox.height}px · layar ${scroll.height}px · densitas ${resources.displayMetrics.density}\n"
    }

    /**
     * Uji otomatis: tiap kombinasi (perbaikan × lembar) digulir 3 dtk dengan KECEPATAN TETAP (px per detik, jadi frame
     * lambat menggulir lebih jauh — mirip jari), sesudah dokumen selesai dibangun & tenang. Hasil bisa disalin.
     */
    private fun autoBench(out: TextView) {
        if (benching) return
        benching = true
        out.text = "Menyiapkan dokumen…"
        syncAll(); ensureRendered()
        val oldPaged = pageBox.paged; val oldGuard = ParaEdit.trackGuard; val oldCull = Cull.on
        val g = glass; val oldDirect = g?.forceDirect ?: false
        setGuard(true)
        // (kaca mati?, cull, lembar) — perbaikan pelacakan editor sudah terbukti, selalu nyala
        val combos = listOf(Triple(false, false, true), Triple(false, true, true), Triple(true, true, true),
            Triple(true, false, true), Triple(false, true, false))
        val res = StringBuilder(benchHeader()).append(listenerCensus()).append('\n')
        // penanda fase TAMBAHAN, didaftarkan PALING AKHIR: preDraw terakhir & sesudah pendengar gulir
        val vto = window.decorView.viewTreeObserver
        val preLast = android.view.ViewTreeObserver.OnPreDrawListener { EdPerf.stampPreLast = System.nanoTime(); true }
        val scrLast = android.view.ViewTreeObserver.OnScrollChangedListener { EdPerf.stampScroll = System.nanoTime() }
        vto.addOnPreDrawListener(preLast); vto.addOnScrollChangedListener(scrLast)
        val sampler = arrayOfNulls<StackSampler>(1)
        var ci = 0
        val speed = dp(700)   // px per detik
        fun finish() {
            try { if (vto.isAlive) { vto.removeOnPreDrawListener(preLast); vto.removeOnScrollChangedListener(scrLast) } } catch (_: Exception) {}
            setGuard(oldGuard); pageBox.paged = oldPaged; g?.forceDirect = oldDirect
            Cull.on = oldCull; Cull.invalidateAll(); benching = false
            EdPerf.reset()
            val text = res.toString().trimEnd()
            out.text = text
            AlertDialog.Builder(this).setTitle("Hasil uji").setMessage(text)
                .setPositiveButton("OK", null)
                .setNeutralButton("Salin teks") { _, _ ->
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Hasil uji Depup", text))
                    toast("Hasil uji disalin — tempel di chat")
                }.show()
        }
        fun next() {
            if (ci >= combos.size) { finish(); return }
            val (glassOff, cull, paged) = combos[ci++]
            out.text = "Menguji ${ci}/${combos.size}… jangan sentuh layar"
            g?.forceDirect = glassOff
            Cull.on = cull; Cull.invalidateAll()
            pageBox.paged = paged
            scroll.scrollTo(0, 0)
            // beri waktu tata letak & pembangunan selesai sebelum mengukur
            scroll.postDelayed({
                EdPerf.reset()
                sampler[0] = StackSampler().also { it.start() }
                val gc0 = gcStat("art.gc.gc-count"); val gt0 = gcStat("art.gc.gc-time")
                var callbacks = 0; var dir = 1; var moved = 0
                val t0 = System.nanoTime(); var last = t0
                var carry = 0f
                val step = object : android.view.Choreographer.FrameCallback {
                    override fun doFrame(now: Long) {
                        callbacks++
                        val t = System.nanoTime()
                        carry += speed * ((t - last) / 1e9f); last = t
                        val px = carry.toInt(); carry -= px
                        if (!scroll.canScrollVertically(dir)) dir = -dir
                        val y0 = scroll.scrollY
                        scroll.scrollBy(0, dir * px)
                        moved += kotlin.math.abs(scroll.scrollY - y0)
                        EdPerf.stampAnim = System.nanoTime()
                        if (t - t0 < 3_000_000_000L) android.view.Choreographer.getInstance().postFrameCallback(this)
                        else {
                            sampler[0]?.stop()
                            // tunggu sebentar agar FrameMetrics frame terakhir ikut tercatat
                            scroll.postDelayed({
                                res.append("kaca ${if (glassOff) "MATI" else "nyala"} · cull ${if (cull) "NYALA" else "mati"} · lembar ${if (paged) "nyala" else "MATI"}\n")
                                    .append(EdPerf.report(t - t0, callbacks, moved, gcStat("art.gc.gc-count") - gc0, gcStat("art.gc.gc-time") - gt0))
                                    .append(sampler[0]?.report() ?: "")
                                    .append('\n')
                                next()
                            }, 300)
                        }
                    }
                }
                android.view.Choreographer.getInstance().postFrameCallback(step)
            }, 1500)
        }
        scroll.post { next() }
    }

    private fun isLandscape() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    /** Keyboard muncul/hilang → atur ulang kepadatan bilah (lanskap + keyboard = hanya bilah atas & pita). */
    private val imeWatch = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        val r = android.graphics.Rect()
        window.decorView.getWindowVisibleDisplayFrame(r)
        val h = window.decorView.rootView.height
        val shown = h > 0 && h - r.bottom > h * 0.15f
        if (shown != imeShown) { imeShown = shown; applyDensity() }
    }

    /**
     * Kepadatan bilah mengikuti orientasi. Saat HP dimiringkan, bilah atas + tab + pita + status dulu ±205 dp — lebih
     * dari separuh layar lanskap, dan dengan keyboard terbuka dokumen nyaris tak terlihat. Lanskap kini: bilah atas
     * ringkas, pita ikon tanpa label, bilah status tipis; selagi keyboard terbuka, baris tab & status disembunyikan.
     */
    private fun applyDensity() {
        if (!::topBarV.isInitialized) return
        val land = isLandscape()
        val v = if (land) dp(3) else dp(6)
        topBarV.setPadding(dp(12), v, dp(12), v)
        statusRow.visibility = if (land) View.GONE else View.VISIBLE
        // lanskap + keyboard: hanya bilah atas & pita yang tersisa; tanpa keyboard status (zoom) tetap ada, lebih tipis
        statusBarV.visibility = if (land && imeShown) View.GONE else View.VISIBLE
        statusBarV.setPadding(dp(16), if (land) dp(2) else dp(6), dp(12), if (land) dp(2) else dp(6))
        tabsBarV.visibility = if (land && imeShown) View.GONE else View.VISIBLE
        tabsBarV.setPadding(dp(12), 0, dp(12), if (land) dp(4) else dp(8))
        for (t in tabViews) t.setPadding(dp(14), if (land) dp(5) else dp(7), dp(14), if (land) dp(5) else dp(7))
        ribbon.setPadding(dp(12), 0, dp(12), if (land) dp(4) else dp(8))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyDensity()
    }

    override fun onDestroy() {
        Perf.removeTrim(trimImages)
        DocDrafts.markLive(draftId, false)
        if (isFinishing) clearDraft()
        guard.disable()
        dropPrint()
        Cull.releaseAll()
        handler.removeCallbacksAndMessages(null)
        if (::topBarV.isInitialized) try { window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(imeWatch) } catch (_: Exception) {}
        android.os.Looper.getMainLooper().setMessageLogging(null)
        super.onDestroy()
    }

    private fun openDocument(): DocxDocument? {
        restoreDraft?.let { d ->
            docName = d.name
            val f = try { File(cacheDir, "edit_${System.currentTimeMillis()}.docx").also { d.file.copyTo(it, overwrite = true) } } catch (_: Exception) { null }
            f?.let { DocxDocument.open(it) }?.let { return it }
            restoreDraft = null   // draf rusak: buka seperti biasa
        }
        // dibuat ulang setelah proses dimatikan, tanpa perubahan baru sejak disimpan: buka berkas tersimpan itu
        // (bukan template awal / berkas asal versi lama)
        savedFile?.takeIf { it.isFile }?.let { sf ->
            val f = try { File(cacheDir, "edit_${System.currentTimeMillis()}.docx").also { sf.copyTo(it, overwrite = true) } } catch (_: Exception) { null }
            f?.let { DocxDocument.open(it) }?.let { docName = Files.baseName(sf.name); return it }
        }
        val rawUri = intent.getStringExtra(EXTRA_URI)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (rawUri != null) {
            docName = Files.baseName(Files.nameOf(this, rawUri)).removePrefix("open_").ifBlank { "Dokumen" }
            val f = copyToCache(rawUri) ?: return null
            if (!editUnlocked) DocxProtect.of(f)?.takeIf { it.hasPassword && !it.tracksOnly }?.let { lockedProt = it; f.delete(); return null }
            DocxDocument.open(f)?.let { return it }
            // Bukan .docx standar: muat teksnya ke dokumen baru agar tetap bisa diedit.
            val flat = try { OfficeReader.readDocx(this, Uri.fromFile(f)) } catch (_: Exception) { emptyList() }
            openedFlat = true
            return buildDoc { w ->
                if (flat.isEmpty()) w.paragraph("")
                flat.forEach { p -> w.paragraph(p.text, p.bold, p.italic, p.align) }
            }
        }
        return when (intent.getStringExtra(EXTRA_TEMPLATE)) {
            TEMPLATE_SURAT -> { docName = "Surat Lamaran Kerja"; buildDoc(::templateSurat) }
            TEMPLATE_CV -> { docName = "Curriculum Vitae"; buildDoc(CvTemplate::fill) }
            else -> DocTemplates.byId(intent.getStringExtra(EXTRA_TEMPLATE))?.let { t -> docName = t.title; buildDoc(t.fill) } ?: run { docName = "Dokumen Baru"; buildDoc { it.paragraph("") } }
        }
    }

    private fun copyToCache(uri: Uri): File? = try {
        val f = File(cacheDir, "edit_${System.currentTimeMillis()}.docx")
        val ok = contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) }; true } ?: false
        if (ok && f.length() > 0) f else null
    } catch (_: Exception) { null }

    private fun buildDoc(fill: (DocxWriter) -> Unit): DocxDocument? {
        val f = File(cacheDir, "new_${System.currentTimeMillis()}.docx")
        val w = DocxWriter(f, DocSettings.pageSize(this), DocSettings.marginMode(this), DocSettings.lineSpacing(this), DocSettings.fontFamily(this))
        try { w.beginPage(); fill(w); w.finish() } catch (t: Throwable) { w.abort(f); return null }
        return DocxDocument.open(f)
    }

    private fun templateSurat(w: DocxWriter) {
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        w.paragraph("(Kota), ${SimpleDateFormat("d MMMM yyyy", Locale("id", "ID")).format(Date())}", align = 2)
        w.paragraph("Perihal: Lamaran Pekerjaan\nNomor: 001/LAMARAN/$year")
        w.paragraph("Kepada Yth.\nHRD Manager\nPT Nama Perusahaan\ndi Tempat")
        w.paragraph("Dengan hormat,")
        w.paragraph("Berdasarkan informasi lowongan pekerjaan yang saya peroleh, saya bermaksud mengajukan lamaran kerja untuk posisi yang tersedia di perusahaan Bapak/Ibu. Berikut data diri saya:", align = 3)
        w.paragraph("Nama\t: (Nama Lengkap)\nTempat/Tgl Lahir\t: (Kota, Tanggal)\nPendidikan\t: (Jenjang / Jurusan)\nAlamat\t: (Alamat Lengkap)\nNo. HP\t: (Nomor Aktif)\nEmail\t: (Alamat Email)")
        w.paragraph("Sebagai bahan pertimbangan, saya lampirkan Curriculum Vitae, fotokopi ijazah, transkrip nilai, dan dokumen pendukung lainnya. Besar harapan saya untuk dapat diberikan kesempatan wawancara.", align = 3)
        w.paragraph("Demikian surat lamaran ini saya buat dengan sebenar-benarnya. Atas perhatian Bapak/Ibu, saya ucapkan terima kasih.", align = 3)
        w.paragraph("Hormat saya,\n\n\n\n(Nama Lengkap)", align = 2)
    }

    // =========================================================================================
    // Bilah atas, tab, pita, status
    // =========================================================================================

    /**
     * Bilah atas bergaya kaca (sama dengan tombol bulat di beranda): tombol kembali bulat, judul + status bertitik
     * warna, kapsul urungkan/ulangi berikon garis, dan Simpan sebagai kapsul tinta setinggi tombol lain.
     * Dulu: panah teks "↶ ↷", judul besar huruf kapital, tombol hitam besar — terlihat seperti templat bawaan.
     */
    private fun topBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.SURFACE)   // jadi kaca netral (dibuang bilah kaca)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        bar.add(navCircle(R.drawable.ic_back, "Kembali") { askClose() }, w = dp(40), h = dp(40))
        val col = vbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(2))
            tappable { renameDoc() }   // pembaca layar membacakan nama & status; ketuk ganda = ganti nama
            minimumHeight = dp(44)
        }
        titleTv = tv(docName, 16f, C.TEXT, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        col.add(titleTv)
        val st = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusDot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(C.LINE_STRONG) } }
        st.addView(statusDot, LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(6) })
        // berkas yang dibuka belum berubah = "Siap diedit"; dokumen baru dari templat = "Belum disimpan"
        subTv = tv(if (intent.getStringExtra(EXTRA_URI) != null) "Siap diedit" else "Belum disimpan", 12f, C.MUTED)
            .apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        st.addView(subTv, LinearLayout.LayoutParams(WRAP, WRAP))
        statusRow = st
        col.add(st, top = 1)
        bar.add(col, w = 0, weight = 1f, side = 4)
        val ur = navCapsule()
        undoBtn = capsuleBtn(R.drawable.ic_undo, "Urungkan") { doUndo() }
        redoBtn = capsuleBtn(R.drawable.ic_redo, "Ulangi") { doRedo() }
        ur.add(undoBtn, w = dp(38), h = dp(40)); ur.add(redoBtn, w = dp(38), h = dp(40))
        bar.addView(ur, LinearLayout.LayoutParams(WRAP, dp(42)))
        bar.addView(navPrimary("Simpan") { save(false) }, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginStart = dp(8) })
        return bar
    }

    /** Status dokumen: teks + titik warna (abu = belum pernah disimpan, kuning = ada perubahan, hijau = tersimpan). */
    private var statusColor = 0

    private fun setStatus(text: String, color: Int) {
        if (!::subTv.isInitialized) return
        subTv.morphText(text)                     // teks status bergulir (Ada perubahan → Tersimpan)
        val g = statusDot.background as? GradientDrawable ?: return
        if (statusColor == color) return
        val from = statusColor
        statusColor = color
        if (from == 0 || !Motion.on()) { g.setColor(color); return }
        // titik status mengalir ke warna baru dan berdenyut sekali
        ValueAnimator.ofArgb(from, color).apply {
            duration = Motion.MED; interpolator = Motion.STANDARD
            addUpdateListener { g.setColor(it.animatedValue as Int) }
            start()
        }
        statusDot.boing(0.4f)
    }

    private val tabNames = listOf("Beranda", "Sisipkan", "Tata Letak", "Tinjau", "Tabel", "Kop & Kaki")
    /** Teks sekunder di atas bilah warna utama (kontras tetap >= 4.5:1 di kedua tema). */
    private val onBarMuted: Int get() = C.MUTED
    private val tabViews = ArrayList<TextView>()

    private fun tabsBar(): View {
        // tab pita = kontrol segmen: jalur kapsul putih bergaris tipis, pil tinta meluncur cair ke tab terpilih.
        // (Dulu baris putih polos selebar isinya saja — terpotong di tengah layar.)
        tabRow = PillRow(this).apply {
            background = shape(C.SURFACE, 100, C.LINE, 1)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            textOff = onBarMuted
        }
        tabRow.pillEdge = dp(3).toFloat()
        tabNames.forEachIndexed { i, n ->
            val t = tv(n, 14f, onBarMuted, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(7), dp(14), dp(7))
                background = rippleBg(100)
                setOnClickListener { if (i != tab) haptic(this); showTab(i) }
            }
            t.squish(0.95f) { tabRow.invalidate() }
            tabViews.add(t)
            tabRow.add(t, w = WRAP, weight = 1f)
        }
        tabViews[4].visibility = View.GONE; tabViews[TAB_KOP].visibility = View.GONE
        // kontrol segmen selebar layar seperti iOS (segmen dibagi rata); bila tab tidak muat, bisa digeser
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(12), 0, dp(12), dp(8))
            addView(tabRow)
        }
    }

    private var tabShown = false

    private fun showTab(i: Int) {
        val prev = tab
        tab = i
        tabViews.forEachIndexed { k, t -> t.isSelected = k == i }
        // tab terpilih = pil tinta yang meluncur dari tab sebelumnya (warna teks diatur baris pil)
        val animate = tabShown && prev != i
        tabRow.mark(tabViews[i], animate)
        tabShown = true
        val build = {
            ribbon.removeAllViews()
            toolStates.clear()
            toolGroup = null
            // Beranda: ikon format dalam kapsul berkelompok (seperti Pages); tab lain: tombol kapsul ikon + label
            chipMode = i != 0
            when (i) {
                0 -> buildHome()
                1 -> if (st.isKop) buildInsertInKop() else buildInsert()
                2 -> buildLayout()
                3 -> buildReview()
                4 -> buildTableTab()
                TAB_KOP -> buildKop()
            }
        }
        ribbonScroll.scrollTo(0, 0)
        // isi pita berganti tanpa kedip: alat lama memudar di atas, alat baru bergeser masuk bersama (satu blok)
        // dari arah tab yang dipilih, seirama dengan pil penanda
        if (animate) ribbon.swapContent(if (i > prev) Motion.SHIFT_DP else -Motion.SHIFT_DP, 0) { build() } else build()
        refreshTools()
    }

    private fun statusBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.SURFACE)
            setPadding(dp(14), dp(4), dp(8), dp(4))
        }
        statusTv = tv("", 12f, C.MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        bar.add(statusTv, w = 0, weight = 1f)
        // zoom = kapsul kecil berikon, senada dengan bilah atas
        val z = navCapsule()
        // zoom cukup dicubit di halaman; kapsul ini hanya penunjuk — ketuk untuk kembali ke 100%
        zoomTv = tv("100%", 12f, C.TEXT, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Zoom. Cubit halaman untuk memperbesar; ketuk untuk kembali ke 100%"
            setOnClickListener { setZoom(1f) }
        }
        z.add(zoomTv, w = dp(54), h = dp(34))
        // perubahan terlacak: jumlahnya, atau tampilan yang sedang dipakai; diketuk membuka tinjauannya
        trackTv = tv("", 12f, C.ON_PRIMARY_C, true).apply { gravity = Gravity.CENTER_VERTICAL; includeFontPadding = false; compoundDrawablePadding = dp(5); setPadding(dp(10), 0, dp(12), 0); background = rippleBg(100, C.PRIMARY_C); visibility = View.GONE; springPress(0.94f)
            setOnClickListener { haptic(this); if (revs.view == RevView.ALL && revs.any) revs.review() else revs.options() } }
        bar.addView(trackTv, LinearLayout.LayoutParams(WRAP, dp(32)).apply { marginEnd = dp(8) })
        bar.addView(z, LinearLayout.LayoutParams(WRAP, dp(36)))
        return bar
    }

    private fun updateStatus() {
        if (!::statusTv.isInitialized) return
        if (st.isKop) { statusTv.text = kop.status(); return }
        var words = 0
        for (ed in allEditors()) {
            val c = wordCache[ed]
            words += if (c != null && c[0] == ed.version) c[1]
            else countWords(ed.liveText()).also { wordCache[ed] = intArrayOf(ed.version, it) }
        }
        if (wordCache.size > rows.size * 2 + 64) wordCache.keys.retainAll(allEditors().toSet())
        val pg = doc.page
        val paper = pg?.let { p -> PAPERS.firstOrNull { (it.w == p.w && it.h == p.h) || (it.w == p.h && it.h == p.w) }?.label ?: "Kustom" } ?: "A4"
        statusTv.text = "$paper · ${if (pg?.landscape == true) "Lanskap" else "Potret"} · $words kata"
    }

    private var trackTv: TextView? = null
    private var trackWas = ""
    internal fun trackPill() {
        val v = trackTv ?: return; val p = revs.pill(); val w = p?.second.orEmpty(); if (w == trackWas) return; trackWas = w
        if (p != null) { v.text = p.second; v.contentDescription = p.second + ". Ketuk untuk meninjau"; androidx.core.content.ContextCompat.getDrawable(this, p.first)?.mutate()?.let { d -> d.setTint(C.ON_PRIMARY_C); d.setBounds(0, 0, dp(15), dp(15)); v.setCompoundDrawables(d, null, null, null) } }
        v.showIf(p != null)
    }

    private val wordCache = HashMap<ParaEdit, IntArray>()
    private val wordRe = Regex("[\\p{L}\\p{N}]+(?:[-'’.][\\p{L}\\p{N}]+)*")
    private fun countWords(s: String) = if (s.isEmpty()) 0 else wordRe.findAll(s).count()

    // =========================================================================================
    // Alat pita
    // =========================================================================================

    /** Kapsul kelompok alat yang sedang diisi (tab Beranda); [sep] menutupnya. */
    private var toolGroup: LinearLayout? = null
    /** true = alat tampil sebagai kapsul ikon + label (tab selain Beranda). */
    private var chipMode = false

    private fun ribbonGroup(): LinearLayout = toolGroup ?: LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = shape(C.SURFACE, 100, C.LINE, 1)
        setPadding(dp(3), 0, dp(3), 0)
        ribbon.addView(this, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(8) })
        toolGroup = this
    }

    /**
     * Alat pita. Beranda: tombol ikon di dalam kapsul berkelompok (B I U …, rata, daftar) — rapi seperti Pages/Word
     * modern. Tab lain: kapsul ikon + label mendatar (perintahnya kurang jelas tanpa nama). Nama alat selalu ada di
     * pembaca layar & tooltip (tekan lama). Dulu: kotak ikon dengan label kecil di bawahnya — terlihat seperti templat.
     */
    private fun toolBox(label: String, glyph: View, glyphW: Int = 26, onClick: () -> Unit, isActive: (() -> Boolean)? = null): View {
        var tapped = false
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = label
            tooltipText = label
            setOnClickListener { tapped = true; onClick(); refreshTools() }
        }
        b.springPress(if (chipMode) 0.94f else 0.86f)
        glyph.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        b.add(glyph, w = dp(glyphW), h = dp(24))
        val chip = chipMode
        fun bg(on: Boolean) = if (chip) RippleDrawable(ColorStateList.valueOf(C.RIPPLE), shape(if (on) C.SURFACE3 else C.SURFACE, 100, C.LINE, 1), null)
            else if (on) RippleDrawable(ColorStateList.valueOf(C.RIPPLE), shape(C.SURFACE3, 100), null) else rippleBg(100)
        b.background = bg(false)
        if (chip) {
            b.setPadding(dp(10), 0, dp(14), 0)
            b.addView(tv(label, 13f, C.TEXT, true).apply { maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(6) })
            ribbon.addView(b, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(6) })
        } else {
            b.setPadding(dp(6), 0, dp(6), 0)
            b.minimumWidth = dp(38)
            ribbonGroup().addView(b, LinearLayout.LayoutParams(WRAP, dp(34)))
        }
        var last: Boolean? = null
        if (isActive != null) toolStates.add {
            val on = isActive()
            if (on == last) return@add
            val first = last == null
            last = on
            b.background = bg(on)
            b.isSelected = on
            // dinyalakan lewat ketukan (bukan karena kursor pindah): ikon memantul
            if (!first && on && tapped) glyph.boing(0.7f)
            tapped = false
            b.contentDescription = label + if (on) ", aktif" else ""
        }
        return b
    }

    private fun glyphText(text: CharSequence, sp: Float = 17f, style: Int = Typeface.BOLD, color: Int = C.TEXT, serif: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text; textSize = sp; setTextColor(color); gravity = Gravity.CENTER
            typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, style)
            includeFontPadding = false
        }

    /** Pilihan bergaya kapsul (Gaya, Font, Ukuran): nilai saat ini + panah kecil. Namanya ada di pembaca layar. */
    private fun drop(label: String, value: () -> String, widthDp: Int, onClick: () -> Unit) {
        toolGroup = null
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            isClickable = true
            isFocusable = true
            contentDescription = label
            tooltipText = label
            background = RippleDrawable(ColorStateList.valueOf(C.RIPPLE), shape(C.SURFACE, 100, C.LINE, 1), null)
            setOnClickListener { onClick() }
            springPress(0.95f)
        }
        val v = tv("", 13f, C.TEXT, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        b.add(v, w = 0, weight = 1f)
        b.add(icon(R.drawable.ic_down, C.MUTED, 14), w = dp(14), h = dp(14), side = 2)
        var last: String? = null
        toolStates.add {
            val now = value()
            if (now != last) { if (last == null) v.text = now else v.morphText(now); last = now; b.contentDescription = "$label: $now. Ketuk untuk mengganti" }
        }
        ribbon.addView(b, LinearLayout.LayoutParams(dp(widthDp + 22), dp(40)).apply { marginEnd = dp(6) })
    }

    /** Pemisah kelompok: kapsul berikutnya dimulai baru (jarak antar-kapsul sudah memisahkan). */
    private fun sep() {
        toolGroup = null
        if (chipMode) ribbon.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
    }

    private var fmtMemo: CharFmt? = null
    private var refreshQueued = false
    private val refreshTick = Runnable { refreshQueued = false; refreshToolsNow() }

    /** Segarkan status pita. Saat mengetik dipanggil berkali-kali per huruf → digabung jadi satu per ~80 ms. */
    private fun refreshTools() {
        if (refreshQueued) return
        refreshQueued = true
        handler.postDelayed(refreshTick, 80)
    }

    private fun refreshToolsNow() {
        handler.removeCallbacks(refreshTick); refreshQueued = false
        fmtMemo = null
        toolStatesRunning = true
        try { toolStates.forEach { it() } } finally { fmtMemo = null; toolStatesRunning = false }
    }

    private fun buildHome() {
        drop("Gaya", { doc.styles.name(cur()?.para?.pf?.style).let(::styleLabel) }, 96) { pickStyle() }
        drop("Font", { curFmt().font ?: "Calibri" }, 104) { pickFont() }
        drop("Ukuran", { fmtSize(curFmt().sz ?: 22) }, 48) { pickSize() }
        toolBox("Perbesar", glyphText("A⁺", 16f), onClick = { growFont(+1) })
        toolBox("Perkecil", glyphText("A⁻", 14f), onClick = { growFont(-1) })
        sep()
        toolBox("Tebal", glyphText("B"), onClick = { toggle { f, on -> f.copy(b = on) } }, isActive = { curFmt().b == true })
        toolBox("Miring", glyphText("I", 18f, Typeface.BOLD_ITALIC, serif = true), onClick = { toggle { f, on -> f.copy(i = on) } }, isActive = { curFmt().i == true })
        toolBox("Garis Bawah", glyphText(SpannableString("U").apply { setSpan(UnderlineSpan(), 0, 1, 0) }), onClick = { toggle { f, on -> f.copy(u = on) } }, isActive = { curFmt().u == true })
        toolBox("Coret", glyphText(SpannableString("ab").apply { setSpan(StrikethroughSpan(), 0, 2, 0) }, 15f), onClick = { toggle { f, on -> f.copy(s = on) } }, isActive = { curFmt().s == true })
        toolBox("Pangkat", glyphText("x²", 15f), onClick = { toggleVa(1) }, isActive = { curFmt().va == 1 })
        toolBox("Indeks", glyphText("x₂", 15f), onClick = { toggleVa(2) }, isActive = { curFmt().va == 2 })
        sep()
        val colorBar = View(this)
        val colorG = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        colorG.add(glyphText("A", 16f), w = dp(26), h = dp(18)); colorG.add(colorBar, w = dp(18), h = dp(4))
        var lastColor: Int? = null
        toolStates.add { val c = curFmt().color.let { if (it == null || it == CharFmt.AUTO) Color.BLACK else it }; if (c != lastColor) { lastColor = c; colorBar.setBackgroundColor(c) } }
        toolBox("Warna Teks", colorG, onClick = { pickColor() })
        val hlBar = View(this)
        val hlG = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        hlG.add(glyphText("ab", 14f, Typeface.NORMAL), w = dp(26), h = dp(18)); hlG.add(hlBar, w = dp(18), h = dp(4))
        var lastHl: Int? = null
        toolStates.add { val c = curFmt().bg.let { if (it == null || it == CharFmt.NONE) 0xFFFFFF00.toInt() else it }; if (c != lastHl) { lastHl = c; hlBar.setBackgroundColor(c) } }
        toolBox("Stabilo", hlG, onClick = { pickHighlight() })
        toolBox("Hapus Format", icon(R.drawable.ic_format_clear, C.RED, 24), onClick = { clearFormat() })
        sep()
        toolBox("Kiri", GlyphIcon(this, GlyphIcon.ALIGN_L), onClick = { setAlign(0) }, isActive = { curAlign() == 0 })
        toolBox("Tengah", GlyphIcon(this, GlyphIcon.ALIGN_C), onClick = { setAlign(1) }, isActive = { curAlign() == 1 })
        toolBox("Kanan", GlyphIcon(this, GlyphIcon.ALIGN_R), onClick = { setAlign(2) }, isActive = { curAlign() == 2 })
        toolBox("Rata Penuh", GlyphIcon(this, GlyphIcon.ALIGN_J), onClick = { setAlign(3) }, isActive = { curAlign() == 3 })
        sep()
        toolBox("Poin", GlyphIcon(this, GlyphIcon.BULLET), onClick = { toggleList(true) }, isActive = { curList() == 1 })
        toolBox("Nomor", GlyphIcon(this, GlyphIcon.NUMBER), onClick = { toggleList(false) }, isActive = { curList() == 2 })
        toolBox("Kurangi Inden", GlyphIcon(this, GlyphIcon.INDENT_OUT), onClick = { indent(-1) })
        toolBox("Tambah Inden", GlyphIcon(this, GlyphIcon.INDENT_IN), onClick = { indent(+1) })
        toolBox("Spasi Baris", GlyphIcon(this, GlyphIcon.SPACING), onClick = { pickLineSpacing() })
    }

    private fun buildInsert() {
        toolBox("Tabel", GlyphIcon(this, GlyphIcon.TABLE), onClick = { pickTable() })
        toolBox("Gambar", icon(R.drawable.ic_image, C.TEXT, 24), onClick = { pickImage.launch("image/*") })
        toolBox("Tanda Tangan", icon(R.drawable.ic_sign, C.TEXT, 24), onClick = { drawSignature() })
        sep()
        toolBox("Tautan", icon(R.drawable.ic_link, C.TEXT, 24), onClick = { marks.insertLink() }, isActive = { cur()?.let { e -> val s = e.selectionStart; e.fmtAt(s)?.link != null && e.fmtAt(s)?.link == e.fmtAt(s - 1)?.link } == true })
        toolBox("Komentar", icon(R.drawable.ic_comment_add, C.TEXT, 24), onClick = { marks.addComment() })
        toolBox("Catatan Kaki", icon(R.drawable.ic_footnote, C.TEXT, 24), onClick = { marks.insertNote() })
        sep()
        toolBox("Kop Halaman", icon(R.drawable.ic_kop, C.TEXT, 24), onClick = { kop.open(false) })
        toolBox("Kaki Halaman", icon(R.drawable.ic_kaki, C.TEXT, 24), onClick = { kop.open(true) })
        toolBox("Nomor Halaman", icon(R.drawable.ic_page_number, C.TEXT, 24), onClick = { kop.numberSheet() })
        toolBox("Kop Surat", icon(R.drawable.ic_letterhead, C.TEXT, 24), onClick = { kop.letterSheet() })
        toolBox("Daftar Isi", icon(R.drawable.ic_toc, C.TEXT, 24), onClick = { toc.open() })
        sep()
        toolBox("Pemisah Halaman", GlyphIcon(this, GlyphIcon.BREAK), onClick = { insertPageBreak() })
        toolBox("Baris Baru", icon(R.drawable.ic_line_break, C.TEXT, 24), onClick = { insertSoftBreak() })
        toolBox("Paragraf Baru", glyphText("¶", 18f), onClick = { insertParagraphAfter() })
        sep()
        toolBox("Simbol", glyphText("Ω", 18f), onClick = { pickSymbol() })
        toolBox("Tanggal & Waktu", icon(R.drawable.ic_clock, C.TEXT, 24), onClick = { pickDate() })
    }

    /** Yang bisa disisipkan ke kop & kaki: tanpa komentar, catatan kaki, dan pemisah halaman, sama seperti di Word. */
    private fun buildInsertInKop() {
        toolBox("Isi Otomatis", icon(R.drawable.ic_spark, C.TEXT, 24), onClick = { kop.fieldSheet() })
        sep()
        toolBox("Tabel", GlyphIcon(this, GlyphIcon.TABLE), onClick = { pickTable() })
        toolBox("Gambar / Logo", icon(R.drawable.ic_image, C.TEXT, 24), onClick = { pickImage.launch("image/*") })
        toolBox("Tanda Tangan", icon(R.drawable.ic_sign, C.TEXT, 24), onClick = { drawSignature() })
        toolBox("Tautan", icon(R.drawable.ic_link, C.TEXT, 24), onClick = { marks.insertLink() })
        sep()
        toolBox("Baris Baru", icon(R.drawable.ic_line_break, C.TEXT, 24), onClick = { insertSoftBreak() })
        toolBox("Paragraf Baru", glyphText("¶", 18f), onClick = { insertParagraphAfter() })
        toolBox("Simbol", glyphText("Ω", 18f), onClick = { pickSymbol() })
        toolBox("Tanggal & Waktu", icon(R.drawable.ic_clock, C.TEXT, 24), onClick = { pickDate() })
    }

    /** Tab yang hanya ada selagi kop atau kaki halaman disunting. */
    private fun buildKop() {
        toolBox("Selesai", icon(R.drawable.ic_check, C.ACCENT, 22), onClick = { kop.finish() })
        sep()
        toolBox("Kop", icon(R.drawable.ic_kop, C.TEXT, 24), onClick = { kop.open(false) }, isActive = { kop.on && !kop.editingFoot })
        toolBox("Kaki", icon(R.drawable.ic_kaki, C.TEXT, 24), onClick = { kop.open(true) }, isActive = { kop.on && kop.editingFoot })
        sep()
        toolBox("Isi Otomatis", icon(R.drawable.ic_spark, C.TEXT, 24), onClick = { kop.fieldSheet() })
        toolBox("Nomor Halaman", icon(R.drawable.ic_page_number, C.TEXT, 24), onClick = { kop.numberSheet() })
        toolBox("Gambar / Logo", icon(R.drawable.ic_image, C.TEXT, 24), onClick = { pickImage.launch("image/*") })
        toolBox("Garis", icon(R.drawable.ic_minus, C.TEXT, 24), onClick = { kop.ruleSheet() }, isActive = { cur()?.let { effOf(it.para).edges }?.any == true })
        toolBox("Kop Surat", icon(R.drawable.ic_letterhead, C.TEXT, 24), onClick = { kop.letterSheet() })
        sep()
        toolBox("Opsi", icon(R.drawable.ic_tune, C.TEXT, 24), onClick = { kop.optionSheet() })
        toolBox("Hapus", icon(R.drawable.ic_trash, C.RED, 24), onClick = { kop.remove(kop.editingFoot) })
    }

    /** Tab yang terbuka sebelum kop disunting; dikembalikan sesudahnya. */
    private var tabBefore = 0

    /** Pita mengikuti yang disunting: kop & kaki punya tabnya sendiri; tata letak dan tinjauan milik isi dokumen. */
    internal fun kopRibbon(on: Boolean) {
        if (on) { if (tab < 4) tabBefore = tab; if (findBar != null) toggleFindBar() }
        for (i in intArrayOf(2, 3)) tabViews[i].visibility = if (on) View.GONE else View.VISIBLE
        tabViews[TAB_KOP].visibility = if (on) View.VISIBLE else View.GONE
        showTab(if (on) TAB_KOP else tabBefore)
        updateStatus()
        // tab barunya baru mendapat tempat sesudah ditata: bilah tab digeser supaya tetap terlihat
        tabRow.post { (tabRow.parent as? HorizontalScrollView)?.let { h -> tabViews[tab].let { t -> h.smoothScrollTo((t.left - (h.width - t.width) / 2).coerceAtLeast(0), 0) } } }
    }
    internal fun refreshRibbon() { refreshTools(); updateStatus() }

    private fun buildLayout() {
        toolBox("Ukuran Kertas", GlyphIcon(this, GlyphIcon.PAGE), onClick = { pickPaper() })
        toolBox("Orientasi", GlyphIcon(this, GlyphIcon.ORIENT), onClick = { pickOrientation() })
        toolBox("Margin", GlyphIcon(this, GlyphIcon.MARGIN), onClick = { pickMargins() })
        sep()
        toolBox("Spasi Baris", GlyphIcon(this, GlyphIcon.SPACING), onClick = { pickLineSpacing() })
        toolBox("Spasi Paragraf", GlyphIcon(this, GlyphIcon.PARA_SPACE), onClick = { pickParaSpacing() })
        toolBox("Inden", GlyphIcon(this, GlyphIcon.INDENT_IN), onClick = { pickIndent() })
    }

    /** Tampilkan letak spasi, tab & akhir paragraf (hanya di layar; isi dokumen tidak berubah). */
    var showMarks = false; private set

    private fun buildReview() {
        toolBox("Lacak Perubahan", icon(R.drawable.ic_track, C.TEXT, 24), onClick = { revs.toggle() }, isActive = { tracks })
        toolBox("Perubahan", icon(R.drawable.ic_checklist, C.TEXT, 24), onClick = { revs.list() })
        toolBox("Tampilan", icon(R.drawable.ic_eye, C.TEXT, 24), onClick = { revs.options() }, isActive = { revs.view != RevView.ALL })
        sep()
        toolBox("Daftar Judul", icon(R.drawable.ic_outline, C.TEXT, 24), onClick = { toc.outline() })
        sep()
        toolBox("Komentar Baru", icon(R.drawable.ic_comment_add, C.TEXT, 24), onClick = { marks.addComment() })
        toolBox("Semua Komentar", icon(R.drawable.ic_chat, C.TEXT, 24), onClick = { marks.listComments() })
        toolBox("Catatan", icon(R.drawable.ic_footnote, C.TEXT, 24), onClick = { marks.listNotes() })
        sep()
        toolBox("Cari & Ganti", icon(R.drawable.ic_search, C.TEXT, 24), onClick = { toggleFindBar() })
        toolBox("Jumlah Kata", glyphText("123", 14f), onClick = { showWordCount() })
        toolBox("Bacakan", icon(R.drawable.ic_volume, C.TEXT, 24), onClick = { readAloud() })
        toolBox("Tanda Spasi", glyphText("·¶", 18f), onClick = {
            showMarks = !showMarks
            allEditors().forEach { it.invalidate() }
            toast(if (showMarks) "Titik · = spasi, → = tab, ↵ = baris baru, ¶ = akhir paragraf. Tidak ikut tersimpan atau tercetak." else "Tanda spasi disembunyikan")
        }, isActive = { showMarks })
        sep()
        if (!secureMode) {
            toolBox("Cetak / PDF", icon(R.drawable.ic_print, C.TEXT, 24), onClick = { printDoc() })
            toolBox("Simpan Sebagai", icon(R.drawable.ic_download, C.TEXT, 24), onClick = { save(true) })
        }
        toolBox("Panduan", glyphText("?", 18f), onClick = { showHelp() })
    }

    private fun buildTableTab() {
        toolBox("Baris di Bawah", GlyphIcon(this, GlyphIcon.ROW_ADD), onClick = { tableOp("rowAdd") })
        toolBox("Hapus Baris", GlyphIcon(this, GlyphIcon.ROW_DEL), onClick = { tableOp("rowDel") })
        toolBox("Kolom di Kanan", GlyphIcon(this, GlyphIcon.COL_ADD), onClick = { tableOp("colAdd") })
        toolBox("Hapus Kolom", GlyphIcon(this, GlyphIcon.COL_DEL), onClick = { tableOp("colDel") })
        sep()
        toolBox("Hapus Tabel", icon(R.drawable.ic_trash, C.RED, 24), onClick = { tableOp("delete") })
    }

    private fun styleLabel(name: String): String =
        StdStyle.entries.firstOrNull { it.wordName.equals(name, true) }?.label ?: name

    private fun fmtSize(halfPts: Int): String = if (halfPts % 2 == 0) "${halfPts / 2}" else "${halfPts / 2},5"

    // =========================================================================================
    // Render dokumen
    // =========================================================================================

    /** Lebar lembar saat ditata: kertas pas selebar layar (seperti tata letak cetak Word). Zoom hanya visual ([ZoomFrame]). */
    internal fun pageWpx(): Int = resources.displayMetrics.widthPixels - dp(16)
    /** 1 pt kertas dalam px — skala ASLI kertas, jadi baris & lembar terpotong mirip Word. */
    private fun ptPx(): Float = pageWpx() / ((book.page?.w ?: 11906) / 20f)
    internal fun twPx(tw: Int?): Int = (((tw ?: 0) / 20f) * ptPx()).roundToInt()
    private fun innerWidth(): Int = pageWpx() - pageBox.paddingLeft - pageBox.paddingRight

    /** Lebar yang benar-benar tersedia untuk [p]: isi selnya bila di dalam tabel, selain itu area tulis halaman. */
    private fun roomFor(p: EPara): Int = owners[p]?.cellW?.takeIf { it > 0 } ?: innerWidth()

    private fun applyPageLook() {
        val pg = book.page
        val w = pageWpx()
        val pageBox = pageStack.main
        pageBox.ratio = (pg?.h ?: 16838).toFloat() / (pg?.w ?: 11906).coerceAtLeast(1)
        // margin atas/bawah negatif di Word berarti "persis segini, jangan didorong kop"
        fun m(tw: Int?, def: Int) = twPx(kotlin.math.abs(tw ?: def)).coerceAtLeast(dp(4))
        pageBox.setPadding(m(pg?.left, 1440), 0, m(pg?.right, 1440), 0)
        pageBox.mTop = m(pg?.top, 1440); pageBox.mBottom = m(pg?.bottom, 1440)
        pageStack.layoutParams = (pageStack.layoutParams ?: LinearLayout.LayoutParams(w, WRAP)).apply { width = w }
        kop.reflow(); toc.reflow()
        pageBox.requestLayout()
    }

    private var renderGen = 0

    /**
     * Bangun ulang tampilan. Dokumen panjang dibangun BERTAHAP dengan anggaran waktu per frame: blok sekitar fokus
     * langsung, sisanya ±6 ms per frame. Tabel besar dipecah per beberapa baris — dulu satu tabel ratusan baris dibangun
     * dalam satu frame (layar membeku beberapa detik) dan potongan 30 blok per frame membuat mengetik tersendat selama
     * dokumen besar masih dimuat.
     */
    private fun renderAll(focus: EPara? = null, focusPos: Int = -1) {
        if (st.isKop) {
            clearSpan(); buildStage(); updateStatus(); updateTableTab()
            focus?.let { rows[it]?.editor }?.let { e -> pageBox.post { if (e.isAttachedToWindow) focusEditor(e, if (focusPos < 0) e.length() else focusPos) } }
            return
        }
        val gen = ++renderGen
        flushRender = null
        clearSpan()
        pageBox.removeAllViews()
        rows.clear(); owners.clear()
        current = null
        val blocks = ArrayList(doc.body)
        val owner = Owner(doc.body, pageBox, null, null, null)
        val focusIdx = if (focus == null) -1 else blocks.indexOfFirst { b -> b === focus || (b is ETable && b.rows.any { r -> r.cells.any { c -> c.paras.any { it === focus } } }) }
        // antrean tugas: blok biasa = 1 tugas; tabel = kerangka + potongan baris
        val tasks = ArrayDeque<() -> Unit>()
        var focusTask = -1
        for ((bi, b) in blocks.withIndex()) {
            if (b is ETable && b.rows.size > TABLE_CHUNK) {
                val tb = TableBuild()
                tasks.add { tb.init(this, b); pageBox.addView(tb.root) }
                var r = 0
                while (r < b.rows.size) {
                    val from = r; val to = min(b.rows.size, r + TABLE_CHUNK)
                    tasks.add { for (k in from until to) tb.table.add(tableRowView(b, b.rows[k], tb.colPx), w = WRAP) }
                    r = to
                }
            } else tasks.add { pageBox.addView(blockView(b, owner)) }
            if (bi == focusIdx) focusTask = tasks.size - 1
        }
        var doneCount = 0
        fun runOne() { tasks.removeFirst()(); doneCount++ }
        fun done() {
            uncover()
            refreshLists()
            revs.refresh()
            updateStatus()
            updateTableTab()
            if (focus != null) rows[focus]?.editor?.let { e -> pageBox.post { focusEditor(e, if (focusPos < 0) e.length() else focusPos) } }
        }
        // potongan pertama: sampai blok fokus, lalu isi layar pertama (±24 ms)
        while (tasks.isNotEmpty() && doneCount <= focusTask) runOne()
        val firstDeadline = SystemClock.uptimeMillis() + 24
        while (tasks.isNotEmpty() && (doneCount < 12 || SystemClock.uptimeMillis() < firstDeadline)) runOne()
        if (tasks.isEmpty()) { done(); return }
        refreshLists()
        val step = object : Runnable {
            override fun run() {
                if (gen != renderGen || isFinishing) return
                val deadline = SystemClock.uptimeMillis() + buildBudgetMs()
                do runOne() while (tasks.isNotEmpty() && SystemClock.uptimeMillis() < deadline)
                if (tasks.isNotEmpty()) pageBox.postOnAnimation(this) else { flushRender = null; done() }
            }
        }
        flushRender = {
            flushRender = null
            renderGen++ // hentikan potongan terjadwal
            while (tasks.isNotEmpty()) runOne()
            done()
        }
        pageBox.postOnAnimation(step)
    }

    /** Bangun isi kop/kaki sekaligus: isinya hanya beberapa baris. */
    internal fun buildStage() {
        st.frame?.clearFloats()
        pageBox.removeAllViews()
        rows.clear(); owners.clear(); current = null
        val owner = Owner(doc.body, pageBox, null, null, null)
        for (b in doc.body) pageBox.addView(blockView(b, owner))
        refreshLists()
    }

    /**
     * Anggaran membangun blok per frame (ES-02/ES-04): ± 1/3 interval frame layar SEBENARNYA (120 Hz → ± 3 ms,
     * 60 Hz → 6 ms), karena setiap blok yang ditambahkan juga harus diukur & digambar di frame yang sama. Selama jari
     * di layar / baru saja menggulir, cukup satu blok per frame — gulir & ketuk didahulukan, sisa dokumen menyusul.
     */
    private fun buildBudgetMs(): Long {
        if (cover != null) return COVER_BUDGET_MS   // tertutup layar memuat: bangun secepatnya, tetap memberi frame
        if (SystemClock.uptimeMillis() - lastTouchAt < 250L) return 1L
        val hz = try { (if (android.os.Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay)?.refreshRate ?: 60f } catch (_: Throwable) { 60f }
        return (1000f / hz.coerceAtLeast(30f) / 3f).toLong().coerceIn(2L, FRAME_BUDGET_MS)
    }

    @Volatile private var lastTouchAt = 0L

    /** Layar memuat yang menutupi editor selama pembangunan awal (null = sudah dibuka). */
    private var cover: View? = null

    /** Buka layar memuat: memudar, halaman bergeser naik sedikit ke tempatnya (bukan berkedip). */
    private fun uncover() {
        val c = cover ?: return
        cover = null
        if (!Motion.on() || !c.isAttachedToWindow) { (c.parent as? android.view.ViewGroup)?.removeView(c); return }
        pageCard.glide(0, Motion.SHIFT_DP + 2)
        c.animate().alpha(0f).setDuration(Motion.MED).setInterpolator(Motion.STANDARD)
            .withEndAction { (c.parent as? android.view.ViewGroup)?.removeView(c) }.start()
    }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastTouchAt = SystemClock.uptimeMillis()
        // ketuk di luar gambar terpilih & menunya → pilihan dilepas
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) if (offered != null && !SelectionGlass.hit(ev.rawX, ev.rawY)) dropOffer()
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) picked?.let { v ->
            val r = android.graphics.Rect()
            if (!(v.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt())) && !SelectionGlass.hit(ev.rawX, ev.rawY) &&
                handles?.hit(ev.rawX, ev.rawY) != true) unpick()
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Kerangka tabel yang barisnya ditambahkan bertahap. */
    private class TableBuild {
        lateinit var root: View
        lateinit var table: LinearLayout
        lateinit var colPx: List<Int>
        fun init(a: DocEditorActivity, t: ETable) { a.tableShell(t, this) }
    }

    /** Selesaikan pembangunan bertahap sekarang juga — sebelum operasi yang mengubah struktur dokumen. */
    private var flushRender: (() -> Unit)? = null
    internal fun ensureRendered() { flushRender?.invoke() }

    private fun blockView(b: EBlock, owner: Owner): View = when (b) {
        is EPara -> paraRow(b, owner).root
        is ETable -> tableView(b)
        is EImage -> newImageView(b, owner)
        is EBreak -> breakView(b, owner)
        is EToc -> toc.view(b)
    }

    private fun paraRow(p: EPara, owner: Owner): ParaRow {
        val root = EdgeRow(this)
        if (p.locked) pageBox.sectAfter.add(root)
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val label = TextView(this).apply { includeFontPadding = true; visibility = View.GONE }
        val ed = ParaEdit(this, this)
        ed.stage = st.takeIf { it.isKop }
        line.add(label, w = WRAP)
        line.add(ed, w = 0, weight = 1f)
        root.add(line)
        val imgs = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.add(imgs)
        if (p.hasObject && !st.isKop) root.add(tv("Ada kotak teks / objek di sini. Terlihat di mode baca dan tetap ikut tersimpan.", 10.5f, C.MUTED).apply {
            gravity = Gravity.CENTER; background = shape(C.SURFACE2, 6); setPadding(dp(6), dp(5), dp(6), dp(5))
        }, top = 2)
        root.bare = { ed.length() == 0 && imgs.childCount == 0 && !p.hasObject }
        val pr = ParaRow(root, label, ed, imgs)
        rows[p] = pr
        owners[p] = owner
        applyParaLook(p, relayout = false)
        ed.bind(p)
        renderParaImages(p)
        return pr
    }

    /** [rev]: pemisahnya ditambahkan, atau dihapus ([cut]), secara terlacak. */
    private fun breakLabel(rev: Rev? = null, cut: Boolean = false): View = LinearLayout(this).apply {
        val mark = rev?.takeIf { revs.view == RevView.ALL }; val tone = mark?.let { revs.ink(it) }
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        val dash = { View(context).apply { background = shape(tone ?: C.LINE_STRONG, 1) } }
        add(dash(), w = 0, h = dp(1), weight = 1f)
        add(tv("Pemisah Halaman", 10f, tone ?: C.MUTED).apply { if (tone != null) paintFlags = paintFlags or if (cut) android.graphics.Paint.STRIKE_THRU_TEXT_FLAG else android.graphics.Paint.UNDERLINE_TEXT_FLAG }, w = WRAP, side = 8)
        add(dash(), w = 0, h = dp(1), weight = 1f)
        if (mark != null) contentDescription = "Pemisah halaman, " + if (cut) "ditandai dihapus" else "ditambahkan"
    }

    private fun breakView(b: EBreak, owner: Owner): View = breakLabel(b.del ?: b.ins, b.del != null).apply {
        if (revs.hides(b.ins, b.del)) { visibility = View.GONE; return@apply }
        pageBox.breakAfter.add(this)
        setOnClickListener {
            sheetActions("Pemisah Halaman", revs.acts(b.ins, b.del) { it.block === b }.map { it.first to it.second } + if (b.del != null) emptyList() else listOf("Hapus pemisah halaman" to { drop(b, owner, "Pemisah halaman") }))
        }
    }

    /** Ganti halaman [p] menurut tampilan perubahan yang dipakai; keterangan yang terlacak berwarna penulisnya. */
    private fun seatBreaks(p: EPara, r: ParaRow, newPage: Boolean) {
        val on = !revs.hides(p.brkIns, p.brkDel)
        if ((p.pageBreak && on || newPage) && owners[p]?.cell == null) pageBox.breakBefore.add(r.root) else pageBox.breakBefore.remove(r.root)
        if (p.breakAfter && on) pageBox.breakAfter.add(r.root) else pageBox.breakAfter.remove(r.root)
        val rev = (p.brkDel ?: p.brkIns)?.takeIf { revs.view == RevView.ALL }
        val had = if (rev == null) pageBox.breakTone.remove(r.root) else pageBox.breakTone.put(r.root, revs.ink(rev) to (p.brkDel != null))
        if (rev != null || had != null) pageBox.invalidate()
    }

    /** Terapkan gaya paragraf (gaya, rata, inden, spasi, daftar) ke tampilan. */
    private fun applyParaLook(p: EPara, relayout: Boolean = true) {
        val r = rows[p] ?: return
        val ed = r.editor
        val e = doc.effPara(p.pf)
        val base = doc.runBase(p.pf)
        // mulai di halaman baru: karena ganti halaman di awalnya, atau karena format/gaya paragrafnya
        seatBreaks(p, r, e.newPage == true)
        ed.ptPx = ptPx()
        ed.base = base
        val cellFill = owners[p]?.cell?.fill
        ed.autoColor = if (cellFill != null && Color.luminance(cellFill) < 0.35f) Color.WHITE else Color.BLACK
        ed.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ed.ptPx * (base.sz ?: 22) / 2f)
        ed.typeface = DocFonts.get(base.font, base.b == true, base.i == true)
        ed.setTextColor(base.color.let { if (it == null || it == CharFmt.AUTO) ed.autoColor else it })
        ed.gravity = Gravity.TOP or when (e.align) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }
        ed.justificationMode = if (e.align == 3) android.graphics.text.LineBreaker.JUSTIFICATION_MODE_INTER_WORD else android.graphics.text.LineBreaker.JUSTIFICATION_MODE_NONE
        // Tinggi baris = rumus Word yang sama dengan mode baca (DocxHtml): huruf × faktor fonta × (line ÷ 240).
        // Dulu: tinggi baris bawaan Android × kelipatan + bantalan fonta → baris lebih tinggi dari Word / mode baca,
        // sehingga dokumen 1 halaman bisa jadi 2 halaman di editor.
        val line = e.line ?: 240
        val fontPx = ed.ptPx * (base.sz ?: 22) / 2f
        val single = fontPx * DocxHtml.lineFactor(base.font).toFloat()
        val target = when (e.lineRule) {
            null, "auto" -> single * line / 240f
            "exact" -> line / 20f * ed.ptPx
            else -> max(single, line / 20f * ed.ptPx)          // atLeast
        }
        ed.includeFontPadding = false
        ed.isFallbackLineSpacing = false
        val fm = ed.paint.fontMetrics
        ed.setLineSpacing(target - (fm.descent - fm.ascent), 1f)
        ed.lineTarget = target; ed.lineExact = e.lineRule == "exact"

        val maxIndent = (roomFor(p) * 0.45f).toInt()
        val left = twPx(e.left).coerceIn(0, maxIndent)
        val first = twPx(e.firstLine).coerceIn(-left, maxIndent)
        val right = twPx(e.right).coerceIn(0, maxIndent)
        // Huruf miring melewati lebar majunya; di baris rata kanan / penuh ujungnya terpotong tepi kolom teks ("2027" → "202")
        val slant = (e.align == 2 || e.align == 3) && (base.i == true || p.fmts.any { it.i == true })
        ed.setPadding(ed.paddingLeft, ed.paddingTop, if (slant) (fontPx * 0.16f).roundToInt() else 0, ed.paddingBottom)
        val isList = (e.numId ?: 0) > 0
        if (isList) {
            val hang = if (first < 0) -first else dp(18)
            r.label.minWidth = hang
            r.root.inset(max(0, left - hang), right)
            ed.updateFirstLine(0)
        } else {
            r.root.inset(max(0, left + min(0, first)), right)
            ed.updateFirstLine(max(0, first))
        }
        r.label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ed.textSize)
        r.label.typeface = DocFonts.get(base.font, base.b == true, false)
        r.label.setTextColor(ed.currentTextColor)
        r.label.includeFontPadding = false
        r.label.setLineSpacing(ed.lineSpacingExtra, 1f)
        applySpacing(p, e)
        if (relayout) ed.relayout()
    }

    /**
     * Spasi sebelum/sesudah paragraf, seperti mode baca: tanpa batas atas (dulu dipotong 40dp), dan "spasi
     * kontekstual" — di antara dua paragraf bergaya sama yang sama-sama memakainya, spasinya ditiadakan.
     */
    private fun applySpacing(p: EPara, eff: ParaFmt = doc.effPara(p.pf)) {
        val r = rows[p] ?: return
        var top = twPx(eff.before)
        var bottom = twPx(eff.after)
        val list = owners[p]?.list
        val cell = owners[p]?.cell != null
        val i = if (cell || eff.contextual == true || eff.edges != null) list?.indexOf(p) ?: -1 else -1
        // garis tepi paragraf; yang berurutan dengan garis & inden sama menjadi satu kotak, seperti di Word
        r.root.edge(eff.edges?.let { e ->
            fun mate(q: EBlock?) = q is EPara && doc.effPara(q.pf).let { it.edges == e && it.left == eff.left && it.right == eff.right }
            e.copy(top = if (mate(list?.getOrNull(i - 1))) null else e.top, bottom = if (mate(list?.getOrNull(i + 1))) e.between else e.bottom, between = null)
        }, ptPx(), owners[p]?.table == null)
        if (eff.contextual == true) {
            fun same(q: EBlock?) = q is EPara && doc.effPara(q.pf).let { it.contextual == true && it.style == eff.style }
            if (i >= 0) {
                if (same(list!!.getOrNull(i - 1))) top = 0
                if (same(list.getOrNull(i + 1))) bottom = 0
            }
        }
        // di dalam sel tidak ada [PagedBox] yang menata jaraknya
        if (cell && top > 0) (list?.getOrNull(i - 1) as? EPara)?.let { q ->
            val e = doc.effPara(q.pf); val after = if (e.contextual == true && eff.contextual == true && e.style == eff.style) 0 else twPx(e.after)
            top = doc.spacing.gap(after, top) - after
        }
        val lp = r.root.layoutParams as? LinearLayout.LayoutParams
        if (lp != null) {
            if (lp.topMargin != top || lp.bottomMargin != bottom) { lp.topMargin = top; lp.bottomMargin = bottom; r.root.layoutParams = lp }
        } else r.root.layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = top; bottomMargin = bottom }
    }

    private fun refreshLists() {
        val labels = doc.listLabels()
        // susunan berubah (Enter, hapus, sisip): spasi kontekstual tetangga ikut diperbarui
        for (p in rows.keys) applySpacing(p)
        for ((p, r) in rows) {
            val l = labels[p]
            if (l == null) r.label.visibility = View.GONE
            else { r.label.visibility = View.VISIBLE; r.label.text = l }
        }
        marks.refresh()
        if (!st.isKop) toc.poke()
    }

    private fun renderParaImages(p: EPara) {
        val r = rows[p] ?: return
        r.images.removeAllViews()
        val afloat = ArrayList<KopFrame.Float>()
        for (im in p.images) {
            val free = im.anchor?.takeIf { st.frame != null }      // logo di samping kop: di letak aslinya, bukan di bawah teks
            val room = (if (free != null) pageWpx() else roomFor(p)).coerceAtLeast(1)
            val wPx = if (im.cx > 0) min(room, ((im.cx / 12700f) * ptPx()).toInt()).coerceAtLeast(1) else room / 2
            val hPx = if (im.cx > 0 && im.cy > 0) (wPx * im.cy.toDouble() / im.cx).toInt().coerceAtLeast(1) else wPx * 2 / 3
            val side = when (doc.effPara(p.pf).align) { 1 -> 1; 2 -> 2; else -> 0 }
            r.images.gravity = when (side) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }
            val v = PicView(this).apply {
                if (!im.editable) scaleType = ImageView.ScaleType.FIT_CENTER
                resizable = im.editable; align = side; maxW = room; unit = ptPx(); look = im.style
                setBackgroundColor(0xFFF2F3F6.toInt())
                contentDescription = (if (im.alt.isBlank()) "Gambar" else "Gambar: ${im.alt}") + ", ketuk untuk mengedit"
                setOnClickListener { pick(this) { refItems(p, im, this) } }
                onDrag = { on -> if (on) SelectionGlass.hide(this) else showPicMenu() }
                onResize = { w, h, _ -> setRef(p, im, im.with(cx = (w / ptPx() * 12700f).toLong(), cy = (h / ptPx() * 12700f).toLong())) }
                if (revs.hides(im.ins, im.del)) visibility = View.GONE else (im.del ?: im.ins)?.let { if (revs.view == RevView.ALL) mark(revs.ink(it), im.del != null) }
            }
            if (free != null) afloat.add(KopFrame.Float(v, free, wPx, hPx, r.root)) else r.images.add(v, w = wPx, h = hPx, top = if (st.isKop) 0 else 2)
            val d = doc
            showPic(v, im.media?.let { "m${System.identityHashCode(it.bytes)}" } ?: d.imageKey(im.rId), wPx, im.crop) { im.media?.bytes ?: d.imageBytes(im.rId) }
        }
        st.frame?.setFloats(p, afloat)
        seatPics(p)
    }

    /** Di kop, paragraf yang hanya berisi gambar setinggi gambarnya, seperti di Word: baris teksnya yang kosong berada di baliknya. */
    private fun seatPics(p: EPara) {
        val r = rows[p] ?: return
        if (!st.isKop || r.images.childCount == 0) return
        val lp = r.images.layoutParams as LinearLayout.LayoutParams
        val top = if (r.editor.length() == 0) -max(r.editor.lineTarget.roundToInt(), r.editor.lineHeight) else 0
        if (lp.topMargin != top) { lp.topMargin = top; r.images.layoutParams = lp }
    }

    /** Paragraf [p] tidak ada lagi: tampilannya dilupakan, juga gambar mengambangnya. */
    private fun forget(p: EPara): ParaRow? { owners.remove(p); st.frame?.setFloats(p, emptyList()); return rows.remove(p) }

    /** Muat gambar di latar pada ukuran tampilnya, sudah dipotong menurut [crop]. */
    private fun showPic(v: PicView, id: String, w: Int, crop: Crop, bytes: () -> ByteArray?) {
        val key = "$id@$w@$crop"
        val s = st
        imgCache.get(key)?.let { v.setImageBitmap(it); v.background = null; kop.pictureReady(s); return }
        if (id in imgFailed) return
        // Pool bersama (2–3 thread), bukan satu thread baru per gambar: dokumen bergambar banyak tidak membanjiri CPU/RAM.
        Perf.io.execute {
            val bmp = try { bytes()?.let { decodeAny(it, (w / crop.w).toInt().coerceIn(1, 3000)) }?.let { PicBake.cut(it, crop) } } catch (_: Throwable) { null }
            runOnUiThread {
                if (bmp != null) { imgCache.put(key, bmp); if (!isFinishing) { v.setImageBitmap(bmp); v.background = null; kop.pictureReady(s) } } else imgFailed.add(id)
            }
        }
    }

    // ------------------------------- edit gambar: pilih, ukuran, potong, putar, ganti -------------------------------

    internal lateinit var docArea: FrameLayout
    private var picked: PicView? = null
    private var handles: PicHandles? = null
    private var pickedItems: (() -> List<SelectionGlass.Item>)? = null

    private fun pick(v: PicView, items: () -> List<SelectionGlass.Item>) {
        if (picked === v) { showPicMenu(); return }   // sudah terpilih: jangan pasang pegangan kedua
        unpick()
        clearSpan()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(v.windowToken, 0)
        picked = v; pickedItems = items
        if (v.resizable) handles = PicHandles(this, v).also { docArea.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
        showPicMenu()
    }

    private fun showPicMenu() {
        val v = picked ?: return
        if (!v.isAttachedToWindow) { unpick(); return }
        SelectionGlass.reshow = { showPicMenu() }
        // gambar sedang tergulir keluar layar: menunya menunggu sampai gambarnya terlihat lagi (lihat PicHandles)
        if (!v.getGlobalVisibleRect(android.graphics.Rect())) { SelectionGlass.hide(v); return }
        SelectionGlass.show(v, android.graphics.RectF(0f, 0f, v.width.toFloat(), v.height.toFloat()), pickedItems?.invoke().orEmpty())
    }

    private fun unpick() {
        val v = picked ?: return
        picked = null; pickedItems = null
        handles?.let { docArea.removeView(it) }; handles = null
        SelectionGlass.hide(v)
    }

    /** Sesudah diedit gambar yang sama tetap terpilih, jadi bisa langsung disesuaikan lagi. */
    private fun repick(v: View?) { v?.post { if (v.isAttachedToWindow) v.performClick() } }

    private fun setRef(p: EPara, old: ImgRef, new: ImgRef) {
        val k = p.images.indexOf(old)
        if (k < 0) return
        // tidak pernah lebih lebar dari area tulis
        val most = (roomFor(p) / ptPx() * 12700f).toLong().coerceAtLeast(1)
        val fit = if (new.cx > most) new.with(cx = most, cy = (new.cy.toDouble() * most / new.cx).toLong()) else new
        command { p.images[k] = fit; renderParaImages(p) }
        repick(rows[p]?.images?.getChildAt(k))
    }

    private fun setImg(old: EImage, new: EImage, owner: Owner) {
        val i = owner.list.indexOf(old)
        if (i < 0) return
        command {
            owner.list[i] = new
            owner.box.removeViewAt(i); owner.box.addView(blockView(new, owner), i)
        }
        repick((owner.box.getChildAt(i) as? android.view.ViewGroup)?.getChildAt(0))
    }

    /** Buka layar potong untuk gambar utuhnya; gambar besar didekode di latar. */
    private fun startCrop(bytes: () -> ByteArray?, now: Crop, done: (Crop) -> Unit) = work("Membuka gambar…", {
        val b = bytes() ?: error("Gambar tidak dapat dibaca")
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        val bmp = decodeAny(b, 1600) ?: error("Format gambar tidak didukung")
        Triple(bmp, if (o.outWidth > 0) o.outWidth else bmp.width, if (o.outHeight > 0) o.outHeight else bmp.height)
    }) { r -> r.onSuccess { (bmp, w, h) -> if (!isFinishing) cropPicture(bmp, w, h, now, done) }.onFailure { fail(it) } }

    /** Buka layar edit; [done] menerima hasil dan gambar berwarna baru (null = warnanya tidak berubah / kembali asli). */
    private fun startEdit(raw: () -> ByteArray?, crop: Crop, aspect: Float, widthPt: Float, now: PicLook, canTone: Boolean, done: (PicLook, PicMedia?) -> Unit) = work("Membuka gambar…", {
        PicBake.cut(decodeAny(raw() ?: error("Gambar tidak dapat dibaca"), (1200 / crop.w).toInt().coerceAtMost(3000)) ?: error("Format gambar tidak didukung"), crop)
    }) { r ->
        r.onSuccess { bmp ->
            if (!isFinishing) editPicture(bmp, aspect, widthPt, now, canTone) { l ->
                if (l.tone == now.tone || l.tone.none) done(l, null)
                else work("Menerapkan warna…", { PicBake.tint(decodeAny(raw() ?: error("Gambar tidak dapat dibaca"), 2048) ?: error("Format gambar tidak didukung"), l.tone, null) }) { b ->
                    b.onSuccess { done(l, it) }.onFailure { fail(it) }
                }
            }
        }.onFailure { fail(it) }
    }

    private fun bake(bytes: () -> ByteArray?, deg: Float, flipH: Boolean, flipV: Boolean, done: (PicMedia) -> Unit) = work("Mengolah gambar…", {
        val b = bytes() ?: error("Gambar tidak dapat dibaca")
        PicBake.turn(decodeAny(b, 2048) ?: error("Format gambar tidak didukung"), deg, flipH, flipV)
    }) { r -> r.onSuccess { done(it) }.onFailure { fail(it) } }

    /** Pilih satu gambar dari galeri; [done] menerima gambar yang sudah tegak dan ukurannya wajar. */
    internal fun pickPicture(done: (EImage) -> Unit) = pickReplacement(done)
    private fun pickReplacement(done: (EImage) -> Unit) {
        onImgPickCb = { uri ->
            work("Menyiapkan gambar…", { prepareImage(Files.readOrNull(this@DocEditorActivity, uri) ?: error("Gambar tidak dapat dibaca")) }) { r ->
                r.onSuccess { done(it) }.onFailure { fail(it) }
            }
        }
        pickImage.launch("image/*")
    }

    private fun item(label: String, icon: Int, run: () -> Unit) = SelectionGlass.Item(label, { SelectionGlass.hide(); run() }, icon)

    /** Menu gambar yang sudah ada di dokumen (termasuk yang disisipkan lalu disimpan). */
    private fun refItems(p: EPara, im: ImgRef, v: PicView): List<SelectionGlass.Item> {
        val bytes = { im.media?.bytes ?: doc.imageBytes(im.rId) }
        val dec = decide(im.ins, im.del) { it.p === p && it.pic != null && it.pic.runStart == im.runStart }; if (im.del != null && dec.isNotEmpty()) return dec
        val del = item("Hapus", R.drawable.ic_trash) {
            val mark = revs.on && !revs.me().by(im.ins)
            command { if (mark) p.images = ArrayList(p.images.map { if (it === im) it.tracked(it.ins, it.del ?: revs.me()) else it }) else p.images.remove(im); renderParaImages(p) }
            if (mark) struckToast("Gambar") else removedToast("Gambar")
        }
        if (!im.editable) return dec + del
        val out = ArrayList(dec)
        out.add(item("Potong", R.drawable.ic_crop) {
            startCrop(bytes, im.crop) { c -> setRef(p, im, im.with(cx = (im.cx * (c.w / im.crop.w)).toLong(), cy = (im.cy * (c.h / im.crop.h)).toLong(), crop = c)) }
        })
        // gambar sebelum diberi warna (null = berkas asli di dokumen)
        val raw = im.media?.let { if (it.tone.none) it else it.src }
        val rawBytes = { raw?.bytes ?: doc.imageBytes(im.rId) }
        out.add(item("Edit", R.drawable.ic_tune) {
            startEdit(rawBytes, im.crop, im.cx.toFloat() / im.cy, im.cx / 12700f, PicLook(im.media?.tone ?: Tone.NONE, im.style, im.alt), im.bakeable) { l, m ->
                setRef(p, im, im.with(media = if (m != null) PicMedia(m.bytes, m.ext, m.wPx, m.hPx, l.tone, raw) else if (l.tone.none) raw else im.media, style = l.style, alt = l.alt))
            }
        })
        val full = (roomFor(p) / ptPx() * 12700f).toLong()
        val more = ArrayList<Pair<String, () -> Unit>>()
        for ((name, f) in PIC_SIZES) more.add(name to { val cx = (full * f).toLong(); setRef(p, im, im.with(cx = cx, cy = (im.cy.toDouble() * cx / im.cx).toLong())) })
        if (im.bakeable) {
            more.add("Putar ke kanan" to { bake(bytes, 90f, false, false) { m -> setRef(p, im, im.with(im.cy, im.cx, im.crop.turned(), m)) } })
            more.add("Putar ke kiri" to { bake(bytes, 270f, false, false) { m -> setRef(p, im, im.with(im.cy, im.cx, im.crop.turned().turned().turned(), m)) } })
            more.add("Ganti gambar" to {
                pickReplacement { n -> setRef(p, im, im.with(cy = (im.cx.toDouble() * n.hPx / n.wPx.coerceAtLeast(1)).toLong(), crop = Crop.NONE, media = PicMedia(n.bytes, n.ext, n.wPx, n.hPx))) }
            })
            more.add("Balik mendatar" to { bake(bytes, 0f, true, false) { m -> setRef(p, im, im.with(crop = im.crop.flippedH(), media = m)) } })
            more.add("Balik tegak" to { bake(bytes, 0f, false, true) { m -> setRef(p, im, im.with(crop = im.crop.flippedV(), media = m)) } })
        }
        if (!im.crop.none) more.add("Batalkan potongan" to { setRef(p, im, im.with((im.cx / im.crop.w).toLong(), (im.cy / im.crop.h).toLong(), Crop.NONE)) })
        out.add(item("Lainnya", R.drawable.ic_more) { sheetActions("Gambar", more) })
        out.add(del)
        return out
    }

    /** "Terima" dan "Tolak" untuk gambar yang ditambahkan atau dihapus secara terlacak. */
    private fun decide(ins: Rev?, del: Rev?, hit: (RevItem.Part) -> Boolean) = revs.acts(ins, del, hit).mapIndexed { i, (w, go) -> item(w, if (i == 0) R.drawable.ic_check else R.drawable.ic_close, go) }

    /** Menu gambar yang baru disisipkan. */
    private fun imgItems(img: EImage, owner: Owner): List<SelectionGlass.Item> {
        val dec = decide(img.ins, img.del) { it.block === img }; if (img.del != null && dec.isNotEmpty()) return dec
        val more = ArrayList<Pair<String, () -> Unit>>()
        for ((name, f) in PIC_SIZES) more.add(name to { setImg(img, img.with(widthFrac = f), owner) })
        for ((k, name) in listOf("Rata kiri", "Rata tengah", "Rata kanan").withIndex()) if (k != img.align) more.add(name to { setImg(img, img.with(align = k), owner) })
        // lebar baru = tinggi lama, jadi ukurannya terasa sama; dibatasi selebar area tulis
        fun turn(deg: Float, c: Crop) = bake({ img.bytes }, deg, false, false) { m ->
            setImg(img, img.with(widthFrac = (img.widthFrac * img.ratio).coerceIn(0.03f, 1f), crop = c, stretch = 1f / img.stretch, media = m), owner)
        }
        more.add("Putar ke kanan" to { turn(90f, img.crop.turned()) })
        more.add("Putar ke kiri" to { turn(270f, img.crop.turned().turned().turned()) })
        more.add("Ganti gambar" to { pickReplacement { n -> setImg(img, img.with(crop = Crop.NONE, stretch = 1f, media = PicMedia(n.bytes, n.ext, n.wPx, n.hPx)), owner) } })
        more.add("Balik mendatar" to { bake({ img.bytes }, 0f, true, false) { m -> setImg(img, img.with(crop = img.crop.flippedH(), media = m), owner) } })
        more.add("Balik tegak" to { bake({ img.bytes }, 0f, false, true) { m -> setImg(img, img.with(crop = img.crop.flippedV(), media = m), owner) } })
        if (!img.crop.none) more.add("Batalkan potongan" to { setImg(img, img.with(widthFrac = (img.widthFrac / img.crop.w).coerceAtMost(1f), crop = Crop.NONE), owner) })
        if (img.stretch != 1f) more.add("Kembalikan proporsi asli" to { setImg(img, img.with(stretch = 1f), owner) })
        more.add("Geser ke atas" to { moveImage(img, owner, -1) })
        more.add("Geser ke bawah" to { moveImage(img, owner, +1) })
        return dec + listOf(
            item("Potong", R.drawable.ic_crop) {
                startCrop({ img.bytes }, img.crop) { c -> setImg(img, img.with(widthFrac = (img.widthFrac * c.w / img.crop.w).coerceIn(0.03f, 1f), crop = c), owner) }
            },
            item("Edit", R.drawable.ic_tune) {
                val raw = img.raw ?: PicMedia(img.bytes, img.ext, img.wPx, img.hPx)
                startEdit({ raw.bytes }, img.crop, 1f / img.ratio, (book.page?.textWidth ?: 9026) / 20f * img.widthFrac, PicLook(img.tone, img.style, img.alt), true) { l, m ->
                    setImg(img, img.with(media = if (m != null) PicMedia(m.bytes, m.ext, m.wPx, m.hPx, l.tone, raw) else if (l.tone.none) raw else null, style = l.style, alt = l.alt), owner)
                }
            },
            item("Lainnya", R.drawable.ic_more) { sheetActions("Gambar", more) },
            item("Hapus", R.drawable.ic_trash) { drop(img, owner, "Gambar") }
        )
    }

    private fun decodeAny(b: ByteArray, targetW: Int): Bitmap? = OfficeBitmap.decode(b, targetW)

    private fun newImageView(img: EImage, owner: Owner): View {
        val box = LinearLayout(this).apply {
            gravity = when (img.align) { 0 -> Gravity.START; 2 -> Gravity.END; else -> Gravity.CENTER_HORIZONTAL }
            setPadding(0, dp(4), 0, dp(4))
        }
        val w = (innerWidth() * img.widthFrac).toInt().coerceAtLeast(1)
        val v = PicView(this).apply {
            align = img.align; maxW = innerWidth(); unit = ptPx(); look = img.style
            setBackgroundColor(0xFFF2F3F6.toInt())
            contentDescription = (if (img.alt.isBlank()) "Gambar" else "Gambar: ${img.alt}") + ", ketuk untuk mengedit"
            setOnClickListener { pick(this) { imgItems(img, owner) } }
            onDrag = { on -> if (on) SelectionGlass.hide(this) else showPicMenu() }
            onResize = { nw, nh, side ->
                val natural = img.ratio / img.stretch
                val st = if (side) (nh.toFloat() / nw / natural).let { if (kotlin.math.abs(it - 1f) < 0.02f) 1f else it } else img.stretch
                setImg(img, img.with(widthFrac = (nw.toFloat() / innerWidth()).coerceIn(0.03f, 1f), stretch = st), owner)
            }
        }
        box.add(v, w = w, h = (w * img.ratio).toInt().coerceAtLeast(1))
        if (revs.hides(img.ins, img.del)) box.visibility = View.GONE else (img.del ?: img.ins)?.let { if (revs.view == RevView.ALL) v.mark(revs.ink(it), img.del != null) }
        showPic(v, "blk${System.identityHashCode(img.bytes)}", w, img.crop) { img.bytes }
        return box
    }

    private fun tableView(t: ETable): View {
        val tb = TableBuild()
        tableShell(t, tb)
        for (row in t.rows) tb.table.add(tableRowView(t, row, tb.colPx), w = WRAP)
        return tb.root
    }

    private fun tableShell(t: ETable, tb: TableBuild) {
        // skala kertas sebenarnya (sama dengan mode baca), diperkecil bila lebih lebar dari area tulis: tak ada kolom terpotong
        tb.colPx = TableFit.columns(t.grid, t.rows.maxOfOrNull { r -> r.cells.sumOf { it.span } } ?: 0, ptPx() / 20f, innerWidth())
        tb.table = CullLinear(this).apply { orientation = LinearLayout.VERTICAL }
        tb.root = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = !st.isKop
            addView(tb.table, android.widget.FrameLayout.LayoutParams(WRAP, WRAP,
                when (t.align) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }))
        }
    }

    private fun tableRowView(t: ETable, row: ERow, colPx: List<Int>): View {
        val rowBox = MarkedRow(this)
        var col = 0
        val look = t.look
        // jarak tepi sel pada skala kertas (bawaan Word 108 twip di samping, tanpa jarak di atas & bawah): tinggi tabel sama
        // dengan mode baca dan hasil cetak, jadi isi sesudahnya jatuh di halaman yang sama
        val padL = twPx(look?.padL ?: 108); val padR = twPx(look?.padR ?: 108); val padT = twPx(look?.padT ?: 0) + if (t.bordered && !st.isKop) max(1, twPx(10)) else 0; val padB = twPx(look?.padB ?: 0)
        rowBox.minimumHeight = twPx(row.minH)
        for (cell in row.cells) {
            val wpx = (col until min(colPx.size, col + cell.span)).sumOf { colPx[it] }.coerceAtLeast(1)
            col += cell.span
            val cb = if (look != null && st.isKop) CellBox(this, ptPx(), CellBox.linesOf(t, row, cell), cell.fill).apply {
                setPadding(min(padL, wpx / 6), padT, min(padR, wpx / 6), padB)
            } else LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(cell.fill ?: Color.WHITE)
                    setStroke(max(1, dp(1) / 2), if (t.bordered) 0xFF6B6F7A.toInt() else 0xFFD0D3DA.toInt())
                }
                setPadding(min(padL, wpx / 6), padT, min(padR, wpx / 6), padB)
            }
            cb.gravity = when (cell.vAlign) { 1 -> Gravity.CENTER_VERTICAL; 2 -> Gravity.BOTTOM; else -> Gravity.TOP }
            val owner = Owner(asBlocks(cell.paras), cb, cell, row, t, (wpx - cb.paddingLeft - cb.paddingRight).coerceAtLeast(1))
            if (cell.paras.isEmpty()) cell.paras.add(EPara.blank(-1, ParaFmt()))
            cell.paras.forEach { p -> cb.addView(paraRow(p, owner).root) }
            rowBox.add(cb, w = wpx, h = MATCH)
            if (t.simple && revs.hides(cell.ins, cell.del)) cb.visibility = View.GONE else (cell.del ?: cell.ins)?.let { r -> if (revs.view == RevView.ALL) rowBox.mark(revs.ink(r), cell.del != null, cb) }
        }
        (row.del ?: row.ins)?.let { r -> if (revs.view == RevView.ALL) rowBox.mark(revs.ink(r), row.del != null) }
        if (revs.hides(row.ins, row.del)) rowBox.visibility = View.GONE
        return rowBox
    }

    /** Bangun ulang SATU blok di tempatnya (tabel diubah, ukuran gambar) — bukan seluruh dokumen. */
    private fun rerenderBlock(b: EBlock, old: List<EPara> = emptyList()) {
        ensureRendered()
        for (p in old) forget(p)
        val idx = doc.body.indexOf(b)
        if (idx < 0 || idx >= pageBox.childCount) { renderAll(cur()?.para); return }
        pageBox.removeViewAt(idx)
        pageBox.addView(blockView(b, Owner(doc.body, pageBox, null, null, null)), idx)
        refreshLists()
        updateTableTab()
    }

    private fun parasOf(t: ETable): List<EPara> = t.rows.flatMap { r -> r.cells.flatMap { it.paras } }

    @Suppress("UNCHECKED_CAST")
    private fun asBlocks(l: MutableList<EPara>): MutableList<EBlock> = l as MutableList<EBlock>

    internal fun allEditors(): List<ParaEdit> = rows.values.map { it.editor }

    // =========================================================================================
    // Fokus & seleksi
    // =========================================================================================

    internal fun editorOf(p: EPara): ParaEdit? = rows[p]?.editor
    internal fun textOf(p: EPara): String = rows[p]?.editor?.text?.toString() ?: p.text
    internal fun lengthOf(p: EPara): Int = rows[p]?.editor?.length() ?: p.text.length
    /** Paragraf-paragraf sewadah dengan [ed] (isi dokumen, atau satu sel tabel). */
    internal fun siblings(ed: ParaEdit): List<EPara>? = owners[ed.para]?.list?.filterIsInstance<EPara>()
    /** Bagian tiap paragraf dalam seleksi lintas paragraf; null = tidak ada seleksi seperti itu. */
    internal fun spanParts(): List<Triple<EPara, Int, Int>>? = span?.let { s -> ArrayList<Triple<EPara, Int, Int>>().also { l -> forSpan(s) { p, a, b, _ -> l.add(Triple(p, a, b)) } } }
    internal fun allNotesNow(): Set<NoteRef> { syncAll(); return doc.allParas().flatMapTo(HashSet()) { it.anno().notes } }
    internal fun ptPxNow(): Float = ptPx()
    /** Tinggi bilah atas yang menutupi area tulis. */
    internal fun topInset(): Int = glass?.topBar?.let { if (it.visibility == View.VISIBLE) it.bottom else 0 } ?: 0
    /** Lebar baris teks [ed] (px) dan jarak tepi kirinya dari tepi kiri kolom: untuk perhentian tab. */
    internal fun roomOf(ed: ParaEdit): Int = roomFor(ed.para) - insetOf(ed) - (rows[ed.para]?.root?.insetR ?: 0)
    internal fun insetOf(ed: ParaEdit): Int = rows[ed.para]?.root?.insetL ?: 0
    internal fun effOf(p: EPara): ParaFmt = book.effPara(p.pf)
    internal fun docTitle(): String = docName
    internal fun snapMain(): Snap = snapshot()
    /** Titik urungkan [s] yang diambil lebih awal: seluruh penyuntingan kop menjadi satu langkah. */
    internal fun pushMain(s: Snap) {
        typing = false; handler.removeCallbacks(endTyping)
        undo.addLast(s)
        while (undo.size > 60) undo.removeFirst()
        redo.clear()
        markDirty()
    }
    internal fun lastUndo(): Snap? = undo.lastOrNull()
    internal fun touch() = markDirty()
    internal fun focusIn(e: ParaEdit, pos: Int) = focusEditor(e, pos)
    /** Kursor dan papan ketik dilepas; halaman tidak bergeser. */
    internal fun rest() { hideKeys(); pageCard.requestFocus() }
    internal fun setLine(e: ParaEdit, change: (ParaFmt) -> ParaFmt) = updatePara(e, change)

    internal fun boundsIn(v: View, stack: ViewGroup): android.graphics.RectF {
        val r = android.graphics.Rect(0, 0, v.width, v.height)
        try { stack.offsetDescendantRectToMyCoords(v, r) } catch (_: IllegalArgumentException) {}
        return android.graphics.RectF(r)
    }

    /** Titik layar tulis ([frac] dari tingginya) dalam koordinat [v], dengan zoom & gulirnya. */
    private fun localY(v: View, frac: Float): Float {
        val (y, z) = placeOf(v)
        return (topInset() + (scroll.height - topInset()) * frac - y) / z
    }
    /** Tepi atas [v] dari tepi atas layar tulis (px layar), dan skalanya. */
    private fun placeOf(v: View): Pair<Float, Float> {
        val at = IntArray(2); v.getLocationInWindow(at); val top = IntArray(2); scroll.getLocationInWindow(top)
        var z = 1f; var c: View? = v
        while (c != null && c !== scroll) { z *= c.scaleY; c = c.parent as? View }
        return (at[1] - top[1]).toFloat() to if (z > 0.01f) z else 1f
    }
    /** Gulir sehingga titik [y] di [v] berada di [frac] tinggi layar tulis; [end] dijalankan setibanya. */
    internal fun bring(v: View, y: Float, frac: Float, end: () -> Unit = {}) {
        val (t, z) = placeOf(v); val bar = topInset()
        (scroll as EditorScroll).glideBy((t + y * z - bar - (scroll.height - bar) * frac).toInt(), end = end)
    }
    /** Kursor yang tertutup papan ketik digulirkan ke dalam pandangan. */
    internal fun showCursor() = zoomFrame.revealFocus()
    /** Lembar yang ditampilkan di tengah layar. */
    internal fun pageInView(): Int = pageStack.main.let { it.pageAt(localY(it, 0.42f)) }
    internal fun showPage(i: Int) = pageStack.main.let { b -> b.post { bring(b, i * (b.pageH() + b.gap).toFloat(), 0.04f) } }

    /** Dokumen masih dibangun bertahap. */
    internal val building get() = flushRender != null
    /** Lembar (mulai 0) tempat [p] berada; null = belum tertata. */
    internal fun sheetOf(p: EPara): Int? {
        val box = pageStack.main; val v = home.rows[p]?.root ?: return null
        if (v.height == 0 || box.height == 0) return null
        return box.pageAt(if (v.parent === box) v.top.toFloat() else boundsIn(v, box).top)
    }
    /** Indeks blok isi dokumen yang memuat [p] (tabelnya, bila di dalam sel); -1 = tidak ada. */
    internal fun blockOf(p: EPara?): Int = home.owners[p]?.let { o -> doc.body.indexOf(o.table ?: p) } ?: -1
    internal fun dropBlock(b: EBlock) { if (b is EPara) forget(b); removeBlock(b, Owner(doc.body, pageBox, null, null, null)) }
    /** Sisipkan [list] sebagai blok ke-[at] dan seterusnya. */
    internal fun putBlocks(at: Int, list: List<EBlock>) {
        val owner = Owner(doc.body, pageBox, null, null, null); var k = at.coerceIn(0, doc.body.size)
        for (b in list) { doc.body.add(k, b); pageBox.addView(blockView(b, owner), k); k++ }
        if (doc.body.last() !is EPara) { val np = EPara.blank(-1, ParaFmt()); doc.body.add(np); pageBox.addView(paraRow(np, owner).root) }
        refreshLists()
    }
    /** Rupa [p] disegarkan sesudah format paragrafnya diubah di modelnya. */
    internal fun relook(p: EPara) { if (rows[p] != null) applyParaLook(p) }
    /** Paragraf sesudah [p] digabung ke dalamnya dengan ganti baris ("BAB I" dan judul babnya). */
    internal fun joinNext(p: EPara) {
        val i = doc.body.indexOf(p); val n = doc.body.getOrNull(i + 1) as? EPara ?: return
        if (i < 0 || n.locked || n.hasObject || n.images.isNotEmpty() || n.pageBreak || n.breakAfter || p.breakAfter) return
        p.text += "\n" + n.text; p.fmts = p.fmts + (p.fmts.lastOrNull()?.look ?: CharFmt.EMPTY) + n.fmts
        p.points = (p.points + n.points).distinct(); p.marks = (p.marks + n.marks).distinct()
        p.pf = p.pf.copy(after = effOf(n).after)
        dropBlock(n)
        rows[p]?.let { applyParaLook(p, relayout = false); it.editor.bind(p) }
    }
    internal fun reveal(v: View) = v.post { if (v.isAttachedToWindow || v.parent != null) bring(pageStack.main, max(0f, boundsIn(v, pageStack.main).top), 0.12f) }

    /** Menu kaca di atas [r] milik [v]; [gone] dijalankan sekali saat menunya pergi. */
    internal fun offer(v: View, r: android.graphics.RectF, items: List<SelectionGlass.Item>, gone: () -> Unit = {}) {
        dropOffer()
        SelectionGlass.reshow = null
        SelectionGlass.show(v, r, items)
        offered = v; offerGone = gone
    }
    internal fun dropOffer() { val v = offered ?: return; offered = null; SelectionGlass.hide(v); offerGone().also { offerGone = {} } }
    private var offerGone: () -> Unit = {}

    /** Margin kosong diketuk: tawarkan kop di sana, tanpa langsung mengubah dokumen. */
    internal fun offerKop(index: Int, foot: Boolean) {
        val box = pageStack.main; val s = box.sheets.getOrNull(index) ?: return
        val t = index * (box.pageH() + box.gap).toFloat(); val h = box.pageH()
        haptic(box)
        fun item(s: String, icon: Int, run: () -> Unit) = SelectionGlass.Item(s, { dropOffer(); run() }, icon)
        val items = arrayListOf(
            item(if (foot) "Kaki halaman" else "Kop halaman", if (foot) R.drawable.ic_kaki else R.drawable.ic_kop) { kop.edit(index, foot) },
            item("Nomor halaman", R.drawable.ic_page_number) { kop.numberSheet(foot) })
        if (!foot) items.add(item("Kop surat", R.drawable.ic_letterhead) { kop.letterSheet() })
        offer(box, android.graphics.RectF(0f, if (foot) t + h - s.bottom else t, box.width.toFloat(), if (foot) t + h else t + s.top), items)
    }
    private var offered: View? = null

    internal fun hideKeys() { (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(window.decorView.windowToken, 0) }
    internal fun sheetActionsPublic(title: String, actions: List<Pair<String, () -> Unit>>) { sheetActions(title, actions) }

    internal fun cur(): ParaEdit? = current?.takeIf { rows[it.para]?.editor === it }

    private fun focusEditor(e: ParaEdit, pos: Int) {
        e.requestFocus()
        runCatching { e.setSelection(pos.coerceIn(0, e.length())) }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(e, 0)
    }

    private fun focusFirst() {
        val p = doc.allParas().firstOrNull() ?: return
        rows[p]?.editor?.let { current = it; refreshTools() }
    }


    // =========================================================================================
    // Seleksi lintas paragraf. Tiap paragraf adalah kolom teks sendiri, dan seleksi bawaan Android hanya bisa hidup
    // di satu kolom — dulu seleksi berhenti di batas paragraf. Kini rentang [Span] milik editor: tiap paragraf yang
    // tercakup menyorot bagiannya ([ParaEdit.spanLight]), pegangan [SelectionKit] menempel di kedua ujungnya, dan
    // Potong / Salin / Tempel / ketikan bekerja pada seluruh rentang. Fokus (papan ketik) dipegang paragraf awal.
    // Rentang tidak keluar dari wadahnya: isi dokumen utama, atau satu sel tabel.
    // =========================================================================================
    private class Span(val owner: Owner, val a: EPara, val ao: Int, val b: EPara, val bo: Int)

    private var span: Span? = null
    private val spanLit = ArrayList<ParaEdit>()
    /** Seleksi sedang dipasang oleh kode (perubahan kursor di paragraf awal bukan dari pengguna). */
    var spanSetting = false; private set
    /** Perintah yang berjalan tidak melepas seleksi lintas paragraf (format untuk seluruh rentang). */
    private var keepSpan = false

    fun spanActive() = span != null

    fun spanEnds(): SelEnds? {
        val s = span ?: return null
        val ea = rows[s.a]?.editor ?: return null
        val eb = rows[s.b]?.editor ?: return null
        return SelEnds(ea, s.ao, eb, s.bo)
    }

    /** [x] terletak sebelum [y] dalam urutan dokumen (wadah yang sama). */
    fun isBefore(x: ParaEdit, y: ParaEdit): Boolean {
        val o = owners[x.para] ?: return false
        return o.list.indexOf(x.para) < o.list.indexOf(y.para)
    }

    /**
     * Paragraf (sewadah dengan [from]) di bawah titik [sx],[sy] koordinat scaffold [sc] — yang terdekat secara tegak
     * bila titik jatuh di sela antarparagraf / di luar teks.
     */
    fun editorAt(from: ParaEdit, sc: View, sx: Float, sy: Float): ParaEdit? {
        val o = owners[from.para] ?: return null
        if (!o.box.isAttachedToWindow) return null
        val m = SelectionKit.localToSc(o.box, sc)
        val r = android.graphics.RectF()
        var best: ParaEdit? = null
        var bestD = Float.MAX_VALUE
        for (blk in o.list) {
            val p = blk as? EPara ?: continue
            val row = rows[p] ?: continue
            val v = row.root
            if (v.parent !== o.box || v.visibility != View.VISIBLE || !row.editor.isAttachedToWindow) continue
            r.set(v.left.toFloat(), v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat())
            r.offset(v.translationX, v.translationY)
            m.mapRect(r)
            val d = if (sy < r.top) r.top - sy else if (sy > r.bottom) sy - r.bottom else 0f
            if (d < bestD) { bestD = d; best = row.editor }
            if (d == 0f) break
        }
        return best
    }

    /** Pasang seleksi dari [fixed]/[fo] (ujung yang diam) sampai [moving]/[mo]. Paragraf yang sama → tidak berlaku. */
    fun setSpan(fixed: ParaEdit, fo: Int, moving: ParaEdit, mo: Int) {
        if (fixed === moving) return
        val o = owners[fixed.para] ?: return
        if (owners[moving.para] !== o) return
        val i = o.list.indexOf(fixed.para); val j = o.list.indexOf(moving.para)
        if (i < 0 || j < 0) return
        val s = if (i < j) Span(o, fixed.para, fo.coerceIn(0, fixed.length()), moving.para, mo.coerceIn(0, moving.length()))
        else Span(o, moving.para, mo.coerceIn(0, moving.length()), fixed.para, fo.coerceIn(0, fixed.length()))
        span = s
        paintSpan()
        val ea = rows[s.a]?.editor ?: return
        // fokus & kursor terlipat di awal rentang: ketikan menggantikan seluruh seleksi
        spanSetting = true
        try {
            SelectionKit.retarget(ea)
            if (!ea.isFocused) ea.requestFocus()
            if (ea.selectionStart != s.ao || ea.selectionEnd != s.ao) ea.setSelection(s.ao)
        } finally { spanSetting = false }
        current = ea
        SelectionKit.refresh()
    }

    fun clearSpan() {
        if (span == null) return
        span = null
        paintSpan()
        SelectionGlass.hide()
        SelectionKit.refresh()
    }

    /** Jalankan [f] untuk tiap paragraf dalam rentang (termasuk paragraf sel tabel di antaranya) beserta bagiannya. */
    private fun forSpan(s: Span, f: (p: EPara, from: Int, to: Int, last: Boolean) -> Unit) {
        val i = s.owner.list.indexOf(s.a); val j = s.owner.list.indexOf(s.b)
        if (i < 0 || j < i) return
        for (k in i..j) when (val b = s.owner.list[k]) {
            is EPara -> {
                val n = rows[b]?.editor?.length() ?: b.text.length
                f(b, if (b === s.a) s.ao.coerceIn(0, n) else 0, if (b === s.b) s.bo.coerceIn(0, n) else n, b === s.b)
            }
            is ETable -> b.rows.forEach { r -> r.cells.forEach { c -> c.paras.forEach { cp -> f(cp, 0, rows[cp]?.editor?.length() ?: cp.text.length, false) } } }
            else -> {}
        }
    }

    private fun paintSpan() {
        val lit = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ParaEdit, Boolean>())
        span?.let { s ->
            forSpan(s) { p, from, to, last ->
                val ed = rows[p]?.editor ?: return@forSpan
                ed.spanLight(from, to, !last)
                lit.add(ed)
            }
        }
        for (e in spanLit) if (e !in lit) e.spanLight(-1, -1, false)
        spanLit.clear(); spanLit.addAll(lit)
    }

    /** Teks rentang (paragraf dipisah baris baru, sel tabel dipisah tab). */
    private fun spanText(s: Span): String {
        syncAll()
        val sb = StringBuilder()
        val i = s.owner.list.indexOf(s.a); val j = s.owner.list.indexOf(s.b)
        var first = true
        fun sep() { if (!first) sb.append('\n'); first = false }
        for (k in i..j) when (val b = s.owner.list[k]) {
            is EPara -> {
                val t = b.text
                val from = if (b === s.a) s.ao.coerceIn(0, t.length) else 0
                val to = if (b === s.b) s.bo.coerceIn(from, t.length) else t.length
                if (b.erased && from == 0 && to == t.length) continue
                sep(); for (x in from until to) if (b.fmts.getOrNull(x)?.del == null) sb.append(t[x])
            }
            is ETable -> b.rows.forEach { r -> sep(); sb.append(r.cells.joinToString("\t") { c -> c.paras.joinToString(" ") { it.live } }) }
            else -> {}
        }
        return DocMarksUi.plain(sb)
    }

    fun spanCopy(): Boolean {
        val s = span ?: return false
        if (secureMode) { secureBlocked(); return false }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("DepUp", spanText(s)))
        return true
    }

    fun spanCut() {
        if (span == null) return
        if (secureMode) { secureBlocked(); return }
        if (spanCopy()) spanDelete()
    }

    /** Tempel: rentang dihapus dulu, lalu isi papan klip masuk di posisinya (baris baru → paragraf baru). */
    fun spanPaste() {
        if (span == null) return
        val ea = spanEnds()?.a
        if (!spanDelete()) return
        (cur() ?: ea)?.onTextContextMenuItem(android.R.id.paste)
    }

    /**
     * Hapus isi rentang: ujung awal & akhir digabung jadi satu paragraf, blok di antaranya dibuang. Satu langkah
     * urungkan. false = tidak bisa (bagian terkunci).
     */
    fun spanDelete(): Boolean {
        val s = span ?: return false
        val o = s.owner
        val i = o.list.indexOf(s.a); val j = o.list.indexOf(s.b)
        if (i < 0 || j <= i) { clearSpan(); return false }
        if (o.cell?.locked == true || (i + 1..j).any { (o.list[it] as? EPara)?.locked == true }) {
            toast("Bagian ini memuat pemisah bagian dokumen — tidak bisa dihapus sekaligus"); return false
        }
        clearSpan()
        SelectionKit.hide()
        if (revs.on) { strikeSpan(o, i, j, s); return true }
        command {
            syncAll()
            val a = s.a; val b = s.b
            val ao = s.ao.coerceIn(0, a.text.length); val bo = s.bo.coerceIn(0, b.text.length)
            fun fm(p: EPara, from: Int, to: Int) = Array(to - from) { k -> p.fmts.getOrNull(from + k) ?: CharFmt.EMPTY }
            // paragraf akhir berisi gambar/objek tidak digabung (posisi gambar terikat teksnya): hanya awalnya dipotong
            val merge = b.images.isEmpty() && !b.hasObject && !b.locked
            if (merge) {
                a.text = a.text.substring(0, ao) + b.text.substring(bo)
                a.fmts = fm(a, 0, ao) + fm(b, bo, b.text.length)
                a.points = (a.points + b.points).distinct(); a.marks = (a.marks + b.marks).distinct()
            } else {
                a.text = a.text.substring(0, ao); a.fmts = fm(a, 0, ao)
                b.text = b.text.substring(bo); b.fmts = fm(b, bo, b.text.length + bo)
            }
            val last = if (merge) j else j - 1
            for (k in last downTo i + 1) {
                val blk = o.list.removeAt(k)
                val v = (blk as? EPara)?.let { rows[it]?.root }
                if (v != null && v.parent === o.box) o.box.removeView(v) else if (k < o.box.childCount) o.box.removeViewAt(k)
                when (blk) {
                    is EPara -> forget(blk)
                    is ETable -> blk.rows.forEach { r -> r.cells.forEach { c -> c.paras.forEach { cp -> forget(cp) } } }
                    else -> {}
                }
            }
            if (!merge) rows[b]?.editor?.let { ed -> applyParaLook(b, relayout = false); ed.bind(b) }
            rows[a]?.editor?.let { ed ->
                applyParaLook(a, relayout = false)
                ed.bind(a)
                current = ed
                focusEditor(ed, ao)
            }
        }
        return true
    }

    /**
     * Pilih semua: seluruh isi wadah (dokumen, atau sel tabel) — melintasi semua paragraf. false = wadah hanya satu
     * paragraf (Pilih semua bawaan kolom teks dipakai).
     */
    fun selectAllFrom(e: ParaEdit): Boolean {
        val o = owners[e.para] ?: return false
        ensureRendered()
        val paras = o.list.filterIsInstance<EPara>()
        val first = paras.firstOrNull() ?: return false
        val last = paras.last()
        if (first === last) { clearSpan(); return false }
        val ef = rows[first]?.editor ?: return false
        val el = rows[last]?.editor ?: return false
        setSpan(el, el.length(), ef, 0)
        ef.spanShown()
        return true
    }

    /** Masih ada yang bisa ditambahkan "Pilih semua" (seleksi belum mencakup seluruh wadah). */
    fun canSelectMore(e: ParaEdit): Boolean {
        val o = owners[e.para] ?: return false
        val paras = o.list.filterIsInstance<EPara>()
        if (paras.size > 1) {
            val s = span ?: return true
            return !(s.a === paras.first() && s.ao == 0 && s.b === paras.last() && s.bo >= (rows[s.b]?.editor?.length() ?: s.b.text.length))
        }
        val n = e.length()
        return n > 0 && !(minOf(e.selectionStart, e.selectionEnd) == 0 && maxOf(e.selectionStart, e.selectionEnd) == n)
    }

    /** Menu kaca untuk seleksi lintas paragraf, di atas (atau di bawah) bagian rentang yang terlihat. */
    fun showSpanMenu(anchor: ParaEdit) {
        val ends = spanEnds() ?: return
        val sc = SelectionKit.scaffoldOf(anchor) ?: return
        val r = android.graphics.RectF()
        var has = false
        val path = android.graphics.Path()
        fun part(ed: ParaEdit, from: Int, to: Int) {
            if (!ed.isAttachedToWindow) return
            val l = ed.layout ?: return
            val n = ed.length(); val a = from.coerceIn(0, n); val b = to.coerceIn(a, n)
            val pr = android.graphics.RectF()
            if (b > a) { path.reset(); l.getSelectionPath(a, b, path); path.computeBounds(pr, true) }
            else { val line = l.getLineForOffset(a); val x = l.getPrimaryHorizontal(a); pr.set(x - 1f, l.getLineTop(line).toFloat(), x + 1f, l.getLineBottom(line).toFloat()) }
            pr.offset((ed.totalPaddingLeft - ed.scrollX).toFloat(), (ed.totalPaddingTop - ed.scrollY).toFloat())
            SelectionKit.localToSc(ed, sc).mapRect(pr)
            if (has) r.union(pr) else { r.set(pr); has = true }
        }
        part(ends.a, ends.ao, ends.a.length()); part(ends.b, 0, ends.bo)
        if (!has) { r.set(0f, 0f, sc.width.toFloat(), 0f); has = true }
        // rentang lebih tinggi dari layar: menu mengikuti bagian yang terlihat
        r.top = r.top.coerceIn(0f, sc.height.toFloat()); r.bottom = r.bottom.coerceIn(r.top, sc.height.toFloat())
        val items = ArrayList<SelectionGlass.Item>()
        fun done() { SelectionGlass.hide(); SelectionKit.hide() }
        if (!secureMode) {
            items.add(SelectionGlass.Item("Potong", { done(); spanCut() }, R.drawable.ic_cut))
            items.add(SelectionGlass.Item("Salin", {
                if (spanCopy()) { val e = spanEnds(); clearSpan(); done(); e?.let { focusEditor(it.b, it.bo) } }
            }, R.drawable.ic_copy))
        }
        if (GlassMenus.canPaste(this)) items.add(SelectionGlass.Item("Tempel", { done(); spanPaste() }, R.drawable.ic_paste))
        items.add(SelectionGlass.Item("Komentar", { SelectionGlass.hide(); marks.addComment() }, R.drawable.ic_comment_add))
        if (canSelectMore(anchor)) items.add(SelectionGlass.Item("Pilih semua", { selectAllFrom(anchor) }, R.drawable.ic_full))
        SelectionGlass.reshow = { if (spanActive()) spanEnds()?.a?.let { showSpanMenu(it) } }
        SelectionGlass.showAt(anchor, sc, r, items)
    }

    private fun focusEnd() {
        ensureRendered()
        val last = doc.body.lastOrNull()
        if (last !is EPara) {
            command { val np = EPara.blank(-1, ParaFmt()); doc.body.add(np); pageBox.addView(paraRow(np, Owner(doc.body, pageBox, null, null, null)).root) }
            rows[doc.body.last() as EPara]?.editor?.let { focusEditor(it, 0) }
        } else rows[last]?.editor?.let { focusEditor(it, it.length()) }
    }

    fun onSel(e: ParaEdit) {
        if (current !== e) pending = null
        current = e
        pending?.let { if (it.editor !== e || it.pos != e.selectionStart || e.selectionEnd != e.selectionStart) pending = null }
        updateTableTab()
        refreshTools()
        autoZoomForEdit()
    }

    /** Zoom saat mengedit: teks yang diketuk diperbesar ke 200% (bila sedang lebih kecil), berpusat di titik ketukan. */
    private val editZoom = 2.0f

    internal val zoomMoving: Boolean get() = ::zoomFrame.isInitialized && zoomFrame.moving

    private fun autoZoomForEdit() {
        val sc = scroll as? EditorScroll ?: return
        if (!::zoomFrame.isInitialized) return
        if (android.os.SystemClock.uptimeMillis() - sc.tapAt > 500) return      // hanya karena diketuk, bukan kursor dipindah kode
        if (zoomFrame.zoom >= editZoom - 0.01f) return
        // sedang memilih teks (ketuk-ganda / tarik pegangan): jangan zoom — seleksi & menunya akan hilang
        cur()?.let { if (it.selectionStart != it.selectionEnd) { sc.tapAtConsumed(); return } }
        sc.tapAtConsumed()
        zoomFrame.animateZoomTo(editZoom, sc.tapX, sc.tapY)
    }

    private fun updateTableTab() {
        val inTable = cur()?.let { owners[it.para]?.table } != null
        if (inTable != tableTabShown) {
            tableTabShown = inTable
            tabViews[4].visibility = if (inTable) View.VISIBLE else View.GONE
            if (!inTable && tab == 4) showTab(if (st.isKop) TAB_KOP else 0)
        }
    }

    /** Format karakter efektif (gaya + langsung) di posisi kursor/seleksi. */
    private fun curFmt(): CharFmt = fmtMemo ?: curFmtCompute().also { if (refreshing()) fmtMemo = it }
    private fun refreshing() = !refreshQueued && toolStatesRunning
    private var toolStatesRunning = false

    private fun curFmtCompute(): CharFmt {
        val e = cur() ?: return doc.runBase(ParaFmt())
        pending?.let { if (it.editor === e) return e.base.over(it.fmt) }
        val f = e.readFmts()
        val s = e.selectionStart.coerceAtLeast(0)
        // seleksi lintas paragraf: format karakter pertama rentang (kursor terlipat di awalnya)
        val idx = if (e.selectionEnd > s || span?.a === e.para) s else s - 1
        val direct = f.getOrNull(idx.coerceAtLeast(0)) ?: if (f.isEmpty()) CharFmt.EMPTY else f[0]
        return e.base.over(direct)
    }

    private fun curAlign(): Int = cur()?.let { doc.effPara(it.para.pf).align ?: 0 } ?: 0

    private fun curList(): Int {
        val e = cur() ?: return 0
        val id = doc.effPara(e.para.pf).numId ?: return 0
        if (id <= 0) return 0
        return if (doc.isBulletList(id)) 1 else 2
    }

    // =========================================================================================
    // Riwayat (urungkan / ulangi)
    // =========================================================================================

    /** Salin isi editor ke model — hanya editor yang benar-benar berubah (dokumen ratusan paragraf tetap ringan). */
    internal fun syncAll() { for (r in rows.values) if (r.editor.dirty) r.editor.sync() }

    private fun snapshot(): Snap {
        syncAll()
        val all = doc.allParas()
        val c = cur()
        // salinan BEKU berbagi-isi: blok yang tidak berubah sejak titik urungkan sebelumnya dipakai ulang
        return Snap(doc.body.map { it.freeze() }, doc.page, c?.let { all.indexOf(it.para) } ?: -1, c?.selectionStart ?: 0, doc.comments, doc.notes, if (st.isKop) null else kop.snap(), book.flat)
    }

    private fun pushUndo(): Snap {
        val s = snapshot()
        undo.addLast(s)
        while (undo.size > 60) undo.removeFirst()
        redo.clear()
        markDirty()
        updateUndoButtons()
        return s
    }

    /** Jalankan perubahan sebagai satu langkah yang bisa diurungkan. */
    internal fun command(block: () -> Unit) {
        unpick()
        if (!keepSpan) clearSpan()
        ensureRendered()
        typing = false
        handler.removeCallbacks(endTyping)
        val was = pushUndo()
        inCommand = true
        try { block(); revs.stamp(was.body) } finally { inCommand = false }
        if (book.trackingForced && !st.isKop && revs.untraced(was)) {
            undo.removeLastOrNull(); restore(was); updateUndoButtons()
            toast("Pemilik dokumen ini hanya menerima ubahan yang terlacak. Ubahan tadi tidak bisa dilacak, jadi dibatalkan."); return
        }
        refreshLists()
        refreshTools()
        scheduleStatus()
        if (tracks || revs.any) revs.refreshSoon()
    }

    fun beforeEdit(e: ParaEdit) {
        if (inCommand) return
        if (!typing) { pushUndo(); typing = true }
        handler.removeCallbacks(endTyping)
        handler.postDelayed(endTyping, 1200)
    }

    fun afterEdit(e: ParaEdit) {
        if (st.isKop) seatPics(e.para) else toc.edited(e.para)
        if (tracks || e.revised || revs.any) revs.refreshSoon()
        markDirty()
        scheduleStatus()
        refreshTools()
    }

    private fun scheduleStatus() { handler.removeCallbacks(statusTick); handler.postDelayed(statusTick, 500) }

    private fun restore(s: Snap) {
        unpick()
        clearSpan()
        doc.comments = s.comments; doc.notes = s.notes; if (!st.isKop) book.flat = s.flat
        s.kop?.let(kop::restore)
        if (!st.isKop) toc.poke()
        if (restoreInPlace(s)) { marks.refresh(); revs.refresh(); return }
        doc.body.clear(); doc.body.addAll(s.body.map { it.deepCopy() }); doc.page = s.page
        if (!st.isKop) applyPageLook()
        val focus = doc.allParas().getOrNull(s.focusIdx)
        renderAll(focus, s.focusPos)
    }

    /**
     * Urungkan DI TEMPAT bila susunan dokumen sama (kasus paling umum: mengurungkan ketikan/format): hanya paragraf yang
     * berbeda yang diikat ulang. Dulu setiap urungkan membangun ulang seluruh dokumen.
     */
    private fun restoreInPlace(s: Snap): Boolean {
        if (s.page != doc.page) return false
        val live = doc.body
        if (live.size != s.body.size) return false
        val pairs = ArrayList<Pair<EPara, EPara>>(); val tocs = ArrayList<Pair<EToc, EToc>>()
        for (i in live.indices) {
            val f = s.body[i]; val l = live[i]
            if (f.src !== l) return false
            when (f) {
                is EPara -> pairs.add(l as EPara to f)
                is ETable -> {
                    val lt = l as ETable
                    if (lt.grid != f.grid || lt.rows.size != f.rows.size) return false
                    for (ri in f.rows.indices) {
                        val fr = f.rows[ri]; val lr = lt.rows[ri]
                        if (fr.ins != lr.ins || fr.del != lr.del) return false
                        if (fr.cells.size != lr.cells.size) return false
                        for (ci in fr.cells.indices) {
                            val fc = fr.cells[ci]; val lc = lr.cells[ci]
                            if (fc.paras.size != lc.paras.size || fc.ins != lc.ins || fc.del != lc.del) return false
                            for (pi in fc.paras.indices) { if (fc.paras[pi].src !== lc.paras[pi]) return false; pairs.add(lc.paras[pi] to fc.paras[pi]) }
                        }
                    }
                }
                is EImage -> if ((l as EImage).widthFrac != f.widthFrac) return false
                is EBreak -> {}
                is EToc -> tocs.add(l as EToc to f)
            }
        }
        for ((l, f) in pairs) if (l.pageBreak != f.pageBreak || l.breakAfter != f.breakAfter || l.hasObject != f.hasObject || l.locked != f.locked) return false
        ensureRendered()
        var listsChanged = false
        for ((l, f) in pairs) {
            if (l.sameAs(f)) continue
            val pfChanged = l.pf != f.pf; val brkChanged = l.brkIns != f.brkIns || l.brkDel != f.brkDel
            val imgChanged = l.images.size != f.images.size || l.images.indices.any { l.images[it] !== f.images[it] }
            l.text = f.text; l.fmts = f.fmts; l.pf = f.pf; l.tpl = f.tpl; l.points = f.points; l.marks = f.marks; l.trace(f)
            if (imgChanged) l.images = ArrayList(f.images)
            if (pfChanged) listsChanged = true
            val r = rows[l] ?: continue
            if (pfChanged || brkChanged) applyParaLook(l, relayout = false)
            r.editor.bind(l)
            if (imgChanged) renderParaImages(l)
        }
        if (listsChanged) refreshLists()
        for ((l, f) in tocs) toc.put(l, f)
        val focus = doc.allParas().getOrNull(s.focusIdx)
        focus?.let { p -> rows[p]?.editor?.let { e -> pageBox.post { focusEditor(e, s.focusPos.coerceIn(0, e.length())) } } }
        refreshTools(); scheduleStatus()
        return true
    }

    private fun doUndo() {
        val s = undo.removeLastOrNull() ?: run { toast("Tidak ada yang bisa diurungkan"); return }
        typing = false
        redo.addLast(snapshot())
        restore(s)
        markDirty(); updateUndoButtons()
    }

    private fun doRedo() {
        val s = redo.removeLastOrNull() ?: run { toast("Tidak ada yang bisa diulangi"); return }
        typing = false
        undo.addLast(snapshot())
        restore(s)
        markDirty(); updateUndoButtons()
    }

    private val fadeTo = java.util.IdentityHashMap<View, Float>()
    private fun updateUndoButtons() {
        if (!::undoBtn.isInitialized) return
        fun fade(v: View, a: Float) {
            // dibandingkan dengan tujuannya, bukan yang sedang tampil: dua perubahan beruntun tidak saling mendahului
            if (fadeTo.put(v, a) == a) return
            if (Motion.on()) v.animate().alpha(a).setStartDelay(0).setDuration(Motion.MED).setInterpolator(Motion.STANDARD).start() else v.alpha = a
        }
        fade(undoBtn, if (undo.isEmpty()) 0.35f else 1f)
        fade(redoBtn, if (redo.isEmpty()) 0.35f else 1f)
    }

    private fun markDirty() {
        val was = dirty
        rv.edit()
        if (!was) setStatus("Ada perubahan", C.AMBER_FILL)
        updateUndoButtons()
    }

    // =========================================================================================
    // Format karakter
    // =========================================================================================

    /** Rentang yang dikenai format: seleksi, atau kata di posisi kursor; null = format tertunda. */
    internal fun targetRange(e: ParaEdit): IntRange? {
        val s = e.selectionStart; val en = e.selectionEnd
        if (s < 0) return null
        if (en > s) return s until en
        val t = e.text?.toString().orEmpty()
        fun isW(i: Int) = i in t.indices && (t[i].isLetterOrDigit() || t[i] == '\'' || t[i] == '-')
        if (!(isW(s - 1) && isW(s))) return null
        var a = s; while (isW(a - 1)) a--
        var b = s; while (isW(b)) b++
        return a until b
    }

    private fun applyChar(transform: (CharFmt) -> CharFmt) {
        span?.let { s ->
            // seleksi lintas paragraf: format diterapkan ke bagian tiap paragraf, seleksi tetap
            keepSpan = true
            try {
                command {
                    forSpan(s) { p, from, to, _ ->
                        val ed = rows[p]?.editor ?: return@forSpan
                        val f = ed.readFmts()
                        for (k in from until min(to, f.size)) f[k] = clean(ed, transform(f[k]))
                        ed.setFmts(f)
                        ed.relayout()
                    }
                }
            } finally { keepSpan = false }
            paintSpan()
            return
        }
        val e = cur() ?: run { toast("Ketuk dulu teks yang ingin diubah"); return }
        val r = targetRange(e)
        if (r == null) {
            val base = pending?.takeIf { it.editor === e }?.fmt ?: e.readFmts().let { f ->
                val i = e.selectionStart - 1
                if (i >= 0 && i < f.size) { if (f[i].link != null || f[i].note != null) MarkRules.plainLook(f, i + 1, i + 1, marks.linkLook) else f[i].look } else f.firstOrNull()?.look ?: CharFmt.EMPTY
            }
            pending = Pending(e, e.selectionStart, clean(e, transform(base)))
            return
        }
        command {
            val f = e.readFmts()
            for (k in r) if (k < f.size) f[k] = clean(e, transform(f[k]))
            e.setFmts(f)
            e.relayout()
        }
    }

    /** Nilai yang sama dengan gaya paragraf dijadikan "ikut gaya" (null) agar berkas tetap bersih. */
    private fun clean(e: ParaEdit, f: CharFmt): CharFmt {
        val b = e.base
        return f.copy(
            b = f.b.takeIf { it != b.b }, i = f.i.takeIf { it != b.i }, u = f.u.takeIf { it != b.u }, s = f.s.takeIf { it != b.s },
            color = f.color.takeIf { it != b.color }, bg = f.bg.takeIf { it != b.bg }, sz = f.sz.takeIf { it != b.sz },
            font = f.font.takeIf { it != b.font }, va = f.va.takeIf { it != b.va }
        )
    }

    private fun toggle(set: (CharFmt, Boolean) -> CharFmt) {
        val e = cur() ?: return
        val now = curFmt()
        val probe = set(CharFmt.EMPTY, true)
        val on = when {
            probe.b != null -> now.b != true
            probe.i != null -> now.i != true
            probe.u != null -> now.u != true
            else -> now.s != true
        }
        applyChar { set(e.base.over(it), on) }
    }

    private fun toggleVa(v: Int) {
        val e = cur() ?: return
        val now = curFmt().va ?: 0
        applyChar { e.base.over(it).copy(va = if (now == v) 0 else v) }
    }

    private fun growFont(dir: Int) {
        val e = cur() ?: return
        applyChar { f ->
            val sz = e.base.over(f).sz ?: 22
            val pts = SIZES.map { it * 2 }
            val next = if (dir > 0) pts.firstOrNull { it > sz } ?: (sz + 4) else pts.lastOrNull { it < sz } ?: max(2, sz - 2)
            e.base.over(f).copy(sz = next)
        }
    }

    private fun clearFormat() {
        val e = cur() ?: return
        val r = targetRange(e) ?: run { pending = Pending(e, e.selectionStart, CharFmt.EMPTY); return }
        command {
            val f = e.readFmts()
            for (k in r) if (k < f.size) f[k] = CharFmt.EMPTY.marked(f[k]).let { if (it.link != null) MarkRules.linked(it, it.link, marks.linkLook) else if (it.note != null) it.copy(va = 1) else it }
            e.setFmts(f); e.relayout()
        }
    }

    private fun pickFont() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_note, C.ACCENT, C.BLUE_BG, "Pilih Font", "Berlaku untuk teks terpilih atau kata di kursor", dismiss)
        val list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        val docFonts = doc.allParas().flatMap { p -> p.fmts.mapNotNull { it.font } }.toSet()
        val now = curFmt().font
        (listOfNotNull(now) + FONTS + docFonts).distinct().forEach { name ->
            list.add(tv(name, 17f, C.TEXT).apply {
                typeface = DocFonts.get(name, false, false)
                setPadding(dp(12), dp(11), dp(12), dp(11))
                background = if (name == now) shape(C.BLUE_BG, 10) else null
                setOnClickListener { dismiss(); val e = cur(); applyChar { (e?.base ?: CharFmt()).over(it).copy(font = name) }; refreshTools() }
            })
        }
        body.add(list)
    }

    private fun pickSize() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_note, C.ACCENT, C.BLUE_BG, "Ukuran Huruf", "Dalam poin (pt), seperti di Word", dismiss)
        val now = curFmt().sz ?: 22
        body.add(chipGrid(SIZES.map { "$it" }, SIZES.indexOfFirst { it * 2 == now }, 5) { i ->
            dismiss(); val e = cur(); applyChar { (e?.base ?: CharFmt()).over(it).copy(sz = SIZES[i] * 2) }; refreshTools()
        })
    }

    private fun pickColor() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_spark, C.ACCENT, C.BLUE_BG, "Warna Teks", "Pilih warna untuk teks terpilih", dismiss)
        body.add(swatches(listOf<Int?>(null) + TEXT_COLORS, "Otomatis") { c ->
            dismiss(); val e = cur(); applyChar { (e?.base ?: CharFmt()).over(it).copy(color = c ?: CharFmt.AUTO) }; refreshTools()
        })
    }

    private fun pickHighlight() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_spark, C.ACCENT, C.BLUE_BG, "Warna Stabilo", "Tandai teks seperti spidol stabilo", dismiss)
        body.add(swatches(listOf<Int?>(null) + HIGHLIGHTS.map { Fmt.HIGHLIGHT.getValue(it) }, "Tanpa stabilo") { c ->
            dismiss(); val e = cur(); applyChar { (e?.base ?: CharFmt()).over(it).copy(bg = c ?: CharFmt.NONE) }; refreshTools()
        })
    }

    private fun swatches(colors: List<Int?>, nullLabel: String, onPick: (Int?) -> Unit): View {
        val grid = vbox().apply { setPadding(dp(18), dp(4), dp(18), dp(24)) }
        var row: LinearLayout? = null
        colors.forEachIndexed { i, c ->
            if (i % 5 == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; grid.add(row!!, top = 8) }
            val v = if (c == null) tv(nullLabel, 11f, C.TEXT, true).apply {
                gravity = Gravity.CENTER; background = shape(C.SURFACE, 10, C.LINE_STRONG, 1)
            } else View(this).apply { background = shape(c, 10, 0x22000000, 1) }
            v.setOnClickListener { onPick(c) }
            row!!.add(v, w = 0, h = dp(44), weight = 1f, side = 4)
        }
        val rest = (5 - colors.size % 5) % 5
        repeat(rest) { row?.add(View(this), w = 0, h = dp(44), weight = 1f, side = 4) }
        return grid
    }

    private fun chipGrid(items: List<String>, selected: Int, perRow: Int, onPick: (Int) -> Unit): View {
        val grid = vbox().apply { setPadding(dp(16), dp(4), dp(16), dp(22)) }
        var row: LinearLayout? = null
        items.forEachIndexed { i, s ->
            if (i % perRow == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; grid.add(row!!, top = 8) }
            row!!.add(tv(s, 14f, if (i == selected) C.ON_PRIMARY else C.TEXT, true).apply {
                gravity = Gravity.CENTER
                background = shape(if (i == selected) C.ACCENT else C.SURFACE2, 10)
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener { onPick(i) }
            }, w = 0, weight = 1f, side = 3)
        }
        val rest = (perRow - items.size % perRow) % perRow
        repeat(rest) { row?.add(View(this), w = 0, weight = 1f, side = 3) }
        return grid
    }

    // =========================================================================================
    // Format paragraf
    // =========================================================================================

    private fun updatePara(e: ParaEdit, change: (ParaFmt) -> ParaFmt) {
        command {
            e.sync()
            e.para.pf = change(e.para.pf)
            applyParaLook(e.para)
            renderParaImages(e.para)
        }
    }

    private fun setAlign(a: Int) {
        val e = cur() ?: return
        updatePara(e) { it.copy(align = if (doc.styles.paraBase(it.style).align == a) null else a) }
    }

    private fun toggleList(bullet: Boolean) {
        val e = cur() ?: return
        val curKind = curList()
        updatePara(e) { pf ->
            val styleNum = doc.styles.paraBase(pf.style).numId
            if ((bullet && curKind == 1) || (!bullet && curKind == 2)) {
                pf.copy(numId = if (styleNum != null && styleNum > 0) 0 else null, ilvl = null)
            } else pf.copy(numId = doc.numIdFor(bullet), ilvl = pf.ilvl ?: 0, left = null, firstLine = null)
        }
    }

    private fun indent(dir: Int) {
        val e = cur() ?: return
        val eff = doc.effPara(e.para.pf)
        if ((eff.numId ?: 0) > 0) {
            updatePara(e) { it.copy(numId = eff.numId, ilvl = ((eff.ilvl ?: 0) + dir).coerceIn(0, 8)) }
            return
        }
        updatePara(e) { it.copy(left = ((eff.left ?: 0) + dir * 720).coerceIn(0, 720 * 8)) }
    }

    private fun pickStyle() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_note, C.ACCENT, C.BLUE_BG, "Gaya Paragraf", "Judul otomatis masuk ke navigasi & daftar isi Word", dismiss)
        val list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        val curName = doc.styles.name(cur()?.para?.pf?.style)
        for (s in StdStyle.entries) {
            val id = doc.styles.byName(s.wordName)
            val f = if (id != null) doc.styles.runBase(id) else when (s) {
                StdStyle.TITLE -> CharFmt(sz = 52, color = 0xFF17365D.toInt())
                StdStyle.SUBTITLE -> CharFmt(i = true, sz = 26, color = 0xFF5A5A5A.toInt())
                StdStyle.H1 -> CharFmt(b = true, sz = 32, color = 0xFF2F5496.toInt())
                StdStyle.H2 -> CharFmt(b = true, sz = 26, color = 0xFF2F5496.toInt())
                StdStyle.H3 -> CharFmt(b = true, sz = 24, color = 0xFF1F3763.toInt())
                StdStyle.QUOTE -> CharFmt(i = true, color = 0xFF404040.toInt())
                StdStyle.NORMAL -> doc.runBase(ParaFmt())
            }
            val sel = curName.equals(s.wordName, true)
            list.add(tv(s.label, ((f.sz ?: 22) / 2f * 1.1f).coerceIn(13f, 26f), (f.color ?: Color.BLACK).let { if (it == CharFmt.AUTO) Color.BLACK else it }).apply {
                typeface = DocFonts.get(f.font, f.b == true, f.i == true)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = if (sel) shape(Color.WHITE, 10, C.PRIMARY, 2) else shape(Color.WHITE, 10) // "kertas" putih: warna asli gaya tetap terbaca di tema gelap
                setOnClickListener {
                    dismiss()
                    val e = cur() ?: return@setOnClickListener
                    val sid = doc.styleId(s)
                    updatePara(e) { it.copy(style = sid) }
                }
            }, top = 6)
        }
        body.add(list)
    }

    private fun applyToParas(all: Boolean, change: (ParaFmt) -> ParaFmt) {
        val e = cur()
        command {
            syncAll()
            val targets = if (all || e == null) doc.allParas() else listOf(e.para)
            targets.forEach { p -> p.pf = change(p.pf); applyParaLook(p) }
        }
    }

    private fun pickLineSpacing() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_tune, C.ACCENT, C.BLUE_BG, "Spasi Baris", "Jarak antarbaris dalam paragraf", dismiss)
        val vals = listOf(1.0f, 1.15f, 1.5f, 2.0f, 2.5f, 3.0f)
        val now = cur()?.let { doc.effPara(it.para.pf) }?.let { if (it.lineRule == null || it.lineRule == "auto") (it.line ?: 240) / 240f else -1f } ?: 1f
        val all = CheckBox(this).apply { text = "Terapkan ke seluruh dokumen"; setTextColor(C.TEXT) }
        body.add(chipGrid(vals.map { "%.2f".format(Locale("id"), it).trimEnd('0').trimEnd(',') }, vals.indexOfFirst { kotlin.math.abs(it - now) < 0.02f }, 3) { i ->
            dismiss(); applyToParas(all.isChecked) { it.copy(line = (vals[i] * 240).roundToInt(), lineRule = "auto") }
        })
        body.add(all, side = 18)
        body.add(View(this), h = dp(16))
    }

    private fun pickParaSpacing() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_tune, C.ACCENT, C.BLUE_BG, "Spasi Paragraf", "Jarak sebelum & sesudah paragraf", dismiss)
        val opts = listOf(0, 6, 8, 12, 18, 24)
        val all = CheckBox(this).apply { text = "Terapkan ke seluruh dokumen"; setTextColor(C.TEXT) }
        val eff = cur()?.let { doc.effPara(it.para.pf) }
        body.add(tv("Sebelum paragraf (pt)", 13f, C.TEXT, true), side = 18)
        body.add(chipGrid(opts.map { "$it" }, opts.indexOf((eff?.before ?: 0) / 20), 6) { i ->
            dismiss(); applyToParas(all.isChecked) { it.copy(before = opts[i] * 20) }
        })
        body.add(tv("Sesudah paragraf (pt)", 13f, C.TEXT, true), side = 18)
        body.add(chipGrid(opts.map { "$it" }, opts.indexOf((eff?.after ?: 0) / 20), 6) { i ->
            dismiss(); applyToParas(all.isChecked) { it.copy(after = opts[i] * 20) }
        })
        body.add(all, side = 18)
        body.add(View(this), h = dp(16))
    }

    private fun pickIndent() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_tune, C.ACCENT, C.BLUE_BG, "Inden Paragraf", "Jarak teks dari margin kiri", dismiss)
        val e = cur()
        val eff = e?.let { doc.effPara(it.para.pf) }
        val leftOpts = listOf(0, 1, 2, 3, 4)
        body.add(tv("Inden kiri (cm)", 13f, C.TEXT, true), side = 18)
        body.add(chipGrid(leftOpts.map { "$it" }, leftOpts.indexOf(((eff?.left ?: 0) / 567f).roundToInt()), 5) { i ->
            dismiss(); e?.let { ed -> updatePara(ed) { it.copy(left = leftOpts[i] * 567) } }
        })
        body.add(tv("Baris pertama", 13f, C.TEXT, true), side = 18)
        val firstOpts = listOf("Tidak ada" to 0, "Menjorok 1,25 cm" to 709, "Gantung 1,25 cm" to -709)
        body.add(chipGrid(firstOpts.map { it.first }, firstOpts.indexOfFirst { it.second == (eff?.firstLine ?: 0) }, 3) { i ->
            dismiss(); e?.let { ed -> updatePara(ed) { it.copy(firstLine = firstOpts[i].second) } }
        })
        body.add(View(this), h = dp(16))
    }

    // =========================================================================================
    // Struktur: Enter, Backspace, sisip blok
    // =========================================================================================

    /** Paragraf baru setelah [p] meniru formatnya (judul -> Normal, seperti Word). */
    private fun nextPf(p: EPara, atEnd: Boolean): ParaFmt =
        (if (atEnd && doc.styles.headingLevel(p.pf.style) > 0) ParaFmt() else if (atEnd && p.pf.outline != null) p.pf.copy(outline = null) else p.pf).let { if (it.newPage == true) it.copy(newPage = null) else it }

    /** [spanDelete] selama perubahan dilacak: isinya dicoret, dan hanya tambahan milik sendiri yang benar-benar hilang. */
    private fun strikeSpan(o: Owner, i: Int, j: Int, s: Span) = command {
        syncAll(); val me = revs.me(); val joins = HashSet<EPara>(); var at = s.ao; val touched = HashSet<EPara>(); val gone = HashSet<EPara>()
        settling {
        val tables = HashSet<ETable>()
        for (b in o.list.subList(i, j + 1).toList()) when (b) {
            is EPara -> {
                touched.add(b)
                val n = b.text.length; val x = if (b === s.a) s.ao.coerceIn(0, n) else 0; val z = if (b === s.b) s.bo.coerceIn(x, n) else n; val sb = StringBuilder(b.text.substring(0, x)); val f = ArrayList(b.fmts.toList().subList(0, x))
                for (q in x until z) RevRules.strike(b.fmts[q], me)?.let { sb.append(b.text[q]); f.add(it) }
                if (b === s.a) at = x
                for (q in z until n) { sb.append(b.text[q]); f.add(b.fmts[q]) }
                b.text = sb.toString(); b.fmts = f.toTypedArray()
                // gambar di bawah teksnya ikut hanya bila seluruh paragrafnya tersapu
                if (b !== s.a && b !== s.b && b.images.isNotEmpty()) b.images = ArrayList(b.images.mapNotNull { im -> if (me.by(im.ins)) null else im.tracked(im.ins, im.del ?: me) })
                if (b.pageBreak && b !== s.a || b.breakAfter && b !== s.b) { if (!me.by(b.brkIns)) { if (b.brkDel == null) b.brkDel = me } else { if (b !== s.a) b.pageBreak = false; if (b !== s.b) b.breakAfter = false; if (!b.pageBreak && !b.breakAfter) b.brkIns = null } }
                if (b !== s.b) { if (b.markDel == null) { if (me.by(b.markIns)) joins.add(b) else b.markDel = me } }
            }
            is ETable -> { tables.add(b); b.rows.removeAll { r -> me.by(r.ins).also { x -> if (x) r.cells.forEach { gone.addAll(it.paras) } } }; for (r in b.rows) if (r.del == null) r.del = me; if (b.rows.isEmpty()) o.list.remove(b) }
            is EImage, is EBreak -> { val k = o.list.indexOf(b); val n = strike(b, me); if (n == null) o.list.removeAt(k) else o.list[k] = n }
            is EToc -> {}
        }
        if (joins.isNotEmpty()) Revs.join(o.list, joins, touched, gone)
        Revs.Done(touched - gone, gone, tables)
        }
        val to = if (s.a in gone) o.list.getOrNull(i) as? EPara else s.a; to?.let { rows[it]?.editor }?.let { ed -> current = ed; focusEditor(ed, if (to === s.a) at.coerceAtMost(ed.length()) else 0) }
    }

    /**
     * [go] mengubah isi modelnya langsung; sesudahnya halamannya disamakan, hanya di tempat yang berubah: blok yang hilang
     * dilepas, yang diganti dan tabel yang susunannya berubah dibuat ulang, dan paragraf yang isinya berubah diikat ulang.
     */
    internal fun settling(go: () -> Revs.Done) {
        ensureRendered(); val was = java.util.IdentityHashMap<EBlock, View>(); doc.body.forEachIndexed { i, b -> pageBox.getChildAt(i)?.let { was[b] = it } }
        val cells = HashMap<EBlock, List<EPara>>(); for (b in doc.body) if (b is ETable) cells[b] = parasOf(b)
        val d = go(); val now = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<EBlock, Boolean>()); now.addAll(doc.body)
        for ((b, v) in was) if (b !in now && b !is EPara) { pageBox.removeView(v); cells[b]?.forEach { forget(it) } }
        for (p in d.gone) { val r = forget(p) ?: continue; (r.root.parent as? ViewGroup)?.removeView(r.root) }
        val root = Owner(doc.body, pageBox, null, null, null); doc.body.forEachIndexed { i, b -> if (b !in was) pageBox.addView(blockView(b, root), i) }
        for (t in d.tables) if (t in now) rerenderBlock(t, cells[t].orEmpty())
        for (p in d.touched) { val r = rows[p] ?: continue; applyParaLook(p, relayout = false); r.editor.bind(p); renderParaImages(p) }
        if (doc.body.none { it is EPara }) { val np = EPara.blank(-1, ParaFmt()); doc.body.add(np); pageBox.addView(paraRow(np, Owner(doc.body, pageBox, null, null, null)).root) }
        if (current?.let { rows[it.para]?.editor !== it } == true) current = null
    }
    /** Tampilan coretan berganti: semua paragraf yang memuat perubahan digambar ulang. */
    internal fun restyleAll() {
        ensureRendered(); val f = cur(); val at = f?.selectionStart ?: -1
        if (!st.isKop) for ((b, _) in homeBlocks) rerenderBlock(b, if (b is ETable) parasOf(b) else emptyList())
        for ((p, r) in home.rows) { if (p.brkIns != null || p.brkDel != null) applyParaLook(p); if (p.images.any { it.ins != null || it.del != null }) renderParaImages(p) }
        f?.para?.let { rows[it]?.editor }?.let { if (it !== f && at >= 0) focusEditor(it, at.coerceAtMost(it.length())) }
        for (r in home.rows.values) if (r.editor.revised) { val e = r.editor; val c = e.selectionStart; val was = e.dirty; e.setFmts(e.readFmts()); e.relayout(); e.dirty = was; if (e.isFocused && c in 0..e.length()) e.setSelection(c) } else if (r.editor.para.let { it.markIns != null || it.markDel != null }) r.editor.invalidate()
        kop.reflow(); updateStatus()
    }
    internal val homeBox: PagedBox? get() = if (::home.isInitialized) home.box else null
    internal val homeRows: Map<EPara, ParaRow> get() = home.rows
    /** Tabel, gambar, dan pemisah halaman yang memuat tanda perubahan, beserta tampilannya. */
    internal val homeBlocks: List<Pair<EBlock, View>> get() = home.doc.body.mapIndexedNotNull { i, b -> if (revs.traced(b)) home.box.getChildAt(i)?.let { b to it } else null }
    internal fun hasRow(p: EPara) = rows[p] != null
    /** Ketikan yang sedang berlangsung ditutup menjadi satu langkah urungkan. */
    internal fun endTypingNow() { handler.removeCallbacks(endTyping); typing = false }
    internal val lowBar: View? get() = glass?.bottomBar
    /** Tinggi bilah bawah yang menutupi area tulis. */
    internal fun lowInset(): Int = lowBar?.let { if (it.visibility == View.VISIBLE) it.height else 0 } ?: 0

    fun splitAtNewlines(e: ParaEdit, start: Int, count: Int) {
        ensureRendered()
        val p = e.para
        val owner = owners[p] ?: return
        if (owner.cell?.locked == true) return // sel bertabel bersarang: biarkan sebagai baris baru
        e.sync()
        val t = p.text
        val nl = (start until min(t.length, start + count)).filter { t[it] == '\n' }
        if (nl.isEmpty()) return
        // Enter pada butir daftar kosong -> keluar dari daftar
        if (nl.size == 1 && t.length == 1 && (doc.effPara(p.pf).numId ?: 0) > 0) {
            e.suppress = true; e.text?.clear(); e.suppress = false
            p.text = ""; p.fmts = emptyArray()
            val styleNum = doc.styles.paraBase(p.pf.style).numId
            p.pf = p.pf.copy(numId = if (styleNum != null && styleNum > 0) 0 else null, ilvl = null)
            applyParaLook(p); refreshLists(); refreshTools()
            return
        }
        val pieces = ArrayList<Pair<String, Array<CharFmt>>>()
        var from = 0
        for (k in nl + t.length) {
            pieces.add(t.substring(from, k) to p.fmts.copyOfRange(from, k))
            from = k + 1
        }
        // paragraf ini memegang ganti halaman atau akhir bagian: keduanya harus tetap sesudah teks yang paling bawah
        if (p.breakAfter || p.locked) { splitAbove(e, p, owner, pieces); return }
        val (firstText, firstFmts) = pieces[0]
        p.text = firstText; p.fmts = firstFmts
        applyParaLook(p, relayout = false)
        e.bind(p)
        val at = owner.list.indexOf(p); var idx = at
        var last: EPara = p
        val tpl = if (p.origin >= 0) p.origin else p.tpl
        for (k in 1 until pieces.size) {
            val (pt, pfm) = pieces[k]
            val np = EPara(-1, pt, pfm, nextPf(p, k == pieces.size - 1 && pt.isEmpty()), tpl)
            idx++
            owner.list.add(idx, np)
            owner.box.addView(paraRow(np, owner).root, idx)
            last = np
        }
        // batas-batas yang baru ditandai; batas lamanya kini milik potongan terakhir
        if (revs.on || p.markIns != null || p.markDel != null) { last.markIns = p.markIns; last.markDel = p.markDel; val me = if (revs.on) revs.me() else null; for (k in at until idx) (owner.list[k] as? EPara)?.let { it.markIns = me; it.markDel = null } }
        // Enter di awal teks: penanda tujuan (daftar isi, tautan) ikut teksnya, tidak tertinggal di baris kosong di atasnya
        if (firstText.isBlank() && (p.marks.isNotEmpty() || p.points.isNotEmpty())) (at + 1..idx).firstNotNullOfOrNull { k -> (owner.list[k] as? EPara)?.takeIf { it.text.isNotBlank() } }?.let { q ->
            q.marks = p.marks; q.points = p.points; p.marks = emptyList(); p.points = emptyList()
        }
        refreshLists()
        rows[last]?.editor?.let { ed ->
            // Format karakter berlanjut ke paragraf baru
            if (last.text.isEmpty()) {
                val keep = if (firstFmts.isEmpty()) CharFmt.EMPTY else MarkRules.plainLook(firstFmts, firstFmts.size, firstFmts.size, marks.linkLook)
                ed.setFmts(emptyArray(), keep)
            }
            focusEditor(ed, 0)
        }
        // alamat yang diakhiri Enter juga menjadi tautan
        marks.typedSpace(e, e.length())
        scheduleStatus()
    }

    /** Seperti [splitAtNewlines], tetapi [p] menjadi potongan terakhir dan potongan sebelumnya paragraf baru di atasnya. */
    private fun splitAbove(e: ParaEdit, p: EPara, owner: Owner, pieces: List<Pair<String, Array<CharFmt>>>) {
        val at = owner.list.indexOf(p); val tpl = if (p.origin >= 0) p.origin else p.tpl
        val new = pieces.dropLast(1).map { (t, f) -> EPara(-1, t, f, p.pf, tpl) }
        val (text, fmts) = pieces.last()
        // penanda tujuan & komentar tanpa sorotan tetap di teks yang ditinggalinya
        (new.firstOrNull { it.text.isNotBlank() })?.takeIf { text.isBlank() || pieces[0].first.isNotBlank() }?.let { q -> q.marks = p.marks; q.points = p.points; p.marks = emptyList(); p.points = emptyList() }
        if (p.pageBreak) { new[0].pageBreak = true; new[0].brkIns = p.brkIns; new[0].brkDel = p.brkDel; p.pageBreak = false; if (!p.breakAfter) { p.brkIns = null; p.brkDel = null } }
        p.pf = nextPf(p, text.isEmpty()); p.text = text; p.fmts = fmts
        if (revs.on) revs.me().let { me -> new.forEach { it.markIns = me } }
        new.forEachIndexed { k, n -> owner.list.add(at + k, n); owner.box.addView(paraRow(n, owner).root, at + k) }
        applyParaLook(p, relayout = false); e.bind(p)
        refreshLists()
        if (text.isEmpty()) new.last().fmts.let { f -> e.setFmts(emptyArray(), if (f.isEmpty()) CharFmt.EMPTY else MarkRules.plainLook(f, f.size, f.size, marks.linkLook)) }
        focusEditor(e, 0)
        rows[new.last()]?.editor?.let { marks.typedSpace(it, it.length()) }
        scheduleStatus()
    }

    fun backspaceAtStart(e: ParaEdit) {
        ensureRendered()
        val p = e.para
        val owner = owners[p] ?: return
        val eff = doc.effPara(p.pf)
        // seperti di Word: yang pertama dihapus adalah ganti halamannya, bukan batas paragrafnya
        val above = owner.list.getOrNull(owner.list.indexOf(p) - 1) as? EPara
        val lead = p.pageBreak && p.brkDel == null; val tail = above?.breakAfter == true && above.brkDel == null
        if (owner.cell == null && (lead && (revs.on || !(p.text.isEmpty() && e.length() == 0)) || tail || eff.newPage == true)) {
            val q = if (lead) p else if (tail) above else null; val mark = q != null && revs.on && !revs.me().by(q.brkIns)
            command {
                e.sync()
                if (mark) { q!!.brkDel = revs.me(); if (q !== p) applyParaLook(q) }
                else if (lead) { p.pageBreak = false; if (!p.breakAfter) p.brkIns = null } else if (tail) { above!!.breakAfter = false; if (!above.pageBreak) above.brkIns = null; applyParaLook(above) }
                else p.pf = p.pf.copy(newPage = if (doc.styles.paraBase(p.pf.style).newPage == true) false else null)
                applyParaLook(p); pageBox.requestLayout()
            }
            if (mark) struckToast("Ganti halaman") else removedToast("Ganti halaman"); return
        }
        if ((eff.numId ?: 0) > 0) {
            command {
                e.sync()
                val styleNum = doc.styles.paraBase(p.pf.style).numId
                p.pf = p.pf.copy(numId = if (styleNum != null && styleNum > 0) 0 else null, ilvl = null)
                applyParaLook(p)
            }
            return
        }
        if ((p.pf.left ?: 0) > 0 || (p.pf.firstLine ?: 0) > 0) {
            command { e.sync(); p.pf = p.pf.copy(left = null, firstLine = null); applyParaLook(p) }
            return
        }
        val i = owner.list.indexOf(p)
        if (i <= 0) return
        when (val prev = owner.list[i - 1]) {
            is EPara -> {
                if (owner.cell?.locked == true) return
                if (revs.on && !revs.me().by(prev.markIns)) {
                    // batas paragrafnya dicoret, isinya belum menyatu; kursor pindah ke seberangnya
                    if (prev.markDel == null) command { prev.markDel = revs.me(); rows[prev]?.editor?.invalidate() }
                    rows[prev]?.editor?.let { focusEditor(it, it.length()) }; return
                }
                // baris kosong di atasnya yang hilang, bukan paragraf ini: judul tetap judul (seperti di Word)
                if (textOf(prev).isEmpty() && prev.images.isEmpty() && !prev.hasObject && !prev.locked && owner.cell?.locked != true) {
                    command {
                        e.sync()
                        p.points = (prev.points + p.points).distinct(); p.marks = (prev.marks + p.marks).distinct()
                        owner.list.removeAt(i - 1); forget(prev)?.let { owner.box.removeView(it.root) }
                        focusEditor(e, 0)
                    }
                    if (prev.pageBreak) removedToast("Ganti halaman")
                    return
                }
                if (p.locked || p.images.isNotEmpty() || p.hasObject) {
                    rows[prev]?.editor?.let { focusEditor(it, it.length()) }; return
                }
                command {
                    e.sync(); rows[prev]?.editor?.sync()
                    val join = prev.text.length
                    prev.text += p.text
                    prev.fmts = prev.fmts + p.fmts
                    prev.points = (prev.points + p.points).distinct(); prev.marks = (prev.marks + p.marks).distinct()
                    prev.markIns = p.markIns; prev.markDel = p.markDel
                    if (p.breakAfter) { prev.breakAfter = true; prev.brkIns = p.brkIns; prev.brkDel = p.brkDel }
                    owner.list.removeAt(i)
                    forget(p)?.let { owner.box.removeView(it.root) }
                    rows[prev]?.editor?.let { ed -> applyParaLook(prev, relayout = false); ed.bind(prev); focusEditor(ed, join) }
                }
            }
            is EBreak, is EImage -> {
                val n = if (revs.on) strike(prev, revs.me()) else null
                // yang sudah dicoret dilewati: kursornya pindah ke paragraf di atasnya
                if (n === prev) (owner.list.subList(0, i - 1).lastOrNull { it is EPara } as? EPara)?.let { rows[it]?.editor }?.let { focusEditor(it, it.length()) }
                else if (n != null) drop(prev, owner, if (prev is EBreak) "Pemisah halaman" else "Gambar")
                else command { removeBlock(prev, owner) }
            }
            is EToc -> { e.clearFocus(); toc.menu(prev, prev.entries.lastIndex) }
            is ETable -> {
                val lastCellPara = prev.rows.lastOrNull()?.cells?.lastOrNull()?.paras?.lastOrNull()
                lastCellPara?.let { lp -> rows[lp]?.editor?.let { focusEditor(it, it.length()) } }
            }
        }
    }

    private fun removeBlock(b: EBlock, owner: Owner) {
        val i = owner.list.indexOf(b)
        if (i < 0) return
        owner.list.removeAt(i)
        owner.box.removeViewAt(i)
        if (owner.list.isEmpty() && owner.cell == null) {
            val np = EPara.blank(-1, ParaFmt()); owner.list.add(np); owner.box.addView(paraRow(np, owner).root)
        }
        refreshLists()
    }

    /** Blok [b] dihapus oleh [me]: tambahan miliknya sendiri hilang (null), selain itu hanya ditandai. */
    private fun strike(b: EBlock, me: Rev): EBlock? = when (b) {
        is EImage -> if (me.by(b.ins)) null else if (b.del != null) b else b.tracked(b.ins, me)
        is EBreak -> if (me.by(b.ins)) null else if (b.del != null) b else EBreak(b.ins, me)
        else -> null
    }
    /** Hapus gambar atau pemisah halaman [b]; selama perubahan dilacak bisa jadi hanya ditandai. */
    private fun drop(b: EBlock, owner: Owner, what: String) {
        val n = if (revs.on) strike(b, revs.me()) else null; if (n === b) return
        command { if (n == null) removeBlock(b, owner) else settling { val i = owner.list.indexOf(b); if (i >= 0) owner.list[i] = n; Revs.Done(emptySet(), emptySet()) } }
        if (n == null) removedToast(what) else struckToast(what)
    }
    private fun struckToast(what: String) = toast("$what ditandai dihapus, dan hilang setelah penghapusannya diterima.")

    /** Sebut APA yang baru dihapus dan cara mengembalikannya. */
    private fun removedToast(what: String) = toast("$what dihapus. Ketuk panah Urungkan di atas untuk mengembalikan.")

    /** Pindahkan gambar / tanda tangan satu blok ke atas (-1) atau ke bawah (+1). */
    private fun moveImage(img: EImage, owner: Owner, dir: Int) {
        ensureRendered()
        val i = owner.list.indexOf(img)
        val j = i + dir
        if (i < 0 || j !in owner.list.indices) { toast(if (dir < 0) "Gambar sudah paling atas" else "Gambar sudah paling bawah"); return }
        command {
            syncAll()
            owner.list.removeAt(i); owner.box.removeViewAt(i)
            owner.list.add(j, img); owner.box.addView(blockView(img, owner), j)
            if (owner.list.last() !is EPara) {
                val np = EPara.blank(-1, ParaFmt()); owner.list.add(np); owner.box.addView(paraRow(np, owner).root)
            }
        }
    }

    /**
     * Sisipkan blok setelah paragraf saat ini (bila di tabel: setelah tabel). Gambar yang sudah menempel di bawah
     * paragraf itu dilewati dulu: tanda tangan yang disisipkan sesudah foto berada DI BAWAH foto, bukan di atasnya.
     */
    private fun insertBlocksAfterCurrent(blocks: List<EBlock>) {
        val e = cur()
        var idx = doc.body.size - 1
        if (e != null) {
            val o = owners[e.para]
            idx = if (o?.table != null) doc.body.indexOf(o.table) else doc.body.indexOf(e.para)
        }
        val root = Owner(doc.body, pageBox, null, null, null)
        var at = idx + 1
        if (blocks.firstOrNull() is EImage) while (at < doc.body.size && doc.body[at] is EImage) at++
        for (b0 in blocks) {
            val b = if (!revs.on) b0 else revs.me().let { me -> if (b0 is EImage) b0.tracked(me) else if (b0 is EBreak) EBreak(me) else { if (b0 is EPara) { b0.fmts = Array(b0.fmts.size) { k -> b0.fmts[k].copy(ins = me) }; b0.markIns = me }; b0 } }
            doc.body.add(at, b)
            pageBox.addView(blockView(b, root), at)
            at++
        }
        // Pastikan selalu ada paragraf sesudah tabel/gambar/pemisah di akhir dokumen
        if (doc.body.last() !is EPara) {
            val np = EPara.blank(-1, ParaFmt())
            doc.body.add(np); pageBox.addView(paraRow(np, root).root)
        }
        refreshLists()
        updateStatus()
    }

    private fun insertSoftBreak() {
        val e = cur() ?: return
        softBreak = true
        val s = e.selectionStart.coerceAtLeast(0); val en = e.selectionEnd.coerceAtLeast(s)
        e.text?.replace(s, en, "\n")
        softBreak = false
    }

    private fun insertText(s: String) {
        val e = cur() ?: run { toast("Ketuk dulu posisi di dokumen"); return }
        val a = e.selectionStart.coerceAtLeast(0); val b = e.selectionEnd.coerceAtLeast(a)
        e.text?.replace(a, b, s)
    }

    private fun insertParagraphAfter() {
        val e = cur() ?: return
        command {
            e.sync()
            val owner = owners[e.para] ?: return@command
            val np = EPara(-1, "", emptyArray(), nextPf(e.para, true), if (e.para.origin >= 0) e.para.origin else e.para.tpl)
            val i = owner.list.indexOf(e.para) + 1
            owner.list.add(i, np)
            owner.box.addView(paraRow(np, owner).root, i)
            rows[np]?.editor?.let { focusEditor(it, 0) }
        }
    }

    private fun insertPageBreak() = command {
        if (st.isKop) return@command
        syncAll()
        insertBlocksAfterCurrent(listOf(EBreak()))
    }

    private fun pickSymbol() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_note, C.ACCENT, C.BLUE_BG, "Sisipkan Simbol", "Ketuk simbol untuk menyisipkan di posisi kursor", dismiss)
        body.add(chipGrid(SYMBOLS, -1, 6) { i -> dismiss(); insertText(SYMBOLS[i]) })
    }

    private fun pickDate() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_clock, C.ACCENT, C.BLUE_BG, "Tanggal & Waktu", "Pilih format", dismiss)
        val id = Locale("id", "ID")
        val now = Date()
        val opts = listOf(
            SimpleDateFormat("d MMMM yyyy", id).format(now),
            SimpleDateFormat("EEEE, d MMMM yyyy", id).format(now),
            SimpleDateFormat("dd/MM/yyyy", id).format(now),
            SimpleDateFormat("dd-MM-yyyy HH:mm", id).format(now),
            SimpleDateFormat("HH:mm", id).format(now)
        )
        val list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        opts.forEach { s ->
            list.add(tv(s, 15f, C.TEXT).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12)); background = shape(C.SURFACE2, 10)
                setOnClickListener { dismiss(); insertText(s) }
            }, top = 6)
        }
        body.add(list)
    }

    // ------------------------------- tabel -----------------------------------------------

    private fun pickTable() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_grid, C.ACCENT, C.BLUE_BG, "Sisipkan Tabel", "Atur jumlah baris & kolom", dismiss)
        var r = 3; var c = 3
        val pad = vbox().apply { setPadding(dp(20), dp(4), dp(20), dp(20)) }
        val preview = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = CheckBox(this).apply { text = "Baris pertama sebagai judul (tebal & berwarna)"; isChecked = true; setTextColor(C.TEXT) }
        fun drawPreview() {
            preview.removeAllViews()
            for (i in 0 until r) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (j in 0 until c) row.add(View(this).apply {
                    background = shape(if (i == 0 && header.isChecked) C.BLUE_BG else Color.WHITE, 2, 0xFF6B6F7A.toInt(), 1)
                }, w = 0, h = dp(18), weight = 1f)
                preview.add(row)
            }
        }
        fun stepper(label: String, get: () -> Int, set: (Int) -> Unit): View {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val v = tv("${get()}", 18f, C.TEXT, true).apply { gravity = Gravity.CENTER }
            row.add(tv(label, 14f, C.TEXT, true), w = 0, weight = 1f)
            row.add(tv("−", 22f, C.ACCENT, true).apply { gravity = Gravity.CENTER; background = shape(C.SURFACE2, 10)
                setOnClickListener { set((get() - 1).coerceAtLeast(1)); v.text = "${get()}"; drawPreview() } }, w = dp(44), h = dp(40))
            row.add(v, w = dp(48))
            row.add(tv("+", 22f, C.ACCENT, true).apply { gravity = Gravity.CENTER; background = shape(C.SURFACE2, 10)
                setOnClickListener { set((get() + 1).coerceAtMost(30)); v.text = "${get()}"; drawPreview() } }, w = dp(44), h = dp(40))
            return row
        }
        pad.add(stepper("Baris", { r }, { r = it }))
        pad.add(stepper("Kolom", { c }, { c = min(it, 10) }), top = 8)
        pad.add(header, top = 8)
        header.setOnCheckedChangeListener { _, _ -> drawPreview() }
        pad.add(preview, top = 10)
        pad.add(btn("Sisipkan Tabel", true, C.ACCENT, R.drawable.ic_plus) {
            dismiss(); insertTable(r, c, header.isChecked)
        }, top = 16)
        drawPreview()
        body.add(pad)
    }

    private fun insertTable(r: Int, c: Int, header: Boolean) {
        val tw = book.page?.textWidth ?: 9026
        val colW = tw / c
        val t = ETable(-1, MutableList(r) { ri ->
            ERow(-1, MutableList(c) {
                ECell(-1, arrayListOf(EPara.blank(-1, ParaFmt(after = 0), if (header && ri == 0) CharFmt(b = true) else CharFmt.EMPTY)),
                    fill = if (header && ri == 0) 0xFFD9E2F3.toInt() else null)
            })
        }, MutableList(c) { colW }, true)
        command {
            syncAll()
            insertBlocksAfterCurrent(listOf(t, EPara.blank(-1, ParaFmt())))
            t.rows[0].cells[0].paras[0].let { p -> rows[p]?.editor?.let { focusEditor(it, 0) } }
        }
    }

    private fun tableOp(op: String) {
        val e = cur() ?: return
        val o = owners[e.para] ?: return
        val t = o.table ?: return
        val row = o.row ?: return
        val cell = o.cell ?: return
        val ri = t.rows.indexOf(row)
        val ci = row.cells.indexOf(cell)
        if (op != "delete" && op != "rowDel" && !t.simple) {
            toast("Tabel ini memiliki sel gabungan; ubah jumlah kolom/baris di Word desktop."); return
        }
        if (op == "rowDel" && !t.simple && t.rows.size > 1) { toast("Tabel ini memiliki sel gabungan; baris tidak bisa dihapus di sini."); return }
        // selama dilacak, yang bukan tambahan sendiri hanya dicoret
        val mine = { r: ERow -> revs.me().by(r.ins) }
        val struck = revs.on && when (op) { "rowDel" -> !mine(row); "colDel" -> t.rows.any { !mine(it) && !revs.me().by(it.cells.getOrNull(ci)?.ins) }; "delete" -> t.rows.any { !mine(it) }; else -> false }
        command {
            syncAll()
            val oldParas = parasOf(t)
            val tIdx = doc.body.indexOf(t)
            when (op) {
                "rowAdd" -> {
                    val nr = ERow(-1, row.cells.mapTo(ArrayList()) { c ->
                        val tp = c.paras.firstOrNull()
                        ECell(-1, arrayListOf(EPara.blank(tp?.let { if (it.origin >= 0) it.origin else it.tpl } ?: -1, tp?.pf ?: ParaFmt(),
                            tp?.fmts?.firstOrNull() ?: CharFmt.EMPTY)), c.span, false, if (ri == 0 && t.rows.size > 1) t.rows[1].cells.getOrNull(row.cells.indexOf(c))?.fill else c.fill,
                            if (c.origin >= 0) c.origin else c.tplCell, vAlign = c.vAlign, lines = c.lines).also { x -> if (!revs.on) { x.ins = c.ins; x.del = c.del } }
                    }, if (row.origin >= 0) row.origin else row.tplRow, row.minH)
                    if (revs.on) nr.ins = revs.me()
                    t.rows.add(ri + 1, nr)
                }
                "rowDel" -> if (struck) row.del = row.del ?: revs.me() else if (t.rows.size > 1) t.rows.removeAt(ri) else doc.body.remove(t)
                "colAdd" -> {
                    val w = t.grid[ci]
                    t.grid[ci] = w - w / 2; t.grid.add(ci + 1, w / 2)
                    for (rw in t.rows) {
                        val src = rw.cells.getOrNull(ci) ?: continue
                        val tp = src.paras.firstOrNull()
                        rw.cells.add(ci + 1, ECell(-1, arrayListOf(EPara.blank(tp?.let { if (it.origin >= 0) it.origin else it.tpl } ?: -1, tp?.pf ?: ParaFmt(),
                            tp?.fmts?.firstOrNull() ?: CharFmt.EMPTY)), 1, false, src.fill, if (src.origin >= 0) src.origin else src.tplCell, vAlign = src.vAlign, lines = src.lines).also { x -> if (revs.on && !revs.me().by(rw.ins)) x.ins = revs.me() })
                    }
                }
                "colDel" -> {
                    if (struck) t.rows.forEach { rw -> rw.cells.getOrNull(ci)?.let { if (it.del == null) { it.del = revs.me(); it.ins = null } } }
                    else if (t.grid.size <= 1) doc.body.remove(t)
                    else {
                        val w = t.grid.removeAt(ci)
                        val nb = if (ci < t.grid.size) ci else ci - 1
                        t.grid[nb] = t.grid[nb] + w
                        for (rw in t.rows) if (ci < rw.cells.size) rw.cells.removeAt(ci)
                    }
                }
                "delete" -> if (struck) t.rows.removeAll { r -> val mine = revs.me().by(r.ins); if (!mine && r.del == null) r.del = revs.me(); mine } else doc.body.remove(t)
            }
            if (t.rows.isEmpty()) doc.body.remove(t)
            // hanya tabel ini yang dibangun ulang (dulu seluruh dokumen — lama pada dokumen besar)
            if (doc.body.indexOf(t) == tIdx && tIdx >= 0) rerenderBlock(t, oldParas)
            else if (tIdx >= 0 && tIdx < pageBox.childCount && doc.body.indexOf(t) < 0) {
                for (p in oldParas) forget(p)
                pageBox.removeViewAt(tIdx)
                if (doc.body.isEmpty() || doc.body.last() !is EPara) {
                    val np = EPara.blank(-1, ParaFmt()); doc.body.add(np); pageBox.addView(paraRow(np, Owner(doc.body, pageBox, null, null, null)).root)
                }
                refreshLists(); updateTableTab()
                (doc.body.getOrNull(min(tIdx, doc.body.size - 1)) as? EPara)?.let { p -> rows[p]?.editor?.let { focusEditor(it, 0) } }
            } else renderAll()
            if (op == "rowAdd") t.rows.getOrNull(ri + 1)?.cells?.getOrNull(ci)?.paras?.firstOrNull()?.let { p -> rows[p]?.editor?.let { focusEditor(it, 0) } }
            else if (op != "delete" && doc.body.contains(t)) t.rows.getOrNull(min(ri, t.rows.size - 1))?.cells?.getOrNull(min(ci, (t.rows.getOrNull(min(ri, t.rows.size - 1))?.cells?.size ?: 1) - 1))?.paras?.firstOrNull()?.let { p -> rows[p]?.editor?.let { focusEditor(it, 0) } }
        }
        val what = when (op) { "rowDel" -> "Baris"; "colDel" -> "Kolom"; "delete" -> "Tabel"; else -> return }
        if (struck) struckToast(what) else removedToast(what)
    }

    // ------------------------------- gambar & tanda tangan -------------------------------

    private fun insertImageFrom(uri: Uri) {
        work("Menyiapkan gambar…", {
            val bytes = Files.readOrNull(this@DocEditorActivity, uri) ?: error("Gambar tidak dapat dibaca")
            prepareImage(bytes)
        }) { res ->
            res.onSuccess { img -> command { syncAll(); insertBlocksAfterCurrent(listOf(inKop(img))) } }.onFailure { fail(it) }
        }
    }

    /** Di kop, gambar baru setinggi ± 2 cm (ukuran lazim sebuah logo), tidak lebih lebar dari area tulisnya. */
    private fun inKop(img: EImage): EImage {
        if (!st.isKop) return img
        val room = (book.page?.textWidth ?: 9026) / 1134f          // dalam satuan 2 cm
        return img.with(widthFrac = (1f / (img.ratio * room)).coerceIn(0.05f, 1f), align = cur()?.let { effOf(it.para).align }?.coerceIn(0, 2) ?: 0)
    }

    /** Putaran/pantulan menurut EXIF; null = sudah tegak. */
    private fun exifTurn(b: ByteArray): android.graphics.Matrix? {
        val m = android.graphics.Matrix()
        when (try { androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(b)).getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1) } catch (_: Throwable) { 1 }) {
            2 -> m.postScale(-1f, 1f); 3 -> m.postRotate(180f); 4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }; 6 -> m.postRotate(90f)
            7 -> { m.postRotate(-90f); m.postScale(-1f, 1f) }; 8 -> m.postRotate(-90f)
            else -> return null
        }
        return m
    }

    /** Perkecil gambar besar agar dokumen tetap ringan; PNG transparan dipertahankan. */
    private fun prepareImage(bytes: ByteArray): EImage {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) error("Format gambar tidak didukung")
        val isPng = o.outMimeType == "image/png"
        val turn = exifTurn(bytes)   // foto kamera: arah disimpan di EXIF, yang diabaikan Word & editor
        if (turn == null && o.outWidth <= 1600 && (o.outMimeType == "image/jpeg" || isPng) && bytes.size < 1_500_000)
            return EImage(bytes, if (isPng) "png" else "jpeg", o.outWidth, o.outHeight, 0.6f)
        var s = 1
        while (o.outWidth / (s * 2) >= 1600) s *= 2
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: error("Gambar rusak")
        if (turn != null) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, turn, true)
        if (bmp.width > 1600) bmp = Bitmap.createScaledBitmap(bmp, 1600, (bmp.height * 1600.0 / bmp.width).toInt(), true)
        val out = ByteArrayOutputStream()
        if (isPng) bmp.compress(Bitmap.CompressFormat.PNG, 100, out) else bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
        return EImage(out.toByteArray(), if (isPng) "png" else "jpeg", bmp.width, bmp.height, 0.6f)
    }

    @SuppressLint("ThreadConstraint")
    private fun drawSignature() = SignatureManager.showSheet(
        this, "Tanda Tangan & Stempel Dokumen",
        onPickImage = { cb ->
            onImgPickCb = cb
            pickImage.launch("image/*")
        }
    ) { bmp, _ ->
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        command { syncAll(); insertBlocksAfterCurrent(listOf(inKop(EImage(out.toByteArray(), "png", bmp.width, bmp.height, 0.3f)))) }
    }

    // =========================================================================================
    // Tata letak halaman
    // =========================================================================================

    private fun setPage(p: PageSetup) = command {
        syncAll()
        doc.page = p
        applyPageLook()
        renderAll(cur()?.para)
    }

    private fun pickPaper() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_doc, C.ACCENT, C.BLUE_BG, "Ukuran Kertas", "Ukuran halaman saat dicetak", dismiss)
        val pg = doc.page ?: PageSetup(11906, 16838, false, 1440, 1440, 1440, 1440)
        val list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        PAPERS.forEach { pp ->
            val sel = (pp.w == pg.w && pp.h == pg.h) || (pp.w == pg.h && pp.h == pg.w)
            list.add(tv("${pp.label}   ·   ${"%.1f".format(pp.w / 567f)} × ${"%.1f".format(pp.h / 567f)} cm", 15f, if (sel) C.ACCENT else C.TEXT, sel).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = if (sel) shape(C.BLUE_BG, 10, C.ACCENT, 1) else shape(C.SURFACE2, 10)
                setOnClickListener {
                    dismiss()
                    setPage(if (pg.landscape) pg.copy(w = pp.h, h = pp.w) else pg.copy(w = pp.w, h = pp.h))
                }
            }, top = 6)
        }
        body.add(list)
    }

    private fun pickOrientation() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_rotate, C.ACCENT, C.BLUE_BG, "Orientasi", "Arah halaman", dismiss)
        val pg = doc.page ?: PageSetup(11906, 16838, false, 1440, 1440, 1440, 1440)
        body.add(chipGrid(listOf("Potret (tegak)", "Lanskap (mendatar)"), if (pg.landscape) 1 else 0, 2) { i ->
            dismiss()
            val land = i == 1
            if (land != pg.landscape) setPage(pg.copy(w = pg.h, h = pg.w, landscape = land))
        })
    }

    private fun pickMargins() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_crop, C.ACCENT, C.BLUE_BG, "Margin", "Jarak teks dari tepi kertas", dismiss)
        val pg = doc.page ?: PageSetup(11906, 16838, false, 1440, 1440, 1440, 1440)
        val list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        fun cm(tw: Int) = "%.2f".format(Locale("id"), tw / 567f).trimEnd('0').trimEnd(',')
        list.add(tv("Saat ini: atas ${cm(pg.top)} · bawah ${cm(pg.bottom)} · kiri ${cm(pg.left)} · kanan ${cm(pg.right)} cm", 12f, C.MUTED), top = 2)
        MARGINS.forEach { m ->
            val sel = m.t == pg.top && m.r == pg.right && m.b == pg.bottom && m.l == pg.left
            val item = vbox().apply {
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = if (sel) shape(C.BLUE_BG, 10, C.ACCENT, 1) else shape(C.SURFACE2, 10)
                setOnClickListener { dismiss(); setPage(pg.copy(top = m.t, right = m.r, bottom = m.b, left = m.l)) }
            }
            item.add(tv(m.label, 15f, C.TEXT, true)); item.add(tv(m.desc, 12f, C.MUTED))
            list.add(item, top = 6)
        }
        body.add(list)
    }

    // =========================================================================================
    // Tinjau: cari & ganti, jumlah kata, bacakan, cetak, panduan
    // =========================================================================================

    private fun toggleFindBar() {
        findBar?.let { (it.parent as? ViewGroup)?.removeView(it); findBar = null; return }
        // senada dengan bilah atas: isian kapsul putih bergaris tipis, tombol kapsul tinta, tutup = tombol bulat
        val bar = vbox().apply { setBackgroundColor(C.SURFACE); setPadding(dp(12), 0, dp(12), dp(8)) }
        fun field(h: String) = EditText(this).glassMenu().apply {
            hint = h; isSingleLine = true; imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI; textSize = 14f
            background = shape(C.SURFACE, 100, C.LINE, 1); setTextColor(C.TEXT); setHintTextColor(C.MUTED); setPadding(dp(16), 0, dp(12), 0)
        }
        val find = field("Cari kata…")
        val repl = field("Ganti dengan…")
        val caseBox = CheckBox(this).apply { text = "Huruf besar/kecil sama persis"; textSize = 12f; setTextColor(C.MUTED) }
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r1.add(find, w = 0, h = dp(42), weight = 1f)
        r1.addView(smallBtn("Berikutnya") { findNext(find.text.toString(), caseBox.isChecked) }, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginStart = dp(6) })
        r1.addView(navCircle(R.drawable.ic_close, "Tutup pencarian") { toggleFindBar() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(6) })
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r2.add(repl, w = 0, h = dp(42), weight = 1f)
        r2.addView(smallBtn("Ganti") { replaceOne(find.text.toString(), repl.text.toString(), caseBox.isChecked) }, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginStart = dp(6) })
        r2.addView(smallBtn("Semua") { replaceAll(find.text.toString(), repl.text.toString(), caseBox.isChecked) }, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginStart = dp(6) })
        bar.add(r1); bar.add(r2, top = 6); bar.add(caseBox)
        // bilah cari menempel di bawah pita, ikut menjadi bagian kaca atas
        val host = glass?.top ?: ((scroll.parent as ViewGroup).parent as LinearLayout)
        val at = if (glass != null) host.childCount else host.indexOfChild(scroll.parent as View)
        host.addView(bar, at, LinearLayout.LayoutParams(MATCH, WRAP))
        findBar = bar
        find.requestFocus()
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = navPrimary(label, onClick).apply { textSize = 13f; setPadding(dp(14), 0, dp(14), 0) }

    private fun findNext(q: String, matchCase: Boolean): Boolean {
        ensureRendered()
        if (q.isEmpty()) return false
        val ps = doc.allParas().filter { rows.containsKey(it) }
        if (ps.isEmpty()) return false
        val c = cur()
        val startIdx = c?.let { ps.indexOf(it.para) }?.coerceAtLeast(0) ?: 0
        var from = c?.selectionEnd?.coerceAtLeast(0) ?: 0
        for (step in 0..ps.size) {
            val p = ps[(startIdx + step) % ps.size]
            val ed = rows[p]!!.editor
            val r = MarkRules.find(ed.findable(), q, if (step == 0) from else 0, matchCase)
            if (r != null) {
                ed.requestFocus()
                ed.setSelection(r.first, r.last + 1)
                scrollToView(ed)
                return true
            }
            from = 0
        }
        toast("“$q” tidak ditemukan")
        return false
    }

    private fun scrollToView(v: View) { scroll.post { bring(pageStack, boundsIn(v, pageStack).top - dp(120), 0f) } }

    private fun replaceOne(q: String, r: String, matchCase: Boolean) {
        val e = cur()
        if (e != null && q.isNotEmpty()) {
            val s = e.selectionStart; val en = e.selectionEnd
            val sel = DocMarksUi.plain(e.liveText(max(0, s), max(0, en)))
            if (sel.equals(q, ignoreCase = !matchCase) && en > s) {
                command { val n = e.length(); swapText(e.text ?: return@command, s, en, r); e.setSelection((en + e.length() - n).coerceIn(0, e.length())) }
            }
        }
        findNext(q, matchCase)
    }

    private fun replaceAll(q: String, r: String, matchCase: Boolean) {
        ensureRendered()
        if (q.isEmpty()) return
        var n = 0
        command {
            for (ed in allEditors()) {
                val t = ed.text ?: continue
                var m = MarkRules.find(ed.findable(), q, t.length, matchCase, last = true)
                while (m != null) {
                    swapText(t, m.first, m.last + 1, r); n++
                    m = if (m.first == 0) null else MarkRules.find(ed.findable(), q, m.first - 1, matchCase, last = true)
                }
            }
        }
        toast(if (n == 0) "“$q” tidak ditemukan" else "$n bagian diganti")
    }

    /** Ganti huruf [a]..<[b] dengan [r]; nomor catatan di tengahnya dipertahankan, pindah ke belakang teks pengganti. */
    private fun swapText(t: android.text.Editable, a: Int, b: Int, r: String) {
        for (k in b - 1 downTo a) if (t[k] == NOTE_CHAR) { swapText(t, k + 1, b, ""); swapText(t, a, k, r); return }
        if (b > a || r.isNotEmpty()) t.replace(a, b, r)
    }

    private fun showWordCount() {
        syncAll()
        val all = doc.allParas()
        val text = DocMarksUi.plain(all.joinToString("\n") { it.live })
        val words = countWords(text)
        val chars = text.count { it != '\n' }
        val charsNoSpace = text.count { !it.isWhitespace() }
        val paras = all.count { it.live.isNotBlank() }
        val pages = max(1, (words / 300.0).let { kotlin.math.ceil(it).toInt() })
        val inNotes = doc.notes.let { m -> all.flatMap { it.anno().notes }.distinct().sumOf { r -> countWords(m[r]?.text.orEmpty()) } }
        AlertDialog.Builder(this).setTitle("Jumlah Kata")
            .setMessage("Kata: $words${if (inNotes > 0) " (ditambah $inNotes di catatan)" else ""}\nKarakter (dengan spasi): $chars\nKarakter (tanpa spasi): $charsNoSpace\nParagraf: $paras\nPerkiraan halaman: ±$pages")
            .setPositiveButton("OK", null).show()
    }

    private fun plainText(): String {
        syncAll()
        return DocMarksUi.plain(doc.allParas().filterNot { it.erased }.joinToString("\n") { it.live }).trim()
    }

    private fun readAloud() = VoiceReaderManager.showVoiceReaderDialog(this, docName, plainText())

    /**
     * "Cetak / PDF": lembar DepUp — simpan PDF langsung (tanpa dialog sistem) atau cetak ke printer lewat lembar Cetak
     * DepUp (halaman, salinan, kertas, warna, bolak-balik; layar printer Android tinggal pilih printer).
     */
    private fun printDoc() = printChoiceSheet(docName, onPdf = { preparePrint(pdf = true) }, onPrint = { preparePrint(pdf = false) })

    /**
     * Cetak & PDF memakai susunan halaman yang sama dengan mode baca ([OfficeView]): kop, nomor halaman, dan catatan kaki
     * tercetak di tempatnya, komentar tidak ikut. Susunannya gagal atau terlalu lama → cara sederhana ([printSimple]).
     */
    private fun preparePrint(pdf: Boolean) {
        syncAll()
        dropPrint()
        val waiting = busy(if (pdf) "Membuat PDF…" else "Menyiapkan cetak…")
        // awalan "decrypted_": sisa dokumen terkunci ikut dibuang saat aplikasi dibuka lagi (lihat DepupApp)
        val tmp = File(cacheDir, "decrypted_print_$draftId.docx")
        // tumpukan besar: dokumen bertingkat dalam aman dari StackOverflow (sama dengan penampil)
        Thread(null, {
            val pages = try { synchronized(saveLock) { book.save(tmp) }; OfficeView.render(this, Uri.fromFile(tmp), docName, "docx") } catch (_: Throwable) { null } finally { tmp.delete() }
            runOnUiThread {
                if (isFinishing || isDestroyed) { pages?.close(); return@runOnUiThread }
                if (pages == null) printSimple(pdf, waiting) else printPages(pdf, pages, waiting)
            }
        }, "doc-print", 64L * 1024 * 1024).start()
    }

    /** Dokumen yang disusun untuk dicetak: memegang berkas zip terbuka sampai cetak berikutnya atau layar ditutup. */
    private var printing: RenderedDoc? = null
    private fun dropPrint() {
        printView?.let { try { it.destroy() } catch (_: Throwable) {} }; printView = null
        printing?.close(); printing = null
    }

    private fun printPages(pdf: Boolean, pages: RenderedDoc, waiting: android.app.Dialog) {
        printing = pages
        var over = false
        fun simple() { if (over) return; over = true; dropPrint(); if (!isFinishing && !isDestroyed) printSimple(pdf, waiting) }
        val wv = try { OfficeView.newWebView(this, "docx") } catch (_: Throwable) { simple(); return }
        printView = wv
        // tidak dipasang di layar, tetapi tetap perlu ukuran untuk menata halamannya
        val w = resources.displayMetrics.widthPixels.coerceAtLeast(720); val h = resources.displayMetrics.heightPixels.coerceAtLeast(720)
        wv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        wv.layout(0, 0, w, h)
        OfficeView.load(wv, pages, onCrash = { printView = null; simple() })
        OfficeView.whenLaid(wv, 25_000L) { ok ->
            if (over) return@whenLaid
            if (!ok) simple() else { over = true; writePrint(pdf, wv, PdfExport.mediaOf(wv), waiting) }
        }
    }

    /** Isi [view] → PDF di folder hasil, atau berkas sementara untuk lembar Cetak; gagal → layar cetak sistem. */
    private fun writePrint(pdf: Boolean, view: WebView, media: PrintAttributes.MediaSize, waiting: android.app.Dialog) {
        fun stopWaiting() { try { waiting.dismiss() } catch (_: Exception) {} }
        if (isFinishing || isDestroyed) { stopWaiting(); return }
        fun system() = (getSystemService(Context.PRINT_SERVICE) as PrintManager).print(docName, view.createPrintDocumentAdapter(docName), PrintAttributes.Builder().setMediaSize(media).build())
        if (pdf) PdfExport.write(this, view, docName, media) { f ->
            stopWaiting()
            if (f != null) { dropPrint(); pdfReadySheet(f) }
            else { toast("Pilih “Simpan sebagai PDF” di dialog cetak"); system() }
        } else PdfExport.write(this, view, docName, media, to = PrintKit.newFile(this, "dok")) { f ->
            stopWaiting()
            if (f != null) { dropPrint(); printSheet(f, docName) } else system()
        }
    }

    /** Cara sederhana: isi dokumen tanpa susunan halaman mode baca (catatan terkumpul di akhir). */
    private fun printSimple(pdf: Boolean, waiting: android.app.Dialog) {
        val html = book.toHtml(docName) { b ->
            val mime = when {
                b.size > 3 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "image/png"
                b.size > 2 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
                b.size > 3 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() -> "image/gif"
                else -> return@toHtml null
            }
            "data:$mime;base64," + android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
        }
        val wv = WebView(this)
        // Semua gambar sudah data:; jangan pernah memuat apa pun dari internet (mis. gambar tertaut di .docx).
        wv.settings.blockNetworkLoads = true
        printView = wv
        fun stopWaiting() { try { waiting.dismiss() } catch (_: Exception) {} }
        wv.webViewClient = object : WebViewClient() {
            private var started = false
            override fun onPageFinished(view: WebView, url: String?) {
                if (started) return
                started = true
                val pg = doc.page
                val base = when (pg?.let { min(it.w, it.h) to max(it.w, it.h) }) {
                    12240 to 15840 -> PrintAttributes.MediaSize.NA_LETTER
                    12240 to 20160 -> PrintAttributes.MediaSize.NA_LEGAL
                    8391 to 11906 -> PrintAttributes.MediaSize.ISO_A5
                    12189 to 18709 -> PrintAttributes.MediaSize("F4", "F4 / Folio", 8465, 12992)
                    else -> PrintAttributes.MediaSize.ISO_A4
                }
                val media = if (pg?.landscape == true) base.asLandscape() else base
                // beri waktu tata letak & font selesai. Lewat [handler]: WebView ini tidak pernah terpasang di layar, dan
                // `postDelayed` milik tampilan yang tidak terpasang tidak pernah berjalan (dulu cetak berhenti di sini).
                handler.postDelayed({ writePrint(pdf, view, media, waiting) }, 450L)
            }

            // mesin WebView berhenti (dokumen sangat besar / memori habis): jangan ikut menutup aplikasi & isi editor
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                if (printView === view) printView = null
                try { view.destroy() } catch (_: Throwable) {}
                stopWaiting()
                if (!isFinishing && !isDestroyed) toast("Pratinjau cetak gagal dimuat. Coba simpan lalu cetak dari pembaca.")
                return true
            }
        }
        wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    private fun showHelp() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_bulb, C.ACCENT, C.BLUE_BG, "Panduan Singkat", "Cara cepat memakai editor", dismiss)
        val tips = listOf(
            "Ketuk teks lalu ketik seperti biasa. Tekan Enter untuk paragraf baru.",
            "Pilih teks (tekan lama lalu geser), lalu pakai tombol di tab Beranda untuk tebal, warna, ukuran, dll.",
            "Tanpa memilih teks, format berlaku untuk kata di posisi kursor — atau untuk teks yang akan diketik.",
            "Tab Sisipkan: tabel, gambar, tanda tangan, pemisah halaman, simbol, dan tanggal.",
            "Tautan: pilih teks, lalu Sisipkan → Tautan. Alamat web dan email yang diketik langsung menjadi tautan. Ketuk tautan untuk membuka, mengubah, atau melepasnya.",
            "Komentar: pilih teks, lalu ketuk Komentar. Ketuk gelembung di tepi kanan halaman untuk membalas atau menandainya selesai.",
            "Catatan kaki: taruh kursor sesudah kata, lalu Sisipkan → Catatan Kaki. Nomornya diurutkan sendiri; ketuk nomor atau catatannya untuk mengubah.",
            "Kop dan kaki halaman: ketuk tepi atas atau bawah kertas untuk mengisinya, lalu ketuk Selesai atau isi dokumen. Nomor halaman, tanggal, dan garisnya ada di tab Kop & Kaki.",
            "Kop surat: Sisipkan → Kop Surat. Isi nama, alamat, dan logonya sekali; berikutnya tinggal dipilih dari yang tersimpan.",
            "Daftar isi: beri gaya Judul 1 sampai 3 pada judul-judulnya, lalu Sisipkan → Daftar Isi. Isi dan nomor halamannya ikut berubah sendiri; ketuk barisnya untuk menuju judulnya.",
            "Tab Tinjau → Daftar Judul menampilkan kerangka dokumen: ketuk untuk pindah, ketuk titik tiga untuk mengubah tingkatnya.",
            "Saat kursor berada di tabel, muncul tab “Tabel” untuk menambah/menghapus baris & kolom.",
            "Tab Tata Letak: ukuran kertas (A4/F4), orientasi, margin (termasuk 4-4-3-3 untuk skripsi), dan spasi.",
            "Ketuk gambar atau tanda tangan untuk mengubah ukuran, menggesernya ke atas/bawah, atau menghapusnya.",
            "Bingung letak spasi? Tab Tinjau → Tanda Spasi menampilkan titik di setiap spasi dan ¶ di akhir paragraf.",
            "Salah hapus? Tombol Urungkan / Ulangi di atas untuk membatalkan atau mengulang. Tombol − / + di bawah untuk memperbesar tampilan.",
            "Format asli dokumen (gaya, gambar, dan bagian yang tidak bisa diubah di sini) selalu dipertahankan saat disimpan."
        )
        val pad = vbox().apply { setPadding(dp(20), 0, dp(20), dp(24)) }
        tips.forEachIndexed { i, s ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.add(tv("${i + 1}", 12f, C.ON_PRIMARY, true).apply { gravity = Gravity.CENTER; background = shape(C.ACCENT, 100) }, w = dp(22), h = dp(22))
            row.add(tv(s, 13.5f, C.TEXT), w = 0, weight = 1f, side = 10)
            pad.add(row, top = 10)
        }
        body.add(pad)
    }

    private fun sheetActions(title: String, actions: List<Pair<String, () -> Unit>>) = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_tune, C.ACCENT, C.BLUE_BG, title, "Pilih tindakan", dismiss)
        val list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        actions.forEach { (label, run) ->
            val danger = label.startsWith("Hapus")
            list.add(tv(label, 15f, if (danger) C.RED else C.TEXT, true).apply {
                setPadding(dp(14), dp(13), dp(14), dp(13)); background = shape(C.SURFACE2, 10)
                setOnClickListener { dismiss(); run() }
            }, top = 6)
        }
        body.add(list)
    }

    /** Zoom visual ke [z], berpusat di tengah layar (tanpa menata ulang dokumen). */
    private fun setZoom(z: Float) {
        zoomFrame.zoomTo(z, scroll.width / 2f, scroll.height / 2f)
    }

    // =========================================================================================
    // Simpan, ganti nama, keluar
    // =========================================================================================

    private fun renameDoc() {
        val et = EditText(this).glassMenu().apply { setText(docName); setSelection(text.length); isSingleLine = true }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et) }
        AlertDialog.Builder(this).setTitle("Nama dokumen").setView(box)
            .setPositiveButton("OK") { _, _ ->
                docName = et.text.toString().trim().ifBlank { docName }
                titleTv.text = docName; savedFile = null; kop.retitle()
            }.setNegativeButton("Batal", null).show()
    }

    private fun save(asNew0: Boolean, after: (() -> Unit)? = null) {
        syncAll()
        val rev = rv.current   // revisi yang akan ditulis (isi dibaca dari dokumen saat ini)
        // dokumen terkunci: tidak ada "simpan sebagai" — selalu berkas yang sama (proteksi ikut tersimpan)
        val asNew = asNew0 && !secureMode
        if (secureMode && savedFile == null) {
            val out = Files.namedOut(this, docName, "docx")
            setStatus("Menyimpan…", C.MUTED)   // Modul 10: diterima segera; "Tersimpan" hanya setelah revisi ditulis
            work("Menyimpan…", { synchronized(saveLock) { book.save(out) } }) { res -> res.onSuccess { onSaved(out, false, rev); after?.invoke() }.onFailure { saveFailed(it) { save(asNew0, after) } } }
            return
        }
        val target = savedFile
        if (!asNew && target != null) {
            setStatus("Menyimpan…", C.MUTED)   // Modul 10: diterima segera; "Tersimpan" hanya setelah revisi ditulis
            work("Menyimpan…", { synchronized(saveLock) { book.save(target) } }) { res ->
                res.onSuccess { onSaved(target, false, rev); after?.invoke() }.onFailure { saveFailed(it) { save(asNew0, after) } }
            }
            return
        }
        saveSheet("Simpan Dokumen Word", "Format asli dokumen tetap dipertahankan", docName, null, 0, "Simpan", ext = "docx") { name, _ ->
            val out = Files.namedOut(this, name, "docx")
            setStatus("Menyimpan…", C.MUTED)   // Modul 10: diterima segera; "Tersimpan" hanya setelah revisi ditulis
            work("Menyimpan dokumen…", { synchronized(saveLock) { book.save(out) } }) { res ->
                res.onSuccess {
                    docName = name; titleTv.text = name; kop.retitle()
                    onSaved(out, after == null, rev)
                    after?.invoke()
                }.onFailure { saveFailed(it) { save(asNew0, after) } }
            }
        }
    }

    /**
     * Simpan gagal (penyimpanan penuh, izin dicabut, berkas dipindah…): perubahan TIDAK hilang — draf pemulihan langsung
     * ditulis di latar, editor tetap terbuka, dan pengguna bisa mencoba lagi. Tidak pernah menutup editor diam-diam.
     */
    private fun saveFailed(t: Throwable, retry: () -> Unit) {
        setStatus("Gagal menyimpan · perubahan aman di draf", C.RED)
        if (!secureMode && lockedProt == null && ::book.isInitialized) {
            val name = docName; val saved = savedFile?.path; val app = applicationContext
            Perf.writer.execute {
                try { DocDrafts.write(app, draftId, name, saved) { f -> synchronized(saveLock) { book.save(f) } } } catch (_: Throwable) {}
            }
        }
        val m = when (t) {
            is OutOfMemoryError -> "Memori perangkat tidak cukup untuk menyimpan dokumen sebesar ini."
            is SecurityException -> "Izin menulis ke lokasi berkas ini sudah tidak ada."
            is java.io.IOException -> t.message?.takeIf { it.isNotBlank() } ?: "Penyimpanan tidak dapat ditulis."
            else -> t.message ?: t.javaClass.simpleName
        }
        AlertDialog.Builder(this).setTitle("Gagal menyimpan")
            .setMessage("$m\n\nPerubahan Anda masih ada di editor dan sudah diamankan sebagai draf.")
            .setPositiveButton("Coba lagi") { _, _ -> retry() }
            .setNeutralButton("Simpan sebagai…") { _, _ -> save(true) }
            .setNegativeButton("Tutup", null).show()
    }

    private fun onSaved(f: File, showSheet: Boolean, rev: Long) {
        savedFile = f
        rv.committed(rev)   // tulisan lama tidak pernah "membersihkan" revisi yang lebih baru
        if (dirty) {
            setStatus("Ada perubahan baru sejak disimpan", C.AMBER_FILL)   // draf tetap dipertahankan
        } else {
            clearDraft()   // tersimpan: draf pemulihan tidak diperlukan lagi
            setStatus("Tersimpan · ${SimpleDateFormat("HH:mm", Locale("id")).format(Date())}", C.SUCCESS)
        }
        val uri = Files.uriFor(this, f)
        Recent.add(this, uri, f.name, DOCX)
        Meta.setLastJob(this, "Dokumen Word Tersimpan", f)
        if (!showSheet || secureMode) { toast("Tersimpan: ${f.name}" + if (secureMode) " (tetap terkunci)" else ""); return }
        resultSheet(
            "Dokumen Tersimpan", "${f.name} • ${Files.fmtSize(f.length())}", "Klik Simpan lagi untuk memperbarui berkas yang sama.", "Buka di Aplikasi Lain",
            { Files.open(this, uri, DOCX) },
            listOf(
                SheetAction(R.drawable.ic_download, "Simpan salinan ke DepUp Office") {
                    work("Menyimpan…", { Files.saveToDownloads(this, uri, f.name, DOCX) }) { r ->
                        r.onSuccess { toast("Tersimpan di Documents/DepUp Office") }.onFailure { fail(it) }
                    }
                },
                SheetAction(R.drawable.ic_chat, "Kirim via WhatsApp", C.TEAL, C.TEAL_BG) { Files.share(this, uri, DOCX, true) },
                SheetAction(R.drawable.ic_upload, "Bagikan ke Aplikasi Lain", C.INDIGO, C.INDIGO_BG) { Files.share(this, uri, DOCX, false) }
            )
        )
    }

    private fun askClose() {
        if (!dirty) { finish(); return }
        AlertDialog.Builder(this).setTitle("Simpan perubahan?")
            .setMessage("Ada perubahan yang belum disimpan pada “$docName”.")
            .setPositiveButton("Simpan") { _, _ -> save(false) { finish() } }
            .setNegativeButton("Jangan Simpan") { _, _ -> clearDraft(); finish() }
            .setNeutralButton("Batal", null).show()
    }
}
