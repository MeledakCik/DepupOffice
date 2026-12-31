package cloud.depup.office

import java.util.Locale

/*
 * Tautan, komentar, dan catatan kaki/akhir dokumen Word.
 *
 * Ketiganya menempel di HURUF ([CharFmt.link], [CharFmt.cm], [CharFmt.note]), jadi ikut terbawa saat paragraf dipecah,
 * digabung, atau diurungkan. Isi komentar dan catatan ada di daftar dokumen ([DocxDocument.comments], [DocxDocument.notes])
 * yang tidak pernah diubah di tempat — riwayat urungkan cukup menyimpan rujukannya.
 *
 * Berkas ini tanpa dependensi Android supaya bisa diuji di JVM biasa.
 */

/** Huruf pengganti nomor catatan di dalam teks paragraf. */
const val NOTE_CHAR = '\uFFFC'

/** Catatan yang ditunjuk sebuah nomor: kaki halaman ([end] = false) atau akhir dokumen. */
data class NoteRef(val end: Boolean, val id: Int)

/** Isi catatan kaki/akhir. Paragrafnya dipisah baris baru. */
data class DocNote(
    val ref: NoteRef, val text: String,
    /** Berisi tabel atau gambar: ditampilkan, tetapi isinya hanya bisa diubah di Word. */
    val rich: Boolean = false,
    /** Bernomor sendiri (tanda bintang dsb.): tidak ikut penomoran otomatis. */
    val custom: Boolean = false
)

/** Satu komentar, atau balasan bila [parent] ≥ 0 (selalu menunjuk komentar pertama percakapannya). */
data class DocComment(
    val id: Int, val parent: Int = -1, val author: String = "", val initials: String = "",
    /** Waktu setempat seperti ditulis Word: `2026-12-26T20:06:00Z`. */
    val date: String? = null,
    val text: String = "", val done: Boolean = false, val rich: Boolean = false
)

// =============================================================================================
// Alamat tautan
// =============================================================================================

object DocLinks {
    enum class Kind { WEB, MAIL, PHONE, PLACE, OTHER }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val MAIL = Regex("^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+$")
    private val HOST = Regex("^(?:[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]*[\\p{L}\\p{N}])?\\.)+[\\p{L}]{2,}(?::\\d{1,5})?(?:[/?#].*)?$")
    private val PHONE = Regex("^\\+?[0-9][0-9 ().-]{2,}$")
    /** Yang ditautkan otomatis saat diketik, sama dengan Word: alamat ber-http, www., dan email. */
    private val TYPED = Regex("(?:https?://|www\\.)[^\\s<>\"]+|[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+", RegexOption.IGNORE_CASE)

    fun kind(url: String): Kind = when {
        url.startsWith("#") -> Kind.PLACE
        url.startsWith("mailto:", true) -> Kind.MAIL
        url.startsWith("tel:", true) -> Kind.PHONE
        url.startsWith("http://", true) || url.startsWith("https://", true) -> Kind.WEB
        else -> Kind.OTHER
    }

    /** Alamat yang boleh dibuka dari aplikasi; skema lain (file:, javascript:, intent: …) hanya bisa disalin. */
    fun canOpen(url: String) = kind(url).let { it == Kind.WEB || it == Kind.MAIL || it == Kind.PHONE }

    /** Alamat seperti yang dibaca orang: tanpa mailto:/tel:, tanpa https:// dan garis miring penutup. */
    fun pretty(url: String): String = when (kind(url)) {
        Kind.MAIL -> url.substring(7).substringBefore('?')
        Kind.PHONE -> url.substring(4)
        Kind.WEB -> url.substringAfter("://").removePrefix("www.").trimEnd('/')
        else -> url
    }

    /** Alamat siap simpan dari ketikan pengguna; null = bukan alamat yang sah untuk [kind]. */
    fun normalize(input: String, kind: Kind): String? {
        val t = input.trim()
        if (t.isEmpty() || t.any { it == '\n' || it == '\r' }) return null
        return when (kind) {
            Kind.MAIL -> t.removePrefix("mailto:").trim().let { m -> if (MAIL.matches(m.substringBefore('?'))) "mailto:$m" else null }
            Kind.PHONE -> t.removePrefix("tel:").trim().let { p -> if (PHONE.matches(p)) "tel:" + p.filter { it.isDigit() || it == '+' } else null }
            Kind.PLACE -> if (t.startsWith("#") && t.length > 1) t else null
            else -> web(t)
        }
    }

