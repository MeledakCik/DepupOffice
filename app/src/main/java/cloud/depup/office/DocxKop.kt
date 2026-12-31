package cloud.depup.office

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Kop & kaki halaman, nomor halaman, dan daftar isi dokumen Word. Tanpa kelas Android.
 *
 * Kop dan kaki adalah berkas tersendiri di dalam .docx (header1.xml, footer1.xml, …). Masing-masing dibuka sebagai
 * [DocxDocument] kecil yang berbagi gaya & penomoran dengan dokumennya, jadi disunting dan disimpan dengan mesin yang
 * sama. Berkas mana yang tampil di halaman mana ditentukan pengaturan tiap bagian ([KopSect]).
 */

// =============================================================================================
// Isi otomatis (field)
// =============================================================================================

/** Halaman tempat sebuah isi otomatis tampil. */
class PageCtx(
    /** Nomor yang tampil, sesudah "mulai dari" bagiannya; [fmt] = bentuk angkanya. */
    val number: Int, val fmt: String = "decimal",
    val total: Int = 1, val section: Int = 1, val sectionPages: Int = total,
    val name: String = "", val now: Date = Date()
)

/** Isi otomatis yang dikenal: di teks ia satu huruf pengganti ([NOTE_CHAR]) dengan [CharFmt.fld] = instruksinya. */
class DocField private constructor(val kind: Kind, val instr: String, /** Bentuk angkanya; null = mengikuti bagiannya. */ val numFmt: String?, private val picture: String?) {
    enum class Kind { PAGE, NUMPAGES, SECTIONPAGES, SECTION, DATE, TIME, FILENAME, /** w:ptab: jarak lentur ke tengah/kanan area tulis. */ GAP }

    /** Hasilnya berbeda dari halaman ke halaman. */
    val perPage get() = kind == Kind.PAGE || kind == Kind.SECTION || kind == Kind.SECTIONPAGES

    fun label(c: PageCtx): String = when (kind) {
        Kind.PAGE -> number(c.number, numFmt ?: c.fmt)
        Kind.NUMPAGES -> number(c.total, numFmt ?: "decimal")
        Kind.SECTIONPAGES -> number(c.sectionPages, numFmt ?: "decimal")
        Kind.SECTION -> number(c.section, numFmt ?: "decimal")
        Kind.DATE, Kind.TIME -> date(c.now, picture ?: if (kind == Kind.DATE) "dd/MM/yyyy" else "HH:mm")
        Kind.FILENAME -> c.name
        Kind.GAP -> ""
    }

    /** Arah jarak lentur: 0 kiri, 1 tengah, 2 kanan; dan huruf pengisinya ([TabStop.leader]). */
    val gapSide get() = when (instr.drop(1).substringBefore('|')) { "center" -> 1; "right" -> 2; else -> 0 }
    val gapLeader get() = TabStop.leaderOf(instr.substringAfter('|', ""))

    /** Untuk pembaca layar dan daftar pilihan. */
    val spoken get() = when (kind) {
        Kind.PAGE -> "nomor halaman"; Kind.NUMPAGES -> "jumlah halaman"; Kind.SECTIONPAGES -> "jumlah halaman bagian ini"
        Kind.SECTION -> "nomor bagian"; Kind.DATE -> "tanggal hari ini"; Kind.TIME -> "jam sekarang"; Kind.FILENAME -> "nama dokumen"; Kind.GAP -> "jarak"
    }

    companion object {
        const val PAGE = "PAGE"
        const val NUMPAGES = "NUMPAGES"
        const val DATE_LONG = "DATE \\@ \"d MMMM yyyy\""
        const val FILENAME = "FILENAME"

        private val memo = java.util.concurrent.ConcurrentHashMap<String, Any>()
        private val NONE = Any()

        /** null = bukan isi otomatis yang bisa dihitung di sini; teks terakhirnya tampil apa adanya. */
        fun of(instr: String): DocField? = memo.getOrPut(instr) { parse(instr) ?: NONE } as? DocField

        fun gap(side: String, leader: String?) = "\t$side" + if (leader == null || leader == "none") "" else "|$leader"

        private fun parse(raw: String): DocField? {
            if (raw.startsWith("\t")) return DocField(Kind.GAP, raw, null, null)
            val t = raw.trim()
            val name = t.takeWhile { !it.isWhitespace() && it != '\\' }.uppercase(Locale.ROOT)
            val kind = when (name) {
                "PAGE" -> Kind.PAGE; "NUMPAGES" -> Kind.NUMPAGES; "SECTIONPAGES" -> Kind.SECTIONPAGES; "SECTION" -> Kind.SECTION
                "DATE" -> Kind.DATE; "TIME" -> Kind.TIME; "FILENAME" -> Kind.FILENAME
                else -> return null
            }
            // nama berkas lengkap dengan foldernya (\p) atau alamat bersarang tidak dihitung di sini
            if (kind == Kind.FILENAME && Regex("\\\\p\\b", RegexOption.IGNORE_CASE).containsMatchIn(t)) return null
            var fmt: String? = null
            for (m in Regex("\\\\\\*\\s*\"?([A-Za-z]+)").findAll(t)) when (val s = m.groupValues[1]) {
                "roman" -> fmt = "lowerRoman"; "ROMAN", "Roman" -> fmt = "upperRoman"
                "alphabetic" -> fmt = "lowerLetter"; "ALPHABETIC", "Alphabetic" -> fmt = "upperLetter"
                else -> if (s.equals("ArabicDash", true)) fmt = "numberInDash" else if (s.equals("Arabic", true)) fmt = "decimal"
            }
            val pic = Regex("\\\\@\\s*(?:\"([^\"]*)\"|(\\S+))").find(t)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }?.takeIf { it.isNotBlank() }
            return DocField(kind, t, fmt, pic)
        }

        /** Angka [n] dalam bentuk [fmt] (nama bentuk angka Word). */
        fun number(n: Int, fmt: String): String = if (fmt == "numberInDash") "- $n -" else DocxHtml.fmtNum(n, fmt)

