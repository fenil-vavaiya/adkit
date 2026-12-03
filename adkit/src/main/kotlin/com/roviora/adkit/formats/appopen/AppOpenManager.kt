package com.roviora.adkit.formats.appopen

import android.app.Activity
import android.os.SystemClock
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.withResumed
import com.roviora.adkit.AdFormat
import com.roviora.adkit.SkipReason
import com.roviora.adkit.core.AdKitEngine
import com.roviora.adkit.formats.FullscreenPresenter
import com.roviora.adkit.formats.PresentOutcome
import com.roviora.adkit.formats.WaitResult
import com.roviora.adkit.rules.GateResult
import com.roviora.adkit.util.Logger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * App open ads. Resume: ProcessLifecycleOwner reports the return to foreground, then the next
 * resumed Activity (ActivityLifecycleCallbacks) is where the ad may show. Cold start: [coldStart]
 * from runSplash. Main thread.
 */
internal class AppOpenManager(private val e: AdKitEngine, private val presenter: FullscreenPresenter) {
    private var seenFirstStart = false
    private var pendingBackgroundMs: Long? = null
    private var pendingSince = 0L
    private var suppressNext = false
    private var coldStartDone = false

    /** Host is about to launch a picker / share sheet / billing: skip the app open on the next return. */
    fun suppressNextAppOpen() {
        suppressNext = true
        Logger.d("app open: next return suppressed")
    }

    /** Process came to the foreground after [backgroundMs] away. The first start is the cold start. */
    fun onAppForeground(backgroundMs: Long) {
        if (!seenFirstStart) {
            seenFirstStart = true
            return
        }
        pendingBackgroundMs = backgroundMs
        pendingSince = SystemClock.elapsedRealtime()
        e.activities.currentResumed?.let { onActivityResumed(it) }
    }

    fun onActivityResumed(activity: Activity) {
        val background = pendingBackgroundMs
        if (background == null) {
            // Back without ever leaving the foreground (e.g. a picker shown over us): the
            // suppression was for this return, so it must not swallow a later, genuine one.
            if (suppressNext) {
                suppressNext = false
                Logger.d("[$LABEL] suppression cleared: returned without going to the background")
            }
            return
        }
        val screen = activity.javaClass.simpleName
        // A return that first landed on an excluded screen (splash) may show on the next screen,
        // but only right after it: never minutes later, in the middle of use.
        val window = maxOf(5_000L, e.config.appOpen.coldStartTimeoutMs + 2_000L)
        if (SystemClock.elapsedRealtime() - pendingSince > window) {
            pendingBackgroundMs = null
            suppressNext = false
            Logger.d("[$LABEL] return expired on excluded screens: no app open")
            return
        }
        if (screen in e.config.appOpen.excludedScreens) {
            // Never here — but the return is still pending for the next screen (e.g. splash → main).
            Logger.d("[$LABEL] $screen is excluded: waiting for the next screen")
            return
        }
        pendingBackgroundMs = null
        val suppressed = suppressNext
        suppressNext = false // consumed by this return, whatever the outcome
        val unit = e.config.appOpen.unit
        val ready = unit != null && e.cache.isReady(unit)
        val result = e.gatekeeper.evaluateAppOpen(
            e.config, e.gateContext(activity, adReady = ready), screen, suppressed, background,
        )
        if (!result.show) {
            e.reportSkip(LABEL, result)
            if (result.reason == SkipReason.NOT_READY && unit != null) e.cache.ensure(unit, AdFormat.APP_OPEN, trigger = true)
            return
        }
        presenter.present(activity, LABEL, unit!!, AdFormat.APP_OPEN, reward = null) { outcome -> report(outcome) }
    }

    /**
     * Cold-start app open inside runSplash. Waits for an ad only within [remainingMs]; returns
     * after the ad closed, or right away when there is none. Excluded screens apply to resume only:
     * the splash is where a cold-start ad belongs.
     */
    suspend fun coldStart(activity: Activity, remainingMs: () -> Long) {
        // Only the process's first splash is a cold start; a splash re-created on a warm return
        // is handled by the resume rules (min_background_sec, cooldowns…).
        if (coldStartDone || pendingBackgroundMs != null) return
        coldStartDone = true
        val ao = e.config.appOpen
        val unit = ao.unit ?: return
        if (!ao.onColdStart) return
        val pre = e.gatekeeper.evaluateAppOpen(e.config, e.gateContext(activity, adReady = true).copy(activityResumed = true), null, false, null)
        if (!pre.show) return e.reportSkip(LABEL, pre)
        e.cache.ensure(unit, AdFormat.APP_OPEN, trigger = true)
        if (!e.cache.isReady(unit)) {
            val left = remainingMs()
            val w = if (left > 0) presenter.waitFor(activity, left, unit) else WaitResult.TIMEOUT
            if (w != WaitResult.READY) {
                return e.reportSkip(LABEL, GateResult(if (w == WaitResult.TIMEOUT) SkipReason.NOT_READY else SkipReason.BUSY, "cold start: $w", AdFormat.APP_OPEN))
            }
        }
        (activity as? LifecycleOwner)?.let { owner ->
            withTimeoutOrNull(remainingMs().coerceAtLeast(1)) { owner.withResumed { } }
        }
        val final = e.gatekeeper.evaluateAppOpen(e.config, e.gateContext(activity, adReady = e.cache.isReady(unit)), null, false, null)
        if (!final.show) return e.reportSkip(LABEL, final)
        suspendCancellableCoroutine { cont ->
            presenter.present(activity, LABEL, unit, AdFormat.APP_OPEN, reward = null) { outcome ->
                report(outcome)
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }

    private fun report(outcome: PresentOutcome) {
        if (outcome is PresentOutcome.NotShown) e.reportSkip(LABEL, GateResult(outcome.reason, outcome.detail, AdFormat.APP_OPEN))
    }

    companion object {
        const val LABEL = "app_open"
    }
}
