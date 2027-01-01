package yagidf.core

import kotlin.test.Test
import kotlin.test.assertEquals

class GeoTest {
    @Test
    fun localFrameRoundTrips() {
        val frame = LocalFrame(LatLon(40.0, -105.0))
        val p = LatLon(40.01, -104.98)
        val back = frame.toLatLon(frame.toLocal(p))
        assertEquals(p.latDeg, back.latDeg, 1e-9)
        assertEquals(p.lonDeg, back.lonDeg, 1e-9)
    }

    @Test
    fun localFrameScaleIsRoughlyRight() {
        val frame = LocalFrame(LatLon(40.0, -105.0))
        val north = frame.toLocal(LatLon(40.01, -105.0))
        assertEquals(0.0, north.x, 1e-6)
        assertEquals(1112.0, north.y, 5.0)          // ~111.2 km per degree of latitude
        val east = frame.toLocal(LatLon(40.0, -104.99))
        assertEquals(852.0, east.x, 6.0)            // cos(40 deg) * 111.3 km per degree of longitude
    }

    @Test
    fun compassBearingsAreClockwiseFromNorth() {
        val o = Vec2(0.0, 0.0)
        assertEquals(0.0, Angles.bearingDeg(o, Vec2(0.0, 10.0)), 1e-9)
        assertEquals(90.0, Angles.bearingDeg(o, Vec2(10.0, 0.0)), 1e-9)
        assertEquals(180.0, Angles.bearingDeg(o, Vec2(0.0, -10.0)), 1e-9)
        assertEquals(270.0, Angles.bearingDeg(o, Vec2(-10.0, 0.0)), 1e-9)
    }

    @Test
    fun angleWrapping() {
        assertEquals(-170.0, Angles.wrap180(190.0), 1e-9)
        assertEquals(170.0, Angles.wrap180(-190.0), 1e-9)
        assertEquals(-180.0, Angles.wrap180(180.0), 1e-9)
        assertEquals(350.0, Angles.wrap360(-10.0), 1e-9)
        assertEquals(10.0, Angles.wrap360(370.0), 1e-9)
    }
}
