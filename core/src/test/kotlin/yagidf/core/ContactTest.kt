package yagidf.core

import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.log10
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryFiles : TextFiles {
    val map = LinkedHashMap<String, String>()
    override fun list() = map.keys.toList()
    override fun read(name: String) = map[name]
    override fun write(name: String, text: String) { map[name] = text }
    override fun delete(name: String) { map.remove(name) }
}

class ContactTest {
    private val utc = ZoneId.of("UTC")
    private val jan1 = 1_798_761_600_000L // 2027-01-01 00:00 UTC

    private fun bearing(time: Long = jan1, pos: LatLon = LatLon(40.0, -105.0), deg: Double = 90.0, peak: Double = -80.0) =
        Bearing("", time, pos, 4.5, deg, 5.0, 462.5875, peak, 0.0, 65.0, 6.0, "PVC Yagi", null)

    private fun store(files: TextFiles = MemoryFiles(), prefs: StoreProvider = StrictMemoryProvider()) = ContactStore(files, prefs)

    // ---- names ----

    @Test
    fun defaultNameHasCounterAndDate() {
        assertEquals("contact-011-jan-01-2027", ContactStore.defaultName(11, jan1, utc))
        assertEquals("contact-003-dec-31-2026", ContactStore.defaultName(3, jan1 - 1, utc))
    }

    @Test
    fun newContactsCountUpAndSurviveRestart() {
        val files = MemoryFiles()
        val prefs = StrictMemoryProvider()
        val a = store(files, prefs).create(jan1, utc)
        val b = store(files, prefs).create(jan1, utc)
        assertEquals("contact-001-jan-01-2027", a.name)
        assertEquals("contact-002-jan-01-2027", b.name)
        assertTrue(a.id != b.id)
        val reopened = StrictMemoryProvider(prefs.dump())
        assertEquals("contact-003-jan-01-2027", store(files, reopened).create(jan1, utc).name)
    }

    @Test
    fun lostCounterDoesNotOverwriteExistingContacts() {
        val files = MemoryFiles()
        val first = store(files).create(jan1, utc)
        val second = store(files, StrictMemoryProvider()).create(jan1, utc) // counter starts again from zero
        assertTrue(first.id != second.id)
        assertEquals(2, store(files).list().size)
    }

    @Test
    fun namesStayUniqueAndUserNamesWin() {
        val s = store()
        val a = s.create(jan1, utc, name = "Tower noise")
        val b = s.create(jan1, utc, name = "  tower noise ")
        assertEquals("Tower noise", a.name)
        assertEquals("tower noise-2", b.name)
        assertEquals("Tower noise", s.rename(a.id, "Tower noise").name, "keeping its own name is not a clash")
        assertEquals("Tower noise-2", s.rename(b.id, "Tower noise").name)
        assertFailsWith<IllegalArgumentException> { s.rename(a.id, "   ") }
    }

    // ---- saving ----

    @Test
    fun contactSurvivesSaveAndLoad() {
        val s = store()
        var c = s.create(jan1, utc)
        c = c.copy(notes = "Line one\nsays \"hello\" \\ tab\t", eirpW = 8.0, environment = Environment.URBAN)
        c = c.withBearing(bearing(time = jan1 + 2000, deg = 123.456789, peak = -71.25))
        c = c.withBearing(bearing(time = jan1 + 1000, pos = LatLon(40.00123456, -105.00987654)).copy(padDb = 40.0, capture = "df-x"))
        s.save(c)
        val back = assertNotNull(s.load(c.id))
        assertEquals(c, back)
        assertEquals(listOf(jan1 + 1000, jan1 + 2000), back.bearings.map { it.timeMs }, "kept in time order")
    }

    @Test
    fun noGuessAndNoCaptureRoundTripAsNull() {
        val s = store()
        val c = s.create(jan1, utc).withBearing(bearing())
        s.save(c)
        val back = s.load(c.id)!!
        assertNull(back.eirpW)
        assertNull(back.bearings[0].capture)
    }

    @Test
    fun damagedOrUnknownFilesAreRefused() {
        assertFailsWith<ContactParseError> { ContactJson.parse("{oops") }
        assertFailsWith<ContactParseError> { ContactJson.parse("[1,2]") }
        val good = ContactJson.write(Contact("c1", "x", 0L, bearings = listOf(bearing().copy(id = "b1"))))
        assertFailsWith<ContactParseError> { ContactJson.parse(good.replace("\"version\": 1", "\"version\": 2")) }
        assertFailsWith<ContactParseError> { ContactJson.parse(good.replace("\"environment\": \"SUBURBAN\"", "\"environment\": \"MOON\"")) }
        assertFailsWith<ContactParseError> { ContactJson.parse(good.replace("\"freqMHz\"", "\"freq\"")) }
        assertFailsWith<ContactParseError> { ContactJson.parse(good.replace("\"name\": \"x\"", "\"name\": 7")) }
    }

