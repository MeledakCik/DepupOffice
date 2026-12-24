package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PicStyleTest {
    private fun apply(m: FloatArray, r: Float, g: Float, b: Float) = FloatArray(3) { m[it * 5] * r + m[it * 5 + 1] * g + m[it * 5 + 2] * b + m[it * 5 + 4] }
    private fun close(e: FloatArray, a: FloatArray, d: Float = 0.6f) { for (i in e.indices) assertEquals(e[i], a[i], d) }

    @Test fun neutralToneChangesNothing() {
        close(floatArrayOf(10f, 120f, 240f), apply(Tone.NONE.matrix(), 10f, 120f, 240f))
        close(floatArrayOf(10f, 120f, 240f), apply(Tone(filter = 6, strength = 0).matrix(), 10f, 120f, 240f))
        assertTrue(Tone(filter = 6, strength = 0).none)
    }

    @Test fun grayscaleFiltersGiveEqualChannels() {
        for (n in listOf("Hitam putih", "Noir")) {
            val o = apply(Tone(Tone.FILTERS.indexOfFirst { it.first == n }).matrix(), 200f, 80f, 30f)
            assertEquals(n, o[0], o[1], 0.5f); assertEquals(n, o[1], o[2], 0.5f)
        }
    }

    @Test fun adjustmentsMoveInTheRightDirection() {
        val base = floatArrayOf(100f, 100f, 100f)
        assertTrue(apply(Tone(bright = 50).matrix(), 100f, 100f, 100f)[0] > base[0])
        val c = Tone(contrast = 50).matrix()
        assertTrue(apply(c, 200f, 200f, 200f)[0] > 200f && apply(c, 50f, 50f, 50f)[0] < 50f)
        close(floatArrayOf(127.5f, 127.5f, 127.5f), apply(c, 127.5f, 127.5f, 127.5f))
        val w = apply(Tone(warm = 50).matrix(), 100f, 100f, 100f); assertTrue(w[0] > 100f && w[2] < 100f)
        val s = apply(Tone(sat = -100).matrix(), 200f, 80f, 30f); assertEquals(s[0], s[2], 0.5f)
        for (i in Tone.FILTERS.indices) close(floatArrayOf(0f, 0f, 0f, 1f, 0f), Tone(i).matrix().copyOfRange(15, 20), 1e-4f)   // transparansi tetap
    }

    @Test fun htmlCarriesCropAndFrame() {
        val h = PicStyle(PicStyle.ROUND, 0.25f, 4f, 0xE5484D, true, 0.5f).html("X", 200.0, 100.0, Crop(0.5f, 0f, 0f, 0f), "block")
        for (s in listOf("border-radius:25.00pt", "#E5484D", "opacity:0.50", "width:400.00pt", "margin-left:-200.00pt", "rgba(0,0,0,.35)")) assertTrue(s, s in h)
        assertTrue(PicStyle.NONE.plain && !PicStyle(PicStyle.OVAL).plain)
    }
}
