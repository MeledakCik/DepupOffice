package cloud.depup.office

/**
 * Membaca sel yang dirujuk sebuah grafik dari keadaan buku kerja SEKARANG: rujukan di berkas masih memakai letak & nama
 * lembar aslinya, jadi digeser dulu dengan peta yang sama seperti saat menyimpan ([Remap]). Murni (tanpa Android).
 */
internal class SheetFeed(private val sheets: List<SheetData>, was: List<SheetOrigin>, private val defs: Map<String, String>, private val engine: BookEngine, private val currency: String = "Rp") {
    private val byName = sheets.associateBy { it.name.lowercase() }
    private val remap = Remap(was.associate { o ->
        val s = sheets.firstOrNull { it.origin?.index == o.index }
        o.name.lowercase() to Remap.Shift(s?.rowMap ?: LineMap.IDENTITY, s?.colMap ?: LineMap.IDENTITY, o.name, s?.name)
    }, emptyMap())

    /** Rujukan di berkas asal → letak dan nama lembar sekarang. */
    fun place(f: String): String = remap.place(f, null)

    /** Rentang yang dirujuk [f]; null = tidak bisa dibaca dari sini (berkas lain, rumus, atau selnya sudah dihapus). */
    fun areas(f: String, depth: Int = 0): List<Pair<SheetData, CellRange>>? {
        val out = ArrayList<Pair<SheetData, CellRange>>(); var bad = false
        fun named(n: String): String { val a = defs[n.lowercase()]?.takeIf { depth < 4 }?.let { areas(it, depth + 1) }; if (a == null) bad = true else out.addAll(a); return "" }
        val rest = FormulaRefs.rewrite(remap.place(f.trim().removePrefix("="), null), object : FormulaRefs.Visitor {
            override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?): String {
                val s = if (p == null || p.external || p.last != null) null else byName[p.sheet.lowercase()]
                if (s == null) { bad = true; return "" }
                val g = CellRange(a.row, a.col, b?.row ?: a.row, b?.col ?: a.col).norm()
                // kolom/baris utuh ("A:A") hanya sampai isi terakhir
                out.add(s to CellRange(maxOf(0, g.top), maxOf(0, g.left), if (a.row < 0) s.rows.size - 1 else g.bottom, if (a.col < 0) s.cols - 1 else g.right))
                return ""
            }
            override fun name(p: FormulaRefs.Prefix, name: String): String = named(name)
            override fun word(name: String): String = named(name)
        })
        return out.takeUnless { bad || it.isEmpty() || rest.any { c -> c !in "(), " } }
    }

    fun feed(visOnly: Boolean) = ChartData.Feed { f ->
        val a = areas(f) ?: return@Feed null
        if (a.sumOf { it.second.rows.toLong() * it.second.cols } > MAX) return@Feed null
        val at = ArrayList<Triple<SheetData, Int, Int>>(); var rows = 0; var cols = 0
        for ((s, g) in a) {
            val rr = (g.top..g.bottom).filter { !visOnly || s.rowH.size(it) > 0f }; val cc = (g.left..g.right).filter { !visOnly || s.colW.size(it) > 0f }
            for (r in rr) for (c in cc) at.add(Triple(s, r, c))
            rows += rr.size; cols = maxOf(cols, cc.size)
        }
        if (a.size > 1 || rows * cols != at.size) { rows = at.size; cols = 1 }
        ChartData.Cells(at.map { (s, r, c) -> val v = engine.value(s, r, c); if (v === FormulaEngine.LATER) null else v }, { i -> at[i].let { (s, r, c) -> engine.text(s, r, c) } }, rows, cols, at.firstNotNullOfOrNull { (s, r, c) -> s.cell(r, c)?.takeIf { it.valStr.isNotEmpty() } }?.style?.let { fmt(it) })
    }

    private fun fmt(st: CellStyle): ChartData.Fmt? = if (st.fmt.isNotEmpty()) ChartData.code(st.fmt) else if (st.numFmt == CellNumFmt.GENERAL) null else ChartData.Fmt("#${st.numFmt}$currency") { engine.number(it, st.numFmt) }

    private companion object { const val MAX = 20_000L }
}
