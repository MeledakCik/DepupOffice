package cloud.depup.office

import java.util.BitSet
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * Bekukan baris/kolom & saring data — murni (tanpa Android), diuji JVM di SheetFilterTest. Keduanya memakai koordinat
 * lembar sekarang dan bergeser bersama sisip/hapus baris & kolom ([SheetOps]).
 */

/**
 * [rows] baris dan [cols] kolom pertama tetap di tempat saat lembar digulir. [top]/[left] bukan 0 hanya bila di Excel
 * lembarnya sudah digulir saat dibekukan: bagian di atas/kirinya tidak terjangkau selama bekuannya terpasang.
 */
data class Freeze(val rows: Int = 0, val cols: Int = 0, val top: Int = 0, val left: Int = 0) {
    val none get() = rows == 0 && cols == 0
    /** Baris/kolom pertama yang bisa digulir. */
    val row get() = if (rows == 0) 0 else top + rows
    val col get() = if (cols == 0) 0 else left + cols

    /** Baris/kolom disisipkan ([n] > 0) atau dihapus di [at]: sisipan di antara yang beku ikut beku, seperti di Excel. */
    fun shifted(rowAxis: Boolean, at: Int, n: Int): Freeze {
        val a = if (rowAxis) top else left; val k = if (rowAxis) rows else cols
        if (k == 0) return this
        val (na, nk) = if (n > 0) (if (a > 0 && at <= a) a + n to k else if (at < a + k) a to k + n else a to k) else {
            val z = at - n
            fun cut(x: Int, y: Int) = (minOf(z, y) - maxOf(at, x)).coerceAtLeast(0)
            a - cut(0, a) to k - cut(a, a + k)
        }
        return if (nk <= 0) (if (rowAxis) copy(rows = 0, top = 0) else copy(cols = 0, left = 0)) else if (rowAxis) copy(rows = nk, top = na) else copy(cols = nk, left = na)
    }

    companion object { val NONE = Freeze() }
}

/** Satu syarat: operator Excel + pembandingnya ("*teks*" = berisi, "teks*" = diawali). */
data class FilterCond(val op: String, val value: String) {
    companion object { const val EQ = "equal"; const val NE = "notEqual"; const val GT = "greaterThan"; const val GE = "greaterThanOrEqual"; const val LT = "lessThan"; const val LE = "lessThanOrEqual" }
}

/** Kelompok tanggal yang dicentang: setahun ([month] = 0), sebulan ([day] = 0), atau sehari. */
data class FilterDate(val year: Int, val month: Int = 0, val day: Int = 0) {
    fun has(y: Int, m: Int, d: Int) = y == year && (month == 0 || m == month && (day == 0 || d == day))
}

/** Aturan saringan satu kolom, dengan jenis yang sama seperti di Excel. */
sealed class FilterRule {
    /** Hanya nilai yang dicentang: teks seperti tampil di sel, sel kosong, dan kelompok tanggal. */
    data class Values(val texts: Set<String>, val blank: Boolean = false, val dates: Set<FilterDate> = emptySet()) : FilterRule()
    data class Custom(val a: FilterCond, val b: FilterCond? = null, val and: Boolean = true) : FilterRule()
    /** [n] teratas/terbawah, atau [n] persen. */
    data class Top(val top: Boolean, val percent: Boolean, val n: Int) : FilterRule()
    /** Di atas/bawah rata-rata & rentang waktu relatif ("thisMonth", "aboveAverage", …). */
    data class Dynamic(val type: String) : FilterRule()
    /** Warna isi, atau warna teks bila [font]; 0 = tanpa warna. */
    data class Color(val rgb: Int, val font: Boolean) : FilterRule()
    /** Jenis yang tidak bisa disunting di sini (ikon): aturan dan hasilnya dari Excel dipertahankan. */
    data class Foreign(val xml: String) : FilterRule()
}

/**
 * Saringan di judul tabel. [at] termasuk baris judulnya. [rules] menurut urutan kolom di dalam [at]. [table] = nama Tabel
 * Excel pemiliknya (rentangnya mengikuti tabel itu); null = saringan lembar, paling banyak satu per lembar. [plain] = kolom
 * yang tombolnya disembunyikan. [sort] = kolom yang terakhir diurutkan lewat saringan ini dan arahnya (true = menurun).
 */
data class SheetFilter(val at: CellRange, val rules: Map<Int, FilterRule> = emptyMap(), val table: String? = null, val plain: Set<Int> = emptySet(), val sort: Pair<Int, Boolean>? = null) {
    val active get() = rules.isNotEmpty()
    fun with(col: Int, r: FilterRule?) = copy(rules = if (r == null) rules - col else rules + (col to r))

