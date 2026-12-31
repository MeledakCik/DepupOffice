package cloud.depup.office

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Bahan layar pembuat format bersyarat ([SheetRuleUi]): isi ringkas sebuah rentang dan sel contohnya, rentang yang
 * kemungkinan dimaksud, nilai awal yang masuk akal, serta ketikan ↔ pembanding. Murni, diuji JVM.
 */
internal object RuleMaker {
    const val NUMBER = 0; const val DATE = 1; const val TEXT = 2; const val EMPTY = 3
    private const val LAST_ROW = FormulaRefs.MAX_ROWS - 1; private const val LAST_COL = FormulaRefs.MAX_COLS - 1

    // ================= ISI RENTANG =================

    /** Isi ringkas sebuah rentang: dasar nilai awal, saran, dan sel contohnya. [nums] = angka & tanggal, [at] = selnya. */
    class Facts internal constructor(
        val kind: Int, private val nums: DoubleArray, private val at: LongArray, /** Teks yang ada, yang paling sering lebih dulu. */ val words: List<String>,
        private val wordAt: LongArray, private val blanks: LongArray, private val errors: LongArray, private val twins: LongArray, private val alone: LongArray, private val head: LongArray
    ) {
        private val sorted = nums.copyOf().also { it.sort() }
        val numbers get() = nums.size
        val least get() = sorted.firstOrNull() ?: 0.0
        val most get() = sorted.lastOrNull() ?: 0.0
        val mean = if (nums.isEmpty()) 0.0 else nums.average()
        fun part(p: Double): Double = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * p).toInt()]

        /** Sel dengan nilai [v] yang belum ada di [got]. */
        private fun cell(v: Double, got: List<Long>): Long? { for (i in nums.indices) if (nums[i] == v && at[i] !in got) return at[i]; return null }
        /** Sel dari nilai terkecil sampai terbesar: memperlihatkan aturannya di sepanjang rentangnya. */
        private fun spread(n: Int): List<Long> { val out = ArrayList<Long>(); for (i in 0 until min(n, nums.size)) cell(part(if (n == 1) 0.5 else i / (min(n, nums.size) - 1.0).coerceAtLeast(1.0)), out)?.let { out.add(it) }; return out }

        /** Paling banyak lima sel yang memperlihatkan bedanya sel yang terkena dan yang tidak. [today] = nomor seri buku kerja. */
        fun sample(r: SheetRule, today: Double): List<Long> {
            val text = r.kind.textual || r.kind == RuleKind.CELL && r.args.firstOrNull()?.startsWith("\"") == true
            val l: List<Long> = when {
                r.kind == RuleKind.TWICE || r.kind == RuleKind.UNIQUE -> if (twins.isEmpty()) emptyList() else twins.toList() + alone.take(3)
                r.kind == RuleKind.BLANK || r.kind == RuleKind.FILLED -> blanks.toList() + (if (kind == TEXT) wordAt.take(3) else spread(3))
                r.kind == RuleKind.ERROR || r.kind == RuleKind.SOUND -> errors.toList() + (if (kind == TEXT) wordAt.take(3) else spread(3))
                r.kind == RuleKind.PERIOD && nums.isNotEmpty() -> near(today)
                r.kind == RuleKind.FORMULA -> head.toList()
                text -> wordAt.toList()
                else -> emptyList()
            }
            val out = ArrayList(l.ifEmpty { spread(5) })
            for (k in wordAt) if (out.size < 5 && !r.kind.graded && k !in out) out.add(k)
            for (k in head) if (out.size < 5 && k !in out && !(r.kind.graded && nums.isNotEmpty())) out.add(k)
            return out.take(5)
        }
        /** Jangka waktu terdekat yang ada tanggalnya, supaya contohnya langsung terlihat. */
        fun period(today: Double, base: Int): String = listOf("today", "tomorrow", "thisWeek", "last7Days", "nextWeek", "thisMonth", "lastMonth", "nextMonth").firstOrNull { p -> SheetFilters.span(p, today + base)?.let { (a, b) -> nums.any { it + base >= a && it + base < b } } == true } ?: "today"

        /** Lima tanggal terdekat dari hari ini, urut waktu. */
        private fun near(today: Double): List<Long> {
            val out = ArrayList<Long>(); val v = sorted.distinct().sortedBy { abs(floor(it) - today) }.take(5).sorted(); for (x in v) cell(x, out)?.let { out.add(it) }; return out
        }
    }

    /** Rentang yang tidak ada isinya. */
    val NOTHING = Facts(EMPTY, DoubleArray(0), LongArray(0), emptyList(), LongArray(0), LongArray(0), LongArray(0), LongArray(0), LongArray(0), LongArray(0))

    private class Seen(val key: Long, val text: String?) { var n = 1; var next = -1L }

    /** Baca isi [areas]; paling banyak 300.000 sel. null = dihentikan [stop]. */
    fun facts(s: SheetData, en: BookEngine, areas: List<CellRange>, stop: () -> Boolean = { false }): Facts? {
        var nums = DoubleArray(256); var at = LongArray(256); var n = 0; var dates = 0; var texts = 0; var left = 300_000
        val seen = LinkedHashMap<Any, Seen>(); val blanks = ArrayList<Long>(); val errors = ArrayList<Long>(); val head = ArrayList<Long>(); var twin: Seen? = null
        for (a in areas) for (r in max(0, a.top)..min(a.bottom, s.rows.size - 1)) {
            if (r and 255 == 0 && stop()) return null
            for (c in max(0, a.left)..min(a.right, s.cols - 1)) {
                if (left-- <= 0) break
                val k = SheetData.cellKey(r, c); if (head.size < 5 && c == a.left) head.add(k)
                val v = en.value(s, r, c)
                when (v) {
                    null, "" -> { if (blanks.size < 2) blanks.add(k); continue }
                    is FormulaEngine.FErr -> { if (errors.size < 2) errors.add(k); continue }
                    is Double -> { if (n == nums.size) { nums = nums.copyOf(n * 2); at = at.copyOf(n * 2) }; nums[n] = v; at[n++] = k; if (s.cell(r, c)?.style?.numFmt == CellNumFmt.DATE) dates++ }
                    is String -> texts++
                }
                val id: Any = if (v is String) v.trim().lowercase() else v; val had = seen[id]
                if (had == null) { if (seen.size < 4000) seen[id] = Seen(k, v as? String) } else { had.n++; if (had.next < 0) had.next = k; if (twin == null) twin = had }
            }
        }
        val words = seen.values.filter { !it.text.isNullOrBlank() }
        val kind = if (n == 0 && texts == 0) EMPTY else if (texts > n) TEXT else if (dates * 2 > n) DATE else NUMBER
        return Facts(kind, nums.copyOf(n), at.copyOf(n), words.sortedByDescending { it.n }.take(8).map { it.text!!.trim() }, words.take(5).map { it.key }.toLongArray(), blanks.toLongArray(), errors.toLongArray(),
            twin?.let { longArrayOf(it.key, it.next) } ?: LongArray(0), seen.values.filter { it.n == 1 }.take(3).map { it.key }.toLongArray(), head.toLongArray())
    }

    // ================= RENTANG YANG DIMAKSUD =================

    /** Pilihan tempat berlakunya aturan. [row] = kolom acuannya saja yang diperiksa, tetapi barisnya diwarnai selebar rentang ini. */
    class Target(val label: String, val areas: List<CellRange>, val row: CellRange? = null)

    private val TOTAL = Regex("^(grand |sub[ -]?)?(total|jumlah|rata-rata|rerata|sum|average)\\b", RegexOption.IGNORE_CASE)
    private val SUMS = Regex("^=(SUM|SUBTOTAL|AVERAGE|AGGREGATE|COUNTA?)\\(", RegexOption.IGNORE_CASE)

    /** Badan tabel di sekitar (r, c), tanpa baris judul dan tanpa baris jumlahnya: nilainya akan mengalahkan semua yang lain. */
    fun body(s: SheetData, en: BookEngine, r: Int, c: Int): CellRange? {
        s.tableAt(r, c)?.let { t -> val a = t.at.top + t.t.header; val b = min(t.at.bottom - t.t.total, s.rows.size - 1); return if (b < a) null else CellRange(a, t.at.left, b, t.at.right) }
        val g = SheetFilters.region(s, r, c) ?: return null
        val top = if (SheetFilters.headed(s, en, g)) g.top + 1 else g.top; var end = g.bottom
        if (end - top >= 2) {
            val lead = (g.left..g.right).firstNotNullOfOrNull { s.cell(end, it)?.valStr?.takeIf { v -> v.isNotBlank() } }.orEmpty()
            val sums = (g.left..g.right).any { SUMS.containsMatchIn(s.cell(end, it)?.valStr.orEmpty()) && !SUMS.containsMatchIn(s.cell(end - 1, it)?.valStr.orEmpty()) }
            if (TOTAL.containsMatchIn(lead) || sums) end--
        }
        return CellRange(top, g.left, end, g.right)
    }
    /** Judul kolom [c] tepat di atas baris [top]; null = tidak ada. */
    private fun title(s: SheetData, en: BookEngine, top: Int, c: Int): String? = if (top <= 0) null else (en.value(s, top - 1, c) as? String)?.trim()?.replace('\n', ' ')?.takeIf { it.isNotEmpty() }?.let { if (it.length > 18) it.take(17).trimEnd() + "…" else it }

    /** Rentang yang kemungkinan dimaksud untuk seleksi [sel] dengan sel aktif (r, c); yang pertama = yang paling mungkin. */
    fun targets(s: SheetData, en: BookEngine, sel: CellRange, r: Int, c: Int): List<Target> {
        val out = ArrayList<Target>(); fun add(l: String, g: CellRange, row: CellRange? = null) { if (out.none { it.areas[0] == g && it.row == row }) out.add(Target(l, listOf(g), row)) }
        val rows = s.rows.size; val tall = rows > 1 && sel.top <= 0 && sel.bottom >= rows - 1; val wide = s.cols > 1 && sel.left <= 0 && sel.right >= s.cols - 1
        val g = body(s, en, r.coerceIn(0, max(0, rows - 1)), c); val one = sel.isSingle || s.merges.any { it.norm() == sel }
        val cols = if (sel.cols == 1) "Kolom ${CellRange.colName(sel.left)}" else "Kolom ${CellRange.colName(sel.left)}–${CellRange.colName(sel.right)}"
        when {
            tall && wide -> { var b = -1; var z = -1; s.rows.forEachIndexed { i, row -> for (k in row.indices) if (row[k].valStr.isNotEmpty()) { b = i; z = max(z, k) } }; add("Semua isi", CellRange(0, 0, max(b, 0), max(z, 0))) }
            tall -> add(cols, CellRange(0, sel.left, LAST_ROW, sel.right))
            wide -> add(if (sel.rows == 1) "Baris ${sel.top + 1}" else "Baris ${sel.top + 1}–${sel.bottom + 1}", CellRange(sel.top, 0, sel.bottom, LAST_COL))
            !one -> add("Pilihan", sel)
        }
        if (g != null) {
            if (c in g.left..g.right) { add("Kolom " + (title(s, en, g.top, c) ?: CellRange.colName(c)), CellRange(g.top, c, g.bottom, c)); if (g.cols > 1) add("Sebaris penuh", CellRange(g.top, c, g.bottom, c), g) }
            if (g.cols > 1) add("Seluruh tabel", g)
        }
        if (one || out.isEmpty()) add("Sel ${CellRange.a1(sel.top, sel.left)}", sel)
        return out
    }

    /** Rentang yang diketik ("D2:D41", "A:A, C2"); null = ada yang bukan rentang. */
    fun reach(t: String): List<CellRange>? {
        val p = t.replace("$", "").split(' ', ',', ';').filter { it.isNotBlank() }; if (p.isEmpty()) return null
        return p.map { w ->
            val x = w.uppercase(); if (!REF.matches(x)) return null
            val q = if (':' in x || x.any { it.isLetter() } && x.any { it.isDigit() }) x else "$x:$x"
            CellRec.range(q)?.takeIf { it.top >= 0 && it.left >= 0 && it.bottom <= LAST_ROW && it.right <= LAST_COL } ?: return null
        }.let { SheetRules.joined(it) }
    }
    private val REF = Regex("[A-Z]{1,3}[1-9][0-9]{0,6}(:[A-Z]{1,3}[1-9][0-9]{0,6})?|[A-Z]{1,3}(:[A-Z]{1,3})?|[1-9][0-9]{0,6}(:[1-9][0-9]{0,6})?")

    /** [reach] kebalikannya: kolom dan baris utuh ditulis pendek ("D:D"). */
    fun ref(l: List<CellRange>): String = l.joinToString(", ") { a ->
        if (a.top == 0 && a.bottom >= LAST_ROW) CellRange.colName(a.left) + ":" + CellRange.colName(a.right) else if (a.left == 0 && a.right >= LAST_COL) "${a.top + 1}:${a.bottom + 1}" else a.ref()
    }

    // ================= ATURAN AWAL =================

    /** Kelompok pilihan di galeri. */
    enum class Family(val label: String) {
        MORE("Lebih dari"), LESS("Kurang dari"), WITHIN("Antara"), SAME("Sama dengan"), WORDS("Teks berisi"), PERIOD("Tanggal"), TWICE("Berulang"), TOP("Teratas"), AVERAGE("Rata-rata"), STATE("Kosong / galat"), FORMULA("Rumus sendiri")
    }

    val RED = RuleLook(fill = 0xFFFFC7CE.toInt(), color = 0xFF9C0006.toInt()); val YELLOW = RuleLook(fill = 0xFFFFEB9C.toInt(), color = 0xFF9C5700.toInt()); val GREEN = RuleLook(fill = 0xFFC6EFCE.toInt(), color = 0xFF006100.toInt())
    /** Gaya siap pakai; tiga yang pertama sama dengan milik Excel. */
    val LOOKS = listOf("Merah" to RED, "Kuning" to YELLOW, "Hijau" to GREEN, "Biru" to RuleLook(fill = 0xFFD6E6F7.toInt(), color = 0xFF1F4E78.toInt()), "Ungu" to RuleLook(fill = 0xFFE8DDF6.toInt(), color = 0xFF5B2A9D.toInt()),
        "Teks merah" to RuleLook(color = 0xFFC00000.toInt(), bold = true), "Abu-abu" to RuleLook(fill = 0xFFEDEDED.toInt(), color = 0xFF7F7F7F.toInt()))

    /** Warna bilah data; empat yang pertama milik Excel. */
    val BARS = listOf(0xFF638EC6.toInt(), 0xFF63C384.toInt(), 0xFFFF555A.toInt(), 0xFFFFB628.toInt(), 0xFF8E63CE.toInt(), 0xFF2BB5C4.toInt())
    /** Skala warna dari nilai terendah ke tertinggi. */
    val SCALE_NAMES = listOf("Merah, kuning, hijau", "Hijau, kuning, merah", "Merah, putih, hijau", "Merah, putih, biru", "Putih ke hijau", "Putih ke merah", "Putih ke biru", "Putih ke ungu", "Kuning ke hijau")
    val BAR_NAMES = listOf("biru", "hijau", "merah", "jingga", "ungu", "toska")
    val SCALES: List<List<Int>> = listOf("F8696B FFEB84 63BE7B", "63BE7B FFEB84 F8696B", "F8696B FCFCFF 63BE7B", "F8696B FCFCFF 5A8AC6", "FCFCFF 63BE7B", "FCFCFF F8696B", "FCFCFF 5A8AC6", "FCFCFF 8E63CE", "FFEB84 63BE7B").map { l -> l.split(' ').map { (0xFF000000 or it.toLong(16)).toInt() } }

    fun bar(areas: List<CellRange>, c: Int): SheetRule = SheetRule(RuleKind.BAR, areas, points = listOf(RulePoint(RulePoint.Type.AUTO_MIN), RulePoint(RulePoint.Type.AUTO_MAX)), bar = RuleBar(c))
    fun scale(areas: List<CellRange>, l: List<Int>): SheetRule = SheetRule(RuleKind.SCALE, areas, colors = l, points = listOfNotNull(RulePoint(RulePoint.Type.MIN), if (l.size > 2) RulePoint(RulePoint.Type.PERCENTILE, "50") else null, RulePoint(RulePoint.Type.MAX)))
    fun icons(areas: List<CellRange>, name: String): SheetRule = SheetRule(RuleKind.ICONS, areas, icons = name, points = steps(RuleGlyphs.of(name)?.glyphs?.size ?: 3))
    /** Batas ikon bawaan Excel: dibagi rata menurut persen. */
    fun steps(n: Int): List<RulePoint> = (0 until n).map { i -> RulePoint(RulePoint.Type.PERCENT, if (n == 3) listOf("0", "33", "67")[i] else (i * 100 / n).toString()) }

    /** Dibulatkan ke dua angka yang berarti menurut lebar rentang nilainya: 1.274.533 → 1.300.000. */
    fun nice(v: Double, f: Facts): Double {
        if (f.kind == DATE) return floor(v)
        val w = max(f.most - f.least, abs(v) / 50); if (w <= 0) return v
        val p = floor(log10(w)).toInt() - 1; val q = 10.0.pow(abs(p)); return if (p >= 0) Math.rint(v / q) * q else Math.rint(v * q) / q
    }

    /** Batas kedua yang masuk akal di atas batas pertama [a]. */
    fun beyond(a: Double?, f: Facts): Double = listOf(nice(f.part(0.9), f), nice(f.most, f), f.most).firstOrNull { a == null || it > a } ?: nice(a!! + max(f.most - f.least, 1.0) / 2, f)

    /** Aturan awal [k] untuk [areas] berisi [f]: sudah berlaku sebelum apa pun diketik. [today] = nomor seri buku kerja. */
    fun start(k: Family, areas: List<CellRange>, f: Facts, today: Double, base: Int = 0): SheetRule {
        fun num(v: Double): String = SheetNumber.file(v)
        val date = f.kind == DATE; val day = "TODAY()"
        fun cell(op: RuleOp, look: RuleLook, vararg a: String?) = SheetRule(RuleKind.CELL, areas, look, op = op, args = a.filterNotNull())
        val word = f.words.firstOrNull()
        return when (k) {
            Family.MORE -> cell(RuleOp.GT, GREEN, if (date) day else if (f.numbers > 0) num(nice(f.mean, f)) else null)
            Family.LESS -> cell(RuleOp.LT, RED, if (date) day else if (f.numbers > 0) num(nice(f.mean, f)) else null)
            Family.WITHIN -> if (date) cell(RuleOp.BETWEEN, YELLOW, day, "TODAY()+7") else if (f.numbers == 0) cell(RuleOp.BETWEEN, YELLOW) else { val a = nice(f.part(0.25), f); val b = nice(f.part(0.75), f); cell(RuleOp.BETWEEN, YELLOW, num(a), num(if (b > a) b else f.most)) }
            Family.SAME -> cell(RuleOp.EQ, YELLOW, if (f.kind == TEXT) word?.let { quoted(it) } else if (date) day else if (f.numbers > 0) num(f.part(0.5)) else null)
            Family.WORDS -> SheetRule(RuleKind.HAS, areas, YELLOW, text = word.orEmpty())
            Family.PERIOD -> SheetRule(RuleKind.PERIOD, areas, YELLOW, period = f.period(today, base))
            Family.TWICE -> SheetRule(RuleKind.TWICE, areas, RED)
            Family.TOP -> SheetRule(RuleKind.TOP, areas, GREEN, rank = if (f.numbers in 1..19) 3 else 10)
            Family.AVERAGE -> SheetRule(RuleKind.AVERAGE, areas, GREEN)
            Family.STATE -> SheetRule(RuleKind.BLANK, areas, RuleLook(fill = RED.fill))
            Family.FORMULA -> SheetRule(RuleKind.FORMULA, areas, YELLOW)
        }
    }
    /** Kelompok tempat aturan [r] disunting. */
    fun family(r: SheetRule): Family = when (r.kind) {
        RuleKind.CELL -> when (r.op) { RuleOp.GT, RuleOp.GE -> Family.MORE; RuleOp.LT, RuleOp.LE -> Family.LESS; RuleOp.BETWEEN, RuleOp.OUTSIDE -> Family.WITHIN; else -> Family.SAME }
        RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS -> Family.WORDS
        RuleKind.PERIOD -> Family.PERIOD; RuleKind.TWICE, RuleKind.UNIQUE -> Family.TWICE; RuleKind.TOP -> Family.TOP; RuleKind.AVERAGE -> Family.AVERAGE
        RuleKind.BLANK, RuleKind.FILLED, RuleKind.ERROR, RuleKind.SOUND -> Family.STATE
        else -> Family.FORMULA
    }

    /** Aturannya sudah lengkap dan bisa dipasang. */
    fun complete(r: SheetRule): Boolean = r.areas.isNotEmpty() && when (r.kind) {
        RuleKind.CELL -> r.args.size >= (if (r.op.two) 2 else 1) && r.args.all { it.isNotBlank() }
        RuleKind.FORMULA -> r.args.firstOrNull()?.isNotBlank() == true
        RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS -> r.text.isNotEmpty() && r.text != "="
        RuleKind.SCALE, RuleKind.BAR, RuleKind.ICONS -> r.points.all { !it.asks || it.value.isNotBlank() }
        else -> true
    }

    // ================= KETIKAN =================

    private fun quoted(t: String) = "\"" + t.replace("\"", "\"\"") + "\""
    /** Rumus yang diketik ("=…") → bentuk bakunya tanpa "="; null = susunannya belum benar. */
    fun formula(t: String, names: Set<String> = emptySet()): String? {
        val x = t.trim().let { if (it.startsWith("=")) it else "=$it" }; if (x.length < 2) return null
        val c = FxEdit.close(x) ?: x; return if (FxHint.problem(c, names) != null) null else FxNames.neat(c).removePrefix("=").trim().ifEmpty { null }
    }
    /** Ketikan → pembanding: angka, tanggal, persen, teks, atau rumus "=…". null = kosong atau rumusnya salah. */
    fun operand(raw: String, currency: String, base: Int, names: Set<String> = emptySet()): String? {
        val t = raw.trim(); if (t.isEmpty()) return null
        if (t[0] == '=') return formula(t, names)
        (CellEntry.serialOf(t, base) ?: SheetNumber.parse(t, currency))?.let { return SheetNumber.file(it) }
        if (t.equals("true", true) || t.equals("false", true)) return t.uppercase()
        return quoted(t)
    }
    /** Pembanding → isi kotak ketiknya; diketik lagi hasilnya sama. */
    fun typed(a: String, date: Boolean, base: Int): String {
        val t = a.trim(); if (t.isEmpty()) return ""
        t.toDoubleOrNull()?.let { v ->
            if (date && v == floor(v) && v in 1.0..2958465.0) return FormulaEngine.dateParts(v + base).let { String.format(java.util.Locale.ROOT, "%02d/%02d/%04d", it[2], it[1], it[0]) }
            val w = java.text.NumberFormat.getNumberInstance(java.util.Locale("id", "ID")).apply { maximumFractionDigits = 9 }.format(v)
            // "1,125" terbaca 1125: angka di belakang koma yang tepat tiga ditambahi nol
            return listOf(w, w + "0", t).firstOrNull { SheetNumber.parse(it) == v } ?: "=$t"
        }
        if (t.length >= 2 && t[0] == '"' && t.last() == '"') { val w = t.substring(1, t.length - 1); val x = w.replace("\"\"", "\""); if (!w.replace("\"\"", "").contains('"') && operand(x, "", base) == t) return x }
        return "=$t"
    }

    // ================= MEMASANG =================

    /**
     * [r] dipasang ke daftar [rules]: di tempat aturan [id] yang sedang disunting, menggantikan bilah, skala, atau ikon di
     * rentang yang persis sama (dua bilah di sel yang sama tidak pernah tampak dua-duanya), atau menjadi yang paling utama.
     */
    fun put(rules: List<SheetRule>, r: SheetRule, id: Int): List<SheetRule> {
        val i = rules.indexOfFirst { it.id == id }.let { if (it >= 0 || !r.kind.graded) it else rules.indexOfFirst { o -> o.kind == r.kind && o.areas.toSet() == r.areas.toSet() } }
        return if (i < 0) listOf(r) + rules else rules.toMutableList().also { it[i] = r }
    }
    /** Hasil suntingan [r] atas [was]: asal-usulnya tetap, jadi yang tidak berubah ditulis persis seperti semula. */
    fun edited(was: SheetRule, r: SheetRule): SheetRule = when {
        was.sameAs(r) && was.areas == r.areas -> was
        was.sameAs(r) -> r.copy(from = was.from, id = was.id, state = max(was.state, SheetRule.PLACED))
        else -> r.copy(from = was.from, id = was.id, state = SheetRule.CHANGED)
    }

    /** Semua rujukan di [f] dikunci kolomnya: tetap menunjuk kolom yang sama untuk sel mana pun di barisnya. */
    private fun pinned(f: String): String = FormulaRefs.rewrite(f, object : FormulaRefs.Visitor {
        override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?): String { a.colAbs = true; b?.colAbs = true; return (p?.raw ?: "") + if (b == null) "$a" else "$a:$b" }
    })

    /** Aturan satu kolom [r] yang mewarnai seluruh baris selebar [a]..[b], sebagai rumus; null = tidak bisa (bilah, skala, ikon, beberapa kolom). */
    fun rowed(r: SheetRule, a: Int, b: Int): SheetRule? {
        val g = r.areas.singleOrNull() ?: return null; if (g.cols != 1 || r.kind.graded || !complete(r)) return null
        val x = "$" + CellRange.a1(g.top, g.left); val col = "$" + CellRange.colName(g.left); val all = "$col$${g.top + 1}:$col$${g.bottom + 1}"; val v = r.args.map { t -> pinned(t).let { if (it.any { c -> c in "=<>&+-*/^ " } && !it.startsWith("\"")) "($it)" else it } }
        val f = when (r.kind) {
            RuleKind.CELL -> when (r.op) {
                RuleOp.GT -> "$x>${v[0]}"; RuleOp.GE -> "$x>=${v[0]}"; RuleOp.LT -> "$x<${v[0]}"; RuleOp.LE -> "$x<=${v[0]}"; RuleOp.EQ -> "$x=${v[0]}"; RuleOp.NE -> "$x<>${v[0]}"
                else -> {
                    // batas yang tertukar tetap berarti sama; yang belum diketahui urutannya diperiksa dari dua arah
                    val p = r.args[0]; val q = r.args[1]; val m = p.toDoubleOrNull(); val n = q.toDoubleOrNull(); val order = if (m != null && n != null) m.compareTo(n) else if (p.startsWith("\"") && q.startsWith("\"")) p.compareTo(q, true) else null
                    val (lo, hi) = if (order != null && order > 0) v[1] to v[0] else v[0] to v[1]; val inside = if (order != null) "AND($x>=$lo,$x<=$hi)" else "OR(AND($x>=$lo,$x<=$hi),AND($x<=$lo,$x>=$hi))"
                    if (r.op == RuleOp.BETWEEN) inside else if (order != null) "OR($x<$lo,$x>$hi)" else "NOT($inside)"
                }
            }
            RuleKind.FORMULA -> pinned(r.args[0])
            RuleKind.TOP -> { val n = if (r.percent) "MAX(1,INT(COUNT($all)*${r.rank}%))" else "MIN(${r.rank},COUNT($all))"; if (r.low) "AND(ISNUMBER($x),$x<=SMALL($all,$n))" else "AND(ISNUMBER($x),$x>=LARGE($all,$n))" }
            RuleKind.AVERAGE -> "AND(ISNUMBER($x),$x" + (if (r.low) "<" else ">") + (if (r.equal && r.dev == 0) "=" else "") + "AVERAGE($all)" + (if (r.dev > 0) (if (r.low) "-" else "+") + "${r.dev}*STDEV($all)" else "") + ")"
            RuleKind.TWICE -> "AND($x<>\"\",COUNTIF($all,$x)>1)"; RuleKind.UNIQUE -> "AND($x<>\"\",COUNTIF($all,$x)=1)"
            else -> RuleXml.formula(if (r.text.startsWith("=")) r.copy(text = "=" + pinned(r.text.substring(1))) else r, x) ?: return null
        }
        return r.copy(kind = RuleKind.FORMULA, areas = listOf(CellRange(g.top, min(a, g.left), g.bottom, max(b, g.left))), args = listOf(f), text = "", op = RuleOp.GT)
    }

    /** Rumus yang sering dibutuhkan, ditulis untuk sel kiri-atas [g]: nama → rumus tanpa "=". (r, c) = sel aktif. */
    fun recipes(s: SheetData, en: BookEngine, g: CellRange, r: Int, c: Int): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(); val n = g.top + 1
        out.add("Selang-seling" to "MOD(ROW(),2)=0")
        val at = if (c in g.left..g.right) c else g.left; val v = en.value(s, r.coerceIn(g.top, min(g.bottom, max(g.top, s.rows.size - 1))), at); val col = "$" + CellRange.colName(at)
        when (v) { is String -> if (v.isNotBlank() && v.length <= 40) out.add("Sama dengan sel ini" to "$col$n=${quoted(v.trim())}"); is Double -> out.add("Di atas sel ini" to "$col$n>${SheetNumber.file(v)}") }
        val day = (g.left..min(g.right, s.cols - 1)).firstOrNull { k -> (g.top..min(g.bottom, g.top + 8)).any { q -> q < s.rows.size && s.cell(q, k)?.style?.numFmt == CellNumFmt.DATE && en.value(s, q, k) is Double } }
        if (day != null) { val d = "$" + CellRange.colName(day) + n; out.add("Akhir pekan" to "AND($d<>\"\",WEEKDAY($d,2)>5)"); out.add("Lewat hari ini" to "AND($d<>\"\",$d<TODAY())") }
        if (g.rows > 1) out.add("Beda dari atasnya" to "$col$n<>$col${if (n > 1) n - 1 else n}")
        return out
    }
}
