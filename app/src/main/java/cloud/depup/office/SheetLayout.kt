package cloud.depup.office

import kotlin.math.max
import kotlin.math.min

/**
 * Tata letak lembar kerja untuk dicetak / PDF — murni (tanpa Android; lebar teks diukur lewat [Measure]), diuji JVM di
 * SheetLayoutTest. Semua baris & kolom yang berisi ikut (dulu hanya 28 baris × 4 kolom pertama):
 * - lebar kolom mengikuti isi (sempit 26 pt … lebar 190 pt; teks lebih panjang dibungkus, maks. 8 baris);
 * - kertas A4 tegak bila muat; sedikit lebih lebar → tegak diperkecil; lebih lebar lagi → mendatar (diperkecil sampai
 *   75% bila perlu); masih tidak muat → kolom dibagi ke beberapa halaman (urutan: ke bawah dulu, lalu ke kanan);
 * - baris dipecah per halaman, baris judul kolom (baris pertama yang tebal) diulang di atas tiap halaman lanjutan.
 * Satuan: pt pada skala 100%; halaman yang diperkecil digambar dengan kanvas berskala [Page.scale].
 */
object SheetLayout {
    class Cell(
        val text: String, val bold: Boolean = false, val num: Boolean = false, val fill: Int = 0,
        val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
        /** Warna teks ARGB; 0 = hitam. */
        val color: Int = 0,
        /** [HAlign]; AUTO = angka kanan, teks kiri. */
        val align: Int = 0,
        /** Bilah data & ikon dari format bersyarat (-1 = tanpa ikon); [bare] = hanya itu yang tampil, tanpa isinya. */
        val bar: RuleHit.Bar? = null, val icon: Int = -1, val bare: Boolean = false
    )

    /**
     * [widths] = lebar kolom dari editor (pt; 0 = disembunyikan) — null: lebar mengikuti isi. [hiddenRows] tidak
     * dicetak. [merges] = sel gabungan (teks sel kiri-atas mengisi seluruh area).
     */
    class Grid(
        val name: String, val rows: List<List<Cell>>,
        val widths: FloatArray? = null,
        val hiddenRows: Set<Int> = emptySet(),
        val merges: List<CellRange> = emptyList()
    ) {
        /** Gambar & grafik lembar ini, urut dari atas: disusun di bawah tabelnya. */
        internal var figures: List<Figure> = emptyList()
        fun mergeAt(r: Int, c: Int): CellRange? { for (m in merges) if (m.contains(r, c)) return m; return null }
    }

    /** Gambar/grafik selebar [w] × [h] pt pada skala 100%. */
    internal class Figure(val w: Float, val h: Float, val alt: String, val scene: Scene)
    /** Letaknya di halaman (satuan halaman sebelum diskalakan, dari tepi dalam margin). */
    internal class Spot(val f: Figure, val x: Float, val y: Float, val w: Float, val h: Float)

    fun interface Measure { fun width(text: String, bold: Boolean): Float }

    const val FONT = 9f
    const val LINE = 11.5f
    const val PAD_X = 5f
    const val PAD_Y = 4f
    const val MIN_W = 26f
    const val MAX_W = 190f
    const val MAX_LINES = 8
    const val MARGIN = 36f
    const val TITLE_H = 36f
    const val BAND_H = 16f
    const val FOOT_H = 22f
    const val A4_W = 595f
    const val A4_H = 842f
    const val MIN_SCALE = 0.75f
    /** Jarak antar gambar & dari tabel di atasnya. */
    const val FIG_GAP = 14f
    /** Sisi ikon format bersyarat & lebar yang dipakainya di depan teks. */
    const val ICON = 9f
    const val ICON_W = 11f

    /** Satu halaman: lembar ke-[grid], kolom [cols] (indeks asli), baris [rows] (judul kolom ulangan ada di depan). */
    class Page(
        val grid: Int, val landscape: Boolean, val scale: Float, val cols: List<Int>, val rows: List<Int>,
        val title: Boolean, val band: Int, val bands: Int
    ) { internal var figures: List<Spot> = emptyList() }

    /** Hasil tata letak: halaman + ukuran kolom/baris & teks terbungkus per lembar. */
    class Plan(
        val pages: List<Page>,
        val colW: List<FloatArray>,
        val rowH: List<FloatArray>,
        /** [lembar][baris][kolom] → baris-baris teks setelah dibungkus */
        val lines: List<List<List<List<String>>>>,
        val header: List<Int?>
    )

    private const val ELLIPSIS = "…"

