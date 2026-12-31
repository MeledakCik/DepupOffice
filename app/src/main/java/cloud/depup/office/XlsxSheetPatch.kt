package cloud.depup.office

import java.io.Writer

/**
 * Menulis ulang satu lembar kerja sambil MENGALIR: tiap baris & sel berkas asal dipasangkan dengan keadaan editor
 * lewat peta baris/kolomnya ([LineMap]). Yang sama disalin apa adanya; hanya yang berubah yang ditulis baru.
 *
 * [sheet] null = lembar yang tidak dimuat editor (sangat tersembunyi, makro): isinya tetap, hanya rujukannya disesuaikan.
 */
internal class SheetPatch(
    private val path: String, private val sheet: SheetData?, private val origin: SheetOrigin?, private val sh: Remap.Shift, private val remap: Remap,
    private val styles: StylePatch, private val strings: StringPatch, private val cells: CellText, private val tail: SheetTail,
    private val calc: BookEngine,
    /** Penanda rumus larik dinamis (atribut cm); 0 = tidak dipakai. */
    private val dynamic: Int, private val currency: String,
    /** Teks yang dipaksakan (kepala tabel Excel harus sama dengan nama kolomnya): baris → kolom → teks. */
    private val forced: Map<Int, Map<Int, String>>,
    /** Rumus larik (sel kiri-atas, koordinat asal) yang harus dilepas menjadi nilai. */
    private val loose: Set<Long>,
    /** Unsur `drawing` baru untuk awalan nama yang dipakai lembarnya; null = lembar ini tidak mendapat bagian gambar baru. */
    private val art: ((String) -> String)? = null
) {
    /** Sel yang teksnya melewati batas Excel dan dipotong. */
    var trimmed = 0; private set

    private fun value(s: SheetData, r: Int, c: Int): Any? = calc.value(s, r, c)
    /** Rentang yang ditempati hasil rumus larik. */
    private val spills: List<CellRange> = if (sheet == null) emptyList() else calc.of(sheet).spills()
    private fun spillAt(r: Int, c: Int): CellRange? { for (g in spills) if (g.contains(r, c)) return g; return null }
    /** Sel kosong [x] yang berisi hasil rumus di dekatnya. */
    private fun over(r: Int, c: Int, x: SheetCell?) = spills.isNotEmpty() && x?.valStr.isNullOrEmpty() && spillAt(r, c) != null

    private lateinit var w: Writer
    private var p = ""
    private val k = CellRec()
    private val raw = StringBuilder()
    private val out = StringBuilder()
    /** Rumus bersama yang induknya sudah tidak ada: turunannya ditulis utuh. */
    private val orphan = HashSet<String>()
    private class Seg(val a: Int, val b: Int, val el: XmlEl)
    private val segs = ArrayList<Seg>()
    private var defRowHt = 15f
    private var defCol = SheetData.DEFAULT_COL_W
    private var rowXf = -1
    private val moved = sh.moved
    /** Saringan milik lembar ini (milik tabel ditulis di berkas tabelnya). */
    private val filter = sheet?.filters?.firstOrNull { it.table == null }
    private val filterAt = filter?.let { SheetFilters.range(sheet!!, it) }
    private val filtering get() = filterAt != null && filter!!.active
    private var prDone = sheet == null; private var viewDone = sheet == null; private var filterDone = sheet == null
    /** Format bersyarat yang diubah pengguna; null = tidak ada yang perlu ditulis selain geseran letaknya. */
    private val rules = sheet?.let { RulePatch(it, sh, styles) }?.takeIf { !it.idle }
    private var rulesDone = rules == null; private var block = 0; private var artDone = art == null

    private fun autoFilter(): String = if (filterAt == null) "" else FilterXml.write(filter!!, filterAt, p, styles::dxf) { k, _ -> SheetFilters.bounds(sheet!!, calc, filter, k) }.toString()

    /** Pengaturan yang belum ada di berkas asal disisipkan di tempatnya menurut skema, tepat sebelum bagian [n]. */
    private fun before(n: String, data: Boolean) {
        if (!prDone) { prDone = true; if (n != "sheetPr" && filtering) w.write("<${p}sheetPr filterMode=\"1\"/>") }
        if (!viewDone && (n == "sheetViews" || n == "sheetFormatPr" || n == "cols" || n == "sheetData")) {
            viewDone = true
            if (n != "sheetViews" && !sheet!!.freeze.none) w.write("<${p}sheetViews>" + XmlEl(p + "sheetView").also { it["workbookViewId"] = "0"; FilterXml.freeze(it, sheet.freeze) } + "</${p}sheetViews>")
        }
        if (data && !filterDone && n !in BEFORE_FILTER) { filterDone = true; if (n != "autoFilter") w.write(autoFilter()) }
    }
    /** Aturan baru ditulis sesudah aturan yang sudah ada, sebelum bagian berikutnya menurut skema. */
    private fun rules(n: String, data: Boolean) {
        if (data && !rulesDone && n !in BEFORE_RULES) { rulesDone = true; w.write(rules!!.body(p)) }
        if (data && !artDone && n !in BEFORE_ART) { artDone = true; w.write(art!!(p)) }
    }

    fun write(x: RawXml, to: Writer) {
        w = to
        var cols = false; var merges = sheet == null; var data = false; var open = false; var ext = rules == null
        while (true) {
            val t = x.next()
            if (t == RawXml.END) { if (!open) throw java.io.IOException("Lembar kosong"); break }
            if (!x.isOpen) {
                if (t == RawXml.CLOSE) before("", data)
                if (t == RawXml.CLOSE && !merges) { merges = true; mergeCells(null) }
                if (t == RawXml.CLOSE) { rules("", data); if (!ext) { ext = true; rules!!.tail(null, p)?.let { w.append(it.toString()) } } }
                w.write(x.buf, x.s, x.e - x.s); continue
            }
            if (!open) { open = true; p = x.prefix; w.write(x.buf, x.s, x.e - x.s); if (t == RawXml.EMPTY) throw java.io.IOException("Lembar kosong"); continue }
            val n = x.name
            before(n, data)
            if (data && !merges && n !in BEFORE_MERGES) { merges = true; mergeCells(if (n == "mergeCells") x.element() else null); if (n == "mergeCells") continue }
            rules(n, data)
            when (n) {
                "dimension" -> { val el = x.element(); if (sheet == null) w.write(el) else dimension(el) }
                "sheetFormatPr" -> { x.attr("defaultRowHeight")?.toFloatOrNull()?.let { defRowHt = it }; SheetReader.defWidth(x)?.let { defCol = it }; w.write(x.element()) }
                "cols" -> { cols = true; cols(x.element()) }
                "sheetPr" -> { val on = x.on("filterMode"); val el = x.element(); if (sheet == null || on == filtering) w.write(el) else w.write(XmlEl.parse(el).also { it["filterMode"] = if (filtering) "1" else null }.toString()) }
                "sheetViews" -> {
                    val el = x.element(); val e = XmlEl.parse(el); var ch = tail.touches(n); if (ch) tail.patch(e)
                    val v = e.child("sheetView")
                    if (sheet != null && v != null && FilterXml.freeze(v) != sheet.freeze) { FilterXml.freeze(v, sheet.freeze); ch = true }
                    w.write(if (ch) e.toString() else el)
                }
                "autoFilter" -> {
                    val el = x.element(); val e = XmlEl.parse(el)
                    if (sheet == null) { if (!tail.touches(n)) w.write(el) else if (tail.patch(e)) w.write(e.toString()) }
                    else if (filterAt != null) w.write(if (tail.filter(e) && FilterXml.read(e, styles::paint) == filter!!.copy(at = filterAt)) (if (moved) e.toString() else el) else autoFilter())
                }
                "sheetData" -> { if (!cols) cols(null); data = true; sheetData(x) }
                else -> {
                    val el = x.element(); val k = if (n == "conditionalFormatting") block++ else 0
                    val own = rules != null && (n == "conditionalFormatting" || n == "extLst")
                    if (!own && !tail.touches(n)) { w.write(el); continue }
                    val e = XmlEl.parse(el); if (own && n == "extLst") rules!!.mark(e)
                    val left = !tail.touches(n) || tail.patch(e)
                    if (!own) { if (left) w.append(e.toString()) }
                    else if (n == "extLst") { ext = true; rules!!.tail(if (left) e else null, p)?.let { w.append(it.toString()) } }
                    else if (left && rules!!.main(e, k)) w.append(e.toString())
                }
            }
        }
    }

    /** Lembar baru (tidak ada di berkas asal). */
    fun create(ns: String, to: Writer) {
        w = to; val s = sheet!!; prDone = true; viewDone = true; filterDone = true
        w.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<worksheet xmlns=\"$ns\">" + (if (filtering) "<sheetPr filterMode=\"1\"/>" else ""))
        dimension(null)
        if (!s.freeze.none) w.write("<sheetViews>" + XmlEl("sheetView").also { it["workbookViewId"] = "0"; FilterXml.freeze(it, s.freeze) } + "</sheetViews>")
        w.write("<sheetFormatPr" + (if (s.colW.def != SheetData.DEFAULT_COL_W) " defaultColWidth=\"${SheetNumber.file(SheetUnits.fileWidth(s.colW.def))}\"" else "") +
            " defaultRowHeight=\"${pt(s.rowH.def)}\"" + (if (s.rowH.def != SheetData.DEFAULT_ROW_H) " customHeight=\"1\"" else "") + "/>")
        defCol = s.colW.def; defRowHt = SheetUnits.toPt(s.rowH.def)
        cols(null)
        w.write("<sheetData>"); fill(0, FormulaRefs.MAX_ROWS); w.write("</sheetData>" + autoFilter())
        mergeCells(null)
        rules?.let { w.write(it.body("")) }
        w.write("<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/>" + (art?.invoke("") ?: "") + (rules?.tail(null, "") ?: "") + "</worksheet>")
    }

    // ---------- kepala lembar ----------

    private fun dimension(el: String?) {
        val s = sheet!!
        var t = Int.MAX_VALUE; var b = -1; var l = Int.MAX_VALUE; var r = -1
        for ((i, row) in s.rows.withIndex()) {
            var a = 0; while (a < row.size && row[a].isBlank) a++
            if (a == row.size) continue
            var z = row.size - 1; while (row[z].isBlank) z--
            if (i < t) t = i; b = i; if (a < l) l = a; if (z > r) r = z
        }
        val e = el?.let { XmlEl.parse(it) }
        e?.get("ref")?.let { CellRec.range(it) }?.let { sh.range(it) }?.let { t = minOf(t, it.top); b = maxOf(b, it.bottom); l = minOf(l, it.left); r = maxOf(r, it.right) }
        val ref = if (b < 0) "A1" else CellRange(t, l, b, r).ref()
        if (e == null) { if (el == null && origin == null) w.write("<${p}dimension ref=\"$ref\"/>"); return }
        if (e["ref"] == ref) w.write(el) else { e["ref"] = ref; w.write(e.toString()) }
    }

    private fun size(el: XmlEl): Float {
        val wd = el["width"]?.toFloatOrNull()
        return when { el.on("hidden") -> 0f; wd != null && (el.on("customWidth") || kotlin.math.abs(SheetUnits.ofChars(wd) - defCol) >= 1f) -> SheetUnits.ofChars(wd); else -> defCol }
    }

    /** Kolom: hanya yang lebarnya diubah yang ditulis ulang; gaya, garis bentuk, dll. dipertahankan. */
    private fun cols(el: String?) {
        if (el != null) for (c in XmlEl.parse(el).els) { val a = (c.int("min") ?: continue) - 1; segs.add(Seg(a, (c.int("max") ?: (a + 1)) - 1, c)) }
        val s = sheet ?: run { if (el != null) w.write(el); return }
        val lim = (origin?.cols ?: 0) + SheetReader.SPARE_COLS
        // batas-batas tempat sifat kolom bisa berubah: ujung ruas asal, ujung peta, dan kolom berukuran khusus
        val cuts = java.util.TreeSet<Int>(); cuts.add(0)
        for (g in segs) { cuts.add(sh.cols.atOrAfter(g.a)); cuts.add(sh.cols.atOrBefore(g.b) + 1) }
        for (c in s.colW.sizes.keys) { cuts.add(c); cuts.add(c + 1) }
        if (moved) for (c in 0 until FormulaRefs.MAX_COLS) if (c == 0 || sh.cols.toOld(c) != sh.cols.toOld(c - 1) + 1) cuts.add(c)
        sh.cols.atOrAfter(lim).let { cuts.add(it) }
        class Run(val a: Int, var b: Int, val src: XmlEl?, val size: Float)
        val runs = ArrayList<Run>(); var same = !moved
        val at = cuts.filter { it in 0 until FormulaRefs.MAX_COLS }
        for ((i, a) in at.withIndex()) {
            val b = (if (i + 1 < at.size) at[i + 1] else FormulaRefs.MAX_COLS) - 1
            val o = sh.cols.toOld(a); val src = if (o < 0) null else segs.firstOrNull { o in it.a..it.b }?.el
            val was = src?.let { size(it) } ?: defCol
            val now = s.colW.sizes[a] ?: if (o < 0 || o < lim) s.colW.def else was       // di luar yang dimuat: biarkan
            val set = if (kotlin.math.abs(now - was) < 0.01f) -1f else now
            if (set >= 0f) same = false
            if (src == null && set < 0f) continue
            val l = runs.lastOrNull()
            if (l != null && l.b == a - 1 && l.src === src && l.size == set) l.b = b else runs.add(Run(a, b, src, set))
        }
        if (same) { if (el != null) w.write(el); return }
        if (runs.isEmpty()) return
        w.write("<${p}cols>")
        for (g in runs) {
            val c = XmlEl(p + "col"); c["min"] = (g.a + 1).toString(); c["max"] = (g.b + 1).toString()
            g.src?.attrs?.forEach { (n, v) -> if (n != "min" && n != "max") c.attrs[n] = v }
            if (g.size == 0f) { c["hidden"] = "1"; if (c["width"] == null) c["width"] = SheetNumber.file(SheetUnits.fileWidth(defCol)) }
            else if (g.size > 0f) { c["hidden"] = null; c["bestFit"] = null; c["width"] = SheetNumber.file(SheetUnits.fileWidth(g.size)); c["customWidth"] = "1" }
            w.write(c.toString())
        }
        w.write("</${p}cols>")
    }

    /** Gaya kolom di berkas asal untuk sel yang belum punya gaya sendiri. */
    private fun colXf(c: Int): Int { val o = sh.cols.toOld(c); return if (o < 0) -1 else segs.firstOrNull { o in it.a..it.b }?.el?.int("style") ?: -1 }

    // ---------- baris ----------

    private fun sheetData(x: RawXml) {
        w.write("<${x.prefix}sheetData>")
        var next = 0; var last = -1
        if (x.kind == RawXml.OPEN) while (true) {
            val t = x.next()
            if (t == RawXml.END) throw java.io.IOException("Lembar terpotong")
            if (t == RawXml.CLOSE && x.isName("sheetData")) break
            if (!x.isOpen) continue
            if (!x.isName("row")) { x.skip(); continue }
            val o = x.int("r")?.minus(1) ?: (last + 1)
            if (o <= last) throw XlsxKeepException("Urutan baris di berkas ini tidak beraturan.")
            last = o
            val n = sh.rows.toNew(o)
            if (n < 0) { drop(x, o); continue }
            fill(next, n); row(x, o, n); next = n + 1
        }
        fill(next, FormulaRefs.MAX_ROWS)
        w.write("</${p}sheetData>")
    }

    /** Baris yang dihapus: teksnya ditandai tidak terpakai, rumus bersamanya tetap dikenal. */
    private fun drop(x: RawXml, o: Int) {
        if (x.kind == RawXml.EMPTY) return
        var c = -1
        while (true) {
            val t = x.next()
            if (t == RawXml.END) throw java.io.IOException("Lembar terpotong")
            if (t == RawXml.CLOSE && x.isName("row")) return
            if (!x.isOpen) continue
            if (!x.isName("c")) { x.skip(); continue }
            k.read(x, c, null); k.r = o; c = k.c
            cells.of(k); gone()
        }
    }
    private fun gone() {
        if (k.t == "s") strings.saw(k.v.trim().toString().toIntOrNull() ?: -1)
        if (k.ft == "shared" && k.f.isNotEmpty()) k.si?.let { orphan.add(it) }
    }

    /** Baris sekarang [from] until [to] yang tidak ada di berkas asal. */
    private fun fill(from: Int, to: Int) {
        val s = sheet ?: return
        val last = maxOf(s.rows.size, (spills.maxOfOrNull { it.bottom } ?: -1) + 1)
        for (r in from until minOf(to, last)) {
            rowXf = -1; out.setLength(0); val any = more(s.rows.getOrNull(r), r, 0, FormulaRefs.MAX_COLS)
            val h = s.rowH.sizes[r]
            if (!any && h == null && s.rowH.size(r) > 0f) continue
            blank(r, h, any)
        }
        if (to > last) for ((r, h) in s.rowH.sizes.subMap(maxOf(from, last), to)) { out.setLength(0); blank(r, h, false) }
    }
    private fun blank(r: Int, h: Float?, any: Boolean) {
        w.write("<${p}row r=\"${r + 1}\"" + (if (h == null || h <= 0f) "" else " ht=\"${pt(h)}\" customHeight=\"1\"") + (if (sheet!!.rowH.size(r) <= 0f) " hidden=\"1\"" else ""))
        if (any) { w.write(">"); w.append(out); w.write("</${p}row>") } else w.write("/>")
    }

    private fun row(x: RawXml, o: Int, n: Int) {
        val tag = x.raw(); val empty = x.kind == RawXml.EMPTY; val hasR = x.attr("r") != null
        rowXf = if (x.on("customFormat")) x.int("s") ?: -1 else -1
        val was = SheetReader.natural(x, defRowHt).let { if (it < 0f) SheetUnits.ofPt(defRowHt) else it }; val hid = x.on("hidden")
        val cur = sheet?.rows?.getOrNull(n)
        out.setLength(0)
        var next = 0; var c = -1; var ch = false
        if (!empty) while (true) {
            val t = x.next()
            if (t == RawXml.END) throw java.io.IOException("Lembar terpotong")
            if (t == RawXml.CLOSE && x.isName("row")) break
            if (!x.isOpen) continue
            if (!x.isName("c")) { out.append(x.element()); continue }      // extLst baris
            raw.setLength(0); k.read(x, c, raw); k.r = o
            if (k.c <= c) throw XlsxKeepException("Urutan sel di berkas ini tidak beraturan.")
            c = k.c; cells.of(k)
            val nc = sh.cols.toNew(c)
            if (nc < 0) { gone(); ch = true; continue }
            if (more(cur, n, next, nc)) ch = true
            if (cell(cur?.getOrNull(nc), n, nc, forced[n]?.get(nc))) ch = true
            next = nc + 1
        }
        if (more(cur, n, next, FormulaRefs.MAX_COLS)) ch = true

        // tinggi & tersembunyinya baris: hanya bila diubah di editor. Baris tersembunyi (ukuran 0) tetap menyimpan tinggi aslinya.
        val s = sheet
        var h = -1f; var hide = hid
        if (s != null) {
            val z = s.rowH.sizes[n]; val known = z != null || o < (origin?.rows ?: 0) || s.rowH.veil?.get(n) == true
            if (known) hide = s.rowH.size(n) <= 0f
            val now = if (z != null) (if (z > 0f) z else was) else if (known) s.rowH.def else was
            if (kotlin.math.abs(now - was) > 0.01f) h = now
        }
        val bare = empty && out.isEmpty()
        if (n == o && hasR && !ch && !moved && h < 0f && hide == hid) w.write(tag)
        else {
            val e = XmlEl.open(tag); e["r"] = (n + 1).toString()
            if (ch || moved) e["spans"] = null
            if (hide != hid) e["hidden"] = if (hide) "1" else null
            if (h > 0f) {
                if (kotlin.math.abs(h - SheetUnits.ofPt(defRowHt)) < 0.01f) { e["ht"] = null; e["customHeight"] = null } else { e["ht"] = pt(h); e["customHeight"] = "1" }
            }
            w.write(e.toString().let { if (bare) it else it.removeSuffix("/>") + ">" })
        }
        if (!bare) { w.append(out); w.write("</${p}row>") }
    }

    private fun pt(u: Float): String = SheetNumber.file(Math.round(SheetUnits.toPt(u) * 100) / 100.0)

    // ---------- sel ----------

    /** Sel sekarang [from] until [to] yang tidak punya sel di berkas asal. Mengembalikan true bila ada yang ditulis. */
    private fun more(cur: List<SheetCell>?, r: Int, from: Int, to: Int): Boolean {
        val f = forced[r]; var any = false
        var end = maxOf(cur?.size ?: 0, f?.keys?.maxOrNull()?.plus(1) ?: 0)
        for (g in spills) if (r in g.top..g.bottom) end = maxOf(end, g.right + 1)
        end = minOf(to, end)
        for (c in from until end) {
            val x = cur?.getOrNull(c); val t = f?.get(c)
            val under = t == null && over(r, c, x)
            if (t == null && !under && (x == null || x.isBlank)) continue
            val st = if (under) calc.spillStyle(sheet!!, r, c).let { h -> (x?.style ?: CellStyle.DEFAULT).copy(numFmt = h.numFmt, fmt = h.fmt) } else x?.style ?: CellStyle.DEFAULT
            // format baris/kolom di berkas yang tampilannya sama dipakai langsung (kunci sel, indentasi ikut terjaga)
            val h = intArrayOf(rowXf, colXf(c), 0).firstOrNull { it >= 0 && styles.at(it) == st }
            if (t == null) long(x)
            fresh(r, c, h ?: styles.xf(st, null), t ?: if (under) CellOut.Spill(value(sheet!!, r, c)) else CellOut.of(x, currency))
            any = true
        }
        return any
    }

    private fun long(x: SheetCell?) { if (x != null && x.valStr.length > CellOut.MAX_TEXT) trimmed++ }

    private fun fresh(r: Int, c: Int, s0: Int, v: Any?) {
        val s = if (v == null || v is String) s0 else styles.unquoted(s0)
        out.append('<').append(p).append("c r=\"").append(CellRange.a1(r, c)).append('"'); if (s != 0) out.append(" s=\"").append(s).append('"')
        if (v is CellOut.Fx && v.array && dynamic > 0) out.append(" cm=\"").append(dynamic).append('"')
        if (v is CellOut.Fx) {
            val y = value(sheet!!, r, c)
            type(y)?.let { out.append(" t=\"").append(it).append('"') }
            out.append("><").append(p).append('f'); if (v.array) out.append(" t=\"array\" ref=\"").append((spillAt(r, c)?.takeIf { it.top == r && it.left == c } ?: CellRange(r, c, r, c)).ref()).append('"')
            out.append('>').append(XmlEl.escText(remap.columns(v.body, inside(r, c)))).append("</").append(p).append("f>")
            result(y); out.append("</").append(p).append("c>")
            return
        }
        when (v) {
            null -> { out.append("/>"); return }
            is CellOut.Spill -> { if (v.value == null) { out.append("/>"); return }; type(v.value)?.let { out.append(" t=\"").append(it).append('"') }; out.append('>'); result(v.value) }
            is String -> if (strings.shared) out.append(" t=\"s\"><").append(p).append("v>").append(strings.index(v)).append("</").append(p).append("v>")
                else out.append(" t=\"inlineStr\"><").append(p).append("is><").append(p).append("t xml:space=\"preserve\">").append(XmlEl.escText(XlsxText.encode(v))).append("</").append(p).append("t></").append(p).append("is>")
            else -> { type(v)?.let { out.append(" t=\"").append(it).append('"') }; out.append('>'); result(v) }
        }
        out.append("</").append(p).append("c>")
    }

    /** Tabel Excel tempat sel ini berada (untuk rumus yang menyebut kolomnya saja). */
    private fun inside(r: Int, c: Int): String? = if (remap.tables.isEmpty()) null else sheet?.tableAt(r, c)?.t?.name

    /** Jenis sel untuk hasil rumus / tetapan. */
    private fun type(v: Any?): String? = when (v) { is String -> "str"; is Boolean -> "b"; is FormulaEngine.FErr -> if (CellOut.isError(v.code)) "e" else null; else -> null }
    private fun result(v: Any?) {
        val t = when (v) {
            null -> "0"
            is Double -> if (v.isNaN() || v.isInfinite()) return else SheetNumber.file(v)
            is Boolean -> if (v) "1" else "0"
            is FormulaEngine.FErr -> if (CellOut.isError(v.code)) v.code else return       // dihitung saat dibuka di Excel
            else -> XmlEl.escText(XlsxText.encode(v.toString()))
        }
        out.append('<').append(p).append("v>").append(t).append("</").append(p).append("v>")
    }

    /** Sel [k] dari berkas berpasangan dengan [cur] di (r, c). Mengembalikan true bila isinya/gayanya ditulis baru. */
    private fun cell(cur: SheetCell?, r: Int, c: Int, must: String?): Boolean {
        val s = sheet; val si = if (k.t == "s") k.v.trim().toString().toIntOrNull() ?: -1 else -1
        strings.saw(si)
        val was = styles.at(k.s); val body = cells.body
        val blank = cells.text.isEmpty() && body == null && !was.visibleWhenEmpty
        val st = cur?.style ?: CellStyle.DEFAULT; val ct = cur?.valStr ?: ""
        val sameStyle = s == null || st == was || (blank && ct.isEmpty() && must == null && st.isDefault)
        val placed = if (body == null) null else remap.place(body, sh)
        if (s != null && must == null && over(r, c, cur)) {
            // isi luberan: disalin bila nilainya masih sama
            val v = value(s, r, c); val st1 = calc.spillStyle(s, r, c, cur).let { h -> st.copy(numFmt = h.numFmt, fmt = h.fmt) }
            val xf = if (st1 == was || (was.numFmt == CellNumFmt.GENERAL && was.fmt.isEmpty() && st == was.copy(numFmt = st.numFmt, fmt = st.fmt))) k.s else styles.xf(st1, k.s)
            if (!k.hasF && xf == k.s && k.hasR && r == k.r && c == k.c && sameValue(if (k.hasV) cells.typed(k) else null, v)) { strings.use(si); out.append(raw, k.a, k.z); return false }
            gone(); fresh(r, c, xf, CellOut.Spill(v)); return true
        }
        val same = s == null || if (body != null) must == null && (if (placed == body) ct == cells.text else ct == FxNames.cell(placed!!, k.ft == "array"))
            else ct == cells.text && (must == null || (must == ct && cells.isText(k)))
        if (!same) {
            gone(); if (must == null) long(cur)
            val v: Any? = must ?: CellOut.of(cur, currency)
            val xf = styles.xf(st, k.s)
            if (v == null && xf == 0 && rowXf < 0 && colXf(c) < 0) return true
            fresh(r, c, xf, v); return true
        }
        strings.use(si)
        // rumus: utuh, disesuaikan letaknya, atau dilepas menjadi nilai
        var fx: String? = null          // null = apa adanya
        var keepValue = true; var v: Any? = null
        if (k.hasF) {
            val full = if (body == null) "" else remap.formula(body, sh, inside(r, c))
            val at = CellRange.a1(r, c)
            when (k.ft) {
                "shared" -> if (body == null) fx = "" else if (!remap.identity || k.si in orphan) fx = "<${p}f>${XmlEl.escText(full)}</${p}f>"
                "array", "dataTable" -> {
                    // larik yang dihitung di sini: rentangnya mengikuti luberannya sekarang
                    val now = if (s != null && cells.live) (spillAt(r, c)?.takeIf { it.top == r && it.left == c } ?: CellRange(r, c, r, c)).ref() else null
                    if (SheetData.cellKey(k.r, k.c) in loose) fx = ""
                    else if (!remap.identity || (now != null && now != k.ref?.replace("$", ""))) {
                        val e = XmlEl.parse(raw.substring(k.fa, k.fz))
                        val ref = now ?: e["ref"]?.let { sh.sqref(it) } ?: at
                        val a = e["r1"]; val b = e["r2"]; val na = a?.let { sh.cell(it) }; val nb = b?.let { sh.cell(it) }
                        if ((a != null && na == null) || (b != null && nb == null)) fx = "" else {
                            e["ref"] = ref; if (a != null) e["r1"] = na; if (b != null) e["r2"] = nb
                            if (k.ft == "array") e.text = full
                            fx = e.toString()
                        }
                    }
                }
                else -> if (full != body) fx = XmlEl.parse(raw.substring(k.fa, k.fz)).also { it.text = full }.toString()
            }
            if (s != null && body != null) { v = value(s, r, c); keepValue = sameValue(if (k.hasV) cells.typed(k) else MISSING, v) }
        }
        val xf = if (sameStyle) k.s else styles.xf(st, k.s)
        if (fx == null && keepValue && xf == k.s && k.hasR && r == k.r && c == k.c) { out.append(raw, k.a, k.z); return false }
        val close = raw[k.b - 2] == '/'
        if (keepValue) {
            tag(r, c, if (xf == k.s) -1 else xf, null, true, close)
            if (close) return xf != k.s
            if (fx == null) out.append(raw, k.b, k.z) else { out.append(raw, k.b, k.fa).append(fx).append(raw, k.fz, k.z) }
            return xf != k.s
        }
        tag(r, c, if (xf == k.s) -1 else xf, type(v).orEmpty(), false, false)
        if (fx == null) out.append(raw, k.fa, k.fz) else out.append(fx)
        result(v); out.append("</").append(p).append("c>")
        return xf != k.s
    }

    private fun sameValue(a: Any?, b: Any?): Boolean = when {
        a === MISSING -> b is FormulaEngine.FErr && !CellOut.isError(b.code)
        a is Double && b is Double -> a == b || kotlin.math.abs(a - b) <= 1e-12 * maxOf(kotlin.math.abs(a), kotlin.math.abs(b))
        a is Double && b == null -> a == 0.0
        a is FormulaEngine.FErr && b is FormulaEngine.FErr -> a.code == b.code || !CellOut.isError(b.code)
        b is FormulaEngine.FErr -> !CellOut.isError(b.code)     // belum bisa dihitung di sini: hasil Excel dipertahankan
        a is String && b == null -> a.isEmpty()
        else -> a == b
    }

    /** Tag pembuka sel disalin dengan letak/gaya/jenis baru; atribut lain tetap. [s] -1 & [t] null = tidak diubah. */
    private fun tag(r: Int, c: Int, s: Int, t: String?, meta: Boolean, close: Boolean) {
        var i = k.a + 1; val z = k.b
        while (raw[i] > ' ' && raw[i] != '>' && raw[i] != '/') i++
        out.append(raw, k.a, i).append(" r=\"").append(CellRange.a1(r, c)).append('"')
        if (s > 0) out.append(" s=\"").append(s).append('"')
        if (!t.isNullOrEmpty()) out.append(" t=\"").append(t).append('"')
        while (true) {
            while (i < z && raw[i] <= ' ') i++
            if (i >= z || raw[i] == '>' || raw[i] == '/') break
            val a = i; while (raw[i] != '=' && raw[i] > ' ') i++
            val n = i - a
            while (raw[i] != '"' && raw[i] != '\'') i++
            val q = raw[i++]; while (raw[i] != q) i++
            i++
            if (n == 1 && (raw[a] == 'r' || (raw[a] == 's' && s >= 0) || (raw[a] == 't' && t != null))) continue
            if (n == 2 && raw[a] == 'v' && raw[a + 1] == 'm' && !meta) continue       // gambar/galat kaya milik nilai lama
            out.append(' ').append(raw, a, i)
        }
        out.append(if (close) "/>" else ">")
    }

    // ---------- sel gabungan ----------

    private fun mergeCells(el: String?) {
        val s = sheet!!
        val src = el?.let { XmlEl.parse(it).els.mapNotNull { m -> m["ref"]?.let { r -> CellRec.range(r) } } }.orEmpty()
        val now = s.merges.map { it.norm() }; val live = now.toHashSet()
        // gabungan di bawah isi terakhir tidak dimuat editor: dipertahankan bila tidak bertabrakan
        val list = ArrayList<CellRange>()
        for (m in src) { val n = sh.range(m); if (n != null && !n.isSingle && (n in live || (m.top >= (origin?.rows ?: 0) && now.none { it.intersects(n) }))) list.add(n) }
        val have = list.toHashSet()
        for (n in now) if (!n.isSingle && have.add(n)) list.add(n)
        if (el != null && list == src) { w.write(el); return }
        if (list.isEmpty()) return
        w.write("<${p}mergeCells count=\"${list.size}\">"); for (m in list) w.write("<${p}mergeCell ref=\"${m.ref()}\"/>"); w.write("</${p}mergeCells>")
    }

    private companion object {
        val MISSING = Any()
        /** Bagian antara sheetData dan autoFilter menurut skema. */
        val BEFORE_FILTER = setOf("sheetCalcPr", "sheetProtection", "protectedRanges", "scenarios")
        /** Bagian antara sheetData dan mergeCells menurut skema. */
        val BEFORE_MERGES = setOf("sheetCalcPr", "sheetProtection", "protectedRanges", "scenarios", "autoFilter", "sortState", "dataConsolidate", "customSheetViews")
        /** Bagian antara sheetData dan bagian sesudah conditionalFormatting menurut skema. */
        val BEFORE_RULES = BEFORE_MERGES + setOf("mergeCells", "phoneticPr", "conditionalFormatting")
        /** Bagian antara sheetData dan drawing menurut skema. */
        val BEFORE_ART = BEFORE_RULES + setOf("dataValidations", "hyperlinks", "printOptions", "pageMargins", "pageSetup", "headerFooter", "rowBreaks", "colBreaks", "customProperties", "cellWatches", "ignoredErrors", "smartTags")
    }
}