    /** null = baris judulnya terhapus. */
    fun shifted(rowAxis: Boolean, at: Int, n: Int): SheetFilter? {
        val m = if (n > 0) LineMap.IDENTITY.insert(at, n) else LineMap.IDENTITY.delete(at, -n)
        val g = this.at
        if (rowAxis) {
            if (m.toNew(g.top) < 0) return null
            val r = m.range(g.top, g.bottom, FormulaRefs.MAX_ROWS) ?: return null
            return copy(at = CellRange(r[0], g.left, r[1], g.right))
        }
        val c = m.range(g.left, g.right, FormulaRefs.MAX_COLS) ?: return null
        fun col(k: Int): Int = m.toNew(g.left + k).let { if (it < 0) -1 else it - c[0] }
        return copy(at = CellRange(g.top, c[0], g.bottom, c[1]), rules = rules.mapNotNull { (k, r) -> col(k).let { if (it < 0) null else it to r } }.toMap(), plain = plain.mapNotNullTo(HashSet()) { k -> col(k).takeIf { it >= 0 } },
            sort = sort?.let { (k, d) -> col(k).let { if (it < 0) null else it to d } })
    }
}

/** Satu baris di daftar nilai saringan. [kids] = bulan / hari di dalamnya (kolom tanggal). */
class FilterItem(val label: String, val count: Int, val kind: Int, val texts: Set<String> = emptySet(), val date: FilterDate? = null, val kids: List<FilterItem> = emptyList(), val rgb: Int = 0) {
    companion object { const val NUMBER = 0; const val TEXT = 1; const val OTHER = 2; const val DATE = 3; const val BLANK = 4 }
    val leaves: Int get() = if (kids.isEmpty()) 1 else kids.sumOf { it.leaves }
}

object SheetFilters {
    /** Jenis isi kolom terbanyak: menentukan syarat yang ditawarkan. */
    const val TEXT = 0; const val NUMBER = 1; const val DATE = 2

    /** Rentang [f] sekarang, termasuk judul; tanpa baris jumlah tabel. null = tabelnya sudah tidak ada. */
    fun range(s: SheetData, f: SheetFilter): CellRange? {
        if (f.table == null) return f.at.takeIf { it.top < s.rows.size }
        val t = s.liveTables().firstOrNull { it.t.name == f.table } ?: return null
        val bottom = if (t.t.endless) s.rows.size - 1 else t.at.bottom - t.t.total
        return if (t.t.header == 0 || bottom < t.at.top) null else CellRange(t.at.top, t.at.left, bottom, t.at.right)
    }

    /** Baris terisi yang menyambung di bawah saringan lembar ikut disaring, seperti "Terapkan Ulang" di Excel. */
    fun extended(s: SheetData, f: SheetFilter): SheetFilter {
        if (f.table != null) return f
        var b = f.at.bottom; while (b + 1 < s.rows.size && filled(s, b + 1, f.at.left, f.at.right) && s.tableAt(b + 1, f.at.left) == null) b++
        return if (b == f.at.bottom) f else f.copy(at = CellRange(f.at.top, f.at.left, b, f.at.right))
    }

    private fun filled(s: SheetData, r: Int, a: Int, b: Int): Boolean { val row = s.rows.getOrNull(r) ?: return false; for (c in maxOf(a, 0)..minOf(b, row.size - 1)) if (row[c].valStr.isNotEmpty()) return true; return false }

    /** Kelompok sel terisi yang menyambung di sekitar (r, c) — tabel yang dimaksud saat satu sel dipilih. null = tidak ada. */
    fun region(s: SheetData, r: Int, c: Int): CellRange? {
        var t = r; var b = r; var l = c; var g = c
        fun col(k: Int): Boolean { if (k < 0 || k >= s.cols) return false; for (i in maxOf(0, t - 1)..minOf(s.rows.size - 1, b + 1)) if (s.cell(i, k)?.valStr?.isNotEmpty() == true) return true; return false }
        while (true) {
            var ch = false
            while (t > 0 && filled(s, t - 1, l - 1, g + 1)) { t--; ch = true }
            while (b + 1 < s.rows.size && filled(s, b + 1, l - 1, g + 1)) { b++; ch = true }
            while (col(l - 1)) { l--; ch = true }
            while (col(g + 1)) { g++; ch = true }
            if (!ch) break
        }
        while (t < b && !filled(s, t, l, g)) t++; while (b > t && !filled(s, b, l, g)) b--
        while (l < g && (t..b).none { s.cell(it, l)?.valStr?.isNotEmpty() == true }) l++; while (g > l && (t..b).none { s.cell(it, g)?.valStr?.isNotEmpty() == true }) g--
        return CellRange(t, l, b, g).takeIf { it.rows > 1 }
    }

    // ---------- mencocokkan ----------

