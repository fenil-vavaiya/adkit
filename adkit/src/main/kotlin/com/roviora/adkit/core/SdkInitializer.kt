package com.roviora.adkit.core

import android.content.Context
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.common.RequestConfiguration
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.roviora.adkit.util.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal enum class SdkState { NOT_STARTED, INITIALIZING, READY, FAILED }

/**
 * Initialises the GMA Next-Gen SDK once, on a background thread (Google: calling it on the main
 * thread may ANR), and only after consent allows ad requests. Mediation adapters (Meta) are
 * initialised by the SDK itself during this call; Google's Meta guide requires no extra code.
 */
internal class SdkInitializer(
    private val context: Context,
    private val appId: String,
    private val testDeviceIds: List<String>,
    private val scope: CoroutineScope,
    /** Runs on the init thread right before `MobileAds.initialize` (mediation network settings). */
    private val beforeInit: () -> Unit = {},
    private val onInitialized: (Map<String, String>) -> Unit,
) {
    private val started = AtomicBoolean(false)
    private val ready = CompletableDeferred<Boolean>()
    private val _state = MutableStateFlow(SdkState.NOT_STARTED)
    val state: StateFlow<SdkState> = _state

    val isReady: Boolean get() = _state.value == SdkState.READY

    /** Starts initialisation if [consentAllows]; safe to call repeatedly. */
    fun initializeIfAllowed(consentAllows: Boolean) {
        if (!consentAllows) {
            Logger.d("SDK init deferred: consent does not allow ad requests yet")
            return
        }
        if (!started.compareAndSet(false, true)) return
        _state.value = SdkState.INITIALIZING
        scope.launch(Dispatchers.IO) {
            try {
                try { beforeInit() } catch (t: Throwable) { Logger.w("pre-init settings failed", t) }
                val requestConfig = RequestConfiguration.Builder()
                    .setTestDeviceIds(testDeviceIds)
                    .build()
                // Next-Gen: request configuration goes in InitializationConfig; calling
                // MobileAds.setRequestConfiguration before initialize() throws.
                val config = InitializationConfig.Builder(appId)
                    .setRequestConfiguration(requestConfig)
                    .build()
                MobileAds.initialize(context.applicationContext, config) { status ->
                    val adapters = status.adapterStatusMap.mapValues { (_, s) -> "${s.initializationState} (${s.latency}ms) ${s.description}".trim() }
                    adapters.forEach { (name, s) -> Logger.i("Adapter $name: $s") }
                    _state.value = SdkState.READY
                    ready.complete(true)
                    onInitialized(adapters)
                }
            } catch (t: Throwable) {
                Logger.e("GMA Next-Gen SDK init failed", t)
                _state.value = SdkState.FAILED
                started.set(false) // allow a later retry
                ready.complete(false)
            }
        }
    }

    suspend fun awaitReady(): Boolean = ready.await()
}
