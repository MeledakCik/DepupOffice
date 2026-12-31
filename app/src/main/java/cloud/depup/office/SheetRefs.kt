package cloud.depup.office

/*
 * Rujukan sel: peta baris/kolom berkas asal → keadaan sekarang ([LineMap]), penulis ulang rujukan di dalam rumus
 * ([FormulaRefs]), nama fungsi versi berkas ([FxNames]), dan pembaca angka ([SheetNumber]).
 * Murni (tanpa Android), diuji di SheetRefsTest.
 */

/**
 * Peta indeks satu sumbu (baris atau kolom): di mana baris berkas ASAL sekarang berada sesudah sisip/hapus. Disimpan
 * sebagai potongan berurutan, jadi sejuta baris tetap beberapa angka saja. Tidak pernah berubah (immutable): Urungkan
 * cukup memasang kembali peta lama.
 */
class LineMap private constructor(private val at: IntArray, private val old: IntArray) {
    // potongan k: indeks sekarang at[k] … at[k+1]-1; old[k] = indeks asal baris pertamanya, -1 = baris baru.
    // Potongan terakhir tak berujung dan selalu berasal dari berkas.

    val identity: Boolean get() = at.size == 1 && old[0] == 0

    private fun runAt(i: Int): Int { var lo = 0; var hi = at.size - 1; while (lo < hi) { val m = (lo + hi + 1) ushr 1; if (at[m] <= i) lo = m else hi = m - 1 }; return lo }
    private fun len(k: Int): Int = if (k == at.size - 1) Int.MAX_VALUE - at[k] else at[k + 1] - at[k]

    /** Indeks asal dari indeks sekarang [i]; -1 = baris/kolom baru. */
    fun toOld(i: Int): Int { val k = runAt(i); return if (old[k] < 0) -1 else old[k] + (i - at[k]) }

    /** Indeks sekarang dari indeks asal [o]; -1 = sudah dihapus. */
    fun toNew(o: Int): Int {
        for (k in at.indices) { val a = old[k]; if (a in 0..o && o - a < len(k)) return at[k] + (o - a) }
        return -1
    }

    /** Posisi sekarang dari baris asal pertama ≥ [o] yang masih ada. */
    fun atOrAfter(o: Int): Int {
        for (k in at.indices) { val a = old[k]; if (a < 0) continue; if (o < a) return at[k]; if (o - a < len(k)) return at[k] + (o - a) }
        return at.last()
    }

    /** Posisi sekarang dari baris asal terakhir ≤ [o] yang masih ada; -1 = tidak ada. */
    fun atOrBefore(o: Int): Int {
        var r = -1
        for (k in at.indices) { val a = old[k]; if (a < 0) continue; if (a > o) break; r = at[k] + minOf(o - a, len(k) - 1) }
        return r
    }

    /** Rentang asal [a]..[b] di keadaan sekarang; null = seluruhnya terhapus. [size] = jumlah baris/kolom lembar Excel. */
    fun range(a: Int, b: Int, size: Int): IntArray? {
        if (a <= 0 && b >= size - 1) return intArrayOf(0, size - 1)      // "A:A" / "1:5" utuh tetap utuh
        val lo = atOrAfter(a); val hi = if (b >= size - 1) size - 1 else minOf(atOrBefore(b), size - 1)
        return if (hi < lo || lo >= size) null else intArrayOf(lo, hi)
    }

    fun insert(pos: Int, n: Int): LineMap {
        if (n <= 0) return this
        val a = ArrayList<Int>(); val o = ArrayList<Int>(); var done = false
        fun add(x: Int, y: Int) { a.add(x); o.add(y) }
        for (k in at.indices) {
            val s = at[k]; val e = if (k == at.size - 1) Int.MAX_VALUE else at[k + 1]
            if (e <= pos) { add(s, old[k]); continue }
            if (s < pos) { add(s, old[k]); add(pos, -1); add(pos + n, if (old[k] < 0) -1 else old[k] + (pos - s)); done = true; continue }
            if (!done) { add(pos, -1); done = true }
            add(s + n, old[k])
        }
        return build(a, o)
    }

    fun delete(pos: Int, n: Int): LineMap {
        if (n <= 0) return this
        val a = ArrayList<Int>(); val o = ArrayList<Int>(); val end0 = pos + n
        for (k in at.indices) {
            val s = at[k]; val e = if (k == at.size - 1) Int.MAX_VALUE else at[k + 1]
            if (s < pos) { a.add(s); o.add(old[k]) }
            if (e > end0) {
                val from = maxOf(s, end0)
                if (from > s || s >= end0) { a.add(from - n); o.add(if (old[k] < 0) -1 else old[k] + (from - s)) }
            }
        }
        return build(a, o)
    }

    /** Bentuk teks untuk draf pemulihan. */
    fun encode(): String = at.indices.joinToString(",") { "${at[it]}:${old[it]}" }

    override fun equals(other: Any?) = other is LineMap && at.contentEquals(other.at) && old.contentEquals(other.old)
    override fun hashCode() = at.contentHashCode() * 31 + old.contentHashCode()
    override fun toString() = encode()

    companion object {
        val IDENTITY = LineMap(intArrayOf(0), intArrayOf(0))

        /** Potongan yang bersambung disatukan. */
        private fun build(a: List<Int>, o: List<Int>): LineMap {
            val ra = ArrayList<Int>(); val ro = ArrayList<Int>()
            for (i in a.indices) {
                if (i + 1 < a.size && a[i + 1] <= a[i]) continue         // potongan kosong
                if (ra.isNotEmpty()) {
                    val pa = ra.last(); val po = ro.last()
                    if (po < 0 && o[i] < 0) continue
                    if (po >= 0 && o[i] >= 0 && o[i] - po == a[i] - pa) continue
                }
                ra.add(a[i]); ro.add(o[i])
            }
            return LineMap(ra.toIntArray(), ro.toIntArray())
        }

        fun decode(s: String?): LineMap = try {
            val p = s!!.split(',').map { it.split(':') }
            LineMap(IntArray(p.size) { p[it][0].toInt() }, IntArray(p.size) { p[it][1].toInt() }).also { require(it.at[0] == 0 && it.old.last() >= 0) }
        } catch (_: Exception) { IDENTITY }
    }
}

