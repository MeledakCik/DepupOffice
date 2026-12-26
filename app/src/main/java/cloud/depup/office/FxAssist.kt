package cloud.depup.office

/**
 * Bantuan mengetik rumus, murni (tanpa Android): daftar fungsi berbahasa Indonesia, pembaca rumus yang belum selesai diketik
 * (fungsi & isian di kursor, rujukan yang diwarnai), penjelasan galat, dan tebakan format angka hasilnya.
 */

/** Satu fungsi di daftar bantuan. [dots] = isian yang boleh diulang berakhir di sini; -1 = tidak ada. */
class FxDoc(val name: String, val group: Char, val args: List<Arg>, private val dots: Int, val note: String, val sample: String) {
    class Arg(val label: String, val optional: Boolean) { override fun toString() = if (optional) "[$label]" else label }

    /** Banyaknya isian yang diulang bersama: SUMIFS berulang tiap (rentang syarat, syarat). */
    private val loop: Int = if (dots <= 0) 0 else { val n = tailNumber(args[dots - 1].label); var k = dots; while (k > 0 && args[k - 1].optional && tailNumber(args[k - 1].label) == n) k--; (dots - k).coerceAtLeast(1) }

    val min get() = args.count { !it.optional }
    val endless get() = dots >= 0

    /** Isian yang ditampilkan bila yang ke-[at] sedang diketik; null di daftar = "…". */
    fun shown(at: Int): List<Arg?> {
        if (dots < 0) return args
        val out = ArrayList<Arg?>(args.subList(0, dots))
        var more = if (at < dots) 0 else (at - dots) / loop + 1
        // yang sudah sangat banyak: cukup kelompok terakhirnya
        var skip = 0; if (more > 3) { skip = more - 2; more = 2; out.add(null) }
        for (g in 1..more) for (k in dots - loop until dots) out.add(args[k].let { a -> Arg(bump(a.label, g + skip), true) })
        out.add(null); out.addAll(args.subList(dots, args.size))
        return out
    }

    /** Letak isian ke-[at] di [shown]; -1 = kebanyakan isian. */
    fun index(at: Int): Int = when {
        dots < 0 -> if (at < args.size) at else -1
        at < dots -> at
        else -> { val g = (at - dots) / loop + 1; val k = (at - dots) % loop; if (g <= 3) at else dots + 1 + loop + k }
    }

    /** "SUMIF(rentang, syarat, [rentang jumlah])". */
    fun signature(at: Int = 0): String = name + "(" + shown(at).joinToString(", ") { it?.toString() ?: "…" } + ")"

    companion object {
        private fun tailNumber(s: String) = s.takeLastWhile { it in '0'..'9' }
        private fun bump(s: String, by: Int): String { val n = tailNumber(s); return if (n.isEmpty()) s else s.dropLast(n.length) + (n.toInt() + by) }

        /** Baris daftar: NAMA|kelompok|isian,[isian],…|keterangan|contoh. */
        fun of(line: String): FxDoc? {
            val p = line.split('|'); if (p.size < 4 || p[0].isEmpty() || p[1].length != 1) return null
            val raw = p[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val args = raw.filter { it != "…" }.map { if (it.startsWith("[")) Arg(it.removeSurrounding("[", "]"), true) else Arg(it, false) }
            return FxDoc(p[0], p[1][0], args, raw.indexOf("…"), p[3], p.getOrElse(4) { "" })
        }
    }
}

/** Semua fungsi yang bisa dihitung di sini, dengan keterangannya (assets/rumus.txt). */
object FxCatalog {
    const val FILE = "rumus.txt"
    val GROUPS = listOf('M' to "Matematika", 'S' to "Statistik", 'L' to "Logika", 'T' to "Teks", 'D' to "Tanggal & waktu", 'R' to "Cari & rujukan", 'A' to "Larik", 'K' to "Keuangan", 'I' to "Informasi", 'E' to "Teknik", 'B' to "Basis data", 'O' to "Versi lama")
    /** Yang paling sering dipakai, urut. */
    val POPULAR = listOf("SUM", "AVERAGE", "COUNT", "COUNTA", "MAX", "MIN", "IF", "IFS", "IFERROR", "SUMIF", "SUMIFS", "COUNTIF", "COUNTIFS", "AVERAGEIF", "VLOOKUP", "XLOOKUP", "INDEX", "MATCH",
        "FILTER", "SORT", "UNIQUE", "TODAY", "NOW", "DATE", "DATEDIF", "EDATE", "NETWORKDAYS", "ROUND", "ROUNDUP", "ROUNDDOWN", "SUBTOTAL", "SUMPRODUCT", "CONCAT", "TEXTJOIN", "LEFT", "RIGHT", "MID", "LEN", "TRIM", "UPPER", "PROPER", "TEXT", "RANK.EQ", "PMT", "AND", "OR")
    private val rank = POPULAR.withIndex().associate { it.value to it.index }

