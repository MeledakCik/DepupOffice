package cloud.depup.office

/** Kotak di jendela (px, pecahan). */
internal class Box(val l: Float, val t: Float, val w: Float, val h: Float) {
    /** Titik di antara kotak ini (p = 0) dan [o] (p = 1); p boleh sedikit keluar 0..1 (pantulan), ukurannya tetap positif. */
    fun lerp(o: Box, p: Float): Box {
        val ww = (w + (o.w - w) * p).coerceAtLeast(minOf(w, o.w) * 0.6f)
        val hh = (h + (o.h - h) * p).coerceAtLeast(minOf(h, o.h) * 0.6f)
        val cx = (l + w / 2f) + ((o.l + o.w / 2f) - (l + w / 2f)) * p
        val cy = (t + h / 2f) + ((o.t + o.h / 2f) - (t + h / 2f)) * p
        return Box(cx - ww / 2f, cy - hh / 2f, ww, hh)
    }
}

/**
 * Cara menaruh layar berukuran W×H di dalam kotak [at] seperti aplikasi iOS yang sedang terbuka: layar diperkecil
 * SERAGAM (tidak pernah gepeng) sampai menutup kotak, rata atas, lalu kelebihannya dipotong.
 */
internal class HeroPose(val scale: Float, val tx: Float, val ty: Float, val clipL: Float, val clipW: Float, val clipH: Float) {
    companion object {
        fun of(at: Box, w: Float, h: Float): HeroPose {
            val s = maxOf(at.w / w, at.h / h)
            val cw = at.w / s
            val cl = (w - cw) / 2f
            return HeroPose(s, at.l - cl * s, at.t, cl, cw, at.h / s)
        }
    }
}

/**
 * Letak potret ikon di dalam kotak [at]: menutup kotak tanpa gepeng, dihitung dari ukuran ikon UTUH ([fullW]×[fullH]).
 * Potret boleh hanya sebagian ikon (terpotong tepi layar) yang mulai di ([offX], [offY]) — tetap jatuh di tempatnya.
 */
internal class FaceFit(val scale: Float, val tx: Float, val ty: Float) {
    companion object {
        fun of(at: Box, fullW: Float, fullH: Float, offX: Float = 0f, offY: Float = 0f): FaceFit {
            val s = maxOf(at.w / fullW, at.h / fullH)
            return FaceFit(s, at.l + (at.w - fullW * s) / 2f + offX * s, at.t + (at.h - fullH * s) / 2f + offY * s)
        }
    }
}

/**
 * Pegas {posisi, kecepatan, target}: mengganti [target] di tengah gerak mempertahankan kecepatan, jadi buka yang
 * dibatalkan berbalik mulus. Langkah kecil tetap (≤ 2 ms) → hasil sama di 60/90/120 Hz.
 */
internal class HeroSpring(var x: Float, var target: Float, var k: Float, var zeta: Float) {
    var v = 0f
    fun step(dt: Float) {
        val c = 2f * zeta * kotlin.math.sqrt(k)
        var t = dt.coerceIn(0f, MAX_DT)
        while (t > 0f) {
            val h = minOf(t, 0.002f)
            v += (-k * (x - target) - c * v) * h
            x += v * h
            t -= h
        }
    }
    /** Menutup: simpangan ≤ ±5 px di layar 1080 px dan nyaris diam — cukup untuk melebur; tidak menunggu ekor pegas. */
    val landed get() = kotlin.math.abs(x - target) < 0.005f && kotlin.math.abs(v) < 0.12f
    val resting get() = kotlin.math.abs(x - target) < 0.0012f && kotlin.math.abs(v) < 0.03f

    companion object {
        /** Frame yang sangat telat (HP lambat memuat layar) memperlambat gerak sesaat, bukan melompatkannya. */
        const val MAX_DT = 0.032f
    }
}
