package cloud.depup.office

import java.util.BitSet
import java.util.TreeMap
import kotlin.math.floor

/**
 * Model lembar kerja editor — murni (tanpa Android), diuji JVM di SheetModelTest.
 *
 * - [CellStyle]: format sel gaya Excel (tebal/miring/garis bawah/coret, warna teks & isi, perataan, ukuran huruf,
 *   format angka). Objek gaya dipakai bersama ([CellStyle.intern]) — sejuta sel bergaya sama = satu objek.
 * - [SheetData]: satu lembar: baris (panjang tiap baris mengikuti isinya), jumlah kolom, ukuran kolom/baris khusus,
 *   sel gabungan.
 * - [Axis]: posisi & ukuran baris/kolom bervariasi tanpa batas jumlah (hanya ukuran yang diubah yang disimpan).
 * - [LineMap] & [FormulaRefs] (SheetRefs.kt): letak baris/kolom asal & penggeser rujukan rumus — seperti Excel
 *   ("=B2*C2" yang disalin satu baris ke bawah menjadi "=B3*C3").
 */

/** Format angka sel. */
object CellNumFmt {
    const val GENERAL = 0
    const val NUMBER = 1      // 1.234,56
    const val THOUSANDS = 2   // 1.235
    const val CURRENCY = 3    // Rp 1.235
    const val PERCENT = 4     // 12,5%
    const val DATE = 5        // 31/12/2024 (nomor seri Excel)
    val LABELS = listOf("Umum", "Angka (1.234,56)", "Ribuan (1.235)", "Mata uang", "Persen (%)", "Tanggal")
}

/** Perataan mendatar. AUTO = seperti Excel: angka rata kanan, teks rata kiri. */
object HAlign { const val AUTO = 0; const val LEFT = 1; const val CENTER = 2; const val RIGHT = 3 }

/** Perataan tegak. BOTTOM = bawaan Excel (dan pratinjau). */
object VAlign { const val BOTTOM = 0; const val CENTER = 1; const val TOP = 2 }

/**
 * Garis tepi satu sisi sel, dikemas dalam Int: 8 bit atas = jenis garis, 24 bit bawah = warna RGB. 0 = tanpa garis.
 * Jenis mengikuti nama Excel supaya bisa ditulis kembali apa adanya.
 */
object Border {
    const val NONE = 0; const val THIN = 1; const val MEDIUM = 2; const val THICK = 3; const val DASHED = 4
    const val DOTTED = 5; const val DOUBLE = 6; const val HAIR = 7; const val MEDIUM_DASHED = 8
    private val NAMES = arrayOf("", "thin", "medium", "thick", "dashed", "dotted", "double", "hair", "mediumDashed")

    fun of(kind: Int, rgb: Int): Int = if (kind == NONE) 0 else (kind shl 24) or (rgb and 0xFFFFFF)
    fun kind(b: Int): Int = b ushr 24
    fun rgb(b: Int): Int = b and 0xFFFFFF
    /** Tebal garis dalam piksel Excel 100% (sama dengan pratinjau). */
    fun width(b: Int): Float = when (kind(b)) { MEDIUM, MEDIUM_DASHED -> 2f; THICK, DOUBLE -> 3f; NONE -> 0f; else -> 1f }

    /** Nama gaya Excel ("thin", "mediumDashDot", …) → jenis; varian titik-garis diperlakukan sebagai putus-putus. */
    fun kindOf(name: String?): Int = when (name) {
        null, "", "none" -> NONE
        "thin" -> THIN; "medium" -> MEDIUM; "thick" -> THICK; "dashed", "dashDot", "dashDotDot", "slantDashDot" -> DASHED
        "dotted" -> DOTTED; "double" -> DOUBLE; "hair" -> HAIR; "mediumDashed", "mediumDashDot", "mediumDashDotDot" -> MEDIUM_DASHED
        else -> THIN
    }
    fun nameOf(kind: Int): String = NAMES.getOrElse(kind) { "thin" }
}

/**
 * Satuan ukuran baris/kolom editor = piksel Excel pada zoom 100% — sama persis dengan pratinjau (XlsxHtml):
 * tinggi 15 pt = 20, lebar 8,43 karakter = 64. Editor mengalikan dengan kerapatan layar × zoom saat menggambar.
 */