        /** [d] menurut pola tanggal Word: hari & bulan ditulis dalam bahasa Indonesia, atau Inggris bila bulannya di depan hari. */
        fun date(d: Date, picture: String): String {
            val sb = StringBuilder(); var i = 0; var end = -1
            // teks biasa yang bersambungan ditulis dalam satu tanda kutip: dua kutip berdempetan berarti tanda kutip itu sendiri
            fun lit(s: String) { if (s.isEmpty()) return; if (end == sb.length) sb.setLength(end - 1) else sb.append('\''); sb.append(s.replace("'", "''")).append('\''); end = sb.length }
            while (i < picture.length) {
                val c = picture[i]
                if (c == '\'') { val e = picture.indexOf('\'', i + 1).let { if (it < 0) picture.length else it }; lit(picture.substring(i + 1, e)); i = e + 1; continue }
                if (c == '\\') { if (i + 1 < picture.length) lit(picture[i + 1].toString()); i += 2; continue }
                if (picture.regionMatches(i, "am/pm", 0, 5, true)) { sb.append('a'); i += 5; continue }
                var j = i; while (j < picture.length && picture[j] == c) j++
                val n = j - i
                when (c) {
                    'd', 'D' -> sb.append(when (n) { 1 -> "d"; 2 -> "dd"; 3 -> "EEE"; else -> "EEEE" })
                    'M' -> sb.append("M".repeat(minOf(n, 4)))
                    'y', 'Y' -> sb.append(if (n <= 2) "yy" else "yyyy")
                    'h', 'H', 'm', 's', 'S' -> sb.append((if (c == 'S') 's' else c).toString().repeat(minOf(n, 2)))
                    else -> lit(picture.substring(i, j))
                }
                i = j
            }
            val month = picture.indexOf("MMM"); val day = picture.indexOfFirst { it == 'd' || it == 'D' }
            val loc = if (month in 0 until day) Locale.ENGLISH else Locale("id", "ID")
            return try { SimpleDateFormat(sb.toString(), loc).format(d) } catch (_: IllegalArgumentException) { SimpleDateFormat("dd/MM/yyyy", loc).format(d) }
        }
    }
}

// =============================================================================================
// Perhentian tab & garis paragraf
// =============================================================================================

/** Perhentian tab pada [pos] twip dari tepi kiri area tulis. */
data class TabStop(val pos: Int, val kind: Int, val leader: Int = 0) {
    val word get() = when (kind) { CENTER -> "center"; RIGHT -> "right"; DECIMAL -> "decimal"; CLEAR -> "clear"; else -> "left" }
    companion object {
        const val LEFT = 0; const val CENTER = 1; const val RIGHT = 2; const val DECIMAL = 3; const val CLEAR = -1
        const val DOT = 1; const val HYPHEN = 2; const val LINE = 3; const val MID = 4
        private val LEADERS = listOf("none", "dot", "hyphen", "underscore", "middleDot")
        fun leaderOf(v: String?): Int = if (v == "heavy") LINE else LEADERS.indexOf(v).coerceAtLeast(0)
        fun leaderWord(l: Int) = LEADERS.getOrElse(l) { "none" }

        /** Perhentian [own] di atas perhentian gayanya: posisi yang sama diganti, "clear" menghapus. */
        fun merge(base: List<TabStop>?, own: List<TabStop>?): List<TabStop>? {
            if (own == null) return base
            if (base == null) return own
            val m = java.util.TreeMap<Int, TabStop>()
            for (t in base) m[t.pos] = t
            for (t in own) if (t.kind == CLEAR) m.keys.filter { kotlin.math.abs(it - t.pos) <= 2 }.forEach { m.remove(it) } else m[t.pos] = t
            return m.values.toList()
        }
    }
}

/** Satu garis tepi paragraf: [sz] dalam 1/8 pt, [space] pt dari teks. */
data class ParaLine(val style: String, val sz: Int, val space: Int, val color: Int?)
data class ParaEdges(val top: ParaLine? = null, val left: ParaLine? = null, val bottom: ParaLine? = null, val right: ParaLine? = null, val between: ParaLine? = null) {
    val any get() = top != null || left != null || bottom != null || right != null
}

/**
 * Aturan jarak antarparagraf menurut pengaturan dokumennya; ikut menentukan apa yang jatuh di halaman mana.
 * [sums] = "sesudah" dan "sebelum" dijumlahkan; bawaan Word memakai yang terbesar di antara keduanya.
 * [keepTop] = dokumen Word 2010 ke bawah: jarak "sebelum" tetap berlaku di puncak halaman yang sengaja dibuka (ganti
 * halaman, bagian baru). Selain itu, dan sejak Word 2013 selalu, jarak itu hilang di puncak halaman kedua dan seterusnya.
 */
