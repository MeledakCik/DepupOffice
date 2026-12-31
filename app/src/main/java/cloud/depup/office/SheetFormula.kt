package cloud.depup.office

import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * Mesin rumus gaya Excel — murni (tanpa Android), diuji JVM di SheetFormulaTest & FxLibTest.
 *
 * Nilai: Double, String, Boolean, [FErr], null (sel kosong), dan di tengah hitungan juga rentang ([RangeV]), larik ([Arr]),
 * atau LAMBDA ([Lam]). Rumus diurai SEKALI menjadi pohon, lalu dievaluasi — IF/IFERROR hanya menghitung cabang yang
 * dipakai. Hasil per sel disimpan sampai [clear] (isi berubah). Rujukan melingkar = #SIKLUS!; rantai rumus sangat panjang
 * dihitung bertahap dari atas, tidak menghabiskan stack.
 *
 * Seperti Excel sekarang, operasi pada rentang menghasilkan larik ("=A1:A3*2") dan larik yang menjadi hasil akhir MELUBER ke
 * sel kosong di bawah & di kanannya ([spillAt]); terhalang isi lain = #SPILL!. Fungsinya ada di [FxLib].
 *
 * Rujukan ke lembar lain dihitung lewat mesin lembar itu ([Source.sheet]). Rumus Excel yang belum bisa dihitung di sini
 * TIDAK dibuang: nilainya memakai hasil terakhir dari Excel ([Source.stored]), atau [LATER] bila belum pernah dihitung.
 */
class FormulaEngine(internal val src: Source) {

    interface Source {
        fun raw(r: Int, c: Int): String?
        fun rowCount(): Int
        fun colCount(): Int
        /** Angka dari teks sel bergaya lokal ("Rp 15.000", "1.234,5"); null bila bukan angka. */
        fun number(text: String): Double?
        /** Hasil dari Excel untuk rumus yang belum didukung (juga teks yang kebetulan diawali "="); null = hitung sendiri. */
        fun stored(r: Int, c: Int): Stored? = null
        /** Mesin lembar lain bernama [name]; null = lembar itu tidak ada. */
        fun sheet(name: String): FormulaEngine? = null
        /** Selisih nomor seri tanggal buku kerja: 0, atau 1462 untuk berkas Excel Mac lama (hitungan mulai 1904). */
        fun dateBase(): Int = 0
        /** Nama rentang yang ada di buku kerja. */
        fun hasName(name: String): Boolean = false
        /** Isi nama buatan sendiri ("Data!$A$1:$A$9", "0.11"); null = tidak diketahui. */
        fun name(name: String): String? = null
        /** Tabel Excel bernama [name]; kosong = tabel tempat sel (r, c) berada. */
        fun table(name: String, r: Int, c: Int): Table? = null
        /** 0 = tampak, 1 = disembunyikan sendiri, 2 = disembunyikan saringan (dipakai SUBTOTAL & AGGREGATE). */
        fun rowState(r: Int): Int = 0
        /** Sel ini boleh ditempati hasil rumus yang meluber. */
        fun open(r: Int, c: Int): Boolean = raw(r, c).isNullOrEmpty()
        /** Sel rumus yang mungkin meluber, urut baris lalu kolom. */
        fun spillers(add: (Int, Int) -> Unit) { val w = colCount(); for (r in 0 until rowCount()) for (c in 0 until w) { val t = raw(r, c) ?: continue; if (FxShape.spills(t)) add(r, c) } }
        fun title(): String = ""
        /** Urutan lembar (mulai 1) & banyaknya lembar. */
        fun order(): Int = 1
        fun sheets(): Int = 1
    }

    /** [fixed] = selalu pakai nilai ini (teks, rumus larik terkunci); selain itu hanya bila rumusnya tidak bisa dihitung di sini. */
    class Stored(val value: Any?, val fixed: Boolean = false)

    class FErr(val code: String) { override fun toString() = code }

    /** Tabel Excel: letak di lembar milik [en]; [head]/[total] = -1 bila tidak ada; [col] = kolom menurut judulnya, -1 = tidak ada. */
    class Table(val en: FormulaEngine, val head: Int, val top: Int, val bottom: Int, val total: Int, val left: Int, val right: Int, val col: (String) -> Int)

    internal class ErrEx(val err: FErr) : RuntimeException(null, null, false, false)
    private class DeepEx : RuntimeException(null, null, false, false)
    /** Menebak luberan sebuah rumus ternyata membutuhkan sel yang sedang dihitung: tebakannya ditunda. */
    private class LoopEx : RuntimeException(null, null, false, false)

    companion object {
        val DIV0 = FErr("#DIV/0!"); val VALUE = FErr("#VALUE!"); val REF = FErr("#REF!"); val NAME = FErr("#NAME?")
        val NA = FErr("#N/A"); val NUM = FErr("#NUM!"); val CIRC = FErr("#SIKLUS!"); val ERROR = FErr("#ERROR!")
        val NULLS = FErr("#NULL!"); val SPILL = FErr("#SPILL!"); val CALC = FErr("#CALC!")
        /** Rumus Excel yang sah tapi belum didukung dan belum punya nilai: dihitung saat berkas dibuka di Excel/Sheets. */
        val LATER = FErr("ƒx")
        private val NULL = Any()
        private const val MAX_DEPTH = 1200
        /** Larik terbesar yang dibuat (sel). */
        const val MAX_CELLS = 4_000_000

        /** Fungsi yang hasilnya bergantung pada letak selnya, atau yang argumennya tidak boleh diganti hasilnya. */
        private val OWN = setOf("ROW", "COLUMN", "CELL", "INDIRECT", "OFFSET", "SHEET", "ISFORMULA", "FORMULATEXT", "RAND", "RANDBETWEEN", "RANDARRAY", "LET", "LAMBDA", "MAP", "REDUCE", "SCAN", "BYROW", "BYCOL", "MAKEARRAY")

        /** Fungsi yang bisa dihitung di sini. */
        val FUNCTIONS: Set<String> get() = FxLib.names

        // ---------- tanggal ----------

        /** Nomor hari sejak 1970-01-01 (kalender Gregorius) — tanpa Calendar: dipakai ribuan kali saat menghitung tabel. */
        private fun civil(y0: Int, m: Int, d: Int): Long {
            val y = (if (m <= 2) y0 - 1 else y0).toLong(); val era = Math.floorDiv(y, 400L); val yoe = y - era * 400
            val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1; val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146097 + doe - 719468
        }
        private const val EPOCH = 25569L    // 1970-01-01 sebagai nomor seri Excel

        /** Nomor seri tanggal Excel (1900) ↔ tanggal. Bulan & hari di luar batas bergulir seperti DATE di Excel. */
        fun serial(y: Int, m: Int, d: Int): Double {
            val k = Math.floorDiv(m - 1, 12); return (civil(y + k, Math.floorMod(m - 1, 12) + 1, 1) + d - 1 + EPOCH).toDouble()
        }

        fun dateParts(serial: Double): IntArray {
            val z = floor(serial).toLong() - EPOCH + 719468; val era = Math.floorDiv(z, 146097L); val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365; val doy = doe - (365 * yoe + yoe / 4 - yoe / 100); val mp = (5 * doy + 2) / 153
            val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
            return intArrayOf((yoe + era * 400).toInt() + (if (m <= 2) 1 else 0), m, (doy - (153 * mp + 2) / 5 + 1).toInt())
        }

        // ---------- pohon ----------

        private val trees = ConcurrentHashMap<String, Tree>()
        internal fun tree(raw: String): Tree = trees[raw] ?: run {
            val t = Tree(try { FxParser(raw.substring(1)).parseAll() }
                catch (_: Exception) { ErrN(if (FxSyntax.valid(FxNames.toFile(raw.substring(1)))) LATER else ERROR) })
            if (trees.size > 40_000) trees.clear()
            trees[raw] = t; t
        }

        /**
         * Pasti bisa dihitung di sini: bentuknya sah, semua fungsinya dikenali, dan lembar yang dirujuk ada. Rumus dengan nama
         * buatan sendiri atau rujukan tabel tetap dicoba, tapi hasil dari Excel disimpan sebagai cadangan.
         */
        fun supported(formula: String, hasSheet: (String) -> Boolean = { false }): Boolean {
            if (formula.length < 2) return false
            val t = try { FxParser(formula.removePrefix("=")).parseAll() } catch (_: Exception) { return false } catch (_: StackOverflowError) { return false }
            return try { sure(t, null, hasSheet) } catch (_: StackOverflowError) { false }
        }
        private fun sure(n: Node, env: Env?, has: (String) -> Boolean): Boolean {
            fun s(x: String?) = x == null || has(x)
            return when (n) {
                is Num, is Str, is Bool, is Miss, is ArrN -> true
                is ErrN -> n.e !== NAME && n.e !== LATER && n.e !== ERROR
                is NameN -> env.has(n.name)
                is TableN -> false
                is RefN -> s(n.sheet)
                is RangeN -> s(n.sheet)
                is HashN -> sure(n.a, env, has)
                is UnN -> sure(n.a, env, has)
                is BinN -> sure(n.a, env, has) && sure(n.b, env, has)
                is SpanN -> sure(n.a, env, has) && sure(n.b, env, has)
                is InvokeN -> sure(n.f, env, has) && n.args.all { sure(it, env, has) }
                is CallN -> if (n.fn == null) env.has(n.name) && n.args.all { sure(it, env, has) } else n.args.size in n.fn.min..n.fn.max && scoped(n, env) { a, e -> sure(a, e, has) }
            }
        }
        internal fun Env?.has(name: String): Boolean { var e = this; while (e != null) { if (e.name.equals(name, true)) return true; e = e.up }; return false }
        /** Semua argumen [n] memenuhi [ok]; LET & LAMBDA memperkenalkan nama untuk argumen sesudahnya. */
        internal inline fun scoped(n: CallN, env: Env?, ok: (Node, Env?) -> Boolean): Boolean {
            var e = env
            when (n.name) {
                "LET" -> for (i in n.args.indices) { if (i % 2 == 0 && i < n.args.size - 1) { val a = n.args[i] as? NameN ?: return false; if (!ok(n.args[i + 1], e)) return false; e = Env(a.name, null, e) } else if (i == n.args.size - 1 && !ok(n.args[i], e)) return false }
                "LAMBDA" -> { for (i in 0 until n.args.size - 1) e = Env((n.args[i] as? NameN ?: return false).name, null, e); return ok(n.args.last(), e) }
                else -> for (a in n.args) if (!ok(a, e)) return false
            }
            return true
        }
    }

