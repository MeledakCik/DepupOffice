package cloud.depup.office

import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Peta kunci sel → nilai tanpa objek pembungkus: dibaca ribuan kali per frame tanpa menyisakan sampah untuk GC. */
internal class LongMap<V : Any>(cap: Int = 512) {
    private var k = LongArray(cap); private var v = arrayOfNulls<Any>(cap)
    var size = 0; private set
    private fun at(key: Long, n: Int): Int { val h = key * -7046029254386353131L; return ((h xor (h ushr 32)).toInt()) and (n - 1) }
    @Suppress("UNCHECKED_CAST")
    operator fun get(key: Long): V? { var i = at(key, k.size); while (true) { val x = v[i] ?: return null; if (k[i] == key) return x as V; i = (i + 1) and (k.size - 1) } }
    operator fun set(key: Long, x: V) {
        if (size * 2 >= k.size) { val a = k; val b = v; k = LongArray(a.size * 2); v = arrayOfNulls(a.size * 2); size = 0; for (i in a.indices) b[i]?.let { put(a[i], it) } }
        put(key, x)
    }
    private fun put(key: Long, x: Any) { var i = at(key, k.size); while (v[i] != null) { if (k[i] == key) { v[i] = x; return }; i = (i + 1) and (k.size - 1) }; k[i] = key; v[i] = x; size++ }
    fun clear() { if (size == 0) return; if (k.size > 8192) { k = LongArray(512); v = arrayOfNulls(512) } else java.util.Arrays.fill(v, null); size = 0 }
}

/** Hasil semua aturan untuk satu sel. */
class RuleHit internal constructor(val look: RuleLook, val bar: Bar?, /** Nomor [RuleGlyphs]; -1 = tanpa ikon. */ val icon: Int, /** Isi selnya ikut ditulis. */ val show: Boolean) {
    /** Bilah dari [a] ke [b] (0..1 lebar sel); [axis] < 0 = tanpa sumbu. [back] = memanjang ke kiri. */
    data class Bar(val color: Int, val edge: Int, val gradient: Boolean, val a: Float, val b: Float, val axis: Float, val axisColor: Int, val back: Boolean)

    private var base: CellStyle? = null; private var over: CellStyle? = null
    private var more: IdentityHashMap<CellStyle, CellStyle>? = null
    /** Gaya sel [st] di bawah aturan ini; hasilnya dipakai ulang. */
    fun on(st: CellStyle): CellStyle {
        if (look.none) return st
        if (base === st) return over!!
        val had = more?.get(st)
        val o = had ?: CellStyle.intern(look.on(st))
        if (had == null) { val m = more; if (m != null) { if (m.size > 200) m.clear(); m[st] = o } else if (base != null) more = IdentityHashMap<CellStyle, CellStyle>().also { it[base!!] = over!!; it[st] = o } }
        base = st; over = o; return o
    }
    val none get() = this === NONE
    override fun equals(other: Any?) = other is RuleHit && icon == other.icon && show == other.show && bar == other.bar && look == other.look
    override fun hashCode() = (look.hashCode() * 31 + bar.hashCode()) * 31 + icon

    companion object { val NONE = RuleHit(RuleLook.NONE, null, -1, true) }
}

/**
 * Menghitung format bersyarat lembar [s]. Yang dihitung hanya sel yang ditanyakan, dan hasilnya disimpan sampai isinya
 * berubah ([stale]). Di layar, pekerjaannya dijatah per frame ([frame]): lembar seratus ribu baris atau rumus yang berat
 * tidak pernah menahan gulirannya; sampai selesai ([waiting]) yang tampil adalah hasil sebelumnya. [eager] = tanpa jatah
 * (cetak, ekspor, hitungan di latar).
 */
class RuleRun(private val book: BookEngine, private val s: SheetData, private val eager: Boolean = false, private val day: () -> Double = SheetFilters::today, private val rules: () -> List<SheetRule> = { s.rules }) {
    private var of: List<SheetRule>? = null
    private var list: List<Live> = emptyList()
    private var pools: List<Pool> = emptyList()
    private var cells = LongMap<RuleHit>(); private var was = LongMap<RuleHit>()
    private var deadline = if (eager) Long.MAX_VALUE else 0L
    private var today = 0.0
    private var spills: List<CellRange>? = null
    private val en get() = book.of(s)