data class SpaceRule(val sums: Boolean = false, val keepTop: Boolean = false) {
    fun gap(after: Int, before: Int) = if (sums) after + before else maxOf(after, before)
    companion object {
        /** [settings] = isi settings.xml; null = berkasnya tidak ada. */
        fun of(settings: String?): SpaceRule {
            if (settings == null) return SpaceRule(keepTop = true)
            val html = Regex("<(?:\\w+:)?doNotUseHTMLParagraphAutoSpacing\\b([^>]*)>").find(settings)?.groupValues?.get(1)
            val mode = Regex("<(?:\\w+:)?compatSetting\\b[^>]*>").findAll(settings).map { it.value }.firstOrNull { it.contains("\"compatibilityMode\"") }?.let { Regex("\\bval=\"(\\d+)\"").find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 12
            return SpaceRule(html != null && !Regex("val=\"(0|false|off)\"").containsMatchIn(html), mode < 15)
        }
    }
}

// =============================================================================================
// Kop & kaki per bagian
// =============================================================================================

/** Tempat sebuah kop/kaki: biasa, halaman pertama, atau halaman genap. */
enum class KopSlot(val foot: Boolean, val type: String) {
    HEAD(false, "default"), HEAD_FIRST(false, "first"), HEAD_EVEN(false, "even"),
    FOOT(true, "default"), FOOT_FIRST(true, "first"), FOOT_EVEN(true, "even");
    val label get() = (if (foot) "Kaki halaman" else "Kop halaman") + when (type) { "first" -> " pertama"; "even" -> " genap"; else -> "" }
    /** Tempat yang sama di tepi seberangnya. */
    val twin get() = of(!foot, type)
    companion object { fun of(foot: Boolean, type: String) = entries.first { it.foot == foot && it.type == type } }
}

/** Pengaturan kop & kaki satu bagian (section). Tidak pernah diubah di tempat. */
data class KopSect(
    /** Kop yang ditulis di bagian ini sendiri: tempat → kunci isinya. Yang tidak ada mengikuti bagian sebelumnya. */
    val own: Map<KopSlot, String> = emptyMap(),
    val titlePg: Boolean = false,
    /** Nomor halaman pertama bagian ini; null = meneruskan bagian sebelumnya. */
    val start: Int? = null, val fmt: String = "decimal",
    /** Jarak kop dari tepi atas & kaki dari tepi bawah kertas (twip). */
    val head: Int = 720, val foot: Int = 720,
    /** Bagian ini menyambung di halaman yang sama (bukan mulai di halaman baru). */
    val cont: Boolean = false,
    /** Selalu mulai di halaman ganjil (1) atau genap (2); nomornya melompat bila perlu. */
    val side: Int = 0
)

/** Susunan kop seluruh dokumen. Diganti utuh, tidak pernah diubah di tempat. */
data class KopState(val sects: List<KopSect>, val evenOdd: Boolean = false) {
    /** Kunci isi yang tampil di [slot] bagian [k], mengikuti bagian sebelumnya bila tidak punya sendiri; null = kosong. */
    fun ref(k: Int, slot: KopSlot): String? { for (i in minOf(k, sects.lastIndex) downTo 0) sects[i].own[slot]?.let { return it }; return null }

    /** Bagian [k] memakai kop [slot] milik bagian sebelumnya. */
    fun follows(k: Int, slot: KopSlot) = k > 0 && slot !in sects[k].own && ref(k, slot) != null

    /** Tempat kop halaman bernomor [number] di bagian [k]; [first] = halaman pertama bagian itu. */
    fun slot(k: Int, first: Boolean, number: Int, foot: Boolean): KopSlot = when {
        first && sects.getOrNull(k)?.titlePg == true -> KopSlot.of(foot, "first")
        evenOdd && number % 2 == 0 -> KopSlot.of(foot, "even")
        else -> KopSlot.of(foot, "default")
    }

    fun with(k: Int, s: KopSect) = copy(sects = sects.toMutableList().also { it[k] = s })

    /** Tempat-tempat yang benar-benar dipakai bagian [k] dengan pengaturan sekarang. */
    fun slots(k: Int, foot: Boolean): List<KopSlot> = listOfNotNull(
        KopSlot.of(foot, "first").takeIf { sects.getOrNull(k)?.titlePg == true }, KopSlot.of(foot, "default"), KopSlot.of(foot, "even").takeIf { evenOdd })

    /** Semua isi yang dirujuk bagian mana pun. */
    val used: Set<String> get() = sects.flatMapTo(LinkedHashSet()) { it.own.values }

    /** Nomor yang tampil di sebuah lembar bagian [k]; [before] = nomor lembar sebelumnya (null = lembar pertama), [opens] = lembar pertama bagian itu. */
    fun number(k: Int, before: Int?, opens: Boolean): Int {
        val s = sects.getOrNull(k) ?: return (before ?: 0) + 1
        if (before == null || opens) s.start?.let { return it }
        val n = (before ?: 0) + 1
        return if (opens && (s.side == 1 && n % 2 == 0 || s.side == 2 && n % 2 != 0)) n + 1 else n
    }
}

/** Letak nomor halaman yang dipasang sekali ketuk. */
data class PageNo(
    val foot: Boolean = true, /** 0 kiri, 1 tengah, 2 kanan. */ val side: Int = 1,
    val pattern: Int = 0, val fmt: String = "decimal", val start: Int = 1, val skipFirst: Boolean = false
) {
    companion object {
        /** Pola tulisannya: teks biasa berselang-seling dengan instruksi isi otomatis (diawali `=`). */
        val PATTERNS: List<List<String>> = listOf(
            listOf("=PAGE"), listOf("Halaman ", "=PAGE"), listOf("Halaman ", "=PAGE", " dari ", "=NUMPAGES"),
            listOf("=PAGE", " / ", "=NUMPAGES"), listOf("- ", "=PAGE", " -"), listOf("Hal. ", "=PAGE")
        )
        val FORMATS = listOf("decimal", "lowerRoman", "upperRoman", "lowerLetter", "upperLetter")
        fun sample(p: Int, fmt: String, n: Int = 1, total: Int = 12): String = PATTERNS[p].joinToString("") { s ->
            if (s.startsWith("=")) DocField.of(s.drop(1))!!.label(PageCtx(n, fmt, total)) else s
        }
    }
}

// =============================================================================================
// Daftar isi
// =============================================================================================

/** Judul di dokumen: tingkat 1–9, nomor daftarnya ("1.2"), dan teksnya tanpa ganti baris. */
class Heading(val para: EPara, val level: Int, val num: String, val title: String)

/** Satu baris daftar isi. [place] = penanda judul yang dituju (tanpa `#`). */
data class TocEntry(val level: Int, val num: String, val title: String, val page: String, val place: String) {
    fun sameText(o: TocEntry) = level == o.level && num == o.num && title == o.title
}

/** Isi & bentuk sebuah daftar isi. */
data class TocSpec(
    val from: Int = 1, val to: Int = 3, val pages: Boolean = true, /** Pengisi jarak ke nomor halaman ([TabStop.leader]). */ val leader: Int = TabStop.DOT,
    /** Saklar lain dari instruksi aslinya yang dipertahankan apa adanya. */
    val extra: String = "\\h \\z \\u"
) {
    val instr get() = " TOC \\o \"$from-$to\"" + (if (pages) "" else " \\n") + (if (extra.isEmpty()) "" else " $extra") + " "

    companion object {
        /** null = daftar yang tidak disusun dari judul (daftar gambar, daftar tabel, indeks) atau tidak dikenal. */
        fun of(instr: String): TocSpec? {
            val t = instr.trim()
            if (!t.startsWith("TOC", true) || t.length > 3 && !t[3].isWhitespace() && t[3] != '\\') return null
            var from = 1; var to = 9; var pages = true; var ok = false
            val extra = ArrayList<String>()
            for (m in Regex("\\\\([A-Za-z])\\s*(\"[^\"]*\"|[^\\\\\\s]\\S*)?").findAll(t.drop(3))) {
                val arg = m.groupValues[2].trim('"')
                when (m.groupValues[1].lowercase()) {
                    "o" -> { ok = true; Regex("(\\d)\\s*-\\s*(\\d)").find(arg)?.let { from = it.groupValues[1].toInt().coerceIn(1, 9); to = it.groupValues[2].toInt().coerceIn(from, 9) } }
                    "u" -> { ok = true; extra.add("\\u") }
                    "n" -> { pages = false; if (arg.isNotEmpty()) return null }      // hanya sebagian tingkat yang tanpa nomor
                    "c", "a", "f", "b", "d", "s", "l" -> return null
                    "t" -> return null                                                // gaya khusus: susunannya milik pembuat dokumen
                    else -> extra.add(m.value.trim())
                }
            }
            return if (ok) TocSpec(from, to, pages, TabStop.DOT, extra.joinToString(" ")) else null
        }
    }
}

/** Kolom nomor di daftar isi. */
object TocGap {
    /** Lebar [s] dalam em, batas atas untuk Calibri, Arial, dan Times New Roman (yang huruf besarnya jauh lebih lebar). */
    fun em(s: String): Double = s.sumOf { c ->
        when (c) {
            in '0'..'9' -> 0.556; ' ', '.', ',', ':', '-', '(', ')', '/', '\u00A0' -> 0.333
            'I', 'i', 'j', 'l', 't', 'f' -> 0.39; 'M', 'W', 'm', 'w' -> 0.944
            in 'A'..'Z' -> 0.75; in 'a'..'z' -> 0.556; else -> if (c.code >= 0x2E80) 1.0 else 0.6
        }
    }

