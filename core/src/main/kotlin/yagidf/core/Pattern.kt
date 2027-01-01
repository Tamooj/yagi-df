package yagidf.core

/**
 * Measured or assumed antenna pattern: relative level (dB, 0 at boresight) against angle off
 * boresight, in degrees. Linear interpolation with wrap-around at +/-180 degrees.
 */
class AntennaPattern(angleDeg: DoubleArray, relDb: DoubleArray) {
    private val angles: DoubleArray
    private val levels: DoubleArray

    init {
        require(angleDeg.size == relDb.size) { "angle and level tables differ in size" }
        require(angleDeg.size >= 2) { "a pattern needs at least two points" }
        val wrapped = DoubleArray(angleDeg.size) { Angles.wrap180(angleDeg[it]) }
        val order = wrapped.indices.sortedBy { wrapped[it] }
        angles = DoubleArray(order.size) { wrapped[order[it]] }
        levels = DoubleArray(order.size) { relDb[order[it]] }
    }

    val pointCount: Int get() = angles.size

    /** Relative level (dB) at an angle off boresight. */
    fun relDbAt(offsetDeg: Double): Double {
        val o = Angles.wrap180(offsetDeg)
        val n = angles.size
        var lo = 0
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (angles[mid] > o) hi = mid else lo = mid + 1
        }
        val a0: Double
        val l0: Double
        val a1: Double
        val l1: Double
        when (lo) {
            0 -> { a0 = angles[n - 1] - 360.0; l0 = levels[n - 1]; a1 = angles[0]; l1 = levels[0] }
            n -> { a0 = angles[n - 1]; l0 = levels[n - 1]; a1 = angles[0] + 360.0; l1 = levels[0] }
            else -> { a0 = angles[lo - 1]; l0 = levels[lo - 1]; a1 = angles[lo]; l1 = levels[lo] }
        }
        val t = if (a1 == a0) 0.0 else (o - a0) / (a1 - a0)
        return l0 + t * (l1 - l0)
    }

    /** Full width (degrees) of the main lobe where the pattern stays within [dropDb] of boresight. */
    fun beamwidthDeg(dropDb: Double = 3.0): Double {
        val step = 0.05
        fun edge(sign: Double): Double {
            var a = 0.0
            while (a < 180.0 && relDbAt(sign * a) >= -dropDb) a += step
            return a
        }
        return edge(1.0) + edge(-1.0)
    }

    companion object {
        /**
         * Simple stand-in pattern: Gaussian in dB, exactly -3 dB at half the stated beamwidth,
         * floored at the front-to-back ratio. Used until a measured profile exists.
         */
        fun gaussian(beamwidth3dBDeg: Double, frontToBackDb: Double, stepDeg: Double = 1.0): AntennaPattern {
            require(beamwidth3dBDeg > 0 && frontToBackDb > 0 && stepDeg > 0)
            val count = (360.0 / stepDeg).toInt()
            val angles = DoubleArray(count) { -180.0 + it * stepDeg }
            val half = beamwidth3dBDeg / 2.0
            val levels = DoubleArray(count) { i ->
                val a = angles[i] / half
                maxOf(-3.0 * a * a, -frontToBackDb)
            }
            return AntennaPattern(angles, levels)
        }
    }
}
