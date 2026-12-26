package cloud.depup.office

import kotlin.math.max
import kotlin.math.min

/**
 * Huruf baku PDF (Helvetica, Times, Courier; tegak/tebal/miring) yang dimiliki SEMUA pembaca PDF, jadi tidak perlu
 * ditanam. Di layar dipakai huruf bawaan Depup yang lebarnya sama persis (DpMetricSans/Serif/Mono), sehingga letak tiap
 * huruf saat mengetik = letaknya di PDF hasil simpan.
 */
class FormFont private constructor(val family: Int, val bold: Boolean, val italic: Boolean) {
    /** Nama di PDF. */
    val base: String get() = when (family) {
        1 -> if (bold && italic) "Times-BoldItalic" else if (bold) "Times-Bold" else if (italic) "Times-Italic" else "Times-Roman"
        else -> (if (family == 2) "Courier" else "Helvetica") + if (bold && italic) "-BoldOblique" else if (bold) "-Bold" else if (italic) "-Oblique" else ""
    }
    /** Berkas huruf bawaan aplikasi yang metriknya sama. */
    val asset: String get() = "fonts/DpMetric" + arrayOf("Sans", "Serif", "Mono")[family] + (if (bold && italic) "-BoldItalic" else if (bold) "-Bold" else if (italic) "-Italic" else "-Regular") + ".ttf"
    /** Tinggi di atas/bawah garis dasar dan tinggi huruf besar, per 1 pt. */
    val asc get() = when (family) { 1 -> 0.891f; 2 -> 0.833f; else -> 0.905f }
    val desc get() = when (family) { 1 -> 0.216f; 2 -> 0.300f; else -> 0.212f }
    val cap get() = when (family) { 1 -> 0.662f; 2 -> 0.571f; else -> 0.718f }
    private val wide: IntArray by lazy { if (family == 2) IntArray(224) { 600 } else table(if (family == 1) (if (bold && italic) SERIF_X else if (bold) SERIF_B else if (italic) SERIF_I else SERIF_R) else if (bold) SANS_B else SANS_R) }

    /** Lebar satu huruf per 1000; -1 = tidak ada di WinAnsi. */
    fun width(c: Char): Int { val k = code(c); return if (k < 32) -1 else wide[k - 32] }
    fun plain(s: String) = s.all { code(it) >= 32 }

