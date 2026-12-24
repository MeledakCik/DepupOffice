package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Sudut kontinu G2 ([Corner]): satu sudut = dua kubik Bézier simetris dari sisi masuk ke sisi keluar.
 * Diuji langsung dari titik kendali (tanpa android.graphics.Path):
 *  - kelengkungan 0 di kedua ujung → menyambung G2 ke sisi lurus;
 *  - kelengkungan kedua kubik sama di titik tengah (G2) dan sama dengan superelips eksak;
 *  - bentuknya menempel superelips |x|ⁿ+|y|ⁿ = aⁿ (yang juga dipakai shader kaca).
 */
class CornerG2Test {

    // sudut di (0,0); sisi masuk dari kiri sepanjang sumbu x (u = (1,0)), sisi keluar ke bawah (v = (0,-1)); a = 1
    private fun firstCubic(n: Float): Array<DoubleArray> {
        val c = Corner.ctrl(n)
        val q = c[0].toDouble(); val m2 = c[1].toDouble(); val m = c[2].toDouble()
        return arrayOf(doubleArrayOf(-1.0, 0.0), doubleArrayOf(-q, 0.0), doubleArrayOf(-m2, 0.0), doubleArrayOf(-m, -m))
    }

    // cerminan terhadap garis bagi sudut (garis y = x di sudut ini): (x, y) -> (y, x), urutan dibalik
    private fun secondCubic(p: Array<DoubleArray>): Array<DoubleArray> =
        Array(4) { i -> val s = p[3 - i]; doubleArrayOf(s[1], s[0]) }

    private fun point(p: Array<DoubleArray>, t: Double): DoubleArray {
        val a = (1 - t).pow(3); val b = 3 * (1 - t).pow(2) * t; val c = 3 * (1 - t) * t * t; val d = t.pow(3)
        return doubleArrayOf(a * p[0][0] + b * p[1][0] + c * p[2][0] + d * p[3][0], a * p[0][1] + b * p[1][1] + c * p[2][1] + d * p[3][1])
    }

    /** Kelengkungan bertanda di parameter t. */
    private fun kappa(p: Array<DoubleArray>, t: Double): Double {
        val d1 = DoubleArray(2) { k -> 3 * ((1 - t).pow(2) * (p[1][k] - p[0][k]) + 2 * (1 - t) * t * (p[2][k] - p[1][k]) + t * t * (p[3][k] - p[2][k])) }
        val d2 = DoubleArray(2) { k -> 6 * ((1 - t) * (p[2][k] - 2 * p[1][k] + p[0][k]) + t * (p[3][k] - 2 * p[2][k] + p[1][k])) }
        val len = sqrt(d1[0] * d1[0] + d1[1] * d1[1])
        return (d1[0] * d2[1] - d1[1] * d2[0]) / (len * len * len)
    }

    @Test
    fun cornerIsG2EverywhereAndFollowsTheSuperellipse() {
        for (n in floatArrayOf(2.1f, 2.4f, 2.8f, 3.26f)) {
            val a = firstCubic(n)
            val b = secondCubic(a)
            // sisi lurus (κ = 0) → ujung sudut
            assertEquals("κ awal, n=$n", 0.0, kappa(a, 0.0), 1e-9)
            assertEquals("κ akhir, n=$n", 0.0, kappa(b, 1.0), 1e-9)
            // titik tengah: posisi, tangen & kelengkungan kedua kubik sama
            assertEquals(a[3][0], b[0][0], 1e-9); assertEquals(a[3][1], b[0][1], 1e-9)
            assertEquals("κ tengah, n=$n", kappa(a, 1.0), kappa(b, 0.0), 1e-9)
            // = superelips eksak di garis bagi: κ = (n−1)/(√2·2^(−1/n))
            val exact = (n - 1.0) / (sqrt(2.0) * 2.0.pow(-1.0 / n))
            assertEquals("κ superelips, n=$n", exact, abs(kappa(a, 1.0)), 1e-6)
            // bentuk menempel superelips berpusat di (-1, -1) dengan a = 1: galat < 0,2 %
            var worst = 0.0
            for (i in 0..200) {
                val p = point(a, i / 200.0)
                val x = abs(p[0] + 1.0); val y = abs(p[1] + 1.0)
                worst = maxOf(worst, abs((x.pow(n.toDouble()) + y.pow(n.toDouble())).pow(1.0 / n) - 1.0))
            }
            assertTrue("galat bentuk ${worst * 100}% untuk n=$n", worst < 0.002)
        }
    }

    @Test
    fun everyBoxIsSquircleButCapsulesStayCapsules() {
        // kotak bersudut (2·r < sisi terpendek) → squircle, termasuk yang lengkung K·r-nya tidak muat penuh
        assertTrue(Corner.fits(20f, 400f, 300f))
        assertTrue(Corner.fits(22f, 300f, 56f))   // kapsul "Lanjutkan": 56 dp, radius 22
        assertTrue(Corner.fits(16f, 44f, 44f))    // sampul 44 dp, radius 16
        // kapsul / pil → busur lingkaran biasa
        assertTrue(!Corner.fits(28f, 300f, 56f))
        assertTrue(!Corner.fits(100f, 300f, 56f))
        assertTrue(!Corner.fits(0f, 100f, 100f))
    }

    @Test
    fun exponentKeepsTheCircleDepthAndStaysAboveTwo() {
        val d = 1.0 - 1.0 / sqrt(2.0)
        for ((r, w, h) in listOf(Triple(20f, 400f, 300f), Triple(22f, 300f, 56f), Triple(16f, 44f, 44f), Triple(27.5f, 300f, 56f))) {
            val a = Corner.size(r, w, h)
            val n = Corner.exponent(r, a)
            assertTrue("n=$n harus > 2 (G2)", n > 2f)
            // kedalaman superelips di garis bagi = kedalaman lingkaran r
            assertEquals(d * r, a * (1.0 - 2.0.pow(-1.0 / n)), 1e-3 * r)
        }
        assertEquals(20f * Corner.K, Corner.size(20f, 400f, 300f), 1e-4f)
        assertEquals(28f, Corner.size(22f, 300f, 56f), 1e-4f)
    }
}
