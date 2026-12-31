package cloud.depup.office

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Isi bidang: satu warna, atau gradasi ([at] = letak 0..1, [colors] = warnanya, [angle] = derajat searah jarum jam). */
internal class Ink(val argb: Int, val at: FloatArray? = null, val colors: IntArray? = null, val angle: Double = 0.0, val radial: Boolean = false) {
    val none get() = colors == null && (argb ushr 24) == 0
    companion object { val NONE = Ink(0); fun of(rgb: Int) = Ink(rgb or (0xFF shl 24)) }
}

/** Garis. [width] dalam piksel Excel; [dash] = kelipatan tebal garis (isi, jeda, …). */
internal class Pen(val argb: Int, val width: Double, val dash: DoubleArray? = null, val round: Boolean = false, val head: Boolean = false, val tail: Boolean = false) {
    val none get() = (argb ushr 24) == 0
    companion object { val NONE = Pen(0, 0.0) }
}

/** Ukuran teks — Android memakai Paint, uji JVM memakai font yang sama lewat AWT. */
internal fun interface TextMeter { fun width(s: String, size: Double, bold: Boolean, italic: Boolean, font: String): Double }

/** Garis luar bidang (perintah + titik). */
internal class Outline {
    private var cmd = ByteArray(16); private var pt = DoubleArray(48); private var n = 0; private var p = 0
    val size get() = n
    private fun add(c: Byte, vararg v: Double): Outline {
        if (n == cmd.size) cmd = cmd.copyOf(n * 2)
        if (p + v.size > pt.size) pt = pt.copyOf(max(pt.size * 2, p + v.size))
        cmd[n++] = c; for (x in v) pt[p++] = x
        return this
    }
    fun move(x: Double, y: Double) = add(MOVE, x, y)
    fun line(x: Double, y: Double) = add(LINE, x, y)
    fun cubic(x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double) = add(CUBIC, x1, y1, x2, y2, x, y)
    fun close() = add(CLOSE)

    fun rect(l: Double, t: Double, r: Double, b: Double) = move(l, t).line(r, t).line(r, b).line(l, b).close()
    fun oval(l: Double, t: Double, r: Double, b: Double) = arc((l + r) / 2, (t + b) / 2, (r - l) / 2, (b - t) / 2, 0.0, 360.0).close()
    fun round(l: Double, t: Double, r: Double, b: Double, rad0: Double): Outline {
        val q = min(rad0, min(r - l, b - t) / 2); if (q <= 0.01) return rect(l, t, r, b)
        val k = q * (1 - KAPPA)
        return move(l + q, t).line(r - q, t).cubic(r - k, t, r, t + k, r, t + q).line(r, b - q).cubic(r, b - k, r - k, b, r - q, b)
            .line(l + q, b).cubic(l + k, b, l, b - k, l, b - q).line(l, t + q).cubic(l, t + k, l + k, t, l + q, t).close()
    }
    /** Busur elips mulai [from]° (0 = kanan, searah jarum jam) sepanjang [sweep]°; [join] = sambung dari titik sebelumnya. */
    fun arc(cx: Double, cy: Double, rx: Double, ry: Double, from: Double, sweep: Double, join: Boolean = false): Outline {
        val steps = max(1, Math.ceil(abs(sweep) / 90.0 - 1e-9).toInt()); val d = sweep / steps * PI / 180; var a = from * PI / 180
        val k = 4.0 / 3.0 * Math.tan(d / 4)
        val x0 = cx + rx * cos(a); val y0 = cy + ry * sin(a); if (join) line(x0, y0) else move(x0, y0)
        repeat(steps) {
            val b = a + d
            cubic(cx + rx * (cos(a) - k * sin(a)), cy + ry * (sin(a) + k * cos(a)), cx + rx * (cos(b) + k * sin(b)), cy + ry * (sin(b) - k * cos(b)), cx + rx * cos(b), cy + ry * sin(b))
            a = b
        }
        return this
    }

    inline fun each(move: (Double, Double) -> Unit, line: (Double, Double) -> Unit, cubic: (Double, Double, Double, Double, Double, Double) -> Unit, close: () -> Unit) {
        var k = 0
        for (i in 0 until count()) when (code(i)) {
            MOVE -> { move(at(k), at(k + 1)); k += 2 }
            LINE -> { line(at(k), at(k + 1)); k += 2 }
            CUBIC -> { cubic(at(k), at(k + 1), at(k + 2), at(k + 3), at(k + 4), at(k + 5)); k += 6 }
            else -> close()
        }
    }
    fun count() = n
    fun code(i: Int) = cmd[i]
    fun at(i: Int) = pt[i]

