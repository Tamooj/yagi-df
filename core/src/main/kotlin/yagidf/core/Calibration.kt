package yagidf.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One swing of the antenna past a fixed source during calibration: (compass heading, level) samples in
 * time order, plus how long the swing took (needed to measure the sample-to-heading lag).
 */
data class CalPass(val samples: List<SweepSample>, val durationSec: Double? = null, val label: String = "")

data class CalibrationResult(
    val cut: PatternCut,
    val sourceBearingDeg: Double,        // where the source is, in compass degrees (the fitted boresight)
    val beamwidth3dB: Double?,           // null if the pattern never fell 3 dB within the measured arc
    val beamwidth10dB: Double?,
    val frontToBackDb: Double?,          // null when the rear sector was not swept
    val repeatabilityDb: Double,         // rms scatter of the passes about the combined pattern (lobe region)
    val centreSpreadDeg: Double,         // scatter of the passes' lobe centres
    val lagSec: Double?,                 // level-behind-heading delay; needs both sweep directions and timing
    val referenceDriftDb: Double?,
    val coverageDeg: Double,
    val passes: Int,
    val warnings: List<String>,
) {
    fun toProfile(
        name: String,
        date: String,
        centerMHz: Double,
        minMHz: Double = centerMHz,
        maxMHz: Double = centerMHz,
        polarization: String = "unknown",
        referenceName: String = "",
        gainDbr: Double? = null,
        setup: CalibrationSetup? = null,
        notes: String = "",
        otherCuts: List<PatternCut> = emptyList(),
    ) = AntennaProfile(
        name = name, date = date, polarization = polarization, referenceName = referenceName, gainDbr = gainDbr,
        bands = listOf(ProfileBand(centerMHz, minMHz, maxMHz, listOf(cut) + otherCuts)),
        setup = setup,
        quality = ProfileQuality(passes, repeatabilityDb, referenceDriftDb, lagSec),
        notes = notes,
    )
}

/**
 * Turns calibration swings (antenna rotated past a fixed source) into a pattern table with quality figures.
 *
 * Method: find each pass's lobe centre (power-weighted centroid of the top 6 dB of a smoothed trace); if there
 * are passes in both directions and timing is known, the left/right shift of the centres gives the lag between
 * level and heading, and is removed; the common source bearing is the mean corrected centre; each pass is
 * normalized to its own peak (cancels source drift between passes) and binned by angle off the bearing; the
 * pattern is the median per bin. Only relative measurements are used, so no reference level matters.
 */
object CalibrationBuilder {
    private class PassInfo(val pass: CalPass, val centre: Double, val peakSmooth: Double, val dir: Int, val rate: Double?)