    private fun web(t: String): String? {
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) {
            val rest = t.substringAfter("://")
            return if (rest.isNotEmpty() && !rest[0].isWhitespace() && rest[0] != '/') safeTarget(t) else null
        }
        if (MAIL.matches(t)) return "mailto:$t"
        // "contoh.com:8080" berbentuk seperti skema: alamat berbentuk host didahulukan
        if (HOST.matches(t)) return safeTarget("https://$t")
        return if (SCHEME.containsMatchIn(t) && canOpen(t)) safeTarget(t) else null
    }

    /**
     * Alamat yang aman ditulis ke berkas relasi. Word menolak membuka dokumen yang alamat tautannya bukan URI sah, jadi
     * spasi dan huruf terlarang ditulis sebagai %XX.
     */
    fun safeTarget(url: String): String {
        val sb = StringBuilder(url.length + 8)
        var i = 0
        while (i < url.length) {
            val c = url[i]
            when {
                c == '%' && !(i + 2 < url.length && url[i + 1].isHex() && url[i + 2].isHex()) -> sb.append("%25")
                c.code <= 0x20 || c == '"' || c == '<' || c == '>' || c == '\\' || c == '^' || c == '`' || c == '{' || c == '|' || c == '}' || c.code == 0x7F ->
                    sb.append("%%%02X".format(Locale.ROOT, c.code))
                c.isSurrogate() || c.code > 0x7F && c.isWhitespace() -> {
                    val end = if (c.isHighSurrogate() && i + 1 < url.length && url[i + 1].isLowSurrogate()) i + 2 else i + 1
                    for (b in url.substring(i, end).toByteArray(Charsets.UTF_8)) sb.append("%%%02X".format(Locale.ROOT, b.toInt() and 0xFF))
                    i = end; continue
                }
                else -> sb.append(c)
            }
            i++
        }
        // tanda # kedua dan seterusnya tidak sah di dalam URI
        val hash = sb.indexOf("#")
        if (hash >= 0 && sb.indexOf("#", hash + 1) >= 0) {
            val tail = sb.substring(hash + 1).replace("#", "%23")
            sb.setLength(hash + 1); sb.append(tail)
        }
        return sb.toString()
    }

    private fun Char.isHex() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** Alamat yang baru selesai diketik tepat sebelum [end] di [text] (rentang hurufnya, alamatnya); null = bukan alamat. */
    fun typed(text: CharSequence, end: Int): Pair<IntRange, String>? {
        var a = end
        while (a > 0 && !text[a - 1].isWhitespace() && text[a - 1] != NOTE_CHAR && end - a < 2048) a--
        if (end - a < 5) return null
        val word = text.subSequence(a, end).toString()
        val m = TYPED.find(word) ?: return null
        // hanya tanda kurung/petik yang boleh mendahului alamatnya
        if (word.substring(0, m.range.first).any { it.isLetterOrDigit() }) return null
        var s = m.value
        while (s.isNotEmpty()) {
            val c = s.last()
            val drop = when (c) {
                '.', ',', ';', ':', '!', '?', '\'', '"', '”', '’', '»', '…' -> true
                ')' -> s.count { it == '(' } < s.count { it == ')' }
                ']' -> s.count { it == '[' } < s.count { it == ']' }
                else -> false
            }
            if (!drop) break
            s = s.dropLast(1)
        }
        val url = (if (s.contains('@') && !s.contains("://")) normalize(s, Kind.MAIL) else normalize(s, Kind.WEB)) ?: return null
        if (kind(url) == Kind.WEB && !url.substringAfter("://").contains('.')) return null
        val from = a + m.range.first
        return (from until from + s.length) to url
    }

    /** Alamat di instruksi field Word (`HYPERLINK "https://…" \l "penanda"`); null = field lain. */
    fun ofField(instr: String): String? {
        val t = instr.trim()
        if (!t.startsWith("HYPERLINK", true) || t.length > 9 && !t[9].isWhitespace() && t[9] != '"') return null
        val args = ArrayList<String>()
        var i = 9
        while (i < t.length) {
            val c = t[i]
            if (c.isWhitespace()) { i++; continue }
            val sb = StringBuilder()
            if (c == '"') {
                i++
                while (i < t.length && t[i] != '"') { if (t[i] == '\\' && i + 1 < t.length) i++; sb.append(t[i]); i++ }
                i++
                args.add("=$sb")
            } else {
                while (i < t.length && !t[i].isWhitespace() && t[i] != '"') { sb.append(t[i]); i++ }
                args.add(if (sb.startsWith("\\")) sb.toString() else "=$sb")
            }
        }
        var url = ""; var place = ""
        var k = 0
        while (k < args.size) {
            when (args[k]) {
                "\\l" -> { place = args.getOrNull(k + 1)?.takeIf { it.startsWith("=") }?.drop(1).orEmpty(); k++ }
                "\\o", "\\t", "\\s" -> k++
                else -> if (args[k].startsWith("=") && url.isEmpty()) url = args[k].drop(1)
            }
            k++
        }
        return join(url, place)
    }

    fun toField(url: String): String {
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return if (url.startsWith("#")) " HYPERLINK \\l ${q(url.drop(1))} " else " HYPERLINK ${q(url)} "
    }

    fun join(url: String, place: String): String? = when {
        url.isEmpty() && place.isEmpty() -> null
        place.isEmpty() || url.contains('#') -> url
        else -> "$url#$place"
    }

    /** Nama penanda untuk judul [title]: huruf, angka, garis bawah; diawali garis bawah (tersembunyi di Word); ≤ 40 huruf. */
    fun placeName(title: String, taken: (String) -> Boolean): String {
        val base = "_" + title.trim().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").replace(Regex("_+"), "_").trim('_').take(32).ifEmpty { "Bagian" }
        if (!taken(base)) return base
        var n = 1
        while (taken("${base}_$n")) n++
        return "${base}_$n"
    }
}

// =============================================================================================
// Aturan saat teks di sekitar tautan / komentar / nomor catatan disunting
// =============================================================================================

