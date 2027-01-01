package yagidf.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProfileTest {
    private fun sample(): AntennaProfile {
        val g = AntennaPattern.gaussian(50.0, 20.0, 5.0)
        val angles = (-180..175 step 5).map { it.toDouble() }
        val cut = PatternCut("azimuth", angles, angles.map { g.relDbAt(it) }, notes = "calm, 4 passes")
        val rot = PatternCut("azimuth-rot90", angles, angles.map { g.relDbAt(it) - 1.0 }, crossPol = false)
        return AntennaProfile(
            name = "PVC yagi \"A\"", date = "2027-01-01", polarization = "vertical",
            referenceName = "dual-band quarter-wave vertical", referenceGainDbi = 0.0, gainDbr = 6.5,
            bands = listOf(ProfileBand(462.5875, 460.0, 466.0, listOf(cut, rot))),
            setup = CalibrationSetup(
                sourceRadio = "Baofeng UV-5RM", sourcePowerSetting = "medium", sourceAntenna = "quarter-wave vertical",
                distanceM = 100.0, sourceHeightM = 2.0, tinySaInput = "high", tinySaAttenuation = "0",
                pads = listOf(PadInfo("rx", "40 dB pad", 40.0, measuredDb = 39.6, powerRatingW = 50.0)),
            ),
            quality = ProfileQuality(passes = 4, repeatabilityDb = 0.8, referenceDriftDb = 0.3, lagSec = 0.35),
            notes = "line one\nline \"two\"",
        )
    }

    @Test fun roundTripKeepsEverything() {
        val p = sample()
        val back = AntennaProfile.fromJson(p.toJson())
        assertSame(p, back)
    }

    /** Equal if they serialize identically (a data-class comparison would call -0.0 and 0.0 different). */
    private fun assertSame(a: AntennaProfile, b: AntennaProfile) = assertEquals(a.toJson(), b.toJson())

    @Test fun pathsAndPadsAreDerived() {
        val p = sample()
        assertEquals(39.6, p.setup!!.rxPadDb, 1e-9)
        assertEquals(0.0, p.setup!!.txPadDb, 1e-9)
        assertEquals(50.0, p.beamwidth3dB(462.5875), 0.3)
        assertEquals(20.0, p.frontToBackDb(462.5875), 0.5)
    }

    @Test fun fileNameIsSafeAndReadable() {
        assertEquals("pvc-yagi-a_2027-01-01.json", sample().fileName())
        assertEquals("profile.json", sample().copy(name = "???", date = "").fileName())
    }

    @Test fun fileSaveAndLoad() {
        val f = File.createTempFile("yagi-profile", ".json")
        try {
            sample().save(f)
            assertSame(sample(), AntennaProfile.load(f))
        } finally { f.delete() }
    }

    @Test fun bandSelectionFlagsOutOfBand() {
        val p = sample()
        assertTrue(p.patternFor(462.5).inBand)
        val far = p.patternFor(146.0)
        assertFalse(far.inBand)
        assertEquals(460.0 - 146.0, far.offBandMHz, 1e-9)
        assertEquals("azimuth", p.patternFor(462.5).cut.plane)
        assertEquals("azimuth-rot90", p.patternFor(462.5, "azimuth-rot90").cut.plane)
    }

    @Test fun unknownFieldsAreIgnored() {
        val json = sample().toJson().replaceFirst("{", "{\n  \"futureField\": {\"a\": [1, 2, 3]},")
        assertSame(sample(), AntennaProfile.fromJson(json))
    }

    @Test fun newerSchemaIsRefused() {
        val json = sample().toJson().replace("\"schemaVersion\": 1", "\"schemaVersion\": 99")
        val e = assertFailsWith<AntennaProfile.ProfileError> { AntennaProfile.fromJson(json) }
        assertTrue(e.message!!.contains("newer"))
    }

    @Test fun badFilesGiveClearErrors() {
        assertFailsWith<AntennaProfile.ProfileError> { AntennaProfile.fromJson("not json") }
        assertFailsWith<AntennaProfile.ProfileError> { AntennaProfile.fromJson("[1,2]") }
        assertFailsWith<AntennaProfile.ProfileError> { AntennaProfile.fromJson("{\"schemaVersion\":1,\"name\":\"x\"}") }
        val mismatched = """{"schemaVersion":1,"name":"x","bands":[{"centerMHz":1,"patterns":[
            {"angleDeg":[0,90,180],"relDb":[0,-3]}]}]}"""
        assertFailsWith<AntennaProfile.ProfileError> { AntennaProfile.fromJson(mismatched) }
    }

    @Test fun assumedProfileIsLabelled() {
        val p = AntennaProfile.assumedGaussian("generic", 146.0, 60.0, 15.0)
        assertTrue(p.notes.contains("ASSUMED"))
        assertEquals(60.0, p.beamwidth3dB(146.0), 0.6)
    }

    @Test fun compactJsonIsOneLine() {
        val v = linkedMapOf<String, Any?>("a" to listOf(linkedMapOf("k" to 1), linkedMapOf("k" to 2)), "o" to linkedMapOf("x" to "y"))
        val s = Json.write(v, indent = false)
        assertFalse(s.contains('\n'), s)
        assertEquals(v["o"], (Json.parse(s) as Map<*, *>)["o"])
    }

    @Test fun jsonRoundTripsEscapesAndNumbers() {
        val v = linkedMapOf<String, Any?>("s" to "tab\there \"q\" \\ é \u0001", "n" to 1.5e-7, "i" to 3, "b" to true, "z" to null,
            "l" to listOf(1.0, 2.5), "o" to linkedMapOf("k" to emptyList<Any?>()))
        val parsed = Json.parse(Json.write(v)) as Map<*, *>
        assertEquals(v["s"], parsed["s"])
        assertEquals(1.5e-7, parsed["n"] as Double, 0.0)
        assertEquals(3.0, parsed["i"] as Double, 0.0)
        assertNotNull(parsed["o"])
    }
}
