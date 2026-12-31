package cloud.depup.office

import java.io.File
import java.io.FileOutputStream
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Penyimpan .xlsx yang MENAMBAL berkas asal, bukan menulis ulang dari nol (prinsip yang sama dengan mesin Word,
 * [DocxDocument]). Hanya sel, gaya, ukuran, dan struktur yang benar-benar diubah pengguna yang ditulis baru; grafik,
 * gambar, format bersyarat, validasi data, komentar, tabel, pivot, makro, pengaturan cetak, proteksi, dan apa pun yang
 * tidak dikenal DepUp keluar persis seperti aslinya — kecuali rujukannya, yang ikut bergeser bila baris/kolom/lembar
 * disisipkan, dihapus, atau berganti nama, seperti di Excel.
 *
 * Hasilnya dibaca balik dan dibandingkan sel demi sel ([XlsxVerify]) sebelum menggantikan berkas tujuan.
 */
object XlsxPatch {
    /** [notes] = hal yang perlu diketahui pengguna (mis. makro tidak ikut di .xlsx). */
    class Report(val inventory: XlsxInventory, val notes: List<String>)

    /**
     * Simpan [sheets] (urutan editor) ke [out]. [src] = salinan berkas asal. [book] = hasil rumus sekarang. Melempar bila
     * gagal atau hasilnya tidak lolos pemeriksaan; [out] lama tetap utuh. Aman di thread latar selama lembar tidak diubah.
     * [edited] false = tidak ada yang diubah: berkasnya disalin persis. [checking] dipanggil saat pemeriksaan dimulai.
     */
    fun save(src: File, out: File, sheets: List<SheetData>, book: BookEngine, currency: String = "Rp", edited: Boolean = true, checking: () -> Unit = {}): Report {
        val tmp = File(out.parentFile, out.name + Durable.PART)
        try {
            val macro = out.extension.equals("xlsm", true)
            val same = !edited && XlsxPackage(src).use { it.fits(macro) }
            val done = if (same) { src.copyTo(tmp, overwrite = true); XlsxPatcher.Written(emptyList(), emptyMap()) } else XlsxPackage(src).use { pk -> XlsxPatcher(pk, sheets, book, currency, macro).write(tmp) }
            checking()
            val inv = XlsxVerify.check(src, tmp, sheets, currency, done.tables) { book.of(it).spills() }
            Durable.commit(tmp, out, Durable.validZip("[Content_Types].xml"))
            return Report(inv, done.notes)
        } catch (t: Throwable) { tmp.delete(); throw t }
    }

    /** Buku kerja baru (tanpa berkas asal): kerangka kosong yang lembarnya diganti lembar editor — jalur & pemeriksaan yang sama. */
    fun create(out: File, sheets: List<SheetData>, book: BookEngine, currency: String = "Rp", checking: () -> Unit = {}): Report {
        require(sheets.all { it.origin == null })
        val base = File(out.parentFile, out.name + ".base")
        try { blank(base); return save(base, out, sheets, book, currency, checking = checking) } finally { base.delete() }
    }