    /** Masih ada yang belum terhitung sejak [frame] terakhir. */
    var waiting = false; private set
    /** Bertambah setiap kali aturan atau isinya berubah. */
    var turn = 0; private set
    /** Ada aturan yang mengganti format angka. */
    var formats = false; private set
    val empty: Boolean get() { sync(); return list.isEmpty() }

    private fun spent() = !eager && System.nanoTime() > deadline

    /**
     * Awal frame: paling lama [ms] milidetik dipakai untuk menghitung. Yang dijatah hanya waktu menghitungnya, bukan waktu
     * sejak frame dimulai: di ponsel yang menggambar bagian pertamanya saja sudah lama, kolom beku yang digambar belakangan
     * akan selalu kehabisan waktu dan kisinya digambar ulang tanpa akhir.
     */
    fun frame(ms: Float) { waiting = false; left = (ms * 1e6f).toLong() }
    private var left = 0L
    private fun timed(r: Int, c: Int): RuleHit? {
        if (eager) return calc(r, c)
        if (left <= 0L) return null
        val t = System.nanoTime(); deadline = t + left
        try { return calc(r, c) } finally { left -= System.nanoTime() - t }
    }

    /** Isi lembar berubah: hasil lama tetap tampil sampai yang baru selesai dihitung. */
    fun stale() { if (of.isNullOrEmpty()) return; renew(); for (p in pools) p.redo(); for (l in list) l.redo() }
    private fun renew() { turn++; val t = was; was = cells; cells = t; cells.clear(); spills = null; today = day() }

    /** Susunan lembar berubah (baris bergeser, lembar lain): hasil lama tidak menunjuk sel yang sama lagi. */
    fun forget() { of = null; cells.clear(); was.clear(); for (p in pools) p.redo() }

    private fun sync() {
        val r = rules(); if (r === of) return
        of = r; renew()
        val old = pools; val made = ArrayList<Pool>()
        fun pool(a: List<CellRange>, words: Boolean) = made.firstOrNull { it.words == words && it.areas == a } ?: (old.firstOrNull { it.words == words && it.areas == a } ?: Pool(a, words)).also { made.add(it) }
        list = r.filter { it.areas.isNotEmpty() }.map { x -> Live(x, when { x.kind == RuleKind.TWICE || x.kind == RuleKind.UNIQUE -> pool(x.areas, true); x.kind.graded || x.kind == RuleKind.TOP || x.kind == RuleKind.AVERAGE -> pool(x.areas, false); else -> null }) }
        pools = made; formats = r.any { it.look.fmt.isNotEmpty() }
    }

    /** Hasil untuk sel (r, c); sel gabungan ditanyakan lewat sel kiri-atasnya. */
    fun at(r: Int, c: Int): RuleHit {
        sync(); if (list.isEmpty()) return RuleHit.NONE
        val k = SheetData.cellKey(r, c)
        cells[k]?.let { return it }
        var any = false; for (l in list) if (l.near(r, c)) { any = true; break }
        if (!any) return RuleHit.NONE
        val h = timed(r, c) ?: run { waiting = true; return was[k] ?: RuleHit.NONE }
        if (cells.size > 60_000) cells.clear()
        cells[k] = h; return h
    }
    /** Aturan yang berlaku di rentang [rg], menurut keutamaannya. */
    fun touching(rg: CellRange): List<SheetRule> = rules().filter { r -> r.areas.any { it.intersects(rg) } }

    /** Banyaknya sel yang terkena aturan [i] (untuk keterangan di layar pengaturan). Hanya untuk [eager]; berhenti bila [stop]. */
    fun tally(i: Int, stop: () -> Boolean = { false }): Int {
        sync(); val l = list.getOrNull(i) ?: return 0; var n = 0
        for (a in l.rule.areas) for (r in a.top..min(a.bottom, s.rows.size - 1)) { if (r and 255 == 0 && stop()) return -1; for (c in a.left..min(a.right, s.cols - 1)) if (l.test(r, c, value(r, c)) == HIT) n++ }
        return n
    }

