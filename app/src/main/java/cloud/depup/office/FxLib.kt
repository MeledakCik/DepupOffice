package cloud.depup.office

import cloud.depup.office.FormulaEngine.Companion.CALC
import cloud.depup.office.FormulaEngine.Companion.DIV0
import cloud.depup.office.FormulaEngine.Companion.LATER
import cloud.depup.office.FormulaEngine.Companion.NA
import cloud.depup.office.FormulaEngine.Companion.NUM
import cloud.depup.office.FormulaEngine.Companion.REF
import cloud.depup.office.FormulaEngine.Companion.VALUE
import cloud.depup.office.FormulaEngine.Companion.dateParts
import cloud.depup.office.FormulaEngine.Companion.serial
import cloud.depup.office.FormulaEngine.ErrEx
import cloud.depup.office.FormulaEngine.FErr
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** Larik angka yang bertambah, tanpa membungkus tiap angka menjadi objek. */
internal class Dbl {
    var a = DoubleArray(16); var n = 0
    fun add(v: Double) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    fun done(): DoubleArray = a.copyOf(n)
}

/** Argumen satu pemanggilan fungsi: argumen satu nilai sudah dihitung; rentang & larik apa adanya (lihat [FxLib.Fn.cls]). */
internal class FxArgs(val e: FormulaEngine, val n: List<Node>, private val v: Array<Any?>) {
    val size get() = n.size
    fun has(i: Int) = i < n.size && n[i] !is Miss
    fun err(x: FErr): Nothing = throw ErrEx(x)

    fun raw(i: Int): Any? = v[i]
    fun any(i: Int): Any? = e.scalar(v[i])
    fun num(i: Int): Double = e.num(v[i])
    fun num(i: Int, def: Double): Double = if (has(i)) num(i) else def
    fun int(i: Int): Int = num(i).let { x -> if (abs(x) > 2e9) err(NUM); FxMath.cut(x).toInt() }
    fun int(i: Int, def: Int): Int = if (has(i)) int(i) else def
    fun str(i: Int): String = e.str(v[i])
    fun str(i: Int, def: String): String = if (has(i)) str(i) else def
    fun bool(i: Int, def: Boolean = false): Boolean = if (has(i)) e.bool(v[i]) else def
    fun arr(i: Int): Arr = e.arr(v[i])
    fun rng(i: Int): RangeV = v[i] as? RangeV ?: err(VALUE)
    fun lam(i: Int): Lam = v[i] as? Lam ?: err(VALUE)

    inline fun walk(x: Any?, f: (Any?) -> Unit) {
        when (x) {
            is RangeV -> { val b = x.lastRow; val r = x.lastCol; for (rr in x.r1..b) for (cc in x.c1..r) f(x.at(rr, cc)) }
            is Arr -> for (y in x.v) f(y)
            else -> f(x)
        }
    }
    inline fun each(i: Int, f: (Any?) -> Unit) = walk(raw(i), f)

    /** Angka menurut aturan SUM: di dalam rentang/larik hanya sel angka, argumen langsung dikonversi, galat diteruskan. */
    inline fun nums(from: Int = 0, to: Int = size - 1, f: (Double) -> Unit) {
        for (i in from..to) when (val x = raw(i)) {
            is RangeV, is Arr -> walk(x) { y -> if (y is Double) f(y) else if (y is FErr) err(y) }
            null -> if (!has(i)) f(0.0)
            else -> f(e.num(x))
        }
    }
    fun list(from: Int = 0, to: Int = size - 1): DoubleArray { val d = Dbl(); nums(from, to) { d.add(it) }; return d.done() }
    fun sorted(from: Int = 0, to: Int = size - 1): DoubleArray = list(from, to).also { it.sort() }
    /** Aturan AVERAGEA: teks di dalam rentang = 0, TRUE = 1. */
    fun listA(from: Int = 0): DoubleArray {
        val d = Dbl()
        for (i in from until size) when (val x = raw(i)) {
            is RangeV, is Arr -> walk(x) { y -> when (y) { is Double -> d.add(y); is Boolean -> d.add(if (y) 1.0 else 0.0); is String -> d.add(0.0); is FErr -> err(y) } }
            null -> if (!has(i)) d.add(0.0)
            else -> d.add(e.num(x))
        }
        return d.done()
    }
    /** Pasangan angka dua deret yang sama panjang; pasangan yang salah satunya bukan angka dilewati. */
    fun pairs(i: Int, j: Int): Pair<DoubleArray, DoubleArray> {
        val a = arr(i); val b = arr(j); if (a.tall * a.wide != b.tall * b.wide) err(NA)
        val x = Dbl(); val y = Dbl()
        for (k in 0 until minOf(a.v.size, b.v.size)) { val p = a.v[k]; val q = b.v[k]; if (p is FErr) err(p); if (q is FErr) err(q); if (p is Double && q is Double) { x.add(p); y.add(q) } }
        return x.done() to y.done()
    }

    // ---------- tanggal ----------

    val base get() = e.src.dateBase()
    /** Nomor seri hari (selalu hitungan 1900) dari argumen [i]. */
    fun day(i: Int): Double = floor(num(i)).let { if (it < 0) err(NUM) else it + base }
    fun back(serial: Double): Double = (serial - base).also { if (it < 0 || serial > 2958465) err(NUM) }
    fun holidays(i: Int): Set<Double> { val s = HashSet<Double>(); if (has(i)) nums(i, i) { s.add(floor(it) + base) }; return s }

    // ---------- syarat & pencarian ----------

    /** Syarat SUMIF/COUNTIF: ">100", "<>x", "=teks", "teks*", ">25/12/2026", atau nilai langsung. */
    fun test(c: Any?): (Any?) -> Boolean {
        if (c is Double) return { v -> v is Double && (v == c || e.near(v, c)) || (v is String && e.src.number(v) == c) }
        if (c is Boolean) return { v -> v == c }
        if (c is FErr) return { v -> v is FErr && v.code == c.code }
        val s = c?.toString() ?: return { v -> v is Double && v == 0.0 }        // rujukan ke sel kosong = 0
        val op = OPS.firstOrNull { s.startsWith(it) } ?: ""
        val rest = s.substring(op.length)
        val n = e.src.number(rest) ?: CellEntry.serialOf(rest, base)
        if (n != null) return when (op) {
            "", "=" -> { v -> v is Double && (v == n || e.near(v, n)) || (v is String && e.src.number(v) == n) }
            "<>" -> { v -> !(v is Double && (v == n || e.near(v, n)) || (v is String && e.src.number(v) == n)) }
            "<" -> { v -> v is Double && v < n && !e.near(v, n) }
            ">" -> { v -> v is Double && v > n && !e.near(v, n) }
            "<=" -> { v -> v is Double && (v <= n || e.near(v, n)) }
            else -> { v -> v is Double && (v >= n || e.near(v, n)) }
        }
        if (rest.equals("TRUE", true) || rest.equals("FALSE", true)) { val b = rest.equals("TRUE", true); if (op == "" || op == "=") return { v -> v == b }; if (op == "<>") return { v -> v != b } }
        if (rest.isEmpty()) return when (op) { "" -> { v -> v == null || v == "" }; "=" -> { v -> v == null }; "<>" -> { v -> v != null }; else -> { _ -> false } }
        val m = like(rest)
        fun t(v: Any?) = when (v) { is String -> v; is FErr -> v.code; else -> null }
        return when (op) {
            "", "=" -> { v -> t(v)?.let(m) == true }
            "<>" -> { v -> t(v)?.let(m) != true }
            "<" -> { v -> v is String && v.compareTo(rest, true) < 0 }
            ">" -> { v -> v is String && v.compareTo(rest, true) > 0 }
            "<=" -> { v -> v is String && v.compareTo(rest, true) <= 0 }
            else -> { v -> v is String && v.compareTo(rest, true) >= 0 }
        }
    }

    /** Sel yang memenuhi semua pasangan (rentang, syarat) mulai argumen [k0]. Mengembalikan banyaknya sel kosong di luar isi lembar yang juga cocok. */
    inline fun where(k0: Int, f: (Int, Int) -> Unit): Double {
        val m = (size - k0) / 2
        if (m == 0 || (size - k0) % 2 != 0) err(FormulaEngine.ERROR)
        val rs = Array(m) { rng(k0 + it * 2) }; val ts = Array(m) { test(any(k0 + it * 2 + 1)) }
        var h = 0; var w = 0
        for (r in rs) { if (r.h != rs[0].h || r.w != rs[0].w) err(VALUE); h = maxOf(h, r.lastRow - r.r1 + 1); w = maxOf(w, r.lastCol - r.c1 + 1) }
        h = minOf(h, rs[0].h); w = minOf(w, rs[0].w)
        for (i in 0 until h) for (j in 0 until w) {
            var ok = true; var k = 0
            while (ok && k < m) { ok = ts[k](rs[k].at(rs[k].r1 + i, rs[k].c1 + j)); k++ }
            if (ok) f(i, j)
        }
        val rest = rs[0].h.toDouble() * rs[0].w - h.toDouble() * w
        return if (rest > 0 && ts.all { it(null) }) rest else 0.0
    }

    /** Deret satu baris / satu kolom. */
    class Vec(val n: Int, val tall: Boolean, val src: Any, val get: (Int) -> Any?)
    fun vec(x: Any?): Vec = when (x) {
        is RangeV -> if (x.w == 1) Vec(x.lastRow - x.r1 + 1, true, x) { x.at(x.r1 + it, x.c1) } else if (x.h == 1) Vec(x.lastCol - x.c1 + 1, false, x) { x.at(x.r1, x.c1 + it) } else err(NA)
        is Arr -> if (x.wide == 1) Vec(x.h, true, x) { x.v[it] } else if (x.tall == 1) Vec(x.w, false, x) { x.v[it] } else err(NA)
        else -> Vec(1, true, "") { x }
    }

    /**
     * Letak [key] di [x] mulai 0; -1 = tidak ada. [mode]: 0 persis, 2 persis dengan * dan ?, -1 persis atau yang terbesar di
     * bawahnya, 1 persis atau yang terkecil di atasnya. [back] = cari dari belakang.
     */
    fun seek(x: Vec, key: Any?, mode: Int, back: Boolean = false): Int {
        if (key is FErr) err(key)
        if (mode == 2 && key is String && key.any { it == '*' || it == '?' || it == '~' }) {
            val m = like(key); for (k in 0 until x.n) { val i = if (back) x.n - 1 - k else k; val v = x.get(i); if (v is String && m(v)) return i }
            return -1
        }
        if (key == null && mode != 0 && mode != 2) return seek(x, 0.0, mode, back)
        // kolom yang sama dicari berkali-kali (VLOOKUP disalin ke bawah): dibuatkan daftar isi sekali
        val r = x.src as? RangeV
        if (!back && r != null && x.n > 24 && key != null) {
            val at = r.en.finds.getOrPut("${r.r1}:${r.c1}:${r.r2}:${r.c2}") { HashMap<Any, Int>(x.n * 2).also { m -> for (i in 0 until x.n) x.get(i)?.let { v -> m.putIfAbsent(if (v is String) v.lowercase(Locale.ROOT) else if (v == -0.0) 0.0 else v, i) } } }
            at[if (key is String) key.lowercase(Locale.ROOT) else key]?.let { return it }
            if ((mode == 0 || mode == 2) && (key !is Double || key == Math.rint(key))) return -1
        }
        var best = -1; var bv: Any? = null
        for (k in 0 until x.n) {
            val i = if (back) x.n - 1 - k else k
            val v = x.get(i) ?: continue
            if (v is FErr || rank(v) != rank(key ?: 0.0)) continue
            val c = e.compareValues(v, key ?: 0.0)
            if (c == 0) return i
            if (mode == -1 && c < 0 && (best < 0 || e.compareValues(v, bv) > 0) || mode == 1 && c > 0 && (best < 0 || e.compareValues(v, bv) < 0)) { best = i; bv = v }
        }
        return best
    }
    /** Pencarian perkiraan pada data terurut (VLOOKUP TRUE, MATCH 1 / -1): yang terakhir sebelum melewati [key]. */
    fun near(x: Vec, key: Any?, down: Boolean = false): Int {
        val k = key ?: 0.0; if (k is FErr) err(k)
        var hit = -1
        for (i in 0 until x.n) {
            val v = x.get(i) ?: continue
            if (v is FErr || rank(v) != rank(k)) continue
            val c = e.compareValues(v, k)
            if (if (down) c >= 0 else c <= 0) hit = i else break
        }
        return hit
    }

    fun rank(v: Any): Int = when (v) { is Double -> 0; is String -> 1; is Boolean -> 2; else -> 3 }
    /** Urutan untuk SORT: angka, teks, logika, galat; kosong selalu di akhir. */
    fun order(a: Any?, b: Any?, desc: Boolean): Int {
        if (a == null || b == null) return if (a == null && b == null) 0 else if (a == null) 1 else -1
        val x = rank(a); val y = rank(b)
        val c = if (x != y) x.compareTo(y) else if (a is FErr) 0 else e.compareValues(a, b)
        return if (desc) -c else c
    }

    /** Nilai atau, bila [i] dikosongkan, [def]. */
    fun orElse(i: Int, def: Any?): Any? = if (has(i)) raw(i) else def

    companion object {
        val OPS = arrayOf("<>", "<=", ">=", "=", "<", ">")
        /** Pola Excel (* = apa saja, ? = satu huruf, ~ = karakter berikutnya apa adanya); huruf besar/kecil sama saja. */
        fun like(p: String): (String) -> Boolean {
            if (p.none { it == '*' || it == '?' || it == '~' }) return { it.equals(p, true) }
            val rx = Regex(pattern(p), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)); return { rx.matches(it) }
        }
        fun pattern(p: String): String {
            val sb = StringBuilder(); var i = 0
            while (i < p.length) {
                val ch = p[i]
                when {
                    ch == '~' && i + 1 < p.length && p[i + 1] in "*?~" -> { sb.append(Regex.escape(p[i + 1].toString())); i++ }
                    ch == '*' -> sb.append(".*")
                    ch == '?' -> sb.append('.')
                    else -> sb.append(Regex.escape(ch.toString()))
                }
                i++
            }
            return sb.toString()
        }
    }
}

/**
 * Pustaka fungsi rumus. Tiap fungsi didaftarkan dengan banyak argumennya dan jenis tiap argumen:
 * - `v` satu nilai — diberi rentang/larik, fungsinya dijalankan untuk tiap elemen;
 * - `e` satu nilai, galatnya ikut diterima (ISERROR);
 * - `r` rentang/larik utuh; `a` sama, dan rumus lama Excel pun menghitungnya sebagai larik (SUMPRODUCT);
 * - `x` seperti `r`, galatnya ikut diterima (COUNT).
 * Huruf terakhir berlaku untuk argumen sisanya; `(rv)` = pasangan yang berulang (SUMIFS).
 */
internal object FxLib {
    class Fn(val name: String, val min: Int, val max: Int, cls: String, val lazy: Boolean, val array: Boolean, val modern: Boolean, val run: FxArgs.() -> Any?) {
        private val head = cls.substringBefore('('); private val loop = cls.substringAfter('(', "").removeSuffix(")")
        fun cls(i: Int): Char = if (i < head.length) head[i] else if (loop.isNotEmpty()) loop[(i - head.length) % loop.length] else head.last()
    }

    private val all = HashMap<String, Fn>(720)
    val names: Set<String> get() = all.keys
    fun of(name: String): Fn? = all[name]

    private fun put(names: String, a: IntRange, cls: String, lazy: Boolean = false, array: Boolean = false, modern: Boolean = false, run: FxArgs.() -> Any?) {
        for (n in names.split(' ')) all[n] = Fn(n, a.first, a.last, cls, lazy, array, modern, run)
    }
    private fun f(names: String, a: IntRange, cls: String, run: FxArgs.() -> Any?) = put(names, a, cls, run = run)
    /** Fungsi yang menghasilkan larik: lama (TRANSPOSE) dan baru (FILTER). */
    private fun old(names: String, a: IntRange, cls: String, run: FxArgs.() -> Any?) = put(names, a, cls, array = true, run = run)
    private fun new(names: String, a: IntRange, cls: String, run: FxArgs.() -> Any?) = put(names, a, cls, array = true, modern = true, run = run)
    private const val MANY = 255

    init { math(); trig(); sums(); stats(); spreads(); fits(); text(); regex(); date(); logic(); info(); look(); arrays(); lambdas(); money(); base(); data() }

    // ================= MATEMATIKA =================

