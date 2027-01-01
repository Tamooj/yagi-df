package io.github.tamooj.yagidf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Number of 5-degree bins round the circle, for the signal-against-heading plot. */
const val POLAR_BINS = 72

private fun Context.dp(v: Float) = v * resources.displayMetrics.density

/**
 * Signal strength against heading: the strongest level seen in each 5 degree bin, drawn as a closed shape.
 * Boom-up: the whole plot turns so the boom always points to the top; the red peak line shows how far to turn.
 * North-up: the plot is fixed and the white line turns.
 */
class PolarView(ctx: Context, private var pal: Palette) : View(ctx) {
    val bins = FloatArray(POLAR_BINS) { Float.NaN }      // dBm, bin i covers heading i*5 to i*5+5
    var heading = Double.NaN                              // boom heading in the displayed north
    var boomUp = true
    var rangeDb = 40f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setPalette(p: Palette) { pal = p; invalidate() }
    fun clear() { bins.fill(Float.NaN); invalidate() }

    fun peakIndex(): Int {
        var bi = -1; var bv = Float.NEGATIVE_INFINITY
        for (i in bins.indices) if (!bins[i].isNaN() && bins[i] > bv) { bv = bins[i]; bi = i }
        return bi
    }

    private fun xy(cx: Float, cy: Float, r: Float, screenDeg: Double): FloatArray =
        floatArrayOf((cx + r * sin(Math.toRadians(screenDeg))).toFloat(), (cy - r * cos(Math.toRadians(screenDeg))).toFloat())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        val r = min(w, h) / 2 - context.dp(26f)
        val hd = if (heading.isNaN()) 0.0 else heading
        val rot = if (boomUp) -hd else 0.0                // compass bearing d is drawn at screen angle d + rot

        paint.style = Paint.Style.STROKE; paint.color = pal.dim
        for (f in listOf(0.33f, 0.66f, 1f)) { paint.strokeWidth = context.dp(if (f == 1f) 2f else 1f); c.drawCircle(cx, cy, r * f, paint) }
        for (d in 0 until 360 step 10) {
            val major = d % 30 == 0
            val a = xy(cx, cy, r, d + rot); val b = xy(cx, cy, r - context.dp(if (major) 12f else 6f), d + rot)
            paint.strokeWidth = context.dp(if (major) 2f else 1f)
            c.drawLine(a[0], a[1], b[0], b[1], paint)
        }
        paint.style = Paint.Style.FILL; paint.textAlign = Paint.Align.CENTER; paint.typeface = Typeface.DEFAULT_BOLD; paint.textSize = context.dp(18f)
        for ((d, s) in listOf(0 to "N", 90 to "E", 180 to "S", 270 to "W")) {
            val p = xy(cx, cy, r + context.dp(14f), d + rot)
            paint.color = if (d == 0) pal.alert else pal.dim
            c.drawText(s, p[0], p[1] + context.dp(6f), paint)
        }

        val pk = peakIndex()
        if (pk >= 0) {
            val top = bins[pk]; val floor = top - rangeDb
            val path = Path()
            var started = false
            for (i in bins.indices) {
                val v = bins[i]
                if (v.isNaN()) continue
                val rr = r * ((max(v, floor) - floor) / rangeDb)
                val p = xy(cx, cy, rr, i * 5.0 + 2.5 + rot)
                if (!started) { path.moveTo(p[0], p[1]); started = true } else path.lineTo(p[0], p[1])
            }
            path.close()
            paint.style = Paint.Style.FILL; paint.color = pal.beam; c.drawPath(path, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = context.dp(2.5f); paint.color = pal.accent; c.drawPath(path, paint)
            val e = xy(cx, cy, r, pk * 5.0 + 2.5 + rot)          // red: strongest direction so far
            paint.strokeWidth = context.dp(3f); paint.color = pal.alert
            c.drawLine(cx, cy, e[0], e[1], paint)
        }
        // White: where the boom points now. Fixed at the top in boom-up mode.
        val here = if (boomUp) 0.0 else hd
        val e = xy(cx, cy, r, here)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = context.dp(3f); paint.color = pal.fg; paint.strokeCap = Paint.Cap.ROUND
        c.drawLine(cx, cy, e[0], e[1], paint)
        val t = xy(cx, cy, r + context.dp(2f), here); val l = xy(cx, cy, r - context.dp(16f), here - 4); val rr = xy(cx, cy, r - context.dp(16f), here + 4)
        paint.style = Paint.Style.FILL
        c.drawPath(Path().apply { moveTo(t[0], t[1]); lineTo(l[0], l[1]); lineTo(rr[0], rr[1]); close() }, paint)
    }
}
