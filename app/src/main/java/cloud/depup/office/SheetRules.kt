package cloud.depup.office

import java.util.concurrent.atomic.AtomicInteger

/**
 * Format bersyarat — model murni (tanpa Android), diuji JVM di SheetRulesTest. Dihitung oleh [RuleRun], dibaca & ditulis ke
 * berkas oleh [RuleXml]. Aturan tidak pernah diubah di tempat: setiap perubahan membuat daftar baru di [SheetData.rules],
 * jadi Urungkan cukup memasang daftar lamanya.
 */

/** Tampilan yang dipasang sebuah aturan. 0, null, "", dan [KEEP] = sifat itu tidak disentuh. */
data class RuleLook(
    val fill: Int = 0, val color: Int = 0,
    val bold: Boolean? = null, val italic: Boolean? = null, val underline: Boolean? = null, val strike: Boolean? = null,
    val bL: Int = KEEP, val bT: Int = KEEP, val bR: Int = KEEP, val bB: Int = KEEP,
    /** Kode format angka Excel. */
    val fmt: String = ""
) {
    val none get() = this == NONE
    val edged get() = bL != KEEP || bT != KEEP || bR != KEEP || bB != KEEP

    /** Aturan ini lebih utama: yang belum diaturnya diisi [o]. */
    fun plus(o: RuleLook): RuleLook = if (o.none) this else if (none) o else RuleLook(
        if (fill != 0) fill else o.fill, if (color != 0) color else o.color, bold ?: o.bold, italic ?: o.italic, underline ?: o.underline, strike ?: o.strike,
        if (bL != KEEP) bL else o.bL, if (bT != KEEP) bT else o.bT, if (bR != KEEP) bR else o.bR, if (bB != KEEP) bB else o.bB, fmt.ifEmpty { o.fmt })

    /** Gaya sel [st] setelah ditimpa tampilan ini. */
    fun on(st: CellStyle): CellStyle = if (none) st else st.copy(
        bold = bold ?: st.bold, italic = italic ?: st.italic, underline = underline ?: st.underline, strike = strike ?: st.strike,
        color = if (color != 0) color else st.color, fill = if (fill != 0) fill else st.fill,
        bL = if (bL != KEEP) bL else st.bL, bT = if (bT != KEEP) bT else st.bT, bR = if (bR != KEEP) bR else st.bR, bB = if (bB != KEEP) bB else st.bB)

    companion object { const val KEEP = -1; val NONE = RuleLook() }
}

/** Jenis aturan, dengan nama yang sama seperti di berkas Excel. */
enum class RuleKind(val xml: String) {
    CELL("cellIs"), FORMULA("expression"), TOP("top10"), AVERAGE("aboveAverage"), TWICE("duplicateValues"), UNIQUE("uniqueValues"),
    HAS("containsText"), LACKS("notContainsText"), BEGINS("beginsWith"), ENDS("endsWith"), BLANK("containsBlanks"), FILLED("notContainsBlanks"),
    ERROR("containsErrors"), SOUND("notContainsErrors"), PERIOD("timePeriod"), SCALE("colorScale"), BAR("dataBar"), ICONS("iconSet");

    /** Gambar menurut besar nilainya, bukan ya/tidak. */
    val graded get() = this == SCALE || this == BAR || this == ICONS
    val textual get() = this == HAS || this == LACKS || this == BEGINS || this == ENDS
}

enum class RuleOp(val xml: String) {
    GT("greaterThan"), GE("greaterThanOrEqual"), LT("lessThan"), LE("lessThanOrEqual"), BETWEEN("between"), OUTSIDE("notBetween"), EQ("equal"), NE("notEqual");
    val two get() = this == BETWEEN || this == OUTSIDE
}

/** Titik acuan skala warna, bilah data, dan ikon. [value] = angka, atau rumus tanpa "="; [gte] false = harus lebih besar, bukan sama dengan. */
data class RulePoint(val type: Type, val value: String = "", val gte: Boolean = true) {
    enum class Type(val xml: String) { MIN("min"), MAX("max"), NUM("num"), PERCENT("percent"), PERCENTILE("percentile"), FORMULA("formula"), AUTO_MIN("autoMin"), AUTO_MAX("autoMax") }
    val asks get() = type == Type.NUM || type == Type.PERCENT || type == Type.PERCENTILE || type == Type.FORMULA
}