    private fun value(r: Int, c: Int): Any? = book.value(s, r, c)

    /** null = jatah waktunya habis di tengah jalan. */
    private fun calc(r: Int, c: Int): RuleHit? {
        var look = RuleLook.NONE; var bar: RuleHit.Bar? = null; var icon = -1; var show = true; var barred = false; var signed = false; var hits = 0; var one: Live? = null
        var read = false; var v: Any? = null
        for (l in list) {
            if (!l.near(r, c) || !l.rule.has(r, c)) continue
            if (!read) { read = true; v = value(r, c) }
            val t = l.test(r, c, v)
            if (t == WAIT) return null
            if (t != HIT) continue
            val u = l.rule
            when (u.kind) {
                RuleKind.SCALE -> { look = look.plus(RuleLook(fill = l.shade(v as Double))); hits++ }
                RuleKind.BAR -> if (!barred) { barred = true; bar = l.stripe(v as Double); if (!u.show) show = false; hits++ }
                RuleKind.ICONS -> if (!signed) { signed = true; icon = l.glyph(v as Double); if (!u.show) show = false; hits++ }
                else -> { look = look.plus(u.look); hits++; one = l }
            }
            if (u.stop) break
        }
        if (hits == 0) return RuleHit.NONE
        if (hits == 1 && one != null) return one.solo
        return if (look.none && bar == null && icon < 0 && show) RuleHit.NONE else RuleHit(look, bar, icon, show)
    }

    // ---------- satu aturan ----------