    private val cache = HashMap<Long, Any>()
    private val visiting = HashSet<Long>()
    private var depth = 0
    /** Sel yang sedang dihitung (ROW(), irisan "@", rujukan tabel [@Kolom]). */
    internal var curR = 0; internal var curC = 0
    internal var env: Env? = null
    /** Pencarian persis yang berulang pada rentang yang sama (kolom VLOOKUP): nilai → urutan pertamanya. */
    internal val finds = HashMap<String, Map<Any, Int>>()
    /** Rumus yang memakai hasil simpanan Excel. */
    private val borrowed = HashSet<Long>()

    fun clear() { cache.clear(); finds.clear(); borrowed.clear(); pending = null; regions.clear() }

    private fun key(r: Int, c: Int) = (r.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)

    /** Nilai sel (rumus dihitung). */
    fun value(r: Int, c: Int): Any? {
        settleSpills()
        return try { cellValue(r, c) } catch (_: DeepEx) {
            // rantai rumus sangat panjang: hitung rumus-rumus di atasnya dulu (berurutan), lalu coba lagi
            reset()
            val cols = src.colCount()
            for (rr in 0..r) {
                for (cc in 0 until cols) {
                    if (rr == r && cc >= c) break
                    if (src.raw(rr, cc)?.startsWith("=") == true) try { cellValue(rr, cc) } catch (_: DeepEx) { reset() }
                }
            }
            try { cellValue(r, c) } catch (_: DeepEx) { reset(); ERROR }
        }
    }
    private fun reset() { visiting.clear(); depth = 0; env = null; probing = 0; goR = 0; goC = 0 }

    /** Nilai sel ini berasal dari Excel, bukan dihitung di sini. */
    fun isBorrowed(r: Int, c: Int): Boolean = key(r, c) in borrowed

    internal fun cellValue(r: Int, c: Int): Any? {
        if (r < 0 || c < 0) return REF
        val raw = src.raw(r, c)
        if (raw.isNullOrEmpty()) return spilled(r, c)
        val k = key(r, c)
        cache[k]?.let { return if (it === NULL) null else it }
        val st = src.stored(r, c)
        val v: Any? = when {
            raw[0] != '=' || raw.length == 1 -> if (st != null) st.value else literal(raw)
            st != null && st.fixed -> st.value
            else -> {
                if (!visiting.add(k)) { if (probing > 0) throw LoopEx(); return CIRC }
                if (++depth > MAX_DEPTH) { depth--; visiting.remove(k); throw DeepEx() }
                try {
                    val x = evalCell(r, c, raw)
                    if (x === LATER && st != null) { borrowed.add(k); st.value } else x
                } finally { depth--; visiting.remove(k) }
            }
        }
        cache[k] = v ?: NULL
        return v
    }

    internal fun literal(raw: String): Any {
        src.number(raw)?.let { return it }
        if (raw[0] == '#' && CellOut.isError(raw)) return FErr(raw)
        return when (raw.trim().uppercase()) { "TRUE" -> true; "FALSE" -> false; else -> raw }
    }

    /**
     * Sejauh mana rujukan relatif digeser: rumus aturan format bersyarat ditulis untuk sel kiri-atas rentangnya dan berlaku
     * seolah disalin ke sel lain ([ruleAt]). Selalu nol selama isi sel dihitung.
     */
    private var goR = 0; private var goC = 0
    private fun row(r: Int, fixed: Int): Int = if (goR == 0 || fixed != 0) r else Math.floorMod(r + goR, FormulaRefs.MAX_ROWS)
    private fun col(c: Int, fixed: Int): Int = if (goC == 0 || fixed != 0) c else Math.floorMod(c + goC, FormulaRefs.MAX_COLS)

    private fun evalCell(r: Int, c: Int, raw: String): Any? {
        val pr = curR; val pc = curC; val pe = env; val gr = goR; val gc = goC; curR = r; curC = c; env = null; goR = 0; goC = 0
        try {
            val v = run(try { tree(raw) } catch (_: StackOverflowError) { throw DeepEx() })
            return when {
                v is RangeV && !v.single -> spill(r, c, v.arr())
                v is Arr && (v.h > 1 || v.w > 1) -> spill(r, c, v)
                else -> first(v)
            }
        } finally { curR = pr; curC = pc; env = pe; goR = gr; goC = gc }
    }

    /** Hasil rumus [t] di sel (r, c) seolah disalin sejauh (dr, dc) dari sel tempat ia ditulis; tidak menyimpan apa pun. */
    internal fun ruleAt(t: Tree, r: Int, c: Int, dr: Int, dc: Int): Any? {
        settleSpills()
        val gr = goR; val gc = goC; goR = dr; goC = dc
        return try { at(r, c) { first(run(t)) } } catch (_: StackOverflowError) { reset(); ERROR } catch (_: DeepEx) { reset(); ERROR } finally { goR = gr; goC = gc }
    }

    /**
     * [n] dengan bagian yang hasilnya sama di semua sel sudah dihitung: "B2>AVERAGE($B$2:$B$900)" tidak menjumlahkan 900
     * sel lagi untuk tiap sel yang diwarnai. Berlaku sampai isi lembarnya berubah.
     */
    internal fun settled(n: Node): Node {
        if (n is CallN && still(n)) return when (val v = first(run(Tree(n)))) { is Double -> Num(v); is String -> Str(v); is Boolean -> Bool(v); is FErr -> if (v === LATER) n else ErrN(v); else -> n }
        return when (n) {
            is UnN -> settled(n.a).let { if (it === n.a) n else UnN(n.op, it) }
            is BinN -> { val a = settled(n.a); val b = settled(n.b); if (a === n.a && b === n.b) n else BinN(n.op, a, b) }
            is CallN -> if (n.fn == null || n.name in OWN) n else { var ch = false; val l = n.args.map { a -> settled(a).also { if (it !== a) ch = true } }; if (ch) CallN(n.name, l) else n }
            else -> n
        }
    }
    /** Hasil [n] tidak bergantung pada letak selnya. */
    internal fun still(n: Node): Boolean = when (n) {
        is Num, is Str, is Bool, is Miss, is ErrN, is ArrN -> true
        is RefN -> n.abs == 3
        is RangeN -> n.abs == 15
        is UnN -> n.op != '@' && still(n.a)
        is BinN -> still(n.a) && still(n.b)
        is SpanN -> still(n.a) && still(n.b)
        is HashN -> still(n.a)
        is TableN -> !n.spec.row
        is NameN, is InvokeN -> false
        is CallN -> n.fn != null && n.name !in OWN && n.args.all { still(it) }
    }