    /** Jarak (twip) dari nomor ke judulnya di tingkat [level]: [em] = nomor terlebarnya, [pt] = ukuran hurufnya. Kelipatan 220, paling sedikit sebesar bawaan Word. */
    fun twips(level: Int, em: Double, pt: Float): Int = maxOf(440 + 220 * (level - 1).coerceIn(0, 2), (kotlin.math.ceil((em + 0.45) * pt * 20 / 220) * 220).toInt())
}

/**
 * Daftar isi: satu blok utuh, bukan paragraf yang bisa diketik. Isinya mengikuti judul-judul dokumen; di berkas ia tetap
 * field TOC asli sehingga Word bisa memperbaruinya sendiri. [origin] = daftar isi asli; -1 = baru.
 */
class EToc(val origin: Int, /** Diganti utuh, tidak pernah diubah di tempat. */ var entries: List<TocEntry>, var spec: TocSpec,
    /** Nomornya dihitung dari halaman di sini; false = masih memakai nomor bawaan berkasnya ([TocNumbers]). */ var counted: Boolean = origin < 0) : EBlock() {
    override fun deepCopy() = EToc(origin, entries, spec, counted)
    override fun freeze() = EToc(origin, entries, spec, counted).also { it.src = this }
    /** Isi yang ditulis ke berkas sama. */
    fun same(o: EToc) = origin == o.origin && entries == o.entries && spec == o.spec
}

/**
 * Nomor halaman di daftar isi. Berkas dari Word membawa nomor hasil hitungan Word sendiri: selama sebuah judul tidak
 * berpindah lembar, nomor itu dipertahankan apa adanya; sesudah berpindah, nomornya ikut sejauh pergeserannya.
 */
class TocNumbers {
    private class Seen(val text: String, val sheet: Int, val drift: Int)
    private val seen = HashMap<String, Seen>()

    /** Catat nomor-nomor yang dibawa berkas. [sheet] = lembar judul yang dituju; [number] & [fmt] = nomor lembar itu di sini. */
    fun learn(entries: List<TocEntry>, sheet: (TocEntry) -> Int?, number: (Int) -> Int, fmt: (Int) -> String) {
        for (e in entries) {
            if (e.page.isEmpty() || e.place.isEmpty()) continue
            val s = sheet(e) ?: continue
            seen[e.place] = Seen(e.page, s, numberIn(e.page, fmt(s))?.let { it - number(s) } ?: 0)
        }
    }

    /** Nomor untuk judul [place] di lembar [sheet]. [before] = judul-judul sebelumnya: judul baru mengikuti pergeseran yang terdekat di atasnya. */
    fun label(place: String, sheet: Int, number: Int, fmt: String, before: List<String>): String {
        val own = seen[place]
        if (own != null && own.sheet == sheet) return own.text
        val d = (own ?: before.asReversed().firstNotNullOfOrNull { seen[it] })?.drift ?: 0
        return DocField.number(maxOf(number + d, if (number < 1) number else 1), fmt)
    }

    companion object {
        /** Angka di balik tulisan nomor halaman ("iv" → 4); null = tidak terbaca. */
        fun numberIn(s: String, fmt: String): Int? {
            val t = s.trim().trim('-').trim()
            if (t.isEmpty()) return null
            t.toIntOrNull()?.let { return it }
            return when (fmt) {
                "lowerRoman", "upperRoman" -> {
                    val v = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100, 'd' to 500, 'm' to 1000)
                    val n = t.lowercase().map { v[it] ?: return null }
                    n.indices.sumOf { if (it + 1 < n.size && n[it] < n[it + 1]) -n[it] else n[it] }.takeIf { DocxHtml.fmtNum(it, fmt).equals(t, true) }
                }
                "lowerLetter", "upperLetter" -> if (t.lowercase().all { it in 'a'..'z' && it == t[0].lowercaseChar() }) (t[0].lowercaseChar() - 'a' + 1) + 26 * (t.length - 1) else null
                else -> null
            }
        }
    }
}