    @Volatile private var map: Map<String, FxDoc> = emptyMap()
    @Volatile var all: List<FxDoc> = emptyList(); private set
    val ready get() = all.isNotEmpty()

    @Synchronized fun load(text: String) {
        if (ready) return
        val l = text.lineSequence().mapNotNull { FxDoc.of(it.trim()) }.toList()
        map = l.associateBy { it.name }; all = l
    }
    fun of(name: String): FxDoc? = map[name.uppercase()]
    private fun order(d: FxDoc) = rank[d.name] ?: ((if (d.group == 'O') 2000 else 1000) + d.name.length)

    /** Saran saat nama fungsi diketik: yang berawalan sama; kalau tidak ada, yang keterangannya memuat kata itu ("jumlah" → SUM). */
    fun suggest(word: String, limit: Int = 16): List<FxDoc> {
        if (word.isEmpty()) return emptyList()
        val q = word.uppercase()
        val a = all.filter { it.name.startsWith(q) }.sortedWith(compareBy({ it.name != q }, { order(it) }, { it.name }))
        if (a.isNotEmpty() || q.length < 3) return a.take(limit)
        return search(word).take(limit)
    }

    /** Cari menurut nama atau keterangan; [word] boleh beberapa kata. Kosong = semua, yang sering dipakai di depan. */
    fun search(word: String, group: Char? = null): List<FxDoc> {
        val pool = if (group == null) all else all.filter { it.group == group }
        val w = word.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        if (w.isEmpty()) return pool.sortedWith(compareBy({ if (group == null) order(it) else 0 }, { it.name }))
        val q = w.joinToString("").uppercase()
        fun score(d: FxDoc): Int {
            if (d.name == q) return 0
            if (d.name.startsWith(q)) return 1
            if (w.size == 1 && d.name.contains(q)) return 2
            val note = d.note.lowercase()
            if (!w.all { k -> note.contains(k) || d.name.contains(k.uppercase()) || d.args.any { it.label.contains(k) } }) return -1
            return if (note.startsWith(w[0])) 3 else if (w.all { note.contains(it) }) 4 else 5
        }
        return pool.mapNotNull { d -> score(d).let { if (it < 0) null else d to it } }.sortedWith(compareBy({ it.second }, { order(it.first) }, { it.first.name })).map { it.first }
    }
}

/**
 * Bacaan satu kali atas rumus yang sedang diketik, boleh belum lengkap. [of] dengan [upTo] = letak kursor memberi keadaan
 * tepat di kursor: fungsi yang masih terbuka, isian ke berapa, dan kata yang sedang ditulis.
 */
class FxScan private constructor(private val f: String) {
    /** Rujukan sel di teks [from]..[to] (akhir tidak termasuk). [at] bisa sekolom/sebaris penuh. */
    class Ref(val from: Int, val to: Int, val sheet: String?, val at: CellRange) { val key = (sheet?.lowercase() ?: "") + "!" + at.top + "," + at.left + "," + at.bottom + "," + at.right }
    /** Nama rentang atau rujukan tabel ("Tabel1[Harga]"). */
    class Word(val from: Int, val to: Int, val text: String)
    /** Pemanggilan fungsi. [arg] = isian terakhir yang dibaca (dari 0); [close] = -1 bila belum ditutup. */
    class Call(val name: String, val from: Int, val open: Int) { var arg = 0; var close = -1; var empty = true; val count get() = if (empty && arg == 0) 0 else arg + 1 }

    val refs = ArrayList<Ref>(); val words = ArrayList<Word>(); val calls = ArrayList<Call>()
    /** Tanda kurung yang belum ditutup, dari luar ke dalam; null = kurung biasa atau larik. */
    private val stack = ArrayList<Call?>()
    /** Berakhir di dalam teks bertanda kutip. */
    var inText = false; private set
    /** Ada kurung tutup tanpa pasangan. */
    var extra = false; private set
    /** Kata yang berakhir tepat di ujung bacaan: awal hurufnya; -1 = tidak ada. */
    var tail = -1; private set