/**
 * Rupa bilah data. [border], [negative], [negativeBorder] = 0: tanpa garis / sama dengan warna positifnya. [least]..[most] =
 * panjang bilah (bagian lebar sel) untuk nilai terendah..tertinggi. [old] = bilah Excel 2007: tanpa sumbu dan tanpa warna negatif.
 */
data class RuleBar(
    val color: Int, val gradient: Boolean = true, val border: Int = 0, val negative: Int = RED, val negativeBorder: Int = 0,
    val axis: Axis = Axis.AUTO, val axisColor: Int = BLACK, val least: Float = 0f, val most: Float = 1f, val back: Boolean = false, val old: Boolean = false
) {
    enum class Axis(val xml: String) { AUTO("automatic"), MIDDLE("middle"), NONE("none") }
    companion object { const val RED = 0xFFFF0000.toInt(); const val BLACK = 0xFF000000.toInt() }
}

/**
 * Letak aturan di berkas asalnya, supaya yang tidak diubah ditulis kembali persis sama. [block]/[at] = bagian
 * conditionalFormatting ke-sekian dan aturan ke-sekian di dalamnya; [xBlock]/[xAt] sama untuk bagian perluasannya (Excel 2010);
 * -1 = tidak ada di sana. [dxf] & [look] = gaya aslinya.
 */
data class RuleFrom(val block: Int, val at: Int, val xBlock: Int, val xAt: Int, val dxf: Int, val look: RuleLook)

/**
 * Satu aturan. Urutannya di [SheetData.rules] = keutamaannya (yang pertama menang). [args] = pembanding atau rumus tanpa "=",
 * ditulis untuk sel kiri-atas [areas] seperti di Excel; rujukan relatifnya bergeser sendiri untuk sel lain.
 */
