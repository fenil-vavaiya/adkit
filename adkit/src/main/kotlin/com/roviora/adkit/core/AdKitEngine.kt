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
import com.roviora.adkit.analytics.AdKitEvents
import com.roviora.adkit.config.AdKitConfig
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    private val statePrefs = app.getSharedPreferences("adkit_state", Context.MODE_PRIVATE)

    val analytics = AdKitAnalytics(app) { config.analyticsLevel }
    val config: AdKitConfig get() = configManager.current
    val configManager = ConfigManager(
        context = app,
        defaultsRes = options.defaultsJson,
        remoteKey = options.remoteConfigKey,
        minFetchIntervalSec = options.minFetchIntervalSeconds ?: if (isDebuggable) 0L else 3600L,
        scope = scope,
        onConfigError = { reason ->
            emit(AdKitEvent.ConfigError(reason))
            analytics.basic(AdKitEvents.CONFIG_ERROR, "reason" to reason)
        },
        onApplied = { emit(AdKitEvent.ConfigApplied(it)) },
    )
    val consent = ConsentManager(app, options.admobAppId, options.testDeviceIds, isDebuggable)
    val sdk = SdkInitializer(app, options.admobAppId, options.testDeviceIds, scope) { emit(AdKitEvent.SdkInitialized(it)) }
    val units = UnitResolver(options.units, isDebuggable)
    val lock = FullscreenLock()
    val activities = ActivityTracker()

    private val clock = SystemClock
    private val rulesStore = PrefsStore(app, "adkit_rules")
    val sessions = SessionTracker(clock, rulesStore) { config.sessionTimeoutMin }
    val gatekeeper = Gatekeeper(clock, sessions, CounterStore(rulesStore), CapStore(rulesStore))

    @Volatile
    var premium: Boolean = false
        private set

    @Volatile
    var appOpenSuppressed: Boolean = false

    @Volatile
    private var consentGatherStarted = false

    /** Main thread, from Application.onCreate. Everything slow is launched off the main thread. */
    fun start() {
        Logger.i("AdKit init: debuggable=$isDebuggable versionCode=$appVersionCode")
        app.registerActivityLifecycleCallbacks(activities)
        scope.launch(Dispatchers.IO) {
            // Warm prefs and start the session off the main thread.
            premium = statePrefs.getBoolean(KEY_PREMIUM, false)
            sessions.onProcessStart()
            Logger.d("Session ${sessions.sessionNumber} started")
        }
        guard("process lifecycle observer") {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    if (sessions.onForeground()) Logger.i("New session ${sessions.sessionNumber} after background")
                }

                override fun onStop(owner: LifecycleOwner) = sessions.onBackground()
            })
        }
        configManager.start()
        // Consent may already allow ads from the previous launch (UMP caches it): init the SDK early.
        sdk.initializeIfAllowed(consent.canRequestAds)
        activities.onFirstResumed { activity ->
            if (!consentGatherStarted) scope.launch { gatherConsent(activity) }
        }
        scope.launch {
            combine(consent.state, sdk.state) { c, s -> c to s }.collect { (c, s) -> consentInfoOut.value = c.toInfo(s.name) }
        }
        scope.launch(Dispatchers.Default) {
            configManager.state.collect { configInfoOut.value = it.toInfo() }
        }
    }

    suspend fun gatherConsent(activity: Activity, infoTimeoutMs: Long = DEFAULT_CONSENT_TIMEOUT_MS) {
        consentGatherStarted = true
        consent.gather(activity, infoTimeoutMs)
        val allowed = consent.canRequestAds
        emit(AdKitEvent.ConsentUpdated(allowed, consent.privacyOptionsRequired))
        sdk.initializeIfAllowed(allowed)
    }

    /** consent → config (bounded by app_open.cold_start_timeout_ms) → (cold-start app open: Session 2). */
    suspend fun runSplash(activity: Activity) {
        consentGatherStarted = true
        withTimeoutOrNull(LOCAL_CONFIG_WAIT_MS) { configManager.awaitLocal() }
        val budget = config.appOpen.coldStartTimeoutMs.takeIf { it > 0 } ?: DEFAULT_CONSENT_TIMEOUT_MS
        val started = android.os.SystemClock.elapsedRealtime()
        gatherConsent(activity, budget)
        val left = budget - (android.os.SystemClock.elapsedRealtime() - started)
        if (left > 0) configManager.awaitReady(left)
        // TODO(adkit): Session 2 — cold-start app open within the remaining budget.
    }

    fun gate(placement: String, activity: Activity?, adReady: Boolean): GateResult {
        val ctx = GateContext(
            consentAllowed = consent.canRequestAds,
            premium = premium,
            appVersionCode = appVersionCode,
            busy = lock.isHeld,
            activityResumed = activity?.isResumedAndUsable() ?: false,
            adReady = adReady,
        )
        val result = gatekeeper.evaluate(placement, config, ctx)
        if (!result.show) reportSkip(placement, result)
        return result
    }

    fun reportSkip(placement: String, result: GateResult) {
        val reason = result.reason ?: return
        Logger.d("[$placement] SKIP($reason) ${result.detail}")
        emit(AdKitEvent.Skipped(placement, result.format, reason))
        analytics.basic(AdKitEvents.SKIP, "placement" to placement, "reason" to reason.name)
    }

    /** True when banners/natives for [placement] may be shown at all right now. */
    fun inlineAllowed(placement: String, format: AdFormat): Boolean {
        val c = config
        val p = c.placements[placement] ?: return false
        return c.adsEnabled && c.isVersionAllowed(appVersionCode) && !premium && p.enabled &&
            p.format == format && c.formatEnabled(format)
    }

    fun setPremium(value: Boolean) {
        premium = value
        statePrefs.edit { putBoolean(KEY_PREMIUM, value) }
        emit(AdKitEvent.PremiumChanged(value))
        // TODO(adkit): Session 2/3 — release loaded ads, cancel loads, hide banners and natives.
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

    fun emit(event: AdKitEvent) {
        events.tryEmit(event)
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
        const val DEFAULT_CONSENT_TIMEOUT_MS = 5_000L
        const val LOCAL_CONFIG_WAIT_MS = 1_000L
    }
}