    companion object { const val MOVE: Byte = 0; const val LINE: Byte = 1; const val CUBIC: Byte = 2; const val CLOSE: Byte = 3; const val KAPPA = 0.5522847498 }
}

/**
 * Gambar vektor murni (tanpa Android): hasil tata letak grafik ([ChartScene]) & bentuk Excel ([SheetShape]). Digambar ke
 * layar oleh ScenePaint dan ke pratinjau HTML lewat [svg], jadi keduanya selalu sama. Satuan: piksel Excel 100%.
 */
internal class Scene(val w: Double, val h: Double) {
    sealed class Op
    class Area(val path: Outline, val fill: Ink?, val line: Pen?) : Op() { /** Path Android yang sudah jadi. */ @JvmField var cache: Any? = null; @JvmField var shader: Any? = null }
    /** [y] = garis dasar huruf; [align]: 0 kiri, 1 tengah, 2 kanan terhadap [x]; [turn] = derajat searah jarum jam di titik itu. */
    class Text(val s: String, val x: Double, val y: Double, val size: Double, val argb: Int, val bold: Boolean, val italic: Boolean, val font: String, val align: Int, val turn: Double = 0.0, val underline: Boolean = false, val strike: Boolean = false) : Op()
    class Clip(val l: Double, val t: Double, val r: Double, val b: Double) : Op()
    /** Mulai kelompok yang diputar [deg]° di titik ([cx],[cy]) dan/atau dibalik. */
    class Turn(val deg: Double, val cx: Double, val cy: Double, val flipX: Boolean = false, val flipY: Boolean = false) : Op()
    /** Gambar dari paket ([media]) dengan potongan ([cut] = kiri, atas, kanan, bawah 0..1). */
    class Picture(val media: String, val l: Double, val t: Double, val r: Double, val b: Double, val cut: DoubleArray? = null, val mask: Outline? = null, val alpha: Double = 1.0) : Op() { @JvmField var cache: Any? = null }
    object Pop : Op()

    val ops = ArrayList<Op>()
    /** Titik data yang bisa disentuh. */
    val spots = ArrayList<Spot>()
    class Spot(val series: Int, val point: Int, val l: Double, val t: Double, val r: Double, val b: Double) {
        fun far(x: Double, y: Double): Double { val dx = max(0.0, max(l - x, x - r)); val dy = max(0.0, max(t - y, y - b)); return sqrt(dx * dx + dy * dy) }
    }

    /** Bagian grafik selain datanya yang bisa disentuh: judul, legenda, dan sumbu. */
    val zones = ArrayList<Zone>()
    class Zone(val kind: Int, val l: Double, val t: Double, val r: Double, val b: Double)

    fun area(p: Outline, fill: Ink?, line: Pen? = null) { val f = fill?.takeUnless { it.none }; val s = line?.takeUnless { it.none }; if (f != null || s != null) ops.add(Area(p, f, s)) }
    fun line(x1: Double, y1: Double, x2: Double, y2: Double, pen: Pen?) { if (pen != null && !pen.none) ops.add(Area(Outline().move(x1, y1).line(x2, y2), null, pen)) }
    inline fun clip(l: Double, t: Double, r: Double, b: Double, body: () -> Unit) { ops.add(Clip(l, t, r, b)); body(); ops.add(Pop) }

