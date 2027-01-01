package yagidf.core

/**
 * Byte pipe to a tinySA. On the phone this is a USB serial port; in tests it is a simulated device.
 * Implementations must not block longer than timeoutMs.
 */
interface ByteLink {
    fun write(bytes: ByteArray)

    /** Read up to buf.size bytes. Returns the count, or 0 if nothing arrived within timeoutMs. */
    fun read(buf: ByteArray, timeoutMs: Int): Int

    /** Throw away anything received but not yet read. */
    fun drain()
}

class TinySaException(message: String) : Exception(message)

/** Result of one raw scan. Times are seconds measured with [TinySaShell]'s clock. */
class RawScan(
    val dbm: DoubleArray,
    val tCommandSec: Double,      // when the command was written
    val tFirstSec: Double,        // when the first point arrived
    val tLastSec: Double,         // when the last point arrived
) {
    /** Average points per second over the scan (the device's rate varies between captures, so measure it). */
    val pointsPerSec: Double get() = if (dbm.size > 1 && tLastSec > tFirstSec) (dbm.size - 1) / (tLastSec - tFirstSec) else 0.0

    /** Estimated time of point i: the first point plus i at the measured rate. */
    fun timeOf(i: Int): Double = tFirstSec + (if (pointsPerSec > 0) i / pointsPerSec else 0.0)
}

/**
 * The tinySA text shell ("ch> " prompt, lines end with CR) and its binary scanraw frames.
 * Receive-only: this class only ever sends read and measurement commands. It never calls saveconfig or clearconfig.
 */
class TinySaShell(private val link: ByteLink, private val nowNs: () -> Long = System::nanoTime) {
    private val pending = ArrayList<Byte>()
    private val chunk = ByteArray(4096)

    companion object {
        val PROMPT = "ch> ".toByteArray(Charsets.US_ASCII)
        const val MAX_COMMAND = 47
        private val FORBIDDEN = setOf("saveconfig", "clearconfig", "reset", "dfu")
    }

    private fun sec() = nowNs() / 1e9

    private fun fill(deadlineNs: Long): Boolean {
        val left = ((deadlineNs - nowNs()) / 1_000_000).toInt()
        if (left <= 0) return false
        val n = link.read(chunk, minOf(left, 200))
        for (i in 0 until n) pending += chunk[i]
        return n > 0
    }

    private fun readUntilPrompt(timeoutMs: Int): ByteArray {
        val deadline = nowNs() + timeoutMs * 1_000_000L
        while (true) {
            if (endsWithPrompt()) break
            if (nowNs() >= deadline) break
            fill(deadline)
        }
        val out = pending.toByteArray()
        pending.clear()
        return out
    }

    private fun endsWithPrompt(): Boolean {
        val n = pending.size
        if (n < PROMPT.size) return false
        for (i in PROMPT.indices) if (pending[n - PROMPT.size + i] != PROMPT[i]) return false
        return true
    }

    private fun readByte(deadlineNs: Long): Int {
        while (pending.isEmpty()) {
            if (nowNs() >= deadlineNs) return -1
            fill(deadlineNs)
        }
        return pending.removeAt(0).toInt() and 0xFF
    }

    private fun check(text: String) {
        if (text.length > MAX_COMMAND) throw TinySaException("command too long for the tinySA (${text.length} > $MAX_COMMAND): $text")
        val word = text.trim().substringBefore(' ').lowercase()
        if (word in FORBIDDEN) throw TinySaException("refusing to send '$word': it changes what is stored in the analyzer")
    }

    /** Wake the shell and wait for the prompt. Returns false if the device never answered. */
    fun wake(timeoutMs: Int = 2000): Boolean {
        link.drain(); pending.clear()
        link.write("\r".toByteArray())
        val r = readUntilPrompt(timeoutMs)
        return r.size >= PROMPT.size && r.copyOfRange(r.size - PROMPT.size, r.size).contentEquals(PROMPT)
    }

    /** Send a command and return its reply lines (echo, blank lines and the prompt removed). */
    fun cmd(text: String, timeoutMs: Int = 10_000): List<String> {
        check(text)
        link.drain(); pending.clear()
        link.write((text + "\r").toByteArray(Charsets.US_ASCII))
        val raw = readUntilPrompt(timeoutMs)
        val lines = String(raw, Charsets.US_ASCII).replace("\r\n", "\n").replace('\r', '\n').split('\n')
        if (lines.none { it.trim() == "ch>" } && !String(raw, Charsets.US_ASCII).trimEnd().endsWith("ch>"))
            throw TinySaException("no prompt after '$text' (got ${raw.size} bytes)")
        return lines.drop(1).filter { it.isNotBlank() && it.trim() != "ch>" }
    }

    fun version(): List<String> = cmd("version")

    /**
     * One `scanraw`: [points] points between [startHz] and [stopHz] (equal for zero-span).
     * option bit 1 = send each point as measured (use this for time series).
     * dBm = raw / 32 - 128.
     */
    fun scanRaw(
        startHz: Long, stopHz: Long, points: Int, option: Int = 1, timeoutMs: Int = 30_000,
        progressEvery: Int = 0,
        onProgress: ((dbm: DoubleArray, from: Int, to: Int, tSec: Double) -> Unit)? = null,
    ): RawScan {
        val text = "scanraw $startHz $stopHz $points $option"
        check(text)
        if (option and 2 != 0) throw TinySaException("continuous scanraw is not supported here (it runs until input is sent)")
        link.drain(); pending.clear()
        val t0 = sec()
        link.write((text + "\r").toByteArray(Charsets.US_ASCII))
        val deadline = nowNs() + timeoutMs * 1_000_000L
        while (true) {
            val b = readByte(deadline)
            if (b < 0) throw TinySaException("timeout waiting for the start of scan data")
            if (b == '{'.code) break
        }
        val v = DoubleArray(points)
        var first = 0.0
        var reported = 0
        for (i in 0 until points) {
            val h = readByte(deadline)
            if (h != 'x'.code) throw TinySaException("scan frame error at point $i: expected 'x', got $h")
            val lo = readByte(deadline)
            val hi = readByte(deadline)
            if (lo < 0 || hi < 0) throw TinySaException("scan data cut short at point $i of $points")
            if (i == 0) first = sec()
            v[i] = (lo or (hi shl 8)) / 32.0 - 128.0
            // Live feedback while the scan is still running: hand over each batch of new points as it arrives.
            if (onProgress != null && progressEvery > 0 && i + 1 - reported >= progressEvery) {
                onProgress(v, reported, i + 1, sec())
                reported = i + 1
            }
        }
        val last = sec()
        if (onProgress != null && progressEvery > 0 && reported < points) onProgress(v, reported, points, last)
        if (readByte(deadline) != '}'.code) throw TinySaException("scan data did not end with '}'")
        readUntilPrompt(3000)
        return RawScan(v, t0, first, last)
    }
}
