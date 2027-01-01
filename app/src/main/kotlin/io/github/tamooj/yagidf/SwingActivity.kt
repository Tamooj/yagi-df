package io.github.tamooj.yagidf

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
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
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yagidf.core.Angles
import yagidf.core.AntennaPattern
import yagidf.core.Simulator
import yagidf.core.SweepFitter
import yagidf.core.SweepSample
import yagidf.core.SwingAnalysis
import yagidf.core.TimedValue
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2

/**
 * Swing recorder. Hold the phone on the Yagi handle (upright, screen towards you, so the back of the phone points where
 * the boom points) and swing through an arc. Records the compass heading and the gyro turn rate with sensor
 * timestamps, analyses them (compass lag against the gyro, arc, rate, drift) with the tested core code, and runs the
 * bearing fit on a virtual source placed where you pointed when you pressed "Mark source". No radio is involved.
 */
class SwingActivity : Activity(), SensorEventListener {
    private lateinit var sm: SensorManager
    private lateinit var live: TextView
    private lateinit var result: TextView
    private lateinit var recordButton: Button
    private lateinit var mountButton: Button
    private val ui = Handler(Looper.getMainLooper())

    private val rot = FloatArray(9)
    private var haveRot = false
    private var useBack = true                 // true: boom = back of phone (upright); false: boom = top edge (flat)
    private var declination = 0.0
    private var declinationKnown = false
    private var sourceMark: Double? = null     // true heading (degrees) when "Mark source" was pressed

    private var recording = false
    private var t0Ns = 0L
    private val compass = ArrayList<DoubleArray>()   // tSec, headingBoom(magnetic), headBack, headTop, acc
    private val gyro = ArrayList<DoubleArray>()      // tSec, gx, gy, gz, headingRateDps
    private var lastRateDps = 0.0
    private var liveHeading = Double.NaN