    private fun math() {
        f("ABS", 1..1, "v") { abs(num(0)) }
        f("SIGN", 1..1, "v") { Math.signum(num(0)) }
        f("SQRT", 1..1, "v") { num(0).let { if (it < 0) err(NUM) else sqrt(it) } }
        f("SQRTPI", 1..1, "v") { num(0).let { if (it < 0) err(NUM) else sqrt(it * Math.PI) } }
        f("EXP", 1..1, "v") { e.fin(Math.exp(num(0))) }
        f("LN", 1..1, "v") { num(0).let { if (it <= 0) err(NUM) else ln(it) } }
        f("LOG10", 1..1, "v") { num(0).let { if (it <= 0) err(NUM) else Math.log10(it) } }
        f("LOG", 1..2, "v") { val x = num(0); val b = num(1, 10.0); if (x <= 0 || b <= 0) err(NUM); if (b == 1.0) err(DIV0); if (b == 10.0) Math.log10(x) else FxMath.clean(ln(x) / ln(b)) }
        f("POWER", 2..2, "v") { e.power(num(0), num(1)) }
        f("PI", 0..0, "v") { Math.PI }
        f("INT", 1..1, "v") { FxMath.floor(num(0)) }
        f("TRUNC", 1..2, "v") { FxMath.round(num(0), int(1, 0), RoundingMode.DOWN) }
        f("ROUND", 2..2, "v") { FxMath.round(num(0), int(1, 0), RoundingMode.HALF_UP) }
        f("ROUNDUP", 2..2, "v") { FxMath.round(num(0), int(1, 0), RoundingMode.UP) }
        f("ROUNDDOWN", 2..2, "v") { FxMath.round(num(0), int(1, 0), RoundingMode.DOWN) }
        f("MROUND", 2..2, "v") { val x = num(0); val m = num(1); if (m == 0.0) 0.0 else if (x * m < 0) err(NUM) else FxMath.clean(FxMath.round(x / m, 0, RoundingMode.HALF_UP) * m) }
        f("CEILING", 2..2, "v") { val x = num(0); val s = num(1, if (x < 0) -1.0 else 1.0); if (s == 0.0) 0.0 else if (x > 0 && s < 0) err(NUM) else FxMath.clean(FxMath.ceil(x / s) * s) }
        f("FLOOR", 2..2, "v") { val x = num(0); val s = num(1, if (x < 0) -1.0 else 1.0); if (x == 0.0) 0.0 else if (s == 0.0) err(DIV0) else if (x > 0 && s < 0) err(NUM) else FxMath.clean(FxMath.floor(x / s) * s) }
        f("CEILING.MATH", 1..3, "v") { val x = num(0); val s = abs(num(1, 1.0)); if (s == 0.0) 0.0 else FxMath.clean(if (x < 0 && num(2, 0.0) != 0.0) FxMath.floor(x / s) * s else FxMath.ceil(x / s) * s) }
        f("FLOOR.MATH", 1..3, "v") { val x = num(0); val s = abs(num(1, 1.0)); if (s == 0.0) 0.0 else FxMath.clean(if (x < 0 && num(2, 0.0) != 0.0) FxMath.ceil(x / s) * s else FxMath.floor(x / s) * s) }
        f("CEILING.PRECISE ISO.CEILING", 1..2, "v") { val s = abs(num(1, 1.0)); if (s == 0.0) 0.0 else FxMath.clean(FxMath.ceil(num(0) / s) * s) }
        f("FLOOR.PRECISE", 1..2, "v") { val s = abs(num(1, 1.0)); if (s == 0.0) 0.0 else FxMath.clean(FxMath.floor(num(0) / s) * s) }
        f("EVEN", 1..1, "v") { val x = num(0); Math.signum(x) * FxMath.ceil(abs(x) / 2) * 2 }
        f("ODD", 1..1, "v") { val x = num(0); if (x == 0.0) 1.0 else Math.signum(x) * (FxMath.ceil((abs(x) - 1).coerceAtLeast(0.0) / 2) * 2 + 1) }
        f("MOD", 2..2, "v") { val x = num(0); val d = num(1); if (d == 0.0) err(DIV0); e.plus(x, -d * FxMath.floor(x / d)).let { if (abs(it) < abs(d) * 1e-14) 0.0 else it } }
        f("QUOTIENT", 2..2, "v") { val d = num(1); if (d == 0.0) err(DIV0); FxMath.cut(num(0) / d) }
        f("GCD", 1..MANY, "r") { var g = 0.0; nums { x -> if (x < 0) err(NUM); g = FxMath.gcd(g, FxMath.cut(x)) }; g }
        f("LCM", 1..MANY, "r") { var l = 1.0; nums { x -> if (x < 0) err(NUM); val y = FxMath.cut(x); l = if (y == 0.0 || l == 0.0) 0.0 else l / FxMath.gcd(l, y) * y }; l }
        f("FACT", 1..1, "v") { val n = int(0); if (n < 0 || n > 170) err(NUM); FxMath.fact(n) }
        f("FACTDOUBLE", 1..1, "v") { val n = int(0); if (n < -1 || n > 300) err(NUM); var r = 1.0; var k = n; while (k > 1) { r *= k; k -= 2 }; r }
        f("COMBIN", 2..2, "v") { val n = int(0); val k = int(1); if (n < 0 || k < 0 || k > n) err(NUM); FxMath.comb(n.toDouble(), k) }
        f("COMBINA", 2..2, "v") { val n = int(0); val k = int(1); if (n < 0 || k < 0 || (n == 0 && k > 0)) err(NUM); if (k == 0) 1.0 else FxMath.comb(n + k - 1.0, k) }
        f("PERMUT", 2..2, "v") { val n = int(0); val k = int(1); if (n <= 0 || k < 0 || k > n) err(NUM); var r = 1.0; for (i in 0 until k) r *= n - i; e.fin(r) }
        f("PERMUTATIONA", 2..2, "v") { val n = int(0); val k = int(1); if (n < 0 || k < 0) err(NUM); e.fin(n.toDouble().pow(k)) }
        f("MULTINOMIAL", 1..MANY, "r") { var s = 0.0; var d = 1.0; nums { x -> val k = FxMath.cut(x); if (k < 0 || k > 170) err(NUM); s += k; d *= FxMath.fact(k.toInt()) }; if (s > 170) err(NUM); FxMath.fact(s.toInt()) / d }
        f("RAND", 0..0, "v") { Math.random() }
        f("RANDBETWEEN", 2..2, "v") { val a = FxMath.ceil(num(0)); val b = FxMath.floor(num(1)); if (b < a) err(NUM); a + floor(Math.random() * (b - a + 1)) }
        f("ROMAN", 1..2, "v") { val n = int(0); if (n !in 0..3999) err(VALUE); FxMath.roman(n, if (has(1) && raw(1) is Boolean) (if (raw(1) == true) 0 else 4) else int(1, 0)) }
        f("ARABIC", 1..1, "v") { FxMath.arabic(str(0)) ?: err(VALUE) }
        f("BASE", 2..3, "v") { val x = FxMath.cut(num(0)); val r = int(1); val m = int(2, 0); if (x < 0 || x >= 9.007199254740992E15 || r !in 2..36 || m !in 0..255) err(NUM); x.toLong().toString(r).uppercase(Locale.ROOT).padStart(m, '0') }
        f("DECIMAL", 2..2, "v") { val r = int(1); if (r !in 2..36) err(NUM); var t = str(0).trim().uppercase(Locale.ROOT); if (r == 16) t = t.removePrefix("0X").removeSuffix("H"); if (r == 2) t = t.removeSuffix("B"); if (t.isEmpty()) 0.0 else (t.toBigIntegerOrNull(r) ?: err(NUM)).toDouble() }
        f("SERIESSUM", 4..4, "vvvr") { val x = num(0); val n = num(1); val m = num(2); var i = 0; var s = 0.0; nums(3, 3) { a -> s += a * x.pow(n + i * m); i++ }; e.fin(s) }
        old("MMULT", 2..2, "a") {
            val a = arr(0); val b = arr(1); if (a.wide != b.tall) err(VALUE)
            fun g(x: Arr, i: Int, j: Int) = x.cast(i, j).let { if (it is Double) it else if (it is FErr) err(it) else err(VALUE) }
            Arr(a.h, b.w, Array(a.h * b.w) { k -> var s = 0.0; for (m in 0 until minOf(a.w, b.h)) s += g(a, k / b.w, m) * g(b, m, k % b.w); s })
        }
        f("MDETERM", 1..1, "a") { FxMath.det(matrix(0)) }
        old("MINVERSE", 1..1, "a") { val m = matrix(0); val i = FxMath.inverse(m) ?: err(NUM); val n = m.size; Arr(n, n, Array(n * n) { i[it / n][it % n] }) }
        new("MUNIT", 1..1, "v") { val n = int(0); if (n < 1 || n > 1000) err(VALUE); Arr(n, n, Array(n * n) { if (it / n == it % n) 1.0 else 0.0 }) }
    }
    private fun FxArgs.matrix(i: Int): Array<DoubleArray> {
        val a = arr(i); if (a.h != a.w || a.tall != a.wide) err(VALUE)
        return Array(a.h) { r -> DoubleArray(a.w) { c -> a.at(r, c).let { if (it is Double) it else if (it is FErr) err(it) else err(VALUE) } } }
    }

    private fun trig() {
        fun one(n: String, g: (Double) -> Double) = f(n, 1..1, "v") { e.fin(g(num(0))) }
        fun inv(n: String, g: (Double) -> Double) = f(n, 1..1, "v") { val d = g(num(0)); if (d == 0.0) err(DIV0); 1 / d }
        one("SIN") { Math.sin(it) }; one("COS") { Math.cos(it) }; one("TAN") { Math.tan(it) }
        one("ASIN") { Math.asin(it) }; one("ACOS") { Math.acos(it) }; one("ATAN") { Math.atan(it) }
        one("SINH") { Math.sinh(it) }; one("COSH") { Math.cosh(it) }; one("TANH") { Math.tanh(it) }
        one("ASINH") { x -> if (x == 0.0) 0.0 else Math.signum(x) * ln(abs(x) + sqrt(x * x + 1)) }
        one("ACOSH") { ln(it + sqrt(it * it - 1)) }
        one("ATANH") { ln((1 + it) / (1 - it)) / 2 }
        one("ACOT") { Math.PI / 2 - Math.atan(it) }; one("ACOTH") { ln((it + 1) / (it - 1)) / 2 }
        inv("COT") { Math.tan(it) }; inv("COTH") { Math.tanh(it) }; inv("CSC") { Math.sin(it) }; inv("CSCH") { Math.sinh(it) }; inv("SEC") { Math.cos(it) }; inv("SECH") { Math.cosh(it) }
        one("DEGREES") { it * 180 / Math.PI }; one("RADIANS") { it * Math.PI / 180 }
        f("ATAN2", 2..2, "v") { val x = num(0); val y = num(1); if (x == 0.0 && y == 0.0) err(DIV0); Math.atan2(y, x) }
    }

    // ================= JUMLAH & HITUNG =================

    private fun sums() {
        f("SUM", 1..MANY, "r") { var s = 0.0; nums { s += it }; e.fin(s) }
        f("PRODUCT", 1..MANY, "r") { var s = 1.0; var any = false; nums { s *= it; any = true }; if (any) e.fin(s) else 0.0 }
        f("SUMSQ", 1..MANY, "r") { var s = 0.0; nums { s += it * it }; e.fin(s) }
        f("AVERAGE AVG", 1..MANY, "r") { var s = 0.0; var n = 0; nums { s += it; n++ }; if (n == 0) err(DIV0); s / n }
        f("MIN", 1..MANY, "r") { var m = Double.NaN; nums { if (!(m <= it)) m = it }; if (m.isNaN()) 0.0 else m }
        f("MAX", 1..MANY, "r") { var m = Double.NaN; nums { if (!(m >= it)) m = it }; if (m.isNaN()) 0.0 else m }
        f("COUNT", 1..MANY, "x") {
            var k = 0
            for (i in 0 until size) when (val x = raw(i)) {
                is RangeV, is Arr -> walk(x) { if (it is Double) k++ }
                is Double, is Boolean -> k++
                is String -> if (e.src.number(x) != null || CellEntry.serialOf(x) != null) k++
                null -> if (!has(i)) k++
            }
            k.toDouble()
        }
        f("COUNTA", 1..MANY, "x") { var k = 0; for (i in 0 until size) when (val x = raw(i)) { is RangeV, is Arr -> walk(x) { if (it != null) k++ }; else -> k++ }; k.toDouble() }
        f("COUNTBLANK", 1..1, "r") { val r = rng(0); var full = 0; walk(r) { if (it != null && it != "") full++ }; r.h.toDouble() * r.w - full }
        f("COUNTIF", 2..2, "rv") { var k = 0.0; val more = where(0) { _, _ -> k++ }; k + more }
        f("COUNTIFS", 2..254, "(rv)") { var k = 0.0; val more = where(0) { _, _ -> k++ }; k + more }
        f("SUMIF AVERAGEIF", 2..3, "rvr") { sumIf(this, false) }
        all["AVERAGEIF"] = Fn("AVERAGEIF", 2, 3, "rvr", false, false, false) { sumIf(this, true) }
        fun ifs(n: String, pick: (Dbl) -> Double, empty: Double?) = f(n, 3..255, "r(rv)") {
            val s = rng(0); val d = Dbl(); val a = rng(1); if (a.h != s.h || a.w != s.w) err(VALUE)
            where(1) { i, j -> when (val x = s.at(s.r1 + i, s.c1 + j)) { is Double -> d.add(x); is FErr -> err(x) } }
            if (d.n == 0) empty ?: err(DIV0) else pick(d)
        }
        ifs("SUMIFS", { d -> var s = 0.0; for (i in 0 until d.n) s += d.a[i]; s }, 0.0)
        ifs("AVERAGEIFS", { d -> var s = 0.0; for (i in 0 until d.n) s += d.a[i]; s / d.n }, null)
        ifs("MAXIFS", { d -> d.done().max() }, 0.0); ifs("MINIFS", { d -> d.done().min() }, 0.0)
        f("SUMPRODUCT", 1..MANY, "a") {
            val xs = List(size) { arr(it) }; val a = xs[0]
            for (x in xs) if (x.tall != a.tall || x.wide != a.wide) err(VALUE)
            var s = 0.0; val h = xs.maxOf { it.h }; val w = xs.maxOf { it.w }
            for (i in 0 until h) for (j in 0 until w) { var p = 1.0; for (x in xs) when (val y = x.cast(i, j)) { is Double -> p *= y; is FErr -> err(y); else -> p = 0.0 }; s += p }
            e.fin(s)
        }
        fun two(n: String, g: (Double, Double) -> Double) = f(n, 2..2, "a") { val (x, y) = pairs(0, 1); var s = 0.0; for (i in x.indices) s += g(x[i], y[i]); e.fin(s) }
        two("SUMX2MY2") { x, y -> x * x - y * y }; two("SUMX2PY2") { x, y -> x * x + y * y }; two("SUMXMY2") { x, y -> (x - y) * (x - y) }
        f("SUBTOTAL", 2..MANY, "vr") { val k = int(0); if (k !in 1..11 && k !in 101..111) err(VALUE); total(k % 100, shown(1, size - 1, k > 100, false, true, true)) }
        f("AGGREGATE", 3..MANY, "vvrr") {
            val k = int(0); val o = int(1, 0); if (k !in 1..19 || o !in 0..7) err(VALUE)
            val hide = o and 1 == 1; val skip = o and 2 == 2; val nest = o < 4
            if (k < 14) total(k, shown(2, size - 1, hide, skip, nest, false)) else {
                if (size < 4) err(VALUE)
                val d = shown(2, 2, hide, skip, nest, false).also { it.any = null }.nums.done().also { it.sort() }; val q = num(3)
                when (k) { 14 -> kth(d, q, true); 15 -> kth(d, q, false); 16 -> perc(d, q, true); 17 -> quart(d, q, true); 18 -> perc(d, q, false); else -> quart(d, q, false) }
            }
        }
    }
    private fun sumIf(a: FxArgs, avg: Boolean): Any? = with(a) {
        val r = rng(0); val t = test(any(1)); val s = if (has(2)) rng(2) else r
        var sum = 0.0; var k = 0
        for (i in r.r1..r.lastRow) for (j in r.c1..r.lastCol) if (t(r.at(i, j))) when (val x = s.at(s.r1 + i - r.r1, s.c1 + j - r.c1)) { is Double -> { sum += x; k++ }; is FErr -> err(x) }
        // jumlah di luar isi rentang syarat: syarat yang cocok dengan sel kosong
        if (s !== r && t(null)) for (i in maxOf(r.lastRow + 1, r.r1)..minOf(r.r2, r.r1 + s.en.src.rowCount() - 1 - s.r1)) for (j in r.c1..r.c2) (s.at(s.r1 + i - r.r1, s.c1 + j - r.c1) as? Double)?.let { sum += it; k++ }
        if (avg) { if (k == 0) err(DIV0); sum / k } else e.fin(sum)
    }

    /** Isi rentang untuk SUBTOTAL/AGGREGATE; [any] = banyaknya sel terisi. */
    private class Shown(val nums: Dbl, var any: Int?)
    private fun FxArgs.shown(from: Int, to: Int, hidden: Boolean, errors: Boolean, nested: Boolean, filtered: Boolean): Shown {
        val d = Dbl(); var k = 0
        fun add(v: Any?) { if (v is FErr) { if (v === LATER || !errors) err(v); return }; if (v != null) k++; if (v is Double) d.add(v) }
        for (i in from..to) when (val x = raw(i)) {
            is RangeV -> for (r in x.r1..x.lastRow) {
                val st = x.en.src.rowState(r); if (st == 2 && (filtered || hidden) || st == 1 && hidden) continue
                for (c in x.c1..x.lastCol) { if (nested && x.en.src.raw(r, c)?.let { it.length > 9 && it[0] == '=' && (it.contains("SUBTOTAL(", true) || it.contains("AGGREGATE(", true)) } == true) continue; add(x.at(r, c)) }
            }
            else -> walk(x) { add(it) }
        }
        return Shown(d, k)
    }
    private fun FxArgs.total(k: Int, s: Shown): Any {
        val d = s.nums.done()
        return when (k) {
            1 -> if (d.isEmpty()) err(DIV0) else d.sum() / d.size
            2 -> d.size.toDouble(); 3 -> (s.any ?: d.size).toDouble()
            4 -> d.maxOrNull() ?: 0.0; 5 -> d.minOrNull() ?: 0.0
            6 -> if (d.isEmpty()) 0.0 else d.fold(1.0) { a, b -> a * b }
            7 -> variance(d, true).let { sqrt(it) }; 8 -> variance(d, false).let { sqrt(it) }; 9 -> d.sum()
            10 -> variance(d, true); 11 -> variance(d, false)
            12 -> median(d.also { it.sort() }); else -> mode(d)
        }
    }

    // ================= STATISTIK =================

    private fun FxArgs.variance(d: DoubleArray, sample: Boolean): Double {
        if (d.size < (if (sample) 2 else 1)) err(DIV0)
        val m = d.sum() / d.size; var s = 0.0; for (x in d) s += (x - m) * (x - m)
        return s / (if (sample) d.size - 1 else d.size)
    }
    private fun FxArgs.median(d: DoubleArray): Double = if (d.isEmpty()) err(NUM) else if (d.size % 2 == 1) d[d.size / 2] else (d[d.size / 2 - 1] + d[d.size / 2]) / 2
    private fun FxArgs.mode(d: DoubleArray): Double {
        val n = LinkedHashMap<Double, Int>(); for (x in d) n[x] = (n[x] ?: 0) + 1
        val m = n.values.maxOrNull() ?: 0; if (m < 2) err(NA)
        return n.entries.first { it.value == m }.key
    }
    private fun FxArgs.kth(d: DoubleArray, k0: Double, big: Boolean): Double { val k = FxMath.ceil(k0).toInt(); if (d.isEmpty() || k < 1 || k > d.size) err(NUM); return if (big) d[d.size - k] else d[k - 1] }
    private fun FxArgs.perc(d: DoubleArray, p: Double, inc: Boolean): Double {
        if (d.isEmpty() || p < 0 || p > 1) err(NUM)
        val h = if (inc) p * (d.size - 1) else p * (d.size + 1) - 1
        if (!inc && (h < -1e-12 || h > d.size - 1 + 1e-12)) err(NUM)
        val i = floor(h + 1e-12).toInt().coerceIn(0, d.size - 1); val f = h - i
        return if (abs(f) < 1e-12 || i + 1 >= d.size) d[i] else d[i] + f * (d[i + 1] - d[i])
    }
    private fun FxArgs.quart(d: DoubleArray, q0: Double, inc: Boolean): Double { val q = FxMath.cut(q0); if (q < 0 || q > 4 || (!inc && (q == 0.0 || q == 4.0))) err(NUM); return perc(d, q / 4, inc) }

