package cloud.depup.office

import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.io.Reader

/*
 * Dua alat XML untuk menyunting paket Excel TANPA mengubah bagian yang tidak disentuh:
 *
 *  - [RawXml]  : pemindai mengalir — tiap token tetap apa adanya, jadi lembar ratusan MB disalin tanpa masuk RAM.
 *  - [XmlEl]   : pohon kecil yang bisa diubah untuk bagian ringan (workbook, tabel, gambar, ekor lembar).
 *
 * Murni Kotlin (tanpa Android), diuji di JVM.
 */

/** Pemindai token XML mentah. [next] maju satu token; batasnya [s]..[e] di dalam [buf]. */
internal class RawXml(private val rd: Reader) {
    companion object {
        const val END = 0; const val OPEN = 1; const val CLOSE = 2; const val EMPTY = 3; const val TEXT = 4; const val MISC = 5

        /** Pembaca teks sesuai penanda urutan byte (Excel selalu UTF-8; sebagian alat menulis UTF-16). */
        fun reader(ins: InputStream): Reader {
            val p = PushbackInputStream(ins, 4)
            val b = ByteArray(3); var n = 0
            while (n < 3) { val k = p.read(b, n, 3 - n); if (k <= 0) break; n += k }
            fun at(i: Int) = b[i].toInt() and 255
            val skip: Int; val cs = when {
                n >= 2 && at(0) == 0xFF && at(1) == 0xFE -> { skip = 2; Charsets.UTF_16LE }
                n >= 2 && at(0) == 0xFE && at(1) == 0xFF -> { skip = 2; Charsets.UTF_16BE }
                n >= 3 && at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> { skip = 3; Charsets.UTF_8 }
                else -> { skip = 0; Charsets.UTF_8 }
            }
            if (n > skip) p.unread(b, skip, n - skip)
            return InputStreamReader(p, cs)
        }
    }

    var buf = CharArray(1 shl 16); private set
    private var lim = 0
    private var p = 0
    private var eof = false
    var s = 0; private set
    var e = 0; private set
    var kind = END; private set
    private var ns = 0   // awal nama lengkap
    private var nl = 0   // awal nama lokal (sesudah ':')
    private var ne = 0   // akhir nama

    /** Karakter ke-[i] tersedia di penyangga? Isi penyangga digeser (token berjalan mulai di [s]) atau diperbesar. */
    private fun has(i0: Int): Boolean {
        if (i0 < lim) return true
        if (eof) return false
        while (lim <= i0) {
            if (lim == buf.size) buf = buf.copyOf(buf.size * 2)
            val r = rd.read(buf, lim, buf.size - lim)
            if (r < 0) { eof = true; return false }
            lim += r
        }
        return true
    }

    /** Buang yang sudah lewat supaya penyangga tidak tumbuh terus. */
    private fun shift() {
        if (p == 0 || p < buf.size / 2) return
        System.arraycopy(buf, p, buf, 0, lim - p)
        lim -= p; p = 0
    }

    private fun find(from: Int, t: String): Int {
        var i = from
        while (true) {
            if (!has(i + t.length - 1)) return -1
            var k = 0
            while (k < t.length && buf[i + k] == t[k]) k++
            if (k == t.length) return i
            i++
        }
    }

    fun next(): Int {
        shift()
        s = p
        if (!has(p)) { e = p; kind = END; return kind }
        if (buf[p] != '<') {
            var i = p
            while (has(i) && buf[i] != '<') i++
            e = i; p = i; kind = TEXT; return kind
        }
        if (!has(p + 1)) { e = lim; p = lim; kind = TEXT; return kind }
        val c = buf[p + 1]
        if (c == '?' || c == '!') {
            val end = when {
                c == '?' -> find(p + 2, "?>").let { if (it < 0) -1 else it + 2 }
                has(p + 3) && buf[p + 2] == '-' && buf[p + 3] == '-' -> find(p + 4, "-->").let { if (it < 0) -1 else it + 3 }
                has(p + 8) && buf[p + 2] == '[' -> find(p + 9, "]]>").let { if (it < 0) -1 else it + 3 }
                else -> find(p + 2, ">").let { if (it < 0) -1 else it + 1 }
            }
            val cdata = c == '!' && buf[p + 2] == '['
            e = if (end < 0) lim else end
            p = e; kind = if (cdata) TEXT else MISC; return kind
        }
        val close = c == '/'
        ns = p + (if (close) 2 else 1); nl = ns
        var i = ns
        while (has(i) && !(buf[i] <= ' ' || buf[i] == '>' || buf[i] == '/')) { if (buf[i] == ':') nl = i + 1; i++ }
        ne = i
        var q = '\u0000'
        while (has(i)) {
            val ch = buf[i]
            if (q != '\u0000') { if (ch == q) q = '\u0000' }
            else if (ch == '"' || ch == '\'') q = ch
            else if (ch == '>') break
            i++
        }
        if (!has(i)) throw java.io.IOException("XML terpotong")
        kind = if (close) CLOSE else if (buf[i - 1] == '/' && i - 1 >= ne) EMPTY else OPEN
        e = i + 1; p = e
        return kind
    }