/** Mengenali judul pada dokumen yang judulnya hanya ditebalkan atau dibesarkan, bukan bergaya Judul. */
object HeadingGuess {
    class Hit(val at: Int, val level: Int, /** Paragraf berikutnya adalah lanjutan judul ini ("BAB I" lalu "PENDAHULUAN"). */ val joinNext: Boolean)
    /** Ciri satu paragraf isi dokumen. */
    class Line(val text: String, val bold: Boolean, val size: Int, val centered: Boolean, val styled: Boolean, val list: Boolean, val inTable: Boolean = false)

    private val CHAPTER = Regex("^(BAB|BAGIAN|CHAPTER|PASAL)\\s+([IVXLCDM]+|\\d+|[A-Z])\\b[.:]?", RegexOption.IGNORE_CASE)
    private val NUMBERED = Regex("^(\\d+(?:\\.\\d+)*)[.)]?\\s+\\S")
    private val LETTERED = Regex("^([A-Z]|[IVX]+)\\.\\s+\\S")
    private val KNOWN = setOf("pendahuluan", "kata pengantar", "daftar pustaka", "kesimpulan", "penutup", "saran", "abstrak", "abstract", "lampiran", "latar belakang",
        "rumusan masalah", "tujuan", "manfaat", "tinjauan pustaka", "metodologi", "pembahasan", "hasil dan pembahasan", "references", "introduction", "conclusion")
    /** Bagian depan yang lazim masuk daftar isi, sebelum BAB I. */
    private val FRONT = setOf("kata pengantar", "abstrak", "abstract", "daftar tabel", "daftar gambar", "daftar lampiran", "daftar singkatan", "lembar pengesahan", "halaman pengesahan", "lembar persetujuan",
        "halaman persetujuan", "pernyataan keaslian", "motto", "motto dan persembahan", "persembahan", "ucapan terima kasih", "ringkasan", "summary")

    fun find(lines: List<Line>): List<Hit> {
        val body = lines.filter { it.text.length > 60 && !it.inTable }.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key
            ?: lines.filter { it.text.isNotBlank() }.groupingBy { it.size }.eachCount().maxByOrNull { it.value }?.key ?: 22
        class C(val i: Int, val rank: Int)       // rank: tingkat bila jelas dari nomornya; 0 = ditentukan dari ukurannya
        val out = ArrayList<C>(); val join = HashSet<Int>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]; val t = l.text.trim()
            if (l.styled || l.inTable || t.isEmpty() || t.length > 110 || t.count { it == '\n' } > 2 || t.last() in ".,;" && !NUMBERED.containsMatchIn(t) && !CHAPTER.containsMatchIn(t) || !t.any { it.isLetter() }) { i++; continue }
            val caps = t.count { it.isLetter() } >= 3 && t.none { it.isLowerCase() }
            val strong = l.bold || l.size >= body + 3
            val num = NUMBERED.find(t)
            val ch = CHAPTER.find(t)
            if (ch != null && t.length <= 90 && (strong || caps || l.centered)) {
                out.add(C(i, 1))
                // "BAB I" sendirian: judul babnya di paragraf berikutnya
                val n = lines.getOrNull(i + 1)
                if (t.removePrefix(ch.value).isBlank() && n != null && !n.inTable && !n.styled && n.text.isNotBlank() && n.text.length <= 110 && CHAPTER.find(n.text.trim()) == null && NUMBERED.find(n.text.trim()) == null &&
                    (n.bold == l.bold && n.size == l.size || n.text.none { it.isLowerCase() })) { join.add(i); i += 2; continue }
            } else if (num != null && !l.list && t.last() !in ".;," && (strong || num.groupValues[1].contains('.') && t.length <= 80)) out.add(C(i, num.groupValues[1].count { it == '.' } + 1))
            else if (!l.list && LETTERED.containsMatchIn(t) && strong && t.length <= 90) out.add(C(i, 0))
            else if (!l.list && strong && t.length <= 90 && (l.bold || l.size >= body + 4)) out.add(C(i, 0))
            else if (!l.list && t.lowercase() in KNOWN && (caps || strong || l.centered)) out.add(C(i, 0))
            i++
        }
        if (out.isEmpty()) return emptyList()
        // tanpa nomor: tingkatnya dari ukuran huruf, lalu kapital/tengah. Bab bernomor (BAB I) selalu paling atas.
        val hasChapter = out.any { it.rank == 1 && CHAPTER.containsMatchIn(lines[it.i].text.trim()) }
        val sizes = out.filter { it.rank == 0 }.map { lines[it.i].size }.distinct().sortedDescending()
        val numberedTop = out.filter { it.rank > 0 && !CHAPTER.containsMatchIn(lines[it.i].text.trim()) }.minOfOrNull { it.rank } ?: 1
        val first = out.first()
        val hits = ArrayList<Hit>()
        for (c in out) {
            val l = lines[c.i]; val t = l.text.trim()
            val chapter = CHAPTER.containsMatchIn(t)
            val caps = t.none { it.isLowerCase() }
            val lv = when {
                chapter -> 1
                c.rank > 0 -> c.rank - numberedTop + if (hasChapter) 2 else 1
                else -> { val s = sizes.indexOf(l.size); if (hasChapter) (if (caps || l.centered) 1 else 2 + s) else 1 + s + (if (s == 0 && !caps && out.any { o -> o.rank == 0 && lines[o.i].size == l.size && lines[o.i].text.none { it.isLowerCase() } }) 1 else 0) }
            }
            hits.add(Hit(c.i, lv.coerceIn(1, 3), c.i in join))
        }
        // baris paling awal yang berdiri sendiri biasanya judul dokumen (sampul), bukan bab
        if (hits.size > 2 && first.i <= 1 && first.rank == 0 && !hasChapter && lines[first.i].centered && lines[first.i].size >= (sizes.firstOrNull() ?: 0) && out.count { it.rank == 0 && lines[it.i].size == lines[first.i].size } == 1) hits.removeAt(0)
        // sebelum bab pertama hanya bagian depan yang dikenal; sisanya tulisan sampul (judul, nama, kampus)
        if (hasChapter) {
            val from = out.first { CHAPTER.containsMatchIn(lines[it.i].text.trim()) }.i
            hits.removeAll { it.at < from && lines[it.at].text.trim().lowercase() !in FRONT }
        }
        // tingkat yang terlewati dirapatkan: 1 dan 3 menjadi 1 dan 2
        val used = hits.map { it.level }.distinct().sorted()
        return hits.map { Hit(it.at, used.indexOf(it.level) + 1, it.joinNext) }
    }
}