    private fun stats() {
        f("MEDIAN", 1..MANY, "r") { median(sorted()) }
        f("MODE MODE.SNGL", 1..MANY, "a") { mode(list()) }
        old("MODE.MULT", 1..MANY, "a") { val n = LinkedHashMap<Double, Int>(); nums { n[it] = (n[it] ?: 0) + 1 }; val m = n.values.maxOrNull() ?: 0; if (m < 2) err(NA); val l = n.filter { it.value == m }.keys.toList(); Arr(l.size, 1, Array(l.size) { l[it] }) }
        f("LARGE", 2..2, "rv") { kth(sorted(0, 0), num(1), true) }
        f("SMALL", 2..2, "rv") { kth(sorted(0, 0), num(1), false) }
        f("PERCENTILE PERCENTILE.INC", 2..2, "rv") { perc(sorted(0, 0), num(1), true) }
        f("PERCENTILE.EXC", 2..2, "rv") { perc(sorted(0, 0), num(1), false) }
        f("QUARTILE QUARTILE.INC", 2..2, "rv") { quart(sorted(0, 0), num(1), true) }
        f("QUARTILE.EXC", 2..2, "rv") { quart(sorted(0, 0), num(1), false) }
        fun prank(n: String, inc: Boolean) = f(n, 2..3, "rvv") {
            val d = sorted(0, 0); val x = num(1); val s = int(2, 3); if (d.isEmpty() || s < 1) err(NUM); if (x < d[0] || x > d.last()) err(NA)
            var lo = 0; while (lo + 1 < d.size && d[lo + 1] <= x) lo++
            var first = lo; while (first > 0 && d[first - 1] == d[lo]) first--
            val at = if (d[lo] == x) first.toDouble() else lo + (x - d[lo]) / (d[lo + 1] - d[lo])
            FxMath.round(if (inc) (if (d.size == 1) 1.0 else at / (d.size - 1)) else (at + 1) / (d.size + 1), s, RoundingMode.DOWN)
        }
        prank("PERCENTRANK PERCENTRANK.INC", true); prank("PERCENTRANK.EXC", false)
        fun rk(n: String, avg: Boolean) = f(n, 2..3, "vrv") {
            val x = num(0); val up = num(2, 0.0) != 0.0; var before = 0; var same = 0
            nums(1, 1) { y -> if (y == x || e.near(y, x)) same++ else if (if (up) y < x else y > x) before++ }
            if (same == 0) err(NA); if (avg) before + (same + 1) / 2.0 else before + 1.0
        }
        rk("RANK RANK.EQ", false); rk("RANK.AVG", true)
        f("AVERAGEA", 1..MANY, "r") { listA().let { if (it.isEmpty()) err(DIV0) else it.sum() / it.size } }
        f("MAXA", 1..MANY, "r") { listA().maxOrNull() ?: 0.0 }; f("MINA", 1..MANY, "r") { listA().minOrNull() ?: 0.0 }
        f("STDEV STDEV.S", 1..MANY, "r") { sqrt(variance(list(), true)) }; f("STDEVP STDEV.P", 1..MANY, "r") { sqrt(variance(list(), false)) }
        f("VAR VAR.S", 1..MANY, "r") { variance(list(), true) }; f("VARP VAR.P", 1..MANY, "r") { variance(list(), false) }
        f("STDEVA", 1..MANY, "r") { sqrt(variance(listA(), true)) }; f("STDEVPA", 1..MANY, "r") { sqrt(variance(listA(), false)) }
        f("VARA", 1..MANY, "r") { variance(listA(), true) }; f("VARPA", 1..MANY, "r") { variance(listA(), false) }
        f("DEVSQ", 1..MANY, "r") { val d = list(); if (d.isEmpty()) err(NUM); variance(d, false) * d.size }
        f("AVEDEV", 1..MANY, "r") { val d = list(); if (d.isEmpty()) err(NUM); val m = d.sum() / d.size; d.sumOf { abs(it - m) } / d.size }
        f("GEOMEAN", 1..MANY, "r") { val d = list(); if (d.isEmpty() || d.any { it <= 0 }) err(NUM); Math.exp(d.sumOf { ln(it) } / d.size) }
        f("HARMEAN", 1..MANY, "r") { val d = list(); if (d.isEmpty() || d.any { it <= 0 }) err(NUM); d.size / d.sumOf { 1 / it } }
        f("TRIMMEAN", 2..2, "rv") { val d = sorted(0, 0); val p = num(1); if (d.isEmpty() || p < 0 || p >= 1) err(NUM); val k = floor(d.size * p / 2 + 1e-12).toInt(); val t = d.copyOfRange(k, d.size - k); t.sum() / t.size }
        f("SKEW", 1..MANY, "r") { val d = list(); val n = d.size; if (n < 3) err(DIV0); val s = sqrt(variance(d, true)); if (s == 0.0) err(DIV0); val m = d.sum() / n; d.sumOf { ((it - m) / s).pow(3) } * n / ((n - 1.0) * (n - 2)) }
        f("SKEW.P", 1..MANY, "r") { val d = list(); val n = d.size; if (n < 3) err(DIV0); val s = sqrt(variance(d, false)); if (s == 0.0) err(DIV0); val m = d.sum() / n; d.sumOf { ((it - m) / s).pow(3) } / n }
        f("KURT", 1..MANY, "r") { val d = list(); val n = d.size.toDouble(); if (n < 4) err(DIV0); val s = sqrt(variance(d, true)); if (s == 0.0) err(DIV0); val m = d.sum() / n; d.sumOf { ((it - m) / s).pow(4) } * n * (n + 1) / ((n - 1) * (n - 2) * (n - 3)) - 3 * (n - 1) * (n - 1) / ((n - 2) * (n - 3)) }
        old("FREQUENCY", 2..2, "r") { val d = sorted(0, 0); val b = list(1, 1); val o = b.indices.sortedBy { b[it] }; val out = Array<Any?>(b.size + 1) { 0.0 }; var k = 0; for (i in o) { var c = 0; while (k < d.size && d[k] <= b[i]) { k++; c++ }; out[i] = c.toDouble() }; out[b.size] = (d.size - k).toDouble(); Arr(out.size, 1, out) }
        f("STANDARDIZE", 3..3, "v") { val s = num(2); if (s <= 0) err(NUM); (num(0) - num(1)) / s }
        f("FISHER", 1..1, "v") { val x = num(0); if (abs(x) >= 1) err(NUM); ln((1 + x) / (1 - x)) / 2 }
        f("FISHERINV", 1..1, "v") { val y = Math.exp(2 * num(0)); (y - 1) / (y + 1) }
        f("PROB", 3..4, "aavv") {
            val (x, p) = pairs(0, 1); if (abs(p.sum() - 1) > 1e-7 || p.any { it < 0 || it > 1 }) err(NUM); val a = num(2); val b = num(3, a); var s = 0.0
            for (i in x.indices) if (x[i] in a..b) s += p[i]; s
        }
    }

    /** Sebaran peluang. */
    private fun spreads() {
        val M = FxMath
        f("NORM.DIST NORMDIST", 4..4, "v") { val s = num(2); if (s <= 0) err(NUM); val z = (num(0) - num(1)) / s; if (bool(3)) M.normal(z) else Math.exp(-z * z / 2) / (s * sqrt(2 * Math.PI)) }
        f("NORM.INV NORMINV", 3..3, "v") { val p = num(0); val s = num(2); if (p <= 0 || p >= 1 || s <= 0) err(NUM); num(1) + s * M.normalInv(p) }
        f("NORM.S.DIST", 2..2, "v") { val z = num(0); if (bool(1)) M.normal(z) else Math.exp(-z * z / 2) / sqrt(2 * Math.PI) }
        f("NORMSDIST", 1..1, "v") { M.normal(num(0)) }
        f("NORM.S.INV NORMSINV", 1..1, "v") { val p = num(0); if (p <= 0 || p >= 1) err(NUM); M.normalInv(p) }
        f("PHI", 1..1, "v") { val z = num(0); Math.exp(-z * z / 2) / sqrt(2 * Math.PI) }
        f("GAUSS", 1..1, "v") { M.normal(num(0)) - 0.5 }
        f("LOGNORM.DIST", 4..4, "v") { val x = num(0); val s = num(2); if (x <= 0 || s <= 0) err(NUM); val z = (ln(x) - num(1)) / s; if (bool(3)) M.normal(z) else Math.exp(-z * z / 2) / (x * s * sqrt(2 * Math.PI)) }
        f("LOGNORMDIST", 3..3, "v") { val x = num(0); val s = num(2); if (x <= 0 || s <= 0) err(NUM); M.normal((ln(x) - num(1)) / s) }
        f("LOGNORM.INV LOGINV", 3..3, "v") { val p = num(0); val s = num(2); if (p <= 0 || p >= 1 || s <= 0) err(NUM); Math.exp(num(1) + s * M.normalInv(p)) }
        f("BINOM.DIST BINOMDIST", 4..4, "v") { val k = int(0); val n = int(1); val p = num(2); if (k < 0 || k > n || p < 0 || p > 1) err(NUM); if (bool(3)) (0..k).sumOf { M.binom(it, n, p) }.coerceAtMost(1.0) else M.binom(k, n, p) }
        f("BINOM.DIST.RANGE", 3..4, "v") { val n = int(0); val p = num(1); val a = int(2); val b = int(3, a); if (n < 0 || p < 0 || p > 1 || a < 0 || b > n || b < a) err(NUM); (a..b).sumOf { M.binom(it, n, p) } }
        f("BINOM.INV CRITBINOM", 3..3, "v") { val n = int(0); val p = num(1); val a = num(2); if (n < 0 || p < 0 || p > 1 || a <= 0 || a >= 1) err(NUM); var s = 0.0; var k = 0; while (k < n) { s += M.binom(k, n, p); if (s >= a) break; k++ }; k.toDouble() }
        fun nb(n: String, more: Boolean) = f(n, if (more) 4..4 else 3..3, "v") { val x = int(0); val s = int(1); val p = num(2); if (x < 0 || s < 1 || p < 0 || p > 1) err(NUM); val g = { k: Int -> M.comb(k + s - 1.0, s - 1) * p.pow(s) * (1 - p).pow(k) }; if (more && bool(3)) (0..x).sumOf { g(it) } else g(x) }
        nb("NEGBINOM.DIST", true); nb("NEGBINOMDIST", false)
        f("POISSON.DIST POISSON", 3..3, "v") { val k = int(0); val m = num(1); if (k < 0 || m < 0) err(NUM); val g = { i: Int -> if (m == 0.0) (if (i == 0) 1.0 else 0.0) else Math.exp(i * ln(m) - m - M.lgamma(i + 1.0)) }; if (bool(2)) (0..k).sumOf { g(it) }.coerceAtMost(1.0) else g(k) }
        f("EXPON.DIST EXPONDIST", 3..3, "v") { val x = num(0); val l = num(1); if (x < 0 || l <= 0) err(NUM); if (bool(2)) 1 - Math.exp(-l * x) else l * Math.exp(-l * x) }
        f("WEIBULL.DIST WEIBULL", 4..4, "v") { val x = num(0); val a = num(1); val b = num(2); if (x < 0 || a <= 0 || b <= 0) err(NUM); if (bool(3)) 1 - Math.exp(-(x / b).pow(a)) else a / b.pow(a) * x.pow(a - 1) * Math.exp(-(x / b).pow(a)) }
        f("GAMMA", 1..1, "v") { val x = num(0); if (x <= 0 && x == floor(x)) err(NUM); e.fin(M.gamma(x)) }
        f("GAMMALN GAMMALN.PRECISE", 1..1, "v") { val x = num(0); if (x <= 0) err(NUM); M.lgamma(x) }
        f("GAMMA.DIST GAMMADIST", 4..4, "v") { val x = num(0); val a = num(1); val b = num(2); if (x < 0 || a <= 0 || b <= 0) err(NUM); if (bool(3)) M.gammaP(a, x / b) else Math.exp((a - 1) * ln(x) - x / b - a * ln(b) - M.lgamma(a)) }
        f("GAMMA.INV GAMMAINV", 3..3, "v") { val p = num(0); val a = num(1); val b = num(2); if (p < 0 || p >= 1 || a <= 0 || b <= 0) err(NUM); b * M.invert(p) { M.gammaP(a, it) } }
        f("BETA.DIST", 4..6, "v") { val a = num(1); val b = num(2); val lo = num(4, 0.0); val hi = num(5, 1.0); val x = (num(0) - lo) / (hi - lo); if (a <= 0 || b <= 0 || x < 0 || x > 1) err(NUM); if (bool(3)) M.betaI(x, a, b) else Math.exp((a - 1) * ln(x) + (b - 1) * ln(1 - x) + M.lgamma(a + b) - M.lgamma(a) - M.lgamma(b)) / (hi - lo) }
        f("BETADIST", 3..5, "v") { val a = num(1); val b = num(2); val lo = num(3, 0.0); val hi = num(4, 1.0); val x = (num(0) - lo) / (hi - lo); if (a <= 0 || b <= 0 || x < 0 || x > 1) err(NUM); M.betaI(x, a, b) }
        f("BETA.INV BETAINV", 3..5, "v") { val p = num(0); val a = num(1); val b = num(2); val lo = num(3, 0.0); val hi = num(4, 1.0); if (p <= 0 || p >= 1 || a <= 0 || b <= 0) err(NUM); lo + (hi - lo) * M.bisect(p, 0.0, 1.0) { M.betaI(it, a, b) } }
        f("CHISQ.DIST", 3..3, "v") { val x = num(0); val d = int(1); if (x < 0 || d < 1) err(NUM); if (bool(2)) M.gammaP(d / 2.0, x / 2) else Math.exp((d / 2.0 - 1) * ln(x) - x / 2 - d / 2.0 * ln(2.0) - M.lgamma(d / 2.0)) }
        f("CHISQ.DIST.RT CHIDIST", 2..2, "v") { val x = num(0); val d = int(1); if (x < 0 || d < 1) err(NUM); 1 - M.gammaP(d / 2.0, x / 2) }
        f("CHISQ.INV", 2..2, "v") { val p = num(0); val d = int(1); if (p < 0 || p >= 1 || d < 1) err(NUM); 2 * M.invert(p) { M.gammaP(d / 2.0, it) } }
        f("CHISQ.INV.RT CHIINV", 2..2, "v") { val p = num(0); val d = int(1); if (p <= 0 || p > 1 || d < 1) err(NUM); 2 * M.invert(1 - p) { M.gammaP(d / 2.0, it) } }
        f("T.DIST", 3..3, "v") { val x = num(0); val d = int(1); if (d < 1) err(NUM); if (bool(2)) M.student(x, d.toDouble()) else Math.exp(M.lgamma((d + 1) / 2.0) - M.lgamma(d / 2.0)) / sqrt(d * Math.PI) * (1 + x * x / d).pow(-(d + 1) / 2.0) }
        f("T.DIST.2T", 2..2, "v") { val x = num(0); val d = int(1); if (x < 0 || d < 1) err(NUM); 2 * (1 - M.student(x, d.toDouble())) }
        f("T.DIST.RT", 2..2, "v") { val d = int(1); if (d < 1) err(NUM); 1 - M.student(num(0), d.toDouble()) }
        f("TDIST", 3..3, "v") { val x = num(0); val d = int(1); val t = int(2); if (x < 0 || d < 1 || t !in 1..2) err(NUM); t * (1 - M.student(x, d.toDouble())) }
        f("T.INV", 2..2, "v") { val p = num(0); val d = int(1); if (p <= 0 || p >= 1 || d < 1) err(NUM); M.studentInv(p, d.toDouble()) }
        f("T.INV.2T TINV", 2..2, "v") { val p = num(0); val d = int(1); if (p <= 0 || p > 1 || d < 1) err(NUM); M.studentInv(1 - p / 2, d.toDouble()) }
        f("F.DIST", 4..4, "v") { val x = num(0); val a = int(1).toDouble(); val b = int(2).toDouble(); if (x < 0 || a < 1 || b < 1) err(NUM); if (bool(3)) M.fisher(x, a, b) else Math.exp(M.lgamma((a + b) / 2) - M.lgamma(a / 2) - M.lgamma(b / 2) + a / 2 * ln(a / b) + (a / 2 - 1) * ln(x) - (a + b) / 2 * ln(1 + a * x / b)) }
        f("F.DIST.RT FDIST", 3..3, "v") { val x = num(0); val a = int(1); val b = int(2); if (x < 0 || a < 1 || b < 1) err(NUM); 1 - M.fisher(x, a.toDouble(), b.toDouble()) }
        f("F.INV", 3..3, "v") { val p = num(0); val a = int(1); val b = int(2); if (p < 0 || p >= 1 || a < 1 || b < 1) err(NUM); M.invert(p) { M.fisher(it, a.toDouble(), b.toDouble()) } }
        f("F.INV.RT FINV", 3..3, "v") { val p = num(0); val a = int(1); val b = int(2); if (p <= 0 || p > 1 || a < 1 || b < 1) err(NUM); M.invert(1 - p) { M.fisher(it, a.toDouble(), b.toDouble()) } }
        fun hyper(n: String, more: Boolean) = f(n, if (more) 5..5 else 4..4, "v") { val x = int(0); val s = int(1); val m = int(2); val t = int(3); if (x < 0 || s <= 0 || m <= 0 || t <= 0 || s > t || m > t || x > minOf(s, m) || x < maxOf(0, s - t + m)) err(NUM); val g = { k: Int -> if (k < maxOf(0, s - t + m)) 0.0 else M.comb(m.toDouble(), k) * M.comb((t - m).toDouble(), s - k) / M.comb(t.toDouble(), s) }; if (more && bool(4)) (0..x).sumOf { g(it) } else g(x) }
        hyper("HYPGEOM.DIST", true); hyper("HYPGEOMDIST", false)
        f("CONFIDENCE CONFIDENCE.NORM", 3..3, "v") { val a = num(0); val s = num(1); val n = int(2); if (a <= 0 || a >= 1 || s <= 0 || n < 1) err(NUM); M.normalInv(1 - a / 2) * s / sqrt(n.toDouble()) }
        f("CONFIDENCE.T", 3..3, "v") { val a = num(0); val s = num(1); val n = int(2); if (a <= 0 || a >= 1 || s <= 0 || n < 1) err(NUM); if (n == 1) err(DIV0); M.studentInv(1 - a / 2, n - 1.0) * s / sqrt(n.toDouble()) }
        f("Z.TEST ZTEST", 2..3, "rvv") { val d = list(0, 0); if (d.isEmpty()) err(NA); val s = if (has(2)) num(2) else sqrt(variance(d, true)); if (s == 0.0) err(DIV0); 1 - M.normal((d.sum() / d.size - num(1)) / (s / sqrt(d.size.toDouble()))) }
        f("T.TEST TTEST", 4..4, "aavv") {
            val tails = int(2); val kind = int(3); if (tails !in 1..2 || kind !in 1..3) err(NUM)
            val t: Double; val df: Double
            if (kind == 1) { val (x, y) = pairs(0, 1); val d = DoubleArray(x.size) { x[it] - y[it] }; val v = variance(d, true); if (v == 0.0) err(DIV0); t = abs(d.sum() / d.size) / sqrt(v / d.size); df = d.size - 1.0 }
            else {
                val x = list(0, 0); val y = list(1, 1); val a = variance(x, true); val b = variance(y, true); val m = abs(x.sum() / x.size - y.sum() / y.size); val p = x.size; val q = y.size
                if (kind == 2) { df = p + q - 2.0; val s = ((p - 1) * a + (q - 1) * b) / df; if (s == 0.0) err(DIV0); t = m / sqrt(s * (1.0 / p + 1.0 / q)) }
                else { val u = a / p; val w = b / q; if (u + w == 0.0) err(DIV0); t = m / sqrt(u + w); df = (u + w) * (u + w) / (u * u / (p - 1) + w * w / (q - 1)) }
            }
            tails * (1 - M.student(t, df))
        }
        f("F.TEST FTEST", 2..2, "a") { val a = list(0, 0); val b = list(1, 1); val x = variance(a, true); val y = variance(b, true); if (x == 0.0 || y == 0.0) err(DIV0); val p = 1 - M.fisher(x / y, a.size - 1.0, b.size - 1.0); 2 * minOf(p, 1 - p) }
        f("CHISQ.TEST CHITEST", 2..2, "a") { val a = arr(0); val b = arr(1); if (a.h != b.h || a.w != b.w) err(NA); val (x, y) = pairs(0, 1); var s = 0.0; for (i in x.indices) { if (y[i] == 0.0) err(DIV0); s += (x[i] - y[i]) * (x[i] - y[i]) / y[i] }; val d = if (a.h > 1 && a.w > 1) (a.h - 1) * (a.w - 1) else a.h * a.w - 1; if (d < 1) err(NA); 1 - M.gammaP(d / 2.0, s / 2) }
    }

