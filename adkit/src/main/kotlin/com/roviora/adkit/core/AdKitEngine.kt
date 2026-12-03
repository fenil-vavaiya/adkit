package com.roviora.adkit.core

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.core.content.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentInformation
import com.roviora.adkit.AdFormat
import com.roviora.adkit.AdKitConfigInfo
import com.roviora.adkit.AdKitConsentInfo
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.AdKitEvent
import com.roviora.adkit.AdKitOptions
import com.roviora.adkit.ConfigEntry
import com.roviora.adkit.ConsentDebugGeography
import com.roviora.adkit.analytics.AdKitAnalytics
import com.roviora.adkit.UnitCacheInfo
import com.roviora.adkit.config.AdKitConfig
import com.roviora.adkit.config.PreloadMode
import com.roviora.adkit.config.RetryConfig
import com.roviora.adkit.formats.FullscreenPresenter
import com.roviora.adkit.formats.appopen.AppOpenManager
import com.roviora.adkit.ui.LoadingOverlay
import com.roviora.adkit.config.ConfigManager
import com.roviora.adkit.config.ConfigMerger
import com.roviora.adkit.config.ResolvedConfig
import com.roviora.adkit.consent.ConsentManager
import com.roviora.adkit.consent.ConsentState
import com.roviora.adkit.rules.CapStore
import com.roviora.adkit.rules.CounterStore
import com.roviora.adkit.rules.GateContext
import com.roviora.adkit.rules.GateResult
import com.roviora.adkit.rules.Gatekeeper
import com.roviora.adkit.rules.PrefsStore
import com.roviora.adkit.rules.SessionTracker
import com.roviora.adkit.util.ActivityTracker
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.SystemClock
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.isResumedAndUsable
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Inputs to the banner/native show decision (see [AdKitEngine.inlineState]). */
internal data class InlineState(
    val config: AdKitConfig,
    val premium: Boolean,
    val consentAllowed: Boolean,
    val sdkReady: Boolean,
    val simulateNoFill: Boolean,
)

/** Why an inline placement can't show; [hide] = collapse it (else just wait, keeping reserved space). */
internal data class InlineBlock(val reason: String, val hide: Boolean)

