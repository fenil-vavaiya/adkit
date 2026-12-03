package com.roviora.adkit.rules

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.concurrent.ConcurrentHashMap

/** Tiny persistence seam so the rules engine runs on SharedPreferences in production and in memory in the Simulator. */
internal interface KeyValueStore {
    fun getLong(key: String, default: Long = 0L): Long
    fun putLong(key: String, value: Long)
    fun remove(key: String)
    fun removeAll(prefix: String)
}

/** SharedPreferences-backed; writes use apply() (async, never blocks the main thread on disk). */
internal class PrefsStore(context: Context, name: String) : KeyValueStore {
    private val app = context.applicationContext

    // Lazy: opened on first use, which the engine makes happen on IO at start (CLAUDE.md rule 10).
    private val prefs: SharedPreferences by lazy { app.getSharedPreferences(name, Context.MODE_PRIVATE) }

    /** Background thread: load the file so later main-thread reads are in memory. */
    fun warm() {
        prefs.all
    }

    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun putLong(key: String, value: Long) = prefs.edit { putLong(key, value) }
    override fun remove(key: String) = prefs.edit { remove(key) }
    override fun removeAll(prefix: String) {
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }
        prefs.edit { keys.forEach { remove(it) } }
    }
}

internal class MemoryStore : KeyValueStore {
    private val map = ConcurrentHashMap<String, Long>()
    override fun getLong(key: String, default: Long): Long = map[key] ?: default
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
    override fun removeAll(prefix: String) { map.keys.removeAll { it.startsWith(prefix) } }
}