    private fun blank(f: File) {
        val x = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"; val o = "http://schemas.openxmlformats.org"; val r = "$o/officeDocument/2006/relationships"; val m = "$o/spreadsheetml/2006/main"
        val t = "application/vnd.openxmlformats-officedocument.spreadsheetml"; val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.ROOT).also { it.timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
        ZipOutputStream(FileOutputStream(f).buffered()).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write((x + s).toByteArray(Charsets.UTF_8)); z.closeEntry() }
            fun rels(vararg a: String) = "<Relationships xmlns=\"$o/package/2006/relationships\">" + a.mapIndexed { i, s -> val (type, to) = s.split('|'); "<Relationship Id=\"rId${i + 1}\" Type=\"$type\" Target=\"$to\"/>" }.joinToString("") + "</Relationships>"
            put("[Content_Types].xml", "<Types xmlns=\"$o/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                listOf("xl/workbook" to "$t.sheet.main+xml", "xl/worksheets/sheet1" to "$t.worksheet+xml", "xl/styles" to "$t.styles+xml", "xl/sharedStrings" to "$t.sharedStrings+xml",
                    "docProps/core" to "application/vnd.openxmlformats-package.core-properties+xml", "docProps/app" to "application/vnd.openxmlformats-officedocument.extended-properties+xml")
                    .joinToString("") { (p, c) -> "<Override PartName=\"/$p.xml\" ContentType=\"$c\"/>" } + "</Types>")
            put("_rels/.rels", rels("$r/officeDocument|xl/workbook.xml", "$o/package/2006/relationships/metadata/core-properties|docProps/core.xml", "$r/extended-properties|docProps/app.xml"))
            put("docProps/app.xml", "<Properties xmlns=\"$o/officeDocument/2006/extended-properties\"><Application>DepUp Office</Application></Properties>")
            put("docProps/core.xml", "<cp:coreProperties xmlns:cp=\"$o/package/2006/metadata/core-properties\" xmlns:dcterms=\"http://purl.org/dc/terms/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
                "<dcterms:created xsi:type=\"dcterms:W3CDTF\">$now</dcterms:created><dcterms:modified xsi:type=\"dcterms:W3CDTF\">$now</dcterms:modified></cp:coreProperties>")
            put("xl/workbook.xml", "<workbook xmlns=\"$m\" xmlns:r=\"$r\"><bookViews><workbookView/></bookViews><sheets><sheet name=\"-\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
            put("xl/_rels/workbook.xml.rels", rels("$r/worksheet|worksheets/sheet1.xml", "$r/styles|styles.xml", "$r/sharedStrings|sharedStrings.xml"))
            put("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"$m\"><sheetData/></worksheet>")
            put("xl/sharedStrings.xml", "<sst xmlns=\"$m\"/>")
            put("xl/styles.xml", "<styleSheet xmlns=\"$m\"><fonts count=\"1\"><font><sz val=\"11\"/><color theme=\"1\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill>" +
                "<fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
                "<cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>")
        }
    }
}

/** Isi berkas yang tidak bisa dipertahankan sesudah perubahan ini. [message] layak ditampilkan ke pengguna. */
class XlsxKeepException(message: String) : java.io.IOException(message)

/** Isi satu sel editor → yang ditulis ke berkas. Dipakai penyimpan DAN pemeriksanya, jadi keduanya tidak bisa beda tafsir. */
internal object CellOut {
    /** Rumus bentuk berkas (tanpa "="). */
    class Fx(val body: String, val array: Boolean)
    /** Isi yang berasal dari rumus larik di dekatnya. */
    class Spill(val value: Any?)

    /** Batas isi satu sel Excel; lebih panjang dari ini Excel menawarkan perbaikan. */
    const val MAX_TEXT = 32_767

    private val ERRORS = hashSetOf("#NULL!", "#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#NUM!", "#N/A", "#GETTING_DATA")
    /** Kode galat yang sah di berkas (yang lain membuat Excel menawarkan perbaikan). */
    fun isError(s: String) = s in ERRORS

    /** null = kosong; selain itu Double, String, Boolean, [FormulaEngine.FErr], atau [Fx]. */
    fun of(cell: SheetCell?, currency: String): Any? {
        val t = cell?.valStr ?: return null
        if (t.isEmpty()) return null
        val k = cell.kept
        if (k != null && k.kind == FxKeep.TEXT || t.length > MAX_TEXT) return t.take(MAX_TEXT)
        if (t.length > 1 && t[0] == '=') {
            val array = k?.kind == FxKeep.ARRAY || FxShape.of(t).array
            val b = FxNames.toFile(t.substring(1), array)
            return if (FxSyntax.valid(b)) Fx(b, array) else t
        }
        if (t == "TRUE") return true
        if (t == "FALSE") return false
        if (t[0] == '#' && isError(t)) return FormulaEngine.FErr(t)
        return SheetNumber.parse(t, currency) ?: t
    }
}