    /** Hitung teks rumus (tanpa sel asal) — mis. untuk pratinjau. Larik → elemen pertamanya. */
    fun evalFormula(raw: String): Any? = first(evalAny(raw))

    /** Seperti [evalFormula], tapi larik & rentang dikembalikan utuh. */
    internal fun evalAny(raw: String): Any? { settleSpills(); return (try { run(tree(raw)) } catch (_: StackOverflowError) { ERROR } catch (_: DeepEx) { reset(); ERROR }).let { if (it is RangeV) it.arr().let { a -> if (a.h == 1 && a.w == 1) a.v[0] else a } else it } }

    private inline fun <T> at(r: Int, c: Int, body: () -> T): T { val a = curR; val b = curC; curR = r; curC = c; try { return body() } finally { curR = a; curC = b } }

    /** Pratinjau rumus yang sedang diketik di sel (r, c): nilainya, atau lariknya utuh. Tidak menyimpan apa pun. */
    internal fun tryAt(raw: String, r: Int, c: Int): Any? = at(r, c) { evalAny(raw) }
    /** Rentang yang ditunjuk [raw] di sel (r, c) — nama, rujukan tabel, D2# — beserta lembarnya; null = bukan rentang. */
    internal fun areaAt(raw: String, r: Int, c: Int): Pair<FormulaEngine, CellRange>? {
        settleSpills(); return at(r, c) { (try { run(tree(raw)) } catch (_: StackOverflowError) { null } catch (_: DeepEx) { reset(); null }).let { if (it is RangeV) it.en to CellRange(it.r1, it.c1, it.r2, it.c2) else null } }
    }

    private fun first(v: Any?): Any? = when (v) { is RangeV -> v.at(v.r1, v.c1); is Arr -> v.at(0, 0); is Lam -> CALC; else -> v }

    private fun run(t: Tree): Any? = try { eval(t.root) }
        catch (e: ErrEx) { e.err } catch (e: DeepEx) { throw e } catch (e: LoopEx) { throw e } catch (_: StackOverflowError) { throw DeepEx() }
        catch (_: OutOfMemoryError) { NUM } catch (_: Exception) { ERROR }

    // ---------- hasil yang meluber ----------

    /** Rumus yang mungkin meluber dan belum dihitung; null = lembar belum dipindai sejak [clear]. */
    private class Pend(val r: Int, val c: Int, var done: Boolean = false)
    private class Region(val r: Int, val c: Int, val a: Arr)
    private var pending: ArrayList<Pend>? = null
    private val regions = ArrayList<Region>()
    private var probing = 0
    private var settling = false

    private fun pend(): ArrayList<Pend> = pending ?: ArrayList<Pend>().also { l -> pending = l; src.spillers { r, c -> l.add(Pend(r, c)) } }

    /** Hitung semua rumus yang bisa meluber lebih dulu, supaya sel kosong di sekitarnya tahu isinya. */
    private fun settleSpills() {
        if (settling || depth > 0) return
        val l = pend(); if (l.isEmpty()) return
        settling = true
        try { for (p in l) if (!p.done) { try { cellValue(p.r, p.c) } catch (_: DeepEx) { reset() }; p.done = true } } finally { settling = false }
        l.clear()
    }

    private fun spilled(r: Int, c: Int): Any? {
        val l = pend()
        if (l.isNotEmpty()) for (p in l) {
            if (p.r > r) break
            if (p.done || p.c > c) continue
            // di tengah hitungan: tebak dulu luberannya; bila ternyata bergantung pada sel yang sedang dihitung, lewati
            if (key(p.r, p.c) in visiting) continue
            probing++
            try { cellValue(p.r, p.c); p.done = true } catch (_: LoopEx) {} finally { probing-- }
        }
        for (g in regions) if (r >= g.r && c >= g.c && r < g.r + g.a.h && c < g.c + g.a.w) return g.a.at(r - g.r, c - g.c)
        return null
    }

    private fun spill(r: Int, c: Int, a: Arr): Any? {
        if (r + a.h > FormulaRefs.MAX_ROWS || c + a.w > FormulaRefs.MAX_COLS) return SPILL
        for (i in 0 until a.h) for (j in 0 until a.w) if ((i > 0 || j > 0) && !src.open(r + i, c + j)) return SPILL
        for (g in regions) if ((g.r != r || g.c != c) && r < g.r + g.a.h && g.r < r + a.h && c < g.c + g.a.w && g.c < c + a.w) return SPILL
        regions.removeAll { it.r == r && it.c == c }
        regions.add(Region(r, c, a))
        return a.at(0, 0)
    }

    /** Luberan yang menutupi sel (r, c), termasuk sel rumusnya; null = tidak ada. */
    fun spillAt(r: Int, c: Int): CellRange? {
        settleSpills()
        for (g in regions) if (r >= g.r && c >= g.c && r < g.r + g.a.h && c < g.c + g.a.w) return CellRange(g.r, g.c, g.r + g.a.h - 1, g.c + g.a.w - 1)
        return null
    }
    /** Semua luberan di lembar ini. */
    fun spills(): List<CellRange> { settleSpills(); return if (regions.isEmpty()) emptyList() else regions.map { CellRange(it.r, it.c, it.r + it.a.h - 1, it.c + it.a.w - 1) } }
    /** Sel asal isi luberan (untuk meniru format angkanya); null = tidak berasal langsung dari sel. */
    internal fun spillOrigin(r: Int, c: Int): Triple<FormulaEngine, Int, Int>? {
        for (g in regions) if (r >= g.r && c >= g.c && r < g.r + g.a.h && c < g.c + g.a.w) { val o = g.a.from ?: return null; return Triple(o.en, o.r1, o.c1 + (g.a.cols?.getOrNull(c - g.c) ?: (c - g.c))) }
        return null
    }

    // ---------- evaluasi ----------

    internal fun eval(n: Node): Any? = when (n) {
        is Num -> n.v
        is Str -> n.v
        is Bool -> n.v
        is Miss -> null
        is ErrN -> throw ErrEx(n.e)
        is ArrN -> n.a
        is RefN -> { val v = engine(n.sheet).cellValue(row(n.r, n.abs and 1), col(n.c, n.abs and 2)); if (v is FErr) throw ErrEx(v); v }
        is RangeN, is TableN, is SpanN, is HashN -> ref(n)
        is NameN -> named(n.name)
        is UnN -> un(n)
        is BinN -> bin(n)
        is CallN -> call(n)
        is InvokeN -> (eval(n.f) as? Lam ?: throw ErrEx(VALUE)).let { invoke(it, n.args.map { a -> if (a is Miss) Miss else ref(a) }) }
    }

    /** Seperti [eval], tapi rujukan satu sel tetap menjadi rujukan (SUM(A1), ROW(B7), OFFSET(A1,…)). */
    internal fun ref(n: Node): Any? = when (n) {
        is RefN -> { val r = row(n.r, n.abs and 1); val c = col(n.c, n.abs and 2); RangeV(engine(n.sheet), r, c, r, c) }
        is RangeN -> {
            val a = row(n.r1, n.abs and 1); val b = row(n.r2, n.abs and 4); val c = col(n.c1, n.abs and 2); val d = col(n.c2, n.abs and 8)
            RangeV(engine(n.sheet), minOf(a, b), minOf(c, d), maxOf(a, b), maxOf(c, d))
        }
        is TableN -> table(n)
        is SpanN -> {
            val a = ref(n.a) as? RangeV ?: throw ErrEx(VALUE); val b = ref(n.b) as? RangeV ?: throw ErrEx(VALUE)
            if (a.en !== b.en) throw ErrEx(VALUE)
            RangeV(a.en, minOf(a.r1, b.r1), minOf(a.c1, b.c1), maxOf(a.r2, b.r2), maxOf(a.c2, b.c2))
        }
        is HashN -> {
            val a = ref(n.a) as? RangeV ?: throw ErrEx(REF)
            a.en.cellValue(a.r1, a.c1).let { if (it is FErr) throw ErrEx(it) }
            val g = a.en.regions.firstOrNull { it.r == a.r1 && it.c == a.c1 } ?: throw ErrEx(REF)
            RangeV(a.en, g.r, g.c, g.r + g.a.h - 1, g.c + g.a.w - 1)
        }
        else -> eval(n)
    }

