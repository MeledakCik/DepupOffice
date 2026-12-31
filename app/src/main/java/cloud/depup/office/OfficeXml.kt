package cloud.depup.office

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * DOM XML mini + pembaca paket OOXML (zip) — murni Kotlin (tanpa Android) supaya pembaca dokumen bisa diuji di JVM.
 * Nama elemen/atribut disimpan TANPA awalan namespace ("w:p" → "p"), cukup untuk DOCX/XLSX/PPTX.
 */
class XNode(val name: String) {
    val attrs = HashMap<String, String>(4)
    val kids = ArrayList<XNode>(2)
    /** Teks langsung (gabungan potongan teks di antara anak). */
    var text: String = ""

    fun attr(n: String): String? = attrs[n]
    fun child(n: String): XNode? { for (k in kids) if (k.name == n) return k; return null }
    fun children(n: String): List<XNode> = kids.filter { it.name == n }
    /** Jalur anak bertingkat: path("rPr","b"). */
    fun path(vararg ns: String): XNode? { var c: XNode? = this; for (n in ns) c = c?.child(n) ?: return null; return c }
    /** Semua keturunan bernama [n] (urutan dokumen). */
    fun all(n: String, out: MutableList<XNode> = ArrayList()): MutableList<XNode> {
        for (k in kids) { if (k.name == n) out.add(k); k.all(n, out) }
        return out
    }
    fun first(n: String): XNode? { for (k in kids) { if (k.name == n) return k; k.first(n)?.let { return it } }; return null }
    fun allText(): String { val sb = StringBuilder(); fun go(x: XNode) { sb.append(x.text); x.kids.forEach { go(it) } }; go(this); return sb.toString() }
    /** Nilai atribut "val" (w:val) yang paling sering dipakai. */
    val v: String? get() = attrs["val"]
}

object XmlDom {
    private fun local(n: String): String { val i = n.indexOf(':'); return if (i >= 0) n.substring(i + 1) else n }

    fun parse(bytes: ByteArray): XNode = parse(decode(bytes))

    private fun decode(b: ByteArray): String {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        val s = String(b, Charsets.UTF_8)
        return if (s.isNotEmpty() && s[0] == '\uFEFF') s.substring(1) else s
    }

    fun parse(s: String): XNode {
        val root = XNode("#root")
        val stack = ArrayList<XNode>(); stack.add(root)
        val texts = ArrayList<StringBuilder?>(); texts.add(null)
        var i = 0; val n = s.length
        fun appendText(t: String) {
            if (t.isEmpty()) return
            val top = stack.size - 1
            val sb = texts[top] ?: StringBuilder().also { texts[top] = it }
            sb.append(t)
        }
        fun close() {
            val top = stack.size - 1
            texts[top]?.let { stack[top].text = it.toString() }
            stack.removeAt(top); texts.removeAt(top)
        }
        while (i < n) {
            val c = s[i]
            if (c == '<') {
                if (s.startsWith("<!--", i)) { val e = s.indexOf("-->", i + 4); i = if (e < 0) n else e + 3; continue }
                if (s.startsWith("<![CDATA[", i)) { val e = s.indexOf("]]>", i + 9); appendText(s.substring(i + 9, if (e < 0) n else e)); i = if (e < 0) n else e + 3; continue }
                if (i + 1 < n && (s[i + 1] == '?' || s[i + 1] == '!')) { val e = s.indexOf('>', i); i = if (e < 0) n else e + 1; continue }
                if (i + 1 < n && s[i + 1] == '/') {
                    val e = s.indexOf('>', i); i = if (e < 0) n else e + 1
                    if (stack.size > 1) close()
                    continue
                }
                // tag pembuka
                var j = i + 1
                while (j < n && !s[j].isWhitespace() && s[j] != '>' && s[j] != '/') j++
                val node = XNode(local(s.substring(i + 1, j)))
                // atribut
                var selfClose = false
                while (j < n) {
                    while (j < n && s[j].isWhitespace()) j++
                    if (j >= n) break
                    if (s[j] == '>') { j++; break }
                    if (s[j] == '/') { selfClose = true; j++; continue }
                    var k = j
                    while (k < n && s[k] != '=' && !s[k].isWhitespace() && s[k] != '>' && s[k] != '/') k++
                    val an = s.substring(j, k)
                    while (k < n && s[k].isWhitespace()) k++
                    if (k < n && s[k] == '=') {
                        k++
                        while (k < n && s[k].isWhitespace()) k++
                        val q = if (k < n) s[k] else '"'
                        if (q == '"' || q == '\'') {
                            val e = s.indexOf(q, k + 1).let { if (it < 0) n else it }
                            val av = unescape(s.substring(k + 1, e))
                            if (!an.startsWith("xmlns")) { node.attrs[local(an)] = av; if (an.contains(':')) node.attrs[an] = av }
                            j = e + 1
                        } else j = k
                    } else j = k
                }
                stack[stack.size - 1].kids.add(node)
                if (!selfClose) { stack.add(node); texts.add(null) }
                i = j
            } else {
                val e = s.indexOf('<', i).let { if (it < 0) n else it }
                val raw = s.substring(i, e)
                if (stack.size > 1) appendText(unescape(raw))
                i = e
            }
        }
        while (stack.size > 1) close()
        return resolveAlternate(root)
    }