/** Kop surat: identitas organisasi di kepala surat. [logo]/[logo2] = PNG/JPEG beserta ukurannya. */
data class LetterHead(
    val parent: String = "", val name: String = "", val address: String = "", val contact: String = "",
    val logo: Logo? = null, val logo2: Logo? = null, /** 0 tanpa garis, 1 tipis, 2 tebal, 3 tebal-tipis. */ val line: Int = 3
) {
    class Logo(val bytes: ByteArray, val ext: String, val w: Int, val h: Int)
    /** Nama yang tampil di daftar kop tersimpan. */
    val title get() = name.trim().ifEmpty { parent.trim() }.ifEmpty { address.trim().substringBefore('\n') }.ifEmpty { "Tanpa nama" }
    val empty get() = parent.isBlank() && name.isBlank() && address.isBlank() && contact.isBlank() && logo == null && logo2 == null
}

/** Perubahan kop & nomor halaman pada dokumen, tanpa layar. */
object KopEdit {
    private const val P = '\u0001'; private const val N = '\u0002'
    private val NUMBER = Regex("(?:(?:halaman|hal\\.?|hlm\\.?|page|pg\\.?)[ \\u00A0]*)?(?:[-–—][ ]*)?$P(?:[ ]*(?:dari|of|/|\\|)[ ]*$N)?(?:[ ]*[-–—](?![\\p{L}\\p{N}]))?", RegexOption.IGNORE_CASE)

    private fun kindAt(p: EPara, i: Int) = if (p.text[i] == NOTE_CHAR) p.fmts.getOrNull(i)?.fld?.let(DocField::of)?.kind else null
    fun hasNumber(d: DocxDocument) = d.allParas().any { p -> p.text.indices.any { kindAt(p, it) == DocField.Kind.PAGE } }

    /** Lepas nomor halaman beserta tulisan pengiringnya ("Halaman … dari …"); isi lain dibiarkan. */
    fun removeNumbers(d: DocxDocument): Boolean {
        var any = false
        for (p in d.allParas()) {
            if (p.text.indices.none { kindAt(p, it) == DocField.Kind.PAGE }) continue
            val s = String(CharArray(p.text.length) { i -> when (kindAt(p, i)) { DocField.Kind.PAGE -> P; DocField.Kind.NUMPAGES -> N; else -> p.text[i] } })
            for (m in NUMBER.findAll(s).toList().reversed()) { p.text = p.text.removeRange(m.range); p.fmts = (p.fmts.toList().subList(0, m.range.first) + p.fmts.toList().subList(m.range.last + 1, p.fmts.size)).toTypedArray(); any = true }
            // baris yang tadinya hanya berisi nomor ikut hilang
            if (p.text.isBlank() && p.images.isEmpty() && !p.hasObject && p.pf.edges?.any != true && d.body.size > 1 && d.body.last() !== p && !p.locked) d.body.remove(p)
        }
        return any
    }

    /** Tulis nomor [no] di isi kop/kaki [d]: di barisnya sendiri, tanpa menyentuh isi lain. */
    fun placeNumber(d: DocxDocument, no: PageNo) {
        val t = StringBuilder(); val f = ArrayList<CharFmt>()
        for (s in PageNo.PATTERNS[no.pattern]) if (s.startsWith("=")) { t.append(NOTE_CHAR); f.add(CharFmt(fld = s.drop(1))) } else { t.append(s); repeat(s.length) { f.add(CharFmt.EMPTY) } }
        val free = d.body.lastOrNull { it is EPara && it.text.isBlank() && it.images.isEmpty() && !it.hasObject && it.pf.edges?.any != true } as? EPara
        val p = free ?: EPara(-1, "", emptyArray(), ParaFmt(style = d.styles.builtin(if (d.isFoot) "footer" else "header"))).also { d.body.add(it) }
        p.text = t.toString(); p.fmts = f.toTypedArray(); p.pf = p.pf.copy(align = no.side)
    }

    /** Isi di [slot] bagian [k] yang boleh diubah: dibuat bila belum ada; dipisah dari bagian lain bila [alone]. */
    fun own(b: DocxDocument, k: Int, slot: KopSlot, alone: Boolean = false): String {
        val key = b.kop.ref(k, slot)
        if (key == null) {
            // kop yang belum ada berlaku untuk seluruh dokumen, kecuali diminta khusus bagian ini
            val at = if (alone || slot.type == "first") k else 0
            return b.newStory(slot.foot).also { n -> b.kop = b.kop.with(at, b.kop.sects[at].let { it.copy(own = it.own + (slot to n)) }) }
        }
        val shared = b.kop.sects.indices.any { it != k && b.kop.ref(it, slot) == key }
        if (!alone || !shared) return key
        val n = b.copyStory(key)
        // bagian sesudahnya yang selama ini ikut tetap memakai isi yang lama
        if (k + 1 < b.kop.sects.size && slot !in b.kop.sects[k + 1].own) b.kop = b.kop.with(k + 1, b.kop.sects[k + 1].let { it.copy(own = it.own + (slot to key)) })
        b.kop = b.kop.with(k, b.kop.sects[k].let { it.copy(own = it.own + (slot to n)) })
        return n
    }

    /** Halaman pertama bagian [k] dibedakan; [keep]: isinya disalin dari kop & kaki biasa, supaya yang hilang hanya yang diminta. */
    fun splitFirst(b: DocxDocument, k: Int, keep: Boolean) {
        if (b.kop.sects[k].titlePg) return
        b.kop = b.kop.with(k, b.kop.sects[k].copy(titlePg = true))
        if (keep) for (foot in listOf(false, true)) {
            val first = KopSlot.of(foot, "first")
            if (first in b.kop.sects[k].own) continue
            val key = b.kop.ref(k, KopSlot.of(foot, "default")) ?: continue
            if (b.story(key)?.blank != false) continue
            val n = b.copyStory(key); b.kop = b.kop.with(k, b.kop.sects[k].let { it.copy(own = it.own + (first to n)) })
        }
    }