    private fun engine(sheet: String?): FormulaEngine = if (sheet == null) this else src.sheet(sheet) ?: throw ErrEx(REF)

    private fun named(name: String): Any? {
        var e = env
        while (e != null) { if (e.name.equals(name, true)) return if (e.value === Miss) null else e.value; e = e.up }
        val d = src.name(name) ?: throw ErrEx(if (src.hasName(name)) LATER else NAME)
        // isi nama tidak melihat nama sementara (LET) milik rumus yang memakainya
        val pe = env; val gr = goR; val gc = goC; env = null; goR = 0; goC = 0
        try { return ref(tree("=" + FxNames.toShow(d)).root) } finally { env = pe; goR = gr; goC = gc }
    }

    private fun table(n: TableN): Any? {
        val t = src.table(n.table, curR, curC) ?: throw ErrEx(LATER)
        val s = n.spec
        val a = if (s.a == null) t.left else t.col(s.a).let { if (it < 0) throw ErrEx(LATER) else it }
        val b = if (s.b == null) (if (s.a == null) t.right else a) else t.col(s.b).let { if (it < 0) throw ErrEx(LATER) else it }
        val l = minOf(a, b); val r = maxOf(a, b)
        if (s.row) { if (curR !in t.top..t.bottom) throw ErrEx(VALUE); return RangeV(t.en, curR, l, curR, r) }
        val top = if (s.head) (if (t.head < 0) throw ErrEx(REF) else t.head) else if (s.data) t.top else if (t.total < 0) throw ErrEx(REF) else t.total
        val bottom = if (s.total && t.total >= 0) t.total else if (s.data) t.bottom else if (s.head) t.head else throw ErrEx(REF)
        return RangeV(t.en, top, l, bottom, r)
    }

    internal fun many(v: Any?): Boolean = when (v) { is Arr -> v.h > 1 || v.w > 1 || v.tall > 1 || v.wide > 1; is RangeV -> !v.single; else -> false }
    internal fun arr(v: Any?): Arr = when (v) { is Arr -> v; is RangeV -> v.arr(); is Lam -> throw ErrEx(CALC); else -> Arr(1, 1, arrayOf(v)) }

    /** Satu hasil per sel; galat menjadi isi selnya, bukan menggagalkan seluruh larik. */
    internal inline fun trap(f: () -> Any?): Any? = try { f() } catch (e: ErrEx) { if (e.err === LATER) throw e; e.err }

    /** Bentuk gabungan beberapa larik: yang berukuran 1 diulang, sisanya harus sejajar (kelebihannya #N/A). */
    internal inline fun spread(all: List<Arr>, f: (Int, Int) -> Any?): Arr {
        var h = 1; var w = 1; var tall = 1; var wide = 1
        for (a in all) { if (a.tall != 1) { h = maxOf(h, a.h); tall = maxOf(tall, a.tall) }; if (a.wide != 1) { w = maxOf(w, a.w); wide = maxOf(wide, a.wide) } }
        if (h.toLong() * w > MAX_CELLS) throw ErrEx(NUM)
        return Arr(h, w, Array(h * w) { i -> trap { f(i / w, i % w) } }, tall, wide)
    }

    private fun un(n: UnN): Any? {
        if (n.op == '@') return cross(ref(n.a))
        val a = eval(n.a)
        fun one(x: Any?): Any? = when (n.op) { '-' -> -num(x); '%' -> num(x) / 100.0; else -> scalar(x) }
        if (!many(a)) return one(a)
        val x = arr(a)
        return spread(listOf(x)) { i, j -> one(x.cast(i, j)) }
    }

    /** "@": sel rentang yang sebaris / sekolom dengan rumusnya. */
    private fun cross(v: Any?): Any? = when {
        v is Arr -> v.at(0, 0).also { if (it is FErr) throw ErrEx(it) }
        v is RangeV && !v.single -> when {
            v.c1 == v.c2 && curR in v.r1..v.r2 -> v.value(curR, v.c1)
            v.r1 == v.r2 && curC in v.c1..v.c2 -> v.value(v.r1, curC)
            curR in v.r1..v.r2 && curC in v.c1..v.c2 -> v.value(curR, curC)
            else -> throw ErrEx(VALUE)
        }
        else -> scalar(v)
    }

    private fun bin(n: BinN): Any? {
        val a = eval(n.a); val b = eval(n.b)
        if (!many(a) && !many(b)) return op(n.op, scalar(a), scalar(b))
        val x = arr(a); val y = arr(b)
        return spread(listOf(x, y)) { i, j -> op(n.op, x.cast(i, j), y.cast(i, j)) }
    }

    private fun op(op: String, a: Any?, b: Any?): Any = when (op) {
        "+" -> plus(num(a), num(b))
        "-" -> plus(num(a), -num(b))
        "*" -> fin(num(a) * num(b))
        "/" -> { val x = num(a); val d = num(b); if (d == 0.0) throw ErrEx(DIV0); fin(x / d) }
        "^" -> power(num(a), num(b))
        "&" -> str(a) + str(b)
        else -> {
            if (a is FErr) throw ErrEx(a); if (b is FErr) throw ErrEx(b)
            val cmp = compareValues(a, b)
            when (op) { "=" -> cmp == 0; "<>" -> cmp != 0; "<" -> cmp < 0; ">" -> cmp > 0; "<=" -> cmp <= 0; else -> cmp >= 0 }
        }
    }
    internal fun fin(v: Double): Double = if (v.isNaN() || v.isInfinite()) throw ErrEx(NUM) else v
    internal fun power(a: Double, b: Double): Double { if (a == 0.0 && b == 0.0) throw ErrEx(NUM); if (a == 0.0 && b < 0) throw ErrEx(DIV0); return fin(a.pow(b)) }
    /** Sisa pengurangan yang hanya galat pembulatan biner dianggap nol (1,1 - 1 - 0,1 = 0), seperti Excel. */
    internal fun plus(a: Double, b: Double): Double { val r = a + b; return if (r != 0.0 && abs(r) < abs(a) * 3.5e-15) 0.0 else fin(r) }

    /** Urutan Excel: angka < teks < logika; teks tanpa membedakan huruf besar/kecil; kosong = 0 / "" / FALSE. */
    internal fun compareValues(a: Any?, b: Any?): Int {
        val x = a ?: (if (b is String) "" else if (b is Boolean) false else 0.0)
        val y = b ?: (if (a is String) "" else if (a is Boolean) false else 0.0)
        if (x is Double && y is Double) return if (x == y || near(x, y)) 0 else x.compareTo(y)
        fun rank(v: Any) = when (v) { is Double -> 0; is String -> 1; is Boolean -> 2; else -> 3 }
        val ra = rank(x); val rb = rank(y)
        if (ra != rb) return ra.compareTo(rb)
        return when (x) {
            is String -> x.compareTo(y as String, true)
            is Boolean -> x.compareTo(y as Boolean)
            else -> 0
        }
    }
    /** Sama sampai 15 angka bermakna. */
    internal fun near(a: Double, b: Double) = abs(a - b) < abs(a) * 1.8e-15

    internal fun scalar(v: Any?): Any? = when (v) {
        is RangeV -> if (v.single) v.value(v.r1, v.c1) else throw ErrEx(VALUE)
        is Arr -> if (v.h == 1 && v.w == 1) v.v[0].also { if (it is FErr) throw ErrEx(it) } else throw ErrEx(VALUE)
        is FErr -> throw ErrEx(v)
        is Lam -> throw ErrEx(CALC)
        else -> v
    }

