package cloud.depup.office

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Bahan layar pembuat grafik ([ChartUi]): menebak rentang data yang dimaksud, jenis grafik yang cocok untuk isinya, letak
 * kosong di lembar, dan pilihan warna. Murni, diuji JVM.
 */
internal object ChartMaker {
    private const val NUMBER = 0; private const val DATE = 1; private const val TEXT = 2; private const val EMPTY = 3

    // ================= RENTANG DATA =================

    /** Isi satu kolom (baris): jenis terbanyaknya, dan apakah angkanya bertambah satu demi satu. */
    private class Lane(val kind: Int, val steady: Boolean, val years: Boolean, val head: String)

    private val LABEL = Regex("^(tahun|thn|year|bulan|bln|month|tanggal|tgl|date|periode|minggu|pekan|week|kuartal|triwulan|semester|quarter|hari|day|jam|usia|umur|kelas|bab)\\b.*", RegexOption.IGNORE_CASE)
    private val ORDER = Regex("^(no\\.?|nomor|#|nr\\.?|urut|no\\.? urut)$", RegexOption.IGNORE_CASE)
    private val CODE = Regex("(^|\\s)(id|kode|code|nik|nis|nisn|nip|npwp|sku|barcode|no\\.?\\s*(hp|telp|telepon|wa|rek|rekening|invoice|faktur|kk|ktp|resi|po)|telepon|phone|zip|kode pos|rt|rw)(\\s|$)", RegexOption.IGNORE_CASE)

    private fun at(across: Boolean, lane: Int, i: Int) = if (across) lane to i else i to lane

    private fun lane(s: SheetData, en: BookEngine, across: Boolean, k: Int, from: Int, to: Int, head: Int): Lane {
        var n = 0; var d = 0; var t = 0; var steady = true; var years = true; var last = Double.NaN; val step = max(1, (to - from + 1) / 240)
        for (i in from..to step step) {
            val (r, c) = at(across, k, i)
            when (val v = en.value(s, r, c)) {
                is Double -> { if (s.cell(r, c)?.style?.let { it.numFmt == CellNumFmt.DATE || it.fmt.isNotEmpty() && NumFmt.dateLike(it.fmt) } == true) d++ else n++; if (!last.isNaN() && abs(v - last - step) > 1e-9) steady = false; if (v != Math.rint(v) || v !in 1900.0..2100.0) years = false; last = v }
                null, "" -> {}
                is FormulaEngine.FErr -> n++
                else -> t++
            }
        }
        val title = if (head < 0) "" else at(across, k, head).let { (r, c) -> en.text(s, r, c).trim() }
        return Lane(if (n + d + t == 0) EMPTY else if (t > n + d) TEXT else if (d > n) DATE else NUMBER, steady && n + d > 1, years && n > 1, title)
    }

    /** Rentang yang kemungkinan dimaksud untuk seleksi [sel]; null = tidak ada angka di sana. */
    fun guess(s: SheetData, en: BookEngine, sel: CellRange, r: Int, c: Int): ChartRange? {
        val rows = s.rows.size; if (rows == 0) return null
        val one = sel.isSingle || s.merges.any { it.norm() == sel }
        if (one) { val b = RuleMaker.body(s, en, r.coerceIn(0, rows - 1), c) ?: return null; val h = heads(s, en, b); return read(s, en, CellRange(h ?: b.top, b.left, b.bottom, b.right), null) }
        // kolom atau baris utuh: sampai isi terakhirnya
        val g = CellRange(max(0, sel.top), max(0, sel.left), min(sel.bottom, rows - 1), min(sel.right, s.cols - 1)); var top = g.top; var end = g.bottom; var l = g.left; var z = g.right
        fun row(i: Int) = (l..z).any { s.cell(i, it)?.valStr?.isNotEmpty() == true }
        fun col(k: Int) = (top..end).any { s.cell(it, k)?.valStr?.isNotEmpty() == true }
        while (top < end && !row(top)) top++; while (end > top && !row(end)) end--; while (l < z && !col(l)) l++; while (z > l && !col(z)) z--
        return read(s, en, CellRange(top, l, end, z), null)
    }

    /** Baris judul kolom tepat di atas badan tabel [b], melewati judul laporan yang hanya mengisi satu sel. */
    private fun heads(s: SheetData, en: BookEngine, b: CellRange): Int? { val h = b.top - 1; if (h < 0) return null; val n = (b.left..b.right).count { en.value(s, h, it) is String }; return h.takeIf { n > 0 && (n > 1 || b.cols <= 2) } }

