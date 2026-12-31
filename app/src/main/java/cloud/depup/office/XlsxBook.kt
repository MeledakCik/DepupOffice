package cloud.depup.office

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/*
 * Pembaca .xlsx/.xlsm untuk editor Sheet — murni Kotlin (tanpa Android), diuji di JVM.
 *
 * Aturan "isi sel seperti yang tampil di editor" ([CellText], [StyleBook]) dipakai BERSAMA oleh pembaca dan penyimpan
 * ([XlsxPatch]): saat menyimpan, sel yang isinya masih sama dengan hasil baca berarti tidak disentuh pengguna, jadi
 * ditulis kembali apa adanya.
 */

/** Paket .xlsx yang terbuka: bagian, relasi, dan daftar lembar. */
internal class XlsxPackage(file: File) : Closeable {
    private val zip = ZipFile(file)
    /** Nama bagian (tanpa "/" awal) → entri, urut seperti di berkas. */
    val entries = LinkedHashMap<String, ZipEntry>()
    private val lower = HashMap<String, String>()

    init {
        for (e in zip.entries()) if (!e.isDirectory) {
            val n = e.name.replace('\\', '/').trimStart('/')
            if (n !in entries) { entries[n] = e; lower.putIfAbsent(n.lowercase(), n) }
        }
    }

    class Rel(val id: String, val type: String, val target: String, val external: Boolean) {
        fun isA(t: String) = type.endsWith("/$t")
    }

    /** Nama sebenarnya (nama bagian tidak peka huruf besar/kecil; boleh ter-enkode URI). */
    fun real(p: String): String? {
        val q = p.trimStart('/')
        if (q in entries) return q
        lower[q.lowercase()]?.let { return it }
        if (q.indexOf('%') < 0) return null
        val d = try { java.net.URLDecoder.decode(q.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { return null }
        return if (d in entries) d else lower[d.lowercase()]
    }
    fun has(p: String) = real(p) != null
    fun open(p: String): InputStream? = real(p)?.let { zip.getInputStream(entries[it]!!) }
    fun bytes(p: String): ByteArray? = open(p)?.use { Files.readCapped(it) }
    fun text(p: String): String? = bytes(p)?.let { b -> RawXml.reader(b.inputStream()).readText() }
    fun doc(p: String): XmlEl.Companion.Doc? = text(p)?.let { XmlEl.doc(it) }

    fun relPath(part: String): String { val d = part.substringBeforeLast('/', ""); return (if (d.isEmpty()) "" else "$d/") + "_rels/" + part.substringAfterLast('/') + ".rels" }

    private val relCache = HashMap<String, Map<String, Rel>>()
    fun rels(part: String): Map<String, Rel> = relCache.getOrPut(part) {
        val out = LinkedHashMap<String, Rel>()
        val root = try { doc(relPath(part))?.root } catch (_: java.io.IOException) { null }
        for (r in root?.all("Relationship").orEmpty()) {
            val id = r["Id"] ?: continue; val t = r["Target"] ?: continue
            val ext = r["TargetMode"].equals("External", true)
            out[id] = Rel(id, r["Type"].orEmpty(), if (ext) t else resolve(part, t).let { real(it) ?: it }, ext)
        }
        out
    }

    val main: String = rels("").values.firstOrNull { it.isA("officeDocument") && has(it.target) }?.target ?: "xl/workbook.xml"
    val book: XmlEl.Companion.Doc = doc(main) ?: throw java.io.IOException("workbook tidak ada")
    val date1904 = book.root.child("workbookPr")?.on("date1904") == true

    /** Bagian yang dirujuk workbook menurut jenis relasinya. */
    fun part(type: String): String? = rels(main).values.firstOrNull { it.isA(type) && !it.external && has(it.target) }?.target

    val sheets: List<XlsxSheetMeta> = book.root.child("sheets")?.els.orEmpty().filter { it.local == "sheet" }.mapIndexed { i, s ->
        val rel = (s["r:id"] ?: s["id"])?.let { rels(main)[it] }
        val kind = when { rel == null || rel.external || !has(rel.target) -> XlsxSheetMeta.MISSING; rel.isA("worksheet") -> XlsxSheetMeta.SHEET; rel.isA("chartsheet") -> XlsxSheetMeta.CHART; else -> XlsxSheetMeta.OTHER }
        XlsxSheetMeta(i, s["name"] ?: "Sheet${i + 1}", rel?.target.orEmpty(), s["state"] ?: "visible", kind)
    }

    val macro: Boolean get() = part("vbaProject") != null
    /** Jenis isinya sudah cocok dengan ekstensi hasil (.xlsm = bermakro, .xlsx = biasa; templat selalu dikonversi). */
    fun fits(macroOut: Boolean): Boolean {
        val t = doc("[Content_Types].xml")?.root?.els?.firstOrNull { it.local == "Override" && it["PartName"].orEmpty().trimStart('/').equals(main, true) }?.get("ContentType").orEmpty()
        return t.equals(if (macroOut) "application/vnd.ms-excel.sheet.macroEnabled.main+xml" else "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml", true)
    }
    /** Nama rentang buatan pengguna. */
    /** Nama rentang yang tampak di Excel, dengan huruf aslinya. */
    val titles: List<String> by lazy { book.root.child("definedNames")?.els.orEmpty().filter { it["hidden"] != "1" && it["name"]?.startsWith("_xlnm.") == false }.mapNotNull { it["name"] }.distinct() }
    val names: Set<String> by lazy { book.root.child("definedNames")?.els.orEmpty().mapNotNull { d -> d["name"]?.takeIf { !it.startsWith("_xlnm.") }?.lowercase() }.toHashSet() }
    /** Isi nama rentang seluruh buku kerja (nama huruf kecil → rumus asli). */
    val defs: Map<String, String> by lazy { book.root.child("definedNames")?.els.orEmpty().filter { it["localSheetId"] == null && it["name"]?.startsWith("_xlnm.") == false }.associate { it["name"]!!.lowercase() to it.text } }

    override fun close() { try { zip.close() } catch (_: Exception) {} }

    companion object {
        fun resolve(part: String, target: String): String {
            val t = target.replace('\\', '/')
            if (t.startsWith("/")) return t.trimStart('/')
            val out = ArrayList<String>()
            for (s in (part.substringBeforeLast('/', "") + "/" + t).split('/')) when (s) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out.add(s) }
            return out.joinToString("/")
        }
        /** Jalur [to] relatif terhadap bagian [part]. */
        fun relative(part: String, to: String): String {
            val a = part.split('/').dropLast(1); val b = to.split('/')
            var k = 0; while (k < a.size && k < b.size - 1 && a[k] == b[k]) k++
            return "../".repeat(a.size - k) + b.drop(k).joinToString("/")
        }
    }
}

internal class XlsxSheetMeta(val index: Int, val name: String, val path: String, val state: String, val kind: Int) {
    /** Dimuat ke editor? (lembar "sangat tersembunyi", lembar grafik, dan makro tidak dimuat, tapi tetap dijaga) */
    val loaded get() = kind == SHEET && state != "veryHidden"
    companion object { const val SHEET = 0; const val CHART = 1; const val OTHER = 2; const val MISSING = 3 }
}

/** Satu sel mentah dari berkas. Dipakai ulang antar-sel (tanpa objek baru per sel). */
internal class CellRec {
    var r = -1; var c = -1
    /** Letaknya tertulis? (sebagian alat mengosongkannya: letak = sesudah sel sebelumnya) */
    var hasR = false
    var t = ""; var s = 0
    val v = StringBuilder(); var hasV = false
    val f = StringBuilder(); var hasF = false
    var ft = ""; var si: String? = null; var ref: String? = null
    /** Rumus larik dinamis (hasilnya meluber mengikuti datanya), bukan larik lama {=…} yang ukurannya tetap. */
    var cm = false
    /** Letak teks mentah sel ini di penampung barisnya: tag pembuka [a]..[b], seluruhnya [a]..[z]. */
    var a = 0; var b = 0; var z = 0
    /** Letak elemen `<f>`-nya. */
    var fa = 0; var fz = 0