    /** Pasang nomor halaman [no] di seluruh dokumen, menggantikan yang lama. */
    fun setNumber(b: DocxDocument, no: PageNo) {
        b.kop.used.forEach { k -> b.story(k)?.let(::removeNumbers) }
        b.kop = b.kop.copy(sects = b.kop.sects.mapIndexed { i, s -> s.copy(fmt = no.fmt, start = if (i == 0) no.start.takeIf { it != 1 } else s.start) })
        if (no.skipFirst) splitFirst(b, 0, true)
        val done = HashSet<String>()
        for (k in b.kop.sects.indices) for (slot in b.kop.slots(k, no.foot)) {
            if (slot.type == "first" && no.skipFirst) continue
            val key = own(b, k, slot)
            if (done.add(key)) placeNumber(b.story(key)!!, no)
        }
    }

    fun clearNumber(b: DocxDocument) { b.kop.used.forEach { k -> b.story(k)?.let(::removeNumbers) } }

    /** Pengaturan nomor halaman yang terpasang sekarang; null = belum ada. */
    fun numberOf(b: DocxDocument): PageNo? {
        for (foot in listOf(true, false)) for (type in listOf("default", "even", "first")) {
            val d = b.storyAt(0, KopSlot.of(foot, type)) ?: b.kop.sects.indices.firstNotNullOfOrNull { b.storyAt(it, KopSlot.of(foot, type)) } ?: continue
            val p = d.allParas().firstOrNull { p -> p.text.indices.any { kindAt(p, it) == DocField.Kind.PAGE } } ?: continue
            val s = p.text.indices.joinToString("") { i -> when (kindAt(p, i)) { DocField.Kind.PAGE -> "=PAGE"; DocField.Kind.NUMPAGES -> "=NUMPAGES"; else -> p.text[i].toString() } }.trim()
            val pat = PageNo.PATTERNS.indexOfFirst { it.joinToString("") == s }
            val first = b.storyAt(0, KopSlot.of(foot, "first"))
            return PageNo(foot, (d.effPara(p.pf).align ?: 0).coerceIn(0, 2), pat.coerceAtLeast(0), b.kop.sects[0].fmt, b.kop.sects[0].start ?: 1, b.kop.sects[0].titlePg && (first == null || !hasNumber(first)))
        }
        return null
    }

    /** Pasang kop surat [l]: di halaman pertama saja, atau di semua halaman. */
    fun setLetter(b: DocxDocument, l: LetterHead, firstOnly: Boolean) {
        val (xml, media) = KopXml.letter(l, b.page?.textWidth ?: 9026, b.styles.builtin("header"))
        val key = b.newStory(false, xml, media)
        // kaki halaman pertama (mis. nomor halaman) tetap ada
        if (firstOnly) splitFirst(b, 0, true)
        val slot = if (firstOnly) KopSlot.HEAD_FIRST else KopSlot.HEAD
        b.kop = b.kop.with(0, b.kop.sects[0].let { it.copy(own = it.own + (slot to key)) })
        if (!firstOnly) { if (b.kop.sects[0].titlePg) b.kop = b.kop.with(0, b.kop.sects[0].let { it.copy(own = it.own + (KopSlot.HEAD_FIRST to b.copyStory(key))) }); if (b.kop.evenOdd) b.kop = b.kop.with(0, b.kop.sects[0].let { it.copy(own = it.own + (KopSlot.HEAD_EVEN to b.copyStory(key))) }) }
    }
}

internal object KopXml {
    private const val NS = "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\""

    /** Isi kop surat [l] selebar [width] twip dan gambar-gambarnya. Logo & teks disejajarkan dengan tabel tak bergaris. */
    fun letter(l: LetterHead, width: Int, style: String): Pair<String, List<PartWriter.Media>> {
        val media = ArrayList<PartWriter.Media>()
        val st = "<w:pStyle w:val=\"${XmlLite.esc(style)}\"/>"
        fun para(t: String, sz: Int, bold: Boolean, after: Int = 0) = "<w:p><w:pPr>$st<w:spacing w:after=\"$after\"/><w:jc w:val=\"center\"/></w:pPr><w:r><w:rPr>${if (bold) "<w:b/><w:bCs/>" else ""}<w:sz w:val=\"$sz\"/><w:szCs w:val=\"$sz\"/></w:rPr><w:t xml:space=\"preserve\">${XmlLite.esc(t)}</w:t></w:r></w:p>"
        fun logo(g: LetterHead.Logo, left: Boolean): String {
            val i = media.size + 1; val id = "rIdKop${System.nanoTime() % 1000000}$i"
            media.add(PartWriter.Media(id, "depup_logo_${System.currentTimeMillis()}_$i.${g.ext}", g.ext, g.bytes))
            // setinggi ± 2 cm, tidak lebih lebar dari kolomnya
            var cy = 720000L; var cx = cy * g.w.coerceAtLeast(1) / g.h.coerceAtLeast(1)
            if (cx > 1000000) { cx = 1000000; cy = cx * g.h.coerceAtLeast(1) / g.w.coerceAtLeast(1) }
            return "<w:p><w:pPr>$st<w:jc w:val=\"${if (left) "left" else "right"}\"/></w:pPr><w:r><w:drawing><wp:inline $NS distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"${9000 + i}\" name=\"Logo $i\" descr=\"Logo\"/>" +
                "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic><pic:nvPicPr><pic:cNvPr id=\"${9000 + i}\" name=\"Logo $i\"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed=\"$id\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
                "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"
        }
        val lines = ArrayList<String>()
        if (l.parent.isNotBlank()) lines.add(para(l.parent.trim(), 26, true))
        if (l.name.isNotBlank()) lines.add(para(l.name.trim(), 34, true))
        for (t in l.address.trim().split('\n') + l.contact.trim().split('\n')) if (t.isNotBlank()) lines.add(para(t.trim(), 20, false))
        if (lines.isEmpty()) lines.add(para("", 20, false))
        val sb = StringBuilder()
        if (l.logo != null || l.logo2 != null) {
            val side = 1600; val cols = listOfNotNull(side.takeIf { l.logo != null }, width - side * listOfNotNull(l.logo, l.logo2).size, side.takeIf { l.logo2 != null })
            fun cell(w: Int, x: String) = "<w:tc><w:tcPr><w:tcW w:w=\"$w\" w:type=\"dxa\"/><w:vAlign w:val=\"center\"/></w:tcPr>$x</w:tc>"
            val none = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { "<w:$it w:val=\"nil\"/>" }
            sb.append("<w:tbl><w:tblPr><w:tblW w:w=\"$width\" w:type=\"dxa\"/><w:tblBorders>$none</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:left w:w=\"0\" w:type=\"dxa\"/><w:right w:w=\"0\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid>")
            cols.forEach { sb.append("<w:gridCol w:w=\"$it\"/>") }
            sb.append("</w:tblGrid><w:tr>")
            l.logo?.let { sb.append(cell(side, logo(it, true))) }
            sb.append(cell(cols[if (l.logo != null) 1 else 0], lines.joinToString("")))
            l.logo2?.let { sb.append(cell(side, logo(it, false))) }
            sb.append("</w:tr></w:tbl>")
        } else lines.forEach { sb.append(it) }
        val rule = when (l.line) { 1 -> ParaLine("single", 6, 1, 0); 2 -> ParaLine("single", 18, 1, 0); 3 -> ParaLine("thickThinSmallGap", 18, 1, 0); else -> null }
        // baris tipis pembawa garis; sesudahnya jarak kecil sebelum isi surat
        val bdr = rule?.let { "<w:pBdr><w:bottom w:val=\"${it.style}\" w:sz=\"${it.sz}\" w:space=\"${it.space}\" w:color=\"000000\"/></w:pBdr>" }.orEmpty()
        sb.append("<w:p><w:pPr>$st$bdr<w:spacing w:after=\"160\" w:line=\"100\" w:lineRule=\"exact\"/></w:pPr></w:p>")
        return sb.toString() to media
    }

