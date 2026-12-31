package cloud.depup.office

import kotlin.math.max

/**
 * Gambar, grafik, bentuk, dan objek lain yang melayang di atas sel (xl/drawings). Murni (tanpa Android).
 *
 * Letaknya mengikuti aturan Excel: [TWO_CELL] ikut bergeser & meregang bersama selnya, [ONE_CELL] ikut bergeser tapi
 * ukurannya tetap, [ABSOLUTE] diam di tempat. Jarak di dalam sel disimpan dalam EMU (1 px pada zoom 100% = 9525) supaya
 * objek yang tidak disentuh ditulis kembali persis sama.
 */
data class SheetObject(
    /** Bagian gambar ("xl/drawings/drawing1.xml") & urutan jangkarnya di sana. */
    val part: String, val index: Int,
    val kind: Int, val name: String, val alt: String,
    val mode: Int,
    val c0: Int, val dx0: Long, val r0: Int, val dy0: Long,
    val c1: Int, val dx1: Long, val r1: Int, val dy1: Long,
    /** Ukuran untuk [ONE_CELL]/[ABSOLUTE]; letak untuk [ABSOLUTE]. EMU. */
    val x: Long, val y: Long, val w: Long, val h: Long,
    /** Berkas gambar / bagian grafik di dalam paket; null = tidak ada. */
    val media: String?,
    /** Teks di dalam bentuk. */
    val text: String = "",
    /** Dihapus pengguna (dicatat, bukan dibuang dari daftar: yang tidak tercatat berarti tidak dikenal dan dibiarkan). */
    val gone: Boolean = false,
    /** Isi grafik yang dibuat atau diubah di editor; null = masih persis seperti di berkas asalnya. */
    val own: ChartBody? = null
) {
    /** Dibuat di editor, belum ada di berkas asalnya. */
    val made: Boolean get() = part == MADE
    /** Pengenal tetap objek ini di berkas asalnya. */
    val key: String = "$part#$index"

    /** Kotak objek pada satuan lembar ([SheetUnits], piksel Excel 100%): kiri, atas, kanan, bawah. */
    fun box(s: SheetData): DoubleArray {
        if (mode == ABSOLUTE) return doubleArrayOf(x / PX, y / PX, (x + w) / PX, (y + h) / PX)
        val l = s.colW.pos(c0) + minOf(dx0 / PX, s.colW.size(c0).toDouble()); val t = s.rowH.pos(r0) + minOf(dy0 / PX, s.rowH.size(r0).toDouble())
        if (mode == ONE_CELL) return doubleArrayOf(l, t, l + w / PX, t + h / PX)
        val r = s.colW.pos(c1) + minOf(dx1 / PX, s.colW.size(c1).toDouble()); val b = s.rowH.pos(r1) + minOf(dy1 / PX, s.rowH.size(r1).toDouble())
        return doubleArrayOf(l, t, max(l, r), max(t, b))
    }

    /** Objek yang sama dipasang pada kotak [l],[t],[r],[b] (satuan lembar). */
    fun placed(s: SheetData, l: Double, t: Double, r: Double, b: Double): SheetObject {
        val cw = Math.round((r - l) * PX).coerceAtLeast(0); val ch = Math.round((b - t) * PX).coerceAtLeast(0)
        val (a0, o0) = cellAt(s.colW, l); val (b0, p0) = cellAt(s.rowH, t); val (a1, o1) = cellAt(s.colW, r); val (b1, p1) = cellAt(s.rowH, b)
        return copy(c0 = a0, dx0 = o0, r0 = b0, dy0 = p0, c1 = a1, dx1 = o1, r1 = b1, dy1 = p1, x = Math.round(l * PX), y = Math.round(t * PX),
            w = if (mode == TWO_CELL) w else cw, h = if (mode == TWO_CELL) h else ch)
    }

    /**
     * [n] baris/kolom disisipkan (n > 0) atau dihapus (n < 0) di [at]; dipanggil sebelum ukuran baris/kolom digeser.
     * Objek yang seluruh selnya dihapus tidak ikut hilang (di Excel gepeng jadi garis): ukurannya dipertahankan.
     */
    fun shifted(s: SheetData, rows: Boolean, at: Int, n: Int): SheetObject {
        if (mode == ABSOLUTE || n == 0) return this
        val a = if (rows) r0 else c0; val b = if (rows) r1 else c1
        val da = if (rows) dy0 else dx0; val db = if (rows) dy1 else dx1
        val na: Int; var nda = da; var nb = b; var ndb = db; var out = this
        if (n > 0) {
            na = if (a >= at) a + n else a
            nb = if (b > at || (b == at && db > 0) || (b == at && a >= at)) b + n else b
        } else {
            val end = at - n
            na = if (a >= end) a + n else if (a >= at) { nda = 0; at } else a
            nb = if (b >= end) b + n else if (b >= at) { ndb = 0; at } else b
            if (mode == TWO_CELL && a >= at && (b < end || (b == end && db == 0L))) {
                // seluruh sel di bawahnya hilang: pertahankan ukuran, mulai dari tempat penghapusan
                val bx = box(s); val size = if (rows) bx[3] - bx[1] else bx[2] - bx[0]
                val axis = Axis((if (rows) s.rowH else s.colW).def).also { it.copyFrom(if (rows) s.rowH else s.colW); it.shift(at, n) }
                val (e, d) = cellAt(axis, axis.pos(at) + size)
                nb = e; ndb = d
            }
        }
        out = if (rows) out.copy(r0 = na, dy0 = nda, r1 = nb, dy1 = ndb) else out.copy(c0 = na, dx0 = nda, c1 = nb, dx1 = ndb)
        return out
    }

    companion object {
        const val PX = 9525.0
        const val IMAGE = 0; const val CHART = 1; const val SHAPE = 2; const val OTHER = 3
        const val TWO_CELL = 0; const val ONE_CELL = 1; const val ABSOLUTE = 2
        /** [part] objek yang dibuat di editor; [index]-nya nomor yang tidak pernah dipakai ulang selama berkasnya terbuka. */
        const val MADE = "+"

        /** Grafik baru berisi [body] di kotak [l],[t] seluas [w]×[h] (satuan lembar). */
        fun chart(s: SheetData, id: Int, name: String, body: ChartBody, l: Double, t: Double, w: Double = 480.0, h: Double = 288.0) =
            SheetObject(MADE, id, CHART, name, "", TWO_CELL, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null, own = body).placed(s, l, t, l + w, t + h)

        /** Posisi → (indeks, jarak EMU di dalamnya). */
        fun cellAt(a: Axis, p: Double): Pair<Int, Long> {
            val i = a.indexAt(p.coerceAtLeast(0.0))
            return i to Math.round((p.coerceAtLeast(0.0) - a.pos(i)) * PX).coerceAtLeast(0)
        }

        /** Jangkar di sebuah bagian gambar, urut dokumen (termasuk yang dibungkus AlternateContent). */
        internal fun anchors(root: XmlEl): List<Pair<XmlEl, XmlEl>> {
            val out = ArrayList<Pair<XmlEl, XmlEl>>()
            fun go(x: XmlEl) { for (k in x.els) when (k.local) { "twoCellAnchor", "oneCellAnchor", "absoluteAnchor" -> out.add(x to k); "AlternateContent", "Choice" -> go(k) } }
            go(root)
            return out
        }

        /** Baca objek dari bagian gambar [part]; [rel] = relasi id → jalur bagian (null = di luar berkas). */
        internal fun read(part: String, root: XmlEl, rel: (String) -> String?): List<SheetObject> = anchors(root).mapIndexed { i, (_, a) ->
            fun num(p: XmlEl?, n: String) = p?.child(n)?.text?.trim()?.toLongOrNull() ?: 0L
            val f = a.child("from"); val t = a.child("to"); val ext = a.child("ext"); val pos = a.child("pos")
            val pic = a.all("pic").firstOrNull(); val chart = a.all("chart").firstOrNull { it.name != "cx:chart" || it["id"] != null }
            val sp = a.all("sp").firstOrNull() ?: a.all("cxnSp").firstOrNull()
            // objek terluar menentukan jenis (grup berisi gambar = bentuk)
            val first = a.els.firstOrNull { it.local in setOf("pic", "graphicFrame", "sp", "cxnSp", "grpSp", "contentPart") }
                ?: a.child("AlternateContent")?.all("Choice")?.firstOrNull()?.els?.firstOrNull()
            val kind = when (first?.local) { "pic" -> IMAGE; "graphicFrame" -> if (chart != null) CHART else OTHER; "sp", "cxnSp", "grpSp" -> SHAPE; else -> if (chart != null) CHART else OTHER }
            val nv = first?.all("cNvPr")?.firstOrNull()
            val media = when (kind) { IMAGE -> pic?.all("blip")?.firstOrNull()?.get("r:embed")?.let(rel); CHART -> chart?.get("r:id")?.let(rel); else -> null }
            val mode = when {
                a.local == "oneCellAnchor" -> ONE_CELL; a.local == "absoluteAnchor" -> ABSOLUTE
                a["editAs"] == "oneCell" -> ONE_CELL; a["editAs"] == "absolute" -> ABSOLUTE; else -> TWO_CELL
            }
            SheetObject(part, i, kind, nv?.get("name").orEmpty(), nv?.get("descr") ?: nv?.get("title") ?: "", mode,
                num(f, "col").toInt(), num(f, "colOff"), num(f, "row").toInt(), num(f, "rowOff"), num(t, "col").toInt(), num(t, "colOff"), num(t, "row").toInt(), num(t, "rowOff"),
                pos?.get("x")?.toLongOrNull() ?: 0, pos?.get("y")?.toLongOrNull() ?: 0, ext?.get("cx")?.toLongOrNull() ?: 0, ext?.get("cy")?.toLongOrNull() ?: 0,
                media, if (kind == SHAPE) sp?.all("txBody")?.firstOrNull()?.all("p")?.joinToString("\n") { p -> p.all("t").joinToString("") { it.text } }.orEmpty() else "")
        }

        /** Ukuran/letak tetap untuk jangkar dua sel ber-editAs oneCell/absolute, dihitung dari ukuran sel saat dibuka. */
        fun measured(o: SheetObject, s: SheetData): SheetObject {
            if (o.mode == TWO_CELL || o.w > 0 || o.h > 0) return o
            val b = o.copy(mode = TWO_CELL).box(s)
            return o.copy(x = Math.round(b[0] * PX), y = Math.round(b[1] * PX), w = Math.round((b[2] - b[0]) * PX), h = Math.round((b[3] - b[1]) * PX))
        }
    }
}
