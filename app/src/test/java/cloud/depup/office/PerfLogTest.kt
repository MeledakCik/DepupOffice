package cloud.depup.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Modul 16: persentil & regresi di aplikasi = definisi di tools/perf/compare.py (nearest-rank). */
class PerfLogTest {
    @Test fun nearestRankPercentiles() {
        val v = FloatArray(100) { (100 - it).toFloat() }   // tidak terurut
        val s = PerfLog.summarize(v, 100)!!
        assertEquals(50f, s.p50); assertEquals(95f, s.p95); assertEquals(99f, s.p99); assertEquals(100, s.n)
    }

    @Test fun usesOnlyFirstNSamples() {
        val v = floatArrayOf(1f, 2f, 3f, 999f)
        assertEquals(3f, PerfLog.summarize(v, 3)!!.p95)
        assertNull(PerfLog.summarize(v, 0))
    }

    @Test fun regressionPercent() {
        assertEquals(12.0, PerfLog.regressionPct(100.0, 112.0), 1e-9)
        assertEquals(-10.0, PerfLog.regressionPct(100.0, 90.0), 1e-9)
        assertEquals(0.0, PerfLog.regressionPct(0.0, 5.0), 1e-9)
    }
}