object SheetUnits {
    fun ofPt(pt: Float): Float = pt * 4f / 3f
    fun toPt(u: Float): Float = u * 0.75f
    /** Lebar Excel (karakter) → satuan; rumus yang sama dengan pratinjau: ⌊lebar × 7 + 5⌋. */
    fun ofChars(w: Float): Float = if (w <= 0f) 0f else floor(w * 7.0 + 5.0).toFloat()
    fun toChars(u: Float): Float = if (u <= 0f) 0f else (maxOf(0f, u - 5f) / 7f * 100f).let { kotlin.math.round(it) / 100f }
    /** Lebar untuk ditulis ke berkas: dibaca kembali ([ofChars]) tepat sama. */
    fun fileWidth(u: Float): Double = if (u <= 0f) 0.0 else kotlin.math.ceil((maxOf(0f, u - 5f) / 7.0) * 10000 - 1e-6) / 10000
}

data class CellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    /** Warna teks ARGB; 0 = otomatis (kontras dengan latar). */
    val color: Int = 0,
    /** Warna isi ARGB; 0 = tanpa isi. */
    val fill: Int = 0,
    val align: Int = HAlign.AUTO,
    /** Ukuran huruf (pt); 0 = bawaan (11 pt). */
    val size: Float = 0f,
    val numFmt: Int = CellNumFmt.GENERAL,
    /** Teks dibungkus ke beberapa baris di dalam sel. */
    val wrap: Boolean = false,
    /** Nama font dokumen (mis. "Calibri", "Tahoma"); "" = bawaan buku kerja. */
    val font: String = "",
    val vAlign: Int = VAlign.BOTTOM,
    /** Garis tepi kiri/atas/kanan/bawah ([Border]). */
    val bL: Int = 0, val bT: Int = 0, val bR: Int = 0, val bB: Int = 0,
    /** Kode format angka asli Excel (mis. "#,##0.00;[Red]-#,##0.00"); "" = pakai [numFmt]. */
    val fmt: String = ""
) {
    val isDefault get() = this == DEFAULT
    val hasBorder get() = (bL or bT or bR or bB) != 0
    /** Sel kosong bergaya ini tetap tampak (isi/garis). Gaya font saja pada sel kosong tidak terlihat. */
    val visibleWhenEmpty get() = fill != 0 || hasBorder

    companion object {
        val DEFAULT = CellStyle()
        const val BASE_SIZE = 11f
        private val pool = HashMap<CellStyle, CellStyle>()

        /** Satu objek untuk setiap gaya yang sama (hemat memori untuk lembar besar). */
        @Synchronized fun intern(s: CellStyle): CellStyle = if (s == DEFAULT) DEFAULT else pool.getOrPut(s) { s }
    }
}

/**
 * Rumus Excel yang belum bisa dihitung di Depup, atau teks yang mirip rumus/angka (kode "1001"): isi selnya tetap apa
 * adanya, [value] = hasil terakhir dari Excel. Hanya berlaku selama isi sel masih [text] — begitu diketik ulang, gugur sendiri.
 */
class FxKeep(val text: String, val value: Any?, val kind: Int) {
    companion object { const val FORMULA = 0; const val ARRAY = 1; const val TEXT = 2 }
}

class SheetCell(valStr: String = "", style: CellStyle = CellStyle.DEFAULT) {
    var valStr: String = valStr
        set(v) { field = v; shape = 0 }
    /** 0 = belum diperiksa, 1 = tidak meluber, 2 = bisa meluber. */
    private var shape: Byte = 0

    /** Rumus yang hasilnya bisa menempati sel-sel di sekitarnya (FILTER, SORT, "=A1:A9*2"); diperiksa sekali per isi. */
    val spills: Boolean get() {
        if (shape == 0.toByte()) shape = if (FxShape.spills(valStr)) 2 else 1
        return shape == 2.toByte() && kept.let { it == null || it.kind == FxKeep.FORMULA }
    }

    var style: CellStyle = CellStyle.intern(style)
        set(v) { field = CellStyle.intern(v) }