    /** Susunan rentang [g]: arah serinya ([across]; null = ditebak), baris judulnya, dan kolom labelnya. */
    fun read(s: SheetData, en: BookEngine, g: CellRange, across: Boolean?): ChartRange? {
        var a = g
        // judul laporan di atas tabel ikut terpilih: satu sel berisi di baris yang lebar
        while (a.cols > 1 && a.rows > 2 && (a.left..a.right).count { s.cell(a.top, it)?.valStr?.isNotEmpty() == true }.let { n -> n == 0 || n == 1 && s.cell(a.top, a.left)?.valStr?.isNotEmpty() == true && (a.left..a.right).count { s.cell(a.top + 1, it)?.valStr?.isNotEmpty() == true } > 1 && en.value(s, a.top, a.left) is String }) a = CellRange(a.top + 1, a.left, a.bottom, a.right)
        fun num(r: Int, c: Int) = en.value(s, r, c) is Double
        val way = across ?: run {
            // seperti Excel: sisi yang lebih panjang menjadi label, kecuali label teksnya hanya ada di satu sisi
            val top = (a.left..a.right).count { en.value(s, a.top, it) is String }; val side = (a.top..a.bottom).count { en.value(s, it, a.left) is String }
            if (a.rows == 1) true else if (a.cols == 1) false else a.cols > a.rows && !(top > 0 && side == 0 && a.rows > 2)
        }
        val lanes = if (way) a.top..a.bottom else a.left..a.right; val first = if (way) a.left else a.top; val last = if (way) a.right else a.bottom
        if (last < first) return null
        // baris pertama = nama seri bila isinya teks sedangkan di bawahnya angka (atau pojoknya kosong)
        val named = lanes.count { k -> at(way, k, first).let { (r, c) -> en.value(s, r, c) is String } }
        val corner = at(way, lanes.first, first).let { (r, c) -> en.value(s, r, c).let { it == null || it == "" } }
        val under = lanes.any { k -> (first + 1..min(last, first + 6)).any { i -> at(way, k, i).let { (r, c) -> num(r, c) } } }
        val head = last > first && under && (named > 0 && lanes.none { k -> at(way, k, first).let { (r, c) -> num(r, c) } && k != lanes.first && named * 2 < lanes.count() } || corner && lanes.count() > 1)
        val from = first + if (head) 1 else 0
        val info = lanes.associateWith { lane(s, en, way, it, from, last, if (head) first else -1) }
        fun label(k: Int): Boolean { val x = info[k]!!; return x.kind == TEXT || x.kind == DATE || x.kind == NUMBER && (LABEL.matches(x.head) || x.steady && (x.years || corner && k == lanes.first)) }
        val order = { k: Int -> info[k]!!.let { it.kind == NUMBER && (ORDER.matches(it.head) || it.steady && it.head.isEmpty().not() && CODE.containsMatchIn(it.head)) } }
        // label: kelompok kolom label pertama yang diikuti angka; nomor urut dilewati
        val run = ArrayList<Int>(); for (k in lanes) { if (order(k) && run.isEmpty()) continue; if (label(k)) { if (run.isEmpty() || run.last() == k - 1) run.add(k) else break } else if (run.isNotEmpty() || info[k]!!.kind == NUMBER) break }
        val cats: IntRange? = when {
            run.isEmpty() -> null; run.size == 1 -> run[0]..run[0]
            // dua tingkat hanya bila yang pertama memang mengelompokkan yang kedua
            nested(s, en, way, run[run.size - 2], from, last) -> run[run.size - 2]..run.last()
            else -> (run.firstOrNull { info[it]!!.kind == DATE } ?: run.maxBy { k -> distinct(s, en, way, k, from, last) }).let { it..it }
        }
        val vals = lanes.filter { k -> (cats == null || k !in cats) && info[k]!!.kind == NUMBER }; if (vals.isEmpty()) return null
        val use = vals.filter { k -> val x = info[k]!!; !order(k) && !CODE.containsMatchIn(x.head) && !(LABEL.matches(x.head) && cats != null) }.ifEmpty { vals }
        // satuannya jauh berbeda: yang pertama saja yang dipakai dulu kalau serinya terlalu banyak untuk dibaca
        val lo = min(cats?.first ?: use.first(), use.first()); val hi = max(cats?.last ?: use.last(), use.last())
        val area = if (way) CellRange(lo, first, hi, last) else CellRange(first, lo, last, hi)
        return ChartRange(s.name, area, way, head, cats, use.take(8))
    }
    private fun texts(s: SheetData, en: BookEngine, way: Boolean, k: Int, from: Int, to: Int) = (from..min(to, from + 400)).map { i -> at(way, k, i).let { (r, c) -> en.text(s, r, c) } }
    private fun distinct(s: SheetData, en: BookEngine, way: Boolean, k: Int, from: Int, to: Int) = texts(s, en, way, k, from, to).filter { it.isNotEmpty() }.distinct().size
    /** Kolom [k] mengelompokkan kolom sesudahnya: isinya berulang berurutan, atau hanya ditulis sekali per kelompok. */
    private fun nested(s: SheetData, en: BookEngine, way: Boolean, k: Int, from: Int, to: Int): Boolean {
        val l = texts(s, en, way, k, from, to); if (l.size < 4 || l[0].isEmpty()) return false
        val n = l.filterIndexed { i, x -> x.isNotEmpty() && (i == 0 || x != l[i - 1]) }; return n.size <= l.size / 2 && n.distinct().size == n.size
    }