/** Pergeseran semua lembar & tabel: dipakai untuk menulis ulang rujukan di luar sel (grafik, nama rentang, validasi, …). */
internal class Remap(val sheets: Map<String, Shift>, val tables: Map<String, TableShift>) {
    /** [name] null = lembar dihapus. */
    class Shift(val rows: LineMap, val cols: LineMap, val old: String, val name: String?) {
        val moved get() = !rows.identity || !cols.identity
        fun range(r: CellRange): CellRange? {
            val a = rows.range(r.top, r.bottom, FormulaRefs.MAX_ROWS) ?: return null; val b = cols.range(r.left, r.right, FormulaRefs.MAX_COLS) ?: return null
            return CellRange(a[0], b[0], a[1], b[1])
        }
        /** Daftar rentang "A1:B2 D4" → keadaan sekarang; null = habis terhapus. */
        fun sqref(s: String): String? = s.trim().split(' ').filter { it.isNotEmpty() }.mapNotNull { p -> CellRec.range(p)?.let { range(it) }?.ref() }.joinToString(" ").ifEmpty { null }
        fun cell(s: String): String? = CellRec.range(s)?.let { r -> val a = rows.toNew(r.top); val b = cols.toNew(r.left); if (a < 0 || b < 0) null else CellRange.a1(a, b) }
    }
    /** Nama kolom lama (huruf kecil) → baru; null = dihapus. */
    class TableShift(val cols: Map<String, String?>, val gone: Boolean)

    /** Tidak ada lembar yang bergeser, berganti nama, atau dihapus. */
    val flat = sheets.values.all { !it.moved && it.name == it.old }
    val identity = tables.isEmpty() && flat

    /** Hanya letak & nama lembar — bentuk yang sama dengan rumus di editor. */
    fun place(f: String, home: Shift?): String = if (flat) f else go(f, home, false)

    /** Rumus bentuk berkas (tanpa "="). [home] = lembar pemilik rujukan tanpa awalan; [inside] = tabel tempat rumusnya berada. */
    fun formula(f: String, home: Shift?, inside: String? = null): String = if (identity) f else go(f, home, true, inside)

    private fun go(f: String, home: Shift?, cols: Boolean, inside: String? = null): String {
        return FormulaRefs.rewrite(f, object : FormulaRefs.Visitor {
            override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?): String? {
                if (p == null) return if (home == null || !home.moved) null else FormulaRefs.moved(a, b, home.rows, home.cols)
                val pre = prefix(p) ?: return "#REF!"
                val s = if (p.external || p.last != null) null else sheets[p.sheet.lowercase()]
                return pre + if (s == null || !s.moved) (if (b == null) "$a" else "$a:$b") else FormulaRefs.moved(a, b, s.rows, s.cols)
            }
            override fun name(p: FormulaRefs.Prefix, name: String): String = prefix(p)?.let { it + name } ?: "#REF!"
            override fun table(name: String, spec: String): String? = if (cols) tableRef(name, spec, inside) else null
        })
    }

    /** Hanya nama kolom tabel (rumus sel sudah digeser editor). */
    fun columns(f: String, inside: String? = null): String = if (tables.isEmpty() || f.indexOf('[') < 0) f else FormulaRefs.rewrite(f, object : FormulaRefs.Visitor {
        override fun table(name: String, spec: String): String? = tableRef(name, spec, inside)
    })

    /** Awalan lembar sesudah ganti nama; null = lembarnya dihapus. */
    private fun prefix(p: FormulaRefs.Prefix): String? {
        if (p.external) return p.raw
        val a = sheets[p.sheet.lowercase()]; val z = p.last?.let { sheets[it.lowercase()] }
        if ((a != null && a.name == null) || (z != null && z.name == null)) return null
        if ((a == null || a.name == a.old) && (z == null || z.name == z.old)) return p.raw
        return FormulaRefs.prefix(a?.name ?: p.sheet, if (p.last == null) null else z?.name ?: p.last)
    }

    private fun tableRef(name: String, spec: String, inside: String?): String? {
        val t = tables[name.ifEmpty { inside ?: return null }.lowercase()] ?: return null
        if (t.gone) return "#REF!"
        val sb = StringBuilder(name); var i = 0; var hit = false
        while (i < spec.length) {
            if (spec[i] == '[') {
                var k = i + 1; val raw = StringBuilder(); var leaf = true
                while (k < spec.length && spec[k] != ']') { if (spec[k] == '[') { leaf = false; break }; if (spec[k] == '\'' && k + 1 < spec.length) k++; raw.append(spec[k]); k++ }
                if (leaf && k < spec.length) {
                    val key = raw.toString().lowercase()
                    if (!spec.startsWith("[#", i) && key in t.cols) {
                        val n = t.cols[key] ?: return "#REF!"
                        sb.append('[').append(n.replace(SPECIAL) { "'" + it.value }).append(']'); hit = true
                    } else sb.append(spec, i, k + 1)
                    i = k + 1; continue
                }
            }
            sb.append(spec[i]); i++
        }
        return if (hit) sb.toString() else null
    }
    private companion object { val SPECIAL = Regex("[\\[\\]#']") }
}