    /** Hari ini sebagai nomor seri (hitungan 1900). */
    fun today(): Double = Calendar.getInstance().let { FormulaEngine.serial(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH)) }

    /** Tanggal pada sel (r, c) sebagai nomor seri hitungan 1900; null = bukan tanggal. */
    private fun date(s: SheetData, en: BookEngine, r: Int, c: Int, v: Any?): Double? {
        val st = s.cell(r, c)?.style ?: return null
        return if (v is Double && st.numFmt == CellNumFmt.DATE && v >= 0 && v < 2958466) v + en.dateBase else null
    }

    /** Baris data [f] yang TIDAK lolos semua aturannya; [skip] = abaikan aturan kolom itu. */
    fun hidden(s: SheetData, en: BookEngine, f: SheetFilter, today: Double = today(), skip: Int = -1): BitSet {
        val out = BitSet(); val g = range(s, f) ?: return out
        for ((k, rule) in f.rules) {
            if (k == skip || k !in 0 until g.cols) continue
            if (rule is FilterRule.Foreign) { s.rowH.veil?.let { v -> for (r in g.top + 1..g.bottom) if (v[r]) out.set(r) }; continue }
            val ok = test(s, en, g, g.left + k, rule, today)
            for (r in g.top + 1..g.bottom) if (!out[r] && !ok(r)) out.set(r)
        }
        return out
    }

    private fun test(s: SheetData, en: BookEngine, g: CellRange, c: Int, rule: FilterRule, today: Double): (Int) -> Boolean = when (rule) {
        is FilterRule.Values -> {
            val texts = rule.texts.mapTo(HashSet()) { it.trim().lowercase() }
            // angka di berkas ditulis menurut bahasa Excel pembuatnya ("1,000" / "1.000"): dicocokkan juga nilainya
            val nums = rule.texts.mapNotNullTo(HashSet()) { t -> SheetNumber.parse(t)?.let { FxMath.clean(it) } ?: CellEntry.serialOf(t)?.takeIf { '%' in t }?.let { FxMath.clean(it) } };
            { r ->
                val v = en.value(s, r, c); val t = en.text(s, r, c)
                if (t.isBlank()) rule.blank
                else {
                    val d = if (rule.dates.isEmpty()) null else date(s, en, r, c, v)
                    (d != null && FormulaEngine.dateParts(d).let { p -> rule.dates.any { it.has(p[0], p[1], p[2]) } }) || t.trim().lowercase() in texts || (v is Double && nums.isNotEmpty() && FxMath.clean(v) in nums)
                }
            }
        }
        is FilterRule.Custom -> { val a = cond(s, en, c, rule.a); val b = rule.b?.let { cond(s, en, c, it) }; { r -> if (b == null) a(r) else if (rule.and) a(r) && b(r) else a(r) || b(r) } }
        is FilterRule.Top -> {
            val d = numbers(s, en, g, c); d.sort()
            if (d.isEmpty()) { { _ -> false } } else {
                val k = (if (rule.percent) floor(d.size * rule.n / 100.0).toInt() else rule.n).coerceIn(1, d.size)
                val cut = if (rule.top) d[d.size - k] else d[k - 1];
                { r -> (en.value(s, r, c) as? Double)?.let { if (rule.top) it >= cut else it <= cut } == true }
            }
        }
        is FilterRule.Dynamic -> if (rule.type == "aboveAverage" || rule.type == "belowAverage") {
            val d = numbers(s, en, g, c); val m = if (d.isEmpty()) 0.0 else d.sum() / d.size; val up = rule.type == "aboveAverage";
            { r -> (en.value(s, r, c) as? Double)?.let { if (up) it > m else it < m } == true }
        } else { val span = period(rule.type, today); { r -> (en.value(s, r, c) as? Double)?.let { v -> (v + en.dateBase).let { d -> span(d) } } == true } }
        is FilterRule.Color -> { r -> color(s, r, c, rule.font) == rule.rgb and 0xFFFFFF or (if (rule.rgb == 0) 0 else 0xFF shl 24) }
        is FilterRule.Foreign -> { _ -> true }
    }

    fun color(s: SheetData, r: Int, c: Int, font: Boolean): Int = s.look(r, c).let { if (font) it.color else it.fill }.let { if (it == 0) 0 else it or (0xFF shl 24) }

    private fun numbers(s: SheetData, en: BookEngine, g: CellRange, c: Int): DoubleArray { val d = Dbl(); for (r in g.top + 1..g.bottom) (en.value(s, r, c) as? Double)?.let { d.add(it) }; return d.done() }

    private fun cond(s: SheetData, en: BookEngine, c: Int, q: FilterCond): (Int) -> Boolean {
        val n = SheetNumber.parse(q.value) ?: q.value.toDoubleOrNull() ?: CellEntry.serialOf(q.value, en.dateBase)
        val wild = q.value.any { it == '*' || it == '?' }
        val like = FxArgs.like(q.value)
        fun same(r: Int): Boolean {
            val v = en.value(s, r, c); val t = en.text(s, r, c)
            if (q.value.isBlank()) return t.isBlank()
            if (n != null && !wild && v is Double) return abs(v - n) <= 1e-9 * maxOf(1.0, abs(n))
            return like(t) || (v is Double && wild && like(SheetNumber.file(v)))
        }
        return when (q.op) {
            FilterCond.EQ -> { r -> same(r) }
            FilterCond.NE -> { r -> !same(r) }
            else -> { r ->
                val v = en.value(s, r, c)
                val k = if (n != null) (v as? Double)?.let { if (abs(it - n) <= 1e-9 * maxOf(1.0, abs(n))) 0 else it.compareTo(n) } else (v as? String)?.compareTo(q.value, true)
                k != null && when (q.op) { FilterCond.GT -> k > 0; FilterCond.GE -> k >= 0; FilterCond.LT -> k < 0; else -> k <= 0 }
            }
        }
    }

    private fun period(type: String, today: Double): (Double) -> Boolean {
        span(type, today)?.let { (a, b) -> return { it >= a && it < b } }
        val k = type.drop(1).toIntOrNull()
        return if (type.startsWith("M") && k in 1..12) { d -> FormulaEngine.dateParts(d)[1] == k }
            else if (type.startsWith("Q") && k in 1..4) { d -> (FormulaEngine.dateParts(d)[1] - 1) / 3 + 1 == k }
            else { _ -> true }
    }
    /** Awal & akhir (tidak termasuk) rentang waktu relatif terhadap hari ini. Minggu dimulai hari Minggu, seperti di Excel. */
    private fun span(type: String, today: Double): Pair<Double, Double>? {
        val p = FormulaEngine.dateParts(today); val y = p[0]; val m = p[1]; val q = (m - 1) / 3
        fun days(a: Double, b: Double) = a to b
        fun months(from: Int, n: Int) = days(FormulaEngine.serial(y, from, 1), FormulaEngine.serial(y, from + n, 1))
        val week = today - ((today - 1) % 7)       // Minggu pada pekan ini
        return when (type) {
            "today" -> days(today, today + 1); "yesterday" -> days(today - 1, today); "tomorrow" -> days(today + 1, today + 2)
            "thisWeek" -> days(week, week + 7); "lastWeek" -> days(week - 7, week); "nextWeek" -> days(week + 7, week + 14)
            "thisMonth" -> months(m, 1); "lastMonth" -> months(m - 1, 1); "nextMonth" -> months(m + 1, 1)
            "thisQuarter" -> months(q * 3 + 1, 3); "lastQuarter" -> months(q * 3 - 2, 3); "nextQuarter" -> months(q * 3 + 4, 3)
            "thisYear" -> months(1, 12); "lastYear" -> months(-11, 12); "nextYear" -> months(13, 12)
            "yearToDate" -> days(FormulaEngine.serial(y, 1, 1), today + 1)
            else -> null
        }
    }

    /** Angka batas yang ikut ditulis ke berkas: ambang "10 teratas", rata-rata, atau awal & akhir rentang waktu. */
    fun bounds(s: SheetData, en: BookEngine, f: SheetFilter, k: Int, today: Double = today()): DoubleArray? {
        val g = range(s, f) ?: return null
        return when (val r = f.rules[k]) {
            is FilterRule.Top -> numbers(s, en, g, g.left + k).also { it.sort() }.let { d -> if (d.isEmpty()) null else { val n = (if (r.percent) floor(d.size * r.n / 100.0).toInt() else r.n).coerceIn(1, d.size); doubleArrayOf(if (r.top) d[d.size - n] else d[n - 1]) } }
            is FilterRule.Dynamic -> if (r.type.endsWith("Average")) numbers(s, en, g, g.left + k).let { d -> if (d.isEmpty()) null else doubleArrayOf(d.sum() / d.size) } else span(r.type, today)?.let { (a, b) -> doubleArrayOf(a - en.dateBase, b - en.dateBase) }
            else -> null
        }
    }

    // ---------- menerapkan ----------

    /** Hitung ulang baris yang disembunyikan semua saringan lembar ini. true = ada yang berubah. */
    fun apply(s: SheetData, en: BookEngine, today: Double = today()): Boolean {
        val v = BitSet(); for (f in s.filters) if (f.active) v.or(hidden(s, en, f, today))
        val was = s.rowH.veil ?: BitSet()
        if (v == was) return false
        s.rowH.veil = v; return true
    }

    /** Banyaknya baris data & yang tampak pada [f]. */
    fun tally(s: SheetData, f: SheetFilter): Pair<Int, Int> { val g = range(s, f) ?: return 0 to 0; val v = s.rowH.veil ?: return (g.rows - 1) to (g.rows - 1); var n = 0; for (r in g.top + 1..g.bottom) if (!v[r]) n++; return n to (g.rows - 1) }

    /** Saringan yang tombolnya ada di sel (r, c) beserta urutan kolomnya; null = bukan sel judul saringan. */
    fun buttonAt(s: SheetData, r: Int, c: Int): Pair<SheetFilter, Int>? {
        for (f in s.filters) { val g = range(s, f) ?: continue; if (r == g.top && c in g.left..g.right && c - g.left !in f.plain) return f to c - g.left }
        return null
    }
    /** Saringan yang rentangnya memuat sel ini. */
    fun at(s: SheetData, r: Int, c: Int): SheetFilter? = s.filters.firstOrNull { f -> range(s, f)?.contains(r, c) == true }

    // ---------- daftar nilai ----------

    /** Isi kolom [k] yang bisa dicentang: angka, teks, tanggal per tahun/bulan/hari, lalu kosong. Mengikuti aturan kolom lain. */
    class Listing(val items: List<FilterItem>, val kind: Int, val rows: Int, val fills: List<FilterItem>, val fonts: List<FilterItem>)

    fun list(s: SheetData, en: BookEngine, f: SheetFilter, k: Int, today: Double = today(), stop: () -> Boolean = { false }): Listing {
        val g = range(s, f) ?: return Listing(emptyList(), TEXT, 0, emptyList(), emptyList())
        val c = g.left + k; val gone = hidden(s, en, f, today, k)
        class Bag(val label: String, val v: Any?) { var n = 0 }
        val texts = LinkedHashMap<String, Bag>(); val days = java.util.TreeMap<Int, IntArray>(); var blank = 0; var rows = 0; var num = 0; var txt = 0
        val fills = LinkedHashMap<Int, Int>(); val fonts = LinkedHashMap<Int, Int>()
        for (r in g.top + 1..g.bottom) {
            if (gone[r]) continue
            if (r and 1023 == 0 && stop()) break
            rows++
            color(s, r, c, false).let { fills[it] = (fills[it] ?: 0) + 1 }; color(s, r, c, true).let { fonts[it] = (fonts[it] ?: 0) + 1 }
            val t = en.text(s, r, c); if (t.isBlank()) { blank++; continue }
            val v = en.value(s, r, c); val d = date(s, en, r, c, v)
            if (d != null) { days.getOrPut(floor(d).toInt()) { IntArray(1) }[0]++; continue }
            if (v is Double) num++ else txt++
            texts.getOrPut(t.trim().lowercase()) { Bag(t.trim(), v) }.n++
        }
        val list = ArrayList<FilterItem>()
        // tahun terbaru dulu, bulan & hari berurutan
        val years = days.entries.groupBy { FormulaEngine.dateParts(it.key.toDouble())[0] }
        for (y in years.keys.sortedDescending()) {
            val ms = years[y]!!.groupBy { FormulaEngine.dateParts(it.key.toDouble())[1] }.toSortedMap().map { (m, ds) ->
                val kids = ds.map { (d, n) -> val q = FormulaEngine.dateParts(d.toDouble())[2]; FilterItem("$q ${MONTHS[m - 1]}", n[0], FilterItem.DATE, date = FilterDate(y, m, q)) }
                FilterItem(MONTHS[m - 1], kids.sumOf { it.count }, FilterItem.DATE, date = FilterDate(y, m), kids = kids)
            }
            list.add(FilterItem(y.toString(), ms.sumOf { it.count }, FilterItem.DATE, date = FilterDate(y), kids = ms))
        }
        fun rank(v: Any?) = when (v) { is Double -> 0; is String -> 1; else -> 2 }
        for (b in texts.values.sortedWith { a, b -> rank(a.v).compareTo(rank(b.v)).let { if (it != 0) it else if (a.v is Double && b.v is Double) a.v.compareTo(b.v) else a.label.compareTo(b.label, true) } })
            list.add(FilterItem(b.label, b.n, when (b.v) { is Double -> FilterItem.NUMBER; is String -> FilterItem.TEXT; else -> FilterItem.OTHER }, setOf(b.label)))
        if (blank > 0) list.add(FilterItem("(Kosong)", blank, FilterItem.BLANK))
        val dn = days.values.sumOf { it[0] }
        fun paints(m: Map<Int, Int>) = if (m.keys.none { it != 0 }) emptyList() else m.entries.sortedWith(compareBy({ it.key == 0 }, { -it.value })).map { (c2, n) -> FilterItem(if (c2 == 0) "Tanpa warna" else String.format(Locale.ROOT, "#%06X", c2 and 0xFFFFFF), n, FilterItem.OTHER, rgb = c2) }
        return Listing(list, if (dn > 0 && dn >= num && dn >= txt) DATE else if (num > txt) NUMBER else TEXT, rows, paints(fills), paints(fonts))
    }
    val MONTHS = listOf("Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli", "Agustus", "September", "Oktober", "November", "Desember")

    /** Ujung-ujung daftar (tanpa anak) secara berurutan. */
    fun leaves(items: List<FilterItem>): List<FilterItem> { val out = ArrayList<FilterItem>(); fun go(x: FilterItem) { if (x.kids.isEmpty()) out.add(x) else x.kids.forEach { go(it) } }; items.forEach { go(it) }; return out }

    /** Ujung daftar yang tercentang menurut aturan [rule]; null = aturan itu bukan daftar nilai. */
    fun checked(items: List<FilterItem>, rule: FilterRule?): Set<FilterItem>? {
        val all = leaves(items); if (rule == null) return all.toHashSet()
        if (rule !is FilterRule.Values) return null
        val texts = rule.texts.mapTo(HashSet()) { it.trim().lowercase() }; val nums = rule.texts.mapNotNullTo(HashSet()) { SheetNumber.parse(it)?.let { n -> FxMath.clean(n) } }
        return all.filterTo(HashSet()) { x -> when {
            x.kind == FilterItem.BLANK -> rule.blank
            x.date != null -> rule.dates.any { it.has(x.date.year, x.date.month, x.date.day) }
            else -> x.label.lowercase() in texts || (x.kind == FilterItem.NUMBER && SheetNumber.parse(x.label)?.let { FxMath.clean(it) in nums } == true)
        } }
    }

    /** Aturan untuk centang [on]; null = semuanya tercentang (tidak perlu disaring). */
    fun rule(items: List<FilterItem>, on: Set<FilterItem>): FilterRule.Values? {
        val all = leaves(items); if (all.all { it in on }) return null
        val dates = HashSet<FilterDate>()
        /** Kelompok yang tercentang penuh ditulis sekaligus. */
        fun go(x: FilterItem) { if (x.date == null) return; val l = leaves(listOf(x)); if (l.all { it in on }) dates.add(x.date) else x.kids.forEach { go(it) } }
        items.forEach { go(it) }
        return FilterRule.Values(all.filter { it in on && it.date == null && it.kind != FilterItem.BLANK }.mapTo(LinkedHashSet()) { it.label }, all.any { it.kind == FilterItem.BLANK && it in on }, dates)
    }

    /** Penjelasan singkat aturan, mis. "3 nilai", "lebih dari 100", "10 teratas". */
    fun describe(rule: FilterRule): String = when (rule) {
        is FilterRule.Values -> (rule.texts.size + rule.dates.size + (if (rule.blank) 1 else 0)).let { n -> if (n == 1) (rule.texts.firstOrNull() ?: if (rule.blank) "(Kosong)" else rule.dates.first().let { d -> listOfNotNull(if (d.day > 0) d.day.toString() else null, if (d.month > 0) MONTHS[d.month - 1] else null, d.year.toString()).joinToString(" ") }) else "$n nilai" }
        is FilterRule.Custom -> say(rule.a) + (rule.b?.let { (if (rule.and) " dan " else " atau ") + say(it) } ?: "")
        is FilterRule.Top -> "${rule.n}${if (rule.percent) "%" else ""} ${if (rule.top) "teratas" else "terbawah"}"
        is FilterRule.Dynamic -> PERIODS.firstOrNull { it.first == rule.type }?.second?.lowercase() ?: when { rule.type == "aboveAverage" -> "di atas rata-rata"; rule.type == "belowAverage" -> "di bawah rata-rata"; rule.type.startsWith("M") -> "bulan " + MONTHS.getOrElse((rule.type.drop(1).toIntOrNull() ?: 1) - 1) { "" }; rule.type.startsWith("Q") -> "triwulan ${rule.type.drop(1)}"; else -> "rentang waktu" }
        is FilterRule.Color -> if (rule.font) "warna teks" else "warna isi"
        is FilterRule.Foreign -> "aturan dari Excel"
    }
    private fun say(c: FilterCond): String {
        val v = c.value; val core = v.trim('*')
        return when {
            c.op == FilterCond.EQ && v.length > 1 && v.startsWith("*") && v.endsWith("*") -> "berisi “$core”"; c.op == FilterCond.NE && v.length > 1 && v.startsWith("*") && v.endsWith("*") -> "tidak berisi “$core”"
            c.op == FilterCond.EQ && v.length > 1 && v.endsWith("*") -> "diawali “$core”"; c.op == FilterCond.EQ && v.length > 1 && v.startsWith("*") -> "diakhiri “$core”"
            else -> when (c.op) { FilterCond.EQ -> if (v.isBlank()) "kosong" else "sama dengan"; FilterCond.NE -> if (v.isBlank()) "tidak kosong" else "bukan"; FilterCond.GT -> "lebih dari"; FilterCond.GE -> "paling sedikit"; FilterCond.LT -> "kurang dari"; else -> "paling banyak" } + (if (v.isBlank()) "" else " $v")
        }
    }
    val PERIODS = listOf("today" to "Hari ini", "yesterday" to "Kemarin", "tomorrow" to "Besok", "thisWeek" to "Minggu ini", "lastWeek" to "Minggu lalu", "nextWeek" to "Minggu depan", "thisMonth" to "Bulan ini", "lastMonth" to "Bulan lalu", "nextMonth" to "Bulan depan",
        "thisQuarter" to "Triwulan ini", "lastQuarter" to "Triwulan lalu", "thisYear" to "Tahun ini", "lastYear" to "Tahun lalu", "yearToDate" to "Tahun ini sampai sekarang")

    // ---------- mengurutkan ----------

    /**
     * Urutan baru baris data [f] menurut kolom [k]: hanya baris yang tampak yang bertukar tempat (yang tersaring diam),
     * kosong selalu di akhir. Mengembalikan pasangan (letak, baris asalnya).
     */
    fun order(s: SheetData, en: BookEngine, g: CellRange, c: Int, desc: Boolean): List<Pair<Int, Int>> {
        val v = s.rowH.veil; val slots = (g.top + 1..g.bottom).filter { v?.get(it) != true }
        val keys = slots.map { it to en.value(s, it, c).let { x -> if (x is String && x.isBlank()) null else x } }
        fun rank(x: Any) = when (x) { is Double -> 0; is String -> 1; is Boolean -> 2; else -> 3 }
        val sorted = keys.sortedWith { a, b ->
            val x = a.second; val y = b.second
            if (x == null || y == null) (if (x == null && y == null) 0 else if (x == null) 1 else -1) else {
                val q = rank(x).compareTo(rank(y)).let { if (it != 0) it else if (x is Double) x.compareTo(y as Double) else if (x is String) x.compareTo(y as String, true) else if (x is Boolean) x.compareTo(y as Boolean) else 0 }
                if (desc) -q else q
            }
        }
        return slots.indices.map { slots[it] to sorted[it].first }
    }
}