    /** Fungsi terdalam yang masih terbuka. */
    val call: Call? get() = stack.lastOrNull { it != null }
    val opened get() = stack.size
    /** Awalan nama yang sedang diketik ("SU"); "" = tidak sedang mengetik nama. */
    val prefix get() = if (tail >= 0) f.substring(tail) else ""

    private fun word(c: Char) = c.isLetterOrDigit() || c == '_' || c == '.' || c == '\\' || c == '?' || c == '$'
    private fun body() { stack.lastOrNull()?.empty = false }

    private fun run() {
        var i = if (f.startsWith("=")) 1 else 0
        while (i < f.length) {
            val c = f[i]; tail = -1
            when {
                c.isWhitespace() -> i++
                c == '"' -> { body(); i++; inText = true; while (i < f.length) { if (f[i] == '"') { if (i + 1 < f.length && f[i + 1] == '"') { i += 2; continue }; inText = false; i++; break }; i++ } }
                c == '\'' -> {
                    body(); val a = i; i++; val sb = StringBuilder(); var ok = false
                    while (i < f.length) { if (f[i] == '\'') { if (i + 1 < f.length && f[i + 1] == '\'') { sb.append('\''); i += 2; continue }; i++; ok = true; break }; sb.append(f[i]); i++ }
                    if (ok && i < f.length && f[i] == '!') i = after(a, sb.toString(), i + 1)
                }
                c == '(' || c == '{' -> { body(); stack.add(null); i++ }
                c == ')' || c == '}' -> { if (stack.isEmpty()) extra = true else stack.removeAt(stack.size - 1)?.close = i; i++ }
                c == ',' || c == ';' -> { stack.lastOrNull()?.let { it.arg++ }; i++ }
                c == '[' -> { body(); val a = i; i = bracket(i); words.add(Word(a, i, f.substring(a, i))) }
                c == '#' -> { body(); i++; if (i < f.length && f[i].isLetter()) { while (i < f.length && (f[i].isLetterOrDigit() || f[i] in "/_")) i++; if (i < f.length && f[i] in "!?") i++ } }
                word(c) -> {
                    body(); val a = i; while (i < f.length && word(f[i])) i++
                    val w = f.substring(a, i); val n = f.getOrNull(i)
                    if (n == '(' && w[0] != '$' && !w[0].isDigit()) { val k = Call(w, a, i); calls.add(k); stack.add(k); i++ }
                    else if (n == '!') i = after(a, w, i + 1)
                    else if (n == '[') { val b = bracket(i); words.add(Word(a, b, f.substring(a, b))); i = b }
                    else { val e = ref(a, a, null); if (e > 0) i = e else if (w[0].isLetter() || w[0] == '_') words.add(Word(a, i, w)); if (i == f.length && e <= 0 && w[0].isLetter() || i == f.length && e == i && w[0].isLetter() && ':' !in f.substring(a, e)) tail = a }
                }
                else -> { if (c !in "%@ ") body(); i++ }
            }
        }
    }

    /** Setelah "Lembar!": rujukan atau nama di lembar itu. */
    private fun after(from: Int, sheet: String, at: Int): Int {
        val e = ref(from, at, sheet); if (e > 0) return e
        var i = at; while (i < f.length && word(f[i])) i++
        if (i > at) words.add(Word(from, i, f.substring(from, i))); return i
    }
    private fun bracket(at: Int): Int { var d = 0; var i = at; while (i < f.length) { when (f[i]) { '\'' -> i++; '[' -> d++; ']' -> { d--; if (d == 0) return i + 1 } }; i++ }; return f.length }

