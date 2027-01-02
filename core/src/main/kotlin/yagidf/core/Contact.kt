package yagidf.core

import java.time.Instant
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** How much the path between you and the signal loses. Used for the range gate. */
enum class Environment(val label: String, val exponent: Double) {
    OPEN("Open, line of sight", 2.0),
    SUBURBAN("Suburban", 3.0),
    URBAN("Urban or indoor", 3.5),
}

/** Common transmitter powers (EIRP, watts) for the "guess the power" pulldown. The user may also type a value. */
object EirpPresets {
    val list: List<Pair<String, Double>> = listOf(
        "Handheld, up to 5 W" to 5.0,
        "7-10 W" to 8.0,
        "10 W" to 10.0,
        "20 W" to 20.0,
        "50 W" to 50.0,
        "100 W" to 100.0,
        "500 W" to 500.0,
        "1000 W" to 1000.0,
    )
}

/**
 * The summary of one bearing taken from one place: everything needed to draw it and combine it with others.
 * The raw stream it came from is optional ([capture]); without it the bearing is final, with it it can be refitted.
 */
data class Bearing(
    /** Unique inside its contact: b1, b2... Assigned by [Contact.withBearing]. */
    val id: String,
    val timeMs: Long,
    /** Where the phone was. */
    val position: LatLon,
    val positionAccuracyM: Double,
    /** Fitted bearing to the signal, degrees clockwise from true north. */
    val bearingTrueDeg: Double,
    val sigmaDeg: Double,
    val freqMHz: Double,
    /** Strongest reading, as the analyzer saw it. */
    val peakDbm: Double,
    /** Added to readings to undo a pad on the receive side. Zero if there was none. */
    val padDb: Double,
    val beamwidthDeg: Double,
    val gainDbi: Double,
    /** Free-text label for the antenna used. */
    val antenna: String,
    /** Base name of the raw capture kept with the contact, or null when only the summary is kept. */
    val capture: String? = null,
) {
    /** Level at the antenna, with the receive pad removed. */
    val effectiveDbm: Double get() = peakDbm + padDb
}

/**
 * One signal being localised: a name, notes, an optional guess about its power, and a bearing from each place
 * you have listened. Immutable: every change returns a new value.
 */
data class Contact(
    /** Never changes, even when the contact is renamed. Used for file names. */
    val id: String,
    val name: String,
    val createdMs: Long,
    val notes: String = "",
    /** Guessed radiated power (EIRP, watts), or null for no guess. */
    val eirpW: Double? = null,
    val environment: Environment = Environment.SUBURBAN,
    val bearings: List<Bearing> = emptyList(),
) {
    /** Adds a bearing, giving it the next free id. */
    fun withBearing(b: Bearing): Contact {
        var n = bearings.size + 1
        while (bearings.any { it.id == "b$n" }) n++
        return copy(bearings = (bearings + b.copy(id = "b$n")).sortedBy { it.timeMs })
    }

    fun withoutBearing(id: String): Contact = copy(bearings = bearings.filter { it.id != id })

    fun withBearingCapture(id: String, capture: String?): Contact =
        copy(bearings = bearings.map { if (it.id == id) it.copy(capture = capture) else it })

    /** Bearings turned into locator stations in a local frame centred on the first one. */
    private fun stations(frame: LocalFrame) = bearings.map {
        Station(it.id, frame.toLocal(it.position), it.bearingTrueDeg, it.sigmaDeg, it.effectiveDbm, it.positionAccuracyM)
    }

    /**
     * Combines the bearings into an estimated position, or null with fewer than two.
     * [ContactFix.warnings] says when the geometry is weak.
     */
    fun locate(config: LocatorConfig = LocatorConfig()): ContactFix? {
        if (bearings.size < 2) return null
        val frame = LocalFrame(bearings.first().position)
        val stations = stations(frame)
        val warnings = ArrayList<String>()
        val ls = LeastSquares.fix(stations)
        if (ls == null) warnings += "Bearings are nearly parallel: no crossing point."
        else if (ls.minCrossingAngleDeg < WEAK_CROSSING_DEG)
            warnings += "Bearings cross at only %.0f degrees: the position is weak.".format(ls.minCrossingAngleDeg)
        val fix = Locator.locate(stations, config)
        return ContactFix(frame, fix, frame.toLatLon(fix.best), warnings)
    }

    companion object {
        const val WEAK_CROSSING_DEG = 20.0
    }
}

class ContactFix(val frame: LocalFrame, val fix: FixResult, val position: LatLon, val warnings: List<String>)

/** Rough distance from signal strength, given a guess at the transmitter's power. */
object RangeGate {
    class Gate(val innerM: Double, val outerM: Double, val pathLossDb: Double)

    private fun dbm(watts: Double) = 10.0 * log10(watts) + 30.0

    /** Loss between the transmitter's EIRP and an isotropic antenna where you stood. */
    fun pathLossDb(eirpW: Double, b: Bearing): Double = dbm(eirpW) - (b.effectiveDbm - b.gainDbi)