/**
 * Rujukan sel di dalam rumus, dengan tata bahasa rumus Excel lengkap: A1, $A$1, rentang, kolom/baris utuh (A:A, 5:7),
 * lembar lain ('Nama Lembar'!A1), buku kerja lain ([1]Data!A1), dan rujukan tabel (Tabel[Kolom]). Teks di antara tanda
 * kutip, nama fungsi (LOG10), dan nama buatan sendiri tidak disentuh. Rujukan yang hilang menjadi #REF! seperti Excel.
 */
object FormulaRefs {
    const val MAX_ROWS = 1_048_576
    const val MAX_COLS = 16_384

    /** [col] < 0 = rujukan baris utuh (5:7); [row] < 0 = kolom utuh (A:C). */
    class Ref(var colAbs: Boolean, var col: Int, var rowAbs: Boolean, var row: Int) {
        override fun toString() = (if (col >= 0) (if (colAbs) "$" else "") + CellRange.colName(col) else "") + (if (row >= 0) (if (rowAbs) "$" else "") + (row + 1) else "")
        fun copy() = Ref(colAbs, col, rowAbs, row)
    }

    /** Awalan lembar: [raw] apa adanya termasuk "!"; [last] = lembar terakhir pada rujukan 3-D (Jan:Mar!A1). */
    class Prefix(val raw: String, val sheet: String, val last: String?, val external: Boolean)

    /** Pengubah: null = biarkan apa adanya. */
    interface Visitor {
        fun ref(p: Prefix?, a: Ref, b: Ref?): String? = null
        /** Nama / #REF! yang berawalan lembar. */
        fun name(p: Prefix, name: String): String? = null
        /** Tabel[…]; [spec] termasuk kurung sikunya. [name] kosong = tabel tempat rumusnya berada ("[Jumlah]"). */
        fun table(name: String, spec: String): String? = null
        fun func(name: String): String? = null
        /** Nama tanpa awalan (nama buatan sendiri, TRUE/FALSE). */
        fun word(name: String): String? = null
    }

    private val CELL = Regex("(\\$?)([A-Za-z]{1,3})(\\$?)([0-9]{1,7})")
    private val COLS = Regex("(\\$?)([A-Za-z]{1,3}):(\\$?)([A-Za-z]{1,3})")
    private val ROWS = Regex("(\\$?)([0-9]{1,7}):(\\$?)([0-9]{1,7})")
    private val ERR = Regex("#(REF!|DIV/0!|VALUE!|NAME\\?|N/A|NUM!|NULL!|SPILL!|CALC!|FIELD!|BLOCKED!|CONNECT!|UNKNOWN!|BUSY!|GETTING_DATA)", RegexOption.IGNORE_CASE)

    fun colIndex(letters: String): Int { var n = 0; for (ch in letters) n = n * 26 + (ch.uppercaseChar() - 'A' + 1); return n - 1 }

    private fun word(c: Char) = c.isLetterOrDigit() || c == '_' || c == '.' || c == '\\' || c == '?'
    private fun stop(f: String, i: Int) = i >= f.length || !(word(f[i]) || f[i] == '(' || f[i] == '!' || f[i] == '[' || f[i] == '$')

    private fun cell(m: MatchResult): Ref? {
        val c = colIndex(m.groupValues[2]); val r = (m.groupValues[4].toIntOrNull() ?: return null) - 1
        return if (c !in 0 until MAX_COLS || r !in 0 until MAX_ROWS) null else Ref(m.groupValues[1] == "$", c, m.groupValues[3] == "$", r)
    }

    /** Akhir kelompok kurung siku yang dibuka di [i] (bersarang; ' = karakter berikutnya apa adanya). */
    private fun bracket(f: String, i: Int): Int {
        var d = 0; var k = i
        while (k < f.length) { when (f[k]) { '\'' -> k++; '[' -> d++; ']' -> { d--; if (d == 0) return k + 1 } }; k++ }
        return f.length
    }

