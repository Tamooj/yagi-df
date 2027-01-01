package yagidf.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A fake of the preferences files that, like Android's, refuses to read a value as a different type than it was saved. */
class StrictMemoryProvider(initial: Map<String, Map<String, Any>> = emptyMap()) : StoreProvider {
    private val files = HashMap<String, HashMap<String, Any>>().also { m -> initial.forEach { (f, kv) -> m[f] = HashMap(kv) } }

    /** What would be on disk: used to simulate closing and reopening the app. */
    fun dump(): Map<String, Map<String, Any>> = files.mapValues { HashMap(it.value) }

    override fun open(file: String): KeyValueStore {
        val kv = files.getOrPut(file) { HashMap() }
        @Suppress("UNCHECKED_CAST")
        fun <T : Any> get(key: String, default: T, cls: Class<T>): T {
            val v = kv[key] ?: return default
            if (!cls.isInstance(v)) throw ClassCastException("$file/$key holds ${v.javaClass.simpleName}, read as ${cls.simpleName}")
            return v as T
        }
        return object : KeyValueStore {
            override fun getString(key: String, default: String) = get(key, default, String::class.java)
            override fun getInt(key: String, default: Int) = get(key, default, Int::class.javaObjectType)
            override fun getBoolean(key: String, default: Boolean) = get(key, default, Boolean::class.javaObjectType)
            override fun getFloat(key: String, default: Float) = get(key, default, Float::class.javaObjectType)
            override fun putString(key: String, value: String) { kv[key] = value }
            override fun putInt(key: String, value: Int) { kv[key] = value }
            override fun putBoolean(key: String, value: Boolean) { kv[key] = value }
            override fun putFloat(key: String, value: Float) { kv[key] = value }
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun Pref<*>.anyGet(p: StoreProvider): Any = (this as Pref<Any>).get(p)
@Suppress("UNCHECKED_CAST")
private fun Pref<*>.anySet(p: StoreProvider, v: Any) = (this as Pref<Any>).set(p, v)

class PrefsTest {
    @Test fun thereAreDeclaredPrefs() {
        assertTrue(Prefs.all.size >= 15, "registry has only ${Prefs.all.size}")
    }

    @Test fun nothingSavedGivesTheDefault() {
        val p = StrictMemoryProvider()
        for (pref in Prefs.all) assertEquals(pref.default, pref.anyGet(p), "default of $pref")
    }

    @Test fun everySampleDiffersFromItsDefault() {
        // Otherwise the round-trip test below would pass even if the value were never saved.
        for (pref in Prefs.all) assertNotEquals(pref.default, pref.sample, "sample of $pref equals its default")
    }

    @Test fun everyPrefRoundTripsItsSample() {
        for (pref in Prefs.all) {
            val p = StrictMemoryProvider()
            pref.anySet(p, pref.sample)
            assertEquals(pref.sample, pref.anyGet(p), "$pref did not read back what was written")
        }
    }

    @Test fun keysAreUnique() {
        val names = Prefs.all.map { "${it.file}/${it.key}" }
        assertEquals(names.toSet().size, names.size, "duplicate pref key in $names")
    }

    @Test fun savingOneValueDoesNotDisturbTheOthers() {
        val p = StrictMemoryProvider()
        for (pref in Prefs.all) pref.anySet(p, pref.sample)
        for (pref in Prefs.all) assertEquals(pref.sample, pref.anyGet(p), "$pref was overwritten by another value")
    }

    @Test fun valuesSurviveClosingAndReopeningTheApp() {
        val before = StrictMemoryProvider()
        for (pref in Prefs.all) pref.anySet(before, pref.sample)
        val after = StrictMemoryProvider(before.dump())           // a new process reading the saved files
        for (pref in Prefs.all) assertEquals(pref.sample, pref.anyGet(after), "$pref lost across a restart")
    }

    @Test fun laterWritesReplaceEarlierOnes() {
        val p = StrictMemoryProvider()
        for (pref in Prefs.all) { pref.anySet(p, pref.default); pref.anySet(p, pref.sample); pref.anySet(p, pref.default) }
        for (pref in Prefs.all) assertEquals(pref.default, pref.anyGet(p), "$pref did not take a later write")
    }

    @Test fun theFakeRefusesAWrongTypeLikeAndroidDoes() {
        val p = StrictMemoryProvider()
        p.open("t").putInt("k", 3)
        assertFailsWith<ClassCastException> { p.open("t").getString("k", "") }
    }

    /**
     * Persistence must go through [Prefs] so that every value is covered above. The only app file allowed to touch
     * SharedPreferences is the one that wraps it.
     */
    @Test fun appCodeDoesNotSaveThingsBehindThePrefsRegistry() {
        val root = listOf(File("../app/src/main/kotlin"), File("app/src/main/kotlin")).firstOrNull { it.isDirectory } ?: return
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "AndroidPrefs.kt" }
            .filter { f -> f.readLines().any { it.contains("getSharedPreferences") || it.contains("PreferenceManager") } }
            .map { it.name }.toList()
        assertTrue(offenders.isEmpty(), "These files save settings directly; declare the value in Prefs instead: $offenders")
    }
}