/** Bagian lembar selain sel: rujukannya mengikuti baris/kolom/lembar yang bergeser. */
internal class SheetTail(private val sh: Remap.Shift, private val remap: Remap, private val goneTables: Set<String>) {
    private val moved = sh.moved

    fun touches(n: String): Boolean = when (n) {
        "conditionalFormatting", "dataValidations", "hyperlinks", "extLst", "AlternateContent", "oleObjects", "controls", "dataConsolidate" -> !remap.identity
        "sheetViews", "autoFilter", "sortState", "rowBreaks", "colBreaks", "ignoredErrors", "protectedRanges", "scenarios", "cellWatches", "customSheetViews" -> moved
        "tableParts" -> goneTables.isNotEmpty()
        else -> false
    }

    /** false = bagian ini dibuang. */
    fun patch(e: XmlEl): Boolean {
        when (e.local) {
            "sheetViews" -> if (moved) for (v in e.els) view(v)
            "autoFilter" -> return filter(e)
            "sortState" -> return sort(e)
            "conditionalFormatting" -> {
                val q = e["sqref"] ?: return true
                if (moved) e["sqref"] = sh.sqref(q) ?: return false
                for (r in e.els) for (f in r.els) if (f.local == "formula") f.text = based(f.text, q) else if (f.local == "extLst") ext(f, q)
                for (r in e.all("cfvo")) r["val"]?.let { v -> if (r["type"] == "formula" || r["type"] == "num") r["val"] = based(v, q) }
            }
            "dataValidations" -> return list(e) { v ->
                val q = v["sqref"] ?: return@list true
                if (moved) v["sqref"] = sh.sqref(q) ?: return@list false
                for (f in v.els) if (f.local == "formula1" || f.local == "formula2") f.text = based(f.text, q)
                true
            }
            "hyperlinks" -> return list(e) { h ->
                if (moved) h["ref"] = h["ref"]?.let { sh.sqref(it) } ?: return@list false
                h["location"]?.let { l -> val n = remap.formula(l, null); if (!n.contains("#REF!")) h["location"] = n }
                true
            }
            "rowBreaks" -> return breaks(e, sh.rows)
            "colBreaks" -> return breaks(e, sh.cols)
            "ignoredErrors", "protectedRanges" -> return list(e) { v -> v["sqref"] = v["sqref"]?.let { sh.sqref(it) } ?: return@list false; true }
            "cellWatches" -> return list(e) { v -> v["r"] = v["r"]?.let { sh.cell(it) } ?: return@list false; true }
            "scenarios" -> { e["sqref"]?.let { e["sqref"] = sh.sqref(it) }; e["current"] = null; e["show"] = null
                return list(e) { s -> list(s) { v -> v["r"] = v["r"]?.let { sh.cell(it) } ?: return@list false; true } } }
            "dataConsolidate" -> for (d in e.all("dataRef")) {
                val o = d["sheet"]?.let { remap.sheets[it.lowercase()] } ?: continue
                o.name?.let { d["sheet"] = it }; d["ref"]?.let { r -> CellRec.range(r)?.let { o.range(it) }?.let { d["ref"] = it.ref() } }
            }
            "customSheetViews" -> for (v in e.els) { view(v); v.kids.removeAll { it is XmlEl && it.local != "pane" && it.local != "selection" && !patch(it) } }
            "AlternateContent" -> for (c in e.els) c.kids.removeAll { it is XmlEl && !patch(it) }
            "oleObjects", "controls" -> objects(e)
            "tableParts" -> return list(e) { it["r:id"] !in goneTables }
            "extLst" -> return ext(e, null)
        }
        return true
    }

