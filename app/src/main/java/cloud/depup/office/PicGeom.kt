package cloud.depup.office

import kotlin.math.max
import kotlin.math.min

/**
 * Potongan gambar: bagian yang DIBUANG dari tiap sisi (pecahan 0..1 dari gambar utuh) — sama dengan a:srcRect Word.
 * Gambarnya sendiri tidak pernah dipotong, jadi potongan selalu bisa diubah atau dibatalkan (juga di Word).
 */
data class Crop(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = (1f - l - r).coerceAtLeast(0.001f)
    val h: Float get() = (1f - t - b).coerceAtLeast(0.001f)
    val none: Boolean get() = l <= 0f && t <= 0f && r <= 0f && b <= 0f

    /** Potongan yang sama sesudah gambarnya diputar 90° searah jarum jam. */
    fun turned() = Crop(b, l, t, r)
    fun flippedH() = Crop(r, t, l, b)
    fun flippedV() = Crop(l, b, r, t)
    fun lerp(o: Crop, p: Float) = Crop(l + (o.l - l) * p, t + (o.t - t) * p, r + (o.r - r) * p, b + (o.b - b) * p)

    /** Atribut a:srcRect: seperseribu persen, sisi 0 tidak ditulis. */
    fun attrs(): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        for ((k, v) in listOf("l" to l, "t" to t, "r" to r, "b" to b)) Math.round(v * 100000f).let { if (it > 0) m[k] = "$it" }
        return m
    }

    companion object {
        val NONE = Crop(0f, 0f, 0f, 0f)
        fun of(l: String?, t: String?, r: String?, b: String?): Crop {
            fun n(s: String?): Float {
                val v = if (s != null && s.endsWith("%")) s.dropLast(1).toFloatOrNull()?.div(100f) else s?.toFloatOrNull()?.div(100000f)
                return (v ?: 0f).coerceIn(0f, 0.99f)
            }
            val c = Crop(n(l), n(t), n(r), n(b))
            return if (c.none || c.l + c.r >= 0.995f || c.t + c.b >= 0.995f) NONE else c
        }
    }
}

/** Gerak pegangan potong. Semua dalam pecahan gambar; hasilnya selalu di dalam gambar dan tidak lebih kecil dari batas. */
object CropDrag {
    const val L = 1; const val T = 2; const val R = 4; const val B = 8

    fun move(c: Crop, dx: Float, dy: Float): Crop {
        val x = dx.coerceIn(-c.l, c.r); val y = dy.coerceIn(-c.t, c.b)
        return Crop(c.l + x, c.t + y, c.r - x, c.b - y)
    }

    /**
     * Geser sisi/sudut [h] (gabungan L/T/R/B) sejauh ([dx], [dy]). [ratio] > 0 = perbandingan lebar:tinggi yang dijaga
     * (dalam pecahan gambar); sisi seberang tetap di tempat, sisi yang tidak dipegang melebar dari tengah.
     */
    fun resize(c: Crop, h: Int, dx: Float, dy: Float, ratio: Float, minW: Float, minH: Float): Crop {
        var l = c.l; var t = c.t; var r = 1f - c.r; var b = 1f - c.b
        val mw = min(minW, r - l); val mh = min(minH, b - t)
        if (h and L != 0) l = (l + dx).coerceIn(0f, r - mw)
        if (h and R != 0) r = (r + dx).coerceIn(l + mw, 1f)
        if (h and T != 0) t = (t + dy).coerceIn(0f, b - mh)
        if (h and B != 0) b = (b + dy).coerceIn(t + mh, 1f)
        if (ratio > 0f) {
            val horizontal = h and (L or R) != 0
            var w = if (horizontal) r - l else (b - t) * ratio
            var hh = if (horizontal) (r - l) / ratio else b - t
            val cx = (l + r) / 2f; val cy = (t + b) / 2f
            val roomW = if (h and L != 0) r else if (h and R != 0) 1f - l else 2f * min(cx, 1f - cx)
            val roomH = if (h and T != 0) b else if (h and B != 0) 1f - t else 2f * min(cy, 1f - cy)
            val k = min(1f, min(roomW / w, roomH / hh))
            w *= k; hh *= k
            if (h and L != 0) l = r - w else if (h and R != 0) r = l + w else { l = cx - w / 2f; r = cx + w / 2f }
            if (h and T != 0) t = b - hh else if (h and B != 0) b = t + hh else { t = cy - hh / 2f; b = cy + hh / 2f }
        }
        return Crop(max(0f, l), max(0f, t), max(0f, 1f - r), max(0f, 1f - b))
    }

    /** Kotak terbesar berperbandingan [ratio] yang muat di tengah potongan sekarang. */
    fun fit(c: Crop, ratio: Float): Crop {
        var w = c.w; var h = w / ratio
        if (h > c.h) { h = c.h; w = h * ratio }
        val dx = (c.w - w) / 2f; val dy = (c.h - h) / 2f
        return Crop(c.l + dx, c.t + dy, c.r + dx, c.b + dy)
    }
}
