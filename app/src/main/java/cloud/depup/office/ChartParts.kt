package cloud.depup.office

/**
 * Menulis grafik buatan editor ([ChartBody]) ke paket .xlsx: bagian grafiknya beserta nilai simpanannya (penampil lain
 * memakainya apa adanya), jangkarnya di bagian gambar lembar, relasi, dan jenis isinya. Dipakai [XlsxPatcher].
 */
internal class ChartParts(
    private val pk: XlsxPackage, private val fresh: MutableMap<String, ByteArray>, private val rels: (String) -> XmlEl, private val types: XmlEl,
    sheets: List<SheetData>, private val calc: BookEngine, private val currency: String
) {
    private val feed = SheetFeed(sheets, emptyList(), pk.defs, calc, currency)
    /** Berkas "Strict Open XML": ruang namanya berbeda untuk semua bagian. */
    private val strict = pk.book.root.attrs.values.any { it.startsWith("http://purl.oclc.org/ooxml/spreadsheetml") }
    private fun ns(x: String) = if (!strict) x else SPACES.fold(x) { s, (a, b) -> s.replace(a, b) }

    /** Bagian grafik asli [part] diganti isinya; relasinya (gaya, gambar isi) tetap. */
    fun edited(part: String, body: ChartBody) { theme(); fresh[part] = bytes(XmlEl.parse(body.xml)) }

    /** Buku kerja tanpa tema: warna grafik yang menyebut warna tema tidak terbaca di sebagian aplikasi, jadi tema Office disertakan. */
    private fun theme() {
        if (pk.part("theme") != null || THEME in fresh) return
        val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        val c = StyleBook.theme(null)
        fun rgb(n: String, v: Int) = "<a:$n><a:srgbClr val=\"%06X\"/></a:$n>".format(v)
        fresh[THEME] = (HEAD + ns("<a:theme xmlns:a=\"$A\" name=\"Office Theme\"><a:themeElements><a:clrScheme name=\"Office\"><a:dk1><a:sysClr val=\"windowText\" lastClr=\"000000\"/></a:dk1><a:lt1><a:sysClr val=\"window\" lastClr=\"FFFFFF\"/></a:lt1>" +
            rgb("dk2", c[3]) + rgb("lt2", c[2]) + (1..6).joinToString("") { rgb("accent$it", c[3 + it]) } + rgb("hlink", c[10]) + rgb("folHlink", c[11]) + "</a:clrScheme>" +
            "<a:fontScheme name=\"Office\">" + listOf("major" to "Calibri Light", "minor" to "Calibri").joinToString("") { (n, f) -> "<a:${n}Font><a:latin typeface=\"$f\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/></a:${n}Font>" } + "</a:fontScheme>" +
            "<a:fmtScheme name=\"Office\"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst><a:lnStyleLst>" + listOf(6350, 12700, 19050).joinToString("") { "<a:ln w=\"$it\">$fill</a:ln>" } + "</a:lnStyleLst><a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>")).toByteArray(Charsets.UTF_8)
        type(THEME, "application/vnd.openxmlformats-officedocument.theme+xml"); link(pk.main, "theme", THEME)
    }

    /** Pasang [list] di lembar [path]; [had] = bagian gambar yang sudah dimilikinya. Hasil: id relasi bagian gambar yang baru, atau null. */
    fun add(path: String, had: String?, list: List<SheetObject>): String? {
        val part = had ?: free("xl/drawings/drawing")
        val doc = (fresh[part]?.let { String(it, Charsets.UTF_8) } ?: had?.let { pk.text(it) })?.let { XmlEl.doc(it) } ?: XmlEl.doc(HEAD + ns("<xdr:wsDr xmlns:xdr=\"$XDR\" xmlns:a=\"$A\"/>"))
        val p = doc.root.pfx; var id = (doc.root.all("cNvPr").maxOfOrNull { it.int("id") ?: 0 } ?: 0) + 1
        fresh[part] = ByteArray(0)       // nomornya sudah terpakai
        theme()
        for (o in list) {
            val body = o.own ?: continue; val at = free("xl/charts/chart"); val root = XmlEl.parse(ns(body.xml))
            // salinan grafik asli: gambar isinya ikut, bagian yang hanya boleh dimiliki satu grafik tidak
            root.kids.removeAll { it is XmlEl && (it.local == "externalData" || it.local == "userShapes") }
            body.from?.let { f -> for (r in pk.rels(f).values) if (r.isA("image") && !r.external) rels(at).kids.add(XmlEl(rels(at).pfx + "Relationship").also { e -> e["Id"] = r.id; e["Type"] = r.type; e["Target"] = XlsxPackage.relative(at, r.target) }) }
            fresh[at] = bytes(root); type(at, CHART_TYPE)
            val rid = link(part, "chart", at)
            fun mark(n: String, c: Int, dx: Long, r: Int, dy: Long) = "<$p$n><${p}col>$c</${p}col><${p}colOff>$dx</${p}colOff><${p}row>$r</${p}row><${p}rowOff>$dy</${p}rowOff></$p$n>"
            doc.root.kids.add(XmlEl.parse(ns("<${p}twoCellAnchor>${mark("from", o.c0, o.dx0, o.r0, o.dy0)}${mark("to", o.c1, o.dx1, o.r1, o.dy1)}<${p}graphicFrame macro=\"\"><${p}nvGraphicFramePr><${p}cNvPr id=\"${id++}\" name=\"${XmlEl.esc(o.name)}\"${if (o.alt.isEmpty()) "" else " descr=\"${XmlEl.esc(o.alt)}\""}/><${p}cNvGraphicFramePr/></${p}nvGraphicFramePr>" +
                "<${p}xfrm><a:off xmlns:a=\"$A\" x=\"0\" y=\"0\"/><a:ext xmlns:a=\"$A\" cx=\"0\" cy=\"0\"/></${p}xfrm><a:graphic xmlns:a=\"$A\"><a:graphicData uri=\"$C\"><c:chart xmlns:c=\"$C\" xmlns:r=\"$R\" r:id=\"$rid\"/></a:graphicData></a:graphic></${p}graphicFrame><${p}clientData/></${p}twoCellAnchor>")))
        }
        fresh[part] = doc.bytes()
        if (had != null) return null
        type(part, DRAWING_TYPE); return link(path, "drawing", part)
    }

    /** Unsur `drawing` untuk lembar dengan awalan [p]. */
    fun element(p: String, id: String) = ns("<${p}drawing xmlns:r=\"$R\" r:id=\"$id\"/>")

    private fun free(base: String): String { var n = 1; while (pk.has("$base$n.xml") || "$base$n.xml" in fresh) n++; return "$base$n.xml" }
    private fun type(part: String, t: String) { types.kids.add(XmlEl(types.pfx + "Override").also { it["PartName"] = "/$part"; it["ContentType"] = t }) }
    private fun link(part: String, type: String, to: String): String {
        val d = rels(part); var n = 1; while (d.els.any { it["Id"] == "rId$n" }) n++
        d.kids.add(XmlEl(d.pfx + "Relationship").also { it["Id"] = "rId$n"; it["Type"] = ns("$R/$type"); it["Target"] = XlsxPackage.relative(part, to) }); return "rId$n"
    }

    // ---------- nilai simpanan ----------

    private fun bytes(root: XmlEl): ByteArray {
        val seen = root.all("plotVisOnly").firstOrNull()?.let { it["val"] != "0" && it["val"] != "false" } != false; val read = feed.feed(seen)
        fun go(e: XmlEl) { for (x in e.els) { if (x.local in ChartBody.REFS) cache(x, read); go(x) } }
        go(root); return (HEAD + root).toByteArray(Charsets.UTF_8)
    }

    private fun cache(x: XmlEl, read: ChartData.Feed) {
        val f = x.child("f")?.text?.takeIf { it.isNotBlank() } ?: return; val c = read.read(f) ?: return; val p = x.pfx
        fun points(to: XmlEl, l: List<String?>) { for ((i, v) in l.withIndex()) if (v != null) to.kids.add(XmlEl(p + "pt").also { e -> e["idx"] = i.toString(); e.kids.add(XmlEl(p + "v").also { it.text = v }) }) }
        fun count(n: Int) = XmlEl(p + "ptCount").also { it["val"] = n.toString() }
        x.kids.removeAll { it is XmlEl && it.local.endsWith("Cache") }
        x.kids.add(x.kids.indexOfFirst { it is XmlEl && it.local == "f" } + 1, when (x.local) {
            "numRef" -> XmlEl(p + "numCache").also { e ->
                e.kids.add(XmlEl(p + "formatCode").also { it.text = code(f) }); e.kids.add(count(c.v.size))
                points(e, c.v.map { v -> when (v) { is Double -> SheetNumber.file(v); is Boolean -> if (v) "1" else "0"; is FormulaEngine.FErr -> v.code; else -> null } })
            }
            "strRef" -> XmlEl(p + "strCache").also { e -> e.kids.add(count(c.v.size)); points(e, c.v.indices.map { i -> c.text(i).ifEmpty { null } }) }
            else -> XmlEl(p + "multiLvlStrCache").also { e ->
                val along = c.rows >= c.cols; val deep = if (along) c.cols else c.rows; val n = if (along) c.rows else c.cols; e.kids.add(count(n))
                for (d in deep - 1 downTo 0) e.kids.add(XmlEl(p + "lvl").also { l -> points(l, (0 until n).map { i -> c.text(if (along) i * c.cols + d else d * c.cols + i).ifEmpty { null } }) })
            }
        })
    }
    /** Format angka sel pertama yang punya format di rentang [f]. */
    private fun code(f: String): String {
        for ((s, g) in feed.areas(f).orEmpty()) for (r in g.top..minOf(g.bottom, g.top + 50)) for (c in g.left..minOf(g.right, g.left + 50)) {
            val st = s.cell(r, c)?.style ?: continue
            if (st.fmt.isNotEmpty()) return st.fmt
            when (st.numFmt) { CellNumFmt.NUMBER -> return "#,##0.00"; CellNumFmt.THOUSANDS -> return "#,##0"; CellNumFmt.PERCENT -> return "0.00%"; CellNumFmt.CURRENCY -> return "\"${currency.replace("\"", "")}\" #,##0"; CellNumFmt.DATE -> return "dd/mm/yyyy" }
        }
        return "General"
    }

    private companion object {
        const val THEME = "xl/theme/theme1.xml"
        const val HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"; const val C = "http://schemas.openxmlformats.org/drawingml/2006/chart"; const val XDR = "http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing"
        const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val SPACES = listOf(A to "http://purl.oclc.org/ooxml/drawingml/main", C to "http://purl.oclc.org/ooxml/drawingml/chart", XDR to "http://purl.oclc.org/ooxml/drawingml/spreadsheetDrawing", R to "http://purl.oclc.org/ooxml/officeDocument/relationships")
        const val CHART_TYPE = "application/vnd.openxmlformats-officedocument.drawingml.chart+xml"; const val DRAWING_TYPE = "application/vnd.openxmlformats-officedocument.drawing+xml"
    }
}
