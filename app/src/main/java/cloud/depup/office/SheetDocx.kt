package cloud.depup.office

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Lembar kerja → dokumen Word (.docx) dengan tabel Word sungguhan, memakai tata letak yang sama dengan "Mode
 * Dokumen" & PDF ([SheetLayout]): kertas A4 tegak/mendatar per lembar, kolom yang terlalu lebar dibagi per bagian,
 * baris judul kolom diulang di tiap halaman, warna isi & teks, tebal/miring/garis bawah/coret, perataan, sel
 * gabungan (gridSpan/vMerge). Ditulis mengalir ke zip — ukuran hanya dibatasi ruang simpan.
 */
object SheetDocx {
    private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
    private const val MARGIN_TW = 720   // 36 pt, sama dengan PDF

    /**
     * [picture] = berkas gambar (akhiran, isi) untuk sebuah gambar/grafik lembar; null = dilewati. [glyph] = PNG ikon format
     * bersyarat. Bilah data tidak ada padanannya di tabel Word, jadi angkanya yang ditulis.
     */
    internal fun write(out: File, title: String, grids: List<SheetLayout.Grid>, gridlines: Boolean, glyph: ((Int) -> ByteArray)? = null, picture: (SheetLayout.Figure) -> Pair<String, ByteArray>? = { null }) {
        val rd = SheetPrint.Renderer(title, grids, gridlines)
        val plan = rd.plan
        ZipOutputStream(FileOutputStream(out).buffered()).use { zip ->
            fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
            put("[Content_Types].xml", XML +
                "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Default Extension=\"png\" ContentType=\"image/png\"/><Default Extension=\"jpg\" ContentType=\"image/jpeg\"/><Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/><Default Extension=\"gif\" ContentType=\"image/gif\"/>" +
                "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
                "</Types>")
            put("_rels/.rels", XML +
                "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
                "</Relationships>")
            // gambar & grafik ditulis lebih dulu supaya relasinya sudah lengkap
            val media = HashMap<SheetLayout.Figure, String>()
            for (f in grids.flatMap { it.figures }) {
                val (ext, bytes) = picture(f) ?: continue
                val name = "image${media.size + 1}.$ext"; media[f] = name
                zip.putNextEntry(ZipEntry("word/media/$name")); zip.write(bytes); zip.closeEntry()
            }
            val icons = LinkedHashMap<Int, String>()
            if (glyph != null) for (g in grids) for (row in g.rows) for (k in row) if (k.icon >= 0 && k.icon !in icons) {
                val name = "ikon${k.icon}.png"; icons[k.icon] = name
                zip.putNextEntry(ZipEntry("word/media/$name")); zip.write(glyph(k.icon)); zip.closeEntry()
            }
            put("word/_rels/document.xml.rels", XML +
                "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                "<Relationship Id=\"rIdStyles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>" +
                (media.values + icons.values).joinToString("") { "<Relationship Id=\"${it.substringBefore('.')}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/$it\"/>" } +
                "</Relationships>")
            put("word/styles.xml", XML +
                "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
                "<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Calibri\"/>" +
                "<w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/><w:lang w:val=\"id-ID\"/></w:rPr></w:rPrDefault>" +
                "<w:pPrDefault><w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
                "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
                "<w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/>" +
                "<w:pPr><w:spacing w:after=\"60\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"28\"/><w:szCs w:val=\"28\"/></w:rPr></w:style>" +
                "<w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
                "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"80\"/><w:outlineLvl w:val=\"0\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"22\"/></w:rPr></w:style>" +
                "<w:style w:type=\"paragraph\" w:styleId=\"Sub\"><w:name w:val=\"Subtle\"/><w:basedOn w:val=\"Normal\"/>" +
                "<w:pPr><w:spacing w:after=\"160\"/></w:pPr><w:rPr><w:color w:val=\"6B6B6B\"/><w:sz w:val=\"17\"/></w:rPr></w:style>" +
                "</w:styles>")

            zip.putNextEntry(ZipEntry("word/document.xml"))
            val w = BufferedWriter(OutputStreamWriter(zip, Charsets.UTF_8), 64 * 1024)
            w.append(XML).append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" ")
                .append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" ")
                .append("xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><w:body>")
            para(w, "Title", title)
            val date = java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale("id", "ID")).format(java.util.Date())
            para(w, "Sub", date)
            var pics = 0
            grids.forEachIndexed { gi, g ->
                val pages = plan.pages.filter { it.grid == gi }
                val land = pages.firstOrNull()?.landscape == true
                val pageWtw = ((if (land) SheetLayout.A4_H else SheetLayout.A4_W) * 20).toInt()
                val textW = pageWtw - 2 * MARGIN_TW
                if (grids.size > 1) para(w, "Heading1", g.name)
                val bands = pages.map { it.band }.distinct()
                if (pages.all { it.rows.isEmpty() }) { if (g.figures.isEmpty()) para(w, "Sub", "Lembar ini kosong.") }
                else for (b in bands) {
                    val bp = pages.filter { it.band == b }
                    val cols = bp.first().cols
                    val rows = LinkedHashSet<Int>().apply { bp.forEach { addAll(it.rows) } }.toList()
                    if (bands.size > 1) {
                        val a = SheetLayout.colName(cols.first()); val z = SheetLayout.colName(cols.last())
                        para(w, "Sub", "Kolom ${if (a == z) a else "$a–$z"} · bagian ${b + 1} dari ${bands.size}")
                    }
                    pics = table(w, g, plan, gi, cols, rows, textW, gridlines, icons, pics)
                }
                // gambar yang sebaris di halaman PDF juga sebaris di sini
                for (row in pages.flatMap { p -> p.figures.groupBy { it.y }.values }) {
                    val got = row.filter { media[it.f] != null }; if (got.isEmpty()) continue
                    val k = pages.first().scale
                    w.append("<w:p><w:pPr><w:spacing w:before=\"120\" w:after=\"120\"/></w:pPr>")
                    for ((i, s) in got.withIndex()) {
                        if (i > 0) w.append("<w:r><w:t xml:space=\"preserve\">  </w:t></w:r>")
                        drawing(w, media[s.f]!!, s.f.alt, (s.w * k * 0.985f * 12700).toLong(), (s.h * k * 0.985f * 12700).toLong(), ++pics)
                    }
                    w.append("</w:p>")
                }
                // satu bagian (section) per lembar: orientasi kertas mengikuti lembarnya
                val sect = sectPr(land)
                if (gi < grids.size - 1) w.append("<w:p><w:pPr>").append(sect).append("</w:pPr></w:p>")
                else w.append(sect)
            }
            if (grids.isEmpty()) w.append(sectPr(false))
            w.append("</w:body></w:document>")
            w.flush()
            zip.closeEntry()
        }
    }

    private fun drawing(w: Appendable, name: String, alt: String, cx: Long, cy: Long, id: Int) {
        w.append("<w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"$id\" name=\"Gambar $id\" descr=\"").append(esc(alt)).append("\"/>")
            .append("<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic><pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"").append(name).append("\"/><pic:cNvPicPr/></pic:nvPicPr>")
            .append("<pic:blipFill><a:blip r:embed=\"").append(name.substringBefore('.')).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
            .append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>")
    }

    private fun sectPr(land: Boolean): String {
        val (pw, ph) = if (land) 16838 to 11906 else 11906 to 16838
        return "<w:sectPr><w:pgSz w:w=\"$pw\" w:h=\"$ph\"" + (if (land) " w:orient=\"landscape\"" else "") + "/>" +
            "<w:pgMar w:top=\"$MARGIN_TW\" w:right=\"$MARGIN_TW\" w:bottom=\"$MARGIN_TW\" w:left=\"$MARGIN_TW\" w:header=\"360\" w:footer=\"360\" w:gutter=\"0\"/></w:sectPr>"
    }

    private fun para(w: Appendable, style: String, text: String) {
        w.append("<w:p><w:pPr><w:pStyle w:val=\"").append(style).append("\"/></w:pPr><w:r>")
        runText(w, text)
        w.append("</w:r></w:p>")
    }

    private fun runText(w: Appendable, text: String) {
        text.replace("\r", "").split('\n').forEachIndexed { i, line ->
            if (i > 0) w.append("<w:br/>")
            w.append("<w:t xml:space=\"preserve\">").append(esc(line)).append("</w:t>")
        }
    }

    private fun hex(c: Int) = String.format("%06X", c and 0xFFFFFF)

    /** Tabel satu bagian; [icons] = ikon → berkasnya, [from] = nomor gambar terakhir. Mengembalikan nomor gambar terakhir yang baru. */
    private fun table(w: Appendable, g: SheetLayout.Grid, plan: SheetLayout.Plan, gi: Int, cols: List<Int>, rows: List<Int>, textW: Int, gridlines: Boolean, icons: Map<Int, String>, from: Int): Int {
        var pics = from
        val colW = plan.colW[gi]
        val raw = cols.map { (colW[it] * 20).toInt().coerceAtLeast(200) }
        val sum = raw.sum().coerceAtLeast(1)
        val tw = if (sum > textW) raw.map { (it.toLong() * textW / sum).toInt().coerceAtLeast(150) } else raw
        val header = plan.header[gi]
        val bd = if (gridlines) "<w:%s w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BDBDBD\"/>" else "<w:%s w:val=\"nil\"/>"
        w.append("<w:tbl><w:tblPr><w:tblW w:w=\"").append(tw.sum().toString()).append("\" w:type=\"dxa\"/><w:tblBorders>")
        for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) w.append(bd.format(side))
        w.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:top w:w=\"40\" w:type=\"dxa\"/><w:left w:w=\"80\" w:type=\"dxa\"/>")
            .append("<w:bottom w:w=\"40\" w:type=\"dxa\"/><w:right w:w=\"80\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid>")
        for (x in tw) w.append("<w:gridCol w:w=\"").append(x.toString()).append("\"/>")
        w.append("</w:tblGrid>")
        val colPos = HashMap<Int, Int>().apply { cols.forEachIndexed { i, c -> put(c, i) } }
        val rowSet = rows.toHashSet()
        for (r in rows) {
            w.append("<w:tr><w:trPr><w:cantSplit/>")
            if (r == header) w.append("<w:tblHeader/>")
            w.append("</w:trPr>")
            var i = 0
            while (i < cols.size) {
                val c = cols[i]
                val mg = g.mergeAt(r, c)
                var span = 1
                var vm: String? = null
                var anchorR = r; var anchorC = c
                if (mg != null) {
                    // kolom gabungan yang ada di bagian ini (berurutan mulai dari kolom ini)
                    if (mg.left != c && colPos.containsKey(mg.left)) { i++; continue }   // sudah dicakup gridSpan
                    var k = i + 1
                    while (k < cols.size && cols[k] <= mg.right) k++
                    span = k - i
                    val firstRowInTable = (mg.top..mg.bottom).firstOrNull { it in rowSet }
                    vm = if (mg.bottom > mg.top) (if (r == firstRowInTable) "restart" else "continue") else null
                    anchorR = mg.top; anchorC = mg.left
                }
                val cw = (i until i + span).sumOf { tw[it] }
                val cell = if (vm == "continue") null else g.rows.getOrNull(anchorR)?.getOrNull(anchorC)
                val fillCell = g.rows.getOrNull(anchorR)?.getOrNull(anchorC)
                w.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(cw.toString()).append("\" w:type=\"dxa\"/>")
                if (span > 1) w.append("<w:gridSpan w:val=\"").append(span.toString()).append("\"/>")
                if (vm == "restart") w.append("<w:vMerge w:val=\"restart\"/>") else if (vm == "continue") w.append("<w:vMerge/>")
                if (fillCell != null && fillCell.fill != 0) w.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"").append(hex(fillCell.fill)).append("\"/>")
                w.append("<w:vAlign w:val=\"center\"/></w:tcPr><w:p><w:pPr>")
                if (cell != null) {
                    val al = when (cell.align) { HAlign.LEFT, HAlign.CENTER, HAlign.RIGHT -> cell.align; else -> if (cell.num && !cell.bare) HAlign.RIGHT else HAlign.LEFT }
                    when (al) { HAlign.CENTER -> w.append("<w:jc w:val=\"center\"/>"); HAlign.RIGHT -> w.append("<w:jc w:val=\"right\"/>") }
                }
                w.append("</w:pPr>"); val icon = cell?.let { icons[it.icon] }
                if (icon != null) { drawing(w, icon, RuleGlyphs.say(cell.icon), 114300, 114300, ++pics); if (!cell.bare) w.append("<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>") }
                if (cell != null && cell.text.isNotEmpty() && !(cell.bare && icon != null)) {
                    w.append("<w:r><w:rPr>")
                    if (cell.bold) w.append("<w:b/>")
                    if (cell.italic) w.append("<w:i/>")
                    if (cell.strike) w.append("<w:strike/>")
                    if (cell.color != 0) w.append("<w:color w:val=\"").append(hex(cell.color)).append("\"/>")
                    if (cell.underline) w.append("<w:u w:val=\"single\"/>")
                    w.append("</w:rPr>")
                    runText(w, cell.text)
                    w.append("</w:r>")
                }
                w.append("</w:p></w:tc>")
                i += span
            }
            w.append("</w:tr>")
        }
        w.append("</w:tbl><w:p/>")
        return pics
    }

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) when {
            c == '&' -> sb.append("&amp;")
            c == '<' -> sb.append("&lt;")
            c == '>' -> sb.append("&gt;")
            c == '"' -> sb.append("&quot;")
            c.code < 32 && c != '\t' -> sb.append(' ')
            else -> sb.append(c)
        }
        return sb.toString()
    }
}