    /** Baca rujukan mulai [at] (A1, A1:B5, A:C, 2:9); hasilnya akhir bacaan, 0 = bukan rujukan. */
    private fun ref(from: Int, at: Int, sheet: String?): Int {
        val a = end(at) ?: return 0
        val b = if (f.getOrNull(a[2]) == ':') end(a[2] + 1) else null
        // "A" atau "12" sendirian bukan rujukan; harus "A:A" / "1:1"
        if (b == null) { if (a[0] < 0 || a[1] < 0) return 0; refs.add(Ref(from, a[2], sheet, CellRange(a[0], a[1], a[0], a[1]))); return a[2] }
        if ((a[0] < 0) != (b[0] < 0) || (a[1] < 0) != (b[1] < 0)) { if (a[0] < 0 || a[1] < 0) return 0; refs.add(Ref(from, a[2], sheet, CellRange(a[0], a[1], a[0], a[1]))); return a[2] }
        refs.add(Ref(from, b[2], sheet, CellRange(if (a[0] < 0) 0 else minOf(a[0], b[0]), if (a[1] < 0) 0 else minOf(a[1], b[1]), if (a[0] < 0) FormulaRefs.MAX_ROWS - 1 else maxOf(a[0], b[0]), if (a[1] < 0) FormulaRefs.MAX_COLS - 1 else maxOf(a[1], b[1]))))
        return b[2]
    }
    /** Satu ujung rujukan: [baris, kolom, akhir]; -1 = tidak disebut. */
    private fun end(at: Int): IntArray? {
        var i = at; if (f.getOrNull(i) == '$') i++
        val a = i; while (i < f.length && f[i].let { it in 'A'..'Z' || it in 'a'..'z' }) i++
        val col = if (i in a + 1..a + 3) FormulaRefs.colIndex(f.substring(a, i)) else if (i == a) -1 else return null
        if (col >= FormulaRefs.MAX_COLS) return null
        val mark = i; if (col >= 0 && f.getOrNull(i) == '$') i++
        val d = i; while (i < f.length && f[i] in '0'..'9') i++
        if (i - d > 7) return null
        val row = if (i > d) f.substring(d, i).toInt() - 1 else { i = mark; -1 }
        if (row < 0 && col < 0 || row >= FormulaRefs.MAX_ROWS || i > d && f[d] == '0') return null
        if (i < f.length && word(f[i])) return null
        return intArrayOf(row, col, i)
    }

    companion object {
        fun of(f: String, upTo: Int = f.length): FxScan = FxScan(if (upTo >= f.length) f else f.substring(0, upTo.coerceAtLeast(0))).also { it.run() }
    }
}

/** Mengubah teks rumus yang sedang diketik. */
object FxEdit {
    class Text(val text: String, val caret: Int)

    /** Sisipkan fungsi [name] menggantikan kata yang sedang diketik di [caret]; kursor masuk ke dalam kurungnya. */
    fun insert(f: String, caret: Int, name: String): Text {
        val t = if (f.startsWith("=")) f else "="; val at = if (f.startsWith("=")) caret.coerceIn(1, t.length) else 1
        val s = FxScan.of(t, at); val a = if (s.tail in 1 until at) s.tail else at
        var b = at; while (b < t.length && (t[b].isLetterOrDigit() || t[b] == '.' || t[b] == '_')) b++
        val open = t.getOrNull(b) == '('
        val none = FxLib.of(name)?.max == 0
        val word = name + if (open) "" else if (none) "()" else "("
        return Text(t.substring(0, a) + word + t.substring(b), a + word.length + if (open) 1 else 0)
    }

    /** Ganti isian yang sedang diketik (kata di kursor) dengan [word], misalnya nama rentang. */
    fun replace(f: String, caret: Int, word: String): Text { val s = FxScan.of(f, caret); val a = if (s.tail >= 0) s.tail else caret; return Text(f.substring(0, a) + word + f.substring(caret), a + word.length) }

    /** Tombol "$": A1 → $A$1 → A$1 → $A1 → A1 untuk rujukan di kursor; null = tidak ada rujukan di sana. */
    fun lock(f: String, caret: Int): Text? {
        val r = FxScan.of(f).refs.lastOrNull { caret in it.from..it.to } ?: return null
        val cut = f.lastIndexOf('!', r.to - 1).let { if (it >= r.from) it + 1 else r.from }
        val parts = f.substring(cut, r.to).split(':')
        val m = ONE.matchEntire(parts[0]) ?: return null
        val c = m.groupValues[2].isNotEmpty(); val w = m.groupValues[4].isNotEmpty()
        val now = (if (m.groupValues[1].isNotEmpty()) 2 else 0) + if (m.groupValues[3].isNotEmpty()) 1 else 0
        val next = if (!c) (if (now and 1 == 0) 1 else 0) else if (!w) (if (now and 2 == 0) 2 else 0) else when (now) { 0 -> 3; 3 -> 1; 1 -> 2; else -> 0 }
        val out = parts.joinToString(":") { p -> val g = ONE.matchEntire(p)!!.groupValues; (if (next and 2 != 0 && c) "$" else "") + g[2] + (if (next and 1 != 0 && w) "$" else "") + g[4] }
        return Text(f.substring(0, cut) + out + f.substring(r.to), cut + out.length)
    }
    private val ONE = Regex("(\\$?)([A-Za-z]{0,3})(\\$?)([0-9]{0,7})")

