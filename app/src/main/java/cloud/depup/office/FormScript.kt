package cloud.depup.office

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Aturan yang ditempelkan Acrobat ke isian formulir: format angka & tanggal, batas nilai, hitungan otomatis. Aslinya
 * JavaScript di dalam berkas. Depup TIDAK menjalankan JavaScript dari berkas orang lain; hanya fungsi bawaan Acrobat
 * (AFNumber_Format, AFDate_FormatEx, AFSimple_Calculate, …) dan rumus sederhana "event.value = a * b" yang dikenali lalu
 * dihitung sendiri di sini. Naskah lain dianggap tidak ada. Murni JVM.
 */
object FormScript {

    // ------------------------------------------------------------------ format

    sealed class Format {
        /** [sep]: 0 = 1,234.56 · 1 = 1234.56 · 2 = 1.234,56 · 3 = 1234,56 · 4 = 1'234.56. [neg]: 0 minus, 1 merah, 2 kurung, 3 kurung merah. */
        class Num(val dec: Int, val sep: Int, val neg: Int = 0, val cur: String = "", val before: Boolean = true, val percent: Boolean = false) : Format() {
            val point get() = if (sep == 2 || sep == 3) ',' else '.'
            val group: String get() = when (sep) { 0 -> ","; 2 -> "."; 4 -> "'"; else -> "" }
        }
        /** Pola Acrobat: d dd ddd dddd · m mm mmm mmmm · yy yyyy · H HH h hh · MM · ss · tt. */
        class Date(val pattern: String) : Format() {
            val day get() = pattern.contains('d') || pattern.contains('y') || pattern.contains('m')
            val clock get() = pattern.contains('H') || pattern.contains('h') || pattern.contains('M')
        }
        /** Pola huruf: 9 = angka, A = huruf, O = angka/huruf, X = bebas, selain itu ditulis apa adanya. */
        class Mask(val mask: String) : Format() { val digits get() = mask.none { it == 'A' || it == 'O' || it == 'X' } }
        /** Nomor telepon gaya AS: (021) 555-1234 atau 555-1234. */
        object Phone : Format()
    }

    /** Tampilan isian; [red] = bilangan negatif yang diminta berwarna merah. */
    class Shown(val text: String, val red: Boolean = false)
    /** Hasil ketikan: [raw] yang disimpan, atau [error] yang dijelaskan ke pengguna. */
    class Typed(val raw: String, val error: String? = null)

    class Range(val min: Double?, val max: Double?) {
        fun ok(v: Double) = (min == null || v >= min) && (max == null || v <= max)
        fun low(v: Double) = min != null && v < min
        fun say(f: Format?): String {
            fun n(d: Double) = show(plain(d), f as? Format.Num, true).text
            return when { min != null && max != null -> "Isi antara ${n(min)} dan ${n(max)}"; min != null -> "Isi ${n(min)} atau lebih"; else -> "Isi ${n(max ?: 0.0)} atau kurang" }
        }
    }

    private val DATES = arrayOf("m/d", "m/d/yy", "mm/dd/yy", "mm/yy", "d-mmm", "d-mmm-yy", "dd-mmm-yy", "yy-mm-dd", "mmm-yy", "mmmm-yy", "mmm d, yyyy", "mmmm d, yyyy", "m/d/yy h:MM tt", "m/d/yy HH:MM")
    private val TIMES = arrayOf("HH:MM", "h:MM tt", "HH:MM:ss", "h:MM:ss tt")

