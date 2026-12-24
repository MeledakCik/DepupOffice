package cloud.depup.office

import kotlin.math.min

/**
 * Tampilan bingkai gambar. Semuanya punya padanan asli di Word (a:prstGeom, a:ln, a:outerShdw, a:alphaModFix), jadi
 * tetap bisa diubah di sini maupun di Word sesudah disimpan.
 */
data class PicStyle(
    /** [RECT], [ROUND], [OVAL]; [OTHER] = bentuk Word lain, dibiarkan apa adanya. */
    val shape: Int = RECT,
    /** Jari-jari sudut [ROUND]: bagian dari sisi terpendek (0..0,5). */
    val radius: Float = DEFAULT_RADIUS,
    /** Tebal garis tepi (pt); 0 = tanpa. */
    val lineW: Float = 0f,
    val lineColor: Int = 0,
    val shadow: Boolean = false,
    /** 1 = pekat. */
    val alpha: Float = 1f
) {
    val plain: Boolean get() = (shape == RECT || shape == OTHER) && lineW <= 0f && !shadow && alpha >= 1f

    fun cornerOf(w: Float, h: Float) = if (shape == ROUND) min(w, h) * radius else 0f

    // ---- OOXML ----
    fun geomXml(a: String): String = when (shape) {
        ROUND -> "<${a}prstGeom prst=\"roundRect\"><${a}avLst><${a}gd name=\"adj\" fmla=\"val ${Math.round(radius * 100000)}\"/></${a}avLst></${a}prstGeom>"
        OVAL -> "<${a}prstGeom prst=\"ellipse\"><${a}avLst/></${a}prstGeom>"
        else -> "<${a}prstGeom prst=\"rect\"><${a}avLst/></${a}prstGeom>"
    }
    fun lineXml(a: String): String = if (lineW <= 0f) "<${a}ln><${a}noFill/></${a}ln>" else
        "<${a}ln w=\"${Math.round(lineW * 12700)}\"><${a}solidFill><${a}srgbClr val=\"${hex(lineColor)}\"/></${a}solidFill></${a}ln>"
    fun shadowXml(a: String): String = "<${a}outerShdw blurRad=\"76200\" dist=\"38100\" dir=\"5400000\" algn=\"t\" rotWithShape=\"0\">" +
        "<${a}srgbClr val=\"000000\"><${a}alpha val=\"35000\"/></${a}srgbClr></${a}outerShdw>"
    fun alphaXml(a: String): String = if (alpha >= 1f) "" else "<${a}alphaModFix amt=\"${Math.round(alpha * 100000)}\"/>"
    /** Ruang di luar kotak gambar yang dipakai garis & bayangan (EMU). */
    val effectEmu: Long get() = (lineW * 12700 / 2).toLong() + if (shadow) 114300L else 0L

    /** Gambar [src] berukuran [w]×[h] pt dengan potongan & bingkai ini, untuk WebView (pembaca, cetak, ekspor PDF). */
    fun html(src: String, w: Double, h: Double, c: Crop, display: String, extra: String = ""): String {
        fun n(v: Double) = "%.2f".format(java.util.Locale.US, v) + "pt"
        val round = when (shape) { OVAL -> "border-radius:50%;"; ROUND -> "border-radius:${n(min(w, h) * radius)};"; else -> "" }
        val half = lineW / 2.0
        val sh = ArrayList<String>()
        if (lineW > 0) sh.add("0 0 0 ${n(half)} #${hex(lineColor)}")
        if (shadow) sh.add("0 ${n(3 + half)} ${n(6.0)} rgba(0,0,0,.35)")
        val fw = w / c.w; val fh = h / c.h
        // garis Word berada tepat di tepi: separuh di luar (bayangan tajam), separuh di atas gambar (lapisan)
        return "<span style=\"display:$display;position:relative;width:${n(w)};height:${n(h)};$round" +
            (if (sh.isEmpty()) "" else "box-shadow:${sh.joinToString(",")};") + extra + "\">" +
            "<span style=\"display:block;overflow:hidden;width:100%;height:100%;$round" + (if (alpha < 1f) "opacity:${"%.2f".format(java.util.Locale.US, alpha)};" else "") + "\">" +
            "<img src=\"$src\" style=\"display:block;max-width:none;width:${n(fw)};height:${n(fh)};margin-left:${n(-fw * c.l)};margin-top:${n(-fh * c.t)}\"></span>" +
            (if (lineW > 0) "<span style=\"position:absolute;left:0;top:0;right:0;bottom:0;box-sizing:border-box;border:${n(half)} solid #${hex(lineColor)};$round\"></span>" else "") + "</span>"
    }

    companion object {
        const val RECT = 0; const val ROUND = 1; const val OVAL = 2; const val OTHER = 3
        /** Bawaan Word untuk roundRect. */
        const val DEFAULT_RADIUS = 0.16667f
        val NONE = PicStyle()
        fun hex(c: Int) = "%06X".format(c and 0xFFFFFF)
        fun shapeOf(prst: String?) = when (prst) { null, "rect" -> RECT; "roundRect" -> ROUND; "ellipse" -> OVAL; else -> OTHER }
        /** "val 16667" → 0,16667. */
        fun radiusOf(fmla: String?): Float? = fmla?.trim()?.removePrefix("val")?.trim()?.toFloatOrNull()?.let { (it / 100000f).coerceIn(0f, 0.5f) }
    }
}