data class SheetRule(
    val kind: RuleKind, val areas: List<CellRange>, val look: RuleLook = RuleLook.NONE, val stop: Boolean = false,
    val op: RuleOp = RuleOp.GT, val args: List<String> = emptyList(),
    /** Teks yang dicari; diawali "=" = rujukan atau rumus. */
    val text: String = "",
    val rank: Int = 10, val percent: Boolean = false, val low: Boolean = false, val equal: Boolean = false, val dev: Int = 0,
    val period: String = "today",
    val points: List<RulePoint> = emptyList(), val colors: List<Int> = emptyList(), val bar: RuleBar? = null,
    /** Nama set ikon Excel; [glyphs] = susunan sendiri (nomor [RuleGlyphs], -1 = tanpa ikon). */
    val icons: String = "", val glyphs: List<Int>? = null, val reverse: Boolean = false,
    /** Nilai selnya tetap ditampilkan di samping bilah / ikonnya. */
    val show: Boolean = true,
    val from: RuleFrom? = null,
    /** Dibanding berkas asalnya: [SAME], hanya letaknya ([PLACED]), atau isinya juga ([CHANGED]). */
    val state: Int = SAME,
    val id: Int = newId()
) {
    /** Baris & kolom sel acuan rumusnya. */
    val top: Int get() { var m = Int.MAX_VALUE; for (a in areas) if (a.top < m) m = a.top; return m }
    val left: Int get() { var m = Int.MAX_VALUE; for (a in areas) if (a.left < m) m = a.left; return m }
    fun has(r: Int, c: Int): Boolean { for (a in areas) if (a.contains(r, c)) return true; return false }
    fun ref(): String = areas.joinToString(" ") { it.ref() }
    /** Aturannya sama, apa pun letak dan asalnya. */
    fun sameAs(o: SheetRule) = copy(areas = emptyList(), from = null, state = 0, id = 0) == o.copy(areas = emptyList(), from = null, state = 0, id = 0)

    /** [o] dibaca balik dari berkas berarti sama dengan aturan ini, walau penulisan rumus atau angkanya berbeda. */
    fun alike(o: SheetRule): Boolean {
        fun f(t: String) = SheetNumber.parse(t)?.toString() ?: FxNames.toFile(t, true).filter { it != ' ' }.uppercase()
        fun part(x: Float) = Math.round(x * 100)
        val a = plain(); val b = o.plain()
        return a.kind == b.kind && a.stop == b.stop && (a.kind.graded || a.look == b.look) && a.op == b.op && a.args.map(::f) == b.args.map(::f) && f(a.text) == f(b.text) && a.rank == b.rank && a.percent == b.percent && a.low == b.low &&
            a.equal == b.equal && a.dev == b.dev && a.period == b.period && a.points.map { Triple(it.type, f(it.value), it.gte) } == b.points.map { Triple(it.type, f(it.value), it.gte) } && a.colors == b.colors &&
            a.bar?.copy(least = 0f, most = 0f) == b.bar?.copy(least = 0f, most = 0f) && part(a.bar?.least ?: 0f) == part(b.bar?.least ?: 0f) && part(a.bar?.most ?: 0f) == part(b.bar?.most ?: 0f) &&
            a.icons == b.icons && a.glyphs == b.glyphs && a.reverse == b.reverse && a.show == b.show
    }
    /** Tanpa sifat yang tidak berarti untuk jenisnya. */
    private fun plain(): SheetRule = copy(op = if (kind == RuleKind.CELL) op else RuleOp.GT, text = if (kind.textual) text else "", args = if (kind == RuleKind.CELL || kind == RuleKind.FORMULA) args else emptyList(),
        rank = if (kind == RuleKind.TOP) rank else 0, percent = kind == RuleKind.TOP && percent, low = (kind == RuleKind.TOP || kind == RuleKind.AVERAGE) && low, equal = kind == RuleKind.AVERAGE && equal, dev = if (kind == RuleKind.AVERAGE) dev else 0,
        period = if (kind == RuleKind.PERIOD) period else "", icons = if (kind == RuleKind.ICONS) icons else "", glyphs = if (kind == RuleKind.ICONS) glyphs else null, reverse = kind == RuleKind.ICONS && glyphs == null && reverse, show = if (kind == RuleKind.BAR || kind == RuleKind.ICONS) show else true)

    companion object { const val SAME = 0; const val PLACED = 1; const val CHANGED = 2; private val last = AtomicInteger(); fun newId(): Int = last.incrementAndGet() }
}

/** Operasi atas daftar aturan. */
object SheetRules {
    /** Aturan [r] dipindah ke [areas]: rumusnya ditulis ulang bila sel acuannya ikut berpindah. */
    fun placed(r: SheetRule, areas: List<CellRange>, state: Int = SheetRule.PLACED): SheetRule {
        val n = r.copy(areas = areas, state = maxOf(r.state, state)); return anchored(n, n.top - r.top, n.left - r.left)
    }
    /** Rumus & teks [r] ditulis untuk sel acuan yang berpindah sejauh (dr, dc). */
    private fun anchored(r: SheetRule, dr: Int, dc: Int): SheetRule = if (dr == 0 && dc == 0) r else r.copy(args = r.args.map { FormulaRefs.slide(it, dr, dc) }, text = formula(r.text) { FormulaRefs.slide(it, dr, dc) })
    private inline fun formula(t: String, f: (String) -> String): String = if (t.length > 1 && t[0] == '=') "=" + f(t.substring(1)) else t

    /** Semua rumus di dalam aturan [r]. */
    private inline fun rewritten(r: SheetRule, f: (String) -> String): SheetRule {
        val a = r.args.map(f); val t = formula(r.text, f); val p = r.points.map { q -> if (q.asks && SheetNumber.parse(q.value) == null) q.copy(value = f(q.value)) else q }
        return if (a == r.args && t == r.text && p == r.points) r else r.copy(args = a, text = t, points = p)
    }

