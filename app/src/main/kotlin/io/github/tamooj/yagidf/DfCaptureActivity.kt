package io.github.tamooj.yagidf

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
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
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yagidf.core.Angles
import yagidf.core.AntennaPattern
import yagidf.core.Bearing
import yagidf.core.LatLon
import yagidf.core.DfCapture
import yagidf.core.HeadingSample
import yagidf.core.LevelBlock
import yagidf.core.Pref
import yagidf.core.Prefs
import yagidf.core.StepScan
import yagidf.core.ToneRange
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.log10
import kotlin.math.max

/**
 * Direction-finding capture, in three tabs: Settings (set up once), Live (the plot, the numbers, Start/Stop) and Log.
 * Antenna on the tinySA, phone on the boom. Press Start, swing the Yagi across the signal for the set time, and the
 * app pairs the analyzer's levels with the compass heading, finds the timing delay between them, and fits the bearing.
 * Receive-only. Keep the RX pad in place while the radio is keyed.
 */
class DfCaptureActivity : Activity(), SensorEventListener {
    private lateinit var result: TextView
    private lateinit var freq: EditText
    private lateinit var seconds: EditText
    private lateinit var padField: EditText
    private lateinit var widthField: EditText
    private lateinit var keepField: EditText
    private lateinit var knownField: EditText
    private lateinit var startButton: Button
    private lateinit var mountButton: Button
    private lateinit var sm: SensorManager
    private lateinit var lm: LocationManager
    private lateinit var hostField: EditText
    private lateinit var streamButton: Button
    @Volatile private var haveFix = false
    @Volatile private var lastLoc: Location? = null
    private lateinit var contacts: ContactsPage
    private lateinit var saveButton: Button
    private lateinit var gainField: EditText
    private lateinit var antennaField: EditText

    /** The last good fit, waiting to be saved into a contact. */
    private class Pending(val bearing: Bearing, val base: String?, val warnings: Int)
    @Volatile private var pending: Pending? = null
    @Volatile private var captureMhz = Double.NaN
    private val ui = Handler(Looper.getMainLooper())

    private val rot = FloatArray(9)
    private var useBack = true
    private var declination = 0.0
    @Volatile private var liveHeading = Double.NaN
    @Volatile private var rawHeading = Double.NaN      // phone heading before the boom offset
    @Volatile private var mountOffset = 0.0
    @Volatile private var lastLevel = Double.NaN
    @Volatile private var running = false
    @Volatile private var stopRequested = false
    @Volatile private var status = "idle"
    @Volatile private var notice = ""
    @Volatile private var captureStartNs = 0L
    @Volatile private var captureSecs = 0
    private var worker: Thread? = null

    private val headings: MutableList<HeadingSample> = Collections.synchronizedList(ArrayList())
    private val levels: MutableList<LevelBlock> = Collections.synchronizedList(ArrayList())

    private lateinit var pal: Palette
    private lateinit var polar: PolarView
    private lateinit var headingText: TextView
    private lateinit var levelText: TextView
    private lateinit var peakText: TextView
    private lateinit var statusText: TextView
    private val pages = ArrayList<View>()
    private val tabButtons = ArrayList<Button>()
    @Volatile private var tone: Tone? = null
    @Volatile private var showTrue = true
    @Volatile private var toneAuto = true
    @Volatile private var peakHold = Double.NaN
    private var toneRange = ToneRange()

