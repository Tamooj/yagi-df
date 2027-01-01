package io.github.tamooj.yagidf

import android.content.Context
import android.content.SharedPreferences
import yagidf.core.KeyValueStore
import yagidf.core.StoreProvider

/**
 * The only place that touches SharedPreferences. Everything the app remembers is declared in core's Prefs and read
 * and written through it, so the PC test suite covers every saved value. A test fails if other files call
 * getSharedPreferences directly.
 */
private class AndroidStore(private val sp: SharedPreferences) : KeyValueStore {
    override fun getString(key: String, default: String) = sp.getString(key, default) ?: default
    override fun getInt(key: String, default: Int) = sp.getInt(key, default)
    override fun getBoolean(key: String, default: Boolean) = sp.getBoolean(key, default)
    override fun getFloat(key: String, default: Float) = sp.getFloat(key, default)
    override fun putString(key: String, value: String) = sp.edit().putString(key, value).apply()
    override fun putInt(key: String, value: Int) = sp.edit().putInt(key, value).apply()
    override fun putBoolean(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
    override fun putFloat(key: String, value: Float) = sp.edit().putFloat(key, value).apply()
}

/** The app's preference files, for use with Prefs.X.get(ctx.prefs()) and Prefs.X.set(ctx.prefs(), value). */
fun Context.prefs(): StoreProvider {
    val app = applicationContext
    return StoreProvider { file -> AndroidStore(app.getSharedPreferences(file, Context.MODE_PRIVATE)) }
}
