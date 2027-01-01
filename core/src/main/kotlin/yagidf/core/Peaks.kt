package yagidf.core

/** A carrier found in a frequency sweep. */
data class Peak(val freqHz: Double, val levelDbm: Double, val aboveFloorDb: Double)

object PeakFinder {
    /**
     * Find carriers in a sweep of [dbm] points evenly spaced from [startHz] to [stopHz].
     * The floor is the median level. A peak is a local maximum at least [minAboveFloorDb] above it; peaks closer than
     * [mergeHz] are merged (the stronger wins). The frequency is refined with a parabola through the top three points.
     */
    fun find(
        dbm: DoubleArray, startHz: Double, stopHz: Double,
        minAboveFloorDb: Double = 6.0, mergeHz: Double = 10_000.0, max: Int = 6,
    ): List<Peak> {
        if (dbm.size < 5) return emptyList()
        val step = (stopHz - startHz) / (dbm.size - 1)
        val floor = dbm.sorted()[dbm.size / 2]
        val found = ArrayList<Peak>()
        for (i in 1 until dbm.size - 1) {
            val v = dbm[i]
            if (v < floor + minAboveFloorDb || v < dbm[i - 1] || v <= dbm[i + 1]) continue
            val a = dbm[i - 1]; val c = dbm[i + 1]
            val denom = a - 2 * v + c
            val shift = if (denom < -1e-9) (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5) else 0.0
            found += Peak(startHz + (i + shift) * step, v - 0.25 * (a - c) * shift, v - floor)
        }
        val out = ArrayList<Peak>()
        for (p in found.sortedByDescending { it.levelDbm }) {
            if (out.none { kotlin.math.abs(it.freqHz - p.freqHz) < mergeHz }) out += p
            if (out.size >= max) break
        }
        return out
    }
}