    /** Lihat [FxKeep]; dibaca lewat [kept]. */
    var keep: FxKeep? = null
    val kept: FxKeep? get() = keep?.takeIf { it.text == valStr }

    /** Rumus ditulis ulang karena baris/kolom/lembar bergeser: hasil dari Excel tetap berlaku. */
    fun rewrite(f: String) { keep = kept?.let { FxKeep(f, it.value, it.kind) }; valStr = f }

    /** Isi, gaya, dan hasil simpanan [o] disalin ke sel ini (objek selnya tetap). null = kosongkan. */
    fun take(o: SheetCell?) { valStr = o?.valStr ?: ""; style = o?.style ?: CellStyle.DEFAULT; keep = o?.keep }

    /**
     * Salinan [o] yang berpindah sejauh (dr, dc): rujukan relatif rumusnya ikut bergeser. [moved] = barisnya ikut pindah
     * (diurutkan), jadi hasil terakhir dari Excel tetap berlaku; pada salinan biasa hasilnya belum tentu sama.
     */
    fun copyOf(o: SheetCell?, dr: Int, dc: Int, moved: Boolean = false) {
        take(o)
        if (valStr.length < 2 || valStr[0] != '=' || kept?.kind == FxKeep.TEXT) return
        val f = FormulaRefs.shift(valStr, dr, dc)
        if (f == valStr) return
        if (moved) rewrite(f) else { valStr = f; keep = null }
    }

    /** Kompatibel dengan kode lama (tebal / warna isi). */
    constructor(valStr: String, isBold: Boolean, bgColor: Int = 0) : this(valStr, CellStyle(bold = isBold, fill = bgColor))

    val isBold get() = style.bold
    val bgColor get() = style.fill
    fun copy() = SheetCell(valStr, style).also { it.keep = keep }
    val isBlank get() = valStr.isEmpty() && style.isDefault
}

/** Rentang sel (inklusif). */
data class CellRange(val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    val top get() = minOf(r1, r2)
    val bottom get() = maxOf(r1, r2)
    val left get() = minOf(c1, c2)
    val right get() = maxOf(c1, c2)
    val rows get() = bottom - top + 1
    val cols get() = right - left + 1
    val isSingle get() = rows == 1 && cols == 1
    fun contains(r: Int, c: Int) = r in top..bottom && c in left..right
    fun intersects(o: CellRange) = top <= o.bottom && o.top <= bottom && left <= o.right && o.left <= right
    fun norm() = CellRange(top, left, bottom, right)
    fun ref(): String = if (isSingle) a1(top, left) else "${a1(top, left)}:${a1(bottom, right)}"

    companion object {
        fun a1(r: Int, c: Int) = colName(c) + (r + 1)
        fun colName(i: Int): String {
            var n = i + 1
            val sb = StringBuilder()
            while (n > 0) { val k = (n - 1) % 26; sb.append('A' + k); n = (n - 1) / 26 }
            return sb.reverse().toString()
        }
    }
}

/**
 * Ukuran baris/kolom: semua [def] kecuali yang tercatat di [sizes] (0 = disembunyikan). Posisi dihitung dari
 * jumlah selisih ukuran khusus sebelum indeks itu — O(log n) dengan cache, berapa pun jumlah baris/kolomnya.
 */
class Axis(var def: Float) {
    val sizes = TreeMap<Int, Float>()
    /** Indeks yang disembunyikan saringan; ukuran aslinya tetap di [sizes]. null = tidak ada. Isinya tidak diubah setelah dipasang. */
    var veil: BitSet? = null
        set(v) { field = v?.takeIf { !it.isEmpty }; dirty = true }
    private var keys = IntArray(0)
    private var vals = FloatArray(0)
    private var cum = DoubleArray(0)   // cum[j] = jumlah (ukuran - def) untuk keys[0 until j]
    private var dirty = true

    fun size(i: Int): Float = if (veil?.get(i) == true) 0f else sizes[i] ?: def
    /** Ukuran [i] tanpa melihat saringan. */
    fun natural(i: Int): Float = sizes[i] ?: def
    fun set(i: Int, v: Float?) { if (v == null || v == def) sizes.remove(i) else sizes[i] = v; dirty = true }
    fun clear() { sizes.clear(); veil = null; dirty = true }
    fun touch() { dirty = true }