    companion object {
        private val all = Array(12) { FormFont(it / 4, it and 1 != 0, it and 2 != 0) }
        val SANS = all[0]
        fun get(family: Int, bold: Boolean = false, italic: Boolean = false) = all[family.coerceIn(0, 2) * 4 + (if (bold) 1 else 0) + (if (italic) 2 else 0)]

        /** Huruf baku terdekat untuk nama huruf PDF ("ABCDEF+TimesNewRomanPS-BoldMT", "HeBo", "Cour"). */
        fun of(name: String): FormFont {
            val n = name.substringAfter('+').lowercase()
            val family = when {
                Regex("cour|mono|consol|typewriter|^co(bo|ob|bi)$").containsMatchIn(n) -> 2
                Regex("sans").containsMatchIn(n) -> 0
                Regex("times|roman|serif|georgia|garamond|cambria|palatino|bookman|century|minion|^ti(ro|bo|it|bi)$").containsMatchIn(n) -> 1
                else -> 0
            }
            return get(family, Regex("bold|black|heavy|semib|demi|(he|ti|co)(bo|bi)$").containsMatchIn(n), Regex("ital|obli|(he|ti|co)(it|bi|ob)$").containsMatchIn(n))
        }

        private const val HIGH = "\u20AC\u0000\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u0000\u017D\u0000\u0000\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u0000\u017E\u0178"
        /** Kode WinAnsi huruf [c]; -1 bila tidak ada. */
        fun code(c: Char): Int { val k = c.code; return if (k in 32..126 || k in 160..255) k else if (k < 160) -1 else HIGH.indexOf(c).let { if (it < 0) -1 else 128 + it } }

        private fun table(s: String): IntArray { val o = IntArray(224); var n = 0; for (p in s.split(',')) { val w = p.substringBefore('*').toInt(); repeat(p.substringAfter('*', "1").toInt()) { o[n++] = w } }; return o }
        private const val SANS_R = "278*2,355,556*2,889,667,191,333*2,389,584,278,333,278*2,556*10,278*2,584*3,556,1015,667*2,722*2,667,611,778,722,278,500,667,556,833,722,778,667,778,722,667,611,722,667,944,667*2,611,278*3,469,556,333,556*2,500,556*2,278,556*2,222*2,500,222,833,556*4,333,500,278,556,500,722,500*3,334,260,334,584,350,556,350,222,556,333,1000,556*2,333,1000,667,333,1000,350,611,350*2,222*2,333*2,350,556,1000,333,1000,500,333,944,350,500,667,278,333,556*4,260,556,333,737,370,556,584,333,737,333,400,584,333*3,556,537,278,333*2,365,556,834*3,611,667*6,1000,722,667*4,278*4,722*2,778*5,584,778,722*4,667*2,611,556*6,889,500,556*4,278*4,556*7,584,611,556*4,500,556,500"
        private const val SANS_B = "278,333,474,556*2,889,722,238,333*2,389,584,278,333,278*2,556*10,333*2,584*3,611,975,722*4,667,611,778,722,278,556,722,611,833,722,778,667,778,722,667,611,722,667,944,667*2,611,333,278,333,584,556,333,556,611,556,611,556,333,611*2,278*2,556,278,889,611*4,389,556,333,611,556,778,556*2,500,389,280,389,584,350,556,350,278,556,500,1000,556*2,333,1000,667,333,1000,350,611,350*2,278*2,500*2,350,556,1000,333,1000,556,333,944,350,500,667,278,333,556*4,280,556,333,737,370,556,584,333,737,333,400,584,333*3,611,556,278,333*2,365,556,834*3,611,722*6,1000,722,667*4,278*4,722*2,778*5,584,778,722*4,667*2,611,556*6,889,556*5,278*4,611*7,584,611*5,556,611,556"
        private const val SERIF_R = "250,333,408,500*2,833,778,180,333*2,500,564,250,333,250,278,500*10,278*2,564*3,444,921,722,667*2,722,611,556,722*2,333,389,722,611,889,722*2,556,722,667,556,611,722*2,944,722*2,611,333,278,333,469,500,333,444,500,444,500,444,333,500*2,278*2,500,278,778,500*4,333,389,278,500*2,722,500*2,444,480,200,480,541,350,500,350,333,500,444,1000,500*2,333,1000,556,333,889,350,611,350*2,333*2,444*2,350,500,1000,333,980,389,333,722,350,444,722,250,333,500*4,200,500,333,760,276,500,564,333,760,333,400,564,300*2,333,500,453,250,333,300,310,500,750*3,444,722*6,889,667,611*4,333*4,722*7,564,722*6,556,500,444*6,667,444*5,278*4,500*7,564,500*8"
        private const val SERIF_B = "250,333,555,500*2,1000,833,278,333*2,500,570,250,333,250,278,500*10,333*2,570*3,500,930,722,667,722*2,667,611,778*2,389,500,778,667,944,722,778,611,778,722,556,667,722*2,1000,722*2,667,333,278,333,581,500,333,500,556,444,556,444,333,500,556,278,333,556,278,833,556,500,556*2,444,389,333,556,500,722,500*2,444,394,220,394,520,350,500,350,333,500*2,1000,500*2,333,1000,556,333,1000,350,667,350*2,333*2,500*2,350,500,1000,333,1000,389,333,722,350,444,722,250,333,500*4,220,500,333,747,300,500,570,333,747,333,400,570,300*2,333,556,540,250,333,300,330,500,750*3,500,722*6,1000,722,667*4,389*4,722*2,778*5,570,778,722*5,611,556,500*6,722,444*5,278*4,500,556,500*5,570,500,556*4,500,556,500"
        private const val SERIF_I = "250,333,420,500*2,833,778,214,333*2,500,675,250,333,250,278,500*10,333*2,675*3,500,920,611*2,667,722,611*2,722*2,333,444,667,556,833,667,722,611,722,611,500,556,722,611,833,611,556*2,389,278,389,422,500,333,500*2,444,500,444,278,500*2,278*2,444,278,722,500*4,389*2,278,500,444,667,444*2,389,400,275,400,541,350,500,350,333,500,556,889,500*2,333,1000,500,333,944,350,556,350*2,333*2,556*2,350,500,889,333,980,389,333,667,350,389,556,250,389,500*4,275,500,333,760,276,500,675,333,760,333,400,675,300*2,333,500,523,250,333,300,310,500,750*3,500,611*6,889,667,611*4,333*4,722,667,722*5,675,722*5,556,611,500*7,667,444*5,278*4,500*7,675,500*5,444,500,444"
        private const val SERIF_X = "250,389,555,500*2,833,778,278,333*2,500,570,250,333,250,278,500*10,333*2,570*3,500,832,667*3,722,667*2,722,778,389,500,667,611,889,722*2,611,722,667,556,611,722,667,889,667,611*2,333,278,333,570,500,333,500*2,444,500,444,333,500,556,278*2,500,278,778,556,500*3,389*2,278,556,444,667,500,444,389,348,220,348,570,350,500,350,333,500*2,1000,500*2,333,1000,556,333,944,350,611,350*2,333*2,500*2,350,500,1000,333,1000,389,333,722,350,389,611,250,389,500*4,220,500,333,747,266,500,606,333,747,333,400,570,300*2,333,576,500,250,333,300*2,500,750*3,500,667*6,944,667*5,389*4,722*7,570,722*5,611*2,500*7,722,444*5,278*4,500,556,500*5,570,500,556*4,444,500,444"
    }
}