    /**
     * mc:AlternateContent → pakai mc:Choice (format modern), KECUALI pilihan yang butuh VML ("v"): objek OLE di PPTX
     * menaruh gambar pratinjaunya hanya di Fallback — dulu objek seperti itu tampil kosong.
     */
    private fun resolveAlternate(n: XNode): XNode {
        var idx = 0
        while (idx < n.kids.size) {
            val k = n.kids[idx]
            if (k.name == "AlternateContent") {
                // Pilihan pertama yang semua namespace "Requires"-nya kita pahami; selain itu cadangan (Fallback) — seperti
                // Word di Windows. Mis. gambar Mac Word 2008 (Requires="ma") berupa PDF: cadangannya PNG.
                val choices = k.children("Choice"); val fb = k.child("Fallback")
                val ok = choices.firstOrNull { c -> c.attr("Requires")?.split(' ')?.none { unsupportedNs(it) } != false }
                val pick = ok ?: fb ?: choices.firstOrNull()
                n.kids.removeAt(idx)
                if (pick != null) { n.kids.addAll(idx, pick.kids); continue }
                continue
            }
            resolveAlternate(k); idx++
        }
        return n
    }

    /**
     * Namespace kompatibilitas yang TIDAK dirender sendiri: VML (cadangannya DrawingML lebih lengkap), DrawingML Mac 2008
     * (gambar PDF), grafik baru "chartex", model 3D, tinta, simbol diperluas — cadangannya gambar/teks biasa.
     */
    private fun unsupportedNs(p: String): Boolean =
        p == "v" || p == "ma" || p.startsWith("cx") || p == "am3d" || p == "aink" || p == "wpi" || p == "w16se"

    fun unescape(t: String): String {
        if (t.indexOf('&') < 0) return t
        val sb = StringBuilder(t.length)
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '&') {
                val e = t.indexOf(';', i)
                if (e > i && e - i < 12) {
                    val ent = t.substring(i + 1, e)
                    val r: String? = when {
                        ent == "amp" -> "&"; ent == "lt" -> "<"; ent == "gt" -> ">"; ent == "quot" -> "\""; ent == "apos" -> "'"
                        ent.startsWith("#x") || ent.startsWith("#X") -> ent.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                        ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
                        else -> null
                    }
                    if (r != null) { sb.append(r); i = e + 1; continue }
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }
}

/**
 * Paket OOXML: isi zip + hubungan (rels) antar-bagian.
 *
 * Dari [File] (jalur cepat untuk berkas besar): zip dibaca acak lewat [ZipFile] dan tiap bagian baru didekompresi
 * saat diminta — gambar/media yang tidak dipakai tidak pernah dimuat ke RAM. Dari [ByteArray]: semua bagian
 * diekstrak di awal (dipakai bila sumbernya bukan berkas lokal atau zip-nya tidak lazim).
 */
class OPackage private constructor(private val zip: ZipFile?, private val eager: Map<String, ByteArray>) : Closeable {
    constructor(bytes: ByteArray) : this(null, unzipAll(bytes))
    constructor(file: File) : this(ZipFile(file), emptyMap())