    private val refresh = object : Runnable {
        override fun run() {
            live.text = renderLive()
            ui.postDelayed(this, 100)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager

        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            val loc = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: SecurityException) { null }
            if (loc != null) {
                declination = GeomagneticField(loc.latitude.toFloat(), loc.longitude.toFloat(), loc.altitude.toFloat(), System.currentTimeMillis())
                    .declination.toDouble()
                declinationKnown = true
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(32 + b.left, 32 + b.top, 32 + b.right, 32 + b.bottom)
                insets
            }
        }
        root.addView(TextView(this).apply { text = "Swing recorder"; textSize = 20f; setTypeface(null, Typeface.BOLD) })
        mountButton = Button(this).apply {
            setOnClickListener { useBack = !useBack; updateMountText() }
        }
        root.addView(mountButton)
        updateMountText()
        root.addView(Button(this).apply {
            text = "Mark source direction (point at it first)"
            setOnClickListener {
                if (!liveHeading.isNaN()) sourceMark = Angles.wrap360(liveHeading + declination)
            }
        })
        recordButton = Button(this).apply {
            text = "Start recording"
            setOnClickListener { if (recording) stopRecording() else startRecording() }
        }
        root.addView(recordButton)
        live = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 14f }
        root.addView(live)
        result = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        root.addView(ScrollView(this).apply { addView(result) })
        setContentView(root)
    }

    private fun updateMountText() {
        mountButton.text = if (useBack) "Boom = BACK of phone (upright on handle)  [tap to change]"
        else "Boom = TOP edge of phone (flat)  [tap to change]"
    }

    override fun onResume() {
        super.onResume()
        for (type in intArrayOf(Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GYROSCOPE)) {
            // 100 per second: above SENSOR_DELAY_GAME (about 47/s) and below the 200/s limit that needs no special permission.
            sm.getDefaultSensor(type)?.let { sm.registerListener(this, it, 10_000) }
        }
        ui.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(refresh)
        sm.unregisterListener(this)
        if (recording) stopRecording()
    }

    private fun epochMs(sensorTimestampNs: Long) =
        System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - sensorTimestampNs) / 1_000_000

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                haveRot = true
                val top = Angles.wrap360(Math.toDegrees(atan2(rot[1].toDouble(), rot[4].toDouble())))
                val back = Angles.wrap360(Math.toDegrees(atan2(-rot[2].toDouble(), -rot[5].toDouble())))
                val boom = if (useBack) back else top
                liveHeading = boom
                if (recording) {
                    val t = (e.timestamp - t0Ns) / 1e9
                    compass += doubleArrayOf(t, boom, back, top, e.accuracy.toDouble())
                    DevStream.client?.event("swing_compass", mapOf("ts" to epochMs(e.timestamp), "t" to t, "boom" to boom,
                        "back" to back, "top" to top, "acc" to e.accuracy))
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!haveRot) return
                // Turn rate about the vertical: third row of the device-to-world matrix gives "up" in device axes.
                val up = rot[6] * e.values[0] + rot[7] * e.values[1] + rot[8] * e.values[2]
                val headingRate = -Math.toDegrees(up.toDouble())        // heading grows clockwise, rotation about up counter-clockwise
                lastRateDps = headingRate
                if (recording) {
                    val t = (e.timestamp - t0Ns) / 1e9
                    gyro += doubleArrayOf(t, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble(), headingRate)
                    DevStream.client?.event("swing_gyro", mapOf("ts" to epochMs(e.timestamp), "t" to t,
                        "gx" to e.values[0], "gy" to e.values[1], "gz" to e.values[2], "rate" to headingRate))
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun startRecording() {
        compass.clear(); gyro.clear()
        t0Ns = SystemClock.elapsedRealtimeNanos()
        recording = true
        recordButton.text = "Stop recording"
        result.text = ""
        DevStream.client?.event("swing_start", mapOf("mount" to if (useBack) "back" else "top", "declination" to declination,
            "sourceMark" to sourceMark))
    }

    private fun stopRecording() {
        recording = false
        recordButton.text = "Start recording"
        val text = analyse()
        result.text = text
        DevStream.client?.event("swing_end", mapOf("report" to text))
    }

    private fun analyse(): String {
        if (compass.size < 20) return "Too few readings (${compass.size}). Record for a few seconds."
        val sb = StringBuilder()
        val cs = compass.map { TimedValue(it[0], it[1]) }
        val gs = gyro.map { TimedValue(it[0], it[4]) }
        val stats = SwingAnalysis.analyze(cs, gs)
        if (stats == null) sb.appendLine("Recording too short to analyse (need about 3 s of swinging).")
        else {
            sb.appendLine("duration     %.1f s   compass %.0f/s   gyro %.0f/s".format(stats.durationSec, stats.compassHz, stats.gyroHz))
            sb.appendLine("arc          %.0f deg   rate mean %.0f, peak %.0f deg/s".format(stats.arcDeg, stats.meanAbsRateDps, stats.peakRateDps))
            val lag = stats.compassLagSec
            sb.appendLine(if (lag == null) "compass lag  not measurable" else "compass lag  %+.0f ms behind the gyro (corr %.2f)".format(lag * 1000, stats.lagCorrelation))
            sb.appendLine("compass-gyro drift %+.2f deg/s, residual %.2f deg rms".format(stats.gyroDriftDps, stats.residualRmsDeg))
            for (w in stats.warnings) sb.appendLine("! $w")
        }

        // Bearing fit on a virtual source at the marked direction, using real swing headings.
        val mark = sourceMark
        if (mark == null) sb.appendLine("\nNo source marked: point at something, press 'Mark source', then record a swing across it.")
        else {
            val pattern = AntennaPattern.gaussian(50.0, 20.0, 1.0)
            val sim = Simulator(System.currentTimeMillis())
            val samples = compass.map {
                val h = Angles.wrap360(it[1] + declination)
                SweepSample(h, -60.0 + pattern.relDbAt(h - mark) + sim.gaussian() * 0.5)
            }
            val fit = SweepFitter.fit(samples, pattern)
            val hs = samples.map { Angles.wrap180(it.headingDeg - mark) }
            if (fit == null) sb.appendLine("\nBearing fit: not enough samples.")
            else {
                val err = Angles.wrap180(fit.bearingDeg - mark)
                sb.appendLine("\nVIRTUAL SOURCE at %.1f deg true (declination %s%.1f)".format(mark, if (declinationKnown) "" else "unknown, ", declination))
                sb.appendLine("fitted bearing %.1f deg, error %+.1f deg, sigma %.1f deg".format(fit.bearingDeg, err, fit.sigmaDeg))
                if (hs.min() > -5 || hs.max() < 5) sb.appendLine("! the swing did not cross the marked direction")
            }
        }
        sb.appendLine()
        sb.appendLine("saved: " + saveCsv())
        return sb.toString()
    }

    private fun saveCsv(): String {
        return try {
            val dir = getExternalFilesDir(null) ?: filesDir
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val c = File(dir, "swing-$stamp-compass.csv")
            c.writeText("t_s,boom_mag,back_mag,top_mag,accuracy\n" + compass.joinToString("\n") { it.joinToString(",") })
            File(dir, "swing-$stamp-gyro.csv").writeText("t_s,gx,gy,gz,heading_rate_dps\n" + gyro.joinToString("\n") { it.joinToString(",") })
            c.parentFile!!.path + "/swing-$stamp-*.csv"
        } catch (e: Exception) {
            "could not save: ${e.message}"
        }
    }

    private fun renderLive(): String {
        val h = if (liveHeading.isNaN()) "--" else "%.1f".format(Angles.wrap360(liveHeading + declination))
        val mark = sourceMark?.let { "%.1f".format(it) } ?: "not set"
        val state = if (recording) "RECORDING %.1f s   %d compass, %d gyro readings".format((SystemClock.elapsedRealtimeNanos() - t0Ns) / 1e9, compass.size, gyro.size) else "idle"
        val s = DevStream.client
        val stream = if (s == null) "dev stream off" else if (s.connected) "dev stream connected (sent ${s.sent})" else "dev stream NOT connected"
        return "HEADING %s deg true   (declination %s%.1f)\nTURN RATE %+.0f deg/s\nSOURCE MARK %s\n%s\n%s".format(
            h, if (declinationKnown) "" else "unknown ", declination, lastRateDps, mark, state, stream)
    }
}