    fun rewrite(f: String, v: Visitor): String {
        val sb = StringBuilder(f.length + 16)
        var i = 0
        var pre: Prefix? = null
        while (i < f.length) {
            val ch = f[i]
            val p = pre; pre = null
            if (ch == '"') {
                var k = i + 1
                while (k < f.length) { if (f[k] == '"') { if (k + 1 < f.length && f[k + 1] == '"') { k += 2; continue }; break }; k++ }
                k = minOf(k + 1, f.length); if (p != null) sb.append(p.raw); sb.append(f, i, k); i = k; continue
            }
            if (ch == '\'' && p == null) {
                var k = i + 1; val nm = StringBuilder()
                while (k < f.length) { if (f[k] == '\'') { if (k + 1 < f.length && f[k + 1] == '\'') { nm.append('\''); k += 2; continue }; break }; nm.append(f[k]); k++ }
                k = minOf(k + 1, f.length)
                if (k < f.length && f[k] == '!') {
                    val n = nm.toString(); val ext = n.contains('['); val c = if (ext) -1 else n.indexOf(':')
                    pre = Prefix(f.substring(i, k + 1), if (c > 0) n.substring(0, c) else n, if (c > 0) n.substring(c + 1) else null, ext)
                    i = k + 1; continue
                }
                sb.append(f, i, k); i = k; continue
            }
            if (ch == '{') {   // tetapan larik {1,2;3}: tidak pernah berisi rujukan
                var k = i; var q = false
                while (k < f.length) { if (f[k] == '"') q = !q; k++; if (!q && f[k - 1] == '}') break }
                sb.append(f, i, k); i = k; continue
            }
            if (ch == '#') {
                val m = ERR.matchAt(f, i)
                if (m != null) { val t = m.value; sb.append(if (p != null) v.name(p, t) ?: (p.raw + t) else t); i += t.length; continue }
                sb.append(ch); i++; continue
            }
            if (ch == '[' && p == null) {
                val k = bracket(f, i)
                // [1]Lembar!A1 — buku kerja lain
                var j = k; while (j < f.length && word(f[j])) j++
                if (j < f.length && f[j] == '!') { pre = Prefix(f.substring(i, j + 1), f.substring(k, j), null, true); i = j + 1; continue }
                val spec = f.substring(i, k); sb.append(v.table("", spec) ?: spec); i = k; continue
            }
            val before = if (i > 0) f[i - 1] else ' '
            val fresh = p != null || !(word(before) || before == '$')
            if (fresh && (ch == '$' || ch.isDigit())) {
                val m = ROWS.matchAt(f, i)
                if (m != null && stop(f, m.range.last + 1)) {
                    val a = m.groupValues[2].toInt() - 1; val b = m.groupValues[4].toInt() - 1
                    if (a in 0 until MAX_ROWS && b in 0 until MAX_ROWS) {
                        sb.append(v.ref(p, Ref(false, -1, m.groupValues[1] == "$", a), Ref(false, -1, m.groupValues[3] == "$", b)) ?: ((p?.raw ?: "") + m.value))
                        i = m.range.last + 1; continue
                    }
                }
            }
            if (fresh && (ch == '$' || ch == '_' || ch == '\\' || ch.isLetter())) {
                val m = CELL.matchAt(f, i)
                if (m != null && stop(f, m.range.last + 1)) {
                    val a = cell(m)
                    if (a != null) {
                        var end = m.range.last + 1; var b: Ref? = null
                        if (end < f.length && f[end] == ':') CELL.matchAt(f, end + 1)?.let { m2 -> if (stop(f, m2.range.last + 1)) { b = cell(m2); if (b != null) end = m2.range.last + 1 } }
                        sb.append(v.ref(p, a, b) ?: ((p?.raw ?: "") + f.substring(i, end)))
                        i = end; continue
                    }
                }
                val c = COLS.matchAt(f, i)
                if (c != null && stop(f, c.range.last + 1)) {
                    val a = colIndex(c.groupValues[2]); val b = colIndex(c.groupValues[4])
                    if (a in 0 until MAX_COLS && b in 0 until MAX_COLS) {
                        sb.append(v.ref(p, Ref(c.groupValues[1] == "$", a, false, -1), Ref(c.groupValues[3] == "$", b, false, -1)) ?: ((p?.raw ?: "") + c.value))
                        i = c.range.last + 1; continue
                    }
                }
                var j = i; if (ch == '$') j++
                while (j < f.length && word(f[j])) j++
                if (j == i) j++
                val w = f.substring(i, j)
                if (p == null && j < f.length && f[j] == '!') { pre = Prefix(f.substring(i, j + 1), w, null, false); i = j + 1; continue }
                if (p == null && j < f.length && f[j] == ':') {   // Jan:Mar!A1
                    var k = j + 1; while (k < f.length && word(f[k])) k++
                    if (k > j + 1 && k < f.length && f[k] == '!') { pre = Prefix(f.substring(i, k + 1), w, f.substring(j + 1, k), false); i = k + 1; continue }
                }
                if (j < f.length && f[j] == '[') {
                    val k = bracket(f, j); val spec = f.substring(j, k)
                    sb.append(v.table(w, spec)?.let { it } ?: ((p?.raw ?: "") + w + spec)); i = k; continue
                }
                if (p != null) sb.append(v.name(p, w) ?: (p.raw + w))
                else if (j < f.length && f[j] == '(') sb.append(v.func(w) ?: w)
                else sb.append(v.word(w) ?: w)
                i = j; continue
            }
            if (p != null) sb.append(p.raw)
            if (ch.isDigit()) { var j = i; while (j < f.length && (f[j].isDigit() || f[j] == '.')) j++; sb.append(f, i, j); i = j; continue }
            sb.append(ch); i++
        }
        pre?.let { sb.append(it.raw) }
        return sb.toString()
    }

    /** Salin/pindah rumus sejauh (dr, dc): bagian relatif ikut bergeser, bagian $ tetap. */
    fun shift(f: String, dr: Int, dc: Int): String {
        if ((dr == 0 && dc == 0) || !f.startsWith("=")) return f
        return "=" + shiftBody(f.substring(1), dr, dc)
    }

    /** [shift] untuk rumus tanpa "=" (bentuk berkas). */
    fun shiftBody(f: String, dr: Int, dc: Int): String {
        if (dr == 0 && dc == 0) return f
        fun mv(x: Ref): Boolean {
            if (x.row >= 0) { if (!x.rowAbs) x.row += dr; if (x.row !in 0 until MAX_ROWS) return false }
            if (x.col >= 0) { if (!x.colAbs) x.col += dc; if (x.col !in 0 until MAX_COLS) return false }
            return true
        }
        return rewrite(f, object : Visitor {
            override fun ref(p: Prefix?, a: Ref, b: Ref?): String {
                val pr = p?.raw ?: ""
                return if (!mv(a) || (b != null && !mv(b))) "$pr#REF!" else if (b == null) "$pr$a" else "$pr$a:$b"
            }
        })
    }

    /** [shiftBody] yang berputar di tepi lembar, seperti rujukan relatif di format bersyarat Excel (di atas baris 1 = baris terakhir). */
    fun slide(f: String, dr: Int, dc: Int): String {
        if (dr == 0 && dc == 0) return f
        fun mv(x: Ref) { if (x.row >= 0 && !x.rowAbs) x.row = Math.floorMod(x.row + dr, MAX_ROWS); if (x.col >= 0 && !x.colAbs) x.col = Math.floorMod(x.col + dc, MAX_COLS) }
        return rewrite(f, object : Visitor { override fun ref(p: Prefix?, a: Ref, b: Ref?): String { mv(a); b?.let { mv(it) }; return (p?.raw ?: "") + if (b == null) "$a" else "$a:$b" } })
    }

