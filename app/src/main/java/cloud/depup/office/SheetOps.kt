package cloud.depup.office

/**
 * Operasi struktur buku kerja (sisip/hapus baris & kolom, ganti nama/hapus lembar) — murni, diuji JVM. Rumus di SEMUA
 * lembar ikut disesuaikan, dan jejak ke berkas asal ([SheetData.rowMap]) ikut bergeser supaya [XlsxPatch] tahu baris
 * mana yang masih berasal dari berkas.
 */
object SheetOps {
    /** Satu rumus yang ditulis ulang, untuk Urungkan. Ulangi mengerjakan operasinya lagi: selnya bisa sudah objek lain. */
    class FormulaChange(private val cell: SheetCell, private val old: String, private val oldKeep: FxKeep?) {
        fun undo() { cell.valStr = old; cell.keep = oldKeep }
    }

    fun insertRows(book: List<SheetData>, s: SheetData, at: Int, n: Int): List<FormulaChange> {
        // baris baru mewarisi format baris di atasnya (seperti Excel)
        val above = s.rows.getOrNull(at - 1)
        s.rows.addAll(at, List(n) { above?.mapTo(ArrayList()) { SheetCell("", it.style) } ?: ArrayList() })
        shiftView(s, true, at, n); s.shiftOrigin(true, at, n); s.rowH.shift(at, n)
        val ms = s.merges.map { m -> when { m.top >= at -> CellRange(m.top + n, m.left, m.bottom + n, m.right); m.bottom >= at -> CellRange(m.top, m.left, m.bottom + n, m.right); else -> m } }
        s.merges.clear(); s.merges.addAll(ms)
        return shifted(book, s, true, at, n)
    }

    fun deleteRows(book: List<SheetData>, s: SheetData, at: Int, n: Int): List<FormulaChange> {
        s.rows.subList(at, minOf(at + n, s.rows.size)).clear()
        shiftView(s, true, at, -n); s.shiftOrigin(true, at, -n); s.rowH.shift(at, -n)
        val ms = s.merges.mapNotNull { m -> shrink(m.top, m.bottom, at, n)?.let { (t, b) -> CellRange(t, m.left, b, m.right) } }.filter { !it.isSingle }
        s.merges.clear(); s.merges.addAll(ms)
        return shifted(book, s, true, at, -n)
    }

    fun insertCols(book: List<SheetData>, s: SheetData, at: Int, n: Int): List<FormulaChange> {
        for (row in s.rows) if (row.size > at) {
            val left = row.getOrNull(at - 1)?.style ?: CellStyle.DEFAULT
            row.addAll(at, List(n) { SheetCell("", left) })
        }
        s.cols += n
        shiftView(s, false, at, n); s.shiftOrigin(false, at, n); s.colW.shift(at, n)
        val ms = s.merges.map { m -> when { m.left >= at -> CellRange(m.top, m.left + n, m.bottom, m.right + n); m.right >= at -> CellRange(m.top, m.left, m.bottom, m.right + n); else -> m } }
        s.merges.clear(); s.merges.addAll(ms)
        return shifted(book, s, false, at, n)
    }

    fun deleteCols(book: List<SheetData>, s: SheetData, at: Int, n: Int): List<FormulaChange> {
        for (row in s.rows) if (row.size > at) row.subList(at, minOf(row.size, at + n)).clear()
        s.cols = (s.cols - n).coerceAtLeast(1)
        shiftView(s, false, at, -n); s.shiftOrigin(false, at, -n); s.colW.shift(at, -n)
        val ms = s.merges.mapNotNull { m -> shrink(m.left, m.right, at, n)?.let { (l, r) -> CellRange(m.top, l, m.bottom, r) } }.filter { !it.isSingle }
        s.merges.clear(); s.merges.addAll(ms)
        return shifted(book, s, false, at, -n)
    }