    fun format(js: String?): Format? {
        if (js.isNullOrBlank()) return null
        val c = call(js, "AF") ?: return null
        fun i(n: Int, d: Int = 0) = (c.args.getOrNull(n) as? Double)?.toInt() ?: d
        fun s(n: Int) = c.args.getOrNull(n) as? String ?: ""
        return when (c.name) {
            "AFNumber_Format", "AFNumber_Keystroke" -> Format.Num(i(0, 2).coerceIn(0, 12), i(1).coerceIn(0, 4), i(2).coerceIn(0, 3), s(4), c.args.getOrNull(5) != false)
            "AFPercent_Format", "AFPercent_Keystroke" -> Format.Num(i(0, 2).coerceIn(0, 12), i(1).coerceIn(0, 4), percent = true, before = c.args.getOrNull(2) == true)
            "AFDate_FormatEx", "AFDate_KeystrokeEx" -> s(0).takeIf { it.isNotBlank() }?.let { Format.Date(it) }
            "AFDate_Format", "AFDate_Keystroke" -> DATES.getOrNull(i(0))?.let { Format.Date(it) }
            "AFTime_FormatEx", "AFTime_KeystrokeEx" -> s(0).takeIf { it.isNotBlank() }?.let { Format.Date(it) }
            "AFTime_Format", "AFTime_Keystroke" -> TIMES.getOrNull(i(0))?.let { Format.Date(it) }
            "AFSpecial_Format", "AFSpecial_Keystroke" -> when (i(0)) { 0 -> Format.Mask("99999"); 1 -> Format.Mask("99999-9999"); 2 -> Format.Phone; 3 -> Format.Mask("999-99-9999"); else -> null }
            "AFSpecial_KeystrokeEx" -> s(0).takeIf { it.isNotBlank() }?.let { Format.Mask(it) }
            else -> null
        }
    }

    fun range(js: String?): Range? {
        val c = call(js ?: return null, "AFRange_Validate") ?: return null
        fun n(i: Int): Double? = if (c.args.getOrNull(i) == true) when (val v = c.args.getOrNull(i + 1)) { is Double -> v; is String -> number(v); else -> null } else null
        val r = Range(n(0), n(2))
        return if (r.min == null && r.max == null) null else r
    }

    // ------------------------------------------------------------------ angka

    fun plain(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return ""
        val s = BigDecimal(d).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        return if (s == "-0") "0" else s
    }

    /**
     * Bilangan di dalam teks. Tanda yang muncul lebih dari sekali pasti pemisah ribuan; bila hanya sekali, [point]
     * (tanda desimal isian itu) menentukan, dan tanda satunya dianggap ribuan hanya bila diikuti tepat tiga angka.
     */
    fun number(s0: String?, point: Char = '.'): Double? {
        val s = s0?.trim().orEmpty()
        if (s.none { it.isDigit() }) return null
        val neg = s.startsWith("-") || s.startsWith("(") || s.contains("-") && s.indexOf('-') < s.indexOfFirst { it.isDigit() }
        val b = StringBuilder()
        for (c in s) { if (c.isDigit()) b.append(Character.digit(c, 10)) else if ((c == '.' || c == ',') && b.isNotEmpty() || c == point) b.append(c) }
        var t = b.toString().trimEnd('.', ',')
        val dots = t.count { it == '.' }; val commas = t.count { it == ',' }
        val dec: Char? = when {
            dots > 0 && commas > 0 -> if (t.lastIndexOf('.') > t.lastIndexOf(',')) '.' else ','
            dots > 1 || commas > 1 -> null
            dots + commas == 0 -> null
            else -> { val c = if (dots == 1) '.' else ','; if (c == point || t.length - t.indexOf(c) != 4 || t.indexOf(c) > 3 || t.startsWith("0")) c else null }
        }
        t = t.filter { it.isDigit() || it == dec }.replace(',', '.')
        val v = t.toDoubleOrNull() ?: return null
        return if (neg) -v else v
    }

    private fun num(raw: String, f: Format.Num): Shown {
        val v = number(raw)?.let { if (f.percent) it * 100 else it } ?: return Shown(raw)
        val abs = BigDecimal(Math.abs(v)).setScale(9, RoundingMode.HALF_UP).setScale(f.dec, RoundingMode.HALF_UP).toPlainString()
        val whole = abs.substringBefore('.'); val rest = abs.substringAfter('.', "")
        val g = if (f.group.isEmpty()) whole else whole.reversed().chunked(3).joinToString(f.group.reversed()).reversed()
        val zero = abs.all { it == '0' || it == '.' }
        var t = if (rest.isEmpty()) g else g + f.point + rest
        t = if (f.percent) (if (f.before) "%$t" else "$t%") else if (f.cur.isEmpty()) t else if (f.before) f.cur + t else t + f.cur
        val neg = v < 0 && !zero
        return Shown(if (!neg) t else if (f.neg >= 2) "($t)" else if (f.neg == 1) t else "-$t", neg && (f.neg == 1 || f.neg == 3))
    }

