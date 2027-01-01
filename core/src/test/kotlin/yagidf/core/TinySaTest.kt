package yagidf.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A pretend tinySA: echoes commands, answers version, and sends scanraw frames in small pieces. */
class FakeTinySa(private val chunkSize: Int = 7, private val levelDbm: (Int) -> Double = { -100.0 }) : ByteLink {
    val received = StringBuilder()
    private val out = ArrayDeque<Byte>()
    private var inbuf = StringBuilder()
    var silent = false

    override fun write(bytes: ByteArray) {
        for (b in bytes) {
            val c = b.toInt().toChar()
            received.append(c)
            if (c == '\r') { handle(inbuf.toString()); inbuf = StringBuilder() } else inbuf.append(c)
        }
    }

    private fun emit(s: String) = s.toByteArray(Charsets.US_ASCII).forEach { out.addLast(it) }

    private fun handle(line: String) {
        if (silent) return
        emit("$line\r\n")
        val w = line.trim().split(' ')
        when (w[0]) {
            "" -> {}
            "version" -> emit("tinySA_v1.4-175-g1419a93\r\nHW Version:V0.3.3\r\n")
            "scanraw" -> {
                val n = w[3].toInt()
                emit("{")
                for (i in 0 until n) {
                    val raw = Math.round((levelDbm(i) + 128.0) * 32.0).toInt()
                    out.addLast('x'.code.toByte()); out.addLast((raw and 0xFF).toByte()); out.addLast((raw shr 8).toByte())
                }
                emit("}\r\n")
            }
            "sweep" -> emit("350000000 350000000 290\r\n")
            else -> emit("?\r\n")
        }
        emit("ch> ")
    }

    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        if (out.isEmpty()) { Thread.sleep(minOf(timeoutMs, 5).toLong()); return 0 }
        var n = 0
        while (n < minOf(buf.size, chunkSize) && out.isNotEmpty()) buf[n++] = out.removeFirst()
        return n
    }

    override fun drain() { out.clear() }
}

class TinySaTest {
    @Test fun wakeAndVersion() {
        val sh = TinySaShell(FakeTinySa())
        assertTrue(sh.wake())
        val v = sh.version()
        assertEquals("tinySA_v1.4-175-g1419a93", v[0])
        assertEquals(2, v.size)
    }

    @Test fun scanRawDecodesLevelsAcrossSmallChunks() {
        val sh = TinySaShell(FakeTinySa(chunkSize = 5) { i -> -42.9 + i * 0.5 })
        sh.wake()
        val s = sh.scanRaw(462_587_000, 462_587_000, 200)
        assertEquals(200, s.dbm.size)
        assertEquals(-42.9, s.dbm[0], 1.0 / 32)
        assertEquals(-42.9 + 199 * 0.5, s.dbm[199], 1.0 / 32)
        assertTrue(s.tFirstSec >= s.tCommandSec && s.tLastSec >= s.tFirstSec)
    }

    @Test fun progressBatchesCoverEveryPointOnceInOrder() {
        val sh = TinySaShell(FakeTinySa(chunkSize = 5) { i -> -90.0 + i * 0.25 })
        sh.wake()
        val seen = ArrayList<Pair<Int, Int>>()
        var ok = true
        val s = sh.scanRaw(1, 1, 1000, progressEvery = 150) { dbm, from, to, _ ->
            seen += from to to
            for (i in from until to) if (Math.abs(dbm[i] - (-90.0 + i * 0.25)) > 1.0 / 32) ok = false
        }
        assertTrue(ok)
        assertEquals(1000, s.dbm.size)
        assertEquals(0, seen.first().first)
        assertEquals(1000, seen.last().second)
        for (k in 1 until seen.size) assertEquals(seen[k - 1].second, seen[k].first)
        assertTrue(seen.size in 6..8, "batches: ${seen.size}")
    }

    @Test fun replyAfterScanIsClean() {
        val sh = TinySaShell(FakeTinySa())
        sh.wake()
        sh.scanRaw(100_000_000, 100_000_000, 50)
        assertEquals(listOf("350000000 350000000 290"), sh.cmd("sweep"))   // the scan's trailing prompt did not leak in
    }

    @Test fun timeOfUsesMeasuredRate() {
        val s = RawScan(DoubleArray(101), 10.0, 10.13, 10.13 + 2.0)
        assertEquals(50.0, s.pointsPerSec, 1e-9)
        assertEquals(10.13 + 1.0, s.timeOf(50), 1e-9)
    }

    @Test fun refusesCommandsThatWouldChangeStoredSettings() {
        val f = FakeTinySa()
        val sh = TinySaShell(f)
        assertFailsWith<TinySaException> { sh.cmd("saveconfig") }
        assertFailsWith<TinySaException> { sh.cmd("clearconfig 1234") }
        assertFailsWith<TinySaException> { sh.cmd("reset") }
        assertEquals("", f.received.toString())
    }

    @Test fun refusesOverlongCommands() {
        val sh = TinySaShell(FakeTinySa())
        assertFailsWith<TinySaException> { sh.cmd("x".repeat(48)) }
    }

    @Test fun deadDeviceGivesAClearError() {
        val f = FakeTinySa().also { it.silent = true }
        val sh = TinySaShell(f)
        assertTrue(!sh.wake(200))
        assertFailsWith<TinySaException> { sh.cmd("version", timeoutMs = 200) }
        assertFailsWith<TinySaException> { sh.scanRaw(1, 1, 10, timeoutMs = 200) }
    }

    @Test fun continuousOptionIsRejected() {
        assertFailsWith<TinySaException> { TinySaShell(FakeTinySa()).scanRaw(1, 1, 10, option = 3) }
    }
}