    private fun rebuild() {
        if (!dirty) return
        val v = veil
        if (v == null) { keys = sizes.keys.toIntArray(); vals = FloatArray(keys.size); var j = 0; for (x in sizes.values) vals[j++] = x }
        else {
            // gabungan dua daftar terurut: ukuran khusus dan yang tersaring
            keys = IntArray(sizes.size + v.cardinality()); vals = FloatArray(keys.size); var n = 0; var h = v.nextSetBit(0)
            for ((k, x) in sizes) { while (h in 0 until k) { keys[n++] = h; h = v.nextSetBit(h + 1) }; keys[n] = k; if (h == k) h = v.nextSetBit(h + 1) else vals[n] = x; n++ }
            while (h >= 0) { keys[n++] = h; h = v.nextSetBit(h + 1) }
            keys = keys.copyOf(n); vals = vals.copyOf(n)
        }
        cum = DoubleArray(keys.size + 1)
        var s = 0.0
        for (j in keys.indices) { cum[j] = s; s += (vals[j] - def) }
        cum[keys.size] = s
        dirty = false
    }

    /** Jumlah key < i. */
    private fun countBefore(i: Int): Int {
        var lo = 0; var hi = keys.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (keys[m] < i) lo = m + 1 else hi = m }
        return lo
    }

    /** Posisi awal indeks [i]. */
    fun pos(i: Int): Double { rebuild(); return i.toDouble() * def + cum[countBefore(i)] }

    /** Indeks tampak pertama mulai [i]; [limit] bila tidak ada sebelumnya. Melompati ribuan baris tersaring sekaligus. */
    fun next(i: Int, limit: Int): Int {
        var k = i
        while (k < limit) { val v = veil; if (v != null && v[k]) { k = v.nextClearBit(k); continue }; if ((sizes[k] ?: def) > 0f) return k; k++ }
        return limit
    }

    /** Indeks pada posisi [p] (p ≥ 0). */
    fun indexAt(p: Double): Int {
        rebuild()
        if (p <= 0) return next(0, Int.MAX_VALUE)
        // ukuran khusus terakhir yang dimulai ≤ p
        var lo = 0; var hi = keys.size - 1; var best = -1
        while (lo <= hi) {
            val m = (lo + hi) ushr 1
            if (keys[m].toDouble() * def + cum[m] <= p) { best = m; lo = m + 1 } else hi = m - 1
        }
        if (best < 0) return floor(p / def).toInt()
        val k = keys[best]
        val start = k.toDouble() * def + cum[best]
        val sz = vals[best]
        if (p < start + sz) return k
        return k + 1 + floor((p - start - sz) / def).toInt()
    }

    /** Potret letak & ukuran saat ini (berbagi larik, tidak menyalin): titik berangkat animasi baris/kolom yang bergeser. */
    inner class View { private val k = keys; private val v = vals; private val c = cum; private val d = def
        private fun at(i: Int): Int { val j = java.util.Arrays.binarySearch(k, i); return if (j >= 0) j else -1 - j }
        fun size(i: Int): Float { val j = java.util.Arrays.binarySearch(k, i); return if (j >= 0) v[j] else d }
        fun pos(i: Int): Double = i.toDouble() * d + c[at(i)]
    }
    fun view(): View { rebuild(); return View() }

    /** Geser ukuran khusus saat [n] indeks disisipkan di [at] (n < 0 = dihapus). */
    fun shift(at: Int, n: Int) {
        if (n == 0) return
        val moved = TreeMap<Int, Float>()
        for ((k, v) in sizes) {
            when {
                k < at -> moved[k] = v
                n < 0 && k < at - n -> {}             // ikut terhapus
                else -> moved[k + n] = v
            }
        }
        sizes.clear(); sizes.putAll(moved); dirty = true
        veil?.let { v -> veil = BitSet().also { b -> var k = v.nextSetBit(0); while (k >= 0) { if (k < at) b.set(k) else if (n > 0 || k >= at - n) b.set(k + n); k = v.nextSetBit(k + 1) } } }
    }

    /** Indeks yang tersaring sebagai "2-5,9" untuk draf pemulihan. */
    fun veilText(): String { val v = veil ?: return ""; val sb = StringBuilder(); var a = v.nextSetBit(0); while (a >= 0) { val b = v.nextClearBit(a) - 1; if (sb.isNotEmpty()) sb.append(','); sb.append(a); if (b > a) sb.append('-').append(b); a = v.nextSetBit(b + 1) }; return sb.toString() }
    fun veilOf(t: String) { veil = if (t.isEmpty()) null else BitSet().also { v -> for (p in t.split(',')) { val q = p.split('-').mapNotNull { it.toIntOrNull() }; if (q.isNotEmpty()) v.set(q[0], (q.getOrElse(1) { q[0] }) + 1) } } }

    fun copyFrom(o: Axis) { def = o.def; sizes.clear(); sizes.putAll(o.sizes); veil = o.veil; dirty = true }
}

