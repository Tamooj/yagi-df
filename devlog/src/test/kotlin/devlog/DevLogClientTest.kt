package devlog

import yagidf.core.Json
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DevLogClientTest {
    private fun readLines(server: ServerSocket, count: Int, timeoutMs: Int = 5000): List<String> {
        server.soTimeout = timeoutMs
        val s = server.accept()
        s.soTimeout = timeoutMs
        val r = s.getInputStream().bufferedReader()
        val out = ArrayList<String>()
        try { while (out.size < count) out.add(r.readLine() ?: break) } catch (_: SocketTimeoutException) {}
        s.close()
        return out
    }

    @Test fun deliversHelloAndEventsInOrderAsJsonLines() {
        ServerSocket(0).use { server ->
            DevLogClient("127.0.0.1", server.localPort, "unit-test").use { c ->
                c.log("info", "first")
                c.event("sample", mapOf("heading" to 41.5, "dbm" to -63.0))
                c.event("compass", mapOf("heading" to 42.0))
                val lines = readLines(server, 4)
                assertEquals(4, lines.size, lines.toString())
                val objs = lines.map { Json.parse(it) as Map<*, *> }
                assertEquals(listOf("hello", "log", "sample", "compass"), objs.map { it["type"] })
                assertEquals("unit-test", objs[0]["client"])
                assertEquals(41.5, objs[2]["heading"])
                assertEquals("first", objs[1]["msg"])
                assertTrue(objs.all { it["t"] is Double })
            }
        }
    }

    @Test fun reservedFieldNamesDoNotClobberTheEnvelope() {
        ServerSocket(0).use { server ->
            DevLogClient("127.0.0.1", server.localPort, "reserved").use { c ->
                c.event("sensor_info", mapOf("type" to 4, "t" to 7, "name" to "gyro"))
                val objs = readLines(server, 2).map { Json.parse(it) as Map<*, *> }
                val m = objs[1]
                assertEquals("sensor_info", m["type"])
                assertEquals(4.0, m["_type"])
                assertEquals(7.0, m["_t"])
                assertEquals("gyro", m["name"])
            }
        }
    }

    @Test fun neverBlocksWhenNobodyIsListeningAndDropsOldest() {
        val free = ServerSocket(0).use { it.localPort }              // a port with nothing on it
        DevLogClient("127.0.0.1", free, "offline", maxQueue = 50, reconnectMs = 50).use { c ->
            val t0 = System.nanoTime()
            repeat(500) { c.event("sample", mapOf("n" to it)) }
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < 1000, "enqueue took $ms ms")
            assertTrue(c.queued <= 50)
            assertEquals(450L, c.dropped)
            assertEquals(false, c.connected)
        }
    }

    @Test fun reconnectsAndDeliversMessagesQueuedWhileDown() {
        val server = ServerSocket(0)
        val port = server.localPort
        val c = DevLogClient("127.0.0.1", port, "flaky", reconnectMs = 100)
        try {
            c.event("a")
            val first = readLines(server, 2)                        // hello + a, then the server drops the link
            assertEquals(2, first.size)
            server.close()
            c.event("b"); c.event("c")                              // while nothing is listening
            Thread.sleep(300)
            val back = ServerSocket(port)                           // listener comes back on the same port
            back.use {
                val lines = readLines(it, 3, timeoutMs = 2000)
                val types = lines.map { l -> (Json.parse(l) as Map<*, *>)["type"] }
                // "b" may be lost: plain TCP accepts the first write after the peer has gone, so one message at the
                // instant the link drops can vanish. Everything queued after that must arrive.
                assertTrue(types.contains("c"), types.toString())
                assertEquals("hello", types.first())              // the new connection says hello again
            }
        } finally {
            c.close()
        }
    }

    @Test fun closeFlushesWhatIsQueued() {
        ServerSocket(0).use { server ->
            val c = DevLogClient("127.0.0.1", server.localPort, "flush")
            repeat(200) { c.event("x", mapOf("i" to it)) }
            val reader = Thread { }
            reader.start()
            val lines = ArrayList<String>()
            val t = Thread {
                server.soTimeout = 5000
                val s = server.accept()
                val r = s.getInputStream().bufferedReader()
                while (lines.size < 201) lines.add(r.readLine() ?: break)
                s.close()
            }
            t.start()
            assertTrue(c.flush(4000))
            c.close()
            t.join(4000)
            assertEquals(201, lines.size)                           // hello + 200
        }
    }
}