/** Menambah gaya baru ke styles.xml; gaya yang ada (termasuk yang tidak dikenal editor) tidak pernah diubah. */
internal class StylePatch(private val sb: StyleBook, private val currency: String) {
    private val p = sb.pfx
    private val extra = HashMap<String, ArrayList<String>>()
    private val made = HashMap<Pair<CellStyle, Int>, Int>()
    private val index = HashMap<String, HashMap<String, Int>>()
    private val xfStyle = ArrayList(sb.xfs)
    private val byStyle = HashMap<CellStyle, Int>().also { m -> sb.xfs.forEachIndexed { i, s -> m.putIfAbsent(s, i) } }
    private val fmtIds = HashMap<String, Int>().also { m -> sb.numFmts.forEach { (id, c) -> m.putIfAbsent(c, id) } }
    private var nextFmt = maxOf(163, sb.numFmts.keys.maxOrNull() ?: 0) + 1
    val dirty get() = extra.isNotEmpty()
    /** Buku kerja tanpa styles.xml: harus dibuat bila ada gaya baru. */
    val absent get() = sb.sections.isEmpty()

    private fun items(n: String): List<String> = sb.sections.firstOrNull { it.name == n }?.items.orEmpty()
    private fun at(n: String, i: Int): String? = items(n).let { a -> if (i < a.size) a[i] else extra[n]?.getOrNull(i - base(n)) }
    private fun base(n: String) = maxOf(items(n).size, DEFAULTS[n]?.size ?: 0)
    private fun add(n: String, xml: String): Int {
        val m = index.getOrPut(n) { HashMap<String, Int>().also { m -> items(n).forEachIndexed { i, x -> m.putIfAbsent(x, i) } } }
        return m.getOrPut(xml) { val e = extra.getOrPut(n) { ArrayList() }; e.add(xml); base(n) + e.size - 1 }
    }

    fun at(i: Int): CellStyle = xfStyle.getOrNull(i) ?: CellStyle.DEFAULT

    /** Indeks gaya untuk [st]; [orig] = gaya sel itu di berkas (sifat lain — indentasi, rotasi, kunci — dipertahankan). */
    fun xf(st: CellStyle, orig: Int?): Int {
        if (orig != null && at(orig) == st) return orig
        if (orig == null) return byStyle[st] ?: derive(0, st)
        // banyak hal berubah sekaligus = gaya pindahan (urutkan, tempel): pakai gaya aslinya bila ada
        if (groups(at(orig), st) > 1) byStyle[st]?.let { return it }
        return derive(orig, st)
    }