    /** SVG mandiri; [src] = alamat berkas gambar di dalam paket. */
    fun svg(id: String, src: (Picture) -> String? = { null }): String {
        val sb = StringBuilder(4096); var k = 0
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").n(w).append(' ').n(h).append("\" width=\"100%\" height=\"100%\" preserveAspectRatio=\"none\">")
        for (o in ops) when (o) {
            is Area -> {
                val g = o.fill?.colors?.let { "$id${k++}" }
                if (g != null) grad(sb, g, o.fill)
                sb.append("<path d=\"").append(d(o.path)).append('"')
                if (o.fill == null) sb.append(" fill=\"none\"") else if (g != null) sb.append(" fill=\"url(#").append(g).append(")\"") else paint(sb, "fill", o.fill.argb)
                o.line?.let { p ->
                    paint(sb, "stroke", p.argb); sb.append(" stroke-width=\"").n(p.width).append('"')
                    if (p.round) sb.append(" stroke-linecap=\"round\" stroke-linejoin=\"round\"")
                    p.dash?.let { v -> sb.append(" stroke-dasharray=\"").append(v.joinToString(" ") { num(it * max(1.0, p.width)) }).append('"') }
                }
                sb.append("/>")
            }
            is Text -> {
                sb.append("<text x=\"").n(o.x).append("\" y=\"").n(o.y).append("\" font-size=\"").n(o.size).append("\" font-family=\"").append(OxUtil.esc(OxUtil.fontStack(o.font)).replace("\"", "'")).append('"')
                paint(sb, "fill", o.argb)
                if (o.bold) sb.append(" font-weight=\"700\""); if (o.italic) sb.append(" font-style=\"italic\"")
                if (o.underline || o.strike) sb.append(" text-decoration=\"").append(listOfNotNull("underline".takeIf { o.underline }, "line-through".takeIf { o.strike }).joinToString(" ")).append('"')
                if (o.align > 0) sb.append(" text-anchor=\"").append(if (o.align == 1) "middle" else "end").append('"')
                if (o.s.startsWith(" ") || o.s.endsWith(" ")) sb.append(" xml:space=\"preserve\"")
                if (o.turn != 0.0) sb.append(" transform=\"rotate(").n(o.turn).append(' ').n(o.x).append(' ').n(o.y).append(")\"")
                sb.append(">").append(OxUtil.esc(o.s)).append("</text>")
            }
            is Clip -> { val c = "$id${k++}"; sb.append("<clipPath id=\"").append(c).append("\"><rect x=\"").n(o.l).append("\" y=\"").n(o.t).append("\" width=\"").n(max(0.0, o.r - o.l)).append("\" height=\"").n(max(0.0, o.b - o.t)).append("\"/></clipPath><g clip-path=\"url(#").append(c).append(")\">") }
            is Turn -> {
                sb.append("<g transform=\"translate(").n(o.cx).append(' ').n(o.cy).append(") rotate(").n(o.deg).append(") scale(").append(if (o.flipX) "-1" else "1").append(' ').append(if (o.flipY) "-1" else "1").append(") translate(").n(-o.cx).append(' ').n(-o.cy).append(")\">")
            }
            is Picture -> src(o)?.let { u ->
                val c = o.cut; val iw = (o.r - o.l) / (if (c == null) 1.0 else max(0.001, 1 - c[0] - c[2])); val ih = (o.b - o.t) / (if (c == null) 1.0 else max(0.001, 1 - c[1] - c[3]))
                val m = "$id${k++}"
                sb.append("<clipPath id=\"").append(m).append("\">")
                if (o.mask != null) sb.append("<path d=\"").append(d(o.mask)).append("\"/>") else sb.append("<rect x=\"").n(o.l).append("\" y=\"").n(o.t).append("\" width=\"").n(o.r - o.l).append("\" height=\"").n(o.b - o.t).append("\"/>")
                sb.append("</clipPath><g clip-path=\"url(#").append(m).append(")\"><image href=\"").append(OxUtil.esc(u)).append("\" preserveAspectRatio=\"none\" x=\"").n(o.l - (c?.get(0) ?: 0.0) * iw).append("\" y=\"").n(o.t - (c?.get(1) ?: 0.0) * ih)
                    .append("\" width=\"").n(iw).append("\" height=\"").n(ih).append('"')
                if (o.alpha < 1) sb.append(" opacity=\"").n(o.alpha).append('"')
                sb.append("/></g>")
            }
            Pop -> sb.append("</g>")
        }
        return sb.append("</svg>").toString()
    }

    private fun grad(sb: StringBuilder, id: String, f: Ink) {
        if (f.radial) sb.append("<radialGradient id=\"").append(id).append("\">")
        else {
            // arah gradasi menutupi seluruh kotak, seperti Excel
            val a = f.angle * PI / 180; val dx = cos(a); val dy = sin(a); val len = (abs(dx) + abs(dy)) / 2
            sb.append("<linearGradient id=\"").append(id).append("\" x1=\"").n(0.5 - dx * len).append("\" y1=\"").n(0.5 - dy * len).append("\" x2=\"").n(0.5 + dx * len).append("\" y2=\"").n(0.5 + dy * len).append("\">")
        }
        for (i in f.colors!!.indices) { sb.append("<stop offset=\"").n(f.at!![i].toDouble()).append('"'); paint(sb, "stop", f.colors[i], "stop-color"); sb.append("/>") }
        sb.append(if (f.radial) "</radialGradient>" else "</linearGradient>")
    }

    private fun paint(sb: StringBuilder, kind: String, argb: Int, attr: String = kind) {
        sb.append(' ').append(attr).append("=\"").append(OxUtil.hex(argb)).append('"')
        val a = argb ushr 24; if (a < 255) sb.append(' ').append(kind).append("-opacity=\"").n(a / 255.0).append('"')
    }

    companion object {
        /** Bagian grafik yang bisa disentuh ([Zone.kind]). */
        const val TITLE = -1; const val LEGEND = -2; const val VALUES = -3; const val CATS = -4; const val PLOT = -5
        internal fun num(v: Double): String { if (v.isNaN() || v.isInfinite()) return "0"; val r = Math.round(v * 100) / 100.0; return if (r == Math.rint(r) && abs(r) < 1e9) r.toLong().toString() else r.toString() }
        private fun StringBuilder.n(v: Double): StringBuilder = append(num(v))
        fun d(p: Outline): String {
            val sb = StringBuilder()
            p.each({ x, y -> sb.append('M').n(x).append(' ').n(y) }, { x, y -> sb.append('L').n(x).append(' ').n(y) },
                { a, b, c, e, x, y -> sb.append('C').n(a).append(' ').n(b).append(' ').n(c).append(' ').n(e).append(' ').n(x).append(' ').n(y) }, { sb.append('Z') })
            return sb.toString()
        }
    }
}

