package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PicGeomTest {
    private val E = 1e-4f
    private fun same(a: Crop, b: Crop) { assertEquals(a.l, b.l, E); assertEquals(a.t, b.t, E); assertEquals(a.r, b.r, E); assertEquals(a.b, b.b, E) }

    @Test fun turningFourTimesAndFlippingTwiceReturnsToStart() {
        val c = Crop(0.1f, 0.2f, 0.3f, 0.05f)
        same(c, c.turned().turned().turned().turned())
        same(Crop(0.05f, 0.1f, 0.2f, 0.3f), c.turned())      // bawah jadi kiri, kiri jadi atas
        same(c, c.flippedH().flippedH()); same(c, c.flippedV().flippedV())
    }

    @Test fun wordAttributesRoundTrip() {
        val c = Crop(0.125f, 0f, 0.3f, 0.05f)
        val a = c.attrs()
        assertEquals("12500", a["l"]); assertTrue("t" !in a)
        same(c, Crop.of(a["l"], a["t"], a["r"], a["b"]))
        same(Crop(0.25f, 0f, 0f, 0f), Crop.of("25%", null, null, null))
        assertTrue(Crop.of("-5000", null, "abc", null).none)             // nilai aneh dari berkas luar
        assertTrue(Crop.of("60000", null, "60000", null).none)
    }

    @Test fun freeDragMovesOnlyHeldSidesAndStaysInside() {
        val c = Crop(0.1f, 0.1f, 0.1f, 0.1f)
        same(Crop(0.3f, 0.1f, 0.1f, 0.1f), CropDrag.resize(c, CropDrag.L, 0.2f, 0.5f, 0f, 0.1f, 0.1f))
        same(Crop(0f, 0f, 0.1f, 0.1f), CropDrag.resize(c, CropDrag.L or CropDrag.T, -9f, -9f, 0f, 0.1f, 0.1f))
        val tiny = CropDrag.resize(c, CropDrag.R, -9f, 0f, 0f, 0.1f, 0.1f)
        assertEquals(0.1f, tiny.w, E)
        same(Crop(0f, 0.2f, 0.2f, 0f), CropDrag.move(c, -5f, 0.1f))     // geser: ukuran tetap, berhenti di tepi
    }

    @Test fun lockedRatioIsKeptForEveryHandle() {
        val c = CropDrag.fit(Crop(0.1f, 0.2f, 0.05f, 0.1f), 1.5f)
        assertEquals(1.5f, c.w / c.h, 1e-3f)
        for (h in 1..15) {
            if (h and 5 == 5 || h and 10 == 10) continue
            for (dx in listOf(-0.4f, -0.1f, 0.1f, 0.4f)) for (dy in listOf(-0.3f, 0.3f)) {
                val n = CropDrag.resize(c, h, dx, dy, 1.5f, 0.1f, 0.1f)
                assertEquals("pegangan $h", 1.5f, n.w / n.h, 1e-2f)
                assertTrue(n.l >= 0f && n.t >= 0f && n.r >= 0f && n.b >= 0f)
            }
        }
    }
}