object MarkRules {
    /**
     * Bentuk huruf untuk ketikan tepat sesudah tautan atau nomor catatan: bukan biru bergaris atau naik kecil, melainkan
     * sama dengan teks biasa di sekitarnya.
     */
    fun plainLook(f: Array<CharFmt>, at: Int, from: Int, link: CharFmt): CharFmt {
        fun plain(x: CharFmt) = x.link == null && x.note == null
        f.getOrNull(at)?.let { if (plain(it)) return it.look }
        for (k in minOf(from, f.size) - 1 downTo 0) if (plain(f[k])) return f[k].look
        val l = f.getOrNull(from - 1) ?: return CharFmt.EMPTY
        return unlinked(l, link).look.let { if (l.note != null) it.copy(va = null) else it }
    }

    /** [f] tanpa tautan; warna & garis bawah bawaan tautan ikut dilepas, bentuk lain tetap. */
    fun unlinked(f: CharFmt, link: CharFmt): CharFmt =
        if (f.link == null) f else f.copy(link = null, color = if (f.color == link.color) null else f.color, u = if (f.u == link.u) null else f.u)

    /** [f] menjadi tautan ke [url] dengan bentuk tautan dokumen ini. */
    fun linked(f: CharFmt, url: String, link: CharFmt): CharFmt = if (f.note != null) f.copy(link = url) else f.copy(link = url, color = link.color ?: f.color, u = link.u ?: f.u)

    /**
     * Tautan & komentar untuk [n] huruf yang baru masuk di [at] ([f] = format sesudah penyisipan), menggantikan teks
     * [cut] berformat [cutF]. Aturannya sama dengan Word: mengetik DI DALAM tautan/komentar ikut di dalamnya, mengetik
     * di tepinya tidak; papan ketik yang menulis ulang kata yang sama (saran, koreksi) tidak melepasnya. [before] /
     * [after]: huruf di paragraf tetangga, untuk komentar yang membentang beberapa paragraf. [typed]: format dari pita
     * yang dipilih tepat sebelum mengetik.
     */
    fun mend(text: CharSequence, f: Array<CharFmt>, at: Int, n: Int, cut: String, cutF: Array<CharFmt>?, link: CharFmt, typed: CharFmt? = null, before: CharFmt? = null, after: CharFmt? = null): Boolean {
        if (n <= 0) return false
        var changed = false
        fun set(k: Int, x: CharFmt) { if (f[k] != x) { f[k] = x; changed = true } }
        val c = cutF?.takeIf { it.size == cut.length } ?: emptyArray()
        var p = 0
        while (p < n && p < c.size && text[at + p] == cut[p]) p++
        var s = 0
        while (s < n - p && s < c.size - p && text[at + n - 1 - s] == cut[c.size - 1 - s]) s++
        for (k in 0 until p) set(at + k, c[k])
        for (k in 0 until s) set(at + n - 1 - k, c[c.size - 1 - k])
        val a = at + p; val b = at + n - s
        if (a >= b) return changed
        val l = f.getOrNull(a - 1); val r = f.getOrNull(b)
        val old = c.toList().subList(p, c.size - s).filter { it.note == null && it.fld == null }
        val u = old.firstOrNull()?.link?.takeIf { x -> old.all { it.link == x } } ?: l?.link?.takeIf { it == r?.link }
        val near = common(l ?: before, r ?: after)
        val over = old.map { it.cm }.reduceOrNull { x, y -> x?.filter { y?.contains(it) == true } }
        val cm = ((near ?: emptyList()) + (over ?: emptyList())).distinct().sorted().ifEmpty { null }
        val shed = typed == null && (l != null && (l.note != null || l.link != null && u == null))
        val look = when {
            typed != null -> typed.look
            shed -> old.firstOrNull { it.link == null }?.look ?: plainLook(f, b, a, link)
            // tepat sesudah nomor halaman, tanggal, dsb.: bentuk hurufnya diteruskan
            l?.fld != null && f[a] == CharFmt.EMPTY -> l.look
            else -> null
        }
        for (k in a until b) set(k, (look ?: f[k].look).let { x -> if (u != null || cm != null) x.copy(link = u, cm = cm) else x })
        return changed
    }

    private fun common(l: CharFmt?, r: CharFmt?): List<Int>? { val y = r?.cm ?: return null; return l?.cm?.filter { it in y }?.ifEmpty { null } }

    /** Posisi [q] di [t] mulai [from] tanpa terhalang nomor catatan di tengahnya; null = tidak ada. */
    fun find(t: String, q: String, from: Int, matchCase: Boolean, last: Boolean = false): IntRange? {
        if (q.isEmpty()) return null
        if (t.indexOf(NOTE_CHAR) < 0) {
            val i = if (last) t.lastIndexOf(q, from, ignoreCase = !matchCase) else t.indexOf(q, from, ignoreCase = !matchCase)
            return if (i < 0) null else i until i + q.length
        }
        val sb = StringBuilder(t.length); val at = IntArray(t.length)
        var start = 0
        // mencari mundur: huruf terakhir yang boleh menjadi awal hasilnya berada di [from] atau sebelumnya, tidak pernah sesudahnya
        for (k in t.indices) { if (k == from && !last) start = sb.length; if (t[k] != NOTE_CHAR) { at[sb.length] = k; sb.append(t[k]) }; if (k == from && last) start = sb.length - 1 }
        if (from >= t.length) start = sb.length; if (start < 0) return null
        val i = if (last) sb.lastIndexOf(q, start, ignoreCase = !matchCase) else sb.indexOf(q, start, ignoreCase = !matchCase)
        return if (i < 0) null else at[i]..at[i + q.length - 1]
    }
}

