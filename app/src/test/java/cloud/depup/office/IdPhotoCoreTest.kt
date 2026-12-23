package cloud.depup.office

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class IdPhotoCoreTest {
    private val red = 0xFFD32F2F.toInt()
    private val w = 300
    private val h = 400

    /** Potret sintetis: tembok bergradasi + derau, kepala, dan kemeja yang warnanya hampir sama dengan tembok. */
    private fun portrait(busy: Boolean = false): IntArray {
        val rnd = java.util.Random(7)
        return IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val g = rnd.nextInt(7) - 3 - x / 15
            fun rgb(r: Int, gg: Int, b: Int) = (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (gg.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
            val dx = (x - 150) / 55.0; val dy = (y - 150) / 75.0
            val r2 = dx * dx + dy * dy
            when {
                r2 < 0.8 -> rgb(190 + g, 140 + g, 110 + g)
                r2 < 1.0 -> rgb(40 + g, 30 + g, 28 + g)
                y > 250 && abs(x - 150) < 40 + (y - 250) -> if (y < 258 || abs(x - 150) > 32 + (y - 250)) rgb(60, 60, 70) else rgb(228 + g, 230 + g, 232 + g)
                busy -> rnd.nextInt() or (0xFF shl 24)
                else -> rgb(230 + g, 232 + g, 235 + g)
            }
        }
    }

    @Test fun latarTergantiTetapiKemejaSewarnaLatarTidak() {
        val r = IdPhotoCore.replaceBackground(portrait(), w, h, red)
        assertTrue(r.ok)
        for ((x, y) in listOf(5 to 5, 290 to 5, 150 to 20, 20 to 200, 280 to 200)) assertEquals("latar $x,$y", red, r.pixels[y * w + x])
        val src = portrait()
        for ((x, y) in listOf(150 to 150, 150 to 350, 120 to 380, 180 to 300)) assertEquals("orang $x,$y", src[y * w + x], r.pixels[y * w + x])
    }

    @Test fun tidakAdaPinggiranTerangDiSekitarRambut() {
        val r = IdPhotoCore.replaceBackground(portrait(), w, h, red)
        // menyusuri baris dari latar ke rambut: tidak boleh ada piksel lebih terang (sisa tembok) daripada latar baru
        for (y in 100..200 step 10) for (x in 60..100) {
            val c = r.pixels[y * w + x]
            if ((c shr 8 and 255) > 150) fail("sisa latar terang di $x,$y")
        }
    }

    @Test fun latarRamaiDitandaiPerluDiperiksa() = assertFalse(IdPhotoCore.replaceBackground(portrait(busy = true), w, h, red).ok)

    /** Tembok berubah rona dari kiri ke kanan + kemeja putih tanpa garis tepi: kemeja harus utuh. */
    @Test fun kemejaPutihTidakTerhapusDiTembokBergradasi() {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val shirt = y > 250 && abs(x - 150) < 60 + (y - 250) / 2
            if (shirt) 0xFFE4E8EC.toInt() else (0xFF shl 24) or ((205 - x / 5) shl 16) or ((215 - x / 8 - y / 40) shl 8) or (225 - x / 9)
        }
        val r = IdPhotoCore.replaceBackground(px, w, h, red)
        for (y in 260 until 398 step 10) for (x in 100..200 step 10) assertEquals("kemeja $x,$y", 0xFFE4E8EC.toInt(), r.pixels[y * w + x])
        for ((x, y) in listOf(3 to 3, 295 to 3, 10 to 390, 290 to 390)) assertEquals("latar $x,$y", red, r.pixels[y * w + x])
    }

    @Test fun potongBerdasarkanMata() {
        val b = IdPhotoCore.crop(1200, 1600, 3, 4, IdPhotoCore.Eyes(500f, 700f, 100f))
        assertEquals(720, b.h); assertEquals(540, b.w)
        assertEquals("wajah di tengah", 500, b.x + b.w / 2)
        val crown = 700 - 180
        assertEquals("ruang di atas kepala", 0.12f, (crown - b.y) / b.h.toFloat(), 0.01f)
    }

    @Test fun potongSelaluDiDalamFotoDanBerasioTepat() {
        for (e in listOf(null, IdPhotoCore.Eyes(10f, 10f, 80f), IdPhotoCore.Eyes(990f, 690f, 400f)))
            for ((rw, rh) in listOf(2 to 3, 3 to 4, 4 to 6, 1 to 1)) {
                val b = IdPhotoCore.crop(1000, 700, rw, rh, e)
                assertTrue(b.x >= 0 && b.y >= 0 && b.x + b.w <= 1000 && b.y + b.h <= 700)
                assertEquals(b.h * rw / rh.toFloat(), b.w.toFloat(), 1.5f)
            }
    }
}
