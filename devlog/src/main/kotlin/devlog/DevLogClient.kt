package devlog

import yagidf.core.Json
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * DEVELOPMENT ONLY. Streams readings and log lines from the app to a listener on the desktop over the local
 * network, one JSON object per line (see devlog/listener/devlog_listener.py). It is meant to be removed from release
 * builds: it is unauthenticated plain TCP and sends raw sensor data.
 *
 * Never blocks the caller: messages go into a bounded queue (oldest dropped when full) and a background thread
 * connects, sends, and reconnects if the link drops. Uses only java.net, so it runs on the PC and on Android
 * (Android needs the INTERNET permission; raw sockets are not affected by the cleartext-HTTP rule).
 */
class DevLogClient(
    private val host: String,
    private val port: Int,
    private val clientName: String = "app",
    private val maxQueue: Int = 5000,
    private val reconnectMs: Long = 1500,
    private val connectTimeoutMs: Int = 2000,
    private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val queue = LinkedBlockingDeque<String>(maxQueue)
    private val running = AtomicBoolean(true)
    private val sentCount = AtomicLong()
    private val droppedCount = AtomicLong()
    @Volatile private var isConnected = false
    private val worker = Thread(::run, "devlog-client").apply { isDaemon = true }

    val sent: Long get() = sentCount.get()
    val dropped: Long get() = droppedCount.get()
    val connected: Boolean get() = isConnected
    val queued: Int get() = queue.size

    init { worker.start() }

    /** A free-text log line. */
    fun log(level: String, message: String) = event("log", mapOf("level" to level, "msg" to message))

    /** A typed record, e.g. event("sample", mapOf("heading" to 41.5, "dbm" to -63.0)). Fields must be JSON-able. */
    fun event(type: String, fields: Map<String, Any?> = emptyMap()) {
        val m = LinkedHashMap<String, Any?>()
        m["t"] = clock()
        m["type"] = type
        // The envelope keys are reserved: a field with the same name is kept under "_name" rather than lost.
        for ((k, v) in fields) m[if (k == "t" || k == "type") "_$k" else k] = v
        enqueue(Json.write(m, indent = false))
    }

    private fun enqueue(line: String) {
        while (!queue.offerLast(line)) {
            if (queue.pollFirst() != null) droppedCount.incrementAndGet()
        }
    }

    /** Wait until everything queued has been sent (or the timeout passes). Returns true if the queue drained. */
    fun flush(timeoutMs: Long = 3000): Boolean {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < end) {
            if (queue.isEmpty() && !busy) return true
            Thread.sleep(10)
        }
        return queue.isEmpty() && !busy
    }

    @Volatile private var busy = false

    override fun close() {
        flush(2000)
        running.set(false)
        worker.interrupt()
        worker.join(1000)
    }

    private fun run() {
        var pending: String? = null
        while (running.get()) {
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
                socket.tcpNoDelay = true
                val out = socket.getOutputStream()
                isConnected = true
                val hello = Json.write(
                    linkedMapOf("t" to clock(), "type" to "hello", "client" to clientName, "platform" to System.getProperty("os.name")),
                    indent = false,
                )
                out.write((hello + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
                while (running.get()) {
                    val line = pending ?: queue.poll(200, TimeUnit.MILLISECONDS)
                    if (line == null) { busy = false; continue }
                    busy = true
                    pending = line
                    out.write((line + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                    pending = null
                    sentCount.incrementAndGet()
                    if (queue.isEmpty()) busy = false
                }
            } catch (e: IOException) {
                // fall through: retry after a pause, keeping the unsent line
            } catch (e: InterruptedException) {
                // closing
            } finally {
                isConnected = false
                try { socket?.close() } catch (_: IOException) {}
            }
            if (running.get()) {
                busy = pending != null || queue.isNotEmpty()
                try { Thread.sleep(reconnectMs) } catch (_: InterruptedException) {}
            }
        }
        busy = false
    }
}