    /** Baca dari token `<c>` yang aktif sampai penutupnya; [raw] (bila ada) menampung teks mentahnya. */
    fun read(x: RawXml, prevCol: Int, raw: StringBuilder?) {
        t = x.attr("t").orEmpty(); s = x.int("s") ?: 0; cm = x.attr("cm") != null
        val at = x.attr("r")
        hasR = at != null
        c = if (at != null) colOf(at) else prevCol + 1
        v.setLength(0); f.setLength(0); hasV = false; hasF = false; ft = ""; si = null; ref = null
        if (raw != null) { a = raw.length; raw.append(x.buf, x.s, x.e - x.s); b = raw.length }
        if (x.kind == RawXml.EMPTY) { if (raw != null) z = raw.length; return }
        var inV = false; var inF = false; var inT = false; var inIs = false; var ph = false
        while (true) {
            val k = x.next()
            if (k == RawXml.END) throw java.io.IOException("Lembar terpotong")
            raw?.append(x.buf, x.s, x.e - x.s)
            when (k) {
                RawXml.OPEN -> when {
                    x.isName("v") -> { inV = true; hasV = true }
                    x.isName("f") -> { inF = true; hasF = true; fx(x); if (raw != null) fa = raw.length - (x.e - x.s) }
                    x.isName("is") -> { inIs = true; hasV = true }
                    x.isName("rPh") -> ph = true
                    x.isName("t") && inIs && !ph -> inT = true
                }
                RawXml.EMPTY -> if (x.isName("f")) { hasF = true; fx(x); if (raw != null) { fa = raw.length - (x.e - x.s); fz = raw.length } } else if (x.isName("v")) hasV = true
                RawXml.TEXT -> if (inF) f.append(x.text()) else if (inV || inT) v.append(x.text())
                RawXml.CLOSE -> when {
                    x.isName("c") -> { if (raw != null) z = raw.length; return }
                    x.isName("v") -> inV = false; x.isName("f") -> { inF = false; if (raw != null) fz = raw.length }; x.isName("t") -> inT = false
                    x.isName("is") -> inIs = false; x.isName("rPh") -> ph = false
                }
            }
        }
    }
    private fun fx(x: RawXml) { ft = x.attr("t").orEmpty(); si = x.attr("si"); ref = x.attr("ref") }

    companion object {
        fun colOf(ref: String): Int { var n = 0; for (ch in ref) { if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else if (ch in 'a'..'z') n = n * 26 + (ch - 'a' + 1) else if (ch != '$') break }; return n - 1 }
        fun rowOf(ref: String): Int { var n = 0; for (ch in ref) if (ch in '0'..'9') n = n * 10 + (ch - '0'); return n - 1 }
        /** "A1:B5" / "A1" / "A:C" / "2:5" → rentang; null bila bukan. */
        fun range(ref: String): CellRange? {
            val p = ref.trim().split(':'); if (p.size > 2 || p[0].isEmpty()) return null
            val a = p[0]; val b = p.getOrElse(1) { a }
            val r = CellRange(rowOf(a).let { if (it < 0) 0 else it }, colOf(a).let { if (it < 0) 0 else it }, rowOf(b).let { if (it < 0) FormulaRefs.MAX_ROWS - 1 else it }, colOf(b).let { if (it < 0) FormulaRefs.MAX_COLS - 1 else it })
            return r.norm()
        }
    }
}

/**
 * Karakter kontrol di dalam teks Excel ditulis "_x000D_"; teks yang kebetulan berbentuk seperti itu diawali "_x005F".
 */
internal object XlsxText {
    private fun hex(s: String, i: Int): Int {
        if (i + 7 > s.length || s[i + 1] != 'x' || s[i + 6] != '_') return -1
        var v = 0
        for (k in i + 2..i + 5) { val d = Character.digit(s[k], 16); if (d < 0) return -1; v = v * 16 + d }
        return v
    }
    fun decode(s: String): String {
        var i = s.indexOf("_x"); if (i < 0) return s
        val sb = StringBuilder(s.length); var from = 0
        while (i >= 0) {
            val v = hex(s, i)
            i = if (v < 0) s.indexOf("_x", i + 1) else { sb.append(s, from, i).append(v.toChar()); from = i + 7; s.indexOf("_x", from) }
        }
        return if (from == 0) s else sb.append(s, from, s.length).toString()
    }
    fun encode(s: String): String {
        if (s.none { bad(it) } && s.indexOf("_x") < 0) return s
        val sb = StringBuilder(s.length + 16)
        for ((i, c) in s.withIndex()) when {
            bad(c) -> sb.append("_x").append(String.format(java.util.Locale.ROOT, "%04X", c.code)).append('_')
            c == '_' && i + 1 < s.length && s[i + 1] == 'x' && hex(s, i) >= 0 -> sb.append("_x005F_")
            else -> sb.append(c)
        }
        return sb.toString()
    }
    private fun bad(c: Char) = (c < ' ' && c != '\n' && c != '\t') || c == '\uFFFE' || c == '\uFFFF'
}

/** Isi sel seperti yang tampil & disunting di editor. */
internal class CellText(private val sst: List<String>, private val hasSheet: (String) -> Boolean) {
    private class Master(val r: Int, val c: Int, val body: String)
    private val shared = HashMap<String, Master>()
    private val support = HashMap<String, Boolean>()
    private val plain = HashMap<String, FxKeep>()

    var text = ""; private set
    var keep: FxKeep? = null; private set
    /** Rumus bentuk berkas (tanpa "="); null = bukan rumus. */
    var body: String? = null; private set
    /** Rumus larik yang dihitung di sini seperti rumus lain: luberannya hidup, bukan rentang terkunci. */
    var live = false; private set