/** Lembar ke-[index] di workbook.xml berkas asal; [rows]×[cols] = ukuran isi saat dibuka. */
class SheetOrigin(val index: Int, val name: String, val rows: Int, val cols: Int)

/** Tabel Excel ("Format as Table"): [ref] rentang di berkas asal, [endless] = ditarik melewati isi terakhir. */
class SheetTable(val name: String, val ref: CellRange, val endless: Boolean, val header: Int, val total: Int, val stripes: Boolean, val look: XlsxTableLook.Look?)

/** Komentar sel; [replies] = balasan di utas percakapan. */
class SheetNote(val author: String, val text: String, val replies: List<SheetNote> = emptyList())

/**
 * Format sel KOSONG yang tidak tampak (font, format angka, perataan) — mis. kolom harga yang sudah berformat "Rp" tapi
 * belum diisi. Disimpan sebagai rentang per kolom: sejuta baris berformat sama = satu entri.
 */
class BlankStyles {
    private class Run(val r0: Int, var r1: Int, val st: CellStyle)
    private val cells = HashMap<Int, ArrayList<Run>>()
    private val rows = TreeMap<Int, CellStyle>()
    private val cols = ArrayList<Triple<Int, Int, CellStyle>>()
    private var n = 0
    val isEmpty get() = n == 0
    /** Gaya bawaan buku kerja (indeks gaya 0). */
    var base: CellStyle = CellStyle.DEFAULT

    fun cell(r: Int, c: Int, st: CellStyle) {
        val list = cells.getOrPut(c) { ArrayList(2) }
        val l = list.lastOrNull()
        if (l != null && l.r1 == r - 1 && l.st === st) { l.r1 = r; return }
        if (n >= MAX) return
        n++; list.add(Run(r, r, st))
    }
    fun row(r: Int, st: CellStyle) { if (n < MAX) { n++; rows[r] = st } }
    fun col(c0: Int, c1: Int, st: CellStyle) { n++; cols.add(Triple(c0, c1, st)) }

    /** Urutan Excel: format selnya sendiri → format baris → format kolom. */
    fun at(r: Int, c: Int): CellStyle {
        cells[c]?.let { l ->
            var lo = 0; var hi = l.size - 1
            while (lo <= hi) { val m = (lo + hi) ushr 1; val x = l[m]; if (r < x.r0) hi = m - 1 else if (r > x.r1) lo = m + 1 else return x.st }
        }
        rows[r]?.let { return it }
        for (k in cols) if (c in k.first..k.second) return k.third
        return base
    }
    private companion object { const val MAX = 100_000 }
}