/** Everything behind the [com.roviora.adkit.AdKit] facade. Application-scoped; holds no Activity strongly. */
@OptIn(AdKitDebugApi::class)
internal class AdKitEngine(
    val app: Application,
    val options: AdKitOptions,
    private val events: MutableSharedFlow<AdKitEvent>,
    private val configInfoOut: MutableStateFlow<AdKitConfigInfo?>,
    private val consentInfoOut: MutableStateFlow<AdKitConsentInfo?>,
) {
    val isDebuggable: Boolean = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val appVersionCode: Long = guard("read versionCode") {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } ?: 0L

    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t -> Logger.e("AdKit coroutine failed", t) }
    )
    private val statePrefs by lazy { app.getSharedPreferences("adkit_state", Context.MODE_PRIVATE) }

    val analytics = AdKitAnalytics(app) { config.analyticsLevel }
    val config: AdKitConfig get() = configManager.current
    val configManager = ConfigManager(
        context = app,
        defaultsRes = options.defaultsJson,
        remoteKey = options.remoteConfigKey,
        minFetchIntervalSec = options.minFetchIntervalSeconds ?: if (isDebuggable) 0L else 3600L,
        scope = scope,
        onConfigError = { reason -> emit(AdKitEvent.ConfigError(reason)) },
        onApplied = { emit(AdKitEvent.ConfigApplied(it)) },
    )
    val consent = ConsentManager(app, options.admobAppId, options.testDeviceIds, isDebuggable)
    val sdk = SdkInitializer(app, options.admobAppId, options.testDeviceIds, scope, beforeInit = { applyMediationSettings() }) {
        emit(AdKitEvent.SdkInitialized(it))
        scope.launch { refreshPreloads("SDK ready") }
    }

    /** Meta privacy + test mode; before SDK init and again whenever the config changes. */
    private fun applyMediationSettings() {
        MetaMediation.applyPrivacy(options.metaLimitedDataUse)
        MetaMediation.applyTestMode(units.isTestMode(config), options.metaTestDeviceHashes)
    }
    val units = UnitResolver(options.units, isDebuggable)
    val lock = FullscreenLock()
    val activities = ActivityTracker()

    private val clock = SystemClock
    private val rulesStore = PrefsStore(app, "adkit_rules")
    val sessions = SessionTracker(clock, rulesStore) { config.sessionTimeoutMin }
    val gatekeeper = Gatekeeper(clock, sessions, CounterStore(rulesStore), CapStore(rulesStore))

    private val _premium = MutableStateFlow(false)
    val premium: Boolean get() = _premium.value

    private val _foreground = MutableStateFlow(true)
    /** False while the whole app is in the background (ProcessLifecycleOwner). */
    val foreground: StateFlow<Boolean> = _foreground

    /** Debug: request an invalid ad unit ID everywhere ("simulate no fill"). */
    private val _simulateNoFill = MutableStateFlow(false)
    val simulateNoFill: Boolean get() = _simulateNoFill.value

    val overlay = LoadingOverlay()
    val cache = UnitCache(scope, CachePolicyImpl(), ExpiryPolicy())
    val presenter = FullscreenPresenter(this)
    val appOpen = AppOpenManager(this, presenter)
    val natives = NativePool(scope, NativePolicyImpl(), cache.expiry)
    /** Live banner bindings (registered on bind, removed on destroy), for the harness and debug panel. */
    val banners = LinkedHashSet<com.roviora.adkit.formats.banner.BannerBinding>()

    /**
     * Everything that decides whether banners/natives may show: bindings collect this and react
     * live (config change, premium, consent, SDK ready, simulate no fill).
     */
    val inlineState: StateFlow<InlineState> = combine(
        configManager.state.map { it.config }.distinctUntilChanged(),
        _premium,
        consent.state.map { it.canRequestAds }.distinctUntilChanged(),
        sdk.state.map { it == SdkState.READY }.distinctUntilChanged(),
        _simulateNoFill,
    ) { c, p, consentOk, ready, noFill -> InlineState(c, p, consentOk, ready, noFill) }
        .stateIn(scope, SharingStarted.Eagerly, InlineState(configManager.current, false, false, sdk.isReady, false))

    @Volatile
    private var consentGatherStarted = false

    /** Main thread, from Application.onCreate. Everything slow is launched off the main thread. */
    fun start() {
        Logger.i("AdKit init: debuggable=$isDebuggable versionCode=$appVersionCode")
        app.registerActivityLifecycleCallbacks(activities)
        scope.launch(Dispatchers.IO) {
            // Every file AdKit reads is opened here, off the main thread (CLAUDE.md rule 10): later
            // main-thread reads hit SharedPreferences' in-memory copy.
            rulesStore.warm()
            _premium.value = statePrefs.getBoolean(KEY_PREMIUM, false)
            sessions.onProcessStart()
            Logger.d("Session ${sessions.sessionNumber} started")
            consent.warm()
            // Consent may already allow ads from the previous launch (UMP caches it): init the SDK early.
            withContext(Dispatchers.Main) { sdk.initializeIfAllowed(consent.canRequestAds) }
        }
        guard("process lifecycle observer") {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    _foreground.value = true
                    if (sessions.onForeground()) {
                        Logger.i("New session ${sessions.sessionNumber} after background")
                        cache.resetRetries()
                        natives.resetRetries()
                        refreshPreloads("new session")
                    }
                    guard("app open on foreground") { appOpen.onAppForeground(sessions.lastBackgroundDurationMillis) }
                }

                override fun onStop(owner: LifecycleOwner) {
                    _foreground.value = false
                    sessions.onBackground()
                }
            })
        }
        configManager.start()
        activities.onResumed = { appOpen.onActivityResumed(it) }
        activities.onFirstResumed { activity ->
            if (!consentGatherStarted) scope.launch { gatherConsent(activity) }
        }
        scope.launch {
            combine(consent.state, sdk.state) { c, s -> c to s }.collect { (c, s) -> consentInfoOut.value = c.toInfo(s.name) }
        }
        scope.launch(Dispatchers.Default) {
            configManager.state.collect { configInfoOut.value = it.toInfo() }
        }
        // Config, consent and the kill switch decide what may be loaded.
        scope.launch {
            configManager.state.map { it.config }.distinctUntilChanged().collect {
                withContext(Dispatchers.Default) { applyMediationSettings() }
                refreshPreloads("config changed")
            }
        }
        scope.launch {
            consent.state.map { it.canRequestAds to it.privacyOptionsRequired }.distinctUntilChanged().collect { (allowed, privacy) ->
                sdk.initializeIfAllowed(allowed)
                emit(AdKitEvent.ConsentUpdated(allowed, privacy))
                refreshPreloads("consent changed")
            }
        }
    }

    suspend fun gatherConsent(activity: Activity, infoTimeoutMs: Long = DEFAULT_CONSENT_TIMEOUT_MS) {
        consentGatherStarted = true
        consent.gather(activity, infoTimeoutMs)
        sdk.initializeIfAllowed(consent.canRequestAds) // ConsentUpdated is emitted by the state collector
    }

    /** consent → config (bounded by app_open.cold_start_timeout_ms) → (cold-start app open: Session 2). */
    suspend fun runSplash(activity: Activity) {
        consentGatherStarted = true
        withTimeoutOrNull(LOCAL_CONFIG_WAIT_MS) { configManager.awaitLocal() }
        val budget = config.appOpen.coldStartTimeoutMs.takeIf { it > 0 } ?: DEFAULT_CONSENT_TIMEOUT_MS
        val deadline = android.os.SystemClock.elapsedRealtime() + budget
        val remaining = { deadline - android.os.SystemClock.elapsedRealtime() }
        gatherConsent(activity, budget)
        if (remaining() > 0) configManager.awaitReady(remaining())
        if (remaining() > 0) appOpen.coldStart(activity, remaining)
        else Logger.d("runSplash: budget used before the cold-start ad")
    }

    fun gateContext(activity: Activity?, adReady: Boolean) = GateContext(
        consentAllowed = consent.canRequestAds,
        premium = premium,
        appVersionCode = appVersionCode,
        busy = lock.isHeld,
        activityResumed = activity?.isResumedAndUsable() ?: false,
        adReady = adReady,
    )

    fun gate(placement: String, activity: Activity?, adReady: Boolean): GateResult {
        val result = gatekeeper.evaluate(placement, config, gateContext(activity, adReady))
        if (!result.show) reportSkip(placement, result)
        return result
    }

    fun reportSkip(placement: String, result: GateResult) {
        val reason = result.reason ?: return
        Logger.d("[$placement] SKIP($reason) ${result.detail}")
        emit(AdKitEvent.Skipped(placement, result.format, reason))
    }

    /** True when banners/natives for [placement] may be shown at all right now. */
    fun inlineAllowed(placement: String, format: AdFormat): Boolean = inlineBlock(placement, format, inlineState.value) == null

    /**
     * Null = a banner/native for [placement] may load and show. Otherwise why not, and whether it
     * is only a wait (consent / SDK still pending: keep reserved space) or a hide.
     */
    fun inlineBlock(placement: String, format: AdFormat, st: InlineState): InlineBlock? {
        val c = st.config
        val p = c.placements[placement] ?: return InlineBlock("unknown placement", hide = true)
        if (!c.adsEnabled || !c.isVersionAllowed(appVersionCode)) return InlineBlock("ads off", hide = true)
        if (st.premium) return InlineBlock("premium", hide = true)
        if (!p.enabled || p.format != format || !c.formatEnabled(format)) return InlineBlock("placement or format disabled", hide = true)
        if (p.unit == null) return InlineBlock("no unit", hide = true)
        if (!st.consentAllowed) return InlineBlock("waiting for consent", hide = false)
        if (!st.sdkReady) return InlineBlock("waiting for SDK init", hide = false)
        return null
    }

    /** Banner waterfall; test mode uses Google's adaptive or fixed-size test unit to match [fixedSize]. */
    fun bannerWaterfall(unit: String, fixedSize: Boolean): List<String> =
        if (simulateNoFill) listOf(NO_FILL_UNIT_ID) else units.waterfall(unit, AdFormat.BANNER, config, fixedBanner = fixedSize)

    fun setPremium(value: Boolean) {
        _premium.value = value // banner/native bindings collect inlineState: they hide or come back
        statePrefs.edit { putBoolean(KEY_PREMIUM, value) }
        emit(AdKitEvent.PremiumChanged(value))
        // Premium on: release every loaded ad and cancel loads. Off: loading resumes.
        if (value) { cache.clearAll("premium"); natives.clearAll("premium") } else refreshPreloads("premium off")
    }

    fun setDebugGeography(geo: ConsentDebugGeography) {
        consent.debugGeography = when (geo) {
            ConsentDebugGeography.DISABLED -> ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_DISABLED
            ConsentDebugGeography.EEA -> ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_EEA
            ConsentDebugGeography.NOT_EEA -> ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_NOT_EEA
            ConsentDebugGeography.REGULATED_US_STATE -> ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_REGULATED_US_STATE
            ConsentDebugGeography.OTHER -> ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_OTHER
        }
        consent.publish()
    }

    /** Rewarded / rewarded interstitial placement with a ready ad that may be shown now. */
    fun isRewardedReady(placement: String): Boolean {
        val p = config.placements[placement] ?: return false
        val format = p.format ?: return false
        if (format != AdFormat.REWARDED && format != AdFormat.REWARDED_INTERSTITIAL) return false
        val unit = p.unit ?: return false
        if (!p.enabled || premium || !config.adsEnabled || !config.formatEnabled(format)) return false
        // Asking counts as interest: a lazy unit starts loading here.
        if (p.preload != PreloadMode.OFF) cache.ensure(unit, format, trigger = true)
        return cache.isReady(unit) && !lock.isHeld
    }

    /** unit key → (format, strongest preload mode among enabled placements). App open is always eager. */
    private fun unitPlans(c: AdKitConfig = config): Map<String, Pair<AdFormat, PreloadMode>> {
        val plans = LinkedHashMap<String, Pair<AdFormat, PreloadMode>>()
        c.placements.values
            .filter { it.enabled && it.unit != null && it.format != null && it.format.isFullScreen && c.formatEnabled(it.format) }
            .forEach { p ->
                val unit = p.unit!!
                val prev = plans[unit]
                val mode = if (prev == null || p.preload.ordinal < prev.second.ordinal) p.preload else prev.second
                plans[unit] = (prev?.first ?: p.format!!) to mode
            }
        val ao = c.appOpen
        if (ao.enabled && ao.unit != null && c.formatEnabled(AdFormat.APP_OPEN)) plans[ao.unit] = AdFormat.APP_OPEN to PreloadMode.EAGER
        return plans
    }

    /** Ads off / premium / consent gone → drop everything; else load eager units and keep triggered ones warm. */
    fun refreshPreloads(why: String) {
        guard("refreshPreloads") {
            val c = config
            if (premium || !c.adsEnabled || !c.isVersionAllowed(appVersionCode) || !consent.canRequestAds) {
                val reason = if (premium) "premium" else if (!consent.canRequestAds) "no consent" else "ads off"
                cache.clearAll(reason)
                natives.clearAll(reason)
                return@guard
            }
            if (!sdk.isReady) return@guard
            Logger.d("refresh preloads: $why")
            unitPlans(c).forEach { (unit, plan) ->
                val (format, mode) = plan
                if (mode == PreloadMode.EAGER || (mode == PreloadMode.LAZY && cache.isTriggered(unit))) {
                    cache.ensure(unit, format, trigger = false)
                }
            }
            // Natives: eager units fill their pool now; lazy ones once a binding asked (pool exists).
            nativePlans(c).forEach { (unit, mode) ->
                if (mode == PreloadMode.EAGER || (mode == PreloadMode.LAZY && unit in natives.knownUnits())) natives.ensure(unit, trigger = false)
            }
        }
    }

    /** native unit key → strongest preload mode among enabled native placements. */
    private fun nativePlans(c: AdKitConfig = config): Map<String, PreloadMode> {
        if (!c.formatEnabled(AdFormat.NATIVE)) return emptyMap()
        val plans = LinkedHashMap<String, PreloadMode>()
        c.placements.values.filter { it.enabled && it.format == AdFormat.NATIVE && it.unit != null }.forEach { p ->
            val prev = plans[p.unit!!]
            plans[p.unit] = if (prev == null || p.preload.ordinal < prev.ordinal) p.preload else prev
        }
        return plans
    }

    /** Debug panel content: section title resource → lines. */
    fun debugSections(): List<Pair<Int, List<String>>> {
        val c = config
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
        val ci = consentInfoOut.value
        val cfg = configInfoOut.value
        val status = listOf(
            "premium: $premium",
            "consent: canRequestAds=${consent.canRequestAds} status=${ci?.status} privacyOptions=${consent.privacyOptionsRequired}",
            "SDK: ${sdk.state.value} · test ads: ${units.isTestMode(c)} · debuggable: $isDebuggable",
            "ads_enabled: ${c.adsEnabled} · version $appVersionCode allowed: ${c.isVersionAllowed(appVersionCode)}",
            "Firebase: config ${if (cfg?.firebaseAvailable == true) "on" else "off"} · analytics ${if (analytics.available) "on" else "off"} (level ${c.analyticsLevel.key})",
            "last fetch: ${cfg?.lastFetchMillis?.takeIf { it > 0 }?.let { time.format(java.util.Date(it)) } ?: "never"} · ${cfg?.lastFetchStatus.orEmpty()}",
            "local override: ${cfg?.hasLocalOverride == true}",
        )
        val caches = unitCacheInfo().map { u ->
            buildString {
                append("${u.unit} (${u.format.key}): ${u.state}")
                u.ageMs?.let { append(" · age ${it / 1000}s") }
                u.waterfallIndex?.let { append(" · wf[$it]") }
                u.retryInMs?.let { append(" · retry in ${it / 1000}s") }
                u.lastError?.let { append(" · $it") }
            }
        }.ifEmpty { listOf("—") }
        val events = recentEvents().map { (at, ev) -> "${time.format(java.util.Date(at))}  $ev" }.ifEmpty { listOf("—") }
        val problems = Logger.recentProblems().map { line ->
            val at = line.substringBefore('|').toLongOrNull()
            "${at?.let { time.format(java.util.Date(it)) } ?: ""}  ${line.substringAfter('|')}"
        }.ifEmpty { listOf("—") }
        val entries = cfg?.entries?.map { "${it.path} = ${it.value}  · ${it.source}" }.orEmpty().ifEmpty { listOf("—") }
        return listOf(
            com.roviora.adkit.R.string.adkit_debug_status to status,
            com.roviora.adkit.R.string.adkit_debug_rules to gatekeeper.statusLines(c),
            com.roviora.adkit.R.string.adkit_debug_caches to caches,
            com.roviora.adkit.R.string.adkit_debug_events to events,
            com.roviora.adkit.R.string.adkit_debug_problems to problems,
            com.roviora.adkit.R.string.adkit_debug_config to entries,
        )
    }

    fun unitCacheInfo(): List<UnitCacheInfo> = cache.snapshot() + natives.snapshot() + banners.map { it.info() }

    fun setDebugExpiry(ms: Long?) {
        cache.expiry.debugOverrideMs = ms
        cache.rescheduleExpiry()
    }

    fun applySimulateNoFill(on: Boolean) {
        if (_simulateNoFill.value == on) return // unchanged: don't discard ads or cut backoffs short
        _simulateNoFill.value = on
        cache.discardAll()
        cache.resetRetries(cancelBackoff = true)
        natives.clearAll("simulate no fill")
        natives.resetRetries(cancelBackoff = true)
        refreshPreloads("simulate no fill = $on")
    }

    private inner class NativePolicyImpl : NativePolicy {
        override fun blockReason(unit: String): String? {
            val c = config
            if (!consent.canRequestAds) return "consent"
            if (!c.adsEnabled || !c.isVersionAllowed(appVersionCode)) return "ads off"
            if (premium) return "premium"
            if (!c.formatEnabled(AdFormat.NATIVE)) return "format native off"
            if (nativePlans(c)[unit] == null) return "no enabled placement uses it"
            if (waterfall(unit).isEmpty()) return "no ad unit IDs"
            return null
        }

        override fun waterfall(unit: String): List<String> =
            if (simulateNoFill) listOf(NO_FILL_UNIT_ID) else units.waterfall(unit, AdFormat.NATIVE, config)

        override fun capacity(unit: String): Int = config.placements.values
            .filter { it.enabled && it.format == AdFormat.NATIVE && it.unit == unit }
            .maxOfOrNull { it.poolSize }?.coerceIn(1, 5) ?: 1

        override fun retry(): RetryConfig = config.retry
        override suspend fun awaitSdkReady(): Boolean = sdk.awaitReady()
        override fun emit(event: AdKitEvent) = this@AdKitEngine.emit(event)
    }

    private inner class CachePolicyImpl : CachePolicy {
        override fun blockReason(unit: String, format: AdFormat): String? {
            val c = config
            if (!consent.canRequestAds) return "consent"
            if (!c.adsEnabled || !c.isVersionAllowed(appVersionCode)) return "ads off"
            if (premium) return "premium"
            if (!c.formatEnabled(format)) return "format ${format.key} off"
            if (unitPlans(c)[unit] == null) return "no enabled placement uses it"
            // Don't load what can't show: daily cap (rewarded the user chooses is not capped).
            if (format != AdFormat.REWARDED && gatekeeper.dayShows() >= c.fullscreen.maxPerDay) return "daily cap reached"
            if (waterfall(unit, format).isEmpty()) return "no ad unit IDs"
            return null
        }

        override fun waterfall(unit: String, format: AdFormat): List<String> =
            if (simulateNoFill) listOf(NO_FILL_UNIT_ID) else units.waterfall(unit, format, config)

        override fun retry(): RetryConfig = config.retry

        override fun keepWarm(unit: String, triggered: Boolean): Boolean {
            val mode = unitPlans()[unit]?.second ?: return false
            return mode == PreloadMode.EAGER || (mode == PreloadMode.LAZY && triggered)
        }

        override suspend fun awaitSdkReady(): Boolean = sdk.awaitReady()

        override fun emit(event: AdKitEvent) = this@AdKitEngine.emit(event)
    }

    private val recentEvents = ArrayDeque<Pair<Long, AdKitEvent>>()

    /** The last [RECENT_EVENTS] events, newest first (debug panel). */
    fun recentEvents(): List<Pair<Long, AdKitEvent>> = synchronized(recentEvents) { recentEvents.toList() }

    fun emit(event: AdKitEvent) {
        events.tryEmit(event)
        synchronized(recentEvents) {
            recentEvents.addFirst(System.currentTimeMillis() to event)
            while (recentEvents.size > RECENT_EVENTS) recentEvents.removeLast()
        }
        guard("analytics") { analytics.track(event) }
    }

    private fun ConsentState.toInfo(sdkState: String) = AdKitConsentInfo(
        canRequestAds = canRequestAds,
        privacyOptionsRequired = privacyOptionsRequired,
        status = when (status) {
            ConsentInformation.ConsentStatus.NOT_REQUIRED -> "NOT_REQUIRED"
            ConsentInformation.ConsentStatus.REQUIRED -> "REQUIRED"
            ConsentInformation.ConsentStatus.OBTAINED -> "OBTAINED"
            else -> "UNKNOWN"
        },
        gatheredThisLaunch = gatheredThisProcess,
        debugGeography = ConsentDebugGeography.entries.getOrElse(debugGeography) { ConsentDebugGeography.DISABLED },
        sdkState = sdkState,
        testAds = units.isTestMode(config),
        lastError = lastError,
    )

    private suspend fun ResolvedConfig.toInfo(): AdKitConfigInfo = withContext(Dispatchers.Default) {
        val flat = ConfigMerger.flatten(json)
        AdKitConfigInfo(
            entries = flat.map { (path, value) -> ConfigEntry(path, value, ConfigMerger.sourceOf(path, sources)) },
            json = json.toString(2),
            placements = config.placements.mapValues { it.value.format },
            firebaseAvailable = firebaseAvailable,
            lastFetchMillis = lastFetchMillis,
            lastFetchStatus = lastFetchStatus,
            lastError = lastError,
            hasLocalOverride = localOverride != null,
            localOverrideJson = localOverride,
        )
    }

    private companion object {
        const val KEY_PREMIUM = "premium"
        const val RECENT_EVENTS = 50
        const val DEFAULT_CONSENT_TIMEOUT_MS = 5_000L
        const val LOCAL_CONFIG_WAIT_MS = 1_000L
        /** A syntactically valid ID that matches no unit: the SDK answers with a load error. */
        const val NO_FILL_UNIT_ID = "ca-app-pub-3940256099942544/0000000000"
    }
}
