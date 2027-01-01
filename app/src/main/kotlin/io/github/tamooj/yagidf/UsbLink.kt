package io.github.tamooj.yagidf

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import yagidf.core.ByteLink
import java.io.IOException

/** A tinySA on the phone's USB port, as a [ByteLink] for the core's TinySaShell. */
class UsbLink private constructor(private val port: UsbSerialPort) : ByteLink {

    override fun write(bytes: ByteArray) {
        port.write(bytes, 2000)
    }

    override fun read(buf: ByteArray, timeoutMs: Int): Int =
        try { port.read(buf, timeoutMs) } catch (e: IOException) { throw e }

    override fun drain() {
        val tmp = ByteArray(1024)
        var guard = 0
        while (guard++ < 200 && port.read(tmp, 15) > 0) { /* discard */ }
    }

    fun close() {
        try { port.close() } catch (_: Exception) {}
    }

    companion object {
        private const val ACTION_PERMISSION = "io.github.tamooj.yagidf.USB_PERMISSION"
        const val TINYSA_VID = 0x0483
        const val TINYSA_PID = 0x5740

        private fun prober(): UsbSerialProber {
            val t = ProbeTable()
            t.addProduct(TINYSA_VID, TINYSA_PID, CdcAcmSerialDriver::class.java)
            return UsbSerialProber(t)
        }

        /** What is plugged in, as text for the screen. */
        fun describeDevices(ctx: Context): String {
            val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            if (um.deviceList.isEmpty()) return "no USB devices attached"
            return um.deviceList.values.joinToString("\n") {
                "%04x:%04x %s%s".format(it.vendorId, it.productId, it.productName ?: "", if (um.hasPermission(it)) "" else " (no permission yet)")
            }
        }

        fun find(ctx: Context): UsbDevice? {
            val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            val known = um.deviceList.values.firstOrNull { it.vendorId == TINYSA_VID && it.productId == TINYSA_PID }
            if (known != null) return known
            // Anything else that looks like a serial device (for a different tinySA model or firmware).
            return UsbSerialProber.getDefaultProber().findAllDrivers(um).firstOrNull()?.device
        }

        /** Ask Android for permission to use the device (shows the system dialog the first time). */
        fun requestPermission(ctx: Context, dev: UsbDevice, onResult: (Boolean) -> Unit) {
            val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            if (um.hasPermission(dev)) { onResult(true); return }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    ctx.unregisterReceiver(this)
                    onResult(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
            }
            ctx.registerReceiver(receiver, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
            // Must be mutable: the system adds the device and the answer to this intent.
            val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ACTION_PERMISSION).setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE)
            um.requestPermission(dev, pi)
        }

        /** Open the serial port of a device we already have permission for. Throws with a readable message. */
        fun open(ctx: Context, dev: UsbDevice): UsbLink {
            val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            val driver = prober().probeDevice(dev) ?: UsbSerialProber.getDefaultProber().probeDevice(dev)
                ?: throw IOException("no serial driver for %04x:%04x".format(dev.vendorId, dev.productId))
            val conn = um.openDevice(dev) ?: throw IOException("Android would not open the USB device (permission?)")
            val port = driver.ports[0]
            port.open(conn)
            port.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            try { port.dtr = true; port.rts = true } catch (_: Exception) { /* not every driver supports it */ }
            return UsbLink(port)
        }
    }
}
