package com.roviora.adkit.config

import com.roviora.adkit.AdFormat
import org.json.JSONArray
import org.json.JSONObject

/** Highest config `schema` this library version understands. Higher schemas still apply known keys. */
internal const val SUPPORTED_SCHEMA = 1

internal enum class PreloadMode(val key: String) { EAGER("eager"), LAZY("lazy"), OFF("off") }
internal enum class CounterReset(val key: String) { NEVER("never"), SESSION("session"), DAILY("daily"), AFTER_SHOW("after_show") }
internal enum class AnalyticsLevel(val key: String) { OFF("off"), BASIC("basic"), VERBOSE("verbose") }
internal enum class BannerSize(val key: String) { ADAPTIVE_ANCHORED("adaptive_anchored"), BANNER_320X50("banner_320x50"), MEDIUM_RECTANGLE("medium_rectangle") }
internal enum class Collapsible(val key: String) { OFF("off"), TOP("top"), BOTTOM("bottom") }

internal data class NewUserConfig(val graceSessions: Int = 1, val graceMinutes: Int = 0)

internal data class FullscreenConfig(
    val cooldownSec: Int = 45,
    val maxPerSession: Int = 6,
    val maxPerDay: Int = 20,
    val loadingOverlayMs: Int = 0,
)

internal data class RetryConfig(val baseDelayMs: Long = 2_000, val maxDelayMs: Long = 64_000, val maxAttempts: Int = 6)

internal data class AppOpenConfig(
    val enabled: Boolean = false,
    val unit: String? = null,
    val onColdStart: Boolean = true,
    val coldStartTimeoutMs: Long = 3_500,
    val onResume: Boolean = true,
    val minBackgroundSec: Int = 30,
    val cooldownSec: Int = 60,
    val skipAfterFullscreenSec: Int = 30,
    val excludedScreens: List<String> = emptyList(),
)

internal data class PlacementConfig(
    val name: String,
    val enabled: Boolean = false,
    val format: AdFormat? = null,
    val unit: String? = null,
    val preload: PreloadMode = PreloadMode.LAZY,
    val extras: JSONObject = JSONObject(),
    // interstitial / rewarded interstitial
    val startAfter: Int = 0,
    val showEvery: Int = 1,
    val reset: CounterReset = CounterReset.SESSION,
    val cooldownSec: Int = 0,
    val loadTimeoutMs: Long = 0,
    // rewarded
    val rewardIfUnavailable: Boolean = true,
    // banner
    val size: BannerSize = BannerSize.ADAPTIVE_ANCHORED,
    val collapsible: Collapsible = Collapsible.OFF,
    val reserveSpace: Boolean = true,
    // native
    /** small · medium · a name from AdKitOptions.nativeLayouts; null = the template the code passes. */
    val template: String? = null,
    val poolSize: Int = 1,
)