    /** Gaya [i] tanpa tanda "awalan kutip" (sel yang tadinya dipaksa teks, sekarang berisi angka/rumus). */
    fun unquoted(i: Int): Int {
        val raw = at("cellXfs", i) ?: return i
        if (!raw.contains("quotePrefix")) return i
        val x = XmlEl.parse(raw); if (!x.on("quotePrefix")) return i
        x["quotePrefix"] = null
        val n = add("cellXfs", x.toString()); while (xfStyle.size <= n) xfStyle.add(at(i))
        return n
    }

    private fun groups(a: CellStyle, b: CellStyle): Int = (if (sameFont(a, b)) 0 else 1) + (if (a.fill == b.fill) 0 else 1) + (if (sameEdge(a, b)) 0 else 1) +
        (if (a.numFmt == b.numFmt && a.fmt == b.fmt) 0 else 1) + (if (sameAlign(a, b)) 0 else 1)
    private fun sameFont(a: CellStyle, b: CellStyle) = a.bold == b.bold && a.italic == b.italic && a.underline == b.underline && a.strike == b.strike && a.size == b.size && a.color == b.color && a.font == b.font
    private fun sameEdge(a: CellStyle, b: CellStyle) = a.bL == b.bL && a.bT == b.bT && a.bR == b.bR && a.bB == b.bB
    private fun sameAlign(a: CellStyle, b: CellStyle) = a.align == b.align && a.vAlign == b.vAlign && a.wrap == b.wrap

    private fun derive(orig: Int, st: CellStyle): Int = made.getOrPut(st to orig) {
        val was = at(orig)
        val x = XmlEl.parse(at("cellXfs", orig) ?: "<${p}xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/>")
        if (!sameFont(was, st)) { x["fontId"] = add("fonts", font(at("fonts", x.int("fontId") ?: 0), was, st)).toString(); x["applyFont"] = "1" }
        if (was.fill != st.fill) {
            x["fillId"] = if (st.fill == 0) "0" else add("fills", "<${p}fill><${p}patternFill patternType=\"solid\"><${p}fgColor rgb=\"${argb(st.fill)}\"/><${p}bgColor indexed=\"64\"/></${p}patternFill></${p}fill>").toString()
            x["applyFill"] = "1"
        }
        if (!sameEdge(was, st)) { x["borderId"] = add("borders", border(at("borders", x.int("borderId") ?: 0), was, st)).toString(); x["applyBorder"] = "1" }
        if (was.numFmt != st.numFmt || was.fmt != st.fmt) { x["numFmtId"] = numFmt(st).toString(); x["applyNumberFormat"] = "1" }
        if (!sameAlign(was, st)) {
            val a = x.child("alignment") ?: XmlEl(p + "alignment").also { x.kids.add(0, it) }
            if (was.align != st.align) a["horizontal"] = when (st.align) { HAlign.LEFT -> "left"; HAlign.CENTER -> "center"; HAlign.RIGHT -> "right"; else -> null }
            if (was.vAlign != st.vAlign) a["vertical"] = when (st.vAlign) { VAlign.TOP -> "top"; VAlign.CENTER -> "center"; else -> null }
            if (was.wrap != st.wrap) a["wrapText"] = if (st.wrap) "1" else null
            if (a.attrs.isEmpty()) x.kids.remove(a)
            x["applyAlignment"] = "1"
        }
        val i = add("cellXfs", x.toString())
        while (xfStyle.size <= i) xfStyle.add(st)
        i
    }

    private fun argb(c: Int) = String.format(java.util.Locale.ROOT, "FF%06X", c and 0xFFFFFF)

    private fun put(e: XmlEl, order: List<String>, n: String, el: XmlEl?) {
        val at = e.kids.indexOfFirst { it is XmlEl && it.local == n }
        if (at >= 0) { if (el == null) e.kids.removeAt(at) else e.kids[at] = el; return }
        if (el == null) return
        val rank = order.indexOf(n)
        val i = e.kids.indexOfFirst { it is XmlEl && order.indexOf(it.local) > rank }
        if (i < 0) e.kids.add(el) else e.kids.add(i, el)
    }
    private fun el(n: String, vararg a: Pair<String, String>) = XmlEl(p + n).also { for ((k, v) in a) it[k] = v }