    /**
     * Baris/kolom disisipkan ([n] > 0) atau dihapus di [at]. Rentang yang memuatnya memanjang/menyusut; yang habis hilang.
     * Sisipan tepat di bawah (di kanan) rentang ikut diformat, sama seperti gaya selnya yang diwarisi baris barunya.
     */
    fun shifted(rules: List<SheetRule>, rows: Boolean, at: Int, n: Int, sheet: String): List<SheetRule> {
        if (rules.isEmpty() || n == 0) return rules
        val m = if (n > 0) LineMap.IDENTITY.insert(at, n) else LineMap.IDENTITY.delete(at, -n); val none = LineMap.IDENTITY
        val sh = Remap.Shift(if (rows) m else none, if (rows) none else m, sheet, sheet)
        return rules.mapNotNull { r ->
            var grew = false
            val areas = r.areas.mapNotNull { a ->
                val end = if (rows) a.bottom else a.right
                sh.range(a)?.let { b -> if (n > 0 && end == at - 1) { grew = true; if (rows) CellRange(b.top, b.left, b.bottom + n, b.right) else CellRange(b.top, b.left, b.bottom, b.right + n) } else b }
            }
            if (areas.isEmpty()) return@mapNotNull null
            val x = moved(r, areas, sh) { f -> FormulaRefs.structural("=$f", rows, at, n, sheet).substring(1) }
            if (grew) x.copy(state = maxOf(x.state, SheetRule.PLACED)) else x
        }
    }

    /** Aturan dari koordinat berkas asal ke keadaan sekarang menurut peta baris & kolomnya. */
    fun mapped(rules: List<SheetRule>, rows: LineMap, cols: LineMap, sheet: String): List<SheetRule> {
        if (rows.identity && cols.identity) return rules
        val sh = Remap.Shift(rows, cols, sheet, sheet); val all = Remap(mapOf(sheet.lowercase() to sh), emptyMap())
        return rules.mapNotNull { r -> val a = r.areas.mapNotNull { sh.range(it) }; if (a.isEmpty()) null else moved(r, a, sh) { f -> all.place(f, sh) } }
    }

    /** Baris acuan yang terhapus digantikan baris pertama yang tersisa, sama seperti saat bagian aslinya disalin ([SheetTail]). */
    private inline fun moved(r: SheetRule, areas: List<CellRange>, sh: Remap.Shift, f: (String) -> String): SheetRule {
        val n = r.copy(areas = areas)
        val dr = sh.rows.toOld(n.top).let { if (it < 0) 0 else it - r.top }; val dc = sh.cols.toOld(n.left).let { if (it < 0) 0 else it - r.left }
        return rewritten(anchored(n, dr, dc), f)
    }

    /** Rujukan ke lembar lain di dalam aturan ikut perubahan lembar itu. */
    fun followed(rules: List<SheetRule>, f: (String) -> String): List<SheetRule> {
        var ch = false
        val out = rules.map { r -> rewritten(r) { t -> if (t.indexOf('!') < 0) t else f("=$t").removePrefix("=") }.also { if (it !== r) ch = true } }
        return if (ch) out else rules
    }

    // ---------- rentang ----------

    /** [a] dikurangi [b]: paling banyak empat potong. */
    fun minus(a: CellRange, b: CellRange): List<CellRange> {
        if (!a.intersects(b)) return listOf(a)
        val out = ArrayList<CellRange>(4)
        if (b.top > a.top) out.add(CellRange(a.top, a.left, b.top - 1, a.right))
        val t = maxOf(a.top, b.top); val z = minOf(a.bottom, b.bottom)
        if (b.left > a.left) out.add(CellRange(t, a.left, z, b.left - 1))
        if (b.right < a.right) out.add(CellRange(t, b.right + 1, z, a.right))
        if (b.bottom < a.bottom) out.add(CellRange(b.bottom + 1, a.left, a.bottom, a.right))
        return out
    }

    /** Rentang yang bersebelahan dan sama lebar/tinggi disatukan; yang sudah tercakup dibuang. */
    fun joined(l: List<CellRange>): List<CellRange> {
        val a = ArrayList(l); var again = true
        while (again && a.size in 2..400) {
            again = false
            loop@ for (i in a.indices) for (j in a.indices) {
                if (i == j) continue
                val x = a[i]; val y = a[j]
                val m = when {
                    x.top <= y.top && x.bottom >= y.bottom && x.left <= y.left && x.right >= y.right -> x
                    x.left == y.left && x.right == y.right && y.top in x.top..x.bottom + 1 -> CellRange(x.top, x.left, maxOf(x.bottom, y.bottom), x.right)
                    x.top == y.top && x.bottom == y.bottom && y.left in x.left..x.right + 1 -> CellRange(x.top, x.left, x.bottom, maxOf(x.right, y.right))
                    else -> null
                } ?: continue
                a[minOf(i, j)] = m; a.removeAt(maxOf(i, j)); again = true; break@loop
            }
        }
        return a
    }