    private fun list(e: XmlEl, keep: (XmlEl) -> Boolean): Boolean {
        e.kids.removeAll { it is XmlEl && !keep(it) }
        if (e["count"] != null) e["count"] = e.els.size.toString()
        return e.els.isNotEmpty()
    }

    /** Rumus yang relatif terhadap sudut kiri-atas seluruh rentang [q]: bila sel itu dihapus, acuannya pindah ke yang pertama tersisa. */
    private fun based(f: String, q: String): String {
        if (!moved) return remap.formula(f, sh)
        val rs = q.trim().split(' ').mapNotNull { CellRec.range(it) }; val now = rs.mapNotNull { sh.range(it) }
        if (now.isEmpty()) return remap.formula(f, sh)
        val r = sh.rows.toOld(now.minOf { it.top }); val c = sh.cols.toOld(now.minOf { it.left })
        return remap.formula(FormulaRefs.slide(f, if (r < 0) 0 else r - rs.minOf { it.top }, if (c < 0) 0 else c - rs.minOf { it.left }), sh)
    }

    private fun near(ref: String): String? = CellRec.range(ref)?.let { CellRange.a1(sh.rows.atOrAfter(it.top), sh.cols.atOrAfter(it.left)) }

    private fun view(v: XmlEl) {
        val top = v["topLeftCell"]?.let { CellRec.range(it) }
        // baris/kolom paling awal tetap awal: baris yang disisipkan di atas judul beku ikut beku, seperti di Excel
        fun start(m: LineMap, i: Int) = if (i <= 0) 0 else m.atOrAfter(i)
        if (top != null) v["topLeftCell"] = CellRange.a1(start(sh.rows, top.top), start(sh.cols, top.left))
        v.kids.removeAll { it is XmlEl && it.local == "pivotSelection" }
        val pane = v.child("pane")
        var x = pane?.get("xSplit") != null; var y = pane?.get("ySplit") != null; val had = pane != null
        if (pane != null) {
            if (pane["state"].let { it == "frozen" || it == "frozenSplit" }) {
                // jumlah baris/kolom beku ikut bertambah/berkurang seperti di Excel
                val at = pane["topLeftCell"]?.let { CellRec.range(it) }
                /** Mengembalikan awal bagian yang bisa digulir; -1 = tidak ada lagi yang beku. */
                fun split(n: String, m: LineMap, from: Int, scroll: Int): Int {
                    val k = pane[n]?.toDoubleOrNull()?.toInt() ?: return -1
                    val a = start(m, from); val z = m.atOrBefore(from + k - 1) + 1
                    if (z <= a) { pane[n] = null; return -1 }
                    pane[n] = (z - a).toString(); return if (scroll <= from + k) z else m.atOrAfter(scroll)
                }
                val r = if (y) split("ySplit", sh.rows, top?.top ?: 0, at?.top ?: 0) else -1; val c = if (x) split("xSplit", sh.cols, top?.left ?: 0, at?.left ?: 0) else -1
                y = r >= 0; x = c >= 0
                if (at != null) pane["topLeftCell"] = CellRange.a1(if (y) r else start(sh.rows, at.top), if (x) c else start(sh.cols, at.left))
            } else pane["topLeftCell"]?.let { pane["topLeftCell"] = near(it) }
            if (!x && !y) v.kids.remove(pane)
            else pane["activePane"] = if (x && y) pane["activePane"] else if (y) "bottomLeft" else "topRight"
        }
        if (had) {
            val ok = when { x && y -> setOf("topLeft", "topRight", "bottomLeft", "bottomRight"); y -> setOf("topLeft", "bottomLeft"); x -> setOf("topLeft", "topRight"); else -> setOf("topLeft") }
            val act = v.child("pane")?.get("activePane") ?: "topLeft"
            val sel = v.els.filter { it.local == "selection" }
            if (sel.any { (it["pane"] ?: "topLeft") !in ok }) {
                val keep = sel.filter { (it["pane"] ?: "topLeft") in ok }.toMutableList()
                if (keep.none { (it["pane"] ?: "topLeft") == act }) sel.lastOrNull()?.let { it["pane"] = if (act == "topLeft") null else act; keep.add(it) }
                v.kids.removeAll { it is XmlEl && it.local == "selection" && it !in keep }
            }
        }
        for (s in v.els) if (s.local == "selection") {
            val a = s["activeCell"]?.let { sh.cell(it) }; val q = s["sqref"]?.let { sh.sqref(it) }
            val n = s["sqref"]?.trim()?.split(' ')?.size
            if (a == null || q == null) { s["activeCell"] = null; s["sqref"] = null; s["activeCellId"] = null }
            else { s["activeCell"] = a; s["sqref"] = q; if (q.split(' ').size != n) { s["activeCellId"] = null; s["sqref"] = a } }
        }
    }