    private val entries: Map<String, ZipEntry> = zip?.let { z ->
        val m = HashMap<String, ZipEntry>()
        for (e in z.entries()) if (!e.isDirectory) m[e.name.trimStart('/')] = e
        m
    } ?: emptyMap()

    /**
     * Nama bagian huruf kecil → nama asli (nama bagian OPC tidak peka huruf besar/kecil). Beberapa pembuat berkas
     * menulis nama entri zip dengan garis miring terbalik ("xl\\workbook.xml") — dinormalkan ke "/" di sini.
     */
    private val lower: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        for (k in (if (zip == null) eager.keys else entries.keys)) m.putIfAbsent(k.replace('\\', '/').trimStart('/').lowercase(), k)
        m
    }

    /**
     * Nama sebenarnya di zip untuk [p]: persis, lalu versi ter-dekode URI ("image%201.png" ↔ "image 1.png"), lalu tanpa
     * membedakan huruf besar/kecil. Dokumen dari pembuat selain Office kerap berbeda di sini — dulu gambarnya hilang.
     */
    fun realName(p: String): String? {
        val has: (String) -> Boolean = if (zip == null) eager::containsKey else entries::containsKey
        if (has(p)) return p
        val dec = if (p.indexOf('%') >= 0) try { java.net.URLDecoder.decode(p.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { p } else p
        if (dec != p && has(dec)) return dec
        return lower[p.lowercase()] ?: lower[dec.lowercase()]
    }

    /** Akses isi bagian: `files["word/media/image1.png"]`. Didekompresi saat diminta (mode berkas). Aman antar-thread. */
    val files = Parts()

    inner class Parts {
        operator fun get(p: String): ByteArray? {
            val n = realName(p) ?: return null
            if (zip == null) return eager[n]
            val e = entries[n] ?: return null
            // dibatasi: bagian zip yang mengembang tak wajar (zip bomb) ditolak, bukan menghabiskan RAM
            return try { zip.getInputStream(e).use { Files.readCapped(it) } } catch (_: Exception) { null }
        }
        fun containsKey(p: String) = realName(p) != null
    }

    /** Isi bagian [p] dibaca mengalir; null = tidak ada. */
    fun open(p: String): java.io.InputStream? { val n = realName(p) ?: return null; return if (zip == null) ByteArrayInputStream(eager[n] ?: return null) else zip.getInputStream(entries[n] ?: return null) }

    /** [n] byte pertama bagian [p] (untuk mengenali jenis gambar tanpa mendekompresi seluruhnya). */
    fun head(p: String, n: Int): ByteArray? {
        val name = realName(p) ?: return null
        if (zip == null) return eager[name]?.let { it.copyOf(minOf(n, it.size)) }
        val e = entries[name] ?: return null
        return try {
            zip.getInputStream(e).use { ins ->
                val out = ByteArray(n); var k = 0
                while (k < n) { val r = ins.read(out, k, n - k); if (r <= 0) break; k += r }
                out.copyOf(k)
            }
        } catch (_: Exception) { null }
    }

    /** Mode berkas = isi dibaca dari zip saat diminta (bukan semua di RAM). */
    val lazyParts: Boolean get() = zip != null

    /** Buang DOM hasil penguraian (sudah tidak dipakai sesudah HTML jadi) — paket tetap bisa dibaca untuk gambar. */
    fun dropXml() { synchronized(domCache) { domCache.clear() } }

    override fun close() { try { zip?.close() } catch (_: Exception) {} }

    private companion object {
        fun unzipAll(bytes: ByteArray): Map<String, ByteArray> {
            val files = HashMap<String, ByteArray>()
            // total isi terdekompresi dibatasi (zip bomb) → Files.TooLargeException, bukan kehabisan memori
            var left = Files.ramCap()
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    if (!e.isDirectory) {
                        val b = Files.readCapped(z, left)
                        left -= b.size
                        files[e.name.trimStart('/')] = b
                    }
                    e = z.nextEntry
                }
            }
            return files
        }
    }

