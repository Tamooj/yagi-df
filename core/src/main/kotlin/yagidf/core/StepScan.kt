package yagidf.core

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** One steady hold found in a capture: the antenna sat at [headingDeg] while the level averaged [levelDb]. */
data class StepPoint(
    val headingDeg: Double,
    val levelDb: Double,          // mean in power, dBm at the analyzer
    val levelSdDb: Double,        // scatter of the level blocks within the hold
    val headingSdDeg: Double,     // how still the antenna was
    val blocks: Int,
    val startSec: Double,
    val endSec: Double,
)

/**
 * Step-and-stare pattern measurement: the operator points the antenna at a fixed source, steps away (so their
 * body is out of the beam), waits, steps back, turns the antenna by a fixed angle, and repeats. This finds the holds.
 */
object StepScan {
    fun extract(
        levels: List<LevelBlock>,
        headings: List<HeadingSample>,
        minHoldSec: Double = 2.0,
        toleranceDeg: Double = 1.5,
        settleSec: Double = 0.6,
        tailSec: Double = 0.2,
        levelDelaySec: Double = 0.02,
        minBlocks: Int = 20,
    ): List<StepPoint> {
        if (headings.size < 10 || levels.isEmpty()) return emptyList()
        val out = ArrayList<StepPoint>()
        var i = 0
        while (i < headings.size) {
            val anchor = headings[i].headingDeg
            var sum = 0.0
            var n = 0
            var j = i
            while (j < headings.size) {
                val d = Angles.wrap180(headings[j].headingDeg - anchor)
                val mean = if (n == 0) d else sum / n
                if (n > 5 && abs(d - mean) > toleranceDeg) break
                sum += d; n++; j++
            }
            val t0 = headings[i].tSec
            val t1 = headings[j - 1].tSec
            if (t1 - t0 >= minHoldSec) hold(levels, headings, i, j, t0, t1, settleSec, tailSec, levelDelaySec, minBlocks)?.let { out += it }
            i = if (j > i) j else i + 1
        }
        return out
    }

    private fun hold(
        levels: List<LevelBlock>, headings: List<HeadingSample>, i: Int, j: Int,
        t0: Double, t1: Double, settle: Double, tail: Double, delay: Double, minBlocks: Int,
    ): StepPoint? {
        val a = t0 + settle
        val b = t1 - tail
        if (b <= a) return null
        val ls = levels.filter { it.tSec - delay in a..b }
        if (ls.size < minBlocks) return null
        val hs = headings.subList(i, j).filter { it.tSec in a..b }
        if (hs.size < 5) return null
        val ref = hs.first().headingDeg
        val offs = hs.map { Angles.wrap180(it.headingDeg - ref) }
        val hm = offs.average()
        val hsd = sqrt(offs.sumOf { (it - hm) * (it - hm) } / offs.size)
        val mw = ls.sumOf { 10.0.pow(it.dbm / 10.0) } / ls.size
        val mean = ls.map { it.dbm }.average()
        val sd = sqrt(ls.sumOf { (it.dbm - mean) * (it.dbm - mean) } / ls.size)
        return StepPoint(Angles.wrap360(ref + hm), 10.0 * log10(mw), sd, hsd, ls.size, t0, t1)
    }
}
