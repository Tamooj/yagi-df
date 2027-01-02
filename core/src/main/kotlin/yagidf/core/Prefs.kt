package yagidf.core

/** A small key-value store, shaped like Android's SharedPreferences so the app can wrap it and tests can fake it. */
interface KeyValueStore {
    fun getString(key: String, default: String): String
    fun getInt(key: String, default: Int): Int
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getFloat(key: String, default: Float): Float
    fun putString(key: String, value: String)
    fun putInt(key: String, value: Int)
    fun putBoolean(key: String, value: Boolean)
    fun putFloat(key: String, value: Float)
}

/** Opens the named store (an Android preferences file). */
fun interface StoreProvider { fun open(file: String): KeyValueStore }

/**
 * One persisted value. Every value the app remembers between runs is declared in [Prefs] and nowhere else, so the
 * test suite can write a sample of each one, read it back, and catch a value that does not survive.
 *
 * [sample] must differ from [default], or the round-trip test would pass even if nothing were saved.
 */
class Pref<T : Any> internal constructor(
    val file: String,
    val key: String,
    val default: T,
    val sample: T,
    private val read: (KeyValueStore, String, T) -> T,
    private val write: (KeyValueStore, String, T) -> Unit,
) {
    fun get(p: StoreProvider): T = read(p.open(file), key, default)
    fun set(p: StoreProvider, value: T) = write(p.open(file), key, value)
    override fun toString() = "$file/$key"
}

/**
 * Everything the app persists. To remember a new value: add it here (with a sample), read and write it through
 * its [Pref], and the tests in PrefsTest will cover it automatically.
 */
object Prefs {
    private val registry = ArrayList<Pref<*>>()

    /** All declared values. */
    val all: List<Pref<*>> get() = registry

    private fun <T : Any> reg(p: Pref<T>): Pref<T> { registry += p; return p }
    private fun string(file: String, key: String, default: String, sample: String) =
        reg(Pref(file, key, default, sample, { s, k, d -> s.getString(k, d) }, { s, k, v -> s.putString(k, v) }))
    private fun int(file: String, key: String, default: Int, sample: Int) =
        reg(Pref(file, key, default, sample, { s, k, d -> s.getInt(k, d) }, { s, k, v -> s.putInt(k, v) }))
    private fun bool(file: String, key: String, default: Boolean, sample: Boolean) =
        reg(Pref(file, key, default, sample, { s, k, d -> s.getBoolean(k, d) }, { s, k, v -> s.putBoolean(k, v) }))
    private fun float(file: String, key: String, default: Float, sample: Float) =
        reg(Pref(file, key, default, sample, { s, k, d -> s.getFloat(k, d) }, { s, k, v -> s.putFloat(k, v) }))

    private const val SETTINGS = "settings"

    // App look and sound.
    val THEME = int(SETTINGS, "theme", 0, 2)
    val SOUND = bool(SETTINGS, "sound", true, false)
    val VOLUME = int(SETTINGS, "volume", 2, 4)
    val BOOM_UP = bool(SETTINGS, "boomUp", true, false)
    val TONE_AUTO = bool(SETTINGS, "toneAuto", true, false)
    val SHOW_TRUE = bool(SETTINGS, "showTrue", true, false)

    // Capture setup. Text fields are stored as typed and parsed where they are used.
    val FREQ = string(SETTINGS, "freq", "462.5875", "433.925")
    val SECONDS = string(SETTINGS, "seconds", "60", "120")
    val PAD = string(SETTINGS, "pad", "0", "40")
    val WIDTH = string(SETTINGS, "width", "65", "80")
    val KEEP = string(SETTINGS, "keep", "20", "7")
    val RBW = string(SETTINGS, "rbw", "30", "100")

    // Antenna, until it moves into a profile record. Gain in dBi; the label is free text.
    val GAIN = string(SETTINGS, "gain", "6", "9")
    val ANTENNA = string(SETTINGS, "antenna", "Homemade Yagi", "PVC Yagi mk2")

    // Contacts: how many have been made (for the default name) and which one is active.
    val CONTACT_COUNTER = int("contacts", "counter", 0, 11)
    val ACTIVE_CONTACT = string("contacts", "active", "", "c0011")

    // Tone range carried between sessions.
    val TONE_FLOOR = string(SETTINGS, "toneFloor", "", "-103.6")
    val TONE_TOP = string(SETTINGS, "toneTop", "", "-88.9")

    // Phone twist on the boom, degrees.
    val MOUNT_OFFSET = float("mount", "offset", 0f, 12.5f)

    // Development data stream (removed with the devlog module).
    val DEVSTREAM_HOST = string("devstream", "host", "", "pc.example")
    val DEVSTREAM_ON = bool("devstream", "on", false, true)
}
