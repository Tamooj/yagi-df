package io.github.tamooj.yagidf

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import yagidf.core.Angles

/** Small layout helpers: the phone sits sideways on the Yagi, so screens are landscape with two columns. */
object Ui {
    fun column(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(16, 16, 16, 16)
    }

    /** Controls on the left, readouts on the right. Each side scrolls on its own and stays clear of the system bars. */
    fun twoColumns(ctx: Context, left: View, right: View): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                insets
            }
        }
        for (side in listOf(left, right)) {
            row.addView(ScrollView(ctx).apply { addView(side) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        Settings.palette(ctx).apply(row)
        return row
    }
}

/** How the phone is twisted on the boom: degrees added to the phone's back-of-phone heading to get the boom heading. */
object Mount {
    private const val PREFS = "mount"

    fun offsetDeg(ctx: Context): Double = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("offset", 0f).toDouble()

    fun setOffsetDeg(ctx: Context, deg: Double) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat("offset", Angles.wrap180(deg).toFloat()).apply()
    }
}