/** Alat gambar di lapisan Android untuk huruf di luar WinAnsi (Arab, Jawa, Mandarin, …): diukur & diubah jadi garis luar. */
interface FormPen {
    /** Lebar [s] per 1 pt. */
    fun width(s: String, face: FormFont): Float
    /** Garis luar [s] per 1 pt: poligon x,y berselang, y ke atas dari garis dasar. */
    fun outline(s: String, face: FormFont): List<FloatArray>
}

/**
 * Tata letak isian: di mana tiap baris/huruf jatuh dan sebesar apa. Dipakai bersama oleh layar ([FormView]) dan penulis
 * PDF ([FormSave]) sehingga yang terlihat saat mengisi = yang tersimpan. Semua ukuran pt, y ke bawah dari atas kotak.
 */
object FormLook {
    class Line(val text: String, val from: Int, val x: Float, val base: Float, val w: Float)
    /** [cell] > 0 = satu huruf per petak selebar itu. [pad] = jarak isi dari tepi kotak. */
    class Plan(val size: Float, val lead: Float, val lines: List<Line>, val cell: Float, val pad: Float)

    const val LEAD = 1.15f

    /** Lebar [s] pada ukuran 1 pt. */
    fun measure(s: String, face: FormFont, pen: FormPen?): Float {
        if (face.plain(s)) { var n = 0; for (c in s) n += face.width(c); return n / 1000f }
        return pen?.width(s, face) ?: s.sumOf { val w = face.width(it); if (w < 0) 600 else w } / 1000f
    }

    fun pad(s: PdfForm.Spot): Float = min(2f * max(1f, s.edgeW), max(0.5f, s.down * 0.14f))