    private fun font(raw: String?, was: CellStyle, st: CellStyle): String {
        val f = XmlEl.parse(raw ?: "<${p}font><${p}sz val=\"11\"/><${p}color theme=\"1\"/><${p}name val=\"Calibri\"/><${p}family val=\"2\"/></${p}font>")
        if (was.bold != st.bold) put(f, FONT, "b", if (st.bold) el("b") else null)
        if (was.italic != st.italic) put(f, FONT, "i", if (st.italic) el("i") else null)
        if (was.strike != st.strike) put(f, FONT, "strike", if (st.strike) el("strike") else null)
        if (was.underline != st.underline) put(f, FONT, "u", if (st.underline) el("u") else null)
        if (was.size != st.size) put(f, FONT, "sz", el("sz", "val" to SheetNumber.file((if (st.size > 0f) st.size else CellStyle.BASE_SIZE).toString().toDouble())))
        if (was.color != st.color) put(f, FONT, "color", if (st.color != 0) el("color", "rgb" to argb(st.color)) else el("color", "theme" to "1"))
        if (was.font != st.font) {
            put(f, FONT, "name", el("name", "val" to st.font.ifEmpty { "Calibri" }))
            for (n in listOf("family", "charset", "scheme")) put(f, FONT, n, null)
        }
        return f.toString()
    }

    private fun border(raw: String?, was: CellStyle, st: CellStyle): String {
        val b = XmlEl.parse(raw ?: "<${p}border><${p}left/><${p}right/><${p}top/><${p}bottom/><${p}diagonal/></${p}border>")
        fun side(n: String, alt: String, a: Int, z: Int) {
            if (a == z) return
            val name = if (b.child(alt) != null) alt else n
            put(b, SIDES, name, el(name).also { if (z != 0) { it["style"] = Border.nameOf(Border.kind(z)); it.kids.add(el("color", "rgb" to argb(Border.rgb(z)))) } })
        }
        side("left", "start", was.bL, st.bL); side("right", "end", was.bR, st.bR); side("top", "top", was.bT, st.bT); side("bottom", "bottom", was.bB, st.bB)
        return b.toString()
    }