/** Warna, isi, garis, dan huruf DrawingML (`a:…`) → [Ink], [Pen]. [th] = warna tema urutan Excel (lt1, dk1, lt2, dk2, aksen 1–6, tautan). */
internal object Dml {
    const val PX = 9525.0
    fun hex(s: String?): Int? = s?.takeIf { it.length == 6 }?.toIntOrNull(16)

    /** Warna pada wadah (`solidFill`, `gs`, `fillRef`, …) → ARGB; null = tidak disebut. [ph] = warna yang diwariskan gaya. */
    fun color(box: XmlEl?, th: IntArray, ph: Int? = null): Int? {
        val e = box?.els?.firstOrNull { it.local.endsWith("Clr") } ?: return null
        fun pct(n: String) = (e.int(n) ?: 0) / 100000.0
        var rgb = when (e.local) {
            "srgbClr" -> hex(e["val"]); "sysClr" -> hex(e["lastClr"]) ?: if (e["val"] == "window") 0xFFFFFF else 0
            "schemeClr" -> if (e["val"] == "phClr") ph?.and(0xFFFFFF) else th.getOrNull(SCHEME.indexOf(e["val"]).let { if (it >= 12) it - 12 else it })
            "prstClr" -> NAMED[e["val"]?.lowercase()]
            "scrgbClr" -> { fun c(n: String): Int { val l = pct(n).coerceIn(0.0, 1.0); return (255 * (if (l <= 0.0031308) l * 12.92 else 1.055 * Math.pow(l, 1 / 2.4) - 0.055) + 0.5).toInt() }; (c("r") shl 16) or (c("g") shl 8) or c("b") }
            else -> null
        } ?: return null
        var alpha = 1.0
        for (m in e.els) {
            val v = (m.int("val") ?: 0) / 100000.0
            when (m.local) {
                "alpha" -> alpha = v; "lumMod" -> rgb = OxUtil.lum(rgb, v.toFloat(), 0f); "lumOff" -> rgb = OxUtil.lum(rgb, 1f, v.toFloat())
                "tint" -> rgb = OxUtil.mixLinear(rgb, 0xFFFFFF, (1 - v).toFloat()); "shade" -> rgb = OxUtil.mixLinear(rgb, 0, (1 - v).toFloat())
                "satMod" -> rgb = sat(rgb, v); "gray" -> { val g = ((rgb shr 16 and 255) * 30 + (rgb shr 8 and 255) * 59 + (rgb and 255) * 11) / 100; rgb = (g shl 16) or (g shl 8) or g }
            }
        }
        return (Math.round(alpha.coerceIn(0.0, 1.0) * 255).toInt() shl 24) or (rgb and 0xFFFFFF)
    }