    /** Loss at one metre in free space. */
    private fun oneMetreDb(freqMHz: Double) = 20.0 * log10(freqMHz) + 32.44 - 60.0

    private fun distanceM(lossDb: Double, freqMHz: Double, exponent: Double) =
        max(1.0, 10.0.pow((lossDb - oneMetreDb(freqMHz)) / (10.0 * exponent)))

    /**
     * Outer limit: free space, the farthest the signal could be. Inner limit: the chosen [env]'s exponent, nearer.
     * [marginDb] widens both ways for gain error, ground bounce and reading error.
     */
    fun gate(b: Bearing, eirpW: Double, env: Environment, marginDb: Double = 6.0): Gate {
        require(eirpW > 0) { "power must be above zero" }
        val loss = pathLossDb(eirpW, b)
        return Gate(
            innerM = distanceM(loss - marginDb, b.freqMHz, env.exponent),
            outerM = distanceM(loss + marginDb, b.freqMHz, 2.0),
            pathLossDb = loss,
        )
    }

    /** The power that would put the signal at [distanceM], for checking a fix against the guess. */
    fun impliedEirpW(distanceM: Double, b: Bearing, env: Environment): Double {
        val loss = oneMetreDb(b.freqMHz) + 10.0 * env.exponent * log10(max(1.0, distanceM))
        val eirpDbm = loss + b.effectiveDbm - b.gainDbi
        return 10.0.pow((eirpDbm - 30.0) / 10.0)
    }
}

class ContactParseError(message: String) : Exception(message)

/** Reads and writes a contact as JSON. */
object ContactJson {
    const val VERSION = 1

    fun write(c: Contact): String = Json.write(
        linkedMapOf(
            "version" to VERSION,
            "id" to c.id,
            "name" to c.name,
            "createdMs" to c.createdMs,
            "notes" to c.notes,
            "eirpW" to c.eirpW,
            "environment" to c.environment.name,
            "bearings" to c.bearings.map { b ->
                linkedMapOf(
                    "id" to b.id,
                    "timeMs" to b.timeMs,
                    "lat" to b.position.latDeg,
                    "lon" to b.position.lonDeg,
                    "accuracyM" to b.positionAccuracyM,
                    "bearingTrueDeg" to b.bearingTrueDeg,
                    "sigmaDeg" to b.sigmaDeg,
                    "freqMHz" to b.freqMHz,
                    "peakDbm" to b.peakDbm,
                    "padDb" to b.padDb,
                    "beamwidthDeg" to b.beamwidthDeg,
                    "gainDbi" to b.gainDbi,
                    "antenna" to b.antenna,
                    "capture" to b.capture,
                )
            },
        ),
    )

    fun parse(text: String): Contact {
        val root = try { Json.parse(text) } catch (e: Json.ParseError) { throw ContactParseError("not valid JSON: ${e.message}") }
        val m = root as? Map<*, *> ?: throw ContactParseError("contact file is not an object")
        val version = num(m, "version").toInt()
        if (version != VERSION) throw ContactParseError("unsupported contact version $version")
        val env = str(m, "environment").let { n -> Environment.values().firstOrNull { it.name == n } ?: throw ContactParseError("unknown environment '$n'") }
        val list = m["bearings"] as? List<*> ?: throw ContactParseError("missing bearings")
        val bearings = list.map { e ->
            val b = e as? Map<*, *> ?: throw ContactParseError("bearing is not an object")
            Bearing(
                id = str(b, "id"),
                timeMs = num(b, "timeMs").toLong(),
                position = LatLon(num(b, "lat"), num(b, "lon")),
                positionAccuracyM = num(b, "accuracyM"),
                bearingTrueDeg = num(b, "bearingTrueDeg"),
                sigmaDeg = num(b, "sigmaDeg"),
                freqMHz = num(b, "freqMHz"),
                peakDbm = num(b, "peakDbm"),
                padDb = num(b, "padDb"),
                beamwidthDeg = num(b, "beamwidthDeg"),
                gainDbi = num(b, "gainDbi"),
                antenna = str(b, "antenna"),
                capture = if (b["capture"] == null) null else str(b, "capture"),
            )
        }
        return Contact(
            id = str(m, "id"),
            name = str(m, "name"),
            createdMs = num(m, "createdMs").toLong(),
            notes = str(m, "notes"),
            eirpW = if (m["eirpW"] == null) null else num(m, "eirpW"),
            environment = env,
            bearings = bearings,
        )
    }

    private fun num(m: Map<*, *>, key: String): Double {
        val v = m[key] as? Double ?: throw ContactParseError("missing or bad number '$key'")
        if (!v.isFinite()) throw ContactParseError("'$key' is not finite")
        return v
    }

    private fun str(m: Map<*, *>, key: String): String = m[key] as? String ?: throw ContactParseError("missing or bad text '$key'")
}

