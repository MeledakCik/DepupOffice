package cloud.depup.office

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Temukan tempat mengisi di PDF yang TIDAK punya isian (kebanyakan formulir di Indonesia: dibuat di Word lalu disimpan
 * jadi PDF): deretan titik "Nama : ………", garis bawah, garis tipis, kotak centang (gambar, simbol ☐, atau "( )"), kotak
 * huruf NIK, sel tabel kosong, dan ruang tanda tangan di atas "( ……… )". Hanya menawarkan: yang tidak diisi tidak
 * pernah ikut tersimpan. Juga mencarikan label isian dari teks di sekitarnya. Murni JVM, per halaman.
 */
object FormGuess {
    private const val LIMIT = 400

    private class Seg(var a: Float, var b: Float, val at: Float, val w: Float) { val len get() = b - a }
    private class Row(val y: Float, val size: Float, val g: List<PdfLayout.Glyph>) { val x0 = g.first().x; val x1 = g.maxOf { it.x + it.w } }
    /** Potongan teks yang tidak terputus celah lebar. */
    private class Word(val x0: Float, val x1: Float, val y: Float, val size: Float, val text: String, val face: String)
    private class Found(val kind: PdfForm.Kind, val box: FloatArray, val size: Float, val face: FormFont, var label: String, val cells: Int = 0, val lift: Float = 0f, val multi: Boolean = false, val pad: Float = 1f)

    /** Teks halaman yang sudah dikelompokkan; dipakai untuk mengenali isian dan mencari label. */
    class Text internal constructor(private val out: PdfLayout.PageOut) {
        internal val w = out.w; internal val h = out.h
        internal val rows: List<Any>
        internal val words: List<Any>
        internal val shapes get() = out.shapes
        /** Ukuran huruf yang paling banyak dipakai. */
        val size: Float
        /** Semua kata di halaman (untuk mengenali bahasa formulir). */
        fun plain(): String = words.joinToString(" ") { (it as Word).text }
        /** Garis dasar baris teks yang paling dekat dengan [y] (untuk meluruskan tempelan dengan teks di sekitarnya). */
        fun baseline(y: Float): Float? = rows.map { (it as Row).y }.minByOrNull { abs(it - y) }?.takeIf { abs(it - y) < size * 0.75f }
        /** Huruf yang paling mirip dengan teks halaman. */
        val face: FormFont get() = words.groupBy { FormFont.of((it as Word).face).family }.maxByOrNull { it.value.size }?.let { FormFont.get(it.key) } ?: FormFont.SANS
        init {
            val g = out.glyphs.filter { it.upright && !it.invisible && it.size in 3f..80f && it.text.isNotEmpty() }
            size = g.filter { it.text.isNotBlank() }.groupBy { Math.round(it.size * 2) }.maxByOrNull { it.value.size }?.let { it.key / 2f } ?: 10f
            val rs = ArrayList<Row>()
            for (gs in g.sortedBy { it.y }.let { cluster(it) }) rs.add(Row(gs[0].y, gs.maxOf { it.size }, gs.sortedBy { it.x }))
            rows = rs
            val ws = ArrayList<Word>()
            for (r in rs) {
                val dots = trail(r.g)   // titik biasa ("No. HP") tetap bagian kata; hanya deretannya yang memutus
                var b = StringBuilder(); var x0 = 0f; var x1 = 0f; var last: PdfLayout.Glyph? = null; var sz = 0f; var face = ""
                fun end() { val t = b.toString().trim(); if (t.isNotEmpty()) ws.add(Word(x0, x1, r.y, sz, t, face)); b = StringBuilder(); last = null }
                for (c in r.g) {
                    if (c in dots) { end(); continue }
                    if (c.text.isBlank()) { if (last != null && b.isNotEmpty()) b.append(' '); continue }
                    if (box(c)) { end(); continue }
                    val l = last
                    if (l != null && c.x - x1 > c.size * 1.15f) end()
                    if (b.isEmpty()) { x0 = c.x; sz = c.size; face = c.font.family } else if (c.x - x1 > c.size * 0.18f && b.last() != ' ') b.append(' ')
                    b.append(c.text); x1 = c.x + c.w; last = c; sz = max(sz, c.size)
                }
                end()
            }
            words = ws
        }
        private fun trail(g: List<PdfLayout.Glyph>): Set<PdfLayout.Glyph> {
            val out = HashSet<PdfLayout.Glyph>(); val run = ArrayList<PdfLayout.Glyph>()
            fun end() { if (run.size >= 4 || run.isNotEmpty() && run[0].text[0] == '_' || run.sumOf { it.text.length } >= 2 && run[0].text[0] == '…') out.addAll(run); run.clear() }
            for (c in g) if (leader(c)) { if (run.isNotEmpty() && run.last().text[0] == '_' != (c.text[0] == '_')) end(); run.add(c) } else if (c.text.isNotBlank()) end()
            end()
            return out
        }
        private fun cluster(g: List<PdfLayout.Glyph>): List<List<PdfLayout.Glyph>> {
            val out = ArrayList<ArrayList<PdfLayout.Glyph>>()
            for (c in g) { val l = out.lastOrNull(); if (l != null && abs(c.y - l[0].y) <= max(1.2f, min(c.size, l[0].size) * 0.3f)) l.add(c) else out.add(arrayListOf(c)) }
            return out
        }
    }

