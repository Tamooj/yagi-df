package yagidf.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SweepFitterTest {
    private val pattern = AntennaPattern.gaussian(beamwidth3dBDeg = 30.0, frontToBackDb = 20.0)
    private val station = Vec2(0.0, 0.0)
    private val sourcePos = Vec2(300.0, 500.0)
    private val truth = Angles.bearingDeg(station, sourcePos)

    @Test
    fun recoversBearingFromNoisyArcSweeps() {
        var worst = 0.0
        for (seed in 1L..20L) {
            val samples = Simulator(seed).sweep(station, SimSource(sourcePos), pattern, noiseDb = 1.0)
            val fit = assertNotNull(SweepFitter.fit(samples, pattern))
            val err = abs(Angles.wrap180(fit.bearingDeg - truth))
            worst = max(worst, err)
            assertTrue(fit.sigmaDeg in 0.9..6.0, "seed $seed: implausible sigma ${fit.sigmaDeg}")
        }
        println("SweepFitter: worst bearing error over 20 seeds = %.2f deg (true bearing %.1f)".format(worst, truth))
        assertTrue(worst < 3.0, "worst error $worst deg")
    }

    @Test
    fun peakLevelMatchesSimulatedBoresightLevel() {
        val src = SimSource(sourcePos, refLevelDb = 0.0, pathLossExponent = 3.0)
        val samples = Simulator(7).sweep(station, src, pattern, noiseDb = 0.5)
        val fit = assertNotNull(SweepFitter.fit(samples, pattern))
        val expected = 0.0 - 30.0 * kotlin.math.log10((sourcePos - station).norm())
        assertTrue(abs(fit.peakLevelDb - expected) < 1.0, "peak ${fit.peakLevelDb} vs expected $expected")
    }

    @Test
    fun tooFewSamplesGivesNoFit() {
        assertNull(SweepFitter.fit(listOf(SweepSample(0.0, -50.0), SweepSample(1.0, -51.0)), pattern))
    }
}
