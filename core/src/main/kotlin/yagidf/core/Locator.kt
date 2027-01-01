package yagidf.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * One station's contribution: where we stood, the fitted bearing to the source, how sure we are,
 * and the (effective, pad-compensated) level at boresight.
 */
data class Station(
    val id: String,
    val position: Vec2,
    val bearingDeg: Double,
    val bearingSigmaDeg: Double,
    val levelDb: Double? = null,
    val positionSigmaM: Double = 5.0,
)

data class Bounds(val minX: Double, val maxX: Double, val minY: Double, val maxY: Double)

data class LocatorConfig(
    /** Grid cell size; enlarged automatically if the grid would exceed [maxCells]. */
    val cellSizeM: Double = 10.0,
    /** Search this far beyond the stations' bounding box (ignored if [bounds] is set). */
    val maxRangeM: Double = 1500.0,
    val bounds: Bounds? = null,
    val maxCells: Int = 400_000,
    /** Path-loss exponent for the signal term: 2 free space, 3-4 built-up. */
    val pathLossExponent: Double = 3.0,
    /** Shadowing/multipath scatter for the signal term. */
    val shadowSigmaDb: Double = 7.0,
    val useSignal: Boolean = true,
    /** Chance a station's bearing is simply wrong (reflection). Gives heavy tails to the bearing term. */
    val outlierProb: Double = 0.1,
    /** Bearing sigma floor: compass, mounting and pattern-model errors the sweep fit cannot see. */
    val minBearingSigmaDeg: Double = 3.0,
    /** Mass of the reported credible region (the "lozenge"). */
    val credibleMass: Double = 0.9,
)

class FixResult(
    val bounds: Bounds,
    val nx: Int,
    val ny: Int,
    val cellSizeM: Double,
    /** Posterior probability per cell (row-major, index = iy * nx + ix); sums to 1. */
    val posterior: DoubleArray,
    /** Cells inside the credible region. */
    val region: BooleanArray,
    val best: Vec2,
    val mean: Vec2,
    val regionAreaM2: Double,
) {
    fun cellCenter(ix: Int, iy: Int) =
        Vec2(bounds.minX + (ix + 0.5) * cellSizeM, bounds.minY + (iy + 0.5) * cellSizeM)

    private fun indexOf(p: Vec2): Int {
        val ix = floor((p.x - bounds.minX) / cellSizeM).toInt()
        val iy = floor((p.y - bounds.minY) / cellSizeM).toInt()
        return if (ix in 0 until nx && iy in 0 until ny) iy * nx + ix else -1
    }

    fun inRegion(p: Vec2): Boolean = indexOf(p).let { it >= 0 && region[it] }
    fun posteriorAt(p: Vec2): Double = indexOf(p).let { if (it >= 0) posterior[it] else 0.0 }
}

/**
 * Likelihood-grid locator. Each station adds a bearing term (a wedge, with heavy tails for outliers)
 * and, if levels are present for 2+ stations, a weak signal term that prefers cells whose distances
 * explain the relative levels under a path-loss model with unknown source power.
 */
object Locator {
    private val LN_SQRT_2PI = 0.5 * ln(2.0 * PI)

