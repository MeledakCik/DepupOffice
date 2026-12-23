package cloud.depup.office

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Hitungan pasfoto tanpa kelas Android (bisa diuji di JVM): posisi potong dari letak mata, dan pemisahan latar. */
object IdPhotoCore {
    class Box(val x: Int, val y: Int, val w: Int, val h: Int)

    /** Titik tengah kedua mata dan jaraknya, dalam piksel foto. */
    class Eyes(val x: Float, val y: Float, val dist: Float)

    // Proporsi rata-rata orang dewasa: tinggi kepala (dagu–ubun-ubun) ≈ 3,6 × jarak pupil, mata tepat di tengahnya.
    private const val HEAD_PER_EYE = 3.6f
    /** Kepala mengisi separuh tinggi foto (bahu ikut terlihat), dengan ruang 12% di atas ubun-ubun. */
    private const val HEAD_FRACTION = 0.50f
    private const val TOP_SPACE = 0.12f

    /** Kotak potong berasio [rw]:[rh]. Dengan [eyes]: wajah di tengah & ukuran kepala tepat; tanpa itu: tengah-atas foto. */
    fun crop(w: Int, h: Int, rw: Int, rh: Int, eyes: Eyes?): Box {
        val ratio = rw.toFloat() / rh
        val maxH = min(h.toFloat(), w / ratio)
        if (eyes == null || eyes.dist <= 0f) {
            val cw = (maxH * ratio).roundToInt().coerceIn(1, w); val ch = maxH.roundToInt().coerceIn(1, h)
            return Box((w - cw) / 2, (h - ch) / 3, cw, ch)
        }
        val ch = min(eyes.dist * HEAD_PER_EYE / HEAD_FRACTION, maxH)
        val cw = ch * ratio
        val iw = cw.roundToInt().coerceIn(1, w); val ih = ch.roundToInt().coerceIn(1, h)
        val x = (eyes.x - cw / 2f).roundToInt().coerceIn(0, w - iw)
        val y = (eyes.y - ch * (TOP_SPACE + HEAD_FRACTION / 2f)).roundToInt().coerceIn(0, h - ih)
        return Box(x, y, iw, ih)
    }

    /** [ok] = false: latar tidak cukup polos untuk dipisah dengan rapi (hasilnya perlu diperiksa pengguna). */
    class Result(val pixels: IntArray, val ok: Boolean)

    /**
     * Ganti latar dengan [color]. Latar DIRAMBATKAN dari tepi atas & samping foto, jadi baju, gigi, atau bagian mata
     * yang warnanya mirip latar tidak ikut terganti. Tepi rambut dihaluskan dan sisa warna latar lama dibersihkan.
     * (Dulu: setiap piksel yang mirip dua pojok atas diganti, di mana pun letaknya, tanpa penghalusan.)
     * [tol] 0..100 = seberapa jauh warna boleh berbeda dari latar.
     */
    fun replaceBackground(src: IntArray, w: Int, h: Int, color: Int, tol: Int = 50): Result {
        val n = w * h
        if (w < 8 || h < 8 || src.size < n) return Result(src.copyOf(), false)
        val limit = 14f + tol.coerceIn(0, 100) * 0.72f       // jarak ke warna latar setempat
        val step = 7f + tol.coerceIn(0, 100) * 0.16f         // loncatan antarpiksel: tepi objek menghentikan rambatan

        // warna latar per titik = campuran warna tepi kiri, kanan & atas di sekitarnya (latar bergradasi tetap dikenali)
        val sideH = max(1, h * 45 / 100)
        val top = strip(src, w, 0, 0, w, max(2, h / 60))
        val lft = strip(src, w, 0, 0, max(2, w / 60), sideH)
        val rgt = strip(src, w, w - max(2, w / 60), 0, w, sideH)
        val refs = arrayOf(top, lft, rgt)

        val bg = ByteArray(n)
        val queue = IntArray(n)
        var qh = 0; var qt = 0
        fun near(i: Int): Boolean { var d = Float.MAX_VALUE; for (r in refs) d = min(d, dist(src[i], r)); return d <= limit }
        fun seed(i: Int) { if (bg[i].toInt() == 0 && near(i)) { bg[i] = 1; queue[qt++] = i } }
        for (x in 0 until w) seed(x)
        for (y in 0 until h * 60 / 100) { seed(y * w); seed(y * w + w - 1) }
        while (qh < qt) {
            val i = queue[qh++]
            val x = i % w
            fun go(j: Int) { if (bg[j].toInt() == 0 && dist(src[i], src[j]) <= step && near(j)) { bg[j] = 1; queue[qt++] = j } }
            if (x > 0) go(i - 1)
            if (x < w - 1) go(i + 1)
            if (i >= w) go(i - w)
            if (i < n - w) go(i + w)
        }
        val filled = qt
        fillSpecks(bg, w, h, max(12, n / 4000), queue)

        // latar polos = hampir seluruh tepi atas terambah; pasfoto yang wajar menyisakan orangnya
        var topHit = 0
        for (x in 0 until w) if (bg[x].toInt() == 1) topHit++
        val share = filled.toFloat() / n
        val ok = topHit >= w * 0.85f && share in 0.08f..0.85f

        // alfa halus selebar ± radius piksel di sekitar tepi
        val rad = max(1, min(w, h) / 500)
        val alpha = feather(bg, w, h, rad)
        val nr = color shr 16 and 255; val ng = color shr 8 and 255; val nb = color and 255
        val out = IntArray(n)
        for (i in 0 until n) {
            val a = alpha[i]
            out[i] = when {
                a >= 0.999f -> src[i] or (0xFF shl 24)
                a <= 0.001f -> color or (0xFF shl 24)
                else -> {
                    val c = src[i]
                    val b = nearest(refs, c)
                    // piksel tepi = campuran orang + latar lama; keluarkan bagian latar lamanya sebelum dicampur latar baru
                    val af = max(a, 0.35f)
                    fun mix(p: Int, old: Int, new: Int): Int {
                        val f = ((p - (1 - af) * old) / af).coerceIn(0f, 255f)
                        return (a * f + (1 - a) * new).roundToInt().coerceIn(0, 255)
                    }
                    (0xFF shl 24) or (mix(c shr 16 and 255, b shr 16 and 255, nr) shl 16) or
                        (mix(c shr 8 and 255, b shr 8 and 255, ng) shl 8) or mix(c and 255, b and 255, nb)
                }
            }
        }
        return Result(out, ok)
    }