    /** Tutup tanda kutip & kurung yang tertinggal seperti Excel; null = tetap belum benar. */
    fun close(f: String): String? {
        if (f.length < 2 || f[0] != '=') return null
        val s = FxScan.of(f); if (s.extra) return null
        val t = f + (if (s.inText) "\"" else "") + ")".repeat(s.opened)
        return if (FxSyntax.valid(FxNames.toFile(t.substring(1)))) t else null
    }
}

/** Penjelasan yang bisa ditindaklanjuti untuk rumus yang salah dan nilai galat. */
object FxHint {
    /** Fungsi di [f] yang tidak dikenal, dengan tebakan yang dimaksud; null = semuanya dikenal. */
    fun unknown(f: String, names: Set<String> = emptySet()): String? {
        val b = FxNames.tidy(f)
        return strange(b, names)?.let { c -> "Fungsi ${c.name} tidak dikenal" + (near(plain(c)).let { if (it == null) "" else ". Maksudnya $it?" }) }
    }
    private fun plain(c: FxScan.Call) = c.name.uppercase().removePrefix("_XLFN.").removePrefix("_XLWS.")
    private fun strange(f: String, names: Set<String>): FxScan.Call? = FxScan.of(f).calls.firstOrNull { c -> val up = plain(c); FxLib.of(up) == null && !FxNames.known(up) && c.name.lowercase() !in names && up !in locals(f) }

    /** Nama fungsi yang salah tulis di [f] (huruf [from] sampai [to]) dan nama yang dimaksud. */
    class Fix(val from: Int, val to: Int, val name: String)
    fun fix(f: String, names: Set<String> = emptySet()): Fix? = strange(f, names)?.let { c -> near(plain(c))?.let { Fix(c.from, c.from + c.name.length, it) } }

    /** Kenapa rumus [f] ("=…") belum bisa dihitung; null = susunannya benar. [names] = nama rentang yang ada. */
    fun problem(f: String, names: Set<String> = emptySet()): String? {
        val b = FxNames.tidy(f); if (b.length < 2) return "Rumus masih kosong"
        val s = FxScan.of(b)
        if (s.inText) return "Tanda kutip belum ditutup"
        unknown(b, names)?.let { return it }
        for (c in s.calls) {
            val up = c.name.uppercase().removePrefix("_XLFN.").removePrefix("_XLWS."); val fn = FxLib.of(up) ?: continue
            if (c.close < 0) continue
            val d = FxCatalog.of(up); val need = d?.args?.filter { !it.optional }?.joinToString(", ") { it.label }.orEmpty()
            if (c.count < fn.min) return if (fn.min == fn.max) "$up butuh ${fn.min} isian" + (if (need.isEmpty()) "" else ": $need") else "$up butuh paling sedikit ${fn.min} isian" + (if (need.isEmpty()) "" else ": $need")
            if (c.count > fn.max) return if (fn.max == 0) "$up tidak memakai isian" else "$up paling banyak ${fn.max} isian"
        }
        if (s.extra) return "Ada tanda kurung tutup yang berlebih"
        if (s.opened > 0) return "Kurang ${s.opened} tanda kurung tutup"
        if (FxSyntax.valid(FxNames.toFile(b.substring(1)))) return null
        b.trimEnd().last().let { if (it in "+-*/^&=<>,;:(") return "Rumus berakhir dengan tanda $it" }
        return "Susunan rumusnya belum benar"
    }
    private fun locals(f: String): Set<String> = try { FxShape.locals(f.removePrefix("=")).mapTo(HashSet()) { it.uppercase() } } catch (_: Throwable) { emptySet() }

