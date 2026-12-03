package com.roviora.adkit

import com.roviora.adkit.config.AdKitConfig
import com.roviora.adkit.rules.CapStore
import com.roviora.adkit.rules.CounterStore
import com.roviora.adkit.rules.GateContext
import com.roviora.adkit.rules.Gatekeeper
import com.roviora.adkit.rules.MemoryStore
import com.roviora.adkit.rules.SessionTracker
import com.roviora.adkit.util.FakeClock

/** One simulated trigger. [shown] = the Gatekeeper said SHOW (the simulated ad is shown and closed at once). */
@AdKitDebugApi
public data class SimulatorResult(
    val index: Int,
    val placement: String,
    val shown: Boolean,
    val reason: SkipReason?,
    val detail: String,
    val counter: Int?,
    val sessionNumber: Long,
    val sessionShows: Int,
    val dayShows: Int,
    val timeMillis: Long,
)

/**
 * The real Gatekeeper over a fake clock and in-memory stores, fed by the live resolved config.
 * No ads are requested. Created by [AdKit.createSimulator]; not thread-safe (use from the main thread).
 */
@AdKitDebugApi
public class AdKitSimulator internal constructor(
    private val configProvider: () -> AdKitConfig,
    private val appVersionCode: Long,
) {
    private val clock = FakeClock()
    private val store = MemoryStore()
    private val sessions = SessionTracker(clock, store) { configProvider().sessionTimeoutMin }
    private val gatekeeper = Gatekeeper(clock, sessions, CounterStore(store), CapStore(store))
    private var index = 0

    public var premium: Boolean = false
    public var consentAllowed: Boolean = true
    public var adReady: Boolean = true

    init {
        sessions.becomeNewUser()
    }

    public val nowMillis: Long get() = clock.now()
    public val sessionNumber: Long get() = sessions.sessionNumber

    /** Full-screen placements (interstitial, rewarded interstitial, rewarded) in the current config. */
    public fun placements(): List<String> = configProvider().placements.values
        .filter { it.format == AdFormat.INTERSTITIAL || it.format == AdFormat.REWARDED_INTERSTITIAL || it.format == AdFormat.REWARDED }
        .map { it.name }

    public fun trigger(placement: String): SimulatorResult {
        val config = configProvider()
        val ctx = GateContext(consentAllowed, premium, appVersionCode, busy = false, activityResumed = true, adReady = adReady)
        val r = gatekeeper.evaluate(placement, config, ctx)
        if (r.show && r.format != null) {
            gatekeeper.recordShown(placement, r.format, config)
            gatekeeper.recordClosed()
        }
        index++
        return SimulatorResult(
            index = index,
            placement = placement,
            shown = r.show,
            reason = r.reason,
            detail = r.detail,
            counter = r.counter,
            sessionNumber = sessions.sessionNumber,
            sessionShows = gatekeeper.sessionShows(),
            dayShows = gatekeeper.dayShows(),
            timeMillis = clock.now(),
        )
    }

    public fun advanceSeconds(seconds: Long) {
        clock.advanceBy(seconds * 1000)
    }

    /** Jumps to 09:00 tomorrow and starts a new session (the app was closed overnight). */
    public fun nextDay() {
        clock.nextDay()
        sessions.newSession()
    }

    public fun newSession() {
        sessions.newSession()
    }

    /** Wipes counters, caps and session history: a fresh install in session 1. */
    public fun becomeNewUser() {
        gatekeeper.counters.clearAll()
        gatekeeper.caps.clearAll()
        sessions.becomeNewUser()
        index = 0
    }
}