    fun filter(e: XmlEl): Boolean {
        if (!moved) return true
        val r = e["ref"]?.let { CellRec.range(it) } ?: return true
        if (sh.rows.toNew(r.top) < 0) return false          // baris judulnya dihapus: saringan ikut hilang
        val n = sh.range(r) ?: return false
        columns(e, r, n); e["ref"] = n.ref()
        e.child("sortState")?.let { if (!sort(it)) e.kids.remove(it) }
        return true
    }
    /** colId = urutan kolom di dalam rentang saringan. */
    fun columns(e: XmlEl, was: CellRange, now: CellRange) {
        e.kids.removeAll { it is XmlEl && it.local == "filterColumn" && run { val c = sh.cols.toNew(was.left + (it.int("colId") ?: 0)); if (c < 0) true else { it["colId"] = (c - now.left).toString(); false } } }
    }
    fun sort(e: XmlEl): Boolean {
        if (!moved) return true
        e["ref"] = e["ref"]?.let { sh.sqref(it) } ?: return false
        e.kids.removeAll { it is XmlEl && it.local == "sortCondition" && run { val q = it["ref"]?.let { r -> sh.sqref(r) }; if (q == null) true else { it["ref"] = q; false } } }
        return true
    }

    private fun breaks(e: XmlEl, m: LineMap): Boolean {
        val seen = HashSet<Int>()
        e.kids.removeAll { it is XmlEl && it.local == "brk" && run { val n = m.atOrAfter(it.int("id") ?: 0); if (n <= 0 || !seen.add(n)) true else { it["id"] = n.toString(); false } } }
        if (e["count"] != null) e["count"] = e.els.size.toString()
        if (e["manualBreakCount"] != null) e["manualBreakCount"] = e.els.count { it.on("man") }.toString()
        return e.els.isNotEmpty()
    }