    /** Aturan dilepas dari [rg]; yang hanya berlaku di sana hilang. */
    fun cleared(rules: List<SheetRule>, rg: CellRange): List<SheetRule> {
        if (rules.none { r -> r.areas.any { it.intersects(rg) } }) return rules
        return rules.mapNotNull { r ->
            if (r.areas.none { it.intersects(rg) }) return@mapNotNull r
            val a = joined(r.areas.flatMap { minus(it, rg) }); if (a.isEmpty()) null else placed(r, a)
        }
    }

    /**
     * Sel [src] (aturannya [of]) disalin sejauh (dr, dc) ke [to]: format bersyarat di tujuannya digantikan milik sumbernya,
     * seperti di Excel. Aturan yang sudah ada di [rules] diperluas, bukan digandakan.
     */
    fun pasted(rules: List<SheetRule>, of: List<SheetRule>, src: CellRange, to: CellRange, dr: Int, dc: Int): List<SheetRule> {
        val out = ArrayList(cleared(rules, to))
        for (r in of) {
            val cut = r.areas.filter { it.intersects(src) }.map { CellRange(maxOf(it.top, src.top) + dr, maxOf(it.left, src.left) + dc, minOf(it.bottom, src.bottom) + dr, minOf(it.right, src.right) + dc) }
                .mapNotNull { a -> if (a.intersects(to)) CellRange(maxOf(a.top, to.top), maxOf(a.left, to.left), minOf(a.bottom, to.bottom), minOf(a.right, to.right)) else null }
            if (cut.isEmpty()) continue
            var i = out.indexOfFirst { it.id == r.id }; val n = placed(r, joined(cut), SheetRule.CHANGED).copy(from = null, id = SheetRule.newId())
            if (i < 0) i = out.indexOfFirst { it.kind == n.kind && it.look == n.look && placed(it, n.areas).sameAs(n) }
            // rumusnya berlaku relatif: rentang yang bertambah tidak mengubah artinya di sel yang lain
            if (i >= 0) out[i] = placed(out[i], joined(out[i].areas + cut)) else out.add(n)
        }
        return out
    }

    /** Isi [rg] diteruskan dari baris (kolom) pertamanya. */
    fun filled(rules: List<SheetRule>, rg: CellRange, down: Boolean): List<SheetRule> {
        val src = if (down) CellRange(rg.top, rg.left, rg.top, rg.right) else CellRange(rg.top, rg.left, rg.bottom, rg.left)
        val to = if (down) CellRange(rg.top + 1, rg.left, rg.bottom, rg.right) else CellRange(rg.top, rg.left + 1, rg.bottom, rg.right)
        val out = ArrayList(cleared(rules, to))
        for (r in rules) {
            val cut = r.areas.filter { it.intersects(src) }.map { if (down) CellRange(rg.top + 1, maxOf(it.left, rg.left), rg.bottom, minOf(it.right, rg.right)) else CellRange(maxOf(it.top, rg.top), rg.left + 1, minOf(it.bottom, rg.bottom), rg.right) }
            val i = out.indexOfFirst { it.id == r.id }; if (cut.isEmpty() || i < 0) continue
            val a = joined(out[i].areas + cut); if (a.toSet() == r.areas.toSet()) out[i] = r else out[i] = placed(out[i], a)
        }
        return if (out == rules) rules else out
    }

    // ---------- draf pemulihan ----------

    private const val FS = '\u001E'; private const val LS = '\u001F'; private const val SS = '\u001D'
    private fun clean(t: String) = t.filter { it != FS && it != LS && it != SS }

