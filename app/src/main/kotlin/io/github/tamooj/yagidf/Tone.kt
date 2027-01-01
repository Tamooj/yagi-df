package io.github.tamooj.yagidf

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Eyes-free feedback: a steady tone whose pitch follows a 0..1 position (higher = stronger), silent for NaN.
 * Runs on its own thread; set [fraction] as often as you like. The pitch glides, so updates do not sound steppy.
 */
class Tone(private val volumeSteps: Int) {
    @Volatile var fraction = Double.NaN
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread {
            val rate = 22050
            val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minBuf, 4096)).setTransferMode(AudioTrack.MODE_STREAM).build()
            track.play()
            val buf = ShortArray(rate / 50)            // 20 ms
            val glide = 1.0 - exp(-1.0 / (GLIDE_SEC * rate))
            var phase = 0.0
            var amp = 0.0
            var f = LOW_HZ
            val gain = 0.25 * volumeSteps                // quarter steps of full scale
            while (running) {
                val x = fraction
                val audible = !x.isNaN()
                val fTarget = if (audible) LOW_HZ + (HIGH_HZ - LOW_HZ) * x.coerceIn(0.0, 1.0) else f
                val target = if (audible) gain else 0.0
                for (i in buf.indices) {
                    amp += (target - amp) * 0.002          // short fade, no clicks
                    f += (fTarget - f) * glide             // pitch glide
                    phase += 2 * PI * f / rate
                    if (phase > 2 * PI) phase -= 2 * PI
                    buf[i] = (sin(phase) * amp * 12000).toInt().toShort()
                }
                track.write(buf, 0, buf.size)
            }
            track.stop(); track.release()
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() { running = false; thread = null }

    companion object {
        const val LOW_HZ = 250.0
        const val HIGH_HZ = 2000.0
        const val GLIDE_SEC = 0.08
    }
}