    @Test
    fun listIsNewestFirstAndSkipsDamagedFiles() {
        val files = MemoryFiles()
        val s = store(files)
        val a = s.create(jan1, utc)
        val b = s.create(jan1 + 5000, utc)
        files.write("c9999.contact.json", "garbage")
        val infos = s.list()
        assertEquals(listOf(b.id, a.id), infos.map { it.id })
        assertFailsWith<ContactParseError> { s.load("c9999") }
    }

    @Test
    fun activeContactIsRememberedAndClearedOnDelete() {
        val files = MemoryFiles()
        val prefs = StrictMemoryProvider()
        val s = store(files, prefs)
        assertEquals("", s.active)
        val c = s.create(jan1, utc)
        s.active = c.id
        assertEquals(c.id, store(files, StrictMemoryProvider(prefs.dump())).active)
        s.delete(c.id)
        assertEquals("", s.active)
        assertNull(s.load(c.id))
    }

    // ---- bearings and raw streams ----

    @Test
    fun bearingsGetOwnIdsAndCanBeRemoved() {
        var c = Contact("c1", "x", 0L)
        c = c.withBearing(bearing()).withBearing(bearing(time = jan1 + 1)).withBearing(bearing(time = jan1 + 2))
        assertEquals(listOf("b1", "b2", "b3"), c.bearings.map { it.id })
        c = c.withoutBearing("b2").withBearing(bearing(time = jan1 + 3))
        assertEquals(listOf("b1", "b3", "b4"), c.bearings.map { it.id }, "ids are not reused inside a contact")
    }

    @Test
    fun rawStreamIsKeptThenDroppedWhileSummaryStays() {
        val files = MemoryFiles()
        val s = store(files)
        val c = s.create(jan1, utc).withBearing(bearing()).also { s.save(it) }
        val kept = s.attachCapture(c.id, "b1", "df-20270101-122043", "t_s,dbm\n1,-80\n", "t_s,deg\n1,90\n")
        assertEquals("df-20270101-122043", kept.bearings[0].capture)
        assertEquals("t_s,dbm\n1,-80\n" to "t_s,deg\n1,90\n", s.capture(c.id, "df-20270101-122043"))
        assertEquals("df-20270101-122043", s.load(c.id)!!.bearings[0].capture)
        val dropped = s.dropCapture(c.id, "b1")
        assertNull(dropped.bearings[0].capture)
        assertNull(s.capture(c.id, "df-20270101-122043"))
        assertEquals(-80.0, s.load(c.id)!!.bearings[0].peakDbm)
    }

    @Test
    fun deletingAContactRemovesItsRawStreamsAndNothingElse() {
        val files = MemoryFiles()
        val s = store(files)
        val a = s.create(jan1, utc).withBearing(bearing()).also { s.save(it) }
        val b = s.create(jan1, utc).withBearing(bearing()).also { s.save(it) }
        s.attachCapture(a.id, "b1", "df-1", "L", "H")
        s.attachCapture(b.id, "b1", "df-1", "L", "H")
        files.write("df-20270101-000000-levels.csv", "unrelated capture")
        s.delete(a.id)
        assertEquals(null, s.load(a.id))
        assertEquals("L" to "H", s.capture(b.id, "df-1"))
        assertTrue("df-20270101-000000-levels.csv" in files.list())
    }

    @Test
    fun attachingToAMissingBearingIsRefused() {
        val s = store()
        val c = s.create(jan1, utc)
        assertFailsWith<IllegalArgumentException> { s.attachCapture(c.id, "b1", "df-1", "L", "H") }
    }

    // ---- position from several bearings ----

    private fun contactAround(target: LatLon, origins: List<Vec2>, sigma: Double = 4.0): Contact {
        val frame = LocalFrame(target)
        val t = Vec2(0.0, 0.0)
        var c = Contact("c1", "x", 0L)
        origins.forEachIndexed { i, o ->
            val pos = frame.toLatLon(o)
            c = c.withBearing(bearing(time = jan1 + i, pos = pos, deg = Angles.bearingDeg(o, t)).copy(sigmaDeg = sigma))
        }
        return c
    }