    private fun sat(rgb: Int, k: Double): Int {
        val r = rgb shr 16 and 255; val g = rgb shr 8 and 255; val b = rgb and 255; val mid = (max(r, max(g, b)) + min(r, min(g, b))) / 2.0
        val lim = max(max(r, max(g, b)) - mid, 1e-6); val room = min(255 - mid, mid); val f = min(k, room / lim)
        fun c(v: Int) = Math.round(mid + (v - mid) * f).toInt().coerceIn(0, 255)
        return (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    /** Isi di `spPr` / `rPr`; null = tidak disebut, [Ink.NONE] = tanpa isi. */
    fun ink(pr: XmlEl?, th: IntArray, ph: Int? = null): Ink? {
        for (f in pr?.els ?: return null) when (f.local) {
            "noFill" -> return Ink.NONE
            "solidFill" -> return Ink(color(f, th, ph) ?: return null)
            "gradFill" -> {
                val gs = f.child("gsLst")?.els.orEmpty().mapNotNull { g -> color(g, th, ph)?.let { c -> (g.int("pos") ?: 0) / 100000f to c } }.sortedBy { it.first }
                if (gs.isEmpty()) return null
                if (gs.size == 1) return Ink(gs[0].second)
                return Ink(gs[gs.size / 2].second, FloatArray(gs.size) { gs[it].first }, IntArray(gs.size) { gs[it].second }, (f.child("lin")?.int("ang") ?: 0) / 60000.0, f.child("path") != null)
            }
            "pattFill" -> { val a = color(f.child("fgClr"), th, ph) ?: return null; val b = color(f.child("bgClr"), th, ph) ?: a; return Ink((0xFF shl 24) or OxUtil.mix(b and 0xFFFFFF, a and 0xFFFFFF, 0.4f)) }
        }
        return null
    }

    /** Garis `a:ln`; null = tidak disebut. [def] = warna bila hanya tebalnya yang disebut. */
    fun pen(ln: XmlEl?, th: IntArray, ph: Int? = null, def: Int? = null, wide: Double = 0.75): Pen? {
        if (ln == null) return null
        val ink = ink(ln, th, ph); if (ink === Ink.NONE) return Pen.NONE
        val c = ink?.argb ?: def ?: return null
        val w = (ln["w"]?.toDoubleOrNull()?.div(PX)) ?: wide
        val dash = when (ln.child("prstDash")?.get("val")) {
            "dash" -> doubleArrayOf(4.0, 3.0); "sysDash" -> doubleArrayOf(3.0, 1.0); "dot" -> doubleArrayOf(1.0, 3.0); "sysDot" -> doubleArrayOf(1.0, 1.0); "lgDash" -> doubleArrayOf(8.0, 3.0)
            "dashDot" -> doubleArrayOf(4.0, 3.0, 1.0, 3.0); "sysDashDot" -> doubleArrayOf(3.0, 1.0, 1.0, 1.0); "lgDashDot" -> doubleArrayOf(8.0, 3.0, 1.0, 3.0); "lgDashDotDot", "sysDashDotDot" -> doubleArrayOf(8.0, 3.0, 1.0, 3.0, 1.0, 3.0); else -> null
        }
        fun tip(n: String) = ln.child(n)?.get("type").let { it != null && it != "none" }
        return Pen(c, max(w, 0.5), dash, ln["cap"] == "rnd" || ln.child("round") != null, tip("headEnd"), tip("tailEnd"))
    }

    private val SCHEME = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink", "bg1", "tx1", "bg2", "tx2")
    private val NAMED = mapOf("black" to 0, "white" to 0xFFFFFF, "red" to 0xFF0000, "green" to 0x008000, "blue" to 0x0000FF, "yellow" to 0xFFFF00, "orange" to 0xFFA500, "purple" to 0x800080, "gray" to 0x808080, "grey" to 0x808080,
        "ltgray" to 0xD3D3D3, "lightgray" to 0xD3D3D3, "dkgray" to 0xA9A9A9, "darkgray" to 0xA9A9A9, "navy" to 0x000080, "teal" to 0x008080, "lime" to 0x00FF00, "aqua" to 0x00FFFF, "cyan" to 0x00FFFF, "magenta" to 0xFF00FF, "maroon" to 0x800000, "olive" to 0x808000,
        "silver" to 0xC0C0C0, "pink" to 0xFFC0CB, "brown" to 0xA52A2A, "gold" to 0xFFD700, "darkgreen" to 0x006400, "dkgreen" to 0x006400, "darkblue" to 0x00008B, "dkblue" to 0x00008B, "darkred" to 0x8B0000, "dkred" to 0x8B0000)
}
