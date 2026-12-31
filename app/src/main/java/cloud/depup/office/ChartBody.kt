package cloud.depup.office

/**
 * Isi grafik yang dibuat atau diubah di editor: XML grafik Excel yang utuh, tidak pernah diubah di tempat (tiap suntingan
 * menghasilkan yang baru, jadi Urungkan cukup memasang yang lama). Rujukan selnya memakai letak dan nama lembar SEKARANG,
 * sedangkan grafik asli yang belum disentuh tetap memakai letak asalnya (lihat [SheetFeed]). Murni, tanpa Android.
 */
class ChartBody internal constructor(internal val xml: String, /** Bagian grafik di berkas asal yang relasinya ikut dipakai salinan ini. */ internal val from: String? = null) {
    private var made: ChartSpec? = null; private var tint: IntArray? = null

    /** Siap digambar; null = jenisnya tidak bisa digambar di sini. */
    @Synchronized internal fun spec(th: IntArray): ChartSpec? { if (tint !== th) { made = try { ChartSpec.read(XmlEl.parse(xml), th) } catch (_: java.io.IOException) { null }; tint = th }; return made }

    internal fun edit(f: (ChartDoc) -> Unit): ChartBody { val d = ChartDoc(XmlEl.parse(xml)); f(d); val x = d.root.toString(); return if (x == xml) this else ChartBody(x, from) }

    /** Semua rujukan selnya diubah [f] (rumus tanpa "="). */
    internal fun refs(f: (String) -> String): ChartBody {
        val root = XmlEl.parse(xml); var ch = false
        fun go(e: XmlEl) { for (x in e.els) { if (x.isRef()) { val v = x.text; if (v.isNotBlank()) f(v).let { if (it != v) { x.text = it; ch = true } } }; go(x) } }
        go(root); return if (ch) ChartBody(root.toString(), from) else this
    }

    override fun equals(other: Any?) = other is ChartBody && other.xml == xml && other.from == from
    override fun hashCode() = xml.hashCode()

    internal companion object {
        /** Unsur yang isinya rujukan sel (termasuk yang disimpan Excel di ekstensinya). */
        fun XmlEl.isRef() = local == "f" || local == "sqref" && name != "sqref"
        fun of(d: ChartDoc) = ChartBody(d.root.toString())

        /**
         * Grafik asli [root] menjadi yang bisa disunting: rujukannya digeser ke letak sekarang, dan nilai simpanan yang bisa
         * dibaca langsung dari selnya ([live]) dilepas. Nilainya ditulis lagi saat disimpan.
         */
        fun adopt(root: XmlEl, place: (String) -> String, live: (String) -> Boolean): ChartBody {
            fun go(e: XmlEl) {
                for (x in e.els) if (x.isRef()) x.text.takeIf { it.isNotBlank() }?.let { v -> val n = place(v); if (n != v) x.text = n }
                val f = e.child("f")?.text
                if (f != null && e.local in REFS && live(f)) e.kids.removeAll { it is XmlEl && it.local.endsWith("Cache") }
                for (x in e.els) go(x)
            }
            go(root); return ChartBody(root.toString())
        }
        val REFS = setOf("numRef", "strRef", "multiLvlStrRef")
    }
}

/** Satu seri menurut datanya: rujukan nama, label, dan nilainya. [x], [size] untuk grafik sebar dan gelembung. */
internal class ChartLine(val slot: Int, val v: String, val name: String? = null, val cat: Ref? = null, val x: Ref? = null, val size: String? = null) {
    class Ref(val f: String, val kind: Int) { override fun toString() = f }
    companion object { const val TEXT = 0; const val NUMBER = 1; const val LEVELS = 2 }
}

/**
 * Rentang data sebuah grafik. Serinya kolom ([across] = baris) nomor [use]; [heads] = baris (kolom) pertamanya nama seri;
 * [cats] = kolom (baris) labelnya, yang berurutan.
 */
internal data class ChartRange(val sheet: String, val area: CellRange, val across: Boolean, val heads: Boolean, val cats: IntRange?, val use: List<Int>) {
    private val first get() = if (across) area.left else area.top
    private val last get() = if (across) area.right else area.bottom
    /** Baris (kolom) pertama yang berisi data, sesudah nama serinya. */
    val start get() = first + if (heads) 1 else 0
    /** Semua kolom (baris) yang bisa menjadi seri. */
    val slots: List<Int> get() = (if (across) area.top..area.bottom else area.left..area.right).filter { cats == null || it !in cats }
    val points get() = last - start + 1
    /** Rentang nilai seri [k]. */
    fun cells(k: Int): CellRange = if (across) CellRange(k, start, k, last) else CellRange(start, k, last, k)
    fun head(k: Int): CellRange? = if (!heads) null else if (across) CellRange(k, first, k, first) else CellRange(first, k, first, k)
    val labels: CellRange? get() = cats?.let { if (across) CellRange(it.first, start, it.last, last) else CellRange(start, it.first, last, it.last) }