    fun of(k: CellRec) {
        keep = null; body = null; live = false
        if (k.hasF && k.ft != "dataTable") {
            if (k.f.isNotEmpty()) { body = k.f.toString(); if (k.ft == "shared" && k.si != null) shared[k.si!!] = Master(k.r, k.c, body!!) }
            else if (k.ft == "shared" && k.si != null) body = shared[k.si!!]?.let { FormulaRefs.shiftBody(it.body, k.r - it.r, k.c - it.c) }
        }
        val b = body
        if (b == null) {
            text = value(k)
            // teks yang mirip rumus/angka tetap teks (kode barang "1001", NIK): Excel juga tidak menjumlahkannya
            if (text.isNotEmpty() && isText(k) && looksTyped(text)) keep = plain.getOrPut(text) { FxKeep(text, text, FxKeep.TEXT) }
            return
        }
        val array = k.ft == "array"
        text = FxNames.cell(b, array)
        val sure = supported(text)
        live = array && sure && (k.cm || (k.ref?.let { CellRec.range(it) }?.isSingle != false && !FxShape.spills(text)))
        if ((array && !live) || !sure) keep = when {
            k.hasV && k.v.isNotEmpty() || k.t == "str" -> FxKeep(text, typed(k), if (array) FxKeep.ARRAY else FxKeep.FORMULA)
            array -> FxKeep(text, FormulaEngine.LATER, FxKeep.ARRAY)
            else -> null
        }
    }

    fun isText(k: CellRec) = k.t == "s" || k.t == "inlineStr" || k.t == "str"
    /** Diketik ulang, teks ini akan menjadi rumus, angka, atau TRUE/FALSE. */
    private fun looksTyped(t: String): Boolean = when (t[0]) {
        '=' -> t.length > 1; 'T' -> t == "TRUE"; 'F' -> t == "FALSE"; '#' -> CellOut.isError(t)
        else -> SheetNumber.parse(t) != null
    }

    private fun value(k: CellRec): String = when (k.t) {
        "s" -> sst.getOrNull(k.v.trim().toString().toIntOrNull() ?: -1).orEmpty()
        "inlineStr", "str" -> XlsxText.decode(k.v.toString())
        "e" -> k.v.toString()
        "b" -> if (!k.hasV) "" else if (k.v.trim().toString() == "1" || k.v.toString() == "true") "TRUE" else "FALSE"
        "d" -> k.v.toString()
        else -> if (k.v.isNotEmpty()) SheetNumber.text(k.v.toString()) else ""
    }

    /** Hasil rumus yang tersimpan di berkas. */
    fun typed(k: CellRec): Any? = when (k.t) {
        "s", "inlineStr" -> value(k)
        "str" -> XlsxText.decode(k.v.toString())
        "e" -> FormulaEngine.FErr(k.v.toString())
        "b" -> k.v.trim().toString() == "1" || k.v.toString() == "true"
        else -> k.v.toString().trim().toDoubleOrNull() ?: k.v.toString()
    }

    /** Dukungan hanya bergantung pada fungsi, nama lembar, dan bentuk — nomor barisnya disamakan supaya diperiksa sekali. */
    private fun supported(f: String): Boolean {
        val sb = StringBuilder(f.length); var d = false
        for (ch in f) { if (ch in '0'..'9') { if (!d) sb.append('1'); d = true } else { sb.append(ch); d = false } }
        return support.getOrPut(sb.toString()) { FormulaEngine.supported(f, hasSheet) }
    }
}

/** styles.xml: tiap indeks gaya sel → [CellStyle]. [raw] = simpan juga teks aslinya (untuk menambah gaya saat menyimpan). */
internal class StyleBook(xml: java.io.Reader?, private val theme: IntArray, raw: Boolean) {
    class Section(val name: String, val open: String, val close: String, val items: ArrayList<String>?)
    /** Isi styleSheet berurutan (hanya bila raw). */
    val sections = ArrayList<Section>()
    var head = ""; private set
    var root = "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"; private set
    var pfx = ""; private set

    val numFmts = HashMap<Int, String>()
    private class Font(val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val size: Float, val color: Int, val name: String)
    private val fonts = ArrayList<Font>(); private val fills = ArrayList<Int>(); private val borders = ArrayList<IntArray>(); private val dxfs = ArrayList<IntArray>(); private val looks = ArrayList<RuleLook>()
    /** Gaya editor per indeks xf. */
    val xfs = ArrayList<CellStyle>()
    private var indexed = INDEXED

    init {
        val x = RawXml(xml ?: java.io.StringReader(""))
        val xfEls = ArrayList<XmlEl>(); val late = ArrayList<Pair<String, XmlEl>>(); var inside = false
        while (true) {
            val k = x.next()
            if (k == RawXml.END) break
            if (!x.isOpen) { if (raw && !inside) head += x.raw(); continue }
            if (x.isName("styleSheet")) { inside = true; if (raw) root = x.raw(); pfx = x.prefix; continue }
            val n = x.name
            if (n !in LISTS || x.kind == RawXml.EMPTY) {
                val el = if (raw || n == "colors") x.element() else { x.skip(); "" }
                if (n == "colors") XmlEl.parse(el).child("indexedColors")?.els?.mapNotNull { it["rgb"]?.toLongOrNull(16)?.toInt()?.and(0xFFFFFF) }?.let { if (it.isNotEmpty()) indexed = it.toIntArray() + INDEXED.drop(it.size).toIntArray() }
                if (raw) sections.add(Section(n, el, "", if (n in LISTS) ArrayList() else null))
                continue
            }
            val open = x.raw(); val items = ArrayList<String>()
            while (true) {
                val j = x.next()
                if (j == RawXml.END || j == RawXml.CLOSE) break
                if (!x.isOpen) continue
                val el = x.element(); if (raw) items.add(el)
                val e = XmlEl.parse(el)
                when (n) {
                    "numFmts" -> e.int("numFmtId")?.let { id -> numFmts[id] = e["formatCode"].orEmpty() }
                    // warna berindeks khusus (colors) berada SESUDAH bagian ini: diuraikan di akhir
                    "fonts", "fills", "borders", "dxfs" -> late.add(n to e)
                    "cellXfs" -> xfEls.add(e)
                }
            }
            if (raw) sections.add(Section(n, open, x.raw(), items))
        }
        for ((n, e) in late) when (n) { "fonts" -> fonts.add(font(e)); "fills" -> fills.add(fill(e)); "dxfs" -> { dxfs.add(dxf(e)); looks.add(lookOf(e)) }; else -> borders.add(border(e)) }
        for (e in xfEls) xfs.add(style(e))
        if (xfs.isEmpty()) xfs.add(CellStyle.DEFAULT)
    }

    fun at(i: Int): CellStyle = xfs.getOrNull(i) ?: CellStyle.DEFAULT

    /** Warna (isi, teks) sebuah gaya diferensial — dipakai saringan menurut warna; 0 = tanpa warna. */
    fun paint(i: Int): IntArray = dxfs.getOrNull(i) ?: IntArray(2)
    private fun dxf(e: XmlEl): IntArray {
        val f = e.child("fill")?.child("patternFill")
        return intArrayOf(if (f == null || f["patternType"] == "none") 0 else color(f.child("fgColor")) ?: color(f.child("bgColor")) ?: 0, e.child("font")?.child("color")?.let { color(it) } ?: 0)
    }

