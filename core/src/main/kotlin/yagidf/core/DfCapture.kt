package yagidf.core

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/** A signal level averaged over a short block of analyzer points, with the time it represents. */
data class LevelBlock(val tSec: Double, val dbm: Double)

/** A compass heading of the antenna boom at a time (same clock as [LevelBlock.tSec]). */
data class HeadingSample(val tSec: Double, val headingDeg: Double)

data class DfResult(
    val fit: BearingFit,                 // bearing is in the same frame as the headings given (magnetic or true)
    val levelDelaySec: Double,           // how late the levels are stamped compared with the headings
    val rmsAtZeroDelayDb: Double,        // fit residual with no delay correction, to show what the delay bought
    val peakEffectiveDbm: Double,        // fitted on-boresight level including the RX pad
    val dynamicRangeDb: Double,          // strongest minus weakest block
    val headingCoverageDeg: Double,      // width of the heading range that was swept
    val blocks: Int,
    val warnings: List<String>,
)

object DfCapture {
    /**
     * Reduce a zero-span scan to one level per [blockPoints] points, averaging in power (not in dB).
     * Each block is stamped with the time of its middle point.
     */
    fun blockAverage(scan: RawScan, blockPoints: Int): List<LevelBlock> {
        require(blockPoints >= 1)
        val out = ArrayList<LevelBlock>()
        var i = 0
        while (i + blockPoints <= scan.dbm.size) {
            var mw = 0.0
            for (k in i until i + blockPoints) mw += 10.0.pow(scan.dbm[k] / 10.0)
            out += LevelBlock(scan.timeOf(i + blockPoints / 2), 10.0 * log10(mw / blockPoints))
            i += blockPoints
        }
        return out
    }

    /** Readings this close to the noise floor are left out of the bearing fit. */
    const val FLOOR_MARGIN_DB = 4.0

    /** The weakest readings count as analyzer floor only if they are below this (tinySA floor is about -115 dBm). */
    const val ANALYZER_FLOOR_CEILING_DBM = -100.0

    /** Delay assumed when the sweep never reverses (bench measurements: 0.02 s, 0.08 s to the first point). */
    val ONE_WAY_DELAY = 0.02..0.04

    /** True if the heading goes back on itself: total movement clearly exceeds the width swept. */
    fun reverses(headings: List<HeadingSample>): Boolean {
        if (headings.size < 2) return false
        var u = headings.first().headingDeg
        var lo = u
        var hi = u
        var travel = 0.0
        for (k in 1 until headings.size) {
            val step = Angles.wrap180(headings[k].headingDeg - headings[k - 1].headingDeg)
            u += step; travel += abs(step)
            lo = minOf(lo, u); hi = maxOf(hi, u)
        }
        val extent = hi - lo
        return extent > 1.0 && travel > 1.5 * extent
    }

    /** Heading at time [t], interpolating along the short way round 0/360. Null outside the recorded range. */
    private fun headingAt(h: List<HeadingSample>, t: Double, hint: IntArray): Double? {
        if (h.isEmpty() || t < h.first().tSec || t > h.last().tSec) return null
        var i = hint[0].coerceIn(0, h.size - 2)
        while (i > 0 && h[i].tSec > t) i--
        while (i < h.size - 2 && h[i + 1].tSec < t) i++
        hint[0] = i
        val a = h[i]
        val b = h[i + 1]
        val span = b.tSec - a.tSec
        val f = if (span <= 0) 0.0 else (t - a.tSec) / span
        return Angles.wrap360(a.headingDeg + f * Angles.wrap180(b.headingDeg - a.headingDeg))
    }

    /** Pair each level with the heading at (level time - delay). Levels without a heading are dropped. */
    fun pair(levels: List<LevelBlock>, headings: List<HeadingSample>, levelDelaySec: Double, padDb: Double): List<SweepSample> {
        val hint = intArrayOf(0)
        val out = ArrayList<SweepSample>(levels.size)
        for (l in levels) {
            val hd = headingAt(headings, l.tSec - levelDelaySec, hint) ?: continue
            out += SweepSample(hd, l.dbm + padDb)
        }
        return out
    }

