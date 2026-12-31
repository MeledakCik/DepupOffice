package cloud.depup.office

import java.io.File

/**
 * Pemeriksaan hasil simpan SEBELUM menggantikan berkas tujuan: paketnya utuh (relasi, jenis isi, urutan sel, indeks),
 * dan tiap sel yang dibaca balik sama dengan yang ada di editor. Gagal = berkas tidak dipakai, pengguna diberi tahu.
 */
internal object XlsxVerify {
    class Bad(message: String) : java.io.IOException(message)

    /** [released] = tabel yang memang sengaja dilepas menjadi sel biasa, per lembar. */
    fun check(src: File, out: File, sheets: List<SheetData>, currency: String = "Rp", released: Map<SheetData, Int> = emptyMap(), spills: (SheetData) -> List<CellRange> = { emptyList() }): XlsxInventory {
        val inv = XlsxInventory()
        XlsxPackage(out).use { pk ->
            links(pk)
            val names = pk.sheets.map { it.name.lowercase() }
            if (names.toSet().size != names.size || pk.sheets.any { it.kind == XlsxSheetMeta.MISSING || it.name.isEmpty() || it.name.length > 31 }) throw Bad("daftar lembar")
            val live = pk.sheets.filter { it.loaded }
            if (live.map { it.name } != sheets.map { it.name } || live.map { it.state == "hidden" } != sheets.map { it.hidden }) throw Bad("susunan lembar")
            val styles = XlsxBook.styles(pk, false); val sst = XlsxBook.strings(pk)
            val known = live.mapTo(HashSet()) { it.name.lowercase() }
            XlsxPackage(src).use { was ->
                val old = was.sheets.filter { it.loaded }.associateBy { it.index }
                for ((i, m) in live.withIndex()) {
                    val s = sheets[i]
                    val n = Scan(pk, m, styles, CellText(sst) { it.lowercase() in known }, s, currency, spills(s)).run(inv)
                    // lembar yang susunannya tidak berubah: tidak boleh ada satu pun yang hilang
                    val o = s.origin?.let { old[it.index] }
                    if (o != null && s.rowMap.identity && s.colMap.identity) {
                        val b = Scan(was, o, null, null, null, currency).run(null)
                        for (k in n.indices) if (n[k] + (if (k == TABLES) released[s] ?: 0 else 0) < b[k] && !(k == RULES && s.rules != s.rulesFrom)) throw Bad("${m.name}: ${WHAT[k]} berkurang")
                    }
                }
                val lost = was.sheets.count { !it.loaded && it.kind != XlsxSheetMeta.MISSING } - pk.sheets.count { !it.loaded }
                if (lost != 0) throw Bad("lembar lain hilang")
            }
            XlsxBook.package1(pk, inv)
        }
        return inv
    }

    private fun links(pk: XlsxPackage) {
        val types = pk.doc("[Content_Types].xml")?.root ?: throw Bad("jenis isi")
        val ext = types.els.filter { it.local == "Default" }.mapTo(HashSet()) { it["Extension"].orEmpty().lowercase() }
        val part = types.els.filter { it.local == "Override" }.mapTo(HashSet()) { it["PartName"].orEmpty().trimStart('/').lowercase() }
        for (p in part) if (!pk.has(p)) throw Bad("bagian $p hilang")
        for (n in pk.entries.keys) {
            if (!n.endsWith(".rels")) { if (n != "[Content_Types].xml" && n.lowercase() !in part && n.substringAfterLast('.').lowercase() !in ext) throw Bad("jenis isi $n"); continue }
            val dir = n.substringBefore("_rels/"); val owner = dir + n.substringAfterLast('/').removeSuffix(".rels")
            for (r in pk.rels(if (owner == dir) "" else owner).values) if (!r.external && r.target.isNotEmpty() && !r.target.contains('#') && !pk.has(r.target)) throw Bad("rujukan $owner → ${r.target}")
        }
    }

    private const val TABLES = 4; private const val RULES = 0
    private val WHAT = listOf("format bersyarat", "validasi data", "tautan", "sparkline", "tabel", "pemisah halaman", "rentang terproteksi", "objek", "pengaturan lembar")