// =============================================================================================
// Penomoran catatan
// =============================================================================================

/** Aturan nomor catatan (settings.xml / bagian dokumen). */
data class NoteNumbering(val fmt: String, val start: Int = 1, val perSection: Boolean = false, val perPage: Boolean = false) {
    fun label(n: Int): String = when (fmt) {
        "chicago" -> { val k = n - 1; "*†‡§"[k % 4].toString().repeat(k / 4 + 1) }
        else -> DocxHtml.fmtNum(n, fmt)
    }
    companion object { val FOOT = NoteNumbering("decimal"); val END = NoteNumbering("lowerRoman") }
}

/** Warna & inisial penulis komentar: sama di editor, mode baca, dan daftar komentar. */
object CommentTones {
    /** Huruf putih di atasnya selalu terbaca (≥ 4,5:1). */
    val ALL = intArrayOf(0xFFB45309.toInt(), 0xFF1D4ED8.toInt(), 0xFF047857.toInt(), 0xFFBE123C.toInt(), 0xFF7E22CE.toInt(), 0xFF0E7490.toInt(), 0xFF9D174D.toInt(), 0xFF4D7C0F.toInt())

    /** Warna tiap penulis, urut kemunculannya di berkas. */
    fun of(all: List<DocComment>): LinkedHashMap<String, Int> {
        val m = LinkedHashMap<String, Int>()
        for (c in all) next(m, c.author)
        return m
    }
    fun next(m: LinkedHashMap<String, Int>, author: String): Int = m.getOrPut(author) { ALL[m.size % ALL.size] }

    fun initials(name: String, given: String = ""): String {
        val t = given.trim().ifEmpty {
            val w = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() && it[0].isLetterOrDigit() }
            if (w.size > 1) "${w.first()[0]}${w.last()[0]}" else w.firstOrNull()?.take(1).orEmpty()
        }
        return t.take(2).uppercase(Locale.getDefault()).ifEmpty { "?" }
    }
}

/** Judul, komentar & catatan sebuah dokumen untuk mode baca; diisi [DocxHtml] selagi menyusun halamannya. */
class ReadMarks(
    /** Urut dokumen; tiap percakapan diikuti balasannya. */
    val comments: List<DocComment>,
    /** Teks yang dikomentari tiap percakapan (dipotong). */
    val quotes: Map<Int, String>,
    /** Kunci "f:3" (kaki halaman) atau "e:2" (akhir dokumen), urut dokumen. */
    val notes: Map<String, ReadNote>,
    val tones: Map<String, Int>,
    /** Judul-judul dokumen, urut; indeksnya = `data-h` di halaman. */
    val heads: List<ReadHead> = emptyList()
)
class ReadNote(val label: String, val text: String, val end: Boolean)
class ReadHead(val level: Int, val num: String, val title: String)

// =============================================================================================
// Tempat tautan, komentar & penanda di XML asli
// =============================================================================================

/** Pembungkus tautan di dokumen asli. */
internal class LinkAt(val kind: Int, val start: Int, val url: String?) {
    /** Token penutup elemen; untuk field: token `fldChar end`. */
    var end = start
    /** Field: token `fldChar separate` dan token teks instruksinya. */
    var sep = -1
    var instr: List<Int> = emptyList()
    /** Token pembuka elemen induknya. */
    var par = -1
    /** Tujuan sesudah disimpan, dan apakah pembungkusnya dibongkar. */
    var now: String? = url
    var gone = false
    val paras = LinkedHashSet<Int>()

    companion object { const val ELEM = 0; const val SIMPLE = 1; const val FIELD = 2 }
}

/** Rentang huruf paragraf asli yang bertautan dan/atau berkomentar. */
internal class Seg(val from: Int, var to: Int, val link: LinkAt?, val cm: List<Int>?)

/** Penanda satu komentar di document.xml (indeks token; -1 = tidak ada). */
internal class CmAt { var start = -1; var end = -1; var ref = -1; var run = -1; var para = -1 }

// =============================================================================================
// Berkas komentar & catatan
// =============================================================================================

internal object AnnoXml {
    const val NS_W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    const val NS_MC = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    const val NS_W14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    const val NS_W15 = "http://schemas.microsoft.com/office/word/2012/wordml"
    private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/"
    const val REL_COMMENTS = OFFICE + "comments"
    const val REL_EXT = "http://schemas.microsoft.com/office/2011/relationships/commentsExtended"
    const val REL_IDS = "http://schemas.microsoft.com/office/2016/09/relationships/commentsIds"
    const val REL_CEX = "http://schemas.microsoft.com/office/2018/08/relationships/commentsExtensible"
    const val REL_FOOT = OFFICE + "footnotes"
    const val REL_END = OFFICE + "endnotes"
    const val REL_LINK = OFFICE + "hyperlink"
    const val REL_SETTINGS = OFFICE + "settings"
    private const val CT = "application/vnd.openxmlformats-officedocument.wordprocessingml."
    const val CT_COMMENTS = CT + "comments+xml"
    const val CT_EXT = CT + "commentsExtended+xml"
    const val CT_FOOT = CT + "footnotes+xml"
    const val CT_END = CT + "endnotes+xml"
    const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"