    /** Tampilan gaya diferensial ke-[i] untuk format bersyarat. */
    fun look(i: Int): RuleLook = looks.getOrNull(i) ?: RuleLook.NONE
    fun rgb(e: XmlEl): Int? = color(e)
    /** Satu `dxf`: hanya yang disebut di sana yang diatur. Berbeda dari gaya sel, warna isi polosnya ada di `bgColor`. */
    fun lookOf(e: XmlEl): RuleLook {
        val f = e.child("font"); val b = e.child("border"); val p = e.child("fill")
        fun on(n: String): Boolean? = f?.child(n)?.let { x -> x["val"].let { it == null || it == "1" || it == "true" } }
        fun side(a: String, z: String): Int { val s = b?.child(a) ?: b?.child(z) ?: return RuleLook.KEEP; val k = Border.kindOf(s["style"]); return if (k == Border.NONE) RuleLook.KEEP else Border.of(k, (color(s.child("color")) ?: 0) and 0xFFFFFF) }
        return RuleLook(p?.child("patternFill")?.let { pattern(it) } ?: p?.child("gradientFill")?.let { g -> g.all("color").mapNotNull { color(it) }.let { if (it.isEmpty()) 0 else RuleRun.mix(it.first(), it.last(), 0.5) } } ?: 0,
            f?.child("color")?.let { color(it) ?: if (it.on("auto")) 0xFF shl 24 else 0 } ?: 0, on("b"), on("i"), f?.child("u")?.let { it["val"] != "none" }, on("strike"),
            side("left", "start"), side("top", "top"), side("right", "end"), side("bottom", "bottom"), e.child("numFmt")?.get("formatCode").orEmpty())
    }
    private fun pattern(p: XmlEl): Int {
        val bg = color(p.child("bgColor")); val fg = color(p.child("fgColor"))
        val k = when (p["patternType"]) { null, "solid" -> return bg ?: fg ?: 0; "none" -> return 0; "gray0625" -> 0.0625; "gray125" -> 0.125; "lightGray", "lightHorizontal", "lightVertical", "lightDown", "lightUp", "lightGrid", "lightTrellis" -> 0.25; "darkGray" -> 0.75; else -> 0.5 }
        return RuleRun.mix(bg ?: -1, fg ?: (0xFF shl 24), k)
    }

    private fun flag(e: XmlEl, n: String) = e.child(n)?.let { it["val"].let { v -> v != "0" && v != "false" } } == true

    private fun font(e: XmlEl): Font {
        val ce = e.child("color"); val c = color(ce)
        return Font(flag(e, "b"), flag(e, "i"), e.child("u")?.let { it["val"] != "none" } == true, flag(e, "strike"), e.child("sz")?.get("val")?.toFloatOrNull() ?: 0f,
            // hitam / warna teks tema = otomatis (tetap terbaca di tema gelap)
            if (c == null || ce?.get("theme") == "1" || (c and 0xFFFFFF) == 0) 0 else c, e.child("name")?.get("val").orEmpty())
    }

    private fun fill(e: XmlEl): Int {
        val p = e.child("patternFill") ?: return 0
        val t = p["patternType"]
        return if (t == null || t == "none" || t == "gray125") 0 else color(p.child("fgColor")) ?: 0
    }

    private fun border(e: XmlEl): IntArray {
        fun side(a: String, b: String): Int {
            val s = e.child(a) ?: e.child(b) ?: return 0
            val k = Border.kindOf(s["style"])
            return if (k == Border.NONE) 0 else Border.of(k, (color(s.child("color")) ?: 0) and 0xFFFFFF)   // tanpa warna = otomatis (hitam)
        }
        return intArrayOf(side("left", "start"), side("top", "top"), side("right", "end"), side("bottom", "bottom"))
    }

    private fun style(x: XmlEl): CellStyle {
        val id = x.int("numFmtId") ?: 0
        val f = fonts.getOrNull(x.int("fontId") ?: 0) ?: Font(false, false, false, false, 0f, 0, "")
        val b = borders.getOrNull(x.int("borderId") ?: 0) ?: IntArray(4)
        val code = numFmts[id]
        val al = x.child("alignment")
        return CellStyle.intern(CellStyle(
            bold = f.bold, italic = f.italic, underline = f.underline, strike = f.strike, color = f.color, fill = fills.getOrNull(x.int("fillId") ?: 0) ?: 0,
            align = when (al?.get("horizontal")) { "left" -> HAlign.LEFT; "center", "centerContinuous" -> HAlign.CENTER; "right" -> HAlign.RIGHT; else -> HAlign.AUTO },
            size = if (f.size > 0f && kotlin.math.abs(f.size - 11f) > 0.01f) f.size else 0f,
            numFmt = when {
                id == 0 || id == 49 -> CellNumFmt.GENERAL
                id in 1..4 || id in 37..40 -> if (id == 1 || id == 3 || id == 37 || id == 38) CellNumFmt.THOUSANDS else CellNumFmt.NUMBER
                id == 9 || id == 10 -> CellNumFmt.PERCENT
                id in 14..22 || id in 27..36 || id in 45..47 -> CellNumFmt.DATE
                code != null -> numFmtOf(code)
                else -> CellNumFmt.GENERAL
            },
            wrap = al?.on("wrapText") == true,
            font = if (f.name.equals("Calibri", true)) "" else f.name,     // "" = Calibri (bawaan editor & penulis xlsx)
            vAlign = when (al?.get("vertical")) { "top" -> VAlign.TOP; "center", "justify", "distributed" -> VAlign.CENTER; else -> VAlign.BOTTOM },
            bL = b[0], bT = b[1], bR = b[2], bB = b[3], fmt = if (id == 0 || id == 49) "" else code ?: XlsxHtml.BUILTIN[id] ?: ""
        ))
    }

    /** Tint Excel = modulasi luminans HSL — rumus yang sama dengan pratinjau ([OxUtil.tint]). null = otomatis. */
    private fun color(e: XmlEl?): Int? {
        if (e == null) return null
        val tint = e["tint"]?.toDoubleOrNull() ?: 0.0
        val rgb = e["rgb"]?.let { v -> (v.toLongOrNull(16) ?: return null).toInt() } ?: e.int("theme")?.let { theme.getOrNull(it) } ?: e.int("indexed")?.let { indexed.getOrNull(it) } ?: return null
        return (0xFF shl 24) or ((if (tint == 0.0) rgb else OxUtil.tint(rgb and 0xFFFFFF, tint.toFloat())) and 0xFFFFFF)
    }

