package yagidf.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PeaksTest {
    private fun sweep(carriers: List<Pair<Double, Double>>, start: Double = 449e6, stop: Double = 451e6, n: Int = 400, seed: Long = 3): DoubleArray {
        val sim = Simulator(seed)
        return DoubleArray(n) { i ->
            val f = start + (stop - start) * i / (n - 1)
            var mw = Math.pow(10.0, (-115.0 + sim.gaussian() * 0.5) / 10)
            for ((fc, lvl) in carriers) mw += Math.pow(10.0, lvl / 10) * exp(-Math.pow((f - fc) / 5_000.0, 2.0))   // ~10 kHz wide
            10 * Math.log10(mw)
        }
    }

    @Test fun findsCarriersAndRanksThemByLevel() {
        val p = PeakFinder.find(sweep(listOf(450_012_500.0 to -80.0, 449_600_000.0 to -95.0, 450_700_000.0 to -100.0)), 449e6, 451e6)
        assertEquals(3, p.size)
        assertTrue(abs(p[0].freqHz - 450_012_500.0) < 2_000, "got ${p[0].freqHz}")
        assertTrue(abs(p[1].freqHz - 449_600_000.0) < 2_000)
        assertEquals(-80.0, p[0].levelDbm, 1.5)
        assertTrue(p[0].aboveFloorDb > 30)
    }

    @Test fun plainNoiseHasNoPeaks() {
        assertTrue(PeakFinder.find(sweep(emptyList()), 449e6, 451e6).isEmpty())
    }

    @Test fun nearbyPeaksAreMerged() {
        val p = PeakFinder.find(sweep(listOf(450_000_000.0 to -80.0, 450_004_000.0 to -85.0)), 449e6, 451e6)
        assertEquals(1, p.size)
    }
}