    /** Hubungan dua deret & garis kecenderungan. */
    private fun fits() {
        class S(val n: Int, val mx: Double, val my: Double, val xx: Double, val yy: Double, val xy: Double)
        fun FxArgs.s(iy: Int, ix: Int): S {
            val (y, x) = pairs(iy, ix); val n = x.size; if (n == 0) err(DIV0)
            val mx = x.sum() / n; val my = y.sum() / n; var a = 0.0; var b = 0.0; var c = 0.0
            for (i in 0 until n) { a += (x[i] - mx) * (x[i] - mx); b += (y[i] - my) * (y[i] - my); c += (x[i] - mx) * (y[i] - my) }
            return S(n, mx, my, a, b, c)
        }
        f("CORREL PEARSON", 2..2, "a") { val k = s(0, 1); if (k.xx == 0.0 || k.yy == 0.0) err(DIV0); k.xy / sqrt(k.xx * k.yy) }
        f("RSQ", 2..2, "a") { val k = s(0, 1); if (k.xx == 0.0 || k.yy == 0.0) err(DIV0); k.xy * k.xy / (k.xx * k.yy) }
        f("COVAR COVARIANCE.P", 2..2, "a") { val k = s(0, 1); k.xy / k.n }
        f("COVARIANCE.S", 2..2, "a") { val k = s(0, 1); if (k.n < 2) err(DIV0); k.xy / (k.n - 1) }
        f("SLOPE", 2..2, "a") { val k = s(0, 1); if (k.xx == 0.0) err(DIV0); k.xy / k.xx }
        f("INTERCEPT", 2..2, "a") { val k = s(0, 1); if (k.xx == 0.0) err(DIV0); k.my - k.xy / k.xx * k.mx }
        f("STEYX", 2..2, "a") { val k = s(0, 1); if (k.n < 3 || k.xx == 0.0) err(DIV0); sqrt((k.yy - k.xy * k.xy / k.xx) / (k.n - 2)) }
        f("FORECAST FORECAST.LINEAR", 3..3, "vaa") { val k = s(1, 2); if (k.xx == 0.0) err(DIV0); k.my + k.xy / k.xx * (num(0) - k.mx) }
        /** Deret x untuk regresi berganda: tiap kolom (atau baris) satu peubah. */
        fun FxArgs.xs(i: Int, n: Int, tall: Boolean): Array<DoubleArray> {
            if (!has(i)) return arrayOf(DoubleArray(n) { it + 1.0 })
            val a = arr(i); fun g(r: Int, c: Int) = a.at(r, c).let { if (it is Double) it else if (it is FErr) err(it) else err(VALUE) }
            return if (a.h * a.w == n) arrayOf(DoubleArray(n) { g(it / a.w, it % a.w) })
            else if (tall && a.h == n) Array(a.w) { c -> DoubleArray(n) { g(it, c) } } else if (!tall && a.w == n) Array(a.h) { r -> DoubleArray(n) { g(r, it) } } else err(REF)
        }
        fun lin(name: String, log: Boolean) = old(name, 1..4, "aavv") {
            val a = arr(0); val y = DoubleArray(a.v.size) { k -> a.v[k].let { v -> if (v is Double) (if (log) (if (v <= 0) err(NUM) else ln(v)) else v) else if (v is FErr) err(v) else err(VALUE) } }
            val x = xs(1, y.size, a.w == 1); val c = bool(2, true); val fit = FxMath.fit(y, x, c) ?: err(NUM); val k = x.size
            fun out(v: Double) = if (log) Math.exp(v) else v
            val head = Array<Any?>(k + 1) { if (it == k) out(fit.a) else out(fit.b[k - 1 - it]) }
            if (!bool(3)) return@old Arr(1, k + 1, head)
            Arr(5, k + 1, Array(5 * (k + 1)) { i ->
                val r = i / (k + 1); val q = i % (k + 1)
                when (r) { 0 -> head[q]; 1 -> if (q == k) (if (c) fit.sa else NA) else fit.sb[k - 1 - q]; 2 -> if (q == 0) fit.r2 else if (q == 1) fit.se else NA; 3 -> if (q == 0) (if (fit.ssr == 0.0 && fit.sse == 0.0) NUM else fit.f) else if (q == 1) fit.df else NA; else -> if (q == 0) fit.ssr else if (q == 1) fit.sse else NA }
            })
        }
        lin("LINEST", false); lin("LOGEST", true)
        fun trend(name: String, log: Boolean) = old(name, 1..4, "aaav") {
            val a = arr(0); val y = DoubleArray(a.v.size) { k -> a.v[k].let { v -> if (v is Double) (if (log) (if (v <= 0) err(NUM) else ln(v)) else v) else if (v is FErr) err(v) else err(VALUE) } }
            val x = xs(1, y.size, a.w == 1); val fit = FxMath.fit(y, x, bool(3, true)) ?: err(NUM)
            val z = if (has(2)) arr(2) else if (has(1)) arr(1) else Arr(a.h, a.w, Array(y.size) { it + 1.0 })
            fun g(r: Int, c: Int) = z.at(r, c).let { if (it is Double) it else if (it is FErr) err(it) else err(VALUE) }
            fun at(v: (Int) -> Double): Double { var s = fit.a; for (k in x.indices) s += fit.b[k] * v(k); return if (log) Math.exp(s) else s }
            if (x.size == 1) Arr(z.h, z.w, Array(z.h * z.w) { i -> at { g(i / z.w, i % z.w) } }) else if (a.w == 1) Arr(z.h, 1, Array(z.h) { r -> at { g(r, it) } }) else Arr(1, z.w, Array(z.w) { c -> at { g(it, c) } })
        }
        trend("TREND", false); trend("GROWTH", true)
    }

    // ================= TEKS =================

    private val CP1252 by lazy { try { java.nio.charset.Charset.forName("windows-1252") } catch (_: Exception) { Charsets.ISO_8859_1 } }

    private fun text() {
        f("LEN", 1..1, "v") { str(0).length.toDouble() }
        f("UPPER", 1..1, "v") { str(0).uppercase() }
        f("LOWER", 1..1, "v") { str(0).lowercase() }
        f("PROPER", 1..1, "v") { val s = str(0); val sb = StringBuilder(s.length); var word = false; for (c in s) { sb.append(if (word) c.lowercaseChar() else c.titlecaseChar()); word = c.isLetter() }; sb.toString() }
        f("TRIM", 1..1, "v") { str(0).trim(' ').replace(Regex(" {2,}"), " ") }
        f("CLEAN", 1..1, "v") { str(0).filter { it >= ' ' } }
        f("LEFT LEFTB", 1..2, "v") { val n = int(1, 1); if (n < 0) err(VALUE); str(0).take(n) }
        f("RIGHT RIGHTB", 1..2, "v") { val n = int(1, 1); if (n < 0) err(VALUE); str(0).takeLast(n) }
        f("MID MIDB", 3..3, "v") { val s = str(0); val a = int(1); val n = int(2); if (a < 1 || n < 0) err(VALUE); if (a > s.length) "" else s.substring(a - 1, minOf(s.length.toLong(), a - 1L + n).toInt()) }
        f("REPT", 2..2, "v") { val n = int(1); val s = str(0); if (n < 0 || n.toLong() * s.length > CellOut.MAX_TEXT) err(VALUE); s.repeat(n) }
        f("REPLACE REPLACEB", 4..4, "v") { val s = str(0); val a = int(1); val n = int(2); if (a < 1 || n < 0) err(VALUE); val i = minOf(a - 1, s.length); s.substring(0, i) + str(3) + s.substring(minOf(s.length.toLong(), i.toLong() + n).toInt()) }
        f("SUBSTITUTE", 3..4, "v") {
            val s = str(0); val a = str(1); val b = str(2); if (a.isEmpty()) return@f s
            if (!has(3)) return@f s.replace(a, b)
            val k = int(3); if (k < 1) err(VALUE); var i = -1; var n = 0
            do { i = s.indexOf(a, if (i < 0) 0 else i + a.length); n++ } while (i >= 0 && n < k)
            if (i < 0) s else s.substring(0, i) + b + s.substring(i + a.length)
        }
        f("FIND FINDB", 2..3, "v") { val s = str(1); val a = int(2, 1); if (a < 1 || a > s.length + 1) err(VALUE); val i = s.indexOf(str(0), a - 1); if (i < 0) err(VALUE); i + 1.0 }
        f("SEARCH SEARCHB", 2..3, "v") {
            val s = str(1); val a = int(2, 1); val q = str(0); if (a < 1 || a > s.length + 1) err(VALUE)
            val i = if (q.none { it == '*' || it == '?' || it == '~' }) s.indexOf(q, a - 1, true) else Regex(FxArgs.pattern(q), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(s, a - 1)?.range?.first ?: -1
            if (i < 0) err(VALUE); i + 1.0
        }
        f("EXACT", 2..2, "v") { str(0) == str(1) }
        f("T", 1..1, "v") { any(0) as? String ?: "" }
        f("CHAR", 1..1, "v") { val n = int(0); if (n !in 1..255) err(VALUE); String(byteArrayOf(n.toByte()), CP1252) }
        f("CODE", 1..1, "v") { val s = str(0); if (s.isEmpty()) err(VALUE); (s.substring(0, 1).toByteArray(CP1252)[0].toInt() and 0xFF).toDouble() }
        f("UNICHAR", 1..1, "v") { val n = int(0); if (n < 1 || n > 0x10FFFF || n in 0xD800..0xDFFF) err(VALUE); String(Character.toChars(n)) }
        f("UNICODE", 1..1, "v") { val s = str(0); if (s.isEmpty()) err(VALUE); s.codePointAt(0).toDouble() }
        f("CONCATENATE", 1..MANY, "v") { val sb = StringBuilder(); for (i in 0 until size) sb.append(str(i)); sb.toString() }
        f("CONCAT", 1..MANY, "r") { val sb = StringBuilder(); for (i in 0 until size) each(i) { sb.append(e.str(it)) }; if (sb.length > CellOut.MAX_TEXT) err(VALUE); sb.toString() }
        f("TEXTJOIN", 3..MANY, "rvr") {
            val seps = ArrayList<String>(); each(0) { seps.add(e.str(it)) }; val skip = bool(1); val sb = StringBuilder(); var k = 0
            for (i in 2 until size) each(i) { x -> val t = e.str(x); if (!skip || t.isNotEmpty()) { if (k > 0 && seps.isNotEmpty()) sb.append(seps[(k - 1) % seps.size]); sb.append(t); k++ } }
            if (sb.length > CellOut.MAX_TEXT) err(CALC); sb.toString()
        }
        f("VALUE", 1..1, "v") { num(0) }
        f("NUMBERVALUE", 1..3, "v") {
            if (!has(1) && !has(2)) return@f str(0).let { if (it.isBlank()) 0.0 else num(0) }
            var s = str(0).filter { !it.isWhitespace() }; val d = str(1, ",").take(1); val g = str(2, ".").take(1); if (d.isEmpty()) err(VALUE)
            var pc = 0; while (s.endsWith("%")) { pc++; s = s.dropLast(1) }
            val at = s.indexOf(d); if (at >= 0 && g.isNotEmpty() && s.indexOf(g, at) >= 0) err(VALUE)
            if (g.isNotEmpty()) s = s.replace(g, ""); if (s.isEmpty()) 0.0 else (s.replace(d, ".").toDoubleOrNull() ?: err(VALUE)) / 100.0.pow(pc)
        }
        f("TEXT", 2..2, "v") {
            val x = any(0); val code = str(1)
            val v = when (x) { null -> 0.0; is Double -> x; is String -> e.src.number(x) ?: CellEntry.serialOf(x, base); else -> null }
            if (v == null) (if (x is Boolean) e.str(x) else if (code.contains('@')) code.replace("@", x.toString()).replace("\"", "") else x.toString())
            else if (code.isEmpty()) "" else try { NumFmt.format(v, code, base != 0).first } catch (_: Exception) { err(VALUE) }
        }
        f("FIXED", 1..3, "v") { val d = int(1, 2); if (d > 127) err(VALUE); val x = FxMath.round(num(0), d, RoundingMode.HALF_UP); NumFmt.format(x, (if (bool(2)) "0" else "#,##0") + (if (d > 0) "." + "0".repeat(d) else ""), false).first }
        f("DOLLAR", 1..2, "v") { val d = int(1, 2); val x = FxMath.round(num(0), d, RoundingMode.HALF_UP); (if (x < 0) "-" else "") + "Rp" + NumFmt.format(abs(x), "#,##0" + (if (d > 0) "." + "0".repeat(d) else ""), false).first }
        f("ENCODEURL", 1..1, "v") { java.net.URLEncoder.encode(str(0), "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~") }
        f("VALUETOTEXT", 1..2, "v") { show(any(0), int(1, 0) == 1) }
        f("ARRAYTOTEXT", 1..2, "rv") { val a = arr(0); val s = int(1, 0) == 1; val t = (0 until a.h).joinToString(if (s) ";" else ", ") { i -> (0 until a.w).joinToString(if (s) "," else ", ") { j -> show(a.at(i, j), s) } }; if (s) "{$t}" else t }

        /** Letak pemisah ke-[n] (negatif = dari belakang); pemisahnya boleh beberapa. */
        fun FxArgs.cut(after: Boolean): Any? {
            val s = str(0); val ds = ArrayList<String>(); each(1) { ds.add(e.str(it)) }; val n = int(2, 1); val low = int(3, 0) == 1; val edge = int(4, 0) == 1
            if (n == 0) err(VALUE)
            if (ds.any { it.isEmpty() }) return if (after == (n > 0)) s else ""
            val at = ArrayList<IntArray>(); var i = 0
            while (i <= s.length) { val m = ds.mapNotNull { d -> s.indexOf(d, i, low).let { if (it < 0) null else intArrayOf(it, d.length) } }.minWithOrNull(compareBy({ it[0] }, { -it[1] })) ?: break; at.add(m); i = m[0] + m[1] }
            if (edge) if (n > 0) at.add(intArrayOf(s.length, 0)) else at.add(0, intArrayOf(0, 0))
            val m = at.getOrNull(if (n > 0) n - 1 else at.size + n) ?: return if (has(5)) any(5) else err(NA)
            return if (after) s.substring(m[0] + m[1]) else s.substring(0, m[0])
        }
        f("TEXTBEFORE", 2..6, "vrvvvv") { cut(false) }; f("TEXTAFTER", 2..6, "vrvvvv") { cut(true) }
        new("TEXTSPLIT", 2..6, "vrrvvv") {
            fun seps(i: Int): List<String> { val l = ArrayList<String>(); if (has(i)) each(i) { l.add(e.str(it)) }; if (l.any { it.isEmpty() }) err(VALUE); return l }
            val cs = seps(1); val rs = seps(2); if (cs.isEmpty() && rs.isEmpty()) err(VALUE); val skip = bool(3); val low = int(4, 0) == 1
            fun split(t: String, d: List<String>): List<String> { if (d.isEmpty()) return listOf(t); val p = t.split(*d.sortedByDescending { it.length }.toTypedArray(), ignoreCase = low); return if (skip) p.filter { it.isNotEmpty() } else p }
            val rows = split(str(0), rs).map { split(it, cs) }.filter { !skip || it.isNotEmpty() }; if (rows.isEmpty()) err(CALC)
            val w = rows.maxOf { it.size }.coerceAtLeast(1); Arr(rows.size, w, Array(rows.size * w) { rows[it / w].getOrNull(it % w) ?: orElse(5, NA) })
        }
    }
    private fun FxArgs.show(v: Any?, strict: Boolean): String = when (v) { null -> ""; is String -> if (strict) "\"" + v.replace("\"", "\"\"") + "\"" else v; is FErr -> v.code; else -> e.str(v) }

    private fun regex() {
        fun FxArgs.rx(i: Int, low: Int): Regex = try { Regex(str(i), if (int(low, 0) == 1) setOf(RegexOption.IGNORE_CASE) else emptySet()) } catch (_: Exception) { err(VALUE) }
        f("REGEXTEST", 2..3, "v") { rx(1, 2).containsMatchIn(str(0)) }
        new("REGEXEXTRACT", 2..4, "v") {
            val r = rx(1, 3); val s = str(0)
            when (int(2, 0)) {
                1 -> { val l = r.findAll(s).map { it.value }.toList(); if (l.isEmpty()) err(NA); Arr(l.size, 1, Array(l.size) { l[it] }) }
                2 -> { val g = (r.find(s) ?: err(NA)).groupValues.drop(1); if (g.isEmpty()) err(NA); Arr(1, g.size, Array(g.size) { g[it] }) }
                else -> (r.find(s) ?: err(NA)).value
            }
        }
        f("REGEXREPLACE", 3..5, "v") { val r = rx(1, 4); val s = str(0); val t = str(2); val k = int(3, 0); if (k == 0) r.replace(s, t) else { val l = r.findAll(s).toList(); val m = l.getOrNull(if (k > 0) k - 1 else l.size + k); if (m == null) s else s.substring(0, m.range.first) + r.replaceFirst(m.value, t) + s.substring(m.range.last + 1) } }
    }

    // ================= TANGGAL & JAM =================

    /** Minggu = 1 … Sabtu = 7. */
    private fun dow(s: Double): Int = (((s - 1) % 7 + 7) % 7).toInt() + 1
    private fun leap(y: Int) = y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)
    private fun dim(y: Int, m: Int) = when (m) { 2 -> if (leap(y)) 29 else 28; 4, 6, 9, 11 -> 30; else -> 31 }
    private fun isoWeek(s: Double): Int { val th = s - (dow(s) + 5) % 7 + 3; val y = dateParts(th)[0]; return ((th - serial(y, 1, 1)) / 7).toInt() + 1 }