    /** Anak w:settings yang menurut skema mendahului w:evenAndOddHeaders. */
    private val BEFORE = setOf("writeProtection", "view", "zoom", "removePersonalInformation", "removeDateAndTime", "doNotDisplayPageBoundaries", "displayBackgroundShape",
        "printPostScriptOverText", "printFractionalCharacterWidth", "printFormsData", "embedTrueTypeFonts", "embedSystemFonts", "saveSubsetFonts", "saveFormsData", "mirrorMargins",
        "alignBordersAndEdges", "bordersDoNotSurroundHeader", "bordersDoNotSurroundFooter", "gutterAtTop", "hideSpellingErrors", "hideGrammaticalErrors", "activeWritingStyle", "proofState",
        "formsDesign", "attachedTemplate", "linkStyles", "stylePaneFormatFilter", "stylePaneSortMethod", "documentType", "mailMerge", "revisionView", "trackRevisions", "doNotTrackMoves",
        "doNotTrackFormatting", "documentProtection", "autoFormatOverride", "styleLockTheme", "styleLockQFSet", "defaultTabStop", "autoHyphenation", "consecutiveHyphenLimit",
        "hyphenationZone", "doNotHyphenateCaps", "showEnvelope", "summaryLength", "clickAndTypeStyle", "defaultTableStyle")

    /** settings.xml [xml] (null = belum ada) dengan kop genap berbeda dinyalakan atau dimatikan; yang lain tidak disentuh. */
    fun settings(xml: String?, on: Boolean): String = flag(xml, "evenAndOddHeaders", on, BEFORE)
    /** settings.xml [xml] dengan pelacakan perubahan dinyalakan atau dimatikan. */
    fun tracking(xml: String?, on: Boolean): String = flag(xml, "trackRevisions", on, EARLIER)
    private val EARLIER = BEFORE.takeWhile { it != "trackRevisions" }.toSet()
    fun has(xml: String, name: String) = Regex("<(?:\\w+:)?$name\\b([^>]*)>").find(xml)?.let { m -> Regex("\\bval=[\"']([^\"']*)").find(m.groupValues[1])?.groupValues?.get(1).let { it == null || !Fmt.isOff(it) } } == true
    /** Berkas yang hanya boleh diubah dengan perubahan terlacak. */
    fun tracksOnly(xml: String) = Regex("<(?:\\w+:)?documentProtection\\b([^>]*)>").find(xml)?.groupValues?.get(1)?.let { a -> a.contains(Regex("\\bedit=[\"']trackedChanges[\"']")) && Regex("\\benforcement=[\"']([^\"']*)").find(a)?.groupValues?.get(1).let { it != null && !Fmt.isOff(it) } } == true

    private fun flag(xml: String?, name: String, on: Boolean, before: Set<String>): String {
        if (xml == null) return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<w:settings xmlns:w=\"${AnnoXml.NS_W}\">${if (on) "<w:$name/>" else ""}</w:settings>"
        val toks = XmlLite.tokenize(xml); val w = mainPrefix(toks)
        val me = "<${Fmt.q(w, name)}/>"
        val sb = StringBuilder(xml.length + 40); var depth = 0; var skip = -1; var done = !on
        for (t in toks) {
            val l = XmlLite.local(t.name)
            if (skip >= 0) { if (t.kind == XTok.START) depth++ else if (t.kind == XTok.END) { depth--; if (depth == skip) skip = -1 }; continue }
            when (t.kind) {
                XTok.START, XTok.EMPTY -> {
                    if (depth == 1 && l == name) { if (t.kind == XTok.START) { skip = depth; depth++ }; continue }
                    if (depth == 1 && !done && l !in before) { sb.append(me); done = true }
                    if (depth == 0 && t.kind == XTok.EMPTY && !done) { sb.append(t.raw.removeSuffix("/>").trimEnd()).append('>').append(me).append("</").append(t.name).append('>'); done = true; continue }
                    if (t.kind == XTok.START) depth++
                }
                XTok.END -> { depth--; if (depth == 0 && !done) { sb.append(me); done = true } }
                else -> {}
            }
            sb.append(t.raw)
        }
        return sb.toString()
    }
}