    /** Satu lintasan mengalir atas sebuah lembar: menghitung isinya dan (bila [s] ada) mencocokkan tiap selnya. */
    private class Scan(val pk: XlsxPackage, val m: XlsxSheetMeta, val styles: StyleBook?, val cells: CellText?, val s: SheetData?, val currency: String, val spills: List<CellRange> = emptyList()) {
        fun run(inv: XlsxInventory?): IntArray {
            var filtered = false; var viewed = false; val n = IntArray(9); val k = CellRec(); val si = HashSet<String>(); var seen = 0L
            var row = -1; var col = -1; var data = false; var defH = 15f; var merges: ArrayList<CellRange>? = null; val tables = ArrayList<String>(); val rules = styles?.let { RuleXml.Reader(it) }
            pk.open(m.path)!!.use { ins ->
                val x = RawXml(RawXml.reader(ins))
                while (true) {
                    val t = x.next()
                    if (t == RawXml.END) break
                    if (!x.isOpen) { if (t == RawXml.CLOSE && x.isName("sheetData")) data = false; continue }
                    if (data) {
                        if (x.isName("row")) {
                            val r = x.int("r")?.minus(1) ?: (row + 1); if (r <= row) throw Bad("${m.name}: urutan baris ${r + 1}")
                            row = r; col = -1
                            if (s != null && r < s.rows.size) { val h = SheetReader.height(x, defH).let { if (it < 0f) SheetUnits.ofPt(defH) else it }; if (kotlin.math.abs(h - s.rowH.size(r)) > 0.5f && (s.origin == null || s.rowMap.toOld(r) < s.origin!!.rows)) throw Bad("${m.name}: tinggi baris ${r + 1}") }
                        } else if (x.isName("c")) {
                            if (cells == null) { x.skip(); continue }
                            k.read(x, col, null); k.r = row
                            if (k.c <= col) throw Bad("${m.name}: urutan sel ${CellRange.a1(row, k.c)}")
                            col = k.c; cells.of(k)
                            if (k.s >= styles!!.xfs.size) throw Bad("${m.name}: gaya ${CellRange.a1(row, col)}")
                            if (k.ft == "shared") { if (k.f.isNotEmpty()) si.add(k.si.orEmpty()) else if (k.si !in si) throw Bad("${m.name}: rumus bersama ${CellRange.a1(row, col)}") }
                            if (match(k, inv)) seen++
                        }
                        continue
                    }
                    when (x.name) {
                        "sheetData" -> data = x.kind == RawXml.OPEN
                        "sheetFormatPr" -> x.attr("defaultRowHeight")?.toFloatOrNull()?.let { defH = it }
                        "mergeCells" -> merges = ArrayList()
                        "mergeCell" -> x.attr("ref")?.let { CellRec.range(it) }?.let { merges?.add(it) }
                        "conditionalFormatting" -> if (x.kind == RawXml.OPEN) { val e = XmlEl.parse(x.element()); n[RULES] += e.els.count { it.local == "cfRule" }; if (e["sqref"] != null) rules?.main(e) else rules?.ext(e) }
                        "dataValidation" -> { n[1]++; inv?.apply { checks++ } }
                        "hyperlink" -> { n[2]++; inv?.apply { links++ } }
                        "sparkline" -> { n[3]++; inv?.apply { sparks++ } }
                        "tablePart" -> { n[4]++; x.attr("r:id")?.let { tables.add(it) } }
                        "brk" -> { n[5]++; inv?.page = true }
                        "headerFooter" -> { n[8]++; if (x.kind == RawXml.OPEN) inv?.page = true }
                        "protectedRange" -> n[6]++
                        "drawing", "legacyDrawing", "oleObject", "control", "picture", "legacyDrawingHF" -> n[7]++
                        "sheetProtection" -> { n[8]++; if (x.on("sheet")) inv?.protect = true }
                        // saringan & bekuan boleh diubah pengguna: dicocokkan dengan keadaan editor, bukan dengan berkas asalnya
                        "autoFilter" -> { val f = FilterXml.read(XmlEl.parse(x.element()), { i -> styles?.paint(i) ?: IntArray(2) }); inv?.filter = true; if (s != null) { filtered = true; val e = s.filters.firstOrNull { it.table == null }; if (e == null || f == null || f.at != SheetFilters.range(s, e) || f.rules.keys != e.rules.keys) throw Bad("${m.name}: saringan") } }
                        "sheetView" -> { val f = FilterXml.freeze(XmlEl.parse(x.element())); if (!viewed && s != null) { viewed = true; if (f != s.freeze) throw Bad("${m.name}: bekuan") }; if (!f.none) inv?.freeze = true }
                        "customSheetViews" -> x.skip()
                        "slicer" -> { n[7]++; inv?.apply { slicers++ } }
                        "pageSetup", "printOptions" -> n[8]++
                    }
                }
            }
            if (s != null) {
                if (!filtered && s.filters.any { it.table == null && SheetFilters.range(s, it) != null }) throw Bad("${m.name}: saringan hilang")
                if (!viewed && !s.freeze.none) throw Bad("${m.name}: bekuan hilang")
                // sel yang ada isinya di editor tapi tidak ketemu di hasil
                var want = 0L; for (r in s.rows) for (c in r) if (c.valStr.isNotEmpty()) want++
                if (want != seen) throw Bad("${m.name}: $want sel di editor, $seen di berkas")
                val have = merges.orEmpty().toHashSet()
                for (g in s.merges) if (!g.isSingle && g.norm() !in have) throw Bad("${m.name}: sel gabungan ${g.ref()}")
                val rels = pk.rels(m.path)
                for (id in tables) table(pk.doc(rels[id]?.target ?: throw Bad("${m.name}: tabel"))!!.root)
                val kept = rules?.done().orEmpty(); check(kept, s.rules); inv?.apply { this.rules += kept.count() }
                inv?.apply { this.tables += tables.size; objects(rels) }
            }
            return n
        }

