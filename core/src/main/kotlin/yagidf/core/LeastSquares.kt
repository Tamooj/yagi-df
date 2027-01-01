package yagidf.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sqrt

data class LsFix(
    val position: Vec2,
    /** RMS perpendicular distance from the fix to the bearing lines, metres. */
    val rmsPerpendicularM: Double,
    /** Smallest angle between any two bearing lines, degrees. Small = weak geometry. */
    val minCrossingAngleDeg: Double,
)

/**
 * Plain weighted least-squares intersection of bearing lines (each treated as an infinite line).
 * A cheap cross-check on the likelihood locator; it has no outlier handling.
 */
object LeastSquares {
    fun fix(stations: List<Station>): LsFix? {
        if (stations.size < 2) return null
        var a11 = 0.0; var a12 = 0.0; var a22 = 0.0
        var b1 = 0.0; var b2 = 0.0
        for (s in stations) {
            val u = Angles.unit(s.bearingDeg)
            val nx = u.y      // normal to the line
            val ny = -u.x
            val sigRad = Math.toRadians(s.bearingSigmaDeg).coerceAtLeast(1e-3)
            val w = 1.0 / (sigRad * sigRad)
            val np = nx * s.position.x + ny * s.position.y
            a11 += w * nx * nx
            a12 += w * nx * ny
            a22 += w * ny * ny
            b1 += w * nx * np
            b2 += w * ny * np
        }
        val det = a11 * a22 - a12 * a12
        if (abs(det) < 1e-9 * (a11 + a22) * (a11 + a22)) return null   // (nearly) parallel lines
        val x = (a22 * b1 - a12 * b2) / det
        val y = (a11 * b2 - a12 * b1) / det
        val p = Vec2(x, y)

        var sumSq = 0.0
        for (s in stations) {
            val u = Angles.unit(s.bearingDeg)
            val r = u.y * (p.x - s.position.x) - u.x * (p.y - s.position.y)
            sumSq += r * r
        }

        var minAngle = 90.0
        for (i in stations.indices) for (j in i + 1 until stations.size) {
            val ui = Angles.unit(stations[i].bearingDeg)
            val uj = Angles.unit(stations[j].bearingDeg)
            val cross = abs(ui.x * uj.y - ui.y * uj.x).coerceIn(0.0, 1.0)
            minAngle = minOf(minAngle, Math.toDegrees(asin(cross)))
        }
        return LsFix(p, sqrt(sumSq / stations.size), minAngle)
    }
}