    internal fun yearFrac(s0: Double, e0: Double, basis: Int): Double? {
        val a = minOf(s0, e0); val b = maxOf(s0, e0); if (a == b) return 0.0
        val p = dateParts(a); val q = dateParts(b)
        return when (basis) {
            0, 4 -> days360(p, q, basis == 4) / 360.0
            1 -> {
                val (y1, m1, d1) = p; val (y2, m2, d2) = q
                val len = if (y1 == y2 || (y1 + 1 == y2 && (m1 > m2 || (m1 == m2 && d1 >= d2)))) {
                    if (y1 == y2 && leap(y1) || (leap(y1) && a <= serial(y1, 2, 29) && b >= serial(y1, 2, 29)) || (leap(y2) && b >= serial(y2, 2, 29) && a <= serial(y2, 2, 29))) 366.0 else 365.0
                } else (serial(y2 + 1, 1, 1) - serial(y1, 1, 1)) / (y2 - y1 + 1)
                (b - a) / len
            }
            2 -> (b - a) / 360; 3 -> (b - a) / 365; else -> null
        }
    }
    private fun days360(p: IntArray, q: IntArray, euro: Boolean): Double {
        var d1 = p[2]; var d2 = q[2]
        if (euro) { d1 = minOf(d1, 30); d2 = minOf(d2, 30) } else {
            val last1 = p[1] == 2 && d1 == dim(p[0], 2); val last2 = q[1] == 2 && d2 == dim(q[0], 2)
            if (last1 && last2) d2 = 30
            if (last1) d1 = 30
            if (d2 == 31 && d1 >= 30) d2 = 30
            if (d1 == 31) d1 = 30
        }
        return ((q[0] - p[0]) * 360 + (q[1] - p[1]) * 30 + (d2 - d1)).toDouble()
    }

