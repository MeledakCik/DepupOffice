package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Test

/** Modul 14: transisi daya/termal (test double tanpa perangkat) — turun seketika, naik bertahap dengan hysteresis. */
class PowerTest {
    private val NONE = 0; private val MODERATE = 2; private val SEVERE = 3; private val CRITICAL_T = 4

    @Test fun normalWhenNothingWrong() = assertEquals(Power.NORMAL, Power.Policy().update(false, NONE, 0))

    @Test fun powerSaveConstrains() = assertEquals(Power.CONSTRAINED, Power.Policy().update(true, NONE, 0))

    @Test fun thermalLevelsMapToTiers() {
        assertEquals(Power.CONSTRAINED, Power.Policy().update(false, MODERATE, 0))
        assertEquals(Power.CRITICAL, Power.Policy().update(false, SEVERE, 0))
        assertEquals(Power.CRITICAL, Power.Policy().update(false, CRITICAL_T, 0))
    }

    @Test fun degradesImmediatelyRecoversOnlyAfterStableWindow() {
        val p = Power.Policy(recoverMs = 30_000)
        assertEquals(Power.CRITICAL, p.update(false, SEVERE, 0))
        // suhu turun: belum langsung pulih (hysteresis)
        assertEquals(Power.CRITICAL, p.update(false, NONE, 1_000))
        assertEquals(Power.CRITICAL, p.update(false, NONE, 20_000))
        // setelah stabil 30 dtk: naik SATU tingkat dulu, bukan langsung normal
        assertEquals(Power.CONSTRAINED, p.update(false, NONE, 31_000))
        assertEquals(Power.CONSTRAINED, p.update(false, NONE, 40_000))
        assertEquals(Power.NORMAL, p.update(false, NONE, 61_000))
    }

    @Test fun flappingDoesNotOscillate() {
        val p = Power.Policy(recoverMs = 30_000)
        p.update(false, MODERATE, 0)
        // naik-turun cepat di sekitar ambang: tetap terbatas, tidak berganti mode tiap kejadian
        for (t in 1..10) {
            val lvl = p.update(false, if (t % 2 == 0) MODERATE else NONE, t * 1_000L)
            assertEquals(Power.CONSTRAINED, lvl)
        }
    }
}
