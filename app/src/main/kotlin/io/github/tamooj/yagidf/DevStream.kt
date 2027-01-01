package io.github.tamooj.yagidf

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import devlog.DevLogClient

/**
 * DEVELOPMENT ONLY. Holds the single dev-stream connection shared by all screens, and remembers whether it was on.
 * Remove together with the devlog module.
 */
object DevStream {
    @Volatile var client: DevLogClient? = null
        private set

    private const val PREFS = "devstream"

    fun host(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("host", "192.168.1.23")!!
    fun wantedOn(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", false)

    @Synchronized
    fun start(ctx: Context, host: String, sm: SensorManager) {
        if (client != null) return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("host", host).putBoolean("on", true).apply()
        val c = DevLogClient(host, 9777, "phone-${Build.MODEL}")
        c.log("info", "stream started: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val wanted = setOf(Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD)
        for (s in sm.getSensorList(Sensor.TYPE_ALL).filter { it.type in wanted }) {
            c.event("sensor_info", mapOf("name" to s.name, "sensorType" to s.type, "minDelayUs" to s.minDelay,
                "maxDelayUs" to s.maxDelay, "resolution" to s.resolution, "vendor" to s.vendor))
        }
        client = c
    }

    @Synchronized
    fun stop(ctx: Context) {
        val c = client ?: return
        client = null
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", false).apply()
        Thread { c.log("info", "stream stopped by user"); c.close() }.start()
    }
}