    private fun date() {
        f("TODAY", 0..0, "v") { Calendar.getInstance().let { serial(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH)) - base } }
        f("NOW", 0..0, "v") { Calendar.getInstance().let { serial(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH)) - base + (it.get(Calendar.HOUR_OF_DAY) * 3600 + it.get(Calendar.MINUTE) * 60 + it.get(Calendar.SECOND)) / 86400.0 } }
        f("DATE", 3..3, "v") { var y = int(0); if (y in 0..1899) y += 1900; if (y !in 1900..9999) err(NUM); back(serial(y, int(1), int(2))) }
        f("YEAR", 1..1, "v") { dateParts(day(0))[0].toDouble() }; f("MONTH", 1..1, "v") { dateParts(day(0))[1].toDouble() }; f("DAY", 1..1, "v") { dateParts(day(0))[2].toDouble() }
        fun clock(n: String, g: (Long) -> Long) = f(n, 1..1, "v") { val x = num(0); if (x < 0) err(NUM); g(Math.round((x - floor(x)) * 86400) % 86400).toDouble() }
        clock("HOUR") { it / 3600 }; clock("MINUTE") { it / 60 % 60 }; clock("SECOND") { it % 60 }
        f("TIME", 3..3, "v") { val s = int(0) * 3600.0 + int(1) * 60.0 + int(2); if (s < 0) err(NUM); (s % 86400) / 86400 }
        f("DATEVALUE", 1..1, "v") { val x = any(0); if (x is Double) err(VALUE); floor(CellEntry.serialOf(str(0), base)?.takeIf { it >= 1 } ?: err(VALUE)) }
        f("TIMEVALUE", 1..1, "v") { val x = CellEntry.serialOf(str(0), base) ?: err(VALUE); x - floor(x) }
        fun shift(p: IntArray, k: Int): IntArray { val m = p[0] * 12L + p[1] - 1 + k; return intArrayOf(Math.floorDiv(m, 12L).toInt(), Math.floorMod(m, 12L).toInt() + 1) }
        f("EDATE", 2..2, "v") { val p = dateParts(day(0)); val (y, m) = shift(p, int(1)); if (y !in 1900..9999) err(NUM); back(serial(y, m, minOf(p[2], dim(y, m)))) }
        f("EOMONTH", 2..2, "v") { val (y, m) = shift(dateParts(day(0)), int(1)); if (y !in 1900..9999) err(NUM); back(serial(y, m, dim(y, m))) }
        f("DAYS", 2..2, "v") { day(0) - day(1) }
        f("DAYS360", 2..3, "v") { days360(dateParts(day(0)), dateParts(day(1)), bool(2)) }
        f("DATEDIF", 3..3, "v") {
            val a = day(0); val b = day(1); if (a > b) err(NUM); val p = dateParts(a); val q = dateParts(b); val early = q[2] < p[2]
            val months = (q[0] - p[0]) * 12 + q[1] - p[1] - (if (early) 1 else 0)
            when (str(2).uppercase(Locale.ROOT)) {
                "D" -> b - a; "M" -> months.toDouble(); "Y" -> floor(months / 12.0); "YM" -> (months % 12).toDouble()
                "MD" -> if (!early) (q[2] - p[2]).toDouble() else { val (y, m) = shift(q, -1); b - serial(y, m, p[2]) }
                "YD" -> { var y = q[0]; if (serial(y, p[1], p[2]) > b) y--; b - serial(y, p[1], p[2]) }
                else -> err(NUM)
            }
        }
        f("YEARFRAC", 2..3, "v") { yearFrac(day(0), day(1), int(2, 0)) ?: err(NUM) }
        f("WEEKDAY", 1..2, "v") { val d = dow(day(0)); when (val t = int(1, 1)) { 1, 17 -> d; 2, 11 -> (d + 5) % 7 + 1; 3 -> (d + 5) % 7; in 12..16 -> (d - (t - 10) + 6) % 7 + 1; else -> err(NUM) }.toDouble() }
        f("ISOWEEKNUM", 1..1, "v") { isoWeek(day(0)).toDouble() }
        f("WEEKNUM", 1..2, "v") {
            val d = day(0); val t = int(1, 1); if (t == 21) return@f isoWeek(d).toDouble()
            val start = when (t) { 1, 17 -> 1; 2, 11 -> 2; in 12..16 -> t - 9; else -> err(NUM) }
            val jan = serial(dateParts(d)[0], 1, 1); floor((d - jan + (dow(jan) - start + 7) % 7) / 7) + 1
        }
        /** Hari libur mingguan: Senin … Minggu. */
        fun FxArgs.week(i: Int): BooleanArray {
            if (!has(i)) return BooleanArray(7) { it > 4 }
            val x = any(i)
            if (x is String) { if (x.length != 7 || x.any { it != '0' && it != '1' }) err(VALUE); return BooleanArray(7) { x[it] == '1' } }
            return when (val k = int(i)) { in 1..7 -> BooleanArray(7) { it == (k + 4) % 7 || it == (k + 5) % 7 }; in 11..17 -> BooleanArray(7) { it == (k - 11 + 6) % 7 }; else -> err(NUM) }
        }
        fun FxArgs.between(off: BooleanArray, hol: Set<Double>): Double {
            val s = day(0); val t = day(1); val a = minOf(s, t); val b = maxOf(s, t); val work = off.count { !it }; if (work == 0) return 0.0
            fun open(d: Double) = !off[(dow(d) + 5) % 7]
            val weeks = floor((b - a + 1) / 7); var n = weeks * work; var d = a + weeks * 7; while (d <= b) { if (open(d)) n++; d++ }
            for (h in hol) if (h in a..b && open(h)) n--
            return if (s > t) -n else n
        }
        fun FxArgs.step(off: BooleanArray, hol: Set<Double>): Double {
            if (off.all { it }) err(VALUE)
            var d = day(0); var n = int(1); val s = if (n < 0) -1 else 1; n = abs(n)
            while (n > 0) { d += s; if (d < 0 || d > 2958465) err(NUM); if (!off[(dow(d) + 5) % 7] && d !in hol) n-- }
            return back(d)
        }
        f("NETWORKDAYS", 2..3, "vvr") { between(BooleanArray(7) { it > 4 }, holidays(2)) }
        f("NETWORKDAYS.INTL", 2..4, "vvvr") { between(week(2), holidays(3)) }
        f("WORKDAY", 2..3, "vvr") { step(BooleanArray(7) { it > 4 }, holidays(2)) }
        f("WORKDAY.INTL", 2..4, "vvvr") { step(week(2), holidays(3)) }
    }

    // ================= LOGIKA =================

    private fun lz(names: String, a: IntRange, cls: String, run: FxArgs.() -> Any?) = put(names, a, cls, lazy = true, run = run)

    private fun logic() {
        f("TRUE", 0..0, "v") { true }; f("FALSE", 0..0, "v") { false }
        f("NOT", 1..1, "v") { !bool(0) }
        fun fold(n: String, start: Boolean, g: (Boolean, Boolean) -> Boolean) = f(n, 1..MANY, "r") {
            var r = start; var any = false
            for (i in 0 until size) when (val x = raw(i)) {
                is RangeV, is Arr -> walk(x) { y -> when (y) { is Boolean -> { r = g(r, y); any = true }; is Double -> { r = g(r, y != 0.0); any = true }; is FErr -> err(y) } }
                else -> { r = g(r, e.bool(x)); any = true }
            }
            if (!any) err(VALUE); r
        }
        fold("AND", true) { a, b -> a && b }; fold("OR", false) { a, b -> a || b }; fold("XOR", false) { a, b -> a != b }

        /** Argumen [i] apa adanya (rujukan tetap rujukan); yang dikosongkan = 0. */
        fun FxArgs.take(i: Int): Any? = if (has(i)) e.ref(n[i]) else 0.0
        lz("IF", 2..3, "vrr") {
            val c = e.eval(n[0])
            if (!e.many(c)) return@lz if (e.bool(c)) take(1) else if (size > 2) take(2) else false
            val a = e.arr(c); val t by lazy(LazyThreadSafetyMode.NONE) { e.arr(e.trap { take(1) }) }; val o by lazy(LazyThreadSafetyMode.NONE) { e.arr(if (size > 2) e.trap { take(2) } else false) }
            val yes = a.v.any { it !is FErr && e.trap { e.bool(it) } == true }; val no = a.v.any { it !is FErr && e.trap { e.bool(it) } == false }
            e.spread(listOfNotNull(a, if (yes) t else null, if (no) o else null)) { i, j -> val x = a.cast(i, j); if (x is FErr) err(x); (if (e.bool(x)) t else o).cast(i, j) }
        }
        fun rescue(name: String, hit: (FErr) -> Boolean) = lz(name, 2..2, "vv") {
            val v = try { e.ref(n[0]) } catch (x: ErrEx) { if (x.err === LATER) throw x; x.err }
            fun bad(x: Any?): Boolean { if (x === LATER) err(LATER); return x is FErr && hit(x) }
            if (!e.many(v)) { val x = when (v) { is RangeV -> v.at(v.r1, v.c1); is Arr -> v.v[0]; else -> v }; return@lz if (bad(x)) take(1) else if (x is FErr) err(x) else v }
            val a = e.arr(v); if (a.v.none { bad(it) }) return@lz v
            val b = e.arr(take(1)); e.spread(listOf(a, b)) { i, j -> val x = a.cast(i, j); if (bad(x)) b.cast(i, j) else x }.like(a)
        }
        rescue("IFERROR") { true }; rescue("IFNA") { it.code == NA.code }
        lz("IFS", 2..254, "vr(vr)") {
            if (size % 2 != 0) err(NA)
            val c = List(size / 2) { it * 2 }
            fun go(k: Int): Any? {
                if (k >= c.size) err(NA)
                val x = e.eval(n[c[k]]); if (!e.many(x)) return if (e.bool(x)) take(c[k] + 1) else go(k + 1)
                val a = e.arr(x); val t = e.arr(e.trap { take(c[k] + 1) }); val o = e.arr(e.trap { go(k + 1) })
                return e.spread(listOf(a, t, o)) { i, j -> val y = a.cast(i, j); if (y is FErr) err(y); (if (e.bool(y)) t else o).cast(i, j) }
            }
            go(0)
        }
        lz("SWITCH", 3..254, "v(vr)") {
            val x = e.eval(n[0])
            fun pick(v: Any?): Any? { var i = 1; while (i + 1 < size) { if (same(v, e.scalar(e.eval(n[i])))) return take(i + 1); i += 2 }; return if (i < size) take(i) else err(NA) }
            if (!e.many(x)) pick(e.scalar(x)) else { val a = e.arr(x); e.spread(listOf(a)) { i, j -> val y = a.cast(i, j); if (y is FErr) err(y); e.scalar(pick(y)) } }
        }
        lz("CHOOSE", 2..255, "vr") {
            val x = e.eval(n[0]); fun at(v: Double): Int = FxMath.cut(v).toInt().also { if (it < 1 || it >= size) err(VALUE) }
            if (!e.many(x)) return@lz take(at(e.num(x)))
            val a = e.arr(x); val m = HashMap<Int, Arr>(); for (v in a.v) if (v !is FErr) e.trap { at(e.num(v)).let { k -> m.getOrPut(k) { e.arr(e.trap { take(k) }) } } }
            e.spread(listOf(a) + m.values) { i, j -> val y = a.cast(i, j); if (y is FErr) err(y); m[at(e.num(y))]!!.cast(i, j) }
        }
    }
    private fun FxArgs.same(a: Any?, b: Any?): Boolean = (a == null && b == null) || (rank(a ?: 0.0) == rank(b ?: 0.0) && e.compareValues(a, b) == 0)

    private fun info() {
        f("ISBLANK", 1..1, "e") { raw(0) == null }
        f("ISNUMBER", 1..1, "e") { raw(0) is Double }; f("ISTEXT", 1..1, "e") { raw(0) is String }; f("ISNONTEXT", 1..1, "e") { raw(0) !is String }; f("ISLOGICAL", 1..1, "e") { raw(0) is Boolean }
        f("ISERROR", 1..1, "e") { raw(0) is FErr }; f("ISNA", 1..1, "e") { (raw(0) as? FErr)?.code == NA.code }; f("ISERR", 1..1, "e") { (raw(0) as? FErr)?.let { it.code != NA.code } == true }
        f("ISEVEN", 1..1, "v") { if (any(0) is Boolean) err(VALUE); FxMath.cut(num(0)) % 2 == 0.0 }; f("ISODD", 1..1, "v") { if (any(0) is Boolean) err(VALUE); FxMath.cut(num(0)) % 2 != 0.0 }
        lz("ISREF", 1..1, "r") { try { e.ref(n[0]) is RangeV } catch (x: ErrEx) { if (x.err === LATER) throw x; false } }
        f("ISFORMULA", 1..1, "r") { val r = rng(0); r.en.src.raw(r.r1, r.c1).let { it != null && it.length > 1 && it[0] == '=' && r.en.src.stored(r.r1, r.c1)?.value !is String } }
        f("N", 1..1, "v") { when (val x = any(0)) { is Double -> x; is Boolean -> if (x) 1.0 else 0.0; else -> 0.0 } }
        f("NA", 0..0, "v") { err(NA) }
        f("ERROR.TYPE", 1..1, "e") { when ((raw(0) as? FErr)?.code) { "#NULL!" -> 1.0; "#DIV/0!" -> 2.0; "#VALUE!" -> 3.0; "#REF!" -> 4.0; "#NAME?" -> 5.0; "#NUM!" -> 6.0; "#N/A" -> 7.0; "#GETTING_DATA" -> 8.0; "#SPILL!" -> 9.0; "#CALC!" -> 14.0; else -> err(NA) } }
        lz("TYPE", 1..1, "x") { val v = try { e.eval(n[0]) } catch (x: ErrEx) { if (x.err === LATER) throw x; x.err }; when { e.many(v) -> 64.0; v is String -> 2.0; v is Boolean -> 4.0; v is FErr -> 16.0; v is Lam -> 128.0; else -> 1.0 } }
        f("SHEET", 0..1, "r") { if (has(0)) (when (val x = raw(0)) { is RangeV -> x.en; is String -> e.src.sheet(x) ?: err(NA); else -> err(NA) }).src.order().toDouble() else e.src.order().toDouble() }
        f("SHEETS", 0..0, "v") { e.src.sheets().toDouble() }
        f("CELL", 1..2, "vr") {
            val r = if (has(1)) rng(1) else RangeV(e, e.curR, e.curC, e.curR, e.curC)
            when (str(0).lowercase(Locale.ROOT)) {
                "row" -> r.r1 + 1.0; "col" -> r.c1 + 1.0; "address" -> "$" + CellRange.colName(r.c1) + "$" + (r.r1 + 1); "contents" -> r.value(r.r1, r.c1) ?: 0.0
                "type" -> when (r.at(r.r1, r.c1)) { null -> "b"; is String -> "l"; else -> "v" }
                else -> err(LATER)
            }
        }
    }

    // ================= PENCARIAN & RUJUKAN =================

    private fun look() {
        fun table(name: String, vert: Boolean) = f(name, 3..4, "vrvv") {
            val key = any(0); val t = raw(1); val idx = int(2); val approx = bool(3, true)
            if (idx < 1) err(VALUE)
            if (t is RangeV) {
                if (idx > (if (vert) t.w else t.h)) err(REF)
                val x = vec(if (vert) RangeV(t.en, t.r1, t.c1, t.r2, t.c1) else RangeV(t.en, t.r1, t.c1, t.r1, t.c2))
                val at = if (approx) near(x, key) else seek(x, key, 2); if (at < 0) err(NA)
                if (vert) t.value(t.r1 + at, t.c1 + idx - 1) else t.value(t.r1 + idx - 1, t.c1 + at)
            } else {
                val a = arr(1); if (idx > (if (vert) a.w else a.h)) err(REF)
                val x = FxArgs.Vec(if (vert) a.h else a.w, vert, "") { if (vert) a.at(it, 0) else a.at(0, it) }
                val at = if (approx) near(x, key) else seek(x, key, 2); if (at < 0) err(NA)
                (if (vert) a.at(at, idx - 1) else a.at(idx - 1, at)).also { if (it is FErr) err(it) }
            }
        }
        table("VLOOKUP", true); table("HLOOKUP", false)
        f("LOOKUP", 2..3, "vrr") {
            val a = raw(1); val key = any(0)
            val flat = when (a) { is RangeV -> a.h == 1 || a.w == 1; is Arr -> a.h == 1 || a.w == 1; else -> true }
            if (flat) { val x = vec(a); val at = near(x, key); if (at < 0) err(NA); (if (has(2)) vec(raw(2)) else x).get(at).also { if (it is FErr) err(it) } }
            else { val t = arr(1); val vert = t.tall >= t.wide; val x = FxArgs.Vec(if (vert) t.h else t.w, vert, "") { if (vert) t.at(it, 0) else t.at(0, it) }; val at = near(x, key); if (at < 0) err(NA); (if (vert) t.at(at, t.w - 1) else t.at(t.h - 1, at)).also { if (it is FErr) err(it) } }
        }
        f("MATCH", 2..3, "vrv") { val t = num(2, 1.0); val x = vec(raw(1)); val at = if (t == 0.0) seek(x, any(0), 2) else near(x, any(0), t < 0); if (at < 0) err(NA); at + 1.0 }
        f("XMATCH", 2..4, "vrvv") { val m = int(2, 0); val s = int(3, 1); if (m !in -1..2 || abs(s) !in 1..2) err(VALUE); val at = seek(vec(raw(1)), any(0), m, s < 0); if (at < 0) err(NA); at + 1.0 }
        f("XLOOKUP", 3..6, "vrrrvv") {
            val m = int(4, 0); val s = int(5, 1); if (m !in -1..2 || abs(s) !in 1..2) err(VALUE)
            val x = vec(raw(1)); val r = raw(2); val (h, w) = when (r) { is RangeV -> r.h to r.w; is Arr -> r.tall to r.wide; else -> 1 to 1 }
            val len = when (val q = raw(1)) { is RangeV -> if (x.tall) q.h else q.w; is Arr -> if (x.tall) q.tall else q.wide; else -> 1 }
            if (len != (if (x.tall) h else w)) err(VALUE)
            val at = seek(x, any(0), m, s < 0)
            if (at < 0) (if (has(3)) raw(3) else err(NA)) else when (r) {
                is RangeV -> if (x.tall) RangeV(r.en, r.r1 + at, r.c1, r.r1 + at, r.c2) else RangeV(r.en, r.r1, r.c1 + at, r.r2, r.c1 + at)
                is Arr -> if (at >= (if (x.tall) r.h else r.w)) null else if (x.tall) (if (r.w == 1) r.at(at, 0).also { if (it is FErr) err(it) } else Arr(1, r.w, Array(r.w) { r.at(at, it) })) else (if (r.h == 1) r.at(0, at).also { if (it is FErr) err(it) } else Arr(r.h, 1, Array(r.h) { r.at(it, at) }))
                else -> r
            }
        }
        f("INDEX", 2..4, "rvvv") {
            val t = raw(0); val (h, w) = when (t) { is RangeV -> t.h to t.w; is Arr -> t.tall to t.wide; else -> 1 to 1 }
            if (has(3) && int(3) != 1) err(REF)
            var r = int(1, 0); var c = int(2, 0)
            if (size == 2 && h == 1 && w > 1) { c = r; r = 1 } else if (size == 2 && w == 1) c = 1
            if (r < 0 || c < 0) err(VALUE); if (r > h || c > w) err(REF)
            if (t is RangeV) { val a = if (r == 0) t.r1 else t.r1 + r - 1; val b = if (r == 0) t.r2 else a; val l = if (c == 0) t.c1 else t.c1 + c - 1; RangeV(t.en, a, l, b, if (c == 0) t.c2 else l) }
            else { val a = arr(0); val rs = if (r == 0) (0 until a.h).toList() else listOf(r - 1); val cs = if (c == 0) (0 until a.w).toList() else listOf(c - 1); if (rs.size == 1 && cs.size == 1) a.cast(rs[0], cs[0]).also { if (it is FErr) err(it) } else Arr(rs.size, cs.size, Array(rs.size * cs.size) { a.cast(rs[it / cs.size], cs[it % cs.size]) }) }
        }
        f("OFFSET", 3..5, "rvvvv") {
            val t = rng(0); val h = if (has(3)) int(3) else t.h; val w = if (has(4)) int(4) else t.w; if (h == 0 || w == 0) err(REF)
            val a = t.r1 + int(1); val b = t.c1 + int(2); val r1 = if (h < 0) a + h + 1 else a; val c1 = if (w < 0) b + w + 1 else b
            if (r1 < 0 || c1 < 0 || r1 + abs(h) > FormulaRefs.MAX_ROWS || c1 + abs(w) > FormulaRefs.MAX_COLS) err(REF)
            RangeV(t.en, r1, c1, r1 + abs(h) - 1, c1 + abs(w) - 1)
        }
        f("INDIRECT", 1..2, "vv") {
            var s = str(0).trim(); if (s.isEmpty()) err(REF)
            if (!bool(1, true)) s = r1c1(s, e.curR, e.curC) ?: err(REF)
            val t = try { FxParser(s).parseAll() } catch (_: Exception) { err(REF) }
            when (t) { is RefN, is RangeN, is TableN, is HashN -> e.ref(t); is NameN -> try { e.ref(t) } catch (x: ErrEx) { if (x.err === LATER) throw x; err(REF) }; else -> err(REF) }
        }
        f("ADDRESS", 2..5, "v") {
            val r = int(0); val c = int(1); val k = int(2, 1); if (r !in 1..FormulaRefs.MAX_ROWS || c !in 1..FormulaRefs.MAX_COLS || k !in 1..4) err(VALUE); val ra = k == 1 || k == 2; val ca = k == 1 || k == 3
            val a = if (bool(3, true)) (if (ca) "$" else "") + CellRange.colName(c - 1) + (if (ra) "$" else "") + r else "R" + (if (ra) "$r" else "[$r]") + "C" + (if (ca) "$c" else "[$c]")
            if (has(4)) (str(4).let { if (it.isEmpty()) "!" else FormulaRefs.prefix(it) }) + a else a
        }
        fun pos(name: String, row: Boolean) = f(name, 0..1, "r") {
            if (!has(0)) return@f (if (row) e.curR else e.curC) + 1.0
            val r = rng(0); if (row) { if (r.h == 1) r.r1 + 1.0 else { val h = minOf(r.h, maxOf(r.lastRow - r.r1 + 1, 1)); Arr(h, 1, Array(h) { r.r1 + it + 1.0 }, r.h, 1) } }
            else if (r.w == 1) r.c1 + 1.0 else { val w = minOf(r.w, maxOf(r.lastCol - r.c1 + 1, 1)); Arr(1, w, Array(w) { r.c1 + it + 1.0 }, 1, r.w) }
        }
        pos("ROW", true); pos("COLUMN", false)
        f("ROWS", 1..1, "r") { when (val x = raw(0)) { is RangeV -> x.h; is Arr -> x.tall; else -> 1 }.toDouble() }
        f("COLUMNS", 1..1, "r") { when (val x = raw(0)) { is RangeV -> x.w; is Arr -> x.wide; else -> 1 }.toDouble() }
        f("AREAS", 1..1, "r") { rng(0); 1.0 }
        f("HYPERLINK", 1..2, "vv") { if (has(1)) any(1) else str(0) }
        f("FORMULATEXT", 1..1, "r") { val r = rng(0); r.en.src.raw(r.r1, r.c1)?.takeIf { it.length > 1 && it[0] == '=' } ?: err(NA) }
        old("TRANSPOSE", 1..1, "a") { val a = arr(0); Arr(a.w, a.h, Array(a.w * a.h) { a.at(it % a.h, it / a.h) }, a.wide, a.tall) }
    }
    private val R1C1 = Regex("R(\\[(-?[0-9]+)]|[0-9]+)?C(\\[(-?[0-9]+)]|[0-9]+)?", RegexOption.IGNORE_CASE)
    private fun r1c1(s: String, r: Int, c: Int): String? {
        val sheet = s.substringBeforeLast('!', "").let { if (it.isEmpty()) "" else "$it!" }
        val p = s.substringAfterLast('!').split(':').map { x ->
            val m = R1C1.matchEntire(x.trim()) ?: return null
            fun at(g: String, rel: String, cur: Int) = if (g.isEmpty()) cur else if (rel.isNotEmpty()) cur + rel.toInt() else g.toInt() - 1
            val a = at(m.groupValues[1], m.groupValues[2], r); val b = at(m.groupValues[3], m.groupValues[4], c); if (a < 0 || b < 0) return null; CellRange.a1(a, b)
        }
        return sheet + p.joinToString(":")
    }

    // ================= LARIK DINAMIS =================

    private fun pickRows(a: Arr, rows: IntArray): Arr = Arr(rows.size, a.w, Array(rows.size * a.w) { a.at(rows[it / a.w], it % a.w) }).like(a)
    private fun pickCols(a: Arr, cols: IntArray): Arr = Arr(a.h, cols.size, Array(a.h * cols.size) { a.at(it / cols.size, cols[it % cols.size]) }).like(a, cols)
    private fun ints(d: List<Int>) = d.toIntArray()

    private fun arrays() {
        new("SEQUENCE", 1..4, "v") { val h = int(0, 1); val w = int(1, 1); val s = num(2, 1.0); val d = num(3, 1.0); if (h < 1 || w < 1) err(if (h == 0 || w == 0) CALC else VALUE); if (h.toLong() * w > FormulaEngine.MAX_CELLS) err(NUM); Arr(h, w, Array(h * w) { s + it * d }) }
        new("RANDARRAY", 0..5, "v") { val h = int(0, 1); val w = int(1, 1); val a = num(2, 0.0); val b = num(3, 1.0); val i = bool(4); if (h < 1 || w < 1 || a > b || h.toLong() * w > FormulaEngine.MAX_CELLS) err(VALUE); Arr(h, w, Array(h * w) { if (i) a + floor(Math.random() * (b - a + 1)) else a + Math.random() * (b - a) }) }
        new("FILTER", 2..3, "rrr") {
            val a = arr(0); val c = arr(1)
            fun on(x: Any?): Boolean { if (x is FErr) err(x); return e.bool(x) }
            val byRow = c.wide == 1 && c.tall == a.tall
            if (!byRow && !(c.tall == 1 && c.wide == a.wide)) err(VALUE)
            val hit = ints((0 until (if (byRow) a.h else a.w)).filter { on(if (byRow) c.cast(it, 0) else c.cast(0, it)) })
            if (hit.isEmpty()) (if (has(2)) raw(2) else err(CALC)) else if (byRow) pickRows(a, hit) else pickCols(a, hit)
        }
        new("SORT", 1..4, "rrrv") {
            val a = arr(0); val byCol = bool(3); val keys = if (has(1)) list(1, 1).map { it.toInt() } else listOf(1); val dirs = if (has(2)) list(2, 2).map { it.toInt() } else listOf(1)
            if (dirs.any { it != 1 && it != -1 } || keys.any { it < 1 || it > (if (byCol) a.h else a.w) }) err(VALUE)
            val o = (0 until (if (byCol) a.w else a.h)).sortedWith { x, y -> var r = 0; for ((k, q) in keys.withIndex()) { val d = dirs.getOrElse(k) { dirs.last() } < 0; r = if (byCol) order(a.at(q - 1, x), a.at(q - 1, y), d) else order(a.at(x, q - 1), a.at(y, q - 1), d); if (r != 0) break }; r }
            if (byCol) pickCols(a, ints(o)) else pickRows(a, ints(o))
        }
        new("SORTBY", 2..127, "r(rv)") {
            val a = arr(0); val keys = (1 until size step 2).map { arr(it) }; val down = (1 until size step 2).map { int(it + 1, 1) < 0 }
            val byCol = keys[0].h == 1 && a.w > 1 && keys[0].w == a.w && !(a.h == 1 && keys[0].h == 1 && keys[0].w == 1); val len = if (byCol) a.w else a.h
            if (keys.any { (if (byCol) it.w else it.h) != len || (if (byCol) it.h else it.w) != 1 }) err(VALUE)
            val o = ints((0 until len).sortedWith { x, y -> var r = 0; for (k in keys.indices) { r = order(keys[k].v[x], keys[k].v[y], down[k]); if (r != 0) break }; r })
            if (byCol) pickCols(a, o) else pickRows(a, o)
        }
        new("UNIQUE", 1..3, "rvv") {
            val a = arr(0); val byCol = bool(1); val once = bool(2); val m = LinkedHashMap<List<Any?>, IntArray>()
            for (i in 0 until (if (byCol) a.w else a.h)) { val k = List(if (byCol) a.h else a.w) { j -> (if (byCol) a.at(j, i) else a.at(i, j)).let { x -> if (x is String) x.lowercase(Locale.ROOT) else if (x is FErr) x.code + "\u0000" else x } }; m.getOrPut(k) { intArrayOf(i, 0) }[1]++ }
            val o = ints(m.values.filter { !once || it[1] == 1 }.map { it[0] }); if (o.isEmpty()) err(CALC); if (byCol) pickCols(a, o) else pickRows(a, o)
        }
        fun FxArgs.span(i: Int, len: Int, drop: Boolean): IntRange {
            if (!has(i)) return 0 until len
            val k = int(i); if (k == 0 && !drop) err(CALC); val m = minOf(abs(k), len)
            return (if (drop) (if (k >= 0) m until len else 0 until len - m) else if (k > 0) 0 until m else len - m until len).also { if (it.isEmpty()) err(CALC) }
        }
        for ((name, drop) in listOf("TAKE" to false, "DROP" to true)) new(name, 2..3, "rvv") { val a = arr(0); val r = span(1, a.h, drop); val c = span(2, a.w, drop); pickCols(pickRows(a, ints(r.toList())), ints(c.toList())) }
        fun FxArgs.picks(len: Int): IntArray { val d = Dbl(); for (i in 1 until size) each(i) { d.add(e.num(it)) }; return IntArray(d.n) { val k = d.a[it].toInt(); if (k == 0 || abs(k) > len) err(VALUE); if (k > 0) k - 1 else len + k } }
        new("CHOOSECOLS", 2..254, "r") { val a = arr(0); pickCols(a, picks(a.w)) }; new("CHOOSEROWS", 2..254, "r") { val a = arr(0); pickRows(a, picks(a.h)) }
        new("VSTACK", 1..254, "r") { val xs = List(size) { arr(it) }; val w = xs.maxOf { it.w }; val h = xs.sumOf { it.h }; val out = arrayOfNulls<Any?>(h * w); var k = 0; for (x in xs) for (i in 0 until x.h) for (j in 0 until w) out[k++] = if (j < x.w) x.at(i, j) else NA; Arr(h, w, out).also { it.from = xs[0].from; it.cols = xs[0].cols } }
        new("HSTACK", 1..254, "r") { val xs = List(size) { arr(it) }; val h = xs.maxOf { it.h }; val w = xs.sumOf { it.w }; val out = arrayOfNulls<Any?>(h * w); for (i in 0 until h) { var k = i * w; for (x in xs) for (j in 0 until x.w) out[k++] = if (i < x.h) x.at(i, j) else NA }; Arr(h, w, out) }
        fun flat(name: String, col: Boolean) = new(name, 1..3, "rvv") {
            val a = arr(0); val skip = int(1, 0); val l = ArrayList<Any?>(); val byCol = bool(2)
            for (k in 0 until a.h * a.w) { val x = if (byCol) a.at(k % a.h, k / a.h) else a.v[k]; if ((skip and 1 == 1 && x == null) || (skip and 2 == 2 && x is FErr)) continue; l.add(x) }
            if (l.isEmpty()) err(CALC); if (col) Arr(l.size, 1, l.toTypedArray()) else Arr(1, l.size, l.toTypedArray())
        }
        flat("TOCOL", true); flat("TOROW", false)
        fun wrap(name: String, rows: Boolean) = new(name, 2..3, "rvv") {
            val a = arr(0); if (a.h > 1 && a.w > 1) err(VALUE); val k = int(1); if (k < 1) err(NUM); val m = (a.v.size + k - 1) / k; val pad = if (has(2)) any(2) else NA
            if (rows) Arr(m, k, Array(m * k) { a.v.getOrElse(it) { pad } }) else Arr(k, m, Array(m * k) { val i = it % m * k + it / m; a.v.getOrElse(i) { pad } })
        }
        wrap("WRAPROWS", true); wrap("WRAPCOLS", false)
        new("EXPAND", 2..4, "rvvv") { val a = arr(0); val h = int(1, a.h); val w = int(2, a.w); if (h < a.h || w < a.w || h.toLong() * w > FormulaEngine.MAX_CELLS) err(VALUE); val pad = if (has(3)) any(3) else NA; Arr(h, w, Array(h * w) { val i = it / w; val j = it % w; if (i < a.h && j < a.w) a.at(i, j) else pad }) }
    }

    private fun lambdas() {
        fun lm(name: String, a: IntRange, run: FxArgs.() -> Any?) = put(name, a, "a", lazy = true, array = true, modern = true, run = run)
        lm("LET", 3..253) {
            if (size % 2 == 0) err(FormulaEngine.ERROR); val was = e.env
            try { for (i in 0 until size - 1 step 2) { val k = n[i] as? NameN ?: err(FormulaEngine.ERROR); val v = e.trap { e.ref(n[i + 1]) }; e.env = Env(k.name, v, e.env) }; e.ref(n.last()) } finally { e.env = was }
        }
        lm("LAMBDA", 1..254) { Lam(n.dropLast(1).map { (it as? NameN ?: err(FormulaEngine.ERROR)).name }, n.last(), e.env) }
        lm("ISOMITTED", 1..1) { val k = (n[0] as? NameN)?.name ?: return@lm false; var x = e.env; while (x != null) { if (x.name.equals(k, true)) return@lm x.value === Miss; x = x.up }; false }
        fun FxArgs.v(i: Int): Any? = if (has(i)) e.ref(n[i]) else null
        fun FxArgs.fn(i: Int): Lam = v(i) as? Lam ?: err(VALUE)
        lm("MAP", 2..254) { val xs = List(size - 1) { e.arr(v(it)) }; val l = fn(size - 1); if (l.params.size != xs.size) err(VALUE); e.spread(xs) { i, j -> e.invoke1(l, *Array(xs.size) { k -> xs[k].cast(i, j) }) } }
        fun FxArgs.args(): Triple<Any?, Any?, Lam> = if (size == 3) Triple(if (has(0)) v(0) else null, v(1), fn(2)) else Triple(null, v(0), fn(1))
        lm("REDUCE", 2..3) { val (a, b, l) = args(); if (l.params.size != 2) err(VALUE); var acc = a; var first = size == 2; for (x in e.arr(b).v) { acc = if (first) x else e.invoke(l, listOf(acc, x)).let { r -> if (r is RangeV && r.single) r.value(r.r1, r.c1) else r }; first = false }; acc }
        lm("SCAN", 2..3) { val (a, b, l) = args(); if (l.params.size != 2) err(VALUE); val x = e.arr(b); var acc: Any? = if (a is RangeV || a is Arr) e.scalar(a) else a; var first = size == 2; Arr(x.h, x.w, Array(x.v.size) { i -> acc = if (first) x.v[i] else e.invoke1(l, acc, x.v[i]); first = false; acc }) }
        lm("BYROW", 2..2) { val x = v(0); val l = fn(1); val a = e.arr(x); Arr(a.h, 1, Array(a.h) { i -> e.invoke1(l, if (x is RangeV) RangeV(x.en, x.r1 + i, x.c1, x.r1 + i, x.c2) else Arr(1, a.w, Array(a.w) { a.at(i, it) })) }) }
        lm("BYCOL", 2..2) { val x = v(0); val l = fn(1); val a = e.arr(x); Arr(1, a.w, Array(a.w) { j -> e.invoke1(l, if (x is RangeV) RangeV(x.en, x.r1, x.c1 + j, x.r2, x.c1 + j) else Arr(a.h, 1, Array(a.h) { a.at(it, j) })) }) }
        lm("MAKEARRAY", 3..3) { val h = e.num(v(0)).toInt(); val w = e.num(v(1)).toInt(); val l = fn(2); if (h < 1 || w < 1 || h.toLong() * w > FormulaEngine.MAX_CELLS) err(VALUE); Arr(h, w, Array(h * w) { e.invoke1(l, it / w + 1.0, it % w + 1.0) }) }
    }

    // ================= KEUANGAN =================

    private fun pmt(r: Double, n: Double, pv: Double, fv: Double, t: Double): Double = if (r == 0.0) -(pv + fv) / n else { val q = (1 + r).pow(n); -r * (pv * q + fv) / ((1 + r * t) * (q - 1)) }
    private fun fv(r: Double, n: Double, p: Double, pv: Double, t: Double): Double = if (r == 0.0) -(pv + p * n) else { val q = (1 + r).pow(n); -(pv * q + p * (1 + r * t) * (q - 1) / r) }
    private fun ipmt(r: Double, k: Double, n: Double, pv: Double, f: Double, t: Double): Double = if (t == 1.0 && k == 1.0) 0.0 else fv(r, k - 1, pmt(r, n, pv, f, t), pv, t).let { b -> (if (t == 1.0) b / (1 + r) else b) * r }

    /** Akar [g] di sekitar [guess]: Newton, lalu dibelah dua bila tidak bertemu. */
    private fun FxArgs.root(guess: Double, g: (Double) -> Double): Double {
        var x = guess
        for (k in 0 until 60) { val y = g(x); if (y.isNaN()) break; if (abs(y) < 1e-10) return x; val d = (g(x + 1e-7) - y) / 1e-7; if (d == 0.0 || d.isNaN()) break; val z = x - y / d; if (abs(z - x) < 1e-13 * maxOf(1.0, abs(z))) return z; x = if (z <= -1) (x - 1) / 2 else z }
        var lo = -0.999999; var a = g(lo); var hi = lo
        for (s in doubleArrayOf(-0.99, -0.9, -0.5, -0.2, -0.05, 0.0, 0.01, 0.05, 0.1, 0.2, 0.5, 1.0, 2.0, 5.0, 10.0, 100.0, 1000.0)) { val b = g(s); if (!a.isNaN() && !b.isNaN() && a * b <= 0) { hi = s; break }; lo = s; a = b }
        if (hi <= lo) err(NUM)
        for (k in 0 until 200) { val m = (lo + hi) / 2; val y = g(m); if (y == 0.0) return m; if (a * y < 0) hi = m else { lo = m; a = y } }
        return (lo + hi) / 2
    }

    private fun money() {
        f("PMT", 3..5, "v") { val n = num(1); if (n == 0.0) err(NUM); e.fin(pmt(num(0), n, num(2), num(3, 0.0), kind(4))) }
        f("FV", 3..5, "v") { e.fin(fv(num(0), num(1), num(2), num(3, 0.0), kind(4))) }
        f("PV", 3..5, "v") { val r = num(0); val n = num(1); val p = num(2); val f = num(3, 0.0); e.fin(if (r == 0.0) -(f + p * n) else { val q = (1 + r).pow(n); -(f + p * (1 + r * kind(4)) * (q - 1) / r) / q }) }
        f("NPER", 3..5, "v") { val r = num(0); val p = num(1); val pv = num(2); val f = num(3, 0.0); if (r == 0.0) { if (p == 0.0) err(NUM); -(pv + f) / p } else { val a = p * (1 + r * kind(4)); e.fin(ln((a - f * r) / (pv * r + a)) / ln(1 + r)) } }
        f("RATE", 3..6, "v") { val n = num(0); val p = num(1); val pv = num(2); val f = num(3, 0.0); val t = kind(4); if (n <= 0) err(NUM); root(num(5, 0.1)) { r -> if (abs(r) < 1e-11) pv + p * n + f else { val q = (1 + r).pow(n); pv * q + p * (1 + r * t) * (q - 1) / r + f } } }
        f("IPMT", 4..6, "v") { val k = num(1); val n = num(2); if (k < 1 || k > n) err(NUM); e.fin(ipmt(num(0), k, n, num(3), num(4, 0.0), kind(5))) }
        f("PPMT", 4..6, "v") { val k = num(1); val n = num(2); if (k < 1 || k > n) err(NUM); val f = num(4, 0.0); val t = kind(5); e.fin(pmt(num(0), n, num(3), f, t) - ipmt(num(0), k, n, num(3), f, t)) }
        fun cum(name: String, interest: Boolean) = f(name, 6..6, "v") { val r = num(0); val n = num(1); val pv = num(2); val a = int(3); val b = int(4); val t = num(5); if (r <= 0 || n <= 0 || pv <= 0 || a < 1 || b < a || b > n || (t != 0.0 && t != 1.0)) err(NUM); val p = pmt(r, n, pv, 0.0, t); (a..b).sumOf { ipmt(r, it.toDouble(), n, pv, 0.0, t).let { i -> if (interest) i else p - i } } }
        cum("CUMIPMT", true); cum("CUMPRINC", false)
        f("ISPMT", 4..4, "v") { val n = num(2); if (n == 0.0) err(DIV0); num(3) * num(0) * (num(1) / n - 1) }
        f("NPV", 2..255, "vr") { val r = num(0); if (r == -1.0) err(DIV0); var k = 0; var s = 0.0; nums(1) { s += it / (1 + r).pow(++k) }; e.fin(s) }
        f("IRR", 1..2, "rv") { val d = list(0, 0); if (d.none { it > 0 } || d.none { it < 0 }) err(NUM); root(num(1, 0.1)) { r -> var s = 0.0; for (i in d.indices) s += d[i] / (1 + r).pow(i); s } }
        f("MIRR", 3..3, "rvv") { val d = list(0, 0); val a = num(1); val b = num(2); val n = d.size; if (d.none { it > 0 } || d.none { it < 0 }) err(DIV0); var p = 0.0; var q = 0.0; for (i in d.indices) if (d[i] > 0) p += d[i] * (1 + b).pow(n - 1 - i) else q += d[i] / (1 + a).pow(i); (p / -q).pow(1.0 / (n - 1)) - 1 }
        fun FxArgs.flow(i: Int): Pair<DoubleArray, DoubleArray> { val a = list(i, i); val b = list(i + 1, i + 1); if (a.size != b.size || a.isEmpty()) err(NUM); for (k in b.indices) b[k] = floor(b[k]); if (b.any { it < b[0] }) err(NUM); return a to b }
        f("XNPV", 3..3, "vrr") { val r = num(0); val (v, d) = flow(1); if (r <= -1) err(NUM); var s = 0.0; for (i in v.indices) s += v[i] / (1 + r).pow((d[i] - d[0]) / 365); e.fin(s) }
        f("XIRR", 2..3, "rrv") { val (v, d) = flow(0); if (v.none { it > 0 } || v.none { it < 0 }) err(NUM); root(num(2, 0.1)) { r -> var s = 0.0; for (i in v.indices) s += v[i] / (1 + r).pow((d[i] - d[0]) / 365); s } }
        f("SLN", 3..3, "v") { val n = num(2); if (n == 0.0) err(DIV0); (num(0) - num(1)) / n }
        f("SYD", 4..4, "v") { val n = num(2); val k = num(3); if (n <= 0 || k < 1 || k > n) err(NUM); (num(0) - num(1)) * (n - k + 1) * 2 / (n * (n + 1)) }
        f("DB", 4..5, "v") {
            val c = num(0); val s = num(1); val n = num(2); val k = int(3); val m = num(4, 12.0); if (c < 0 || s < 0 || n <= 0 || k < 1 || k > n + (if (m < 12) 1 else 0) || m !in 1.0..12.0) err(NUM); if (c == 0.0) return@f 0.0
            val r = FxMath.round(1 - (s / c).pow(1 / n), 3, RoundingMode.HALF_UP); var sum = 0.0; var d = 0.0
            for (i in 1..k) { d = if (i == 1) c * r * m / 12 else if (i > n) (c - sum) * r * (12 - m) / 12 else (c - sum) * r; sum += d }; d
        }
        fun ddb(c: Double, s: Double, n: Double, k: Double, x: Double): Double { val r = minOf(x / n, 1.0); val old = if (r == 1.0) (if (k == 1.0) c else 0.0) else c * (1 - r).pow(k - 1); return maxOf(0.0, old - maxOf(c * (1 - r).pow(k), s)).let { if (r == 1.0 && k == 1.0) maxOf(0.0, c - s) else it } }
        f("DDB", 4..5, "v") { val c = num(0); val s = num(1); val n = num(2); val k = num(3); val x = num(4, 2.0); if (c < 0 || s < 0 || n <= 0 || k < 1 || k > n || x <= 0) err(NUM); ddb(c, s, n, k, x) }
        f("VDB", 5..7, "v") {
            val c = num(0); val s = num(1); val n = num(2); val a = num(3); val b = num(4); val x = num(5, 2.0); val keep = bool(6); if (c < 0 || s < 0 || n <= 0 || a < 0 || b < a || b > n || x <= 0) err(NUM)
            /** Susut sampai waktu [t], pindah ke garis lurus begitu lebih besar. */
            fun until(t: Double): Double { var left = c; var sum = 0.0; var i = 0; var line = false; var flat = 0.0; while (i < t) { val part = minOf(1.0, t - i); val d = minOf(left * minOf(x / n, 1.0), maxOf(0.0, left - s)); val l = if (n - i > 0) (left - s) / (n - i) else 0.0; if (!keep && !line && l > d) { line = true; flat = l }; val u = if (line) minOf(flat, maxOf(0.0, left - s)) else d; sum += u * part; left -= u; i++ }; return sum }
            until(b) - until(a)
        }
        f("EFFECT", 2..2, "v") { val r = num(0); val n = int(1); if (r <= 0 || n < 1) err(NUM); (1 + r / n).pow(n) - 1 }
        f("NOMINAL", 2..2, "v") { val r = num(0); val n = int(1); if (r <= 0 || n < 1) err(NUM); n * ((1 + r).pow(1.0 / n) - 1) }
        f("PDURATION", 3..3, "v") { val r = num(0); val p = num(1); val q = num(2); if (r <= 0 || p <= 0 || q <= 0) err(NUM); (ln(q) - ln(p)) / ln(1 + r) }
        f("RRI", 3..3, "v") { val n = num(0); val p = num(1); if (n <= 0 || p == 0.0) err(NUM); e.fin((num(2) / p).pow(1 / n) - 1) }
        f("FVSCHEDULE", 2..2, "vr") { var x = num(0); nums(1, 1) { x *= 1 + it }; x }
        f("DOLLARDE", 2..2, "v") { val x = num(0); val d = FxMath.cut(num(1)); if (d < 0) err(NUM); if (d < 1) err(DIV0); val i = FxMath.cut(x); i + (x - i) * 10.0.pow(Math.ceil(Math.log10(d))) / d }
        f("DOLLARFR", 2..2, "v") { val x = num(0); val d = FxMath.cut(num(1)); if (d < 0) err(NUM); if (d < 1) err(DIV0); val i = FxMath.cut(x); i + (x - i) * d / 10.0.pow(Math.ceil(Math.log10(d))) }
        fun FxArgs.span(a: Int, b: Int, k: Int): Double { val x = day(a); val y = day(b); if (x >= y) err(NUM); return yearFrac(x, y, int(k, 0)) ?: err(NUM) }
        f("DISC", 4..5, "v") { val y = span(0, 1, 4); val p = num(2); val r = num(3); if (p <= 0 || r <= 0) err(NUM); (r - p) / r / y }
        f("INTRATE", 4..5, "v") { val y = span(0, 1, 4); val p = num(2); if (p <= 0) err(NUM); (num(3) - p) / p / y }
        f("RECEIVED", 4..5, "v") { val y = span(0, 1, 4); num(2) / (1 - num(3) * y) }
        f("PRICEDISC", 4..5, "v") { val y = span(0, 1, 4); num(3) * (1 - num(2) * y) }
        f("ACCRINTM", 3..5, "v") { val y = span(0, 1, 4); num(3, 1000.0) * num(2) * y }
        fun FxArgs.bill(): Double { val n = day(1) - day(0); if (n <= 0 || n > 366) err(NUM); return n }
        f("TBILLPRICE", 3..3, "v") { val n = bill(); 100 * (1 - num(2) * n / 360) }
        f("TBILLYIELD", 3..3, "v") { val n = bill(); val p = num(2); if (p <= 0) err(NUM); (100 - p) / p * 360 / n }
        f("TBILLEQ", 3..3, "v") { val n = bill(); 365 * num(2) / (360 - num(2) * n) }
    }
    private fun FxArgs.kind(i: Int): Double = if (num(i, 0.0) != 0.0) 1.0 else 0.0

    // ================= TEKNIK =================

    private fun base() {
        val radix = mapOf("BIN" to 2, "OCT" to 8, "HEX" to 16, "DEC" to 10)
        // sepuluh digit, bilangan negatif = komplemen dua
        fun FxArgs.read(r: Int): Long { val s = str(0).trim(); if (s.isEmpty()) return 0; if (s.length > 10) err(NUM); val v = s.toLongOrNull(r) ?: err(NUM); val top = when (r) { 2 -> 1L shl 10; 8 -> 1L shl 30; else -> 1L shl 40 }; return if (v < 0) err(NUM) else if (v >= top / 2) v - top else v }
        for ((a, ra) in radix) for ((b, rb) in radix) if (a != b) f("${a}2$b", if (b == "DEC") 1..1 else 1..2, "v") {
            val v = if (ra == 10) FxMath.cut(num(0)).toLong() else read(ra); if (rb == 10) return@f v.toDouble()
            val top = when (rb) { 2 -> 1L shl 10; 8 -> 1L shl 30; else -> 1L shl 40 }; if (v >= top / 2 || v < -top / 2) err(NUM)
            val t = (if (v < 0) v + top else v).toString(rb).uppercase(Locale.ROOT); val p = int(1, 0); if (has(1) && v >= 0 && (p < t.length || p > 10)) err(NUM); if (v < 0) t else t.padStart(p, '0')
        }
        fun FxArgs.bits(i: Int): Long { val x = num(i); if (x < 0 || x != floor(x) || x >= 281474976710656.0) err(NUM); return x.toLong() }
        f("BITAND", 2..2, "v") { (bits(0) and bits(1)).toDouble() }; f("BITOR", 2..2, "v") { (bits(0) or bits(1)).toDouble() }; f("BITXOR", 2..2, "v") { (bits(0) xor bits(1)).toDouble() }
        fun sh(name: String, left: Boolean) = f(name, 2..2, "v") { val x = bits(0); val k = int(1).let { if (left) it else -it }; if (abs(k) > 53) err(NUM); val r = if (k >= 0) x * 2.0.pow(k) else (x shr -k).toDouble(); if (r >= 281474976710656.0) err(NUM); r }
        sh("BITLSHIFT", true); sh("BITRSHIFT", false)
        f("DELTA", 1..2, "v") { if (num(0) == num(1, 0.0)) 1.0 else 0.0 }; f("GESTEP", 1..2, "v") { if (num(0) >= num(1, 0.0)) 1.0 else 0.0 }
        f("ERF", 1..2, "v") { if (has(1)) FxMath.erf(num(1)) - FxMath.erf(num(0)) else FxMath.erf(num(0)) }; f("ERF.PRECISE", 1..1, "v") { FxMath.erf(num(0)) }
        f("ERFC ERFC.PRECISE", 1..1, "v") { FxMath.erfc(num(0)) }
        f("CONVERT", 3..3, "v") { FxUnits.convert(num(0), str(1), str(2)) ?: err(NA) }
    }

    // ================= BASIS DATA =================

    /** DSUM & kawan-kawan: baris tabel yang memenuhi rentang syarat (tiap baris syarat = atau, tiap kolomnya = dan). */
    private fun data() {
        fun FxArgs.rows(): Pair<Arr, List<Int>> {
            val t = arr(0); val c = arr(2); val head = List(t.w) { e.str(t.at(0, it)).trim().lowercase(Locale.ROOT) }
            val tests = (1 until c.h).map { r -> (0 until c.w).mapNotNull { j -> val v = c.at(r, j); if (v == null || v == "") null else { val k = head.indexOf(e.str(c.at(0, j)).trim().lowercase(Locale.ROOT)); if (k < 0) null else k to test(if (v is String && FxArgs.OPS.none { v.startsWith(it) } && e.src.number(v) == null) "$v*" else v) } } }
            return t to (1 until t.h).filter { r -> tests.any { l -> l.all { (k, g) -> g(t.at(r, k)) } } }
        }
        fun FxArgs.field(t: Arr): Int { val x = any(1); if (x is Double) return x.toInt().let { if (it in 1..t.w) it - 1 else err(VALUE) }; val s = e.str(x).trim(); return (0 until t.w).firstOrNull { e.str(t.at(0, it)).trim().equals(s, true) } ?: err(VALUE) }
        fun FxArgs.vals(): DoubleArray { val (t, r) = rows(); val k = field(t); val d = Dbl(); for (i in r) when (val x = t.at(i, k)) { is Double -> d.add(x); is FErr -> err(x) }; return d.done() }
        fun d(name: String, g: FxArgs.(DoubleArray) -> Double) = f(name, 3..3, "rvr") { g(vals()) }
        d("DSUM") { it.sum() }; d("DAVERAGE") { if (it.isEmpty()) err(DIV0) else it.sum() / it.size }; d("DMAX") { it.maxOrNull() ?: 0.0 }; d("DMIN") { it.minOrNull() ?: 0.0 }
        d("DPRODUCT") { x -> if (x.isEmpty()) 0.0 else x.fold(1.0) { a, b -> a * b } }; d("DSTDEV") { sqrt(variance(it, true)) }; d("DSTDEVP") { sqrt(variance(it, false)) }; d("DVAR") { variance(it, true) }; d("DVARP") { variance(it, false) }
        f("DCOUNT", 3..3, "rvr") { if (has(1)) vals().size.toDouble() else rows().second.size.toDouble() }
        f("DCOUNTA", 3..3, "rvr") { val (t, r) = rows(); if (!has(1)) r.size.toDouble() else { val k = field(t); r.count { t.at(it, k) != null }.toDouble() } }
        f("DGET", 3..3, "rvr") { val (t, r) = rows(); if (r.isEmpty()) err(VALUE); if (r.size > 1) err(NUM); t.at(r[0], field(t)).also { if (it is FErr) err(it) } }
    }
}