        /** Format bersyarat di hasil = di editor: urutan, jenis, dan tempatnya; yang diubah pengguna juga isinya. */
        private fun check(got: List<SheetRule>, want: List<SheetRule>) {
            if (got.size != want.size) throw Bad("${m.name}: ${want.size} format bersyarat di editor, ${got.size} di berkas")
            for ((i, a) in want.withIndex()) {
                val b = got[i]
                if (a.areas.toSet() != b.areas.toSet()) throw Bad("${m.name}: tempat format bersyarat ${i + 1} (${b.ref()})")
                if (a.state == SheetRule.SAME) { if (a.kind != b.kind) throw Bad("${m.name}: jenis format bersyarat ${i + 1}") }
                else if (!a.alike(b)) throw Bad("${m.name}: isi format bersyarat ${i + 1} (${a.ref()})")
            }
        }

        private fun XlsxInventory.objects(rels: Map<String, XlsxPackage.Rel>) {
            val s = s!!; val own = s.objects.filter { !it.gone }.mapNotNull { it.own }.map { refs(XmlEl.parse(it.xml)) }.toMutableList()
            for (r in rels.values) if (r.isA("drawing")) {
                val got = SheetObject.read(r.target, pk.doc(r.target)!!.root) { null }
                // tiap grafik yang dibuat atau diubah di editor harus ada, dengan data yang sama
                if (own.isNotEmpty()) for (p in pk.rels(r.target).values) if (p.isA("chart")) own.remove(refs(pk.doc(p.target)!!.root))
                for (o in got) when (o.kind) { SheetObject.IMAGE -> images++; SheetObject.CHART -> charts++; SheetObject.SHAPE -> shapes++; else -> others++ }
                val part = s.objects.filter { it.part == r.target }
                if (part.isNotEmpty() && got.size < part.count { !it.gone }) throw Bad("${m.name}: gambar/grafik berkurang")
            } else if (r.isA("comments")) {
                val list = pk.doc(r.target)?.root?.child("commentList")?.els.orEmpty(); notes += list.size
                val want = s.notes.keys.count { k -> s.rowMap.toNew((k shr 32).toInt()) >= 0 && s.colMap.toNew(k.toInt()) >= 0 }
                if (list.size < want) throw Bad("${m.name}: komentar berkurang")
            }
            if (own.isNotEmpty()) throw Bad("${m.name}: ${own.size} grafik tidak tersimpan")
        }
        /** Jenis dan rujukan data sebuah grafik. */
        private fun refs(root: XmlEl): List<String> = root.child("chart")?.child("plotArea")?.els.orEmpty().filter { it.local.endsWith("Chart") }.flatMap { g -> listOf(g.local) + g.els.filter { it.local == "ser" }.flatMap { s -> s.all("f").map { it.text } } }