    /** Nama fungsi yang ejaannya paling dekat dengan [w]; null = tidak ada yang mirip. */
    private fun near(w: String): String? {
        if (w.length < 3) return null
        INDONESIA[w]?.let { return it }
        var best: String? = null; var d = if (w.length < 5) 1 else 2
        for (x in FxLib.names) { if (kotlin.math.abs(x.length - w.length) > d) continue; val k = distance(w, x, d); if (k <= d && (k < d || best == null)) { best = x; d = k; if (k == 0) break } }
        return best
    }
    private fun distance(a: String, b: String, limit: Int): Int {
        var p = IntArray(b.length + 1) { it }
        for (i in 1..a.length) { val q = IntArray(b.length + 1); q[0] = i; var m = i; for (j in 1..b.length) { q[j] = minOf(p[j] + 1, q[j - 1] + 1, p[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1); m = minOf(m, q[j]) }; if (m > limit) return limit + 1; p = q }
        return p[b.length]
    }
    /** Kata Indonesia yang wajar dicoba orang sebagai nama fungsi. */
    private val INDONESIA = mapOf("JUMLAH" to "SUM", "JUMLAHKAN" to "SUM", "TOTAL" to "SUM", "RATA" to "AVERAGE", "RATARATA" to "AVERAGE", "RERATA" to "AVERAGE", "JIKA" to "IF", "HITUNG" to "COUNT", "CARI" to "XLOOKUP", "GABUNG" to "CONCAT", "HARIINI" to "TODAY",
        "TANGGAL" to "DATE", "SEKARANG" to "NOW", "BULATKAN" to "ROUND", "MAKS" to "MAX", "MAKSIMUM" to "MAX", "MINIMUM" to "MIN", "TERBESAR" to "MAX", "TERKECIL" to "MIN", "DAN" to "AND", "ATAU" to "OR", "BUKAN" to "NOT", "URUTKAN" to "SORT", "SARING" to "FILTER", "UNIK" to "UNIQUE", "PERINGKAT" to "RANK.EQ", "AKAR" to "SQRT", "PANGKAT" to "POWER", "KALI" to "PRODUCT")

    fun error(e: FormulaEngine.FErr): String = when (e) {
        FormulaEngine.DIV0 -> "Dibagi dengan nol atau sel kosong"
        FormulaEngine.VALUE -> "Ada isi yang jenisnya tidak cocok, misalnya teks di tempat angka"
        FormulaEngine.REF -> "Merujuk ke sel atau lembar yang sudah tidak ada"
        FormulaEngine.NAME -> "Ada nama yang tidak dikenal"
        FormulaEngine.NA -> "Data yang dicari tidak ditemukan"
        FormulaEngine.NUM -> "Hasilnya di luar jangkauan, atau angkanya tidak bisa dipakai"
        FormulaEngine.CIRC -> "Rumus ini merujuk ke selnya sendiri"
        FormulaEngine.NULLS -> "Kedua rentang tidak berpotongan"
        FormulaEngine.SPILL -> "Hasilnya butuh beberapa sel, tetapi ada sel yang sudah terisi"
        FormulaEngine.CALC -> "Hasilnya kosong atau tidak bisa ditampilkan"
        FormulaEngine.LATER -> "Dihitung saat dibuka di Excel"
        else -> "Rumus belum bisa dihitung"
    }
}

/** Format angka yang pantas untuk hasil rumus di sel yang belum berformat, meniru Excel. */
object FxFormat {
    private val DATES = setOf("TODAY", "DATE", "EDATE", "EOMONTH", "WORKDAY", "WORKDAY.INTL", "DATEVALUE")
    private val TIMES = setOf("TIME", "TIMEVALUE")
    private val MONEY = setOf("PMT", "IPMT", "PPMT", "PV", "FV", "NPV", "XNPV", "CUMIPMT", "CUMPRINC", "SLN", "DB", "DDB", "SYD", "VDB", "ISPMT")
    private val RATES = setOf("IRR", "XIRR", "MIRR", "RATE", "RRI", "EFFECT", "NOMINAL", "INTRATE", "PERCENTRANK", "PERCENTRANK.INC", "PERCENTRANK.EXC")
    /** Hasilnya sejenis dengan isiannya: fungsi → isian yang ditiru (kosong = semuanya). */
    private val SAME: Map<String, IntArray> = HashMap<String, IntArray>().apply {
        for (n in listOf("SUM", "AVERAGE", "AVG", "MIN", "MAX", "MEDIAN", "MODE", "MODE.SNGL", "ABS", "IFERROR", "IFNA", "TRIMMEAN", "GEOMEAN")) put(n, IntArray(0))
        for (n in listOf("LARGE", "SMALL", "ROUND", "ROUNDUP", "ROUNDDOWN", "MROUND", "CEILING", "FLOOR", "CEILING.MATH", "FLOOR.MATH", "INT", "TRUNC", "INDEX", "SUMIFS", "AVERAGEIFS", "MAXIFS", "MINIFS", "SORT", "FILTER", "UNIQUE", "TAKE", "DROP", "TRANSPOSE", "SORTBY")) put(n, intArrayOf(0))
        put("SUBTOTAL", intArrayOf(1)); put("AGGREGATE", intArrayOf(2)); put("XLOOKUP", intArrayOf(2)); put("LOOKUP", intArrayOf(2, 1))
        put("SUMIF", intArrayOf(2, 0)); put("AVERAGEIF", intArrayOf(2, 0)); put("IF", intArrayOf(1, 2)); put("IFS", intArrayOf(1, 3, 5)); put("SWITCH", intArrayOf(2, 4)); put("CHOOSE", intArrayOf(1, 2))
    }

