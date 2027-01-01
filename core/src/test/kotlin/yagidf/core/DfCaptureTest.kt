package yagidf.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DfCaptureTest {
    private val pattern = AntennaPattern.gaussian(50.0, 20.0)

    /** Heading swings +-60 deg round [centre] at 0.2 Hz. Levels are stamped [delay] late and have noise. */
    private fun run(bearing: Double, centre: Double, delay: Double, seconds: Double = 20.0, noiseDb: Double = 0.5, seed: Long = 5): Pair<List<LevelBlock>, List<HeadingSample>> {
        val sim = Simulator(seed)
        fun hd(t: Double) = Angles.wrap360(centre + 60.0 * sin(2 * PI * 0.2 * t))
        val headings = (0..(seconds * 100).toInt()).map { HeadingSample(it / 100.0, hd(it / 100.0)) }
        val levels = (0 until (seconds * 20).toInt()).map { i ->
            val t = i / 20.0
            val trueT = t - delay                          // the level was measured this long before its stamp
            LevelBlock(t, -60.0 + pattern.relDbAt(hd(trueT) - bearing) + sim.gaussian() * noiseDb)
        }.filter { it.tSec - delay >= 0 }
        return levels to headings
    }

    @Test fun findsBearingAndDelay() {
        val (l, h) = run(bearing = 130.0, centre = 120.0, delay = 0.25)
        val r = assertNotNull(DfCapture.solve(l, h, pattern, padDb = 40.0))
        assertEquals(130.0, r.fit.bearingDeg, 1.5)
        assertEquals(0.25, r.levelDelaySec, 0.05)
        assertTrue(r.rmsAtZeroDelayDb > r.fit.rmsResidualDb, "delay correction should improve the fit")
        assertEquals(-60.0 + 40.0, r.peakEffectiveDbm, 1.5)   // pad added back
        assertTrue(r.warnings.isEmpty(), r.warnings.toString())
    }

    @Test fun worksAcrossNorth() {
        val (l, h) = run(bearing = 5.0, centre = 355.0, delay = 0.1, seed = 8)
        val r = assertNotNull(DfCapture.solve(l, h, pattern, 0.0))
        assertEquals(5.0, Angles.wrap180(r.fit.bearingDeg - 5.0) + 5.0, 1.5)
    }

    @Test fun oneWayCircleDoesNotTradeDelayForBearing() {
        // Real beam (70 deg wide) is wider than the assumed 50 deg. A free delay used to absorb the mismatch.
        val wide = AntennaPattern.gaussian(70.0, 25.0)
        val sim = Simulator(11)
        val rate = 30.0
        fun hd(t: Double) = Angles.wrap360(rate * t)
        val headings = (0..1200).map { HeadingSample(it / 100.0, hd(it / 100.0)) }
        val levels = (0 until 240).map { i ->
            val t = i / 20.0
            LevelBlock(t + 0.02, -60.0 + wide.relDbAt(hd(t) - 200.0) + sim.gaussian() * 1.0)
        }
        val r = assertNotNull(DfCapture.solve(levels, headings, pattern, 0.0))
        assertTrue(r.levelDelaySec <= 0.04 + 1e-9, "delay ${r.levelDelaySec}")
        assertEquals(200.0, r.fit.bearingDeg, 3.0)
        assertTrue(r.warnings.any { it.contains("One-way sweep") }, r.warnings.toString())
    }

    @Test fun reversalIsDetected() {
        assertTrue(DfCapture.reverses((0..2000).map { HeadingSample(it / 100.0, Angles.wrap360(90 + 60 * sin(2 * PI * 0.2 * it / 100.0))) }))
        assertTrue(!DfCapture.reverses((0..1200).map { HeadingSample(it / 100.0, Angles.wrap360(30.0 * it / 100.0)) }))
    }

    @Test fun floorLevelReadingsDoNotDragTheFit() {
        // Weak source: the real beam is 22 dB above a -114 dBm floor, and the back half of the circle is just floor.
        val wide = AntennaPattern.gaussian(65.0, 40.0)
        val sim = Simulator(21)
        fun hd(t: Double) = Angles.wrap360(30.0 * t)
        val headings = (0..1200).map { HeadingSample(it / 100.0, hd(it / 100.0)) }
        val levels = (0 until 240).map { i ->
            val t = i / 20.0
            val lvl = -92.0 + wide.relDbAt(hd(t) - 115.0) + sim.gaussian() * 1.0
            LevelBlock(t + 0.02, 10 * Math.log10(Math.pow(10.0, lvl / 10) + Math.pow(10.0, -114.0 / 10)))   // signal + floor, in power
        }
        val r = assertNotNull(DfCapture.solve(levels, headings, AntennaPattern.gaussian(65.0, 20.0), 0.0))
        assertEquals(115.0, r.fit.bearingDeg, 6.0)
        assertTrue(r.warnings.any { it.contains("noise floor") }, r.warnings.toString())
    }

    @Test fun noSignalIsFlagged() {
        val sim = Simulator(2)
        val h = (0..2000).map { HeadingSample(it / 100.0, Angles.wrap360(90 + 60 * sin(2 * PI * 0.2 * it / 100.0))) }
        val l = (0 until 400).map { LevelBlock(it / 20.0, -110.0 + sim.gaussian() * 0.5) }
        val r = assertNotNull(DfCapture.solve(l, h, pattern, 40.0))
        assertTrue(r.warnings.any { it.contains("no clear beam") }, r.warnings.toString())
    }

    @Test fun smallSwingIsFlagged() {
        val sim = Simulator(3)
        val h = (0..2000).map { HeadingSample(it / 100.0, 100.0 + 10.0 * sin(2 * PI * 0.2 * it / 100.0)) }
        val l = (0 until 400).map { LevelBlock(it / 20.0, -60.0 + pattern.relDbAt(100.0 - 100.0) + sim.gaussian()) }
        val r = assertNotNull(DfCapture.solve(l, h, pattern, 0.0))
        assertTrue(r.warnings.any { it.contains("swept only") }, r.warnings.toString())
    }

    @Test fun tooLittleDataGivesNothing() {
        assertNull(DfCapture.solve(emptyList(), emptyList(), pattern, 0.0))
    }

    @Test fun blockAverageIsInPowerAndTimedAtTheMiddle() {
        val scan = RawScan(DoubleArray(400) { if (it % 2 == 0) -40.0 else -60.0 }, 0.0, 1.0, 1.0 + 399 / 1000.0)  // 1000 points/s
        val b = DfCapture.blockAverage(scan, 200)
        assertEquals(2, b.size)
        // power mean of -40 and -60 dBm is about -43.0 dBm, not the -50 a dB average would give
        assertEquals(-43.0, b[0].dbm, 0.1)
        assertEquals(1.0 + 100 / 1000.0, b[0].tSec, 1e-6)
        assertEquals(1.0 + 300 / 1000.0, b[1].tSec, 1e-6)
    }

    @Test fun headingInterpolationCrossesNorthTheShortWay() {
        val h = listOf(HeadingSample(0.0, 350.0), HeadingSample(1.0, 10.0), HeadingSample(2.0, 30.0))
        val s = DfCapture.pair(listOf(LevelBlock(0.5, -50.0), LevelBlock(3.0, -50.0)), h, 0.0, 0.0)
        assertEquals(1, s.size)                       // the level at 3.0 s is outside the heading record
        assertTrue(abs(Angles.wrap180(s[0].headingDeg - 0.0)) < 1e-6, "got ${s[0].headingDeg}")
    }
}
