package com.roviora.adkit.analytics

import android.content.Context
import android.os.Bundle
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.roviora.adkit.config.AnalyticsLevel
import com.roviora.adkit.util.Logger

internal object AdKitEvents {
    const val REQUEST = "adkit_request"
    const val LOADED = "adkit_loaded"
    const val FAILED = "adkit_failed"
    const val SHOW = "adkit_show"
    const val CLICK = "adkit_click"
    const val SKIP = "adkit_skip"
    const val CONFIG_ERROR = "adkit_config_error"
}

/** Firebase Analytics, optional at runtime (no FirebaseApp → no-op). Names ≤ 40 chars, values ≤ 100. */
internal class AdKitAnalytics(context: Context, private val level: () -> AnalyticsLevel) {
    private val fa: FirebaseAnalytics? = try {
        if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseAnalytics.getInstance(context.applicationContext) else null
    } catch (t: Throwable) {
        Logger.w("Firebase Analytics unavailable: ${t.javaClass.simpleName}")
        null
    }

    fun basic(name: String, vararg params: Pair<String, Any?>) = log(name, AnalyticsLevel.BASIC, params)
    fun verbose(name: String, vararg params: Pair<String, Any?>) = log(name, AnalyticsLevel.VERBOSE, params)

    private fun log(name: String, min: AnalyticsLevel, params: Array<out Pair<String, Any?>>) {
        val current = level()
        if (current == AnalyticsLevel.OFF || current.ordinal < min.ordinal) return
        val target = fa ?: return
        try {
            val bundle = Bundle()
            params.forEach { (k, v) ->
                when (v) {
                    null -> Unit
                    is Int -> bundle.putLong(k, v.toLong())
                    is Long -> bundle.putLong(k, v)
                    is Double -> bundle.putDouble(k, v)
                    else -> bundle.putString(k, v.toString().take(100))
                }
            }
            target.logEvent(name, bundle)
        } catch (t: Throwable) {
            Logger.w("analytics $name failed", t)
        }
    }
}