    /**
     * Baris ([rows] = true) atau kolom disisipkan ([n] > 0) / dihapus ([n] < 0) di [at] pada lembar [sheet]: semua
     * rujukan (juga yang $) ke indeks ≥ [at] ikut bergeser; rentang menyusut/memanjang; rujukan ke bagian yang dihapus
     * menjadi #REF!. [home] = rumus ini berada di lembar itu sendiri (rujukan tanpa awalan ikut).
     */
    fun structural(f: String, rows: Boolean, at: Int, n: Int, sheet: String? = null, home: Boolean = true): String {
        if (n == 0 || !f.startsWith("=")) return f
        val m = if (n > 0) LineMap.IDENTITY.insert(at, n) else LineMap.IDENTITY.delete(at, -n)
        val r = if (rows) m else LineMap.IDENTITY; val c = if (rows) LineMap.IDENTITY else m
        return "=" + rewrite(f.substring(1), object : Visitor {
            override fun ref(p: Prefix?, a: Ref, b: Ref?): String? {
                val mine = if (p == null) home else !p.external && p.last == null && sheet != null && p.sheet.equals(sheet, true)
                return if (!mine) null else (p?.raw ?: "") + moved(a, b, r, c)
            }
        })
    }

    /** Rujukan [a]:[b] di keadaan sekarang menurut peta baris & kolom. */
    fun moved(a: Ref, b: Ref?, rows: LineMap, cols: LineMap): String {
        if (b == null) {
            if (a.row >= 0) a.row = rows.toNew(a.row); if (a.col >= 0) a.col = cols.toNew(a.col)
            return if (a.row !in 0 until MAX_ROWS || a.col !in 0 until MAX_COLS) "#REF!" else a.toString()
        }
        if (a.row >= 0 && b.row >= 0) {
            val r = rows.range(minOf(a.row, b.row), maxOf(a.row, b.row), MAX_ROWS) ?: return "#REF!"
            if (a.row <= b.row) { a.row = r[0]; b.row = r[1] } else { b.row = r[0]; a.row = r[1] }
        }
        if (a.col >= 0 && b.col >= 0) {
            val c = cols.range(minOf(a.col, b.col), maxOf(a.col, b.col), MAX_COLS) ?: return "#REF!"
            if (a.col <= b.col) { a.col = c[0]; b.col = c[1] } else { b.col = c[0]; a.col = c[1] }
        }
        return "$a:$b"
    }

    /** Lembar [old] berganti nama; [new] null = lembar dihapus. */
    fun renamed(f: String, old: String, new: String?): String {
        if (!f.contains(old, true) && !f.contains(old.replace("'", "''"), true)) return f
        fun fix(p: Prefix, rest: String): String? {
            if (p.external) return null
            val a = p.sheet.equals(old, true); val z = p.last?.equals(old, true) == true
            if (!a && !z) return null
            if (new == null) return "#REF!"
            return prefix(if (a) new else p.sheet, if (p.last == null) null else if (z) new else p.last) + rest
        }
        return rewrite(f, object : Visitor {
            override fun ref(p: Prefix?, a: Ref, b: Ref?): String? = p?.let { fix(it, if (b == null) "$a" else "$a:$b") }
            override fun name(p: Prefix, name: String): String? = fix(p, name)
        })
    }

    private val PLAIN = Regex("[\\p{L}_][\\p{L}\\p{N}_.]*")
    private val LIKE_REF = Regex("(?i)[A-Z]{1,3}[0-9]+|R[0-9]*C?[0-9]*|C[0-9]*|TRUE|FALSE")

    /** Awalan lembar siap pakai, dikutip hanya bila perlu ("Data!" / "'Data 1'!"). */
    fun prefix(sheet: String, last: String? = null): String {
        val plain = { s: String -> PLAIN.matches(s) && !LIKE_REF.matches(s) }
        val body = if (last == null) sheet else "$sheet:$last"
        return if (plain(sheet) && (last == null || plain(last))) "$body!" else "'" + body.replace("'", "''") + "'!"
    }
}

/**
 * Nama fungsi di dalam BERKAS berbeda dari yang diketik: fungsi baru Excel disimpan berawalan ("_xlfn.XLOOKUP"). Tanpa
 * awalan itu Excel menampilkan #NAME? saat berkas dibuka. Di layar awalannya disembunyikan.
 */
object FxNames {
    private const val WS = "_xlfn._xlws."
    private const val FN = "_xlfn."
    private val XLWS = setOf("FILTER", "SORT", "PY")
    private val XLFN = ("ACOT ACOTH AGGREGATE ARABIC BASE BETA.DIST BETA.INV BINOM.DIST BINOM.DIST.RANGE BINOM.INV BITAND BITLSHIFT BITOR BITRSHIFT " +
        "BITXOR BYCOL BYROW CEILING.MATH CEILING.PRECISE CHISQ.DIST CHISQ.DIST.RT CHISQ.INV CHISQ.INV.RT CHISQ.TEST CHOOSECOLS CHOOSEROWS COMBINA " +
        "CONCAT CONFIDENCE.NORM CONFIDENCE.T COT COTH COVARIANCE.P COVARIANCE.S CSC CSCH DAYS DECIMAL DROP ERF.PRECISE ERFC.PRECISE EXPAND EXPON.DIST " +
        "F.DIST F.DIST.RT F.INV F.INV.RT F.TEST FIELDVALUE FILTERXML FLOOR.MATH FLOOR.PRECISE FORECAST.ETS FORECAST.ETS.CONFINT FORECAST.ETS.SEASONALITY " +
        "FORECAST.ETS.STAT FORECAST.LINEAR FORMULATEXT GAMMA GAMMA.DIST GAMMA.INV GAMMALN.PRECISE GAUSS GROUPBY HSTACK HYPGEOM.DIST IFNA IFS IMAGE " +
        "IMCOSH IMCOT IMCSC IMCSCH IMSEC IMSECH IMSINH IMTAN ISFORMULA ISOMITTED ISOWEEKNUM LAMBDA LET LOGNORM.DIST LOGNORM.INV MAKEARRAY MAP MAXIFS " +
        "MINIFS MODE.MULT MODE.SNGL MUNIT NEGBINOM.DIST NORM.DIST NORM.INV NORM.S.DIST NORM.S.INV NUMBERVALUE PDURATION PERCENTILE.EXC PERCENTILE.INC " +
        "PERCENTOF PERCENTRANK.EXC PERCENTRANK.INC PERMUTATIONA PHI PIVOTBY POISSON.DIST QUARTILE.EXC QUARTILE.INC RANDARRAY RANK.AVG RANK.EQ REDUCE " +
        "REGEXEXTRACT REGEXREPLACE REGEXTEST RRI SCAN SEC SECH SEQUENCE SHEET SHEETS SKEW.P SORTBY STDEV.P STDEV.S SWITCH T.DIST T.DIST.2T T.DIST.RT " +
        "T.INV T.INV.2T T.TEST TAKE TEXTAFTER TEXTBEFORE TEXTJOIN TEXTSPLIT TOCOL TOROW TRIMRANGE UNICHAR UNICODE UNIQUE VALUETOTEXT ARRAYTOTEXT VAR.P " +
        "VAR.S VSTACK WEBSERVICE WEIBULL.DIST WRAPCOLS WRAPROWS XLOOKUP XMATCH XOR Z.TEST").split(' ').toHashSet()

