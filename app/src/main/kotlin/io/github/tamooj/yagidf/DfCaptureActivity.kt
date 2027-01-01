package io.github.tamooj.yagidf

import android.app.Activity
import android.graphics.Typeface
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yagidf.core.Angles
import yagidf.core.AntennaPattern
import yagidf.core.DfCapture
import yagidf.core.HeadingSample
import yagidf.core.LevelBlock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.max

/**
 * Direction-finding capture. Antenna on the tinySA, phone on the boom. Press Start, swing the Yagi across the
 * signal for the set time, and the app pairs the analyzer's levels with the compass heading, finds the timing
 * delay between them, and fits the bearing. Receive-only. Keep the RX pad in place while the radio is keyed.
 */
class DfCaptureActivity : Activity(), SensorEventListener {
    private lateinit var live: TextView
    private lateinit var result: TextView
    private lateinit var freq: EditText
    private lateinit var seconds: EditText
    private lateinit var padField: EditText
    private lateinit var widthField: EditText
    private lateinit var startButton: Button
    private lateinit var mountButton: Button
    private lateinit var sm: SensorManager
    private val ui = Handler(Looper.getMainLooper())

    private val rot = FloatArray(9)
    private var useBack = true
    private var declination = 0.0
    @Volatile private var liveHeading = Double.NaN
    @Volatile private var rawHeading = Double.NaN      // phone heading before the boom offset
    @Volatile private var mountOffset = 0.0
    private lateinit var knownField: EditText
    @Volatile private var lastLevel = Double.NaN
    @Volatile private var running = false
    @Volatile private var stopRequested = false
    @Volatile private var status = "idle"
    private var worker: Thread? = null

    private val headings: MutableList<HeadingSample> = Collections.synchronizedList(ArrayList())
    private val levels: MutableList<LevelBlock> = Collections.synchronizedList(ArrayList())

