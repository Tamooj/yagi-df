package yagidf.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A point or offset in a local east/north frame, in metres. x = east, y = north. */
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec2(x * k, y * k)
    fun dot(o: Vec2) = x * o.x + y * o.y
    fun norm() = hypot(x, y)
}

data class LatLon(val latDeg: Double, val lonDeg: Double)

/**
 * Local east/north metre frame around an origin (equirectangular approximation).
 * Error is well under 1% over a few kilometres, which is far below GPS and bearing error.
 */
class LocalFrame(val origin: LatLon) {
    private val latRad = Math.toRadians(origin.latDeg)
    private val mPerDegLat = 111132.92 - 559.82 * cos(2 * latRad) + 1.175 * cos(4 * latRad)
    private val mPerDegLon = 111412.84 * cos(latRad) - 93.5 * cos(3 * latRad)

    fun toLocal(p: LatLon) = Vec2(
        (p.lonDeg - origin.lonDeg) * mPerDegLon,
        (p.latDeg - origin.latDeg) * mPerDegLat,
    )

    fun toLatLon(v: Vec2) = LatLon(
        origin.latDeg + v.y / mPerDegLat,
        origin.lonDeg + v.x / mPerDegLon,
    )
}

/** Compass-angle helpers. Bearings are degrees clockwise from north (0 = N, 90 = E). */
object Angles {
    /** Wrap to [-180, 180). */
    fun wrap180(deg: Double): Double {
        var a = deg % 360.0
        if (a >= 180.0) a -= 360.0
        if (a < -180.0) a += 360.0
        return a
    }

    /** Wrap to [0, 360). */
    fun wrap360(deg: Double): Double {
        val a = deg % 360.0
        return if (a < 0) a + 360.0 else a
    }

    /** Compass bearing from one local point to another. */
    fun bearingDeg(from: Vec2, to: Vec2): Double =
        wrap360(Math.toDegrees(atan2(to.x - from.x, to.y - from.y)))

    /** Unit vector (east, north) pointing along a compass bearing. */
    fun unit(bearingDeg: Double): Vec2 {
        val r = Math.toRadians(bearingDeg)
        return Vec2(sin(r), cos(r))
    }
}