    fun text(f: PdfFile, p: PdfFile.Page): Text = Text(PdfLayout.page(f, p))

    private fun leader(c: PdfLayout.Glyph) = c.text.all { it == '.' || it == '_' || it == '…' || it == '‥' || it == '․' || it == '·' }
    private const val BOXES = "□☐▢❑❒❏⬜◻◯○〇▫\uF0A8\uF06F\uF071\uF072\uF0A6\uF0A1"
    /** Simbol kotak/lingkaran kosong, termasuk huruf Wingdings yang terbaca sebagai "o", "q", "¨". */
    private fun box(c: PdfLayout.Glyph) = c.text.length == 1 && (c.text[0] in BOXES || c.font.family.contains("wingdings", true) && c.text[0] in "oqr¨¡¦")

    // ------------------------------------------------------------------ mengenali

    /** Isian yang dikenali di halaman [page], siap ditambahkan ke [PdfForm.add]. */
    fun find(t: Text, page: Int): List<(Int) -> PdfForm.Field> {
        val found = ArrayList<Found>()
        val rows = t.rows.filterIsInstance<Row>(); val words = t.words.filterIsInstance<Word>()
        val hs = ArrayList<Seg>(); val vs = ArrayList<Seg>(); val rects = ArrayList<FloatArray>()
        rules(t, hs, vs, rects)
        leaders(t, rows, found)
        glyphBoxes(rows, found)
        brackets(rows, found, t)
        val cells = cells(t, hs, vs)
        boxes(t, rects, cells, words, rows, found)
        lines(t, hs, vs, words, rows, found)
        // yang bertumpuk: pertahankan yang lebih dulu ditemukan (titik & simbol lebih pasti daripada kotak yang memuatnya)
        val keep = ArrayList<Found>()
        for (x in found) if (keep.none { k -> over(k.box, x.box) > 0.3f * min(area(k.box), area(x.box)) }) keep.add(x)
        sign(t, keep, words, hs)
        for (x in keep) if (x.label.isEmpty()) {
            val s = near(words, x.box, x.kind == PdfForm.Kind.CHECK, keep.map { it.box })
            // "Cimahi, ……………" di kaki surat: yang kosong itu tanggalnya
            x.label = if (x.kind == PdfForm.Kind.TEXT && x.cells == 0 && s.endsWith(",") && s.count { it == ' ' } < 3) "Tanggal (${s.dropLast(1).trim()})" else if (s == "20") YEAR else s
        }
        return PdfForm.rows(keep.take(LIMIT)) { it.box }.map { x -> { id: Int -> field(x, page, id) } }
    }

    private fun field(x: Found, page: Int, id: Int): PdfForm.Field {
        val sign = x.kind == PdfForm.Kind.TEXT && x.cells == 0 && SIGN.containsMatchIn(x.label)
        val kind = if (sign) PdfForm.Kind.SIGN else x.kind
        val s = PdfForm.Spot(null, PDict(), page, x.box, if (sign) floatArrayOf(x.box[0], x.box[3] - max(34f, x.box[3] - x.box[1]), x.box[2], x.box[3]) else x.box, 0, on = "4", edgeW = x.pad / 2)
        val f = PdfForm.Field(id, "_$id", kind, (if (x.multi) 1 shl 12 else 0) or (if (x.cells > 0) 1 shl 24 else 0), listOf(s), emptyList(), "", "",
            PdfForm.Ink(x.face, 0f, 0xFF000000.toInt(), x.size), maxLen = x.cells, label = PdfForm.clean(x.label), lift = if (sign) 0f else x.lift)
        f.hint = hint(f)
        return f
    }

    private val SIGN = Regex("(?i)\\b(tanda ?tangan|ttd|t\\.t\\.d|signature|signed|sign here|paraf)\\b")

    private fun area(b: FloatArray) = max(0f, b[2] - b[0]) * max(0f, b[3] - b[1])
    private fun over(a: FloatArray, b: FloatArray) = max(0f, min(a[2], b[2]) - max(a[0], b[0])) * max(0f, min(a[3], b[3]) - max(a[1], b[1]))