/** Hitungan di balik fungsi rumus. */
internal object FxMath {
    private val MC = MathContext(15)
    fun clean(v: Double): Double = if (v == 0.0 || v.isNaN() || v.isInfinite() || v == Math.rint(v) && abs(v) < 1e15) v else BigDecimal(v).round(MC).toDouble()
    /** 28,999999999999996 dianggap 29 (0,29 × 100). */
    fun floor(x: Double): Double { val r = Math.rint(x); return if (abs(x - r) < abs(x) * 3.5e-15) r else kotlin.math.floor(x) }
    fun ceil(x: Double): Double { val r = Math.rint(x); return if (abs(x - r) < abs(x) * 3.5e-15) r else kotlin.math.ceil(x) }
    fun cut(x: Double): Double = if (x < 0) -floor(-x) else floor(x)
    /** Pembulatan pada bentuk desimalnya, bukan binernya: ROUND(2,675; 2) = 2,68 seperti Excel. */
    fun round(v: Double, d: Int, mode: RoundingMode): Double {
        if (v == 0.0 || d > 300 || (abs(v) >= 1e15 && d >= 0)) return v
        if (d < -300) return 0.0
        return BigDecimal(v).round(MC).setScale(d, mode).toDouble()
    }
    fun gcd(a: Double, b: Double): Double { var x = abs(a); var y = abs(b); while (y != 0.0) { val t = x % y; x = y; y = t }; return x }
    fun fact(n: Int): Double { var r = 1.0; for (i in 2..n) r *= i; return r }
    fun comb(n: Double, k0: Int): Double { val k = if (n == kotlin.math.floor(n) && k0 > n - k0) (n - k0).toInt() else k0; if (k < 0) return 0.0; var r = 1.0; for (i in 1..k) r = r * (n - k + i) / i; return if (r < 1e15) Math.rint(r) else r }
    fun binom(k: Int, n: Int, p: Double): Double = if (p == 0.0) (if (k == 0) 1.0 else 0.0) else if (p == 1.0) (if (k == n) 1.0 else 0.0) else if (n < 60) comb(n.toDouble(), k) * p.pow(k) * (1 - p).pow(n - k) else Math.exp(lgamma(n + 1.0) - lgamma(k + 1.0) - lgamma(n - k + 1.0) + k * ln(p) + (n - k) * Math.log1p(-p))