    /** Satu komentar/catatan di berkasnya: rentang token dan paragraf-paragrafnya. */
    class Item(val id: Int, val at: IntRange, val open: XTok, val paras: List<PInfo>, val rich: Boolean) {
        val text get() = paras.joinToString("\n") { it.text }
    }

    /** Isi berkas komentar/catatan; [tag] = comment, footnote, atau endnote. */
    fun items(p: Parsed, tag: String): List<Item> {
        val out = ArrayList<Item>()
        val tables = p.tables.map { it.start..it.end }
        var start = -1
        var pi = 0
        for (i in p.toks.indices) {
            val t = p.toks[i]
            if (XmlLite.local(t.name) != tag || XmlLite.prefix(t.name) != p.w) continue
            if (t.kind == XTok.START) { start = i; continue }
            val s = if (t.kind == XTok.EMPTY) i else start
            if (s < 0) continue
            start = -1
            val open = p.toks[s]
            val id = XmlLite.attr(open.raw, Fmt.q(p.w, "id"))?.toIntOrNull() ?: continue
            while (pi < p.paras.size && p.paras[pi].start < s) pi++
            val list = ArrayList<PInfo>()
            while (pi < p.paras.size && p.paras[pi].start <= i) { if (p.paras[pi].editable) list.add(p.paras[pi]); pi++ }
            out.add(Item(id, s..i, open, list, tables.any { it.first in s..i } || list.any { it.images.isNotEmpty() || it.hasObject }))
        }
        return out
    }

    private fun attr(t: XTok, w: String, l: String) = XmlLite.attr(t.raw, Fmt.q(w, l))

    private val PARA_ID = Regex("\\sw14:paraId\\s*=\\s*[\"']([0-9A-Fa-f]{1,8})[\"']")
    private fun paraId(raw: String): String? = PARA_ID.find(raw)?.groupValues?.get(1)?.uppercase(Locale.ROOT)

    // ------------------------------------------------------------------------------- komentar

    /** Baca komentar beserta balasan & status selesainya. */
    fun comments(p: Parsed, ext: String?): List<DocComment> {
        class Ex(val parent: String?, val done: Boolean)
        val ex = HashMap<String, Ex>()
        if (ext != null) for (t in XmlLite.tokenize(ext)) if (t.kind != XTok.END && XmlLite.local(t.name) == "commentEx") {
            val pid = XmlLite.attrLocal(t.raw, "paraId")?.uppercase(Locale.ROOT) ?: continue
            ex[pid] = Ex(XmlLite.attrLocal(t.raw, "paraIdParent")?.uppercase(Locale.ROOT), XmlLite.attrLocal(t.raw, "done").let { it == "1" || it == "true" })
        }
        val items = items(p, "comment")
        val byPara = HashMap<String, Int>()
        val pidOf = HashMap<Int, String>()
        for (c in items) c.paras.lastOrNull()?.let { paraId(p.toks[it.start].raw) }?.let { byPara[it] = c.id; pidOf[c.id] = it }
        fun parentOf(id: Int) = pidOf[id]?.let { ex[it]?.parent }?.let { byPara[it] }?.takeIf { it != id }
        fun rootOf(id: Int): Int { var r = id; var guard = 0; while (guard++ < 50) r = parentOf(r) ?: break; return r }
        val seen = HashSet<Int>()
        return items.filter { seen.add(it.id) }.map { c ->
            val root = rootOf(c.id)
            DocComment(
                c.id, if (root == c.id) -1 else root, attr(c.open, p.w, "author").orEmpty(), attr(c.open, p.w, "initials").orEmpty(),
                attr(c.open, p.w, "date"), c.text.trim('\n', ' ', '\t'), pidOf[c.id]?.let { ex[it]?.done } == true, c.rich
            )
        }
    }

    class Out(val main: String, val ext: String?, val ids: String?, val cex: String?)