    companion object {
        private val LISTS = setOf("numFmts", "fonts", "fills", "borders", "cellXfs", "dxfs")
        private val QUOTED = Regex("\"[^\"]*\"|\\[[^\\]]*\\]")
        private val DMY = Regex("[dmy]")

        private fun numFmtOf(code: String): Int {
            val c = code.lowercase().replace(QUOTED) { m -> if (m.value.contains("rp") || m.value.contains("$") || m.value.contains("€")) "¤" else "" }
            return when {
                c.contains('%') -> CellNumFmt.PERCENT
                c.contains('¤') || code.contains("Rp") || code.contains('$') || code.contains('€') -> CellNumFmt.CURRENCY
                DMY.containsMatchIn(c.replace("general", "")) && !c.contains('#') && !c.contains('0') -> CellNumFmt.DATE
                c.contains("0.00") || c.contains("0,00") -> CellNumFmt.NUMBER
                c.contains("#,##0") || c.contains("#.##0") -> CellNumFmt.THOUSANDS
                else -> CellNumFmt.GENERAL
            }
        }

        /** Warna tema berurutan seperti indeks Excel: lt1, dk1, lt2, dk2, accent1…6, hlink, folHlink. */
        fun theme(root: XmlEl?): IntArray {
            val cs = root?.all("clrScheme")?.firstOrNull()
            val def = intArrayOf(0xFFFFFF, 0x000000, 0xE7E6E6, 0x44546A, 0x4472C4, 0xED7D31, 0xA5A5A5, 0xFFC000, 0x5B9BD5, 0x70AD47, 0x0563C1, 0x954F72)
            return IntArray(12) { i ->
                val e = cs?.child(ORDER[i])
                (e?.child("srgbClr")?.get("val") ?: e?.child("sysClr")?.get("lastClr"))?.toLongOrNull(16)?.toInt()?.and(0xFFFFFF) ?: def[i]
            }
        }
        private val ORDER = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")

        /** Palet indeks lama Excel (0–63). */
        private val INDEXED = intArrayOf(
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00,
            0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
            0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF, 0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF,
            0x800080, 0x800000, 0x008080, 0x0000FF, 0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
            0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696, 0x003366, 0x339966, 0x003300, 0x333300,
            0x993300, 0x993366, 0x333399, 0x333333
        )
    }
}

/** Isi berkas Excel selain sel biasa: bahan ringkasan "ikut tersimpan" dan pemeriksaan hasil simpan. */
class XlsxInventory {
    /** Urut dari yang paling terasa bila hilang. [counted] = disebut dengan jumlahnya ("3 grafik"). */
    enum class Kind(val label: String, val counted: Boolean = true) {
        CHART("grafik"), IMAGE("gambar"), SHAPE("bentuk"), NOTE("komentar"), TABLE("tabel Excel"), PIVOT("tabel pivot"), RULE("format bersyarat"), CHECK("validasi data"),
        SPARK("sparkline"), SLICER("slicer"), LINK("tautan"), FORMULA("rumus lanjutan"), CHART_SHEET("sheet grafik"), HIDDEN("sheet tersembunyi"),
        FREEZE("Panel beku", false), FILTER("Saringan", false), PAGE("Pengaturan cetak", false), PROTECT("Proteksi", false), MACRO("Makro", false)
    }

    var charts = 0; var images = 0; var shapes = 0; var others = 0
    var notes = 0; var rules = 0; var checks = 0; var tables = 0; var pivots = 0; var links = 0; var sparks = 0; var slicers = 0
    var hiddenSheets = 0; var chartSheets = 0; var names = 0; var foreign = 0; var arrays = 0
    var macro = false; var protect = false; var freeze = false; var filter = false; var page = false; var signed = false; var external = false

    /** Yang ada saja, urut [Kind]. */
    fun items(): List<Pair<Kind, Int>> = Kind.entries.map { k ->
        k to when (k) {
            Kind.CHART -> charts; Kind.IMAGE -> images; Kind.SHAPE -> shapes + others; Kind.NOTE -> notes; Kind.TABLE -> tables; Kind.PIVOT -> pivots; Kind.RULE -> rules; Kind.CHECK -> checks
            Kind.SPARK -> sparks; Kind.SLICER -> slicers; Kind.LINK -> links; Kind.FORMULA -> foreign + arrays; Kind.CHART_SHEET -> chartSheets; Kind.HIDDEN -> hiddenSheets
            Kind.FREEZE -> if (freeze) 1 else 0; Kind.FILTER -> if (filter) 1 else 0; Kind.PAGE -> if (page) 1 else 0; Kind.PROTECT -> if (protect) 1 else 0; Kind.MACRO -> if (macro) 1 else 0
        }
    }.filter { it.second > 0 }

    fun add(o: XlsxInventory) {
        charts += o.charts; images += o.images; shapes += o.shapes; others += o.others; notes += o.notes; rules += o.rules; checks += o.checks; tables += o.tables; pivots += o.pivots; links += o.links
        sparks += o.sparks; slicers += o.slicers; hiddenSheets += o.hiddenSheets; chartSheets += o.chartSheets; names += o.names; foreign += o.foreign; arrays += o.arrays
        macro = macro || o.macro; protect = protect || o.protect; freeze = freeze || o.freeze; filter = filter || o.filter; page = page || o.page; signed = signed || o.signed; external = external || o.external
    }

    companion object {
        fun label(k: Kind, n: Int): String = if (k.counted) "$n ${k.label}" else k.label

        /** "3 grafik, 2 gambar, dan 4 lainnya"; kosong bila tidak ada. */
        fun summary(items: List<Pair<Kind, Int>>, most: Int = 3): String {
            val t = items.map { (k, n) -> label(k, n).let { if (k.counted) it else it.lowercase() } }
            return when { t.isEmpty() -> ""; t.size == 1 -> t[0]; t.size <= most + 1 -> t.dropLast(1).joinToString(", ") + (if (t.size > 2) ", dan " else " dan ") + t.last(); else -> t.take(most).joinToString(", ") + ", dan ${t.size - most} jenis lainnya" }
        }
    }
}

/** Pembaca buku kerja. */
object XlsxBook {
    /**
     * [names] = nama rentang (huruf kecil); [reserved] = nama lembar yang tidak dimuat editor (lembar grafik, sangat
     * tersembunyi) — tidak boleh dipakai lembar lain; [macro] = berisi makro (disimpan sebagai .xlsm); [active] = lembar
     * yang terbuka saat berkasnya terakhir disimpan.
     */
    class Book(val sheets: List<SheetData>, private val whole: XlsxInventory, val names: Set<String>, val reserved: List<String>, val macro: Boolean, val date1904: Boolean = false, val active: Int = 0, val defs: Map<String, String> = emptyMap(), val titles: List<String> = emptyList(), /** Warna tema buku kerjanya. */ internal val tint: IntArray = StyleBook.theme(null)) {
        /** Isi asli yang masih ada setelah [now] (keadaan editor): sheet yang dihapus membawa serta grafik & komentarnya. */
        fun kept(now: List<SheetData> = sheets): XlsxInventory = XlsxInventory().also { t ->
            t.add(whole); t.hiddenSheets += now.count { it.hidden }
            for (s in now) if (s.origin != null) s.extra?.let { e ->
                t.add(e)
                if (s.objects.any { it.gone }) for (o in s.objects) if (o.gone) when (o.kind) { SheetObject.IMAGE -> t.images--; SheetObject.CHART -> t.charts--; SheetObject.SHAPE -> t.shapes--; else -> t.others-- }
                t.rules -= e.rules - s.rules.count { it.from != null }
                if (s.notes.isNotEmpty() && !(s.rowMap.identity && s.colMap.identity)) t.notes -= s.notes.keys.count { k -> s.rowMap.toNew((k shr 32).toInt()) < 0 || s.colMap.toNew(k.toInt()) < 0 }
            }
        }
    }

