package io.github.tamooj.yagidf

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import yagidf.core.Bearing
import yagidf.core.Contact
import yagidf.core.ContactStore
import yagidf.core.EirpPresets
import yagidf.core.Environment
import yagidf.core.RangeGate
import yagidf.core.TextFiles
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Contact files in a folder. Names never contain a slash, so they cannot leave the folder. */
class FileTextFiles(private val dir: File) : TextFiles {
    init { dir.mkdirs() }
    private fun f(name: String): File { require('/' !in name && '\\' !in name) { "bad file name" }; return File(dir, name) }
    override fun list() = dir.list()?.toList() ?: emptyList()
    override fun read(name: String) = f(name).takeIf { it.isFile }?.readText()
    override fun write(name: String, text: String) { f(name).writeText(text) }
    override fun delete(name: String) { f(name).delete() }
}

/**
 * The Contacts tab: a list of contacts, and one contact opened to show its notes, power guess and bearings.
 * A contact is one signal being localised; each saved bearing is one place you listened from.
 */
class ContactsPage(private val act: Activity, private var pal: Palette) {
    val store = ContactStore(FileTextFiles(File(act.getExternalFilesDir(null) ?: act.filesDir, "contacts")), act.prefs())
    private val column = Ui.column(act)
    val view: View = ScrollView(act).apply { addView(column) }
    private var openId: String? = null
    private val dateFmt get() = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    fun setPalette(p: Palette) { pal = p }

    /** Rebuilds the page from what is on disk. Call when the tab is shown. */
    fun show() {
        column.removeAllViews()
        val c = openId?.let { id -> try { store.load(id) } catch (e: Exception) { null } }
        if (c == null) { openId = null; list() } else detail(c)
        pal.apply(column)
    }

    /**
     * Saves a bearing into the active contact (or a new one) and keeps its raw stream. Returns the contact's name.
     * Throws if nothing could be saved.
     */
    fun addBearing(b: Bearing, baseName: String, levelsCsv: String?, headingsCsv: String?, intoActive: Boolean): String {
        var c: Contact? = if (intoActive) store.active.takeIf { it.isNotEmpty() }?.let { id -> try { store.load(id) } catch (e: Exception) { null } } else null
        if (c == null) c = store.create(System.currentTimeMillis()).also { store.active = it.id }
        c = c.withBearing(b)
        store.save(c)
        if (levelsCsv != null && headingsCsv != null) {
            val newId = c.bearings.maxByOrNull { it.id.drop(1).toIntOrNull() ?: 0 }!!.id
            store.attachCapture(c.id, newId, baseName, levelsCsv, headingsCsv)
        }
        return c.name
    }

    fun activeName(): String? = store.active.takeIf { it.isNotEmpty() }?.let { id -> try { store.load(id)?.name } catch (e: Exception) { null } }

    private fun text(s: String, size: Float = 13f, bold: Boolean = false, mono: Boolean = false) = TextView(act).apply {
        text = s; textSize = size
        if (bold) setTypeface(null, Typeface.BOLD)
        if (mono) typeface = Typeface.MONOSPACE
    }

    private fun button(label: String, onClick: () -> Unit) = Button(act).apply { isAllCaps = false; text = label; setOnClickListener { onClick() } }

    private fun row(vararg v: View) = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        for (x in v) addView(x, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun list() {
        column.addView(text("Contacts", 16f, bold = true))
        column.addView(text("A contact is one signal you are tracking down. Save bearings into it from different places.", 11f))
        column.addView(button("New contact") {
            val c = store.create(System.currentTimeMillis()); store.active = c.id; openId = c.id; show()
        })
        val infos = store.list()
        if (infos.isEmpty()) column.addView(text("\nNo contacts yet. Take a capture, then tap Save bearing on the Live tab.", 12f))
        for (i in infos) {
            val mark = if (i.id == store.active) "\u25CF " else "   "
            column.addView(button("$mark${i.name}   ${i.bearingCount} bearing${if (i.bearingCount == 1) "" else "s"}   ${dateFmt.format(Date(i.createdMs))}") {
                openId = i.id; show()
            })
        }
        if (infos.isNotEmpty()) column.addView(text("\u25CF = active: new bearings go here.", 11f))
    }

    /** Changes the contact as it is on disk now, so text typed into the notes field is not overwritten. */
    private fun mutate(c: Contact, change: (Contact) -> Contact) { store.load(c.id)?.let { store.save(change(it)) } }

    private fun detail(c: Contact) {
        column.addView(row(button("\u2190 All contacts") { openId = null; show() },
            button(if (store.active == c.id) "Active" else "Make active") { store.active = c.id; show() }))
        column.addView(text("Name", 11f))
        val name = EditText(act).apply { setText(c.name); setSingleLine() }
        column.addView(name)
        column.addView(button("Rename") {
            try { store.rename(c.id, name.text.toString()); show() }
            catch (e: IllegalArgumentException) { name.error = e.message }
        })
        column.addView(text("Created ${dateFmt.format(Date(c.createdMs))}", 11f))
        column.addView(text("Notes", 11f))
        column.addView(EditText(act).apply {
            setText(c.notes); minLines = 2
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun afterTextChanged(s: Editable?) { try { store.load(c.id)?.let { store.save(it.copy(notes = s.toString())) } } catch (_: Exception) {} }
            })
        })