    /** Label rentang [g] berupa angka atau tanggal. */
    fun numeric(s: SheetData, en: BookEngine, g: ChartRange): Boolean { val l = g.labels ?: return false; if (g.cats!!.first != g.cats.last) return false; var n = 0; var t = 0; for (r in l.top..min(l.bottom, l.top + 60)) for (c in l.left..min(l.right, l.left + 60)) when (en.value(s, r, c)) { is Double -> n++; is String -> t++ }; return n > 0 && t == 0 }
    fun dated(s: SheetData, en: BookEngine, g: ChartRange): Boolean { val l = g.labels ?: return false; return numeric(s, en, g) && lane(s, en, g.across, g.cats!!.first, if (g.across) l.left else l.top, if (g.across) l.right else l.bottom, -1).kind == DATE }

    // ================= JENIS YANG COCOK =================

    /** Jenis grafik yang disarankan untuk [g], yang paling cocok lebih dulu. */
    fun best(s: SheetData, en: BookEngine, g: ChartRange): List<ChartKind> {
        val n = g.use.size; val p = g.points; val num = numeric(s, en, g); val time = num && (dated(s, en, g) || g.cats != null && lane(s, en, g.across, g.cats.first, g.start, g.start + p - 1, -1).years) || months(s, en, g)
        var minus = false; var big = 0.0; val tops = g.use.map { k -> var m = 0.0; for (i in g.start until min(g.start + p, g.start + 400)) at(g.across, k, i).let { (r, c) -> (en.value(s, r, c) as? Double)?.let { if (it < 0) minus = true; m = max(m, abs(it)) } }; big = max(big, m); m }
        val apart = n in 2..4 && tops.filter { it > 0 }.let { it.size > 1 && it.max() / it.min() > 12 }
        val long = g.labels?.let { l -> (l.top..min(l.bottom, l.top + 30)).any { r -> en.text(s, r, l.right).length > 13 } } == true && !g.across
        val out = LinkedHashSet<ChartKind>()
        if (g.cats == null && n >= 2 && p >= 4) { out.add(ChartKind.SCATTER); out.add(ChartKind.LINE) }
        if (apart) out.add(ChartKind.COMBO_TWO)
        if (time) { out.add(if (p > 14) ChartKind.LINE else ChartKind.LINE_MARK); if (p <= 40) out.add(ChartKind.COLUMN); if (n == 1) out.add(ChartKind.AREA) else if (!minus) out.add(ChartKind.AREA_STACK) }
        if (p > 40) { out.add(ChartKind.LINE); out.add(ChartKind.AREA) }
        out.add(if (long && p <= 24) ChartKind.BAR else ChartKind.COLUMN); if (long) out.add(ChartKind.COLUMN) else if (p <= 24) out.add(ChartKind.BAR)
        if (n == 1 && p in 2..8 && !minus && !time) { out.add(ChartKind.DONUT); out.add(ChartKind.PIE) }
        if (n > 1 && !minus && !apart) { out.add(ChartKind.COLUMN_STACK); out.add(ChartKind.COLUMN_FULL) }
        if (n in 2..5 && p in 3..8 && !minus && !time) out.add(ChartKind.RADAR_FILL)
        out.add(ChartKind.LINE_MARK)
        return out.take(6)
    }
    private val MONTH = Regex("^(jan|feb|mar|apr|mei|may|jun|jul|agu|aug|ags|sep|okt|oct|nov|des|dec|senin|selasa|rabu|kamis|jumat|sabtu|minggu|q[1-4]|kuartal|minggu ke).*", RegexOption.IGNORE_CASE)
    private fun months(s: SheetData, en: BookEngine, g: ChartRange): Boolean { val l = g.labels ?: return false; val c = g.cats!!.last; val x = (g.start until g.start + min(g.points, 12)).map { i -> at(g.across, c, i).let { (r, k) -> en.text(s, r, k) } }.filter { it.isNotEmpty() }; return l.rows > 0 && x.size > 1 && x.all { MONTH.matches(it) } }
    /** Label tanggal yang jaraknya layak dibuat menurut waktu: urut dan tidak ada yang kembar. */
    fun spaced(s: SheetData, en: BookEngine, g: ChartRange, k: ChartKind): Boolean {
        if (k.family != "Garis" && k.family != "Area" || !dated(s, en, g)) return false
        var last = Double.NEGATIVE_INFINITY; for (i in g.start until g.start + min(g.points, 2000)) { val v = at(g.across, g.cats!!.first, i).let { (r, c) -> en.value(s, r, c) } as? Double ?: return false; if (v <= last) return false; last = v }; return true
    }