    /**
     * null = bukan buku kerja yang terbaca. OutOfMemoryError diteruskan ke pemanggil. [light] = tanpa isi sel (memulihkan
     * draf: isinya dari draf; yang dibutuhkan hanya tabel, komentar, objek, dan format kosong dari berkasnya).
     */
    fun read(f: File, limit: Int = Int.MAX_VALUE, light: Boolean = false): Book? = try { XlsxPackage(f).use { read(it, limit, light) } } catch (_: Exception) { null }

    internal fun theme(pk: XlsxPackage): IntArray = StyleBook.theme(try { pk.part("theme")?.let { pk.doc(it)?.root } } catch (_: java.io.IOException) { null })
    internal fun styles(pk: XlsxPackage, raw: Boolean): StyleBook = pk.part("styles")?.let { p -> pk.open(p)!!.use { StyleBook(RawXml.reader(it), theme(pk), raw) } } ?: StyleBook(null, theme(pk), raw)

    /** Teks bersama (teks kaya diratakan; furigana dilewati). [rich] menandai teks yang punya format per huruf. */
    internal fun strings(pk: XlsxPackage, rich: java.util.BitSet? = null): ArrayList<String> {
        val out = ArrayList<String>()
        val p = pk.part("sharedStrings") ?: return out
        pk.open(p)!!.use { ins ->
            val x = RawXml(RawXml.reader(ins)); val sb = StringBuilder()
            var inT = false; var ph = false
            while (true) when (x.next()) {
                RawXml.END -> return out
                RawXml.OPEN -> if (x.isName("t")) inT = !ph else if (x.isName("si")) sb.setLength(0) else if (x.isName("rPh")) ph = true else if (x.isName("r")) rich?.set(out.size)
                RawXml.EMPTY -> if (x.isName("si")) out.add("")
                RawXml.TEXT -> if (inT) sb.append(x.text())
                RawXml.CLOSE -> if (x.isName("t")) inT = false else if (x.isName("rPh")) ph = false else if (x.isName("si")) out.add(XlsxText.decode(sb.toString()))
            }
        }
    }

    internal fun read(pk: XlsxPackage, limit: Int = Int.MAX_VALUE, light: Boolean = false): Book? {
        val theme = theme(pk); val styles = styles(pk, false); val sst = strings(pk)
        val inv = XlsxInventory()
        // dibatasi (sampul) = lembar yang tampil dulu; yang disembunyikan di Excel tidak muncul di sampul
        val loaded = pk.sheets.filter { it.loaded }.let { l -> if (limit >= l.size) l else l.sortedBy { it.state == "hidden" }.take(limit) }
        val names = loaded.mapTo(HashSet()) { it.name.lowercase() }
        val out = ArrayList<SheetData>()
        for (m in loaded) {
            val own = XlsxInventory()
            val sheet = SheetData(m.name, mutableListOf(), 1).also { it.hidden = m.state == "hidden"; it.extra = own }
            SheetReader(pk, m, styles, theme, CellText(sst) { it.lowercase() in names }, own, light).into(sheet)
            out.add(sheet)
        }
        if (out.isEmpty()) return null
        package1(pk, inv); inv.hiddenSheets = pk.sheets.count { !it.loaded && it.state != "visible" }
        val tab = pk.book.root.child("bookViews")?.els?.firstOrNull()?.int("activeTab") ?: 0
        val active = loaded.indexOfFirst { it.index == tab && it.state == "visible" }.let { if (it >= 0) it else loaded.indexOfFirst { m -> m.state == "visible" } }
        return Book(out, inv, pk.names, pk.sheets.filter { !it.loaded }.map { it.name }, pk.macro, pk.date1904, active.coerceIn(0, out.size - 1), pk.defs, pk.titles, theme)
    }