/** Satu lembar kerja. */
class SheetData(
    var name: String,
    val rows: MutableList<MutableList<SheetCell>> = mutableListOf(),
    var cols: Int = 4
) {
    /** Lebar kolom & tinggi baris dalam satuan [SheetUnits]. */
    val colW = Axis(DEFAULT_COL_W)
    val rowH = Axis(DEFAULT_ROW_H)
    val merges = ArrayList<CellRange>()

    // ---------- jejak ke berkas asal ([XlsxPatch] hanya menulis ulang yang berubah) ----------

    /** Lembar ini berasal dari berkas yang dibuka; null = lembar baru. */
    var origin: SheetOrigin? = null
    /** Letak baris & kolom berkas asal sekarang. */
    var rowMap: LineMap = LineMap.IDENTITY
    var colMap: LineMap = LineMap.IDENTITY
    /** Disembunyikan di Excel: tetap bisa dibuka di sini, tabnya redup. */
    var hidden = false
    /** Tabel Excel (koordinat berkas asal). */
    var tables: List<SheetTable> = emptyList()
    /** Format sel kosong yang tidak tampak (koordinat berkas asal). */
    var blanks: BlankStyles? = null
    /** Gambar, grafik, dan bentuk (koordinat sekarang). */
    var objects: List<SheetObject> = emptyList()
    /** Komentar sel: kunci [cellKey] dalam koordinat berkas asal. */
    var notes: Map<Long, SheetNote> = emptyMap()
    /** Isi berkas asal yang tidak tampil di editor (jumlah grafik, format bersyarat, …). */
    var extra: XlsxInventory? = null
    /** Rumus larik yang menempati beberapa sel (koordinat berkas asal). */
    var arrays: List<CellRange> = emptyList()
    /** Baris & kolom yang tetap di tempat saat digulir. */
    var freeze: Freeze = Freeze.NONE
    /** Tombol saring di judul tabel: paling banyak satu milik lembar, selebihnya milik tiap Tabel Excel. */
    var filters: List<SheetFilter> = emptyList()
    /** Berkas asalnya punya saringan lembar. */
    var hadFilter = false
    /** Format bersyarat; yang pertama paling utama. */
    var rules: List<SheetRule> = emptyList()
    /** Format bersyarat seperti di berkas asalnya (koordinat berkas asal). */
    var rulesFrom: List<SheetRule> = emptyList()
    /** Objek persis seperti saat dibaca; yang masih sama tidak perlu ditulis ke draf. */
    var objectsFrom: List<SheetObject> = emptyList()

    /** Tabel dengan rentangnya sekarang. */
    class LiveTable(val t: SheetTable, val at: CellRange)
    private var liveR: LineMap? = null
    private var liveC: LineMap? = null
    private var liveOf: List<SheetTable>? = null
    private var live: List<LiveTable> = emptyList()

    fun liveTables(): List<LiveTable> {
        if (tables.isEmpty()) return emptyList()
        if (liveR !== rowMap || liveC !== colMap || liveOf !== tables) {
            live = tables.mapNotNull { t ->
                val a = rowMap.range(t.ref.top, t.ref.bottom, FormulaRefs.MAX_ROWS); val b = colMap.range(t.ref.left, t.ref.right, FormulaRefs.MAX_COLS)
                if (a == null || b == null) null else LiveTable(t, CellRange(a[0], b[0], a[1], b[1]))
            }
            liveR = rowMap; liveC = colMap; liveOf = tables
        }
        return live
    }

    fun tableAt(r: Int, c: Int): LiveTable? {
        val l = liveTables()
        for (i in l.indices) { val t = l[i]; if (t.at.contains(r, c) && (!t.t.endless || r < rows.size)) return t }
        return null
    }

    /**
     * Gaya yang TAMPAK: gaya sel ditambah warna Tabel Excel di bawahnya. Warna tabel tidak pernah ditulis ke gaya sel —
     * dulu mengurutkan/menyisipkan baris mengacak belangnya, dan tersimpan sebagai warna isi mati.
     */
    fun look(r: Int, c: Int): CellStyle {
        val st = cell(r, c)?.style ?: CellStyle.DEFAULT
        if (tables.isEmpty()) return st
        val t = tableAt(r, c) ?: return st
        val k = t.t.look ?: return st
        val bottom = if (t.t.endless) rows.size - 1 else t.at.bottom
        return XlsxTableLook.over(st, XlsxTableLook.partFor(k, r, t.at.top, bottom, t.t.header, if (t.t.endless) 0 else t.t.total, t.t.stripes))
    }

    /** Format yang sudah disiapkan di berkas untuk sel yang masih kosong; baris baru mengikuti baris di atasnya. */
    fun hint(r: Int, c: Int): CellStyle {
        val b = blanks ?: return CellStyle.DEFAULT
        val co = colMap.toOld(c); if (co < 0) return b.base
        var k = r; while (k >= 0 && rowMap.toOld(k) < 0) k--
        return if (k < 0) b.base else b.at(rowMap.toOld(k), co)
    }

    /** Isi sel dari ketikan/tempel: sel kosong tanpa gaya memakai format yang disiapkan berkasnya. */
    fun type(r: Int, c: Int, text: String): SheetCell {
        val cell = ensure(r, c)
        if (text.isNotEmpty() && cell.valStr.isEmpty() && cell.style.isDefault && blanks != null) cell.style = hint(r, c)
        cell.valStr = text
        return cell
    }

    fun noteAt(r: Int, c: Int): SheetNote? {
        if (notes.isEmpty()) return null
        val ro = rowMap.toOld(r); val co = colMap.toOld(c)
        return if (ro < 0 || co < 0) null else notes[cellKey(ro, co)]
    }

    /** Rumus larik beberapa sel yang memuat sel ini; null = tidak ada. */
    fun arrayAt(r: Int, c: Int): CellRange? {
        for (a in arrays) {
            val x = rowMap.range(a.top, a.bottom, FormulaRefs.MAX_ROWS) ?: continue; val y = colMap.range(a.left, a.right, FormulaRefs.MAX_COLS) ?: continue
            if (r in x[0]..x[1] && c in y[0]..y[1]) return CellRange(x[0], y[0], x[1], y[1])
        }
        return null
    }

    /** Peta & objek ikut bergeser saat [n] baris/kolom disisipkan (n > 0) / dihapus di [at]. Dipanggil SEBELUM ukuran digeser. */
    fun shiftOrigin(rowAxis: Boolean, at: Int, n: Int) {
        if (objects.isNotEmpty()) objects = objects.map { it.shifted(this, rowAxis, at, n) }
        if (rowAxis) rowMap = if (n > 0) rowMap.insert(at, n) else rowMap.delete(at, -n)
        else colMap = if (n > 0) colMap.insert(at, n) else colMap.delete(at, -n)
    }

    /** 0 = tampak, 1 = disembunyikan sendiri, 2 = disembunyikan saringan. */
    fun rowState(r: Int): Int = if (rowH.veil?.get(r) == true) 2 else if (rowH.size(r) <= 0f) 1 else 0

    fun cell(r: Int, c: Int): SheetCell? = rows.getOrNull(r)?.getOrNull(c)

    /** Sel (dibuat bila belum ada; baris harus sudah ada). */
    fun ensure(r: Int, c: Int): SheetCell {
        while (rows.size <= r) rows.add(mutableListOf())
        val row = rows[r]
        while (row.size <= c) row.add(SheetCell(""))
        return row[c]
    }

    fun mergeAt(r: Int, c: Int): CellRange? {
        for (m in merges) if (m.contains(r, c)) return m
        return null
    }

    companion object {
        fun cellKey(r: Int, c: Int): Long = (r.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)

        /** 8,43 karakter Excel ([SheetUnits]). */
        const val DEFAULT_COL_W = 64f
        /** 15 pt ([SheetUnits]). */
        const val DEFAULT_ROW_H = 20f
        /** Versi satuan ukuran di draf; draf lama (tanpa versi) memakai dp lama (kolom 96, baris 40). */
        const val UNITS_VERSION = 2
        const val OLD_COL_SCALE = 64f / 96f
        const val OLD_ROW_SCALE = 20f / 40f
    }
}

/** Riwayat Urungkan/Ulangi. */
class UndoStack(private val limit: Int = 200) {
    class Edit(val label: String, val undo: () -> Unit, val redo: () -> Unit)
    private val done = ArrayDeque<Edit>()
    private val undone = ArrayDeque<Edit>()
    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()

    /** Dipanggil setiap kali isi tumpukan berubah (untuk meredupkan/menyalakan tombol). */
    var onChange: (() -> Unit)? = null

    fun push(e: Edit) {
        done.addLast(e); undone.clear()
        while (done.size > limit) done.removeFirst()
        onChange?.invoke()
    }
    fun undo(): Edit? = done.removeLastOrNull()?.also { it.undo(); undone.addLast(it); onChange?.invoke() }
    fun redo(): Edit? = undone.removeLastOrNull()?.also { it.redo(); done.addLast(it); onChange?.invoke() }
    fun clear() { done.clear(); undone.clear(); onChange?.invoke() }
}
