package cloud.depup.office

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.NumberFormat
import java.util.Locale

/**
 * Editor spreadsheet gaya Excel.
 *
 * - Tanpa batas baris/kolom dari DepUp — hanya memori HP ([SheetGridView] menggambar sel yang tampak saja).
 * - Seleksi: ketuk sel; TEKAN LAMA lalu geser untuk memilih rentang; tarik bulatan di sudut seleksi; ketuk judul
 *   kolom/baris untuk memilih kolom/baris utuh; sudut kiri-atas = pilih semua. Seleksi selesai → menu aksi.
 * - Ukuran: tarik tepi judul kolom/baris; ketuk dua kali tepinya = sesuaikan otomatis.
 * - Format (pita "Beranda"): tebal/miring/garis bawah/coret, warna isi & teks BEBAS (palet + pemilih warna khusus),
 *   perataan, ukuran huruf, bungkus teks, gabung sel, format angka.
 * - Sisip/hapus baris & kolom (rumus ikut menyesuaikan seperti Excel), urutkan, isi ke bawah/kanan, salin/potong/
 *   tempel (rumus ikut bergeser), cari & ganti, sembunyikan/tampilkan, Urungkan/Ulangi.
 * - Rumus gaya Excel ([FormulaEngine]): SUM, AVERAGE, IF, VLOOKUP, SUMIF, COUNTIF, CONCAT, ROUND, DATE, dll.
 *   Saat mengetik rumus, ketuk/seret sel untuk menyisipkan rujukannya.
 * - "Mode Dokumen": pratinjau halaman A4 persis seperti hasil Word/PDF ([SheetDocView]).
 * - Ekspor: Excel (.xlsx, lengkap dengan format, lebar, gabungan, rumus), Word (.docx), atau PDF.
 */
class SheetEditorActivity : AppCompatActivity() {

    /** Tutup = mengecil kembali ke ikon/kartu asalnya ([Hero]); tanpa asal → tutup biasa. */
    override fun finish() { if (!Hero.close(this)) super.finish() }

    companion object {
        private val NUMERIC = Regex("^[+\\-0-9.,]+$")
        const val EXTRA_URI = "uri"
        const val EXTRA_TEMPLATE = "template"
        const val TEMPLATE_INVOICE = "invoice"
        const val TEMPLATE_PRESENSI = "presensi"
        const val TEMPLATE_BLANK = "blank"
        /** Buka dari draf pemulihan [SheetDrafts] (id draf). */
        const val EXTRA_DRAFT = "draft"
        private const val STATE_DRAFT = "depup.sheetDraftId"

        /** Warna bawaan templat (tetap, tidak ikut tema — sama di layar, Excel, Word, PDF). */
        private const val HEAD_FILL = 0xFFE7E6E6.toInt()
        private const val TOTAL_FILL = 0xFFDDEBF7.toInt()
        private val FONT_SIZES = floatArrayOf(8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 36f, 48f)
    }

    // ================= DATA =================

    private val sheets = mutableListOf<SheetData>()
    private var cur = 0
    private val sh: SheetData get() = sheets[cur]

    /** Sel aktif = jangkar seleksi; [selR]/[selC] = ujung seleksi. */
    private var activeRow = 0
    private var activeCol = 0
    private var selR = 0
    private var selC = 0

    private val undo = UndoStack()
    /**
     * Buku kerja yang dibuka: nama rentang, sheet yang tidak dimuat, makro, dan daftar isi aslinya. null = baru / CSV.
     * Berkas aslinya sendiri disalin ke [SheetDrafts.source] supaya bisa disimpan kembali tanpa menghilangkan isinya.
     */
    private var origin: XlsxBook.Book? = null
    private val engine = BookEngine({ sheets }, { currentCurrency }, { origin?.names.orEmpty() }, { origin?.date1904 == true }, { origin?.defs.orEmpty() })
    private val shown = HashMap<Long, String>()

    /** Gambar, grafik, dan bentuk dari berkas aslinya; null = buku kerja tanpa objek. */
    private var art: SheetArt? = null
    private var showArt = true
    private var noteCard: SheetNoteCard? = null

    private var currentGridlines = true
    private var currentCurrency = "Rp"
    private var currentSeparator = ","
    private var currentAutoSum = true
    private var sourceName: String? = null
    private var docMode = false

    /** Id draf pemulihan sesi editor ini ([SheetDrafts]). */
    private var draftId = java.util.UUID.randomUUID().toString()
    /** Sidik isi saat terakhir dibuka/diekspor; null = belum pernah bersih (dipulihkan dari draf). */
    private var cleanPrint: Int? = 0
    /** Sidik isi persis seperti di berkas aslinya; null = tidak diketahui (dipulihkan dari draf / tanpa berkas asal). */
    private var openPrint: Int? = null
    private var restoredDraft = false
    private var uiBuilt = false

    private val nfGeneral = NumberFormat.getNumberInstance(Locale("id", "ID")).apply { maximumFractionDigits = 6 }
    private val nf0 = NumberFormat.getNumberInstance(Locale("id", "ID")).apply { maximumFractionDigits = 0 }

    // ================= TAMPILAN =================

    private lateinit var sheetTitleEt: EditText
    private lateinit var formulaEt: EditText
    private lateinit var activeCellPill: TextView
    private lateinit var gridBox: LinearLayout
    private lateinit var grid: SheetGridView
    private lateinit var docView: SheetDocView
    private lateinit var docLoading: TextView
    private lateinit var contentFrame: FrameLayout
    private lateinit var topBarV: View
    private lateinit var formulaBarV: View
    private lateinit var ribbonV: LinearLayout
    private lateinit var toolsRow: LinearLayout
    private lateinit var toolsScroll: View
    private lateinit var modeSheetBtn: TextView
    private lateinit var modeDocBtn: TextView
    private lateinit var statusTv: TextView
    private lateinit var sheetBarContainer: LinearLayout
    private var ribbonTab = 0
    /** Keyboard sedang tampil (diperkirakan dari tinggi area tampak jendela). */
    private var imeShown = false
    private var updatingFormula = false

    // ================= SIDIK, DRAF, PULIHKAN =================

    private fun fingerprint(): Int {
        var h = 17
        for (s in sheets) {
            h = h * 31 + s.name.hashCode()
            h = h * 31 + s.cols
            for (row in s.rows) {
                h = h * 31 + row.size
                for (c in row) { h = h * 31 + c.valStr.hashCode(); h = h * 31 + c.style.hashCode() }
            }
            h = h * 31 + s.colW.sizes.hashCode()
            h = h * 31 + s.rowH.sizes.hashCode()
            h = h * 31 + s.merges.hashCode()
            h = h * 31 + s.hidden.hashCode()
            h = h * 31 + s.rowMap.hashCode()
            h = h * 31 + s.colMap.hashCode()
            h = h * 31 + s.objects.hashCode()
        }
        return h
    }

    private fun isDirty() = uiBuilt && cleanPrint != fingerprint()
    /**
     * Bersih = isi SAAT ekspor dimulai ([snap]), bukan saat ekspor selesai: edit yang masuk selama ekspor tetap
     * terhitung "belum disimpan" (dirty diturunkan dari sidik isi, bukan disalin). Draf hanya dibuang bila memang bersih.
     */
    private fun markClean(snap: Int) {
        cleanPrint = snap
        if (!isDirty()) SheetDrafts.clear(this, draftId)
    }

    private fun styleJson(st: CellStyle) = org.json.JSONArray()
        .put(if (st.bold) 1 else 0).put(if (st.italic) 1 else 0).put(if (st.underline) 1 else 0).put(if (st.strike) 1 else 0)
        .put(st.color).put(st.fill).put(st.align).put(st.size.toDouble()).put(st.numFmt).put(if (st.wrap) 1 else 0)
        .put(st.font).put(st.vAlign).put(st.bL).put(st.bT).put(st.bR).put(st.bB).put(st.fmt)

    /** Draf lama (10 kolom) tetap terbaca; rata tegaknya dulu selalu tengah. */
    private fun styleFrom(a: org.json.JSONArray) = CellStyle(
        bold = a.optInt(0) == 1, italic = a.optInt(1) == 1, underline = a.optInt(2) == 1, strike = a.optInt(3) == 1,
        color = a.optInt(4), fill = a.optInt(5), align = a.optInt(6), size = a.optDouble(7, 0.0).toFloat(),
        numFmt = a.optInt(8), wrap = a.optInt(9) == 1,
        font = a.optString(10, ""), vAlign = a.optInt(11, VAlign.CENTER),
        bL = a.optInt(12), bT = a.optInt(13), bR = a.optInt(14), bB = a.optInt(15), fmt = a.optString(16, "")
    )

    /** Semua sheet → JSON draf (rumus disimpan mentah, gaya, ukuran, gabungan). */
    private fun draftJson(): String {
        val arr = org.json.JSONArray()
        for (s in sheets) {
            val styleIdx = HashMap<CellStyle, Int>()
            val styles = org.json.JSONArray()
            val rows = org.json.JSONArray()
            for (row in s.rows) {
                val r = org.json.JSONArray()
                for (c in row) {
                    val si = styleIdx.getOrPut(c.style) { styles.put(styleJson(c.style)); styles.length() - 1 }
                    r.put(org.json.JSONArray().put(c.valStr).put(si).also { a -> c.kept?.let { keepJson(a, it) } })
                }
                rows.put(r)
            }
            val cw = org.json.JSONObject(); for ((k, v) in s.colW.sizes) cw.put(k.toString(), v.toDouble())
            val rh = org.json.JSONObject(); for ((k, v) in s.rowH.sizes) rh.put(k.toString(), v.toDouble())
            val mg = org.json.JSONArray(); for (m in s.merges) mg.put(org.json.JSONArray().put(m.top).put(m.left).put(m.bottom).put(m.right))
            val from = s.origin
            val moved = s.objects.filter { o -> origin?.sheets?.firstOrNull { it.origin?.index == from?.index }?.objects?.contains(o) != true }
            arr.put(org.json.JSONObject().put("name", s.name).put("cols", s.cols).put("styles", styles).put("rows", rows)
                .put("colW", cw).put("rowH", rh).put("merges", mg)
                .put("units", SheetData.UNITS_VERSION).put("defW", s.colW.def.toDouble()).put("defH", s.rowH.def.toDouble())
                .put("hidden", s.hidden).put("rowMap", s.rowMap.encode()).put("colMap", s.colMap.encode())
                .put("from", if (from == null) null else org.json.JSONArray().put(from.index).put(from.name).put(from.rows).put(from.cols))
                .put("objects", org.json.JSONArray().also { a -> for (o in moved) a.put(objectJson(o)) }))
        }
        return org.json.JSONObject().put("v", 2)
            .put("title", if (::sheetTitleEt.isInitialized) sheetTitleEt.text.toString() else "")
            .put("source", sourceName ?: "")
            .put("cur", cur)
            .put("sheets", arr).toString()
    }

    /** Hasil dari Excel untuk rumus yang belum didukung: jenis, tipe nilai, nilai. */
    private fun keepJson(a: org.json.JSONArray, k: FxKeep) {
        a.put(k.kind)
        if (k.kind == FxKeep.TEXT) return
        when (val v = k.value) { is Double -> a.put("n").put(v.toString()); is Boolean -> a.put("b").put(v); is FormulaEngine.FErr -> a.put("e").put(v.code); is String -> a.put("s").put(v) }
    }
    private fun keepFrom(text: String, a: org.json.JSONArray): FxKeep? {
        if (a.length() < 3) return null
        val kind = a.optInt(2); if (kind == FxKeep.TEXT) return FxKeep(text, text, kind)
        return FxKeep(text, when (a.optString(3)) { "n" -> a.optString(4).toDoubleOrNull(); "b" -> a.optBoolean(4); "e" -> FormulaEngine.FErr(a.optString(4)); "s" -> a.optString(4); else -> null }, kind)
    }
    private fun objectJson(o: SheetObject) = org.json.JSONArray().put(o.part).put(o.index).put(o.c0).put(o.dx0).put(o.r0).put(o.dy0).put(o.c1).put(o.dx1).put(o.r1).put(o.dy1).put(o.x).put(o.y).put(o.w).put(o.h).put(o.gone)
    private fun objectFrom(a: org.json.JSONArray, list: List<SheetObject>): SheetObject? = list.firstOrNull { it.part == a.optString(0) && it.index == a.optInt(1) }?.copy(
        c0 = a.optInt(2), dx0 = a.optLong(3), r0 = a.optInt(4), dy0 = a.optLong(5), c1 = a.optInt(6), dx1 = a.optLong(7), r1 = a.optInt(8), dy1 = a.optLong(9),
        x = a.optLong(10), y = a.optLong(11), w = a.optLong(12), h = a.optLong(13), gone = a.optBoolean(14))

    /** Isi draf yang sudah diuraikan (di latar). */
    private class Restored(val sheets: List<SheetData>, val cur: Int, val source: String?, val title: String, val origin: XlsxBook.Book?, val lost: Boolean)