    private inner class Live(val rule: SheetRule, val pool: Pool?) {
        private val top = rule.top; private val left = rule.left
        private val bottom = rule.areas.maxOf { it.bottom }; private val right = rule.areas.maxOf { it.right }
        fun near(r: Int, c: Int) = r in top..bottom && c in left..right
        val solo: RuleHit by lazy(LazyThreadSafetyMode.NONE) { if (rule.look.none) RuleHit.NONE else RuleHit(rule.look, null, -1, true) }

        // berlaku sampai isinya berubah
        private var ready = false; private var dead = false
        /** Pembanding: nilainya bila sama untuk semua sel, kalau tidak pohon rumusnya. */
        private val fixed = arrayOfNulls<Any?>(2); private val trees = arrayOfNulls<Tree>(2)
        private var needle: ((String) -> Boolean)? = null
        private var lim = DoubleArray(0); private var cut = 0.0; private var lo = 0.0; private var hi = 0.0
        fun redo() { ready = false; at = 0 }

        fun test(r: Int, c: Int, v: Any?): Int {
            if (!ready) { if (pool != null && !pool.fill() || !set()) return WAIT; ready = true; at = 0 }
            if (dead) return MISS
            return if (when (rule.kind) {
                    RuleKind.CELL -> cell(r, c, v)
                    RuleKind.FORMULA -> truth(arg(0, r, c))
                    RuleKind.TOP -> v is Double && if (rule.low) v <= cut else v >= cut
                    RuleKind.AVERAGE -> v is Double && (if (v == cut || en.near(v, cut)) rule.equal && rule.dev == 0 else if (rule.low) v < cut else v > cut)
                    RuleKind.TWICE -> word(v).let { it != 0L && pool!!.times(it) > 1 }
                    RuleKind.UNIQUE -> word(v).let { it != 0L && pool!!.times(it) == 1 }
                    RuleKind.HAS, RuleKind.LACKS, RuleKind.BEGINS, RuleKind.ENDS -> {
                        val f = needle ?: arg(0, r, c).let { x -> if (x is FormulaEngine.FErr) null else finder(plain(x)) }
                        val got = if (v is FormulaEngine.FErr || f == null) null else f(plain(v))
                        if (rule.kind == RuleKind.LACKS) got != true else got == true
                    }
                    RuleKind.BLANK -> v !is FormulaEngine.FErr && plain(v).isBlank()
                    RuleKind.FILLED -> v !is FormulaEngine.FErr && !plain(v).isBlank()
                    RuleKind.ERROR -> v is FormulaEngine.FErr && v !== FormulaEngine.LATER
                    RuleKind.SOUND -> v !is FormulaEngine.FErr
                    RuleKind.PERIOD -> v is Double && (v + book.dateBase).let { it >= lo && it < hi }
                    RuleKind.SCALE, RuleKind.BAR -> v is Double
                    RuleKind.ICONS -> v is Double && glyph(v) != -2
                }) HIT else MISS
        }

        private fun plain(v: Any?): String = when (v) { null -> ""; is String -> v; is FormulaEngine.FErr -> v.code; else -> en.str(v) }
        private fun truth(v: Any?) = when (v) { is Boolean -> v; is Double -> v != 0.0; else -> false }

        private fun cell(r: Int, c: Int, v: Any?): Boolean {
            if (v is FormulaEngine.FErr) return false
            val a = arg(0, r, c); if (a is FormulaEngine.FErr) return false
            val e = en; val x = e.compareValues(v, a)
            return when (rule.op) {
                RuleOp.GT -> x > 0; RuleOp.GE -> x >= 0; RuleOp.LT -> x < 0; RuleOp.LE -> x <= 0; RuleOp.EQ -> x == 0; RuleOp.NE -> x != 0
                else -> {
                    val b = arg(1, r, c); if (b is FormulaEngine.FErr) return false
                    // batas yang tertukar tetap berarti sama, seperti di Excel
                    val y = e.compareValues(v, b); val inside = if (e.compareValues(a, b) <= 0) x >= 0 && y <= 0 else x <= 0 && y >= 0
                    if (rule.op == RuleOp.BETWEEN) inside else !inside
                }
            }
        }

        private fun arg(i: Int, r: Int, c: Int): Any? { val t = trees[i] ?: return fixed[i]; return en.ruleAt(t, r, c, r - top, c - left) }

        private var at = 0
        /** false = jatah waktu habis di antara dua batasnya; dilanjutkan pada panggilan berikutnya. */
        private fun set(): Boolean {
            dead = false; val e = en
            val words = if (rule.kind.textual) (if (rule.text.startsWith("=") && rule.text.length > 1) listOf(rule.text.substring(1)) else emptyList()) else rule.args
            for (i in 0..1) {
                trees[i] = null; fixed[i] = null
                val f = words.getOrNull(i)?.trim(); if (f.isNullOrEmpty()) { if (i == 0 && (rule.kind == RuleKind.CELL || rule.kind == RuleKind.FORMULA)) dead = true; continue }
                val n = e.settled(FormulaEngine.tree("=$f").root); val t = Tree(n)
                if (e.still(n)) fixed[i] = e.ruleAt(t, top, left, 0, 0) else trees[i] = t
            }
            if (rule.kind.textual) needle = if (words.isNotEmpty()) null else if (rule.text.isEmpty()) { { false } } else finder(rule.text)
            if (rule.kind == RuleKind.PERIOD) SheetFilters.span(rule.period, today).let { if (it == null) dead = true else { lo = it.first; hi = it.second } }
            val p = pool ?: return true
            if (!p.words && p.count == 0) { dead = true; return true }
            when (rule.kind) {
                RuleKind.TOP -> { val k = (if (rule.percent) floor(p.count * min(rule.rank, 100) / 100.0).toInt() else rule.rank).coerceIn(1, p.count); cut = if (rule.low) p.nth(k - 1) else p.nth(p.count - k) }
                RuleKind.AVERAGE -> cut = p.mean + (if (rule.dev > 0) p.deviation * rule.dev * (if (rule.low) -1 else 1) else 0.0)
                RuleKind.SCALE, RuleKind.BAR, RuleKind.ICONS -> {
                    val n = rule.points.size; if (at == 0 || lim.size != n) { at = 0; lim = DoubleArray(n) }
                    while (at < n) { lim[at] = limit(rule.points[at], p, e); at++; if (at < n && spent()) return false }
                    if (n == 0 || lim.any { it.isNaN() }) { dead = true; return true }
                    lo = lim.first(); hi = lim.last()
                }
                else -> {}
            }
            return true
        }

        private fun finder(t: String): (String) -> Boolean = when (rule.kind) {
            RuleKind.BEGINS -> { x -> x.startsWith(t, true) }
            RuleKind.ENDS -> { x -> x.endsWith(t, true) }
            // SEARCH mengenal * dan ?
            else -> if (t.none { it == '*' || it == '?' || it == '~' }) { x -> x.contains(t, true) } else FxArgs.like("*$t*")
        }

        /** Nilai titik acuan [q]; NaN = tidak bisa dihitung. */
        private fun limit(q: RulePoint, p: Pool, e: FormulaEngine): Double {
            fun num(): Double = q.value.trim().let { t -> t.toDoubleOrNull() ?: SheetNumber.parse(t) ?: (if (t.isEmpty()) null else e.ruleAt(FormulaEngine.tree("=" + t.removePrefix("=")), top, left, 0, 0).let { v -> if (v == null) 0.0 else v as? Double }) ?: Double.NaN }
            return when (q.type) {
                RulePoint.Type.MIN -> p.least; RulePoint.Type.MAX -> p.most
                RulePoint.Type.AUTO_MIN -> min(0.0, p.least); RulePoint.Type.AUTO_MAX -> max(0.0, p.most)
                RulePoint.Type.NUM, RulePoint.Type.FORMULA -> num()
                RulePoint.Type.PERCENT -> num().let { p.least + (p.most - p.least) * it / 100 }
                RulePoint.Type.PERCENTILE -> num().let { if (it.isNaN()) it else p.percentile((it / 100).coerceIn(0.0, 1.0)) }
            }
        }

        fun shade(v: Double): Int {
            val n = min(lim.size, rule.colors.size); if (n == 0) return 0
            if (n == 1 || v <= lim[0]) return rule.colors[0]
            for (i in 1 until n) if (v < lim[i] || i == n - 1) {
                val a = lim[i - 1]; val b = lim[i]
                return mix(rule.colors[i - 1], rule.colors[i], if (b <= a) 1.0 else ((v - a) / (b - a)).coerceIn(0.0, 1.0))
            }
            return rule.colors[n - 1]
        }

        fun stripe(v: Double): RuleHit.Bar? {
            val b = rule.bar ?: return null
            fun bar(from: Float, to: Float, axis: Float, neg: Boolean): RuleHit.Bar {
                val color = if (neg && b.negative != 0) b.negative else b.color
                val edge = if (b.border == 0) 0 else if (neg && b.negativeBorder != 0) b.negativeBorder else b.border
                val left = (from > to) != b.back; val x = min(from, to); val y = max(from, to)
                return if (b.back) RuleHit.Bar(color, edge, b.gradient, 1f - y, 1f - x, if (axis < 0f) axis else 1f - axis, b.axisColor, left) else RuleHit.Bar(color, edge, b.gradient, x, y, axis, b.axisColor, left)
            }
            if (b.axis == RuleBar.Axis.NONE || b.old) {
                val t = if (hi > lo) ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) else if (v >= hi) 1.0 else 0.0
                val len = b.least + (b.most - b.least) * t.toFloat()
                return if (len <= 0f) null else bar(0f, len, -1f, !b.old && v < 0)
            }
            val z = if (b.axis == RuleBar.Axis.MIDDLE) 0.5f else if (lo >= 0) 0f else if (hi <= 0) 1f else (-lo / (hi - lo)).toFloat()
            val axis = if (z > 0f) z else -1f
            // tanpa nilai negatif pun batas bawah bisa di atas nol: bilahnya dimulai dari sana
            val t = if (v < 0) { val far = if (hi < 0 && b.axis == RuleBar.Axis.AUTO) hi else 0.0; if (lo >= far) 0.0 else ((far - v) / (far - lo)).coerceIn(0.0, 1.0) }
                else { val near = if (lo > 0 && b.axis == RuleBar.Axis.AUTO) lo else 0.0; if (hi <= near) (if (v > near || v >= hi && hi > 0) 1.0 else 0.0) else ((v - near) / (hi - near)).coerceIn(0.0, 1.0) }
            val len = (if (z == 0f && v >= 0) b.least + (b.most - b.least) * t.toFloat() else t.toFloat() * b.most)
            if (v < 0) return if (z <= 0f) null else bar(z, z - z * len, axis, true)
            if (len <= 0f && axis < 0f) return null
            return bar(z, z + (1f - z) * len, axis, false)
        }