    internal fun num(v: Any?): Double = when (val x = scalar(v)) {
        null -> 0.0
        is Double -> x
        is Boolean -> if (x) 1.0 else 0.0
        is String -> if (x.isBlank()) (if (x.isEmpty()) throw ErrEx(VALUE) else 0.0) else src.number(x) ?: CellEntry.serialOf(x, src.dateBase()) ?: throw ErrEx(VALUE)
        else -> throw ErrEx(VALUE)
    }

    internal fun str(v: Any?): String = when (val x = scalar(v)) {
        null -> ""
        is Double -> fmtGeneral(x)
        is Boolean -> if (x) "TRUE" else "FALSE"
        else -> x.toString()
    }

    internal fun bool(v: Any?): Boolean = when (val x = scalar(v)) {
        null -> false
        is Boolean -> x
        is Double -> x != 0.0
        is String -> when (x.trim().uppercase(Locale.ROOT)) { "TRUE" -> true; "FALSE" -> false; else -> throw ErrEx(VALUE) }
        else -> throw ErrEx(VALUE)
    }

    /** Seperti Excel: paling banyak 15 angka bermakna (0,1+0,2 = 0,3, bukan 0,30000000000000004). */
    internal fun fmtGeneral(d: Double): String =
        if (d == floor(d) && abs(d) < 1e15) d.toLong().toString()
        else java.math.BigDecimal(d).round(java.math.MathContext(15)).stripTrailingZeros().let { b ->
            if (abs(d) in 1e-9..1e20) b.toPlainString()
            else { val u = b.unscaledValue().abs().toString(); val e = u.length - 1 - b.scale(); (if (b.signum() < 0) "-" else "") + u[0] + (if (u.length > 1) "." + u.substring(1) else "") + "E" + (if (e < 0) "-" else "+") + String.format(Locale.ROOT, "%02d", abs(e)) }
        }

    // ---------- pemanggilan fungsi ----------

    private fun call(n: CallN): Any? {
        val f = n.fn; val a = n.args
        if (f == null || env.has(n.name)) {
            val v = try { named(n.name) } catch (e: ErrEx) { throw if (e.err === NAME && FxNames.known(n.name)) ErrEx(LATER) else e }
            return invoke(v as? Lam ?: throw ErrEx(REF), a.map { if (it is Miss) Miss else ref(it) })
        }
        if (a.size < f.min || a.size > f.max) throw ErrEx(ERROR)
        if (f.lazy) return f.run(FxArgs(this, a, NONE))
        val v = arrayOfNulls<Any?>(a.size); var lift = false
        for (i in a.indices) when (f.cls(i)) {
            'v' -> v[i] = eval(a[i]).let { if (many(it)) { lift = true; it } else scalar(it) }
            'e' -> v[i] = trap { eval(a[i]).let { if (many(it)) it else scalar(it) } }.also { if (many(it)) lift = true }
            'x' -> v[i] = trap { ref(a[i]) }
            else -> v[i] = ref(a[i])
        }
        if (!lift) return f.run(FxArgs(this, a, v))
        // argumen satu nilai diberi larik: fungsinya dijalankan untuk tiap elemen
        val at = a.indices.filter { f.cls(it).let { k -> k == 'v' || k == 'e' } && many(v[it]) }; val xs = at.map { arr(v[it]) }
        return spread(xs) { i, j ->
            val w = v.copyOf()
            for (k in at.indices) { val x = xs[k].cast(i, j); if (x is FErr && f.cls(at[k]) == 'v') throw ErrEx(x); w[at[k]] = x }
            when (val y = f.run(FxArgs(this, a, w))) { is Arr -> y.at(0, 0); is RangeV -> y.at(y.r1, y.c1); else -> y }
        }
    }

    internal fun invoke(l: Lam, args: List<Any?>): Any? {
        if (args.size > l.params.size) throw ErrEx(VALUE)
        val pe = env
        var e = l.env; for ((i, p) in l.params.withIndex()) e = Env(p, if (i < args.size) args[i] else Miss, e)
        env = e
        try { return ref(l.body) } finally { env = pe }
    }
    /** LAMBDA yang harus menghasilkan satu nilai. */
    internal fun invoke1(l: Lam, vararg args: Any?): Any? = trap { scalar(invoke(l, args.asList())) }
}

private val NONE = arrayOfNulls<Any?>(0)

// ================= NILAI =================

/** Rentang sebagai nilai argumen fungsi; [en] = mesin lembar tempat rentang itu berada. */
internal class RangeV(val en: FormulaEngine, val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    fun at(r: Int, c: Int): Any? = en.cellValue(r, c)
    fun value(r: Int, c: Int): Any? = en.cellValue(r, c).also { if (it is FormulaEngine.FErr) throw FormulaEngine.ErrEx(it) }
    val single get() = r1 == r2 && c1 == c2
    val h get() = r2 - r1 + 1
    val w get() = c2 - c1 + 1
    /** Batas isi lembar (termasuk luberan): A1:A1000000 tidak menelusuri sejuta sel kosong. */
    val lastRow get() = minOf(r2, en.src.rowCount() - 1)
    val lastCol get() = minOf(c2, en.src.colCount() - 1)

    fun arr(): Arr {
        val hh = (lastRow - r1 + 1).coerceAtLeast(1); val ww = (lastCol - c1 + 1).coerceAtLeast(1)
        if (hh.toLong() * ww > FormulaEngine.MAX_CELLS) throw FormulaEngine.ErrEx(FormulaEngine.NUM)
        return Arr(hh, ww, Array(hh * ww) { at(r1 + it / ww, c1 + it % ww) }, h, w).also { it.from = this }
    }
}

/**
 * Larik [h]×[w]. [tall]×[wide] = ukuran sebenarnya bila dipotong ke isi lembar (A:A); selebihnya kosong. [from] & [cols] =
 * rentang asal dan kolom asal tiap kolomnya: hasil FILTER/SORT tampil dengan format angka sumbernya.
 */
internal class Arr(val h: Int, val w: Int, val v: Array<Any?>, val tall: Int = h, val wide: Int = w) {
    var from: RangeV? = null
    var cols: IntArray? = null
    fun at(i: Int, j: Int): Any? = v[i * w + j]
    fun cast(i: Int, j: Int): Any? {
        val a = if (tall == 1) 0 else i; val b = if (wide == 1) 0 else j
        return if (a >= tall || b >= wide) FormulaEngine.NA else if (a >= h || b >= w) null else v[a * w + b]
    }
    fun like(o: Arr, pick: IntArray? = null): Arr { from = o.from; cols = if (pick == null) o.cols else IntArray(pick.size) { o.cols?.getOrNull(pick[it]) ?: pick[it] }; return this }
}

internal class Lam(val params: List<String>, val body: Node, val env: Env?)
internal class Env(val name: String, val value: Any?, val up: Env?)

// ================= POHON RUMUS =================

internal sealed class Node
internal class Num(val v: Double) : Node()
internal class Str(val v: String) : Node()
internal class Bool(val v: Boolean) : Node()
internal class ErrN(val e: FormulaEngine.FErr) : Node()
/** Argumen yang dikosongkan: IF(A1,,5). */
internal data object Miss : Node()
/** Tetapan larik {1,2;3,4}. */
internal class ArrN(val a: Arr) : Node()
internal class NameN(val name: String) : Node()
internal class TableN(val table: String, val spec: TableSpec) : Node()
/** [abs] = bagian yang bertanda $: 1 = barisnya, 2 = kolomnya. */
internal class RefN(val r: Int, val c: Int, val sheet: String? = null, val abs: Int = 3) : Node()
/** [abs] = [RefN.abs] ujung pertama, ditambah ujung kedua × 4. */
internal class RangeN(val r1: Int, val c1: Int, val r2: Int, val c2: Int, val sheet: String? = null, val abs: Int = 15) : Node()
/** Rentang yang ujungnya hasil fungsi: A1:INDEX(A:A,9). */
internal class SpanN(val a: Node, val b: Node) : Node()
/** Seluruh luberan sebuah rumus: D2#. */
internal class HashN(val a: Node) : Node()
internal class UnN(val op: Char, val a: Node) : Node()
internal class BinN(val op: String, val a: Node, val b: Node) : Node()
internal class CallN(val name: String, val args: List<Node>) : Node() { val fn: FxLib.Fn? = FxLib.of(name) }
/** Memanggil hasil LAMBDA langsung: LAMBDA(x,x*2)(5). */
internal class InvokeN(val f: Node, val args: List<Node>) : Node()

