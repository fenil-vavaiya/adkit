package com.roviora.adkit

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.LifecycleOwner
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import androidx.annotation.LayoutRes
import com.roviora.adkit.core.AdKitEngine
import com.roviora.adkit.formats.banner.BannerBinding
import com.roviora.adkit.formats.nativead.NativeBinding
import com.roviora.adkit.util.CompletionGuard
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.onDestroyed
import com.roviora.adkit.util.runOnMain
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * AdKit's single entry point. Every method is safe to call at any time (before [init], with no
 * network, no Firebase, a dying Activity…): it never throws, and every completion callback fires
 * exactly once.
 */
@OptIn(AdKitDebugApi::class)
public object AdKit {

    @Volatile
    private var engine: AdKitEngine? = null

    internal val engineOrNull: AdKitEngine? get() = engine

    private val _events = MutableSharedFlow<AdKitEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _configInfo = MutableStateFlow<AdKitConfigInfo?>(null)
    private val _consentInfo = MutableStateFlow<AdKitConsentInfo?>(null)

    /** What AdKit did: shows, skips with reasons, config and consent changes. */
    public val events: SharedFlow<AdKitEvent> = _events

    public val isInitialized: Boolean get() = engine != null

    /** Call once from `Application.onCreate()`. Later calls are ignored. */
    public fun init(application: Application, options: AdKitOptions) {
        if (engine != null) {
            Logger.w("AdKit.init called twice: ignored")
            return
        }
        Logger.enabled = options.logging
        guard("AdKit.init") {
            synchronized(this) {
                if (engine == null) {
                    engine = AdKitEngine(application, options, _events, _configInfo, _consentInfo).also { it.start() }
                }
            }
        }
    }

    // region Splash, consent, privacy

    /**
     * Gathers consent, waits (bounded by `app_open.cold_start_timeout_ms`) for the config, then calls
     * [onDone] exactly once — also if the Activity is destroyed first.
     */
    public fun runSplash(activity: Activity, onDone: () -> Unit) {
        val done = CompletionGuard("runSplash", onDone)
        val e = engine ?: return run { Logger.w("runSplash before init"); done.complete("not initialised") }
        try {
            (activity as? LifecycleOwner)?.let { onDestroyed(it) { done.complete("activity destroyed") } }
            e.scope.launch {
                try {
                    e.runSplash(activity)
                } catch (t: Throwable) {
                    Logger.e("runSplash failed", t)
                } finally {
                    done.complete("splash finished")
                }
            }
        } catch (t: Throwable) {
            Logger.e("runSplash failed", t)
            done.complete("error")
        }
    }

    /** True once consent allows ad requests (cached from the previous launch until updated). */
    public val canRequestAds: Boolean get() = engine?.let { guard("canRequestAds") { it.consent.canRequestAds } } ?: false

    /** Show a "Privacy settings" entry in the host's Settings screen when this is true. */
    public val isPrivacyOptionsRequired: Boolean
        get() = engine?.let { guard("isPrivacyOptionsRequired") { it.consent.privacyOptionsRequired } } ?: false

    /** Opens Google's privacy options form; [onDismissed] fires exactly once. */
    public fun showPrivacyOptions(activity: Activity, onDismissed: () -> Unit = {}) {
        val done = CompletionGuard("showPrivacyOptions", onDismissed)
        val e = engine ?: return run { done.complete("not initialised") }
        runOnMain {
            try {
                e.consent.showPrivacyOptions(activity) {
                    e.sdk.initializeIfAllowed(e.consent.canRequestAds)
                    done.complete("dismissed")
                }
            } catch (t: Throwable) {
                Logger.e("showPrivacyOptions failed", t)
                done.complete("error")
            }
        }
    }

    // endregion

    // region Full-screen formats

    /** Shows an interstitial for [placement] if the rules allow, else skips. [onDone] fires exactly once. */
    public fun showInterstitial(activity: Activity, placement: String, onDone: () -> Unit) {
        showFullscreen(activity, placement, AdFormat.INTERSTITIAL, onReward = null, onDone)
    }

    /** True when a rewarded ad for [placement] is loaded and can be shown now. */
    public fun isRewardedReady(placement: String): Boolean =
        engine?.let { guard("isRewardedReady") { it.isRewardedReady(placement) } } ?: false

    /**
     * Shows a rewarded ad the user chose to watch. [onReward] fires at most once — also when no ad
     * can be shown and the placement has `reward_if_unavailable`. [onDone] fires exactly once.
     */
    public fun showRewarded(activity: Activity, placement: String, onReward: () -> Unit, onDone: () -> Unit) {
        showFullscreen(activity, placement, AdFormat.REWARDED, onReward, onDone)
    }

    public fun showRewardedInterstitial(activity: Activity, placement: String, onReward: () -> Unit, onDone: () -> Unit) {
        showFullscreen(activity, placement, AdFormat.REWARDED_INTERSTITIAL, onReward, onDone)
    }

