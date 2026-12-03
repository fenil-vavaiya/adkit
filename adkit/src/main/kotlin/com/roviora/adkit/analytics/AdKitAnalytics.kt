package com.roviora.adkit.analytics

import android.content.Context
import android.os.Bundle
import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics
import com.roviora.adkit.AdFormat
import com.roviora.adkit.AdKitEvent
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
    /** Firebase's standard ad revenue event (FirebaseAnalytics.Event.AD_IMPRESSION). */
    const val AD_IMPRESSION = "ad_impression"
    const val AD_PLATFORM = "AdMob"
}

/**
 * Firebase Analytics per CONFIG.md §6, gated by `analytics.level`. Optional at runtime: without a
 * FirebaseApp every call is a no-op (the event is still logged to logcat when logging is on).
 * Names ≤ 40 chars, string values ≤ 100, ≤ 25 params.
 */
internal class AdKitAnalytics(context: Context, private val level: () -> AnalyticsLevel) {
    private val fa: FirebaseAnalytics? = try {
        if (FirebaseApp.getApps(context).isNotEmpty()) FirebaseAnalytics.getInstance(context.applicationContext) else null
    } catch (t: Throwable) {
        Logger.w("Firebase Analytics unavailable: ${t.javaClass.simpleName}")
        null
    }

    val available: Boolean get() = fa != null

    /** Maps AdKit's own events to analytics events. Called for every event the engine emits. */
    fun track(event: AdKitEvent) {
        when (event) {
            is AdKitEvent.LoadStarted -> verbose(AdKitEvents.REQUEST, "unit" to event.unit, "format" to event.format.key, "attempt" to event.attempt)
            is AdKitEvent.Loaded -> verbose(
                AdKitEvents.LOADED, "unit" to event.unit, "format" to event.format.key,
                "waterfall_index" to event.waterfallIndex, "latency_ms" to event.latencyMs,
            )
            is AdKitEvent.LoadFailed -> verbose(
                AdKitEvents.FAILED, "unit" to event.unit, "format" to event.format.key,
                "error_code" to event.error.errorCode(), "attempt" to event.attempt,
            )
            is AdKitEvent.Shown -> basic(AdKitEvents.SHOW, "placement" to event.placement, "format" to event.format.key, "unit" to event.unit)
            is AdKitEvent.Clicked -> basic(AdKitEvents.CLICK, "placement" to event.placement, "format" to event.format.key)
            is AdKitEvent.Skipped -> basic(AdKitEvents.SKIP, "placement" to event.placement, "reason" to event.reason.name)
            is AdKitEvent.ConfigError -> basic(AdKitEvents.CONFIG_ERROR, "reason" to event.reason)
            is AdKitEvent.Paid -> basic(
                AdKitEvents.AD_IMPRESSION,
                FirebaseAnalytics.Param.AD_PLATFORM to AdKitEvents.AD_PLATFORM,
                FirebaseAnalytics.Param.AD_SOURCE to (event.adSource ?: AdKitEvents.AD_PLATFORM),
                FirebaseAnalytics.Param.AD_FORMAT to event.format.key,
                FirebaseAnalytics.Param.AD_UNIT_NAME to (event.unit ?: event.placement),
                FirebaseAnalytics.Param.VALUE to event.valueMicros / 1_000_000.0,
                FirebaseAnalytics.Param.CURRENCY to event.currencyCode,
            )
            else -> Unit
        }
    }

    private fun basic(name: String, vararg params: Pair<String, Any?>) = log(name, AnalyticsLevel.BASIC, params)
    private fun verbose(name: String, vararg params: Pair<String, Any?>) = log(name, AnalyticsLevel.VERBOSE, params)

    private fun log(name: String, min: AnalyticsLevel, params: Array<out Pair<String, Any?>>) {
        val current = level()
        if (current == AnalyticsLevel.OFF || current.ordinal < min.ordinal) return
        try {
            val bundle = Bundle()
            params.take(MAX_PARAMS).forEach { (k, v) ->
                when (v) {
                    null -> Unit
                    is Int -> bundle.putLong(k, v.toLong())
                    is Long -> bundle.putLong(k, v)
                    is Double -> bundle.putDouble(k, v)
                    else -> bundle.putString(k, v.toString().take(100))
                }
            }
            Logger.d("analytics ${if (fa == null) "(no Firebase) " else ""}$name ${bundle.keySet().associateWith { bundle.get(it) }}")
            fa?.logEvent(name.take(40), bundle)
        } catch (t: Throwable) {
            Logger.w("analytics $name failed", t)
        }
    }

    private fun String.errorCode(): String = substringAfter("] ").substringBefore(':').take(40)

    companion object {
        private const val MAX_PARAMS = 25

        /** Builds the revenue event from the SDK's paid callback. */
        fun paidEvent(placement: String, format: AdFormat, unit: String?, ad: Ad?, value: AdValue): AdKitEvent.Paid =
            AdKitEvent.Paid(
                placement = placement,
                format = format,
                unit = unit,
                valueMicros = value.valueMicros,
                currencyCode = value.currencyCode,
                precision = value.precisionType.name,
                adSource = try { ad?.getResponseInfo()?.loadedAdSourceResponseInfo?.name?.ifBlank { null } } catch (_: Throwable) { null },
            )
    }
}