    private val refresh = object : Runnable {
        override fun run() {
            val h = if (liveHeading.isNaN()) "--" else "%.1f".format(Angles.wrap360(liveHeading + declination))
            val l = if (lastLevel.isNaN()) "--" else "%.1f".format(lastLevel)
            live.text = "HEADING %s deg true\nLEVEL %s dBm at analyzer\n%s\nblocks %d   headings %d\ntinySA %s\nboom offset %+.1f deg".format(
                h, l, status, levels.size, headings.size, if (TinySaHub.connected) "connected" else "NOT connected", mountOffset)
            ui.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        try {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
                declination = GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination.toDouble()
            }
        } catch (_: SecurityException) {}

        val root = Ui.column(this)
        mountOffset = Mount.offsetDeg(this)
        fun field(hint: String, value: String, decimal: Boolean) = EditText(this).apply {
            this.hint = hint; setText(value); setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
        }
        root.addView(TextView(this).apply { text = "DF capture"; textSize = 20f; setTypeface(null, Typeface.BOLD) })
        root.addView(btn("Connect tinySA") { TinySaHub.connect(this@DfCaptureActivity, ::say) })
        root.addView(btn("Prepare: input HIGH, attenuation 0") { prepare() })
        freq = field("signal, MHz", "462.5875", true)
        seconds = field("capture seconds", "20", false)
        padField = field("RX pad, dB", "40", true)
        widthField = field("assumed beamwidth (3 dB), degrees", "50", true)
        for ((label, f) in listOf("Signal frequency, MHz" to freq, "Capture time, s" to seconds, "RX pad between antenna and tinySA, dB" to padField, "Assumed Yagi beamwidth (3 dB), deg" to widthField)) {
            root.addView(TextView(this).apply { text = label; textSize = 11f })
            root.addView(f)
        }
        mountButton = btn("") { useBack = !useBack; mountText() }
        mountText()
        root.addView(mountButton)
        startButton = btn("Start capture") { if (running) stopRequested = true else start() }
        root.addView(startButton)

        // One-time alignment of the phone to the boom: point the boom at something whose magnetic bearing you know.
        root.addView(TextView(this).apply { text = "Phone twist on the boom (one-time alignment)"; textSize = 11f })
        knownField = field("boom is pointing at (magnetic), degrees", "", true)
        root.addView(knownField)
        root.addView(btn("Set boom offset from that bearing") { calibrateOffset() })
        root.addView(btn("Clear boom offset") { setOffset(0.0) })

        live = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 13f }
        result = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        val right = Ui.column(this).apply { addView(live); addView(result) }
        setContentView(Ui.twoColumns(this, root, right))
    }

    private fun setOffset(deg: Double) {
        mountOffset = Angles.wrap180(deg)
        Mount.setOffsetDeg(this, mountOffset)
        say("Boom offset is now %+.1f deg (added to the phone's heading).".format(mountOffset))
    }

    private fun calibrateOffset() {
        val known = knownField.text.toString().toDoubleOrNull()
        if (known == null || rawHeading.isNaN()) { say("Enter the magnetic bearing the boom is pointing at, with the phone mounted and steady."); return }
        setOffset(Angles.wrap180(known - rawHeading))
    }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun mountText() { mountButton.text = if (useBack) "Boom = BACK of phone (upright on handle)  [tap to change]" else "Boom = TOP edge of phone (flat)  [tap to change]" }

    private fun say(s: String) {
        runOnUiThread { result.text = (result.text.toString() + "\n" + s).trim() }
        DevStream.client?.event("df_log", mapOf("msg" to s))
    }

    override fun onResume() {
        super.onResume()
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(this, it, 10_000) }
        ui.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(refresh)
        sm.unregisterListener(this)
        stopRequested = true
    }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        val top = Angles.wrap360(Math.toDegrees(atan2(rot[1].toDouble(), rot[4].toDouble())))
        val back = Angles.wrap360(Math.toDegrees(atan2(-rot[2].toDouble(), -rot[5].toDouble())))
        rawHeading = if (useBack) back else top
        val h = Angles.wrap360(rawHeading + mountOffset)
        liveHeading = h
        if (running) headings += HeadingSample(e.timestamp / 1e9, h)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun prepare() {
        val sh = TinySaHub.shell ?: run { say("Not connected. Tap Connect tinySA first."); return }
        Thread {
            try {
                sh.cmd("mode high input")
                sh.cmd("attenuate 0")
                say("tinySA: input HIGH (240-960 MHz), internal attenuation 0 dB. Not saved; power-cycle to undo.")
            } catch (e: Exception) { say("Prepare failed: ${e.message}") }
        }.start()
    }

    private fun start() {
        val sh = TinySaHub.shell ?: run { say("Not connected. Tap Connect tinySA first."); return }
        val mhz = freq.text.toString().toDoubleOrNull()
        val secs = seconds.text.toString().toIntOrNull()
        val pad = padField.text.toString().toDoubleOrNull()
        val width = widthField.text.toString().toDoubleOrNull()
        if (mhz == null || secs == null || secs < 5 || secs > 120 || pad == null || width == null || width < 10) {
            say("Check the fields: frequency in MHz, 5 to 120 seconds, pad in dB, beamwidth of at least 10 degrees."); return
        }
        if (mhz < 240.0 || mhz > 960.0) say("Note: ${mhz} MHz is outside the HIGH input range (240-960 MHz); use the low input for that.")
        if (pad < 20.0) { say("Refusing to capture with less than 20 dB of pad: a keyed radio nearby can damage the tinySA input."); return }

        headings.clear(); levels.clear(); lastLevel = Double.NaN
        result.text = ""
        stopRequested = false
        running = true
        startButton.text = "Stop capture"
        status = "CAPTURING"
        val hz = Math.round(mhz * 1e6)
        DevStream.client?.event("df_start", mapOf("mhz" to mhz, "seconds" to secs, "padDb" to pad, "beamwidth" to width,
            "declination" to declination, "mount" to if (useBack) "back" else "top", "boomOffset" to mountOffset))
        worker = Thread {
            val endNs = SystemClock.elapsedRealtimeNanos() + secs * 1_000_000_000L
            try {
                while (!stopRequested && SystemClock.elapsedRealtimeNanos() < endNs) {
                    val scan = sh.scanRaw(hz, hz, CHUNK_POINTS, 1, timeoutMs = 20_000)
                    val block = max(1, (scan.pointsPerSec / BLOCK_RATE_HZ).toInt())
                    val b = DfCapture.blockAverage(scan, block)
                    levels += b
                    if (b.isNotEmpty()) lastLevel = b.last().dbm
                    DevStream.client?.event("df_levels", mapOf("t0" to b.firstOrNull()?.tSec, "rate" to scan.pointsPerSec,
                        "tCmd" to scan.tCommandSec, "tFirst" to scan.tFirstSec, "dbm" to b.map { Math.round(it.dbm * 100) / 100.0 }))
                }
            } catch (e: Exception) {
                say("Capture failed: ${e.message}")
            }
            running = false
            finish(pad, width)
        }.also { it.start() }
    }

    private fun finish(pad: Double, width: Double) {
        status = "analysing"
        val hs = synchronized(headings) { ArrayList(headings) }
        val ls = synchronized(levels) { ArrayList(levels) }
        val sb = StringBuilder()
        val pattern = AntennaPattern.gaussian(width, 20.0)
        val r = DfCapture.solve(ls, hs, pattern, pad)
        if (r == null) sb.appendLine("Not enough data to fit (${ls.size} level blocks, ${hs.size} headings).")
        else {
            val magnetic = r.fit.bearingDeg
            sb.appendLine("BEARING  %.1f deg magnetic = %.1f deg true (+/- %.1f, optimistic)".format(magnetic, Angles.wrap360(magnetic + declination), r.fit.sigmaDeg))
            sb.appendLine("peak level at the antenna (pad added back) %.1f dBm".format(r.peakEffectiveDbm))
            sb.appendLine("signal range over the swing %.1f dB, swept %.0f deg, %d level blocks".format(r.dynamicRangeDb, r.headingCoverageDeg, r.blocks))
            sb.appendLine("level delay vs compass %+.0f ms (fit %.2f dB rms, %.2f dB rms with no delay)".format(r.levelDelaySec * 1000, r.fit.rmsResidualDb, r.rmsAtZeroDelayDb))
            for (w in r.warnings) sb.appendLine("! $w")
            DevStream.client?.event("df_result", mapOf("bearingMag" to magnetic, "sigma" to r.fit.sigmaDeg, "delaySec" to r.levelDelaySec,
                "rms" to r.fit.rmsResidualDb, "rmsZeroDelay" to r.rmsAtZeroDelayDb, "peakDbm" to r.peakEffectiveDbm,
                "rangeDb" to r.dynamicRangeDb, "coverage" to r.headingCoverageDeg, "warnings" to r.warnings))
        }
        sb.appendLine("saved: " + saveCsv(hs, ls))
        DevStream.client?.let { c -> hs.forEachIndexed { i, h -> if (i % 2 == 0) c.event("df_heading", mapOf("tSec" to h.tSec, "h" to h.headingDeg)) } }
        status = "idle"
        runOnUiThread { result.text = (result.text.toString() + "\n" + sb).trim(); startButton.text = "Start capture" }
    }

    private fun saveCsv(hs: List<HeadingSample>, ls: List<LevelBlock>): String = try {
        val dir = getExternalFilesDir(null) ?: filesDir
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        File(dir, "df-$stamp-headings.csv").writeText("t_s,heading_mag\n" + hs.joinToString("\n") { "${it.tSec},${it.headingDeg}" })
        File(dir, "df-$stamp-levels.csv").writeText("t_s,dbm\n" + ls.joinToString("\n") { "${it.tSec},${it.dbm}" })
        "${dir.path}/df-$stamp-*.csv"
    } catch (e: Exception) { "could not save: ${e.message}" }

    companion object {
        /** Points per scanraw command: below the 30,000 already proven on the bench. */
        const val CHUNK_POINTS = 20_000
        /** Level blocks per second after averaging (matches the compass rate). */
        const val BLOCK_RATE_HZ = 100.0
    }
}