    private fun showFullscreen(activity: Activity, placement: String, expected: AdFormat, onReward: (() -> Unit)?, onDone: () -> Unit) {
        val e = engine
        if (e == null) {
            Logger.w("${expected.key}($placement) before init")
            // Not initialised: nothing can show; rewarded users still get their reward.
            if (expected == AdFormat.REWARDED) onReward?.let { CompletionGuard("reward:$placement", it).complete("not initialised") }
            CompletionGuard("${expected.key}:$placement", onDone).complete("not initialised")
            return
        }
        runOnMain {
            // presenter.show guards itself; this is the last line of defence for rule 2.
            try {
                e.presenter.show(activity, placement, expected, onReward, onDone)
            } catch (t: Throwable) {
                Logger.e("${expected.key}($placement) failed", t)
                CompletionGuard("${expected.key}:$placement", onDone).complete("error")
            }
        }
    }

    // endregion

    // region Inline formats

    /**
     * Binds a banner for [placement] into [container] (an otherwise empty FrameLayout-like
     * container) for the lifetime of [lifecycleOwner]. Size, collapsible and reserve_space come
     * from the config; the container collapses (GONE) whenever no banner can show. Re-binding the
     * same container replaces the previous binding.
     */
    public fun bindBanner(container: ViewGroup, lifecycleOwner: LifecycleOwner, placement: String) {
        val e = engine ?: return run { runOnMain { container.visibility = View.GONE } }
        runOnMain {
            guard("bindBanner($placement)") {
                val previous = container.getTag(R.id.adkit_tag_binding)
                if (previous is BannerBinding && previous.placement == placement && previous.owner === lifecycleOwner) return@guard
                release(container)
                val binding = BannerBinding(e, container, lifecycleOwner, placement)
                container.setTag(R.id.adkit_tag_binding, binding)
                binding.start()
            }
        }
    }

    /**
     * Binds a native ad for [placement] into [container] for the lifetime of [lifecycleOwner].
     * Layout: [customLayout] if given (see README "Native view-ID contract"), else the config's
     * `template` (small · medium · a name from [AdKitOptions.nativeLayouts]), else [template].
     * Re-binding the same container to the same placement keeps the ad it shows (RecyclerView).
     */
    public fun bindNative(
        container: ViewGroup,
        lifecycleOwner: LifecycleOwner,
        placement: String,
        template: NativeTemplate = NativeTemplate.MEDIUM,
        @LayoutRes customLayout: Int = 0,
    ) {
        val e = engine ?: return run { runOnMain { container.visibility = View.GONE } }
        runOnMain {
            guard("bindNative($placement)") {
                val previous = container.getTag(R.id.adkit_tag_binding)
                if (previous is NativeBinding && previous.placement == placement && previous.owner === lifecycleOwner) return@guard
                release(container)
                val binding = NativeBinding(e, container, lifecycleOwner, placement, template, customLayout)
                container.setTag(R.id.adkit_tag_binding, binding)
                binding.start()
            }
        }
    }

    /** Destroys the banner / native bound to [container] now (normally done in onDestroy). */
    public fun unbind(container: ViewGroup) {
        runOnMain { guard("unbind") { release(container) } }
    }

    private fun release(container: ViewGroup) {
        when (val b = container.getTag(R.id.adkit_tag_binding)) {
            is BannerBinding -> b.destroy()
            is NativeBinding -> b.destroy()
        }
        container.setTag(R.id.adkit_tag_binding, null)
    }

    /** True when banners / natives for [placement] may show right now (ads on, not premium, enabled…). */
    public fun isInlineEnabled(placement: String): Boolean = engine?.let { e ->
        guard("isInlineEnabled") {
            val format = e.config.placements[placement]?.format ?: return@guard false
            (format == AdFormat.BANNER || format == AdFormat.NATIVE) &&
                e.inlineBlock(placement, format, e.inlineState.value)?.hide != true
        }
    } ?: false

    // endregion

    // region Premium, app open, extras

    /** Premium users see no ads. Persisted; tears down loaded ads and hides banners/natives. */
    public fun setPremium(premium: Boolean) {
        engine?.let { guard("setPremium") { it.setPremium(premium) } }
    }

    public val isPremium: Boolean get() = engine?.premium ?: false

    /** Call before launching pickers, share sheets or billing: the next return won't show an app open ad. */
    public fun suppressNextAppOpen() {
        engine?.let { e -> runOnMain { guard("suppressNextAppOpen") { e.appOpen.suppressNextAppOpen() } } }
    }

    public fun placementExtra(placement: String, key: String, default: Int): Int =
        extra(placement, key)?.let { (it as? Number)?.toInt() } ?: default

    public fun placementExtra(placement: String, key: String, default: Long): Long =
        extra(placement, key)?.let { (it as? Number)?.toLong() } ?: default

    public fun placementExtra(placement: String, key: String, default: Double): Double =
        extra(placement, key)?.let { (it as? Number)?.toDouble() } ?: default