    private val domCache = HashMap<String, XNode?>()
    fun has(p: String) = files.containsKey(p)
    fun xml(p: String): XNode? = synchronized(domCache) { domCache.getOrPut(p) { files[p]?.let { try { XmlDom.parse(it) } catch (_: Throwable) { null } } } }

    /** Lembar kerja yang sudah dipangkas: [root] = DOM, [more] = ada isi di baris sesudah batas. */
    class SheetPart(val root: XNode, val more: Boolean)

    /**
     * Lembar kerja [p] tanpa baris sesudah [maxRows], dipangkas SAAT dibaca dari zip. Excel bisa mencatat sampai 1.048.576
     * baris kosong berformat (XML 50+ MB untuk 50 baris isi): [xml] menolaknya / kehabisan memori. Tidak disimpan di
     * cache. null = bagian tidak ada; kegagalan baca DILEMPAR supaya pemanggil bisa menampilkan pesan.
     */
    fun sheet(p: String, maxRows: Int): SheetPart? {
        val n = realName(p) ?: return null
        val src = if (zip == null) ByteArrayInputStream(eager[n] ?: return null) else zip.getInputStream(entries[n] ?: return null)
        val trim = SheetTrim(maxRows)
        val bytes = src.use { trim.read(it) }
        return SheetPart(XmlDom.parse(bytes), trim.more)
    }

    class Rel(val id: String, val type: String, val target: String, val external: Boolean)

    /** Hubungan bagian [part]: id → Rel, target sudah berupa jalur penuh di dalam zip. */
    fun rels(part: String): Map<String, Rel> {
        val dir = part.substringBeforeLast('/', "")
        val relPath = (if (dir.isEmpty()) "" else "$dir/") + "_rels/" + part.substringAfterLast('/') + ".rels"
        val x = xml(relPath) ?: return emptyMap()
        val out = HashMap<String, Rel>()
        for (r in x.all("Relationship")) {
            val id = r.attr("Id") ?: continue
            val t = r.attr("Target") ?: continue
            val ext = r.attr("TargetMode") == "External"
            out[id] = Rel(id, r.attr("Type") ?: "", if (ext) t else resolve(dir, t), ext)
        }
        return out
    }

    fun resolve(dir: String, target0: String): String {
        val target = target0.replace('\\', '/').substringBefore('#')
        if (target.startsWith("/")) return target.trimStart('/')
        val parts = ArrayList<String>()
        if (dir.isNotEmpty()) parts.addAll(dir.split('/'))
        for (seg in target.split('/')) when (seg) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts.add(seg) }
        return parts.joinToString("/")
    }

    /** Bagian utama menurut _rels/.rels (officeDocument). */
    fun mainPart(): String? = rels("").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target
}

/**
 * Menyalin XML lembar kerja sambil membuang `<row>` sesudah [maxRows] (baris di berkas selalu urut naik). Yang dibuang
 * tidak pernah masuk RAM; bagian sesudah `</sheetData>` (gabungan sel, tabel, gambar) tetap utuh.
 */
internal class SheetTrim(private val maxRows: Int, private val cap: Long = Files.ramCap()) {
    /** Ada sel berisi (nilai / rumus / teks) di baris yang dibuang. */
    var more = false
        private set

    // penyangga sendiri: puluhan juta byte & jutaan tag dilewati tanpa membuat objek per tag
    private var tag = ByteArray(1024)
    private var len = 0