    private val CLASSIC = ("ABS ACCRINT ACCRINTM ACOS ACOSH ADDRESS AMORDEGRC AMORLINC AND AREAS ASC ASIN ASINH ATAN ATAN2 ATANH AVEDEV AVERAGE AVERAGEA AVERAGEIF " +
        "AVERAGEIFS BAHTTEXT BESSELI BESSELJ BESSELK BESSELY BETADIST BETAINV BIN2DEC BIN2HEX BIN2OCT BINOMDIST CEILING CELL CHAR CHIDIST CHIINV CHITEST CHOOSE " +
        "CLEAN CODE COLUMN COLUMNS COMBIN COMPLEX CONCATENATE CONFIDENCE CONVERT CORREL COS COSH COUNT COUNTA COUNTBLANK COUNTIF COUNTIFS COUPDAYBS COUPDAYS " +
        "COUPDAYSNC COUPNCD COUPNUM COUPPCD COVAR CRITBINOM CUBEKPIMEMBER CUBEMEMBER CUBEMEMBERPROPERTY CUBERANKEDMEMBER CUBESET CUBESETCOUNT CUBEVALUE CUMIPMT " +
        "CUMPRINC DATE DATEDIF DATEVALUE DAVERAGE DAY DAYS360 DB DCOUNT DCOUNTA DDB DEC2BIN DEC2HEX DEC2OCT DEGREES DELTA DEVSQ DGET DISC DMAX DMIN DOLLAR " +
        "DOLLARDE DOLLARFR DPRODUCT DSTDEV DSTDEVP DSUM DURATION DVAR DVARP EDATE EFFECT ENCODEURL EOMONTH ERF ERFC ERROR.TYPE EVEN EXACT EXP EXPONDIST FACT " +
        "FACTDOUBLE FALSE FDIST FIND FINDB FINV FISHER FISHERINV FIXED FLOOR FORECAST FREQUENCY FTEST FV FVSCHEDULE GAMMADIST GAMMAINV GAMMALN GCD GEOMEAN GESTEP " +
        "GETPIVOTDATA GROWTH HARMEAN HEX2BIN HEX2DEC HEX2OCT HLOOKUP HOUR HYPERLINK HYPGEOMDIST IF IFERROR IMABS IMAGINARY IMARGUMENT IMCONJUGATE IMCOS IMDIV " +
        "IMEXP IMLN IMLOG10 IMLOG2 IMPOWER IMPRODUCT IMREAL IMSIN IMSQRT IMSUB IMSUM INDEX INDIRECT INFO INT INTERCEPT INTRATE IPMT IRR ISBLANK ISERR ISERROR " +
        "ISEVEN ISLOGICAL ISNA ISNONTEXT ISNUMBER ISODD ISPMT ISREF ISTEXT JIS KURT LARGE LCM LEFT LEFTB LEN LENB LINEST LN LOG LOG10 LOGEST LOGINV LOGNORMDIST " +
        "LOOKUP LOWER MATCH MAX MAXA MDETERM MDURATION MEDIAN MID MIDB MIN MINA MINUTE MINVERSE MIRR MMULT MOD MODE MONTH MROUND MULTINOMIAL N NA NEGBINOMDIST " +
        "NETWORKDAYS NETWORKDAYS.INTL NOMINAL NORMDIST NORMINV NORMSDIST NORMSINV NOT NOW NPER NPV OCT2BIN OCT2DEC OCT2HEX ODD ODDFPRICE ODDFYIELD ODDLPRICE " +
        "ODDLYIELD OFFSET OR PEARSON PERCENTILE PERCENTRANK PERMUT PHONETIC PI PMT POISSON POWER PPMT PRICE PRICEDISC PRICEMAT PROB PRODUCT PROPER PV QUARTILE " +
        "QUOTIENT RADIANS RAND RANDBETWEEN RANK RATE RECEIVED REPLACE REPLACEB REPT RIGHT RIGHTB ROMAN ROUND ROUNDDOWN ROUNDUP ROW ROWS RSQ RTD SEARCH SEARCHB " +
        "SECOND SERIESSUM SIGN SIN SINH SKEW SLN SLOPE SMALL SQRT SQRTPI STANDARDIZE STDEV STDEVA STDEVP STDEVPA STEYX SUBSTITUTE SUBTOTAL SUM SUMIF SUMIFS " +
        "SUMPRODUCT SUMSQ SUMX2MY2 SUMX2PY2 SUMXMY2 SYD T TAN TANH TBILLEQ TBILLPRICE TBILLYIELD TDIST TEXT TIME TIMEVALUE TINV TODAY TRANSPOSE TREND TRIM " +
        "TRIMMEAN TRUE TRUNC TTEST TYPE UPPER VALUE VAR VARA VARP VARPA VDB VLOOKUP WEEKDAY WEEKNUM WEIBULL WORKDAY WORKDAY.INTL XIRR XNPV YEAR YEARFRAC YIELD " +
        "YIELDDISC YIELDMAT ZTEST").split(' ').toHashSet()