    private fun ext(e: XmlEl, base: String?): Boolean {
        val q = e.els.firstOrNull { it.local == "sqref" }
        var b = base
        if (q != null) {
            val old = q.text
            if (moved) q.text = sh.sqref(old) ?: return false
            if (e.local == "conditionalFormatting" || e.local == "dataValidation") b = old
        }
        val had = e.els.isNotEmpty()
        for (k in e.els) {
            if (k.local == "f") {
                val t = k.text; val f = if (b != null) based(t, b) else remap.formula(t, sh)
                if (f != t) { if (e.local.startsWith("sparkline") && f.contains("#REF!")) e.kids.remove(k) else k.text = f }
            } else if (k !== q && !ext(k, b)) e.kids.remove(k)
        }
        if (e["count"] != null && e.local == "dataValidations") e["count"] = e.els.size.toString()
        if (e.local == "sparklineGroup" && e.child("sparklines") == null) return false
        return !(had && e.els.isEmpty() && e.local in WRAPS)
    }

    /** Letak objek OLE & kontrol formulir (jangkar di dalam lembar). */
    private fun objects(e: XmlEl) {
        for (a in e.all("anchor")) if (moved) {
            val f = a.child("from") ?: continue; val t = a.child("to") ?: continue
            move(f, t, "row", sh.rows); move(f, t, "col", sh.cols)
        }
        for (x in e.all("controlPr")) for (n in listOf("linkedCell", "listFillRange")) x[n]?.let { x[n] = remap.formula(it, sh) }
    }
    fun move(f: XmlEl, t: XmlEl, n: String, m: LineMap) {
        val a = f.child(n)?.text?.trim()?.toIntOrNull() ?: return; val b = t.child(n)?.text?.trim()?.toIntOrNull() ?: return
        val na = m.atOrAfter(a); val nb = maxOf(na, m.toNew(b).let { if (it < 0) na + (b - a) else it })
        f.child(n)!!.text = na.toString(); t.child(n)!!.text = nb.toString()
    }

    private companion object {
        val WRAPS = setOf("conditionalFormattings", "conditionalFormatting", "dataValidations", "sparklines", "sparklineGroups", "ignoredErrors", "ext", "extLst")
    }
}
