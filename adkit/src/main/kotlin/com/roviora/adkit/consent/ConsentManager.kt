package com.roviora.adkit.consent

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.isUsable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal data class ConsentState(
    val canRequestAds: Boolean,
    val privacyOptionsRequired: Boolean,
    val status: Int,
    val gatheredThisProcess: Boolean,
    val lastError: String?,
    val debugGeography: Int,
)

/**
 * Google UMP. Consent is gathered once per process (requestConsentInfoUpdate on every launch, as
 * Google requires), the form shown only when required. Nothing in AdKit requests ads until
 * [canRequestAds] is true. All UMP calls happen on the main thread.
 */
internal class ConsentManager(
    context: Context,
    private val admobAppId: String,
    private val testDeviceIds: List<String>,
    private val isDebuggable: Boolean,
) {
    private val app = context.applicationContext
    // Lazy: opening prefs / UMP touches disk, so the engine warms both on IO (see [warm]).
    private val prefs by lazy { app.getSharedPreferences("adkit_state", Context.MODE_PRIVATE) }
    private val info: ConsentInformation? by lazy { guard("UMP getConsentInformation") { UserMessagingPlatform.getConsentInformation(app) } }

    @Volatile
    private var warmed = false

    private var inFlight: CompletableDeferred<Unit>? = null
    private var gathered = false
    private var lastError: String? = null

    // Placeholder until [warm] has read UMP's cached answer off the main thread.
    private val _state = MutableStateFlow(
        ConsentState(false, false, ConsentInformation.ConsentStatus.UNKNOWN, false, null, ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_DISABLED)
    )
    val state: StateFlow<ConsentState> = _state

    /** Cached from the previous launch until this launch's update completes (UMP behaviour). */
    // Before [warm] ran (on IO) the published placeholder answers, so the main thread never opens UMP.
    val canRequestAds: Boolean
        get() = if (!warmed) _state.value.canRequestAds else guard("UMP canRequestAds") { info?.canRequestAds() } ?: false

    val privacyOptionsRequired: Boolean
        get() = if (!warmed) _state.value.privacyOptionsRequired else guard("UMP privacy status") {
            info?.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        } ?: false

    /** UMP debug geography (DebugGeography int); only honoured in debuggable hosts. */
    var debugGeography: Int
        get() = prefs.getInt(KEY_DEBUG_GEO, ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_DISABLED)
        set(value) = prefs.edit { putInt(KEY_DEBUG_GEO, value) }

    /**
     * Updates consent info (bounded by [infoTimeoutMs]) and shows the form if required (not bounded:
     * the user is interacting with it). Concurrent callers share one run. Never throws. Main thread.
     */
    suspend fun gather(activity: Activity, infoTimeoutMs: Long) {
        inFlight?.let { it.await(); return }
        if (gathered) return
        val run = CompletableDeferred<Unit>()
        inFlight = run
        try {
            // UMP reads disk the first time; usually already warmed on IO by the engine.
            withContext(Dispatchers.IO) { warm() }
            val ci = info ?: return
            val updated = withTimeoutOrNull(infoTimeoutMs) { requestUpdate(ci, activity) } ?: false.also {
                lastError = "consent info update timed out after ${infoTimeoutMs}ms (still listening)"
                Logger.w(lastError!!)
            }
            if (updated && activity.isUsable()) {
                loadAndShowIfRequired(activity)
                gathered = true
            }
            Logger.i("Consent: canRequestAds=$canRequestAds status=${ci.consentStatus} privacyOptions=$privacyOptionsRequired")
        } catch (t: Throwable) {
            lastError = "consent failed: ${t.message}"
            Logger.e("Consent gathering failed", t)
        } finally {
            inFlight = null
            publish()
            run.complete(Unit)
        }
    }

    fun showPrivacyOptions(activity: Activity, onDismissed: () -> Unit) {
        if (!activity.isUsable()) { onDismissed(); return }
        try {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { error ->
                error?.let { lastError = "privacy options: ${it.message}" }
                publish()
                onDismissed()
            }
        } catch (t: Throwable) {
            Logger.e("showPrivacyOptionsForm failed", t)
            onDismissed()
        }
    }

    /** Debug only: forget consent so the next gather shows the form again. */
    fun reset() {
        guard("UMP reset") { info?.reset() }
        gathered = false
        lastError = null
        publish()
    }

    /** Background thread: opens UMP's consent info and prefs (both read disk), then publishes the cached state. */
    fun warm() {
        info
        prefs
        warmed = true
        publish()
    }

    fun publish() {
        _state.value = snapshot()
    }

    private fun snapshot() = ConsentState(
        canRequestAds = canRequestAds,
        privacyOptionsRequired = privacyOptionsRequired,
        status = guard("UMP status") { info?.consentStatus } ?: ConsentInformation.ConsentStatus.UNKNOWN,
        gatheredThisProcess = gathered,
        lastError = lastError,
        debugGeography = debugGeography,
    )

    private suspend fun requestUpdate(ci: ConsentInformation, activity: Activity): Boolean =
        suspendCancellableCoroutine { cont ->
            val params = ConsentRequestParameters.Builder()
                .setAdMobAppId(admobAppId)
                .apply {
                    if (isDebuggable) {
                        val debug = ConsentDebugSettings.Builder(app)
                            .setDebugGeography(debugGeography)
                            .apply { testDeviceIds.forEach { addTestDeviceHashedId(it) } }
                            .build()
                        setConsentDebugSettings(debug)
                    }
                }
                .build()
            ci.requestConsentInfoUpdate(
                activity,
                params,
                {
                    if (cont.isActive) {
                        cont.resume(true)
                    } else {
                        // Answer arrived after the splash budget: still publish it so the SDK can
                        // start this launch. A required form waits for the next gather.
                        Logger.i("Consent info arrived late: canRequestAds=$canRequestAds")
                        lastError = null
                        publish()
                    }
                },
                { error ->
                    lastError = "consent info update: ${error.message}"
                    Logger.w(lastError!!)
                    if (cont.isActive) cont.resume(false) else publish()
                },
            )
        }

    private suspend fun loadAndShowIfRequired(activity: Activity) = suspendCancellableCoroutine { cont ->
        UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { error ->
            error?.let { lastError = "consent form: ${it.message}"; Logger.w(lastError!!) }
            if (cont.isActive) cont.resume(Unit)
        }
    }

    private companion object {
        const val KEY_DEBUG_GEO = "consent_debug_geography"
    }
}