        private fun table(t: XmlEl) {
            val at = t["ref"]?.let { CellRec.range(it) } ?: throw Bad("tabel"); val cols = t.child("tableColumns")?.els.orEmpty()
            val head = (t.int("headerRowCount") ?: 1) > 0
            if (cols.size != at.cols || cols.map { it["name"].orEmpty().lowercase() }.toSet().size != cols.size) throw Bad("kolom tabel ${t["name"]}")
            if (at.rows < 1 + (if (head) 1 else 0) + (t.int("totalsRowCount") ?: 0)) throw Bad("baris tabel ${t["name"]}")
        }

        /** Sel hasil = sel editor? Mengembalikan true bila berisi. */
        private fun match(k: CellRec, inv: XlsxInventory?): Boolean {
            val c = cells!!; val cur = s!!.cell(k.r, k.c); val st = styles!!.at(k.s); val a1 = CellRange.a1(k.r, k.c)
            inv?.let { v -> when (c.keep?.kind) { FxKeep.FORMULA -> v.foreign++; FxKeep.ARRAY -> v.arrays++ } }
            val want = CellOut.of(cur, currency)
            if (want == null && spills.any { it.contains(k.r, k.c) }) { if (k.hasF) throw Bad("${m.name}: $a1 seharusnya hasil rumus lain"); return false }
            if (want == null) { if (c.text.isNotEmpty() && !isHead(k)) throw Bad("${m.name}: $a1 seharusnya kosong") }
            else {
                val ok = when (want) {
                    is Double -> !k.hasF && k.t.let { it.isEmpty() || it == "n" } && k.v.toString().trim().toDoubleOrNull() == want
                    is String -> c.isText(k) && c.text == want
                    is Boolean -> k.t == "b" && c.text == (if (want) "TRUE" else "FALSE")
                    is FormulaEngine.FErr -> k.t == "e" && c.text == want.code
                    // rumus: bentuknya boleh berubah hanya pada nama kolom tabel; larik yang dilepas menjadi nilai
                    is CellOut.Fx -> c.body != null && (FxNames.toFile(c.body!!, true) == want.body || want.body.contains('[') || c.text == cur!!.valStr) || (c.body == null && cur!!.kept?.kind == FxKeep.ARRAY)
                    else -> false
                }
                if (!ok && !isHead(k)) throw Bad("${m.name}: isi $a1 berbeda")
            }
            val now = cur?.style ?: CellStyle.DEFAULT
            if (now != st && !same(now, st) && !(want == null && now.isDefault && !st.visibleWhenEmpty)) throw Bad("${m.name}: gaya $a1 berbeda")
            return cur?.valStr?.isNotEmpty() == true
        }
        /** Gaya yang tampak sama walau ditulis dengan cara lain ("Mata uang" menjadi kode formatnya, hitam = otomatis). */
        private fun same(a: CellStyle, got: CellStyle): Boolean {
            fun norm(x: CellStyle) = x.copy(color = if (x.color and 0xFFFFFF == 0) 0 else x.color, font = if (x.font.equals("Calibri", true)) "" else x.font, size = if (kotlin.math.abs(x.size - CellStyle.BASE_SIZE) < 0.01f) 0f else x.size)
            val w = norm(a); val g = norm(got)
            return if (w.fmt.isNotEmpty()) g.copy(numFmt = w.numFmt) == w else if (w.numFmt == CellNumFmt.GENERAL) g == w else g.copy(fmt = "") == w
        }
        /** Kepala tabel boleh dirapikan (nama kolom harus teks yang unik). */
        private fun isHead(k: CellRec): Boolean = s!!.liveTables().any { it.t.header > 0 && it.at.top == k.r && k.c in it.at.left..it.at.right }
    }
}
