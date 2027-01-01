package yagidf.core

import java.io.File

/** One measured cut through the antenna pattern: relative dB (0 at boresight) against angle off boresight. */
data class PatternCut(
    val plane: String,                 // e.g. "azimuth" (antenna as used) or "azimuth-rot90" (turned 90 deg about the boom)
    val angleDeg: List<Double>,
    val relDb: List<Double>,
    val crossPol: Boolean = false,     // true when the source antenna was cross-polarized to the DF antenna
    val notes: String = "",            // free text about this measurement, e.g. "windy, 3 passes"
) {
    init {
        require(angleDeg.size == relDb.size) { "pattern '$plane': angle and level tables differ in size" }
        require(angleDeg.size >= 2) { "pattern '$plane' needs at least two points" }
        require(angleDeg.all { it.isFinite() } && relDb.all { it.isFinite() }) { "pattern '$plane' has a non-finite value" }
    }

    fun toPattern() = AntennaPattern(angleDeg.toDoubleArray(), relDb.toDoubleArray())
}

/** Calibrated frequency range of a profile, with its pattern cuts. Patterns drift with frequency. */
data class ProfileBand(
    val centerMHz: Double,
    val minMHz: Double,
    val maxMHz: Double,
    val patterns: List<PatternCut>,
) {
    init {
        require(minMHz <= centerMHz && centerMHz <= maxMHz) { "band centre must lie between its limits" }
        require(patterns.isNotEmpty()) { "a band needs at least one pattern" }
    }

    fun contains(mhz: Double) = mhz in minMHz..maxMHz
    fun distanceMHz(mhz: Double) = if (contains(mhz)) 0.0 else minOf(Math.abs(mhz - minMHz), Math.abs(mhz - maxMHz))
}

data class PadInfo(
    val side: String,                  // "rx" (between DF antenna and tinySA) or "tx" (between radio and its antenna)
    val name: String = "",
    val nominalDb: Double,
    val measuredDb: Double? = null,
    val powerRatingW: Double? = null,
) {
    init { require(side == "rx" || side == "tx") { "pad side must be 'rx' or 'tx'" } }
    val effectiveDb: Double get() = measuredDb ?: nominalDb
}

/** The full signal chain of the calibration, recorded with the profile (not compensated in the pattern). */
data class CalibrationSetup(
    val sourceRadio: String = "",
    val sourcePowerSetting: String = "",
    val sourceAntenna: String = "",
    val distanceM: Double? = null,
    val sourceHeightM: Double? = null,
    val cableLossDb: Double? = null,
    val pads: List<PadInfo> = emptyList(),
    val tinySaInput: String = "",          // "low" or "high"
    val tinySaAttenuation: String = "",    // "auto" or a number of dB
) {
    val rxPadDb: Double get() = pads.filter { it.side == "rx" }.sumOf { it.effectiveDb }
    val txPadDb: Double get() = pads.filter { it.side == "tx" }.sumOf { it.effectiveDb }
}

data class ProfileQuality(
    val passes: Int? = null,
    val repeatabilityDb: Double? = null,   // rms difference between passes
    val referenceDriftDb: Double? = null,  // reference before vs after: source drift
    val lagSec: Double? = null,            // measured sample-to-heading delay
)

/** Which pattern serves a given frequency, and how trustworthy that is. */
data class PatternChoice(val pattern: AntennaPattern, val band: ProfileBand, val cut: PatternCut, val inBand: Boolean, val offBandMHz: Double)