    /** Fungsi Excel sungguhan (walau belum dihitung di Depup) — bukan salah ketik. */
    fun known(name: String): Boolean { val u = name.uppercase(); return u in CLASSIC || u in XLFN || u in XLWS || u.startsWith("_XL") }

    private const val PM = "_xlpm."

    /** Rumus berkas → yang ditampilkan & disunting. */
    fun toShow(f: String): String = if (!f.contains("_xl", true)) f else single(FormulaRefs.rewrite(f, object : FormulaRefs.Visitor {
        override fun func(name: String): String? {
            val u = name.uppercase()
            return when {
                u.startsWith("_XLFN._XLWS.") && u.substring(12) in XLWS -> name.substring(12)
                u.startsWith("_XLFN.") && u.substring(6) in XLFN -> name.substring(6)
                u.startsWith("_XLPM.") -> name.substring(6)
                else -> null
            }
        }
        override fun word(name: String) = if (name.startsWith(PM, true)) name.substring(6) else null
    }))

    /** _xlfn.SINGLE(A1:A9) → @A1:A9. */
    private fun single(f: String): String {
        val k = "_xlfn.SINGLE("; var s = f
        while (true) {
            val a = s.indexOf(k, ignoreCase = true); if (a < 0) return s
            var d = 1; var q = false; var i = a + k.length
            while (i < s.length) { val c = s[i]; if (c == '"') q = !q else if (!q) { if (c == '(') d++ else if (c == ')' && --d == 0) break }; i++ }
            if (i >= s.length) return s
            val x = s.substring(a + k.length, i); val simple = x.none { it in "+-*/^&=<>%, " }
            s = s.substring(0, a) + "@" + (if (simple) x else "($x)") + s.substring(i + 1)
        }
    }

    /**
     * Isi sel (diawali "=") untuk rumus berkas [f]. Rumus biasa memakai kebiasaan lama Excel (rentang di tempat satu nilai =
     * sel yang sebaris), jadi tandanya "@" ditampilkan; rumus larik apa adanya.
     */
    fun cell(f: String, array: Boolean): String = ("=" + toShow(f)).let { if (array) it else FxShape.modern(it) }

    /**
     * Rumus yang disunting (tanpa "=") → bentuk berkas: huruf besar, awalan fungsi baru, AVG → AVERAGE, dan kebiasaan
     * Excel Indonesia (pemisah argumen ";", koma desimal) → bentuk baku. [array] = ditulis sebagai rumus larik.
     */
    fun toFile(f: String, array: Boolean = false): String {
        val t = tidy(f); val own = FxShape.locals(t).filterTo(HashSet()) { !it.startsWith(PM) }
        return FormulaRefs.rewrite(FxShape.plain(t, array), object : FormulaRefs.Visitor {
            override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?) = (p?.raw ?: "") + if (b == null) "$a" else "$a:$b"
            override fun word(name: String) = name.uppercase().let { if (it == "TRUE" || it == "FALSE") it else if (own.isNotEmpty() && name.lowercase() in own) PM + name else null }
            override fun func(name: String): String {
                val u = name.uppercase()
                return when { own.isNotEmpty() && name.lowercase() in own -> PM + name; u in XLWS -> WS + u; u in XLFN -> FN + u; u == "AVG" -> "AVERAGE"; u.startsWith("_XL") -> name; else -> u }
            }
        })
    }

    /** Ketikan → rumus baku yang enak dibaca: huruf besar, tanpa awalan berkas. Dipakai saat ketikan selesai. */
    fun neat(f: String): String = FormulaRefs.rewrite(tidy(f), object : FormulaRefs.Visitor {
        override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?) = (p?.raw ?: "") + if (b == null) "$a" else "$a:$b"
        override fun word(name: String) = name.uppercase().takeIf { it == "TRUE" || it == "FALSE" }
        override fun func(name: String) = name.uppercase().takeIf { FxLib.of(it) != null || known(it) }
    })

    /**
     * Pemisah argumen ";" → "," dan koma desimal → titik. Koma di antara dua angka adalah desimal bila rumusnya memakai ";"
     * sebagai pemisah, atau bila letaknya di luar tanda kurung fungsi ("=A1*1,5").
     */
    fun tidy(f0: String): String {
        val f = f0.trim()
        if (f.indexOf(';') < 0 && f.indexOf(',') < 0) return f
        val sb = StringBuilder(f); var q = false; var name = false; var br = 0; var curly = 0; val fn = ArrayList<Boolean>(); var semi = false; val commas = ArrayList<Int>()
        for (i in f.indices) {
            val c = f[i]
            if (c == '"' && !name) { q = !q; continue }
            if (q) continue
            if (c == '\'' && br == 0) { name = !name; continue }
            if (name) continue
            when (c) {
                '[' -> br++; ']' -> br--
                '{' -> curly++; '}' -> curly--
                '(' -> fn.add(i > 0 && (f[i - 1].isLetterOrDigit() || f[i - 1] == '.' || f[i - 1] == '_'))
                ')' -> fn.removeLastOrNull()
                ';' -> if (br == 0 && curly == 0) { semi = true; sb.setCharAt(i, ',') }
                ',' -> if (br == 0 && curly == 0 && number(f, i)) commas.add(if (fn.lastOrNull() == true) i else -1 - i)
            }
        }
        for (k in commas) if (k < 0) sb.setCharAt(-1 - k, '.') else if (semi) sb.setCharAt(k, '.')
        return sb.toString()
    }
    /** Koma di [i] diapit angka, dan angka di depannya bukan nomor baris sebuah sel ("A1,5"). */
    private fun number(f: String, i: Int): Boolean {
        if (i == 0 || i + 1 >= f.length || f[i - 1] !in '0'..'9' || f[i + 1] !in '0'..'9') return false
        var k = i - 1; while (k >= 0 && f[k] in '0'..'9') k--
        return k < 0 || !(f[k].isLetter() || f[k] == '$' || f[k] == ':' || f[k] == '.' || f[k] == '_')
    }
}