    fun ref(g: CellRange) = FormulaRefs.prefix(sheet) + abs(g.top, g.left) + if (g.isSingle) "" else ":" + abs(g.bottom, g.right)
    private fun abs(r: Int, c: Int) = "$" + CellRange.colName(c) + "$" + (r + 1)

    /** Seri untuk grafik berjenis [k]. [number] = label seri itu angka atau tanggal. */
    fun lines(k: ChartKind, number: Boolean): List<ChartLine> {
        val g = labels
        fun name(i: Int) = head(i)?.let { ref(it) }
        if (!k.xy) return use.map { ChartLine(it, ref(cells(it)), name(it), g?.let { l -> ChartLine.Ref(ref(l), if (cats!!.first != cats.last) ChartLine.LEVELS else if (number) ChartLine.NUMBER else ChartLine.TEXT) }) }
        // grafik sebar: sumbu mendatarnya label yang berupa angka, atau kolom angka yang pertama
        val own = g != null && number && cats!!.first == cats.last; val rest = if (own || use.size < 2) use else use.drop(1)
        val x = if (own) ChartLine.Ref(ref(g!!), ChartLine.NUMBER) else if (use.size < 2) null else ChartLine.Ref(ref(cells(use[0])), ChartLine.NUMBER)
        if (k != ChartKind.BUBBLE) return rest.map { ChartLine(it, ref(cells(it)), name(it), x = x) }
        return rest.chunked(2).map { ChartLine(it[0], ref(cells(it[0])), name(it[0]), x = x, size = it.getOrNull(1)?.let { s -> ref(cells(s)) }) }
    }

    companion object {
        /** Rentang yang disusun dari seri-seri [l]; null = datanya tidak membentuk satu kotak yang rapi. */
        fun of(l: List<ChartLine>): ChartRange? {
            val v = l.map { at(it.v) ?: return null }; if (v.isEmpty()) return null
            val sheet = v[0].first; val a = v[0].second; if (v.any { !it.first.equals(sheet, true) }) return null
            val across = a.rows == 1 && a.cols > 1 || a.isSingle && v.size > 1 && v.all { it.second.left == a.left }
            if (v.any { (_, g) -> if (across) g.rows != 1 || g.left != a.left || g.right != a.right else g.cols != 1 || g.top != a.top || g.bottom != a.bottom }) return null
            val from = if (across) a.left else a.top
            val names = l.map { s -> s.name?.let { at(it) ?: return null } }; val heads = names.all { it != null }
            if (heads) { if (names.indices.any { i -> val n = names[i]!!; !n.first.equals(sheet, true) || n.second != (if (across) CellRange(v[i].second.top, from - 1, v[i].second.top, from - 1) else CellRange(from - 1, v[i].second.left, from - 1, v[i].second.left)) }) return null }
            else if (names.any { it != null }) return null
            val cr = l.mapNotNull { (it.cat ?: it.x)?.f }.distinct(); if (cr.size > 1 || cr.isNotEmpty() && l.any { it.cat == null && it.x == null }) return null
            val c = cr.firstOrNull()?.let { at(it) ?: return null }
            if (c != null && (!c.first.equals(sheet, true) || (if (across) c.second.left != a.left || c.second.right != a.right else c.second.top != a.top || c.second.bottom != a.bottom))) return null
            val z = l.mapNotNull { it.size }.map { at(it) ?: return null }; if (z.any { !it.first.equals(sheet, true) }) return null
            val all = v.map { it.second } + listOfNotNull(c?.second) + z.map { it.second } + names.mapNotNull { it?.second }
            val box = CellRange(all.minOf { it.top }, all.minOf { it.left }, all.maxOf { it.bottom }, all.maxOf { it.right })
            fun lane(g: CellRange) = if (across) g.top else g.left
            return ChartRange(sheet, box, across, heads, c?.second?.let { if (across) it.top..it.bottom else it.left..it.right }, l.indices.flatMap { i -> listOf(lane(v[i].second)) + listOfNotNull(l[i].size?.let { s -> lane(at(s)!!.second) }) })
        }

        /** Satu rentang berawalan lembar → (nama lembar, rentang). */
        fun at(f: String): Pair<String, CellRange>? {
            var out: Pair<String, CellRange>? = null; var n = 0
            val rest = FormulaRefs.rewrite(f.trim().removePrefix("="), object : FormulaRefs.Visitor {
                override fun ref(p: FormulaRefs.Prefix?, a: FormulaRefs.Ref, b: FormulaRefs.Ref?): String { n++; if (p != null && !p.external && p.last == null && a.row >= 0 && a.col >= 0) out = p.sheet to CellRange(a.row, a.col, b?.row ?: a.row, b?.col ?: a.col).norm(); return "" }
            })
            return out.takeIf { n == 1 && rest.isBlank() }
        }
    }
}