    private fun numFmt(st: CellStyle): Int {
        val code = st.fmt.ifEmpty {
            when (st.numFmt) {
                CellNumFmt.NUMBER -> return 4; CellNumFmt.THOUSANDS -> return 3; CellNumFmt.PERCENT -> return 10
                CellNumFmt.CURRENCY -> "\"${currency.replace("\"", "")}\" #,##0"; CellNumFmt.DATE -> "dd/mm/yyyy"
                else -> return 0
            }
        }
        if (st.fmt.isNotEmpty() && code == XlsxHtml.BUILTIN[14] && code !in fmtIds) return 14      // tanggal pendek mengikuti wilayah pembukanya
        return fmtId(code)
    }
    private fun fmtId(code: String): Int {
        fmtIds[code]?.let { return it }
        XlsxHtml.BUILTIN.entries.firstOrNull { it.value == code && it.key != 14 }?.let { return it.key }
        return nextFmt++.also { fmtIds[code] = it; extra.getOrPut("numFmts") { ArrayList() }.add(el("numFmt", "numFmtId" to it.toString(), "formatCode" to code).toString()) }
    }

    /** Gaya diferensial untuk saringan menurut warna: yang warnanya sama dipakai lagi. */
    fun dxf(c: FilterRule.Color): Int {
        for (i in items("dxfs").indices) sb.paint(i).let { if (it[if (c.font) 1 else 0] == c.rgb && it[if (c.font) 0 else 1] == 0) return i }
        val rgb = argb(c.rgb)
        return add("dxfs", if (c.font) "<${p}dxf><${p}font>" + (if (c.rgb == 0) "<${p}color auto=\"1\"/>" else "<${p}color rgb=\"$rgb\"/>") + "</${p}font></${p}dxf>"
            else if (c.rgb == 0) "<${p}dxf><${p}fill><${p}patternFill patternType=\"none\"/></${p}fill></${p}dxf>" else "<${p}dxf><${p}fill><${p}patternFill patternType=\"solid\"><${p}fgColor rgb=\"$rgb\"/><${p}bgColor rgb=\"$rgb\"/></${p}patternFill></${p}fill></${p}dxf>")
    }
    /** Gaya diferensial untuk format bersyarat; yang sama persis dipakai lagi. */
    fun dxf(l: RuleLook): Int { for (i in items("dxfs").indices) if (sb.look(i) == l) return i; return ruled.getOrPut(l) { add("dxfs", dxfEl(l, p + "dxf").toString()) } }
    private val ruled = HashMap<RuleLook, Int>()
    fun dxfEl(l: RuleLook, name: String): XmlEl {
        val e = XmlEl(name)
        fun flag(n: String, on: Boolean?) = on?.let { v -> el(n).also { if (!v) it["val"] = "0" } }
        val f = listOfNotNull(flag("b", l.bold), flag("i", l.italic), flag("strike", l.strike), l.underline?.let { v -> el("u").also { if (!v) it["val"] = "none" } }, if (l.color != 0) el("color", "rgb" to argb(l.color)) else null)
        if (f.isNotEmpty()) e.kids.add(el("font").also { it.kids.addAll(f) })
        if (l.fmt.isNotEmpty()) e.kids.add(el("numFmt", "numFmtId" to fmtId(l.fmt).toString(), "formatCode" to l.fmt))
        if (l.fill != 0) e.kids.add(el("fill").also { x -> x.kids.add(el("patternFill").also { it.kids.add(el("bgColor", "rgb" to argb(l.fill))) }) })
        if (l.edged) e.kids.add(el("border").also { x -> for ((n, b) in listOf("left" to l.bL, "right" to l.bR, "top" to l.bT, "bottom" to l.bB)) if (b != RuleLook.KEEP) x.kids.add(el(n, "style" to Border.nameOf(Border.kind(b))).also { it.kids.add(el("color", "rgb" to argb(Border.rgb(b)))) }) })
        return e
    }
    /** Warna sebuah dxf di berkas asal. */
    fun paint(i: Int): IntArray = sb.paint(i)

    fun write(w: Appendable) {
        w.append(sb.head.ifEmpty { "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" }.replace(Regex("encoding\\s*=\\s*\"[^\"]*\""), "encoding=\"UTF-8\"")).append(sb.root)
        val left = LinkedHashMap(extra)
        fun fresh(n: String) {
            val add = left.remove(n) ?: if (absent && n in DEFAULTS) emptyList() else return     // buku kerja tanpa gaya: isi wajibnya ditulis lengkap
            val all = DEFAULTS[n].orEmpty().map { it.replace("<", "<$p").replace("<$p/", "</$p") } + add
            w.append("<$p$n count=\"${all.size}\">"); all.forEach { w.append(it) }; w.append("</$p$n>")
        }
        for (s in sb.sections) {
            // bagian yang belum ada disisipkan menurut urutan skema
            for (n in ORDER) { if (ORDER.indexOf(n) >= ORDER.indexOf(s.name).let { if (it < 0) ORDER.size else it }) break; if (sb.sections.none { it.name == n }) fresh(n) }
            val add = left.remove(s.name)
            if (add == null || s.items == null) { w.append(s.open); s.items?.forEach { w.append(it) }; w.append(s.close); continue }
            val o = XmlEl.open(s.open); val pad = DEFAULTS[s.name].orEmpty().drop(s.items.size)
            o["count"] = (s.items.size + pad.size + add.size).toString()
            w.append(o.toString().removeSuffix("/>")).append('>'); s.items.forEach { w.append(it) }; pad.forEach { w.append(it) }; add.forEach { w.append(it) }; w.append("</$p${s.name}>")
        }
        for (n in ORDER) fresh(n)
        w.append("</${p}styleSheet>")
    }

    private companion object {
        val FONT = listOf("b", "i", "strike", "condense", "extend", "outline", "shadow", "u", "vertAlign", "sz", "color", "name", "family", "charset", "scheme")
        val SIDES = listOf("start", "left", "end", "right", "top", "bottom", "diagonal", "vertical", "horizontal")
        val ORDER = listOf("numFmts", "fonts", "fills", "borders", "cellStyleXfs", "cellXfs", "cellStyles", "dxfs", "tableStyles", "colors", "extLst")
        /** Isi wajib bila bagiannya tidak ada di berkas. */
        val DEFAULTS = mapOf(
            "fonts" to listOf("<font><sz val=\"11\"/><color theme=\"1\"/><name val=\"Calibri\"/><family val=\"2\"/></font>"),
            "fills" to listOf("<fill><patternFill patternType=\"none\"/></fill>", "<fill><patternFill patternType=\"gray125\"/></fill>"),
            "borders" to listOf("<border><left/><right/><top/><bottom/><diagonal/></border>"),
            "cellStyleXfs" to listOf("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/>"),
            "cellXfs" to listOf("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/>")
        )
    }
}