    /** Median per kanal: tahan terhadap rambut / bahu yang menyentuh tepi foto. */
    private fun strip(p: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val r = IntArray(256); val g = IntArray(256); val b = IntArray(256)
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { val c = p[y * w + x]; r[c shr 16 and 255]++; g[c shr 8 and 255]++; b[c and 255]++; n++ }
        fun med(a: IntArray): Int { var s = 0; for (i in 0..255) { s += a[i]; if (s * 2 >= n) return i }; return 255 }
        return (med(r) shl 16) or (med(g) shl 8) or med(b)
    }

    private fun nearest(refs: Array<Int>, c: Int): Int { var best = refs[0]; for (r in refs) if (dist(c, r) < dist(c, best)) best = r; return best }

    /** Beda warna: beda terang dibobot lebih ringan daripada beda rona, supaya bayangan di tembok tetap dianggap latar. */
    private fun dist(a: Int, b: Int): Float {
        val dr = ((a shr 16 and 255) - (b shr 16 and 255)).toFloat()
        val dg = ((a shr 8 and 255) - (b shr 8 and 255)).toFloat()
        val db = ((a and 255) - (b and 255)).toFloat()
        val l = (dr + dg + db) / 3f
        val cr = dr - l; val cg = dg - l; val cb = db - l
        return abs(l) * 0.75f + sqrt(cr * cr + cg * cg + cb * cb) * 1.25f
    }

    /** Bintik kecil di dalam latar (derau, debu tembok) ikut jadi latar; daerah besar (orang) tidak disentuh. */
    private fun fillSpecks(bg: ByteArray, w: Int, h: Int, maxArea: Int, stack: IntArray) {
        val n = w * h
        val seen = BooleanArray(n)
        for (s in 0 until n) {
            if (seen[s] || bg[s].toInt() == 1) continue
            var qh = 0; var qt = 0
            stack[qt++] = s; seen[s] = true
            while (qh < qt) {
                val i = stack[qh++]; val x = i % w
                fun go(j: Int) { if (!seen[j] && bg[j].toInt() == 0) { seen[j] = true; stack[qt++] = j } }
                if (x > 0) go(i - 1)
                if (x < w - 1) go(i + 1)
                if (i >= w) go(i - w)
                if (i < n - w) go(i + w)
            }
            if (qt <= maxArea) for (k in 0 until qt) bg[stack[k]] = 1
        }
    }

    /** Rata-rata kotak dua arah dari topeng orang (1 = orang), digeser sedikit ke dalam agar pinggiran latar lama hilang. */
    private fun feather(bg: ByteArray, w: Int, h: Int, r: Int): FloatArray {
        val a = FloatArray(w * h) { 1f - bg[it] }
        val t = FloatArray(w * h)
        val k = 2 * r + 1
        for (y in 0 until h) {
            val o = y * w
            var s = 0f
            for (x in -r..r) s += a[o + x.coerceIn(0, w - 1)]
            for (x in 0 until w) { t[o + x] = s / k; s += a[o + (x + r + 1).coerceAtMost(w - 1)] - a[o + (x - r).coerceAtLeast(0)] }
        }
        for (x in 0 until w) {
            var s = 0f
            for (y in -r..r) s += t[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                a[y * w + x] = ((s / k - 0.3f) / 0.65f).coerceIn(0f, 1f)
                s += t[(y + r + 1).coerceAtMost(h - 1) * w + x] - t[(y - r).coerceAtLeast(0) * w + x]
            }
        }
        return a
    }
}