    /**
     * Bekuan & saringan ikut bergeser; dipanggil SEBELUM baris/kolomnya bergeser. Aturan di kolom yang terhapus ikut hilang:
     * pemanggil menerapkan ulang saringannya ([SheetFilters.apply]).
     */
    private fun shiftView(s: SheetData, rows: Boolean, at: Int, n: Int) {
        s.freeze = s.freeze.shifted(rows, at, n); s.rules = SheetRules.shifted(s.rules, rows, at, n, s.name)
        if (s.filters.isNotEmpty()) s.filters = s.filters.mapNotNull { f -> SheetFilters.range(s, f)?.let { f.copy(at = it).shifted(rows, at, n) } }
    }

    /** Lembar berganti nama: rujukan antar lembar ikut berganti. */
    fun rename(book: List<SheetData>, s: SheetData, name: String): List<FormulaChange> {
        val old = s.name; s.name = name
        for (t in book) t.rules = SheetRules.followed(t.rules) { FormulaRefs.renamed(it, old, name) }
        charts(book) { FormulaRefs.renamed(it, old, name) }
        return rewrite(book) { _, f -> FormulaRefs.renamed(f, old, name) }
    }

    /** Lembar [name] sudah dikeluarkan dari [book]: rujukan ke sana menjadi #REF! seperti di Excel. */
    fun dropped(book: List<SheetData>, name: String): List<FormulaChange> {
        for (t in book) t.rules = SheetRules.followed(t.rules) { FormulaRefs.renamed(it, name, null) }
        charts(book) { FormulaRefs.renamed(it, name, null) }
        return rewrite(book) { _, f -> FormulaRefs.renamed(f, name, null) }
    }

    private fun shifted(book: List<SheetData>, s: SheetData, rows: Boolean, at: Int, n: Int): List<FormulaChange> {
        for (t in book) if (t !== s) t.rules = SheetRules.followed(t.rules) { FormulaRefs.structural(it, rows, at, n, s.name, false) }
        charts(book) { FormulaRefs.structural(it, rows, at, n, s.name, false) }
        // indeks yang sama untuk semua rumus: sekali hitung per teks rumus (kolom rumus yang disalin ke bawah tetap berbeda-beda)
        return rewrite(book) { t, f -> if (t !== s && f.indexOf('!') < 0) f else FormulaRefs.structural(f, rows, at, n, s.name, t === s) }
    }

    /** Rujukan data grafik buatan editor mengikuti selnya; grafik asli yang belum disentuh digeser saat dibaca dan disimpan. */
    private fun charts(book: List<SheetData>, f: (String) -> String) {
        for (t in book) if (t.objects.any { it.own != null }) t.objects = t.objects.map { o -> val b = o.own?.refs { f("=$it").substring(1) }; if (b == null || b === o.own) o else o.copy(own = b) }
    }

    private inline fun rewrite(book: List<SheetData>, f: (SheetData, String) -> String): List<FormulaChange> {
        val out = ArrayList<FormulaChange>()
        for (t in book) for (row in t.rows) for (cell in row) {
            val v = cell.valStr
            if (v.length < 2 || v[0] != '=' || cell.kept?.kind == FxKeep.TEXT) continue
            val n = f(t, v)
            if (n == v) continue
            val keep = cell.keep
            cell.rewrite(n)
            // rujukannya hilang: hasil lama dari Excel tidak berlaku lagi
            if (n.contains("#REF!") && !v.contains("#REF!")) cell.keep = cell.keep?.let { FxKeep(n, FormulaEngine.REF, it.kind) }
            out.add(FormulaChange(cell, v, keep))
        }
        return out
    }

    /** Rentang [a, b] setelah [n] indeks mulai [at] dihapus; null bila habis. */
    private fun shrink(a: Int, b: Int, at: Int, n: Int): Pair<Int, Int>? {
        val end = at + n - 1
        if (a >= at && b <= end) return null
        val na = if (a > end) a - n else if (a >= at) at else a
        val nb = if (b > end) b - n else if (b >= at) at - 1 else b
        return if (nb < na) null else na to nb
    }

