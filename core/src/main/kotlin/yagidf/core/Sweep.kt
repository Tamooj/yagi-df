package yagidf.core

import kotlin.math.sqrt

/** One reading during a sweep: where the boom pointed (compass heading) and the effective level (dBm). */
data class SweepSample(val headingDeg: Double, val levelDb: Double)

/**
 * Result of fitting a stored antenna pattern to a sweep.
 * [peakLevelDb] is the fitted level with the antenna pointing straight at the source.
 */
data class BearingFit(
    val bearingDeg: Double,
    val sigmaDeg: Double,
    val peakLevelDb: Double,
    val rmsResidualDb: Double,
    val sampleCount: Int,
)

object SweepFitter {
    /**
     * Slide [pattern] over the samples and find the bearing with the least squared error, solving the
     * unknown overall level analytically at each candidate bearing. The uncertainty comes from the
     * curvature of the error surface and the residual scatter.
     *
     * Caveat: assumes independent noise. Real samples taken quickly are correlated, so the reported
     * sigma is optimistic; the locator floors it (see LocatorConfig.minBearingSigmaDeg).
     */
    fun fit(
        samples: List<SweepSample>,
        pattern: AntennaPattern,
        coarseStepDeg: Double = 1.0,
        minSigmaDeg: Double = 1.0,
    ): BearingFit? {
        val n = samples.size
        if (n < 5) return null

        fun cost(bearing: Double): DoubleArray {
            var sum = 0.0
            for (s in samples) sum += s.levelDb - pattern.relDbAt(s.headingDeg - bearing)
            val l0 = sum / n
            var sse = 0.0
            for (s in samples) {
                val r = s.levelDb - pattern.relDbAt(s.headingDeg - bearing) - l0
                sse += r * r
            }
            return doubleArrayOf(sse, l0)
        }

        var bestBearing = 0.0
        var best = Double.MAX_VALUE
        var b = 0.0
        while (b < 360.0) {
            val c = cost(b)[0]
            if (c < best) { best = c; bestBearing = b }
            b += coarseStepDeg
        }

        // Refine with a ternary search around the coarse minimum.
        var lo = bestBearing - coarseStepDeg
        var hi = bestBearing + coarseStepDeg
        repeat(50) {
            val m1 = lo + (hi - lo) / 3.0
            val m2 = hi - (hi - lo) / 3.0
            if (cost(m1)[0] < cost(m2)[0]) hi = m2 else lo = m1
        }
        val bearing = (lo + hi) / 2.0
        val (sse, l0) = cost(bearing).let { it[0] to it[1] }

        val noiseVar = sse / (n - 2).coerceAtLeast(1)
        val h = 1.0
        val curvature = (cost(bearing + h)[0] - 2.0 * sse + cost(bearing - h)[0]) / (h * h)
        val sigma = if (curvature <= 1e-9) 90.0 else sqrt(2.0 * noiseVar / curvature)

        return BearingFit(
            bearingDeg = Angles.wrap360(bearing),
            sigmaDeg = maxOf(sigma, minSigmaDeg),
            peakLevelDb = l0,
            rmsResidualDb = sqrt(sse / n),
            sampleCount = n,
        )
    }
}

/** Convenience: fit a sweep and turn the result into a [Station] for the locator. */
fun stationFromSweep(
    id: String,
    position: Vec2,
    samples: List<SweepSample>,
    pattern: AntennaPattern,
    positionSigmaM: Double = 5.0,
): Station? {
    val fit = SweepFitter.fit(samples, pattern) ?: return null
    return Station(id, position, fit.bearingDeg, fit.sigmaDeg, fit.peakLevelDb, positionSigmaM)
}