    fun locate(stations: List<Station>, config: LocatorConfig = LocatorConfig()): FixResult {
        require(stations.isNotEmpty()) { "need at least one station" }

        val bounds = config.bounds ?: defaultBounds(stations, config.maxRangeM)
        var cell = config.cellSizeM
        var nx: Int
        var ny: Int
        while (true) {
            nx = ceil((bounds.maxX - bounds.minX) / cell).toInt().coerceAtLeast(1)
            ny = ceil((bounds.maxY - bounds.minY) / cell).toInt().coerceAtLeast(1)
            if (nx.toLong() * ny <= config.maxCells) break
            cell *= 1.25
        }

        val k = stations.size
        val sx = DoubleArray(k) { stations[it].position.x }
        val sy = DoubleArray(k) { stations[it].position.y }
        val bearing = DoubleArray(k) { stations[it].bearingDeg }
        val sigma = DoubleArray(k) { max(stations[it].bearingSigmaDeg, config.minBearingSigmaDeg) }
        val posSigma = DoubleArray(k) { stations[it].positionSigmaM }
        val levelIdx = stations.indices.filter { stations[it].levelDb != null }
        val useSignal = config.useSignal && levelIdx.size >= 2
        val levels = DoubleArray(levelIdx.size) { stations[levelIdx[it]].levelDb!! }
        val sigS2 = config.shadowSigmaDb * config.shadowSigmaDb
        val pOut = config.outlierProb
        val uniform = 1.0 / 360.0

        val n = nx * ny
        val logL = DoubleArray(n)
        val dist = DoubleArray(k)

        for (iy in 0 until ny) {
            val cy = bounds.minY + (iy + 0.5) * cell
            for (ix in 0 until nx) {
                val cx = bounds.minX + (ix + 0.5) * cell
                var ll = 0.0
                for (i in 0 until k) {
                    val dx = cx - sx[i]
                    val dy = cy - sy[i]
                    val d = sqrt(dx * dx + dy * dy)
                    dist[i] = d
                    val diff = if (d < 1.0) 0.0
                    else Angles.wrap180(Math.toDegrees(atan2(dx, dy)) - bearing[i])
                    // Station position error widens the wedge at short range.
                    val posDeg = Math.toDegrees(atan2(posSigma[i], max(d, 1.0)))
                    val sEff = sqrt(sigma[i] * sigma[i] + posDeg * posDeg)
                    val z = diff / sEff
                    val gauss = exp(-0.5 * z * z - LN_SQRT_2PI) / sEff
                    ll += ln((1.0 - pOut) * gauss + pOut * uniform)
                }
                if (useSignal) {
                    // Unknown source power: residuals about their own mean (profile likelihood).
                    var sum = 0.0
                    var sumSq = 0.0
                    for (j in levelIdx.indices) {
                        val d = max(dist[levelIdx[j]], 1.0)
                        val r = levels[j] + 10.0 * config.pathLossExponent * log10(d)
                        sum += r
                        sumSq += r * r
                    }
                    val sse = sumSq - sum * sum / levelIdx.size
                    ll -= sse / (2.0 * sigS2)
                }
                logL[iy * nx + ix] = ll
            }
        }

        var maxLl = Double.NEGATIVE_INFINITY
        for (v in logL) if (v > maxLl) maxLl = v
        val post = DoubleArray(n)
        var total = 0.0
        for (i in 0 until n) { post[i] = exp(logL[i] - maxLl); total += post[i] }
        var bestIdx = 0
        var mx = 0.0
        var my = 0.0
        for (i in 0 until n) {
            post[i] /= total
            if (post[i] > post[bestIdx]) bestIdx = i
            val x = bounds.minX + ((i % nx) + 0.5) * cell
            val y = bounds.minY + ((i / nx) + 0.5) * cell
            mx += post[i] * x
            my += post[i] * y
        }

        // Smallest set of cells holding the requested probability mass.
        val sorted = post.copyOf().also { it.sort() }
        var mass = 0.0
        var threshold = sorted.last()
        for (i in n - 1 downTo 0) {
            mass += sorted[i]
            threshold = sorted[i]
            if (mass >= config.credibleMass) break
        }
        val region = BooleanArray(n) { post[it] >= threshold }
        val cells = region.count { it }

        val best = Vec2(
            bounds.minX + ((bestIdx % nx) + 0.5) * cell,
            bounds.minY + ((bestIdx / nx) + 0.5) * cell,
        )
        return FixResult(bounds, nx, ny, cell, post, region, best, Vec2(mx, my), cells * cell * cell)
    }

    private fun defaultBounds(stations: List<Station>, margin: Double) = Bounds(
        stations.minOf { it.position.x } - margin,
        stations.maxOf { it.position.x } + margin,
        stations.minOf { it.position.y } - margin,
        stations.maxOf { it.position.y } + margin,
    )
}
