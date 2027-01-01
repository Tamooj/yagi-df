package yagidf.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One reading of a time series: time in seconds (any origin, same origin for every series) and a value. */
data class TimedValue(val tSec: Double, val value: Double)

/**
 * What a hand swing looked like to the phone's sensors.
 *
 * The compass (fused rotation vector) and the gyro measure the same turning. The gyro is fast but drifts; the compass
 * is absolute but filtered, so it may lag. The lag between them tells how late the heading is when it is matched
 * with a signal level.
 */
data class SwingStats(
    val durationSec: Double,
    val compassHz: Double,
    val gyroHz: Double,
    val arcDeg: Double,                // total angle covered by the swing
    val meanAbsRateDps: Double,
    val peakRateDps: Double,
    val compassLagSec: Double?,        // positive: the compass is late compared with the gyro. Null if not measurable.
    val lagCorrelation: Double,
    val gyroDriftDps: Double,          // slow trend of (compass - integrated gyro); bias of one of them
    val residualRmsDeg: Double,        // what is left after lag and trend: noise and nonlinearity
    val warnings: List<String>,
)

object SwingAnalysis {
    /** Make a wrapped heading series continuous (no jumps at 0/360). */
    fun unwrap(headingsDeg: List<Double>): List<Double> {
        val out = ArrayList<Double>(headingsDeg.size)
        var prev = 0.0
        headingsDeg.forEachIndexed { i, h ->
            val v = if (i == 0) h else prev + Angles.wrap180(h - (prev % 360.0))
            out += v
            prev = v
        }
        return out
    }

    private class Series(val t: DoubleArray, val v: DoubleArray) {
        fun at(time: Double): Double {
            if (time <= t[0]) return v[0]
            if (time >= t[t.size - 1]) return v[v.size - 1]
            var lo = 0
            var hi = t.size - 1
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (t[mid] <= time) lo = mid else hi = mid
            }
            val f = (time - t[lo]) / (t[hi] - t[lo])
            return v[lo] + f * (v[hi] - v[lo])
        }
    }

    /**
     * @param compass wrapped heading in degrees (0..360) against time, of the direction the antenna points
     * @param gyroRateDps turn rate of that same heading in degrees per second, positive = heading increasing
     */
    fun analyze(compass: List<TimedValue>, gyroRateDps: List<TimedValue>): SwingStats? {
        if (compass.size < 20 || gyroRateDps.size < 20) return null
        val t0 = max(compass.first().tSec, gyroRateDps.first().tSec)
        val t1 = min(compass.last().tSec, gyroRateDps.last().tSec)
        val duration = t1 - t0
        if (duration < 2.0) return null

        val uw = unwrap(compass.map { it.value })
        val c = Series(compass.map { it.tSec }.toDoubleArray(), uw.toDoubleArray())
        val g = Series(gyroRateDps.map { it.tSec }.toDoubleArray(), gyroRateDps.map { it.value }.toDoubleArray())

        val warnings = ArrayList<String>()
        val dt = 0.01
        val h = 0.05                                      // half-window of the compass derivative
        fun compassRate(t: Double, hw: Double = h) = (c.at(t + hw) - c.at(t - hw)) / (2 * hw)

        val arc = uw.max() - uw.min()
        // Mean and peak rate use a wider window: differentiating a noisy compass inflates the peak.
        val hs = 0.15
        val window = generateSequence(t0 + hs) { it + dt }.takeWhile { it <= t1 - hs }.toList()
        val rates = window.map { compassRate(it, hs) }
        val meanAbs = rates.map { abs(it) }.average()
        val peak = rates.maxOf { abs(it) }

        // Lag: find tau so that compassRate(t) matches gyroRate(t - tau).
        var bestTau = 0.0
        var bestCorr = -2.0
        val lagLo = t0 + 0.6
        val lagHi = t1 - 0.4
        var lag: Double? = null
        if (lagHi - lagLo >= 1.0) {
            val grid = generateSequence(lagLo) { it + dt }.takeWhile { it <= lagHi }.toList()
            val cr = grid.map { compassRate(it) }
            var tau = -0.4
            while (tau <= 0.6 + 1e-9) {
                val gr = grid.map { g.at(it - tau) }
                val r = pearson(cr, gr)
                if (r > bestCorr) { bestCorr = r; bestTau = tau }
                tau += 0.005
            }
            if (bestCorr >= 0.5) lag = bestTau
            else warnings += "Not enough steady swinging to measure the compass lag (correlation ${"%.2f".format(bestCorr)}): swing back and forth at least twice"
        } else {
            warnings += "Recording too short to measure the compass lag: record at least 3 seconds"
        }

        // Integrate the gyro and compare with the compass after removing the lag: the trend is drift or bias.
        val tau = lag ?: 0.0
        val step = dt
        val times = generateSequence(t0) { it + step }.takeWhile { it <= t1 }.toList()
        var acc = 0.0
        val gh = DoubleArray(times.size)
        for (i in 1 until times.size) {
            acc += 0.5 * (g.at(times[i - 1]) + g.at(times[i])) * step
            gh[i] = acc
        }
        val ghSeries = Series(times.toDoubleArray(), gh)
        val resT = ArrayList<Double>()
        val resV = ArrayList<Double>()
        for (t in times) {
            val tg = t - tau
            if (tg < t0 || tg > t1) continue
            resT += t; resV += c.at(t) - ghSeries.at(tg)
        }
        val (drift, rms) = if (resT.size > 10) lineFit(resT, resV) else 0.0 to 0.0

        if (arc < 30.0) warnings += "Swing covered only ${arc.toInt()} degrees: use 60 degrees or more"
        if (meanAbs > 60.0) warnings += "Swinging fast (${meanAbs.toInt()} deg/s on average): slower gives a steadier fit"
        if (lag != null && abs(lag) > 0.2) warnings += "The compass is ${"%.0f".format(lag * 1000)} ms off the gyro: heading matched to signal level needs that correction"
        if (rms > 3.0) warnings += "Compass and gyro disagree by ${"%.1f".format(rms)} degrees rms: check for magnetic interference nearby"

        val cHz = (compass.size - 1) / (compass.last().tSec - compass.first().tSec)
        val gHz = (gyroRateDps.size - 1) / (gyroRateDps.last().tSec - gyroRateDps.first().tSec)
        return SwingStats(duration, cHz, gHz, arc, meanAbs, peak, lag, bestCorr.coerceAtLeast(-1.0), drift, rms, warnings)
    }

    private fun pearson(a: List<Double>, b: List<Double>): Double {
        val n = a.size
        val ma = a.average()
        val mb = b.average()
        var sab = 0.0; var saa = 0.0; var sbb = 0.0
        for (i in 0 until n) {
            val da = a[i] - ma; val db = b[i] - mb
            sab += da * db; saa += da * da; sbb += db * db
        }
        return if (saa <= 0 || sbb <= 0) 0.0 else sab / sqrt(saa * sbb)
    }

    /** Least-squares line through (x, y): returns (slope, rms of the residual). */
    private fun lineFit(x: List<Double>, y: List<Double>): Pair<Double, Double> {
        val mx = x.average()
        val my = y.average()
        var sxy = 0.0; var sxx = 0.0
        for (i in x.indices) { sxy += (x[i] - mx) * (y[i] - my); sxx += (x[i] - mx) * (x[i] - mx) }
        val slope = if (sxx > 0) sxy / sxx else 0.0
        var sse = 0.0
        for (i in x.indices) {
            val r = y[i] - (my + slope * (x[i] - mx))
            sse += r * r
        }
        return slope to sqrt(sse / x.size)
    }
}