data class AntennaProfile(
    val name: String,
    val date: String,                      // ISO date of the calibration
    val kind: String = "directional",      // "directional" (e.g. the Yagi) or "reference"
    val polarization: String = "unknown",  // "vertical", "horizontal", "circular", "unknown"
    val referenceName: String = "",
    val referenceGainDbi: Double? = null,
    val gainDbr: Double? = null,           // gain relative to the reference antenna
    val bands: List<ProfileBand>,
    val setup: CalibrationSetup? = null,
    val quality: ProfileQuality? = null,
    val notes: String = "",
    val schemaVersion: Int = SCHEMA_VERSION,
) {
    init {
        require(name.isNotBlank()) { "a profile needs a name" }
        require(bands.isNotEmpty()) { "a profile needs at least one band" }
    }

    /**
     * Choose the pattern for a frequency: the band containing it, else the nearest band (flagged out of band).
     * [plane] picks a named cut; default is the first non-cross-polarized one.
     */
    fun patternFor(freqMHz: Double, plane: String? = null): PatternChoice {
        val band = bands.minByOrNull { it.distanceMHz(freqMHz) }!!
        val cut = (if (plane != null) band.patterns.firstOrNull { it.plane == plane } else null)
            ?: band.patterns.firstOrNull { !it.crossPol }
            ?: band.patterns.first()
        return PatternChoice(cut.toPattern(), band, cut, band.contains(freqMHz), band.distanceMHz(freqMHz))
    }

    /** Derived figures (computed from the pattern so they cannot disagree with it). */
    fun beamwidth3dB(freqMHz: Double): Double = patternFor(freqMHz).pattern.beamwidthDeg(3.0)
    fun beamwidth10dB(freqMHz: Double): Double = patternFor(freqMHz).pattern.beamwidthDeg(10.0)
    fun frontToBackDb(freqMHz: Double): Double {
        val p = patternFor(freqMHz).pattern
        return -((150..210).maxOf { p.relDbAt(it.toDouble()) })   // strongest rear lobe, as a positive number of dB down
    }

    /** A safe file name built from the human-readable name and the date, e.g. "pvc-yagi-a_2027-01-01.json". */
    fun fileName(): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).ifEmpty { "profile" }
        val d = date.replace(Regex("[^0-9-]"), "")
        return if (d.isEmpty()) "$slug.json" else "${slug}_$d.json"
    }

    fun toJson(): String = Json.write(toMap())

    fun save(file: File) = file.writeText(toJson(), Charsets.UTF_8)

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "schemaVersion" to schemaVersion,
        "name" to name,
        "date" to date,
        "kind" to kind,
        "polarization" to polarization,
        "reference" to linkedMapOf("name" to referenceName, "gainDbi" to referenceGainDbi),
        "gainDbr" to gainDbr,
        "bands" to bands.map { b ->
            linkedMapOf(
                "centerMHz" to b.centerMHz, "minMHz" to b.minMHz, "maxMHz" to b.maxMHz,
                "patterns" to b.patterns.map { c ->
                    linkedMapOf(
                        "plane" to c.plane, "crossPol" to c.crossPol, "notes" to c.notes,
                        "angleDeg" to c.angleDeg, "relDb" to c.relDb,
                    )
                },
            )
        },
        "setup" to setup?.let { s ->
            linkedMapOf(
                "sourceRadio" to s.sourceRadio, "sourcePowerSetting" to s.sourcePowerSetting,
                "sourceAntenna" to s.sourceAntenna, "distanceM" to s.distanceM, "sourceHeightM" to s.sourceHeightM,
                "cableLossDb" to s.cableLossDb, "tinySaInput" to s.tinySaInput, "tinySaAttenuation" to s.tinySaAttenuation,
                "pads" to s.pads.map { p ->
                    linkedMapOf(
                        "side" to p.side, "name" to p.name, "nominalDb" to p.nominalDb,
                        "measuredDb" to p.measuredDb, "powerRatingW" to p.powerRatingW,
                    )
                },
            )
        },
        "quality" to quality?.let { q ->
            linkedMapOf(
                "passes" to q.passes, "repeatabilityDb" to q.repeatabilityDb,
                "referenceDriftDb" to q.referenceDriftDb, "lagSec" to q.lagSec,
            )
        },
        "notes" to notes,
    )

    class ProfileError(message: String) : Exception(message)

    companion object {
        const val SCHEMA_VERSION = 1

        fun load(file: File): AntennaProfile = fromJson(file.readText(Charsets.UTF_8))

        /** Read a profile. Unknown fields are ignored (so newer files with extra fields still load). */
        fun fromJson(text: String): AntennaProfile {
            val root = try { Json.parse(text) } catch (e: Json.ParseError) { throw ProfileError("not valid JSON: ${e.message}") }
            val m = root as? Map<*, *> ?: throw ProfileError("a profile file must be a JSON object")
            try {
                val version = m.int("schemaVersion") ?: throw ProfileError("missing schemaVersion")
                if (version > SCHEMA_VERSION) {
                    throw ProfileError("profile schema $version is newer than this app understands ($SCHEMA_VERSION); update the app")
                }
                val ref = m["reference"] as? Map<*, *>
                return AntennaProfile(
                    schemaVersion = version,
                    name = m.str("name") ?: throw ProfileError("missing name"),
                    date = m.str("date") ?: "",
                    kind = m.str("kind") ?: "directional",
                    polarization = m.str("polarization") ?: "unknown",
                    referenceName = ref?.str("name") ?: "",
                    referenceGainDbi = ref?.num("gainDbi"),
                    gainDbr = m.num("gainDbr"),
                    bands = (m["bands"] as? List<*> ?: throw ProfileError("missing bands")).map { readBand(it) },
                    setup = (m["setup"] as? Map<*, *>)?.let { readSetup(it) },
                    quality = (m["quality"] as? Map<*, *>)?.let {
                        ProfileQuality(it.int("passes"), it.num("repeatabilityDb"), it.num("referenceDriftDb"), it.num("lagSec"))
                    },
                    notes = m.str("notes") ?: "",
                )
            } catch (e: IllegalArgumentException) {
                throw ProfileError(e.message ?: "invalid profile")
            }
        }

        private fun readBand(x: Any?): ProfileBand {
            val b = x as? Map<*, *> ?: throw ProfileError("a band must be an object")
            val pats = (b["patterns"] as? List<*> ?: throw ProfileError("band has no patterns")).map { pc ->
                val c = pc as? Map<*, *> ?: throw ProfileError("a pattern must be an object")
                PatternCut(
                    plane = c.str("plane") ?: "azimuth",
                    angleDeg = c.nums("angleDeg") ?: throw ProfileError("pattern has no angleDeg"),
                    relDb = c.nums("relDb") ?: throw ProfileError("pattern has no relDb"),
                    crossPol = c["crossPol"] as? Boolean ?: false,
                    notes = c.str("notes") ?: "",
                )
            }
            val center = b.num("centerMHz") ?: throw ProfileError("band has no centerMHz")
            return ProfileBand(center, b.num("minMHz") ?: center, b.num("maxMHz") ?: center, pats)
        }

        private fun readSetup(s: Map<*, *>) = CalibrationSetup(
            sourceRadio = s.str("sourceRadio") ?: "",
            sourcePowerSetting = s.str("sourcePowerSetting") ?: "",
            sourceAntenna = s.str("sourceAntenna") ?: "",
            distanceM = s.num("distanceM"),
            sourceHeightM = s.num("sourceHeightM"),
            cableLossDb = s.num("cableLossDb"),
            tinySaInput = s.str("tinySaInput") ?: "",
            tinySaAttenuation = s.str("tinySaAttenuation") ?: "",
            pads = (s["pads"] as? List<*> ?: emptyList<Any?>()).map { pd ->
                val p = pd as? Map<*, *> ?: throw ProfileError("a pad must be an object")
                PadInfo(
                    side = p.str("side") ?: throw ProfileError("pad has no side"),
                    name = p.str("name") ?: "",
                    nominalDb = p.num("nominalDb") ?: throw ProfileError("pad has no nominalDb"),
                    measuredDb = p.num("measuredDb"),
                    powerRatingW = p.num("powerRatingW"),
                )
            },
        )

        /** Stand-in profile used until a real one is measured (Gaussian lobe; the UI must say it is assumed). */
        fun assumedGaussian(name: String, centerMHz: Double, beamwidth3dBDeg: Double, frontToBackDb: Double, date: String = ""): AntennaProfile {
            val p = AntennaPattern.gaussian(beamwidth3dBDeg, frontToBackDb, 2.0)
            val angles = (-180..178 step 2).map { it.toDouble() }
            return AntennaProfile(
                name = name, date = date, notes = "ASSUMED pattern (Gaussian), not measured",
                bands = listOf(ProfileBand(centerMHz, centerMHz - 5, centerMHz + 5,
                    listOf(PatternCut("azimuth", angles, angles.map { p.relDbAt(it) })))),
            )
        }

        private fun Map<*, *>.str(k: String) = this[k] as? String
        private fun Map<*, *>.num(k: String): Double? = (this[k] as? Number)?.toDouble()
        private fun Map<*, *>.int(k: String): Int? = (this[k] as? Number)?.toInt()
        private fun Map<*, *>.nums(k: String): List<Double>? =
            (this[k] as? List<*>)?.map { (it as? Number)?.toDouble() ?: throw ProfileError("'$k' must hold only numbers") }
    }
}
