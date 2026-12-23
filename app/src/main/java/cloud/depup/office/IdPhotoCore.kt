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
        val limit = 8f + tol.coerceIn(0, 100) * 0.36f        // jarak ke warna latar yang diharapkan di titik itu
        val step = 7f + tol.coerceIn(0, 100) * 0.16f         // loncatan antarpiksel: tepi objek menghentikan rambatan

        // Tahap 1: warna latar = bidang warna dari tepi atas & samping. Tahap 2: dihaluskan memakai latar yang sudah
        // ditemukan, sehingga tembok yang makin gelap / berubah rona dikenali tanpa melonggarkan batas (kemeja aman).
        val model = Backdrop(w, h)
        val sx = max(1, w / 60); val sy = max(1, h / 60)
        var pts = IntArray(0).toMutableList()
        for (y in 0 until sy step max(1, sy / 4)) for (x in 0 until w step max(1, w / 200)) pts.add(y * w + x)
        for (y in 0 until h * 45 / 100 step max(1, h / 200)) for (x in 0 until sx step max(1, sx / 4)) { pts.add(y * w + x); pts.add(y * w + w - 1 - x) }
        model.fit(src, pts, 3)

        val bg = ByteArray(n)
        val queue = IntArray(n)
        var qt = 0
        fun near(i: Int): Boolean = dist(src[i], model.at(i % w, i / w)) <= limit
        fun grow() {
            java.util.Arrays.fill(bg, 0)
            var qh = 0; qt = 0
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
        }
        grow()
        if (qt > n / 20) {
            pts = ArrayList()
            for (k in 0 until qt step max(1, qt / 6000)) pts.add(queue[k])
            model.fit(src, pts, 6)
            grow()
        }
        val filled = qt

        // Celah kecil di sela rambut yang terkurung: warnanya nyaris persis latar, kecil, dan dekat tepi latar.
        // Daerah besar (kemeja putih di tembok putih) dan yang jauh dari latar (putih mata) tidak disentuh.
        val reach = max(3, w / 30); val pocket = max(20, n / 300)
        fun hole(i: Int) = bg[i].toInt() == 0 && dist(src[i], model.at(i % w, i / w)) <= limit * 0.6f
        val seen = BooleanArray(n)
        for (s in 0 until n) {
            if (seen[s] || !hole(s)) continue
            var qh = 0; var qe = 0; var close = false
            queue[qe++] = s; seen[s] = true
            while (qh < qe) {
                val i = queue[qh++]; val x = i % w; val y = i / w
                if (!close) close = (x >= reach && bg[i - reach].toInt() == 1) || (x + reach < w && bg[i + reach].toInt() == 1) ||
                    (y >= reach && bg[i - reach * w].toInt() == 1)
                fun go(j: Int) { if (!seen[j] && hole(j)) { seen[j] = true; queue[qe++] = j } }
                if (x > 0) go(i - 1)
                if (x < w - 1) go(i + 1)
                if (y > 0) go(i - w)
                if (y < h - 1) go(i + w)
            }
            if (close && qe <= pocket) for (k in 0 until qe) bg[queue[k]] = 1
        }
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
                    val b = model.at(i % w, i / w)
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

    /** Warna latar sebagai fungsi halus dari posisi (bidang / kuadrat), dicocokkan dengan kuadrat terkecil yang membuang pencilan. */
    private class Backdrop(val w: Int, val h: Int) {
        private val c = Array(3) { DoubleArray(6) }
        private fun basis(x: Int, y: Int, o: DoubleArray) {
            val u = 2.0 * x / (w - 1) - 1; val v = 2.0 * y / (h - 1) - 1
            o[0] = 1.0; o[1] = u; o[2] = v; o[3] = u * u; o[4] = u * v; o[5] = v * v
        }

        fun at(x: Int, y: Int): Int {
            val u = 2.0 * x / (w - 1) - 1; val v = 2.0 * y / (h - 1) - 1
            var out = 0
            for (k in 0..2) {
                val a = c[k]
                val s = a[0] + a[1] * u + a[2] * v + a[3] * u * u + a[4] * u * v + a[5] * v * v
                out = (out shl 8) or (s + 0.5).toInt().coerceIn(0, 255)
            }
            return out
        }

        /** [terms] 3 = bidang, 6 = kuadrat. Titik yang jauh dari hasil (rambut, bahu di tepi foto) dibuang lalu diulang. */
        fun fit(px: IntArray, pts: List<Int>, terms: Int) {
            var use = pts
            for (round in 0 until 5) {
                solve(px, use, terms)
                val d = pts.map { dist(px[it], at(it % w, it / w)) }
                val cut = max(6f, d.sorted()[d.size / 2] * 2.5f)
                val keep = pts.filterIndexed { i, _ -> d[i] <= cut }
                if (keep.size < terms * 8 || keep.size == use.size) break
                use = keep
            }
        }

        private fun solve(px: IntArray, pts: List<Int>, t: Int) {
            val m = Array(t) { DoubleArray(t + 3) }
            val o = DoubleArray(6)
            for (i in pts) {
                basis(i % w, i / w, o)
                for (r in 0 until t) {
                    for (q in 0 until t) m[r][q] += o[r] * o[q]
                    for (k in 0..2) m[r][t + k] += o[r] * (px[i] shr (16 - 8 * k) and 255)
                }
            }
            for (r in 1 until t) m[r][r] += pts.size * 1e-3      // redam ekstrapolasi ke daerah tanpa contoh
            for (p in 0 until t) {
                var best = p
                for (r in p + 1 until t) if (abs(m[r][p]) > abs(m[best][p])) best = r
                val tmp = m[p]; m[p] = m[best]; m[best] = tmp
                if (abs(m[p][p]) < 1e-9) continue
                for (r in 0 until t) if (r != p) {
                    val f = m[r][p] / m[p][p]
                    for (q in p until t + 3) m[r][q] -= f * m[p][q]
                }
            }
            for (k in 0..2) for (r in 0 until 6) c[k][r] = if (r < t && abs(m[r][r]) >= 1e-9) m[r][t + k] / m[r][r] else 0.0
        }
    }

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