        fun glyph(v: Double): Int {
            val g = rule.glyphs ?: RuleGlyphs.of(rule.icons)?.glyphs?.asList() ?: return -2
            var i = min(lim.size, g.size) - 1
            while (i > 0 && !(if (rule.points[i].gte) v >= lim[i] || en.near(v, lim[i]) else v > lim[i] && !en.near(v, lim[i]))) i--
            return if (rule.reverse && rule.glyphs == null) g[g.size - 1 - i] else g[i]
        }
    }

    // ---------- isi sebuah rentang ----------

    /**
     * Angka ([words] = false) atau hitungan tiap isi yang berbeda di [areas], dikumpulkan sedikit demi sedikit. Isi yang
     * teksnya masih objek yang sama dengan pengumpulan sebelumnya tidak diuraikan lagi: menghitung ulang seratus ribu
     * angka setelah satu sel diubah hanya sekejap.
     */
    private inner class Pool(val areas: List<CellRange>, val words: Boolean) {
        private var done = false; private var area = 0; private var row = -1; private var n = 0
        private var seen = arrayOfNulls<String>(0); private var got = LongArray(0)
        private var num = DoubleArray(0); var count = 0; private set
        var least = 0.0; private set; var most = 0.0; private set
        private var sum = 0.0
        val mean get() = if (count == 0) 0.0 else sum / count
        val deviation: Double get() { if (count < 2) return 0.0; val m = mean; var q = 0.0; for (i in 0 until count) { val d = num[i] - m; q += d * d }; return sqrt(q / (count - 1)) }
        // hitungan isi yang sama: tabel hash terbuka atas sidik 64-bit
        private var keys = LongArray(0); private var times = IntArray(0); private var kinds = 0

        fun redo() { done = false; area = 0; row = -1; n = 0; count = 0; sum = 0.0 }

        /** false = jatah waktu habis; dilanjutkan pada panggilan berikutnya. */
        fun fill(): Boolean {
            if (done) return true
            if (area == 0 && row < 0) { n = 0; count = 0; least = Double.POSITIVE_INFINITY; most = Double.NEGATIVE_INFINITY; sum = 0.0; if (words) { java.util.Arrays.fill(times, 0); kinds = 0 }; if (spills == null) spills = en.spills() }
            val rows = s.rows.size; val e = en; var tick = 0
            while (area < areas.size) {
                val a = areas[area]; if (row < a.top) row = a.top
                val z = min(a.bottom, rows - 1); val wet = spills!!.any { it.intersects(a) }
                while (row <= z) {
                    val line = s.rows[row]; val last = if (wet) min(a.right, s.cols - 1) else min(a.right, line.size - 1)
                    for (c in a.left..last) take(e, row, c, line.getOrNull(c), wet)
                    row++; tick += last - a.left + 2
                    if (tick >= 256) { tick = 0; if (spent()) return false }
                }
                area++; row = -1
            }
            if (count == 0) { least = 0.0; most = 0.0 }
            if (seen.size > n * 2 + 1024) { seen = seen.copyOf(n); got = got.copyOf(n) }
            done = true; return true
        }

        private fun take(e: FormulaEngine, r: Int, c: Int, x: SheetCell?, wet: Boolean) {
            val t = x?.valStr
            if (t.isNullOrEmpty()) { if (wet) value(r, c)?.let { add(it) }; return }
            if (t[0] == '=' || x.keep != null) { add(value(r, c)); return }
            val i = n++
            if (i < seen.size && seen[i] === t) { val k = got[i]; if (words) tally(k) else { val d = java.lang.Double.longBitsToDouble(k); if (!d.isNaN()) put(d) }; return }
            val v = e.literal(t); val k = if (words) word(v) else java.lang.Double.doubleToRawLongBits(v as? Double ?: Double.NaN)
            if (i < KEEP) { if (i >= seen.size) { val m = max(1024, seen.size * 2); seen = seen.copyOf(m); got = got.copyOf(m) }; seen[i] = t; got[i] = k }
            if (words) tally(k) else if (v is Double) put(v)
        }
        private fun add(v: Any?) { if (words) word(v).let { if (it != 0L) tally(it) } else if (v is Double) put(v) }
        private fun put(d: Double) { if (count == num.size) num = num.copyOf(max(64, count * 2)); num[count++] = d; sum += d; if (d < least) least = d; if (d > most) most = d }

        private fun slot(k: Long): Int { var i = ((k xor (k ushr 32)).toInt()) and (keys.size - 1); while (times[i] != 0 && keys[i] != k) i = (i + 1) and (keys.size - 1); return i }
        private fun tally(k: Long) {
            if (kinds * 2 >= keys.size) { val a = keys; val b = times; keys = LongArray(max(256, a.size * 2)); times = IntArray(keys.size); for (i in a.indices) if (b[i] != 0) { val j = slot(a[i]); keys[j] = a[i]; times[j] = b[i] } }
            val i = slot(k); if (times[i] == 0) { keys[i] = k; kinds++ }; times[i]++
        }
        fun times(k: Long): Int = if (keys.isEmpty()) 0 else times[slot(k)]

        // angka ke-k tanpa mengurutkan semuanya
        private var work = DoubleArray(0)
        fun nth(k: Int): Double {
            if (work.size < count) work = DoubleArray(count)
            System.arraycopy(num, 0, work, 0, count); return pick(work, count, k.coerceIn(0, count - 1))
        }
        fun percentile(p: Double): Double { val x = p * (count - 1); val i = floor(x + 1e-9).toInt().coerceIn(0, count - 1); val a = nth(i); val f = x - i; return if (f <= 1e-9 || i + 1 >= count) a else a + (nth(i + 1) - a) * f }
    }

    companion object {
        private const val HIT = 1; private const val MISS = 0; private const val WAIT = -1
        /** Sebanyak ini isi yang diingat hasil uraiannya. */
        private const val KEEP = 400_000

        /** Isi sel → sidik untuk membandingkan "nilai yang berulang"; 0 = kosong. Teks berupa angka sama dengan angkanya, seperti di Excel —
         *  kecuali yang lebih dari 15 angka (nomor KTP, rekening): di sini dibandingkan utuh, tidak dibulatkan. */
        internal fun word(v: Any?): Long = when (v) {
            null -> 0L
            is Double -> spread(java.lang.Double.doubleToLongBits(if (v == 0.0) 0.0 else FxMath.clean(v)))
            is Boolean -> if (v) 11L else 13L
            is String -> (if (v.length in 1..15 && (v[0] != '0' || v.length == 1) && v.all { it in '0'..'9' }) v.toDoubleOrNull() else null)?.let { word(it) } ?: text(v, 7L)
            is FormulaEngine.FErr -> text(v.code, 17L)
            else -> text(v.toString(), 19L)
        }
        private fun spread(x: Long): Long { var h = x * -4417276706812531889L; h = h xor (h ushr 29); h *= -7046029254386353131L; h = h xor (h ushr 32); return if (h == 0L) 1L else h }
        private fun text(t: String, seed: Long): Long { var h = seed * -3750763034362895579L; for (ch in t) h = (h xor Character.toLowerCase(ch).code.toLong()) * 1099511628211L; return spread(h) }

        /** Warna di antara [a] dan [b]. */
        fun mix(a: Int, b: Int, t: Double): Int {
            fun ch(s: Int): Int { val x = (a ushr s) and 255; val y = (b ushr s) and 255; return Math.round(x + (y - x) * t).toInt().coerceIn(0, 255) shl s }
            return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
        }

        /** Nilai yang akan berada di urutan [k] bila [a] (n pertama) diurutkan; [a] diacak-acak. */
        internal fun pick(a: DoubleArray, n: Int, k: Int): Double {
            var lo = 0; var hi = n - 1
            while (lo < hi) {
                val m = (lo + hi) ushr 1; val x = a[lo]; val y = a[m]; val z = a[hi]
                val p = if (x < y) (if (y < z) y else if (x < z) z else x) else (if (x < z) x else if (y < z) z else y)
                var i = lo; var j = hi
                while (i <= j) { while (a[i] < p) i++; while (a[j] > p) j--; if (i <= j) { val t = a[i]; a[i] = a[j]; a[j] = t; i++; j-- } }
                if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
            }
            return a[k]
        }
    }
}
