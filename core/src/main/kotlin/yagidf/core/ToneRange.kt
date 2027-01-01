package yagidf.core

import kotlin.math.max

/**
 * Maps a live signal level onto a 0..1 pitch position, relative to what has been heard so far:
 * the lowest note sits just above the noise floor, the highest is the strongest level seen, and below the low cut
 * there is silence. Until some signal stands clear of the floor the result is silence too.
 *
 * Floor = low percentile of the most recent readings. Top = strongest reading, drifting down slowly so one
 * spurious spike cannot flatten the rest of a long session. Both can be saved and restored between sessions.
 */
class ToneRange(
    floorDbm: Double = Double.NaN,
    topDbm: Double = Double.NaN,
    private val window: Int = 300,
) {
    var floorDbm = floorDbm; private set
    var topDbm = topDbm; private set

    private val ring = DoubleArray(window)
    private var count = 0
    private var next = 0
    private var lastT = Double.NaN

    /** Feed every new reading (dBm) with its time in seconds. */
    fun update(levelDbm: Double, tSec: Double) {
        if (levelDbm.isNaN()) return
        ring[next] = levelDbm; next = (next + 1) % window; if (count < window) count++
        if (count >= MIN_FOR_FLOOR) {
            val s = ring.copyOf(count).also { it.sort() }
            floorDbm = s[(count * FLOOR_PERCENTILE).toInt().coerceIn(0, count - 1)]
        } else if (floorDbm.isNaN()) floorDbm = levelDbm
        val dt = if (lastT.isNaN()) 0.0 else (tSec - lastT).coerceIn(0.0, 2.0)
        lastT = tSec
        topDbm = if (topDbm.isNaN()) levelDbm else max(levelDbm, topDbm - TOP_DECAY_DB_PER_SEC * dt)
    }

    /** Forget the live readings at the start of a capture but keep the saved floor and top as a starting point. */
    fun restart() { count = 0; next = 0; lastT = Double.NaN }

    /** 0 (lowest note) to 1 (highest), or NaN for silence. */
    fun fraction(levelDbm: Double): Double {
        if (levelDbm.isNaN() || floorDbm.isNaN() || topDbm.isNaN()) return Double.NaN
        if (topDbm - floorDbm < MIN_SPAN_DB) return Double.NaN       // nothing stands clear of the noise yet
        val cut = floorDbm + CUT_ABOVE_FLOOR_DB
        if (levelDbm <= cut) return Double.NaN
        return ((levelDbm - cut) / (topDbm - cut)).coerceIn(0.0, 1.0)
    }

    companion object {
        const val CUT_ABOVE_FLOOR_DB = 3.0
        const val MIN_SPAN_DB = 8.0
        const val FLOOR_PERCENTILE = 0.05
        const val MIN_FOR_FLOOR = 60
        const val TOP_DECAY_DB_PER_SEC = 0.25

        /** Fixed alternative: -105 dBm (about 10 dB over the analyzer floor) up to -40 dBm. */
        fun fixedFraction(levelDbm: Double): Double =
            if (levelDbm.isNaN() || levelDbm <= -105.0) Double.NaN else ((levelDbm + 105.0) / 65.0).coerceIn(0.0, 1.0)
    }
}
