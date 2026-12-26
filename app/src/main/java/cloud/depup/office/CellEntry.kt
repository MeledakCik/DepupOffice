package cloud.depup.office

/**
 * Ketikan → isi sel, dengan kebiasaan Excel: "Rp 15.000", "1.500.000", "12,5%", dan "25/12/2026" menjadi ANGKA dengan
 * format yang membuatnya tampil sama seperti diketik. Tanpa ini yang tersimpan hanya 15000 tanpa format, atau tanggal
 * yang sebenarnya teks (tidak bisa diurutkan & dihitung di Excel). Murni, diuji di CellEntryTest.
 */
object CellEntry {
    class Result(val text: String, val style: CellStyle)

    private val PERCENT = Regex("([+-]?[0-9][0-9.,\\u00A0 ]*)\\s*%")
    private val DATE = Regex("([0-9]{1,2})([/.-])([0-9]{1,2})\\2([0-9]{4}|[0-9]{2})(?:[ ,]+([0-9]{1,2}[:.][0-9]{2}(?:[:.][0-9]{2})?))?")
    private val ISO = Regex("([0-9]{4})-([0-9]{1,2})-([0-9]{1,2})(?:[ T]+([0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?))?")
    private val NAMED = Regex("([0-9]{1,2})[ -]([A-Za-z]{3,9})\\.?[ -]([0-9]{4})")
    private val TIME = Regex("([0-9]{1,2})[:.]([0-9]{2})(?:[:.]([0-9]{2}))?")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "mei,may", "jun", "jul", "agu,aug,ags", "sep", "okt,oct", "nov", "des,dec")

    /**
     * Isi & gaya yang disimpan untuk ketikan [raw] pada sel bergaya [st]; null = simpan apa adanya. [base] = selisih nomor
     * seri tanggal buku kerja ([FormulaEngine.Source.dateBase]).
     */
    fun settle(raw: String, st: CellStyle, currency: String, base: Int = 0): Result? {
        val t = raw.trim()
        if (t.isEmpty() || t[0] == '=' || t.length > 40 || t.none { it in '0'..'9' }) return null
        val plain = st.numFmt == CellNumFmt.GENERAL && st.fmt.isEmpty()

        // tanggal & jam
        if (plain || st.numFmt == CellNumFmt.DATE) {
            date(t)?.let { d -> return Result(num(d - base), if (plain) st.copy(numFmt = CellNumFmt.DATE) else st) }
            if (!plain) TIME.matchEntire(t)?.let { m -> time(m)?.let { return Result(num(it), st) } }
        }
        // persen: "12,5%" di mana saja; "15" di sel berformat persen berarti 15%
        PERCENT.matchEntire(t)?.let { m ->
            val d = SheetNumber.parse(m.groupValues[1].trim()) ?: return null
            if (!plain && st.numFmt != CellNumFmt.PERCENT) return null
            val dec = decimals(m.groupValues[1])
            return Result(num(scaled(d)), if (plain) st.copy(numFmt = CellNumFmt.PERCENT, fmt = if (dec == 0) "0%" else "0.00%") else st)
        }
        val d = SheetNumber.parse(t, currency) ?: return null
        if (st.numFmt == CellNumFmt.PERCENT) return if (kotlin.math.abs(d) >= 1) Result(num(scaled(d)), st) else null
        if (!plain) return null
        val money = t.trimStart('-', '+', ' ').let { it.isNotEmpty() && (it[0] !in '0'..'9' || it.last() !in '0'..'9') }
        val body = t.filter { it in '0'..'9' || it == '.' || it == ',' || it == ' ' }.trim('.', ',', ' ')
        val dec = decimals(body)
        if (money) {
            val sign = SIGNS.firstOrNull { t.contains(it.first, true) }?.second ?: currency
            // simbol yang sama dengan setelan memakai format "Mata uang" biasa; selain itu kodenya ditulis lengkap
            return Result(num(d), if (sign == currency && dec == 0) st.copy(numFmt = CellNumFmt.CURRENCY) else st.copy(numFmt = CellNumFmt.CURRENCY, fmt = "\"$sign\" #,##0" + if (dec > 0) ".00" else ""))
        }
        // pemisah ribuan ikut menjadi format ("1.500.000" tidak berubah menjadi 1500000)
        val grouped = body.count { it == '.' || it == ',' || it == ' ' } > (if (dec > 0) 1 else 0)
        return if (grouped) Result(num(d), st.copy(numFmt = if (dec > 0) CellNumFmt.NUMBER else CellNumFmt.THOUSANDS)) else null
    }

    private val SIGNS = listOf("rp" to "Rp", "idr" to "Rp", "$" to "$", "€" to "€")

    /** Banyaknya angka di belakang koma menurut cara [SheetNumber] membacanya. */
    private fun decimals(s: String): Int {
        val v = SheetNumber.parse(s) ?: return 0
        val at = maxOf(s.lastIndexOf('.'), s.lastIndexOf(',')); if (at < 0) return 0
        val whole = s.filter { it in '0'..'9' }.toDoubleOrNull() ?: return 0       // tanpa pemisah nilainya sama = pemisah ribuan
        return if (whole == kotlin.math.abs(v) && whole != 0.0) 0 else s.length - at - 1
    }
    /** Persen → pecahan tanpa galat pembulatan biner (12,3% = 0.123). */
    private fun scaled(d: Double) = java.math.BigDecimal(SheetNumber.file(d)).movePointLeft(2).toDouble()
    private fun num(d: Double) = SheetNumber.text(SheetNumber.file(d))

    private fun date(t: String): Double? {
        DATE.matchEntire(t)?.let { m ->
            // "1.234.56" & sejenisnya bukan tanggal: titik hanya diterima dengan tahun empat angka
            if (m.groupValues[2] == "." && m.groupValues[4].length != 4) return null
            return at(year(m.groupValues[4]), m.groupValues[3].toInt(), m.groupValues[1].toInt(), m.groupValues[5])
        }
        ISO.matchEntire(t)?.let { m -> return at(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4]) }
        NAMED.matchEntire(t)?.let { m ->
            val n = m.groupValues[2].lowercase(); val k = MONTHS.indexOfFirst { names -> names.split(',').any { n.startsWith(it) } }
            return if (k < 0) null else at(m.groupValues[3].toInt(), k + 1, m.groupValues[1].toInt(), "")
        }
        return null
    }
    /**
     * Angka dari teks tanggal, jam, atau persen di dalam rumus ("25/12/2026", "08:15", "12,5%"); null = bukan. [base] =
     * selisih nomor seri tanggal buku kerja.
     */
    fun serialOf(text: String, base: Int = 0): Double? {
        val t = text.trim(); if (t.isEmpty() || t.length > 40 || t.none { it in '0'..'9' }) return null
        date(t)?.let { return it - base }
        if (':' in t) TIME.matchEntire(t)?.let { m -> return time(m) }
        PERCENT.matchEntire(t)?.let { m -> return SheetNumber.parse(m.groupValues[1].trim())?.let { scaled(it) } }
        return null
    }

    /** Tahun dua angka seperti Excel: 00–29 = 2000-an, 30–99 = 1900-an. */
    private fun year(s: String): Int = s.toInt().let { if (s.length == 4) it else if (it < 30) 2000 + it else 1900 + it }

    private fun at(y: Int, m: Int, d: Int, time: String): Double? {
        if (y !in 1901..9999 || m !in 1..12 || d !in 1..31) return null
        val s = FormulaEngine.serial(y, m, d)
        if (FormulaEngine.dateParts(s).let { it[0] != y || it[1] != m || it[2] != d }) return null      // 31/02
        return if (time.isEmpty()) s else s + (TIME.matchEntire(time)?.let { time(it) } ?: return null)
    }
    private fun time(m: MatchResult): Double? {
        val h = m.groupValues[1].toInt(); val i = m.groupValues[2].toInt(); val s = m.groupValues[3].ifEmpty { "0" }.toInt()
        return if (h > 23 || i > 59 || s > 59) null else (h * 3600 + i * 60 + s) / 86400.0
    }

    /**
     * Isi sel untuk kotak rumus: tanggal & persen ditulis seperti saat diketik ("25/12/2026", "12.5%"), bukan nomor seri
     * atau pecahannya. Selain itu apa adanya.
     */
    fun edit(cell: SheetCell?, base: Int = 0): String {
        val t = cell?.valStr ?: return ""
        val f = cell.style.numFmt
        if (t.isEmpty() || t[0] == '=' || cell.kept != null || (f != CellNumFmt.DATE && f != CellNumFmt.PERCENT)) return t
        val d = SheetNumber.parse(t) ?: return t
        if (f == CellNumFmt.PERCENT) return java.math.BigDecimal(SheetNumber.file(d)).movePointRight(2).stripTrailingZeros().toPlainString() + "%"
        if (d < 0 || d > 2_958_465) return t
        val day = kotlin.math.floor(d); val sec = Math.round((d - day) * 86400)
        val clock = if (sec == 0L || sec >= 86400) "" else String.format(java.util.Locale.ROOT, if (sec % 60 == 0L) "%02d:%02d" else "%02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
        if (day == 0.0 && base == 0) return clock.ifEmpty { t }
        val p = FormulaEngine.dateParts(day + base)
        return String.format(java.util.Locale.ROOT, "%02d/%02d/%04d", p[2], p[1], p[0]) + if (clock.isEmpty()) "" else " $clock"
    }
}
