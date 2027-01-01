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
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import devlog.DevLogClient
import yagidf.core.Angles
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Sensor check: shows GPS, compass heading and gyro live, measures their real update rates, and can stream all of it
 * to the desktop (devlog) so the timing and heading behaviour can be analysed. No bearing logic yet.
 */
class MainActivity : Activity(), SensorEventListener, LocationListener {
    private lateinit var sm: SensorManager
    private lateinit var lm: LocationManager
    private lateinit var statusView: TextView
    private lateinit var hostField: EditText
    private lateinit var streamButton: Button
    private val ui = Handler(Looper.getMainLooper())

    private var log: DevLogClient? = null

    private val rot = FloatArray(9)
    private val orient = FloatArray(3)
    private var lastLoc: Location? = null
    private var fixes = 0

    // Latest readings for the screen.
    private var headTop = Double.NaN
    private var headBack = Double.NaN
    private var declination = 0.0
    private var pitch = Double.NaN
    private var roll = Double.NaN
    private var compassAcc = -1
    private var gyro = FloatArray(3)

    // Measured rates (events per second), updated every second.
    private val counts = HashMap<Int, Int>()
    private val rates = HashMap<Int, Int>()
    private var rateWindowStart = SystemClock.elapsedRealtime()
    private val lastLogged = HashMap<Int, Long>()

