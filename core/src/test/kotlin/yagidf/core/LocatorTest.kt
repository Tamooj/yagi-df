package yagidf.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocatorTest {
    private val pattern = AntennaPattern.gaussian(beamwidth3dBDeg = 30.0, frontToBackDb = 20.0)
    private val stationPositions = listOf(Vec2(-300.0, 0.0), Vec2(300.0, 0.0), Vec2(0.0, -300.0))

    private fun perfectStation(id: String, pos: Vec2, target: Vec2, sigma: Double = 3.0) =
        Station(id, pos, Angles.bearingDeg(pos, target), sigma)

    @Test
    fun leastSquaresRecoversExactIntersection() {
        val target = Vec2(120.0, 480.0)
        val stations = stationPositions.mapIndexed { i, p -> perfectStation("S$i", p, target) }
        val fix = assertNotNull(LeastSquares.fix(stations))
        assertTrue((fix.position - target).norm() < 1e-6, "fix ${fix.position}")
        assertTrue(fix.rmsPerpendicularM < 1e-6)
        assertTrue(fix.minCrossingAngleDeg > 10.0)
    }

    @Test
    fun leastSquaresRejectsParallelBearings() {
        val a = Station("a", Vec2(0.0, 0.0), 45.0, 3.0)
        val b = Station("b", Vec2(100.0, 0.0), 45.0, 3.0)
        assertNull(LeastSquares.fix(listOf(a, b)))
    }

    @Test
    fun locatorFindsSourceFromPerfectBearings() {
        val target = Vec2(120.0, 480.0)
        val stations = stationPositions.mapIndexed { i, p -> perfectStation("S$i", p, target) }
        val fix = Locator.locate(stations, LocatorConfig(cellSizeM = 10.0, maxRangeM = 1200.0))
        val err = (fix.best - target).norm()
        println("Locator: perfect bearings, error %.1f m, 90%% region %.0f m^2".format(err, fix.regionAreaM2))
        assertTrue(err < 20.0, "error $err m")
        assertTrue(fix.inRegion(target))
    }

    @Test
    fun locatorWorksFromSimulatedSweeps() {
        val target = Vec2(-80.0, 520.0)
        val sim = Simulator(42)
        val stations = stationPositions.mapIndexedNotNull { i, p ->
            stationFromSweep("S$i", p, sim.sweep(p, SimSource(target), pattern), pattern)
        }
        val fix = Locator.locate(stations, LocatorConfig(cellSizeM = 10.0, maxRangeM = 1200.0))
        val err = (fix.best - target).norm()
        println("Locator: simulated sweeps, error %.1f m, 90%% region %.0f m^2".format(err, fix.regionAreaM2))
        assertTrue(err < 60.0, "error $err m")
        assertTrue(fix.inRegion(target))
    }

    /** A wrong bearing (reflection) at one of four stations should not drag the fix away. */
    @Test
    fun outlierBearingIsTolerated() {
        val target = Vec2(0.0, 500.0)
        val positions = stationPositions + Vec2(600.0, 300.0)
        val stations = positions.mapIndexed { i, p ->
            val bearing = Angles.bearingDeg(p, target) + if (i == 3) 45.0 else 0.0
            Station("S$i", p, bearing, 3.0)
        }
        val fix = Locator.locate(stations, LocatorConfig(cellSizeM = 10.0, maxRangeM = 1200.0))
        val err = (fix.best - target).norm()
        println("Locator: one 45 deg outlier, error %.1f m".format(err))
        assertTrue(err < 80.0, "error $err m")
    }

    /**
     * The headline check from DESIGN.md: does the 90% region hold the truth about 90% of the time?
     * This is the *idealised* case (simulator matches the model, independent noise), so the real
     * field test in Phase 5 matters more; this catches gross over- or under-confidence bugs.
     */
    @Test
    fun ninetyPercentRegionCoverage() {
        val cfg = LocatorConfig(cellSizeM = 10.0, maxRangeM = 1200.0)
        val trials = 100
        var hits = 0
        var errSum = 0.0
        var areaSum = 0.0
        for (t in 0 until trials) {
            val sim = Simulator(1000L + t)
            val target = Vec2(sim.uniform(-250.0, 250.0), sim.uniform(350.0, 700.0))
            val stations = stationPositions.mapIndexedNotNull { i, p ->
                stationFromSweep("S$i", p, sim.sweep(p, SimSource(target), pattern, noiseDb = 1.0, shadowDb = 3.0), pattern)
            }
            val fix = Locator.locate(stations, cfg)
            if (fix.inRegion(target)) hits++
            errSum += (fix.best - target).norm()
            areaSum += fix.regionAreaM2
        }
        val coverage = hits.toDouble() / trials
        println(
            "Coverage: %.2f of %d trials inside the 90%% region; mean error %.1f m; mean region area %.0f m^2"
                .format(coverage, trials, errSum / trials, areaSum / trials),
        )
        assertTrue(coverage >= 0.80, "coverage $coverage is overconfident")
        assertTrue(abs(errSum / trials) < 60.0)
    }
}