    private val rbwButtons = LinkedHashMap<Int, Button>()
    @Volatile private var rbwKhz = 30

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    private val refresh = object : Runnable {
        override fun run() {
            val shift = if (showTrue) declination else 0.0
            val dh = if (liveHeading.isNaN()) Double.NaN else Angles.wrap360(liveHeading + shift)
            polar.heading = dh
            polar.invalidate()
            headingText.text = if (dh.isNaN()) "---\u00B0" else "%03.0f\u00B0".format(dh)
            levelText.text = if (lastLevel.isNaN()) "-- dBm" else "%.1f dBm".format(lastLevel)
            peakText.text = if (peakHold.isNaN()) "" else "peak %.1f dBm".format(peakHold)
            val pk = polar.peakIndex()
            val sb = StringBuilder()
            if (running) sb.append("CAPTURING %d / %d s".format(((SystemClock.elapsedRealtimeNanos() - captureStartNs) / 1_000_000_000L).coerceAtLeast(0), captureSecs))
            else sb.append(status)
            if (!TinySaHub.connected) sb.append("\ntinySA NOT connected (Settings tab)")
            if (showTrue && !haveFix) sb.append("\nno GPS fix yet: true north may be off")
            if (pk >= 0) sb.append("\npeak %d\u00B0 %s".format(((pk * 5 + 2) % 360), if (showTrue) "true" else "magnetic"))
            if (notice.isNotEmpty()) sb.append("\n").append(notice)
            statusText.text = sb.toString()
            ui.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
        // Development convenience: resume streaming if it was on when the app was last used.
        if (DevStream.wantedOn(this) && DevStream.client == null) DevStream.start(this, DevStream.host(this), sm)

        pal = Settings.palette(this)
        mountOffset = Mount.offsetDeg(this)
        showTrue = Settings.showTrue(this)
        toneAuto = Settings.toneAuto(this)
        rbwKhz = Settings.text(this, Prefs.RBW).toIntOrNull()?.takeIf { it in RBW_CHOICES } ?: 30
        toneRange = ToneRange(
            Settings.text(this, Prefs.TONE_FLOOR).toDoubleOrNull() ?: Double.NaN,
            Settings.text(this, Prefs.TONE_TOP).toDoubleOrNull() ?: Double.NaN)

        result = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f }

        // ---- Settings tab: capture setup on the left, app settings on the right ----
        // A field with a key is saved on every keystroke, so the last value survives the app being closed or replaced.
        fun field(hint: String, value: String, decimal: Boolean, key: Pref<String>? = null) = EditText(this).apply {
            this.hint = hint; setText(value); setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            if (key != null) addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { val v = s.toString().trim(); if (v.isNotEmpty()) Settings.setText(this@DfCaptureActivity, key, v) }
            })
        }
        val setup = Ui.column(this)
        setup.addView(TextView(this).apply { text = "Capture setup"; textSize = 16f; setTypeface(null, Typeface.BOLD) })
        setup.addView(btn("Connect tinySA") { TinySaHub.connect(this@DfCaptureActivity, ::say) })
        setup.addView(btn("Prepare: input HIGH, attenuation 0") { prepare() })
        freq = field("signal, MHz", Settings.text(this, Prefs.FREQ), true, Prefs.FREQ)
        seconds = field("capture seconds", Settings.text(this, Prefs.SECONDS), false, Prefs.SECONDS)
        padField = field("RX pad, dB", Settings.text(this, Prefs.PAD), true, Prefs.PAD)
        widthField = field("assumed beamwidth (3 dB), degrees", Settings.text(this, Prefs.WIDTH), true, Prefs.WIDTH)
        keepField = field("captures to keep", Settings.text(this, Prefs.KEEP), false, Prefs.KEEP)
        gainField = field("Yagi gain, dBi", Settings.text(this, Prefs.GAIN), true, Prefs.GAIN).apply { inputType = inputType or InputType.TYPE_NUMBER_FLAG_SIGNED }
        antennaField = EditText(this).apply {
            hint = "antenna label"; setText(Settings.text(this@DfCaptureActivity, Prefs.ANTENNA)); setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { val v = s.toString().trim(); if (v.isNotEmpty()) Settings.setText(this@DfCaptureActivity, Prefs.ANTENNA, v) }
            })
        }
        for ((label, f) in listOf("Signal frequency, MHz" to freq, "Capture time, s" to seconds,
            "RX pad between antenna and tinySA, dB (0 if the pad is on the radio)" to padField, "Assumed Yagi beamwidth (3 dB), deg" to widthField,
            "Capture sessions to keep (the oldest are deleted; about 0.4 MB per minute)" to keepField,
            "Yagi gain, dBi (a guess until measured; used for the distance estimate)" to gainField, "Antenna label (saved with each bearing)" to antennaField)) {
            setup.addView(TextView(this).apply { text = label; textSize = 11f })
            setup.addView(f)
        }
        // Filter width: narrower rejects neighbouring signals and lowers the noise floor, but can miss a drifting carrier.
        setup.addView(TextView(this).apply { text = "Filter width (RBW)"; textSize = 11f })
        val rbwRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (k in RBW_CHOICES) {
            val b = Button(this).apply { isAllCaps = false; text = "$k kHz"; setOnClickListener { setRbw(k) } }
            rbwButtons[k] = b
            rbwRow.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        setup.addView(rbwRow)
        setup.addView(btn("Find signals near this frequency (\u00B11 MHz)") { findSignals() })
        mountButton = btn("") { useBack = !useBack; mountText() }
        mountText()
        setup.addView(mountButton)
        // One-time alignment of the phone to the boom: point the boom at something whose magnetic bearing you know.
        setup.addView(TextView(this).apply { text = "Phone twist on the boom (one-time alignment)"; textSize = 11f })
        knownField = field("boom is pointing at (magnetic), degrees", "", true)
        setup.addView(knownField)
        setup.addView(btn("Set boom offset from that bearing") { calibrateOffset() })
        setup.addView(btn("Clear boom offset") { setOffset(0.0) })

        val app = Ui.column(this)
        addAppSettings(this, app) { applyLive() }
        app.addView(TextView(this).apply {
            textSize = 12f
            text = "\nSound: a tone that rises with signal strength. In AUTO the lowest note sits a few dB above the noise floor and the highest is the strongest level heard so far. Silent until a signal stands clear of the noise."
        })
        // Tools: the former main menu.
        app.addView(TextView(this).apply { text = "\nTools"; textSize = 16f; setTypeface(null, Typeface.BOLD) })
        app.addView(TextView(this).apply { text = "Desktop IP for the dev stream (development only)"; textSize = 11f })
        hostField = EditText(this).apply { hint = "PC address on your network"; setText(DevStream.host(this@DfCaptureActivity)); setSingleLine() }
        app.addView(hostField)
        streamButton = btn("") { toggleStream() }
        streamLabel()
        app.addView(streamButton)
        app.addView(btn("Sensor check") { startActivity(Intent(this, MainActivity::class.java)) })
        app.addView(btn("Swing recorder") { startActivity(Intent(this, SwingActivity::class.java)) })
        app.addView(btn("tinySA link") { startActivity(Intent(this, TinySaActivity::class.java)) })
        val settingsPage = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (side in listOf(setup, app)) addView(ScrollView(this@DfCaptureActivity).apply { addView(side) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }

        // ---- Live tab: the plot with the numbers in the corners, and Start/Stop ----
        polar = PolarView(this, pal).apply { boomUp = Settings.boomUp(this@DfCaptureActivity) }
        headingText = TextView(this).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 30f }
        levelText = TextView(this).apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 30f; gravity = Gravity.END }
        peakText = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 14f; gravity = Gravity.END }
        statusText = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f; maxLines = 5; maxWidth = dp(260f) }
        startButton = btn("Start capture") { if (running) stopRequested = true else start() }
        saveButton = btn("Save bearing") { askSave() }.apply { visibility = View.GONE }
        val m = dp(10f)
        val livePage = FrameLayout(this).apply {
            addView(polar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(statusText, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(m, m, m, m) })
            addView(LinearLayout(this@DfCaptureActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(startButton); addView(saveButton)
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(m, m, m, m) })
            addView(headingText, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(m, m, m, m) })
            addView(LinearLayout(this@DfCaptureActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.END
                addView(levelText); addView(peakText)
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(m, m, m, m) })
        }

        // ---- Log tab ----
        val logPage = ScrollView(this).apply { addView(Ui.column(this@DfCaptureActivity).apply { addView(result) }) }

        contacts = ContactsPage(this, pal)
        pages += settingsPage; pages += livePage; pages += contacts.view; pages += logPage
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, name) in listOf("Settings", "Live", "Contacts", "Log").withIndex()) {
            val b = Button(this).apply { isAllCaps = false; text = name; setOnClickListener { selectTab(i) } }
            tabButtons += b
            tabBar.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val content = FrameLayout(this)
        for (p in pages) content.addView(p, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tabBar)
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                insets
            }
        }
        pal.apply(root)
        setRbw(rbwKhz)
        selectTab(1)
        setContentView(root)
        // Full screen: hide the status bar (time, battery). A swipe from the top edge shows it briefly.
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun selectTab(idx: Int) {
        if (idx == 2) contacts.show()
        pages.forEachIndexed { i, p -> p.visibility = if (i == idx) View.VISIBLE else View.GONE }
        tabButtons.forEachIndexed { i, b ->
            b.setTypeface(null, if (i == idx) Typeface.BOLD else Typeface.NORMAL)
            b.setTextColor(if (i == idx) pal.accent else pal.fg)
        }
    }

    private fun streamLabel() { streamButton.text = if (DevStream.client != null) "Stop dev stream" else "Start dev stream" }

    private fun toggleStream() {
        if (DevStream.client != null) DevStream.stop(this) else DevStream.start(this, hostField.text.toString().trim(), sm)
        streamLabel()
    }

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = setDeclinationFrom(loc)
    }

    private fun setDeclinationFrom(l: Location) {
        declination = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), System.currentTimeMillis()).declination.toDouble()
        haveFix = true
        lastLoc = l
    }

    private fun startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 0f, gpsListener)
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { setDeclinationFrom(it) }
        } catch (_: SecurityException) {}
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startGps()
    }

    /** Re-read the app settings after one was changed on the Settings tab. */
    private fun applyLive() {
        val t = Settings.showTrue(this)
        if (t != showTrue) { showTrue = t; polar.clear(); peakHold = Double.NaN }   // bins are in the old frame
        polar.boomUp = Settings.boomUp(this)
        toneAuto = Settings.toneAuto(this)
        restartTone()
        polar.invalidate()
    }

    private fun restartTone() {
        tone?.stop(); tone = null
        if (Settings.soundOn(this)) tone = Tone(Settings.volume(this)).also { it.start() }
    }

    private fun saveFields() {
        Settings.setText(this, Prefs.FREQ, freq.text.toString().trim())
        Settings.setText(this, Prefs.SECONDS, seconds.text.toString().trim())
        Settings.setText(this, Prefs.PAD, padField.text.toString().trim())
        Settings.setText(this, Prefs.WIDTH, widthField.text.toString().trim())
        Settings.setText(this, Prefs.KEEP, keepField.text.toString().trim())
    }

    private fun saveToneRange() {
        if (!toneRange.floorDbm.isNaN()) Settings.setText(this, Prefs.TONE_FLOOR, "%.1f".format(Locale.US, toneRange.floorDbm))
        if (!toneRange.topDbm.isNaN()) Settings.setText(this, Prefs.TONE_TOP, "%.1f".format(Locale.US, toneRange.topDbm))
    }

    /** Interpolated boom heading (magnetic) at a time on the sensor clock, or null outside the record. */
    private fun headingAtTime(t: Double): Double? = synchronized(headings) {
        if (headings.size < 2 || t < headings.first().tSec || t > headings.last().tSec) return null
        var lo = 0; var hi = headings.size - 1
        while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (headings[m].tSec <= t) lo = m else hi = m }
        val a = headings[lo]; val b = headings[hi]
        val f = if (b.tSec > a.tSec) (t - a.tSec) / (b.tSec - a.tSec) else 0.0
        Angles.wrap360(a.headingDeg + f * Angles.wrap180(b.headingDeg - a.headingDeg))
    }

    /** A new live reading (dBm) while the scan is still running: feeds the number, the plot and the tone. */
    private fun onLive(level: Double, tSec: Double) {
        lastLevel = level
        peakHold = if (peakHold.isNaN()) level else maxOf(peakHold, level)
        toneRange.update(level, tSec)
        tone?.fraction = if (toneAuto) toneRange.fraction(level) else ToneRange.fixedFraction(level)
        // The batch was measured about 0.07 s before it arrived (half a batch plus the level delay).
        val h = headingAtTime(tSec - 0.07) ?: liveHeading
        if (!h.isNaN()) {
            val shift = if (showTrue) declination else 0.0
            val i = (Angles.wrap360(h + shift) / 5.0).toInt().coerceIn(0, POLAR_BINS - 1)
            val old = polar.bins[i]
            if (old.isNaN() || level > old) polar.bins[i] = level.toFloat()
        }
    }

    private fun setRbw(k: Int) {
        rbwKhz = k
        Settings.setText(this, Prefs.RBW, k.toString())
        for ((v, b) in rbwButtons) {
            b.setTypeface(null, if (v == k) Typeface.BOLD else Typeface.NORMAL)
            b.setTextColor(if (v == k) pal.accent else pal.fg)
            b.text = if (v == k) "\u25CF $v kHz" else "$v kHz"
        }
    }

    /** Sweep +-1 MHz around the frequency field and list the strongest carriers; the strongest goes into the field. */
    private fun findSignals() {
        val sh = TinySaHub.shell ?: run { say("Not connected. Tap Connect tinySA first."); return }
        val mhz = freq.text.toString().toDoubleOrNull() ?: run { say("Enter a frequency first."); return }
        if (running) { say("Stop the capture first."); return }
        Thread {
            try {
                val hz = Math.round(mhz * 1e6)
                setupAnalyzer(sh, hz, 10)
                val scan = sh.scanRaw(hz - 1_000_000, hz + 1_000_000, 400, 1, timeoutMs = 60_000)
                val peaks = yagidf.core.PeakFinder.find(scan.dbm, (hz - 1_000_000).toDouble(), (hz + 1_000_000).toDouble())
                if (peaks.isEmpty()) { say("No carriers found within 1 MHz (nothing 6 dB above the floor)."); return@Thread }
                say("Carriers near %.4f MHz (10 kHz filter):".format(mhz))
                peaks.forEachIndexed { i, p -> say("  %d: %.4f MHz  %.1f dBm  (%.0f dB above floor)".format(i + 1, p.freqHz / 1e6, p.levelDbm, p.aboveFloorDb)) }
                val top = peaks.first()
                if (top.aboveFloorDb >= 10.0) {
                    runOnUiThread { freq.setText("%.4f".format(top.freqHz / 1e6)) }
                    say("Frequency set to the strongest: %.4f MHz. Retype it to use another.".format(top.freqHz / 1e6))
                }
            } catch (e: Exception) { say("Find signals failed: ${e.message}") }
        }.start()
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

    /** Log a line (Log tab and dev stream); the latest also shows on the Live tab. */
    private fun say(s: String) {
        notice = s.lineSequence().first().take(90)
        runOnUiThread { result.text = (result.text.toString() + "\n" + s).trim() }
        DevStream.client?.event("df_log", mapOf("msg" to s))
    }

    override fun onResume() {
        super.onResume()
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(this, it, 10_000) }
        restartTone()
        startGps()
        streamLabel()
        ui.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        lm.removeUpdates(gpsListener)
        tone?.stop(); tone = null
        ui.removeCallbacks(refresh)
        sm.unregisterListener(this)
        stopRequested = true
        saveFields(); saveToneRange()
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

    /**
     * Put the analyzer in a known state for this measurement. None of this is saved in the analyzer.
     * The sweep is narrowed around the signal so the carrier is also visible on the tinySA's own screen.
     */
    private fun setupAnalyzer(sh: yagidf.core.TinySaShell, hz: Long, rbw: Int = rbwKhz) {
        sh.cmd("mode high input")
        sh.cmd("attenuate 0")
        sh.cmd("rbw $rbw")
        sh.cmd("sweep ${hz - 1_000_000} ${hz + 1_000_000} 290")
        say("tinySA set: input HIGH, attenuation %s dB, RBW %s, screen sweep %.3f-%.3f MHz".format(
            sh.cmd("attenuate").lastOrNull()?.trim() ?: "?", sh.cmd("rbw").lastOrNull()?.trim() ?: "?",
            (hz - 1_000_000) / 1e6, (hz + 1_000_000) / 1e6))
    }

    private fun prepare() {
        val sh = TinySaHub.shell ?: run { say("Not connected. Tap Connect tinySA first."); return }
        val mhz = freq.text.toString().toDoubleOrNull() ?: run { say("Enter the signal frequency first."); return }
        Thread {
            try {
                setupAnalyzer(sh, Math.round(mhz * 1e6))
                say("Look at the tinySA screen: keyed radio should show a spike at %.4f MHz. Not saved; power-cycle to undo.".format(mhz))
            } catch (e: Exception) { say("Prepare failed: ${e.message}") }
        }.start()
    }

    private fun start() {
        val sh = TinySaHub.shell ?: run { say("Not connected. Open the Settings tab and tap Connect tinySA."); return }
        val mhz = freq.text.toString().toDoubleOrNull()
        val secs = seconds.text.toString().toIntOrNull()
        val pad = padField.text.toString().toDoubleOrNull()
        val width = widthField.text.toString().toDoubleOrNull()
        if (mhz == null || secs == null || secs < 5 || secs > 300 || pad == null || width == null || width < 10) {
            say("Check the Settings tab: frequency in MHz, 5 to 300 seconds, pad in dB, beamwidth of at least 10 degrees."); return
        }
        if (mhz < 240.0 || mhz > 960.0) say("Note: ${mhz} MHz is outside the HIGH input range (240-960 MHz); use the low input for that.")
        if (pad < 20.0) say("Note: no RX pad entered. If the radio is close, keep a pad in line: the capture stops by itself above $INPUT_LIMIT_DBM dBm at the analyzer.")
        saveFields()
        captureMhz = mhz
        pending = null
        saveButton.visibility = View.GONE

        headings.clear(); levels.clear(); lastLevel = Double.NaN
        polar.clear(); peakHold = Double.NaN
        toneRange.restart()
        result.text = ""
        notice = ""
        stopRequested = false
        running = true
        captureSecs = secs
        captureStartNs = SystemClock.elapsedRealtimeNanos()
        startButton.text = "Stop capture"
        status = "CAPTURING"
        val hz = Math.round(mhz * 1e6)
        DevStream.client?.event("df_start", mapOf("mhz" to mhz, "seconds" to secs, "padDb" to pad, "beamwidth" to width, "rbwKhz" to rbwKhz,
            "declination" to declination, "mount" to if (useBack) "back" else "top", "boomOffset" to mountOffset))
        worker = Thread {
            val endNs = SystemClock.elapsedRealtimeNanos() + secs * 1_000_000_000L
            try {
                // Every capture starts from a known analyzer state: the auto attenuator otherwise adds 30 dB or more
                // and buries a weak carrier under a raised floor.
                setupAnalyzer(sh, hz)
                while (!stopRequested && SystemClock.elapsedRealtimeNanos() < endNs) {
                    val scan = sh.scanRaw(hz, hz, CHUNK_POINTS, 1, timeoutMs = 20_000, progressEvery = PROGRESS_POINTS) { dbm, from, to, t ->
                        var mw = 0.0
                        for (i in from until to) mw += Math.pow(10.0, dbm[i] / 10.0)
                        onLive(10.0 * log10(mw / (to - from)), t)
                    }
                    val block = max(1, (scan.pointsPerSec / BLOCK_RATE_HZ).toInt())
                    val b = DfCapture.blockAverage(scan, block)
                    levels += b
                    val hot = b.maxOfOrNull { it.dbm }
                    if (hot != null && hot > INPUT_LIMIT_DBM) {
                        stopRequested = true
                        say("STOPPED: %.1f dBm at the analyzer is too close to its +10 dBm limit. Add a pad or move the radio away.".format(hot))
                    }
                    DevStream.client?.event("df_levels", mapOf("t0" to b.firstOrNull()?.tSec, "rate" to scan.pointsPerSec,
                        "tCmd" to scan.tCommandSec, "tFirst" to scan.tFirstSec, "dbm" to b.map { Math.round(it.dbm * 100) / 100.0 }))
                }
            } catch (e: Exception) {
                say("Capture failed: ${e.message}")
            }
            running = false
            tone?.fraction = Double.NaN
            finish(pad, width)
        }.also { it.start() }
    }

    private fun finish(pad: Double, width: Double) {
        status = "analysing"
        saveToneRange()
        val hs = synchronized(headings) { ArrayList(headings) }
        val ls = synchronized(levels) { ArrayList(levels) }
        val sb = StringBuilder()
        val pattern = AntennaPattern.gaussian(width, 20.0)
        val r = DfCapture.solve(ls, hs, pattern, pad)
        if (r == null) {
            sb.appendLine("Not enough data to fit (${ls.size} level blocks, ${hs.size} headings).")
            notice = "Not enough data to fit. See Log."
        } else {
            val magnetic = r.fit.bearingDeg
            sb.appendLine("BEARING  %.1f deg magnetic = %.1f deg true (+/- %.1f, optimistic)".format(magnetic, Angles.wrap360(magnetic + declination), r.fit.sigmaDeg))
            sb.appendLine("peak level at the antenna (pad added back) %.1f dBm".format(r.peakEffectiveDbm))
            sb.appendLine("signal range over the swing %.1f dB, swept %.0f deg, %d level blocks".format(r.dynamicRangeDb, r.headingCoverageDeg, r.blocks))
            sb.appendLine("level delay vs compass %+.0f ms (fit %.2f dB rms, %.2f dB rms with no delay)".format(r.levelDelaySec * 1000, r.fit.rmsResidualDb, r.rmsAtZeroDelayDb))
            for (w in r.warnings) sb.appendLine("! $w")
            notice = "FIT: %.0f\u00B0 magnetic, %.0f\u00B0 true%s. Details in Log.".format(magnetic, Angles.wrap360(magnetic + declination), if (r.warnings.isNotEmpty()) " (warnings)" else "")
            DevStream.client?.event("df_result", mapOf("bearingMag" to magnetic, "sigma" to r.fit.sigmaDeg, "delaySec" to r.levelDelaySec,
                "rms" to r.fit.rmsResidualDb, "rmsZeroDelay" to r.rmsAtZeroDelayDb, "peakDbm" to r.peakEffectiveDbm,
                "rangeDb" to r.dynamicRangeDb, "coverage" to r.headingCoverageDeg, "warnings" to r.warnings))
        }
        // Step-and-stare: steady holds, each with its average level.
        val steps = StepScan.extract(ls, hs)
        if (steps.size >= 4) {
            sb.appendLine()
            sb.appendLine("STEP HOLDS: ${steps.size}  (heading mag, level dBm, sd dB)")
            val peak = steps.maxOf { it.levelDb }
            for (s in steps) sb.appendLine("%5.1f  %6.1f  %4.1f  %+5.1f rel".format(s.headingDeg, s.levelDb, s.levelSdDb, s.levelDb - peak))
            DevStream.client?.event("df_steps", mapOf("steps" to steps.map {
                mapOf("h" to it.headingDeg, "dbm" to it.levelDb, "sd" to it.levelSdDb, "hsd" to it.headingSdDeg, "n" to it.blocks)
            }))
        }
        lastBase = null
        sb.appendLine("saved: " + saveCsv(hs, ls))
        if (r != null) pending = makePending(r, pad, width, sb)
        // Headings at 10 per second only: the full 100 per second is in the saved CSV and would overflow the stream.
        DevStream.client?.let { c -> hs.forEachIndexed { i, h -> if (i % 10 == 0) c.event("df_heading", mapOf("tSec" to h.tSec, "h" to h.headingDeg)) } }
        status = "idle"
        runOnUiThread {
            result.text = (result.text.toString() + "\n" + sb).trim(); startButton.text = "Start capture"
            saveButton.visibility = if (pending != null) View.VISIBLE else View.GONE
        }
    }

    private fun saveCsv(hs: List<HeadingSample>, ls: List<LevelBlock>): String = try {
        val dir = getExternalFilesDir(null) ?: filesDir
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        File(dir, "df-$stamp-headings.csv").writeText("t_s,heading_mag\n" + hs.joinToString("\n") { "${it.tSec},${it.headingDeg}" })
        File(dir, "df-$stamp-levels.csv").writeText("t_s,dbm\n" + ls.joinToString("\n") { "${it.tSec},${it.dbm}" })
        lastBase = "df-$stamp"
        val removed = pruneCaptures()
        "${dir.path}/df-$stamp-*.csv" + if (removed > 0) "\nremoved $removed old capture(s) (keeping ${keepCount()})" else ""
    } catch (e: Exception) { "could not save: ${e.message}" }

    @Volatile private var lastBase: String? = null

    /** Turns a fit into a bearing summary that can be saved into a contact. Needs a GPS fix to know where we stood. */
    private fun makePending(r: yagidf.core.DfResult, pad: Double, width: Double, sb: StringBuilder): Pending? {
        val loc = lastLoc
        if (loc == null) { sb.appendLine("Cannot save this bearing: no GPS fix."); notice = "Fit done, but no GPS fix: cannot save."; return null }
        val b = Bearing(
            id = "", timeMs = System.currentTimeMillis(),
            position = LatLon(loc.latitude, loc.longitude), positionAccuracyM = loc.accuracy.toDouble(),
            bearingTrueDeg = Angles.wrap360(r.fit.bearingDeg + declination), sigmaDeg = r.fit.sigmaDeg,
            freqMHz = captureMhz, peakDbm = r.peakEffectiveDbm - pad, padDb = pad,
            beamwidthDeg = width,
            gainDbi = Settings.text(this, Prefs.GAIN).toDoubleOrNull() ?: 6.0,
            antenna = Settings.text(this, Prefs.ANTENNA), capture = null,
        )
        return Pending(b, lastBase, r.warnings.size)
    }

    private fun askSave() {
        val p = pending ?: return
        val b = p.bearing
        val active = contacts.activeName()
        val msg = "%.0f\u00B0 true (\u00B1%.0f), %.4f MHz\nfrom %.5f, %.5f (\u00B1%.0f m)%s".format(
            b.bearingTrueDeg, b.sigmaDeg, b.freqMHz, b.position.latDeg, b.position.lonDeg, b.positionAccuracyM,
            if (p.warnings > 0) "\n${p.warnings} fit warning(s): see Log." else "")
        AlertDialog.Builder(this).setTitle("Save this bearing?").setMessage(msg).apply {
            if (active != null) setPositiveButton("Add to $active") { _, _ -> savePending(true) }
            setNeutralButton("New contact") { _, _ -> savePending(false) }
            setNegativeButton("Cancel", null)
        }.show()
    }

    private fun savePending(intoActive: Boolean) {
        val p = pending ?: return
        try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val levelsCsv = p.base?.let { File(dir, "$it-levels.csv").takeIf { f -> f.isFile }?.readText() }
            val headingsCsv = p.base?.let { File(dir, "$it-headings.csv").takeIf { f -> f.isFile }?.readText() }
            val name = contacts.addBearing(p.bearing, p.base ?: "", levelsCsv, headingsCsv, intoActive)
            pending = null
            saveButton.visibility = View.GONE
            say("Saved bearing into $name. See the Contacts tab.")
        } catch (e: Exception) { say("Could not save bearing: ${e.message}") }
    }

    private fun keepCount() = (Settings.text(this, Prefs.KEEP).toIntOrNull() ?: 20).coerceIn(1, 1000)

    /** Delete the oldest capture sessions beyond the keep limit. Only touches this screen's df-<stamp>-*.csv files. */
    private fun pruneCaptures(): Int {
        val dir = getExternalFilesDir(null) ?: filesDir
        val pattern = Regex("""df-(\d{8}-\d{6})-(levels|headings)\.csv""")
        val byStamp = (dir.listFiles() ?: return 0).mapNotNull { f -> pattern.matchEntire(f.name)?.let { it.groupValues[1] to f } }
            .groupBy({ it.first }, { it.second })
        val stale = byStamp.keys.sortedDescending().drop(keepCount())      // stamps sort oldest-last when descending
        for (s in stale) byStamp[s]?.forEach { it.delete() }
        return stale.size
    }

    companion object {
        /** Points per scanraw command: below the 30,000 already proven on the bench. */
        const val CHUNK_POINTS = 20_000
        /** New points between live updates: about 0.1 s at the analyzer's usual rate. */
        const val PROGRESS_POINTS = 2_000
        val RBW_CHOICES = listOf(10, 30, 100)
        /** The tinySA input tolerates +10 dBm; stop well below that. */
        const val INPUT_LIMIT_DBM = -5.0
        /** Level blocks per second after averaging (matches the compass rate). */
        const val BLOCK_RATE_HZ = 100.0
    }
}