    /** Satu aturan sebagai teks untuk draf. */
    fun encode(r: SheetRule): String {
        fun b(v: Boolean?) = if (v == null) "" else if (v) "1" else "0"
        val l = r.look; val k = r.bar; val f = r.from
        fun look(l: RuleLook) = listOf(l.fill, l.color, b(l.bold), b(l.italic), b(l.underline), b(l.strike), l.bL, l.bT, l.bR, l.bB, clean(l.fmt)).joinToString("$SS")
        return listOf(r.kind.name, r.ref(), look(l), b(r.stop), r.op.name, r.args.joinToString("$LS") { clean(it) }, clean(r.text), r.rank, b(r.percent), b(r.low), b(r.equal), r.dev, clean(r.period),
            r.points.joinToString("$LS") { "${it.type.name}$SS${b(it.gte)}$SS${clean(it.value)}" }, r.colors.joinToString("$LS"),
            if (k == null) "" else listOf(k.color, b(k.gradient), k.border, k.negative, k.negativeBorder, k.axis.name, k.axisColor, k.least, k.most, b(k.back), b(k.old)).joinToString("$SS"),
            clean(r.icons), r.glyphs?.joinToString("$LS") ?: "-", b(r.reverse), b(r.show), if (f == null) "" else listOf(f.block, f.at, f.xBlock, f.xAt, f.dxf).joinToString("$SS"), if (f == null) "" else look(f.look), r.state).joinToString("$FS")
    }
    /** null = teksnya rusak. */
    fun decode(t: String): SheetRule? = try {
        val v = t.split(FS)
        fun on(s: String) = s == "1"
        fun list(s: String) = if (s.isEmpty()) emptyList() else s.split(LS)
        fun flag(s: String): Boolean? = if (s.isEmpty()) null else on(s)
        fun look(s: String): RuleLook { val a = s.split(SS); return RuleLook(a[0].toInt(), a[1].toInt(), flag(a[2]), flag(a[3]), flag(a[4]), flag(a[5]), a[6].toInt(), a[7].toInt(), a[8].toInt(), a[9].toInt(), a[10]) }
        SheetRule(RuleKind.valueOf(v[0]), RuleXml.areas(v[1]), look(v[2]), on(v[3]), RuleOp.valueOf(v[4]), list(v[5]), v[6], v[7].toInt(), on(v[8]), on(v[9]), on(v[10]), v[11].toInt(), v[12],
            list(v[13]).map { p -> p.split(SS).let { RulePoint(RulePoint.Type.valueOf(it[0]), it[2], on(it[1])) } }, list(v[14]).map { it.toInt() },
            if (v[15].isEmpty()) null else v[15].split(SS).let { a -> RuleBar(a[0].toInt(), on(a[1]), a[2].toInt(), a[3].toInt(), a[4].toInt(), RuleBar.Axis.valueOf(a[5]), a[6].toInt(), a[7].toFloat(), a[8].toFloat(), on(a[9]), on(a[10])) },
            v[16], if (v[17] == "-") null else list(v[17]).map { it.toInt() }, on(v[18]), on(v[19]),
            if (v[20].isEmpty()) null else v[20].split(SS).map { it.toInt() }.let { RuleFrom(it[0], it[1], it[2], it[3], it[4], look(v[21])) }, v[22].toInt()).takeIf { it.areas.isNotEmpty() }
    } catch (_: Exception) { null }

    // ---------- keterangan ----------

    private val PERIODS = linkedMapOf(
        "today" to "hari ini", "yesterday" to "kemarin", "tomorrow" to "besok", "last7Days" to "7 hari terakhir", "thisWeek" to "minggu ini", "lastWeek" to "minggu lalu", "nextWeek" to "minggu depan",
        "thisMonth" to "bulan ini", "lastMonth" to "bulan lalu", "nextMonth" to "bulan depan")
    fun periods(): Map<String, String> = PERIODS