/** The fully resolved, typed config. Built only from validated JSON. */
internal data class AdKitConfig(
    val schema: Int = SUPPORTED_SCHEMA,
    val adsEnabled: Boolean = true,
    val testMode: Boolean = false,
    val debugPanel: Boolean = false,
    val minAppVersionCode: Long = 0,
    val disabledAppVersionCodes: List<Long> = emptyList(),
    val sessionTimeoutMin: Int = 30,
    val newUser: NewUserConfig = NewUserConfig(),
    val formats: Map<AdFormat, Boolean> = AdFormat.entries.associateWith { true },
    val fullscreen: FullscreenConfig = FullscreenConfig(),
    val retry: RetryConfig = RetryConfig(),
    val analyticsLevel: AnalyticsLevel = AnalyticsLevel.BASIC,
    val units: Map<String, List<String>> = emptyMap(),
    val appOpen: AppOpenConfig = AppOpenConfig(),
    val placements: Map<String, PlacementConfig> = emptyMap(),
) {
    fun formatEnabled(format: AdFormat): Boolean = formats[format] ?: true

    fun isVersionAllowed(versionCode: Long): Boolean =
        versionCode >= minAppVersionCode && versionCode !in disabledAppVersionCodes

    fun toJson(): JSONObject = JSONObject().apply {
        put("schema", schema)
        put("ads_enabled", adsEnabled)
        put("test_mode", testMode)
        put("debug_panel", debugPanel)
        put("min_app_version_code", minAppVersionCode)
        put("disabled_app_version_codes", JSONArray(disabledAppVersionCodes))
        put("session_timeout_min", sessionTimeoutMin)
        put("new_user", JSONObject().put("grace_sessions", newUser.graceSessions).put("grace_minutes", newUser.graceMinutes))
        put("formats", JSONObject().apply { AdFormat.entries.forEach { put(it.key, formatEnabled(it)) } })
        put("fullscreen", JSONObject()
            .put("cooldown_sec", fullscreen.cooldownSec)
            .put("max_per_session", fullscreen.maxPerSession)
            .put("max_per_day", fullscreen.maxPerDay)
            .put("loading_overlay_ms", fullscreen.loadingOverlayMs))
        put("retry", JSONObject()
            .put("base_delay_ms", retry.baseDelayMs)
            .put("max_delay_ms", retry.maxDelayMs)
            .put("max_attempts", retry.maxAttempts))
        put("analytics", JSONObject().put("level", analyticsLevel.key))
        put("units", JSONObject().apply { units.forEach { (k, v) -> put(k, JSONArray(v)) } })
        put("app_open", JSONObject().apply {
            put("enabled", appOpen.enabled)
            put("unit", appOpen.unit ?: "")
            put("on_cold_start", appOpen.onColdStart)
            put("cold_start_timeout_ms", appOpen.coldStartTimeoutMs)
            put("on_resume", appOpen.onResume)
            put("min_background_sec", appOpen.minBackgroundSec)
            put("cooldown_sec", appOpen.cooldownSec)
            put("skip_after_fullscreen_sec", appOpen.skipAfterFullscreenSec)
            put("excluded_screens", JSONArray(appOpen.excludedScreens))
        })
        put("placements", JSONObject().apply { placements.forEach { (k, p) -> put(k, p.toJson()) } })
    }

    companion object {
        val LIBRARY_DEFAULTS = AdKitConfig()

        /** Builds the typed config from a merged, already-validated JSON tree. */
        fun fromJson(json: JSONObject): AdKitConfig {
            val d = LIBRARY_DEFAULTS
            val newUser = json.optJSONObject("new_user")
            val formats = json.optJSONObject("formats")
            val fs = json.optJSONObject("fullscreen")
            val retry = json.optJSONObject("retry")
            return AdKitConfig(
                schema = json.optInt("schema", d.schema),
                adsEnabled = json.optBoolean("ads_enabled", d.adsEnabled),
                testMode = json.optBoolean("test_mode", d.testMode),
                debugPanel = json.optBoolean("debug_panel", d.debugPanel),
                minAppVersionCode = json.optLong("min_app_version_code", d.minAppVersionCode),
                disabledAppVersionCodes = json.optJSONArray("disabled_app_version_codes").longs(),
                sessionTimeoutMin = json.optInt("session_timeout_min", d.sessionTimeoutMin),
                newUser = NewUserConfig(
                    graceSessions = newUser?.optInt("grace_sessions", d.newUser.graceSessions) ?: d.newUser.graceSessions,
                    graceMinutes = newUser?.optInt("grace_minutes", d.newUser.graceMinutes) ?: d.newUser.graceMinutes,
                ),
                formats = AdFormat.entries.associateWith { formats?.optBoolean(it.key, true) ?: true },
                fullscreen = FullscreenConfig(
                    cooldownSec = fs?.optInt("cooldown_sec", d.fullscreen.cooldownSec) ?: d.fullscreen.cooldownSec,
                    maxPerSession = fs?.optInt("max_per_session", d.fullscreen.maxPerSession) ?: d.fullscreen.maxPerSession,
                    maxPerDay = fs?.optInt("max_per_day", d.fullscreen.maxPerDay) ?: d.fullscreen.maxPerDay,
                    loadingOverlayMs = fs?.optInt("loading_overlay_ms", d.fullscreen.loadingOverlayMs) ?: d.fullscreen.loadingOverlayMs,
                ),
                retry = RetryConfig(
                    baseDelayMs = retry?.optLong("base_delay_ms", d.retry.baseDelayMs) ?: d.retry.baseDelayMs,
                    maxDelayMs = retry?.optLong("max_delay_ms", d.retry.maxDelayMs) ?: d.retry.maxDelayMs,
                    maxAttempts = retry?.optInt("max_attempts", d.retry.maxAttempts) ?: d.retry.maxAttempts,
                ),
                analyticsLevel = json.optJSONObject("analytics")?.optString("level")
                    ?.let { k -> AnalyticsLevel.entries.firstOrNull { it.key == k } } ?: d.analyticsLevel,
                units = json.optJSONObject("units")?.let { u -> u.keys().asSequence().associateWith { u.optJSONArray(it).strings() } }
                    ?: emptyMap(),
                appOpen = parseAppOpen(json.optJSONObject("app_open")),
                placements = json.optJSONObject("placements")?.let { p ->
                    p.keys().asSequence().mapNotNull { name -> p.optJSONObject(name)?.let { name to parsePlacement(name, it) } }.toMap()
                } ?: emptyMap(),
            )
        }

        private fun parseAppOpen(o: JSONObject?): AppOpenConfig {
            val d = AppOpenConfig()
            if (o == null) return d
            return AppOpenConfig(
                enabled = o.optBoolean("enabled", d.enabled),
                unit = o.optString("unit").ifBlank { null },
                onColdStart = o.optBoolean("on_cold_start", d.onColdStart),
                coldStartTimeoutMs = o.optLong("cold_start_timeout_ms", d.coldStartTimeoutMs),
                onResume = o.optBoolean("on_resume", d.onResume),
                minBackgroundSec = o.optInt("min_background_sec", d.minBackgroundSec),
                cooldownSec = o.optInt("cooldown_sec", d.cooldownSec),
                skipAfterFullscreenSec = o.optInt("skip_after_fullscreen_sec", d.skipAfterFullscreenSec),
                excludedScreens = o.optJSONArray("excluded_screens").strings(),
            )
        }

        private fun parsePlacement(name: String, o: JSONObject): PlacementConfig {
            val d = PlacementConfig(name)
            return PlacementConfig(
                name = name,
                enabled = o.optBoolean("enabled", d.enabled),
                format = AdFormat.fromKey(o.optString("format")),
                unit = o.optString("unit").ifBlank { null },
                preload = PreloadMode.entries.firstOrNull { it.key == o.optString("preload") } ?: d.preload,
                extras = o.optJSONObject("extras") ?: JSONObject(),
                startAfter = o.optInt("start_after", d.startAfter),
                showEvery = o.optInt("show_every", d.showEvery),
                reset = CounterReset.entries.firstOrNull { it.key == o.optString("reset") } ?: d.reset,
                cooldownSec = o.optInt("cooldown_sec", d.cooldownSec),
                loadTimeoutMs = o.optLong("load_timeout_ms", d.loadTimeoutMs),
                rewardIfUnavailable = o.optBoolean("reward_if_unavailable", d.rewardIfUnavailable),
                size = BannerSize.entries.firstOrNull { it.key == o.optString("size") } ?: d.size,
                collapsible = Collapsible.entries.firstOrNull { it.key == o.optString("collapsible") } ?: d.collapsible,
                reserveSpace = o.optBoolean("reserve_space", d.reserveSpace),
                template = o.optString("template").ifBlank { null } ?: d.template,
                poolSize = o.optInt("pool_size", d.poolSize),
            )
        }
    }
}

internal fun PlacementConfig.toJson(): JSONObject = JSONObject().apply {
    put("enabled", enabled)
    put("format", format?.key ?: "")
    put("unit", unit ?: "")
    put("preload", preload.key)
    put("extras", extras)
    when (format) {
        AdFormat.INTERSTITIAL, AdFormat.REWARDED_INTERSTITIAL -> {
            put("start_after", startAfter)
            put("show_every", showEvery)
            put("reset", reset.key)
            put("cooldown_sec", cooldownSec)
            put("load_timeout_ms", loadTimeoutMs)
        }
        AdFormat.REWARDED -> {
            put("reward_if_unavailable", rewardIfUnavailable)
            put("load_timeout_ms", loadTimeoutMs)
        }
        AdFormat.BANNER -> {
            put("size", size.key)
            put("collapsible", collapsible.key)
            put("reserve_space", reserveSpace)
        }
        AdFormat.NATIVE -> {
            template?.let { put("template", it) }
            put("pool_size", poolSize)
        }
        AdFormat.APP_OPEN, null -> Unit
    }
}

private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).ifBlank { null } }

private fun JSONArray?.longs(): List<Long> =
    if (this == null) emptyList() else (0 until length()).map { optLong(it) }