    fun plan(x: PdfForm.Field, s: PdfForm.Spot, text: String, pen: FormPen?): Plan {
        val w = s.across; val h = s.down; val face = x.ink.face; val p = pad(s)
        if (x.comb) {
            val cell = w / x.maxLen
            val size = if (x.ink.size > 0f) x.ink.size else cap(x, min((h - 2 * p) / (face.cap + face.desc + 0.1f), cell * 1.35f)).coerceIn(4f, 40f)
            val t = text.take(x.maxLen); val skip = when (x.align) { 1 -> (x.maxLen - t.length) / 2; 2 -> x.maxLen - t.length; else -> 0 }
            val y = base(h, size, face, p, x.lift)
            return Plan(size, size * LEAD, t.mapIndexed { i, c -> val cw = measure(c.toString(), face, pen) * size; Line(c.toString(), i, (skip + i + 0.5f) * cell - cw / 2, y, cw) }, cell, p)
        }
        val room = max(1f, w - 2 * p)
        if (!x.multi) {
            val t = if (text.indexOf('\n') >= 0) text.replace('\n', ' ') else text
            val one = measure(t, face, pen)
            val size = if (x.ink.size > 0f) x.ink.size else {
                val tall = (h - 2 * max(0.5f, s.edgeW)) / (face.cap + 2 * face.desc)
                cap(x, min(tall, if (one > 0f) room / one else tall)).coerceIn(4f, 144f)
            }
            val cw = one * size
            return Plan(size, size * LEAD, listOf(Line(t, 0, p + slack(x.align, room - cw), base(h, size, face, p, x.lift), cw)), 0f, p)
        }
        var size = if (x.ink.size > 0f) x.ink.size else cap(x, 12f)
        var l = wrap(text, face, size, room, pen)
        if (x.ink.size <= 0f) while (size > 4f && l.size * size * LEAD > h - 2 * p + size * 0.1f) { size -= 0.5f; l = wrap(text, face, size, room, pen) }
        val lead = size * LEAD; val first = p + size * (face.asc - 0.04f)
        return Plan(size, lead, l.mapIndexed { i, r -> val t = text.substring(r[0], r[1]).trimEnd(); val cw = measure(t, face, pen) * size; Line(t, r[0], p + slack(x.align, room - cw), first + i * lead, cw) }, 0f, p)
    }

    private fun cap(x: PdfForm.Field, v: Float) = if (x.ink.top > 0f) min(v, x.ink.top) else v
    private fun slack(align: Int, free: Float) = when (align) { 1 -> max(0f, free / 2); 2 -> max(0f, free); else -> 0f }

    /** Garis dasar isian satu baris: huruf besar di tengah kotak, ekor huruf (g, y) tetap muat bila bisa. */
    private fun base(h: Float, size: Float, face: FormFont, p: Float, lift: Float): Float {
        if (lift > 0f) return h - lift
        val mid = (h + face.cap * size) / 2
        return min(mid, max(h - p / 2 - face.desc * size, (h + face.cap * size) / 2 - face.desc * size * 0.6f))
    }

    /** Pemenggalan baris di spasi; kata yang lebih lebar dari kotak dipotong. Hasil: [awal, akhir) tiap baris. */
    fun wrap(text: String, face: FormFont, size: Float, room: Float, pen: FormPen?): List<IntArray> {
        val out = ArrayList<IntArray>(); var a = 0; val simple = face.plain(text.replace("\n", ""))
        fun w(from: Int, to: Int) = if (simple) { var n = 0; for (i in from until to) n += face.width(text[i]); n * size / 1000f } else measure(text.substring(from, to), face, pen) * size
        while (true) {
            val nl = text.indexOf('\n', a).let { if (it < 0) text.length else it }
            var s = a
            while (true) {
                var e = s; var cut = -1; var acc = 0f
                while (e < nl) {
                    if (text[e] == ' ') cut = e + 1
                    acc = if (simple) acc + face.width(text[e]) * size / 1000f else w(s, e + 1)
                    if (acc > room + 0.01f && text[e] != ' ' && e > s) break
                    e++
                }
                if (e >= nl) { out.add(intArrayOf(s, nl)); break }
                val to = if (cut > s) cut else e
                out.add(intArrayOf(s, to)); s = to
            }
            if (nl >= text.length) return out
            a = nl + 1
        }
    }