    /** Nama lokal token ini = [n]? (tanpa membuat objek) */
    fun isName(n: String): Boolean {
        if (ne - nl != n.length) return false
        for (k in n.indices) if (buf[nl + k] != n[k]) return false
        return true
    }
    val name: String get() = String(buf, nl, ne - nl)
    /** Awalan termasuk titik dua ("x:"), atau "". */
    val prefix: String get() = String(buf, ns, nl - ns)
    val isOpen get() = kind == OPEN || kind == EMPTY

    /** Nilai atribut (sudah diuraikan). [n] boleh berawalan ("r:id"); tanpa awalan cocok dengan nama lokalnya. */
    fun attr(n: String): String? {
        var i = ne; var found: String? = null
        while (i < e) {
            while (i < e && buf[i] <= ' ') i++
            if (i >= e || buf[i] == '>' || buf[i] == '/') break
            val a = i; var al = i
            while (i < e && buf[i] != '=' && buf[i] > ' ') { if (buf[i] == ':') al = i + 1; i++ }
            val z = i
            while (i < e && buf[i] != '"' && buf[i] != '\'') i++
            if (i >= e) break
            val q = buf[i]; val v = i + 1; i = v
            while (i < e && buf[i] != q) i++
            if (eq(a, z, n)) return XmlDom.unescape(String(buf, v, i - v))
            if (al != a && found == null && eq(al, z, n) && !(al - a == 6 && buf[a] == 'x' && buf[a + 1] == 'm')) found = XmlDom.unescape(String(buf, v, i - v))
            i++
        }
        return found
    }
    private fun eq(a: Int, z: Int, n: String): Boolean { if (z - a != n.length) return false; for (k in n.indices) if (buf[a + k] != n[k]) return false; return true }
    fun int(n: String): Int? = attr(n)?.trim()?.toIntOrNull()
    fun on(n: String): Boolean = attr(n).let { it == "1" || it == "true" }

    fun raw(): String = String(buf, s, e - s)

    /** Isi token teks yang sudah diuraikan (termasuk CDATA). */
    fun text(): String {
        if (e - s >= 12 && buf[s] == '<') return String(buf, s + 9, e - s - 12)
        return XmlDom.unescape(String(buf, s, e - s))
    }

    /** Dari token pembuka yang sedang aktif: seluruh elemen (sampai penutupnya) apa adanya. */
    fun element(): String {
        if (kind == EMPTY) return raw()
        val sb = StringBuilder().append(buf, s, e - s)
        var d = 1
        while (d > 0) {
            when (next()) { END -> throw java.io.IOException("XML terpotong"); OPEN -> d++; CLOSE -> d-- }
            sb.append(buf, s, e - s)
        }
        return sb.toString()
    }

    /** Lewati isi elemen pembuka yang sedang aktif. */
    fun skip() { if (kind == EMPTY) return; var d = 1; while (d > 0) when (next()) { END -> return; OPEN -> d++; CLOSE -> d-- } }
}

/** Elemen XML yang bisa diubah; atribut & urutan anak dipertahankan. Teks/komentar disimpan mentah. */
internal class XmlEl(var name: String) {
    /** Nama lengkap → nilai mentah (masih ter-escape). */
    val attrs = LinkedHashMap<String, String>()
    /** [XmlEl] atau String mentah. */
    val kids = ArrayList<Any>()

    val local get() = name.substringAfter(':')
    val pfx get() = if (name.indexOf(':') >= 0) name.substringBefore(':') + ":" else ""
    val els: List<XmlEl> get() = kids.filterIsInstance<XmlEl>()

    private fun key(n: String): String? = if (n in attrs) n else if (n.indexOf(':') >= 0) null else attrs.keys.firstOrNull { it.endsWith(":$n") && !it.startsWith("xmlns:") && !it.startsWith("xml:") }
    operator fun get(n: String): String? = key(n)?.let { XmlDom.unescape(attrs[it]!!) }
    operator fun set(n: String, v: String?) { val k = key(n) ?: n; if (v == null) attrs.remove(k) else attrs[k] = esc(v) }
    fun int(n: String): Int? = get(n)?.trim()?.toIntOrNull()
    fun on(n: String): Boolean = get(n).let { it == "1" || it == "true" }

    fun child(n: String): XmlEl? { for (k in kids) if (k is XmlEl && k.local == n) return k; return null }
    fun all(n: String): List<XmlEl> { val out = ArrayList<XmlEl>(); fun go(x: XmlEl) { for (k in x.kids) if (k is XmlEl) { if (k.local == n) out.add(k); go(k) } }; go(this); return out }
    var text: String
        get() { val sb = StringBuilder(); fun go(x: XmlEl) { for (k in x.kids) if (k is XmlEl) go(k) else if (k is String) sb.append(if (k.startsWith("<![CDATA[")) k.substring(9, k.length - 3) else if (k.startsWith("<!--")) "" else XmlDom.unescape(k)) }; go(this); return sb.toString() }
        set(v) { kids.clear(); if (v.isNotEmpty()) kids.add(escText(v)) }