    private val refresh = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (now - rateWindowStart >= 1000) {
                val seconds = (now - rateWindowStart) / 1000.0
                rates.clear(); rates.putAll(counts); counts.clear(); rateWindowStart = now
                log?.event(
                    "rates",
                    mapOf("compassHz" to (rates[Sensor.TYPE_ROTATION_VECTOR] ?: 0) / seconds,
                        "gameHz" to (rates[Sensor.TYPE_GAME_ROTATION_VECTOR] ?: 0) / seconds,
                        "gyroHz" to (rates[Sensor.TYPE_GYROSCOPE] ?: 0) / seconds, "gpsFixes" to fixes),
                )
            }
            statusView.text = render()
            ui.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sm = getSystemService(SENSOR_SERVICE) as SensorManager
        lm = getSystemService(LOCATION_SERVICE) as LocationManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(32 + b.left, 32 + b.top, 32 + b.right, 32 + b.bottom)
                insets
            }
        }
        root.addView(TextView(this).apply { text = "yagi-df sensor check"; textSize = 20f; setTypeface(null, Typeface.BOLD) })
        hostField = EditText(this).apply {
            hint = "desktop IP for dev stream"
            setText(getPreferences(MODE_PRIVATE).getString("host", "192.168.1.23"))
            setSingleLine()
        }
        root.addView(hostField)
        streamButton = Button(this).apply {
            text = "Start dev stream"
            setOnClickListener { toggleStream() }
        }
        root.addView(streamButton)
        statusView = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 13f; gravity = Gravity.START }
        root.addView(statusView)
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
        // Development convenience: resume streaming if it was on when the app was last used.
        if (getPreferences(MODE_PRIVATE).getBoolean("stream", false)) toggleStream()
    }

    override fun onResume() {
        super.onResume()
        registerSensors()
        startGps()
        ui.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(refresh)
        sm.unregisterListener(this)
        lm.removeUpdates(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startGps()
    }

    private fun registerSensors() {
        for (type in intArrayOf(Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GYROSCOPE)) {
            sm.getDefaultSensor(type)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    private fun startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this) } catch (_: SecurityException) {}
    }

    /** Sensor event time as epoch milliseconds (sensor timestamps count from boot). */
    private fun epochMs(sensorTimestampNs: Long) =
        System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - sensorTimestampNs) / 1_000_000

    override fun onSensorChanged(e: SensorEvent) {
        val type = e.sensor.type
        counts[type] = (counts[type] ?: 0) + 1
        when (type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                // Device axes in the world frame (east, north, up): +Y is the top edge, -Z is the back of the phone.
                val top = Angles.wrap360(Math.toDegrees(atan2(rot[1].toDouble(), rot[4].toDouble())))
                val back = Angles.wrap360(Math.toDegrees(atan2(-rot[2].toDouble(), -rot[5].toDouble())))
                SensorManager.getOrientation(rot, orient)
                if (type == Sensor.TYPE_ROTATION_VECTOR) {
                    headTop = top; headBack = back
                    pitch = Math.toDegrees(orient[1].toDouble()); roll = Math.toDegrees(orient[2].toDouble())
                    compassAcc = e.accuracy
                }
                throttled(type, e.timestamp, 50) {
                    log?.event(
                        if (type == Sensor.TYPE_ROTATION_VECTOR) "compass" else "gamerot",
                        mapOf("ts" to epochMs(e.timestamp), "headTop" to top, "headBack" to back,
                            "pitch" to Math.toDegrees(orient[1].toDouble()), "roll" to Math.toDegrees(orient[2].toDouble()),
                            "decl" to declination, "acc" to e.accuracy),
                    )
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                gyro = e.values.clone()
                throttled(type, e.timestamp, 40) {
                    log?.event("gyro", mapOf("ts" to epochMs(e.timestamp), "x" to e.values[0], "y" to e.values[1], "z" to e.values[2]))
                }
            }
        }
    }

    private inline fun throttled(key: Int, timestampNs: Long, minMs: Long, block: () -> Unit) {
        val ms = timestampNs / 1_000_000
        if (ms - (lastLogged[key] ?: 0L) >= minMs) { lastLogged[key] = ms; block() }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        log?.event("sensor_accuracy", mapOf("sensor" to (sensor?.name ?: "?"), "acc" to accuracy))
    }

    override fun onLocationChanged(loc: Location) {
        lastLoc = loc
        fixes++
        declination = GeomagneticField(loc.latitude.toFloat(), loc.longitude.toFloat(), loc.altitude.toFloat(), System.currentTimeMillis())
            .declination.toDouble()
        log?.event(
            "gps",
            mapOf("lat" to loc.latitude, "lon" to loc.longitude, "alt" to loc.altitude, "acc" to loc.accuracy,
                "speed" to loc.speed, "fixEpochMs" to loc.time,
                "ageMs" to (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000),
        )
    }

    private fun toggleStream() {
        val current = log
        if (current != null) {
            log = null
            getPreferences(MODE_PRIVATE).edit().putBoolean("stream", false).apply()
            Thread { current.log("info", "stream stopped by user"); current.close() }.start()
            streamButton.text = "Start dev stream"
            return
        }
        val host = hostField.text.toString().trim()
        getPreferences(MODE_PRIVATE).edit().putString("host", host).putBoolean("stream", true).apply()
        val c = DevLogClient(host, 9777, "phone-${Build.MODEL}")
        c.log("info", "stream started: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        for (s in sm.getSensorList(Sensor.TYPE_ALL).filter {
            it.type in setOf(Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD)
        }) {
            c.event("sensor_info", mapOf("name" to s.name, "sensorType" to s.type, "minDelayUs" to s.minDelay,
                "maxDelayUs" to s.maxDelay, "resolution" to s.resolution, "vendor" to s.vendor))
        }
        log = c
        streamButton.text = "Stop dev stream"
    }

    private fun f(v: Double, d: Int = 1) = if (v.isNaN()) "--" else "%.${d}f".format(v)

    private fun render(): String {
        val l = lastLoc
        val gps = if (l == null) "no fix yet (go outside / near a window)" else {
            val age = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000_000.0
            "%.5f, %.5f\n        +/-%.0f m, alt %.0f m, age %.1f s, fixes %d".format(l.latitude, l.longitude, l.accuracy, l.altitude, age, fixes)
        }
        val gyroMag = Math.toDegrees(sqrt((gyro[0] * gyro[0] + gyro[1] * gyro[1] + gyro[2] * gyro[2]).toDouble()))
        val s = log
        val stream = if (s == null) "off" else
            (if (s.connected) "connected" else "NOT connected") + "  sent ${s.sent}  queued ${s.queued}  dropped ${s.dropped}"
        return buildString {
            appendLine("GPS     : $gps")
            appendLine("HEADING : top-edge ${f(headTop)}  back ${f(headBack)} (magnetic)")
            appendLine("          declination ${f(declination)}  -> true top ${f(Angles.wrap360(headTop + declination))}")
            appendLine("          pitch ${f(pitch)}  roll ${f(roll)}  accuracy $compassAcc (3 = best)")
            appendLine("GYRO    : ${f(gyroMag)} deg/s")
            appendLine("RATES   : compass ${rates[Sensor.TYPE_ROTATION_VECTOR] ?: 0}/s  game ${rates[Sensor.TYPE_GAME_ROTATION_VECTOR] ?: 0}/s  gyro ${rates[Sensor.TYPE_GYROSCOPE] ?: 0}/s")
            appendLine("STREAM  : $stream")
        }
    }
}