    // ------------------------------------------------------------------ tanda

    /** Bentuk tanda dalam kotak satuan (y ke bawah). [width] > 0 = goresan setebal itu, 0 = bidang terisi. */
    class Art(val lines: List<FloatArray>, val width: Float)
    private val CHECK = Art(listOf(floatArrayOf(0.20f, 0.54f, 0.41f, 0.75f, 0.81f, 0.27f)), 0.12f)
    private val CROSS = Art(listOf(floatArrayOf(0.25f, 0.25f, 0.75f, 0.75f), floatArrayOf(0.75f, 0.25f, 0.25f, 0.75f)), 0.115f)
    private val DOT = Art(listOf(round(0.27f)), 0f)
    private val DIAMOND = Art(listOf(floatArrayOf(0.5f, 0.2f, 0.8f, 0.5f, 0.5f, 0.8f, 0.2f, 0.5f, 0.5f, 0.2f)), 0f)
    private val SQUARE = Art(listOf(floatArrayOf(0.26f, 0.26f, 0.74f, 0.26f, 0.74f, 0.74f, 0.26f, 0.74f, 0.26f, 0.26f)), 0f)
    private val STAR = Art(listOf(FloatArray(22) { i -> val k = i / 2 % 10; val r = if (k % 2 == 0) 0.36f else 0.145f; val a = Math.PI * k / 5 - Math.PI / 2; (0.5 + r * if (i % 2 == 0) Math.cos(a) else Math.sin(a)).toFloat() }), 0f)
    private val STRIKE = Art(listOf(floatArrayOf(0f, 0.5f, 1f, 0.5f)), 0f)
    private val RING = Art(listOf(round(0.47f)), 0.05f)
    private fun round(r: Float) = FloatArray(2 * 49) { i -> val a = 2 * Math.PI * (i / 2) / 48; (0.5 + r * if (i % 2 == 0) Math.cos(a) else Math.sin(a)).toFloat() }
    /** Tepi bentuk [k] di dalam kotak satuannya, termasuk tebal goresan: kiri, atas, kanan, bawah. */
    fun span(k: Char): FloatArray {
        val a = art(k); val z = a.width / 2; val o = floatArrayOf(1f, 1f, 0f, 0f)
        for (l in a.lines) for (i in l.indices) { val j = i % 2; o[j] = min(o[j], l[i] - z); o[j + 2] = max(o[j + 2], l[i] + z) }
        return o
    }

    /** Kotak tinta huruf ZapfDingbats (per seribu ukuran huruf: kiri, bawah, kanan, atas), dari metrik baku Adobe. */
    private val INK = mapOf('3' to intArrayOf(34, -13, 721, 705), '4' to intArrayOf(36, -14, 811, 705), '5' to intArrayOf(35, 0, 727, 692), '6' to intArrayOf(35, 0, 727, 692), '7' to intArrayOf(-1, -68, 571, 661),
        '8' to intArrayOf(36, -13, 642, 705), 'H' to intArrayOf(35, -14, 782, 705), 'l' to intArrayOf(35, -14, 757, 705), 'n' to intArrayOf(35, 0, 726, 692), 'u' to intArrayOf(35, -14, 754, 705))
    private const val DINGS = "\u2713\u2714\u2715\u2716\u2717\u2718\u25CF\u25A0\u25C6\u2605"; private const val KINDS = "345678lnuH"

    /** Tanda yang tergambar: [kind] bentuknya, [box] letaknya, [color] warnanya. */
    class Stamp(val kind: Char, val box: FloatArray, val color: Int)

