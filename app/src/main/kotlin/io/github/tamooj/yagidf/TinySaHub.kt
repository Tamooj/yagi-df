package io.github.tamooj.yagidf

import android.app.Activity
import android.os.SystemClock
import yagidf.core.TinySaShell

/**
 * The one tinySA connection, shared by the screens. The shell's clock is the same one the phone's sensors use
 * (elapsedRealtime), so analyzer times and compass times can be compared directly.
 */
object TinySaHub {
    @Volatile var link: UsbLink? = null
        private set
    @Volatile var shell: TinySaShell? = null
        private set

    val connected: Boolean get() = shell != null

    /** Find the tinySA, get USB permission, open it and wake the shell. Reports progress through [say]. */
    fun connect(act: Activity, say: (String) -> Unit, done: (Boolean) -> Unit = {}) {
        val dev = UsbLink.find(act)
        if (dev == null) { say("No tinySA found. USB now: " + UsbLink.describeDevices(act)); done(false); return }
        say("Found %04x:%04x %s".format(dev.vendorId, dev.productId, dev.productName ?: ""))
        UsbLink.requestPermission(act, dev) { granted ->
            if (!granted) { say("USB permission refused. Tap Connect again and choose Allow."); done(false); return@requestPermission }
            Thread {
                try {
                    synchronized(this) {
                        link?.close(); link = null; shell = null
                        val l = UsbLink.open(act, dev)
                        val sh = TinySaShell(l, nowNs = { SystemClock.elapsedRealtimeNanos() })
                        val alive = sh.wake()
                        link = l; shell = sh
                        say(if (alive) "Connected: the tinySA answered." else "Port open, but no prompt from the tinySA yet (try Read settings).")
                        done(true)
                    }
                } catch (e: Exception) {
                    say("Connect failed: ${e.message}")
                    done(false)
                }
            }.start()
        }
    }

    fun drop() {
        synchronized(this) { link?.close(); link = null; shell = null }
    }
}
