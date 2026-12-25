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
class BookEngine(
    private val sheets: () -> List<SheetData>, private val currency: () -> String = { "Rp" }, private val names: () -> Set<String> = { emptySet() }, private val date1904: () -> Boolean = { false }
) {
    private val engines = HashMap<SheetData, FormulaEngine>()

    fun of(s: SheetData): FormulaEngine = engines.getOrPut(s) {
        FormulaEngine(object : FormulaEngine.Source {
            override fun raw(r: Int, c: Int) = s.cell(r, c)?.valStr
            override fun rowCount() = s.rows.size
            override fun colCount() = s.cols
            override fun number(text: String) = SheetNumber.parse(text, currency())
            override fun stored(r: Int, c: Int) = s.cell(r, c)?.kept?.let { FormulaEngine.Stored(it.value) }
            override fun sheet(name: String) = sheets().firstOrNull { it.name.equals(name, true) }?.let { of(it) }
            override fun hasName(name: String) = name.lowercase() in names()
            override fun dateBase() = if (date1904()) 1462 else 0
        })
    }

    fun value(s: SheetData, r: Int, c: Int): Any? = of(s).value(r, c)

    /** Isi berubah: semua nilai terhitung dibuang. */
    fun clear() { for (e in engines.values) e.clear() }

    // ---------- teks tampilan ----------

    private val id = Locale("id", "ID")
    private fun nf(min: Int, max: Int) = NumberFormat.getNumberInstance(id).apply { minimumFractionDigits = min; maximumFractionDigits = max }
    private val general = nf(0, 6); private val two = nf(2, 2); private val zero = nf(0, 0); private val percent = nf(0, 2)

    /** Teks sel seperti di layar: rumus dihitung, format angka diterapkan. */
    fun text(s: SheetData, r: Int, c: Int): String {
        val cell = s.cell(r, c) ?: return ""
        val raw = cell.valStr
        if (raw.isEmpty()) return ""
        val isF = raw.length > 1 && raw[0] == '='
        val fmt = cell.style.numFmt; val code = cell.style.fmt
        if (cell.kept?.kind == FxKeep.TEXT) return raw
        if (!isF && fmt == CellNumFmt.GENERAL && code.isEmpty()) return plain(raw)
        return when (val v = value(s, r, c)) {
            null -> ""
            // kode format asli berkas: mesin format yang sama dengan pratinjau
            is Double -> if (code.isNotEmpty()) (try { NumFmt.format(v, code, date1904()).first } catch (_: Exception) { number(v, fmt) }) else number(v, fmt)
            is Boolean -> if (v) "TRUE" else "FALSE"
            else -> v.toString()
        }
    }

    fun number(d: Double, fmt: Int): String = when (fmt) {
        CellNumFmt.NUMBER -> two.format(d)
        CellNumFmt.THOUSANDS -> zero.format(d)
        CellNumFmt.CURRENCY -> (if (d < 0) "-" else "") + currency() + " " + (if (d % 1.0 != 0.0) two else zero).format(kotlin.math.abs(d))
        CellNumFmt.PERCENT -> percent.format(d * 100) + "%"
        CellNumFmt.DATE -> FormulaEngine.dateParts(if (date1904()) d + 1462 else d).let { String.format(Locale.ROOT, "%02d/%02d/%04d", it[2], it[1], it[0]) }
        else -> general.format(d)
    }

    companion object {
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
