package yagidf.core

import kotlin.test.Test
import kotlin.test.assertEquals

class PatternTest {
    private val pattern = AntennaPattern.gaussian(beamwidth3dBDeg = 30.0, frontToBackDb = 20.0)

    @Test
    fun boresightIsZeroDb() {
        assertEquals(0.0, pattern.relDbAt(0.0), 1e-9)
    }

    @Test
    fun minusThreeDbAtHalfBeamwidth() {
        assertEquals(-3.0, pattern.relDbAt(15.0), 0.05)
        assertEquals(-3.0, pattern.relDbAt(-15.0), 0.05)
        assertEquals(30.0, pattern.beamwidthDeg(3.0), 0.5)
    }

    @Test
    fun floorsAtFrontToBack() {
        assertEquals(-20.0, pattern.relDbAt(180.0), 1e-9)
        assertEquals(-20.0, pattern.relDbAt(120.0), 1e-9)
    }

    @Test
    fun interpolatesAndWraps() {
        assertEquals(pattern.relDbAt(-10.0), pattern.relDbAt(350.0), 1e-9)
        assertEquals(pattern.relDbAt(7.5), (pattern.relDbAt(7.0) + pattern.relDbAt(8.0)) / 2, 0.05)
    }

    @Test
    fun unsortedTablesWork() {
        val p = AntennaPattern(doubleArrayOf(90.0, -90.0, 0.0, 180.0), doubleArrayOf(-12.0, -12.0, 0.0, -25.0))
        assertEquals(0.0, p.relDbAt(0.0), 1e-9)
        assertEquals(-6.0, p.relDbAt(45.0), 1e-9)
        assertEquals(-18.5, p.relDbAt(135.0), 1e-9)
        assertEquals(-25.0, p.relDbAt(-180.0), 1e-9)
    }
}
