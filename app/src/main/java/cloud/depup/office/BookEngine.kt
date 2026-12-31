package cloud.depup.office

import java.text.NumberFormat
import java.util.Locale

/**
 * Nilai & teks tampilan seluruh buku kerja: tiap lembar punya mesin rumusnya ([FormulaEngine]), rujukan antar lembar ikut
 * dihitung, dan hasil terakhir dari Excel dipakai untuk rumus yang belum didukung. Murni (tanpa Android).
 *
 * Satu objek = satu thread (cache mesin & [NumberFormat] tidak boleh dipakai bersamaan): layar punya satu, tiap ekspor
 * membuat sendiri.
 */
open class BookEngine(
    private val book: () -> List<SheetData>, private val currency: () -> String = { "Rp" }, private val names: () -> Set<String> = { emptySet() }, private val date1904: () -> Boolean = { false },
    /** Isi nama buatan sendiri seperti di berkas asalnya: nama (huruf kecil) → rumus. */
    private val defs: () -> Map<String, String> = { emptyMap() }
) {
    private val engines = HashMap<SheetData, FormulaEngine>()
    private val named = HashMap<String, String?>()

    fun of(s: SheetData): FormulaEngine = engines.getOrPut(s) {
        FormulaEngine(object : FormulaEngine.Source {
            override fun raw(r: Int, c: Int) = s.cell(r, c)?.valStr
            override fun rowCount() = s.rows.size
            override fun colCount() = s.cols
            override fun number(text: String) = SheetNumber.parse(text, currency())
            override fun stored(r: Int, c: Int) = s.cell(r, c)?.kept?.let { FormulaEngine.Stored(it.value, it.kind != FxKeep.FORMULA) }
            override fun sheet(name: String) = book().firstOrNull { it.name.equals(name, true) }?.let { of(it) }
            override fun hasName(name: String) = name.lowercase() in names()
            override fun name(name: String) = named.getOrPut(name.lowercase()) { defs()[name.lowercase()]?.let { placed(it) } }
            override fun table(name: String, r: Int, c: Int) = if (name.isEmpty()) s.tableAt(r, c)?.let { tableOf(s, it) } else book().firstNotNullOfOrNull { o -> o.liveTables().firstOrNull { it.t.name.equals(name, true) }?.let { tableOf(o, it) } }
            override fun dateBase() = if (date1904()) 1462 else 0
            override fun rowState(r: Int) = s.rowState(r)
            override fun open(r: Int, c: Int) = s.cell(r, c)?.valStr.isNullOrEmpty() && (s.merges.isEmpty() || s.mergeAt(r, c) == null) && s.tableAt(r, c) == null
            override fun spillers(add: (Int, Int) -> Unit) { for ((r, row) in s.rows.withIndex()) for (c in row.indices) if (row[c].spills) add(r, c) }
            override fun title() = s.name
            override fun order() = book().indexOf(s) + 1
            override fun sheets() = book().size
        })
    }

    /** Rujukan pada nama mengikuti baris, kolom, dan nama lembar yang sudah berubah sejak berkasnya dibuka. */
    private fun placed(def: String): String {
        val m = HashMap<String, Remap.Shift>(); for (s in book()) s.origin?.let { m[it.name.lowercase()] = Remap.Shift(s.rowMap, s.colMap, it.name, s.name) }
        return Remap(m, emptyMap()).place(def, null)
    }

    private fun tableOf(s: SheetData, l: SheetData.LiveTable): FormulaEngine.Table {
        val t = l.t; val bottom = if (t.endless) maxOf(s.rows.size - 1, l.at.top + t.header) else l.at.bottom; val total = if (t.endless) 0 else t.total
        return FormulaEngine.Table(of(s), if (t.header > 0) l.at.top else -1, l.at.top + t.header, bottom - total, if (total > 0) bottom else -1, l.at.left, l.at.right) { n ->
            val k = n.replace(GAPS, " ").trim(); if (t.header == 0) -1 else (l.at.left..l.at.right).firstOrNull { c -> text(s, l.at.top, c).replace(GAPS, " ").trim().equals(k, true) } ?: -1
        }
    }

    /** Selisih nomor seri tanggal buku kerja ini terhadap hitungan 1900. */
    val dateBase: Int get() = if (date1904()) 1462 else 0

    open fun value(s: SheetData, r: Int, c: Int): Any? = of(s).value(r, c)

    /** Isi berubah: semua nilai terhitung dibuang. */
    fun clear() { for (e in engines.values) e.clear(); named.clear() }

    // ---------- teks tampilan ----------

    private val id = Locale("id", "ID")
    private fun nf(min: Int, max: Int) = NumberFormat.getNumberInstance(id).apply { minimumFractionDigits = min; maximumFractionDigits = max }
    private val general = nf(0, 6); private val two = nf(2, 2); private val zero = nf(0, 0); private val percent = nf(0, 2)

    /** Teks sel seperti di layar: rumus dihitung, format angka diterapkan. */
    fun text(s: SheetData, r: Int, c: Int): String {
        val cell = s.cell(r, c)
        val raw = cell?.valStr
        if (raw.isNullOrEmpty()) return spilled(s, r, c, cell)
        val isF = raw.length > 1 && raw[0] == '='
        val fmt = cell.style.numFmt; val code = cell.style.fmt
        if (cell.kept?.kind == FxKeep.TEXT) return raw
        if (!isF && fmt == CellNumFmt.GENERAL && code.isEmpty()) return plain(raw)
        return show(value(s, r, c), fmt, code)
    }

    private fun show(v: Any?, fmt: Int, code: String): String = when (v) {
        null -> ""
        // kode format asli berkas: mesin format yang sama dengan pratinjau
        is Double -> if (code.isNotEmpty()) (try { NumFmt.format(v, code, date1904()).first } catch (_: Exception) { number(v, fmt) }) else number(v, fmt)
        is Boolean -> if (v) "TRUE" else "FALSE"
        else -> v.toString()
    }

    /** Angka sel (r, c) dengan format angka [fmt] milik sebuah aturan format bersyarat. */
    fun textAs(s: SheetData, r: Int, c: Int, fmt: String): String = when (val v = value(s, r, c)) { is Double -> show(v, CellNumFmt.GENERAL, fmt); else -> text(s, r, c) }

    /** Sel kosong yang ditempati hasil rumus di dekatnya (FILTER, SORT, …). */
    private fun spilled(s: SheetData, r: Int, c: Int, cell: SheetCell?): String {
        val v = value(s, r, c) ?: return ""
        val st = spillStyle(s, r, c, cell)
        return show(v, st.numFmt, st.fmt)
    }

    /** Format angka isi luberan: milik selnya sendiri, kalau tidak ada milik sel sumbernya, lalu milik rumusnya. */
    fun spillStyle(s: SheetData, r: Int, c: Int, cell: SheetCell? = s.cell(r, c)): CellStyle {
        fun has(x: CellStyle?) = x != null && (x.numFmt != CellNumFmt.GENERAL || x.fmt.isNotEmpty())
        cell?.style?.let { if (has(it)) return it }
        val e = of(s)
        e.spillOrigin(r, c)?.let { (en, rr, cc) -> engines.entries.firstOrNull { it.value === en }?.key?.let { o -> for (k in rr until minOf(rr + 50, o.rows.size)) o.cell(k, cc)?.let { x -> if (x.valStr.isNotEmpty() && has(x.style)) return x.style } } }
        val at = e.spillAt(r, c); return at?.let { s.cell(it.top, it.left)?.style }?.takeIf { has(it) } ?: cell?.style ?: CellStyle.DEFAULT
    }

    /** Hasil sementara rumus yang sedang diketik. [rows] × [cols] = luas luberannya. */
    class Peek(val text: String, val error: FormulaEngine.FErr?, val rows: Int, val cols: Int)

    /** Hitung [f] seolah-olah ada di sel (r, c) bergaya [st], tanpa menyimpannya. */
    fun peek(s: SheetData, r: Int, c: Int, f: String, st: CellStyle): Peek {
        val v = of(s).tryAt(f, r, c); fun word(x: Any?) = if (x == null) "0" else show(x, st.numFmt, st.fmt)
        if (v !is Arr || v.h == 1 && v.w == 1) return (if (v is Arr) v.at(0, 0) else v).let { Peek(word(it), it as? FormulaEngine.FErr, 1, 1) }
        val some = ArrayList<String>(); for (i in 0 until minOf(v.h, 4)) for (j in 0 until minOf(v.w, 4)) if (some.size < 4) some.add(v.at(i, j)?.let { word(it) }.orEmpty())
        return Peek(some.joinToString(", ") + if (v.h * v.w > some.size) ", …" else "", null, v.h, v.w)
    }

    /** Lembar & rentang yang ditunjuk nama atau rujukan tabel [word] dari sel (r, c). */
    fun area(s: SheetData, word: String, r: Int, c: Int): Pair<SheetData, CellRange>? {
        val (e, g) = of(s).areaAt("=$word", r, c) ?: return null
        return engines.entries.firstOrNull { it.value === e }?.let { it.key to g }
    }

    /** Luberan yang menutupi sel ini; null = bukan bagian dari luberan. */
    fun spillAt(s: SheetData, r: Int, c: Int): CellRange? = of(s).spillAt(r, c)

    fun number(d: Double, fmt: Int): String = when (fmt) {
        CellNumFmt.NUMBER -> two.format(d)
        CellNumFmt.THOUSANDS -> zero.format(d)
        CellNumFmt.CURRENCY -> (if (d < 0) "-" else "") + currency() + " " + (if (d % 1.0 != 0.0) two else zero).format(kotlin.math.abs(d))
        CellNumFmt.PERCENT -> percent.format(d * 100) + "%"
        CellNumFmt.DATE -> FormulaEngine.dateParts(if (date1904()) d + 1462 else d).let { String.format(Locale.ROOT, "%02d/%02d/%04d", it[2], it[1], it[0]) }
        else -> general.format(d)
    }

    companion object {
        private val GAPS = Regex("\\s+")

        /**
         * Angka desimal dari berkas tanpa format: ditulis seperti di Excel dan di pratinjau, paling banyak 11 angka
         * ("99.98999999999999" → "99.99", "1.2340" → "1.234"). Ketikan bergaya lokal ("1.500") tampil apa adanya.
         */
        fun plain(raw: String): String {
            val a = raw[0]
            if (a !in '0'..'9' && a != '-') return raw
            var dot = 0
            for (ch in raw) when (ch) { '.' -> dot++; in '0'..'9', '-', '+', 'E' -> {}; else -> return raw }
            if (dot > 1 || (dot == 0 && raw.indexOf('E') < 0)) return raw
            val v = raw.toDoubleOrNull() ?: return raw
            return if (SheetNumber.parse(raw) == v) NumFmt.general(v) else raw
        }
    }
}
