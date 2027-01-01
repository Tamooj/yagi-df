package io.github.tamooj.yagidf

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yagidf.core.TinySaShell
import java.util.concurrent.Executors
import kotlin.math.sqrt

/**
 * tinySA link check. Plug the tinySA into the phone's USB port (USB-C to micro-USB, phone as host), tap Connect,
 * allow the USB permission dialog, then read its settings and take a one-frequency measurement.
 * Receive-only. Never saves anything in the analyzer. Keep the 40 dB pad on when a radio is nearby.
 */
class TinySaActivity : Activity() {
    private lateinit var log: TextView
    private lateinit var freqField: EditText
    private lateinit var pointsField: EditText
    private val io = Executors.newSingleThreadExecutor()
    private var link: UsbLink? = null
    private var shell: TinySaShell? = null
    private val lines = ArrayList<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(32 + b.left, 32 + b.top, 32 + b.right, 32 + b.bottom)
                insets
            }
        }
        root.addView(TextView(this).apply { text = "tinySA link"; textSize = 20f; setTypeface(null, Typeface.BOLD) })
        root.addView(button("Connect") { connect() })
        root.addView(button("Read settings") { readSettings() })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Input HIGH", true) { send("mode high input", "input HIGH (240-960 MHz)") })
        row.addView(button("Input LOW", true) { send("mode low input", "input LOW (0.1-350 MHz)") })
        row.addView(button("Atten 0", true) { send("attenuate 0", "internal attenuation pinned at 0 dB") })
        root.addView(row)
        freqField = EditText(this).apply { hint = "frequency, MHz"; setText("462.5875"); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; setSingleLine() }
        pointsField = EditText(this).apply { hint = "points"; setText("3000"); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine() }
        root.addView(freqField)
        root.addView(pointsField)
        root.addView(button("Measure (zero-span)") { measure() })
        log = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        root.addView(ScrollView(this).apply { addView(log) })
        setContentView(root)
        say("USB now: " + UsbLink.describeDevices(this))
        say("Keep the 40 dB pad between the antenna and the tinySA.")
        // Started by plugging the tinySA in: connect straight away.
        if (intent?.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) connect()
    }

    private fun button(label: String, inRow: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = if (inRow) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun say(s: String) {
        runOnUiThread {
            lines += s
            if (lines.size > 200) lines.removeAt(0)
            log.text = lines.joinToString("\n")
        }
        DevStream.client?.event("tinysa_log", mapOf("msg" to s))
    }

    private fun connect() {
        val dev = UsbLink.find(this)
        if (dev == null) { say("No tinySA found. USB now: " + UsbLink.describeDevices(this)); return }
        say("Found %04x:%04x %s".format(dev.vendorId, dev.productId, dev.productName ?: ""))
        UsbLink.requestPermission(this, dev) { granted ->
            if (!granted) { say("USB permission refused. Tap Connect again and choose Allow."); return@requestPermission }
            io.execute {
                try {
                    link?.close()
                    val l = UsbLink.open(this, dev)
                    val sh = TinySaShell(l)
                    val alive = sh.wake()
                    link = l; shell = sh
                    say(if (alive) "Connected: the tinySA answered." else "Port open, but no prompt from the tinySA yet (try Read settings).")
                } catch (e: Exception) {
                    say("Connect failed: ${e.message}")
                }
            }
        }
    }

    private fun run(what: String, body: (TinySaShell) -> Unit) {
        val sh = shell
        if (sh == null) { say("Not connected. Tap Connect first."); return }
        io.execute {
            try { body(sh) } catch (e: Exception) { say("$what failed: ${e.message}") }
        }
    }

    private fun readSettings() = run("Read settings") { sh ->
        sh.wake()
        val v = sh.version()
        say("version: " + v.joinToString(" | "))
        say("sweep: " + sh.cmd("sweep").joinToString(" "))
        say("rbw: " + sh.cmd("rbw").lastOrNull())
        say("attenuation: " + sh.cmd("attenuate").lastOrNull() + " dB")
        DevStream.client?.event("tinysa_settings", mapOf("version" to v.joinToString(" | ")))
    }

    private fun send(command: String, meaning: String) = run(command) { sh ->
        sh.cmd(command)
        say("set: $meaning (not saved in the analyzer; power-cycle it to undo)")
    }

    private fun measure() {
        val mhz = freqField.text.toString().toDoubleOrNull()
        val n = pointsField.text.toString().toIntOrNull()
        if (mhz == null || n == null || n < 10 || n > 60_000) { say("Enter a frequency in MHz and 10 to 60000 points."); return }
        run("Measure") { sh ->
            val f = Math.round(mhz * 1e6)
            val s = sh.scanRaw(f, f, n, 1)
            val mean = s.dbm.average()
            val sd = sqrt(s.dbm.sumOf { (it - mean) * (it - mean) } / s.dbm.size)
            val first = s.tFirstSec - s.tCommandSec
            say("%.4f MHz, %d points: mean %.1f, min %.1f, max %.1f dBm, sd %.2f dB".format(mhz, n, mean, s.dbm.min(), s.dbm.max(), sd))
            say("rate %.0f points/s, first point after %.2f s, total %.2f s".format(s.pointsPerSec, first, s.tLastSec - s.tCommandSec))
            DevStream.client?.event("tinysa_measure", mapOf("mhz" to mhz, "points" to n, "mean" to mean, "min" to s.dbm.min(),
                "max" to s.dbm.max(), "sd" to sd, "rate" to s.pointsPerSec, "firstDelay" to first))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.execute { link?.close() }
        io.shutdown()
    }
}