    fun write(sb: Appendable) {
        sb.append('<').append(name)
        for ((k, v) in attrs) sb.append(' ').append(k).append("=\"").append(v).append('"')
        if (kids.isEmpty()) { sb.append("/>"); return }
        sb.append('>')
        for (k in kids) if (k is XmlEl) k.write(sb) else sb.append(k as String)
        sb.append("</").append(name).append('>')
    }
    override fun toString(): String = StringBuilder().also { write(it) }.toString()

    companion object {
        /** Teks → isi/atribut XML. Karakter kontrol yang dilarang XML dibuang; baris baru di atribut tetap utuh. */
        fun esc(t: String): String {
            var need = false
            for (c in t) if (c == '&' || c == '<' || c == '>' || c == '"' || c < ' ' || c == '\uFFFE' || c == '\uFFFF') { need = true; break }
            if (!need) return t
            val sb = StringBuilder(t.length + 16)
            for (c in t) when {
                c == '&' -> sb.append("&amp;"); c == '<' -> sb.append("&lt;"); c == '>' -> sb.append("&gt;"); c == '"' -> sb.append("&quot;")
                c == '\n' -> sb.append("&#10;"); c == '\r' -> sb.append("&#13;"); c == '\t' -> sb.append("&#9;")
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> {}
                else -> sb.append(c)
            }
            return sb.toString()
        }

        /** Isi elemen: tanda kutip & baris baru tidak perlu diubah (bentuk yang sama dengan tulisan Excel). */
        fun escText(t: String): String {
            var need = false
            for (c in t) if (c == '&' || c == '<' || c == '>' || (c < ' ' && c != '\n' && c != '\t') || c == '\uFFFE' || c == '\uFFFF') { need = true; break }
            if (!need) return t
            val sb = StringBuilder(t.length + 16)
            for (c in t) when {
                c == '&' -> sb.append("&amp;"); c == '<' -> sb.append("&lt;"); c == '>' -> sb.append("&gt;"); c == '\r' -> sb.append("&#13;")
                (c < ' ' && c != '\n' && c != '\t') || c == '\uFFFE' || c == '\uFFFF' -> {}
                else -> sb.append(c)
            }
            return sb.toString()
        }

        /** Satu elemen utuh (boleh didahului prolog). */
        fun parse(xml: String): XmlEl = doc(xml).root

        /** Dokumen: prolog (deklarasi, komentar) + akar. */
        class Doc(val head: String, val root: XmlEl) {
            override fun toString(): String = StringBuilder(head).also { root.write(it) }.toString()
            fun bytes(): ByteArray = toString().toByteArray(Charsets.UTF_8)
        }

        private val ENC = Regex("encoding\\s*=\\s*(\"[^\"]*\"|'[^']*')")

        fun doc(xml: String): Doc {
            val x = RawXml(java.io.StringReader(xml))
            val head = StringBuilder(); var root: XmlEl? = null
            val stack = ArrayList<XmlEl>()
            while (true) {
                val k = x.next()
                if (k == RawXml.END) break
                if (stack.isEmpty() && root != null) continue       // sisa sesudah akar tidak bermakna
                when (k) {
                    RawXml.OPEN, RawXml.EMPTY -> {
                        val el = open(x.raw())
                        if (stack.isEmpty()) root = el else stack.last().kids.add(el)
                        if (k == RawXml.OPEN) stack.add(el)
                    }
                    // "<a></a>" tetap "<a></a>", bukan "<a/>"
                    RawXml.CLOSE -> { if (stack.isEmpty()) throw java.io.IOException("XML tidak seimbang"); stack.removeAt(stack.size - 1).let { if (it.kids.isEmpty()) it.kids.add("") } }
                    else -> if (stack.isEmpty()) head.append(x.buf, x.s, x.e - x.s) else stack.last().kids.add(x.raw())
                }
            }
            if (stack.isNotEmpty()) throw java.io.IOException("XML tidak seimbang")
            // hasil selalu ditulis UTF-8
            return Doc(ENC.replace(head.toString(), "encoding=\"UTF-8\""), root ?: throw java.io.IOException("XML kosong"))
        }

        /** Tag pembuka mentah → elemen beserta atribut mentahnya. */
        fun open(raw: String): XmlEl {
            var i = 1; val n = raw.length
            while (i < n && raw[i] > ' ' && raw[i] != '>' && raw[i] != '/') i++
            val el = XmlEl(raw.substring(1, i))
            while (i < n) {
                while (i < n && raw[i] <= ' ') i++
                if (i >= n || raw[i] == '>' || raw[i] == '/') break
                val a = i
                while (i < n && raw[i] != '=' && raw[i] > ' ') i++
                val an = raw.substring(a, i)
                while (i < n && raw[i] != '"' && raw[i] != '\'') i++
                if (i >= n) break
                val q = raw[i]; val z = raw.indexOf(q, i + 1).let { if (it < 0) n else it }
                val v = raw.substring(i + 1, z)
                el.attrs[an] = if (q == '\'') v.replace("\"", "&quot;") else v
                i = z + 1
            }
            return el
        }
    }
}
