package yagidf.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A fake source. [refLevelDb] is the boresight level at 1 m; the default gives about -83 dBm
 * at 600 m with n = 3, i.e. ~27 dB above the default -110 dBm floor.
 */
data class SimSource(
    val position: Vec2,
    val refLevelDb: Double = 0.0,
    val pathLossExponent: Double = 3.0,
)

/** Seeded, so tests are reproducible. Generates sweeps the way a tinySA + Yagi would see them. */
class Simulator(seed: Long) {
    private val rnd = Random(seed)

    fun gaussian(): Double {
        val u1 = 1.0 - rnd.nextDouble()
        val u2 = rnd.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    fun uniform(lo: Double, hi: Double): Double = lo + (hi - lo) * rnd.nextDouble()

    /**
     * Simulate a swing of the antenna through an arc at one station.
     *
     * @param arcCenterDeg centre of the swing; default is near the source (+/-20 deg operator error)
     * @param shadowDb one shadowing draw per sweep, added to the whole level (affects the signal term only)
     * @param bearingErrorDeg makes the source *appear* in the wrong direction (a reflection)
     * @param floorDb receiver noise floor, combined in power with the signal
     */
    fun sweep(
        station: Vec2,
        source: SimSource,
        pattern: AntennaPattern,
        arcCenterDeg: Double? = null,
        arcHalfWidthDeg: Double = 90.0,
        stepDeg: Double = 1.0,
        noiseDb: Double = 1.0,
        shadowDb: Double = 0.0,
        bearingErrorDeg: Double = 0.0,
        floorDb: Double = -110.0,
    ): List<SweepSample> {
        val apparent = Angles.bearingDeg(station, source.position) + bearingErrorDeg
        val dist = max((source.position - station).norm(), 1.0)
        val base = source.refLevelDb - 10.0 * source.pathLossExponent * log10(dist) + gaussian() * shadowDb
        val center = arcCenterDeg ?: (apparent + gaussian() * 20.0)

        val out = ArrayList<SweepSample>()
        var h = center - arcHalfWidthDeg
        while (h <= center + arcHalfWidthDeg + 1e-9) {
            val signal = base + pattern.relDbAt(h - apparent)
            val power = 10.0.pow(signal / 10.0) + 10.0.pow(floorDb / 10.0)
            out += SweepSample(Angles.wrap360(h), 10.0 * log10(power) + gaussian() * noiseDb)
            h += stepDeg
        }
        return out
    }
}