    /**
     * Fit the bearing, trying a range of level delays and keeping the one that fits best.
     * @param padDb RX-side attenuator between the antenna and the analyzer (added back to the levels)
     */
    fun solve(
        levels: List<LevelBlock>,
        headings: List<HeadingSample>,
        pattern: AntennaPattern,
        padDb: Double,
        delayRange: ClosedFloatingPointRange<Double> = -0.3..0.8,
        delayStepSec: Double = 0.01,
    ): DfResult? {
        if (levels.size < 10 || headings.size < 10) return null
        // A sweep that only goes one way cannot tell a timing delay from a bearing error (delay x turn rate = angle),
        // so the delay is only searched when the antenna reverses. Otherwise assume the small delay measured on the bench.
        val reversing = reverses(headings)
        val search = if (reversing) delayRange else ONE_WAY_DELAY
        // Samples at the analyzer's noise floor are not the antenna pattern, just the floor, and would drag the fit:
        // leave them out when enough real signal remains.
        val sorted = levels.map { it.dbm }.sorted()
        val floorDb = sorted[(sorted.size * 0.05).toInt()]
        // Only treat the weakest readings as floor if they are really down at the analyzer's own floor (the tinySA
        // reads about -115 dBm); a weak rear lobe at -80 dBm is antenna pattern and must stay in.
        val atFloor = floorDb < ANALYZER_FLOOR_CEILING_DBM
        val aboveFloor = levels.filter { it.dbm > floorDb + FLOOR_MARGIN_DB }
        val useLevels = if (atFloor && aboveFloor.size >= levels.size * 0.3 && aboveFloor.size >= 30) aboveFloor else levels
        val censored = levels.size - useLevels.size
        var best: Pair<Double, BearingFit>? = null
        var d = search.start
        while (d <= search.endInclusive + 1e-9) {
            val s = pair(useLevels, headings, d, padDb)
            val fit = SweepFitter.fit(s, pattern)
            if (fit != null && s.size >= useLevels.size * 0.7 && (best == null || fit.rmsResidualDb < best.second.rmsResidualDb)) best = d to fit
            d += delayStepSec
        }
        val (delay, fit) = best ?: return null
        val atZero = SweepFitter.fit(pair(useLevels, headings, 0.0, padDb), pattern)?.rmsResidualDb ?: fit.rmsResidualDb

        val used = pair(useLevels, headings, delay, padDb)
        val range = used.maxOf { it.levelDb } - used.minOf { it.levelDb }
        // Heading coverage: unwrap along time and take the extent.
        var u = headings.first().headingDeg
        var lo = u
        var hi = u
        for (k in 1 until headings.size) {
            u += Angles.wrap180(headings[k].headingDeg - headings[k - 1].headingDeg)
            lo = minOf(lo, u); hi = maxOf(hi, u)
        }
        val coverage = hi - lo

        val w = ArrayList<String>()
        if (range < 6.0) w += "Signal varied by only %.1f dB over the swing: no clear beam, or the source was not transmitting".format(range)
        if (coverage < 60.0) w += "Antenna swept only %.0f degrees: use 90 degrees or more, centred on the source".format(coverage)
        if (used.size < levels.size * 0.9) w += "Some levels fell outside the heading record and were dropped"
        val offsets = used.map { Angles.wrap180(it.headingDeg - fit.bearingDeg) }
        if (offsets.none { it > 15.0 } || offsets.none { it < -15.0 })
            w += "Swing did not pass through the source with at least 15 degrees each side: the bearing is less certain"
        if (censored > 0) w += "Left out %d of %d readings at the noise floor (floor %.0f dBm)".format(censored, levels.size, floorDb)
        if (!reversing) w += "One-way sweep: the level delay cannot be measured, so %.2f s was assumed. Swing back and forth to measure it".format(delay)
        else if (abs(delay - search.start) < 1e-6 || abs(delay - search.endInclusive) < 0.011)
            w += "Best delay is at the edge of the search range (%.2f s): the delay estimate is not trustworthy".format(delay)
        if (fit.rmsResidualDb > 4.0) w += "Fit is poor (%.1f dB rms): reflections, a wrong pattern width or a fluctuating signal".format(fit.rmsResidualDb)

        return DfResult(fit, delay, atZero, fit.peakLevelDb, range, coverage, levels.size, w)
    }
}