    private val LET = charArrayOf('M', 'D', 'C', 'L', 'X', 'V', 'I'); private val VAL = intArrayOf(1000, 500, 100, 50, 10, 5, 1)
    fun roman(n: Int, mode: Int): String {
        var v = n; val sb = StringBuilder()
        for (i in 0..3) {
            var k = 2 * i; val d = v / VAL[k]
            if (d % 5 == 4) {
                val up = if (d == 4) k - 1 else k - 2; var s = 0
                while (s < mode && k < 6) { s++; if (VAL[up] - VAL[k + 1] <= v) k++ else s = mode }
                sb.append(LET[k]).append(LET[up]); v = v + VAL[k] - VAL[up]
            } else { if (d > 4) sb.append(LET[k - 1]); repeat(d % 5) { sb.append(LET[k]) }; v %= VAL[k] }
        }
        return sb.toString()
    }
    fun arabic(s: String): Double? {
        var t = s.trim().uppercase(Locale.ROOT); val neg = t.startsWith("-"); if (neg) t = t.substring(1)
        var sum = 0; var last = 0
        for (c in t.reversed()) { val i = LET.indexOf(c); if (i < 0) return null; val v = VAL[i]; if (v < last) sum -= v else { sum += v; last = v } }
        return (if (neg) -sum else sum).toDouble()
    }

    fun det(m0: Array<DoubleArray>): Double {
        val m = Array(m0.size) { m0[it].copyOf() }; val n = m.size; var d = 1.0
        for (c in 0 until n) { var p = c; for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[p][c])) p = r; if (m[p][c] == 0.0) return 0.0; if (p != c) { val t = m[p]; m[p] = m[c]; m[c] = t; d = -d }; d *= m[c][c]; for (r in c + 1 until n) { val f = m[r][c] / m[c][c]; for (k in c until n) m[r][k] -= f * m[c][k] } }
        return clean(d)
    }
    fun inverse(m0: Array<DoubleArray>): Array<DoubleArray>? {
        val n = m0.size; val m = Array(n) { r -> DoubleArray(2 * n) { if (it < n) m0[r][it] else if (it - n == r) 1.0 else 0.0 } }; val big = m0.maxOfOrNull { r -> r.maxOf { abs(it) } } ?: return null
        for (c in 0 until n) {
            var p = c; for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[p][c])) p = r
            if (abs(m[p][c]) <= big * 1e-15) return null
            val t = m[p]; m[p] = m[c]; m[c] = t; val q = m[c][c]; for (k in 0 until 2 * n) m[c][k] /= q
            for (r in 0 until n) if (r != c) { val f = m[r][c]; if (f != 0.0) for (k in 0 until 2 * n) m[r][k] -= f * m[c][k] }
        }
        return Array(n) { r -> DoubleArray(n) { m[r][n + it] } }
    }

    /** Regresi linear berganda: y = a + Σ b·x beserta statistiknya. */
    class Fit(val b: DoubleArray, val a: Double, val sb: DoubleArray, val sa: Double, val r2: Double, val se: Double, val f: Double, val df: Double, val ssr: Double, val sse: Double)
    fun fit(y: DoubleArray, x: Array<DoubleArray>, const: Boolean): Fit? {
        val n = y.size; val k = x.size; if (n < 1 || n < k) return null
        val my = if (const) y.sum() / n else 0.0; val mx = DoubleArray(k) { if (const) x[it].sum() / n else 0.0 }
        val s = Array(k) { i -> DoubleArray(k) { j -> var t = 0.0; for (r in 0 until n) t += (x[i][r] - mx[i]) * (x[j][r] - mx[j]); t } }
        val q = DoubleArray(k) { i -> var t = 0.0; for (r in 0 until n) t += (x[i][r] - mx[i]) * (y[r] - my); t }
        val inv = inverse(s) ?: return null
        val b = DoubleArray(k) { i -> var t = 0.0; for (j in 0 until k) t += inv[i][j] * q[j]; t }
        var a = my; for (i in 0 until k) a -= b[i] * mx[i]; if (!const) a = 0.0
        var sse = 0.0; var sst = 0.0
        for (r in 0 until n) { var p = a; for (i in 0 until k) p += b[i] * x[i][r]; sse += (y[r] - p) * (y[r] - p); sst += (y[r] - my) * (y[r] - my) }
        if (sse < sst * 1e-28) sse = 0.0
        val df = (n - k - (if (const) 1 else 0)).toDouble(); val v = if (df > 0) sse / df else 0.0
        val sb = DoubleArray(k) { sqrt(v * inv[it][it]) }
        var w = 1.0 / n; for (i in 0 until k) for (j in 0 until k) w += mx[i] * mx[j] * inv[i][j]
        return Fit(b, a, sb, sqrt(v * w), if (sst == 0.0) 1.0 else 1 - sse / sst, sqrt(v), if (sse == 0.0) Double.MAX_VALUE else (sst - sse) / k / v, df, sst - sse, sse)
    }

    // ---------- fungsi khusus ----------

    private val G = doubleArrayOf(0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313, -176.61502916214059, 12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7)
    fun lgamma(x: Double): Double { if (x < 0.5) return ln(Math.PI / abs(Math.sin(Math.PI * x))) - lgamma(1 - x); val z = x - 1; var s = G[0]; for (i in 1..8) s += G[i] / (z + i); val t = z + 7.5; return 0.5 * ln(2 * Math.PI) + (z + 0.5) * ln(t) - t + ln(s) }
    fun gamma(x: Double): Double = if (x == kotlin.math.floor(x) && x in 1.0..171.0) fact(x.toInt() - 1) else if (x < 0.5) Math.PI / (Math.sin(Math.PI * x) * gamma(1 - x)) else { val z = x - 1; var s = G[0]; for (i in 1..8) s += G[i] / (z + i); val t = z + 7.5; sqrt(2 * Math.PI) * t.pow(z + 0.5) * Math.exp(-t) * s }
    fun gammaP(a: Double, x: Double): Double {
        if (x <= 0) return 0.0; val g = lgamma(a); if (x > a + 1000 + 40 * sqrt(a)) return 1.0
        if (x < a + 1) { var s = 1 / a; var d = s; var n = a; for (i in 0 until 5000) { n++; d *= x / n; s += d; if (abs(d) < abs(s) * 1e-17) break }; return s * Math.exp(-x + a * ln(x) - g) }
        var b = x + 1 - a; var c = 1e300; var d = 1 / b; var h = d
        for (i in 1..5000) { val an = -i * (i - a); b += 2; d = an * d + b; if (abs(d) < 1e-300) d = 1e-300; c = b + an / c; if (abs(c) < 1e-300) c = 1e-300; d = 1 / d; val q = d * c; h *= q; if (abs(q - 1) < 1e-16) break }
        return 1 - Math.exp(-x + a * ln(x) - g) * h
    }
    fun erf(x: Double): Double = if (x < 0) -erf(-x) else gammaP(0.5, x * x)
    fun erfc(x: Double): Double {
        if (x < 1) return 1 - erf(x)
        val y = x * x; var b = y + 0.5; var c = 1e300; var d = 1 / b; var h = d
        for (i in 1..500) { val an = -i * (i - 0.5); b += 2; d = an * d + b; if (abs(d) < 1e-300) d = 1e-300; c = b + an / c; d = 1 / d; val q = d * c; h *= q; if (abs(q - 1) < 1e-16) break }
        return Math.exp(-y) * x * h / sqrt(Math.PI)
    }
    fun betaI(x: Double, a: Double, b: Double): Double {
        if (x <= 0) return 0.0; if (x >= 1) return 1.0
        val f = Math.exp(lgamma(a + b) - lgamma(a) - lgamma(b) + a * ln(x) + b * Math.log1p(-x))
        return if (x < (a + 1) / (a + b + 2)) f * cf(x, a, b) / a else 1 - f * cf(1 - x, b, a) / b
    }
    private fun cf(x: Double, a: Double, b: Double): Double {
        var c = 1.0; var d = 1 - (a + b) * x / (a + 1); if (abs(d) < 1e-300) d = 1e-300; d = 1 / d; var h = d
        for (m in 1..5000) {
            val m2 = 2 * m; var t = m * (b - m) * x / ((a - 1 + m2) * (a + m2)); d = 1 + t * d; if (abs(d) < 1e-300) d = 1e-300; c = 1 + t / c; if (abs(c) < 1e-300) c = 1e-300; d = 1 / d; h *= d * c
            t = -(a + m) * (a + b + m) * x / ((a + m2) * (a + 1 + m2)); d = 1 + t * d; if (abs(d) < 1e-300) d = 1e-300; c = 1 + t / c; if (abs(c) < 1e-300) c = 1e-300; d = 1 / d; val q = d * c; h *= q; if (abs(q - 1) < 1e-16) break
        }
        return h
    }
    fun normal(z: Double): Double = if (z < 0) erfc(-z / sqrt(2.0)) / 2 else 1 - erfc(z / sqrt(2.0)) / 2
    fun normalInv(p: Double): Double {
        val a = doubleArrayOf(-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00); val b = doubleArrayOf(-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01, -1.328068155288572e+01)
        val c = doubleArrayOf(-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00); val d = doubleArrayOf(7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00)
        var x = if (p < 0.02425 || p > 0.97575) { val q = sqrt(-2 * ln(if (p < 0.5) p else 1 - p)); ((((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1)) * (if (p < 0.5) 1 else -1) }
            else { val q = p - 0.5; val r = q * q; (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1) }
        repeat(2) { val e = normal(x) - p; val u = e * sqrt(2 * Math.PI) * Math.exp(x * x / 2); x -= u / (1 + x * u / 2) }
        return x
    }
    fun student(t: Double, v: Double): Double { val p = betaI(v / (v + t * t), v / 2, 0.5) / 2; return if (t > 0) 1 - p else p }
    fun studentInv(p: Double, v: Double): Double { if (p == 0.5) return 0.0; val q = if (p > 0.5) p else 1 - p; val x = invert(q) { student(it, v) }; return if (p > 0.5) x else -x }
    fun fisher(x: Double, a: Double, b: Double): Double = if (x <= 0) 0.0 else betaI(a * x / (a * x + b), a / 2, b / 2)
    /** x ≥ 0 dengan [cdf](x) = [p]. */
    fun invert(p: Double, cdf: (Double) -> Double): Double { if (p <= 0) return 0.0; var hi = 1.0; while (cdf(hi) < p && hi < 1e300) hi *= 2; return bisect(p, 0.0, hi, cdf) }
    fun bisect(p: Double, lo0: Double, hi0: Double, cdf: (Double) -> Double): Double { var lo = lo0; var hi = hi0; for (i in 0 until 200) { val m = (lo + hi) / 2; if (m == lo || m == hi) break; if (cdf(m) < p) lo = m else hi = m }; return (lo + hi) / 2 }
}

/** Satuan CONVERT: nama → (kelompok, faktor ke satuan dasarnya). Huruf besar/kecil berarti, seperti di Excel. */
internal object FxUnits {
    private class U(val kind: Int, val k: Double, val metric: Boolean = false, val pow: Int = 1)
    private val units = HashMap<String, U>().apply {
        fun add(kind: Int, s: String, metric: Boolean = false, pow: Int = 1) { for (x in s.split(' ')) { val (n, k) = x.split('='); for (a in n.split(',')) put(a, U(kind, k.toDouble(), metric, pow)) } }
        add(1, "g=1", true); add(1, "sg=14593.9029372064 lbm=453.59237 ozm=28.349523125 grain=0.06479891 cwt,shweight=45359.237 uk_cwt,lcwt,hweight=50802.34544 stone=6350.29318 ton=907184.74 uk_ton,LTON,brton=1016046.9088"); add(1, "u=1.66053100460465E-24", true)
        add(2, "m=1", true); add(2, "mi=1609.344 Nmi=1852 in=0.0254 ft=0.3048 yd=0.9144 ell=1.143 survey_mi=1609.347218694 Pica,Picapt=0.000352777777777778 pica=0.00423333333333333"); add(2, "ang=1E-10 ly=9.4607304725808E15 parsec,pc=3.08567758128155E16", true)
        add(3, "sec,s=1", true); add(3, "yr=31557600 day,d=86400 hr=3600 mn,min=60")
        add(4, "Pa,p=1 atm,at=101325 mmHg=133.322", true); add(4, "psi=6894.75729316836 Torr=133.322368421053")
        add(5, "N=1 dyn,dy=0.00001 pond=0.00980665", true); add(5, "lbf=4.4482216152605")
        add(6, "J=1 e=0.0000001 c=4.184 cal=4.1868 eV,ev=1.60217648740E-19 Wh,wh=3600", true); add(6, "HPh,hh=2684519.53769617 flb=1.3558179483314 BTU,btu=1055.05585262")
        add(7, "W,w=1", true); add(7, "HP,h=745.69987158227 PS=735.49875"); add(8, "T=1 ga=0.0001", true)
        add(9, "l,L,lt=1", true); add(9, "tsp=0.00492892159375 tspm=0.005 tbs=0.01478676478125 oz=0.0295735295625 cup=0.2365882365 pt,us_pt=0.473176473 uk_pt=0.56826125 qt=0.946352946 uk_qt=1.1365225 gal=3.785411784 uk_gal=4.54609 bbl=158.987294928 bushel=35.23907016688 ft3,ft^3=28.316846592 in3,in^3=0.016387064 yd3,yd^3=764.554857984 mi3,mi^3=4168181825440.58 GRT,regton=2831.6846592 MTON=1132.6738637")
        add(9, "m3,m^3=1000", true, 3); add(9, "ang3,ang^3=1E-27")
        add(10, "m2,m^2=1", true, 2); add(10, "ar=100", true); add(10, "ha=10000 uk_acre=4046.8564224 us_acre=4046.87260987425 ft2,ft^2=0.09290304 in2,in^2=0.00064516 yd2,yd^2=0.83612736 mi2,mi^2=2589988.110336 Nmi2,Nmi^2=3429904 Morgen=2500")
        add(11, "bit=1 byte=8", true); add(12, "m/s,m/sec=1 m/h,m/hr=0.000277777777777778", true); add(12, "mph=0.44704 kn=0.514444444444444 admkn=0.514773333333333")
    }
    private val PRE = mapOf("Y" to 1e24, "Z" to 1e21, "E" to 1e18, "P" to 1e15, "T" to 1e12, "G" to 1e9, "M" to 1e6, "k" to 1e3, "h" to 1e2, "e" to 1e1, "da" to 1e1, "d" to 1e-1, "c" to 1e-2, "m" to 1e-3, "u" to 1e-6, "n" to 1e-9, "p" to 1e-12, "f" to 1e-15, "a" to 1e-18, "z" to 1e-21, "y" to 1e-24)
    private val BIN = mapOf("ki" to 1024.0, "Mi" to 1048576.0, "Gi" to 1073741824.0, "Ti" to 1099511627776.0, "Pi" to 1.125899906842624E15, "Ei" to 1.152921504606847E18, "Zi" to 1.1805916207174113E21, "Yi" to 1.2089258196146292E24)
    private val HEAT = mapOf("C" to 0, "cel" to 0, "F" to 1, "fah" to 1, "K" to 2, "kel" to 2, "Rank" to 3, "Reau" to 4)

    private fun of(n: String): U? {
        units[n]?.let { return it }
        for ((p, k) in BIN) if (n.startsWith(p)) units[n.substring(p.length)]?.let { if (it.kind == 11) return U(11, it.k * k) }
        for ((p, k) in PRE) if (n.startsWith(p)) units[n.substring(p.length)]?.let { if (it.metric) return U(it.kind, it.k * k.pow(it.pow)) }
        return null
    }
    fun convert(v: Double, a: String, b: String): Double? {
        val x = HEAT[a]; val y = HEAT[b]
        if (x != null && y != null) {
            val k = when (x) { 0 -> v + 273.15; 1 -> (v + 459.67) / 1.8; 2 -> v; 3 -> v / 1.8; else -> v * 1.25 + 273.15 }
            return FxMath.clean(if (x == y) v else when (y) { 0 -> k - 273.15; 1 -> k * 1.8 - 459.67; 2 -> k; 3 -> k * 1.8; else -> (k - 273.15) * 0.8 })
        }
        val p = of(a) ?: return null; val q = of(b) ?: return null
        return if (p.kind != q.kind) null else FxMath.clean(v * p.k / q.k)
    }
}