    /** Garis mendatar/tegak dan kotak dari semua bentuk; ruas yang segaris disatukan. */
    private fun rules(t: Text, hs: MutableList<Seg>, vs: MutableList<Seg>, rects: MutableList<FloatArray>) {
        fun line(x0: Float, y0: Float, x1: Float, y1: Float, w: Float) {
            if (abs(y0 - y1) <= 1f && abs(x0 - x1) > 1.2f) hs.add(Seg(min(x0, x1), max(x0, x1), (y0 + y1) / 2, w)) else if (abs(x0 - x1) <= 1f && abs(y0 - y1) > 1.2f) vs.add(Seg(min(y0, y1), max(y0, y1), (x0 + x1) / 2, w))
        }
        for (s in t.shapes) {
            if (hs.size > 6000 || vs.size > 6000) return
            val b = s.bbox; val w = b[2] - b[0]; val h = b[3] - b[1]
            val ink = if (s.stroke != PdfLayout.NONE) s.stroke else s.fill
            if (light(ink) > 0.97f && s.stroke != PdfLayout.NONE) continue   // garis putih tidak terlihat
            if (s.stroke == PdfLayout.NONE) {
                if (light(s.fill) > 0.97f && min(w, h) <= 1.8f) continue
                if (h <= 1.8f && w > 3f) hs.add(Seg(b[0], b[2], (b[1] + b[3]) / 2, h)) else if (w <= 1.8f && h > 3f) vs.add(Seg(b[1], b[3], (b[0] + b[2]) / 2, w))
                else if (s.isRect && light(s.fill) > 0.72f && h in 11f..70f && w >= 40f) rects.add(b)
                continue
            }
            for ((i, p) in s.subs.withIndex()) {
                val n = p.size / 2
                if (n > 9) continue   // lengkung: bukan garis isian
                for (k in 0 until n - 1) line(p[2 * k], p[2 * k + 1], p[2 * k + 2], p[2 * k + 3], s.lineW)
                if (s.closed.getOrElse(i) { false } && n > 2) line(p[2 * n - 2], p[2 * n - 1], p[0], p[1], s.lineW)
            }
        }
        for (l in arrayOf(hs, vs)) {
            val m = ArrayList<Seg>()
            for (s in l.sortedWith(compareBy({ Math.round(it.at * 1.6f) }, { it.a }))) {
                val k = m.lastOrNull { abs(it.at - s.at) <= 0.8f && s.a <= it.b + (if (s.len < 6f && it.b - it.a < 700f) 4f else 1.2f) }
                if (k != null) k.b = max(k.b, s.b) else m.add(Seg(s.a, s.b, s.at, s.w))
            }
            l.clear(); l.addAll(m)
        }
    }

    private fun light(c: Int) = (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) / 255f

