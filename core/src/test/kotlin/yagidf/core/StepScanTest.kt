package yagidf.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StepScanTest {
    private val pattern = AntennaPattern.gaussian(60.0, 20.0)

    /** Operator holds each angle for [hold] s, then takes [move] s to turn to the next one. */
    private fun run(angles: List<Double>, bearing: Double, hold: Double = 4.0, move: Double = 1.5, seed: Long = 4): Pair<List<LevelBlock>, List<HeadingSample>> {
        val sim = Simulator(seed)
        val hs = ArrayList<HeadingSample>()
        val ls = ArrayList<LevelBlock>()
        var t = 0.0
        var prev = angles.first()
        for (a in angles) {
            // turning
            var k = 0
            while (k < (move * 100).toInt()) {
                val f = k / (move * 100)
                val h = Angles.wrap360(prev + f * Angles.wrap180(a - prev))
                hs += HeadingSample(t, h + sim.gaussian() * 0.2)
                if (k % 5 == 0) ls += LevelBlock(t + 0.02, -60.0 + pattern.relDbAt(h - bearing) + sim.gaussian() * 0.6)
                t += 0.01; k++
            }
            // holding
            k = 0
            while (k < (hold * 100).toInt()) {
                hs += HeadingSample(t, Angles.wrap360(a + sim.gaussian() * 0.2))
                if (k % 5 == 0) ls += LevelBlock(t + 0.02, -60.0 + pattern.relDbAt(a - bearing) + sim.gaussian() * 0.6)
                t += 0.01; k++
            }
            prev = a
        }
        return ls to hs
    }

    @Test fun findsEveryHoldAndItsLevel() {
        val angles = (0 until 24).map { Angles.wrap360(10.0 + it * 15.0) }
        val (l, h) = run(angles, bearing = 64.0)
        val steps = StepScan.extract(l, h)
        assertEquals(24, steps.size, steps.map { it.headingDeg.toInt() }.toString())
        for ((s, a) in steps.zip(angles)) {
            assertTrue(abs(Angles.wrap180(s.headingDeg - a)) < 1.0, "heading ${s.headingDeg} vs $a")
            assertEquals(-60.0 + pattern.relDbAt(a - 64.0), s.levelDb, 1.0)
            assertTrue(s.headingSdDeg < 0.6 && s.blocks >= 20)
        }
    }

    @Test fun aContinuousSwingHasNoHolds() {
        val sim = Simulator(1)
        val hs = (0..3000).map { HeadingSample(it / 100.0, Angles.wrap360(60.0 * Math.sin(it / 100.0 * 1.2))) }
        val ls = (0 until 600).map { LevelBlock(it / 20.0, -60.0 + sim.gaussian()) }
        assertTrue(StepScan.extract(ls, hs).isEmpty())
    }

    @Test fun shortPausesAreIgnored() {
        val (l, h) = run(listOf(0.0, 20.0, 40.0), bearing = 20.0, hold = 0.3, move = 1.0)   // first angle has no turn before it: still under 2 s
        assertTrue(StepScan.extract(l, h).isEmpty())
    }

    @Test fun holdsAcrossNorthAreOneHoldEach() {
        val (l, h) = run(listOf(350.0, 5.0, 20.0), bearing = 0.0)
        val s = StepScan.extract(l, h)
        assertEquals(3, s.size)
        assertTrue(abs(Angles.wrap180(s[0].headingDeg - 350.0)) < 1.0)
    }
}
