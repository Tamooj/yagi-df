package devlog

import yagidf.core.Angles
import yagidf.core.AntennaPattern
import yagidf.core.Simulator

/**
 * DEVELOPMENT ONLY. Sends a synthetic calibration-style swing and some log lines to the desktop listener, to prove
 * the link end to end.   Run:  gradlew :core:devLogDemo -PdevHost=192.168.1.50 [-PdevPort=9777]
 * This is the same client the Android app will use, fed with made-up readings.
 */
fun main(args: Array<String>) {
    val host = args.getOrNull(0) ?: "127.0.0.1"
    val port = args.getOrNull(1)?.toInt() ?: 9777
    println("streaming a synthetic swing to $host:$port")
    DevLogClient(host, port, clientName = "devlog-demo").use { c ->
        c.log("info", "demo start")
        val sim = Simulator(1)
        val pattern = AntennaPattern.gaussian(50.0, 20.0, 1.0)
        var heading = 30.0
        repeat(60) { i ->
            heading += 3.0
            val level = -60.0 + pattern.relDbAt(heading - 90.0) + sim.gaussian() * 0.5
            c.event("compass", mapOf("heading" to Angles.wrap360(heading), "pitch" to 1.2, "roll" to -0.4))
            c.event("sample", mapOf("heading" to Angles.wrap360(heading), "dbm" to level, "freqHz" to 462_587_500, "seq" to i))
            Thread.sleep(50)
        }
        c.log("info", "demo done")
        val ok = c.flush(3000)
        println("sent=${c.sent} dropped=${c.dropped} queued=${c.queued} connected=${c.connected} drained=$ok")
    }
}