    fun read(ins: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream(64 * 1024)
        val buf = ByteArray(64 * 1024)
        var pos = 0; var end = 0
        fun next(): Int {
            if (pos == end) { end = ins.read(buf); pos = 0; if (end <= 0) { end = 0; return -1 } }
            return buf[pos++].toInt() and 0xFF
        }
        var row = 0; var skip = false
        while (true) {
            val b = next()
            if (b < 0) break
            if (b != LT) { if (!skip) { if (out.size() >= cap) throw Files.TooLargeException(cap); out.write(b) }; continue }
            // satu tag utuh; '>' di dalam nilai atribut tidak menutup tag
            len = 0; put(b)
            var quote = 0; var markup = false
            while (true) {
                val c = next()
                if (c < 0) break
                if (len == 1) markup = c == '!'.code || c == '?'.code
                put(c)
                if (quote != 0) { if (c == quote) quote = 0 }
                else if (!markup && (c == '"'.code || c == '\''.code)) quote = c
                else if (c == '>'.code) break
            }
            if (skip) {
                if (isTag("/sheetData")) skip = false
                else if (!more && (isTag("v") || isTag("f") || isTag("is"))) more = true
            } else if (isTag("row")) {
                row = rowNo() ?: (row + 1)
                if (row > maxRows) skip = true
            }
            if (!skip) { if (out.size() + len.toLong() > cap) throw Files.TooLargeException(cap); out.write(tag, 0, len) }
        }
        return out.toByteArray()
    }

    private fun put(c: Int) {
        if (len == tag.size) { if (len * 2L > cap) throw Files.TooLargeException(cap); tag = tag.copyOf(len * 2) }
        tag[len++] = c.toByte()
    }

    /** Tag di penyangga bernama [n]? Awalan namespace diabaikan; tag penutup ditulis "/nama". */
    private fun isTag(n: String): Boolean {
        val close = n[0] == '/'
        if (close != (len > 1 && tag[1].toInt() == '/'.code)) return false
        val from = if (close) 2 else 1
        var s = from; var e = from
        while (e < len) {
            val c = tag[e].toInt()
            if (c == ':'.code) s = e + 1 else if (c == '>'.code || c == '/'.code || c in 0..32) break
            e++
        }
        val k = if (close) 1 else 0
        if (e - s != n.length - k) return false
        for (i in s until e) if (tag[i].toInt() != n[k + i - s].code) return false
        return true
    }

    private fun rowNo(): Int? = ROW_NO.find(String(tag, 0, len, Charsets.UTF_8))?.groupValues?.get(1)?.toIntOrNull()

    private companion object {
        const val LT = '<'.code
        val ROW_NO = Regex("\\sr\\s*=\\s*[\"'](\\d+)[\"']")
    }
}

/**
 * Gambar dokumen, dilayani WebView di https://doc.local/r/<nomor>.
 *
 * Isi gambar TIDAK dimuat saat penguraian: hanya dicatat jalurnya, lalu dibaca dari zip ketika WebView memintanya
 * (lihat OfficeView). Dulu semua foto didekompresi ke RAM sebelum dokumen tampil — dokumen penuh foto lambat dibuka
 * dan bisa kehabisan memori. URL berupa nomor (bukan nama berkas) supaya nama berspasi/beraksara khusus tidak gagal.
 */
class DocRes(private var pkg: OPackage?) : Closeable {
    class Item(val id: Int, val part: String) {
        /** Ukuran tampil terbesar (px CSS) — foto besar diperkecil seperlunya saja. */
        @Volatile var cssW = 0.0
        @Volatile var cssH = 0.0
        /** Isi (hanya bila paketnya bukan berkas, lihat [finish]). */
        @Volatile var bytes: ByteArray? = null
    }

    private val items = ArrayList<Item>()
    private val byPart = HashMap<String, Item>()

    /**
     * URL untuk gambar di bagian [part] yang tampil [cssW]×[cssH] px CSS. null bila bagian tidak ada atau formatnya tidak
     * dikenali sama sekali (pemanggil menampilkan kotak pengganti).
     */
    @Synchronized fun url(part: String, cssW: Double, cssH: Double): String? {
        var it = byPart[part]
        if (it == null) {
            val p = pkg ?: return null
            val real = p.realName(part) ?: return null
            it = byPart[real]
            if (it == null) {
                val head = p.head(real, 2048) ?: return null
                if (!OfficeImage.supported(OfficeImage.kind(head))) return null
                it = Item(items.size, real)
                items.add(it); byPart[real] = it
            }
            byPart[part] = it
        }
        if (cssW.isFinite() && cssW > it.cssW) it.cssW = cssW
        if (cssH.isFinite() && cssH > it.cssH) it.cssH = cssH
        return "https://doc.local/r/" + it.id
    }