    /**
     * Tulis perubahan komentar: yang tidak berubah tetap seperti aslinya. [paraIds] = semua paraId yang sudah dipakai di
     * paket (id paragraf harus unik).
     */
    fun writeComments(
        xml: String?, ext: String?, ids: String?, cex: String?, old: List<DocComment>, now: List<DocComment>,
        patcher: (Parsed) -> Patcher, textStyle: String?, refStyle: String?, usedId: (String) -> Boolean
    ): Out {
        var main = xml ?: "$HEAD<w:comments xmlns:w=\"$NS_W\"></w:comments>"
        val before = old.associateBy { it.id }
        val after = now.associateBy { it.id }
        val p = Parsed(main)
        val items = items(p, "comment")
        // paraId paragraf terakhir = identitas komentar di berkas pendampingnya: harus bertahan walau isinya diganti
        val was = HashMap<Int, String>()
        for (c in items) c.paras.lastOrNull()?.let { paraId(p.toks[it.start].raw) }?.let { was[c.id] = it }
        val pt = patcher(p)
        for (it in items) {
            val n = after[it.id]
            if (n == null) { p.delRange(it.at); continue }
            val o = before[it.id] ?: continue
            if (o.text != n.text && !o.rich) pt.retext(it, n.text)
            if (o.author != n.author || o.initials != n.initials) it.open.raw = XmlLite.tag(it.open.name, XmlLite.attrs(it.open.raw).also { a ->
                a[Fmt.q(p.w, "author")] = XmlLite.esc(n.author); a[Fmt.q(p.w, "initials")] = XmlLite.esc(n.initials)
            }, false)
        }
        val have = items.mapTo(HashSet()) { it.id }
        val fresh = now.filter { it.id !in have }
        val ids0 = HashSet<String>()
        fun newId(): String {
            while (true) {
                val v = "%08X".format(Locale.ROOT, (1 + (Math.random() * 0x7FFFFFFE).toLong()))
                if (!usedId(v) && !main.contains(v) && ids0.add(v)) return v
            }
        }
        if (fresh.isNotEmpty()) {
            val end = p.toks.indexOfLast { XmlLite.local(it.name) == "comments" && it.kind != XTok.TEXT }
            val sb = StringBuilder()
            for (c in fresh) sb.append(commentXml(p, c, newId(), textStyle, refStyle))
            if (end >= 0) {
                val t = p.toks[end]
                if (t.kind == XTok.EMPTY) { t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw), false); p.after(end).append(sb).append("</${t.name}>") }
                else p.before(end).append(sb)
            }
        }
        main = p.render()

        // balasan & status selesai: butuh paraId di paragraf terakhir tiap komentar yang terlibat
        val kids = now.groupBy { it.parent }
        fun extra(c: DocComment) = c.parent >= 0 || c.done || kids[c.id] != null || c.id !in have
        if (ext == null && now.none { it.parent >= 0 || it.done }) return Out(main.let { if (fresh.isEmpty()) it else withNs(it) }, null, ids, cex)
        val q = Parsed(main)
        val pid = HashMap<Int, String>()
        var touched = fresh.isNotEmpty()
        for (it in items(q, "comment")) {
            val lastP = it.paras.lastOrNull() ?: continue
            val t = q.toks[lastP.start]
            val cur = paraId(t.raw)
            val c = after[it.id] ?: continue
            val v = was[it.id] ?: cur ?: if (extra(c)) newId() else continue
            pid[it.id] = v; ids0.add(v)
            if (v == cur) continue
            touched = true
            for (x in it.paras) q.toks[x.start].let { o -> if (paraId(o.raw) == v) o.raw = XmlLite.tag(o.name, XmlLite.attrs(o.raw).also { a -> a.remove("w14:paraId"); a.remove("w14:textId") }, o.kind == XTok.EMPTY) }
            val a = LinkedHashMap<String, String>(); a["w14:paraId"] = v; a["w14:textId"] = "77777777"; XmlLite.attrs(t.raw).forEach { (k, x) -> a.putIfAbsent(k, x) }
            t.raw = XmlLite.tag(t.name, a, t.kind == XTok.EMPTY)
        }
        main = q.render().let { if (touched) withNs(it) else it }

        val doneOf = HashMap<Int, Boolean>()
        for (c in now) doneOf[c.id] = if (c.parent >= 0) after[c.parent]?.done ?: c.done else c.done
        val rows = LinkedHashMap<String, String>()   // paraId → atribut
        for (c in now) { val me = pid[c.id] ?: continue; rows[me] = (pid[c.parent]?.let { " w15:paraIdParent=\"$it\"" } ?: "") + " w15:done=\"${if (doneOf[c.id] == true) 1 else 0}\"" }
        val extOut = patchList(ext ?: ("$HEAD<w15:commentsEx xmlns:w15=\"$NS_W15\" xmlns:mc=\"$NS_MC\" mc:Ignorable=\"w15\"></w15:commentsEx>"), "commentsEx", "commentEx", "paraId", rows.keys,
            keepAs = { t, id ->
                val a = XmlLite.attrs(t.raw); val pre = XmlLite.prefix(t.name)
                val c = now.firstOrNull { pid[it.id] == id }
                val key = { l: String -> a.keys.firstOrNull { XmlLite.local(it) == l } ?: "$pre:$l" }
                val want = if (c != null && doneOf[c.id] == true) "1" else "0"
                val dk = key("done")
                if ((a[dk] ?: "0").let { if (it == "true") "1" else if (it == "false") "0" else it } == want) null
                else { a[dk] = want; XmlLite.tag(t.name, a, t.kind == XTok.EMPTY) }
            }) { id, pre -> "<$pre:commentEx $pre:paraId=\"$id\"${rows[id]!!.replace("w15:", "$pre:")}/>" }

        // berkas id tambahan (bila memang ada): buang baris komentar yang dihapus, tambah yang baru
        val live = pid.values.toSet()
        val dur = HashMap<String, String>()
        ids?.let { x -> for (t in XmlLite.tokenize(x)) if (t.kind != XTok.END && XmlLite.local(t.name) == "commentId") {
            val a = XmlLite.attrLocal(t.raw, "paraId")?.uppercase(Locale.ROOT); val b = XmlLite.attrLocal(t.raw, "durableId"); if (a != null && b != null) dur[a] = b } }
        val gone = dur.filterKeys { it !in live }.values.toSet()
        val idsOut = ids?.let { x ->
            val newPid = pid.filterKeys { it !in have }.values.toSet()
            for (v in newPid) dur.getOrPut(v) { newId() }
            patchList(x, "commentsIds", "commentId", "paraId", live.filter { it in dur }.toSet()) { id, pre -> "<$pre:commentId $pre:paraId=\"$id\" $pre:durableId=\"${dur[id]}\"/>" }
        }
        val cexOut = if (cex != null && gone.isNotEmpty()) {
            val k = XmlLite.tokenize(cex).filter { it.kind != XTok.END && XmlLite.local(it.name) == "commentExtensible" }.mapNotNull { XmlLite.attrLocal(it.raw, "durableId") }.filter { it !in gone }.toSet()
            patchList(cex, "commentsExtensible", "commentExtensible", "durableId", k) { _, _ -> "" }
        } else cex
        return Out(main, extOut, idsOut, cexOut)
    }

    /** Baris berkas daftar pendamping: yang tidak ada di [want] dibuang, yang kurang ditambahkan di akhir. */
    private fun patchList(xml: String, root: String, row: String, key: String, want: Set<String>, keepAs: (XTok, String) -> String? = { _, _ -> null }, add: (String, String) -> String): String {
        val toks = XmlLite.tokenize(xml)
        val sb = StringBuilder(xml.length + 128)
        val seen = HashSet<String>()
        var pre = "w15"
        var skip = 0
        for (t in toks) {
            val l = XmlLite.local(t.name)
            if (l == root && t.kind != XTok.END) XmlLite.prefix(t.name).ifEmpty { null }?.let { pre = it }
            if (skip > 0) { if (t.kind == XTok.START) skip++ else if (t.kind == XTok.END) skip--; continue }
            if (l == row && t.kind != XTok.END && t.kind != XTok.TEXT) {
                val id = XmlLite.attrLocal(t.raw, key)?.uppercase(Locale.ROOT)
                if (id == null || id !in want && XmlLite.attrLocal(t.raw, key) !in want) { if (t.kind == XTok.START) skip = 1; continue }
                seen.add(id); seen.add(XmlLite.attrLocal(t.raw, key)!!)
                sb.append(keepAs(t, id) ?: t.raw)
                continue
            }
            val rest = { want.filter { it !in seen }.joinToString("") { add(it, pre) } }
            if (l == root && t.kind == XTok.EMPTY) { sb.append(XmlLite.tag(t.name, XmlLite.attrs(t.raw), false)).append(rest()).append("</${t.name}>"); continue }
            if (l == root && t.kind == XTok.END) sb.append(rest())
            sb.append(t.raw)
        }
        return sb.toString()
    }

    /** Deklarasi w14 (paraId) di elemen akar, ditandai boleh diabaikan pembaca lama. */
    private fun withNs(xml: String): String {
        val toks = XmlLite.tokenize(xml)
        val root = toks.firstOrNull { it.kind == XTok.START || it.kind == XTok.EMPTY } ?: return xml
        val a = XmlLite.attrs(root.raw)
        val had = "xmlns:w14" in a
        if (!had) a["xmlns:w14"] = NS_W14
        val mc = a.entries.firstOrNull { it.value == NS_MC && it.key.startsWith("xmlns:") }?.key?.removePrefix("xmlns:") ?: "mc".also { a["xmlns:mc"] = NS_MC }
        val ig = a["$mc:Ignorable"].orEmpty().split(' ').filter { it.isNotBlank() }
        if (had && "w14" in ig) return xml
        a["$mc:Ignorable"] = (ig + "w14").distinct().joinToString(" ")
        root.raw = XmlLite.tag(root.name, a, root.kind == XTok.EMPTY)
        val sb = StringBuilder(xml.length + 200)
        toks.forEach { sb.append(it.raw) }
        return sb.toString()
    }

    private fun commentXml(p: Parsed, c: DocComment, paraId: String, textStyle: String?, refStyle: String?): String {
        val w = p.w
        val q = { l: String -> p.wq(l) }
        val a = { l: String -> Fmt.q(w, l) }
        val sb = StringBuilder("<${q("comment")} ${a("id")}=\"${c.id}\" ${a("author")}=\"${XmlLite.esc(c.author)}\"")
        c.date?.let { sb.append(" ${a("date")}=\"${XmlLite.esc(it)}\"") }
        sb.append(" ${a("initials")}=\"${XmlLite.esc(c.initials)}\">")
        val lines = c.text.split('\n')
        lines.forEachIndexed { i, s ->
            sb.append("<${q("p")}").append(if (i == lines.lastIndex) " w14:paraId=\"$paraId\" w14:textId=\"77777777\"" else "").append('>')
            if (textStyle != null) sb.append("<${q("pPr")}><${q("pStyle")} ${a("val")}=\"${XmlLite.esc(textStyle)}\"/></${q("pPr")}>")
            if (i == 0) sb.append("<${q("r")}>").append(if (refStyle != null) "<${q("rPr")}><${q("rStyle")} ${a("val")}=\"${XmlLite.esc(refStyle)}\"/></${q("rPr")}>" else "").append("<${q("annotationRef")}/></${q("r")}>")
            if (s.isNotEmpty()) { sb.append("<${q("r")}>").append(p.tOpen()); for (ch in s) sb.append(p.charXml(ch)); sb.append(p.tClose()).append("</${q("r")}>") }
            sb.append("</${q("p")}>")
        }
        return sb.append("</${q("comment")}>").toString().replace(p.tOpen() + p.tClose(), "")
    }

    // ------------------------------------------------------------------------------- catatan

    fun notes(p: Parsed, end: Boolean): List<DocNote> = items(p, if (end) "endnote" else "footnote")
        .filter { val t = attr(it.open, p.w, "type"); t == null || t == "normal" }
        .distinctBy { it.id }
        .map { DocNote(NoteRef(end, it.id), it.text.trim(' ', '\t', '\n'), it.rich) }

    /** Nomor tertinggi di berkas catatan, TERMASUK garis pemisahnya: catatan baru yang memakai nomor pemisah tidak akan tertulis. */
    fun lastNoteId(p: Parsed, end: Boolean): Int = items(p, if (end) "endnote" else "footnote").maxOfOrNull { it.id } ?: 0

    /** Berkas catatan baru, lengkap dengan garis pemisah bawaan Word. */
    private fun freshNotes(end: Boolean): String {
        val tag = if (end) "endnote" else "footnote"
        fun sep(id: Int, type: String, el: String) = "<w:$tag w:type=\"$type\" w:id=\"$id\"><w:p><w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr><w:r><w:$el/></w:r></w:p></w:$tag>"
        return "$HEAD<w:${tag}s xmlns:w=\"$NS_W\">${sep(-1, "separator", "separator")}${sep(0, "continuationSeparator", "continuationSeparator")}</w:${tag}s>"
    }

    fun writeNotes(xml: String?, end: Boolean, old: Map<NoteRef, DocNote>, now: Map<NoteRef, DocNote>, patcher: (Parsed) -> Patcher, textStyle: String?, refStyle: String?): String {
        val tag = if (end) "endnote" else "footnote"
        val p = Parsed(xml ?: freshNotes(end))
        val pt = patcher(p)
        val items = items(p, tag)
        val have = HashSet<Int>()
        for (it in items) {
            have.add(it.id)
            val ref = NoteRef(end, it.id)
            val o = old[ref] ?: continue   // garis pemisah
            val n = now[ref]
            if (n == null) p.delRange(it.at) else if (n.text != o.text && !o.rich) pt.retext(it, n.text)
        }
        val fresh = now.values.filter { it.ref.end == end && it.ref.id !in have }
        if (fresh.isNotEmpty()) {
            val at = p.toks.indexOfLast { XmlLite.local(it.name) == "${tag}s" && it.kind != XTok.TEXT }
            val sb = StringBuilder()
            for (n in fresh) sb.append(noteXml(p, n, tag, textStyle, refStyle))
            if (at >= 0) {
                val t = p.toks[at]
                if (t.kind == XTok.EMPTY) { t.raw = XmlLite.tag(t.name, XmlLite.attrs(t.raw), false); p.after(at).append(sb).append("</${t.name}>") }
                else p.before(at).append(sb)
            }
        }
        return p.render()
    }

    private fun noteXml(p: Parsed, n: DocNote, tag: String, textStyle: String?, refStyle: String?): String {
        val w = p.w
        val q = { l: String -> p.wq(l) }
        val a = { l: String -> Fmt.q(w, l) }
        val sb = StringBuilder("<${q(tag)} ${a("id")}=\"${n.ref.id}\">")
        n.text.split('\n').forEachIndexed { i, s ->
            sb.append("<${q("p")}>")
            if (textStyle != null) sb.append("<${q("pPr")}><${q("pStyle")} ${a("val")}=\"${XmlLite.esc(textStyle)}\"/></${q("pPr")}>")
            if (i == 0) sb.append("<${q("r")}>").append(if (refStyle != null) "<${q("rPr")}><${q("rStyle")} ${a("val")}=\"${XmlLite.esc(refStyle)}\"/></${q("rPr")}>" else "").append("<${q(tag + "Ref")}/></${q("r")}>")
            val t = if (i == 0) " $s" else s
            if (t.isNotEmpty()) { sb.append("<${q("r")}>").append(p.tOpen()); for (ch in t) sb.append(p.charXml(ch)); sb.append(p.tClose()).append("</${q("r")}>") }
            sb.append("</${q("p")}>")
        }
        return sb.append("</${q(tag)}>").toString().replace(p.tOpen() + p.tClose(), "")
    }

    /** Aturan nomor catatan dari settings.xml atau pengaturan bagian; [def] = bawaan Word. */
    fun numbering(xml: String?, end: Boolean, def: NoteNumbering): NoteNumbering {
        if (xml == null) return def
        val toks = XmlLite.tokenize(xml)
        val want = if (end) "endnotePr" else "footnotePr"
        var depth = 0
        var n = def
        for (t in toks) {
            val l = XmlLite.local(t.name)
            if (l == want) { if (t.kind == XTok.START) depth = 1 else if (t.kind == XTok.END) return n; continue }
            if (depth == 0 || t.kind == XTok.END || t.kind == XTok.TEXT) continue
            val v = XmlLite.attrLocal(t.raw, "val")
            when (l) {
                "numFmt" -> if (v != null) n = n.copy(fmt = v)
                "numStart" -> v?.toIntOrNull()?.let { n = n.copy(start = it) }
                "numRestart" -> n = n.copy(perSection = v == "eachSect", perPage = v == "eachPage")
            }
        }
        return n
    }
}
