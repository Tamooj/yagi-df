package yagidf.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SwingTest {
    private fun heading(t: Double, centre: Double) = centre + 45.0 * sin(2 * PI * 0.25 * t)
    private fun rate(t: Double) = 45.0 * 2 * PI * 0.25 * cos(2 * PI * 0.25 * t)

    private fun series(
        centre: Double, seconds: Double, lag: Double, gyroBias: Double, compassHz: Double = 47.0, gyroHz: Double = 47.5, seed: Long = 1,
    ): Pair<List<TimedValue>, List<TimedValue>> {
        val sim = Simulator(seed)
        val comp = (0 until (seconds * compassHz).toInt()).map { i ->
            val t = i / compassHz
            TimedValue(t, Angles.wrap360(heading(t - lag, centre) + sim.gaussian() * 0.3))
        }
        val gyro = (0 until (seconds * gyroHz).toInt()).map { i ->
            val t = 0.004 + i / gyroHz
            TimedValue(t, rate(t) + gyroBias + sim.gaussian() * 0.5)
        }
        return comp to gyro
    }

    @Test fun measuresCompassLagArcAndDrift() {
        val (c, g) = series(centre = 90.0, seconds = 12.0, lag = 0.12, gyroBias = 0.2)
        val s = assertNotNull(SwingAnalysis.analyze(c, g))
        assertEquals(0.12, s.compassLagSec!!, 0.02)
        assertTrue(s.lagCorrelation > 0.95, "corr ${s.lagCorrelation}")
        assertEquals(90.0, s.arcDeg, 3.0)
        assertEquals(47.0, s.compassHz, 1.0)
        assertEquals(0.2, abs(s.gyroDriftDps), 0.1)        // gyro bias shows up as a drift of compass minus gyro
        assertTrue(s.residualRmsDeg < 1.0, "rms ${s.residualRmsDeg}")
        assertTrue(s.peakRateDps in 60.0..80.0, "peak ${s.peakRateDps}")
    }

    @Test fun worksAcrossNorth() {
        val (c, g) = series(centre = 0.0, seconds = 12.0, lag = 0.05, gyroBias = 0.0, seed = 7)
        assertTrue(c.any { it.value > 300.0 } && c.any { it.value < 60.0 })   // really wraps 0/360
        val s = assertNotNull(SwingAnalysis.analyze(c, g))
        assertEquals(0.05, s.compassLagSec!!, 0.02)
        assertEquals(90.0, s.arcDeg, 3.0)
    }

    @Test fun aLaggyCompassIsFlagged() {
        val (c, g) = series(centre = 200.0, seconds = 12.0, lag = 0.3, gyroBias = 0.0, seed = 3)
        val s = assertNotNull(SwingAnalysis.analyze(c, g))
        assertEquals(0.3, s.compassLagSec!!, 0.03)
        assertTrue(s.warnings.any { it.contains("off the gyro") })
    }

    @Test fun noMotionGivesNoLagAndSaysSo() {
        val sim = Simulator(9)
        val c = (0 until 600).map { TimedValue(it / 47.0, 120.0 + sim.gaussian() * 0.2) }
        val g = (0 until 600).map { TimedValue(it / 47.0, sim.gaussian() * 0.3) }
        val s = assertNotNull(SwingAnalysis.analyze(c, g))
        assertNull(s.compassLagSec)
        assertTrue(s.warnings.any { it.contains("Not enough steady swinging") })
        assertTrue(s.warnings.any { it.contains("only") })
    }

    @Test fun tooShortOrTooFewSamplesGivesNothing() {
        val (c, g) = series(90.0, 1.0, 0.0, 0.0)
        assertNull(SwingAnalysis.analyze(c, g))
        assertNull(SwingAnalysis.analyze(c.take(5), g.take(5)))
    }

    @Test fun unwrapRemovesJumps() {
        val u = SwingAnalysis.unwrap(listOf(350.0, 355.0, 2.0, 8.0, 3.0))
        assertEquals(listOf(350.0, 355.0, 362.0, 368.0, 363.0), u)
    }
}
