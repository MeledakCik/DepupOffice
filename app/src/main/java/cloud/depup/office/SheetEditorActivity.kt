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
        /** Mulai sebanyak ini barisnya, menyaring & mengurutkan dihitung di latar. */
        private const val MANY = 4_000
        const val EXTRA_TEMPLATE = "template"
        const val TEMPLATE_INVOICE = "invoice"
        const val TEMPLATE_PRESENSI = "presensi"
        const val TEMPLATE_BLANK = "blank"
        /** Buka dari draf pemulihan [SheetDrafts] (id draf). */
        const val EXTRA_DRAFT = "draft"
        private const val STATE_DRAFT = "depup.sheetDraftId"
        /** Nomor grafik asli yang kehilangan berkas asalnya, jauh di atas nomor grafik yang dibuat di sini. */
        private const val LOOSE = 1_000_000
        private const val FORMULA_HINT = "Ketik teks, angka, atau rumus (=SUM…)"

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
    /** Jenis isi sel yang tampak: 0 kosong, 1 teks, 2 angka, 3 benar/salah atau galat. */
    private val kinds = HashMap<Long, Int>()

    /** Gambar, grafik, dan bentuk; null = buku kerja yang belum punya objek ([artNow]). */
    private var art: SheetArt? = null
    /** Nomor objek berikutnya yang dibuat di sini. */
    private var nextObject = 1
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
    private lateinit var formulaEt: GlassEdit
    private lateinit var activeCellPill: TextView
    private lateinit var gridBox: LinearLayout
    /** Kisi beserta kontrol zoom-nya; bergantian dengan halaman dokumen. */
    private lateinit var sheetPane: View
    private lateinit var grid: SheetGridView
    private lateinit var docView: SheetDocView
    private lateinit var docLoading: TextView
    private lateinit var contentFrame: FrameLayout
    private lateinit var topBarV: View
    private lateinit var formulaBarV: View
    private lateinit var ribbonV: FrameLayout
    private lateinit var ribbonIn: LinearLayout
    private lateinit var panel: FormulaPanel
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
            // sel, baris, dan kolom kosong di ujung (sisa ketikan yang diurungkan) bukan perubahan
            val last = s.rows.indexOfLast { row -> row.any { !it.isBlank } }
            for (r in 0..last) {
                val row = s.rows[r]; val n = row.indexOfLast { !it.isBlank } + 1
                h = h * 31 + n
                for (k in 0 until n) { val c = row[k]; h = h * 31 + c.valStr.hashCode(); h = h * 31 + c.style.hashCode() }
            }
            h = h * 31 + s.colW.sizes.hashCode()
            h = h * 31 + s.rowH.sizes.hashCode()
            h = h * 31 + s.merges.hashCode()
            h = h * 31 + s.hidden.hashCode()
            h = h * 31 + s.rowMap.hashCode()
            h = h * 31 + s.colMap.hashCode()
            h = h * 31 + s.objects.filterNot { it.made && it.gone }.hashCode()      // grafik baru yang diurungkan = tidak pernah ada
            h = h * 31 + s.freeze.hashCode()
            h = h * 31 + s.filters.hashCode()
            h = h * 31 + s.rowH.veil.hashCode()
            h = h * 31 + s.rules.hashCode()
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
            val moved = s.objects.filter { o -> !(o.made && o.gone) && o !in s.objectsFrom }
            arr.put(org.json.JSONObject().put("name", s.name).put("cols", s.cols).put("styles", styles).put("rows", rows)
                .put("colW", cw).put("rowH", rh).put("merges", mg)
                .put("units", SheetData.UNITS_VERSION).put("defW", s.colW.def.toDouble()).put("defH", s.rowH.def.toDouble())
                .put("freeze", org.json.JSONArray().put(s.freeze.rows).put(s.freeze.cols).put(s.freeze.top).put(s.freeze.left))
                .put("filters", org.json.JSONArray().also { a -> for (f in s.filters) a.put(f.encode()) }).put("veil", s.rowH.veilText())
                // aturan yang masih persis seperti di berkas asalnya dibaca lagi dari sana
                .put("rules", if (s.rules === s.rulesFrom && s.rowMap.identity && s.colMap.identity) null else org.json.JSONArray().also { a -> for (r in s.rules) a.put(SheetRules.encode(r)) })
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
        .also { a -> o.own?.let { b -> a.put(o.kind).put(o.name).put(o.alt).put(o.mode).put(b.xml).put(b.from ?: "") } }
    /** Objek dari draf: milik berkas asalnya ([list]), atau grafik yang dibuat di sini. */
    private fun objectFrom(a: org.json.JSONArray, list: List<SheetObject>): SheetObject? = (list.firstOrNull { it.part == a.optString(0) && it.index == a.optInt(1) }
        // grafik asli yang sudah diubah tetapi berkas asalnya hilang menjadi grafik baru
        ?: a.optString(19).ifEmpty { null }?.let { SheetObject(SheetObject.MADE, if (a.optString(0) == SheetObject.MADE) a.optInt(1) else LOOSE + (a.optString(0).hashCode() and 0xFFFF) * 100 + a.optInt(1), a.optInt(15), a.optString(16), a.optString(17), a.optInt(18), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null) })?.copy(
        own = a.optString(19).ifEmpty { null }?.let { ChartBody(it, a.optString(20).ifEmpty { null }) }, c0 = a.optInt(2), dx0 = a.optLong(3), r0 = a.optInt(4), dy0 = a.optLong(5), c1 = a.optInt(6), dx1 = a.optLong(7), r1 = a.optInt(8), dy1 = a.optLong(9),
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
            o.optJSONArray("freeze")?.let { a -> s.freeze = Freeze(a.optInt(0), a.optInt(1), a.optInt(2), a.optInt(3)) }
            o.optJSONArray("filters")?.let { a -> s.filters = (0 until a.length()).mapNotNull { SheetFilter.decode(a.optString(it)) } }
            s.rowH.veilOf(o.optString("veil"))
            val rules = o.optJSONArray("rules")?.let { a -> (0 until a.length()).mapNotNull { SheetRules.decode(a.optString(it)) } }; if (rules != null) s.rules = rules
            // jejak ke berkas asal; tabel, komentar, objek, dan format kosong dibaca lagi dari salinannya
            val from = o.optJSONArray("from"); val twin = from?.let { f -> book?.sheets?.firstOrNull { it.origin!!.index == f.optInt(0) } }
            if (from != null && twin != null) {
                s.origin = SheetOrigin(from.optInt(0), from.optString(1), from.optInt(2), from.optInt(3))
                s.rowMap = LineMap.decode(o.optString("rowMap")); s.colMap = LineMap.decode(o.optString("colMap"))
                s.tables = twin.tables; s.notes = twin.notes; s.arrays = twin.arrays; s.objectsFrom = twin.objectsFrom; s.blanks = twin.blanks; s.hadFilter = twin.hadFilter
                s.rulesFrom = twin.rulesFrom; if (rules == null) s.rules = SheetRules.mapped(twin.rulesFrom, s.rowMap, s.colMap, s.name)
                // draf dari versi sebelum ada saringan & bekuan: pakai milik berkasnya bila letaknya belum bergeser
                if (!o.has("filters") && s.rowMap.identity && s.colMap.identity) { s.freeze = twin.freeze; s.filters = twin.filters }
            }
            val moved = o.optJSONArray("objects"); val now = (0 until (moved?.length() ?: 0)).mapNotNull { k -> objectFrom(moved!!.getJSONArray(k), if (from != null) twin?.objects.orEmpty() else emptyList()) }
            s.objects = (if (from != null) twin?.objects.orEmpty() else emptyList()).map { t -> now.firstOrNull { it.part == t.part && it.index == t.index } ?: t } + now.filter { it.made }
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
        onBackPressedDispatcher.addCallback(this, typeBack)
        onBackPressedDispatcher.addCallback(this, chooseBack)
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
        ribbonIn = ribbon()
        panel = FormulaPanel(this, panelHost).apply { visibility = View.GONE }
        ribbonV = FrameLayout(this).apply { setBackgroundColor(C.SURFACE2); addView(ribbonIn, FrameLayout.LayoutParams(MATCH, WRAP)); addView(panel, FrameLayout.LayoutParams(MATCH, MATCH)) }
        root.add(ribbonV)
        // daftar fungsi dibaca di latar: siap sebelum rumus pertama diketik
        if (!FxCatalog.ready) Thread({ try { FxCatalog.load(assets.open(FxCatalog.FILE).bufferedReader().use { it.readText() }) } catch (_: Throwable) {} }, "fx-catalog").start()

        contentFrame = FrameLayout(this)
        val pad = vbox().apply { setPadding(dp(10), dp(8), dp(10), dp(8)) }
        gridBox = vbox()
        grid = SheetGridView(this, gridSource)
        @Suppress("ClickableViewAccessibility")
        grid.setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { dismissEditMenu(); noteCard?.hide() }; false }
        val cardGrid = SheetCard(this, raised(C.SURFACE, 12, 2f), grid, dp(12).toFloat(), dp(2))
        grid.onCard = { cardGrid.cut = it }
        // teks sistem diperbesar (aksesibilitas) → lembar mulai lebih besar juga
        grid.setZoom(resources.configuration.fontScale.coerceIn(1f, 2f))
        gridBox.add(cardGrid, w = MATCH, h = WRAP)
        pad.add(gridBox, w = MATCH, h = WRAP)
        // zoom melayang di sudut layar, bukan di sudut kartunya: tabel pendek atau yang sedang disaring tidak tertutup
        val pane = FrameLayout(this).apply { addView(pad, FrameLayout.LayoutParams(MATCH, MATCH)); addView(zoomBar(), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply { bottomMargin = dp(70); marginEnd = dp(22) }) }
        sheetPane = pane
        contentFrame.addView(pane, FrameLayout.LayoutParams(MATCH, MATCH))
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
            setPadding(dp(16), dp(7), dp(16), dp(7))
            maxLines = 2
            gravity = Gravity.CENTER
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
        panel.compact = land && imeShown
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
        val fxBtn = tv("fx", 14f, C.INFO_TEXT, true).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = shape(C.BLUE_BG, 100)
            isClickable = true
            isFocusable = true
            contentDescription = "Semua fungsi rumus"
            setOnClickListener { showFunctions() }
        }
        cap.add(fxBtn, w = WRAP, side = 4)
        formulaEt = GlassEdit(this).apply {
            hint = FORMULA_HINT
            setHintTextColor(C.MUTED)
            minHeight = dp(48)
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
                    if (confirmTyping()) stepDown()
                    true
                } else false
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) { if (!updatingFormula) { beginTyping().text = s?.toString().orEmpty(); typed() } }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { if (!pickingNow) { pickLen = -1; pickAt = null } }
            })
            onSel = { if (!updatingFormula && !pickingNow) { if (pickLen >= 0 && selectionStart != pickStart + pickLen) endPick(); showHint() } }
            setOnKeyListener { _, code, e ->
                val down = e.action == android.view.KeyEvent.ACTION_DOWN
                when {
                    code == android.view.KeyEvent.KEYCODE_ESCAPE && typing != null -> { if (down) cancelTyping(); true }
                    code == android.view.KeyEvent.KEYCODE_F4 && typing != null -> { if (down) panelHost.key("$"); true }
                    else -> false
                }
            }
        }
        cap.add(formulaEt, w = 0, weight = 1f, side = 2)
        // selama mengetik: batal dan simpan
        fun round(icon: Int, desc: String, fg: Int, bg: Int, go: () -> Unit) = icon(icon, fg, 18).apply { scaleType = android.widget.ImageView.ScaleType.CENTER; background = rippleBg(100, bg); contentDescription = desc; tooltipText = desc; isClickable = true; visibility = View.GONE; setOnClickListener { go() }; springPress(0.85f) }
        cancelBtn = round(R.drawable.ic_close, "Batalkan ketikan", C.MUTED, C.SURFACE2) { cancelTyping() }
        okBtn = round(R.drawable.ic_check, "Simpan ketikan", C.ON_TEAL, C.TEAL) { if (confirmTyping()) hideKeyboard() }
        cap.addView(cancelBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(6) })
        cap.addView(okBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(3) })
        return bar
    }

    private lateinit var cancelBtn: View
    private lateinit var okBtn: View

    private fun hideKeyboard() { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(formulaEt.windowToken, 0); formulaEt.clearFocus() }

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
                tool("Format bersyarat", R.drawable.ic_rules, "Warna, bilah, dan ikon menurut isi selnya", key = "rules") { showRules() }
                sep()
                tool("", R.drawable.ic_format_clear, "Hapus format") { selClamped()?.let { g -> applyStyle("Hapus format", { sh.rules = SheetRules.cleared(sh.rules, g) }) { CellStyle.DEFAULT } } }
                tool("Hapus isi", R.drawable.ic_trash, "Hapus isi sel") { clearContents() }
            }
            1 -> {
                tool("Grafik", R.drawable.ic_chart, "Grafik dari data di sekitar sel yang dipilih") { showChart(null) }
                sep()
                tool("Baris di atas", R.drawable.ic_plus) { insertRows(selRange().top, selRange().rows) }
                tool("Baris di bawah", R.drawable.ic_plus) { insertRows(selRange().bottom + 1, selRange().rows) }
                tool("Kolom di kiri", R.drawable.ic_plus) { insertCols(selRange().left, selRange().cols) }
                tool("Kolom di kanan", R.drawable.ic_plus) { insertCols(selRange().right + 1, selRange().cols) }
                sep()
                tool("Hapus baris", R.drawable.ic_minus) { deleteRows() }
                tool("Hapus kolom", R.drawable.ic_minus) { deleteCols() }
                sep()
                tool("Σ AutoSum") { autoSum() }
                tool("Rumus", R.drawable.ic_fx, "Semua fungsi rumus") { showFunctions() }
            }
            2 -> {
                tool("Saring", R.drawable.ic_filter, "Pasang atau lepas tombol saring", key = "filter") { toggleFilter() }
                tool("Hapus saringan", R.drawable.ic_filter_off, "Tampilkan lagi semua baris yang tersaring", key = "unfilter") { clearFilters() }
                tool("Terapkan ulang", R.drawable.ic_refresh, "Saring ulang setelah isinya berubah", key = "refilter") { reapplyFilters() }
                sep()
                tool("Urutkan A→Z", R.drawable.ic_sort_up) { sortSelection(true) }
                tool("Urutkan Z→A", R.drawable.ic_sort_down) { sortSelection(false) }
                sep()
                tool("Isi ke bawah", R.drawable.ic_down) { fill(true) }
                tool("Isi ke kanan", R.drawable.ic_next) { fill(false) }
                sep()
                tool("Cari & Ganti", R.drawable.ic_search) { showFindReplaceSheet() }
                tool("Pergi ke sel") { showGoTo() }
            }
            else -> {
                tool("Bekukan", R.drawable.ic_freeze, "Baris dan kolom yang tetap terlihat saat digulir", key = "freeze") { showFreeze() }
                sep()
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
        mark("rules", sh.rules.any { it.has(activeRow, activeCol) })
        mark("al", st.align == HAlign.LEFT); mark("ac", st.align == HAlign.CENTER); mark("ar", st.align == HAlign.RIGHT)
        mark("wrap", st.wrap)
        mark("merge", sh.mergeAt(activeRow, activeCol) != null)
        mark("filter", sh.filters.any { it.table == null } || SheetFilters.at(sh, activeRow, activeCol) != null)
        mark("freeze", !sh.freeze.none)
        val busy = sh.filters.any { it.active }; for (k in listOf("unfilter", "refilter")) toggles[k]?.let { t -> val a = if (busy) 1f else 0.4f; if (t.alpha != a) t.animate().alpha(a).setDuration(Motion.FAST).start() }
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
        if (on == docMode || !uiReady() || choosing != null) return
        commitTyping()
        dismissEditMenu(false); noteCard?.hide()
        docMode = on
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(formulaEt.windowToken, 0)
        formulaEt.clearFocus()
        paintMode(true)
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
            val ink = RulePaint(this)
            val r = runCatching { SheetPrint.Renderer(title, grids, lines, { c, sc, r -> art?.paint(c, sc, r, docView.pxPerUnit(r.width() / sc.w.toFloat())) }, { c, k, r, z -> ink.print(c, k, r, docView.pxPerUnit(z)) }) }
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
    private fun invalidateValues() { engine.clear(); forgetShown(); art?.stale(); ruleRun?.stale() }
    /** Hitungan format bersyarat lembar yang sedang tampil. */
    private var ruleRun: RuleRun? = null; private var ruleOf: SheetData? = null
    /** Aturan yang sedang dicoba di layar pengaturannya, belum tersimpan; null = pakai yang tersimpan. */
    private var trial: List<SheetRule>? = null
    private fun ruleRun(): RuleRun? { val s = sh; if (trial == null && s.rules.isEmpty() && ruleOf !== s) return null; if (ruleOf !== s) { ruleOf = s; ruleRun = RuleRun(engine, s, rules = { trial ?: s.rules }) }; return ruleRun }
    private val ruledText = HashMap<Long, String>()
    private fun forgetShown() { shown.clear(); kinds.clear(); ruledText.clear() }

    private fun key(r: Int, c: Int): Long = (r.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)

    private fun valueOf(s: SheetData, r: Int, c: Int): Any? = engine.value(s, r, c)

    /** Teks tampilan sel (rumus dihitung, format angka diterapkan). */
    private fun display(s: SheetData, r: Int, c: Int): String = engine.text(s, r, c)

    private val gridSource = object : SheetGridView.Source {
        override fun sheet() = sh
        override fun text(r: Int, c: Int): String {
            typing?.let { if (it.r == r && it.c == c && it.s === sh) return it.text }
            val k = key(r, c)
            shown[k]?.let { return it }
            val t = display(sh, r, c)
            shown[k] = t
            return t
        }
        override fun align(r: Int, c: Int): Int {
            if (isTyping(r, c)) return HAlign.LEFT
            val a = sh.cell(r, c)?.style?.align ?: HAlign.AUTO
            if (a != HAlign.AUTO) return a
            return when (kindOf(r, c)) { 2 -> HAlign.RIGHT; 3 -> HAlign.CENTER; else -> HAlign.LEFT }
        }
        override fun numeric(r: Int, c: Int) = kindOf(r, c) == 2 && !isTyping(r, c)
        override fun selection() = if (away) NOWHERE else selRange()
        override fun activeRow() = if (away) -1 else activeRow
        override fun activeCol() = if (away) -1 else activeCol
        override fun gridlines() = currentGridlines
        override fun select(kind: Int, ar: Int, ac: Int, r: Int, c: Int, phase: Int, menu: Boolean) = onGridSelect(kind, ar, ac, r, c, phase, menu)
        override fun doubleTap(r: Int, c: Int) { if (picking()) onGridSelect(SheetGridView.KIND_CELLS, r, c, r, c, SheetGridView.PHASE_END, false) else { selectCell(r, c, false); startEditing() } }
        override fun resized(col: Boolean, index: Int, from: Float, sizeDp: Float, done: Boolean) = onResized(col, index, from, sizeDp, done)
        override fun filters(): List<SheetGridView.Heads> {
            val s = sh; if (headsOf !== s || headsFor !== s.filters || headsRows != s.rows.size) { headsOf = s; headsFor = s.filters; headsRows = s.rows.size; heads = if (s.filters.isEmpty()) emptyList() else SheetGridView.heads(s) }
            return heads
        }
        override fun filterTap(r: Int, c: Int) = openFilter(r, c)
        override fun filterHint(r: Int, c: Int): String = SheetFilters.buttonAt(sh, r, c)?.let { (f, k) -> "Saring ${display(sh, r, c).ifBlank { "kolom " + CellRange.colName(c) }}" + (f.rules[k]?.let { ", sedang disaring: ${SheetFilters.describe(it)}" } ?: "") } ?: "Saring"
        override fun refs() = if (typing != null) marks else spillMark
        override fun knobs() = typing == null
        override fun rules() = ruleRun()
        override fun textAs(r: Int, c: Int, fmt: String): String = ruledText.getOrPut(key(r, c)) { engine.textAs(sh, r, c, fmt) }
    }
    private var headsOf: SheetData? = null; private var headsFor: List<SheetFilter>? = null; private var headsRows = 0
    private var heads: List<SheetGridView.Heads> = emptyList()
    private val NOWHERE = CellRange(-1, -1, -1, -1)

    private fun isTyping(r: Int, c: Int) = typing?.let { it.r == r && it.c == c && it.s === sh } == true
    private fun kindOf(r: Int, c: Int): Int = kinds.getOrPut(key(r, c)) {
        if (sh.cell(r, c)?.valStr.isNullOrEmpty() && engine.spillAt(sh, r, c) == null) 0 else when (valueOf(sh, r, c)) { null -> 0; is Double -> 2; is Boolean, is FormulaEngine.FErr -> 3; else -> 1 }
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
    // Rujukan yang baru dipilih tetap "hidup": ketukan berikutnya menggantinya dan bulatannya bisa ditarik, sampai ada yang diketik.
    private var pickStart = -1
    private var pickLen = -1
    /** Sel yang dipilih (bukan baris/kolom utuh), untuk bulatannya. */
    private var pickAt: CellRange? = null
    private var pickingNow = false
    private fun endPick() { pickLen = -1; if (pickAt != null) { pickAt = null; inkRefs(typing); grid.invalidate() } }

    /** Kursor berada di tempat yang menunggu sebuah rujukan ("=", "=SUM(", "=A1+"). */
    private fun picking(): Boolean {
        val t = typing?.text ?: return false
        if (!t.startsWith("=") || !formulaEt.hasFocus()) return false
        if (pickLen >= 0) return true
        var at = formulaEt.selectionStart.coerceAtMost(t.length); while (at > 0 && t[at - 1] == ' ') at--
        return at > 0 && t[at - 1] in "=(+-*/^,;:&<>" && !FxScan.of(t, at).inText
    }

    private fun onGridSelect(kind: Int, ar: Int, ac: Int, r: Int, c: Int, phase: Int, menu: Boolean) {
        if (kind != SheetGridView.KIND_ALL && picking()) {
            // mengetik rumus: ketuk / seret sel, baris, atau kolom = sisipkan rujukannya (A1, A1:B5, 2:9, A:C)
            val g = CellRange(ar, ac, r, c).norm()
            val ref = (if (away) FormulaRefs.prefix(sh.name) else "") + when (kind) { SheetGridView.KIND_COLS -> CellRange.colName(g.left) + ":" + CellRange.colName(g.right); SheetGridView.KIND_ROWS -> "${g.top + 1}:${g.bottom + 1}"; else -> (sh.mergeAt(g.top, g.left)?.takeIf { it.top == g.top && it.left == g.left && it.bottom == g.bottom && it.right == g.right }?.let { CellRange(it.top, it.left, it.top, it.left) } ?: g).ref() }
            val t = formulaEt.text
            if (pickLen < 0) { pickStart = formulaEt.selectionStart.coerceIn(0, t.length); pickLen = 0 }
            val end = (pickStart + pickLen).coerceAtMost(t.length)
            pickLen = ref.length; pickAt = if (kind == SheetGridView.KIND_CELLS) g else null
            pickingNow = true
            if (t.substring(pickStart, end) != ref) t.replace(pickStart, end, ref)
            formulaEt.setSelection((pickStart + pickLen).coerceAtMost(formulaEt.text.length))
            pickingNow = false
            showHint()
            return
        }
        choosing?.let { bar ->
            when (kind) {
                SheetGridView.KIND_COLS -> { activeRow = 0; activeCol = ac; selR = sh.rows.size - 1; selC = c }
                SheetGridView.KIND_ROWS -> { activeRow = ar; activeCol = 0; selR = r; selC = sh.cols - 1 }
                SheetGridView.KIND_ALL -> { activeRow = 0; activeCol = 0; selR = sh.rows.size - 1; selC = sh.cols - 1 }
                else -> { activeRow = ar; activeCol = ac; selR = r; selC = c }
            }
            grid.invalidate(); bar.show(sh, selRange()); return
        }
        // sel yang sedang diketik diketuk lagi: tetap mengetik
        if (typing != null && !away && kind == SheetGridView.KIND_CELLS && ar == r && ac == c && ar == activeRow && ac == activeCol) return
        // ketukan di lembar lain saat rumusnya tidak menunggu rujukan: selesai mengetik, kembali ke lembar asalnya
        if (away) { if (phase == SheetGridView.PHASE_END) commitTyping(); return }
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
        if (!::formulaEt.isInitialized || typing != null) return
        val raw = CellEntry.edit(sh.cell(activeRow, activeCol), dateBase())      // tanggal tampil "25/12/2026", bukan 46381
        val spill = engine.spillAt(sh, activeRow, activeCol)
        updatingFormula = true
        formulaEt.setText(raw)
        formulaEt.setSelection(formulaEt.text.length)
        formulaEt.hint = if (raw.isEmpty() && spill != null) "Hasil rumus di ${CellRange.a1(spill.top, spill.left)}" else FORMULA_HINT
        updatingFormula = false
        spillMark = if (spill == null) emptyList() else listOf(SheetGridView.RefMark(spill, 0xFF15703A.toInt()))
        pickLen = -1
        val sel = selRange()
        val oneCell = sel.isSingle || sh.mergeAt(activeRow, activeCol)?.let { it.top == sel.top && it.left == sel.left && it.bottom == sel.bottom && it.right == sel.right } == true
        activeCellPill.morphText(if (oneCell) CellRange.a1(activeRow, activeCol) else "${sel.rows}B × ${sel.cols}K")
    }

    /** Luberan rumus yang memuat sel aktif, disorot lembut. */
    private var spillMark: List<SheetGridView.RefMark> = emptyList()

    private fun startEditing() {
        if (choosing != null) return
        formulaEt.requestFocus()
        formulaEt.setSelection(formulaEt.text.length)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(formulaEt, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Bilah status ala Excel: jumlah, rata-rata, hitung untuk seleksi lebih dari satu sel. */
    private fun updateStatus() {
        if (!::statusTv.isInitialized) return
        choosing?.let { it.show(sh, selRange()); return }
        val s = selClamped()
        val oneMerged = s != null && sh.mergeAt(s.top, s.left)?.let { it.top == s.top && it.left == s.left && it.bottom == s.bottom && it.right == s.right } == true
        if (docMode || s == null || typing != null) { showStatus(null); return }
        if (s.isSingle || oneMerged) { showStatus(cellHint(s.top, s.left) ?: tallyText()); return }
        val cells = s.rows.toLong() * s.cols
        if (cells > 400_000) { showStatus("${s.ref()} · ${nf0.format(cells)} sel"); return }
        var sum = 0.0; var n = 0; var filled = 0
        eachRow(sh, s) { r ->
            for (c in s.left..s.right) {
                if (kindOf(r, c) == 0) continue
                filled++
                val v = valueOf(sh, r, c)
                if (v is Double) { sum += v; n++ }
            }
        }
        showStatus(if (n > 0) "Jumlah ${nfGeneral.format(sum)}  ·  Rata-rata ${nfGeneral.format(sum / n)}  ·  Hitung $filled"
            else "Hitung $filled")
    }

    /** "34 dari 240 baris" selama lembar ini disaring; null = tidak ada yang disaring. */
    private fun tallyText(): String? {
        if (sh.filters.none { it.active }) return null
        val f = SheetFilters.at(sh, activeRow, activeCol)?.takeIf { it.active } ?: sh.filters.first { it.active }
        val (n, all) = SheetFilters.tally(sh, f); return "${nf0.format(n)} dari ${nf0.format(all)} baris"
    }

    /** Operasi pada seleksi hanya mengenai baris yang tampak di saringan, seperti di Excel. */
    private inline fun eachRow(s: SheetData, rg: CellRange, f: (Int) -> Unit) { val v = s.rowH.veil; for (r in rg.top..rg.bottom) if (v == null || !v.get(r)) f(r) }
    private fun veiled(s: SheetData, rg: CellRange): Boolean { val v = s.rowH.veil ?: return false; val k = v.nextSetBit(rg.top); return k in rg.top..rg.bottom }

    /** Penjelasan singkat untuk sel yang hasilnya tidak dihitung di sini; null = sel biasa. */
    private fun cellHint(r: Int, c: Int): String? {
        val cell = sh.cell(r, c)
        if (cell == null || cell.valStr.isEmpty()) return engine.spillAt(sh, r, c)?.let { "Bagian dari hasil rumus di ${CellRange.a1(it.top, it.left)}" }
        if (cell.valStr.length < 2 || cell.valStr[0] != '=' || cell.kept?.kind == FxKeep.TEXT) return null
        val v = valueOf(sh, r, c)
        return when {
            v === FormulaEngine.LATER -> "Dihitung saat dibuka di Excel"
            engine.of(sh).isBorrowed(r, c) || cell.kept != null && cell.kept?.kind != FxKeep.FORMULA -> "Hasil dari Excel · dihitung ulang saat dibuka di Excel"
            v === FormulaEngine.ERROR -> (FxHint.problem(cell.valStr, origin?.names.orEmpty()) ?: "Rumus belum lengkap") + " · disimpan sebagai teks"
            v is FormulaEngine.FErr -> "$v · " + (if (v == FormulaEngine.NAME) FxHint.unknown(cell.valStr, origin?.names.orEmpty()) else null).let { it ?: FxHint.error(v) }
            else -> engine.spillAt(sh, r, c)?.let { "Hasilnya mengisi ${it.ref()}" }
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
        grow(sh); keepSelection()
        grid.structureChanged()
        landed()
        grid.ensureVisible(activeRow, activeCol, animate = false)
    }
    /** Seleksi tetap di dalam lembar, dan tidak tertinggal di baris yang tersaring. */
    private fun keepSelection() {
        activeRow = activeRow.coerceIn(0, (sh.rows.size - 1).coerceAtLeast(0))
        activeCol = activeCol.coerceIn(0, (sh.cols - 1).coerceAtLeast(0))
        selR = selR.coerceIn(0, (sh.rows.size - 1).coerceAtLeast(0))
        selC = selC.coerceIn(0, (sh.cols - 1).coerceAtLeast(0))
        if (sh.rowH.veil?.get(activeRow) != true) return
        val n = sh.rowH.next(activeRow, sh.rows.size); val to = if (n < sh.rows.size) n else (activeRow downTo 0).firstOrNull { sh.rowH.size(it) > 0f } ?: activeRow
        if (selR == activeRow) selR = to; activeRow = to
    }
    private fun landed() { grid.layer?.refresh(); syncFormulaBar(); refreshRibbon(); updateStatus() }

    /** Arah gerak baris/kolom untuk satu perubahan: nomor baru → nomor lama (lihat [SheetGridView.flow]). */
    private class Flow(val rows: Boolean, val source: ((Int) -> Int)? = null, val strips: Boolean = false)

    /** Jalankan [change] pada lembar [s] lalu tampilkan; dengan [flow] baris atau kolomnya mengalir ke tempat barunya. */
    private fun moving(s: SheetData, flow: Flow?, change: () -> Unit) {
        val i = sheets.indexOf(s); if (i >= 0 && i != cur) { cur = i; updateSheetBar(); forgetShown(); grid.structureChanged() }
        if (flow == null || docMode) { change(); ruleRun?.forget(); grid.forgetRules(); renderGrid(); return }
        grid.flow(flow.rows, flow.source, flow.strips) { change(); invalidateValues(); ruleRun?.forget(); grow(s); keepSelection() }
        landed()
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
        nextObject = (sheets.flatMap { it.objects }.filter { it.made }.maxOfOrNull { it.index } ?: 0) + 1
        if (sheets.any { it.objects.isNotEmpty() }) artNow()
    }

    /** Nilai sel untuk grafik: yang asli masih memakai letak di berkasnya, yang buatan sini ([own]) memakai letak sekarang. */
    private fun feedOf(own: Boolean) = SheetFeed(sheets, if (own) emptyList() else origin?.sheets.orEmpty().mapNotNull { it.origin }, origin?.defs.orEmpty(), engine, currentCurrency)

    /** Lapisan objek di atas kisi; dibuat saat pertama kali diperlukan. */
    private fun artNow(): SheetArt {
        art?.let { return it }
        val a = SheetArt(this, SheetDrafts.source(this, draftId), origin?.tint ?: StyleBook.theme(null), { feedOf(it) }) { if (::grid.isInitialized) { grid.invalidate(); if (docMode) docView.invalidate() } }
        art = a; a.load(sheets.flatMap { it.objects })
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
        }).also { it.shown = showArt }
        return a
    }

    private fun chartSources(o: SheetObject): List<Pair<Int, Pair<SheetData, CellRange>>> {
        val spec = art?.item(o)?.chart ?: return emptyList(); val feed = feedOf(o.own != null)
        return spec.refs.flatMap { (kind, f) -> feed.areas(f).orEmpty().map { kind to it } }
    }

    private fun objectWord(o: SheetObject) = when (o.kind) { SheetObject.CHART -> "grafik"; SheetObject.IMAGE -> "gambar"; else -> if (o.text.isNotEmpty()) "kotak teks" else "bentuk" }

    /** Letak/ukuran baru: satu langkah Urungkan; lembar diperpanjang bila objek ditaruh di luar isinya. */
    private fun placeObject(was: SheetObject, now: SheetObject) {
        val s = sh; val key = SheetArt.key(was)
        s.objects = s.objects.map { if (SheetArt.key(it) == key) was else it }
        val moved = kotlin.math.abs(was.box(s).let { it[2] - it[0] } - now.box(s).let { it[2] - it[0] }) < 1 && kotlin.math.abs(was.box(s).let { it[3] - it[1] } - now.box(s).let { it[3] - it[1] }) < 1
        objectStep((if (moved) "Pindahkan " else "Ubah ukuran ") + objectWord(was), s, was, now, { grid.layer?.glide(now) }, { grid.layer?.glide(was) })
    }

    /**
     * Objek [was] di lembar [s] menjadi [now] dengan satu langkah Urungkan; [was] null = objek baru. Yang dicatat hanya
     * objeknya dan ukuran lembarnya: isi selnya tidak ikut berubah.
     */
    private fun objectStep(label: String, s: SheetData, was: SheetObject?, now: SheetObject, undone: () -> Unit = {}, redone: () -> Unit = {}) {
        val key = SheetArt.key(now); commitTyping()
        fun size(list: List<SheetObject>, rows: Int, cols: Int) { s.objects = list; s.cols = cols; while (s.rows.size > rows) s.rows.removeAt(s.rows.size - 1); while (s.rows.size < rows) s.rows.add(mutableListOf()) }
        // objek baru yang diurungkan tetap dicatat sebagai terhapus, jadi hilangnya pun beranimasi dan nomornya tidak dipakai lagi
        val list0 = if (was != null) s.objects else s.objects + now.copy(gone = true); val h0 = s.rows.size; val w0 = s.cols
        val e = now.box(s); size(if (was != null) s.objects.map { if (SheetArt.key(it) == key) now else it } else s.objects + now, maxOf(h0, s.rowH.indexAt(e[3]) + 1), maxOf(w0, s.colW.indexAt(e[2]) + 1))
        val list1 = s.objects; val h1 = s.rows.size; val w1 = s.cols
        undo.push(UndoStack.Edit(label, { size(list0, h0, w0); afterObject(s, key); undone() }, { size(list1, h1, w1); afterObject(s, key); redone() }))
        grid.structureChanged(); grid.layer?.refresh()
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
        if (it?.chart != null) items.add(SelectionGlass.Item("Ubah", act { showChart(o) }, R.drawable.ic_edit))
        if (it?.chart != null || o.kind == SheetObject.IMAGE) items.add(SelectionGlass.Item("Perbesar", act { enlarge(o) }, R.drawable.ic_full))
        if (it?.chart != null && chartSources(o).isNotEmpty()) items.add(SelectionGlass.Item("Lihat data", act { gotoSource(o) }, R.drawable.ic_grid))
        if (it?.chart != null) items.add(SelectionGlass.Item("Duplikat", act { duplicateChart(o) }, R.drawable.ic_copy))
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
                pad.add(btn("Ubah grafik", true, C.TEAL, R.drawable.ic_edit) { dismiss(); showChart(o) }, top = 12)
                if (chartSources(o).isNotEmpty()) pad.add(btn("Lihat data di sheet", false, C.TEAL, R.drawable.ic_grid) { dismiss(); gotoSource(o) }, top = 8)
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
    private fun drawObject(sc: Scene, px: Int): android.graphics.Bitmap {
        val k = (px / sc.w).coerceIn(1.0, 4.0); val src = SheetDrafts.source(this, draftId)
        // grafik tidak memuat gambar dari berkas; buku kerja baru bahkan tidak punya berkas asal
        return if (!src.isFile || sc.ops.none { it is Scene.Picture }) SheetArtImage.render(this, sc, k.toFloat(), { null }) else XlsxPackage(src).use { pk -> SheetArtImage.render(this, sc, k.toFloat(), SheetArtImage.loader(pk, k)) }
    }

    private fun shareObject(o: SheetObject) {
        val b = o.box(sh); val sc = art?.scene(o, b[2] - b[0], b[3] - b[1]) ?: return
        val name = (art?.data(o)?.title ?: o.alt.ifEmpty { o.name }).ifBlank { objectWord(o) }
        work("Menyiapkan gambar…", {
            val out = Files.namedOut(this, Files.baseName(name).take(60).ifBlank { "Gambar" }, "png"); val bmp = drawObject(sc, 1600)
            java.io.FileOutputStream(out).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bmp.recycle(); out
        }) { r -> r.onSuccess { Files.share(this, Files.uriFor(this, it), "image/png", false) }.onFailure { fail(it) } }
    }

    // ---------- membuat & mengubah grafik ----------

    /** Layar grafik: [o] yang sudah ada, atau grafik baru untuk data di sekitar seleksi. */
    private fun showChart(o: SheetObject?) {
        commitTyping(); dismissEditMenu(); noteCard?.hide(); hideKeyboard()
        if (docMode) setDocMode(false)
        if (!showArt) { showArt = true; grid.layer?.shown = true; if (ribbonTab == 3) buildTools() }
        val a = artNow(); val s = sh
        if (o == null) { val r = activeRow; val c = activeCol; chartUi(s, null, null, ChartMaker.guess(s, engine, selRange(), r, c)).open(); return }
        a.body(o) { b -> if (b == null || isFinishing) { if (!isFinishing) toast("Jenis grafik ini belum bisa diubah di sini. Isinya tetap utuh saat disimpan.") } else chartUi(s, o, b, null).open() }
    }

    private fun chartUi(s: SheetData, o: SheetObject?, body: ChartBody?, range: ChartRange?): ChartUi {
        val sel = selRange()
        return ChartUi(this, object : ChartUi.Host {
            override val art = artNow()
            override val engine get() = this@SheetEditorActivity.engine
            override val currency get() = currentCurrency
            override val dateBase = dateBase()
            override val size = o?.box(s)?.let { doubleArrayOf(maxOf(60.0, it[2] - it[0]), maxOf(40.0, it[3] - it[1])) } ?: doubleArrayOf(480.0, 288.0)
            override fun sheetOf(name: String) = sheets.firstOrNull { it.name.equals(name, true) }
            override val home = s
            override fun pick(now: ChartRange?, done: (SheetData, CellRange) -> Unit, back: () -> Unit) = chooseRange(now, done, back)
            override fun commit(b: ChartBody, scene: Scene?, from: android.graphics.RectF?) {
                val was = o?.let { x -> s.objects.firstOrNull { SheetArt.key(it) == SheetArt.key(x) } }; if (o != null && was == null) return
                val now = was?.copy(own = b) ?: run {
                    val g = ChartDoc(XmlEl.parse(b.xml)).lines()?.let { ChartRange.of(it) }?.takeIf { it.sheet.equals(s.name, true) }?.area
                    val (l, t) = ChartMaker.spot(s, g ?: sel, activeRow, activeCol, size[0], size[1]).toList(); val n = nextObject++
                    SheetObject.chart(s, n, "Grafik ${sheets.sumOf { q -> q.objects.count { it.kind == SheetObject.CHART && !it.gone } } + 1}", b, l, t, size[0], size[1])
                }
                objectStep(if (was == null) "Sisipkan grafik" else "Ubah grafik", s, was, now); haptic(grid)
                land(s, now, scene, from)
            }
        }, body, range)
    }

    /** Grafik yang baru disusun terbang dari pratinjaunya ke tempatnya di lembar, lalu terpilih. */
    private fun land(s: SheetData, o: SheetObject, scene: Scene?, from: android.graphics.RectF?) {
        val layer = grid.layer ?: return; val b = o.box(s); grid.reveal(b[0], b[1], b[2], b[3])
        if (scene == null || from == null || !Motion.on() || !grid.isAttachedToWindow) { layer.pick(o, false); return }
        art?.settle(o); val key = SheetArt.key(o); layer.pick(o, false); layer.flying = key; val q = IntArray(2)
        fun landed() { if (layer.flying == key) { layer.flying = null; if (sh === s) layer.pick(null, false); s.objects.firstOrNull { SheetArt.key(it) == key && !it.gone }?.let { if (sh === s) layer.pick(it, false) } } }
        val fly = ChartFlight(this, scene, from, { out -> layer.boundsOf(o, out); grid.getLocationOnScreen(q); out.offset(q[0].toFloat(), q[1].toFloat()); true }) { landed() }
        (window.decorView as? android.view.ViewGroup)?.addView(fly, android.view.ViewGroup.LayoutParams(MATCH, MATCH)) ?: landed()
    }

    private fun duplicateChart(o: SheetObject) {
        val s = sh; val a = art ?: return
        a.body(o) { b ->
            if (b == null || isFinishing) return@body
            val x = o.box(s); val n = nextObject++
            val now = SheetObject.chart(s, n, o.name.ifEmpty { "Grafik" } + " salinan", if (o.own == null) ChartBody(b.xml, o.media) else b, x[0] + 24, x[1] + 24, x[2] - x[0], x[3] - x[1]).copy(alt = o.alt)
            grid.layer?.pick(null, false); objectStep("Duplikat grafik", s, null, now); art?.settle(now); grid.layer?.pick(now, true)
            val e = now.box(s); grid.reveal(e[0], e[1], e[2], e[3]); haptic(grid)
        }
    }

    /** Bilah pemilih rentang yang sedang tampil; selama itu ketukan di kisi hanya memilih sel. */
    private var choosing: RangeBar? = null
    private val chooseBack = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() { choosing?.cancel() } }

    /** Pengguna memilih data grafik langsung di kisi (boleh di lembar lain), lalu kembali ke layar grafiknya. */
    private fun chooseRange(now: ChartRange?, done: (SheetData, CellRange) -> Unit, back: () -> Unit) {
        val home = sheets.indexOf(sh).coerceAtLeast(0); val r0 = activeRow; val c0 = activeCol; val r1 = selR; val c1 = selC
        dismissEditMenu(); grid.layer?.pick(null, false); foldBars(false); fold(topBarV, false); statusTv.visibility = View.GONE
        fun close(go: () -> Unit) {
            choosing = null; chooseBack.isEnabled = false; foldBars(true); fold(topBarV, true); grid.reveal(null, 0f)
            if (cur != home) switchSheet(home, if (home > cur) 1 else -1)
            activeRow = r0; activeCol = c0; selR = r1; selC = c1; syncFormulaBar(); grid.invalidate(); refreshRibbon(); updateStatus(); go()
        }
        val bar = RangeBar(this, { rg -> SheetFilters.region(sh, rg.top.coerceIn(0, sh.rows.size - 1), rg.left)?.takeIf { it != rg } }, { g -> setActive(g.top, g.left); selR = g.bottom; selC = g.right; grid.invalidate(); updateStatus() }, { g -> val s = sh; close { done(s, g) } }, { close(back) })
        choosing = bar; chooseBack.isEnabled = true
        contentFrame.addView(bar.view, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { leftMargin = dp(10); rightMargin = dp(10); bottomMargin = dp(10) }); bar.enter()
        if (now != null) sheets.indexOfFirst { it.name.equals(now.sheet, true) }.takeIf { it >= 0 }?.let { i ->
            if (i != cur) switchSheet(i, if (i > cur) 1 else -1)
            val g = now.area; setActive(g.top.coerceAtMost(sh.rows.size - 1), g.left.coerceAtMost(sh.cols - 1)); selR = g.bottom.coerceAtMost(sh.rows.size - 1); selC = g.right.coerceAtMost(sh.cols - 1)
            grid.invalidate(); grid.ensureVisible(activeRow, activeCol)
        }
        updateStatus()
        // baris terakhir pun harus bisa digulir ke atas bilahnya; diukur setelah bilah alatnya selesai melipat
        fun cover() {
            if (choosing !== bar) return; if (folds.isNotEmpty() || !bar.view.isLaidOut) { grid.postDelayed({ cover() }, 60L); return }
            val q = IntArray(2); grid.getLocationInWindow(q); val low = q[1] + grid.height; contentFrame.getLocationInWindow(q); grid.reveal(selRange(), (low - q[1] - bar.view.top).toFloat())
        }
        cover()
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

    /**
     * Sel yang sedang diketik. Isinya baru masuk ke lembar saat ketikan selesai: mengetik tidak menghitung ulang apa pun, bisa
     * dibatalkan, dan rumus yang belum utuh tidak sempat merusak hasil rumus lain.
     */
    private class Typing(val s: SheetData, val r: Int, val c: Int, val was: String) { var text = was }
    private var typing: Typing? = null
    /** Lembar lain sedang dibuka untuk memilih rujukan rumus. */
    private val away get() = typing?.let { it.s !== sh } == true

    private fun beginTyping(): Typing = typing ?: Typing(sh, activeRow, activeCol, CellEntry.edit(sh.cell(activeRow, activeCol), dateBase())).also { typing = it; warned = null; typeBack.isEnabled = true; typeKeys(true) }

    /** Isi bilah rumus berubah: selnya menampilkan ketikan itu, rujukannya diwarnai, petunjuk & hasil sementara menyusul. */
    private fun typed() {
        val t = typing ?: return; val fx = t.text.startsWith("=")
        inkRefs(t); showPanel(fx)
        if (fx) { if (!pickingNow && !putting) showHint(); formulaEt.removeCallbacks(peek); formulaEt.postDelayed(peek, (90L + peekMs * 5).coerceAtMost(1200L)) }
        grid.invalidate()
    }

    private fun showHint() { if (panelOn) typing?.let { panel.update(it.text, formulaEt.selectionStart.coerceAtLeast(0), pickAt) } }

    private class RefInk(c: Int) : android.text.style.ForegroundColorSpan(c)
    private var marks: List<SheetGridView.RefMark> = emptyList()

    /** Rujukan yang sama berwarna sama di bilah rumus dan di lembarnya. */
    private fun inkRefs(t: Typing?) {
        val e = formulaEt.text; for (x in e.getSpans(0, e.length, RefInk::class.java)) e.removeSpan(x)
        marks = emptyList(); if (t == null || !t.text.startsWith("=")) return
        val scan = FxScan.of(t.text); val ids = HashMap<String, Int>(); val out = ArrayList<SheetGridView.RefMark>()
        class Item(val from: Int, val to: Int, val s: SheetData?, val at: CellRange)
        val all = ArrayList<Item>()
        for (r in scan.refs) all.add(Item(r.from, r.to, if (r.sheet == null) t.s else sheets.firstOrNull { it.name.equals(r.sheet, true) }, r.at))
        for (w in scan.words) engine.area(t.s, w.text, t.r, t.c)?.let { (s, g) -> all.add(Item(w.from, w.to, s, g)) }
        for (x in all.sortedBy { it.from }) {
            val i = ids.getOrPut("${sheets.indexOf(x.s)}!${x.at.top},${x.at.left},${x.at.bottom},${x.at.right}") { ids.size }
            e.setSpan(RefInk(RefColors.text(i)), x.from.coerceAtMost(e.length), x.to.coerceAtMost(e.length), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (x.s === sh) out.add(SheetGridView.RefMark(x.at, RefColors.cell(i), pickAt != null && x.from == pickStart))
        }
        marks = out
    }

    // --- panel rumus menggantikan pita alat selama rumus diketik ---
    private var panelOn = false
    private fun showPanel(on: Boolean) {
        if (panelOn == on) return
        panelOn = on; if (on) panel.reset()
        val a = if (on) ribbonIn else panel; val b = if (on) panel else ribbonIn; val gone = if (on) View.INVISIBLE else View.GONE       // pita alat tetap memegang tingginya
        a.animate().cancel(); b.animate().cancel()
        if (!Motion.on() || !ribbonV.isShown) { a.visibility = gone; a.alpha = 1f; a.translationY = 0f; b.visibility = View.VISIBLE; b.alpha = 1f; b.translationY = 0f; return }
        val d = dp(10).toFloat()
        a.animate().alpha(0f).translationY(if (on) -d else d).setDuration(Motion.FAST).setInterpolator(Motion.STANDARD).withEndAction { a.visibility = gone; a.alpha = 1f; a.translationY = 0f }.start()
        b.visibility = View.VISIBLE; b.alpha = 0f; b.translationY = if (on) d else -d
        b.animate().alpha(1f).translationY(0f).setDuration(Motion.MED).setInterpolator(Motion.ENTER).withEndAction(null).start()
    }
    /** Tombol batal & simpan di ujung bilah rumus muncul berpegas selama mengetik. */
    private fun typeKeys(on: Boolean) = listOf(cancelBtn, okBtn).forEachIndexed { i, v ->
        v.animate().cancel()
        if (on) { v.visibility = View.VISIBLE; v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f; v.boing(0.5f, i * 40L) }
        else if (v.visibility == View.VISIBLE) { if (!Motion.on()) v.visibility = View.GONE else v.animate().scaleX(0.5f).scaleY(0.5f).alpha(0f).setDuration(110L).withEndAction { v.visibility = View.GONE; v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f }.start() }
    }

    /** Lama hitungan sementara terakhir (ms): rumus yang berat dihitung lebih jarang. */
    private var peekMs = 0L
    private val peek = Runnable { peekNow() }
    private fun peekNow() {
        val t = typing ?: return; if (!t.text.startsWith("=") || isFinishing) return
        val f = FxEdit.close(t.text) ?: t.text
        FxHint.unknown(f, origin?.names.orEmpty())?.let { panel.result(null, it, true, FxHint.fix(t.text, origin?.names.orEmpty())); return }
        if (f.length < 2 || FxHint.problem(f, origin?.names.orEmpty()) != null) { panel.result(null, null, false); return }
        val at = android.os.SystemClock.uptimeMillis()
        val self = FxScan.of(f).refs.any { (it.sheet == null || it.sheet.equals(t.s.name, true)) && it.at.contains(t.r, t.c) }
        val p = engine.peek(t.s, t.r, t.c, FxNames.neat(f), typedStyle(t.s, t.r, t.c, f) ?: t.s.cell(t.r, t.c)?.style ?: CellStyle.DEFAULT)
        peekMs = android.os.SystemClock.uptimeMillis() - at
        panel.result((if (p.rows * p.cols > 1) "${p.rows} × ${p.cols} sel: " else "= ") + p.text, p.error?.let { FxHint.error(it) } ?: if (self) "Rentangnya memuat sel ini sendiri" else null, false)
    }

    /** Format angka untuk rumus [f] di sel yang belum berformat (tanggal, mata uang, persen ikut sel yang dirujuk). */
    private fun typedStyle(s: SheetData, r: Int, c: Int, f: String): CellStyle? {
        val st = styleOf(s, r, c); if (st.numFmt != CellNumFmt.GENERAL || st.fmt.isNotEmpty()) return null
        val x = FxFormat.guess(f) { n, rr, cc -> (if (n == null) s else sheets.firstOrNull { it.name.equals(n, true) })?.cell(rr, cc)?.takeIf { it.valStr.isNotEmpty() }?.style } ?: return null
        return st.copy(numFmt = x.numFmt, fmt = x.fmt)
    }
    private fun styleOf(s: SheetData, r: Int, c: Int): CellStyle = s.cell(r, c)?.takeUnless { it.isBlank }?.style ?: s.hint(r, c)

    /** Rumus yang salah dijelaskan dulu saat Enter / centang ditekan; ditekan sekali lagi = disimpan sebagai teks. */
    private var warned: String? = null
    private fun confirmTyping(): Boolean {
        val t = typing ?: return true
        if (t.text.length > 1 && t.text.startsWith("=") && warned != t.text) {
            val bad = FxHint.problem(FxEdit.close(t.text) ?: t.text, origin?.names.orEmpty())
            if (bad != null) { warned = t.text; formulaEt.removeCallbacks(peek); panel.result(null, bad, true, FxHint.fix(t.text, origin?.names.orEmpty())); (formulaEt.parent as View).shake(6); return false }
        }
        commitTyping(); return true
    }

    /** Kembali saat mengetik = selesai mengetik, bukan meninggalkan lembarnya. */
    private val typeBack = object : androidx.activity.OnBackPressedCallback(false) { override fun handleOnBackPressed() { confirmTyping() } }

    private fun endTyping() { typeBack.isEnabled = false; formulaEt.removeCallbacks(peek); inkRefs(null); showPanel(false); typeKeys(false); pickLen = -1; pickAt = null }

    private fun cancelTyping() {
        val t = typing ?: return
        typing = null; endTyping(); comeBack(t); syncFormulaBar(); grid.invalidate(); updateStatus(); hideKeyboard()
    }
    /** Kembali ke lembar tempat rumusnya diketik. */
    private fun comeBack(t: Typing) {
        val i = sheets.indexOf(t.s); if (i < 0 || i == cur) return
        val dir = if (i > cur) 1 else -1; cur = i; forgetShown(); grid.structureChanged(); grid.layer?.refresh(); updateSheetBar(true); grid.ensureVisible(activeRow, activeCol, animate = false); gridBox.cascadeIn(dyDp = 0, dxDp = 22 * dir)
    }

    /** Ketikan pada satu sel = satu langkah Urungkan. */
    private fun commitTyping() {
        val t = typing ?: return
        typing = null; endTyping(); comeBack(t)
        val s = t.s; val r = t.r; val c = t.c
        if (t.text == t.was) { syncFormulaBar(); grid.invalidate(); updateStatus(); return }
        val before = s.cell(r, c)?.copy(); val rows = s.rows.size; val cols = s.cols
        var text = t.text; val fx = text.length > 1 && text[0] == '='
        if (fx) { FxEdit.close(text)?.let { text = FxNames.neat(it) } }
        val cell = s.type(r, c, text); if (c >= s.cols) s.cols = c + 1
        if (fx) typedStyle(s, r, c, text)?.let { cell.style = it } else settle(s, r, c)
        val after = s.cell(r, c)?.copy()
        if ((before?.valStr ?: "") != (after?.valStr ?: "") || (before?.style ?: CellStyle.DEFAULT) != (after?.style ?: CellStyle.DEFAULT)) {     // tanggal yang sama diketik ulang = tidak ada perubahan
            undo.push(UndoStack.Edit("Ketik", { putCell(s, r, c, before); shrink(s, rows, cols); afterEdit(s) }, { putCell(s, r, c, after); if (c >= s.cols) s.cols = c + 1; invalidateValues(); grow(s); afterEdit(s) }))
        }
        invalidateValues()
        if (grow(s) || s.rows.size != rows || s.cols != cols) grid.structureChanged() else grid.invalidate()
        syncFormulaBar(); refreshRibbon(); updateStatus()
    }

    /** Baris & kolom kosong yang ditambahkan ketikan yang diurungkan ikut hilang. */
    private fun shrink(s: SheetData, rows: Int, cols: Int) {
        while (s.rows.size > rows && s.rows.last().all { it.isBlank }) s.rows.removeAt(s.rows.size - 1)
        if (s.cols > cols && s.rows.none { row -> (cols until row.size).any { !row[it].isBlank } }) s.cols = cols
    }

    /** Hasil yang meluber melewati tepi lembar tetap terlihat: lembarnya bertambah. */
    private fun grow(s: SheetData): Boolean {
        var more = false
        for (g in engine.of(s).spills()) { while (s.rows.size <= minOf(g.bottom, 200_000)) { s.rows.add(mutableListOf()); more = true }; if (g.right >= s.cols) { s.cols = g.right + 1; more = true } }
        return more
    }

    /** Enter: turun ke baris tampak berikutnya. */
    private fun stepDown() {
        val r = sh.rowH.next(selRange().bottom + 1, sh.rows.size)
        while (sh.rows.size <= r) sh.rows.add(mutableListOf())
        grid.structureChanged()
        selectCell(r, activeCol, true)
    }

    private var putting = false
    private val panelHost = object : FormulaPanel.Host {
        // petunjuk menunggu kursornya di tempat yang benar
        private fun put(t: FxEdit.Text) { putting = true; formulaEt.setText(t.text); putting = false; formulaEt.setSelection(t.caret.coerceAtMost(formulaEt.text.length)); showHint() }
        private val caret get() = formulaEt.selectionStart.coerceAtLeast(0)
        override fun fix(x: FxHint.Fix) { val t = typing?.text ?: return; val at = formulaEt.selectionStart; if (x.to <= t.length) put(FxEdit.Text(t.replaceRange(x.from, x.to, x.name), if (at >= x.to) at + x.name.length - (x.to - x.from) else at.coerceAtMost(x.from + x.name.length))) }
        override fun insertFunction(name: String) { SheetSettings.addRecentFx(this@SheetEditorActivity, name); put(FxEdit.insert(typing?.text ?: "=", caret, name)) }
        override fun insertWord(word: String) { put(FxEdit.replace(typing?.text ?: "=", caret, word)) }
        override fun key(k: String) {
            val f = typing?.text ?: return
            when (k) {
                "$" -> FxEdit.lock(f, caret)?.let { put(it) } ?: formulaEt.text.insert(caret, k)
                "←" -> formulaEt.setSelection((caret - 1).coerceAtLeast(0)); "→" -> formulaEt.setSelection((caret + 1).coerceAtMost(f.length))
                else -> { val a = caret; val b = formulaEt.selectionEnd.coerceAtLeast(a); formulaEt.text.replace(a, b, k) }
            }
        }
        override fun catalog() = showFunctions()
        override fun words(prefix: String): List<Pair<String, String>> = origin?.titles.orEmpty().filter { it.startsWith(prefix, true) }.take(4).map { it to "rentang bernama" } +
            sheets.flatMap { s -> s.liveTables().map { it.t.name to "tabel di ${s.name}" } }.filter { it.first.startsWith(prefix, true) }.take(4)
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
        val before = snapshot(s, rg); val r0 = s.rules
        block()
        val after = snapshot(s, rg); val r1 = s.rules
        undo.push(UndoStack.Edit(label, { restore(s, before, rg); s.rules = r0; afterEdit(s) }, { restore(s, after, rg); s.rules = r1; afterEdit(s) }))
        renderGrid()
    }

    /** Keadaan struktur lembar (untuk sisip/hapus baris & kolom, ukuran, gabungan). */
    private class StructState(s: SheetData, deep: Boolean) {
        // objek barisnya tetap yang sama: langkah sebelum dan sesudahnya memegang objek itu juga
        private val rows: List<MutableList<SheetCell>> = ArrayList(s.rows)
        private val cells: List<List<SheetCell>>? = if (deep) s.rows.map { ArrayList(it) } else null
        private val cols = s.cols
        private val colW = java.util.TreeMap(s.colW.sizes)
        private val rowH = java.util.TreeMap(s.rowH.sizes)
        private val merges = ArrayList(s.merges)
        private val rowMap = s.rowMap; private val colMap = s.colMap; private val objects = s.objects
        private val freeze = s.freeze; private val filters = s.filters; private val veil = s.rowH.veil
        fun apply(s: SheetData) {
            s.rows.clear(); s.rows.addAll(rows)
            cells?.forEachIndexed { i, c -> rows[i].clear(); rows[i].addAll(c) }
            s.cols = cols
            s.colW.sizes.clear(); s.colW.sizes.putAll(colW); s.colW.touch()
            s.rowH.sizes.clear(); s.rowH.sizes.putAll(rowH); s.rowH.touch()
            s.merges.clear(); s.merges.addAll(merges)
            s.rowMap = rowMap; s.colMap = colMap; s.objects = objects
            s.freeze = freeze; s.filters = filters; s.rowH.veil = veil
        }
    }

    /**
     * Perubahan struktur dengan satu langkah Urungkan. [block] mengembalikan rumus yang ditulis ulang (di semua sheet).
     * [go] / [back] = gerak baris atau kolomnya saat dikerjakan / diurungkan.
     */
    private fun structural(label: String, deep: Boolean, s: SheetData = sh, go: Flow? = null, back: Flow? = null, block: () -> List<SheetOps.FormulaChange>) {
        commitTyping()
        var before = StructState(s, deep); var fx: List<SheetOps.FormulaChange> = emptyList(); val h = s.rows.size; val w = s.cols
        var ruled = rulesNow()
        val run = {
            val rules = s.filters.sumOf { it.rules.size }
            fx = block()
            // kolom atau judul yang disaring ikut terhapus: baris yang disembunyikannya muncul lagi
            if (s.filters.sumOf { it.rules.size } < rules) { engine.clear(); SheetFilters.apply(s, engine) }
        }
        moving(s, go) { run() }
        // diulangi = dikerjakan lagi, bukan memasang keadaan lama: sel yang dibuat lagi oleh langkah sebelumnya objeknya sudah lain
        undo.push(UndoStack.Edit(label, { moving(s, back) { before.apply(s); fx.asReversed().forEach { it.undo() }; ruled() } }, {
            moving(s, go) { while (s.rows.size < h) s.rows.add(mutableListOf()); if (s.cols < w) s.cols = w; before = StructState(s, deep); ruled = rulesNow(); run() }
        }))
    }
    /** Format bersyarat dan objek semua sheet sekarang; panggil hasilnya untuk mengembalikannya (aturan di sheet lain pun bisa merujuk ke sini). */
    private fun rulesNow(): () -> Unit { val l = sheets.map { Triple(it, it.rules, it.objects) }; return { for ((s, r, o) in l) { s.rules = r; s.objects = o } } }

    // ================= FORMAT =================

    /** Terapkan perubahan gaya ke seluruh seleksi. */
    private fun applyStyle(label: String, also: () -> Unit = {}, f: (CellStyle) -> CellStyle) {
        val rg = selClamped() ?: return
        editRegion(label, rg) {
            also()
            eachRow(sh, rg) { r -> for (c in rg.left..rg.right) sh.ensure(r, c).style = f(styleAt(r, c)) }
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
        eachRow(sh, rg) { r ->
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
            eachRow(sh, rg) { r -> val row = sh.rows[r]; for (c in rg.left..minOf(rg.right, row.size - 1)) row[c].valStr = "" }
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
        structural(if (count == 1) "Sisipkan baris" else "Sisipkan $count baris", false, go = added(true, pos, count), back = Flow(true, { if (it < pos) it else it + count })) { SheetOps.insertRows(sheets, sh, pos, count) }
        selectCell(pos, activeCol)
    }

    /** Gerak saat [n] baris/kolom baru membuka di [at]. */
    private fun added(rows: Boolean, at: Int, n: Int) = Flow(rows, { if (it < at) it else if (it < at + n) -1 - at else it - n })

    private fun deleteRows() {
        val rg = selClamped() ?: return
        // baris yang tersaring tidak ikut terhapus: yang tampak dihapus sekelompok demi sekelompok dari bawah
        val runs = ArrayList<IntArray>(); eachRow(sh, rg) { r -> if (runs.isNotEmpty() && runs.last()[1] == r - 1) runs.last()[1] = r else runs.add(intArrayOf(r, r)) }
        val n = runs.sumOf { it[1] - it[0] + 1 }; if (n == 0) return
        if (n >= sh.rows.size) { toast("Minimal harus ada 1 baris"); return }
        val m = runs.asReversed().fold(LineMap.IDENTITY) { k, x -> k.delete(x[0], x[1] - x[0] + 1) }
        structural(if (n == 1) "Hapus baris" else "Hapus $n baris", false, go = Flow(true, { m.toOld(it) }), back = Flow(true, { k -> m.toNew(k).let { if (it >= 0) it else -1 - m.atOrAfter(k) } })) { runs.asReversed().flatMap { SheetOps.deleteRows(sheets, sh, it[0], it[1] - it[0] + 1) } }
        selectCell(rg.top.coerceAtMost(sh.rows.size - 1), activeCol)
    }

    private fun insertCols(at: Int, n: Int) {
        val count = n.coerceIn(1, 1000)
        val pos = at.coerceIn(0, sh.cols)
        structural(if (count == 1) "Sisipkan kolom" else "Sisipkan $count kolom", true, go = added(false, pos, count), back = Flow(false, { if (it < pos) it else it + count })) { SheetOps.insertCols(sheets, sh, pos, count) }
        selectCell(activeRow, pos)
    }

    private fun deleteCols() {
        val rg = selClamped() ?: return
        if (rg.cols >= sh.cols) { toast("Minimal harus ada 1 kolom"); return }
        structural(if (rg.cols == 1) "Hapus kolom" else "Hapus ${rg.cols} kolom", true, go = Flow(false, { if (it < rg.left) it else it + rg.cols }), back = added(false, rg.left, rg.cols)) { SheetOps.deleteCols(sheets, sh, rg.left, rg.cols) }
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
                structural(if (col) "Lebar kolom" else "Tinggi baris", false, go = Flow(!col), back = Flow(!col)) {
                    for (i in (if (col) rg.left..rg.right else rg.top..rg.bottom)) axis.set(i, dpV)
                    emptyList()
                }
            }.setNegativeButton("Batal", null).show()
    }

    private fun autoFitSelection() {
        val rg = selClamped() ?: return
        structural("Pas otomatis", false, go = Flow(false), back = Flow(false)) {
            if (rg.cols <= 200) for (c in rg.left..rg.right) sh.colW.set(c, grid.fitColumn(c))
            if (rg.rows <= 500) eachRow(sh, rg) { r -> sh.rowH.set(r, grid.fitRow(r)) }
            emptyList()
        }
    }

    private fun hide(col: Boolean) {
        val rg = selClamped() ?: return
        if (col && rg.cols >= sh.cols || !col && rg.rows >= sh.rows.size) { toast("Tidak bisa menyembunyikan semuanya"); return }
        structural(if (col) "Sembunyikan kolom" else "Sembunyikan baris", false, go = Flow(!col), back = Flow(!col)) {
            if (col) for (c in rg.left..rg.right) sh.colW.set(c, 0f) else eachRow(sh, rg) { r -> sh.rowH.set(r, 0f) }
            emptyList()
        }
        toast(if (col) "Kolom disembunyikan. Tampilkan lagi lewat Tampilan → Tampilkan semua." else "Baris disembunyikan. Tampilkan lagi lewat Tampilan → Tampilkan semua.")
    }

    /** Tampilkan lagi yang disembunyikan sendiri: di dalam [rg], atau di seluruh lembar. Yang tersaring tetap tersaring. */
    private fun unhide(rg: CellRange? = null) {
        fun has(a: Axis, from: Int, to: Int) = a.sizes.any { it.value <= 0f && it.key in from..to }
        val cols = if (rg == null) has(sh.colW, 0, Int.MAX_VALUE) else has(sh.colW, rg.left, rg.right); val rows = if (rg == null) has(sh.rowH, 0, Int.MAX_VALUE) else has(sh.rowH, rg.top, rg.bottom)
        if (!cols && !rows) { toast(if (sh.rowH.veil != null) "Baris lain disembunyikan saringan. Buka tab Data, lalu Hapus saringan." else "Tidak ada kolom/baris tersembunyi"); return }
        structural(if (rg == null) "Tampilkan semua" else "Tampilkan", false, go = Flow(rows), back = Flow(rows)) {
            if (cols) { sh.colW.sizes.entries.removeAll { it.value <= 0f && (rg == null || it.key in rg.left..rg.right) }; sh.colW.touch() }
            if (rows) { sh.rowH.sizes.entries.removeAll { it.value <= 0f && (rg == null || it.key in rg.top..rg.bottom) }; sh.rowH.touch() }
            emptyList()
        }
    }

    // ================= BEKUKAN =================

    private fun showFreeze() { commitTyping(); SheetFreezeUi.show(this, sh.freeze, activeRow, activeCol) { setFreeze(it) } }

    private fun setFreeze(f: Freeze) {
        commitTyping()
        val s = sh; val was = s.freeze; if (f == was) return
        fun put(x: Freeze) { val i = sheets.indexOf(s); if (i >= 0 && i != cur) { cur = i; updateSheetBar(); renderGrid() }; s.freeze = x; grid.freezeChanged(); refreshRibbon() }
        put(f)
        undo.push(UndoStack.Edit(if (f.none) "Lepas bekuan" else "Bekukan", { put(was) }, { put(f) }))
        val less = listOfNotNull(if (grid.heldRows() < f.rows) "${grid.heldRows()} dari ${f.rows} baris" else null, if (grid.heldCols() < f.cols) "${grid.heldCols()} dari ${f.cols} kolom" else null)
        toast(if (f.none) "Bekuan dilepas" else if (less.isNotEmpty()) "Layar ini hanya muat menahan ${less.joinToString(" dan ")}. Di Excel semuanya tetap ditahan."
            else listOfNotNull(if (f.rows > 0) "${f.rows} baris" else null, if (f.cols > 0) "${f.cols} kolom" else null).joinToString(" dan ") + " sekarang tetap terlihat saat digulir")
    }

    // ================= FORMAT BERSYARAT =================

    /** Ganti aturan lembar [s] dengan satu langkah Urungkan; warna, bilah, dan ikonnya mengalir ke hasil barunya. */
    private fun ruleStep(label: String, s: SheetData, now: List<SheetRule>) {
        val old = s.rules; if (now == old) return
        s.rules = now; if (s === sh) { grid.waveRules(); refreshRibbon(); updateStatus() }
        undo.push(UndoStack.Edit(label, { s.rules = old; grid.waveRules(); afterEdit(s) }, { s.rules = now; grid.waveRules(); afterEdit(s) }))
    }

    /** Layar format bersyarat untuk seleksi. Pita alat melipat selama ia terbuka, supaya hasilnya terlihat di kisi. */
    private fun showRules() {
        commitTyping(); dismissEditMenu(); noteCard?.hide(); hideKeyboard()
        val s = sh; val r = activeRow; val c = activeCol; val goals = RuleMaker.targets(s, engine, selRange(), r, c); val folded = !docMode
        if (folded) foldBars(false)
        SheetRuleUi(this, object : SheetRuleUi.Host {
            override val sheet = s
            override val engine get() = this@SheetEditorActivity.engine
            override fun fresh() = freshEngine()
            override val targets = goals
            override val row = r
            override val col = c
            override val currency get() = currentCurrency
            override val names get() = origin?.names.orEmpty().mapTo(HashSet()) { it.lowercase() }
            override fun trial(rules: List<SheetRule>?, wave: Boolean) { if (trial === rules) return; trial = rules; if (wave) grid.waveRules() else grid.invalidate() }
            override fun commit(label: String, rules: List<SheetRule>) { trial = null; ruleStep(label, s, rules) }
            private var retry: Runnable? = null
            override fun covered(top: Int, at: CellRange?) {
                retry?.let { grid.removeCallbacks(it) }; retry = null
                // pita alatnya masih melipat: letak kisinya belum pasti
                if (folds.isNotEmpty()) { retry = Runnable { covered(top, at) }.also { grid.postDelayed(it, 60L) }; return }
                val q = IntArray(2); grid.getLocationOnScreen(q); val px = (q[1] + grid.height - top).toFloat(); if (px < grid.height * 0.8f) grid.reveal(at, px)
            }
            override fun closed() { retry?.let { grid.removeCallbacks(it) }; if (folded) foldBars(true); grid.reveal(null, 0f) }
            override fun run() = ruleRun()
            override fun text(r: Int, c: Int) = display(s, r, c)
            override fun textAs(r: Int, c: Int, fmt: String) = engine.textAs(s, r, c, fmt)
            override fun look(r: Int, c: Int) = s.look(r, c)
            override fun numeric(r: Int, c: Int) = valueOf(s, r, c) is Double
        }).open()
    }

    // ================= SARING =================

    private fun freshEngine() = BookEngine({ sheets }, { currentCurrency }, { origin?.names.orEmpty() }, { origin?.date1904 == true }, { origin?.defs.orEmpty() })

    /** Lembar besar dihitung di latar dengan mesinnya sendiri (layar menahan sentuhan, penandanya baru tampil bila lama); yang kecil langsung. */
    private fun <T> compute(rows: Int, say: String, job: (BookEngine) -> T, done: (T) -> Unit) {
        if (rows < MANY) done(job(engine)) else work(say, { job(freshEngine()) }) { r -> r.onSuccess(done).onFailure { fail(it) } }
    }

    /** Ganti saringan lembar [s] dengan satu langkah Urungkan; baris yang tersaring menutup, yang kembali membuka. */
    private fun refilter(label: String, s: SheetData, now: List<SheetFilter>, then: () -> Unit = {}) {
        commitTyping()
        compute(now.sumOf { f -> if (f.active) SheetFilters.range(s, f)?.rows ?: 0 else 0 }, "Menyaring…", { SheetFilters.veil(s, it, now) }) { v1 ->
            val f0 = s.filters; val v0 = s.rowH.veil
            moving(s, Flow(true)) { s.filters = now; s.rowH.veil = v1 }
            undo.push(UndoStack.Edit(label, { moving(s, Flow(true)) { s.filters = f0; s.rowH.veil = v0 } }, { moving(s, Flow(true)) { s.filters = now; s.rowH.veil = v1 } }))
            then()
        }
    }

    /** Pasang tombol saring di judul data (atau tabel) tempat sel aktif berada; sudah ada = dilepas dan semua barisnya tampil lagi. */
    private fun toggleFilter() {
        commitTyping()
        val s = sh; val t = s.tableAt(activeRow, activeCol)
        val now = if (t != null) s.filters.firstOrNull { it.table == t.t.name } else s.filters.firstOrNull { it.table == null }
        if (now != null) { refilter("Lepas saringan", s, s.filters - now); return }
        val f = if (t != null) { if (t.t.header == 0) { toast("Tabel ini tidak punya baris judul"); return }; SheetFilter(t.at, table = t.t.name) } else newFilter() ?: return
        refilter("Saring", s, s.filters + f) {
            SheetFilters.range(s, f)?.let { g -> grid.ensureVisible(g.top, activeCol.coerceIn(g.left, g.right)) }
            toast("Ketuk tombol di judul kolom untuk memilih yang ditampilkan")
        }
    }

    /** Saringan baru untuk seleksi, atau untuk data yang menyambung di sekitar sel aktif; null = tidak ada datanya (pengguna sudah diberi tahu). */
    private fun newFilter(): SheetFilter? {
        val s = sh; val sel = selClamped() ?: return null
        var g = if (sel.rows > 1 && !(sel.cols == 1 && sel.rows < 3)) sel else SheetFilters.region(s, activeRow, activeCol)
        g = g?.let { q ->
            // baris kosong di tepi seleksi (mis. sekolom penuh) tidak ikut
            val full = { r: Int -> (q.left..q.right).any { s.cell(r, it)?.valStr?.isNotEmpty() == true } }
            var a = q.top; var b = q.bottom; while (b > a && !full(b)) b--; while (a < b && !full(a)) a++
            if (b > a) CellRange(a, q.left, b, q.right) else null
        }
        if (g == null) { toast("Pilih sel di dalam data yang ingin disaring, dengan judul di baris pertamanya"); return null }
        if (s.liveTables().any { it.at.intersects(g) }) { toast("Bagian itu menyentuh Tabel Excel. Pilih sel di dalam tabelnya untuk menyaringnya."); return null }
        return SheetFilter(g)
    }

    private fun openFilter(r: Int, c: Int) {
        if (typing != null) { commitTyping(); return }
        val s = sh; val (f, k) = SheetFilters.buttonAt(s, r, c) ?: return
        dismissEditMenu(); noteCard?.hide(); hideKeyboard()
        SheetFilterUi(this, s, SheetFilters.extended(s, f), k, display(s, r, c).ifBlank { "Kolom ${CellRange.colName(c)}" }, c, ::freshEngine,
            { desc -> SheetFilters.range(s, SheetFilters.extended(s, f))?.let { sortRows(it, true, c, desc, f) } }, { rule -> setRule(s, f, k, rule) }).open()
    }

    private fun setRule(s: SheetData, f: SheetFilter, k: Int, rule: FilterRule?) {
        val h = SheetFilters.extended(s, f).with(k, rule)
        refilter(if (rule == null) "Hapus saringan" else "Saring", s, s.filters.map { if (it === f) h else it }) {
            if (rule != null) SheetFilters.tally(s, h).let { (n, all) -> if (n == 0) toast("Tidak ada baris yang cocok. Ubah lewat tombol saring di judulnya.") else grid.announceForAccessibility("${nf0.format(n)} dari ${nf0.format(all)} baris tampil") }
        }
    }

    /** Semua baris tampil lagi; tombol saringnya tetap ada. */
    private fun clearFilters() {
        if (sh.filters.none { it.active }) { toast("Tidak ada baris yang sedang disaring"); return }
        refilter("Hapus saringan", sh, sh.filters.map { if (it.active) it.copy(rules = emptyMap()) else it })
    }

    /** Isi sudah berubah sejak disaring: hitung ulang mana yang tampil, termasuk baris baru di bawahnya. */
    private fun reapplyFilters() {
        if (sh.filters.none { it.active }) { toast("Tidak ada saringan yang aktif"); return }
        val s = sh; val v = s.rowH.veil
        refilter("Terapkan ulang saringan", s, s.filters.map { SheetFilters.extended(s, it) }) { toast(if (v == s.rowH.veil) "Saringan sudah sesuai dengan isinya" else "Saringan diterapkan ulang: ${tallyText()}") }
    }

    /** Tampilkan hanya baris yang isinya sama dengan sel aktif. */
    private fun filterByCell() {
        val s = sh; val r = activeRow; val c = activeCol
        val f0 = SheetFilters.at(s, r, c); val f = f0 ?: (if (s.filters.any { it.table == null }) { toast("Sel ini di luar data yang disaring"); return } else newFilter() ?: return)
        val g = SheetFilters.range(s, f) ?: return; if (c !in g.left..g.right || r !in g.top + 1..g.bottom) { toast("Pilih sel isi, bukan judulnya"); return }
        val x = SheetFilters.itemOf(s, engine, r, c)
        val h = f.with(c - g.left, SheetFilters.only(x)); val head = display(s, g.top, c).ifBlank { "kolom ${CellRange.colName(c)}" }
        refilter("Saring", s, if (f0 == null) s.filters + h else s.filters.map { if (it === f0) h else it }) { toast("Menampilkan baris dengan $head: ${SheetFilters.full(x)}") }
    }

    // ================= DATA =================

    /** Urutkan baris dalam seleksi, atau data di sekitar sel aktif bila satu sel/kolom dipilih, menurut kolom sel aktif. */
    private fun sortSelection(asc: Boolean) {
        commitTyping()
        val s = sh; val sel = selClamped() ?: return
        val f = SheetFilters.at(s, activeRow, activeCol)
        if (f != null && sel.cols == 1) { SheetFilters.range(s, SheetFilters.extended(s, f))?.let { sortRows(it, true, activeCol, !asc, f) }; return }
        val g = if (sel.cols > 1 && sel.rows > 1) sel else SheetFilters.region(s, activeRow, activeCol)
        if (g == null) { toast("Tidak ada data untuk diurutkan"); return }
        sortRows(g, SheetFilters.headed(s, engine, g), activeCol.coerceIn(g.left, g.right), !asc, null)
    }

    /** Urutkan baris [g] menurut kolom [c]; [head] = baris pertamanya judul. Yang tersaring diam di tempatnya. */
    private fun sortRows(g: CellRange, head: Boolean, c: Int, desc: Boolean, f: SheetFilter?) {
        commitTyping()
        val s = sh; val body = CellRange(if (head) g.top + 1 else g.top, g.left, g.bottom, g.right)
        if (body.rows < 2) { toast("Tidak ada data untuk diurutkan"); return }
        if (s.merges.any { it.intersects(body) }) { toast("Ada sel gabungan di datanya. Pisahkan dulu, lalu urutkan lagi."); return }
        val name = if (head) display(s, g.top, c).ifBlank { "kolom ${CellRange.colName(c)}" } else "kolom ${CellRange.colName(c)}"
        // urutannya, isi sebelumnya, dan isi barunya dihitung dulu; lembarnya sendiri baru disentuh sesudahnya
        class Plan(val order: List<Pair<Int, Int>>, val rg: CellRange, val before: Snap, val after: Snap)
        compute(body.rows, "Mengurutkan ${nf0.format(body.rows)} baris…", { en ->
            val order = SheetFilters.order(s, en, CellRange(body.top - 1, g.left, g.bottom, g.right), c, desc).filter { it.first != it.second }
            if (order.isEmpty()) null else {
                val rg = CellRange(order.minOf { it.first }, g.left, order.maxOf { it.first }, g.right); val before = snapshot(s, rg); val cells = before.cells.copyOf()
                for ((dst, src) in order) { val row = before.cells[src - rg.top]; cells[dst - rg.top] = Array(row.size) { k -> row[k]?.let { x -> SheetCell().also { it.copyOf(x, dst - src, 0, moved = true) } } } }
                Plan(order, rg, before, Snap(rg.top, cells, before.rowCount, before.cols))
            }
        }) { p ->
            val f0 = s.filters; val f1 = if (f == null) f0 else f0.map { if (it === f) SheetFilters.extended(s, f).copy(sort = c - g.left to desc) else it }
            if (p == null) {
                if (f1 != f0) { s.filters = f1; undo.push(UndoStack.Edit("Urutkan", { s.filters = f0; afterEdit(s) }, { s.filters = f1; afterEdit(s) })) }
                grid.invalidate(); toast("Sudah urut menurut $name"); return@compute
            }
            val to = p.order.toMap(); val from = HashMap<Int, Int>(p.order.size * 2); for ((a, b) in p.order) from[b] = a
            val go = Flow(true, { to[it] ?: it }, strips = true); val back = Flow(true, { from[it] ?: it }, strips = true)
            moving(s, go) { restore(s, p.after, p.rg); s.filters = f1 }
            undo.push(UndoStack.Edit(if (desc) "Urutkan Z→A" else "Urutkan A→Z", { moving(s, back) { restore(s, p.before, p.rg); s.filters = f0 } }, { moving(s, go) { restore(s, p.after, p.rg); s.filters = f1 } }))
            toast("${if (desc) "Diurutkan Z ke A" else "Diurutkan A ke Z"} menurut $name")
        }
    }

    /** Isi ke bawah / kanan (Ctrl+D / Ctrl+R): baris/kolom pertama seleksi disalin, rumus ikut bergeser. */
    private fun fill(down: Boolean) {
        val rg = selClamped() ?: return
        if (if (down) rg.rows < 2 else rg.cols < 2) {
            toast(if (down) "Pilih beberapa baris dulu (tekan lama lalu geser ke bawah)" else "Pilih beberapa kolom dulu (tekan lama lalu geser ke kanan)"); return
        }
        editRegion(if (down) "Isi ke bawah" else "Isi ke kanan", rg) {
            var top = -1       // baris tampak pertama = sumbernya
            eachRow(sh, rg) { r ->
                if (top < 0) top = r
                for (c in rg.left..rg.right) {
                    val sr = if (down) top else r; val sc = if (down) c else rg.left
                    if (r != sr || c != sc) sh.ensure(r, c).copyOf(sh.cell(sr, sc), r - sr, c - sc)
                }
            }
            if (!veiled(sh, rg)) sh.rules = SheetRules.filled(sh.rules, rg, down)
        }
    }

    /** Jumlah [ref]; di data yang sedang disaring memakai SUBTOTAL supaya hanya baris yang tampak yang dihitung, seperti di Excel. */
    private fun total(ref: String, rg: CellRange, code: Int = 9): String = if (veiled(sh, rg)) "=SUBTOTAL($code,$ref)" else "=${SUBTOTALS[code]}($ref)"
    private val SUBTOTALS = mapOf(9 to "SUM", 1 to "AVERAGE", 2 to "COUNT", 4 to "MAX", 5 to "MIN")

    private fun autoSum() {
        val sel = selClamped() ?: return
        if (!sel.isSingle && sel.rows >= 2) {
            // rentang terpilih: jumlah tiap kolom di bawahnya
            val target = sel.bottom + 1
            editRegion("AutoSum", CellRange(target, sel.left, target, sel.right)) {
                while (sh.rows.size <= target) sh.rows.add(mutableListOf())
                for (c in sel.left..sel.right) {
                    val name = CellRange.colName(c)
                    val f = total("$name${sel.top + 1}:$name${sel.bottom + 1}", sel)
                    sh.type(target, c, f).let { it.style = (typedStyle(sh, target, c, f) ?: it.style).copy(bold = true) }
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
            val f = total("$name${top + 2}:$name$activeRow", CellRange(top + 1, activeCol, activeRow - 1, activeCol)); val x = sh.type(activeRow, activeCol, f); typedStyle(sh, activeRow, activeCol, f)?.let { x.style = it }
        }
        syncFormulaBar()
    }

    // ================= PAPAN KLIP =================

    /** [rows] = baris asal tiap baris yang disalin (bisa melompati yang tersaring). */
    private class Clip(val cells: List<List<SheetCell?>>, val rows: List<Int>, val left: Int, val text: String, val rules: List<SheetRule>)

    /** Sel bernilai tetap untuk isi luberan di (r, c); null = bukan luberan atau rumusnya sendiri. */
    private fun spilledCell(r: Int, c: Int): SheetCell? {
        if (engine.spillAt(sh, r, c) == null) return null
        val t = when (val v = valueOf(sh, r, c)) { null -> return null; is Double -> SheetNumber.text(SheetNumber.file(v)); is Boolean -> if (v) "TRUE" else "FALSE"; else -> v.toString() }
        return SheetCell(t, engine.spillStyle(sh, r, c))
    }
    private var clip: Clip? = null

    private fun copy(cut: Boolean) {
        val rg = selClamped() ?: return
        commitTyping()
        if (rg.rows.toLong() * rg.cols > 2_000_000) { toast("Seleksi terlalu besar untuk disalin"); return }
        val rows = ArrayList<Int>(); eachRow(sh, rg) { rows.add(it) }      // yang tersaring tidak ikut tersalin
        if (rows.isEmpty()) { toast("Baris yang dipilih sedang tidak ditampilkan saringan"); return }
        // isi hasil rumus yang meluber disalin sebagai nilainya
        val cells = rows.map { r -> (rg.left..rg.right).map { c -> sh.cell(r, c)?.takeUnless { it.valStr.isEmpty() }?.copy() ?: spilledCell(r, c) ?: sh.cell(r, c)?.copy() } }
        val text = rows.joinToString("\n") { r -> (rg.left..rg.right).joinToString("\t") { c -> display(sh, r, c) } }
        clip = Clip(cells, rows, rg.left, text, sh.rules.filter { r -> r.areas.any { it.intersects(rg) } })
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Sel spreadsheet", text))
        } catch (_: Exception) {}
        if (cut) {
            editRegion("Potong", rg) {
                eachRow(sh, rg) { r -> for (c in rg.left..rg.right) sh.cell(r, c)?.take(null) }
                if (!veiled(sh, rg)) sh.rules = SheetRules.cleared(sh.rules, rg)
            }
            toast("${rows.size * rg.cols} sel dipotong — pilih sel tujuan lalu Tempel")
        } else toast("${rows.size * rg.cols} sel disalin" + if (rows.size < rg.rows) ", hanya baris yang tampak" else "")
    }

    /** Baris tujuan [n] baris tempelan mulai [r]: yang tersaring dilewati supaya isinya tidak tertimpa diam-diam. */
    private fun slots(r: Int, n: Int): IntArray { val v = sh.rowH.veil; val out = IntArray(n); var k = r; for (i in 0 until n) { while (v != null && v.get(k)) k++; out[i] = k++ }; return out }

    private fun paste() {
        if (typing != null) commitTyping()
        val sys = try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null }
        val c = clip
        val r0 = activeRow; val c0 = activeCol
        if (c != null && (sys == null || sys == c.text)) {
            // dari editor ini: isi + format, rumus ikut bergeser
            val h = c.cells.size; val w = c.cells.maxOf { it.size }
            val at = slots(r0, h); val rg = CellRange(r0, c0, at.last(), c0 + w - 1)
            editRegion("Tempel", rg) {
                while (sh.rows.size <= rg.bottom) sh.rows.add(mutableListOf())
                if (rg.right >= sh.cols) sh.cols = rg.right + 1
                c.cells.forEachIndexed { i, row -> row.forEachIndexed { j, cell -> sh.ensure(at[i], c0 + j).copyOf(cell, at[i] - c.rows[i], c0 - c.left) } }
                // format bersyaratnya ikut, sekelompok baris yang menyambung demi sekelompok
                var i = 0
                while (i < h) {
                    var j = i; while (j + 1 < h && c.rows[j + 1] == c.rows[j] + 1 && at[j + 1] == at[j] + 1) j++
                    sh.rules = SheetRules.pasted(sh.rules, c.rules, CellRange(c.rows[i], c.left, c.rows[j], c.left + w - 1), CellRange(at[i], c0, at[j], c0 + w - 1), at[i] - c.rows[i], c0 - c.left); i = j + 1
                }
            }
            activeRow = r0; activeCol = c0; selR = rg.bottom; selC = rg.right
            syncFormulaBar(); grid.invalidate(); updateStatus()
            return
        }
        if (sys.isNullOrEmpty()) { toast("Papan klip kosong"); return }
        // teks dari aplikasi lain: baris = baris baru, tab = kolom (tabel dari web/Excel/Sheets)
        val data = sys.replace("\r\n", "\n").trimEnd('\n').split('\n').map { it.split('\t') }
        val w = data.maxOf { it.size }
        val at = slots(r0, data.size); val rg = CellRange(r0, c0, at.last(), c0 + w - 1)
        editRegion("Tempel", rg) {
            while (sh.rows.size <= rg.bottom) sh.rows.add(mutableListOf())
            if (rg.right >= sh.cols) sh.cols = rg.right + 1
            data.forEachIndexed { i, row -> row.forEachIndexed { j, v -> sh.type(at[i], c0 + j, v); settle(sh, at[i], c0 + j) } }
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
        // baris / kolom utuh: sembunyikan, tampilkan yang tersembunyi di antaranya, bekukan sampai di sini
        val cols = rg.top <= 0 && rg.bottom >= sh.rows.size - 1 && rg.cols < sh.cols; val rows = rg.left <= 0 && rg.right >= sh.cols - 1 && rg.rows < sh.rows.size
        val lost = if (cols) sh.colW.sizes.any { it.value <= 0f && it.key in rg.left..rg.right } else rows && sh.rowH.sizes.any { it.value <= 0f && it.key in rg.top..rg.bottom }
        val whole = if (!cols && !rows) emptyList() else listOf(listOfNotNull(
            if (lost) SelectionGlass.Item("Tampilkan", act { unhide(rg) }) else null,
            SelectionGlass.Item("Sembunyikan", act { hide(cols) }),
            SelectionGlass.Item("Bekukan sampai sini", act { setFreeze(if (cols) Freeze(sh.freeze.rows, rg.right + 1, sh.freeze.top) else Freeze(rg.bottom + 1, sh.freeze.cols, left = sh.freeze.left)) })
        ))
        val pages = listOf(
            listOf(
                SelectionGlass.Item("Potong", act { copy(true) }, R.drawable.ic_cut),
                SelectionGlass.Item("Salin", act { copy(false) }, R.drawable.ic_copy),
                SelectionGlass.Item("Tempel", act { paste() }, R.drawable.ic_paste),
                SelectionGlass.Item("Hapus", act { clearContents() }),
                SelectionGlass.Item("Sunting", act { startEditing() })
            ),
            listOfNotNull(
                SelectionGlass.Item("Warna isi", act { pickFill() }),
                SelectionGlass.Item("Warna teks", act { pickTextColor() }),
                SelectionGlass.Item("Bersyarat", act { showRules() }),
                if (rg.isSingle) null else SelectionGlass.Item("Grafik", act { showChart(null) }),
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
                if (cols || rows || !rg.isSingle) SelectionGlass.Item("Pas otomatis", act { autoFitSelection() }) else SelectionGlass.Item("Saring isi ini", act { filterByCell() })
            )
        ).let { l -> listOf(l[0]) + whole + l.drop(1) }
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
        // rumus menunggu rujukan: lembar lain dibuka untuk dipilih selnya, ketikannya tetap berjalan
        if (picking()) {
            cur = idx; forgetShown(); inkRefs(typing); grid.scrollToOrigin(); grid.structureChanged(); grid.layer?.refresh()
            gridBox.cascadeIn(dyDp = 0, dxDp = 22 * dir); updateSheetBar(true); return
        }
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
                if (choosing != null) return@setOnClickListener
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
        val s = sheets.getOrNull(sheetIdx)?.takeIf { choosing == null } ?: return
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
                val ruled = rulesNow()
                var fx = SheetOps.rename(sheets, s, n)
                undo.push(UndoStack.Edit("Ganti nama sheet", { s.name = old; fx.forEach { it.undo() }; ruled(); updateSheetBar(); renderGrid() }, { fx = SheetOps.rename(sheets, s, n); updateSheetBar(); renderGrid() }))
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
                val ruled = rulesNow(); sheets.removeAt(at)
                var fx = SheetOps.dropped(sheets, s.name)
                undo.push(UndoStack.Edit("Hapus sheet", {
                    sheets.add(at.coerceAtMost(sheets.size), s); fx.forEach { it.undo() }; ruled(); cur = sheets.indexOf(s); updateSheetBar(); renderGrid()
                }, {
                    sheets.remove(s); fx = SheetOps.dropped(sheets, s.name); cur = cur.coerceIn(0, sheets.size - 1); updateSheetBar(); renderGrid()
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

    /** Daftar semua fungsi, dengan hitungan cepat untuk seleksi atau angka di atas sel aktif. */
    private fun showFunctions() {
        if (!FxCatalog.ready) try { FxCatalog.load(assets.open(FxCatalog.FILE).bufferedReader().use { it.readText() }) } catch (_: Throwable) { toast("Daftar fungsi tidak bisa dibuka"); return }
        val s = sh; val sel = selClamped() ?: return
        // seleksi → hasilnya di bawahnya; satu sel → angka yang berderet di atasnya
        val many = typing == null && !sel.isSingle && sel.rows > 1
        var top = activeRow - 1; if (!many) while (top >= 0 && valueOf(s, top, activeCol) is Double) top--
        val rg = if (typing != null) null else if (many) sel else if (top + 1 <= activeRow - 1) CellRange(top + 1, activeCol, activeRow - 1, activeCol) else null
        val at = if (many) CellRange(sel.bottom + 1, sel.left, sel.bottom + 1, sel.left) else CellRange(activeRow, activeCol, activeRow, activeCol)
        val quick = rg?.let { g -> listOf(9 to "Jumlah", 1 to "Rata-rata", 2 to "Banyaknya", 4 to "Terbesar", 5 to "Terkecil").mapNotNull { (k, w) ->
            val f = total(g.ref(), g, k); val x = engine.peek(s, at.top, at.left, f, (if (k == 2) null else typedStyle(s, at.top, at.left, f)) ?: CellStyle.DEFAULT); if (x.error != null) null else SheetFxSheet.Quick(w, x.text, f) } }.orEmpty()
        val name = typing?.let { CellRange.a1(it.r, it.c) } ?: CellRange.a1(activeRow, activeCol)
        SheetFxSheet(this, name, quick, { q ->
            editRegion("Rumus", at) { while (s.rows.size <= at.top) s.rows.add(mutableListOf()); val x = s.type(at.top, at.left, q.formula); if (!q.formula.contains("COUNT") && !q.formula.contains("(2,")) typedStyle(s, at.top, at.left, q.formula)?.let { x.style = it } }
            selectCell(at.top, at.left); toast("${q.label} ditulis di ${CellRange.a1(at.top, at.left)}")
        }) { fx ->
            // kembali ke bilah rumus dengan kursor di dalam kurung fungsinya
            val was = typing?.text?.takeIf { it.startsWith("=") }; val t = FxEdit.insert(was ?: "=", if (was != null) formulaEt.selectionStart.coerceAtLeast(1) else 1, fx)
            formulaEt.requestFocus(); formulaEt.setText(t.text); formulaEt.setSelection(t.caret.coerceAtMost(formulaEt.text.length))
            formulaEt.postDelayed({ if (!isFinishing) { formulaEt.requestFocus(); (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(formulaEt, InputMethodManager.SHOW_IMPLICIT) } }, 260L)
        }.show()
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
                var k = 0L; var veiled = 0
                while (k < total) {
                    val idx = (start + k) % total
                    val r = (idx / cols).toInt(); val c = (idx % cols).toInt()
                    if (sh.cell(r, c)?.valStr?.contains(q, true) == true || display(sh, r, c).contains(q, true)) {
                        if (sh.rowState(r) == 2) veiled++ else { dismiss(); selectCell(r, c); return@btn }
                    }
                    k++
                }
                toast(if (veiled > 0) "\"$q\" hanya ada di baris yang sedang tersaring ($veiled sel)" else "\"$q\" tidak ditemukan")
            }, w = 0, weight = 1f)
            actions.add(btn("Ganti Semua", true, C.PRIMARY) {
                val q = fFind.text.toString().trim()
                val rText = fReplace.text.toString()
                if (q.isEmpty()) { toast("Ketik kata yang ingin dicari"); return@btn }
                var count = 0; eachRow(sh, CellRange(0, 0, sh.rows.size - 1, 0)) { r -> count += sh.rows[r].count { it.valStr.contains(q, ignoreCase = true) } }
                if (count == 0) { toast("Teks \"$q\" tidak ditemukan"); return@btn }
                val rg = CellRange(0, 0, (sh.rows.size - 1).coerceAtLeast(0), (sh.cols - 1).coerceAtLeast(0))
                editRegion("Ganti semua", rg) {
                    eachRow(sh, rg) { r -> for (cell in sh.rows[r]) if (cell.valStr.contains(q, ignoreCase = true)) {
                        val text = cell.kept?.kind == FxKeep.TEXT       // kode "1001" tetap teks setelah diganti
                        cell.valStr = cell.valStr.replace(q, rText, ignoreCase = true)
                        if (text && cell.valStr.isNotEmpty()) cell.keep = FxKeep(cell.valStr, cell.valStr, FxKeep.TEXT)
                    } }
                }
                syncFormulaBar(); toast("Berhasil mengganti di $count sel" + if (sh.rowH.veil != null) " yang tampak" else ""); dismiss()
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
        // hasil rumus yang meluber ke sel kosong ikut tercetak
        val spills = engine.of(s).spills(); val wide = HashMap<Int, Int>(); for (g in spills) for (r in g.top..minOf(g.bottom, s.rows.size - 1)) wide[r] = maxOf(wide[r] ?: 0, g.right + 1)
        // format bersyarat: sel kosong yang diwarnai aturan ikut, tetapi hanya di dalam tabelnya (tidak menambah halaman)
        val run = if (s.rules.isEmpty()) null else RuleRun(engine, s, true); var lastR = -1; var lastC = -1
        if (run != null) s.rows.forEachIndexed { r, row -> for (c in 0 until maxOf(row.size, wide[r] ?: 0)) if (row.getOrNull(c)?.valStr?.isNotEmpty() == true || c < (wide[r] ?: 0) || s.look(r, c).fill != 0) { lastR = r; if (c > lastC) lastC = c } }
        val rows = s.rows.indices.map { r ->
            val row = s.rows[r]
            (0 until minOf(s.cols, maxOf(row.size, wide[r] ?: 0, if (r <= lastR) lastC + 1 else 0))).map { c ->
                val spill = wide[r] != null && row.getOrNull(c)?.valStr.isNullOrEmpty() && spills.any { it.contains(r, c) }
                val v = if (spill || row.getOrNull(c)?.valStr?.isNotEmpty() == true) valueOf(s, r, c) else null
                val h = run?.takeIf { r <= lastR && c <= lastC }?.at(r, c)?.takeIf { !it.none }
                val st = s.look(r, c).let { h?.on(it) ?: it }       // termasuk warna Tabel Excel & format bersyarat
                SheetLayout.Cell(if (h != null && h.look.fmt.isNotEmpty()) engine.textAs(s, r, c, h.look.fmt) else display(s, r, c), st.bold, v is Double, st.fill, st.italic, st.underline, st.strike, st.color, st.align, h?.bar, h?.icon ?: -1, h?.show == false)
            }
        }
        // skala lebar = skala huruf (sel 12 sp di layar → 9 pt di halaman): isi yang muat di layar juga muat dicetak
        val widths = FloatArray(s.cols) { c -> s.colW.size(c) * 0.75f }
        val hidden = HashSet(s.rowH.sizes.filter { it.value <= 0f }.keys); s.rowH.veil?.let { v -> var r = v.nextSetBit(0); while (r >= 0) { hidden.add(r); r = v.nextSetBit(r + 1) } }      // termasuk yang tersaring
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
        withSource(grids) { pk -> val ink = RulePaint(this); SheetPrint.pdf(title, grids, out, lines, pk?.let { SheetArtImage.printer(this, it, grids) }) { c, k, r, _ -> ink.print(c, k, r) } }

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
                    work("Mengekspor ke Word…", { withSource(grids) { pk -> SheetDocx.write(out, title, grids, lines, { g -> SheetArtImage.png(this, RuleGlyphs.scene(g), 6f, true) }) { f -> pk?.let { SheetArtImage.file(this, it, f) } } } }) { r ->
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
            if (sh.rowState(r) != 0) return@forEachIndexed      // tersembunyi atau tersaring
            val parts = ArrayList<String>()
            row.forEachIndexed { c, cell -> if (cell.valStr.isNotBlank()) parts.add("Kolom ${CellRange.colName(c)}: ${display(sh, r, c)}") }
            if (parts.isNotEmpty()) sb.append("Baris ").append(r + 1).append(": ").append(parts.joinToString(", ")).append("\n")
        }
        return sb.toString().trim()
    }
}
