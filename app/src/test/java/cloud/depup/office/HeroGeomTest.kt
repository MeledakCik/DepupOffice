package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroGeomTest {
    private val icon = Box(48f, 900f, 120f, 120f)
    private val full = Box(0f, 0f, 1080f, 2400f)

    @Test fun startsAtIconAndEndsFullScreen() {
        val a = icon.lerp(full, 0f)
        assertEquals(48f, a.l, 0.01f); assertEquals(900f, a.t, 0.01f); assertEquals(120f, a.w, 0.01f)
        val p = HeroPose.of(icon.lerp(full, 1f), 1080f, 2400f)
        assertEquals(1f, p.scale, 1e-4f); assertEquals(0f, p.tx, 0.01f); assertEquals(0f, p.ty, 0.01f)
        assertEquals(1080f, p.clipW, 0.1f); assertEquals(2400f, p.clipH, 0.1f)
    }

    @Test fun screenAlwaysCoversTheBoxWithoutDistortion() {
        for ((w, h) in listOf(1080f to 2400f, 2400f to 1080f)) for (src in listOf(icon, Box(30f, 300f, 1000f, 160f), Box(30f, 300f, 200f, 700f)))
            for (i in 0..20) {
                val b = src.lerp(Box(0f, 0f, w, h), i / 20f)
                val p = HeroPose.of(b, w, h)
                assertTrue(p.clipL >= -0.5f && p.clipL + p.clipW <= w + 0.5f && p.clipH <= h + 0.5f)
                assertEquals(b.l, p.tx + p.clipL * p.scale, 0.5f)   // tepi potongan tepat di tepi kotak
                assertEquals(b.w, p.clipW * p.scale, 0.5f); assertEquals(b.h, p.clipH * p.scale, 0.5f)
            }
    }

    @Test fun reversingMidwayKeepsPositionAndVelocity() {
        val s = HeroSpring(0f, 1f, 235f, 1f)
        repeat(8) { s.step(1f / 60f) }
        val x = s.x; val v = s.v
        assertTrue(v > 0f)
        s.target = 0f; s.k = 260f; s.zeta = 0.84f
        s.step(0.002f)
        assertTrue(kotlin.math.abs(s.x - x) < 0.03f)
        assertTrue("kecepatan tidak boleh dinolkan", s.v > v * 0.5f)
        repeat(240) { s.step(1f / 60f) }
        assertTrue(s.resting); assertEquals(0f, s.x, 0.002f)
    }

    @Test fun sameMotionAtAnyRefreshRateAndNoOvershootOnOpen() {
        fun at(hz: Int): Float { val s = HeroSpring(0f, 1f, 235f, 1f); repeat(hz / 5) { s.step(1f / hz) }; return s.x }
        assertEquals(at(60), at(120), 0.02f); assertEquals(at(90), at(60), 0.02f)
        val s = HeroSpring(0f, 1f, 235f, 1f); var n = 0; var max = 0f
        while (!s.resting && n < 600) { s.step(1f / 60f); max = maxOf(max, s.x); n++ }
        assertTrue("buka selesai dalam 0,75 dtk, nyatanya ${n / 60f}", n <= 45)
        assertTrue(max < 1.002f)
    }

    @Test fun partlyVisibleCardKeepsItsPlace() {
        val card = Box(720f, 700f, 520f, 470f)                 // menjorok 160 px keluar dari layar 1080
        val whole = FaceFit.of(card, 520f, 470f)
        assertEquals(1f, whole.scale, 1e-4f); assertEquals(720f, whole.tx, 0.01f); assertEquals(700f, whole.ty, 0.01f)
        val left = FaceFit.of(Box(-90f, 700f, 520f, 470f), 520f, 470f, offX = 90f)   // terpotong di kiri
        assertEquals(0f, left.tx, 0.01f)
    }

    @Test fun closingLandsWithoutLongTail() {
        val s = HeroSpring(1f, 0f, 260f, 0.84f); var n = 0
        while (!s.landed && n < 600) { s.step(1f / 60f); n++ }
        assertTrue("mendarat dalam 0,55 dtk, nyatanya ${n / 60f}", n <= 33)
        assertTrue(kotlin.math.abs(s.x) < 0.005f)
    }

    @Test fun lateFrameSlowsInsteadOfJumping() {
        val a = HeroSpring(0f, 1f, 235f, 1f); a.step(0.5f)
        val b = HeroSpring(0f, 1f, 235f, 1f); b.step(HeroSpring.MAX_DT)
        assertEquals(b.x, a.x, 1e-6f)
    }
}