    /** Bungkus [text] ke lebar [w]: per kata, kata yang terlalu panjang dipotong per huruf; maks. [MAX_LINES] baris. */
    fun wrap(text: String, w: Float, bold: Boolean, m: Measure): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        for (para in text.replace("\r", "").split('\n')) {
            if (para.isEmpty()) { out.add(""); continue }
            var line = ""
            for (word in para.split(' ')) {
                val cand = if (line.isEmpty()) word else "$line $word"
                if (m.width(cand, bold) <= w) { line = cand; continue }
                if (line.isNotEmpty()) { out.add(line); line = "" }
                var rest = word
                while (rest.isNotEmpty() && m.width(rest, bold) > w) {
                    var k = rest.length - 1
                    while (k > 1 && m.width(rest.substring(0, k), bold) > w) k--
                    out.add(rest.substring(0, k)); rest = rest.substring(k)
                }
                line = rest
            }
            out.add(line)
        }
        if (out.size <= MAX_LINES) return out
        val keep = ArrayList(out.subList(0, MAX_LINES))
        var last = keep[MAX_LINES - 1]
        while (last.isNotEmpty() && m.width(last + ELLIPSIS, bold) > w) last = last.dropLast(1)
        keep[MAX_LINES - 1] = last + ELLIPSIS
        return keep
    }

    /** Nama kolom gaya spreadsheet: 0 → A, 25 → Z, 26 → AA. */
    fun colName(i: Int): String {
        var n = i + 1
        val sb = StringBuilder()
        while (n > 0) { val r = (n - 1) % 26; sb.append('A' + r); n = (n - 1) / 26 }
        return sb.reverse().toString()
    }

    fun plan(grids: List<Grid>, m: Measure): Plan {
        val pages = ArrayList<Page>()
        val colWs = ArrayList<FloatArray>(); val rowHs = ArrayList<FloatArray>()
        val linesAll = ArrayList<List<List<List<String>>>>(); val headers = ArrayList<Int?>()
        grids.forEachIndexed { gi, g ->
            // rentang terpakai: baris/kolom kosong di ujung tidak dicetak
            var lastRow = -1; var lastCol = -1; var firstRow = -1
            g.rows.forEachIndexed { r, row ->
                if (r in g.hiddenRows) return@forEachIndexed
                row.forEachIndexed { c, cell ->
                    if (cell.text.isNotBlank() || cell.fill != 0) {
                        if (firstRow < 0) firstRow = r
                        lastRow = r; lastCol = max(lastCol, c)
                    }
                }
            }
            for (mg in g.merges) if (mg.top <= lastRow) lastCol = max(lastCol, mg.right)
            val nCols = lastCol + 1
            val widths = g.widths
            val colW = FloatArray(max(nCols, 0)) { c ->
                if (widths != null) return@FloatArray (widths.getOrNull(c) ?: 48f).let { if (it <= 0f) 0f else it.coerceIn(MIN_W / 2, MAX_W * 3) }
                var widest = 0f
                for (r in 0..lastRow) {
                    val cell = g.rows[r].getOrNull(c) ?: continue
                    if (g.mergeAt(r, c) != null) continue
                    val mark = if (cell.icon >= 0) ICON_W else 0f
                    if (cell.bare) widest = max(widest, mark) else for (p in cell.text.split('\n')) widest = max(widest, m.width(p, cell.bold) + mark)
                }
                (widest + 2 * PAD_X).coerceIn(MIN_W, MAX_W)
            }
            val lines = (0..lastRow).map { r ->
                (0 until nCols).map { c ->
                    val cell = g.rows[r].getOrNull(c)
                    val mg = g.mergeAt(r, c); val pad = 2 * PAD_X + if (cell != null && cell.icon >= 0) ICON_W else 0f
                    when {
                        cell == null || cell.bare || cell.text.isBlank() || colW[c] <= 0f -> emptyList()
                        mg != null && (mg.top != r || mg.left != c) -> emptyList()
                        mg != null -> wrap(cell.text, (mg.left..minOf(mg.right, nCols - 1)).sumOf { colW[it].toDouble() }.toFloat() - pad, cell.bold, m)
                        else -> wrap(cell.text, colW[c] - pad, cell.bold, m)
                    }
                }
            }
            val rowH = FloatArray(max(lastRow + 1, 0)) { r ->
                if (r in g.hiddenRows) return@FloatArray 0f
                var n = 1
                for (c in 0 until nCols) {
                    val mg = g.mergeAt(r, c)
                    if (mg != null && mg.bottom > mg.top) continue   // gabungan beberapa baris: tidak menambah tinggi satu baris
                    n = max(n, lines[r][c].size)
                }
                n * LINE + 2 * PAD_Y
            }
            // baris judul kolom: baris berisi pertama yang semua isinya tebal (dan masih ada baris sesudahnya)
            val header = firstRow.takeIf { it in 0 until lastRow }?.takeIf { r ->
                val filled = g.rows[r].filter { it.text.isNotBlank() }
                filled.isNotEmpty() && filled.all { it.bold }
            }
            colWs.add(colW); rowHs.add(rowH); linesAll.add(lines); headers.add(header)

            // kertas & skala
            val total = colW.sum()
            val availP = A4_W - 2 * MARGIN; val availL = A4_H - 2 * MARGIN
            val (land, scale) = when {
                total <= availP -> false to 1f
                total <= availP / 0.9f -> false to availP / total             // sedikit lebih lebar: tetap tegak
                total <= availL -> true to 1f
                total * MIN_SCALE <= availL -> true to availL / total
                else -> true to MIN_SCALE
            }
            val width = (if (land) availL else availP) / scale
            val height = ((if (land) A4_W else A4_H) - 2 * MARGIN - FOOT_H) / scale
            // kolom dibagi ke beberapa halaman bila masih tidak muat
            val bands = ArrayList<List<Int>>()
            var cur = ArrayList<Int>(); var used = 0f
            for (c in 0 until nCols) {
                if (colW[c] <= 0f) continue   // kolom tersembunyi
                if (cur.isNotEmpty() && used + colW[c] > width + 0.01f) { bands.add(cur); cur = ArrayList(); used = 0f }
                cur.add(c); used += colW[c]
            }
            if (cur.isNotEmpty() || bands.isEmpty()) bands.add(cur)

            if (firstRow < 0) {   // lembar kosong: satu halaman berjudul
                if (g.figures.isEmpty()) pages.add(Page(gi, land, scale, emptyList(), emptyList(), true, 0, 1))
                else place(g.figures, gi, land, scale, width, height, height - TITLE_H, true, pages)
                return@forEachIndexed
            }
            var left = 0f      // sisa tinggi halaman terakhir lembar ini
            bands.forEachIndexed { bi, cols ->
                var rows = ArrayList<Int>(); var y = 0f; var first = true
                fun avail(firstOfGrid: Boolean) = height - (if (firstOfGrid) TITLE_H else 0f) - (if (bands.size > 1) BAND_H else 0f)
                fun close() {
                    left = avail(first && bi == 0) - y
                    pages.add(Page(gi, land, scale, cols, rows, first && bi == 0, bi, bands.size))
                    first = false; rows = ArrayList(); y = 0f
                }
                for (r in firstRow..lastRow) {
                    if (r in g.hiddenRows) continue
                    val h = rowH[r]
                    val isFirstPage = first && bi == 0
                    // halaman penuh (dan sudah berisi baris selain judul kolom ulangan): lanjut ke halaman baru
                    if (rows.isNotEmpty() && y + h > avail(isFirstPage) && rows.any { it != header }) {
                        close()
                        if (header != null && r != header) { rows.add(header); y += rowH[header] }
                    }
                    rows.add(r); y += h
                }
                if (rows.isNotEmpty()) close()
            }
            if (g.figures.isNotEmpty()) place(g.figures, gi, land, scale, width, height, left - FIG_GAP, false, pages)
        }
        return Plan(pages, colWs, rowHs, linesAll, headers)
    }

    /**
     * Gambar & grafik di bawah tabel: yang bersebelahan muat → satu baris; yang terlalu lebar/tinggi diperkecil. Baris
     * pertama memakai sisa halaman terakhir tabel ([room]) bila cukup, sisanya halaman baru.
     */
    private fun place(figs: List<Figure>, gi: Int, land: Boolean, scale: Float, width: Float, height: Float, room: Float, fresh: Boolean, pages: MutableList<Page>) {
        class Item(val f: Figure, val x: Float, val w: Float, val h: Float)
        val rows = ArrayList<List<Item>>(); var cur = ArrayList<Item>(); var x = 0f
        for (f in figs) {
            val k = min(1f, min(width / f.w.coerceAtLeast(1f), height * 0.92f / f.h.coerceAtLeast(1f))); val w = f.w * k; val h = f.h * k
            if (cur.isNotEmpty() && x + w > width + 0.01f) { rows.add(cur); cur = ArrayList(); x = 0f }
            cur.add(Item(f, x, w, h)); x += w + FIG_GAP
        }
        if (cur.isNotEmpty()) rows.add(cur)
        var spots = ArrayList<Spot>(); var y = 0f; var most = room; var join = !fresh; var title = fresh
        fun close() {
            if (spots.isEmpty() && !title) return
            if (join) { val p = pages.removeAt(pages.size - 1); val top = height - room; pages.add(Page(p.grid, p.landscape, p.scale, p.cols, p.rows, p.title, p.band, p.bands).also { q -> q.figures = spots.map { Spot(it.f, it.x, it.y + top, it.w, it.h) } }) }
            else pages.add(Page(gi, land, scale, emptyList(), emptyList(), title, 0, 1).also { q -> val dy = if (title) TITLE_H else 0f; q.figures = spots.map { Spot(it.f, it.x, it.y + dy, it.w, it.h) } })
            title = false
        }
        for (r in rows) {
            val h = r.maxOf { it.h }
            if (y + h > most + 0.01f && (spots.isNotEmpty() || join)) { if (spots.isNotEmpty()) close(); join = false; spots = ArrayList(); y = 0f; most = height }
            for (i in r) spots.add(Spot(i.f, i.x, y, i.w, i.h))
            y += h + FIG_GAP
        }
        close()
    }
}