/**
 * Warna gambar: filter + penyesuaian, satu matriks warna yang sama persis untuk pratinjau dan hasil akhir.
 * Nilai −100..100 (0 = tidak berubah); [strength] = kekuatan filter 0..100.
 */
data class Tone(val filter: Int = 0, val strength: Int = 100, val bright: Int = 0, val contrast: Int = 0, val sat: Int = 0, val warm: Int = 0) {
    val none: Boolean get() = (filter == 0 || strength == 0) && bright == 0 && contrast == 0 && sat == 0 && warm == 0

    fun matrix(): FloatArray {
        val f = FILTERS.getOrElse(filter) { FILTERS[0] }.second()
        val k = strength / 100f
        val base = FloatArray(20) { ID[it] + (f[it] - ID[it]) * k }
        return chain(base, saturate(1f + sat / 100f), heat(warm / 100f), gain(if (contrast >= 0) 1f + contrast / 50f else 1f + contrast / 125f), shift(bright * 1.1f))
    }

    companion object {
        val NONE = Tone()
        private val ID = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)

        val FILTERS: List<Pair<String, () -> FloatArray>> = listOf(
            "Asli" to { ID.copyOf() },
            "Cerah" to { chain(saturate(1.35f), gain(1.1f), shift(8f)) },
            "Hangat" to { chain(saturate(1.1f), heat(0.45f)) },
            "Dingin" to { chain(saturate(1.05f), heat(-0.45f)) },
            "Hitam putih" to { saturate(0f) },
            "Noir" to { chain(saturate(0f), gain(1.55f), shift(-6f)) },
            "Sepia" to { floatArrayOf(.393f, .769f, .189f, 0f, 0f, .349f, .686f, .168f, 0f, 0f, .272f, .534f, .131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f) },
            "Vintage" to { chain(saturate(0.7f), heat(0.3f), gain(0.85f), shift(8f)) },
            "Pudar" to { chain(saturate(0.8f), gain(0.7f), shift(24f)) },
            "Dramatis" to { chain(saturate(0.85f), gain(1.4f), shift(-8f)) },
            "Negatif" to { floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f) }
        )

        private fun saturate(s: Float): FloatArray {
            val r = 0.213f * (1 - s); val g = 0.715f * (1 - s); val b = 0.072f * (1 - s)
            return floatArrayOf(r + s, g, b, 0f, 0f, r, g + s, b, 0f, 0f, r, g, b + s, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        }
        private fun gain(k: Float) = (127.5f * (1 - k)).let { o -> floatArrayOf(k, 0f, 0f, 0f, o, 0f, k, 0f, 0f, o, 0f, 0f, k, 0f, o, 0f, 0f, 0f, 1f, 0f) }
        private fun shift(o: Float) = floatArrayOf(1f, 0f, 0f, 0f, o, 0f, 1f, 0f, 0f, o, 0f, 0f, 1f, 0f, o, 0f, 0f, 0f, 1f, 0f)
        private fun heat(v: Float) = floatArrayOf(1f, 0f, 0f, 0f, 40f * v, 0f, 1f, 0f, 0f, 6f * v, 0f, 0f, 1f, 0f, -40f * v, 0f, 0f, 0f, 1f, 0f)

        /** Terapkan berurutan dari kiri ke kanan. */
        private fun chain(vararg ms: FloatArray): FloatArray = ms.reduce { a, b ->
            FloatArray(20) { i ->
                val r = i / 5 * 5; val c = i % 5
                var s = if (c == 4) b[r + 4] else 0f
                for (k in 0..3) s += b[r + k] * a[k * 5 + c]
                s
            }
        }
    }
}
