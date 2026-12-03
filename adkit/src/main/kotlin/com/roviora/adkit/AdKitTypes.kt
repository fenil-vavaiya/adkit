package com.roviora.adkit

/** Ad formats AdKit serves. [key] is the value used in the config JSON. */
public enum class AdFormat(public val key: String) {
    APP_OPEN("app_open"),
    INTERSTITIAL("interstitial"),
    REWARDED("rewarded"),
    REWARDED_INTERSTITIAL("rewarded_interstitial"),
    BANNER("banner"),
    NATIVE("native");

    public val isFullScreen: Boolean
        get() = this == APP_OPEN || this == INTERSTITIAL || this == REWARDED || this == REWARDED_INTERSTITIAL

    public companion object {
        public fun fromKey(key: String?): AdFormat? = entries.firstOrNull { it.key == key }
    }
}

/** Why a placement trigger did not show an ad (CONFIG.md §4). */
public enum class SkipReason {
    CONSENT, DISABLED, PREMIUM, GRACE, COUNTER, COOLDOWN, CAP, BUSY, NOT_READY
}

/** Built-in native ad layouts. */
public enum class NativeTemplate { SMALL, MEDIUM }

/** Where a resolved config value came from, lowest priority first. */
public enum class ConfigSource {
    LIBRARY_DEFAULT, APP_DEFAULT, REMOTE_CACHED, REMOTE, LOCAL_OVERRIDE
}

/** Things AdKit did, for the host's own analytics or UI. Collect from [AdKit.events]. */
public sealed class AdKitEvent {
    public data class ConfigApplied(val source: ConfigSource) : AdKitEvent()
    public data class ConfigError(val reason: String) : AdKitEvent()
    public data class ConsentUpdated(val canRequestAds: Boolean, val privacyOptionsRequired: Boolean) : AdKitEvent()
    public data class SdkInitialized(val adapters: Map<String, String>) : AdKitEvent()
    public data class LoadStarted(val unit: String, val format: AdFormat, val attempt: Int) : AdKitEvent()
    /** [waterfallIndex] = position of the ad unit ID that filled (0 = highest floor). */
    public data class Loaded(val unit: String, val format: AdFormat, val waterfallIndex: Int, val latencyMs: Long) : AdKitEvent()
    public data class LoadFailed(val unit: String, val format: AdFormat, val error: String, val attempt: Int, val retryInMs: Long?) : AdKitEvent()
    public data class Expired(val unit: String, val format: AdFormat) : AdKitEvent()
    public data class Skipped(val placement: String, val format: AdFormat?, val reason: SkipReason) : AdKitEvent()
    /** A full-screen ad appeared. [unit] = the unit key it came from. */
    public data class Shown(val placement: String, val format: AdFormat, val unit: String? = null) : AdKitEvent()
    /** The SDK recorded an impression (any format, banners and natives included). */
    public data class Impression(val placement: String, val format: AdFormat) : AdKitEvent()
    /**
     * Impression-level revenue from the SDK's paid event. [valueMicros] / 1 000 000 = value in
     * [currencyCode]. [adSource] = the ad network that served it (e.g. "AdMob Network",
     * "Meta Audience Network"), when the SDK reports it. Test ads report 0.
     */
    public data class Paid(
        val placement: String,
        val format: AdFormat,
        val unit: String?,
        val valueMicros: Long,
        val currencyCode: String,
        val precision: String,
        val adSource: String?,
    ) : AdKitEvent()
    public data class ShowFailed(val placement: String, val format: AdFormat, val error: String) : AdKitEvent()
    public data class Clicked(val placement: String, val format: AdFormat) : AdKitEvent()
    public data class Dismissed(val placement: String, val format: AdFormat) : AdKitEvent()
    /** The user earned the reward — or [granted] = true when no ad could show and `reward_if_unavailable` applied. */
    public data class Rewarded(val placement: String, val granted: Boolean = false) : AdKitEvent()
    public data class PremiumChanged(val premium: Boolean) : AdKitEvent()
}

/**
 * Marks AdKit APIs meant for the demo harness and debug tooling (config inspection, local
 * overrides, the rules simulator). They may change in any minor version.
 */
@RequiresOptIn(
    message = "AdKit debug/harness API: may change without a major version bump.",
    level = RequiresOptIn.Level.WARNING,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
public annotation class AdKitDebugApi

/** UMP debug geography, applied only in debuggable hosts. */
@AdKitDebugApi
public enum class ConsentDebugGeography { DISABLED, EEA, NOT_EEA, REGULATED_US_STATE, OTHER }

/** One resolved config value and the layer it came from. [path] is dotted, e.g. `placements.pdf_saved.show_every`. */
@AdKitDebugApi
public data class ConfigEntry(val path: String, val value: String, val source: ConfigSource)

/** Snapshot of the effective config, for the harness and the debug panel. */
@AdKitDebugApi
public data class AdKitConfigInfo(
    val entries: List<ConfigEntry>,
    val json: String,
    val placements: Map<String, AdFormat?>,
    val firebaseAvailable: Boolean,
    val lastFetchMillis: Long,
    val lastFetchStatus: String,
    val lastError: String?,
    val hasLocalOverride: Boolean,
    val localOverrideJson: String?,
)

/** Result of [AdKit.setLocalOverride]. */
@AdKitDebugApi
public sealed class OverrideResult {
    public data class Applied(val warnings: List<String>) : OverrideResult()
    public data class Rejected(val reason: String) : OverrideResult()
}

/** Consent + SDK status, for the harness. */
@AdKitDebugApi
public data class AdKitConsentInfo(
    val canRequestAds: Boolean,
    val privacyOptionsRequired: Boolean,
    val status: String,
    val gatheredThisLaunch: Boolean,
    val debugGeography: ConsentDebugGeography,
    val sdkState: String,
    val testAds: Boolean,
    val lastError: String?,
)

/** Live state of one unit-key cache, for the harness. */
@AdKitDebugApi
public data class UnitCacheInfo(
    val unit: String,
    val format: AdFormat,
    /** EMPTY · LOADING · READY · EXPIRED · BACKOFF (waiting to retry) · FAILED (retries exhausted) · BLOCKED (loading not allowed now). */
    val state: String,
    val ageMs: Long?,
    val waterfallIndex: Int?,
    val adUnitId: String?,
    val attempt: Int,
    val retryInMs: Long?,
    val lastError: String?,
)