/** Teks bersama: teks baru ditambahkan di akhir; teks yang tidak dipakai lagi dikosongkan (tidak bocor lewat berkas). */
internal class StringPatch(private val pk: XlsxPackage) {
    private val part = pk.part("sharedStrings")
    private val rich = java.util.BitSet()
    val list: List<String> = XlsxBook.strings(pk, rich)
    private val fresh = LinkedHashMap<String, Int>()
    private val seen = java.util.BitSet(); private val used = java.util.BitSet()
    /** false = berkas tidak memakai teks bersama: teks ditulis langsung di selnya. */
    val shared get() = part != null
    val path get() = part

    private val plain: HashMap<String, Int> by lazy {
        val m = HashMap<String, Int>(list.size * 2)
        // teks yang sama persis dengan satu-satunya teks berformat per huruf memakai yang itu (baris yang diurutkan)
        list.forEachIndexed { i, t -> if (rich[i]) m.putIfAbsent(t, i) else { val o = m[t]; if (o == null || rich[o]) m[t] = i } }
        m
    }

    fun saw(i: Int) { if (i >= 0) seen.set(i) }
    fun use(i: Int) { if (i >= 0) used.set(i) }
    fun index(t: String): Int = plain[t]?.also { used.set(it) } ?: fresh.getOrPut(t) { list.size + fresh.size }

    val dirty get() = fresh.isNotEmpty() || gone().cardinality() > 0
    private fun gone(): java.util.BitSet = (seen.clone() as java.util.BitSet).also { it.andNot(used) }

    fun write(w: Writer) {
        val gone = gone(); var i = 0
        pk.open(part!!)!!.use { ins ->
            val x = RawXml(RawXml.reader(ins)); var p = ""
            while (true) {
                val k = x.next()
                if (k == RawXml.END) break
                if (k == RawXml.MISC || k == RawXml.TEXT) { w.write(x.raw()); continue }
                if (x.isName("sst")) {
                    p = x.prefix
                    if (k == RawXml.CLOSE) { tail(w, p); w.write(x.raw()); continue }
                    val o = XmlEl.open(x.raw()); o["count"] = null; o["uniqueCount"] = (list.size + fresh.size).toString()
                    w.write(o.toString().removeSuffix("/>") + ">")
                    if (k == RawXml.EMPTY) { tail(w, p); w.write("</${p}sst>") }
                    continue
                }
                if (x.isName("si") && x.isOpen) { val e = x.element(); w.write(if (gone[i]) "<${p}si><${p}t/></${p}si>" else e); i++ } else w.write(if (x.isOpen) x.element() else x.raw())
            }
        }
    }
    private fun tail(w: Writer, p: String) { for (t in fresh.keys) w.write("<${p}si><${p}t xml:space=\"preserve\">${XmlEl.escText(XlsxText.encode(t))}</${p}t></${p}si>") }
}