    // ------------------------------------------------------------------ tanggal & jam

    class Moment(val y: Int, val m: Int, val d: Int, val h: Int = 0, val min: Int = 0, val s: Int = 0)

    private val ID = arrayOf("Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli", "Agustus", "September", "Oktober", "November", "Desember")
    private val EN = arrayOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private val HARI = arrayOf("Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu")
    private val DAYS = arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

    private fun parts(p: String): List<String> {
        val out = ArrayList<String>(); var i = 0
        while (i < p.length) {
            val c = p[i]
            if (c == '\\' && i + 1 < p.length) { out.add("'" + p[i + 1]); i += 2; continue }
            var j = i; if (c in "dmyHhMst") while (j < p.length && p[j] == c) j++ else j = i + 1
            out.add(p.substring(i, j)); i = j
        }
        return out
    }

    fun leap(y: Int) = y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)
    fun daysIn(y: Int, m: Int) = when (m) { 2 -> if (leap(y)) 29 else 28; 4, 6, 9, 11 -> 30; else -> 31 }
    /** 0 = Minggu (rumus Sakamoto). */
    fun weekday(y0: Int, m: Int, d: Int): Int { val y = if (m < 3) y0 - 1 else y0; return (y + y / 4 - y / 100 + y / 400 + intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)[m - 1] + d) % 7 }

    /** [t] menurut [pattern]; nama bulan & hari Indonesia bila [local], selain itu Inggris. */
    fun print(t: Moment, pattern: String, local: Boolean): String {
        fun p2(n: Int) = n.toString().padStart(2, '0')
        val mon = (if (local) ID else EN)[(t.m - 1).coerceIn(0, 11)]; val h12 = if (t.h % 12 == 0) 12 else t.h % 12
        val day = if (t.y > 0) (if (local) HARI else DAYS)[weekday(t.y, t.m, t.d)] else ""
        return parts(pattern).joinToString("") { k ->
            when (k) {
                "d" -> "${t.d}"; "dd" -> p2(t.d); "ddd" -> day.take(3); "dddd" -> day
                "m" -> "${t.m}"; "mm" -> p2(t.m); "mmm" -> mon.take(3); "mmmm" -> mon
                "y", "yy" -> p2(Math.floorMod(t.y, 100)); "yyy", "yyyy" -> t.y.toString().padStart(4, '0')
                "H" -> "${t.h}"; "HH" -> p2(t.h); "h" -> "$h12"; "hh" -> p2(h12); "M" -> "${t.min}"; "MM" -> p2(t.min)
                "s" -> "${t.s}"; "ss" -> p2(t.s); "t" -> if (t.h < 12) "a" else "p"; "tt" -> if (t.h < 12) "am" else "pm"
                else -> if (k.length == 2 && k[0] == '\'') k.substring(1) else k
            }
        }
    }

    /** Tanggal/jam dari ketikan bebas ("26/12/26", "26122026", "26 Des 2026", "9.30") menurut urutan [pattern]; null = tidak sah. */
    fun moment(s: String, pattern: String): Moment? {
        val order = parts(pattern).mapNotNull { k -> when (k[0]) { 'd' -> if (k.length > 2) null else 'd'; 'm', 'y', 'H', 'M', 's' -> k[0]; 'h' -> 'H'; else -> null } }.distinct()
        val low = s.lowercase()
        var mon = 0
        for (w in Regex("[a-z]{3,}").findAll(low)) for (i in 0..11) if (ID[i].lowercase().startsWith(w.value.take(3)) || EN[i].lowercase().startsWith(w.value.take(3)) || i == 7 && w.value.startsWith("agt")) { mon = i + 1; break }
        var nums = Regex("\\d+").findAll(s).map { it.value }.toList()
        val want = order.filter { it != 'm' || mon == 0 }
        if (nums.size == 1 && want.size > 1) {   // tanpa pemisah: 26122026, 261226, 0930
            val t = nums[0]; val out = ArrayList<String>(); var at = 0
            val yl = t.length - 2 * (want.size - if ('y' in want) 1 else 0)
            for (k in want) { val n = if (k == 'y') yl else 2; if (n <= 0 || at + n > t.length) return null; out.add(t.substring(at, at + n)); at += n }
            if (at != t.length || 'y' in want && yl != 2 && yl != 4) return null
            nums = out
        }
        val got = HashMap<Char, Int>()
        // tahun di depan ("2026-12-26") dibaca sebagai tahun walau polanya hari dulu
        val seq = if (nums.isNotEmpty() && nums[0].length == 4 && want.firstOrNull() != 'y' && want.take(3).toSet() == setOf('d', 'm', 'y')) listOf('y', 'm', 'd') + want.drop(3) else want
        for ((i, k) in seq.withIndex()) got[k] = nums.getOrNull(i)?.takeIf { it.length <= 4 }?.toInt() ?: if (k == 's' || k == 'M' && 'd' in order) 0 else if (k == 'H' && 'd' in order) 0 else return null
        if (nums.size > seq.size) return null
        if (mon > 0) got['m'] = mon
        var y = got['y'] ?: 0
        if ('y' in got && y < 100 && (nums.getOrNull(seq.indexOf('y'))?.length ?: 0) <= 2) y += if (y < 50) 2000 else 1900
        val m = got['m'] ?: 1; val d = got['d'] ?: 1
        var h = got['H'] ?: 0; val pm = Regex("\\bp\\.?m\\b|(?<=\\d)p\\.?m?\\b").containsMatchIn(low); val am = Regex("\\ba\\.?m\\b|(?<=\\d)a\\.?m?\\b").containsMatchIn(low)
        if (pm && h in 1..11) h += 12; if (am && h == 12) h = 0
        val min = got['M'] ?: 0; val sec = got['s'] ?: 0
        if (m !in 1..12 || d !in 1..daysIn(if ('y' in got) y else 2024, m) || h !in 0..23 || min !in 0..59 || sec !in 0..59) return null
        return Moment(y, m, d, h, min, sec)
    }

    // ------------------------------------------------------------------ tampil & terima

    fun show(raw: String, f: Format?, local: Boolean = true): Shown = when {
        raw.isEmpty() || f == null -> Shown(raw)
        f is Format.Num -> num(raw, f)
        f is Format.Date -> Shown(moment(raw, f.pattern)?.let { print(it, f.pattern, local) } ?: raw)
        f is Format.Mask -> Shown(mask(raw, f.mask) ?: raw)
        f is Format.Phone -> Shown(phone(raw))
        else -> Shown(raw)
    }

    private fun phone(raw: String): String {
        val d = raw.filter { it.isDigit() }
        return when (d.length) { 10 -> "(${d.take(3)}) ${d.substring(3, 6)}-${d.drop(6)}"; 7 -> "${d.take(3)}-${d.drop(3)}"; else -> raw }
    }

    private fun fits(c: Char, m: Char) = when (m) { '9' -> c.isDigit(); 'A' -> c.isLetter(); 'O' -> c.isLetterOrDigit(); 'X' -> true; else -> false }

    /** Teks yang dipas-paskan ke pola; tanda tetap (mis. "-") boleh tidak diketik. null = tidak cocok. */
    private fun mask(raw: String, mask: String): String? {
        val out = StringBuilder(); var i = 0
        for (m in mask) {
            if (m == '9' || m == 'A' || m == 'O' || m == 'X') { val c = raw.getOrNull(i) ?: return null; if (!fits(c, m)) return null; out.append(c); i++ }
            else { out.append(m); if (raw.getOrNull(i) == m) i++ }
        }
        return if (i == raw.length) out.toString() else null
    }

    /** Periksa & rapikan ketikan sebelum disimpan. Isian kosong selalu diterima. */
    fun accept(typed: String, f: Format?, r: Range? = null, local: Boolean = true): Typed {
        val s = typed.trim()
        if (s.isEmpty()) return Typed("")
        return when (f) {
            is Format.Num -> {
                val v = number(s.removeSuffix("%").trim(), f.point)?.let { if (f.percent) it / 100 else it } ?: return Typed(typed, "Isi dengan angka")
                if (r != null && !r.ok(v)) Typed(typed, r.say(f)) else Typed(plain(v))
            }
            is Format.Date -> {
                val t = moment(s, f.pattern) ?: return Typed(typed, (if (f.day) "Tanggal" else "Jam") + " belum tepat. Contoh: " + print(SAMPLE, f.pattern, local))
                Typed(print(t, f.pattern, local))
            }
            is Format.Mask -> mask(s, f.mask)?.let { Typed(it) } ?: Typed(typed, "Harus berpola " + shape(f.mask))
            else -> if (r != null) { val v = number(s); if (v == null || !r.ok(v)) Typed(typed, r.say(null)) else Typed(typed) } else Typed(typed)
        }
    }

    private val SAMPLE = Moment(2026, 12, 26, 9, 30)
    private fun shape(mask: String) = mask.map { when (it) { '9' -> '0'; 'A', 'X', 'O' -> 'A'; else -> it } }.joinToString("")

    /** Contoh isi yang benar, untuk keterangan kecil sebelum mengetik. */
    fun sample(f: Format?, local: Boolean): String = when (f) { is Format.Date -> "mis. " + print(SAMPLE, f.pattern, local); is Format.Mask -> "pola " + shape(f.mask); else -> "" }

    /** Ketikan ini mungkin baru setengah jalan ("26/1" menuju tanggal): cukup diberi contoh, belum perlu ditegur. */
    fun partway(typed: String, f: Format?, r: Range? = null): Boolean {
        val s = typed.trim(); val n = s.count { it.isDigit() }
        val low = r != null && (number(s, (f as? Format.Num)?.point ?: '.') ?: 0.0).let { v -> v >= 0 && r.low(if (f is Format.Num && f.percent) v / 100 else v) }
        return when (f) {
            is Format.Num -> low || s.length == 1 && s[0] in "-+.,"
            is Format.Date -> n < print(SAMPLE, f.pattern, true).count { it.isDigit() }
            is Format.Mask -> s.length < f.mask.length
            else -> low
        }
    }

    /** Ketikan awal saat isian dibuka: bilangan memakai tanda desimal isian itu, tanpa pemisah ribuan. */
    fun edit(raw: String, f: Format?): String = when (f) {
        is Format.Num -> number(raw)?.let { plain(if (f.percent) it * 100 else it).replace('.', f.point) } ?: raw
        else -> raw
    }

    // ------------------------------------------------------------------ hitungan

    /** Hitungan otomatis sebuah isian. [names] = isian yang dibaca. */
    class Calc internal constructor(val names: List<String>, private val op: String?, private val steps: List<Step>?) {
        /** false = naskahnya tidak dikenali: isian ini tidak dihitung, pengguna boleh mengisinya sendiri. */
        val known get() = op != null || steps != null

        /** [get] = nilai mentah semua isian bernama itu (atau anak-anaknya: "total" → total.0, total.1). null = biarkan. */
        fun run(get: (String) -> List<String>): String? {
            if (op != null) {
                val v = names.flatMap(get).map { number(it) ?: 0.0 }
                if (v.isEmpty()) return null
                return plain(when (op) { "SUM" -> v.sum(); "PRD" -> v.fold(1.0) { a, b -> a * b }; "AVG" -> v.sum() / v.size; "MIN" -> v.min(); else -> v.max() })
            }
            val vars = HashMap<String, Double>()
            for (s in steps ?: return null) {
                val r = s.e.eval(vars, get)
                if (s.to == null) return if (r.isNaN() || r.isInfinite()) "" else plain(r)
                vars[s.to] = r
            }
            return null
        }
    }

    internal class Step(val to: String?, val e: Ex)
    internal class Ex(val k: Char, val s: String = "", val n: Double = 0.0, val a: Ex? = null, val b: Ex? = null) {
        fun eval(v: Map<String, Double>, get: (String) -> List<String>): Double = when (k) {
            'n' -> n
            'f' -> get(s).sumOf { number(it) ?: 0.0 }
            'v' -> v[s] ?: Double.NaN
            'r' -> Math.floor(a!!.eval(v, get) + 0.5)
            '~' -> -a!!.eval(v, get)
            '+' -> a!!.eval(v, get) + b!!.eval(v, get); '-' -> a!!.eval(v, get) - b!!.eval(v, get)
            '*' -> a!!.eval(v, get) * b!!.eval(v, get); else -> a!!.eval(v, get) / b!!.eval(v, get)
        }
        fun fields(out: MutableCollection<String>) { if (k == 'f') out.add(s); a?.fields(out); b?.fields(out) }
    }

    fun calc(js: String?): Calc? {
        if (js.isNullOrBlank()) return null
        call(js, "AFSimple_Calculate")?.let { c ->
            val op = (c.args.getOrNull(0) as? String)?.uppercase()
            val names = when (val a = c.args.getOrNull(1)) { is List<*> -> a.filterIsInstance<String>(); is String -> a.split(',').map { it.trim() }.filter { it.isNotEmpty() }; else -> emptyList() }
            if (names.isNotEmpty()) return Calc(names, when (op) { "SUM" -> "SUM"; "PRD" -> "PRD"; "AVG" -> "AVG"; "MIN" -> "MIN"; "MAX" -> "MAX"; else -> return Calc(names, null, null) }, null)
        }
        // "notasi sederhana" Acrobat disimpan di komentar: /** BVCALC Jumlah*Harga EVCALC **/
        Regex("BVCALC\\s+(.*?)\\s*EVCALC", RegexOption.DOT_MATCHES_ALL).find(js)?.let { m ->
            val e = try { Reader(m.groupValues[1], true).all() } catch (_: Exception) { null }
            if (e != null) return Calc(LinkedHashSet<String>().also { e.fields(it) }.toList(), null, listOf(Step(null, e)))
        }
        val steps = try { program(js) } catch (_: Exception) { null }
        return Calc(LinkedHashSet<String>().also { l -> steps?.forEach { it.e.fields(l) } }.toList(), null, steps)
    }

    /** "var a = …; var b = …; event.value = a * b;" → langkah; bentuk lain (if, for, fungsi) → null. */
    private fun program(js0: String): List<Step>? {
        val js = js0.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("(?m)//.*$"), " ")
        if (js.length > 4000) return null
        val out = ArrayList<Step>()
        for (line in js.split(';', '\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }) {
            val m = Regex("^(?:(?:var|let|const)\\s+)?([A-Za-z_$][\\w$.]*)\\s*=(?!=)\\s*(.+)$").find(line) ?: return null
            val e = Reader(m.groupValues[2], false).all()
            if (m.groupValues[1] == "event.value") { out.add(Step(null, e)); return out }
            if (m.groupValues[1].contains('.')) return null
            out.add(Step(m.groupValues[1], e))
        }
        return null
    }

    /** Pembaca ekspresi. [names] = notasi sederhana (nama isian ditulis langsung), selain itu gaya getField("…").value. */
    private class Reader(val s: String, val names: Boolean) {
        var p = 0; var depth = 0
        fun ws() { while (p < s.length && s[p].isWhitespace()) p++ }
        fun eat(c: Char): Boolean { ws(); if (p < s.length && s[p] == c) { p++; return true }; return false }
        fun need(c: Char) { if (!eat(c)) throw IllegalArgumentException() }
        fun word(w: String): Boolean { ws(); if (s.startsWith(w, p)) { p += w.length; return true }; return false }
        fun all(): Ex { val e = sum(); ws(); if (p != s.length) throw IllegalArgumentException(); return e }
        fun sum(): Ex { var a = mul(); while (true) a = if (eat('+')) Ex('+', a = a, b = mul()) else if (eat('-')) Ex('-', a = a, b = mul()) else return a }
        fun mul(): Ex { var a = one(); while (true) a = if (eat('*')) Ex('*', a = a, b = one()) else if (eat('/')) Ex('/', a = a, b = one()) else return a }
        fun one(): Ex {
            if (++depth > 200) throw IllegalArgumentException()
            ws()
            if (eat('-')) return Ex('~', a = one())
            if (eat('+')) return one()
            if (eat('(')) return sum().also { need(')') }
            val c = s.getOrNull(p) ?: throw IllegalArgumentException()
            if (c.isDigit() || c == '.' && !names) Regex("\\d*\\.?\\d+").matchAt(s, p)?.let { m -> val n = s.getOrNull(m.range.last + 1); if (!names || n == null || !n.isLetter() && n != '_' && n != '\\') { p = m.range.last + 1; return Ex('n', n = m.value.toDouble()) } }
            if (names) {
                val b = StringBuilder()
                while (p < s.length) { val k = s[p]; if (k == '\\' && p + 1 < s.length) { b.append(s[p + 1]); p += 2 } else if (k in "+-*/()" || k.isWhitespace()) break else { b.append(k); p++ } }
                if (b.isEmpty()) throw IllegalArgumentException()
                return Ex('f', b.toString())
            }
            if (word("Math.round")) { need('('); return Ex('r', a = sum()).also { need(')') } }
            for (w in arrayOf("AFMakeNumber", "Number", "parseFloat", "parseInt")) if (word(w)) { need('('); return sum().also { if (eat(',')) sum(); need(')') } }
            word("this."); word("doc.")
            if (word("getField")) {
                need('('); ws()
                val q = s[p++]; if (q != '"' && q != '\'') throw IllegalArgumentException()
                val e = s.indexOf(q, p); if (e < 0) throw IllegalArgumentException()
                val n = s.substring(p, e); p = e + 1; need(')')
                if (!word(".valueAsString") && !word(".value")) throw IllegalArgumentException()
                return Ex('f', n)
            }
            val m = Regex("[A-Za-z_$][\\w$]*").matchAt(s, p) ?: throw IllegalArgumentException()
            p = m.range.last + 1
            if (s.getOrNull(p) == '(' || s.getOrNull(p) == '.' || s.getOrNull(p) == '[') throw IllegalArgumentException()
            return Ex('v', m.value)
        }
    }

    // ------------------------------------------------------------------ pembaca panggilan

    private class Call(val name: String, val args: List<Any?>)

    /** Panggilan pertama ke fungsi yang diawali [prefix], beserta argumennya (angka, teks, true/false, larik teks). */
    private fun call(js: String, prefix: String): Call? {
        val m = Regex("\\b(" + prefix + "\\w*)\\s*\\(").find(js) ?: return null
        var p = m.range.last + 1
        fun ws() { while (p < js.length && js[p].isWhitespace()) p++ }
        fun value(): Any? {
            ws()
            val c = js.getOrNull(p) ?: return null
            if (c == '"' || c == '\'') {
                val b = StringBuilder(); p++
                while (p < js.length && js[p] != c) {
                    if (js[p] == '\\' && p + 1 < js.length) {
                        if (js[p + 1] == 'u' && p + 5 < js.length) { js.substring(p + 2, p + 6).toIntOrNull(16)?.let { b.append(it.toChar()) }; p += 6 } else { b.append(js[p + 1]); p += 2 }
                    } else b.append(js[p++])
                }
                p++
                return b.toString()
            }
            if (js.startsWith("new Array", p) || c == '[') {
                val end = if (c == '[') ']' else ')'
                p = if (c == '[') p + 1 else (js.indexOf('(', p).takeIf { it >= 0 } ?: return null) + 1
                val l = ArrayList<Any?>()
                while (p < js.length) { ws(); if (js.getOrNull(p) == end) { p++; break }; if (js.getOrNull(p) == ',') { p++; continue }; val at = p; l.add(value()); if (p == at) return l }
                return l
            }
            val w = Regex("[-+\\w.]+").matchAt(js, p) ?: return null
            p = w.range.last + 1
            return when (w.value) { "true" -> true; "false" -> false; else -> w.value.toDoubleOrNull() }
        }
        val args = ArrayList<Any?>()
        while (p < js.length && args.size < 16) {
            ws()
            if (js.getOrNull(p) == ')') break
            args.add(value()); ws()
            if (js.getOrNull(p) == ',') p++ else break
        }
        return Call(m.groupValues[1], args)
    }
}