    /**
     * Salinan yang berdiri sendiri, tanpa jejak ke berkas asal: warna Tabel Excel menjadi warna sel, rumus yang belum
     * didukung (juga yang memakai nama buatan sendiri & tabel, yang tidak ikut) menjadi hasil terakhirnya. Dipakai bila isi
     * aslinya tidak bisa dipertahankan. [value] = hasil hitungan sekarang; tanpa itu dipakai hasil simpanan dari Excel.
     */
    fun detached(s: SheetData, value: ((Int, Int) -> Any?)? = null): SheetData {
        val t = SheetData(s.name, ArrayList(s.rows.size), s.cols)
        for ((r, row) in s.rows.withIndex()) t.rows.add(row.mapIndexedTo(ArrayList(row.size)) { c, x ->
            val loose = value != null && x.kept == null && x.valStr.length > 1 && x.valStr[0] == '=' && FxSyntax.valid(FxNames.toFile(x.valStr.substring(1))) && !FormulaEngine.supported(x.valStr) { true }
            val k = x.kept ?: if (loose) FxKeep(x.valStr, null, FxKeep.FORMULA) else null
            val v = if (k == null || k.kind == FxKeep.TEXT) k?.value else if (value != null) value(r, c).takeIf { it !== FormulaEngine.LATER } else k.value
            val text = if (k == null || k.kind == FxKeep.TEXT) x.valStr else when (v) { null -> ""; is Double -> SheetNumber.text(v.toString()); is Boolean -> if (v) "TRUE" else "FALSE"; else -> v.toString() }
            SheetCell(text, s.look(r, c)).also { if (k != null && (k.kind == FxKeep.TEXT || v is String) && text.isNotEmpty()) it.keep = FxKeep(text, text, FxKeep.TEXT) }
        })
        t.colW.copyFrom(s.colW); t.rowH.copyFrom(s.rowH); t.merges.addAll(s.merges); t.hidden = s.hidden
        t.rules = s.rules.map { it.copy(from = null, state = SheetRule.CHANGED) }
        // grafik buatan editor berdiri sendiri; yang tadinya milik berkas asal menjadi grafik baru
        t.objects = s.objects.filter { !it.gone && it.own != null }.let { l -> var n = l.filter { it.made }.maxOfOrNull { it.index } ?: 0; l.map { if (it.made) it else it.copy(part = SheetObject.MADE, index = ++n, media = null) } }
        // tabelnya menjadi sel biasa; saringan pertamanya menjadi saringan lembar
        t.freeze = s.freeze; t.filters = s.filters.sortedBy { it.table != null }.mapNotNull { f -> SheetFilters.range(s, f)?.let { f.copy(at = it, table = null) } }.take(1)
        val live = t.filters.firstOrNull()?.at; s.rowH.veil?.let { v -> t.rowH.veil = java.util.BitSet().also { b -> if (live != null) for (r in live.top + 1..live.bottom) if (v[r]) b.set(r) } }
        return t
    }

    // ---------- nama lembar ----------

    private const val BAD = "\\/*?[]:"
    /** Kenapa [name] tidak bisa dipakai sebagai nama lembar Excel; null = bisa. */
    fun nameProblem(name: String, taken: Collection<String>): String? = when {
        name.isBlank() -> "Nama sheet tidak boleh kosong"
        name.length > 31 -> "Nama sheet paling panjang 31 karakter"
        name.any { it in BAD || it < ' ' } -> "Nama sheet tidak boleh berisi \\ / * ? [ ] :"
        name.startsWith("'") || name.endsWith("'") -> "Nama sheet tidak boleh diawali atau diakhiri tanda petik"
        name.equals("History", true) -> "Nama “History” dipakai sendiri oleh Excel"
        taken.any { it.equals(name, true) } -> "Sudah ada sheet bernama “$name”"
        else -> null
    }
    /** Nama yang sah dan belum terpakai, sedekat mungkin dengan [name]. */
    fun nameFor(name: String, taken: Collection<String>): String {
        val base = name.map { if (it in BAD || it < ' ') '_' else it }.joinToString("").trim().trim('\'').take(31).ifBlank { "Sheet1" }
        var n = base; var k = 2
        while (nameProblem(n, taken) != null) { val suf = " ($k)"; n = base.take(31 - suf.length).trimEnd() + suf; k++ }
        return n
    }
}