/**
 * Tata bahasa rumus Excel (hanya bentuk, bukan nilai). Rumus yang salah bentuk ("=SUM(A1:A3", "=A1+*2") tidak boleh
 * ditulis sebagai rumus: Excel menolak seluruh berkas dan menawarkan "perbaikan". Isinya ditulis sebagai teks.
 */
object FxSyntax {
    fun valid(f: String): Boolean = f.length in 1..8192 && try { P(f).all() } catch (_: StackOverflowError) { false }

    private class P(val f: String) {
        var i = 0
        fun ws(): Boolean { val a = i; while (i < f.length && f[i].isWhitespace()) i++; return i > a }
        fun all(): Boolean { if (!expr()) return false; ws(); return i == f.length }
        fun word(c: Char) = c.isLetterOrDigit() || c == '_' || c == '.' || c == '\\' || c == '?'

        fun expr(): Boolean {
            while (true) {
                ws()
                while (i < f.length && (f[i] == '+' || f[i] == '-' || f[i] == '@')) { i++; ws() }
                if (!operand()) return false
                while (true) { val a = i; ws(); if (i < f.length && (f[i] == '%' || (f[i] == '#' && a == i))) i++ else { i = a; break } }
                val gap = ws()
                if (i >= f.length) return true
                val c = f[i]
                when {
                    c == '<' -> { i++; if (i < f.length && (f[i] == '>' || f[i] == '=')) i++ }
                    c == '>' -> { i++; if (i < f.length && f[i] == '=') i++ }
                    c in "+-*/^&=:" -> i++
                    gap && (word(c) || c == '$' || c == '\'' || c == '(' || c == '[') -> {}     // irisan rentang: A1:B2 B1:C3
                    else -> return true
                }
            }
        }

        fun operand(): Boolean {
            if (i >= f.length) return false
            when (f[i]) {
                '"' -> { i++; while (i < f.length) { if (f[i] == '"') { if (i + 1 < f.length && f[i + 1] == '"') { i += 2; continue }; i++; return true }; i++ }; return false }
                '(' -> { i++; do { if (!expr()) return false; ws() } while (eat(',')); return eat(')') }
                '{' -> { var q = false; val a = i; while (i < f.length) { if (f[i] == '"') q = !q; i++; if (!q && f[i - 1] == '}') return i - a > 2 }; return false }
                '#' -> { val a = i; i++; while (i < f.length && (f[i].isLetterOrDigit() || f[i] in "/_")) i++; if (i < f.length && f[i] in "!?") i++; return i > a + 1 }
                '\'' -> { i++; while (i < f.length) { if (f[i] == '\'') { if (i + 1 < f.length && f[i + 1] == '\'') { i += 2; continue }; break }; i++ }; i++; return eat('!') && operand() }
                '[' -> { if (!brackets()) return false; val a = i; while (i < f.length && word(f[i])) i++; return if (eat('!')) operand() else i == a }
            }
            if (f[i].isDigit() || f[i] == '.') {
                val a = i
                while (i < f.length && (f[i].isDigit() || f[i] == '.')) i++
                if (i < f.length && (f[i] == 'E' || f[i] == 'e')) { i++; if (i < f.length && f[i] in "+-") i++; val d = i; while (i < f.length && f[i].isDigit()) i++; if (i == d) return false }
                return f.substring(a, i).let { t -> t.count { it == '.' } <= 1 && t.any { it.isDigit() } } && (i >= f.length || !(f[i].isLetter() || f[i] == '('))
            }
            if (!(f[i].isLetter() || f[i] in "_\\$")) return false
            val a = i
            while (i < f.length && (word(f[i]) || f[i] == '$')) i++
            if (i < f.length && f[i] == ':') {   // Jan:Mar!A1
                var k = i + 1; while (k < f.length && word(f[k])) k++
                if (k < f.length && f[k] == '!') { i = k + 1; return operand() }
            }
            if (eat('!')) return i < f.length && f[i] != '(' && operand()
            if (i < f.length && f[i] == '(') {
                if (f[a] == '$') return false
                // banyak argumennya harus cocok: "=VLOOKUP(A1)" di berkas membuat Excel menawarkan perbaikan
                val fn = FxLib.of(f.substring(a, i).uppercase().removePrefix("_XLFN.").removePrefix("_XLWS."))
                i++; ws()
                if (eat(')')) return tail(fn == null || fn.min == 0)
                var n = 1
                while (true) {
                    ws()
                    if (i < f.length && (f[i] == ',' || f[i] == ')')) {} else if (!expr()) return false
                    ws(); if (eat(',')) { n++; continue }
                    return eat(')') && tail(fn == null || n in fn.min..fn.max)
                }
            }
            if (i < f.length && f[i] == '[') return brackets()
            return true
        }

        /** Hasil fungsi yang langsung dipanggil: LAMBDA(x,x*2)(5). */
        fun tail(ok: Boolean): Boolean {
            if (!ok) return false
            while (i < f.length && f[i] == '(') { i++; ws(); if (eat(')')) continue; while (true) { ws(); if (!expr()) return false; ws(); if (eat(',')) continue; if (!eat(')')) return false; break } }
            return true
        }

        fun brackets(): Boolean {
            var d = 0
            while (i < f.length) { when (f[i]) { '\'' -> i++; '[' -> d++; ']' -> { d--; if (d == 0) { i++; return true } } }; i++ }
            return false
        }
        fun eat(c: Char): Boolean { if (i < f.length && f[i] == c) { i++; return true }; return false }
    }
}

/**
 * Angka dari teks sel bergaya Indonesia maupun internasional — satu aturan untuk editor, mesin rumus, dan penyimpanan
 * (dulu tiga aturan berbeda: "3.14159" tampil benar tapi tersimpan 314159).
 *
 * - "1.500" / "1,500" = seribu lima ratus (pemisah tunggal + tepat 3 angka); selain itu pemisah tunggal = desimal.
 * - Pemisah ribuan harus berkelompok 3 angka: "12.05.2024", "192.168.1.1" tetap teks.
 * - Berawalan nol ("0812…") dan lebih dari 15 angka (NIK, nomor rekening) tetap teks: sebagai angka digitnya rusak.
 */