    public fun placementExtra(placement: String, key: String, default: Boolean): Boolean =
        extra(placement, key) as? Boolean ?: default

    public fun placementExtra(placement: String, key: String, default: String): String =
        extra(placement, key) as? String ?: default

    private fun extra(placement: String, key: String): Any? =
        engine?.let { guard("placementExtra") { it.config.placements[placement]?.extras?.opt(key) } }

    // endregion

    // region Debug

    /** Opens AdKit's debug panel (debuggable hosts, or config `debug_panel = true`). */
    public fun openDebugPanel(activity: Activity) {
        val e = engine ?: return
        guard("openDebugPanel") {
            if (!e.isDebuggable && !e.config.debugPanel) {
                Logger.w("openDebugPanel: not allowed in this build")
                return@guard
            }
            activity.startActivity(android.content.Intent(activity, com.roviora.adkit.ui.DebugPanelActivity::class.java))
        }
    }

    /** Google's Ad Inspector (needs the SDK initialised, i.e. consent given). */
    @AdKitDebugApi
    public fun openAdInspector(@Suppress("UNUSED_PARAMETER") activity: Activity) {
        val e = engine ?: return
        if (!e.sdk.isReady) {
            Logger.w("Ad Inspector: SDK not initialised yet (consent?)")
            return
        }
        guard("openAdInspector") { MobileAds.openAdInspector { error -> error?.let { Logger.w("Ad Inspector: ${it.message}") } } }
    }

    /** Live state of every unit-key cache (empty / loading / ready / expired…). */
    @AdKitDebugApi
    public fun unitCacheInfo(): List<UnitCacheInfo> = engine?.let { guard("unitCacheInfo") { it.unitCacheInfo() } } ?: emptyList()

    /** Debug: request an invalid ad unit ID for every load, to exercise no-fill handling. */
    @AdKitDebugApi
    public fun setSimulateNoFill(enabled: Boolean) {
        engine?.let { e -> runOnMain { guard("setSimulateNoFill") { e.applySimulateNoFill(enabled) } } }
    }

    /** Debug: max age for every loaded ad, in seconds (null = CONFIG.md §5: app open 4 h, others 1 h). */
    @AdKitDebugApi
    public fun setDebugExpirySeconds(seconds: Long?) {
        engine?.let { e -> runOnMain { guard("setDebugExpirySeconds") { e.setDebugExpiry(seconds?.times(1000)) } } }
    }

    /** The resolved config with the source of each value. Null until [init]. */
    @AdKitDebugApi
    public val configInfo: StateFlow<AdKitConfigInfo?> = _configInfo

    @AdKitDebugApi
    public val consentInfo: StateFlow<AdKitConsentInfo?> = _consentInfo

    @AdKitDebugApi
    public fun forceFetchConfig() {
        engine?.let { guard("forceFetchConfig") { it.configManager.forceFetch() } }
    }

    /** Applies a local override JSON on this device. Unparseable JSON is rejected and the config is unchanged. */
    @AdKitDebugApi
    public suspend fun setLocalOverride(json: String): OverrideResult {
        val e = engine ?: return OverrideResult.Rejected("AdKit not initialised")
        return try {
            val parsed = e.configManager.setOverride(json)
            if (parsed.json == null) OverrideResult.Rejected(parsed.errors.joinToString())
            else OverrideResult.Applied(parsed.errors)
        } catch (t: Throwable) {
            Logger.e("setLocalOverride failed", t)
            OverrideResult.Rejected(t.message ?: "error")
        }
    }

    @AdKitDebugApi
    public suspend fun clearLocalOverride() {
        engine?.let { guard("clearLocalOverride") { it.configManager.clearOverride() } }
    }

    /** UMP debug geography for the next consent request (debuggable hosts only). */
    @AdKitDebugApi
    public fun setConsentDebugGeography(geography: ConsentDebugGeography) {
        engine?.let { guard("setConsentDebugGeography") { it.setDebugGeography(geography) } }
    }

    /** Forgets consent (UMP reset). Call [gatherConsent] afterwards to see the form again. */
    @AdKitDebugApi
    public fun resetConsent() {
        engine?.let { guard("resetConsent") { it.consent.reset() } }
    }

    /** Runs consent gathering now on [activity]; [onDone] fires exactly once. */
    @AdKitDebugApi
    public fun gatherConsent(activity: Activity, onDone: () -> Unit = {}) {
        val done = CompletionGuard("gatherConsent", onDone)
        val e = engine ?: return run { done.complete("not initialised") }
        e.scope.launch {
            try { e.gatherConsent(activity) } catch (t: Throwable) { Logger.e("gatherConsent failed", t) } finally { done.complete("done") }
        }
    }

    /** A rules simulator over a fake clock, fed by the live config. Null before [init]. */
    @AdKitDebugApi
    public fun createSimulator(): AdKitSimulator? {
        val e = engine ?: return null
        return guard("createSimulator") { AdKitSimulator({ e.config }, e.appVersionCode) }
    }

    // endregion
}