    /** Isi di luar lembar yang dimuat. */
    internal fun package1(pk: XlsxPackage, inv: XlsxInventory) {
        inv.hiddenSheets = pk.sheets.count { it.state != "visible" }; inv.chartSheets = pk.sheets.count { it.kind == XlsxSheetMeta.CHART }
        inv.names = pk.names.size; inv.macro = pk.macro; inv.pivots = pk.entries.keys.count { it.startsWith("xl/pivotTables/") && it.endsWith(".xml") }
        inv.external = pk.rels(pk.main).values.any { it.isA("externalLink") }
        inv.signed = pk.rels("").values.any { it.type.contains("digital-signature") }
        if (pk.book.root.child("workbookProtection")?.let { it.on("lockStructure") || it.on("lockWindows") || it.on("lockRevision") } == true) inv.protect = true
        if (pk.book.root.child("definedNames")?.els.orEmpty().any { it["name"].orEmpty().startsWith("_xlnm.Print_") }) inv.page = true
    }
}

/** Satu lembar kerja → [SheetData]. */
internal class SheetReader(
    private val pk: XlsxPackage, private val m: XlsxSheetMeta, private val styles: StyleBook, private val theme: IntArray, private val cells: CellText, private val inv: XlsxInventory,
    private val light: Boolean = false
) {
    fun into(sheet: SheetData) {
        val rows = sheet.rows
        val blanks = BlankStyles()
        val colW = HashMap<Int, Float>(); val arrays = ArrayList<CellRange>(); val spills = ArrayList<CellRange>()
        val rowH = HashMap<Int, Float>()
        // Tinggi baris yang belum tentu dipakai: Excel bisa mencatat ~1 juta baris kosong bertinggi khusus di bawah isi.
        // Ditampung ringkas (larik primitif) dan baru dipindah ke rowH bila ada isi di bawahnya.
        var pendR = IntArray(256); var pendH = FloatArray(256); var pendN = 0
        fun commitPending(upTo: Int) {
            var i = 0
            while (i < pendN && pendR[i] <= upTo) { rowH[pendR[i]] = pendH[i]; i++ }
            if (i > 0) { System.arraycopy(pendR, i, pendR, 0, pendN - i); System.arraycopy(pendH, i, pendH, 0, pendN - i); pendN -= i }
        }
        // baris tersembunyi & tingginya yang asli: bila saringanlah yang menyembunyikannya, tingginya kembali saat saringan dilepas
        val hid = java.util.BitSet(); val hidH = HashMap<Int, Float>(); var filter: SheetFilter? = null; var viewed = false
        var maxCol = -1; var row = -1; var col = -1; var defRowHt = 15f; var count = 0      // jumlah baris sampai isi terakhir
        val k = CellRec(); val tableIds = ArrayList<String>(); var drawing: String? = null; val rules = RuleXml.Reader(styles)
        val x = RawXml(RawXml.reader(pk.open(m.path) ?: return))
        try {
            while (true) {
                val t = x.next()
                if (t == RawXml.END) break
                if (!x.isOpen) continue
                when {
                    x.isName("c") -> {
                        k.read(x, col, null); k.r = row; col = k.c
                        if (row < 0 || col < 0) continue
                        cells.of(k)
                        // isi luberan dihitung dari rumusnya, bukan disimpan sebagai isi sel
                        val under = spills.isNotEmpty() && !k.hasF && spills.any { it.contains(row, col) }
                        val st = styles.at(k.s); val text = if (under) "" else cells.text
                        if (cells.live) k.ref?.let { CellRec.range(it) }?.let { if (!it.isSingle) { spills.add(it); count = maxOf(count, it.bottom + 1); maxCol = maxOf(maxCol, it.right) } }
                        if (cells.keep != null && !under) when (cells.keep!!.kind) { FxKeep.FORMULA -> inv.foreign++; FxKeep.ARRAY -> inv.arrays++ }
                        // rumus larik & tabel data: selnya satu kesatuan, tidak bisa diubah sebagian
                        if ((k.ft == "array" && !cells.live) || k.ft == "dataTable") k.ref?.let { CellRec.range(it) }?.let { if (!it.isSingle) arrays.add(it) }
                        // Sel kosong yang gayanya tidak tampak tidak menjadi sel: lembar dengan format kolom ditarik sampai
                        // baris 1.048.576 dulu membuat jutaan sel kosong. Formatnya diingat untuk saat selnya diisi.
                        if (text.isEmpty() && !st.visibleWhenEmpty) { if (!st.isDefault) blanks.cell(row, col, st); continue }
                        commitPending(row); if (row >= count) count = row + 1
                        if (col > maxCol) maxCol = col
                        if (light) continue
                        while (rows.size <= row) rows.add(ArrayList())
                        val list = rows[row]
                        while (list.size < col) list.add(SheetCell(""))
                        val cell = if (list.size == col) SheetCell(text, st).also { list.add(it) } else list[col].also { it.valStr = text; it.style = st }
                        cell.keep = if (under) null else cells.keep
                    }
                    x.isName("row") -> {
                        row = x.int("r")?.minus(1) ?: (row + 1); col = -1
                        val h = height(x, defRowHt)
                        if (h == 0f && x.on("hidden")) { hid.set(row); natural(x, defRowHt).let { if (it > 0f) hidH[row] = it } }
                        if (h >= 0f) {
                            if (pendN == pendR.size) { pendR = pendR.copyOf(pendN * 2); pendH = pendH.copyOf(pendN * 2) }
                            pendR[pendN] = row; pendH[pendN] = h; pendN++
                        }
                        if (x.on("customFormat")) styles.at(x.int("s") ?: 0).let { if (!it.isDefault) blanks.row(row, it) }
                    }
                    x.isName("sheetFormatPr") -> {
                        x.attr("defaultRowHeight")?.toFloatOrNull()?.let { defRowHt = it; sheet.rowH.def = SheetUnits.ofPt(it) }
                        defWidth(x)?.let { sheet.colW.def = it }
                    }
                    x.isName("col") -> {
                        val a = (x.int("min") ?: 1) - 1; val b = (x.int("max") ?: (a + 1)) - 1
                        widths(x, sheet.colW.def, a, b, colW)
                        x.int("style")?.let { s -> styles.at(s).let { if (!it.isDefault) blanks.col(a, b, it) } }
                    }
                    x.isName("mergeCell") -> x.attr("ref")?.let { CellRec.range(it) }?.let { if (!it.isSingle && it.bottom < FormulaRefs.MAX_ROWS) sheet.merges.add(it) }
                    x.isName("tablePart") -> x.attr("r:id")?.let { tableIds.add(it) }
                    x.isName("drawing") -> drawing = x.attr("r:id")
                    x.isName("sheetView") -> { val v = XmlEl.parse(x.element()); if (!viewed) { viewed = true; sheet.freeze = FilterXml.freeze(v); if (!sheet.freeze.none) inv.freeze = true } }
                    x.isName("conditionalFormatting") -> if (x.kind == RawXml.OPEN) { val e = XmlEl.parse(x.element()); if (e["sqref"] != null) rules.main(e) else rules.ext(e) }
                    x.isName("dataValidation") -> inv.checks++
                    x.isName("hyperlink") -> inv.links++
                    x.isName("autoFilter") -> { inv.filter = true; filter = FilterXml.read(XmlEl.parse(x.element()), styles::paint) }
                    x.isName("sheetProtection") -> if (x.on("sheet")) inv.protect = true
                    x.isName("sparkline") -> inv.sparks++
                    x.isName("slicer") -> inv.slicers++
                    x.isName("headerFooter") -> if (x.kind == RawXml.OPEN) inv.page = true
                    x.isName("brk") -> inv.page = true
                    x.isName("customSheetViews") -> x.skip()
                }
            }
        } catch (_: java.io.IOException) {}   // lembar terpotong: yang sempat terbaca tetap ditampilkan

        sheet.cols = (maxCol + 1).coerceAtLeast(2)
        for (g in sheet.merges) if (g.right + 1 > sheet.cols) sheet.cols = g.right + 1
        // baris kosong di bawah isi tidak dimuat, kecuali tempat sel gabungan yang masih dekat (kotak tanda tangan, catatan kaki)
        if (count == 0) count = 1
        val near = count + 200
        for (g in sheet.merges) if (g.top in count until near) count = maxOf(count, minOf(g.bottom, near) + 1)
        // kisi sampai ke gambar & grafik yang letaknya di luar isi, supaya bisa digulir ke sana
        val rels = pk.rels(m.path)
        val art = drawing?.let { rels[it] }?.target?.let { p -> try { pk.doc(p)?.root } catch (_: java.io.IOException) { null } }
        if (art != null) for ((_, a) in SheetObject.anchors(art)) {
            val e = a.child("to") ?: a.child("from") ?: continue
            e.child("row")?.text?.trim()?.toIntOrNull()?.let { if (it in count until count + ART_ROWS) count = it + 1 }
            e.child("col")?.text?.trim()?.toIntOrNull()?.let { if (it in sheet.cols until sheet.cols + ART_COLS) sheet.cols = it + 1 }
        }
        if (!light) while (rows.size < count) rows.add(ArrayList())
        commitPending(count - 1)
        for ((r, h) in rowH) if (r < count) sheet.rowH.set(r, h)
        sheet.merges.removeAll { it.top >= count }
        blanks.base = styles.at(0)   // sel baru mengikuti font bawaan buku kerja (mis. Arial 10), seperti di Excel
        if (!blanks.isEmpty || !blanks.base.isDefault) sheet.blanks = blanks
        sheet.arrays = arrays
        val filters = ArrayList<SheetFilter>(); filter?.let { filters.add(it) }
        if (tableIds.isNotEmpty()) sheet.tables = tableIds.mapNotNull { id -> rels[id]?.let { table(it.target, count, filters) } }
        for (t in sheet.tables) if (t.ref.right + 1 > sheet.cols) sheet.cols = t.ref.right + 1
        for ((c, w) in colW) if (c < sheet.cols + SPARE_COLS) sheet.colW.set(c, w)
        sheet.origin = SheetOrigin(m.index, m.name, count, sheet.cols)
        sheet.filters = filters; sheet.hadFilter = filter != null
        sheet.rules = rules.done(); sheet.rulesFrom = sheet.rules; inv.rules += sheet.rules.size
        if (!hid.isEmpty && filters.any { it.active }) {
            val veil = java.util.BitSet()
            for (f in filters) if (f.active) SheetFilters.range(sheet, f)?.let { g -> var r = hid.nextSetBit(g.top + 1); while (r in 0..g.bottom) { veil.set(r); sheet.rowH.set(r, hidH[r]); r = hid.nextSetBit(r + 1) } }
            sheet.rowH.veil = veil
        }
        if (art != null) try { objects(rels[drawing!!]!!.target, art, sheet) } catch (_: Exception) {}
        rels.values.firstOrNull { it.isA("comments") }?.let { r -> try { notes(r.target, sheet) } catch (_: Exception) {} }
    }

    private fun table(path: String, rowCount: Int, filters: MutableList<SheetFilter>): SheetTable? {
        val t = try { pk.doc(path)?.root } catch (_: java.io.IOException) { null } ?: return null
        inv.tables++
        val ref = t["ref"]?.let { CellRec.range(it) } ?: return null
        val si = t.child("tableStyleInfo")
        t.child("autoFilter")?.let { FilterXml.read(it, styles::paint, t["displayName"] ?: t["name"].orEmpty()) }?.let { filters.add(it); inv.filter = true }
        return SheetTable(t["displayName"] ?: t["name"].orEmpty(), ref, ref.bottom >= rowCount, t.int("headerRowCount") ?: 1, t.int("totalsRowCount") ?: 0,
            si?.get("showRowStripes").let { it == null || it == "1" || it == "true" }, if (si == null) null else XlsxTableLook.of(si["name"]) { theme.getOrNull(it) })
    }

    private fun objects(path: String, root: XmlEl, sheet: SheetData) {
        val rels = pk.rels(path)
        val list = SheetObject.read(path, root) { id -> rels[id]?.takeIf { !it.external && pk.has(it.target) }?.target }.map { SheetObject.measured(it, sheet) }
        for (o in list) when (o.kind) { SheetObject.IMAGE -> inv.images++; SheetObject.CHART -> inv.charts++; SheetObject.SHAPE -> inv.shapes++; else -> inv.others++ }
        sheet.objects = list; sheet.objectsFrom = list
    }

    private fun notes(path: String, sheet: SheetData) {
        val root = pk.doc(path)?.root ?: return
        val who = root.child("authors")?.els?.map { it.text }.orEmpty()
        val out = HashMap<Long, SheetNote>()
        for (c in root.child("commentList")?.els.orEmpty()) {
            val at = c["ref"]?.let { CellRec.range(it) } ?: continue
            val by = who.getOrNull(c.int("authorId") ?: 0).orEmpty(); val text = XlsxText.decode(c.child("text")?.all("t")?.joinToString("") { it.text }.orEmpty())
            // Excel menulis ulang nama penulisnya di baris pertama catatan
            out[SheetData.cellKey(at.top, at.left)] = SheetNote(by.takeUnless { it.startsWith("tc={") }.orEmpty(), (if (by.isNotEmpty() && text.startsWith("$by:")) text.substring(by.length + 1) else text).trim())
        }
        try { threads(sheet, out) } catch (_: Exception) {}
        inv.notes += out.size
        sheet.notes = out
    }

    /** Komentar berutas (Excel 365): isi aslinya ada di bagian tersendiri; yang di daftar lama hanya teks pengganti. */
    private fun threads(sheet: SheetData, out: MutableMap<Long, SheetNote>) {
        val part = pk.rels(m.path).values.firstOrNull { it.isA("threadedComment") }?.target ?: return
        val who = pk.rels(pk.main).values.firstOrNull { it.isA("person") }?.target?.let { pk.doc(it)?.root }?.els.orEmpty().associate { it["id"].orEmpty() to it["displayName"].orEmpty() }
        val first = HashMap<String, Pair<Long, SheetNote>>(); val more = HashMap<String, ArrayList<SheetNote>>()
        for (c in pk.doc(part)?.root?.els.orEmpty()) {
            val n = SheetNote(who[c["personId"].orEmpty()].orEmpty(), c.child("text")?.text.orEmpty().trim()); val up = c["parentId"]
            if (up != null) more.getOrPut(up) { ArrayList() }.add(n) else CellRec.range(c["ref"] ?: continue)?.let { first[c["id"].orEmpty()] = SheetData.cellKey(it.top, it.left) to n }
        }
        for ((id, p) in first) out[p.first] = SheetNote(p.second.author, p.second.text, more[id].orEmpty())
    }

    companion object {
        /** Lebar kolom dimuat sampai sekian kolom melewati isi. */
        const val SPARE_COLS = 64
        /** Sejauh ini di luar isi, kisi masih diperpanjang sampai ke gambar/grafiknya. */
        const val ART_ROWS = 20_000
        const val ART_COLS = 256

        /** Tinggi baris khusus (satuan lembar); 0 = disembunyikan, -1 = bawaan. */
        fun height(x: RawXml, def: Float): Float {
            return if (x.on("hidden")) 0f else natural(x, def)
        }
        /** Tinggi baris tanpa melihat apakah ia tersembunyi; -1 = bawaan. */
        fun natural(x: RawXml, def: Float): Float {
            val ht = x.attr("ht")?.toFloatOrNull() ?: return -1f
            return if (x.attr("customHeight") == "1" || kotlin.math.abs(ht - def) > 0.01f) SheetUnits.ofPt(ht) else -1f
        }
        fun defWidth(x: RawXml): Float? = (x.attr("defaultColWidth")?.toFloatOrNull() ?: x.attr("baseColWidth")?.toFloatOrNull()?.plus(0.71f))?.let { SheetUnits.ofChars(it) }

        /** Lebar khusus dari satu elemen `<col>` untuk kolom [a]..[b]. */
        fun widths(x: RawXml, def: Float, a: Int, b: Int, out: MutableMap<Int, Float>) {
            val w = x.attr("width")?.toFloatOrNull(); val hidden = x.on("hidden"); val custom = x.on("customWidth")
            val v = when { hidden -> 0f; w != null && (custom || kotlin.math.abs(SheetUnits.ofChars(w) - def) >= 1f) -> SheetUnits.ofChars(w); else -> return }
            for (c in a..minOf(b, FormulaRefs.MAX_COLS - 1)) out[c] = v
        }
    }
}