    /** [style] = gaya sel yang berisi, null untuk sel kosong. Hasil null = biarkan umum. */
    fun guess(f: String, style: (sheet: String?, r: Int, c: Int) -> CellStyle?): CellStyle? {
        fun date(s: CellStyle) = s.numFmt == CellNumFmt.DATE || s.fmt.isNotEmpty() && NumFmt.dateLike(s.fmt)
        fun rate(s: CellStyle) = s.numFmt == CellNumFmt.PERCENT || s.fmt.isNotEmpty() && s.fmt.contains('%')
        fun cell(sh: String?, r: Int, c: Int): CellStyle? = style(sh, r, c)?.takeIf { it.numFmt != CellNumFmt.GENERAL || it.fmt.isNotEmpty() && it.fmt != "@" }
        fun column(n: RangeN, c: Int): CellStyle? { for (r in n.r1..minOf(n.r2, n.r1 + 60)) cell(n.sheet, r, c)?.let { return it }; return null }
        fun of(n: Node, deep: Int): CellStyle? = if (deep > 24) null else when (n) {
            is RefN -> cell(n.sheet, n.r, n.c)
            is RangeN -> column(n, n.c1) ?: if (n.r1 == n.r2) (n.c1..minOf(n.c2, n.c1 + 60)).firstNotNullOfOrNull { cell(n.sheet, n.r1, it) } else null
            is UnN -> if (n.op == '%') null else of(n.a, deep + 1)
            is BinN -> {
                val a = of(n.a, deep + 1); val b = of(n.b, deep + 1); val da = a != null && date(a); val db = b != null && date(b)
                when (n.op) {
                    "+" -> if (da && db) null else if (da) a else if (db) b else a ?: b
                    "-" -> if (da && db) null else if (da) a else if (db) null else a ?: b
                    "*" -> listOf(a, b).firstOrNull { it != null && !date(it) && !rate(it) }
                    "/" -> if (a == null || da || rate(a) || b != null && b.numFmt == a.numFmt && a.numFmt == CellNumFmt.CURRENCY) null else a
                    else -> null
                }
            }
            is CallN -> when (n.name) {
                in DATES -> CellStyle(numFmt = CellNumFmt.DATE)
                "NOW" -> CellStyle(numFmt = CellNumFmt.DATE, fmt = "dd/mm/yyyy hh:mm")
                in TIMES -> CellStyle(numFmt = CellNumFmt.DATE, fmt = "hh:mm")
                in MONEY -> CellStyle(numFmt = CellNumFmt.CURRENCY)
                in RATES -> CellStyle(numFmt = CellNumFmt.PERCENT, fmt = "0.00%")
                "PRODUCT", "SUMPRODUCT" -> n.args.firstNotNullOfOrNull { k -> of(k, deep + 1)?.takeIf { !date(it) && !rate(it) } }
                "VLOOKUP" -> (n.args.getOrNull(1) as? RangeN)?.let { t -> (n.args.getOrNull(2) as? Num)?.let { k -> column(t, t.c1 + k.v.toInt() - 1) } }
                else -> SAME[n.name]?.let { at -> (if (at.isEmpty()) n.args.indices.toList() else at.toList()).firstNotNullOfOrNull { k -> n.args.getOrNull(k)?.let { of(it, deep + 1) } } }
            }
            else -> null
        }
        val root = try { FxParser(FxNames.tidy(f).removePrefix("=")).parseAll() } catch (_: Throwable) { return null }
        return of(root, 0)
    }
}
