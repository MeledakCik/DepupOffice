package cloud.depup.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private class ZeroingByteArrayOutputStream : java.io.ByteArrayOutputStream() {
    fun wipe() { buf.fill(0); reset() }
}

/** Pembungkus scroll horizontal + pinch-zoom + ketuk dua kali. Zoom memperbesar lebar halaman (tajam, bukan sekadar membesarkan gambar). */
class PinchScroll(ctx: Context) : HorizontalScrollView(ctx) {
    var target: View? = null
    var onCommit: ((factor: Float, focusX: Float, focusY: Float, finishVisual: () -> Unit) -> Unit)? = null
    var onDouble: ((focusX: Float, focusY: Float) -> Unit)? = null
    private var live = 1f
    private var scaling = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val sd = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            live = 1f
            lastFocusX = d.focusX; lastFocusY = d.focusY
            return true
        }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            lastFocusX = d.focusX; lastFocusY = d.focusY
            live = (live * d.scaleFactor).coerceIn(0.5f, 3f)
            target?.let {
                it.pivotX = scrollX + d.focusX
                it.pivotY = d.focusY
                it.scaleX = live
                it.scaleY = live
            }
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            val f = live
            live = 1f
            val scaledView = target
            var finished = false
            val finishVisual = {
                if (!finished) {
                    finished = true
                    scaledView?.scaleX = 1f
                    scaledView?.scaleY = 1f
                }
            }
            // On ACTION_POINTER_UP Android's detector focus moves to the remaining finger.
            // Keep the last two-finger centroid and the live transform until the new layout is ready.
            if (onCommit != null) onCommit?.invoke(f, lastFocusX, lastFocusY, finishVisual) else finishVisual()
        }
    })

    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { onDouble?.invoke(e.x, e.y); return true }
    })

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) scaling = false
        gd.onTouchEvent(e)
        sd.onTouchEvent(e)
        if (sd.isInProgress) {
            if (!scaling) {
                scaling = true
                val c = MotionEvent.obtain(e)
                c.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(c)
                c.recycle()
            }
            return true
        }
        if (scaling) return true
        return super.dispatchTouchEvent(e)
    }
}

/** Pembaca PDF ringan: halaman dirender satu per satu saat di-scroll. Pinch / ketuk dua kali untuk zoom. */
class ViewerActivity : AppCompatActivity() {

    /** Tutup = mengecil kembali ke ikon/kartu asalnya ([Hero]); tanpa asal → tutup biasa. */
    override fun finish() { if (!Hero.close(this)) super.finish() }
    companion object {
        /** Langsung buka dialog cetak (Simpan sebagai PDF) setelah dokumen Office selesai tampil. */
        const val EXTRA_AUTO_PRINT = "auto_print"
        /** Jeda tanya "sudah selesai ditata?" ke halaman Office (lihat revealWhenReady). */
        private const val OFFICE_READY_POLL_MS = 100L
        /** Batas paling lama kerangka memuat menutupi dokumen Office yang sudah dimuat WebView. */
        private const val OFFICE_REVEAL_MAX_MS = 20_000L
        /** Setelah ini berhenti menanyai halaman (dokumen tak pernah melapor siap) — tidak memboroskan baterai. */
        private const val OFFICE_READY_GIVE_UP_MS = 180_000L
    }

    /**
     * Dokumen Office: lembar DepUp "Cetak & PDF" — simpan PDF langsung, atau lembar Cetak DepUp (dokumen dijadikan PDF
     * dulu, lalu halaman/salinan/kertas/warna dipilih di sana). Gagal jadi PDF → layar cetak sistem langsung.
     */
    private fun officePrint(wv: android.webkit.WebView, name: String) =
        printChoiceSheet(name, onPdf = { officeSavePdf(wv, name) }, onPrint = { printWebView(wv, name) { OfficeView.print(this, wv, name) } })

    /** Simpan sebagai PDF tanpa dialog cetak sistem (ukuran halaman = dokumen); gagal → dialog sistem. */
    private fun officeSavePdf(wv: android.webkit.WebView, name: String) {
        val d = busy("Membuat PDF…")
        PdfExport.write(this, wv, name) { f ->
            try { d.dismiss() } catch (_: Exception) {}
            if (f != null) pdfReadySheet(f)
            else {
                toast("Pilih “Simpan sebagai PDF” di dialog cetak")
                OfficeView.print(this, wv, name)
            }
        }
    }

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val lock = Any()
    private val exec = Executors.newSingleThreadExecutor()
    private val cache = object : LruCache<Int, Bitmap>(Perf.bitmapCacheBytes()) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private var baseW = 1080
    private var zoom = 1f
    /**
     * Tinggi/lebar halaman. Halaman yang belum dirender langsung diberi tinggi perkiraan (rasio halaman pertama, lalu
     * rasio aslinya begitu diketahui) — saat menggulir, halaman tidak lagi "melompat" dari 320dp ke tinggi sebenarnya.
     */
    @Volatile private var aspect0 = 1.4142f
    @Volatile private var aspects = FloatArray(0)
    @Volatile private var gen = 0
    /** Arah gulir terakhir (+1 ke bawah, −1 ke atas): halaman berikutnya di arah itu dirender lebih dulu ([prefetch]). */
    @Volatile private var scrollDir = 1
    /** Render halaman TERLIHAT yang masih antre di [exec]; pra-render hanya berjalan bila 0 (tidak menyerobot). */
    private val visibleQueued = java.util.concurrent.atomic.AtomicInteger()
    /** Bitmap kerja PdfRenderer yang dipakai ulang antarhalaman (hanya dibaca/ditulis thread [exec]). */
    @Volatile private var scratch: Bitmap? = null
    private val trimHook: () -> Unit = { scratch = null; runOnUiThread { cache.evictAll() } }
    private lateinit var rv: RecyclerView
    private lateinit var scroll: PinchScroll
    private val pageAdapter = PageAdapter()
    private var total = 0
    private var curPage = 0
    private var night = false
    private var marked = false
    private var uriStr = ""
    private var mimeStr = PDF
    private lateinit var counter: TextView
    private lateinit var moonBtn: ImageView
    private lateinit var markBtn: ImageView
    /** Bilah atas (satu untuk SEMUA jenis berkas — dulu PDF & Office punya susunan berbeda). */
    private lateinit var bar: LinearLayout
    private lateinit var subTv: TextView
    /** Tombol-tombol bilah atas (ukurannya dipadatkan saat layar mendatar). */
    private val barBtns = ArrayList<View>()
    private var editBtn: View? = null
    /** PDF asli terkunci password (yang tampil = salinan terdekripsi di cache): tidak boleh diedit/diekstrak, dibagikan dalam bentuk ASLI terkunci. */
    private var lockedSource: android.net.Uri? = null
    /** Word yang hanya bisa diedit dengan password (lihat [DocxProtect]). */
    private var secureDocx = false
    /** Dokumen terkunci dalam bentuk apa pun → mode aman (tanpa tangkapan layar, salin, cetak, simpan sebagai). */
    private val secure get() = lockedSource != null || sealedDoc != null || secureDocx
    private val guard = SecureGuard(this)

    override fun onPause() { super.onPause(); if (guard.on) guard.onPause() }

    // Asisten AI / Assist API ("tanya tentang layar ini"): dokumen terkunci tidak diberikan sebagai konteks.
    override fun onProvideAssistData(data: Bundle) { if (!secure) super.onProvideAssistData(data) else data.clear() }
    override fun onProvideAssistContent(outContent: android.app.assist.AssistContent) {
        if (secure) try { outContent.webUri = null; outContent.clipData = null; outContent.intent = null; outContent.structuredData = null } catch (_: Throwable) {}
        else super.onProvideAssistContent(outContent)
    }
    private val forceUpdate = ForceUpdate(this)
    override fun onResume() { super.onResume(); forceUpdate.check(); if (guard.on) guard.onResume() }
    override fun onMultiWindowModeChanged(inMulti: Boolean, cfg: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(inMulti, cfg); if (guard.on) guard.onMultiWindow()
    }

    /** Tampilan Word terkunci: seleksi teks (salin) dimatikan. */
    private fun lockWeb(wv: android.webkit.WebView) {
        wv.setOnLongClickListener { true }
        wv.isLongClickable = false
        wv.isHapticFeedbackEnabled = false
        val js = "(function(){var s=document.createElement('style');s.textContent='*{-webkit-user-select:none!important;user-select:none!important;-webkit-touch-callout:none!important}';(document.head||document.documentElement).appendChild(s);document.addEventListener('copy',function(e){e.preventDefault()},true);document.addEventListener('contextmenu',function(e){e.preventDefault()},true);})()"
        wv.evaluateJavascript(js, null)
        wv.postDelayed({ try { wv.evaluateJavascript(js, null) } catch (_: Throwable) {} }, 800)
    }
    private var printBtn: View? = null
    private var signBtn: View? = null
    /** Garis kemajuan baca tipis di bawah bilah atas (pengganti baris status PDF yang memakan tempat). */
    private var progFill: View? = null
    private var progLine: View? = null
    /** Kontrol melayang PDF (navigasi halaman & bilah zoom). Saat HP dimiringkan, disembunyikan selama menggulir. */
    private val floats = ArrayList<View>()
    private val showFloats = Runnable { setFloatsShown(true) }
    private lateinit var pageBadge: TextView
    private lateinit var zoomLabel: TextView
    /** Dokumen Terlindungi yang sedang dibuka: paket terenkripsinya diurai SEKALI dan dipakai ulang (lihat [ProtectedDoc.Sealed]). */
    @Volatile private var sealedDoc: ProtectedDoc.Sealed? = null
    /**
     * Kunci Dokumen Terlindungi v3 sesi ini (dari kode akses / kunci yang diingat). Dipakai ulang untuk cek password guru
     * & ekspor tanpa PBKDF2 600.000 iterasi lagi (dulu ±1–3 detik per aksi di HP kelas bawah). Dihapus di onDestroy.
     */
    @Volatile private var docKeys: SecurePackage.Keys? = null
    /** Proteksi Word ("hanya bisa diedit dengan password") — untuk memverifikasi password sebelum berbagi/ekspor. */
    private var docxProt: DocxProtect.Prot? = null
    /** Berkas yang dibuka pengguna (bukan salinan cache / terdekripsi). */
    private var srcUri: android.net.Uri? = null
    private var gateFails = 0
    private var gateLockUntil = 0L

    /**
     * Berkas yang boleh DIBAGIKAN: untuk dokumen terkunci selalu bentuk ASLI yang masih terenkripsi/terkunci,
     * tidak pernah salinan terdekripsi di cache (dulu Dokumen Terlindungi ikut terbagi dalam bentuk terbuka).
     */
    private fun shareTarget(viewUri: android.net.Uri): android.net.Uri = when {
        sealedDoc != null -> srcUri ?: viewUri
        lockedSource != null -> lockedSource!!
        // salinan cache biasa ("open_…") dari berkas asli: bagikan berkas ASLINYA, supaya penerima melihat nama
        // aslinya (bukan "open_nama.pdf") dan tidak bergantung pada salinan sementara
        srcUri?.scheme == "content" && viewUri.scheme == "file" &&
            (viewUri.lastPathSegment ?: "").startsWith("open_") -> srcUri!!
        else -> viewUri
    }

    /** Password pemilik/guru benar? Dokumen Terlindungi: password edit guru; PDF terkunci: password PEMILIK; Word: password edit. */
    private fun ownerPasswordOk(pw: String): Boolean {
        if (pw.isEmpty()) return false
        sealedDoc?.let { return it.editPasswordOk(docKeys, pw) }
        lockedSource?.let { src ->
            return try {
                val b = Files.readOrNull(this@ViewerActivity, src) ?: return false
                PdfFile.open(b, pw).ownerAuth
            } catch (_: Throwable) { false }
        }
        docxProt?.let { return it.check(pw) }
        return false
    }