/** Where contact files live. Android uses a folder; tests use memory. */
interface TextFiles {
    fun list(): List<String>
    fun read(name: String): String?
    fun write(name: String, text: String)
    fun delete(name: String)
}

class ContactInfo(val id: String, val name: String, val createdMs: Long, val bearingCount: Int)

/** Creates, saves, renames and deletes contacts, and remembers which one is active. */
class ContactStore(private val files: TextFiles, private val prefs: StoreProvider) {
    private fun fileOf(id: String) = "$id.contact.json"
    private fun captureFile(id: String, base: String, kind: String) = "$id.$base.$kind.csv"

    /** The contact new bearings are added to, or "" for none. */
    var active: String
        get() = Prefs.ACTIVE_CONTACT.get(prefs)
        set(v) = Prefs.ACTIVE_CONTACT.set(prefs, v)

    /** Makes and saves a new contact. With no [name] it gets the default, like contact-011-jan-01-2027. */
    fun create(nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), name: String? = null): Contact {
        var n = Prefs.CONTACT_COUNTER.get(prefs) + 1
        while (files.read(fileOf(idOf(n))) != null) n++
        Prefs.CONTACT_COUNTER.set(prefs, n)
        val wanted = name?.trim().orEmpty().ifEmpty { defaultName(n, nowMs, zone) }
        val c = Contact(idOf(n), uniqueName(wanted, excludingId = null), nowMs)
        save(c)
        return c
    }

    fun save(c: Contact) = files.write(fileOf(c.id), ContactJson.write(c))

    /** Null if there is no such contact. Throws [ContactParseError] if the file is damaged. */
    fun load(id: String): Contact? = files.read(fileOf(id))?.let { ContactJson.parse(it) }

    /** All readable contacts, newest first. Damaged files are skipped. */
    fun list(): List<ContactInfo> = files.list().filter { it.endsWith(".contact.json") }.mapNotNull { f ->
        try { files.read(f)?.let { ContactJson.parse(it) }?.let { ContactInfo(it.id, it.name, it.createdMs, it.bearings.size) } }
        catch (e: ContactParseError) { null }
    }.sortedByDescending { it.createdMs }

    /** Removes the contact and the raw captures kept with it. */
    fun delete(id: String) {
        files.list().filter { it.startsWith("$id.") }.forEach { files.delete(it) }
        if (active == id) active = ""
    }

    /** Renames, adding a number if another contact already has the name. A blank name is refused. */
    fun rename(id: String, newName: String): Contact {
        val c = load(id) ?: throw IllegalArgumentException("no contact $id")
        require(newName.isNotBlank()) { "a contact needs a name" }
        return c.copy(name = uniqueName(newName.trim(), excludingId = id)).also { save(it) }
    }

    /** Keeps the raw stream with a bearing so it can be refitted later. Not touched by capture pruning. */
    fun attachCapture(contactId: String, bearingId: String, base: String, levelsCsv: String, headingsCsv: String): Contact {
        val c = load(contactId) ?: throw IllegalArgumentException("no contact $contactId")
        require(c.bearings.any { it.id == bearingId }) { "no bearing $bearingId" }
        files.write(captureFile(contactId, base, "levels"), levelsCsv)
        files.write(captureFile(contactId, base, "headings"), headingsCsv)
        return c.withBearingCapture(bearingId, base).also { save(it) }
    }

    /** The raw stream of a bearing: (levels, headings), or null if only the summary is kept. */
    fun capture(contactId: String, base: String): Pair<String, String>? {
        val l = files.read(captureFile(contactId, base, "levels")) ?: return null
        val h = files.read(captureFile(contactId, base, "headings")) ?: return null
        return l to h
    }

    /** Drops the raw stream to save space. The summary stays. */
    fun dropCapture(contactId: String, bearingId: String): Contact {
        val c = load(contactId) ?: throw IllegalArgumentException("no contact $contactId")
        val base = c.bearings.firstOrNull { it.id == bearingId }?.capture ?: return c
        files.delete(captureFile(contactId, base, "levels"))
        files.delete(captureFile(contactId, base, "headings"))
        return c.withBearingCapture(bearingId, null).also { save(it) }
    }

    private fun idOf(n: Int) = "c%04d".format(n)

    private fun uniqueName(wanted: String, excludingId: String?): String {
        val taken = list().filter { it.id != excludingId }.map { it.name.lowercase() }.toSet()
        if (wanted.lowercase() !in taken) return wanted
        var k = 2
        while ("$wanted-$k".lowercase() in taken) k++
        return "$wanted-$k"
    }

    companion object {
        /** contact-011-jan-01-2027 */
        fun defaultName(counter: Int, nowMs: Long, zone: ZoneId): String {
            val d = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val mon = Month.of(d.monthValue).getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase()
            return "contact-%03d-%s-%02d-%d".format(counter, mon, d.dayOfMonth, d.year)
        }

    }
}