    /**
     * Cari tanda di gambar "terpilih" [on]: apa pun yang tidak ada di gambar "kosong" [off]. [w]×[h] = kotak gambarnya,
     * [hint] = bentuk menurut /MK. null = tidak dikenali (layar memakai ukuran bakunya sendiri).
     */
    fun stamp(on: PdfLayout.PageOut, off: PdfLayout.PageOut?, w: Float, h: Float, hint: Char?): Stamp? {
        val g = on.glyphs.firstOrNull { a -> !a.invisible && a.text.isNotBlank() && off?.glyphs?.none { it.text == a.text && Math.abs(it.x - a.x) < 0.5f && Math.abs(it.y - a.y) < 0.5f } != false }
        if (g != null) {
            // tanpa tabel Unicode, huruf Dingbats terbaca sebagai kodenya sendiri ("4" = centang)
            val i = DINGS.indexOf(g.text).takeIf { it >= 0 } ?: if (g.font.family == "Wingdings") when (g.text) { "\u00FC" -> 1; "\u00FB" -> 5; else -> KINDS.indexOf(g.text) } else -1; val z = g.size / 1000f
            if (i >= 0) { val k = KINDS[i]; val b = INK.getValue(k); return Stamp(k, floatArrayOf(g.x + b[0] * z, g.y + b[1] * z, g.x + b[2] * z, g.y + b[3] * z), g.color) }
            val k = when (g.text) { "X", "x", "\u00D7" -> '8'; "\u2022" -> 'l'; "V", "v", "\u221A" -> '4'; else -> return null }
            return Stamp(k, floatArrayOf(g.x, g.y, g.x + g.w, g.y + 0.7f * g.size), g.color)
        }
        val l = on.shapes.filter { a ->
            val b = a.bbox; val frame = b[2] - b[0] > w * 0.8f && b[3] - b[1] > h * 0.8f && (a.isRect || a.fill == PdfLayout.NONE && a.closed.any { it } || a.subs.size == 1 && a.subs[0].size > 16 && a.closed.any { it })
            if (off == null) !frame else off.shapes.none { o -> o.fill == PdfLayout.NONE == (a.fill == PdfLayout.NONE) && o.stroke == PdfLayout.NONE == (a.stroke == PdfLayout.NONE) && (0..3).all { Math.abs(o.bbox[it] - b[it]) < 0.5f } }
        }
        if (l.isEmpty()) return null
        fun edge(a: PdfLayout.Shape) = if (a.stroke != PdfLayout.NONE) a.lineW / 2 else 0f
        val b = floatArrayOf(l.minOf { it.bbox[0] - edge(it) }, l.minOf { it.bbox[1] - edge(it) }, l.maxOf { it.bbox[2] + edge(it) }, l.maxOf { it.bbox[3] + edge(it) })
        val bw = b[2] - b[0]; val bh = b[3] - b[1]; if (bw < 0.4f || bh < 0.4f) return null
        val first = l.last(); val c = if (first.fill != PdfLayout.NONE) first.fill else first.stroke
        val even = Math.abs(bw - bh) < 0.12f * max(bw, bh); val pts = l.sumOf { s -> s.subs.sumOf { it.size / 2 } }
        val k = hint ?: if (l.all { it.isRect }) 'n' else if (even && l.size == 1 && first.fill != PdfLayout.NONE && pts > 12) 'l' else if (even && l.sumOf { it.subs.size } == 2 && pts == 4) '8' else '4'
        return Stamp(k, b, c)
    }

    /** Huruf ZapfDingbats: '3' '4' centang, '5'–'8' silang, 'l' bulat, 'u' wajik, 'n' kotak, 'H' bintang; '-' coret, 'o' lingkari. */
    fun art(k: Char): Art = when (k) { '5', '6', '7', '8' -> CROSS; 'l' -> DOT; 'u' -> DIAMOND; 'n' -> SQUARE; 'H' -> STAR; '-' -> STRIKE; 'o' -> RING; else -> CHECK }
}