    /**
     * Gerbang untuk SEMUA fitur yang membagikan / mengekspor / menyimpan isi dokumen (bagikan, cetak, sedot foto,
     * susun halaman, tanda tangan, ekspor asli). Dokumen biasa langsung lanjut; dokumen terkunci wajib password
     * pemilik/guru. Salah 5× → dikunci 30 detik (menahan tebak-tebakan).
     */
    private fun requirePassword(what: String, action: () -> Unit) {
        if (!secure) { action(); return }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < gateLockUntil) { toast("Terlalu banyak percobaan. Coba lagi dalam ${(gateLockUntil - now) / 1000 + 1} detik."); return }
        val pwField = field(when { sealedDoc != null -> "Password Edit Guru"; docxProt != null -> "Password Edit Dokumen"; else -> "Password Pemilik PDF" }, pin = false).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val d = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(what)
            .setView(vbox(16).apply {
                setPadding(dp(16), dp(16), dp(16), dp(16))
                add(tv("Dokumen ini terlindungi. Masukkan password pemilik/guru untuk melanjutkan.", 13f, C.TEXT))
                add(pwField, top = 8)
            })
            .setPositiveButton("Lanjut") { _, _ ->
                val pw = pwField.text.toString()
                work("Memeriksa password…", { ownerPasswordOk(pw) }) { r ->
                    if (r.getOrDefault(false)) { gateFails = 0; action() }
                    else {
                        gateFails++
                        if (gateFails >= 5) { gateFails = 0; gateLockUntil = android.os.SystemClock.elapsedRealtime() + 30_000L }
                        toast("Password salah")
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .create()
        d.inheritSecure(this)
        d.show()
    }
    private val invert = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f
    )))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Kembali: pratinjau prediktif (Android 14+) — layar mengecil mengikuti ibu jari
        onBackPressedDispatcher.addCallback(this, PreviewBack(this) { finish() })
        val rawUri = intent.data
        if (rawUri == null) { finish(); return }
        // Anti intent-injection: aplikasi lain tidak boleh menyuruh pembaca membuka berkas privat DepUp
        // (brankas, cache terdekripsi, setelan) lewat URI file://.
        if (!Integrity.isInternal(intent) && Integrity.isPrivateFile(this, rawUri)) {
            toast("Berkas tidak bisa dibuka dari aplikasi lain.")
            finish(); return
        }
        Perf.onTrim(trimHook)
        // Penyalinan ke cache bisa lama untuk berkas besar (mis. PDF 100 MB dari Drive/WhatsApp): jalankan di latar
        // dengan layar memuat, jangan di main thread (dulu bisa memicu "Aplikasi tidak merespons").
        setContentView(openingView(Files.nameOf(this, rawUri)))
        Thread {
            var rawBytes = ByteArray(0)
            try {
                // Hanya PDF yang bisa berupa Dokumen Terlindungi: Word/Excel/gambar tidak perlu dimuat utuh ke RAM
                // (dulu SEMUA berkas dibaca penuh di sini — berkas besar memicu kehabisan memori & aplikasi tertutup).
                if (looksPdf(rawUri)) rawBytes = Files.readOrNull(this@ViewerActivity, rawUri) ?: ByteArray(0)
            } catch (_: Throwable) { rawBytes = ByteArray(0) }

            // Dokumen Terlindungi diurai SEKALI di sini (dulu 3× + sekali lagi di thread utama). Salinan berkas mentah
            // langsung dilepas: yang disimpan hanya paket terenkripsinya — memori puncak saat membuka jauh lebih kecil.
            var sealed: ProtectedDoc.Sealed? = null
            var sealError: Throwable? = null
            try { sealed = ProtectedDoc.parse(rawBytes) } catch (e: Throwable) { sealError = e }
            rawBytes = ByteArray(0)

            var uri = Files.cacheCopy(this, rawUri)
            if (uri.scheme == "file") uri.path?.let { DocxProtect.of(java.io.File(it)) }?.takeIf { it.hasPassword && !it.tracksOnly }?.let { docxProt = it; secureDocx = true }
            var protectedPdf: OpenedPdf? = null
            if (sealed != null || sealError != null) {
                sealedDoc = sealed
                try {
                    val decryptedBytes = openProtectedWithCode(sealed ?: throw sealError!!) ?: run {
                        runOnUiThread { if (!isFinishing && !isDestroyed) finish() }
                        return@Thread
                    }
                    try {
                        val fd = IntegrityNative.createSealedMemfd(decryptedBytes)
                        if (fd < 0) throw SecurityException("Penyimpanan memori aman tidak tersedia.")
                        protectedPdf = openPdfDescriptor(ParcelFileDescriptor.adoptFd(fd))
                        if (protectedPdf?.renderer == null) throw SecurityException("PDF terlindungi tidak dapat dirender dari memori aman.")
                    } finally {
                        decryptedBytes.fill(0)
                    }
                } catch (e: Throwable) {
                    protectedPdf?.close()
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            androidx.appcompat.app.AlertDialog.Builder(this)
                                .setTitle("Akses Ditolak / Modifikasi Terdeteksi")
                                .setMessage(e.message ?: "Dokumen telah dimodifikasi di luar DepUp Office atau integritas gagal diverifikasi.")
                                .setCancelable(false)
                                .setPositiveButton("Tutup") { _, _ -> finish() }
                                .show()
                        }
                    }
                    return@Thread
                }
            }

            // .exe hasil "PDF to EXE": ambil PDF aslinya lalu tampilkan seperti PDF biasa (dulu jatuh ke pratinjau Word kosong).
            if (isExe(uri, Files.nameOf(this, rawUri))) exeAsPdf(uri, Files.nameOf(this, rawUri))?.let { uri = it }
            // PDF juga DIBUKA di latar: PdfRenderer membaca struktur seluruh berkas, untuk PDF ratusan halaman bisa
            // ratusan milidetik — dulu dikerjakan di main thread sehingga layar sempat membeku.
            val pdf = protectedPdf ?: openPdf(uri)
            val u = uri
            // PDF terenkripsi: PdfRenderer menolak. Coba tanpa password (PDF yang hanya dibatasi izin), selain itu minta.
            Hero.awaitOpen(this)   // layar pembaca dibangun setelah animasi buka selesai
            if (pdf.locked) {
                val dec = try { decryptInMemory(u, "") } catch (error: Throwable) {
                    runOnUiThread { if (!isFinishing && !isDestroyed) { toast("Tidak bisa membuka PDF dari memori aman."); finish() } }
                    return@Thread
                }
                if (dec != null) { pdf.close(); runOnUiThread { lockedSource = rawUri; if (isFinishing || isDestroyed) dec.close() else build(rawUri, u, dec) }; return@Thread }
                runOnUiThread { if (!isFinishing && !isDestroyed) askPassword(rawUri, u, pdf, false) }
                return@Thread
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) pdf.close() else build(rawUri, u, pdf)
            }
        }.start()
    }

    /**
     * Buka Dokumen Terlindungi di thread latar. v3: (1) kunci yang diingat perangkat — tanpa PBKDF2, (2) kode lama yang
     * diingat (format simpan lama; berhasil → diganti kunci), (3) minta kode ke pengguna (maks. 8 percobaan). Kunci yang
     * berhasil disimpan di [docKeys] untuk sesi ini. Mengembalikan null bila pengguna membatalkan atau layar ditutup.
     */
    private fun openProtectedWithCode(sealed: ProtectedDoc.Sealed): ByteArray? {
        if (sealed.version != 3) return sealed.openLegacy()
        AccessCodeVault.loadIkm(this, sealed.meta)?.let { ikm ->
            val keys = try { sealed.keys(ikm) } finally { ikm.fill(0) }
            val plain = try { sealed.open(keys) } catch (e: Throwable) { keys.wipe(); throw e }
            if (plain != null) { docKeys = keys; return plain }
            keys.wipe()
            AccessCodeVault.forget(this, sealed.docId)   // kunci usang / dokumen dibuat ulang: minta kode lagi
        }
        var code: String? = AccessCodeVault.load(this, sealed.docId)
        var fromVault = code != null
        var remember = fromVault
        var wrong = false
        for (attempt in 0 until 8) {
            if (code == null) {
                val latch = java.util.concurrent.CountDownLatch(1)
                var picked: Pair<String, Boolean>? = null
                runOnUiThread {
                    AccessCodeUi.ask(this, wrong, { c, r -> picked = c to r; latch.countDown() }, { latch.countDown() })
                }
                while (!latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    if (isFinishing || isDestroyed) return null
                }
                val p = picked ?: return null
                code = p.first; remember = p.second; fromVault = false
            }
            try {
                val ikm = sealed.ikmForCode(code)   // PBKDF2: langkah mahal, hanya saat kode benar-benar diketik / dimigrasi
                try {
                    val keys = sealed.keys(ikm)
                    val plain = try { sealed.open(keys) } catch (e: Throwable) { keys.wipe(); throw e }
                    if (plain != null) {
                        docKeys = keys
                        if (remember) AccessCodeVault.saveIkm(this, sealed.meta, ikm) else AccessCodeVault.forget(this, sealed.docId)
                        return plain
                    }
                    keys.wipe()
                    throw SecurePackage.AccessCodeException("Kode akses salah, atau dokumen telah diubah di luar DepUp Office.", missing = false)
                } finally { ikm.fill(0) }
            } catch (e: SecurePackage.AccessCodeException) {
                if (fromVault) AccessCodeVault.forget(this, sealed.docId)
                code = null; wrong = !e.missing
                if (attempt >= 3) Thread.sleep(1_000L * (attempt - 2))   // perlambat tebakan beruntun
            }
        }
        throw SecurityException("Terlalu banyak percobaan kode akses. Tutup dan buka kembali dokumen.")
    }

    /** Isi asli Dokumen Terlindungi untuk ekspor (setelah password guru benar): kunci sesi, tanpa PBKDF2 ulang. */
    private fun exportPlain(sd: ProtectedDoc.Sealed): ByteArray {
        if (sd.version != 3) return sd.openLegacy()
        val keys = docKeys ?: throw SecurityException("Kunci dokumen tidak tersedia. Tutup lalu buka kembali dokumen.")
        return sd.open(keys) ?: throw SecurityException("Dokumen tidak autentik atau telah diubah.")
    }

    /** Decrypts password PDFs into a sealed anonymous memfd; plaintext never gets a filesystem path. */
    private fun decryptInMemory(uri: android.net.Uri, pw: String): OpenedPdf? {
        val encryptedBytes = Files.readOrNull(this@ViewerActivity, uri) ?: return null
        try {
            val file = try { PdfFile.open(encryptedBytes, pw) } catch (_: Throwable) { return null }
            if (!file.encrypted) return null
            val output = ZeroingByteArrayOutputStream()
            var plaintext: ByteArray? = null
            try {
                FormSee.open(file, output)
                plaintext = output.toByteArray()
                val fd = IntegrityNative.createSealedMemfd(plaintext)
                if (fd < 0) throw SecurityException("Penyimpanan memori aman tidak tersedia.")
                return openPdfDescriptor(ParcelFileDescriptor.adoptFd(fd))
            } finally {
                plaintext?.fill(0)
                output.wipe()
            }
        } finally {
            encryptedBytes.fill(0)
        }
    }

    private fun askPassword(rawUri: android.net.Uri, uri: android.net.Uri, locked: OpenedPdf, wrong: Boolean) {
        val f = android.widget.EditText(this).glassMenu().apply {
            hint = "Password PDF"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(C.TEXT); setHintTextColor(C.MUTED)
        }
        val box = vbox(20)
        box.add(tv(if (wrong) "Password salah. Coba lagi." else "Dokumen ini dikunci password. Masukkan password untuk membukanya.", 13f, if (wrong) C.RED else C.MUTED))
        box.add(f, top = 8)
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("PDF terkunci").setView(box).setCancelable(false)
            .setPositiveButton("Buka") { _, _ ->
                val pw = f.text.toString()
                Thread {
                    var openFailure: Throwable? = null
                    val dec = try { decryptInMemory(uri, pw) } catch (error: Throwable) { openFailure = error; null }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (openFailure != null) { locked.close(); toast("Tidak bisa membuka PDF dari memori aman."); finish() }
                        else if (dec == null) askPassword(rawUri, uri, locked, true)
                        else { locked.close(); lockedSource = rawUri; build(rawUri, uri, dec) }
                    }
                }.start()
            }
            .setNegativeButton("Batal") { _, _ -> build(rawUri, uri, locked) }
            .show()
    }

    /** Nama tampilan & jenis pengganti bila .exe berhasil diubah jadi PDF (lihat [exeAsPdf]). */
    private var nameOverride: String? = null
    private var exeError: String? = null

    /** Berkas program Windows: berakhiran .exe atau berkepala "MZ". */
    private fun isExe(uri: android.net.Uri, name: String): Boolean {
        if (name.endsWith(".exe", ignoreCase = true)) return true
        return try {
            contentResolver.openInputStream(uri)?.use { val h = ByteArray(2); it.read(h) == 2 && h[0] == 'M'.code.toByte() && h[1] == 'Z'.code.toByte() } ?: false
        } catch (_: Exception) { false }
    }

    /** 1 KB pertama berkas memuat penanda "%PDF-" (PDF boleh diawali sampah sebelum penandanya). */
    private fun looksPdf(uri: android.net.Uri): Boolean = try {
        contentResolver.openInputStream(uri)?.use { ins ->
            val b = ByteArray(1024); var n = 0
            while (n < b.size) { val r = ins.read(b, n, b.size - n); if (r <= 0) break; n += r }
            String(b, 0, n, Charsets.ISO_8859_1).contains("%PDF-")
        } ?: false
    } catch (_: Exception) { false }

    /** Ambil PDF dari .exe ke cache; null (dan [exeError] terisi) bila gagal. Dijalankan di thread latar. */
    private fun exeAsPdf(uri: android.net.Uri, name: String): android.net.Uri? = try {
        val bytes = Files.readOrNull(this@ViewerActivity, uri) ?: throw IllegalStateException("Berkas tidak bisa dibaca")
        val r = ExeToPdf.extract(bytes)
        val dir = java.io.File(cacheDir, "exe_pdf").apply { mkdirs() }
        val out = java.io.File(dir, Files.baseName(name).ifBlank { "dokumen" } + ".pdf")
        out.writeBytes(r.pdf)
        nameOverride = name.substringBeforeLast('.').ifBlank { "dokumen" } + ".pdf"
        android.net.Uri.fromFile(out)
    } catch (e: Throwable) {
        exeError = if (e is OutOfMemoryError) "Memori tidak cukup untuk membuka berkas ini." else e.message ?: "PDF tidak ditemukan di berkas ini."
        null
    }

    /** Hasil membuka PDF di thread latar. [aspect] = tinggi/lebar halaman pertama (0 bila tidak diketahui). */
    private class OpenedPdf(val pfd: ParcelFileDescriptor?, val renderer: PdfRenderer?, val locked: Boolean, val aspect: Float) {
        fun close() {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
        }
    }

    private fun openPdf(uri: android.net.Uri): OpenedPdf {
        var fd: ParcelFileDescriptor? = null
        return try {
            fd = contentResolver.openFileDescriptor(uri, "r")
            if (fd == null) OpenedPdf(null, null, false, 0f) else {
                val r = PdfRenderer(fd)
                var a = 0f
                if (r.pageCount > 0) try {
                    val pg = r.openPage(0)
                    try { if (pg.width > 0) a = pg.height.toFloat() / pg.width } finally { pg.close() }
                } catch (_: Exception) {}
                OpenedPdf(fd, r, false, a)
            }
        } catch (_: SecurityException) {
            try { fd?.close() } catch (_: Exception) {}
            OpenedPdf(null, null, true, 0f)
        } catch (_: Exception) {
            try { fd?.close() } catch (_: Exception) {}
            OpenedPdf(null, null, false, 0f)
        }
    }

    /** Renders protected plaintext only from an anonymous, sealed memfd; never creates a cache file. */
    private fun openPdfDescriptor(fd: ParcelFileDescriptor): OpenedPdf {
        return try {
            val r = PdfRenderer(fd)
            var a = 0f
            if (r.pageCount > 0) {
                val page = r.openPage(0)
                try { if (page.width > 0) a = page.height.toFloat() / page.width } finally { page.close() }
            }
            OpenedPdf(fd, r, false, a)
        } catch (error: Throwable) {
            try { fd.close() } catch (_: Throwable) {}
            throw error
        }
    }

    /** Kerangka halaman PDF tampil seketika; putaran hanya bila memuat > 300 ms (lihat loadingShell). */
    private fun openingView(name: String): View = loadingShell("Membuka $name…", SHELL_PDF, C.CANVAS)

    private fun build(rawUri: android.net.Uri, uri: android.net.Uri, pdf: OpenedPdf) {
        srcUri = rawUri
        if (secure) { guard.netWatch = sealedDoc != null; guard.enable(); AiShield.protect(this) }

        val name = nameOverride ?: Files.nameOf(this, rawUri)   // nama berkas ASLI (bukan "open_xxx" dari salinan cache)
        val mime = if (nameOverride != null) PDF else intent.getStringExtra("mime") ?: Files.mimeOf(this, uri)
        mimeStr = mime
        paperTheme = PdfSettings.readerTheme(this)
        night = paperTheme == 1
        zoom = PdfSettings.defaultZoom(this).coerceIn(0.5f, 2.5f)

        baseW = resources.displayMetrics.widthPixels
        uriStr = uri.toString()

        var isPdfLoaded = false
        synchronized(lock) { pfd = pdf.pfd; renderer = pdf.renderer }
        pdf.renderer?.let { r ->
            total = r.pageCount
            isPdfLoaded = true
            aspect0 = if (pdf.aspect > 0f) pdf.aspect else 1.4142f
            aspects = FloatArray(total)
        }
        if (pdf.locked) toast("Dokumen ini dilindungi kata sandi (Password Protected)")

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.CANVAS) }

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.SURFACE)
        }
        // Gaya kaca yang sama dengan editor: tombol kembali bulat, semua aksi dalam satu kapsul ikon
        val caps = navCapsule()
        fun barBtn(v: View, @Suppress("UNUSED_PARAMETER") w: Int = 40): View {
            val p = dp(9); v.setPadding(p, p, p, p)
            v.background = rippleBg(100)
            caps.add(v, w = dp(40), h = dp(40)); barBtns.add(v); return v
        }
        bar.add(navCircle(R.drawable.ic_back, "Kembali") { finish() }, w = dp(40), h = dp(40))
        val tcol = vbox()
        val trow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        trow.add(tv(name, 16f, C.TEXT, true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, w = 0, weight = 1f)
        counter = pill(if (isPdfLoaded) "Hal 1 / $total" else "", C.ACCENT, C.BLUE_BG, 10f).apply { visibility = if (isPdfLoaded) View.VISIBLE else View.GONE }
        trow.add(counter, w = WRAP, side = 6)
        tcol.add(trow)
        // keterangan jenis berkas yang konsisten (dulu: "Depup Office Reader" di bilah + label terpisah di strip)
        subTv = tv(when {
            isPdfLoaded -> "PDF • $total halaman"
            mime.startsWith("image/") -> "Gambar"
            exeError != null -> "Program Windows (.exe)"
            else -> when (OfficeView.kindOf(name, mime)) { "docx" -> "Dokumen Word"; "xlsx" -> "Lembar kerja Excel"; "pptx" -> "Presentasi PowerPoint"; else -> "Dokumen" }
        }, 12f, C.MUTED).apply { maxLines = 1 }
        tcol.add(subTv)
        bar.add(tcol, w = 0, weight = 1f, side = 10)
        moonBtn = icon(R.drawable.ic_moon, C.TEXT, 22).asButton("Mode baca malam").apply {
            setOnClickListener { toggleNight() }
        }
        barBtn(moonBtn).visibility = if (isPdfLoaded) View.VISIBLE else View.GONE
        paintMoon()
        // aksi dokumen Office (diaktifkan oleh renderOffice) — dulu di strip kedua yang memakan tinggi layar
        editBtn = barBtn(icon(R.drawable.ic_edit, C.ACCENT, 22).asButton("Edit dokumen")).apply { visibility = View.GONE }
        printBtn = barBtn(icon(R.drawable.ic_print, C.TEXT, 22).asButton("Cetak / simpan PDF").apply {
            setOnClickListener { requirePassword("Cetak Dokumen") { officeWeb?.let { officePrint(it, name) } ?: toast("Dokumen masih disiapkan") } }
        }).apply { visibility = View.GONE }
        marked = Meta.isMarked(this, uriStr)
        markBtn = icon(if (marked) R.drawable.ic_bookmark else R.drawable.ic_bookmark_off, if (marked) C.ACCENT else C.TEXT, 22).asButton(if (marked) "Hapus tanda" else "Tandai dokumen").apply {
            setOnClickListener {
                contentDescription = if (!marked) "Hapus tanda" else "Tandai dokumen"
                marked = Meta.toggleMark(this@ViewerActivity, uriStr)
                setImageResource(if (marked) R.drawable.ic_bookmark else R.drawable.ic_bookmark_off)
                setColorFilter(if (marked) C.ACCENT else C.TEXT)
            }
        }
        barBtn(markBtn)
        signBtn = barBtn(icon(R.drawable.ic_sign, C.ACCENT, 22).asButton("Tanda tangan & edit PDF").apply {
            setOnClickListener { requirePassword("Tanda Tangan & Edit PDF") { showPdfEditDialog(uri, name) } }
        }).apply { visibility = if (isPdfLoaded && !secure) View.VISIBLE else View.GONE }

        barBtn(icon(R.drawable.ic_more, C.TEXT, 22).asButton("Opsi lain").apply {
            setOnClickListener { v ->
                val pm = android.widget.PopupMenu(this@ViewerActivity, v)
                val office = officeWeb != null
                val sd = sealedDoc
                if (sd != null) {
                    // Yang dibagikan selalu berkas TERENKRIPSI aslinya; pembaca tetap butuh kode akses.
                    pm.menu.add(0, 1, 0, "Bagikan dokumen terlindungi")
                    pm.menu.add(0, 9, 1, "Ekspor PDF Asli (password guru)")
                    pm.menu.add(0, 6, 2, "Pengaturan Reader PDF")
                    if (sd.version == 3) pm.menu.add(0, 12, 3, "Lupakan kode akses di perangkat ini")
                    pm.setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            1 -> try { Files.share(this@ViewerActivity, srcUri ?: rawUri, mime, false) }
                                catch (_: Exception) { toast("Tidak bisa membagikan dokumen") }
                            9 -> requirePassword("Ekspor PDF Asli") {
                                work("Mengekspor PDF asli…", {
                                    val out = Files.namedOut(this@ViewerActivity, "Asli_" + Files.baseName(name), "pdf")
                                    val plain = exportPlain(sd)
                                    try { out.writeBytes(plain) } finally { plain.fill(0) }
                                    out
                                }) { r ->
                                    r.onSuccess { out ->
                                        toast("PDF asli diekspor ke Documents/DepUp Office!")
                                        Files.open(this@ViewerActivity, Files.uriFor(this@ViewerActivity, out), PDF)
                                    }.onFailure { toast("Gagal mengekspor: ${it.message}") }
                                }
                            }
                            6 -> showPdfSettingsSheet()
                            12 -> {
                                try { AccessCodeVault.forget(this@ViewerActivity, sd.docId) } catch (_: Throwable) {}
                                toast("Kode akses tidak lagi diingat di perangkat ini")
                            }
                        }
                        true
                    }
                    pm.show()
                    return@setOnClickListener
                }
                // Dokumen terkunci: fitur bagikan/ekspor tetap ada tetapi meminta password pemilik/guru (lihat requirePassword).
                // dikunci: ikon gembok dari paket ikon (bukan emoji) di ujung nama menu
                fun locked(t: String): CharSequence = if (secure) withIcon(t, R.drawable.ic_lock, C.MUTED, 15) else t
                pm.menu.add(0, 1, 0, locked("Bagikan"))
                pm.menu.add(0, 2, 1, locked("Cetak Dokumen"))
                reads?.let { r ->
                    if (r.headCount > 0) pm.menu.add(0, 16, 2, "Daftar Judul (${r.headCount})")
                    if (r.talks.isNotEmpty()) pm.menu.add(0, 14, 2, "Komentar (${r.talks.size})")
                    if (r.noteCount > 0) pm.menu.add(0, 15, 2, "Catatan Kaki dan Akhir (${r.noteCount})")
                }
                if (isPdfLoaded) pm.menu.add(0, 8, 2, "Bacakan Suara (Voice Reader)")
                if (isPdfLoaded) pm.menu.add(0, 13, 3, locked("Isi Formulir"))
                if (isPdfLoaded) pm.menu.add(0, 3, 3, locked("Tanda Tangan & Edit PDF"))
                if (!secure) pm.menu.add(0, 4, 4, "Ubah Nama Berkas")
                if (isPdfLoaded) pm.menu.add(0, 5, 5, "Lompat Halaman")
                if (isPdfLoaded) pm.menu.add(0, 6, 6, "Pengaturan Reader PDF")
                if (isPdfLoaded) pm.menu.add(0, 7, 7, locked("Sedot Foto / Ekstrak Gambar"))
                if (isPdfLoaded) pm.menu.add(0, 10, 8, locked("Susun & Putar Halaman"))
                if (isPdfLoaded) pm.menu.add(0, 11, 9, "Mode Slideshow & Presentasi")
                if (sealedDoc != null) {
                    pm.menu.add(0, 9, 10, "Ekspor PDF Asli (Password Guru)")
                }
                pm.setOnMenuItemClickListener { m ->
                    try {
                        when (m.itemId) {
                            1 -> requirePassword("Bagikan Dokumen") { try { Files.share(this@ViewerActivity, shareTarget(uri), mime, false) } catch (_: Exception) { toast("Tidak bisa dibagikan") } }
                            2 -> requirePassword("Cetak Dokumen") { if (office) officeWeb?.let { officePrint(it, name) } else printPdfUri(uri, name) }
                            8 -> startVoiceReaderForPdf(uri, name)
                            14 -> reads?.list()
                            15 -> reads?.notes()
                            16 -> reads?.outline()
                            13 -> requirePassword("Isi Formulir") { fillForm(rawUri, uri) }
                            3 -> requirePassword("Tanda Tangan & Edit PDF") { showPdfEditDialog(uri, name) }
                            4 -> showRenameDialog(rawUri, uri, name)
                            5 -> showJumpPageDialog()
                            6 -> showPdfSettingsSheet()
                            7 -> requirePassword("Sedot Foto / Ekstrak Gambar") {
                                val base = Files.baseName(name)
                                work("Menyedot semua gambar dari PDF…", {
                                    Pdf.extractImagesFromPdf(this@ViewerActivity, uri, base)
                                }) { r ->
                                    r.onSuccess { count ->
                                        toast("$count gambar diekstrak ke Documents/DepUp Office/Gambar!")
                                    }.onFailure { fail(it) }
                                }
                            }
                            9 -> {
                                val bytes = sealedDoc ?: return@setOnMenuItemClickListener true
                                requirePassword("Ekspor PDF Asli") {
                                    work("Mengekspor PDF asli…", {
                                        val out = Files.namedOut(this@ViewerActivity, "Asli_" + Files.baseName(name), "pdf")
                                        val plain = exportPlain(bytes)
                                        try { out.writeBytes(plain) } finally { plain.fill(0) }
                                        out
                                    }) { r ->
                                        r.onSuccess { out ->
                                            toast("PDF asli diekspor ke Documents/DepUp Office!")
                                            Files.open(this@ViewerActivity, Files.uriFor(this@ViewerActivity, out), PDF)
                                        }.onFailure { toast("Gagal mengekspor: ${it.message}") }
                                    }
                                }
                            }
                            10 -> requirePassword("Susun & Putar Halaman") {
                                PdfTools.showOrganizeSheet(this@ViewerActivity, uri) { out ->
                                    toast("PDF baru disimpan ke Documents/DepUp Office!")
                                    Files.open(this@ViewerActivity, Files.uriFor(this@ViewerActivity, out), PDF)
                                }
                            }
                            11 -> PresenterSlideshowManager.startSlideshow(this@ViewerActivity, uri, name)
                            else -> {}
                        }
                    } catch (_: Exception) { toast("Tidak bisa dijalankan") }
                    true
                }
                pm.show()
            }
        }, 42)
        bar.addView(caps, LinearLayout.LayoutParams(WRAP, dp(42)))
        root.add(bar)

        val stage = FrameLayout(this)

        // kemajuan baca: garis tipis selebar layar (dulu baris status sendiri ±36 dp) — PDF & dokumen Office sama
        val line = FrameLayout(this).apply { setBackgroundColor(C.TRACK); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        progFill = View(this).apply { setBackgroundColor(C.ACCENT); pivotX = 0f; scaleX = 0f }
        line.addView(progFill, FrameLayout.LayoutParams(MATCH, MATCH))
        root.add(line, h = max(2, dp(1) * 3 / 2))
        progLine = line
        if (!isPdfLoaded) line.visibility = View.GONE

        if (isPdfLoaded) {
            updateProgress(0)

            val lm = LinearLayoutManager(this)
            rv = RecyclerView(this).apply {
                layoutManager = lm
                adapter = pageAdapter
                setItemViewCacheSize(2)
                // Android's edge stretch makes the document appear to bounce at scroll limits.
                overScrollMode = View.OVER_SCROLL_NEVER
                addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) {
                        if (dy != 0) scrollDir = if (dy > 0) 1 else -1
                        val p = lm.findFirstVisibleItemPosition()
                        // Label & progres hanya diperbarui saat halaman BERGANTI. Dulu di setiap frame gulir: setText pada
                        // label selebar isinya (WRAP) selalu memicu requestLayout → seluruh layar diukur & ditata ulang
                        // tiap frame, beban yang terasa di HP kelas bawah.
                        if (p >= 0 && p != curPage) {
                            curPage = p; counter.text = "Hal ${p + 1} / $total"; updateProgress(p)
                            pageBadge.rollTo(p + 1)   // nomor halaman bergulir seperti odometer, bukan berganti mendadak
                            pageBadge.boing(0.8f)   // lencana halaman berdenyut tiap ganti halaman
                        }
                    }
                    override fun onScrollStateChanged(r: RecyclerView, state: Int) {
                        // lanskap: layar pendek — kontrol melayang minggir selama halaman digulir, kembali saat berhenti
                        r.removeCallbacks(showFloats)
                        if (state == RecyclerView.SCROLL_STATE_IDLE) r.postDelayed(showFloats, 1200L)
                        else if (isLandscape()) setFloatsShown(false)
                    }
                })
            }
            scroll = PinchScroll(this).apply {
                isHorizontalScrollBarEnabled = false
                target = rv
                onCommit = { f, fx, fy, finish -> setZoom(zoom * f, fx, fy, finish) }
                onDouble = { fx, fy -> animateZoom(if (zoom > 1.05f) 1f else 2f, fx, fy) }
                addView(rv, FrameLayout.LayoutParams(baseW, MATCH))
            }
            stage.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))

            val nav = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                floating(24)
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            nav.add(icon(R.drawable.ic_up, C.MUTED, 22).asButton("Halaman sebelumnya").apply { setOnClickListener { goTo(curPage - 1) } }, w = dp(48), h = dp(48))
            pageBadge = tv("1", 14f, C.ON_PRIMARY, true).apply {
                gravity = Gravity.CENTER
                background = shape(C.ACCENT, 100)
                isClickable = true
                contentDescription = "Lompat ke halaman"
                setOnClickListener { showJumpPageDialog() }
            }
            nav.add(pageBadge, w = dp(44), h = dp(44), top = 2)
            nav.add(tv("/$total", 10f, C.MUTED).apply { gravity = Gravity.CENTER }, top = 2)
            nav.add(icon(R.drawable.ic_down, C.MUTED, 22).asButton("Halaman berikutnya").apply { setOnClickListener { goTo(curPage + 1) } }, w = dp(48), h = dp(48), top = 2)
            stage.addView(nav, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(8) })
            floats.add(nav)

            val tb = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                floating(100)
                setPadding(dp(10), dp(6), dp(6), dp(6))
            }
            tb.add(icon(R.drawable.ic_zoom_out, C.TEXT, 22).asButton("Perkecil").apply {
                setOnClickListener { animateZoom(zoomTarget - 0.5f, scroll.width / 2f, scroll.height / 2f) }
            }, w = dp(48), h = dp(48))
            zoomLabel = tv("100%", 13f, C.TEXT, true).apply { gravity = Gravity.CENTER }
            tb.add(zoomLabel, w = dp(52))
            tb.add(icon(R.drawable.ic_zoom_in, C.TEXT, 22).asButton("Perbesar").apply {
                setOnClickListener { animateZoom(zoomTarget + 0.5f, scroll.width / 2f, scroll.height / 2f) }
            }, w = dp(48), h = dp(48))
            if (!secure) tb.add(icon(R.drawable.ic_print, C.TEXT, 22).asButton("Cetak").apply {
                setOnClickListener { requirePassword("Cetak Dokumen") { printPdfUri(uri, name) } }
            }, w = dp(48), h = dp(48), side = 4)
            tb.add(FrameLayout(this).apply {
                contentDescription = "Bagikan"; isFocusable = true
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(C.ACCENT) }
                addView(icon(R.drawable.ic_upload, C.ON_PRIMARY, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                setOnClickListener { requirePassword("Bagikan Dokumen") { try { Files.share(this@ViewerActivity, shareTarget(uri), mime, false) } catch (_: Exception) { toast("Tidak bisa dibagikan") } } }
            }, w = dp(44), h = dp(44), side = 4)
            stage.addView(tb, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16) })
            floats.add(tb)
            if (!secure) seeForm(rawUri, uri, stage)
        } else {
            renderNonPdf(uri, name, mime, stage)
        }

        root.add(stage, w = MATCH, h = 0, weight = 1f)
        val sd = sealedDoc
        if (sd != null && isPdfLoaded) {
            // ID dari paket yang sudah diurai di thread latar (dulu berkas diurai ulang di sini, di thread utama)
            stage.addView(ProtectedWatermarkView(this, sd.docId), FrameLayout.LayoutParams(MATCH, MATCH))
        }
        applyChromeDensity()
        setContentView(Glass.scaffold(root))
        stage.beforeDraw { stage.shiftIn(dyDp = 26) }   // isi berkas naik ke tempatnya menggantikan kerangka
    }

    // ---------------- formulir

    private fun fillForm(raw: android.net.Uri, uri: android.net.Uri) = startActivity(android.content.Intent(this, PdfFormActivity::class.java)
        .putExtra(PdfFormActivity.EXTRA_URI, (if (nameOverride != null) uri else raw).toString()).putExtra(PdfFormActivity.EXTRA_PAGE, curPage))

    /**
     * PDF ini formulir? Diperiksa di latar setelah halamannya tampil, jadi membuka PDF biasa tidak melambat. Bila ya:
     * tawarkan mengisinya, dan (Android 14 ke bawah) tukar ke salinan yang isiannya terlihat ([FormSee]).
     */
    private fun seeForm(raw: android.net.Uri, uri: android.net.Uri, stage: FrameLayout) = Perf.io.execute {
        val info = FormSee.look(applicationContext, uri, flat = Power.optionalAllowed) ?: return@execute
        val sheet = info.sheet?.let { fd -> try { PdfRenderer(fd) } catch (_: Throwable) { try { fd.close() } catch (_: Exception) {}; null } }
        runOnUiThread {
            if (isFinishing || isDestroyed) { try { sheet?.close(); info.sheet?.close() } catch (_: Exception) {}; return@runOnUiThread }
            if (sheet != null) {
                // gambar lama tetap tampil sampai yang baru siap, jadi pertukarannya tidak berkedip
                synchronized(lock) { try { renderer?.close(); pfd?.close() } catch (_: Exception) {}; renderer = sheet; pfd = info.sheet }
                gen++; cache.evictAll(); pageAdapter.notifyDataSetChanged()
            }
            if (info.todo > 0) offerForm(info, raw, uri, stage)
        }
    }

    private fun offerForm(info: FormSee.Info, raw: android.net.Uri, uri: android.net.Uri, stage: FrameLayout) {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(18), 0); minimumHeight = dp(48)
            add(icon(R.drawable.ic_edit, C.ON_PRIMARY, 18), w = dp(18), h = dp(18))
            add(tv(if (info.empty) "Isi formulir" else "Lanjut isi formulir", 14f, C.ON_PRIMARY, true), w = WRAP, side = 8)
            tappable("Isi formulir ini, ${info.todo} isian") { fillForm(raw, uri) }
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), shape(C.PRIMARY, 100), null)
            elevation = dp(6).toFloat()
        }
        stage.addView(pill, FrameLayout.LayoutParams(WRAP, dp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(88) })
        floats.add(pill)
        if (!floatsShown) { pill.alpha = 0f; pill.visibility = View.INVISIBLE } else pill.beforeDraw { pill.shiftIn(dyDp = 40); pill.boing(0.86f, delay = 60L) }
    }

    /**
     * Kepadatan bilah atas mengikuti orientasi layar. Saat HP dimiringkan (mis. membaca dokumen landscape), bilah atas
     * dulu tetap setinggi ±104 dp (bilah + strip/baris status) — hampir sepertiga layar yang pendek. Sekarang ±48 dp.
     */
    private fun applyChromeDensity() {
        if (!::bar.isInitialized) return
        val land = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val v = if (land) dp(3) else dp(6)
        bar.setPadding(dp(12), v, dp(12), v)
        subTv.visibility = if (land) View.GONE else View.VISIBLE
    }

    private fun isLandscape() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    private var floatsShown = true

    private fun setFloatsShown(show: Boolean) {
        if (show == floatsShown) return
        floatsShown = show
        for (v in floats) {
            v.animate().cancel()
            if (show) {
                v.visibility = View.VISIBLE
                // kembali dengan pegas: membesar dari 90% & menebal, mendarat sedikit memantul
                if (Motion.on()) {
                    if (v.alpha < 0.01f) { v.scaleX = 0.9f; v.scaleY = 0.9f }
                    v.animate().scaleX(1f).scaleY(1f).setDuration(Motion.SPRING_MS).setInterpolator(Motion.SPRING).start()
                    android.animation.ObjectAnimator.ofFloat(v, View.ALPHA, 1f).apply { duration = Motion.FAST + 40L }.start()   // transparansi tanpa pantulan
                } else { v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f }
            } else if (Motion.on()) {
                v.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(Motion.FAST + 40L).setInterpolator(Motion.EXIT)
                    .withEndAction { if (v.alpha < 0.01f) v.visibility = View.INVISIBLE }.start()
            } else { v.alpha = 0f; v.visibility = View.INVISIBLE }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        setFloatsShown(true)
        applyChromeDensity()
        // PDF: lebar halaman ikut lebar layar baru (dulu tetap selebar layar tegak → halaman sempit saat HP dimiringkan)
        val w = resources.displayMetrics.widthPixels
        if (::rv.isInitialized && w > 0 && w != baseW) {
            val page = curPage
            baseW = w
            gen++
            cache.evictAll()
            rv.layoutParams = FrameLayout.LayoutParams(max(baseW, (baseW * zoom).toInt()), MATCH)
            pageAdapter.notifyDataSetChanged()
            rv.post {
                (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(page, 0)
                if (::scroll.isInitialized) scroll.scrollTo(0, 0)
            }
        }
    }

    private var officeWeb: android.webkit.WebView? = null
    /** Dokumen Office yang tampil — memegang berkas zip terbuka untuk gambar; ditutup di [onDestroy]. */
    private var officeDoc: RenderedDoc? = null
    /** Judul, komentar & catatan kaki dokumen Word yang tampil; null = tidak ada. */
    private var reads: DocReadMarks? = null
    /** WebView yang disiapkan selagi dokumen diurai (lihat [renderOffice]). */
    private var preWeb: android.webkit.WebView? = null

    /**
     * DOCX / XLSX / PPTX ditampilkan semirip mungkin dengan aslinya (halaman, font, tabel, gambar, slide) lewat
     * [OfficeView]. Bila gagal (berkas rusak / tidak lazim), kembali ke pratinjau teks sederhana.
     */
    private fun renderOffice(uri: android.net.Uri, name: String, mime: String, kind: String, stage: FrameLayout) {
        stage.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // aksi Office kini di bilah atas yang sama dengan PDF (tanpa strip kedua)
        if (::subTv.isInitialized) subTv.text = when (kind) { "docx" -> "Dokumen Word"; "xlsx" -> "Lembar kerja Excel"; else -> "Presentasi PowerPoint" }
        printBtn?.visibility = View.VISIBLE   // dokumen terkunci: dicetak hanya setelah password (requirePassword)
        editBtn?.let { b ->
            if (kind == "docx" || kind == "xlsx") {
                b.visibility = View.VISIBLE
                b.contentDescription = if (kind == "docx") "Edit dokumen Word" else "Edit lembar Excel"
                b.setOnClickListener {
                    val i = if (kind == "docx") android.content.Intent(this, DocEditorActivity::class.java).putExtra(DocEditorActivity.EXTRA_URI, uri.toString())
                    else android.content.Intent(this, SheetEditorActivity::class.java).putExtra(SheetEditorActivity.EXTRA_URI, uri.toString())
                    startActivity(i); finish()
                }
            } else b.visibility = View.GONE
        }
        val holder = FrameLayout(this).apply { setBackgroundColor(C.CANVAS) }
        val loading = loadingShell("Menyiapkan tampilan dokumen…", if (kind == "xlsx" || kind == "csv") SHELL_SHEET else SHELL_DOC, C.CANVAS)
        holder.addView(loading, FrameLayout.LayoutParams(MATCH, MATCH))
        col.add(holder, h = 0, weight = 1f)
        stage.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        // WebView disiapkan SELAGI dokumen diurai di latar (memuat mesin Chromium pertama kali butuh ratusan ms) —
        // sesudah layar memuat tampil, bukan sesudah penguraian selesai. Dokumen jadi tampil lebih cepat.
        var parsed = false
        holder.post {
            if (parsed || isFinishing || isDestroyed) return@post
            preWeb = try { OfficeView.newWebView(this, kind) } catch (_: Throwable) { null }
        }
        val startedAt = android.os.SystemClock.uptimeMillis()
        // tumpukan besar: dokumen bertingkat dalam (tabel di dalam tabel, grup shape) aman dari StackOverflow
        Thread(null, {
            val r = try { Result.success(OfficeView.render(this, uri, name, kind)) } catch (e: Throwable) { Result.failure(e) }
            runOnUiThread {
                parsed = true
                val ready = preWeb
                preWeb = null
                if (isFinishing || isDestroyed) { try { ready?.destroy() } catch (_: Throwable) {}; r.getOrNull()?.close(); return@runOnUiThread }
                r.onSuccess { doc ->
                    officeDoc?.close(); officeDoc = doc
                    val auto = intent.getBooleanExtra(EXTRA_AUTO_PRINT, false) && Integrity.isInternal(intent) && !secure
                    val wv = try {
                        Result.success(OfficeView.load(ready ?: OfficeView.newWebView(this, doc.kind), doc, if (!auto) null else {
                            { if (!isFinishing && !isDestroyed) officeWeb?.let { officeSavePdf(it, name) } }
                        }, onMark = { p -> if (!isFinishing && !isDestroyed) reads?.open(p) }, onCrash = {
                            officeWeb = null
                            if (!isFinishing && !isDestroyed) officeError(holder, uri, name, mime, stage, "Tampilan dokumen terhenti",
                                IllegalStateException("Dokumen terlalu berat/rumit untuk mesin tampilan perangkat ini"))
                        }))
                    } catch (e: Throwable) { Result.failure(e) }
                    wv.onSuccess {
                        officeWeb = it
                        reads = doc.marks?.let { m ->
                            // membalas & menyunting dikerjakan editor, langsung di percakapan yang sedang dibaca
                            DocReadMarks(this, it, m, selectable = !secure, reply = if (secure) null else { id ->
                                startActivity(android.content.Intent(this, DocEditorActivity::class.java).putExtra(DocEditorActivity.EXTRA_URI, uri.toString()).putExtra(DocEditorActivity.EXTRA_COMMENT, id)); finish()
                            })
                        }
                        it.overScrollMode = View.OVER_SCROLL_NEVER
                        if (secure) { lockWeb(it); AiShield.apply(it) }
                        // WebView dipasang DI BAWAH layar memuat: pemenggalan halaman (dokumen tebal bisa beberapa
                        // detik) berjalan di balik kerangka yang bergerak, bukan sebagai layar kosong di depan pengguna.
                        // Kerangka baru dilepas saat halaman melapor selesai ditata (lihat revealWhenReady).
                        holder.addView(it, 0, FrameLayout.LayoutParams(MATCH, MATCH))
                        revealWhenReady(it, holder, loading, doc.kind, startedAt)
                        // garis kemajuan baca yang sama dengan PDF, mengikuti posisi gulir dokumen
                        progLine?.visibility = View.VISIBLE
                        progFill?.scaleX = 0f
                        it.setOnScrollChangeListener { v, _, y, _, _ ->
                            val w = v as android.webkit.WebView
                            @Suppress("DEPRECATION") val range = w.contentHeight * w.scale - w.height
                            progFill?.scaleX = if (range <= 1f) 1f else (y / range).coerceIn(0f, 1f)
                        }
                    }.onFailure { e -> try { ready?.destroy() } catch (_: Throwable) {}; officeError(holder, uri, name, mime, stage, "Tampilan dokumen gagal dimuat", e) }
                }.onFailure { e -> try { ready?.destroy() } catch (_: Throwable) {}; officeError(holder, uri, name, mime, stage, "Berkas tidak bisa ditampilkan", e) }
            }
        }, "office-render", 64L * 1024 * 1024).start()
    }

    /**
     * Lepas kerangka memuat [shell] saat dokumen di [wv] selesai ditata — skrip halaman memberi tanda `data-ready` di
     * <body> (Word: sesudah pemenggalan halaman; Excel/PowerPoint: sesudah font siap). Pertanyaan ke halaman ikut antre di
     * belakang skrip tata letak, jadi jawabannya datang tepat saat halaman siap. Paling lambat [OFFICE_REVEAL_MAX_MS]
     * kerangka tetap dilepas, supaya tidak ada keadaan yang menahan dokumen di balik kerangka selamanya.
     * Bila "Pantau kelancaran" menyala, lama membuka & lama tata letak dicatat ke log performa (Modul 16).
     */
    private fun revealWhenReady(wv: android.webkit.WebView, holder: FrameLayout, shell: View, kind: String, startedAt: Long) {
        var shown = false
        var settled = false
        // selama tertutup kerangka, isi WebView tidak dibacakan pembaca layar (yang terdengar: pesan memuat)
        wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        fun show() {
            if (shown) return
            shown = true
            wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            if (shell.parent !== holder) return
            if (Motion.on()) shell.animate().alpha(0f).setDuration(Motion.FAST).withEndAction { holder.removeView(shell) }.start()
            else holder.removeView(shell)
        }
        val probe = "(function(){var b=document.body;return b&&b.getAttribute('data-ready')=='1'?" +
            "((b.getAttribute('data-layout-ms')||'-1')+' '+(b.getAttribute('data-pages')||'0')):''})()"
        // Tanya terus sampai halaman siap — juga SESUDAH jaring pengaman membuka kerangka, supaya lama membuka tetap
        // tercatat untuk dokumen yang sangat berat; berhenti bila layar ditutup atau setelah [OFFICE_READY_GIVE_UP_MS].
        val poll = object : Runnable {
            override fun run() {
                if (settled || isFinishing || isDestroyed || officeWeb !== wv) return
                if (android.os.SystemClock.uptimeMillis() - startedAt > OFFICE_READY_GIVE_UP_MS) { settled = true; show(); return }
                try {
                    wv.evaluateJavascript(probe) { v ->
                        if (settled) return@evaluateJavascript
                        val s = v?.trim()?.removeSurrounding("\"").orEmpty()
                        if (s.isNotEmpty() && s != "null") {
                            settled = true
                            val p = s.split(' ')
                            PerfLog.officeOpen(this@ViewerActivity, kind, android.os.SystemClock.uptimeMillis() - startedAt,
                                p.getOrNull(0)?.toLongOrNull() ?: -1L, p.getOrNull(1)?.toIntOrNull() ?: 0)
                            show()
                        } else wv.postDelayed(this, OFFICE_READY_POLL_MS)
                    }
                } catch (_: Throwable) { settled = true; show() }
            }
        }
        wv.postDelayed(poll, OFFICE_READY_POLL_MS)
        holder.postDelayed({ show() }, OFFICE_REVEAL_MAX_MS)
    }

    /** Kegagalan ditampilkan jelas (dengan nama error) — bukan diam-diam jatuh ke pratinjau teks yang tanpa tabel. */
    private fun officeError(holder: FrameLayout, uri: android.net.Uri, name: String, mime: String, stage: FrameLayout, title: String, e: Throwable) {
        holder.removeAllViews()
        progLine?.visibility = View.GONE
        val box = vbox().apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), dp(24)) }
        box.add(tv(title, 16f, C.TEXT, true).apply { gravity = Gravity.CENTER })
        box.add(tv("${e.javaClass.simpleName}: ${e.message?.take(160) ?: "-"}", 12f, C.MUTED).apply { gravity = Gravity.CENTER; setTextIsSelectable(true); glassMenu() }, top = 8)
        box.add(btn("Tampilkan teks saja", false, C.ACCENT) { renderNonPdf(uri, name, mime, stage, allowWeb = false) }, w = WRAP, top = 16)
        holder.addView(box, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun renderNonPdf(uri: android.net.Uri, name: String, mime: String, stage: FrameLayout, allowWeb: Boolean = true) {
        val kind = OfficeView.kindOf(name, mime) ?: if (allowWeb && !mime.startsWith("image/") && mime != PDF) OfficeView.sniff(this, uri) else null
        if (allowWeb && (kind == "docx" || kind == "xlsx" || kind == "pptx")) { renderOffice(uri, name, mime, kind, stage); return }
        stage.removeAllViews()
        val scrollContent = android.widget.ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val paper = card(16, 16).apply {
            setBackgroundColor(if (night) 0xFF14161D.toInt() else C.SURFACE)
        }

        when {
            exeError != null -> {
                val banner = card(16, 16).apply { background = shape(C.SURFACE2, 16, C.LINE, 1) }
                banner.add(tv("Program Windows (.exe)", 18f, C.TEXT, true))
                banner.add(tv("Berkas .exe adalah program Windows dan tidak bisa dijalankan di HP. Bila berkas ini hasil \"PDF to EXE\", PDF di dalamnya biasanya bisa diambil otomatis — tetapi kali ini gagal:\n\n$exeError", 13f, C.MUTED), top = 6)
                banner.add(btn("Bagikan ke aplikasi lain", true, C.ACCENT) { requirePassword("Bagikan Dokumen") { try { Files.share(this, shareTarget(uri), mime, false) } catch (_: Exception) {} } }, top = 16)
                banner.add(btn("Tutup Pembaca", false, C.ACCENT) { finish() }, top = 8)
                paper.add(banner)
            }
            mime == PDF || name.endsWith(".pdf") -> {
                val banner = card(16, 16).apply {
                    background = shape(C.RED_BG, 16, C.RED, 1)
                }
                banner.add(tv("Gagal Membuka PDF", 18f, C.RED, true))
                banner.add(tv("File PDF ini dilindungi kata sandi atau mengalami kerusakan sehingga tidak dapat dibuka oleh pembaca.", 13f, C.TEXT), top = 6)
                banner.add(btn("Tutup Pembaca", true, C.RED) { finish() }, top = 16)
                paper.add(banner)
            }
            mime.startsWith("image/") || name.lowercase().let { n -> listOf(".jpg", ".jpeg", ".png", ".webp", ".bmp", ".gif", ".heic", ".tif", ".tiff").any { n.endsWith(it) } } -> {
                // Didekode di LATAR; menggunakan ZoomImageView untuk pinch-zoom, pan & double tap zoom.
                val iv = ZoomImageView(this).apply { minimumHeight = dp(320) }
                // putaran hanya bila dekode > 300 ms (gambar kecil tampil tanpa putaran berkedip)
                val spin = android.widget.ProgressBar(this).apply { visibility = View.INVISIBLE; postDelayed({ if (visibility == View.INVISIBLE) visibility = View.VISIBLE }, BusyDialog.REVEAL_MS) }
                val hint = tv("Petunjuk: Cubit dua jari atau ketuk 2x untuk zoom & geser", 11f, C.MUTED).apply { gravity = Gravity.CENTER }
                paper.add(spin, w = dp(36), h = dp(36))
                paper.add(iv, w = MATCH, h = dp(520))
                paper.add(hint, top = 8)
                val maxDim = if (Perf.low) 2000 else 3200
                Perf.io.execute {
                    val bmp = try { Pdf.decode(this, uri, maxDim) } catch (_: Throwable) { null } ?: try {
                        Files.readOrNull(this@ViewerActivity, uri)?.let { raw ->
                            Tiff.decode(raw, maxDim)?.let { r -> Bitmap.createBitmap(r.px, r.w, r.h, Bitmap.Config.ARGB_8888) }
                        }
                    } catch (_: Throwable) { null }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        spin.visibility = View.GONE
                        if (bmp != null) iv.setImageBitmap(bmp)
                        else {
                            iv.visibility = View.GONE
                            hint.visibility = View.GONE
                            paper.add(tv("Tidak dapat memuat gambar", 14f, C.MUTED))
                        }
                    }
                }
            }
            mime.contains("sheet") || name.endsWith(".xlsx") || name.endsWith(".xls") || name.endsWith(".csv") -> {
                // Image 5 Spreadsheet View
                val banner = card(12, 12).apply {
                    background = shape(C.BLUE_BG, 12, C.ACCENT, 1)
                }
                val bRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                bRow.add(iconBadge(R.drawable.ic_sheet, C.TEAL, C.SURFACE, 100, 20), w = dp(38), h = dp(38))
                val bCol = vbox()
                bCol.add(tv("Konversi Cepat Depup", 14f, C.TEXT, true))
                bCol.add(tv("Ekspor spreadsheet ini menjadi file PDF rapi siap cetak", 11f, C.MUTED), top = 2)
                bRow.add(bCol, w = 0, weight = 1f, side = 8)
                bRow.add(tv("Edit Excel", 11f, C.ON_PRIMARY, true).apply {
                    background = shape(C.TEAL, 8)
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                    setOnClickListener {
                        startActivity(android.content.Intent(this@ViewerActivity, SheetEditorActivity::class.java)
                            .putExtra(SheetEditorActivity.EXTRA_URI, uri.toString()))
                        finish()
                    }
                }, w = WRAP)
                banner.add(bRow)
                paper.add(banner)

                val sheet = try {
                    if (name.endsWith(".csv", ignoreCase = true) || mime == "text/csv") OfficeReader.readCsv(this, uri)
                    else OfficeReader.readXlsx(this, uri)
                } catch (_: Exception) {
                    null
                }
                val gridData = (sheet?.rows ?: emptyList()).take(60)
                val cols = (gridData.maxOfOrNull { it.size } ?: 0).coerceIn(1, 8)
                val boldRows = sheet?.boldRows ?: setOf(0)

                if (gridData.isEmpty()) {
                    paper.add(tv("Isi spreadsheet tidak dapat dibaca atau masih kosong.", 13f, C.MUTED), top = 16)
                } else {
                    val sheetLabel = sheet?.name?.takeIf { it.isNotBlank() } ?: "Sheet1"
                    paper.add(tv("Sheet: $sheetLabel • ${gridData.size} baris", 12f, C.MUTED), top = 10)

                    val tableBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

                    val colHead = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        background = shape(C.LINE, 6)
                        setPadding(dp(6), dp(6), dp(6), dp(6))
                    }
                    colHead.add(tv("#", 11f, C.MUTED, true), w = dp(28))
                    for (c in 0 until cols) {
                        colHead.add(tv(XlsxWriter.columnName(c), 11f, C.MUTED, true).apply { gravity = Gravity.CENTER }, w = 0, weight = 1f)
                    }
                    tableBox.add(colHead, top = 8)

                    gridData.forEachIndexed { rowIdx, rowCells ->
                        val header = rowIdx in boldRows
                        val rowView = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = shape(
                                if (header) C.BLUE_BG else (if (rowIdx % 2 == 0) C.SURFACE2 else C.SURFACE),
                                6
                            )
                            setPadding(dp(6), dp(8), dp(6), dp(8))
                        }
                        rowView.add(tv("${rowIdx + 1}", 11f, C.MUTED, true), w = dp(28))
                        for (c in 0 until cols) {
                            rowView.add(tv(rowCells.getOrNull(c).orEmpty().trim(), 12f, if (header) C.ACCENT else C.TEXT, header).apply {
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }, w = 0, weight = 1f, side = 4)
                        }
                        tableBox.add(rowView, top = 2)
                    }
                    paper.add(tableBox, top = 6)
                }
            }
            kind == "legacy" || kind == "pptx" -> {
                val banner = card(16, 16).apply { background = shape(C.SURFACE2, 16, C.LINE, 1) }
                banner.add(tv(if (kind == "legacy") "Format lama belum didukung" else "Presentasi tidak dapat dibuka", 18f, C.TEXT, true))
                banner.add(tv(if (kind == "legacy") "Berkas .doc / .ppt (format Office 97–2003) belum bisa ditampilkan di pembaca ini. Buka di Word/PowerPoint lalu simpan ulang sebagai .docx / .pptx."
                    else "Berkas ini rusak atau dilindungi kata sandi.", 13f, C.MUTED), top = 6)
                banner.add(btn("Bagikan ke aplikasi lain", true, C.ACCENT) { requirePassword("Bagikan Dokumen") { try { Files.share(this, shareTarget(uri), mime, false) } catch (_: Exception) {} } }, top = 16)
                paper.add(banner)
            }
            mime.startsWith("text/") || name.endsWith(".txt", ignoreCase = true) || name.endsWith(".md", ignoreCase = true) -> {
                // Satu TextView dengan teks berukuran MB membuat tata letak membeku; tampilkan bagian awal saja.
                val limit = if (Perf.low) 150_000 else 400_000
                var cut = false
                val content = try {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                        val buf = CharArray(limit)
                        var n = 0
                        while (n < limit) { val k = r.read(buf, n, limit - n); if (k < 0) break; n += k }
                        cut = n == limit && r.read() >= 0
                        String(buf, 0, n)
                    }.orEmpty()
                } catch (_: Exception) {
                    ""
                }
                val banner = card(12, 12).apply {
                    background = shape(C.SURFACE2, 12, C.LINE, 1)
                }
                val bRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                bRow.add(iconBadge(R.drawable.ic_note, C.NAVY, C.INDIGO_BG, 100, 20), w = dp(38), h = dp(38))
                val bCol = vbox()
                bCol.add(tv("Pratinjau Teks", 14f, C.TEXT, true))
                bCol.add(tv(if (cut) "Menampilkan ${content.length} karakter pertama (berkas sangat besar)" else "${content.length} karakter • teks bisa disalin", 11f, C.MUTED), top = 2)
                bRow.add(bCol, w = 0, weight = 1f, side = 8)
                banner.add(bRow)
                paper.add(banner)
                if (content.isBlank()) {
                    paper.add(tv("File teks ini kosong atau tidak bisa dibaca.", 13f, C.MUTED), top = 16)
                } else {
                    paper.add(TextView(this).apply {
                        text = content.take(200_000)
                        textSize = 13f
                        setTextColor(if (night) C.ON_PRIMARY else C.TEXT)
                        typeface = Typeface.MONOSPACE
                        setTextIsSelectable(true); glassMenu()
                        setLineSpacing(dp(3).toFloat(), 1.15f)
                    }, top = 16)
                }
            }
            else -> {
                // Pratinjau isi .docx asli (bukan contoh).
                val paragraphs = try {
                    OfficeReader.readDocx(this, uri)
                } catch (_: Exception) {
                    emptyList<OfficeReader.Paragraph>()
                }
                val banner = card(12, 12).apply {
                    background = shape(C.BLUE_BG, 12, C.ACCENT, 1)
                }
                val bRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                bRow.add(iconBadge(R.drawable.ic_doc, C.ACCENT, C.SURFACE, 100, 20), w = dp(38), h = dp(38))
                val bCol = vbox()
                bCol.add(tv("Pratinjau Isi Dokumen Word", 14f, C.TEXT, true))
                bCol.add(tv("${paragraphs.size} paragraf terbaca • ketuk Edit Word untuk mengubah teks", 11f, C.MUTED), top = 2)
                bRow.add(bCol, w = 0, weight = 1f, side = 8)
                bRow.add(tv("Edit Word", 11f, C.ON_PRIMARY, true).apply {
                    background = shape(C.ACCENT, 8)
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    setOnClickListener {
                        startActivity(android.content.Intent(this@ViewerActivity, DocEditorActivity::class.java)
                            .putExtra(DocEditorActivity.EXTRA_URI, uri.toString()))
                        finish()
                    }
                }, w = WRAP)
                banner.add(bRow)
                paper.add(banner)

                if (paragraphs.isEmpty()) {
                    paper.add(tv("Dokumen ini tidak memiliki teks yang bisa ditampilkan (mungkin hanya berisi gambar).", 13f, C.MUTED), top = 16)
                } else {
                    paragraphs.take(300).forEachIndexed { i, p ->
                        val tv = TextView(this).apply {
                            text = p.text
                            textSize = if (i == 0) 17f else 13f
                            setTextColor(if (night) C.ON_PRIMARY else C.TEXT)
                            typeface = when {
                                p.bold -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                                p.italic -> Typeface.create(Typeface.DEFAULT, Typeface.ITALIC)
                                i == 0 -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                                else -> Typeface.DEFAULT
                            }
                            gravity = when (p.align) {
                                1 -> Gravity.CENTER_HORIZONTAL
                                2 -> Gravity.END
                                else -> Gravity.START
                            }
                            setLineSpacing(dp(3).toFloat(), 1.15f)
                        }
                        paper.add(tv, top = if (i == 0) 16 else 10)
                    }
                }

                paper.add(btn("Jadikan PDF", true, C.ACCENT, R.drawable.ic_pdf) {
                    if (paragraphs.isEmpty()) {
                        toast("Tidak ada teks untuk dikonversi")
                    } else {
                        val base = name.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _.-]+"), "_")
                        val out = Files.namedOut(this, base, "pdf")
                        val text = paragraphs.joinToString("\n\n") { it.text }
                        work("Mengonversi Word ke PDF…", { Pdf.text(text, out) }) { r ->
                            r.onSuccess {
                                val newUri = Files.uriFor(this, out)
                                Recent.add(this, newUri, out.name, PDF)
                                toast("PDF dibuat: ${out.name}")
                                Files.open(this, newUri, PDF)
                            }.onFailure { fail(it) }
                        }
                    }
                }, top = 18)
            }
        }

        scrollContent.addView(paper)
        stage.addView(scrollContent, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun goTo(p: Int) {
        val n = p.coerceIn(0, total - 1)
        val lm = rv.layoutManager as LinearLayoutManager
        rv.stopScroll()
        val far = abs(n - curPage) > 3
        if (!Motion.on() || far) {
            // jauh: lompat langsung, lalu halaman tujuan meluncur masuk dari arahnya (tanpa menggulir puluhan halaman)
            lm.scrollToPositionWithOffset(n, 0)
            if (Motion.on() && n != curPage) rv.shiftIn(dyDp = if (n > curPage) 28 else -28, duration = Motion.SLOW)
            return
        }
        // dekat: bergulir mulus dan berhenti tepat di tepi atas halaman
        val s = object : androidx.recyclerview.widget.LinearSmoothScroller(this) {
            override fun getVerticalSnapPreference() = SNAP_TO_START
            override fun calculateSpeedPerPixel(dm: android.util.DisplayMetrics) = super.calculateSpeedPerPixel(dm) * 0.55f
        }
        s.targetPosition = n
        lm.startSmoothScroll(s)
    }

    private fun showJumpPageDialog() {
        val et = field("Nomor halaman (1-$total)", number = true).apply { setText("${curPage + 1}") }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Lompat ke Halaman")
            .setView(vbox(16).apply { add(et) })
            .setPositiveButton("Lompat") { _, _ ->
                val p = et.text.toString().toIntOrNull()
                if (p != null && p in 1..total) {
                    goTo(p - 1)
                } else toast("Nomor halaman tidak valid")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showRenameDialog(origin: android.net.Uri, copySource: android.net.Uri, currentName: String) =
        renameFlow(origin, currentName, copySource) { r ->
            Files.open(this, r.uri, mimeStr)
            finish()
        }

    private fun showPdfEditDialog(currentUri: android.net.Uri, currentName: String) {
        val pad = SignatureView(this)
        val box = vbox(16).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        box.add(tv("Gambar Tanda Tangan pada Halaman ${curPage + 1}", 14f, C.TEXT, true))
        box.add(pad, top = 8, h = dp(160))
        box.add(btn("Bersihkan Goresan", false) { pad.clear() }, top = 8)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Tanda Tangan Digital PDF")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Tempel ke PDF") { _, _ ->
                val sigBmp = pad.toBitmap()
                if (sigBmp == null) { toast("Tanda tangan masih kosong"); return@setPositiveButton }
                val out = Files.namedOut(this, "TTD_" + Files.baseName(currentName), "pdf")
                work("Menempel Tanda Tangan ke PDF…", {
                    Pdf.sign(this, currentUri, sigBmp, curPage + 1, 1, out)
                }) { res ->
                    res.onSuccess {
                        val newUri = Files.uriFor(this, out)
                        Recent.add(this, newUri, out.name, PDF)
                        toast("Tanda tangan ditempel di Documents/DepUp Office!")
                        Files.open(this, newUri, PDF)
                        finish()
                    }.onFailure { fail(it) }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showPdfSettingsSheet() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_pdf, C.ACCENT, C.BLUE_BG, "Pengaturan Reader PDF", "Preset zoom, tema, dan preferensi tampilan", dismiss)
        val pad = vbox().apply { setPadding(dp(20), dp(16), dp(20), dp(16)) }

        pad.add(tv("Preset Zoom Standar", 14f, C.TEXT, true))
        val zooms = listOf("100%", "125%", "150%", "200%")
        val zoomVal = listOf(1.0f, 1.25f, 1.5f, 2.0f)
        val zoomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        zooms.forEachIndexed { idx, zName ->
            val isSel = kotlin.math.abs(zoomVal[idx] - zoom) < 0.05f
            val btn = tv(zName, 12f, if (isSel) C.ON_PRIMARY else C.TEXT, true).apply {
                background = shape(if (isSel) C.ACCENT else C.SURFACE2, 8)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                gravity = Gravity.CENTER
                setOnClickListener {
                    setZoom(zoomVal[idx], baseW / 2f, scroll.height / 2f)
                    PdfSettings.setDefaultZoom(this@ViewerActivity, zoomVal[idx])
                    dismiss()
                }
            }
            zoomRow.add(btn, w = 0, weight = 1f, side = 4)
        }
        pad.add(zoomRow, top = 8)

        pad.add(tv("Tema Kertas & Pelindung Mata (Eye-Care)", 14f, C.TEXT, true), top = 16)
        val themes = listOf("Siang", "Malam", "Sepia", "Eye-Care")
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        themes.forEachIndexed { idx, tName ->
            val isSel = paperTheme == idx
            val btn = tv(tName, 11f, if (isSel) C.ON_PRIMARY else C.TEXT, true).apply {
                background = shape(if (isSel) C.ACCENT else C.SURFACE2, 8)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                gravity = Gravity.CENTER
                setOnClickListener {
                    paperTheme = idx
                    night = (idx == 1)
                    paintMoon()
                    refreshMode()
                    pageAdapter.notifyDataSetChanged()
                    dismiss()
                }
            }
            themeRow.add(btn, w = 0, weight = 1f, side = 4)
        }
        pad.add(themeRow, top = 8)

        body.add(pad)
    }

    private fun updateProgress(p: Int) {
        progFill?.scaleX = if (total <= 0) 0f else ((p + 1).toFloat() / total).coerceIn(0f, 1f)
    }

    /** Tombol mode malam tampak "menyala" (isi abu di dalam kapsul) — dulu hanya warna ikon yang sama persis. */
    private fun paintMoon() {
        moonBtn.setColorFilter(C.TEXT)
        moonBtn.background = if (night) android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), shape(C.SURFACE3, 100), null)
            else rippleBg(100)
        moonBtn.contentDescription = if (night) "Mode baca malam, aktif" else "Mode baca malam"
    }

    private fun toggleNight() {
        night = !night
        paintMoon()
        refreshMode()
        val lm = rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        val firstPos = lm?.findFirstVisibleItemPosition() ?: 0
        val firstView = lm?.findViewByPosition(firstPos)
        val topOffset = firstView?.top ?: 0
        pageAdapter.notifyDataSetChanged()
        lm?.scrollToPositionWithOffset(firstPos, topOffset)
    }

    private fun refreshMode() {
        zoomLabel.rollTo((zoom * 100).toInt(), "%")   // persentase bergulir mulus
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        LaunchFrom.record(ev)
        return super.dispatchTouchEvent(ev)
    }

    /** Layar DepUp yang dibuka dari ketukan (mis. Edit) tumbuh dari tombol yang diketuk ([LaunchFrom]). */
    override fun startActivity(intent: android.content.Intent, options: android.os.Bundle?) {
        super.startActivity(intent, options ?: LaunchFrom.options(this, intent))
    }

    private var zoomAnim: android.animation.ValueAnimator? = null

    /**
     * Zoom beranimasi (ketuk ganda, tombol +/−): halaman membesar/mengecil SECARA VISUAL di sekitar titik fokus dengan
     * pegas lembut, lalu tata letak final diterapkan tepat sebelum frame berikutnya — jalur yang sama dengan akhir
     * cubitan, jadi tanpa kedip. Dulu keduanya melompat langsung ke ukuran baru.
     */
    /** Zoom tujuan yang sudah diminta (ketukan +/- beruntun menumpuk dari sini, bukan dari zoom yang sedang tampil). */
    private var zoomTarget = 1f
    private var zoomQueued: FloatArray? = null

    private fun animateZoom(z: Float, focusX: Float, focusY: Float) {
        val nz = z.coerceIn(0.5f, 2.5f)
        zoomTarget = nz
        // ketukan beruntun: diantrekan (bukan diabaikan) — dijalankan begitu animasi sekarang selesai
        if (zoomAnim?.isRunning == true || zoomBusy) { zoomQueued = floatArrayOf(nz, focusX, focusY); return }
        if (!Motion.on() || abs(nz - zoom) < 0.05f) { setZoom(nz, focusX, focusY); return }
        val ratio = nz / zoom
        zoomBusy = true
        val next = {
            zoomBusy = false
            zoomQueued?.let { q -> zoomQueued = null; if (abs(q[0] - zoom) >= 0.05f) animateZoom(q[0], q[1], q[2]) }
        }
        if (ratio > 1f) {
            // MEMBESAR: perbesar gambar yang ada dulu (selalu menutupi layar), lalu tata ulang halaman di ukuran baru
            rv.pivotX = scroll.scrollX + focusX
            rv.pivotY = focusY
            val a = android.animation.ValueAnimator.ofFloat(1f, ratio)
            a.duration = Motion.SPRING_SOFT_MS - 120L
            a.interpolator = Motion.SPRING_SOFT
            a.addUpdateListener { val s = it.animatedValue as Float; rv.scaleX = s; rv.scaleY = s }
            a.addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true; rv.scaleX = 1f; rv.scaleY = 1f; zoomBusy = false }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cancelled) return
                    setZoom(nz, focusX, focusY) { rv.scaleX = 1f; rv.scaleY = 1f; next() }
                }
            })
            zoomAnim = a
            a.start()
        } else {
            // MENGECIL: tata ulang halaman di ukuran baru DULU (halaman di bawahnya ikut terisi), lalu tampilkan
            // membesar dan susutkan ke ukuran asli — tidak pernah ada area kosong abu-abu selama animasi.
            setZoom(nz, focusX, focusY) {
                rv.pivotX = scroll.scrollX + focusX
                rv.pivotY = focusY
                val s0 = 1f / ratio
                rv.scaleX = s0; rv.scaleY = s0
                val a = android.animation.ValueAnimator.ofFloat(s0, 1f)
                a.duration = Motion.SLOW
                a.interpolator = Motion.ENTER        // tanpa pantulan: di bawah 1× akan memperlihatkan tepi kosong
                a.addUpdateListener { val s = it.animatedValue as Float; rv.scaleX = s; rv.scaleY = s }
                a.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: android.animation.Animator) { rv.scaleX = 1f; rv.scaleY = 1f; zoomBusy = false }
                    override fun onAnimationEnd(animation: android.animation.Animator) { rv.scaleX = 1f; rv.scaleY = 1f; next() }
                })
                zoomAnim = a
                a.start()
            }
        }
    }

    private var zoomBusy = false

    private fun setZoom(z: Float, focusX: Float, focusY: Float, finishVisual: (() -> Unit)? = null) {
        // Allow zooming below 100% so the minus button and pinch-out actually shrink the page.
        val nz = z.coerceIn(0.5f, 2.5f)
        if (abs(nz - zoom) < 0.05f) { finishVisual?.invoke(); return }
        val ratio = nz / zoom
        zoomTarget = nz
        val old = scroll.scrollX
        val lm = rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        val firstPos = lm?.findFirstVisibleItemPosition() ?: 0
        val firstView = lm?.findViewByPosition(firstPos)
        // Preserve the page point under the pinch focus vertically as well as horizontally.
        val anchorView = (0 until rv.childCount).asSequence()
            .map { rv.getChildAt(it) }
            .firstOrNull { focusY >= it.top && focusY < it.bottom }
        val anchorPos = anchorView?.let { rv.getChildAdapterPosition(it) }
            ?.takeIf { it != RecyclerView.NO_POSITION } ?: firstPos
        val anchorHeight = anchorView?.height?.takeIf { it > 0 } ?: firstView?.height ?: 1
        val anchorFraction = anchorView?.let {
            ((focusY - it.top) / it.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        } ?: 0f

        zoom = nz
        refreshMode()
        // Keep the existing page rasters while changing the layout size. Evicting them here made every
        // visible page render again in sequence, which looked like a refresh wave after each pinch.
        // Cached bitmaps scale with their ImageViews; pages without a cached raster render at this zoom.
        rv.layoutParams = FrameLayout.LayoutParams(max(baseW, (baseW * zoom).toInt()), MATCH)
        pageAdapter.notifyDataSetChanged()
        val estimatedHeight = (anchorHeight * ratio).roundToInt().coerceAtLeast(1)
        val expectedTop = (focusY - anchorFraction * estimatedHeight).roundToInt()
        lm?.scrollToPositionWithOffset(anchorPos, expectedTop)
        val targetX = ((old + focusX) * ratio - focusX).roundToInt().coerceAtLeast(0)
        // dipanggil TEPAT sekali (dulu: sekali di pre-draw lalu lagi oleh pengaman 250 ms → animasi lanjutan
        // terpotong/berulang, terasa macet)
        var finished = false
        val finishOnce = { if (!finished) { finished = true; finishVisual?.invoke() } }

        // Apply the final scroll correction and remove the temporary pinch transform just before draw.
        // This avoids drawing the old-scale frame between the live pinch and the resized pages.
        val observer = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnPreDrawListener(this)
                val page = lm?.findViewByPosition(anchorPos)
                if (page != null) {
                    val wantedTop = (focusY - anchorFraction * page.height).roundToInt()
                    val drift = page.top - wantedTop
                    if (drift != 0) rv.scrollBy(0, drift)
                }
                scroll.scrollTo(targetX, 0)
                finishOnce()
                return true
            }
        }
        rv.viewTreeObserver.addOnPreDrawListener(observer)
        // A defensive fallback for a detached/hidden reader where a pre-draw may not run.
        rv.postDelayed({
            if (rv.viewTreeObserver.isAlive) rv.viewTreeObserver.removeOnPreDrawListener(observer)
            if (!finished) scroll.scrollTo(targetX, 0)
            finishOnce()
        }, 250L)
    }

    private var paperTheme = 0 // 0 = Siang, 1 = Malam, 2 = Sepia, 3 = Hijau Eye-Care

    private val sepiaFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        0.90f, 0f, 0f, 0f, 25f,
        0f, 0.82f, 0f, 0f, 15f,
        0f, 0f, 0.65f, 0f, -10f,
        0f, 0f, 0f, 1f, 0f
    )))

    private val greenFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        0.82f, 0f, 0f, 0f, -10f,
        0f, 0.95f, 0f, 0f, 15f,
        0f, 0f, 0.82f, 0f, -10f,
        0f, 0f, 0f, 1f, 0f
    )))

    private class VH(val iv: ImageView) : RecyclerView.ViewHolder(iv) {
        /** Halaman yang gambarnya sedang tampil di [iv] (−1 = kosong). */
        var shownPos = -1
    }

    /** Lebar [tw] & tinggi halaman [pos] (rasio aslinya bila sudah diketahui, selain itu perkiraan). */
    private fun sizePage(iv: ImageView, pos: Int, tw: Int) {
        val a = aspects.getOrNull(pos)?.takeIf { it > 0f } ?: aspect0
        val th = max(1, (tw * a).roundToInt())
        (iv.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            val side = max(dp(8), ((baseW - tw) / 2f).roundToInt())
            if (lp.width != tw || lp.height != th || lp.leftMargin != side || lp.rightMargin != side) {
                lp.width = tw; lp.height = th
                lp.setMargins(side, lp.topMargin, side, lp.bottomMargin)
                iv.layoutParams = lp
            }
        }
    }

    private inner class PageAdapter : RecyclerView.Adapter<VH>() {
        /** Jumlah percobaan ulang per halaman yang gagal dirender. */
        val retries = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        override fun getItemCount() = total

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val iv = ImageView(parent.context).apply {
                setBackgroundColor(Color.WHITE)
                // bayangan tipis seperti halaman Word/slide di pembaca Office — tampilan halaman seragam antarformat
                elevation = dp(1).toFloat()
                scaleType = ImageView.ScaleType.FIT_XY   // bitmap selalu berasio sama dengan kotaknya
                layoutParams = RecyclerView.LayoutParams(MATCH, dp(320)).apply { setMargins(dp(8), dp(4), dp(8), dp(4)) }
            }
            return VH(iv)
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            h.iv.tag = pos
            when (paperTheme) {
                1 -> {
                    h.iv.colorFilter = invert
                    h.iv.setBackgroundColor(0xFF14161D.toInt())
                }
                2 -> {
                    h.iv.colorFilter = sepiaFilter
                    h.iv.setBackgroundColor(0xFFF4ECD8.toInt())
                }
                3 -> {
                    h.iv.colorFilter = greenFilter
                    h.iv.setBackgroundColor(0xFFE2F0D9.toInt())
                }
                else -> {
                    h.iv.colorFilter = null
                    h.iv.setBackgroundColor(Color.WHITE)
                }
            }
            val tw = (baseW * zoom).toInt() - dp(16)
            sizePage(h.iv, pos, tw)
            h.iv.alpha = 1f
            // Tampilan dipakai ulang untuk halaman LAIN: kosongkan dulu (kertas polos) — dulu isi halaman sebelumnya
            // sempat tampil, teregang, sampai halaman ini selesai dirender. Halaman yang SAMA (mis. setelah zoom)
            // tetap memakai gambar lamanya sampai resolusi baru siap.
            if (h.shownPos != pos) { h.iv.inkDone(); h.iv.setImageDrawable(null); h.shownPos = -1 }
            val c = cache.get(pos)
            if (c != null) {
                h.iv.inkDone()
                h.iv.setImageBitmap(c); h.shownPos = pos
                prefetch(pos + scrollDir, tw, gen)   // halaman siap dari cache: siapkan yang berikutnya juga
                return
            }
            val myGen = gen
            visibleQueued.incrementAndGet()
            exec.execute {
                visibleQueued.decrementAndGet()
                // Saat di-scroll cepat, halaman yang sudah lewat tidak perlu dirender lagi.
                if (myGen != gen || h.iv.tag != pos) return@execute
                cache.get(pos)?.let { c -> runOnUiThread { if (h.iv.tag == pos && myGen == gen) showPage(h, pos, c) }; return@execute }
                val bmp = pageBitmap(pos, tw)
                if (bmp == null && myGen == gen) {
                    // gagal sementara (mis. renderer sibuk/memori): coba sekali lagi saat halaman masih terlihat
                    val tries = (retries[pos] ?: 0) + 1
                    retries[pos] = tries
                    if (tries <= 2) runOnUiThread { h.iv.postDelayed({ if (h.iv.tag == pos && myGen == gen && cache.get(pos) == null) notifyItemChanged(pos) }, 350L * tries) }
                }
                if (bmp != null && myGen == gen) {
                    cache.put(pos, bmp)
                    runOnUiThread {
                        if (h.iv.tag == pos && myGen == gen) {
                            sizePage(h.iv, pos, tw)   // halaman berukuran lain dari perkiraan: tingginya dikoreksi
                            showPage(h, pos, bmp)
                        }
                    }
                    prefetch(pos + scrollDir, tw, myGen)
                }
            }
        }
    }

    /**
     * Pasang gambar halaman [pos]. Halaman yang sebelumnya kosong "menebal" lembut di atas kertasnya ([inkIn]) — bukan
     * meletup; sekadar resolusi baru dari halaman yang sudah tampil (mis. setelah zoom) langsung ditukar tanpa efek.
     */
    private fun showPage(h: VH, pos: Int, bmp: Bitmap) {
        val fresh = h.shownPos != pos
        h.iv.alpha = 1f
        h.iv.setImageBitmap(bmp)
        h.shownPos = pos
        if (fresh) h.iv.inkIn() else h.iv.inkDone()
    }

    /**
     * Render halaman [pos] untuk layar; dijalankan di [exec]. Bitmap kerja PdfRenderer dipakai ulang antarhalaman, lalu
     * hasilnya disalin ke bitmap HARDWARE (Android 12+): teksturnya diunggah di thread ini, bukan di RenderThread tepat
     * saat halaman muncul (dulu 4–8 MB per halaman diunggah di frame itu → tersendat saat menggulir di HP kelas bawah),
     * dan salinan CPU-nya tidak ikut tersimpan ganda. Halaman penuh foto bisa kehabisan memori: cache dikosongkan lalu
     * dicoba lagi dengan resolusi lebih kecil (dulu halaman itu dibiarkan kosong).
     */
    private fun pageBitmap(pos: Int, tw: Int): Bitmap? {
        fun once(maxPx: Int): Bitmap? {
            val rd = synchronized(lock) {
                val r = renderer ?: return null
                Pdf.renderReusing(r, pos, tw, maxPx, scratch)
            }
            val a = aspects
            if (pos < a.size && rd.pw > 0) a[pos] = rd.ph.toFloat() / rd.pw
            return forDisplay(rd.bmp)
        }
        return try { once(Perf.pageMaxPx()) } catch (_: OutOfMemoryError) {
            scratch = null
            cache.evictAll()
            try { once(Perf.pageMaxPx() * 2 / 3) } catch (_: Throwable) { null }
        } catch (_: Throwable) { null }
    }

    /** Siapkan hasil render [src] untuk tampil. [scratch] hanya dipakai ulang bila tidak ikut ditampilkan. */
    private fun forDisplay(src: Bitmap): Bitmap {
        if (android.os.Build.VERSION.SDK_INT >= 31) {   // di bawah 12, kaca memotret isi lewat kanvas perangkat lunak (lihat Glass)
            val hw = try { src.copy(Bitmap.Config.HARDWARE, false) } catch (_: Throwable) { null }
            if (hw != null) { scratch = src; return hw }
        }
        if (scratch === src) scratch = null   // bitmap ini kini milik tampilan: jangan ditimpa render berikutnya
        src.prepareToDraw()                   // unggah tekstur lebih awal, sebelum halaman terlihat
        return src
    }

    /**
     * Pra-render halaman [pos] (berikutnya di arah gulir) ke cache saat thread render senggang, supaya halaman sudah siap
     * sebelum terlihat — tidak lagi putih kosong selama dirender. Mengalah pada halaman terlihat yang menunggu, dan
     * tidak berjalan saat hemat daya/panas/memori tertekan atau bila cache tidak muat ±3 halaman.
     */
    private fun prefetch(pos: Int, tw: Int, myGen: Int) {
        if (pos < 0 || pos >= total || !Power.optionalAllowed || cache.get(pos) != null) return
        val pageBytes = tw.toLong() * (tw * aspect0).toLong() * 4L
        if (pageBytes * 3 > cache.maxSize()) return
        try {
            exec.execute {
                if (myGen != gen || visibleQueued.get() > 0 || cache.get(pos) != null) return@execute
                val bmp = pageBitmap(pos, tw) ?: return@execute
                if (myGen == gen) cache.put(pos, bmp)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}   // layar sudah ditutup
    }

    override fun onDestroy() {
        zoomAnim?.cancel()
        guard.disable()
        docKeys?.wipe(); docKeys = null
        Perf.removeTrim(trimHook)
        if (::rv.isInitialized) rv.removeCallbacks(showFloats)
        try { officeWeb?.destroy() } catch (_: Exception) {}
        officeWeb = null; reads = null
        officeDoc?.close(); officeDoc = null
        try { preWeb?.destroy() } catch (_: Exception) {}
        preWeb = null
        exec.shutdownNow()
        synchronized(lock) {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
            renderer = null
        }
        super.onDestroy()
    }

    private fun startVoiceReaderForPdf(docUri: android.net.Uri, docName: String) {
        val r = renderer
        if (r == null) {
            val txt = try {
                if (mimeStr.startsWith("text/") || docName.endsWith(".txt", ignoreCase = true)) {
                    contentResolver.openInputStream(docUri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                } else {
                    OfficeReader.readDocx(this, docUri).joinToString("\n") { it.text }
                }
            } catch (_: Exception) { "" }
            if (txt.isNotBlank()) {
                VoiceReaderManager.showVoiceReaderDialog(this, docName, txt)
            } else {
                toast("Tidak ada teks yang dapat dibacakan")
            }
            return
        }
        work("Membaca teks dari dokumen…", {
            val sb = StringBuilder()
            val maxPages = Math.min(total, 10)
            for (p in 0 until maxPages) {
                try {
                    val page = r.openPage(p)
                    if (page != null) {
                        val bmp = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        page.close()
                        val ocrRes = try { Ocr.run(bmp) } finally { bmp.recycle() }
                        if (ocrRes.text.isNotBlank()) {
                            sb.append("Halaman ").append(p + 1).append(":\n")
                            sb.append(ocrRes.text).append("\n\n")
                        }
                    }
                } catch (_: Exception) {}
            }
            sb.toString().trim()
        }) { res ->
            res.onSuccess { txt ->
                if (txt.isNotBlank()) {
                    VoiceReaderManager.showVoiceReaderDialog(this, docName, txt)
                } else {
                    toast("Tidak ditemukan teks untuk dibacakan")
                }
            }.onFailure {
                toast("Gagal memproses teks dokumen")
            }
        }
    }
}