    /** Deretan titik atau garis bawah yang diketik. */
    private fun leaders(t: Text, rows: List<Row>, out: MutableList<Found>) {
        class Run(val r: Row, val x0: Float, val x1: Float, val dots: Boolean, val rest: String)
        val runs = ArrayList<Run>()
        for (r in rows) {
            var i = 0
            while (i < r.g.size) {
                if (!leader(r.g[i])) { i++; continue }
                var j = i; var n = 0; var last = i
                while (j < r.g.size && (leader(r.g[j]) || r.g[j].text.isBlank())) {
                    val c = r.g[j]
                    if (leader(c)) { if (n > 0 && c.x - (r.g[last].x + r.g[last].w) > c.size * 1.2f) break; n += c.text.sumOf { ch -> (if (ch == '…') 3 else 1).toInt() }; last = j }
                    j++
                }
                val a = r.g[i]; val b = r.g[last]; val x1 = b.x + b.w; val dots = a.text[0] != '_'
                if (x1 - a.x >= 12f && n >= (if (dots) 5 else 3)) runs.add(Run(r, a.x, x1, dots, r.g.drop(last + 1).joinToString("") { it.text }.trim()))
                i = max(j, last + 1)
            }
        }
        // daftar isi: "Bab I ………… 12" berulang → bukan isian
        val toc = runs.filter { it.dots && Regex("[0-9ivxlcIVXLC]{1,5}").matches(it.rest) && it.x0 - it.r.x0 > 8f }
        for (u in runs) {
            if (toc.size >= 2 && u in toc) continue
            val s = u.r.g.filter { !leader(it) && it.text.isNotBlank() }.minByOrNull { min(abs(it.x + it.w - u.x0), abs(it.x - u.x1)) }
            val size = (s?.size ?: u.r.g.first { leader(it) }.size).coerceIn(6f, 18f)
            val raise = if (u.dots) 0.13f else 0.03f
            out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(u.x0, u.r.y - size * 1.02f, u.x1, u.r.y + size * 0.26f), size, face(s ?: u.r.g.first { leader(it) }), "", lift = size * (0.26f + raise), pad = 0.6f))
        }
    }

    private fun face(g: PdfLayout.Glyph) = FormFont.get(if (g.font.mono) 2 else if (g.font.serif) 1 else FormFont.of(g.font.family).family)

    private fun glyphBoxes(rows: List<Row>, out: MutableList<Found>) {
        for (r in rows) for (c in r.g) if (box(c)) {
            val w = if (c.w > c.size * 0.3f) c.w else c.size * 0.8f; val k = min(w, c.size * 0.95f); val cx = c.x + w / 2; val cy = r.y - c.size * 0.33f
            out.add(Found(PdfForm.Kind.CHECK, floatArrayOf(cx - k / 2, cy - k / 2, cx + k / 2, cy + k / 2), c.size, FormFont.SANS, ""))
        }
    }

    /** "( ) Ya", "[ ] Tidak", dan "(                    )" tempat nama terang. */
    private fun brackets(rows: List<Row>, out: MutableList<Found>, t: Text) {
        for (r in rows) for ((i, c) in r.g.withIndex()) {
            if (c.text != "(" && c.text != "[") continue
            val e = r.g.drop(i + 1).firstOrNull { it.text.isNotBlank() } ?: continue
            if (e.text != (if (c.text == "(") ")" else "]")) continue
            val a = c.x + c.w; val b = e.x; val gap = b - a
            if (gap < 2f) continue
            if (gap <= 30f) { val k = min(c.size * 0.95f, max(gap, c.size * 0.6f)); val cx = (a + b) / 2; val cy = r.y - c.size * 0.3f; out.add(Found(PdfForm.Kind.CHECK, floatArrayOf(cx - k / 2, cy - k / 2, cx + k / 2, cy + k / 2), c.size, face(c), "")) }
            else out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(a + 1f, r.y - c.size * 1.02f, b - 1f, r.y + c.size * 0.26f), c.size.coerceIn(6f, 18f), face(c), "", lift = c.size * 0.26f, pad = 0.6f))
        }
    }

    /** Ruang tertutup garis (sel tabel, kotak): [kiri, atas, kanan, bawah, nomor kisi, baris, kolom]. */
    private class Cell(val box: FloatArray, val grid: Int, val r: Int, val c: Int) { val w get() = box[2] - box[0]; val h get() = box[3] - box[1] }

    private fun cells(t: Text, hs: List<Seg>, vs: List<Seg>): List<Cell> {
        val n = hs.size + vs.size
        if (vs.isEmpty() || n > 1600) return emptyList()
        val up = IntArray(n) { it }
        fun top(i: Int): Int { var x = i; while (up[x] != x) { up[x] = up[up[x]]; x = up[x] }; return x }
        for ((i, h) in hs.withIndex()) for ((j, v) in vs.withIndex()) if (v.at >= h.a - 2f && v.at <= h.b + 2f && h.at >= v.a - 2f && h.at <= v.b + 2f) up[top(i)] = top(hs.size + j)
        val out = ArrayList<Cell>(); var grid = 0
        for (g in (0 until n).groupBy { top(it) }.values) {
            val h = g.filter { it < hs.size }.map { hs[it] }; val v = g.filter { it >= hs.size }.map { vs[it - hs.size] }
            if (h.size < 2 || v.size < 2) continue
            val xs = marks(v.map { it.at }); val ys = marks(h.map { it.at }); val nx = xs.size - 1; val ny = ys.size - 1
            if (nx < 1 || ny < 1 || nx.toLong() * ny > 6000) continue
            grid++
            fun wall(l: List<Seg>, at: Float, a: Float, b: Float): Boolean { val need = (b - a) * 0.6f; var got = 0f; for (s in l) if (abs(s.at - at) <= 1.8f) got += max(0f, min(s.b, b) - max(s.a, a)); return got >= need }
            val left = Array(ny) { r -> BooleanArray(nx + 1) { c -> wall(v, xs[c], ys[r], ys[r + 1]) } }
            val head = Array(ny + 1) { r -> BooleanArray(nx) { c -> wall(h, ys[r], xs[c], xs[c + 1]) } }
            val seen = Array(ny) { BooleanArray(nx) }
            for (r0 in 0 until ny) for (c0 in 0 until nx) {
                if (seen[r0][c0]) continue
                val q = ArrayDeque<Int>(); q.add(r0 * nx + c0); seen[r0][c0] = true
                var a = c0; var b = c0; var d = r0; var count = 0; var shut = true
                while (q.isNotEmpty()) {
                    val k = q.removeFirst(); val r = k / nx; val c = k % nx; count++; a = min(a, c); b = max(b, c); d = max(d, r)
                    fun go(open: Boolean, rr: Int, cc: Int) { if (!open) return; if (rr !in 0 until ny || cc !in 0 until nx) { shut = false; return }; if (!seen[rr][cc]) { seen[rr][cc] = true; q.add(rr * nx + cc) } }
                    go(!left[r][c], r, c - 1); go(!left[r][c + 1], r, c + 1); go(!head[r][c], r - 1, c); go(!head[r + 1][c], r + 1, c)
                }
                if (shut && count == (b - a + 1) * (d - r0 + 1)) out.add(Cell(floatArrayOf(xs[a], ys[r0], xs[b + 1], ys[d + 1]), grid, r0, a))
            }
        }
        return out
    }

    private fun marks(v: List<Float>): List<Float> { val out = ArrayList<Float>(); for (x in v.sorted()) if (out.isEmpty() || x - out.last() > 2.2f) out.add(x); return out }

    private fun boxes(t: Text, rects: List<FloatArray>, cells: List<Cell>, words: List<Word>, rows: List<Row>, out: MutableList<Found>) {
        fun inside(b: FloatArray) = words.filter { w -> (w.x0 + w.x1) / 2 in b[0]..b[2] && w.y - w.size * 0.35f in b[1]..b[3] }
        fun marked(b: FloatArray) = out.any { over(it.box, b) > 0.4f * area(it.box) }
        val page = t.w * t.h
        val all = cells + rects.filter { r -> cells.none { over(it.box, r) > 0.6f * area(r) } }.map { Cell(it, -1, 0, 0) }
        val text = all.associateWith { inside(it.box) }
        val blank = all.filter { text.getValue(it).isEmpty() && !marked(it.box) && it.w * it.h < page * 0.45f && it.h <= 330f }
        val used = HashSet<Cell>()
        // kotak huruf: deretan kotak sempit yang sama lebar dan bersambung
        val slim = blank.filter { it.w in 7f..32f && it.h in 8f..42f }.sortedWith(compareBy({ Math.round(it.box[1] / 3f) }, { it.box[0] }))
        var i = 0
        while (i < slim.size) {
            var j = i; while (j + 1 < slim.size && abs(slim[j + 1].box[1] - slim[i].box[1]) <= 2f && slim[j + 1].box[0] - slim[j].box[2] in -2f..1.6f && abs(slim[j + 1].w - slim[i].w) <= slim[i].w * 0.18f) j++
            val n = j - i + 1
            if (n >= 2) {
                val a = slim[i].box; val z = slim[j].box
                out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(a[0], a[1], z[2], z[3]), min(t.size * 1.15f, (a[3] - a[1]) * 0.78f), face(rows, a), "", cells = n, pad = 1f)); used.addAll(slim.subList(i, j + 1))
            }
            i = j + 1
        }
        for (c in blank) if (c !in used) {
            val b = c.box
            if (c.w in 6f..24f && c.h in 6f..24f && c.w / c.h in 0.68f..1.45f) { out.add(Found(PdfForm.Kind.CHECK, floatArrayOf(b[0] + 0.6f, b[1] + 0.6f, b[2] - 0.6f, b[3] - 0.6f), t.size, FormFont.SANS, "")); continue }
            if (c.w < 26f || c.h < 9f) continue
            val multi = c.h > t.size * 2.7f; val size = min(t.size, c.h * 0.72f)
            // sebaris dengan teks di sel lain pada baris tabel yang sama
            val mate = if (multi || c.grid <= 0) null else cells.filter { it.grid == c.grid && it.r == c.r && it !== c }.flatMap { text.getValue(it) }.firstOrNull { b[3] - it.y in size * 0.24f..c.h - size * 0.7f }
            out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(b[0] + 0.8f, b[1] + 0.6f, b[2] - 0.8f, b[3] - 0.6f), size, face(rows, b), if (c.grid > 0) head(c, cells, text) else "", lift = mate?.let { b[3] - 0.6f - it.y } ?: 0f, multi = multi, pad = 4f))
        }
        // label kecil di dalam kotaknya sendiri: "Nama:" di kiri atau di atas, sisanya untuk diisi
        for (c in all) {
            val ws = text.getValue(c); if (ws.isEmpty() || marked(c.box) || c.w * c.h >= page * 0.45f) continue
            if (ws.map { Math.round(it.y) }.distinct().size != 1) continue
            val w0 = ws.minOf { it.x0 }; val w1 = ws.maxOf { it.x1 }; val y = ws[0].y; val s = ws.maxOf { it.size }; val b = c.box
            val name = ws.sortedBy { it.x0 }.joinToString(" ") { it.text }
            if (name.trimEnd().endsWith(":") && b[2] - w1 >= max(50f, c.w * 0.35f) && c.h <= s * 3f && w0 - b[0] < c.w * 0.3f)
                out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(w1 + 3f, b[1] + 0.6f, b[2] - 0.8f, b[3] - 0.6f), s, face(rows, b), name, lift = b[3] - 0.6f - y, pad = 1f))
            else if (b[3] - y >= s * 2f && y - b[1] <= s * 1.7f && c.w >= 60f && w0 - b[0] < c.w * 0.3f && c.h <= 200f && (s <= t.size * 0.92f || name.trimEnd().endsWith(":")))
                out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(b[0] + 0.8f, y + s * 0.3f, b[2] - 0.8f, b[3] - 0.6f), min(t.size, (b[3] - y) * 0.6f), face(rows, b), name, multi = b[3] - y > t.size * 3f, pad = 4f))
        }
    }

    /** Label sel tabel: teks di kirinya (tabel dua kolom), atau judul kolom + nama barisnya. */
    private fun head(c: Cell, cells: List<Cell>, text: Map<Cell, List<Word>>): String {
        fun say(x: Cell?) = x?.let { text[it] }.orEmpty().sortedWith(compareBy({ it.y }, { it.x0 })).joinToString(" ") { it.text }.trim()
        val row = cells.filter { it.grid == c.grid && it.r == c.r && it.c < c.c }.sortedByDescending { it.c }
        val beside = row.map { say(it) }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val above = cells.filter { it.grid == c.grid && it.c <= c.c && it.box[2] > c.box[0] + 1f && it.r < c.r }.sortedBy { it.r }.map { say(it) }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val cols = cells.filter { it.grid == c.grid && it.r == c.r }.size
        return if (cols <= 2 || above.isEmpty()) beside else if (beside.isEmpty() || beside == above) above else if (beside.all { it.isDigit() || it == '.' }) "$above ${beside.trimEnd('.')}" else "$above, $beside"
    }

    private fun face(rows: List<Row>, b: FloatArray): FormFont = rows.minByOrNull { abs(it.y - b[3]) }?.g?.firstOrNull { it.text.isNotBlank() }?.let { face(it) } ?: FormFont.SANS

    /** Garis tipis yang berdiri sendiri: "Nama: ______" yang digambar, bukan diketik. */
    private fun lines(t: Text, hs: List<Seg>, vs: List<Seg>, words: List<Word>, rows: List<Row>, out: MutableList<Found>) {
        val free = hs.filter { h -> h.len >= 28f && h.w <= 2.3f && vs.none { v -> v.at >= h.a - 2f && v.at <= h.b + 2f && h.at >= v.a - 2f && h.at <= v.b + 2f } }
        for (h in free) {
            val twins = free.filter { it !== h && abs(it.a - h.a) <= 3f && abs(it.b - h.b) <= 3f }
            val ruled = twins.any { abs(it.at - h.at) in 12f..36f }
            val near = words.filter { it.y in h.at - t.size * 1.5f..h.at + 1.5f && it.x1 > h.a && it.x0 < h.b }
            val beside = words.any { it.x1 <= h.a + 2f && h.a - it.x1 < 170f && it.y in h.at - t.size..h.at + t.size * 0.6f }
            if (h.len > t.w * 0.72f && !beside && (!ruled || near.isNotEmpty())) continue
            // bagian garis yang belum ditempati teks (label yang duduk di atas garisnya sendiri)
            var a = h.a; var b = h.b
            if (near.isNotEmpty()) {
                val cover = near.sumOf { (min(it.x1, h.b) - max(it.x0, h.a)).toDouble() }.toFloat()
                if (cover > h.len * 0.45f || ruled) continue
                val edge = near.maxOf { it.x1 }; if (h.b - edge < 40f) continue
                a = edge + 3f
            }
            val above = words.filter { it.y < h.at - t.size * 0.9f && it.x1 > a && it.x0 < b }.maxOfOrNull { it.y + it.size * 0.25f } ?: -1e6f
            val size = (words.filter { abs(it.y - h.at) < t.size * 1.6f && it.x1 <= a + 2f }.maxByOrNull { it.x1 }?.size ?: t.size).coerceIn(7f, 16f)
            val tall = min(size * 1.32f, h.at - above)
            if (tall < size * 0.85f) continue
            out.add(Found(PdfForm.Kind.TEXT, floatArrayOf(a, h.at - tall, b, h.at + 0.8f), min(size, tall * 0.86f), face(rows, floatArrayOf(a, h.at, b, h.at)), "", lift = 0.8f + size * 0.22f, pad = 0.6f))
        }
    }

    /** Ruang kosong di atas "( ……… )" atau di atas nama terang: tempat tanda tangan. */
    private fun sign(t: Text, l: MutableList<Found>, words: List<Word>, hs: List<Seg>) {
        val add = ArrayList<Found>()
        for (x in l) {
            if (x.kind != PdfForm.Kind.TEXT || x.cells > 0 || x.multi || x.box[1] < t.h * 0.25f) continue
            val b = x.box; val mid = (b[0] + b[2]) / 2
            val paren = words.any { it.text.endsWith("(") && abs(it.y - (b[3] - x.size * 0.26f)) < 2f && b[0] - it.x1 in -1f..12f }
            if (!paren) continue
            val up = words.filter { it.y < b[1] && it.x1 > b[0] - 20f && it.x0 < b[2] + 20f }.maxByOrNull { it.y } ?: continue
            val top = up.y + up.size * 0.35f
            if (b[1] - top !in 26f..170f || hs.any { it.at in top..b[1] && it.b > b[0] && it.a < b[2] }) continue
            val half = max(60f, (b[2] - b[0]) / 2)
            val s = floatArrayOf(max(4f, mid - half), max(top, b[1] - 74f), min(t.w - 4f, mid + half), b[1] - 1f)
            if (l.any { over(it.box, s) > 0.1f * area(it.box) }) continue
            x.label = "Nama terang"
            add.add(Found(PdfForm.Kind.SIGN, s, x.size, x.face, "Tanda tangan " + PdfForm.clean(up.text).trimEnd(',').let { if (it.length > 40) "" else "($it)" }))
        }
        l.addAll(add)
    }

    // ------------------------------------------------------------------ label

    /** Dua angka terakhir tahun yang "20"-nya sudah tercetak. */
    private const val YEAR = "Dua angka tahun"

    /** Keterangan untuk kotak [b]: teks di kirinya (kotak centang: di kanannya), lalu di atas, lalu di bawah. */
    private fun near(words: List<Word>, b: FloatArray, tick: Boolean, others: List<FloatArray>): String {
        val h = b[3] - b[1]; val my = (b[1] + b[3]) / 2
        fun line(w: Word): Boolean { val c = w.y - w.size * 0.32f; return abs(c - my) < max(h / 2, w.size * 0.7f) || h > 30f && w.y in b[1]..b[1] + w.size * 1.8f }
        val left = words.filter { line(it) && it.x1 <= b[0] + 3f && b[0] - it.x1 < 260f && it.text.any { c -> c.isLetterOrDigit() } && others.none { o -> o !== b && o[0] >= it.x1 - 2f && o[2] <= b[0] + 2f && min(o[3], b[3]) - max(o[1], b[1]) > 2f } }.maxByOrNull { it.x1 }
        val right = words.filter { line(it) && it.x0 >= b[2] - 3f && it.x0 - b[2] < 40f && it.text.any { c -> c.isLetterOrDigit() } }.minByOrNull { it.x0 }
        val above = words.filter { it.y <= b[1] + it.size * 0.4f && b[1] - it.y < it.size * 2.4f && it.x1 > b[0] - 2f && it.x0 < b[2] + 2f && it.text.any { c -> c.isLetter() } }.maxByOrNull { it.y }
        val below = words.filter { it.y > b[3] && it.y - it.size - b[3] < it.size * 1.4f && it.x1 > b[0] - 2f && it.x0 < b[2] + 2f && it.text.any { c -> c.isLetter() } }.minByOrNull { it.y }
        val pick = if (tick) right ?: left ?: above else left ?: above ?: below ?: right
        return tail(pick?.text.orEmpty(), !tick)
    }

    /** Kalimat panjang sebelum titik-titik ("… mengikuti kegiatan pada tanggal ……"): cukup beberapa kata terakhirnya. */
    private fun tail(s: String, end: Boolean): String {
        val t = s.trim(); if (t.length <= 34) return t
        val w = t.split(' ')
        return if (end) w.takeLast(4).joinToString(" ") else w.take(6).joinToString(" ") + if (w.size > 6) "…" else ""
    }

    /**
     * Cukup meyakinkan untuk ditawarkan sebagai formulir: beberapa tempat mengisi, dan di antaranya ada yang jelas-jelas
     * pertanyaan formulir (nama, tanggal, tanda tangan, …). Tabel laporan yang kebetulan bersel kosong tidak lolos.
     */
    fun formal(l: List<PdfForm.Field>): Boolean = l.size >= 4 && l.count { it.kind == PdfForm.Kind.SIGN || FormProfile.match(it) != null || it.hint == PdfForm.Hint.DATE || it.comb } >= 2

    /** Lengkapi label & cara mengisi semua isian di halaman [page]. */
    fun label(form: PdfForm, page: Int, t: Text) = names(form.spots(page), t)()

    /**
     * Cari label untuk kotak-kotak [spots]. Pencariannya boleh di thread latar; hasilnya fungsi yang memasangnya, untuk
     * dipanggil di thread utama.
     */
    fun names(spots: List<Pair<PdfForm.Field, PdfForm.Spot>>, t: Text): () -> Unit {
        val words = t.words.filterIsInstance<Word>(); val boxes = spots.map { it.second.box }
        val option = HashMap<PdfForm.Spot, String>(); val label = LinkedHashMap<PdfForm.Field, String>(); val hint = HashMap<PdfForm.Field, PdfForm.Hint>()
        for ((x, s) in spots) if (x.kind == PdfForm.Kind.RADIO) option[s] = s.option.ifEmpty { PdfForm.clean(near(words, s.box, true, boxes)) }
        for ((x, s) in spots) if (x !in label) {
            // keterangan kelompok radio sering berisi nama pilihan pertamanya; yang dicari pertanyaannya
            fun own(l: String) = x.kind == PdfForm.Kind.RADIO && x.spots.any { (option[it] ?: it.option) == l || it.on == l }
            val l = if (!x.real || x.label.isNotEmpty() && !own(x.label)) x.label
                else PdfForm.clean(near(words, s.box, x.kind == PdfForm.Kind.CHECK, boxes)).takeIf { it.isNotEmpty() && !own(it) } ?: PdfForm.nice(x.name)
            label[x] = l; hint[x] = hint(x, l)
        }
        return { for ((s, o) in option) s.option = o; for ((x, l) in label) { x.label = l; x.hint = hint.getValue(x) } }
    }

    /**
     * Isi tanggal [t] ke isian [x]. Isian hasil pengamatan yang tahunnya terpisah ("Cimahi, ……… 20……") dilengkapi dua-duanya.
     */
    fun date(form: PdfForm, x: PdfForm.Field, t: FormScript.Moment): Map<PdfForm.Field, String> {
        val f = x.format as? FormScript.Format.Date
        if (f != null) return mapOf(x to FormScript.print(t, f.pattern, form.local))
        val b = x.spots[0].box; val page = x.spots[0].page
        val year = if (x.real) null else form.page(page).firstOrNull { y -> !y.real && y.label == YEAR && y.spots[0].box.let { it[0] >= b[2] && it[0] - b[2] < 40f && abs(it[3] - b[3]) < 4f } }
        val wide = (b[2] - b[0]) / max(6f, x.ink.top.takeIf { it > 0f } ?: x.ink.size.takeIf { it > 0f } ?: 11f)
        if (year != null) return mapOf(x to FormScript.print(t, "d mmmm", form.local), year to FormScript.print(t, "yy", form.local))
        // isian sempit atau berkotak-kotak memakai angka, yang lapang memakai nama bulan
        val pattern = if (x.comb) (if (x.maxLen >= 8) "ddmmyyyy" else "ddmmyy") else if (x.real || wide < 8.5f) "dd/mm/yyyy" else "d mmmm yyyy"
        return mapOf(x to FormScript.print(t, pattern, form.local))
    }

    fun hint(x: PdfForm.Field, label: String = x.label): PdfForm.Hint {
        if (x.kind != PdfForm.Kind.TEXT && x.kind != PdfForm.Kind.COMBO) return PdfForm.Hint.PLAIN
        when (val f = x.format) { is FormScript.Format.Num -> return PdfForm.Hint.NUMBER; is FormScript.Format.Date -> return if (f.day) PdfForm.Hint.DATE else PdfForm.Hint.TIME; is FormScript.Format.Phone -> return PdfForm.Hint.PHONE; is FormScript.Format.Mask -> if (f.digits) return PdfForm.Hint.NUMBER; else -> {} }
        val s = " " + (label + " " + PdfForm.nice(x.name)).lowercase() + " "
        fun has(r: String) = Regex("(?<![a-z])($r)(?![a-z])").containsMatchIn(s)
        return when {
            x.multi -> PdfForm.Hint.LONG
            has("e-?mail|surel") -> PdfForm.Hint.EMAIL
            has("hp|wa|telp|tlp|telepon|telephone|phone|handphone|ponsel|mobile|fax|whatsapp") -> PdfForm.Hint.PHONE
            has("tanggal|tgl|date|dob") && !has("tempat|place|kota") -> PdfForm.Hint.DATE
            has("jam|pukul|waktu|time") && x.box().let { it[2] - it[0] < 130f } -> PdfForm.Hint.TIME
            has("nik|nip|nis|nisn|nim|nrp|npwp|ktp|kk|no\\.? ?rek\\w*|nomor rekening|kode pos|postcode|zip|umur|usia|age|jumlah|qty|quantity|harga|price|total|amount|berat|tinggi|rt|rw|tahun|year") && !has("kota|kabupaten|nama|alamat") -> PdfForm.Hint.NUMBER
            has("nama|name|ayah|ibu|wali") -> PdfForm.Hint.NAME
            else -> PdfForm.Hint.PLAIN
        }
    }

    private fun PdfForm.Field.box() = spots.first().box
}