        // Power guess and surroundings, for the range estimate.
        column.addView(text("\nPower guess (for a rough distance)", 13f, bold = true))
        val powerLabel = c.eirpW?.let { w -> EirpPresets.list.firstOrNull { it.second == w }?.first ?: "%s W".format(trim(w)) } ?: "No guess"
        column.addView(button("Transmitter power: $powerLabel  [change]") { pickPower(c) })
        column.addView(button("Surroundings: ${c.environment.label}  [change]") { pickEnvironment(c) })

        column.addView(text("\nBearings (${c.bearings.size})", 13f, bold = true))
        if (c.bearings.isEmpty()) column.addView(text("None yet.", 12f))
        for (b in c.bearings) bearingCard(c, b)

        column.addView(text("\nPosition", 13f, bold = true))
        val fixText = text("", 12f, mono = true)
        column.addView(fixText)
        computeFix(c, fixText)

        column.addView(text("", 8f))
        column.addView(button("Delete this contact") {
            AlertDialog.Builder(act).setTitle("Delete ${c.name}?")
                .setMessage("Removes its ${c.bearings.size} bearing(s) and any raw streams kept with them. This cannot be undone.")
                .setPositiveButton("Delete") { _, _ -> store.delete(c.id); openId = null; show() }
                .setNegativeButton("Cancel", null).show()
        })
    }

    private fun bearingCard(c: Contact, b: Bearing) {
        val sb = StringBuilder()
        sb.appendLine("${b.id}  ${dateFmt.format(Date(b.timeMs))}")
        sb.appendLine("%.1f\u00B0 true (\u00B1%.1f)  %.4f MHz".format(b.bearingTrueDeg, b.sigmaDeg, b.freqMHz))
        sb.appendLine("peak %.1f dBm at the antenna".format(b.effectiveDbm))
        sb.appendLine("at %.5f, %.5f (\u00B1%.0f m)".format(b.position.latDeg, b.position.lonDeg, b.positionAccuracyM))
        sb.appendLine("%s, beam %.0f\u00B0, gain %s dBi".format(b.antenna, b.beamwidthDeg, trim(b.gainDbi)))
        c.eirpW?.let { w ->
            val g = RangeGate.gate(b, w, c.environment)
            sb.appendLine("range about ${dist(g.innerM)} to ${dist(g.outerM)} if ${trim(w)} W")
        }
        sb.append(if (b.capture != null) "raw stream kept" else "summary only")
        column.addView(text(sb.toString(), 12f, mono = true).apply { setPadding(0, 12, 0, 0) })
        val buttons = ArrayList<View>()
        if (b.capture != null) buttons += button("Drop raw stream") { store.dropCapture(c.id, b.id); show() }
        buttons += button("Delete bearing") {
            AlertDialog.Builder(act).setTitle("Delete ${b.id}?").setMessage("Removes this bearing and its raw stream.")
                .setPositiveButton("Delete") { _, _ ->
                    if (b.capture != null) store.dropCapture(c.id, b.id)
                    store.load(c.id)?.let { store.save(it.withoutBearing(b.id)) }; show()
                }.setNegativeButton("Cancel", null).show()
        }
        column.addView(row(*buttons.toTypedArray()))
    }

    private fun computeFix(c: Contact, into: TextView) {
        if (c.bearings.size < 2) { into.text = "Needs bearings from at least two places."; return }
        into.text = "working..."
        Thread {
            val out = try {
                val f = c.locate(yagidf.core.LocatorConfig(pathLossExponent = c.environment.exponent))!!
                buildString {
                    appendLine("best guess %.5f, %.5f".format(f.position.latDeg, f.position.lonDeg))
                    appendLine("90%% region about %s".format(area(f.fix.regionAreaM2)))
                    for (w in f.warnings) appendLine("! $w")
                    c.eirpW?.let { w ->
                        val p = f.frame.toLocal(f.position)
                        val d = c.bearings.map { (f.frame.toLocal(it.position) - p).norm() }
                        appendLine("distances from each place: " + d.joinToString(", ") { dist(it) })
                    }
                }.trim()
            } catch (e: Exception) { "could not compute: ${e.message}" }
            act.runOnUiThread { into.text = out }
        }.start()
    }

    private fun pickPower(c: Contact) {
        val labels = listOf("No guess") + EirpPresets.list.map { it.first }
        AlertDialog.Builder(act).setTitle("Transmitter power (EIRP)").setItems(labels.toTypedArray()) { _, i ->
            mutate(c) { it.copy(eirpW = if (i == 0) null else EirpPresets.list[i - 1].second) }; show()
        }.setNeutralButton("Type a value") { _, _ ->
            val f = EditText(act).apply { hint = "watts"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
            AlertDialog.Builder(act).setTitle("Power in watts").setView(f).setPositiveButton("OK") { _, _ ->
                f.text.toString().toDoubleOrNull()?.takeIf { it > 0 }?.let { w -> mutate(c) { it.copy(eirpW = w) }; show() }
            }.setNegativeButton("Cancel", null).show()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun pickEnvironment(c: Contact) {
        val all = Environment.values()
        AlertDialog.Builder(act).setTitle("Surroundings").setItems(all.map { "${it.label} (n=${it.exponent})" }.toTypedArray()) { _, i ->
            mutate(c) { it.copy(environment = all[i]) }; show()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun trim(d: Double) = if (d == Math.rint(d)) d.toLong().toString() else "%.1f".format(Locale.US, d)
    private fun dist(m: Double) = if (m >= 1000) "%.1f km".format(Locale.US, m / 1000) else "%.0f m".format(Locale.US, m)
    private fun area(m2: Double) = if (m2 >= 1e6) "%.1f km\u00B2".format(Locale.US, m2 / 1e6) else "%.0f m\u00B2".format(Locale.US, m2)
}
