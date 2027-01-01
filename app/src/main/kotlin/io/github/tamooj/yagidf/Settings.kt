package io.github.tamooj.yagidf

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import yagidf.core.Pref
import yagidf.core.Prefs
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Colours for one look of the app. */
class Palette(
    val name: String,
    val bg: Int, val fg: Int, val dim: Int, val accent: Int, val alert: Int,
    val field: Int, val button: Int, val beam: Int,
)

/** User settings, kept in SharedPreferences. Read them where a screen is built; change them on the Settings screen. */
object Settings {
    val palettes = listOf(
        Palette("Dark", Color.BLACK, 0xFFF2F2F2.toInt(), 0xFF8E8E93.toInt(), 0xFFFFD60A.toInt(), 0xFFFF453A.toInt(), 0xFF1C1C1E.toInt(), 0xFF2C2C2E.toInt(), 0x55FFD60A),
        Palette("Sunlight", Color.WHITE, Color.BLACK, 0xFF555555.toInt(), 0xFFC00000.toInt(), 0xFFC00000.toInt(), 0xFFE8E8E8.toInt(), 0xFFD0D0D0.toInt(), 0x55C00000),
        Palette("Light", 0xFFF2F2F7.toInt(), 0xFF1C1C1E.toInt(), 0xFF6C6C70.toInt(), 0xFF0A60FF.toInt(), 0xFFD70015.toInt(), 0xFFFFFFFF.toInt(), 0xFFE0E0E6.toInt(), 0x550A60FF),
    )

    /** Set by the Settings screen so other screens rebuild themselves when next shown. */
    @Volatile var changed = false

    // Every value is declared in core's Prefs, which the PC tests cover. Do not save anything by other means.

    fun themeIndex(ctx: Context) = Prefs.THEME.get(ctx.prefs()).coerceIn(0, palettes.size - 1)
    fun setThemeIndex(ctx: Context, i: Int) = Prefs.THEME.set(ctx.prefs(), i)
    fun palette(ctx: Context) = palettes[themeIndex(ctx)]

    fun soundOn(ctx: Context) = Prefs.SOUND.get(ctx.prefs())
    fun setSoundOn(ctx: Context, v: Boolean) = Prefs.SOUND.set(ctx.prefs(), v)

    /** 1..4, quarter steps of full volume. */
    fun volume(ctx: Context) = Prefs.VOLUME.get(ctx.prefs()).coerceIn(1, 4)
    fun setVolume(ctx: Context, v: Int) = Prefs.VOLUME.set(ctx.prefs(), v)

    /** True: the plot turns so the boom points to the top. False: north-up. */
    fun boomUp(ctx: Context) = Prefs.BOOM_UP.get(ctx.prefs())
    fun setBoomUp(ctx: Context, v: Boolean) = Prefs.BOOM_UP.set(ctx.prefs(), v)

    /** True: the tone range follows the noise floor and the strongest level heard. False: fixed -105..-40 dBm. */
    fun toneAuto(ctx: Context) = Prefs.TONE_AUTO.get(ctx.prefs())
    fun setToneAuto(ctx: Context, v: Boolean) = Prefs.TONE_AUTO.set(ctx.prefs(), v)

    fun showTrue(ctx: Context) = Prefs.SHOW_TRUE.get(ctx.prefs())
    fun setShowTrue(ctx: Context, v: Boolean) = Prefs.SHOW_TRUE.set(ctx.prefs(), v)

    fun text(ctx: Context, p: Pref<String>): String = p.get(ctx.prefs())
    fun setText(ctx: Context, p: Pref<String>, v: String) = p.set(ctx.prefs(), v)
}

/** Apply a palette to a whole view tree: page colour, text colour, field and button colours. */
fun Palette.apply(v: View) {
    when (v) {
        is Button -> { v.setBackgroundColor(button); v.setTextColor(fg) }
        is EditText -> { v.setBackgroundColor(field); v.setTextColor(fg); v.setHintTextColor(dim) }
        is TextView -> v.setTextColor(fg)
        else -> {}
    }
    if (v is ViewGroup) {
        if (v.background == null) v.setBackgroundColor(bg)
        for (i in 0 until v.childCount) apply(v.getChildAt(i))
    }
}