object SheetNumber {
    private val EXP = Regex("[+-]?[0-9](\\.[0-9]+)?E[+-][0-9]{1,3}")
    private val MONEY = Regex("(?i)^(?:rp\\.?|idr|us\\$|\\$|€)\\s*|\\s*(?:rp|idr|\\$|€)$")

    fun parse(raw: String, currency: String = ""): Double? {
        if (raw.isEmpty() || raw.length > 400) return null
        // kebanyakan sel: angka polos, langsung dihitung
        var v = 0L; var i = 0; while (i < raw.length && raw[i] in '0'..'9') { if (i < 16) v = v * 10 + (raw[i] - '0'); i++ }
        if (i == raw.length) return if (i > 15 || i > 1 && raw[0] == '0') null else v.toDouble()
        var s = raw.trim { it <= ' ' || it == '\u00A0' || it == '\u202F' }
        if (s.isEmpty() || s.none { it in '0'..'9' }) return null
        if ('E' in s && EXP.matches(s)) return s.toDoubleOrNull()?.takeIf { it.isFinite() }
        var neg = false; var signed = false
        fun sign() { if (!signed && s.isNotEmpty() && (s[0] == '-' || s[0] == '+')) { neg = s[0] == '-'; signed = true; s = s.substring(1).trimStart() } }
        sign()
        if (s.isNotEmpty() && s[0] !in '0'..'9' || s.isNotEmpty() && s.last() !in '0'..'9') {
            if (currency.isNotEmpty() && s.startsWith(currency, true)) s = s.substring(currency.length).trimStart('.', ' ', '\u00A0')
            if (s.isNotEmpty() && (s[0] in "rRiIuU$€" || s.last() in "pPrR$€")) s = MONEY.replace(s, "")
            s = s.trim { it <= ' ' || it == '\u00A0' }.removeSuffix(",-").removeSuffix(".-")   // "Rp 15.000,-"
            sign()
        }
        val d = body(s) ?: return null
        return if (neg) -d else d
    }

    private fun body(s: String): Double? {
        var dots = 0; var commas = 0; var gaps = 0; var digits = 0
        for (c in s) when (c) {
            '.' -> dots++; ',' -> commas++; ' ', '\u00A0', '\u202F' -> gaps++
            in '0'..'9' -> digits++
            else -> return null
        }
        if (digits == 0) return null
        if (dots + commas + gaps == 0) {
            if (s.length > 1 && s[0] == '0') return null
            return if (digits > 15) null else s.toDoubleOrNull()
        }
        val lastDot = s.lastIndexOf('.'); val lastComma = s.lastIndexOf(',')
        // pemisah desimal: yang paling akhir bila keduanya ada; yang tunggal bila bukan kelompok ribuan
        val dec: Int = when {
            dots > 0 && commas > 0 -> maxOf(lastDot, lastComma).also { if ((if (it == lastDot) dots else commas) != 1) return null }
            dots + commas == 1 -> {
                val at = maxOf(lastDot, lastComma); val after = s.length - at - 1
                if (gaps == 0 && after == 3 && at in 1..3 && s[0] != '0') -1 else at
            }
            else -> -1
        }
        val head = if (dec >= 0) s.substring(0, dec) else s
        val tail = if (dec >= 0) s.substring(dec + 1) else ""
        if (tail.any { it !in '0'..'9' }) return null
        val groups = head.split('.', ',', ' ', '\u00A0', '\u202F')
        if (groups.size > 1) {
            // satu jenis pemisah ribuan, tiap kelompok tepat 3 angka
            if (head.filter { it !in '0'..'9' }.toSet().size > 1 || groups[0].length !in 1..3 || groups.drop(1).any { it.length != 3 } || groups[0][0] == '0') return null
        } else if (head.length > 1 && head[0] == '0') return null
        val whole = groups.joinToString("")
        if (whole.length > 15) return null
        return (whole.ifEmpty { "0" } + "." + tail.ifEmpty { "0" }).toDoubleOrNull()
    }

    /**
     * Angka dari berkas → teks sel yang dibaca kembali persis sama. "1.234" (satu koma dua) akan terbaca seribu lebih,
     * jadi ditulis "1.2340"; angka lebih dari 15 digit memakai notasi E supaya tetap angka.
     */
    fun text(v: String): String {
        val t = v.trim(); val d = t.toDoubleOrNull() ?: return v
        if (!d.isFinite()) return v
        val b = try { java.math.BigDecimal(t) } catch (_: NumberFormatException) { return v }
        if (b.signum() == 0) return "0"
        val z = b.stripTrailingZeros()
        val plain = (if (z.scale() < 0) z.setScale(0) else z).toPlainString()
        val a = plain.trimStart('-')
        if (a.substringBefore('.').length > 15 || a.length > 24) {
            val u = z.unscaledValue().abs().toString(); val e = u.length - 1 - z.scale()
            return (if (z.signum() < 0) "-" else "") + u[0] + (if (u.length > 1) "." + u.substring(1) else "") + "E" + (if (e < 0) "-" else "+") + String.format(java.util.Locale.ROOT, "%02d", kotlin.math.abs(e))
        }
        val dot = a.indexOf('.')
        return if (dot in 1..3 && a.length - dot - 1 == 3 && a[0] != '0') plain + "0" else plain
    }

    /** Angka → bentuk berkas (titik desimal, tanpa kehilangan presisi; dulu 0,00000001 tersimpan 0). */
    fun file(v: Double): String {
        val a = kotlin.math.abs(v)
        if (v == Math.rint(v) && a < 1e15) return v.toLong().toString()
        return if (a in 1e-6..1e15) java.math.BigDecimal(v.toString()).toPlainString() else v.toString()   // "1.0E-8" sah untuk xsd:double
    }
}