    @Synchronized fun item(id: Int): Item? = items.getOrNull(id)
    @Synchronized fun count(): Int = items.size

    /** Isi mentah gambar (dibaca dari zip saat ini). */
    fun read(it: Item): ByteArray? = it.bytes ?: pkg?.files?.get(it.part)

    /**
     * Sesudah penguraian: paket berkas tetap dibuka untuk gambar (DOM dibuang); paket di RAM cukup disimpan bagian
     * gambarnya saja, sisanya dilepas.
     */
    @Synchronized fun finish() {
        val p = pkg ?: return
        if (p.lazyParts) { p.dropXml(); return }
        for (it in items) it.bytes = p.files[it.part]
        pkg = null
    }

    @Synchronized override fun close() { try { pkg?.close() } catch (_: Exception) {}; pkg = null }

    companion object { fun none() = DocRes(null) }
}

/** Hasil render: HTML + gambar ([res]) yang dilayani WebView. [html] dilepas sesudah dimuat (hemat RAM). */
class RenderedDoc(html: String, val res: DocRes, val title: String, val kind: String) : Closeable {
    @Volatile var html: String = html
        private set
    fun dropHtml() { html = "" }
    /** Judul, komentar & catatan kaki dokumen Word; null = tidak ada. */
    @Volatile var marks: ReadMarks? = null
    override fun close() = res.close()
}

/** Utilitas warna & teks yang dipakai ketiga renderer. */
object OxUtil {
    /**
     * Tautan dari dokumen hanya untuk skema aman (http/https/mailto/tel). Selain itu (javascript:, intent:, data:,
     * file:, ...) tidak dijadikan tautan — "javascript:" dijalankan WebView langsung saat diketuk, tanpa lewat
     * pemeriksaan shouldOverrideUrlLoading.
     */
    fun safeHref(h: String?): String? {
        val t = h?.trim() ?: return null
        val l = t.lowercase()
        return if (l.startsWith("http://") || l.startsWith("https://") || l.startsWith("mailto:") || l.startsWith("tel:")) t else null
    }