    fun build(
        passes: List<CalPass>,
        plane: String = "azimuth",
        binDeg: Double = 2.0,
        maxGapDeg: Double = 12.0,
        referenceBeforeDb: Double? = null,
        referenceAfterDb: Double? = null,
    ): CalibrationResult? {
        val usable = passes.filter { it.samples.size >= 20 }
        if (usable.isEmpty()) return null
        val warnings = ArrayList<String>()
        if (usable.size < passes.size) warnings += "${passes.size - usable.size} pass(es) with fewer than 20 samples were ignored"

        val infos = usable.map { info(it) }
        val ref = infos[0].centre
        fun rel(c: Double) = Angles.wrap180(c - ref)

        // Lag from the opposite shift of the lobe centre in the two sweep directions.
        val pos = infos.filter { it.dir > 0 && it.rate != null }
        val neg = infos.filter { it.dir < 0 && it.rate != null }
        var lag: Double? = null
        if (pos.isNotEmpty() && neg.isNotEmpty()) {
            val avgRate = (pos + neg).map { it.rate!! }.average()
            lag = (pos.map { rel(it.centre) }.average() - neg.map { rel(it.centre) }.average()) / (2.0 * avgRate)
        } else {
            warnings += "Lag not measured: sweep in both directions, with timing, to measure it. " +
                "A one-directional sweep biases the bearing by rate x lag."
        }
        fun shift(i: PassInfo) = if (lag != null && i.rate != null) i.dir * i.rate * lag else 0.0

        val relCorr = infos.map { rel(it.centre - shift(it)) }
        val bearing = Angles.wrap360(ref + relCorr.average())
        val centreSpread = if (relCorr.size > 1) {
            val m = relCorr.average(); sqrt(relCorr.sumOf { (it - m) * (it - m) } / (relCorr.size - 1))
        } else 0.0

        // Normalize each pass to its own peak and bin by angle off the common bearing.
        data class Norm(val off: Double, val db: Double, val pass: Int)
        val norm = ArrayList<Norm>()
        infos.forEachIndexed { pi, inf ->
            val sh = shift(inf)
            val own = Angles.wrap360(inf.centre - sh)
            val top = inf.pass.samples.filter { abs(Angles.wrap180(it.headingDeg - sh - own)) <= 5.0 }.map { it.levelDb }
            val peak = if (top.size >= 3) top.average() else inf.peakSmooth
            for (s in inf.pass.samples) norm += Norm(Angles.wrap180(s.headingDeg - sh - bearing), s.levelDb - peak, pi)
        }

        val n = (360.0 / binDeg).roundToInt()
        val bins = Array(n) { ArrayList<Double>() }
        for (x in norm) bins[Math.floorMod((x.off / binDeg).roundToInt(), n)].add(x.db)
        val med = DoubleArray(n) { i -> if (bins[i].isEmpty()) Double.NaN else median(bins[i]) }
        // Slow samples leave the odd bin empty: interpolate small gaps between measured bins (circularly);
        // larger gaps stay unmeasured.
        val have = med.indices.filter { !med[it].isNaN() }
        if (have.size >= 2) {
            for (j in have.indices) {
                val a = have[j]
                val b = have[(j + 1) % have.size]
                val gap = Math.floorMod(b - a - 1, n) + 1          // steps from a to b going up, 1..n
                if (gap > 1 && gap * binDeg <= maxGapDeg) {
                    for (k in 1 until gap) med[(a + k) % n] = med[a] + (med[b] - med[a]) * k / gap
                }
            }
        }
        fun angleOf(i: Int) = Angles.wrap180(i * binDeg)
        val measured = med.indices.filter { !med[it].isNaN() }
        val topBins = measured.filter { abs(angleOf(it)) <= 5.0 }
        val zero = if (topBins.isNotEmpty()) topBins.map { med[it] }.average() else 0.0
        val minMeasured = measured.minOf { med[it] - zero }
        val order = (0 until n).sortedBy { angleOf(it) }
        val angles = order.map { angleOf(it) }
        val rels = order.map { if (med[it].isNaN()) minMeasured else med[it] - zero }
        val coverage = measured.size * binDeg

        val backBins = measured.filter { abs(angleOf(it)) >= 150.0 }
        val backMeasured = backBins.size >= 0.5 * (60.0 / binDeg)
        if (!backMeasured) warnings += "Rear sector not swept: front-to-back unknown (sweep the full 360 degrees to measure it)"
        if (coverage < 170.0) warnings += "Only ${coverage.roundToInt()} degrees of the pattern were covered"

        val cut = PatternCut(
            plane, angles, rels,
            notes = "${infos.size} pass(es)" + if (backMeasured) "" else "; rear sector not measured (filled with the weakest measured level)",
        )
        val pattern = cut.toPattern()

        // Widths, valid only within the contiguous measured arc around boresight.
        fun contiguous(sign: Int): Double {
            var k = 0
            while (k < n / 2 && !med[Math.floorMod(sign * (k + 1), n)].isNaN()) k++
            return k * binDeg
        }
        fun edge(sign: Double, cov: Double, drop: Double): Double? {
            var a = 0.0
            while (a <= cov) { if (pattern.relDbAt(sign * a) < -drop) return a; a += 0.25 }
            return null
        }
        fun width(drop: Double): Double? {
            val p = edge(1.0, contiguous(1), drop); val m = edge(-1.0, contiguous(-1), drop)
            return if (p != null && m != null) p + m else null
        }
        val bw3 = width(3.0)
        val bw10 = width(10.0)
        if (bw3 == null) warnings += "The pattern never fell 3 dB within the measured arc: sweep a wider arc"
        val f2b = if (backMeasured) -backBins.maxOf { med[it] - zero } else null

        // Repeatability: scatter about the combined pattern where the signal is well above the noise.
        val resid = norm.filter { pattern.relDbAt(it.off) >= -15.0 }.map { it.db - pattern.relDbAt(it.off) }
        val rep = if (resid.isNotEmpty()) sqrt(resid.sumOf { it * it } / resid.size) else 0.0
        if (infos.size < 2) warnings += "Only one pass: repeatability reflects noise only; use several passes"
        if (rep > 2.0) warnings += "Passes scatter by ${"%.1f".format(rep)} dB rms: unsteady source, wind, or moving the antenna off axis"
        if (centreSpread > 5.0) warnings += "Lobe centres differ by ${"%.1f".format(centreSpread)} degrees between passes"
        val dyn = norm.maxOf { it.db } - norm.minOf { it.db }
        if (dyn < 15.0) warnings += "Only ${dyn.roundToInt()} dB of range in the data: the signal may be too close to the noise floor"

        val drift = if (referenceBeforeDb != null && referenceAfterDb != null) referenceAfterDb - referenceBeforeDb else null
        if (drift != null && abs(drift) > 1.0) warnings += "The reference moved ${"%.1f".format(drift)} dB during the calibration: source drift"

        return CalibrationResult(cut, bearing, bw3, bw10, f2b, rep, centreSpread, lag, drift, coverage, infos.size, warnings)
    }

    private fun info(pass: CalPass): PassInfo {
        val s = pass.samples
        val w = min(7, (s.size / 3).let { if (it % 2 == 0) it - 1 else it }).coerceAtLeast(1)
        val sm = DoubleArray(s.size) { i ->
            val lo = max(0, i - w / 2); val hi = min(s.size - 1, i + w / 2)
            var sum = 0.0
            for (k in lo..hi) sum += s[k].levelDb
            sum / (hi - lo + 1)
        }
        val k = sm.indices.maxByOrNull { sm[it] }!!
        val peak = sm[k]
        var c = s[k].headingDeg
        repeat(3) {
            var sw = 0.0; var so = 0.0
            for (i in s.indices) {
                val off = Angles.wrap180(s[i].headingDeg - c)
                if (abs(off) <= 60.0 && sm[i] >= peak - 6.0) {
                    val wt = sm[i] - (peak - 6.0) + 0.05
                    sw += wt; so += wt * off
                }
            }
            if (sw > 0) c = Angles.wrap360(c + so / sw)
        }
        var total = 0.0
        for (i in 0 until s.size - 1) total += Angles.wrap180(s[i + 1].headingDeg - s[i].headingDeg)
        val dir = if (total > 0) 1 else if (total < 0) -1 else 0
        val d = pass.durationSec
        val rate = if (d != null && d > 0 && total != 0.0) abs(total) / d else null
        return PassInfo(pass, c, peak, dir, rate)
    }

    private fun median(v: List<Double>): Double {
        val x = v.sorted()
        return if (x.size % 2 == 1) x[x.size / 2] else (x[x.size / 2 - 1] + x[x.size / 2]) / 2.0
    }
}
