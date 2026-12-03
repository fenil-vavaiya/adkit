package com.roviora.adkit.config

import android.content.Context
import androidx.core.content.edit

/** Persists the last accepted remote payload (already validated) and the local override. */
internal class LastGoodStore(context: Context) {
    private val app = context.applicationContext

    // Lazy: only ever read/written from Dispatchers.IO (ConfigManager).
    private val prefs by lazy { app.getSharedPreferences("adkit_config", Context.MODE_PRIVATE) }

    var lastGoodRemote: String?
        get() = prefs.getString(KEY_REMOTE, null)
        set(value) = prefs.edit { if (value == null) remove(KEY_REMOTE) else putString(KEY_REMOTE, value) }

    var lastFetchMillis: Long
        get() = prefs.getLong(KEY_FETCH_MS, 0L)
        set(value) = prefs.edit { putLong(KEY_FETCH_MS, value) }

    var localOverride: String?
        get() = prefs.getString(KEY_OVERRIDE, null)
        set(value) = prefs.edit { if (value == null) remove(KEY_OVERRIDE) else putString(KEY_OVERRIDE, value) }

    private companion object {
        const val KEY_REMOTE = "last_good_remote"
        const val KEY_FETCH_MS = "last_fetch_ms"
        const val KEY_OVERRIDE = "local_override"
    }
}