/** Bagian tabel yang dirujuk; [row] = baris rumusnya sendiri (@). */
internal class TableSpec(val head: Boolean, val data: Boolean, val total: Boolean, val row: Boolean, val a: String?, val b: String?)

internal class Tree(val root: Node)

/** Bentuk hasil rumus, tanpa menghitungnya. */
internal object FxShape {
    /**
     * [multi] = bisa menghasilkan lebih dari satu sel. [array] = harus ditulis sebagai rumus larik: di rumus biasa Excel
     * memakai kebiasaan lama, rentang di tempat satu nilai berarti "sel yang sebaris" saja.
     */
    class Shape(val multi: Boolean, val array: Boolean)
    private val PLAIN = Shape(false, false)
    private val shapes = ConcurrentHashMap<String, Shape>()

    fun spills(raw: String): Boolean = raw.length > 1 && raw[0] == '=' && of(raw).multi

    /** Bentuk hanya bergantung pada susunannya, bukan nomor barisnya: sekolom rumus yang sama diperiksa sekali. */
    fun of(raw: String): Shape = norm(raw).let { k -> shapes[k] ?: run {
        val v = try { FormulaEngine.tree(k).root.let { n -> if (n is ErrN) PLAIN else Shape(multi(n), walk(n, VAL) { true }) } } catch (_: StackOverflowError) { PLAIN }
        if (shapes.size > 20_000) shapes.clear()
        shapes[k] = v; v
    } }

    /** Nomor baris disamakan (ujung rentang yang berbeda tetap berbeda); tetapan 0 dipertahankan (INDEX(A:B,0,2) = sekolom). */
    fun norm(f: String): String {
        val sb = StringBuilder(f.length); var i = 0; var span = false; var last = 0; var lastLen = -1
        while (i < f.length) {
            val ch = f[i]
            if (ch == '"') { val k = f.indexOf('"', i + 1).let { if (it < 0) f.length else it + 1 }; sb.append(f, i, k); i = k; span = false; continue }
            if (ch !in '0'..'9') { if (ch == ':') span = true else if (!ch.isLetter() && ch != '$') span = false; sb.append(ch); i++; continue }
            var j = i; while (j < f.length && f[j] in '0'..'9') j++
            val before = if (i > 0) f[i - 1] else ' '
            val row = before == '$' || before.isLetter() || before == ':' || f.getOrNull(j) == ':'
            sb.append(if (!row) (if (j == i + 1 && ch == '0' && f.getOrNull(j) != '.' && before != '.') '0' else '1') else if (span && !(lastLen == j - i && f.regionMatches(last, f, i, j - i))) '2' else '1')
            last = i; lastLen = j - i; span = false; i = j
        }
        return sb.toString()
    }

    private fun multi(n: Node, env: Env? = null): Boolean = when (n) {
        is Num, is Str, is Bool, is Miss, is ErrN, is RefN -> false
        is ArrN -> n.a.h * n.a.w > 1
        is NameN -> { var e = env; while (e != null && !e.name.equals(n.name, true)) e = e.up; e == null || e.value == true }
        is TableN -> !n.spec.row || n.spec.a == null || n.spec.b != null
        is RangeN -> n.r1 != n.r2 || n.c1 != n.c2
        is SpanN, is HashN, is InvokeN -> true
        is UnN -> n.op != '@' && multi(n.a, env)
        is BinN -> multi(n.a, env) || multi(n.b, env)
        is CallN -> call(n, env)
    }

    private fun call(n: CallN, env: Env?): Boolean {
        val f = n.fn ?: return true; val a = n.args
        fun m(i: Int) = i < a.size && multi(a[i], env)
        return when (n.name) {
            "LET" -> { var e = env; for (i in 0 until a.size - 1 step 2) e = Env((a[i] as? NameN)?.name ?: return true, multi(a[i + 1], e), e); a.isEmpty() || multi(a.last(), e) }
            "LAMBDA" -> false
            "IF", "IFERROR", "IFNA", "IFS", "SWITCH", "CHOOSE" -> a.any { multi(it, env) }
            "INDEX" -> m(1) || m(2) || a.drop(1).any { it is Miss || (it is Num && it.v == 0.0) } || (a.size < 3 && !(a.firstOrNull() as? RangeN).let { it != null && (it.r1 == it.r2 || it.c1 == it.c2) })
            "OFFSET" -> a.size > 3 || m(0) || m(1) || m(2)
            "INDIRECT" -> m(0) || (a.firstOrNull() as? Str)?.v?.contains(':') == true
            "XLOOKUP" -> m(0) || a.getOrNull(2).let { it !is RefN && !(it is RangeN && (it.r1 == it.r2 || it.c1 == it.c2)) }
            else -> f.array || a.indices.any { f.cls(it).let { k -> k == 'v' || k == 'e' } && multi(a[it], env) }
        }
    }

    private const val VAL = 0; private const val REFS = 1; private const val ARR = 2

    /** Menelusuri rentang yang berada di tempat satu nilai; berhenti saat [hit] mengembalikan true. */
    private fun walk(n: Node, ctx: Int, hit: (Node) -> Boolean): Boolean = when (n) {
        is RangeN, is TableN, is SpanN, is HashN, is ArrN -> ctx == VAL && multi(n) && hit(n)
        is UnN -> n.op != '@' && walk(n.a, if (ctx == ARR) ARR else VAL, hit)
        is BinN -> (if (ctx == ARR) ARR else VAL).let { walk(n.a, it, hit) || walk(n.b, it, hit) }
        is InvokeN -> ctx != ARR && hit(n)
        is CallN -> {
            val f = n.fn
            if (f == null) ctx != ARR && hit(n)
            else if (f.array && (ctx == VAL || (f.modern && ctx != ARR))) hit(n)       // FILTER, SORT, … selalu ditulis sebagai larik
            else n.args.indices.any { i ->
                val k = if (ctx == ARR || f.modern && f.array) ARR else when (f.cls(i)) { 'v', 'e' -> VAL; 'a' -> ARR; else -> REFS }
                walk(n.args[i], k, hit)
            }
        }
        else -> false
    }

    /**
     * Rumus biasa dari berkas → rumus yang disunting: rentang di tempat satu nilai diberi "@", persis seperti yang
     * ditampilkan Excel sekarang. [f] diawali "=".
     */
    fun modern(f: String): String {
        if ((f.indexOf(':') < 0 && f.indexOf('[') < 0 && f.indexOf('(') < 0) || !of(f).array) return f
        val root = FormulaEngine.tree(f).root
        val at = ArrayList<Node>(); walk(root, VAL) { at.add(it); false }
        val marks = try { FxParser(f.substring(1), true).also { it.parseAll() }.marks } catch (_: Exception) { return f }
        val all = ArrayList<Node>(); marked(root, all)      // urutan kemunculannya sama dengan catatan pengurai
        if (all.size != marks.size) return f
        val sb = StringBuilder(f)
        for (i in all.indices.reversed()) if (at.any { it === all[i] }) sb.insert(marks[i] + 1, '@')
        return sb.toString()
    }
    /**
     * Kebalikan [modern] saat menyimpan (tanpa "="): di rumus biasa "@" di tempat satu nilai memang bawaannya, jadi dilepas;
     * di tempat lain (dan di rumus larik) ditulis sebagai fungsi SINGLE seperti yang dilakukan Excel.
     */
    fun plain(f: String, array: Boolean): String {
        if (f.indexOf('@') < 0) return f
        val x = FxParser(f, true); val root = try { x.parseAll() } catch (_: Exception) { return f }
        if (x.singles.isEmpty()) return f
        val bare = ArrayList<Node>(); if (!array) free(root, VAL, bare)
        class Cut(val at: Int, val del: Int, val text: String)
        val cuts = ArrayList<Cut>()
        for (m in x.singles) if (bare.any { it === m.n }) cuts.add(Cut(m.from, 1, "")) else { cuts.add(Cut(m.from, 1, "_xlfn.SINGLE(")); cuts.add(Cut(m.to, 0, ")")) }
        val sb = StringBuilder(f)
        for (c in cuts.sortedWith(compareBy({ -it.at }, { it.del }))) sb.replace(c.at, c.at + c.del, c.text)
        return sb.toString()
    }
    /** "@" yang berada di tempat satu nilai. */
    private fun free(n: Node, ctx: Int, out: ArrayList<Node>) {
        when (n) {
            is UnN -> { if (n.op == '@' && ctx == VAL) out.add(n); free(n.a, if (n.op == '@') REFS else if (ctx == ARR) ARR else VAL, out) }
            is BinN -> { val k = if (ctx == ARR) ARR else VAL; free(n.a, k, out); free(n.b, k, out) }
            is InvokeN -> { free(n.f, ARR, out); for (a in n.args) free(a, ARR, out) }
            is CallN -> { val f = n.fn; for ((i, a) in n.args.withIndex()) free(a, if (f == null || ctx == ARR || f.modern && f.array) ARR else when (f.cls(i)) { 'v', 'e' -> VAL; 'a' -> ARR; else -> REFS }, out) }
            else -> {}
        }
    }