    @Test
    fun threeBearingsPlaceTheContact() {
        val target = LatLon(39.9, -105.2)
        val c = contactAround(target, listOf(Vec2(-600.0, -200.0), Vec2(500.0, -400.0), Vec2(100.0, 700.0)))
        val fix = assertNotNull(c.locate())
        val err = (LocalFrame(target).toLocal(fix.position)).norm()
        assertTrue(err < 40.0, "off by $err m")
        assertTrue(fix.warnings.isEmpty(), "${fix.warnings}")
    }

    @Test
    fun oneBearingGivesNoPosition() {
        assertNull(contactAround(LatLon(40.0, -105.0), listOf(Vec2(300.0, 300.0))).locate())
        assertNull(Contact("c1", "x", 0L).locate())
    }

    @Test
    fun weakOrParallelGeometryIsWarnedAbout() {
        val target = LatLon(40.0, -105.0)
        val narrow = contactAround(target, listOf(Vec2(-30.0, -1000.0), Vec2(30.0, -1000.0)))
        assertTrue(assertNotNull(narrow.locate()).warnings.any { "weak" in it }, "narrow crossing")
        val parallel = contactAround(target, listOf(Vec2(0.0, -500.0), Vec2(0.0, -900.0)))
        assertTrue(assertNotNull(parallel.locate()).warnings.any { "parallel" in it }, "parallel")
    }

    // ---- range gate ----

    private fun fsplDb(freqMHz: Double, metres: Double) = 20 * log10(metres / 1000.0) + 20 * log10(freqMHz) + 32.44

    /** A reading that 2 W (33 dBm EIRP) at [metres] in free space would give with the 6 dBi antenna. */
    private fun readingAt(metres: Double): Bearing {
        val level = 10 * log10(2.0) + 30.0 - fsplDb(462.5875, metres) + 6.0
        return bearing(peak = level)
    }

    @Test
    fun gateIsBuiltAroundTheFreeSpaceDistance() {
        val g = RangeGate.gate(readingAt(20.0), 2.0, Environment.OPEN, marginDb = 0.0)
        assertTrue(abs(g.outerM - 20.0) < 0.2, "outer ${g.outerM}")
        assertTrue(abs(g.innerM - 20.0) < 0.2, "inner ${g.innerM}: open ground is free space")
    }

    @Test
    fun clutterPullsTheInnerLimitIn() {
        val r = readingAt(20.0)
        val open = RangeGate.gate(r, 2.0, Environment.OPEN, 0.0).innerM
        val sub = RangeGate.gate(r, 2.0, Environment.SUBURBAN, 0.0).innerM
        val urban = RangeGate.gate(r, 2.0, Environment.URBAN, 0.0).innerM
        assertTrue(urban < sub && sub < open, "$urban < $sub < $open")
    }

    @Test
    fun marginWidensTheGateBothWays() {
        val r = readingAt(20.0)
        val tight = RangeGate.gate(r, 2.0, Environment.SUBURBAN, 0.0)
        val wide = RangeGate.gate(r, 2.0, Environment.SUBURBAN, 6.0)
        assertTrue(wide.innerM < tight.innerM && wide.outerM > tight.outerM)
        assertTrue(abs(wide.outerM - 20.0 * Math.pow(10.0, 6.0 / 20.0)) < 0.5, "6 dB is a factor of two in free space")
    }

    @Test
    fun strongerTransmitterMeansFartherAway() {
        val r = readingAt(20.0)
        assertTrue(RangeGate.gate(r, 20.0, Environment.SUBURBAN).outerM > RangeGate.gate(r, 2.0, Environment.SUBURBAN).outerM)
    }

    @Test
    fun receivePadIsPutBackBeforeTheEstimate() {
        val r = readingAt(20.0)
        val padded = r.copy(peakDbm = r.peakDbm - 40.0, padDb = 40.0)
        assertEquals(RangeGate.gate(r, 2.0, Environment.SUBURBAN).outerM, RangeGate.gate(padded, 2.0, Environment.SUBURBAN).outerM, 1e-6)
    }

    @Test
    fun impliedPowerMatchesWhatTheGateAssumed() {
        val r = readingAt(300.0)
        val d = RangeGate.gate(r, 5.0, Environment.URBAN, 0.0).innerM
        assertEquals(5.0, RangeGate.impliedEirpW(d, r, Environment.URBAN), 0.01)
    }

    @Test
    fun powerPresetsAreSortedAndPositive() {
        val w = EirpPresets.list.map { it.second }
        assertTrue(w.all { it > 0 } && w == w.sorted() && w.toSet().size == w.size)
    }
}