/** Bentuk saringan & bekuan di dalam berkas .xlsx. */
internal object FilterXml {
    /** [color] = warna sebuah dxf: indeks → (isi, teks). */
    fun read(e: XmlEl, color: (Int) -> IntArray, table: String? = null): SheetFilter? {
        val at = e["ref"]?.let { CellRec.range(it) }?.norm() ?: return null
        val rules = LinkedHashMap<Int, FilterRule>(); val plain = HashSet<Int>()
        for (k in e.els) if (k.local == "filterColumn") {
            val i = k.int("colId") ?: continue
            if (k.on("hiddenButton") || k["showButton"].let { it == "0" || it == "false" }) plain.add(i)
            rule(k, color)?.let { rules[i] = it }
        }
        val sort = e.child("sortState")?.child("sortCondition")?.let { c -> c["ref"]?.let { CellRec.range(it) }?.let { r -> if (c["sortBy"] == null && r.left in at.left..at.right && r.cols == 1) r.left - at.left to c.on("descending") else null } }
        return SheetFilter(at, rules, table, plain, sort)
    }

    private fun rule(k: XmlEl, color: (Int) -> IntArray): FilterRule? {
        val x = k.els.firstOrNull { it.local != "extLst" } ?: return if (k.child("extLst") != null) FilterRule.Foreign(k.toString()) else null
        return when (x.local) {
            "filters" -> FilterRule.Values(x.els.filter { it.local == "filter" }.mapNotNullTo(LinkedHashSet()) { it["val"]?.let { v -> XlsxText.decode(v) } }, x.on("blank"),
                x.els.filter { it.local == "dateGroupItem" }.mapNotNullTo(LinkedHashSet()) { d -> d.int("year")?.let { y -> FilterDate(y, d.int("month") ?: 0, d.int("day") ?: 0) } })
            "customFilters" -> { val l = x.els.map { FilterCond(it["operator"] ?: FilterCond.EQ, XlsxText.decode(it["val"].orEmpty())) }; if (l.isEmpty()) null else FilterRule.Custom(l[0], l.getOrNull(1), l.size < 2 || x.on("and")) }
            "top10" -> FilterRule.Top(x["top"].let { it != "0" && it != "false" }, x.on("percent"), (x["val"]?.toDoubleOrNull() ?: 10.0).toInt())
            "dynamicFilter" -> x["type"]?.takeIf { it != "null" }?.let { FilterRule.Dynamic(it) }
            "colorFilter" -> { val font = x["cellColor"].let { it == "0" || it == "false" }; val d = x.int("dxfId")?.let { color(it) }; FilterRule.Color(d?.get(if (font) 1 else 0) ?: 0, font) }
            else -> FilterRule.Foreign(k.toString())
        }
    }