    /** Nama sementara yang dibuat LET & LAMBDA di dalam [f] (huruf kecil). */
    fun locals(f: String): Set<String> {
        if (!f.contains("LET(", true) && !f.contains("LAMBDA(", true)) return emptySet()
        val out = HashSet<String>()
        fun go(n: Node) {
            when (n) {
                is UnN -> go(n.a); is HashN -> go(n.a); is BinN -> { go(n.a); go(n.b) }; is SpanN -> { go(n.a); go(n.b) }
                is InvokeN -> { go(n.f); n.args.forEach { go(it) } }
                is CallN -> { for ((i, a) in n.args.withIndex()) { if (a is NameN && i < n.args.size - 1 && (n.name == "LAMBDA" || n.name == "LET" && i % 2 == 0)) out.add(a.name.lowercase()); go(a) } }
                else -> {}
            }
        }
        try { go(FxParser(f).parseAll()) } catch (_: Exception) {}
        return out
    }

    private fun marked(n: Node, out: ArrayList<Node>) {
        when (n) {
            is RangeN, is TableN -> out.add(n)
            is UnN -> marked(n.a, out)
            is HashN -> marked(n.a, out)
            is BinN -> { marked(n.a, out); marked(n.b, out) }
            is SpanN -> { marked(n.a, out); marked(n.b, out) }
            is InvokeN -> { marked(n.f, out); for (a in n.args) marked(a, out) }
            is CallN -> { if (n.fn?.array == true) out.add(n); for (a in n.args) marked(a, out) }
            else -> {}
        }
    }
}

// ================= PENGURAI =================

/** Teks rumus (tanpa "=") → pohon. [note] = catat letak tiap rentang & rujukan tabel ([marks], urut kemunculan). */
internal class FxParser(private val s: String, private val note: Boolean = false) {
    private var p = 0
    private val colon = ':' in s      // tanpa titik dua tidak mungkin ada kolom/baris utuh (A:C, 2:9)
    val marks = ArrayList<Int>()
    /** Tiap "@": simpulnya, letaknya, dan akhir yang dikenainya. */
    class Single(val n: UnN, val from: Int, val to: Int)
    val singles = ArrayList<Single>()

    fun parseAll(): Node {
        val n = compare()
        ws()
        if (p < s.length) throw IllegalArgumentException("sisa: ${s.substring(p)}")
        return n
    }

    private fun ws() { while (p < s.length && s[p].isWhitespace()) p++ }
    private fun peek(t: String): Boolean { ws(); return s.startsWith(t, p) }
    private fun eat(t: String): Boolean { if (peek(t)) { p += t.length; return true }; return false }

    private fun compare(): Node {
        var a = concat()
        while (true) {
            ws()
            val op = when (s.getOrNull(p)) {
                '<' -> if (s.startsWith("<>", p)) "<>" else if (s.startsWith("<=", p)) "<=" else "<"
                '>' -> if (s.startsWith(">=", p)) ">=" else ">"
                '=' -> "="
                else -> return a
            }
            p += op.length
            a = BinN(op, a, concat())
        }
    }

    private fun concat(): Node {
        var a = add()
        while (eat("&")) a = BinN("&", a, add())
        return a
    }

    private fun add(): Node {
        var a = mul()
        while (true) {
            a = when {
                eat("+") -> BinN("+", a, mul())
                eat("-") -> BinN("-", a, mul())
                else -> return a
            }
        }
    }

    private fun mul(): Node {
        var a = pow()
        while (true) {
            a = when {
                eat("*") -> BinN("*", a, pow())
                eat("/") -> BinN("/", a, pow())
                else -> return a
            }
        }
    }

    private fun pow(): Node {
        var a = unary()
        while (eat("^")) a = BinN("^", a, unary())
        return a
    }

    private fun unary(): Node = when {
        eat("-") -> UnN('-', unary())
        eat("+") -> UnN('+', unary())
        eat("@") -> { val at = p - 1; UnN('@', unary()).also { if (note) singles.add(Single(it, at, p)) } }
        else -> {
            var a = tail(primary())
            while (eat("%")) a = UnN('%', a)
            a
        }
    }

    /** Akhiran: luberan (D2#), pemanggilan hasil (LAMBDA(…)(5)), dan rentang yang ujungnya dihitung (A1:INDEX(…)). */
    private fun tail(a0: Node): Node {
        var a = a0
        while (p < s.length) a = when {
            s[p] == '#' && (a is RefN || a is NameN) && !s.startsWith("#REF!", p, true) -> { p++; HashN(a) }
            s[p] == '(' && (a is CallN || a is InvokeN) -> { p++; InvokeN(a, args()) }
            s[p] == ':' && (a is RefN || a is RangeN || a is CallN || a is NameN || a is TableN) -> {
                p++; ws()
                if (a is NameN) { var k = p; while (k < s.length && (s[k].isLetterOrDigit() || s[k] == '_' || s[k] == '.')) k++; if (s.getOrNull(k) == '!') throw IllegalArgumentException("Jan:Mar!A1") }
                SpanN(a, primary())
            }
            else -> return a
        }
        return a
    }

    private fun args(): List<Node> {
        val out = ArrayList<Node>()
        if (eat(")")) return out
        while (true) {
            ws()
            out.add(if (peek(",") || peek(")") || peek(";")) Miss else compare())
            if (eat(",") || eat(";")) continue
            if (eat(")")) return out
            throw IllegalArgumentException("argumen")
        }
    }

    private fun primary(): Node {
        ws()
        if (p >= s.length) throw IllegalArgumentException("kosong")
        val ch = s[p]
        if (ch == '(') { p++; val n = compare(); if (!eat(")")) throw IllegalArgumentException(")"); return n }
        if (ch == '"') return Str(quoted())
        if (ch == '{') return array()
        if (ch == '[') return table("")
        val from = p
        if (ch.isDigit()) area(null, from)?.let { return it }   // 2:5 = baris utuh
        if (ch.isDigit() || ch == '.') return Num(number())
        if (ch == '#') return ErrN(error())
        if (ch == '\'' || ch.isDigit() || ch == '$' || ch == '_' || ch.isLetter()) sheetName()?.let { sh ->
            return area(sh, from) ?: throw IllegalArgumentException("rujukan lembar")
        }
        if (ch == '$' || ch == '_' || ch == '\\' || ch.isLetter()) {
            area(null, from)?.let { return it }
            val st = p
            if (ch == '$') throw IllegalArgumentException("$")
            while (p < s.length && (s[p].isLetterOrDigit() || s[p] == '.' || s[p] == '_' || s[p] == '\\' || s[p] == '?')) p++
            val name = s.substring(st, p)
            if (p < s.length && s[p] == '[') return table(name)
            if (p < s.length && s[p] == '(') {
                p++; val u = name.uppercase(Locale.ROOT)
                if (note && FxLib.of(u)?.array == true) marks.add(from)
                return CallN(u, args())
            }
            return when (name.uppercase(Locale.ROOT)) { "TRUE" -> Bool(true); "FALSE" -> Bool(false); else -> NameN(name) }
        }
        throw IllegalArgumentException("karakter $ch")
    }

    private fun quoted(): String {
        p++
        val sb = StringBuilder()
        while (p < s.length) {
            if (s[p] == '"') { if (p + 1 < s.length && s[p + 1] == '"') { sb.append('"'); p += 2; continue }; p++; return sb.toString() }
            sb.append(s[p]); p++
        }
        throw IllegalArgumentException("kutip")
    }

