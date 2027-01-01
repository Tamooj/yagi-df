package yagidf.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToneRangeTest {
    private fun feed(r: ToneRange, levels: List<Double>, t0: Double = 0.0, dt: Double = 0.07): Double {
        var t = t0
        for (l in levels) { r.update(l, t); t += dt }
        return t
    }

    private fun noise(n: Int, base: Double = -116.0, sim: Simulator = Simulator(5)) = List(n) { base + sim.gaussian() * 0.4 }

    @Test fun noiseAloneIsSilent() {
        val r = ToneRange()
        feed(r, noise(200))
        assertTrue(r.fraction(-116.0).isNaN())
        assertTrue(r.fraction(-114.5).isNaN())
    }

    @Test fun strongestIsTheHighestNoteAndFloorIsSilent() {
        val r = ToneRange()
        val lv = noise(150) + List(30) { -80.0 } + noise(150)
        feed(r, lv)
        assertTrue(r.fraction(-116.0).isNaN(), "floor must be silent")
        assertEquals(1.0, r.fraction(-80.0), 1e-9)
        val mid = r.fraction(-100.0)
        assertTrue(mid > 0.0 && mid < 1.0, "mid=$mid")
        assertTrue(r.fraction(-90.0) > mid)
    }

    @Test fun workAtAnyLevelNotJustTheWeakBand() {
        // A much noisier site with a much stronger signal: same behaviour, no fixed range needed.
        val r = ToneRange()
        feed(r, noise(200, base = -70.0) + List(30) { -20.0 } + noise(100, base = -70.0))
        assertTrue(r.fraction(-70.0).isNaN())
        assertEquals(1.0, r.fraction(-20.0), 1e-9)
        assertTrue(r.fraction(-45.0) in 0.3..0.7)
    }

    @Test fun lowCutIsAFewDbAboveTheFloor() {
        val r = ToneRange()
        feed(r, noise(150) + List(20) { -80.0 } + noise(150))
        assertTrue(r.fraction(r.floorDbm + 2.0).isNaN())
        assertTrue(!r.fraction(r.floorDbm + 4.0).isNaN())
    }

    @Test fun savedRangeIsUsedFromTheFirstReading() {
        val r = ToneRange(floorDbm = -116.0, topDbm = -60.0)
        r.update(-90.0, 0.0)
        assertTrue(!r.fraction(-90.0).isNaN())
        assertEquals(-116.0, r.floorDbm, 1e-9)
    }

    @Test fun topDriftsDownSlowlyAfterASpike() {
        val r = ToneRange()
        var t = feed(r, noise(150) + List(5) { -40.0 })
        t = feed(r, noise(400), t0 = t, dt = 0.1)         // 40 s of quiet
        assertTrue(r.topDbm < -40.0 - 8.0, "top=${r.topDbm}")
        assertTrue(r.topDbm > -40.0 - 15.0, "top=${r.topDbm}")
    }

    @Test fun fixedRangeMatchesTheOldBehaviour() {
        assertTrue(ToneRange.fixedFraction(-110.0).isNaN())
        assertEquals(1.0, ToneRange.fixedFraction(-30.0), 1e-9)
        assertEquals(0.5, ToneRange.fixedFraction(-72.5), 1e-9)
    }
}