    /** [ref] = rentang sekarang; [dxf] = indeks dxf untuk sebuah warna; [cut] = ambang & batas untuk 10 teratas dan rentang waktu. */
    fun write(f: SheetFilter, ref: CellRange, p: String, dxf: (FilterRule.Color) -> Int, cut: (Int, FilterRule) -> DoubleArray? = { _, _ -> null }): XmlEl {
        val e = XmlEl(p + "autoFilter"); e["ref"] = ref.ref()
        fun el(n: String, vararg a: Pair<String, String?>) = XmlEl(p + n).also { x -> for ((k, v) in a) if (v != null) x[k] = v }
        for (i in (f.rules.keys + f.plain).sorted()) {
            if (i !in 0 until ref.cols) continue
            val r = f.rules[i]
            if (r is FilterRule.Foreign) { e.kids.add(XmlEl.parse(r.xml).also { it["colId"] = i.toString() }); continue }
            val k = el("filterColumn", "colId" to i.toString(), "hiddenButton" to if (i in f.plain) "1" else null)
            when (r) {
                null, is FilterRule.Foreign -> {}
                is FilterRule.Values -> k.kids.add(el("filters", "blank" to if (r.blank) "1" else null).also { x ->
                    for (t in r.texts) x.kids.add(el("filter", "val" to XlsxText.encode(t)))
                    // "1.500" (Indonesia) dan "1,500": Excel mencocokkan teks yang tampil di komputernya sendiri
                    for (t in r.texts) twin(t)?.let { if (it !in r.texts) x.kids.add(el("filter", "val" to it)) }
                    for (d in r.dates.sortedWith(compareBy({ -it.year }, { it.month }, { it.day }))) x.kids.add(el("dateGroupItem", "year" to d.year.toString(), "month" to if (d.month > 0) d.month.toString() else null, "day" to if (d.day > 0) d.day.toString() else null, "dateTimeGrouping" to if (d.day > 0) "day" else if (d.month > 0) "month" else "year"))
                })
                is FilterRule.Custom -> k.kids.add(el("customFilters", "and" to if (r.b != null && r.and) "1" else null).also { x -> for (c in listOfNotNull(r.a, r.b)) x.kids.add(el("customFilter", "operator" to if (c.op == FilterCond.EQ) null else c.op, "val" to XlsxText.encode(number(c.value)))) })
                is FilterRule.Top -> k.kids.add(el("top10", "top" to if (r.top) null else "0", "percent" to if (r.percent) "1" else null, "val" to r.n.toString(), "filterVal" to cut(i, r)?.getOrNull(0)?.let { SheetNumber.file(it) }))
                is FilterRule.Dynamic -> k.kids.add(el("dynamicFilter", "type" to r.type, "val" to cut(i, r)?.getOrNull(0)?.let { SheetNumber.file(it) }, "maxVal" to cut(i, r)?.getOrNull(1)?.let { SheetNumber.file(it) }))
                is FilterRule.Color -> k.kids.add(el("colorFilter", "dxfId" to dxf(r).toString(), "cellColor" to if (r.font) "0" else null))
            }
            e.kids.add(k)
        }
        f.sort?.let { (k, down) -> if (k in 0 until ref.cols && ref.rows > 1) e.kids.add(el("sortState", "ref" to CellRange(ref.top + 1, ref.left, ref.bottom, ref.right).ref()).also { it.kids.add(el("sortCondition", "descending" to if (down) "1" else null, "ref" to CellRange(ref.top + 1, ref.left + k, ref.bottom, ref.left + k).let { r -> CellRange.a1(r.top, r.left) + ":" + CellRange.a1(r.bottom, r.right) })) }) }
        return e
    }
    private fun number(v: String): String = SheetNumber.parse(v)?.let { SheetNumber.file(it) } ?: CellEntry.serialOf(v)?.let { SheetNumber.file(it) } ?: v
    /** Penulisan angka yang sama dengan pemisah ribuan & desimal bertukar; null = tidak ada bedanya. */
    private fun twin(t: String): String? = if (SheetNumber.parse(t.trim('%', ' ')) == null || (',' !in t && '.' !in t)) null else String(CharArray(t.length) { when (t[it]) { '.' -> ','; ',' -> '.'; else -> t[it] } })