    private fun number(): Double {
        val st = p
        while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
        if (p < s.length && (s[p] == 'E' || s[p] == 'e') && p + 1 < s.length && (s[p + 1].isDigit() || ((s[p + 1] == '-' || s[p + 1] == '+') && p + 2 < s.length && s[p + 2].isDigit()))) {
            p += 2; while (p < s.length && s[p].isDigit()) p++
        }
        return s.substring(st, p).toDoubleOrNull() ?: throw IllegalArgumentException("angka")
    }

    private fun error(): FormulaEngine.FErr {
        val code = ERRS.firstOrNull { s.startsWith(it.code, p, true) } ?: throw IllegalArgumentException("#")
        p += code.code.length
        return code
    }

    /** {1,2;3,4}: koma = kolom, titik koma = baris. */
    private fun array(): Node {
        p++
        val rows = ArrayList<ArrayList<Any?>>(); rows.add(ArrayList())
        while (true) {
            ws()
            val neg = s.getOrNull(p) == '-'; if (neg || s.getOrNull(p) == '+') { p++; ws() }
            val c = s.getOrNull(p) ?: throw IllegalArgumentException("{")
            rows.last().add(when {
                c == '"' -> quoted()
                c == '#' -> error()
                c.isDigit() || c == '.' -> number().let { if (neg) -it else it }
                s.startsWith("TRUE", p, true) -> { p += 4; true }
                s.startsWith("FALSE", p, true) -> { p += 5; false }
                else -> throw IllegalArgumentException("{")
            })
            ws()
            when (s.getOrNull(p++)) { ',', '\\' -> {}; ';' -> rows.add(ArrayList()); '}' -> break; else -> throw IllegalArgumentException("}") }
        }
        val w = rows[0].size; if (rows.any { it.size != w }) throw IllegalArgumentException("larik")
        return ArrN(Arr(rows.size, w, Array(rows.size * w) { rows[it / w][it % w] }))
    }

    /** Tabel[…] pada kurung siku di posisi sekarang. */
    private fun table(name: String): Node {
        val st = p
        if (note) marks.add(st - name.length)
        var d = 0
        while (p < s.length) { when (s[p]) { '\'' -> p++; '[' -> d++; ']' -> { d--; if (d == 0) break } }; p++ }
        if (p >= s.length) throw IllegalArgumentException("]")
        p++
        return TableN(name, spec(s.substring(st + 1, p - 1).trim()))
    }

    private fun spec(t: String): TableSpec {
        var head = false; var data = false; var total = false; var row = false
        val cols = ArrayList<String>(2)
        fun plain(x: String) = buildString { var i = 0; while (i < x.length) { if (x[i] == '\'' && i + 1 < x.length) i++; append(x[i]); i++ } }
        fun item(x: String) {
            when (x.trim().lowercase(Locale.ROOT)) {
                "#all" -> { head = true; data = true; total = true }
                "#data" -> data = true; "#headers" -> head = true; "#totals" -> total = true; "#this row" -> row = true
                else -> cols.add(plain(x))
            }
        }
        var b = t
        if (b.startsWith("@")) { row = true; b = b.substring(1).trim() }
        if (b.startsWith("[")) {
            var i = 0
            while (i < b.length) {
                if (b[i] == '[') {
                    var k = i + 1; while (k < b.length && b[k] != ']') { if (b[k] == '\'') k++; k++ }
                    if (k >= b.length) throw IllegalArgumentException("]")
                    item(b.substring(i + 1, k)); i = k + 1
                } else { if (b[i] != ',' && b[i] != ':' && b[i] != ';' && !b[i].isWhitespace()) throw IllegalArgumentException("[") ; i++ }
            }
        } else if (b.isNotEmpty()) item(b)
        if (cols.size > 2) throw IllegalArgumentException("kolom tabel")
        if (!head && !data && !total && !row) data = true
        return TableSpec(head, data, total, row, cols.getOrNull(0), cols.getOrNull(1))
    }

    /** Awalan lembar ("Data!" / "'Data 1'!") pada posisi sekarang; null bila bukan (posisi tidak bergeser). */
    private fun sheetName(): String? {
        val st = p
        val n = StringBuilder()
        if (s[p] == '\'') {
            p++
            while (p < s.length) { if (s[p] == '\'') { if (p + 1 < s.length && s[p + 1] == '\'') { n.append('\''); p += 2; continue }; break }; n.append(s[p]); p++ }
            p++
        } else while (p < s.length && (s[p].isLetterOrDigit() || s[p] == '_' || s[p] == '.')) { n.append(s[p]); p++ }
        if (n.isNotEmpty() && p < s.length && s[p] == '!' && n.none { it == '[' || it == ':' }) { p++; return n.toString() }
        p = st
        return null
    }

    /** Sel, rentang, kolom utuh (A:C), atau baris utuh (2:5) pada posisi sekarang; null bila bukan. */
    private fun area(sheet: String?, from: Int): Node? {
        val st = p
        ref()?.let { a ->
            val fa = dollar
            if (p < s.length && s[p] == ':') {
                val back = p; p++
                val b = ref()
                if (b == null) { p = back; return RefN(a.first, a.second, sheet, fa) }      // A1:INDEX(…)
                if (note) marks.add(from)
                return RangeN(a.first, a.second, b.first, b.second, sheet, fa or (dollar shl 2))
            }
            return RefN(a.first, a.second, sheet, fa)
        }
        p = st
        val m = if (colon) WHOLE.matchAt(s, p) else null
        if (m != null && (m.range.last + 1 >= s.length || s[m.range.last + 1].let { !it.isLetterOrDigit() && it != '_' && it != '(' && it != '!' && it != '.' && it != '[' })) {
            p = m.range.last + 1
            val a = m.groupValues[1]; val b = m.groupValues[2]
            if (note) marks.add(from)
            val fa = m.value[0] == '$'; val fb = m.value[m.value.indexOf(':') + 1] == '$'
            return if (a[0].isLetter()) RangeN(0, FormulaRefs.colIndex(a), FormulaRefs.MAX_ROWS - 1, FormulaRefs.colIndex(b), sheet, 5 or (if (fa) 2 else 0) or (if (fb) 8 else 0))
            else RangeN(a.toInt() - 1, 0, b.toInt() - 1, FormulaRefs.MAX_COLS - 1, sheet, 10 or (if (fa) 1 else 0) or (if (fb) 4 else 0))
        }
        if (sheet != null && s.startsWith("#REF!", p)) { p += 5; return ErrN(FormulaEngine.REF) }
        p = st
        return null
    }

    /** Tanda $ pada rujukan yang terakhir dibaca [ref] (lihat [RefN.abs]). */
    private var dollar = 0

    /** Rujukan sel A1 / $A$1 pada posisi sekarang; null bila bukan. */
    private fun ref(): Pair<Int, Int>? {
        ws()
        val st = p; var abs = 0
        if (p < s.length && s[p] == '$') { p++; abs = 2 }
        val ls = p
        while (p < s.length && s[p] in 'A'..'Z' || p < s.length && s[p] in 'a'..'z') p++
        val len = p - ls
        if (len == 0 || len > 3) { p = st; return null }
        var col = 0
        for (i in ls until p) col = col * 26 + (s[i].uppercaseChar() - 'A' + 1)
        if (p < s.length && s[p] == '$') { p++; abs = abs or 1 }
        val ds = p
        while (p < s.length && s[p].isDigit()) p++
        if (p == ds || p - ds > 7 || col > FormulaRefs.MAX_COLS || (p < s.length && (s[p] == '(' || s[p].isLetter() || s[p] == '_' || s[p] == '.' || s[p] == '['))) { p = st; return null }
        val row = s.substring(ds, p).toInt()
        if (row < 1 || row > FormulaRefs.MAX_ROWS) { p = st; return null }
        dollar = abs
        return (row - 1) to (col - 1)
    }

    private companion object {
        val WHOLE = Regex("\\$?([A-Za-z]{1,3}|[0-9]{1,7}):\\$?((?<=[A-Za-z]:|[A-Za-z]:\\$)[A-Za-z]{1,3}|(?<=[0-9]:|[0-9]:\\$)[0-9]{1,7})")
        val ERRS = with(FormulaEngine) { listOf(REF, DIV0, VALUE, NAME, NA, NUM, NULLS, SPILL, CALC) }
    }
}
