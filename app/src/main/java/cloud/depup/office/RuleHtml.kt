package cloud.depup.office

/**
 * Format bersyarat di pratinjau ([XlsxHtml]): hitungan dan gambarnya sama dengan editor ([RuleRun], [RuleGlyphs]), tetapi
 * nilainya diambil dari hasil yang tersimpan di berkas. Hanya dipakai untuk lembar yang punya aturan. Murni, diuji JVM.
 */
internal class RuleHtml(private val pkg: OPackage, private val stylesPath: String?, private val theme: IntArray, private val shared: List<String>, private val date1904: Boolean, /** Semua lembar: nama → bagian. */ private val sheets: List<Pair<String, String>>, private val defs: Map<String, String>) {
    /** Satu sel seperti dibaca pratinjau: teks & jenisnya ("n", "s", "b", "e", …). */
    fun interface Cells { fun each(add: (r: Int, c: Int, text: String, type: String, num: Double?) -> Unit) }

    private val styles by lazy { StyleBook(stylesPath?.let { pkg.open(it) }?.let { RawXml.reader(it) }, theme, false) }
    private val used = java.util.TreeSet<Int>()

    /** Hasil aturan lembar [name]; null = tidak ada aturan. [rows] = banyaknya baris yang tampil, [more] = masih ada isi di bawahnya. */
    fun open(ws: XNode, name: String, path: String, rows: Int, more: Boolean, cells: Cells): RuleRun? {
        val main = ws.children("conditionalFormatting"); val ext = ws.child("extLst")?.all("conditionalFormatting").orEmpty()
        if (main.isEmpty() && ext.isEmpty()) return null
        val rd = RuleXml.Reader(styles); for (e in main) rd.main(el(e)); for (e in ext) rd.ext(el(e))
        val rules = rd.done(); if (rules.isEmpty()) return null
        val s = SheetData(name); s.rules = rules
        cells.each { r, c, t, k, n -> put(s, r, c, t, k, n) }
        val away = LinkedHashMap<String, String>(); val cols = java.util.BitSet()
        for (u in rules) {
            if (u.areas.any { it.bottom >= rows } && (u.kind.graded || u.kind == RuleKind.TOP || u.kind == RuleKind.AVERAGE || u.kind == RuleKind.TWICE || u.kind == RuleKind.UNIQUE)) for (a in u.areas) cols.set(a.left, a.right + 1)
            for (f in u.args + u.points.map { it.value } + u.text.removePrefix("=")) if (f.any { it.isLetter() }) FormulaRefs.rewrite(f, object : FormulaRefs.Visitor {
                override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?): String? {
                    if (p != null && !p.sheet.equals(name, true)) sheets.firstOrNull { it.first.equals(p.sheet, true) }?.let { away[it.first] = it.second }
                    else if (b != null && b.row >= rows && a.col >= 0 && b.col >= 0) cols.set(minOf(a.col, b.col), maxOf(a.col, b.col) + 1)
                    return null
                }
            })
        }
        // batas skala, "10 teratas", dan nilai berulang dihitung dari seluruh kolomnya, juga baris yang tidak ditampilkan
        if (more && !cols.isEmpty) try { scan(path, rows, Int.MAX_VALUE, cols) { r, c, t, k, n -> put(s, r, c, t, k, n) } } catch (_: Exception) {}
        val all = arrayListOf(s)
        for ((n, p) in away) { val o = SheetData(n); try { scan(p, 0, AWAY_ROWS, null) { r, c, t, k, x -> put(o, r, c, t, k, x) } } catch (_: Exception) {}; all.add(o) }
        for (o in all) o.cols = maxOf(1, o.rows.maxOfOrNull { it.size } ?: 1)
        return RuleRun(BookEngine({ all }, names = { defs.keys }, date1904 = { date1904 }, defs = { defs }), s, true)
    }

    private fun put(s: SheetData, r: Int, c: Int, t: String, k: String, n: Double?) {
        val v: Any = when (k) { "n" -> n ?: return; "b" -> t == "TRUE" || t == "1"; "e" -> FormulaEngine.FErr(t); else -> t }
        val x = s.ensure(r, c); x.valStr = t.ifEmpty { "\u200B" }; x.keep = FxKeep(x.valStr, v, if (v is String) FxKeep.TEXT else FxKeep.FORMULA)
    }

    /** Baca isi lembar [path] mulai baris [from], hanya kolom [cols] (null = semua), sambil mengalir. */
    private inline fun scan(path: String, from: Int, until: Int, cols: java.util.BitSet?, add: (Int, Int, String, String, Double?) -> Unit) {
        val x = RawXml(RawXml.reader(pkg.open(path) ?: return)); val k = CellRec(); var row = -1; var col = -1
        while (true) {
            if (x.next() == RawXml.END) return
            if (!x.isOpen) continue
            if (x.isName("row")) { row = x.int("r")?.minus(1) ?: (row + 1); col = -1; if (row >= until) return; if (row < from) x.skip(); continue }
            if (x.isName("mergeCells") || x.isName("conditionalFormatting")) return
            if (!x.isName("c")) continue
            k.read(x, col, null); col = k.c; if (cols != null && !cols[col]) continue
            val v = k.v.toString()
            when (k.t) {
                "s" -> shared.getOrNull(v.trim().toIntOrNull() ?: -1)?.let { add(row, col, it, "s", null) }
                "b", "e", "str", "inlineStr" -> if (k.hasV) add(row, col, v, k.t, null)
                else -> v.trim().toDoubleOrNull()?.let { add(row, col, v, "n", it) }
            }
        }
    }

    private fun el(n: XNode): XmlEl { val e = XmlEl(n.name); for ((k, v) in n.attrs) e[k] = v; if (n.kids.isEmpty() && n.text.isNotEmpty()) e.kids.add(XmlEl.escText(n.text)); for (k in n.kids) e.kids.add(el(k)); return e }

    /** Bilah & ikon sebuah sel, ditaruh sebelum teksnya. [align] = perataan selnya bila hanya ikonnya yang tampil. */
    fun marks(h: RuleHit, align: String?): String {
        val sb = StringBuilder(); val b = h.bar
        fun pct(v: Float) = Scene.num(v * 100.0) + "%"
        if (b != null) {
            if (b.b - b.a > 0.0005f) {
                sb.append("<i class=\"b\" style=\"left:").append(pct(b.a)).append(";width:").append(pct(b.b - b.a)).append(";background:")
                if (b.gradient) sb.append("linear-gradient(").append(if (b.back) "270deg," else "90deg,").append(OxUtil.hex(b.color)).append(',').append(OxUtil.hex(RuleRun.mix(b.color, -1, 0.8))).append(')') else sb.append(OxUtil.hex(b.color))
                if (b.edge != 0) sb.append(";border:1px solid ").append(OxUtil.hex(b.edge))
                sb.append("\"></i>")
            }
            if (b.axis >= 0f) sb.append("<i class=\"x\" style=\"left:").append(pct(b.axis)).append(";border-color:").append(OxUtil.hex(b.axisColor)).append("\"></i>")
        }
        if (h.icon >= 0) { used.add(h.icon); sb.append("<svg class=\"ri").append(if (h.show) "" else if (align == "center") " c" else if (align == "right") " r" else "").append("\" role=\"img\" aria-label=\"").append(RuleGlyphs.say(h.icon)).append("\"><use href=\"#g").append(h.icon).append("\"/></svg>") }
        return sb.toString()
    }
    /** Gambar ikon yang dipakai, sekali untuk seluruh halaman. */
    fun symbols(): String = if (used.isEmpty()) "" else used.joinToString("", "<svg width=\"0\" height=\"0\" style=\"position:absolute\" aria-hidden=\"true\">", "</svg>") { g ->
        "<symbol id=\"g$g\" viewBox=\"0 0 16 16\">" + RuleGlyphs.scene(g).svg("g${g}_").substringAfter('>').removeSuffix("</svg>") + "</symbol>"
    }

    companion object {
        private const val AWAY_ROWS = 20_000
        /** Garis tepi yang diatur aturan: sisi CSS → (gaya Excel, warna); null = tanpa garis. */
        fun edges(l: RuleLook): List<Pair<String, Pair<String, Int?>?>> = listOf("left" to l.bL, "right" to l.bR, "top" to l.bT, "bottom" to l.bB).filter { it.second != RuleLook.KEEP }.map { (n, b) -> n to if (b == 0) null else Border.nameOf(Border.kind(b)) to Border.rgb(b) }
        const val CSS = "table.grid td.d{position:relative;z-index:0}td.d i{position:absolute;z-index:-1;top:1px;bottom:2px;box-sizing:border-box}td.d i.x{top:0;bottom:0;border-left:1px dashed}svg.ri{float:left;width:16px;height:16px;margin:1px 2px 0 0}svg.ri.c{float:none;display:block;margin:1px auto}svg.ri.r{float:right}"
    }
}
