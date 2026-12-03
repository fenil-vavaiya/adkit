package com.roviora.adkit.util

import android.util.Log

/** AdKit's only logger. Silent unless `AdKitOptions.logging` is true. Never throws. */
internal object Logger {
    private const val TAG = "AdKit"

    @Volatile
    var enabled: Boolean = false

    fun d(message: String) {
        if (enabled) runCatching { Log.d(TAG, message) }
    }

    fun i(message: String) {
        if (enabled) runCatching { Log.i(TAG, message) }
    }

    fun w(message: String, t: Throwable? = null) {
        if (enabled) runCatching { Log.w(TAG, message, t) }
    }

    /** Errors are always logged: they mean AdKit swallowed something the developer should see. */
    fun e(message: String, t: Throwable? = null) {
        runCatching { Log.e(TAG, message, t) }
    }
}

/** Runs [block], logging and swallowing anything it throws. Returns null on failure. */
internal inline fun <T> guard(what: String, block: () -> T): T? = try {
    block()
} catch (t: Throwable) {
    Logger.e("$what failed", t)
    null
}