    fun freeze(v: XmlEl): Freeze {
        val p = v.child("pane") ?: return Freeze.NONE
        if (p["state"].let { it != "frozen" && it != "frozenSplit" }) return Freeze.NONE
        val at = v["topLeftCell"]?.let { CellRec.range(it) }; fun k(n: String) = (p[n]?.toDoubleOrNull()?.toInt() ?: 0).coerceAtLeast(0)
        val r = k("ySplit"); val c = k("xSplit")
        return Freeze(r, c, if (r > 0) at?.top ?: 0 else 0, if (c > 0) at?.left ?: 0 else 0)
    }

    /** Pasang [f] pada sebuah sheetView; pilihan selnya disesuaikan dengan panel yang ada. */
    fun freeze(v: XmlEl, f: Freeze) {
        val p = v.pfx; val old = v.els.filter { it.local == "selection" }
        val keep = old.firstOrNull { (it["pane"] ?: "topLeft") == (v.child("pane")?.get("activePane") ?: "topLeft") } ?: old.lastOrNull()
        v.kids.removeAll { it is XmlEl && (it.local == "pane" || it.local == "selection") }
        v["topLeftCell"] = if (f.top > 0 || f.left > 0) CellRange.a1(f.top, f.left) else null
        val front = ArrayList<XmlEl>()
        fun sel(pane: String?, from: XmlEl?) = XmlEl(p + "selection").also { e -> if (pane != null) e["pane"] = pane; from?.let { a -> a["activeCell"]?.let { e["activeCell"] = it }; a["sqref"]?.let { e["sqref"] = it } } }
        if (!f.none) {
            val act = if (f.rows > 0 && f.cols > 0) "bottomRight" else if (f.rows > 0) "bottomLeft" else "topRight"
            front.add(XmlEl(p + "pane").also { e -> if (f.cols > 0) e["xSplit"] = f.cols.toString(); if (f.rows > 0) e["ySplit"] = f.rows.toString(); e["topLeftCell"] = CellRange.a1(f.row, f.col); e["activePane"] = act; e["state"] = "frozen" })
            if (act == "bottomRight") { front.add(sel("topRight", null)); front.add(sel("bottomLeft", null)) }
            front.add(sel(act, keep))
        } else if (keep != null) front.add(sel(null, keep))
        v.kids.addAll(0, front)
    }
}