    /** Judul yang pantas: teks di atas tabelnya. Hasil: letak selnya. */
    fun caption(s: SheetData, en: BookEngine, g: CellRange): Pair<Int, Int>? {
        for (r in g.top - 1 downTo max(0, g.top - 3)) { val c = (max(0, g.left - 1)..g.right).filter { en.value(s, r, it).let { v -> v != null && v != "" } }; if (c.size == 1 && en.value(s, r, c[0]).let { it is String && it.length in 3..80 }) return r to c[0]; if (c.size > 1) return null }
        return null
    }

    /** Grafik baru untuk [g], dengan bawaan yang pantas untuk isinya. */
    fun fresh(s: SheetData, en: BookEngine, g: ChartRange, k: ChartKind): ChartDoc {
        val d = ChartDoc.fresh(k, g.lines(k, numeric(s, en, g)))
        if (spaced(s, en, g, k)) d.timed = true
        caption(s, en, g.area)?.let { (r, c) -> if (d.series.size > 1) d.titleFrom(g.ref(CellRange(r, c, r, c))) }
        if (k.round && g.points in 2..8) d.labels(-1, ChartDoc.PERCENT, null)
        refit(d, s, en, g, listOf(true, true)); return d
    }
    /** Satuan yang membuat label sumbu nilainya pendek: jutaan atau miliaran untuk angka yang panjang. */
    private fun scaled(s: SheetData, en: BookEngine, g: ChartRange): String? {
        var m = 0.0; for (k in g.use) for (i in g.start until min(g.start + g.points, g.start + 400)) at(g.across, k, i).let { (r, c) -> (en.value(s, r, c) as? Double)?.let { m = max(m, abs(it)) } }
        return if (m >= 5e9) "billions" else if (m >= 5e6) "millions" else null
    }

    /** Satuan yang pantas untuk sumbu nilai pertama dan kedua, menurut seri yang memakainya. */
    private fun units(d: ChartDoc, s: SheetData, en: BookEngine, g: ChartRange): List<String?> {
        val p = d.parts(); val plain = p.none { it.round || it.xy || it.radar || it.group == "percentStacked" }
        return listOf(false, true).map { two -> if (plain) scaled(s, en, g.copy(use = g.use.filterIndexed { i, _ -> (p.getOrNull(i)?.second == true) == two })) else null }
    }
    private val AXES = intArrayOf(ChartDoc.VALUES, ChartDoc.SECOND)
    /** Sumbu nilai pertama dan kedua yang satuannya masih bawaan, belum diganti pengguna. */
    fun stock(d: ChartDoc, s: SheetData, en: BookEngine, g: ChartRange): List<Boolean> = units(d, s, en, g).mapIndexed { i, u -> !d.hasAxis(AXES[i]) || d.unit(AXES[i]) == u }
    /** Satuan sumbu yang masih bawaan ([free], dari [stock] sebelum diubah) mengikuti isi [d] sekarang. */
    fun refit(d: ChartDoc, s: SheetData, en: BookEngine, g: ChartRange, free: List<Boolean>) { units(d, s, en, g).forEachIndexed { i, u -> val w = AXES[i]; if (free[i] && d.hasAxis(w) && d.unit(w) != u) d.unit(w, u) } }

