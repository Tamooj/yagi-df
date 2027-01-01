package io.github.tamooj.yagidf

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** A button whose label is computed, and which re-labels itself after a tap. */
private fun Activity.toggle(label: () -> String, onTap: () -> Unit): Button = Button(this).apply {
    isAllCaps = false
    text = label()
    setOnClickListener { onTap(); text = label() }
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
}

/**
 * The app-wide settings, as buttons in [col]. Shared by the Settings screen and the Settings tab of the capture screen.
 * [onChange] runs after any change; a theme change also restarts the screen.
 */
fun addAppSettings(act: Activity, col: LinearLayout, onChange: () -> Unit) {
    col.addView(TextView(act).apply { text = "App settings"; textSize = 16f; setTypeface(null, Typeface.BOLD) })
    col.addView(act.toggle({ "Theme: ${Settings.palette(act).name}" }) {
        Settings.setThemeIndex(act, (Settings.themeIndex(act) + 1) % Settings.palettes.size)
        onChange(); act.recreate()
    })
    col.addView(act.toggle({ "Sound: " + if (Settings.soundOn(act)) "ON" else "OFF" }) { Settings.setSoundOn(act, !Settings.soundOn(act)); onChange() })
    col.addView(act.toggle({ "Volume: ${Settings.volume(act)} of 4" }) { Settings.setVolume(act, Settings.volume(act) % 4 + 1); onChange() })
    col.addView(act.toggle({ "Tone range: " + if (Settings.toneAuto(act)) "AUTO (noise floor to strongest heard)" else "FIXED (-105 to -40 dBm)" }) {
        Settings.setToneAuto(act, !Settings.toneAuto(act)); onChange()
    })
    col.addView(act.toggle({ "Plot: " + if (Settings.boomUp(act)) "BOOM-UP (plot turns, boom is at the top)" else "NORTH-UP (plot fixed, white line turns)" }) {
        Settings.setBoomUp(act, !Settings.boomUp(act)); onChange()
    })
    col.addView(act.toggle({ "North: " + if (Settings.showTrue(act)) "TRUE (declination applied)" else "MAGNETIC" }) {
        Settings.setShowTrue(act, !Settings.showTrue(act)); onChange()
    })
}

/** App settings on their own screen (from the main menu). Capture settings live on the capture screen's Settings tab. */
class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val left = Ui.column(this)
        val right = Ui.column(this)
        left.addView(TextView(this).apply { text = "Settings"; textSize = 22f; setTypeface(null, Typeface.BOLD) })
        addAppSettings(this, left) { Settings.changed = true }
        right.addView(TextView(this).apply {
            textSize = 13f
            text = "Frequency, capture time, pad, beamwidth and filter width are on the Settings tab of the DF capture screen.\n\n" +
                "The tone rises with signal strength. In AUTO the lowest note sits just above the noise floor and the highest is the strongest level heard so far; it stays silent until a signal stands clear of the noise."
        })
        setContentView(Ui.twoColumns(this, left, right))
    }
}