    /** Uraikan draf (format baru & lama) — dipanggil di latar; null bila draf rusak. */
    private fun readDraft(d: DraftStore.Draft): Restored? = try {
        val j = org.json.JSONObject(d.file.readText())
        val v2 = j.optInt("v") >= 2
        val arr = j.getJSONArray("sheets")
        val list = ArrayList<SheetData>()
        val imported = (0 until arr.length()).any { arr.getJSONObject(it).optJSONArray("from") != null }
        val src = SheetDrafts.source(this, d.id)
        val book = if (imported && src.isFile) XlsxBook.read(src, light = true) else null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val s = SheetData(o.optString("name").ifBlank { "Sheet${i + 1}" })
            val styles = o.optJSONArray("styles")
            val made = arrayOfNulls<CellStyle>(styles?.length() ?: 0)
            val rows = o.getJSONArray("rows")
            for (r in 0 until rows.length()) {
                val ra = rows.getJSONArray(r)
                val row = ArrayList<SheetCell>(ra.length())
                for (c in 0 until ra.length()) {
                    val ca = ra.getJSONArray(c)
                    if (!v2) { row.add(SheetCell(ca.optString(0), ca.optInt(1) == 1, ca.optInt(2))); continue }
                    val k = ca.optInt(1); val t = ca.optString(0)
                    val st = if (k in made.indices) made[k] ?: styles!!.optJSONArray(k)?.let { styleFrom(it) }.also { made[k] = it } else null
                    row.add(SheetCell(t, st ?: CellStyle.DEFAULT).also { it.keep = keepFrom(t, ca) })
                }
                s.rows.add(row)
            }
            if (s.rows.isEmpty()) s.rows.add(MutableList(4) { SheetCell("") })
            s.cols = o.optInt("cols", s.rows.maxOf { it.size }).coerceAtLeast(1)
            // draf dari versi sebelum satuan Excel (dp lama: kolom 96, baris 40) diskalakan ke satuan sekarang
            val old = o.optInt("units") < SheetData.UNITS_VERSION
            val kw = if (old) SheetData.OLD_COL_SCALE else 1f; val kh = if (old) SheetData.OLD_ROW_SCALE else 1f
            s.colW.def = o.optDouble("defW", SheetData.DEFAULT_COL_W.toDouble()).toFloat()
            s.rowH.def = o.optDouble("defH", SheetData.DEFAULT_ROW_H.toDouble()).toFloat()
            o.optJSONObject("colW")?.let { m -> m.keys().forEach { k -> k.toIntOrNull()?.let { s.colW.set(it, m.optDouble(k).toFloat() * kw) } } }
            o.optJSONObject("rowH")?.let { m -> m.keys().forEach { k -> k.toIntOrNull()?.let { s.rowH.set(it, m.optDouble(k).toFloat() * kh) } } }
            o.optJSONArray("merges")?.let { m -> for (k in 0 until m.length()) m.getJSONArray(k).let { a -> s.merges.add(CellRange(a.getInt(0), a.getInt(1), a.getInt(2), a.getInt(3))) } }
            s.hidden = o.optBoolean("hidden")
            // jejak ke berkas asal; tabel, komentar, objek, dan format kosong dibaca lagi dari salinannya
            val from = o.optJSONArray("from"); val twin = from?.let { f -> book?.sheets?.firstOrNull { it.origin!!.index == f.optInt(0) } }
            if (from != null && twin != null) {
                s.origin = SheetOrigin(from.optInt(0), from.optString(1), from.optInt(2), from.optInt(3))
                s.rowMap = LineMap.decode(o.optString("rowMap")); s.colMap = LineMap.decode(o.optString("colMap"))
                s.tables = twin.tables; s.notes = twin.notes; s.arrays = twin.arrays; s.blanks = twin.blanks
                val moved = o.optJSONArray("objects")
                val now = (0 until (moved?.length() ?: 0)).mapNotNull { k -> objectFrom(moved!!.getJSONArray(k), twin.objects) }
                s.objects = twin.objects.map { t -> now.firstOrNull { it.part == t.part && it.index == t.index } ?: t }
            }
            list.add(s)
        }
        require(list.isNotEmpty())
        Restored(list, j.optInt("cur").coerceIn(0, list.size - 1), j.optString("source").ifBlank { null }, j.optString("title").ifBlank { d.name }, book, imported && book == null)
    } catch (_: Throwable) { null }

    /** Keluar: tanya dulu bila ada perubahan yang belum diekspor. */
    private fun askClose() {
        commitTyping()
        if (!isDirty()) { finish(); return }
        AlertDialog.Builder(this).setTitle("Simpan perubahan?")
            .setMessage("Ada perubahan yang belum diekspor pada spreadsheet ini.")
            .setPositiveButton("Ekspor") { _, _ -> showExportChooser() }
            .setNegativeButton("Jangan Simpan") { _, _ -> SheetDrafts.clear(this, draftId); finish() }
            .setNeutralButton("Batal", null).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DRAFT, draftId)
    }

    /** Ke latar dengan perubahan belum diekspor → draf pemulihan; ditutup → draf dibuang. */
    override fun onStop() {
        super.onStop()
        if (isFinishing) { SheetDrafts.clear(this, draftId); return }
        commitTyping()
        if (!isDirty()) return
        val json = try { draftJson() } catch (_: Throwable) { return }
        val title = if (::sheetTitleEt.isInitialized) sheetTitleEt.text.toString().ifBlank { "Spreadsheet" } else "Spreadsheet"
        SheetDrafts.write(this, draftId, title, null) { f ->
            val tmp = File(f.parentFile, f.name + ".part")
            tmp.writeText(json)
            Durable.commit(tmp, f, { it.length() > 0L && it.readText().trimStart().startsWith("{") })   // JSON utuh + fsync
        }
    }

    // ================= BUKA =================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentGridlines = SheetSettings.showGridlines(this)
        currentCurrency = SheetSettings.currencySymbol(this)
        currentSeparator = SheetSettings.csvSeparator(this)
        currentAutoSum = SheetSettings.autoSum(this)

        onBackPressedDispatcher.addCallback(this, PreviewBack(this) { if (docMode) setDocMode(false) else askClose() })
        val sid = savedInstanceState?.getString(STATE_DRAFT)
        val want = sid ?: intent.getStringExtra(EXTRA_DRAFT)
        if (sid != null) draftId = sid
        val draft = want?.let { SheetDrafts.get(this, it) }
        if (draft != null) draftId = draft.id
        SheetDrafts.markLive(draftId, true)
        if (draft != null) openDraft(draft) else openIntent(sid != null)
    }

    /** Pulihkan draf di latar (buku kerja besar tidak membekukan layar); draf rusak → buka berkasnya seperti biasa. */
    private fun openDraft(d: DraftStore.Draft) {
        setContentView(loadingShell("Memulihkan spreadsheet…", SHELL_SHEET))
        Thread(null, {
            val got = try { readDraft(d) } catch (_: Throwable) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (got == null) { openIntent(false); return@runOnUiThread }
                sheets.clear(); sheets.addAll(got.sheets); cur = got.cur
                sourceName = got.source; origin = got.origin; restoredDraft = true
                buildUi(got.title)
                toast(if (got.lost) "Perubahan dipulihkan, tetapi salinan berkas aslinya sudah tidak ada: grafik dan gambarnya tidak ikut."
                    else "Perubahan yang belum diekspor telah dipulihkan.")
            }
        }, "sheet-draft", 4L * 1024 * 1024).start()
    }

    /** [again] = layar yang sama dibuat ulang setelah aplikasi dimatikan sistem: pakai salinan berkas yang sudah ada. */
    private fun openIntent(again: Boolean) {
        val rawUri = intent.getStringExtra(EXTRA_URI)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (rawUri == null) { buildUi(loadTemplate(intent.getStringExtra(EXTRA_TEMPLATE))); return }
        // Berkas diurai di LATAR (workbook besar tidak membekukan layar). Tanpa batas baris/kolom dari DepUp:
        // seluruh workbook dimuat sejauh memori HP sanggup; bila tidak cukup, pengguna diberi tahu.
        // Kerangka tabel tampil seketika; putaran hanya bila memuat > 300 ms (lihat loadingShell).
        setContentView(loadingShell("Membuka spreadsheet…", SHELL_SHEET))
        Thread(null, {
            val name = try { Files.nameOf(this, rawUri) } catch (_: Throwable) { "Spreadsheet" }
            var tooBig = false
            var book: List<SheetData>? = null
            var from: XlsxBook.Book? = null
            try {
                val low = name.lowercase()
                book = if (low.endsWith(".csv") || low.endsWith(".txt")) {
                    OfficeReader.readCsv(this, rawUri, full = true).takeIf { it.rows.isNotEmpty() }?.let { listOf(fromRows(it.name, it.rows, it.boldRows)) }
                } else {
                    val src = SheetDrafts.source(this, draftId)
                    from = (if (again && src.isFile) XlsxBook.read(src) else null) ?: XlsxBookReader.read(this, rawUri, src)
                    from?.sheets
                        ?: OfficeReader.readXlsx(this, rawUri, Int.MAX_VALUE, Int.MAX_VALUE, dense = false)
                            ?.takeIf { it.rows.isNotEmpty() }?.let { listOf(fromRows(it.name, it.rows, it.boldRows)) }
                }
            } catch (_: OutOfMemoryError) {
                tooBig = true; book = null; from = null
            } catch (_: Throwable) { book = null }
            Hero.awaitOpen(this)   // editor dibangun setelah animasi buka selesai
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // salinan cache dari penampil bernama "open_<nama>" — judul & nama simpan memakai nama ASLI
                // (sama seperti editor dokumen), bukan "open_laporan"
                sourceName = Files.baseName(name).removePrefix("open_").ifBlank { null }
                val got = book
                val title = if (!got.isNullOrEmpty()) {
                    sheets.clear(); sheets.addAll(got)
                    origin = from; cur = from?.active ?: 0
                    sourceName ?: got[0].name
                } else {
                    if (!tooBig) toast("Isi spreadsheet tidak terbaca. Mulai dari tabel kosong.")
                    loadTemplate(TEMPLATE_BLANK)
                }
                buildUi(title)
                if (tooBig) {
                    AlertDialog.Builder(this)
                        .setTitle("Memori HP tidak cukup")
                        .setMessage("Spreadsheet ini terlalu besar untuk dimuat seluruhnya di memori HP ini, jadi editor " +
                            "dibuka dengan tabel kosong.\n\nBerkas asli tidak diubah. Tutup aplikasi lain lalu coba lagi, " +
                            "atau buka berkas ini di pembaca.")
                        .setPositiveButton("Mengerti", null)
                        .show()
                }
            }
        }, "sheet-open", 4L * 1024 * 1024).start()
    }

    /** Baris teks (CSV / pembaca lama) → lembar. Baris judul ditebalkan. */
    private fun fromRows(name: String, rows: List<List<String>>, boldRows: Set<Int>): SheetData {
        val s = SheetData(name.ifBlank { "Sheet1" })
        var maxCols = 0
        rows.forEachIndexed { r, row ->
            var len = row.size
            while (len > 0 && row[len - 1].isEmpty()) len--
            val st = if (r in boldRows) CellStyle(bold = true, fill = HEAD_FILL) else CellStyle.DEFAULT
            val list = ArrayList<SheetCell>(len)
            for (c in 0 until len) list.add(SheetCell(row[c], st))
            if (len > maxCols) maxCols = len
            s.rows.add(list)
        }
        s.cols = maxCols.coerceAtLeast(2)
        if (s.rows.isEmpty()) s.rows.add(MutableList(s.cols) { SheetCell("") })
        return s
    }

    private fun sheetOf(name: String, rows: List<List<String>>, head: Set<Int>, total: Set<Int> = emptySet()): SheetData {
        val s = SheetData(name)
        rows.forEachIndexed { r, row ->
            val st = when (r) { in head -> CellStyle(bold = true, fill = HEAD_FILL); in total -> CellStyle(bold = true, fill = TOTAL_FILL); else -> CellStyle.DEFAULT }
            s.rows.add(row.map { SheetCell(it, st) }.toMutableList())
        }
        s.cols = rows.maxOf { it.size }
        return s
    }

    /** Lembar templat; mengembalikan judul. */
    private fun loadTemplate(template: String?): String {
        val (title, s) = templateSheet(template)
        sheets.clear(); sheets.add(s); cur = 0
        return title
    }

    private fun templateSheet(template: String?): Pair<String, SheetData> = when (template) {
        TEMPLATE_INVOICE -> "Invoice / Kuitansi" to sheetOf("Sheet1", listOf(
            listOf("No Invoice", "Klien", "Jatuh Tempo", "Total Tagihan"),
            listOf("INV-001", "PT Depup Tech", "28 Okt 2024", "15000000"),
            listOf("INV-002", "CV Jaya Abadi", "30 Okt 2024", "8500000"),
            listOf("TOTAL", "", "", "=SUM(D2:D3)")
        ), setOf(0), setOf(3)).also { s ->
            s.colW.set(1, 93f); s.colW.set(3, 87f)
            s.rows.drop(1).forEach { r -> r[3].style = r[3].style.copy(numFmt = CellNumFmt.CURRENCY) }
        }
        TEMPLATE_PRESENSI -> "Presensi & Daftar Hadir" to sheetOf("Sheet1", listOf(
            listOf("Nama Karyawan", "Hadir", "Izin", "Status"),
            listOf("Budi Pratama", "22", "0", "=IF(C2=0,\"Lengkap\",\"Ada izin\")"),
            listOf("Siti Aminah", "21", "1", "=IF(C3=0,\"Lengkap\",\"Ada izin\")")
        ), setOf(0)).also { it.colW.set(0, 93f) }
        TEMPLATE_BLANK -> "Spreadsheet Baru" to SheetData("Sheet1", MutableList(30) { mutableListOf<SheetCell>() }, 8)
        else -> "Laporan_Keuangan_Depup" to sheetOf("Sheet1", listOf(
            listOf("Produk/Item", "Qty", "Harga Satuan", "Total (Rp)"),
            listOf("Depup Cloud Pro", "12", "120000", "=B2*C2"),
            listOf("Lisensi PDF OCR", "8", "250000", "=B3*C3"),
            listOf("Add-on e-Meterai", "15", "12500", "=B4*C4"),
            listOf("Server Vault Storage", "4", "450000", "=B5*C5"),
            listOf("TOTAL PENDAPATAN", "=SUM(B2:B5)", "", "=SUM(D2:D5)")
        ), setOf(0), setOf(5)).also { s ->
            s.colW.set(0, 107f); s.colW.set(2, 73f); s.colW.set(3, 80f)
            for (r in 1..5) for (c in 2..3) s.rows[r].getOrNull(c)?.let { cell -> cell.style = cell.style.copy(numFmt = CellNumFmt.THOUSANDS) }
        }
    }

    // ================= KERANGKA UI =================

    private fun buildUi(initialTitle: String) {
        if (sheets.isEmpty()) loadTemplate(TEMPLATE_BLANK)
        cur = cur.coerceIn(0, sheets.size - 1)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.SURFACE2) }
        root.add(topBar(initialTitle).also { topBarV = it })
        root.add(formulaBar().also { formulaBarV = it })
        root.add(ribbon().also { ribbonV = it })

        contentFrame = FrameLayout(this)
        val pad = vbox().apply { setPadding(dp(10), dp(8), dp(10), dp(8)) }
        gridBox = vbox()
        val cardGrid = FrameLayout(this).apply {
            background = raised(C.SURFACE, 12, 2f)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        grid = SheetGridView(this, gridSource)
        @Suppress("ClickableViewAccessibility")
        grid.setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { dismissEditMenu(); noteCard?.hide() }; false }
        cardGrid.addView(grid, FrameLayout.LayoutParams(MATCH, WRAP))
        cardGrid.addView(zoomBar(), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = dp(60); marginEnd = dp(10)   // di atas kapsul ringkasan seleksi
        })
        // teks sistem diperbesar (aksesibilitas) → lembar mulai lebih besar juga
        grid.setZoom(resources.configuration.fontScale.coerceIn(1f, 2f))
        gridBox.add(cardGrid, w = MATCH, h = WRAP)
        pad.add(gridBox, w = MATCH, h = WRAP)
        contentFrame.addView(pad, FrameLayout.LayoutParams(MATCH, MATCH))
        docView = SheetDocView(this).apply { visibility = View.GONE }
        contentFrame.addView(docView, FrameLayout.LayoutParams(MATCH, MATCH))
        docLoading = tv("Menyiapkan halaman…", 13f, C.TEXT, true).apply {
            gravity = Gravity.CENTER; visibility = View.GONE
            background = shape(C.SURFACE, 100, C.LINE, 1); elevation = dp(4).toFloat()
            setPadding(dp(16), dp(9), dp(16), dp(9))
        }
        contentFrame.addView(docLoading, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        root.add(contentFrame, w = MATCH, h = 0, weight = 1f)

        // ringkasan seleksi (Jumlah · Rata-rata · Hitung): kapsul kecil melayang di bawah grid, seperti Numbers
        statusTv = tv("", 12f, C.TEXT, true).apply {
            background = shape(C.SURFACE, 100, C.LINE, 1)
            elevation = dp(4).toFloat()
            setPadding(dp(14), dp(7), dp(14), dp(7))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        contentFrame.addView(statusTv, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(14); leftMargin = dp(16); rightMargin = dp(16)
        })
        // bilah bawah: tab sheet (bisa digeser) + Sheet/Dokumen
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(12), dp(4))
        }
        sheetBarContainer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bottomRow.add(sheetBarContainer, w = 0, weight = 1f)
        bottomRow.add(modeToggle(), w = WRAP, side = 4)
        root.add(bottomRow, w = MATCH, h = WRAP)

        setContentView(Glass.scaffold(root))
        uiBuilt = true
        noteCard = SheetNoteCard(contentFrame)
        attachArt()
        updateSheetBar()
        selectCell(0, 0, false)
        renderGrid()
        applyDensity()
        window.decorView.viewTreeObserver.addOnGlobalLayoutListener(imeWatch)
        cleanPrint = if (restoredDraft) null else fingerprint()
        openPrint = if (origin != null) cleanPrint else null
    }

    private val imeWatch = android.view.ViewTreeObserver.OnGlobalLayoutListener {
        val r = android.graphics.Rect()
        window.decorView.getWindowVisibleDisplayFrame(r)
        val h = window.decorView.rootView.height
        val shownNow = h > 0 && h - r.bottom > h * 0.15f
        if (shownNow != imeShown) { imeShown = shownNow; applyDensity() }
    }

    /** HP dimiringkan: bilah lebih rapat; pita alat disembunyikan selama keyboard tampil (lanskap). */
    private fun applyDensity() {
        if (!::topBarV.isInitialized) return
        val land = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        topBarV.setPadding(dp(12), if (land) dp(3) else dp(6), dp(12), if (land) dp(3) else dp(6))
        formulaBarV.setPadding(dp(12), if (land) dp(2) else dp(4), dp(12), if (land) dp(3) else dp(4))
        formulaEt.minHeight = if (land) dp(34) else dp(38)
        if (folds.isEmpty()) {
            formulaBarV.visibility = if (docMode) View.GONE else View.VISIBLE
            ribbonV.visibility = if (docMode) View.GONE else View.VISIBLE
        }
        toolsScroll.visibility = if (land && imeShown) View.GONE else View.VISIBLE
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyDensity()
    }

    override fun onDestroy() {
        if (::grid.isInitialized) { grid.layer?.release(); grid.layer = null }
        SheetDrafts.markLive(draftId, false)
        if (isFinishing) SheetDrafts.clear(this, draftId)
        if (::topBarV.isInitialized) try { window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(imeWatch) } catch (_: Exception) {}
        super.onDestroy()
    }

    /** Bilah atas: kembali, judul, templat/pengaturan/opsi, Ekspor. */
    private fun topBar(initialTitle: String): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.SURFACE)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        bar.add(navCircle(R.drawable.ic_back, "Kembali") { if (docMode) setDocMode(false) else askClose() }, w = dp(40), h = dp(40))
        sheetTitleEt = field("Nama Spreadsheet Excel", multi = false).apply {
            setText(initialTitle)
            textSize = 16f
            isSingleLine = true
            maxLines = 1
            isHorizontalFadingEdgeEnabled = true   // judul panjang memudar lembut di ujung (EditText tak bisa elipsis)
            setFadingEdgeLength(dp(24))
            typeface = Fonts.head(this@SheetEditorActivity)
            setTextColor(C.TEXT)
            background = null
            minHeight = dp(40)
            setPadding(dp(10), dp(4), dp(8), dp(4))
        }
        bar.add(sheetTitleEt, w = 0, weight = 1f, side = 4)
        val caps = navCapsule()
        // Urungkan/Ulangi selalu terjangkau dari tab mana pun (seperti editor Word), di kapsul kaca bilah atas
        undoBtn = capsuleBtn(R.drawable.ic_undo, "Urungkan") { doUndo() }
        redoBtn = capsuleBtn(R.drawable.ic_redo, "Ulangi") { doRedo() }
        caps.add(undoBtn, w = dp(38), h = dp(40))
        caps.add(redoBtn, w = dp(38), h = dp(40))
        caps.add(capsuleBtn(R.drawable.ic_more, "Opsi lain") { v ->
            val pm = android.widget.PopupMenu(this@SheetEditorActivity, v)
            pm.menu.add(0, 4, 0, withIcon("Templat", R.drawable.ic_sheet, C.TEXT, 18, end = false))
            pm.menu.add(0, 5, 1, withIcon("Pengaturan Spreadsheet", R.drawable.ic_tune, C.TEXT, 18, end = false))
            pm.menu.add(0, 1, 2, "Bacakan Isi Tabel (Voice Reader)")
            pm.menu.add(0, 2, 3, "Cetak Spreadsheet")
            pm.menu.add(0, 3, 4, "Pergi ke Sel…")
            pm.setOnMenuItemClickListener { m ->
                val title = sheetTitleEt.text.toString().ifBlank { "Spreadsheet Excel" }
                when (m.itemId) {
                    1 -> VoiceReaderManager.showVoiceReaderDialog(this@SheetEditorActivity, title, getReadableGridText())
                    2 -> {
                        commitTyping()
                        whenArtReady {
                            val g = printGrid(sh, if (sheets.size > 1) sh.name else title)
                            val out = PrintKit.newFile(this@SheetEditorActivity, "tabel")
                            val lines = currentGridlines
                            work("Menyiapkan tabel…", { printPdf(title, listOf(g), out, lines) }) { r ->
                                if (r.isSuccess) printSheet(out, title) else { out.delete(); toast("Tabel tidak bisa disiapkan untuk dicetak") }
                            }
                        }
                    }
                    3 -> showGoTo()
                    4 -> showTemplatePicker()
                    5 -> showExcelSettingsSheet()
                }
                true
            }
            pm.show()
        }, w = dp(38), h = dp(40))
        bar.addView(caps, LinearLayout.LayoutParams(WRAP, dp(42)))
        undo.onChange = { paintUndo() }
        paintUndo()
        bar.addView(navPrimary("Ekspor") { showExportChooser() }, LinearLayout.LayoutParams(WRAP, dp(42)).apply { marginStart = dp(8) })
        return bar
    }

    private lateinit var undoBtn: View
    private lateinit var redoBtn: View

    /** Urungkan/Ulangi meredup bila tidak ada langkah. */
    private fun paintUndo() {
        if (!::undoBtn.isInitialized) return
        fun fade(v: View, a: Float) { if (v.alpha != a) { if (Motion.on()) v.animate().alpha(a).setDuration(Motion.FAST).start() else v.alpha = a } }
        fade(undoBtn, if (undo.canUndo) 1f else 0.35f)
        fade(redoBtn, if (undo.canRedo) 1f else 0.35f)
    }

    /** Bilah rumus: nama sel/rentang, fx, isian. Enter = turun satu baris (seperti Excel). */
    private fun formulaBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.SURFACE)
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        // satu kapsul utuh: nama sel · fx · isian (tanpa kotak bersudut)
        val cap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(C.SURFACE, 100, C.LINE, 1)
            setPadding(dp(5), dp(4), dp(5), dp(4))
        }
        bar.add(cap, w = 0, weight = 1f)
        activeCellPill = pill("A1", C.TEAL, C.TEAL_BG, 11f).apply {
            isClickable = true
            contentDescription = "Pergi ke sel"
            setOnClickListener { showGoTo() }
        }
        cap.add(activeCellPill, w = WRAP)
        val fxBtn = tv("fx", 14f, C.ACCENT, true).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = shape(C.BLUE_BG, 100)
            isClickable = true
            isFocusable = true
            contentDescription = "Asisten rumus"
            setOnClickListener { showFormulaAssistantSheet() }
        }
        cap.add(fxBtn, w = WRAP, side = 4)
        formulaEt = field("Ketik teks, angka, atau rumus (=SUM…)", multi = false).apply {
            textSize = 13f
            typeface = Fonts.body(this@SheetEditorActivity)
            setTextColor(C.TEXT)
            background = null
            setPadding(dp(6), dp(4), dp(10), dp(4))
            // fokus: kapsul pembungkusnya yang diberi cincin warna (bukan kotak kedua di dalam kapsul)
            onFocusChangeListener = View.OnFocusChangeListener { _, has ->
                background = null
                (parent as? View)?.background = if (has) shape(C.SURFACE, 100, C.TEAL, 2) else shape(C.SURFACE, 100, C.LINE, 1)
            }
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, action, ev ->
                val enterKey = ev != null && ev.keyCode == android.view.KeyEvent.KEYCODE_ENTER && ev.action == android.view.KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE || enterKey) {
                    commitTyping()
                    val r = selRange().bottom + 1
                    while (sh.rows.size <= r) sh.rows.add(mutableListOf())
                    grid.structureChanged()
                    selectCell(r, activeCol, true)
                    true
                } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (updatingFormula) return
                    val r = activeRow; val c = activeCol
                    if (r < 0 || c < 0) return
                    beginTyping()
                    while (sh.rows.size <= r) sh.rows.add(mutableListOf())
                    sh.type(r, c, s?.toString().orEmpty())
                    if (c >= sh.cols) sh.cols = c + 1
                    refreshCells()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { if (!pickingNow) pickLen = -1 }
            })
        }
        cap.add(formulaEt, w = 0, weight = 1f, side = 2)
        return bar
    }

    // ================= PITA ALAT (RIBBON) =================
    // Senada dengan editor Word: tab = kontrol segmen kapsul dengan pil yang meluncur; tab Beranda = tombol ikon di
    // dalam kapsul berkelompok (seperti Pages), tab lain = kapsul ikon + label. Tidak ada sudut tajam.

    private val toggles = HashMap<String, TextView>()
    private val grouped = HashSet<View>()
    private var fillSwatch: View? = null
    private var colorSwatch: View? = null
    private var toolGroup: LinearLayout? = null
    private lateinit var tabRow: PillRow
    private val tabViews = ArrayList<TextView>()
    private lateinit var modeRow: PillRow
    private var tabShown = false

    private fun ribbon(): LinearLayout {
        val box = vbox().apply { setBackgroundColor(C.SURFACE2) }
        tabRow = PillRow(this).apply {
            background = shape(C.SURFACE, 100, C.LINE, 1)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            pillColor = C.TEAL
            textOn = C.ON_TEAL
        }
        tabRow.pillEdge = dp(3).toFloat()
        listOf("Beranda", "Sisipkan", "Data", "Tampilan").forEachIndexed { i, n ->
            val t = tv(n, 13f, C.MUTED, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = rippleBg(100)
                isClickable = true
                setOnClickListener { if (i != ribbonTab) haptic(this); showTab(i) }
            }
            t.squish(0.95f) { tabRow.invalidate() }
            tabViews.add(t)
            tabRow.add(t, w = WRAP, weight = 1f)
        }
        box.add(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(12), dp(4), dp(12), dp(6))
            addView(tabRow)
        })
        val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
        toolsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), dp(8)) }
        scroll.addView(toolsRow)
        toolsScroll = scroll
        box.add(scroll)
        showTab(ribbonTab)
        return box
    }

    /** Pindah tab pita: pil meluncur, alat lama memudar & alat baru bergeser masuk dari arah tab yang dipilih. */
    private fun showTab(i: Int) {
        val prev = ribbonTab
        ribbonTab = i
        tabViews.forEachIndexed { k, t -> t.isSelected = k == i }
        val animate = tabShown && prev != i && Motion.on()
        tabRow.mark(tabViews[i], animate)
        tabShown = true
        (toolsScroll as? android.widget.HorizontalScrollView)?.scrollTo(0, 0)
        if (animate) toolsRow.swapContent(if (i > prev) Motion.SHIFT_DP else -Motion.SHIFT_DP, 0) { buildTools() } else buildTools()
    }

    /** Sheet / Dokumen: kontrol segmen kecil di bilah bawah, pilnya meluncur. */
    private fun modeToggle(): View {
        modeRow = PillRow(this).apply {
            background = shape(C.SURFACE2, 100)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            pillColor = C.TEAL
            textOn = C.ON_TEAL
        }
        modeRow.pillEdge = dp(3).toFloat()
        modeSheetBtn = tv("Sheet", 12f, C.MUTED, true).apply { contentDescription = "Mode sheet"; setOnClickListener { setDocMode(false) } }
        modeDocBtn = tv("Dokumen", 12f, C.MUTED, true).apply { contentDescription = "Mode dokumen (pratinjau Word)"; setOnClickListener { setDocMode(true) } }
        for (b in listOf(modeSheetBtn, modeDocBtn)) {
            b.gravity = Gravity.CENTER
            b.setPadding(dp(12), dp(5), dp(12), dp(5))
            b.background = rippleBg(100)
            b.isClickable = true
            b.squish(0.95f) { modeRow.invalidate() }
            modeRow.add(b, w = WRAP)
        }
        modeRow.post { paintMode(false) }
        return modeRow
    }

    private fun paintMode(animate: Boolean) {
        if (!::modeRow.isInitialized) return
        modeSheetBtn.isSelected = !docMode; modeDocBtn.isSelected = docMode
        modeRow.mark(if (docMode) modeDocBtn else modeSheetBtn, animate && Motion.on())
    }

    /** Kapsul kelompok alat yang sedang diisi; [sep] menutupnya. */
    private fun group(): LinearLayout = toolGroup ?: LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = shape(C.SURFACE, 100, C.LINE, 1)
        setPadding(dp(3), 0, dp(3), 0)
        toolsRow.addView(this, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(8) })
        toolGroup = this
    }

    private fun toolBg(on: Boolean, inGroup: Boolean): android.graphics.drawable.Drawable =
        if (inGroup) { if (on) android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), shape(C.TEAL_SOFT, 100), null) else rippleBg(100) }
        else android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(C.RIPPLE),
            if (on) shape(C.TEAL_SOFT, 100, C.TEAL, 1) else shape(C.SURFACE, 100, C.LINE, 1), null
        )

    /**
     * Alat pita. Di tab Beranda, tombol ikon / satu huruf masuk kapsul berkelompok; tombol berlabel berdiri sendiri
     * sebagai kapsul. Nama alat selalu ada untuk pembaca layar & tooltip (tekan lama).
     */
    private fun tool(label: String, icon: Int = 0, desc: String = label, key: String? = null, onClick: () -> Unit): TextView {
        val inGroup = ribbonTab == 0 && label.length <= 1
        val t = tv(label, 13f, C.TEXT, true).apply {
            // ikon sebagai drawable samping (bukan ImageSpan di dalam teks): selalu tepat di tengah tegak bersama
            // teksnya, apa pun metrik fonnya
            if (icon != 0) androidx.core.content.ContextCompat.getDrawable(this@SheetEditorActivity, icon)?.mutate()?.let { d ->
                d.setBounds(0, 0, dp(18), dp(18))
                setCompoundDrawablesRelative(d, null, null, null)
                compoundDrawablePadding = if (label.isEmpty()) 0 else dp(6)
                compoundDrawableTintList = android.content.res.ColorStateList.valueOf(C.TEXT)
            }
            gravity = Gravity.CENTER
            background = toolBg(false, inGroup)
            isClickable = true
            contentDescription = desc
            tooltipText = desc
            setOnClickListener { onClick(); if (key != null && toggles[key] === this) boing(0.8f) }
            springPress(if (inGroup) 0.86f else 0.94f)
        }
        if (key != null) toggles[key] = t
        if (inGroup) {
            grouped.add(t)
            t.minWidth = dp(38)
            t.setPadding(dp(6), 0, dp(6), 0)
            group().addView(t, LinearLayout.LayoutParams(WRAP, dp(34)))
        } else {
            toolGroup = null
            t.setPadding(dp(12), 0, dp(14), 0)
            toolsRow.addView(t, LinearLayout.LayoutParams(WRAP, dp(40)).apply { marginEnd = dp(6) })
        }
        return t
    }

    /**
     * Kapsul zoom melayang di pojok lembar: −, persen (ketuk = kembali 100%), +. Alternatif tombol untuk gestur cubit
     * (ES-13); target sentuh 44 dp.
     */
    private fun zoomBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(C.SURFACE, 100, C.LINE, 1)
            elevation = dp(4).toFloat()
            setPadding(dp(2), 0, dp(2), 0)
        }
        fun iconBtn(icon: Int, desc: String, onClick: () -> Unit) = android.widget.ImageView(this).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(C.TEXT)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = rippleBg(100)
            contentDescription = desc; tooltipText = desc
            isClickable = true
            setOnClickListener { onClick() }
            springPress(0.86f)
        }
        val out = iconBtn(R.drawable.ic_zoom_out, "Perkecil") { grid.zoomBy(1f / 1.25f) }
        val pct = tv("100%", 13f, C.TEXT, true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(52)
            background = rippleBg(100)
            isClickable = true
            setOnClickListener { grid.setZoom(1f) }
            springPress(0.92f)
        }
        val inn = iconBtn(R.drawable.ic_zoom_in, "Perbesar") { grid.zoomBy(1.25f) }
        bar.addView(out, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(pct, LinearLayout.LayoutParams(WRAP, dp(44)))
        bar.addView(inn, LinearLayout.LayoutParams(dp(44), dp(44)))
        fun sync(z: Float) {
            val p = kotlin.math.round(z * 100).toInt()
            pct.text = "$p%"
            pct.contentDescription = "Zoom $p persen. Ketuk untuk kembali ke 100 persen"
            out.isEnabled = z > SheetGridView.MIN_ZOOM + 0.001f; out.alpha = if (out.isEnabled) 1f else 0.35f
            inn.isEnabled = z < SheetGridView.MAX_ZOOM - 0.001f; inn.alpha = if (inn.isEnabled) 1f else 0.35f
        }
        grid.onZoom = { sync(it) }
        sync(grid.zoom)
        return bar
    }

    /** Pemisah kelompok: kapsul berikutnya dimulai baru (jarak antar-kapsul sudah memisahkan). */
    private fun sep() {
        if (toolGroup == null && toolsRow.childCount > 0) (toolsRow.getChildAt(toolsRow.childCount - 1).layoutParams as? LinearLayout.LayoutParams)?.marginEnd = dp(10)
        toolGroup = null
    }

    /** Tombol warna: huruf + garis warna membulat di bawahnya (seperti Excel), di dalam kapsul kelompok. */
    private fun swatchTool(label: String, desc: String, onClick: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rippleBg(100)
            setPadding(dp(8), 0, dp(8), 0)
            minimumWidth = dp(38)
            isClickable = true
            contentDescription = desc
            tooltipText = desc
            setOnClickListener { onClick() }
            springPress(0.86f)
        }
        box.add(tv(label, 13f, C.TEXT, true).apply { gravity = Gravity.CENTER; includeFontPadding = false }, w = WRAP)
        val bar = View(this)
        box.add(bar, w = dp(18), h = dp(4), top = 2)
        group().addView(box, LinearLayout.LayoutParams(WRAP, dp(34)))
        return bar
    }

    private fun pickFill() = ColorPicker.show(this, "Warna Isi Sel", activeStyle().fill, "Tanpa isi") { c -> applyStyle("Warna isi") { it.copy(fill = c) } }
    private fun pickTextColor() = ColorPicker.show(this, "Warna Teks", activeStyle().color, "Otomatis") { c -> applyStyle("Warna teks") { it.copy(color = c) } }

    /** Isi pita sesuai tab. */
    private fun buildTools() {
        if (!::toolsRow.isInitialized) return
        toolsRow.removeAllViews(); toggles.clear(); grouped.clear(); fillSwatch = null; colorSwatch = null; toolGroup = null
        when (ribbonTab) {
            0 -> {
                tool("", R.drawable.ic_paste, "Tempel") { paste() }
                tool("", R.drawable.ic_copy, "Salin") { copy(false) }
                tool("", R.drawable.ic_cut, "Potong") { copy(true) }
                sep()
                tool("B", desc = "Tebal", key = "b") { toggleStyle("Tebal", { it.bold }) { s, v -> s.copy(bold = v) } }
                    .apply { typeface = android.graphics.Typeface.DEFAULT_BOLD }
                tool("I", desc = "Miring", key = "i") { toggleStyle("Miring", { it.italic }) { s, v -> s.copy(italic = v) } }
                    .apply { setTypeface(typeface, android.graphics.Typeface.ITALIC) }
                tool("U", desc = "Garis bawah", key = "u") { toggleStyle("Garis bawah", { it.underline }) { s, v -> s.copy(underline = v) } }
                    .apply { paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG }
                tool("S", desc = "Coret", key = "s") { toggleStyle("Coret", { it.strike }) { s, v -> s.copy(strike = v) } }
                    .apply { paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG }
                sep()
                fillSwatch = swatchTool("Isi", "Warna isi sel") { pickFill() }
                colorSwatch = swatchTool("A", "Warna teks") { pickTextColor() }
                sep()
                tool("⇤", desc = "Rata kiri", key = "al") { setAlign(HAlign.LEFT) }
                tool("↔", desc = "Rata tengah", key = "ac") { setAlign(HAlign.CENTER) }
                tool("⇥", desc = "Rata kanan", key = "ar") { setAlign(HAlign.RIGHT) }
                tool("Bungkus", R.drawable.ic_line_break, "Bungkus teks", key = "wrap") {
                    val v = !activeStyle().wrap
                    applyStyle(if (v) "Bungkus teks" else "Lepas bungkus") { it.copy(wrap = v) }
                    fitRowsOfSelection()
                }
                sep()
                tool(sizeLabel(), desc = "Ukuran huruf", key = "size") { pickFontSize() }
                tool("Gabung", R.drawable.ic_merge, "Gabung & tengahkan", key = "merge") { toggleMerge() }
                tool("Format angka", desc = "Format angka") { pickNumFmt() }
                sep()
                tool("", R.drawable.ic_format_clear, "Hapus format") { applyStyle("Hapus format") { CellStyle.DEFAULT } }
                tool("Hapus isi", R.drawable.ic_trash, "Hapus isi sel") { clearContents() }
            }
            1 -> {
                tool("Baris di atas", R.drawable.ic_plus) { insertRows(selRange().top, selRange().rows) }
                tool("Baris di bawah", R.drawable.ic_plus) { insertRows(selRange().bottom + 1, selRange().rows) }
                tool("Kolom di kiri", R.drawable.ic_plus) { insertCols(selRange().left, selRange().cols) }
                tool("Kolom di kanan", R.drawable.ic_plus) { insertCols(selRange().right + 1, selRange().cols) }
                sep()
                tool("Hapus baris", R.drawable.ic_minus) { deleteRows() }
                tool("Hapus kolom", R.drawable.ic_minus) { deleteCols() }
                sep()
                tool("Σ AutoSum") { autoSum() }
                tool("fx Rumus") { showFormulaAssistantSheet() }
            }
            2 -> {
                tool("Urutkan A→Z") { sortSelection(true) }
                tool("Urutkan Z→A") { sortSelection(false) }
                sep()
                tool("Isi ke bawah", R.drawable.ic_down) { fill(true) }
                tool("Isi ke kanan", R.drawable.ic_next) { fill(false) }
                sep()
                tool("Cari & Ganti", R.drawable.ic_search) { showFindReplaceSheet() }
                tool("Pergi ke sel") { showGoTo() }
            }
            else -> {
                tool("Lebar kolom…") { askSize(true) }
                tool("Tinggi baris…") { askSize(false) }
                tool("Pas otomatis") { autoFitSelection() }
                sep()
                tool("Sembunyikan kolom") { hide(true) }
                tool("Sembunyikan baris") { hide(false) }
                tool("Tampilkan semua") { unhide() }
                sep()
                tool(if (currentGridlines) "Garis kisi: Ya" else "Garis kisi: Tidak", R.drawable.ic_grid) {
                    currentGridlines = !currentGridlines
                    SheetSettings.setShowGridlines(this, currentGridlines)
                    buildTools(); refreshCells()
                }
                if (art != null) tool(if (showArt) "Gambar & grafik: Ya" else "Gambar & grafik: Tidak", R.drawable.ic_image) {
                    showArt = !showArt; grid.layer?.shown = showArt; dismissEditMenu()
                    buildTools()
                }
                tool("Mode Dokumen", R.drawable.ic_doc) { setDocMode(true) }
            }
        }
        refreshRibbon()
    }

    private fun uiReady() = uiBuilt && sheets.isNotEmpty()

    private fun sizeLabel(): String {
        val s = if (uiReady()) activeStyle().size else 0f
        val v = if (s > 0f) s else CellStyle.BASE_SIZE
        return (if (v % 1f == 0f) v.toInt().toString() else v.toString()) + " pt"
    }

    /** Gaya baru saja diubah lewat tombol pita → tombolnya memantul saat menyala. */
    private var styleTapped = false

    /** Tombol pita mengikuti gaya sel aktif. */
    private fun refreshRibbon() {
        if (!uiReady()) return
        val st = activeStyle()
        fun mark(k: String, on: Boolean) {
            val t = toggles[k] ?: return
            t.setTextColor(if (on) C.TEAL else C.TEXT)
            t.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(if (on) C.TEAL else C.TEXT)
            t.background = toolBg(on, t in grouped)
            if (on && !t.isSelected && styleTapped) t.boing(0.78f)   // baru dinyalakan lewat ketukan (bukan pindah sel)
            t.isSelected = on
        }
        mark("b", st.bold); mark("i", st.italic); mark("u", st.underline); mark("s", st.strike)
        mark("al", st.align == HAlign.LEFT); mark("ac", st.align == HAlign.CENTER); mark("ar", st.align == HAlign.RIGHT)
        mark("wrap", st.wrap)
        mark("merge", sh.mergeAt(activeRow, activeCol) != null)
        toggles["size"]?.text = sizeLabel()
        fillSwatch?.background = shape(if (st.fill != 0) st.fill else C.LINE, 100)
        colorSwatch?.background = shape(if (st.color != 0) st.color else C.TEXT, 100)
        styleTapped = false
    }

    // ================= MODE DOKUMEN =================

    /** Pratinjau terakhir + kunci isinya: pindah bolak-balik tanpa perubahan langsung memakai halaman yang sama. */
    private var docCache: Pair<Int, SheetPrint.Renderer>? = null
    private var docJob = 0

    /**
     * Sheet ⇄ Dokumen tanpa kedip: grid tetap tampil sampai halaman siap, lalu keduanya bersilang-pudar sementara
     * bilah rumus & pita alat melipat/membuka dengan halus (tidak melompat). Tidak ada dialog peredup layar;
     * penanda "Menyiapkan halaman…" kecil hanya muncul bila penyusunan halaman memang lama.
     */
    private fun setDocMode(on: Boolean) {
        if (on == docMode || !uiReady()) return
        commitTyping()
        dismissEditMenu(false); noteCard?.hide()
        docMode = on
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(formulaEt.windowToken, 0)
        formulaEt.clearFocus()
        paintMode(true)
        val sheetPane = gridBox.parent as View
        val job = ++docJob
        if (!on) {
            docLoading.animate().cancel(); docLoading.visibility = View.GONE
            foldBars(true)
            crossfade(docView, sheetPane)
            updateStatus()
            return
        }
        showStatus(null)
        val title = sheetTitleEt.text.toString().ifBlank { "Spreadsheet" }
        val lines = currentGridlines
        val key = (fingerprint() * 31 + title.hashCode()) * 31 + (if (lines) 1 else 0) + (if (showArt) 2 else 0) + (if (art?.loaded == true) 4 else 0)
        val ready = docCache?.takeIf { it.first == key }?.second
        if (ready != null) { showDoc(ready, sheetPane); return }
        val grids = shownSheets().map { printGrid(it, if (sheets.size == 1) title else it.name) }
        // penanda kecil hanya bila lama (>250 ms) — penyusunan cepat tidak memunculkan apa-apa
        val slow = Runnable { if (docMode && job == docJob) { docLoading.alpha = 0f; docLoading.visibility = View.VISIBLE; docLoading.animate().alpha(1f).setDuration(Motion.FAST).start() } }
        contentFrame.postDelayed(slow, 250)
        Thread {
            val r = runCatching { SheetPrint.Renderer(title, grids, lines, { c, sc, r -> art?.paint(c, sc, r, docView.pxPerUnit(r.width() / sc.w.toFloat())) }) }
            runOnUiThread {
                contentFrame.removeCallbacks(slow)
                if (isFinishing || isDestroyed || job != docJob || !docMode) return@runOnUiThread
                r.onSuccess { rd -> docCache = key to rd; showDoc(rd, sheetPane) }
                    .onFailure { docLoading.visibility = View.GONE; setDocMode(false); fail(it) }
            }
        }.start()
    }

    private fun showDoc(rd: SheetPrint.Renderer, sheetPane: View) {
        if (docView.renderer !== rd) docView.renderer = rd
        if (docLoading.visibility == View.VISIBLE)
            docLoading.animate().alpha(0f).setDuration(Motion.FAST).withEndAction { docLoading.visibility = View.GONE }.start()
        foldBars(false)
        crossfade(sheetPane, docView)
    }

    /** [from] memudar & sedikit mengecil, [to] muncul dari sedikit lebih kecil — bersamaan, satu gerakan. */
    private fun crossfade(from: View, to: View) {
        from.animate().cancel(); to.animate().cancel()
        if (!Motion.on()) {
            from.visibility = View.GONE; from.alpha = 1f
            to.visibility = View.VISIBLE; to.alpha = 1f; to.scaleX = 1f; to.scaleY = 1f
            return
        }
        if (to.visibility != View.VISIBLE) { to.alpha = 0f; to.scaleX = 0.97f; to.scaleY = 0.97f }
        to.visibility = View.VISIBLE
        to.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.MED).setInterpolator(Motion.STANDARD).start()
        if (from.visibility == View.VISIBLE)
            from.animate().alpha(0f).scaleX(0.98f).scaleY(0.98f).setDuration(Motion.FAST).setInterpolator(Motion.STANDARD)
                .withEndAction { from.visibility = View.GONE; from.alpha = 1f; from.scaleX = 1f; from.scaleY = 1f }.start()
    }

    private val folds = HashMap<View, android.animation.ValueAnimator>()
    /** Tinggi asli bilah sebelum dilipat: dipakai lagi saat dibuka, jadi tidak ada lompatan kecil di akhir animasi. */
    private val naturalH = HashMap<View, Int>()

    /** Bilah rumus & pita alat melipat ([show] = false) / membuka dengan tinggi yang mengalir, bukan hilang sekejap. */
    private fun foldBars(show: Boolean) {
        for (v in listOf(formulaBarV, ribbonV)) fold(v, show)
    }

    private fun fold(v: View, show: Boolean) {
        folds.remove(v)?.cancel()
        val lp = v.layoutParams ?: return
        if (!Motion.on() || !v.isAttachedToWindow) {
            lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT; v.layoutParams = lp
            v.alpha = 1f; v.visibility = if (show) View.VISIBLE else View.GONE
            return
        }
        val from = if (v.visibility == View.VISIBLE) v.height else 0
        if (!show && lp.height == android.view.ViewGroup.LayoutParams.WRAP_CONTENT && from > 0) naturalH[v] = from
        val to = if (show) naturalH[v] ?: run {
            val parentW = (v.parent as? View)?.width ?: v.width
            v.measure(View.MeasureSpec.makeMeasureSpec(parentW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.measuredHeight
        } else 0
        v.visibility = View.VISIBLE
        lp.height = from; v.layoutParams = lp
        val anim = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = Motion.MED
            interpolator = Motion.STANDARD
            addUpdateListener {
                lp.height = it.animatedValue as Int; v.layoutParams = lp
                v.alpha = if (to > 0) it.animatedFraction else 1f - it.animatedFraction
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled) return
                    folds.remove(v)
                    lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT; v.layoutParams = lp
                    v.alpha = 1f
                    v.visibility = if (show) View.VISIBLE else View.GONE
                }
            })
        }
        folds[v] = anim
        anim.start()
    }

    // ================= NILAI & TAMPILAN SEL =================

    /** Isi berubah: semua nilai terhitung dibuang. */
    private fun invalidateValues() { engine.clear(); shown.clear(); art?.stale() }

    private fun key(r: Int, c: Int): Long = (r.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)

    private fun valueOf(s: SheetData, r: Int, c: Int): Any? = engine.value(s, r, c)

    /** Teks tampilan sel (rumus dihitung, format angka diterapkan). */
    private fun display(s: SheetData, r: Int, c: Int): String = engine.text(s, r, c)

    private val gridSource = object : SheetGridView.Source {
        override fun sheet() = sh
        override fun text(r: Int, c: Int): String {
            val k = key(r, c)
            shown[k]?.let { return it }
            val t = display(sh, r, c)
            shown[k] = t
            return t
        }
        override fun align(r: Int, c: Int): Int {
            val a = sh.cell(r, c)?.style?.align ?: HAlign.AUTO
            if (a != HAlign.AUTO) return a
            if (sh.cell(r, c)?.valStr.isNullOrEmpty()) return HAlign.LEFT
            return when (valueOf(sh, r, c)) { is Double -> HAlign.RIGHT; is Boolean, is FormulaEngine.FErr -> HAlign.CENTER; else -> HAlign.LEFT }
        }
        override fun numeric(r: Int, c: Int) = sh.cell(r, c)?.valStr?.isNotEmpty() == true && valueOf(sh, r, c) is Double
        override fun selection() = selRange()
        override fun activeRow() = activeRow
        override fun activeCol() = activeCol
        override fun gridlines() = currentGridlines
        override fun select(kind: Int, ar: Int, ac: Int, r: Int, c: Int, phase: Int, menu: Boolean) = onGridSelect(kind, ar, ac, r, c, phase, menu)
        override fun doubleTap(r: Int, c: Int) { selectCell(r, c, false); startEditing() }
        override fun resized(col: Boolean, index: Int, from: Float, sizeDp: Float, done: Boolean) = onResized(col, index, from, sizeDp, done)
    }

    // ================= SELEKSI =================

    /** Rentang terpilih (diperluas mencakup sel gabungan yang tersentuh, seperti Excel). */
    private fun selRange(): CellRange {
        var r = CellRange(activeRow, activeCol, selR, selC).norm()
        if (sheets.isEmpty() || sh.merges.isEmpty()) return r
        var changed = true
        var guard = 0
        while (changed && guard++ < 32) {
            changed = false
            for (m in sh.merges) if (m.intersects(r) && !(r.top <= m.top && r.bottom >= m.bottom && r.left <= m.left && r.right >= m.right)) {
                r = CellRange(minOf(r.top, m.top), minOf(r.left, m.left), maxOf(r.bottom, m.bottom), maxOf(r.right, m.right)); changed = true
            }
        }
        return r
    }

    /** Seleksi dibatasi ke baris & kolom yang ada. */
    private fun selClamped(): CellRange? {
        val s = selRange()
        if (sh.rows.isEmpty()) return null
        return CellRange(s.top.coerceIn(0, sh.rows.size - 1), s.left.coerceIn(0, sh.cols - 1), s.bottom.coerceIn(0, sh.rows.size - 1), s.right.coerceIn(0, sh.cols - 1))
    }

    private fun activeStyle(): CellStyle = styleAt(activeRow, activeCol)

    /** Gaya sel; sel yang masih kosong memakai format yang sudah disiapkan berkasnya (kolom harga, tanggal, font). */
    private fun styleAt(r: Int, c: Int): CellStyle = sh.cell(r, c)?.takeUnless { it.isBlank }?.style ?: sh.hint(r, c)

    private fun selectCell(r: Int, c: Int, scroll: Boolean = true) {
        val pr = activeRow; val pc = activeCol
        if (pr != r || pc != c) commitTyping()
        activeRow = r.coerceAtLeast(0); activeCol = c.coerceAtLeast(0)
        selR = activeRow; selC = activeCol
        syncFormulaBar()
        if (!::grid.isInitialized) return
        grid.invalidate()
        if (scroll) grid.ensureVisible(activeRow, activeCol)
        if (pr != r || pc != c) grid.pulseActive(0.92f)
        refreshRibbon(); updateStatus()
        if (pr != r || pc != c) showNote()
    }

    // --- menyisipkan rujukan saat mengetik rumus ---
    private var pickStart = -1
    private var pickLen = -1
    private var pickingNow = false

    private fun picking(): Boolean {
        if (!formulaEt.hasFocus()) return false
        val t = formulaEt.text
        if (!t.startsWith("=")) return false
        if (pickLen >= 0) return true
        val at = formulaEt.selectionStart
        if (at <= 0) return false
        return t[at - 1] in "=(+-*/^,;:&<>"
    }

    private fun onGridSelect(kind: Int, ar: Int, ac: Int, r: Int, c: Int, phase: Int, menu: Boolean) {
        if (kind == SheetGridView.KIND_CELLS && picking()) {
            // mengetik rumus: ketuk / seret sel = sisipkan rujukannya (A1 atau A1:B5)
            val ref = CellRange(ar, ac, r, c).norm().ref()
            val t = formulaEt.text
            if (pickLen < 0) { pickStart = formulaEt.selectionStart.coerceIn(0, t.length); pickLen = 0 }
            val end = (pickStart + pickLen).coerceAtMost(t.length)
            pickingNow = true
            t.replace(pickStart, end, ref)
            pickingNow = false
            pickLen = ref.length
            formulaEt.setSelection((pickStart + pickLen).coerceAtMost(formulaEt.text.length))
            if (phase == SheetGridView.PHASE_END) pickLen = -1
            return
        }
        val wasSingleSame = selRange().isSingle && activeRow == ar && activeCol == ac && ar == r && ac == c
        when (kind) {
            SheetGridView.KIND_COLS -> { setActive(0, ac); selR = (sh.rows.size - 1).coerceAtLeast(0); selC = c }
            SheetGridView.KIND_ROWS -> { setActive(ar, 0); selR = r; selC = (sh.cols - 1).coerceAtLeast(0) }
            SheetGridView.KIND_ALL -> { setActive(0, 0); selR = (sh.rows.size - 1).coerceAtLeast(0); selC = (sh.cols - 1).coerceAtLeast(0) }
            else -> { setActive(ar, ac); selR = r; selC = c }
        }
        syncFormulaBar()
        grid.invalidate()
        refreshRibbon(); updateStatus()
        if (phase == SheetGridView.PHASE_END) {
            if (kind == SheetGridView.KIND_CELLS && ar == r && ac == c && !menu) grid.pulseActive(0.92f)
            // menu aksi: seleksi dengan tekan lama, kolom/baris utuh, atau ketuk lagi sel yang sudah aktif
            if (menu || kind != SheetGridView.KIND_CELLS || wasSingleSame) showSelectionMenu()
            if (kind == SheetGridView.KIND_CELLS && ar == r && ac == c && !menu) showNote()
        }
    }

    private fun setActive(r: Int, c: Int) {
        if (activeRow != r || activeCol != c) commitTyping()
        activeRow = r; activeCol = c
    }

    private fun syncFormulaBar() {
        if (!::formulaEt.isInitialized) return
        val raw = CellEntry.edit(sh.cell(activeRow, activeCol), dateBase())      // tanggal tampil "25/12/2026", bukan 46381
        updatingFormula = true
        formulaEt.setText(raw)
        formulaEt.setSelection(formulaEt.text.length)
        updatingFormula = false
        pickLen = -1
        val sel = selRange()
        val oneCell = sel.isSingle || sh.mergeAt(activeRow, activeCol)?.let { it.top == sel.top && it.left == sel.left && it.bottom == sel.bottom && it.right == sel.right } == true
        activeCellPill.morphText(if (oneCell) CellRange.a1(activeRow, activeCol) else "${sel.rows}B × ${sel.cols}K")
    }

    private fun startEditing() {
        formulaEt.requestFocus()
        formulaEt.setSelection(formulaEt.text.length)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(formulaEt, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Bilah status ala Excel: jumlah, rata-rata, hitung untuk seleksi lebih dari satu sel. */
    private fun updateStatus() {
        if (!::statusTv.isInitialized) return
        val s = selClamped()
        val oneMerged = s != null && sh.mergeAt(s.top, s.left)?.let { it.top == s.top && it.left == s.left && it.bottom == s.bottom && it.right == s.right } == true
        if (docMode || s == null) { showStatus(null); return }
        if (s.isSingle || oneMerged) { showStatus(cellHint(s.top, s.left)); return }
        val cells = s.rows.toLong() * s.cols
        if (cells > 400_000) { showStatus("${s.ref()} · ${nf0.format(cells)} sel"); return }
        var sum = 0.0; var n = 0; var filled = 0
        for (r in s.top..s.bottom) {
            val row = sh.rows.getOrNull(r) ?: continue
            for (c in s.left..minOf(s.right, row.size - 1)) {
                if (row[c].valStr.isEmpty()) continue
                filled++
                val v = valueOf(sh, r, c)
                if (v is Double) { sum += v; n++ }
            }
        }
        showStatus(if (n > 0) "Jumlah ${nfGeneral.format(sum)}  ·  Rata-rata ${nfGeneral.format(sum / n)}  ·  Hitung $filled"
            else "Hitung $filled")
    }

    /** Penjelasan singkat untuk sel yang hasilnya tidak dihitung di sini; null = sel biasa. */
    private fun cellHint(r: Int, c: Int): String? {
        val cell = sh.cell(r, c) ?: return null
        if (cell.valStr.length < 2 || cell.valStr[0] != '=') return null
        val k = cell.kept
        if (k?.kind == FxKeep.TEXT) return null
        val v = valueOf(sh, r, c)
        return when {
            v === FormulaEngine.LATER -> "Dihitung saat dibuka di Excel"
            k != null -> "Hasil dari Excel · dihitung ulang saat dibuka di Excel"
            v === FormulaEngine.ERROR && !formulaEt.hasFocus() -> "Rumus belum lengkap, disimpan sebagai teks"
            else -> null
        }
    }

    /** Kapsul ringkasan muncul memantul dari bawah, teksnya bergulir saat berganti, dan tenggelam saat hilang. */
    private fun showStatus(text: String?) {
        val v = statusTv
        if (text == null) {
            if (v.visibility != View.VISIBLE || v.tag == "hiding") return
            if (!Motion.on()) { v.visibility = View.GONE; return }
            v.tag = "hiding"
            v.animate().alpha(0f).translationY(dp(10).toFloat()).scaleX(0.94f).scaleY(0.94f).setDuration(Motion.FAST)
                .setInterpolator(Motion.STANDARD).withEndAction { if (v.tag == "hiding") { v.visibility = View.GONE; v.tag = null } }.start()
            return
        }
        val wasShown = v.visibility == View.VISIBLE && v.tag != "hiding"
        v.tag = null
        if (wasShown) { if (v.text.toString() != text) v.morphText(text); return }
        v.text = text
        v.visibility = View.VISIBLE
        if (!Motion.on()) { v.alpha = 1f; v.translationY = 0f; v.scaleX = 1f; v.scaleY = 1f; return }
        v.alpha = 0f; v.translationY = dp(12).toFloat(); v.scaleX = 0.92f; v.scaleY = 0.92f
        v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(Motion.SPRING_MS).setInterpolator(Motion.SPRING).start()
    }

    // ================= PENYEGARAN =================

    /** Struktur berubah (baris/kolom/templat/sheet): ukur ulang grid & pastikan sel aktif tampak. */
    private fun renderGrid() {
        invalidateValues()
        if (!::grid.isInitialized) return
        activeRow = activeRow.coerceIn(0, (sh.rows.size - 1).coerceAtLeast(0))
        activeCol = activeCol.coerceIn(0, (sh.cols - 1).coerceAtLeast(0))
        selR = selR.coerceIn(0, (sh.rows.size - 1).coerceAtLeast(0))
        selC = selC.coerceIn(0, (sh.cols - 1).coerceAtLeast(0))
        grid.structureChanged()
        grid.layer?.refresh()
        grid.ensureVisible(activeRow, activeCol, animate = false)
        syncFormulaBar(); refreshRibbon(); updateStatus()
    }

    /** Isi atau gaya sel berubah: hitung ulang nilai & gambar ulang. */
    private fun refreshCells() {
        invalidateValues()
        if (::grid.isInitialized) grid.invalidate()
        updateStatus()
    }

    // ================= GAMBAR, GRAFIK, BENTUK =================

    /** Muat isi yang melayang di atas sel dari salinan berkas aslinya (di latar). */
    private fun attachArt() {
        val book = origin ?: return; val objects = sheets.flatMap { it.objects }; if (objects.isEmpty()) return
        val was = book.sheets.mapNotNull { it.origin }
        val a = SheetArt(this, SheetDrafts.source(this, draftId), { SheetFeed(sheets, was, book.defs, engine, currentCurrency) }) { if (::grid.isInitialized) { grid.invalidate(); if (docMode) docView.invalidate() } }
        art = a; a.load(objects)
        grid.layer = SheetObjectLayer(this, grid, a, object : SheetObjectLayer.Host {
            override fun sheet() = sh
            override fun picked(o: SheetObject?, menu: Boolean) {
                noteCard?.hide()
                if (o == null) { dismissEditMenu(); updateStatus(); return }
                commitTyping(); if (menu) showObjectMenu(o) else dismissEditMenu()
                showStatus(null)
            }
            override fun placed(was: SheetObject, now: SheetObject) = placeObject(was, now)
            override fun trail(text: String?) = showStatus(text)
            override fun sources(o: SheetObject) = chartSources(o).filter { it.second.first === sh }.map { it.first to it.second.second }
        })
    }

    private fun chartSources(o: SheetObject): List<Pair<Int, Pair<SheetData, CellRange>>> {
        val spec = art?.item(o)?.chart ?: return emptyList(); val book = origin ?: return emptyList()
        val feed = SheetFeed(sheets, book.sheets.mapNotNull { it.origin }, book.defs, engine, currentCurrency)
        return spec.refs.flatMap { (kind, f) -> feed.areas(f).orEmpty().map { kind to it } }
    }

    private fun objectWord(o: SheetObject) = when (o.kind) { SheetObject.CHART -> "grafik"; SheetObject.IMAGE -> "gambar"; else -> if (o.text.isNotEmpty()) "kotak teks" else "bentuk" }

    /** Letak/ukuran baru: satu langkah Urungkan; lembar diperpanjang bila objek ditaruh di luar isinya. */
    private fun placeObject(was: SheetObject, now: SheetObject) {
        val s = sh; val key = SheetArt.key(was)
        fun put(o: SheetObject) { s.objects = s.objects.map { if (SheetArt.key(it) == key) o else it } }
        put(was)
        val moved = kotlin.math.abs(was.box(s).let { it[2] - it[0] } - now.box(s).let { it[2] - it[0] }) < 1 && kotlin.math.abs(was.box(s).let { it[3] - it[1] } - now.box(s).let { it[3] - it[1] }) < 1
        commitTyping()
        val before = StructState(s, false)
        put(now); val e = now.box(s); val lastR = s.rowH.indexAt(e[3]); val lastC = s.colW.indexAt(e[2])
        if (lastC >= s.cols) s.cols = lastC + 1
        while (s.rows.size <= lastR) s.rows.add(mutableListOf())
        val after = StructState(s, false)
        undo.push(UndoStack.Edit((if (moved) "Pindahkan " else "Ubah ukuran ") + objectWord(was), { before.apply(s); afterObject(s, key); grid.layer?.glide(now) }, { after.apply(s); afterObject(s, key); grid.layer?.glide(was) }))
        grid.structureChanged()
    }

    /** Setelah Urungkan/Ulangi pada objek: lembarnya dibuka dan objeknya digulir sampai tampak (sel aktif tidak ikut). */
    private fun afterObject(s: SheetData, key: String) {
        val i = sheets.indexOf(s); if (i >= 0 && i != cur) { cur = i; activeRow = 0; activeCol = 0; selR = 0; selC = 0; updateSheetBar(); renderGrid() }
        invalidateValues(); grid.structureChanged(); grid.layer?.refresh(); updateStatus()
        s.objects.firstOrNull { !it.gone && SheetArt.key(it) == key }?.box(s)?.let { grid.reveal(it[0], it[1], it[2], it[3]) }
    }

    private fun showObjectMenu(o: SheetObject) {
        val layer = grid.layer ?: return; val box = android.graphics.RectF(); if (!layer.frame(box)) return
        fun act(f: () -> Unit) = { dismissEditMenu(true); f() }
        val it = art?.item(o); val items = ArrayList<SelectionGlass.Item>()
        if (it?.chart != null || o.kind == SheetObject.IMAGE) items.add(SelectionGlass.Item("Perbesar", act { enlarge(o) }, R.drawable.ic_full))
        if (it?.chart != null && chartSources(o).isNotEmpty()) items.add(SelectionGlass.Item("Lihat data", act { gotoSource(o) }, R.drawable.ic_grid))
        if (o.text.isNotBlank()) items.add(SelectionGlass.Item("Salin teks", act { copyText(o.text) }, R.drawable.ic_copy))
        if (it?.chart != null || it?.anchor != null) items.add(SelectionGlass.Item("Bagikan", act { shareObject(o) }, R.drawable.ic_share))
        items.add(SelectionGlass.Item("Hapus", act { deleteObject(o) }, R.drawable.ic_trash))
        // objek lebih besar dari layar: menunya tetap di bagian yang tampak
        if (!box.intersect(grid.headLeft, grid.headTop, grid.width.toFloat(), grid.height.toFloat())) return
        editMenuShown = true
        SelectionGlass.show(grid, box, items)
    }

    private fun copyText(t: String) {
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Teks", t)); toast("Teks disalin")
    }

    private fun deleteObject(o: SheetObject) {
        val s = sh; val key = SheetArt.key(o); val word = objectWord(o)
        fun flag(gone: Boolean) { s.objects = s.objects.map { if (SheetArt.key(it) == key) it.copy(gone = gone) else it } }
        grid.layer?.pick(null, false); flag(true); haptic(grid)
        undo.push(UndoStack.Edit("Hapus $word", { flag(false); afterObject(s, key) }, { flag(true); afterObject(s, key) }))
        grid.invalidate(); updateStatus()
        toast(word.replaceFirstChar { it.uppercase() } + " dihapus. Bisa diurungkan.")
    }

    /** Lompat ke sel sumber grafik dan memilihnya. */
    private fun gotoSource(o: SheetObject) {
        val (s, rg) = chartSources(o).let { l -> l.firstOrNull { it.first == ChartSpec.VALUES } ?: l.firstOrNull() }?.second ?: return
        val at = sheets.indexOf(s); if (at < 0) return
        grid.layer?.pick(null, false)
        if (at != cur) switchSheet(at, if (at > cur) 1 else -1)
        setActive(rg.top.coerceAtMost(sh.rows.size - 1), rg.left.coerceAtMost(sh.cols - 1)); selR = rg.bottom; selC = rg.right
        syncFormulaBar(); grid.invalidate(); grid.reveal(sh.colW.pos(rg.left), sh.rowH.pos(rg.top), sh.colW.pos(rg.right + 1), sh.rowH.pos(rg.bottom + 1))
        grid.pulseActive(0.9f); refreshRibbon(); updateStatus()
    }

    /** Grafik/gambar selebar layar; grafik bisa disentuh untuk membaca nilainya. */
    private fun enlarge(o: SheetObject) {
        val a = art ?: return; val it = a.item(o) ?: return; val d = a.data(o)
        val b = o.box(sh); val ratio = ((b[2] - b[0]) / (b[3] - b[1]).coerceAtLeast(1.0)).coerceIn(0.4, 4.0)
        sheet { body, dismiss ->
            val chart = it.chart
            sheetHeader(body, if (chart != null) R.drawable.ic_chart else R.drawable.ic_image, C.TEAL, C.TEAL_BG, (if (chart != null) d?.title else o.alt)?.ifBlank { null } ?: o.name.ifEmpty { "Gambar" }, chart?.kindName ?: sh.name, dismiss)
            val pad = vbox().apply { setPadding(dp(16), dp(4), dp(16), dp(20)) }
            if (chart != null && d != null) {
                val (row, say) = chartReadout()
                val frame = FrameLayout(this).apply { background = shape(0xFFFFFFFF.toInt(), 16); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; addView(ChartView(this@SheetEditorActivity, chart, d, ratio, say), FrameLayout.LayoutParams(MATCH, WRAP)) }
                pad.add(frame); pad.add(row, top = 10)
                if (chartSources(o).isNotEmpty()) pad.add(btn("Lihat data di sheet", true, C.TEAL, R.drawable.ic_grid) { dismiss(); gotoSource(o) }, top = 12)
            } else a.scene(o, b[2] - b[0], b[3] - b[1])?.let { sc ->
                val v = android.widget.ImageView(this).apply { adjustViewBounds = true; maxHeight = resources.displayMetrics.heightPixels * 6 / 10; contentDescription = o.alt.ifEmpty { o.name }; background = shape(0xFFFFFFFF.toInt(), 16); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; minimumHeight = dp(120) }
                pad.add(v)
                Perf.io.execute { val bmp = runCatching { drawObject(sc, 1600) }.getOrNull(); runOnUiThread { if (!isFinishing && bmp != null) { v.setImageBitmap(bmp); if (Motion.on()) { v.alpha = 0f; v.animate().alpha(1f).setDuration(Motion.MED).start() } } } }
            }
            pad.add(btn("Bagikan sebagai gambar", false, C.ACCENT, R.drawable.ic_share) { dismiss(); shareObject(o) }, top = 8)
            body.add(pad)
        }
    }

    /** Vektor/gambar → bitmap selebar kira-kira [px] (di latar). */
    private fun drawObject(sc: Scene, px: Int): android.graphics.Bitmap =
        XlsxPackage(SheetDrafts.source(this, draftId)).use { pk -> val k = (px / sc.w).coerceIn(1.0, 4.0); SheetArtImage.render(this, sc, k.toFloat(), SheetArtImage.loader(pk, k)) }

    private fun shareObject(o: SheetObject) {
        val b = o.box(sh); val sc = art?.scene(o, b[2] - b[0], b[3] - b[1]) ?: return
        val name = (art?.data(o)?.title ?: o.alt.ifEmpty { o.name }).ifBlank { objectWord(o) }
        work("Menyiapkan gambar…", {
            val out = Files.namedOut(this, Files.baseName(name).take(60).ifBlank { "Gambar" }, "png"); val bmp = drawObject(sc, 1600)
            java.io.FileOutputStream(out).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bmp.recycle(); out
        }) { r -> r.onSuccess { Files.share(this, Files.uriFor(this, it), "image/png", false) }.onFailure { fail(it) } }
    }

    /** Komentar sel aktif tampil di dekat selnya. */
    private fun showNote() {
        noteCard?.hide()
        if (docMode || !::grid.isInitialized) return
        val r = activeRow; val c = activeCol; if (!selRange().let { it.isSingle || sh.mergeAt(r, c) != null }) return
        val n = sh.noteAt(r, c) ?: return
        grid.postDelayed({
            if (isFinishing || activeRow != r || activeCol != c || docMode || !grid.isAttachedToWindow) return@postDelayed
            val m = sh.mergeAt(r, c); val rf = android.graphics.RectF(); grid.cellsRect(m ?: CellRange(r, c, r, c), rf)
            val a = IntArray(2); val h = IntArray(2); grid.getLocationInWindow(a); contentFrame.getLocationInWindow(h); rf.offset((a[0] - h[0]).toFloat(), (a[1] - h[1]).toFloat())
            noteCard?.show(n, rf)
        }, 280L)
    }

    // ================= URUNGKAN / ULANGI =================

    private var typing: SheetData? = null
    private var typingR = 0
    private var typingC = 0
    private var typingBefore: SheetCell? = null

    private fun beginTyping() {
        if (typing != null && (typing !== sh || typingR != activeRow || typingC != activeCol)) commitTyping()
        if (typing == null) { typing = sh; typingR = activeRow; typingC = activeCol; typingBefore = sh.cell(activeRow, activeCol)?.copy() }
    }

    /** Ketikan pada satu sel = satu langkah Urungkan. */
    private fun commitTyping() {
        val s = typing ?: return
        typing = null
        val r = typingR; val c = typingC
        val before = typingBefore
        if ((before?.valStr ?: "") == (s.cell(r, c)?.valStr ?: "")) return
        if (settle(s, r, c)) { refreshCells(); if (s === sh && activeRow == r && activeCol == c) syncFormulaBar() }
        val after = s.cell(r, c)?.copy()
        if ((before?.valStr ?: "") == (after?.valStr ?: "") && (before?.style ?: CellStyle.DEFAULT) == (after?.style ?: CellStyle.DEFAULT)) return    // tanggal yang sama diketik ulang
        undo.push(UndoStack.Edit("Ketik", { putCell(s, r, c, before); afterEdit(s) }, { putCell(s, r, c, after); afterEdit(s) }))
    }

    /** Ketikan selesai: "Rp 15.000", "12%", dan "25/12/2026" menjadi angka berformat seperti di Excel ([CellEntry]). */
    private fun settle(s: SheetData, r: Int, c: Int): Boolean {
        val cell = s.cell(r, c) ?: return false
        val x = CellEntry.settle(cell.valStr, cell.style, currentCurrency, dateBase()) ?: return false
        cell.valStr = x.text; cell.style = x.style
        return true
    }
    private fun dateBase() = if (origin?.date1904 == true) 1462 else 0

    private fun putCell(s: SheetData, r: Int, c: Int, v: SheetCell?) {
        if (v == null) { s.cell(r, c)?.take(null); return }
        while (s.rows.size <= r) s.rows.add(mutableListOf())
        s.ensure(r, c).take(v)
    }

    /** Setelah Urungkan/Ulangi: tampilkan sheet yang berubah. */
    private fun afterEdit(s: SheetData) {
        val i = sheets.indexOf(s)
        if (i >= 0 && i != cur) { cur = i; updateSheetBar() }
        renderGrid()
    }

    private fun doUndo() {
        commitTyping()
        val e = undo.undo()
        toast(if (e == null) "Tidak ada yang bisa diurungkan" else "Diurungkan: ${e.label}")
    }

    private fun doRedo() {
        commitTyping()
        val e = undo.redo()
        toast(if (e == null) "Tidak ada yang bisa diulangi" else "Diulangi: ${e.label}")
    }

    private class Snap(val top: Int, val cells: Array<Array<SheetCell?>>, val rowCount: Int, val cols: Int)

    private fun snapshot(s: SheetData, rg: CellRange): Snap {
        val bottom = minOf(rg.bottom, s.rows.size - 1)
        val h = (bottom - rg.top + 1).coerceAtLeast(0)
        val arr = Array(h) { i ->
            val row = s.rows[rg.top + i]
            Array(rg.cols) { j -> row.getOrNull(rg.left + j)?.copy() }
        }
        return Snap(rg.top, arr, s.rows.size, s.cols)
    }

    private fun restore(s: SheetData, snap: Snap, rg: CellRange) {
        // baris yang ditambahkan operasi ini dibuang; yang ada dikembalikan
        while (s.rows.size > snap.rowCount) s.rows.removeAt(s.rows.size - 1)
        while (s.rows.size < snap.rowCount) s.rows.add(mutableListOf())
        s.cols = snap.cols
        for (r in rg.top..minOf(rg.bottom, s.rows.size - 1)) {
            val i = r - snap.top
            for (j in 0 until rg.cols) putCell(s, r, rg.left + j, if (i in snap.cells.indices) snap.cells[i][j] else null)
        }
    }

    /** Ubah isi/gaya sel dalam [rg] dengan satu langkah Urungkan. */
    private fun editRegion(label: String, rg: CellRange, s: SheetData = sh, block: () -> Unit) {
        commitTyping()
        val before = snapshot(s, rg)
        block()
        val after = snapshot(s, rg)
        undo.push(UndoStack.Edit(label, { restore(s, before, rg); afterEdit(s) }, { restore(s, after, rg); afterEdit(s) }))
        renderGrid()
    }

    /** Keadaan struktur lembar (untuk sisip/hapus baris & kolom, ukuran, gabungan). */
    private class StructState(s: SheetData, private val deep: Boolean) {
        private val rows: List<MutableList<SheetCell>> = if (deep) s.rows.map { ArrayList(it) } else ArrayList(s.rows)
        private val cols = s.cols
        private val colW = java.util.TreeMap(s.colW.sizes)
        private val rowH = java.util.TreeMap(s.rowH.sizes)
        private val merges = ArrayList(s.merges)
        private val rowMap = s.rowMap; private val colMap = s.colMap; private val objects = s.objects
        fun apply(s: SheetData) {
            s.rows.clear()
            if (deep) rows.forEach { s.rows.add(ArrayList(it)) } else s.rows.addAll(rows)
            s.cols = cols
            s.colW.sizes.clear(); s.colW.sizes.putAll(colW); s.colW.touch()
            s.rowH.sizes.clear(); s.rowH.sizes.putAll(rowH); s.rowH.touch()
            s.merges.clear(); s.merges.addAll(merges)
            s.rowMap = rowMap; s.colMap = colMap; s.objects = objects
        }
    }

    /** Perubahan struktur dengan satu langkah Urungkan. [block] mengembalikan rumus yang ditulis ulang (di semua sheet). */
    private fun structural(label: String, deep: Boolean, s: SheetData = sh, block: () -> List<SheetOps.FormulaChange>) {
        commitTyping()
        val before = StructState(s, deep)
        val fx = block()
        val after = StructState(s, deep)
        undo.push(UndoStack.Edit(label, {
            before.apply(s); fx.forEach { it.undo() }; afterEdit(s)
        }, {
            after.apply(s); fx.forEach { it.redo() }; afterEdit(s)
        }))
        renderGrid()
    }

    // ================= FORMAT =================

    /** Terapkan perubahan gaya ke seluruh seleksi. */
    private fun applyStyle(label: String, f: (CellStyle) -> CellStyle) {
        val rg = selClamped() ?: return
        editRegion(label, rg) {
            for (r in rg.top..rg.bottom) for (c in rg.left..rg.right) {
                val st = f(styleAt(r, c))
                sh.ensure(r, c).style = st
            }
        }
        grid.pulseActive(0.9f)
    }

    private fun toggleStyle(label: String, get: (CellStyle) -> Boolean, set: (CellStyle, Boolean) -> CellStyle) {
        styleTapped = true
        val v = !get(activeStyle())
        applyStyle(label) { set(it, v) }
    }

    private fun setAlign(a: Int) {
        val v = if (activeStyle().align == a) HAlign.AUTO else a
        applyStyle("Perataan") { it.copy(align = v) }
    }

    private fun pickFontSize() {
        val labels = FONT_SIZES.map { (if (it % 1f == 0f) it.toInt().toString() else it.toString()) + " pt" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Ukuran Huruf").setItems(labels) { _, i ->
            val v = FONT_SIZES[i]
            applyStyle("Ukuran huruf") { it.copy(size = if (v == CellStyle.BASE_SIZE) 0f else v) }
            fitRowsOfSelection()
        }.setNegativeButton("Batal", null).show()
    }

    /** Baris yang isinya membesar (huruf besar / dibungkus) dipaskan tingginya — seperti Excel. */
    private fun fitRowsOfSelection() {
        val rg = selClamped() ?: return
        if (rg.rows > 500) return
        for (r in rg.top..rg.bottom) {
            val fit = grid.fitRow(r)
            if (fit > sh.rowH.size(r) || (sh.rowH.sizes.containsKey(r) && fit < sh.rowH.size(r))) sh.rowH.set(r, fit)
        }
        grid.structureChanged()
    }

    private fun pickNumFmt() {
        val labels = CellNumFmt.LABELS.mapIndexed { i, l -> if (i == CellNumFmt.CURRENCY) "$l ($currentCurrency)" else l }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Format Angka").setSingleChoiceItems(labels, activeStyle().numFmt) { d, i ->
            d.dismiss()
            // pilihan sendiri menggantikan kode format asli dari berkas
            applyStyle("Format angka") { it.copy(numFmt = i, fmt = "") }
        }.setNegativeButton("Batal", null).show()
    }

    private fun clearContents() {
        val rg = selClamped() ?: return
        editRegion("Hapus isi", rg) {
            for (r in rg.top..rg.bottom) { val row = sh.rows[r]; for (c in rg.left..minOf(rg.right, row.size - 1)) row[c].valStr = "" }
        }
    }

    /** Gabung & tengahkan / pisahkan. */
    private fun toggleMerge() {
        val rg = selClamped() ?: return
        val existing = sh.merges.filter { it.intersects(rg) }
        if (existing.isNotEmpty()) {
            structural("Pisahkan sel", false) { sh.merges.removeAll(existing.toSet()); emptyList() }
            toast("Sel dipisahkan")
            return
        }
        if (rg.isSingle) { toast("Pilih beberapa sel untuk digabung (tekan lama lalu geser)"); return }
        if (sh.liveTables().any { it.at.intersects(rg) }) { toast("Sel di dalam Tabel Excel tidak bisa digabung"); return }
        val others = (rg.top..rg.bottom).sumOf { r -> (rg.left..rg.right).count { c -> !(r == rg.top && c == rg.left) && sh.cell(r, c)?.valStr?.isNotEmpty() == true } }
        val go = {
            commitTyping()
            val s = sh
            val beforeCells = snapshot(s, rg)
            val beforeMerges = ArrayList(s.merges)
            for (r in rg.top..rg.bottom) for (c in rg.left..rg.right) if (!(r == rg.top && c == rg.left)) s.cell(r, c)?.valStr = ""
            s.ensure(rg.top, rg.left).let { it.style = it.style.copy(align = HAlign.CENTER) }
            s.merges.add(rg)
            val afterCells = snapshot(s, rg)
            val afterMerges = ArrayList(s.merges)
            undo.push(UndoStack.Edit("Gabung sel", {
                restore(s, beforeCells, rg); s.merges.clear(); s.merges.addAll(beforeMerges); afterEdit(s)
            }, {
                restore(s, afterCells, rg); s.merges.clear(); s.merges.addAll(afterMerges); afterEdit(s)
            }))
            selectCell(rg.top, rg.left, false)
            renderGrid()
        }
        if (others > 0) AlertDialog.Builder(this).setTitle("Gabungkan sel?")
            .setMessage("Hanya isi sel kiri-atas (${CellRange.a1(rg.top, rg.left)}) yang dipertahankan; isi $others sel lain akan dihapus.")
            .setPositiveButton("Gabungkan") { _, _ -> go() }.setNegativeButton("Batal", null).show()
        else go()
    }

    // ================= BARIS & KOLOM =================

    private fun insertRows(at: Int, n: Int) {
        val count = n.coerceIn(1, 10_000)
        val pos = at.coerceIn(0, sh.rows.size)
        structural(if (count == 1) "Sisipkan baris" else "Sisipkan $count baris", false) { SheetOps.insertRows(sheets, sh, pos, count) }
        selectCell(pos, activeCol)
    }

    private fun deleteRows() {
        val rg = selClamped() ?: return
        if (rg.rows >= sh.rows.size) { toast("Minimal harus ada 1 baris"); return }
        structural(if (rg.rows == 1) "Hapus baris" else "Hapus ${rg.rows} baris", false) { SheetOps.deleteRows(sheets, sh, rg.top, rg.rows) }
        selectCell(rg.top.coerceAtMost(sh.rows.size - 1), activeCol)
    }

    private fun insertCols(at: Int, n: Int) {
        val count = n.coerceIn(1, 1000)
        val pos = at.coerceIn(0, sh.cols)
        structural(if (count == 1) "Sisipkan kolom" else "Sisipkan $count kolom", true) { SheetOps.insertCols(sheets, sh, pos, count) }
        selectCell(activeRow, pos)
    }

    private fun deleteCols() {
        val rg = selClamped() ?: return
        if (rg.cols >= sh.cols) { toast("Minimal harus ada 1 kolom"); return }
        structural(if (rg.cols == 1) "Hapus kolom" else "Hapus ${rg.cols} kolom", true) { SheetOps.deleteCols(sheets, sh, rg.left, rg.cols) }
        selectCell(activeRow, rg.left.coerceAtMost(sh.cols - 1))
    }

    private fun onResized(col: Boolean, index: Int, from: Float, size: Float, done: Boolean) {
        if (!done) return
        commitTyping()
        val s = sh
        val sel = selRange()
        // kolom/baris utuh terpilih & yang diubah termasuk di dalamnya → semua ikut (seperti Excel)
        val full = if (col) sel.top == 0 && sel.bottom >= s.rows.size - 1 else sel.left == 0 && sel.right >= s.cols - 1
        val targets = if (full && (if (col) index in sel.left..sel.right else index in sel.top..sel.bottom))
            (if (col) sel.left..sel.right else sel.top..sel.bottom).toList() else listOf(index)
        val axis = if (col) s.colW else s.rowH
        val before = java.util.TreeMap(axis.sizes).apply { if (from == axis.def) remove(index) else put(index, from) }
        for (t in targets) axis.set(t, size)
        val after = java.util.TreeMap(axis.sizes)
        undo.push(UndoStack.Edit(if (col) "Lebar kolom" else "Tinggi baris", {
            axis.sizes.clear(); axis.sizes.putAll(before); axis.touch(); afterEdit(s)
        }, {
            axis.sizes.clear(); axis.sizes.putAll(after); axis.touch(); afterEdit(s)
        }))
        grid.structureChanged()
    }

    private fun askSize(col: Boolean) {
        val rg = selClamped() ?: return
        val axis = if (col) sh.colW else sh.rowH
        val curSize = axis.size(if (col) rg.left else rg.top)
        val curV = if (col) SheetUnits.toChars(curSize) else SheetUnits.toPt(curSize)
        val et = field(if (col) "Lebar (karakter)" else "Tinggi (pt)", number = true).apply { setText(String.format(Locale.ROOT, "%.1f", curV)) }
        val box = vbox(12).apply { setPadding(dp(20), dp(8), dp(20), dp(8)); add(et) }
        AlertDialog.Builder(this).setTitle(if (col) "Lebar Kolom" else "Tinggi Baris")
            .setMessage(if (col) "Satuan Excel: jumlah karakter (bawaan 8,43)." else "Satuan Excel: poin (bawaan 15).")
            .setView(box)
            .setPositiveButton("Terapkan") { _, _ ->
                val v = et.text.toString().replace(',', '.').toFloatOrNull() ?: return@setPositiveButton
                val dpV = (if (col) SheetUnits.ofChars(v) else SheetUnits.ofPt(v)).coerceIn(0f, if (col) 800f else 400f)
                structural(if (col) "Lebar kolom" else "Tinggi baris", false) {
                    for (i in (if (col) rg.left..rg.right else rg.top..rg.bottom)) axis.set(i, dpV)
                    emptyList()
                }
            }.setNegativeButton("Batal", null).show()
    }

    private fun autoFitSelection() {
        val rg = selClamped() ?: return
        structural("Pas otomatis", false) {
            if (rg.cols <= 200) for (c in rg.left..rg.right) sh.colW.set(c, grid.fitColumn(c))
            if (rg.rows <= 500) for (r in rg.top..rg.bottom) sh.rowH.set(r, grid.fitRow(r))
            emptyList()
        }
    }

    private fun hide(col: Boolean) {
        val rg = selClamped() ?: return
        if (col && rg.cols >= sh.cols || !col && rg.rows >= sh.rows.size) { toast("Tidak bisa menyembunyikan semuanya"); return }
        structural(if (col) "Sembunyikan kolom" else "Sembunyikan baris", false) {
            for (i in (if (col) rg.left..rg.right else rg.top..rg.bottom)) (if (col) sh.colW else sh.rowH).set(i, 0f)
            emptyList()
        }
        toast(if (col) "Kolom disembunyikan. Tampilkan lagi lewat Tampilan → Tampilkan semua." else "Baris disembunyikan. Tampilkan lagi lewat Tampilan → Tampilkan semua.")
    }

    private fun unhide() {
        val hidden = sh.colW.sizes.count { it.value <= 0f } + sh.rowH.sizes.count { it.value <= 0f }
        if (hidden == 0) { toast("Tidak ada kolom/baris tersembunyi"); return }
        structural("Tampilkan semua", false) {
            sh.colW.sizes.entries.removeAll { it.value <= 0f }; sh.colW.touch()
            sh.rowH.sizes.entries.removeAll { it.value <= 0f }; sh.rowH.touch()
            emptyList()
        }
    }

    // ================= DATA =================

    /** Urutkan baris dalam seleksi (atau seluruh tabel bila satu sel/kolom dipilih) menurut kolom sel aktif. */
    private fun sortSelection(asc: Boolean) {
        val sel = selClamped() ?: return
        val whole = sel.cols == 1
        var top = if (whole) 0 else sel.top
        val bottom = if (whole) sh.rows.size - 1 else sel.bottom
        val left = if (whole) 0 else sel.left
        val right = if (whole) sh.cols - 1 else sel.right
        // baris judul (semua sel berisi tebal) tidak ikut diurutkan
        val first = sh.rows.getOrNull(top)
        if (first != null && first.any { it.valStr.isNotEmpty() } && first.filter { it.valStr.isNotEmpty() }.all { it.isBold } && bottom > top) top++
        if (bottom <= top) { toast("Tidak ada data untuk diurutkan"); return }
        val col = activeCol.coerceIn(left, right)
        val rg = CellRange(top, left, bottom, right)
        val keys = (top..bottom).map { r -> r to valueOf(sh, r, col) }
        val cmp = Comparator<Pair<Int, Any?>> { a, b ->
            val x = a.second; val y = b.second
            // kosong selalu di akhir
            if (x == null || x == "") return@Comparator if (y == null || y == "") 0 else 1
            if (y == null || y == "") return@Comparator -1
            val rank = { v: Any -> when (v) { is Double -> 0; is String -> 1; is Boolean -> 2; else -> 3 } }
            val ra = rank(x); val rb = rank(y)
            val c = if (ra != rb) ra.compareTo(rb) else when (x) {
                is Double -> x.compareTo(y as Double)
                is String -> x.lowercase(Locale.ROOT).compareTo((y as String).lowercase(Locale.ROOT))
                is Boolean -> x.compareTo(y as Boolean)
                else -> 0
            }
            if (asc) c else -c
        }
        val order = keys.sortedWith(cmp).map { it.first }
        editRegion(if (asc) "Urutkan A→Z" else "Urutkan Z→A", rg) {
            val copies = order.map { r -> (left..right).map { c -> sh.cell(r, c)?.copy() } }
            copies.forEachIndexed { i, cells ->
                val dst = top + i; val src = order[i]
                cells.forEachIndexed { j, cell ->
                    val c = left + j
                    if (cell == null) sh.cell(dst, c)?.take(null) else sh.ensure(dst, c).copyOf(cell, dst - src, 0, moved = true)
                }
            }
        }
        toast((if (asc) "Diurutkan A→Z" else "Diurutkan Z→A") + " menurut kolom ${CellRange.colName(col)}")
    }

    /** Isi ke bawah / kanan (Ctrl+D / Ctrl+R): baris/kolom pertama seleksi disalin, rumus ikut bergeser. */
    private fun fill(down: Boolean) {
        val rg = selClamped() ?: return
        if (if (down) rg.rows < 2 else rg.cols < 2) {
            toast(if (down) "Pilih beberapa baris dulu (tekan lama lalu geser ke bawah)" else "Pilih beberapa kolom dulu (tekan lama lalu geser ke kanan)"); return
        }
        editRegion(if (down) "Isi ke bawah" else "Isi ke kanan", rg) {
            for (r in rg.top..rg.bottom) for (c in rg.left..rg.right) {
                val sr = if (down) rg.top else r; val sc = if (down) c else rg.left
                if (r == sr && c == sc) continue
                sh.ensure(r, c).copyOf(sh.cell(sr, sc), r - sr, c - sc)
            }
        }
    }

    private fun autoSum() {
        val sel = selClamped() ?: return
        if (!sel.isSingle && sel.rows >= 2) {
            // rentang terpilih: jumlah tiap kolom di bawahnya
            val target = sel.bottom + 1
            editRegion("AutoSum", CellRange(target, sel.left, target, sel.right)) {
                while (sh.rows.size <= target) sh.rows.add(mutableListOf())
                for (c in sel.left..sel.right) {
                    val name = CellRange.colName(c)
                    sh.type(target, c, "=SUM($name${sel.top + 1}:$name${sel.bottom + 1})").let { it.style = it.style.copy(bold = true) }
                }
            }
            selectCell(target, sel.left)
            return
        }
        // satu sel: jumlahkan angka berurutan di atasnya
        var top = activeRow - 1
        while (top >= 0 && valueOf(sh, top, activeCol) is Double) top--
        if (top + 1 > activeRow - 1) { toast("Tidak ada angka di atas sel ini"); return }
        val name = CellRange.colName(activeCol)
        editRegion("AutoSum", CellRange(activeRow, activeCol, activeRow, activeCol)) {
            sh.type(activeRow, activeCol, "=SUM($name${top + 2}:$name$activeRow)")
        }
        syncFormulaBar()
    }

    // ================= PAPAN KLIP =================

    private class Clip(val cells: List<List<SheetCell?>>, val top: Int, val left: Int, val text: String)
    private var clip: Clip? = null

    private fun copy(cut: Boolean) {
        val rg = selClamped() ?: return
        commitTyping()
        if (rg.rows.toLong() * rg.cols > 2_000_000) { toast("Seleksi terlalu besar untuk disalin"); return }
        val cells = (rg.top..rg.bottom).map { r -> (rg.left..rg.right).map { c -> sh.cell(r, c)?.copy() } }
        val text = (rg.top..rg.bottom).joinToString("\n") { r -> (rg.left..rg.right).joinToString("\t") { c -> display(sh, r, c) } }
        clip = Clip(cells, rg.top, rg.left, text)
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Sel spreadsheet", text))
        } catch (_: Exception) {}
        if (cut) {
            editRegion("Potong", rg) {
                for (r in rg.top..rg.bottom) for (c in rg.left..rg.right) sh.cell(r, c)?.take(null)
            }
            toast("${rg.rows * rg.cols} sel dipotong — pilih sel tujuan lalu Tempel")
        } else toast("${rg.rows * rg.cols} sel disalin")
    }

    private fun paste() {
        val sys = try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null }
        val c = clip
        val r0 = activeRow; val c0 = activeCol
        if (c != null && (sys == null || sys == c.text)) {
            // dari editor ini: isi + format, rumus ikut bergeser
            val h = c.cells.size; val w = c.cells.maxOf { it.size }
            val rg = CellRange(r0, c0, r0 + h - 1, c0 + w - 1)
            editRegion("Tempel", rg) {
                while (sh.rows.size <= rg.bottom) sh.rows.add(mutableListOf())
                if (rg.right >= sh.cols) sh.cols = rg.right + 1
                c.cells.forEachIndexed { i, row -> row.forEachIndexed { j, cell -> sh.ensure(r0 + i, c0 + j).copyOf(cell, r0 - c.top, c0 - c.left) } }
            }
            activeRow = r0; activeCol = c0; selR = rg.bottom; selC = rg.right
            syncFormulaBar(); grid.invalidate(); updateStatus()
            return
        }
        if (sys.isNullOrEmpty()) { toast("Papan klip kosong"); return }
        // teks dari aplikasi lain: baris = baris baru, tab = kolom (tabel dari web/Excel/Sheets)
        val data = sys.replace("\r\n", "\n").trimEnd('\n').split('\n').map { it.split('\t') }
        val w = data.maxOf { it.size }
        val rg = CellRange(r0, c0, r0 + data.size - 1, c0 + w - 1)
        editRegion("Tempel", rg) {
            while (sh.rows.size <= rg.bottom) sh.rows.add(mutableListOf())
            if (rg.right >= sh.cols) sh.cols = rg.right + 1
            data.forEachIndexed { i, row -> row.forEachIndexed { j, v -> sh.type(r0 + i, c0 + j, v); settle(sh, r0 + i, c0 + j) } }
        }
        activeRow = r0; activeCol = c0; selR = rg.bottom; selC = rg.right
        syncFormulaBar(); grid.invalidate(); updateStatus()
    }

    // ================= MENU SELEKSI =================

    /** Menu seleksi sedang tampil (kapsul kaca bersama: [SelectionGlass]). */
    private var editMenuShown = false

    /**
     * Menu aksi seleksi ala iOS 26: kapsul KACA di atas seleksi (Potong · Salin · Tempel · …) — kapsul yang sama dengan
     * menu seleksi teks di seluruh aplikasi ([SelectionGlass]). "›" berganti ke halaman aksi berikutnya (kapsul
     * meluncur & berganti isi), "‹" kembali. Hilang saat grid disentuh.
     */
    private fun showSelectionMenu() {
        val rg = selRange()
        val merged = sh.merges.any { it.intersects(rg) }
        fun act(f: () -> Unit) = { dismissEditMenu(true); f() }
        val pages = listOf(
            listOf(
                SelectionGlass.Item("Potong", act { copy(true) }, R.drawable.ic_cut),
                SelectionGlass.Item("Salin", act { copy(false) }, R.drawable.ic_copy),
                SelectionGlass.Item("Tempel", act { paste() }, R.drawable.ic_paste),
                SelectionGlass.Item("Hapus", act { clearContents() }),
                SelectionGlass.Item("Sunting", act { startEditing() })
            ),
            listOf(
                SelectionGlass.Item("Warna isi", act { pickFill() }),
                SelectionGlass.Item("Warna teks", act { pickTextColor() }),
                SelectionGlass.Item(if (merged) "Pisahkan" else "Gabung", act { toggleMerge() }),
                SelectionGlass.Item("Isi ke bawah", act { fill(true) })
            ),
            listOf(
                SelectionGlass.Item("Sisip baris", act { insertRows(rg.top, rg.rows) }),
                SelectionGlass.Item("Sisip kolom", act { insertCols(rg.left, rg.cols) }),
                SelectionGlass.Item("Hapus baris", act { deleteRows() }),
                SelectionGlass.Item("Hapus kolom", act { deleteCols() })
            ),
            listOf(
                SelectionGlass.Item("A→Z", act { sortSelection(true) }),
                SelectionGlass.Item("Z→A", act { sortSelection(false) }),
                SelectionGlass.Item("Pas otomatis", act { autoFitSelection() })
            )
        )
        // kotak seleksi dalam koordinat grid
        val (x1, y1) = grid.rangeCorner(minOf(rg.top, sh.rows.size - 1) - 1, minOf(rg.left, sh.cols - 1) - 1)
        val (x2, y2) = grid.rangeCorner(minOf(rg.bottom, sh.rows.size - 1), minOf(rg.right, sh.cols - 1))
        val box = android.graphics.RectF(x1, y1, x2, y2)
        fun page(i: Int) {
            val items = ArrayList<SelectionGlass.Item>()
            if (i > 0) items.add(SelectionGlass.Item("‹", { page(i - 1) }))
            items.addAll(pages[i])
            if (i < pages.size - 1) items.add(SelectionGlass.Item("›", { page(i + 1) }))
            SelectionGlass.show(grid, box, items)
        }
        editMenuShown = true
        page(0)
    }

    private fun dismissEditMenu(animate: Boolean = true) {
        if (!editMenuShown) return
        editMenuShown = false
        // kapsul kaca selalu memudar sendiri (pegas); [animate] dipertahankan untuk pemanggil lama
        SelectionGlass.hide(grid)
    }

    // ================= SHEET (TAB BAWAH) =================

    private fun switchSheet(idx: Int, dir: Int) {
        commitTyping()
        cur = idx
        activeRow = 0; activeCol = 0; selR = 0; selC = 0
        grid.scrollToOrigin()
        renderGrid()
        gridBox.cascadeIn(dyDp = if (dir == 0) 14 else 0, dxDp = 22 * dir)
        updateSheetBar(true)
    }

    private fun updateSheetBar(bounce: Boolean = false) {
        if (!::sheetBarContainer.isInitialized) return
        sheetBarContainer.removeAllViews()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(2), dp(6), dp(2)) }
        sheets.forEachIndexed { idx, s ->
            val isSel = idx == cur
            row.add(tv(s.name, 12f, if (isSel) C.ON_TEAL else C.TEXT, true).apply {
                background = if (isSel) shape(C.TEAL, 100) else shape(C.SURFACE, 100, C.LINE, 1)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                isClickable = true
                springPress(0.92f)
                if (isSel && bounce) boing(0.85f)
                if (s.hidden) {      // disembunyikan di Excel: tetap bisa dibuka di sini, tetapi redup dan bertanda
                    val eye = getDrawable(R.drawable.ic_eye_off)!!.mutate().apply { setBounds(0, 0, dp(13), dp(13)); setTint(if (isSel) C.ON_TEAL else C.MUTED) }
                    setCompoundDrawablesRelative(eye, null, null, null); compoundDrawablePadding = dp(5)
                    if (!isSel) setTextColor(C.MUTED)
                    contentDescription = "${s.name}, disembunyikan di Excel"
                }
                // ketuk lagi tab yang sedang terbuka = kelola sheet (sama dengan tekan lama)
                setOnClickListener { if (cur != idx) switchSheet(idx, if (idx > cur) 1 else -1) else showSheetOptions(idx) }
                setOnLongClickListener { haptic(this); showSheetOptions(idx); true }
            }, w = WRAP, side = 3)
        }
        row.add(tv("+", 16f, C.TEAL, true).apply {
            gravity = Gravity.CENTER
            background = shape(C.TEAL_SOFT, 100)
            includeFontPadding = false
            contentDescription = "Tambah sheet"
            setPadding(dp(13), dp(5), dp(13), dp(7))
            isClickable = true
            springPress(0.9f)
            setOnClickListener {
                commitTyping()
                val used = takenNames(null)
                var n = sheets.size + 1
                while (used.any { it.equals("Sheet$n", true) }) n++
                val s = SheetData("Sheet$n", MutableList(30) { mutableListOf<SheetCell>() }, 8)
                sheets.add(s)
                undo.push(UndoStack.Edit("Tambah sheet", {
                    sheets.remove(s); cur = cur.coerceIn(0, sheets.size - 1); updateSheetBar(); renderGrid()
                }, {
                    sheets.add(s); cur = sheets.indexOf(s); updateSheetBar(); renderGrid()
                }))
                switchSheet(sheets.size - 1, 0)
                toast("${s.name} ditambahkan")
            }
        }, w = WRAP, side = 6)
        sheetBarContainer.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) },
            LinearLayout.LayoutParams(MATCH, WRAP))
    }

    /** Nama yang sudah dipakai: sheet lain dan sheet asli yang tidak dimuat editor (sheet grafik, sangat tersembunyi). */
    private fun takenNames(except: SheetData?): List<String> = sheets.filter { it !== except }.map { it.name } + origin?.reserved.orEmpty()

    /** Ganti nama, sembunyikan/tampilkan, dan hapus sheet. */
    private fun showSheetOptions(sheetIdx: Int) {
        val s = sheets.getOrNull(sheetIdx) ?: return
        commitTyping()
        sheet { body, dismiss ->
            sheetHeader(body, R.drawable.ic_sheet, C.TEAL, C.TEAL_BG, "Kelola Sheet", s.name, dismiss)
            val pad = vbox().apply { setPadding(dp(20), dp(2), dp(20), dp(20)) }
            val et = field("Nama sheet").apply { setText(s.name); setSelectAllOnFocus(true); imeOptions = EditorInfo.IME_ACTION_DONE; contentDescription = "Nama sheet" }
            val taken = takenNames(s)
            val warn = tv("", 12f, C.RED_TEXT, true).apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            fun problem() = SheetOps.nameProblem(et.text.toString().trim(), taken)
            et.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) {
                    val p = problem()
                    if (p != null) warn.text = p
                    warn.showIf(p != null)
                }
                override fun beforeTextChanged(x: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(x: CharSequence?, a: Int, b: Int, c: Int) {}
            })
            fun save() {
                if (problem() != null) { et.shake(); return }
                val n = et.text.toString().trim(); val old = s.name
                dismiss()
                if (n == old) return
                val fx = SheetOps.rename(sheets, s, n)
                undo.push(UndoStack.Edit("Ganti nama sheet", { s.name = old; fx.forEach { it.undo() }; updateSheetBar(); renderGrid() }, { s.name = n; fx.forEach { it.redo() }; updateSheetBar(); renderGrid() }))
                updateSheetBar(sheets.indexOf(s) == cur); renderGrid()
                if (fx.isNotEmpty()) toast("Nama diganti, ${fx.size} rumus ikut disesuaikan")
            }
            et.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { save(); true } else false }
            pad.add(et)
            pad.add(warn, top = 6)
            pad.add(btn("Simpan nama", true, C.TEAL, R.drawable.ic_check) { save() }, top = 10)
            pad.add(actionRow(if (s.hidden) R.drawable.ic_eye else R.drawable.ic_eye_off, if (s.hidden) "Tampilkan sheet" else "Sembunyikan sheet",
                if (s.hidden) "Muncul lagi di Excel, PDF, dan cetakan" else "Tidak tampil di Excel, PDF, dan cetakan; rumus tetap jalan", C.TEAL, C.TEAL_BG) { if (setHidden(s, !s.hidden)) dismiss() }, top = 14)
            if (sheets.size > 1) pad.add(actionRow(R.drawable.ic_trash, "Hapus sheet", "Bisa diurungkan", C.RED, C.RED_BG) { dismiss(); askDeleteSheet(s) }, top = 8)
            body.add(pad)
        }
    }

    private fun setHidden(s: SheetData, on: Boolean): Boolean {
        if (on && sheets.none { it !== s && !it.hidden }) { toast("Minimal satu sheet harus tampil"); return false }
        s.hidden = on
        undo.push(UndoStack.Edit(if (on) "Sembunyikan sheet" else "Tampilkan sheet", { s.hidden = !on; updateSheetBar() }, { s.hidden = on; updateSheetBar() }))
        updateSheetBar(sheets.indexOf(s) == cur)
        toast(if (on) "${s.name} disembunyikan di Excel. Di sini tabnya tetap ada." else "${s.name} ditampilkan lagi")
        return true
    }

    private fun askDeleteSheet(s: SheetData) {
        if (!s.hidden && sheets.none { it !== s && !it.hidden }) { toast("Sheet lainnya tersembunyi. Tampilkan salah satu dulu."); return }
        // yang ikut hilang disebut sebelum dihapus, bukan ketahuan belakangan
        val own = listOf(s.objects.count { !it.gone && it.kind == SheetObject.CHART } to "grafik", s.objects.count { !it.gone && it.kind == SheetObject.IMAGE } to "gambar", s.notes.size to "komentar")
            .filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" }
        val used = sheets.any { t -> t !== s && t.rows.any { row -> row.any { c -> c.valStr.length > 1 && c.valStr[0] == '=' && c.valStr.indexOf('!') > 0 && FormulaRefs.renamed(c.valStr, s.name, null) != c.valStr } } }
        AlertDialog.Builder(this).setTitle("Hapus ${s.name}?")
            .setMessage("Seluruh isi sheet ini akan dihapus" + (if (own.isEmpty()) "" else ", termasuk $own") + ". Bisa diurungkan." + if (used) "\n\nRumus di sheet lain yang memakainya akan menjadi #REF!." else "")
            .setPositiveButton("Hapus") { _, _ ->
                val at = sheets.indexOf(s); if (at < 0) return@setPositiveButton
                sheets.removeAt(at)
                val fx = SheetOps.dropped(sheets, s.name)
                undo.push(UndoStack.Edit("Hapus sheet", {
                    sheets.add(at.coerceAtMost(sheets.size), s); fx.forEach { it.undo() }; cur = sheets.indexOf(s); updateSheetBar(); renderGrid()
                }, {
                    sheets.remove(s); fx.forEach { it.redo() }; cur = cur.coerceIn(0, sheets.size - 1); updateSheetBar(); renderGrid()
                }))
                if (at < cur) cur--
                cur = cur.coerceIn(0, sheets.size - 1)
                activeRow = 0; activeCol = 0; selR = 0; selC = 0
                renderGrid(); updateSheetBar()
                toast("Sheet dihapus")
            }.setNegativeButton("Batal", null).show()
    }

    // ================= DIALOG LAIN =================

    private fun showGoTo() {
        val et = field("Contoh: B12 atau A1:D20", multi = false)
        val box = vbox(12).apply { setPadding(dp(20), dp(8), dp(20), dp(8)); add(et) }
        AlertDialog.Builder(this).setTitle("Pergi ke Sel").setView(box)
            .setPositiveButton("Pergi") { _, _ ->
                val t = et.text.toString().trim().uppercase().replace("$", "")
                val m = Regex("^([A-Z]{1,3})([0-9]{1,7})(?::([A-Z]{1,3})([0-9]{1,7}))?$").matchEntire(t)
                if (m == null) { toast("Alamat sel tidak dikenal"); return@setPositiveButton }
                fun col(s: String): Int { var n = 0; for (ch in s) n = n * 26 + (ch - 'A' + 1); return n - 1 }
                val r1 = m.groupValues[2].toInt() - 1; val c1 = col(m.groupValues[1])
                val r2 = m.groupValues[4].toIntOrNull()?.minus(1) ?: r1
                val c2 = if (m.groupValues[3].isNotEmpty()) col(m.groupValues[3]) else c1
                if (r1 < 0 || r2 < 0) { toast("Alamat sel tidak dikenal"); return@setPositiveButton }
                // pergi ke luar tabel = tabel bertambah (seperti Excel yang tak berujung)
                while (sh.rows.size <= maxOf(r1, r2)) sh.rows.add(mutableListOf())
                if (maxOf(c1, c2) >= sh.cols) sh.cols = maxOf(c1, c2) + 1
                grid.structureChanged()
                selectCell(r1, c1)
                selR = r2; selC = c2
                syncFormulaBar(); grid.invalidate(); updateStatus()
            }.setNegativeButton("Batal", null).show()
    }

    private fun showFormulaAssistantSheet() {
        val sel = selRange()
        val colName = CellRange.colName(activeCol)
        val cellName = CellRange.a1(activeRow, activeCol)
        val range = if (!sel.isSingle) sel.ref() else if (activeRow > 0) "${colName}1:${colName}$activeRow" else "${colName}1"
        val formulas = listOf(
            Triple("Jumlah (SUM)", "=SUM($range)", "Jumlahkan angka di $range"),
            Triple("Rata-rata (AVERAGE)", "=AVERAGE($range)", "Rata-rata angka di $range"),
            Triple("Hitung angka (COUNT)", "=COUNT($range)", "Banyaknya sel berisi angka"),
            Triple("Hitung terisi (COUNTA)", "=COUNTA($range)", "Banyaknya sel yang tidak kosong"),
            Triple("Maksimum (MAX)", "=MAX($range)", "Nilai tertinggi"),
            Triple("Minimum (MIN)", "=MIN($range)", "Nilai terendah"),
            Triple("Jika (IF)", "=IF(${colName}1>100,\"Lulus\",\"Tidak\")", "Pilih hasil menurut syarat"),
            Triple("Jumlah bersyarat (SUMIF)", "=SUMIF(A1:A10,\"Apel\",B1:B10)", "Jumlahkan B bila A = \"Apel\""),
            Triple("Hitung bersyarat (COUNTIF)", "=COUNTIF($range,\">0\")", "Banyaknya sel yang memenuhi syarat"),
            Triple("Cari data (VLOOKUP)", "=VLOOKUP(${colName}1,A1:B10,2,FALSE)", "Cari di kolom pertama, ambil kolom ke-2"),
            Triple("Gabung teks (CONCAT)", "=CONCAT(A1,\" \",B1)", "Gabungkan teks beberapa sel"),
            Triple("Bulatkan (ROUND)", "=ROUND($cellName,2)", "Bulatkan ke 2 desimal"),
            Triple("Tanggal hari ini (TODAY)", "=TODAY()", "Pakai format angka Tanggal"),
            Triple("Abaikan galat (IFERROR)", "=IFERROR(A1/B1,0)", "Tampilkan 0 bila ada galat")
        )
        sheet { body, dismiss ->
            sheetHeader(body, R.drawable.ic_sheet, C.ACCENT, C.BLUE_BG, "Asisten Rumus", "Sel aktif: $cellName • ketuk untuk menyisipkan", dismiss)
            val pad = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
            val list = vbox(8)
            formulas.forEach { (name, f, desc) ->
                list.add(vbox(4).apply {
                    background = shape(C.SURFACE, 12, C.LINE, 1)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    isClickable = true; isFocusable = true
                    setOnClickListener {
                        dismiss()
                        formulaEt.setText(f)
                        formulaEt.setSelection(f.length)
                        commitTyping()
                        toast("Rumus diterapkan pada $cellName")
                    }
                    add(tv(name, 14f, C.ACCENT, true)); add(tv(f, 13f, C.TEXT, true)); add(tv(desc, 11f, C.MUTED))
                })
            }
            pad.add(ScrollView(this@SheetEditorActivity).apply { addView(list) }, h = dp(380))
            body.add(pad)
        }
    }

    private fun showFindReplaceSheet() {
        val fFind = field("Cari kata / teks…")
        val fReplace = field("Ganti dengan…")
        sheet { body, dismiss ->
            sheetHeader(body, R.drawable.ic_search, C.ACCENT, C.BLUE_BG, "Cari & Ganti", "Di seluruh sel sheet ini (bisa diurungkan)", dismiss)
            val pad = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
            pad.add(vbox(10).apply {
                add(tv("Kata yang Dicari", 12f, C.MUTED)); add(fFind)
                add(tv("Ganti Dengan", 12f, C.MUTED), top = 4); add(fReplace)
            })
            val actions = hbox()
            actions.add(btn("Cari", false, C.ACCENT, R.drawable.ic_search) {
                val q = fFind.text.toString().trim()
                if (q.isEmpty()) { toast("Ketik kata yang ingin dicari"); return@btn }
                // sel berikutnya setelah sel aktif yang memuat teks itu
                val cols = sh.cols.coerceAtLeast(1)
                val total = sh.rows.size.toLong() * cols
                val start = activeRow.toLong() * cols + activeCol + 1
                var k = 0L
                while (k < total) {
                    val idx = (start + k) % total
                    val r = (idx / cols).toInt(); val c = (idx % cols).toInt()
                    if (sh.cell(r, c)?.valStr?.contains(q, true) == true || display(sh, r, c).contains(q, true)) {
                        dismiss(); selectCell(r, c); return@btn
                    }
                    k++
                }
                toast("\"$q\" tidak ditemukan")
            }, w = 0, weight = 1f)
            actions.add(btn("Ganti Semua", true, C.PRIMARY) {
                val q = fFind.text.toString().trim()
                val rText = fReplace.text.toString()
                if (q.isEmpty()) { toast("Ketik kata yang ingin dicari"); return@btn }
                val count = sh.rows.sumOf { row -> row.count { it.valStr.contains(q, ignoreCase = true) } }
                if (count == 0) { toast("Teks \"$q\" tidak ditemukan"); return@btn }
                val rg = CellRange(0, 0, (sh.rows.size - 1).coerceAtLeast(0), (sh.cols - 1).coerceAtLeast(0))
                editRegion("Ganti semua", rg) {
                    for (row in sh.rows) for (cell in row) if (cell.valStr.contains(q, ignoreCase = true)) {
                        val text = cell.kept?.kind == FxKeep.TEXT       // kode "1001" tetap teks setelah diganti
                        cell.valStr = cell.valStr.replace(q, rText, ignoreCase = true)
                        if (text && cell.valStr.isNotEmpty()) cell.keep = FxKeep(cell.valStr, cell.valStr, FxKeep.TEXT)
                    }
                }
                syncFormulaBar(); toast("Berhasil mengganti di $count sel"); dismiss()
            }, w = 0, weight = 1f, side = 4)
            pad.add(actions, top = 16)
            body.add(pad)
        }
    }

    private fun showTemplatePicker() {
        val names = arrayOf("Laporan Keuangan & Sales", "Invoice / Tagihan", "Presensi & Daftar Hadir", "Kosongkan Tabel")
        val keys = arrayOf<String?>(null, TEMPLATE_INVOICE, TEMPLATE_PRESENSI, TEMPLATE_BLANK)
        AlertDialog.Builder(this).setTitle("Pilih Templat").setItems(names) { _, idx ->
            commitTyping()
            val t = templateSheet(keys[idx]).second
            t.name = sh.name
            val at = cur
            val old = sheets[at]
            sheets[at] = t
            undo.push(UndoStack.Edit("Templat", { sheets[at] = old; cur = at; updateSheetBar(); renderGrid() }, { sheets[at] = t; cur = at; updateSheetBar(); renderGrid() }))
            activeRow = 0; activeCol = 0; selR = 0; selC = 0
            grid.scrollToOrigin()
            renderGrid()
        }.setNegativeButton("Batal", null).show()
    }

    private fun showExcelSettingsSheet() = sheet { body, dismiss ->
        sheetHeader(body, R.drawable.ic_sheet, C.TEAL, C.TEAL_BG, "Pengaturan Spreadsheet", "Mata uang & garis kisi", dismiss)
        val pad = vbox().apply { setPadding(dp(20), dp(16), dp(20), dp(16)) }
        pad.add(tv("Simbol Mata Uang", 14f, C.TEXT, true))
        val currencies = listOf("Rp (Rupiah)", "$ (Dollar)", "€ (Euro)")
        val currVal = listOf("Rp", "$", "€")
        val currRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        currencies.forEachIndexed { idx, cName ->
            val isSel = currVal[idx] == currentCurrency
            currRow.add(tv(cName, 12f, if (isSel) C.ON_PRIMARY else C.TEXT, true).apply {
                background = shape(if (isSel) C.TEAL else C.SURFACE2, 8)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                gravity = Gravity.CENTER
                setOnClickListener {
                    currentCurrency = currVal[idx]
                    SheetSettings.setCurrencySymbol(this@SheetEditorActivity, currVal[idx])
                    dismiss(); refreshCells()
                }
            }, w = 0, weight = 1f, side = 4)
        }
        pad.add(currRow, top = 8)
        pad.add(tv("Garis Kisi (Gridlines)", 14f, C.TEXT, true), top = 16)
        val gridRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Tampilkan Garis", "Sembunyikan Garis").forEachIndexed { idx, gName ->
            val isSel = (idx == 0) == currentGridlines
            gridRow.add(tv(gName, 12f, if (isSel) C.ON_PRIMARY else C.TEXT, true).apply {
                background = shape(if (isSel) C.TEAL else C.SURFACE2, 8)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                gravity = Gravity.CENTER
                setOnClickListener {
                    currentGridlines = idx == 0
                    SheetSettings.setShowGridlines(this@SheetEditorActivity, currentGridlines)
                    dismiss(); buildTools(); refreshCells()
                }
            }, w = 0, weight = 1f, side = 4)
        }
        pad.add(gridRow, top = 8)
        body.add(pad)
    }

    // ================= EKSPOR =================

    /** Isi lembar untuk Word / PDF / Mode Dokumen: nilai tampilan, gaya, lebar kolom, gabungan (thread UI). */
    private fun printGrid(s: SheetData, name: String): SheetLayout.Grid {
        val rows = s.rows.indices.map { r ->
            val row = s.rows[r]
            (0 until minOf(s.cols, row.size)).map { c ->
                val cell = row[c]
                val v = if (cell.valStr.isNotEmpty()) valueOf(s, r, c) else null
                val st = s.look(r, c)       // termasuk warna Tabel Excel
                SheetLayout.Cell(display(s, r, c), st.bold, v is Double, st.fill, st.italic, st.underline, st.strike, st.color, st.align)
            }
        }
        // skala lebar = skala huruf (sel 12 sp di layar → 9 pt di halaman): isi yang muat di layar juga muat dicetak
        val widths = FloatArray(s.cols) { c -> s.colW.size(c) * 0.75f }
        val hidden = s.rowH.sizes.filter { it.value <= 0f }.keys
        return SheetLayout.Grid(name, rows, widths, hidden, ArrayList(s.merges)).also { it.figures = figures(s) }
    }

    /** Gambar & grafik lembar untuk halaman cetak, urut baca; yang disembunyikan lewat Tampilan tidak ikut. */
    private fun figures(s: SheetData): List<SheetLayout.Figure> {
        val a = art ?: return emptyList(); if (!showArt) return emptyList()
        return s.objects.filter { !it.gone }.map { it to it.box(s) }.filter { (_, b) -> b[2] - b[0] >= 4 || b[3] - b[1] >= 4 }.sortedWith(compareBy({ (it.second[1] / 60).toInt() }, { it.second[0] })).mapNotNull { (o, b) ->
            val w = maxOf(1.0, b[2] - b[0]); val h = maxOf(1.0, b[3] - b[1])
            a.scene(o, w, h)?.let { SheetLayout.Figure((w * 0.75).toFloat(), (h * 0.75).toFloat(), a.data(o)?.title ?: o.alt.ifEmpty { o.name }, it) }
        }
    }

    /** Jalankan [go] setelah gambar & grafiknya selesai dimuat (ekspor sesaat setelah berkas dibuka tidak kehilangan isinya). */
    private fun whenArtReady(go: () -> Unit) {
        val a = art; if (a == null || a.loaded) { go(); return }
        val d = busy("Memuat gambar & grafik…"); var left = 200
        val wait = object : Runnable { override fun run() { if (isFinishing) return; if (a.loaded || left-- <= 0) { d.dismiss(); go() } else grid.postDelayed(this, 50L) } }
        grid.postDelayed(wait, 50L)
    }

    /** Paket berkas asal untuk membaca gambarnya di latar; null = tidak ada gambar yang perlu dibaca. */
    private fun <T> withSource(grids: List<SheetLayout.Grid>, body: (XlsxPackage?) -> T): T {
        val src = SheetDrafts.source(this, draftId)
        return if (grids.none { it.figures.isNotEmpty() } || !src.isFile) body(null) else XlsxPackage(src).use { body(it) }
    }
    private fun printPdf(title: String, grids: List<SheetLayout.Grid>, out: File, lines: Boolean) =
        withSource(grids) { pk -> SheetPrint.pdf(title, grids, out, lines, pk?.let { SheetArtImage.printer(this, it, grids) }) }

    private fun showExportChooser() {
        commitTyping()
        sheet { body, dismiss ->
            sheetHeader(body, R.drawable.ic_download, C.ACCENT, C.BLUE_BG, "Ekspor Spreadsheet", "Pilih format berkas", dismiss)
            val pad = vbox(8).apply { setPadding(dp(16), dp(4), dp(16), dp(20)) }
            fun opt(icon: Int, title: String, desc: String, go: () -> Unit) {
                pad.add(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = shape(C.SURFACE, 14, C.LINE, 1)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    isClickable = true
                    springPress(0.98f)
                    setOnClickListener { dismiss(); go() }
                    add(iconBadge(icon, C.ACCENT, C.BLUE_BG, 12, 20), w = dp(40), h = dp(40))
                    add(vbox().apply { add(tv(title, 15f, C.TEXT, true)); add(tv(desc, 12f, C.MUTED), top = 2) }, w = 0, weight = 1f, side = 12)
                })
            }
            val kept = keptItems(); val withArt = showArt && shownSheets().any { s -> s.objects.any { !it.gone } }
            opt(R.drawable.ic_sheet, "Excel (.${excelExt()})", if (kept.isEmpty()) "Semua sheet, rumus, warna, lebar kolom, sel gabungan + salinan PDF"
                else "Isi aslinya tetap ada: ${XlsxInventory.summary(kept)}. Termasuk salinan PDF.") { exportAs("xlsx") }
            opt(R.drawable.ic_doc, "Word (.docx)", if (withArt) "Tabel Word rapi, gambar & grafik di bawahnya" else "Tabel Word rapi seperti di Mode Dokumen") { exportAs("docx") }
            opt(R.drawable.ic_pdf, "PDF", if (withArt) "Halaman A4 siap cetak, termasuk gambar & grafik" else "Halaman A4 siap cetak") { exportAs("pdf") }
            body.add(pad)
        }
    }

    /** Sheet tersembunyi tidak ikut dicetak / dijadikan PDF & Word — sama seperti Excel. */
    private fun shownSheets(): List<SheetData> = sheets.filter { !it.hidden }.ifEmpty { sheets }
    private fun excelExt() = if (origin?.macro == true) "xlsm" else "xlsx"
    /** Isi berkas asal yang masih ada dan akan ikut tersimpan. */
    private fun keptItems(): List<Pair<XlsxInventory.Kind, Int>> = origin?.kept(sheets)?.items().orEmpty()

    private fun exportAs(ext: String) {
        val title = sheetTitleEt.text.toString().trim().ifBlank { "Spreadsheet_Excel" }
        val defaultName = sourceName ?: Files.baseName(title)
        val excel = ext == "xlsx"
        val (head, sub) = when (ext) {
            "docx" -> "Ekspor ke Word" to "Dokumen Word dengan tabel lembar kerja"
            "pdf" -> "Ekspor ke PDF" to "Halaman A4 siap cetak"
            else -> "Ekspor ke Excel" to "Berkas baru; berkas aslinya tidak diubah"
        }
        val kept = if (excel) SheetKept.view(this, keptItems(), false) else null
        saveSheet(head, sub, defaultName, null, 0, "Ekspor Sekarang", ext = if (excel) excelExt() else ext,
            iconRes = when (ext) { "docx" -> R.drawable.ic_doc; "pdf" -> R.drawable.ic_pdf; else -> R.drawable.ic_sheet }, extra = kept) { cleanName, _ -> whenArtReady {
            val lines = currentGridlines
            val snap = fingerprint()   // revisi yang diekspor
            // nilai sel dihitung di thread UI (mesin rumus tidak dipakai bersamaan dari thread lain)
            val grids = shownSheets().map { printGrid(it, if (sheets.size == 1) title else it.name) }
            when (ext) {
                "docx" -> {
                    val out = Files.namedOut(this, cleanName, "docx")
                    work("Mengekspor ke Word…", { withSource(grids) { pk -> SheetDocx.write(out, title, grids, lines) { f -> pk?.let { SheetArtImage.file(this, it, f) } } } }) { r ->
                        r.onSuccess { markClean(snap); showResult("Dokumen Word Berhasil Dibuat", out, DOCX) }.onFailure { fail(it) }
                    }
                }
                "pdf" -> {
                    val out = Files.namedOut(this, cleanName, "pdf")
                    work("Mengekspor ke PDF…", { printPdf(title, grids, out, lines) }) { r ->
                        r.onSuccess { markClean(snap); showResult("PDF Berhasil Dibuat", out, PDF) }.onFailure { fail(it) }
                    }
                }
                else -> exportExcel(cleanName, title, grids, snap, false)
            }
        } }
    }

    private class Exported(val report: XlsxPatch.Report, val pdf: Boolean)

    /**
     * Simpan ke Excel dengan MENAMBAL salinan berkas aslinya ([XlsxPatch]), jadi isi yang tidak tampil di editor tetap
     * ada; buku kerja baru lewat jalur yang sama dari kerangka kosong. Hasilnya diperiksa sebelum dianggap jadi.
     * [plain] = pengguna memilih menyimpan tanpa isi asli yang tidak bisa dijaga.
     */
    private fun exportExcel(name: String, title: String, grids: List<SheetLayout.Grid>, snap: Int, plain: Boolean) {
        val src = SheetDrafts.source(this, draftId)
        val keep = !plain && src.isFile && sheets.any { it.origin != null }
        val ext = if (keep) excelExt() else "xlsx"
        val xlsx = Files.namedOut(this, name, ext); val pdf = Files.namedOut(this, name, "pdf")
        val book = if (keep) sheets.toList() else sheets.map { s -> SheetOps.detached(s) { r, c -> valueOf(s, r, c) } }
        val money = currentCurrency; val lines = currentGridlines; val edited = openPrint != snap
        val names = origin?.names.orEmpty(); val defs = origin?.defs.orEmpty(); val d1904 = origin?.date1904 == true
        workSteps("Menyimpan Excel…", { say ->
            // mesin rumus sendiri: yang di layar tetap milik thread UI
            val en = BookEngine({ book }, { money }, { names }, { d1904 }, { defs })
            val check = { say("Memeriksa hasilnya…") }
            val rep = if (keep) XlsxPatch.save(src, xlsx, book, en, money, edited, check) else XlsxPatch.create(xlsx, book, en, money, check)
            say("Membuat salinan PDF…")
            Exported(rep, runCatching { printPdf(title, grids, pdf, lines) }.onFailure { pdf.delete() }.isSuccess)
        }) { res ->
            res.onSuccess { x ->
                markClean(snap)
                val info = ArrayList<String>()
                info.add(if (x.pdf) "PDF juga dibuat: ${pdf.name}" else "Salinan PDF tidak berhasil dibuat; berkas Excel-nya aman.")
                info.addAll(x.report.notes)
                showResult("Spreadsheet Berhasil Diekspor", xlsx, if (ext == "xlsm") XLSM else XLSX, info.joinToString("\n"), if (keep) SheetKept.view(this, x.report.inventory.items(), true) else null)
            }.onFailure { e ->
                // ruang penuh, izin, atau memori: coba lagi nanti. Selain itu masalahnya ada pada isi berkas asalnya.
                if (keep && Failure.kind(e) in setOf(Failure.Kind.INTERNAL, Failure.Kind.CORRUPT, Failure.Kind.TOO_LARGE)) askPlain(e, name, title, grids, snap)
                else fail(e)
            }
        }
    }

    /** Isi aslinya tidak bisa dipertahankan utuh: jangan diam-diam membuangnya — pengguna yang memutuskan. */
    private fun askPlain(e: Throwable, name: String, title: String, grids: List<SheetLayout.Grid>, snap: Int) {
        if (BuildConfig.DEBUG) android.util.Log.w("DepUp", "simpan excel: ${e.message}")
        val why = if (e is XlsxKeepException) e.message.orEmpty() else "Pemeriksaan menemukan hasil simpan yang tidak sama dengan isi editor."
        AlertDialog.Builder(this).setTitle("Isi aslinya tidak bisa dijaga utuh")
            .setMessage("$why\n\nBerkas asli tidak diubah dan berkas baru belum dibuat. Kamu bisa menyimpan nilai, rumus, dan formatnya saja, tanpa ${XlsxInventory.summary(keptItems()).ifEmpty { "isi lain dari berkas aslinya" }}.")
            .setPositiveButton("Simpan tanpa itu") { _, _ -> exportExcel(name, title, grids, snap, true) }
            .setNegativeButton("Batal", null).show()
    }

    private fun showResult(title: String, file: File, mime: String, extra: String = "", block: View? = null) {
        val uri = Files.uriFor(this, file)
        Recent.add(this, uri, file.name, mime)
        Meta.setLastJob(this, title, file)
        resultSheet(
            title, "${file.name} • ${Files.fmtSize(file.length())}", extra, "Buka Dokumen",
            { Files.open(this, uri, mime) },
            listOf(
                SheetAction(R.drawable.ic_download, "Simpan salinan ke DepUp Office") {
                    work("Menyimpan…", { Files.saveToDownloads(this, uri, file.name, mime) }) { r ->
                        r.onSuccess { toast("Tersimpan di Documents/DepUp Office") }.onFailure { fail(it) }
                    }
                },
                SheetAction(R.drawable.ic_chat, "Kirim via WhatsApp", C.TEAL, C.TEAL_BG) { Files.share(this, uri, mime, true) },
                SheetAction(R.drawable.ic_upload, "Bagikan ke Aplikasi Lain", C.INDIGO, C.INDIGO_BG) { Files.share(this, uri, mime, false) }
            ), block
        )
    }

    private fun getReadableGridText(): String {
        val sb = StringBuilder()
        sh.rows.forEachIndexed { r, row ->
            val parts = ArrayList<String>()
            row.forEachIndexed { c, cell -> if (cell.valStr.isNotBlank()) parts.add("Kolom ${CellRange.colName(c)}: ${display(sh, r, c)}") }
            if (parts.isNotEmpty()) sb.append("Baris ").append(r + 1).append(": ").append(parts.joinToString(", ")).append("\n")
        }
        return sb.toString().trim()
    }
}