    /**
     * CSS tambahan dari aplikasi per jenis dokumen ("docx"/"pptx"/"xlsx"): warna kanvas & kontrol pembaca mengikuti
     * tema aplikasi (terang/gelap), sama dengan pembaca PDF & editor. Disisipkan SESUDAH CSS bawaan renderer, hanya
     * untuk layar (@media screen) — cetak tetap putih bersih. Kosong di luar aplikasi (uji JVM).
     */
    @Volatile var viewerCss: (String) -> String = { "" }
    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) when (c) { '<' -> sb.append("&lt;"); '>' -> sb.append("&gt;"); '&' -> sb.append("&amp;"); '"' -> sb.append("&quot;"); else -> sb.append(c) }
        return sb.toString()
    }
    fun hex(rgb: Int) = "#%06x".format(rgb and 0xFFFFFF)
    fun parseHex(s: String?): Int? {
        if (s == null) return null
        val t = s.trim().removePrefix("#")
        return when (t.length) { 6 -> t.toIntOrNull(16); 8 -> t.substring(2).toIntOrNull(16); else -> null }
    }
    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, s: Int) = (x shr s) and 255
        fun m(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * t).toInt().coerceIn(0, 255)
        return (m(16) shl 16) or (m(8) shl 8) or m(0)
    }
    /** Campuran di ruang RGB linear (DrawingML tint/shade, seperti PowerPoint). [t] = bobot warna [b]. */
    fun mixLinear(a: Int, b: Int, t: Float): Int {
        fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        fun srgb(l: Double): Int { val c = if (l <= 0.0031308) l * 12.92 else 1.055 * Math.pow(l, 1 / 2.4) - 0.055; return (c * 255 + 0.5).toInt().coerceIn(0, 255) }
        fun ch(x: Int, sh: Int) = (x shr sh) and 255
        fun m(sh: Int) = srgb(lin(ch(a, sh)) + (lin(ch(b, sh)) - lin(ch(a, sh))) * t)
        return (m(16) shl 16) or (m(8) shl 8) or m(0)
    }

    /** HSL luminance modulation (DrawingML lumMod/lumOff, Excel tint). */
    fun lum(rgb: Int, mod: Float, off: Float): Int {
        val r = ((rgb shr 16) and 255) / 255f; val g = ((rgb shr 8) and 255) / 255f; val b = (rgb and 255) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
        var h = 0f; var s = 0f; var l = (mx + mn) / 2
        if (mx != mn) {
            val d = mx - mn
            s = if (l > 0.5f) d / (2 - mx - mn) else d / (mx + mn)
            h = when (mx) { r -> (g - b) / d + (if (g < b) 6 else 0); g -> (b - r) / d + 2; else -> (r - g) / d + 4 } / 6f
        }
        l = (l * mod + off).coerceIn(0f, 1f)
        fun hue(p: Float, q: Float, t0: Float): Float { var t = t0; if (t < 0) t += 1; if (t > 1) t -= 1
            return when { t < 1f / 6 -> p + (q - p) * 6 * t; t < 0.5f -> q; t < 2f / 3 -> p + (q - p) * (2f / 3 - t) * 6; else -> p } }
        val rr: Float; val gg: Float; val bb: Float
        if (s == 0f) { rr = l; gg = l; bb = l } else {
            val q = if (l < 0.5f) l * (1 + s) else l + s - l * s; val p = 2 * l - q
            rr = hue(p, q, h + 1f / 3); gg = hue(p, q, h); bb = hue(p, q, h - 1f / 3)
        }
        return ((rr * 255 + 0.5f).toInt() shl 16) or ((gg * 255 + 0.5f).toInt() shl 8) or (bb * 255 + 0.5f).toInt()
    }
    /** Excel tint: -1..1 (negatif = lebih gelap). */
    fun tint(rgb: Int, t: Float): Int = if (t < 0) lum(rgb, 1 + t, 0f) else lum(rgb, 1 - t, t)

    /** Nama font Office → keluarga CSS (font pengganti metrik-sama dibundel di aset). */
    fun fontStack(name: String?, serifHint: Boolean = false): String {
        // nama font berasal dari berkas: hanya huruf/angka & tanda aman — tanda kutip / < > { } ; dulu bisa "keluar" dari
        // atribut style atau blok <style> (HTML/skrip sisipan dari dokumen jahat)
        val n = (name ?: "").filter { it.isLetterOrDigit() || it in " -_.+()@\u3000" }.trim()
        val low = n.lowercase()
        val fallback = when {
            low.isEmpty() -> if (serifHint) "'Times New Roman',serif" else "Calibri,sans-serif"
            listOf("times", "cambria", "georgia", "garamond", "book antiqua", "bookman", "palatino", "serif", "minion", "century", "constantia", "baskerville")
                .any { low.contains(it) } && !low.contains("sans") -> "'Times New Roman',serif"
            listOf("courier", "consolas", "mono", "lucida console", "menlo").any { low.contains(it) } -> "'Courier New',monospace"
            listOf("arial", "helvetica", "verdana", "tahoma", "segoe", "trebuchet", "roboto", "open sans", "liberation sans", "noto sans", "gill", "aptos").any { low.contains(it) } -> "Arial,sans-serif"
            else -> "Calibri,sans-serif"
        }
        return if (n.isEmpty()) fallback else "'" + n.replace("'", "") + "'," + fallback
    }

    /**
     * Berkas font pengganti (aset fonts/<nama>-Regular.ttf, dst.) untuk nama font Office — hasilnya sama dengan yang
     * dipakai pratinjau lewat [fontStack] + [fontFaces]: nama dikenal → padanannya; font lain (mis. Tahoma) →
     * cadangan [fontStack] (Times/Courier/Arial/Calibri).
     */
    fun metricFont(name: String?): String {
        val low = (name ?: "").trim().lowercase()
        return when {
            low in setOf("calibri", "calibri light", "carlito") -> "DpMetricA"
            low in setOf("cambria", "caladea") -> "DpMetricB"
            low in setOf("arial", "helvetica", "liberation sans", "arial mt", "aptos", "aptos display", "aptos narrow") -> "DpMetricSans"
            low in setOf("times new roman", "times", "liberation serif") -> "DpMetricSerif"
            low in setOf("courier new", "courier", "liberation mono") -> "DpMetricMono"
            // fontStack = "'Nama',<cadangan>" (atau cadangan saja): ambil keluarga pertama cadangannya
            else -> when (fontStack(name).let { st -> if (st.startsWith("'")) st.substringAfter("',") else st }.substringBefore(',').trim('\'', ' ')) {
                "Times New Roman" -> "DpMetricSerif"
                "Courier New" -> "DpMetricMono"
                "Arial" -> "DpMetricSans"
                else -> "DpMetricA"
            }
        }
    }

    /** CSS @font-face: nama font Office dipetakan ke font pengganti yang ukurannya (metrik) sama. */
    fun fontFaces(base: String): String {
        val sb = StringBuilder()
        fun face(fam: String, file: String) {
            for ((suf, w, st) in listOf(Triple("Regular", 400, "normal"), Triple("Bold", 700, "normal"), Triple("Italic", 400, "italic"), Triple("BoldItalic", 700, "italic")))
                sb.append("@font-face{font-family:'$fam';src:local('$fam'),url('${base}$file-$suf.ttf');font-weight:$w;font-style:$st}")
        }
        for (f in listOf("Calibri", "Calibri Light", "Carlito")) face(f, "DpMetricA")
        for (f in listOf("Cambria", "Caladea")) face(f, "DpMetricB")
        for (f in listOf("Arial", "Helvetica", "Liberation Sans", "Arial MT", "Aptos", "Aptos Display", "Aptos Narrow")) face(f, "DpMetricSans")
        for (f in listOf("Times New Roman", "Times", "Liberation Serif")) face(f, "DpMetricSerif")
        for (f in listOf("Courier New", "Courier", "Liberation Mono")) face(f, "DpMetricMono")
        return sb.toString()
    }

    /** Karakter Symbol/Wingdings (area pribadi Unicode) → karakter Unicode biasa. */
    fun symbolChar(c: Char, font: String?): String {
        val code = c.code
        val f = (font ?: "").lowercase()
        val k = if (code in 0xF000..0xF0FF) code - 0xF000 else code
        if (f.contains("wingdings")) return when (k) {
            0xA7 -> "▪"; 0xA8 -> "◻"; 0x6C -> "●"; 0x6E -> "■"; 0x71 -> "❑"; 0x76 -> "❖"; 0xD8 -> "➢"; 0xFC -> "✓"; 0xFB -> "✗"
            0x9F -> "•"; 0x77 -> "◆"; 0xA1 -> "○"; 0xE0 -> "→"; 0xE8 -> "➔"; 0xF0 -> "⇨"; 0x4A -> "☺"; 0x43 -> "👍"; else -> "•" }
        if (f.contains("symbol")) return when (k) { 0xB7 -> "•"; 0x2D -> "−"; 0xAE -> "→"; 0xD8 -> "¬"; 0xA7 -> "♣"; 0xB0 -> "°"; 0xB4 -> "×"; else -> if (k in 0x20..0x7E) k.toChar().toString() else "•" }
        if (code in 0xF000..0xF0FF) return "•"
        return c.toString()
    }

    fun isImage(path: String): Boolean {
        val p = path.lowercase()
        return p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".gif") || p.endsWith(".bmp") || p.endsWith(".webp") || p.endsWith(".svg")
    }
}