    /** [date] = pembandingnya tanggal. */
    fun word(op: RuleOp, date: Boolean = false): String = if (date) when (op) {
        RuleOp.GT -> "Sesudah"; RuleOp.GE -> "Mulai"; RuleOp.LT -> "Sebelum"; RuleOp.LE -> "Sampai"; RuleOp.BETWEEN -> "Antara"; RuleOp.OUTSIDE -> "Di luar"; RuleOp.EQ -> "Tepat pada"; RuleOp.NE -> "Bukan"
    } else when (op) {
        RuleOp.GT -> "Lebih dari"; RuleOp.GE -> "Lebih dari atau sama dengan"; RuleOp.LT -> "Kurang dari"; RuleOp.LE -> "Kurang dari atau sama dengan"
        RuleOp.BETWEEN -> "Antara"; RuleOp.OUTSIDE -> "Di luar"; RuleOp.EQ -> "Sama dengan"; RuleOp.NE -> "Tidak sama dengan"
    }

    /** Pembanding seperti dibaca orang: angka dengan pemisah ribuan, teks tanpa tanda kutip, selebihnya rumus. [date] = tulis nomor seri sebagai tanggal. */
    fun shown(a: String, date: Boolean = false, base: Int = 0): String {
        val t = a.trim(); DAY.matchEntire(t)?.let { m -> val n = m.groupValues[2]; return if (n.isEmpty() || n == "0") "hari ini" else if (m.groupValues[1] == "+") "$n hari lagi" else "$n hari lalu" }
        SheetNumber.parse(t)?.takeIf { t.none { c -> c == '$' || c == '%' } }?.let { v ->
            if (date && v in 1.0..2958465.0) return FormulaEngine.dateParts(v + base).let { String.format(java.util.Locale.ROOT, "%d/%d/%d", it[2], it[1], it[0]) }
            return java.text.NumberFormat.getNumberInstance(java.util.Locale("id", "ID")).apply { maximumFractionDigits = 6 }.format(v)
        }
        if (t.length >= 2 && t[0] == '"' && t.last() == '"' && !t.substring(1, t.length - 1).replace("\"\"", "").contains('"')) return "“" + t.substring(1, t.length - 1).replace("\"\"", "\"") + "”"
        return t
    }

    private val DAY = Regex("TODAY\\(\\)(?:([+-])([0-9]{1,5}))?", RegexOption.IGNORE_CASE)

    /** Satu kalimat pendek yang menjelaskan aturannya. */
    fun describe(r: SheetRule, date: Boolean = false, base: Int = 0): String {
        fun a(i: Int) = r.args.getOrNull(i)?.let { shown(it, date, base) }.orEmpty()
        val t = if (r.text.startsWith("=")) r.text.substring(1) else "“${r.text}”"
        return when (r.kind) {
            RuleKind.CELL -> word(r.op, date) + " " + a(0) + if (r.op == RuleOp.BETWEEN) " dan ${a(1)}" else if (r.op == RuleOp.OUTSIDE) " sampai ${a(1)}" else ""
            RuleKind.FORMULA -> "Rumus =" + r.args.firstOrNull().orEmpty()
            RuleKind.TOP -> "${r.rank}${if (r.percent) "%" else " nilai"} ${if (r.low) "terbawah" else "teratas"}"
            RuleKind.AVERAGE -> if (r.dev > 0) "${r.dev} simpangan baku di ${if (r.low) "bawah" else "atas"} rata-rata" else (if (r.low) "Di bawah" else "Di atas") + (if (r.equal) " atau sama dengan" else "") + " rata-rata"
            RuleKind.TWICE -> "Nilai yang berulang"
            RuleKind.UNIQUE -> "Nilai yang hanya muncul sekali"
            RuleKind.HAS -> "Berisi $t"; RuleKind.LACKS -> "Tidak berisi $t"; RuleKind.BEGINS -> "Diawali $t"; RuleKind.ENDS -> "Diakhiri $t"
            RuleKind.BLANK -> "Sel kosong"; RuleKind.FILLED -> "Sel yang berisi"; RuleKind.ERROR -> "Rumus yang galat"; RuleKind.SOUND -> "Sel tanpa galat"
            RuleKind.PERIOD -> "Tanggal ${PERIODS[r.period] ?: r.period}"
            RuleKind.SCALE -> if (r.colors.size > 2) "Skala tiga warna" else "Skala dua warna"
            RuleKind.BAR -> if (r.bar?.gradient == false) "Bilah data polos" else "Bilah data"
            RuleKind.ICONS -> RuleGlyphs.label(r.icons, r.glyphs != null)
        }
    }
}
