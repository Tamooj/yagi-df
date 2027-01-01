package yagidf.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CalibrationTest {
    private val truth = AntennaPattern.gaussian(50.0, 20.0, 1.0)   // 3 dB width 50, 10 dB width about 91, F/B 20
    private val sourceBearing = 123.0

    /** A swing past the source: the recorded level lags the recorded heading by [lagSec] (as with a slow link). */
    private fun swing(
        sim: Simulator, fromDeg: Double, toDeg: Double, rateDegPerSec: Double,
        lagSec: Double = 0.0, noiseDb: Double = 0.5, levelOffsetDb: Double = -60.0, sampleHz: Double = 10.0,
    ): CalPass {
        val dir = if (toDeg >= fromDeg) 1.0 else -1.0
        val dur = abs(toDeg - fromDeg) / rateDegPerSec
        val count = (dur * sampleHz).toInt()
        val samples = (0 until count).map { i ->
            val t = i / sampleHz
            val heading = fromDeg + dir * rateDegPerSec * t
            val effective = heading - dir * rateDegPerSec * lagSec     // the level reflects where the boom was lagSec ago
            SweepSample(Angles.wrap360(heading), levelOffsetDb + truth.relDbAt(effective - sourceBearing) + sim.gaussian() * noiseDb)
        }
        return CalPass(samples, dur)
    }

    private fun abs(x: Double) = Math.abs(x)

    @Test fun arcPassesRecoverBearingWidthAndLag() {
        val sim = Simulator(11)
        val lag = 0.3
        val passes = listOf(
            swing(sim, sourceBearing - 90, sourceBearing + 90, 30.0, lag, levelOffsetDb = -60.0),
            swing(sim, sourceBearing + 90, sourceBearing - 90, 30.0, lag, levelOffsetDb = -60.6),
            swing(sim, sourceBearing - 90, sourceBearing + 90, 30.0, lag, levelOffsetDb = -59.7),
            swing(sim, sourceBearing + 90, sourceBearing - 90, 30.0, lag, levelOffsetDb = -60.2),
        )
        val r = assertNotNull(CalibrationBuilder.build(passes))
        assertEquals(sourceBearing, r.sourceBearingDeg, 1.0)
        assertNotNull(r.lagSec)
        assertEquals(lag, r.lagSec!!, 0.08)
        assertEquals(50.0, r.beamwidth3dB!!, 4.0)
        assertNull(r.frontToBackDb)                       // rear not swept
        assertTrue(r.warnings.any { it.contains("Rear sector") })
        assertTrue(r.repeatabilityDb < 1.2, "repeatability ${r.repeatabilityDb}")
        assertEquals(4, r.passes)
    }

    @Test fun fullCirclePassesGiveFrontToBackAndTenDbWidth() {
        val sim = Simulator(5)
        val passes = listOf(
            swing(sim, 0.0, 360.0, 30.0, sampleHz = 20.0, levelOffsetDb = -55.0),
            swing(sim, 360.0, 0.0, 30.0, sampleHz = 20.0, levelOffsetDb = -55.4),
            swing(sim, 0.0, 360.0, 30.0, sampleHz = 20.0, levelOffsetDb = -54.8),
        )
        val r = assertNotNull(CalibrationBuilder.build(passes))
        assertEquals(sourceBearing, r.sourceBearingDeg, 1.5)
        assertEquals(50.0, r.beamwidth3dB!!, 4.0)
        assertEquals(91.3, r.beamwidth10dB!!, 6.0)
        assertEquals(20.0, r.frontToBackDb!!, 2.0)
        assertTrue(r.coverageDeg > 340.0)
        assertTrue(r.warnings.none { it.contains("Rear sector") })
    }

    @Test fun oneDirectionWarnsAboutUnmeasuredLag() {
        val sim = Simulator(3)
        val r = assertNotNull(CalibrationBuilder.build(listOf(swing(sim, sourceBearing - 90, sourceBearing + 90, 30.0))))
        assertNull(r.lagSec)
        assertTrue(r.warnings.any { it.contains("Lag not measured") })
        assertTrue(r.warnings.any { it.contains("Only one pass") })
    }

    @Test fun referenceDriftIsReported() {
        val sim = Simulator(8)
        val p = listOf(swing(sim, sourceBearing - 90, sourceBearing + 90, 30.0), swing(sim, sourceBearing + 90, sourceBearing - 90, 30.0))
        val r = assertNotNull(CalibrationBuilder.build(p, referenceBeforeDb = -50.0, referenceAfterDb = -52.5))
        assertEquals(-2.5, r.referenceDriftDb!!, 1e-9)
        assertTrue(r.warnings.any { it.contains("source drift") })
    }

    @Test fun tooLittleDataGivesNothing() {
        assertNull(CalibrationBuilder.build(listOf(CalPass(listOf(SweepSample(0.0, -80.0))))))
    }

    @Test fun builtProfileWorksInTheFitterAndSurvivesSaving() {
        val sim = Simulator(21)
        val cal = listOf(
            swing(sim, sourceBearing - 90, sourceBearing + 90, 30.0, 0.2),
            swing(sim, sourceBearing + 90, sourceBearing - 90, 30.0, 0.2),
            swing(sim, sourceBearing - 90, sourceBearing + 90, 30.0, 0.2),
            swing(sim, sourceBearing + 90, sourceBearing - 90, 30.0, 0.2),
        )
        val r = assertNotNull(CalibrationBuilder.build(cal))
        val profile = r.toProfile("test yagi", "2027-01-02", 462.5875, 460.0, 466.0,
            setup = CalibrationSetup(sourceRadio = "Baofeng", pads = listOf(PadInfo("rx", "40 dB", 40.0))))
        val back = AntennaProfile.fromJson(profile.toJson())
        assertEquals(4, back.quality!!.passes)
        // Use the measured pattern to find a source that the truth pattern produces at 40 degrees.
        val field = (0 until 181).map { i ->
            val h = 40.0 - 90.0 + i
            SweepSample(Angles.wrap360(h), -70.0 + truth.relDbAt(h - 40.0) + sim.gaussian() * 0.5)
        }
        val fit = assertNotNull(SweepFitter.fit(field, back.patternFor(462.5875).pattern))
        assertEquals(40.0, fit.bearingDeg, 2.0)
    }

    @Test fun frontToBackUsesTheStrongestRearLobe() {
        val angles = (-180..178 step 2).map { it.toDouble() }
        val rel = angles.map { a -> when {
            Math.abs(a) < 30 -> -Math.abs(a) / 10.0
            Math.abs(a) > 170 -> -12.0       // a rear lobe 12 dB down
            else -> -30.0
        } }
        val p = AntennaProfile("x", "", bands = listOf(ProfileBand(100.0, 99.0, 101.0, listOf(PatternCut("azimuth", angles, rel)))))
        assertEquals(12.0, p.frontToBackDb(100.0), 0.6)
    }
}