    /** Setelan bawaan yang bergantung isi datanya mengikuti data baru [g], kecuali yang sudah diubah pengguna sendiri. */
    fun adapt(d: ChartDoc, k: ChartKind, s: SheetData, en: BookEngine, g: ChartRange, wasSheet: SheetData?, was: ChartRange?) {
        // judul yang diambil dari teks di atas tabelnya berganti ke teks di atas data yang baru
        val head = if (was == null || wasSheet == null) null else caption(wasSheet, en, was.area)?.let { (r, c) -> was.ref(CellRange(r, c, r, c)) }
        if (head != null && d.titleRef == head) caption(s, en, g.area).let { p -> if (p == null) d.title = if (d.series.size > 1) null else "" else g.ref(CellRange(p.first, p.second, p.first, p.second)).let { if (it != head) d.titleFrom(it) } }
        if (k.round || k.xy || k.radar) return
        val before = was != null && wasSheet != null && spaced(wasSheet, en, was, k); if (d.timed == before || was == null) d.timed = spaced(s, en, g, k)
    }

    // ================= LETAK DI LEMBAR =================

    /** Kotak kosong terdekat untuk grafik seluas [w]×[h] di sekitar data [g] (null = di sel [r],[c]): di kanannya, di bawahnya, lalu makin ke kanan. */
    fun spot(s: SheetData, g: CellRange?, r: Int, c: Int, w: Double, h: Double): DoubleArray {
        val taken = s.objects.filter { !it.gone }.map { it.box(s) }; val gap = 16.0
        fun free(l: Double, t: Double): Boolean {
            if (taken.any { b -> l < b[2] && l + w > b[0] && t < b[3] && t + h > b[1] }) return false
            for (i in s.rowH.indexAt(t)..min(s.rowH.indexAt(t + h), s.rows.size - 1)) for (k in s.colW.indexAt(l)..s.colW.indexAt(l + w)) if (s.cell(i, k)?.valStr?.isNotEmpty() == true) return false
            return true
        }
        val a = g ?: CellRange(r, c, r, c); val x = s.colW.pos(a.left); val y = s.rowH.pos(a.top); val right = s.colW.pos(a.right + 1) + gap; val low = s.rowH.pos(a.bottom + 1) + gap
        if (free(right, y)) return doubleArrayOf(right, y)
        if (a.rows <= 40 && free(x, low)) return doubleArrayOf(x, low)
        var l = right; repeat(24) { l = (taken.filter { b -> l < b[2] && l + w > b[0] && y < b[3] && y + h > b[1] }.maxOfOrNull { it[2] } ?: (l + s.colW.size(s.colW.indexAt(l)))) + gap; if (free(l, y)) return doubleArrayOf(l, y) }
        return doubleArrayOf(right, y)
    }

    // ================= WARNA =================

    class Palette(val name: String, val tones: List<String>)
    private fun shades(k: Int) = listOf("accent$k/50000/0", "accent$k/75000/0", "accent$k", "accent$k/60000/40000", "accent$k/40000/60000", "accent$k/20000/80000")
    /** Yang pertama mengikuti tema buku kerjanya, jadi ikut berganti bersama temanya. */
    val palettes = listOf(
        Palette("Tema", (1..6).map { "accent$it" }),
        Palette("Cerah", listOf("#4F6DF5", "#12B5A6", "#F7A23B", "#EF5B6B", "#8E5CF0", "#3FA9F5")),
        Palette("Segar", listOf("#0F9D76", "#7CC24A", "#F2C230", "#2BA8C9", "#17607A", "#B5D96B")),
        Palette("Hangat", listOf("#D9482B", "#F28C38", "#F5C04A", "#A63D57", "#E27D8D", "#6E2C3E")),
        Palette("Lembut", listOf("#8FA8D9", "#A8D5BA", "#F6D6A8", "#E8A9A9", "#C3B1E1", "#9FD3DA")),
        Palette("Tanah", listOf("#7A5C3E", "#B08D57", "#5E7153", "#C9B88F", "#8C4B32", "#3F4B3B")),
        Palette("Biru tua ke muda", shades(1)), Palette("Jingga tua ke muda", shades(2)), Palette("Hijau tua ke muda", shades(6)),
        Palette("Abu-abu", listOf("tx1/75000/25000", "tx1/50000/50000", "bg1/65000/0", "bg1/75000/0", "bg1/85000/0", "tx1/65000/35000")))
    /** Warna satu per satu untuk seri atau potongan. */
    val tones = (1..6).map { "accent$it" } + listOf("#4F6DF5", "#12B5A6", "#7CC24A", "#F2C230", "#F28C38", "#EF5B6B", "#D9482B", "#A63D57", "#8E5CF0", "#2BA8C9", "#7A5C3E", "#5F6670")
}
