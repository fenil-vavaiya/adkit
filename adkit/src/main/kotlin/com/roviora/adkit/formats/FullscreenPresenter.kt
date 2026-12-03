package com.roviora.adkit.formats

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardItem
import com.roviora.adkit.AdFormat
import com.roviora.adkit.AdKitEvent
import com.roviora.adkit.analytics.AdKitAnalytics
import com.roviora.adkit.SkipReason
import com.roviora.adkit.config.PreloadMode
import com.roviora.adkit.core.AdKitEngine
import com.roviora.adkit.core.FullscreenFormat
import com.roviora.adkit.core.FullscreenListener
import com.roviora.adkit.rules.GateResult
import com.roviora.adkit.util.CompletionGuard
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.isResumedAndUsable
import com.roviora.adkit.util.isUsable
import com.roviora.adkit.util.mainHandler
import com.roviora.adkit.util.runOnMain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** How a show attempt ended. */
internal sealed class PresentOutcome {
    object Closed : PresentOutcome()
    class NotShown(val reason: SkipReason, val detail: String) : PresentOutcome()
    class ShowFailed(val error: String) : PresentOutcome()
}

internal enum class WaitResult { READY, TIMEOUT, BACKGROUND, DESTROYED }

/**
 * The one show path for interstitial, rewarded, rewarded interstitial and app open:
 * Gatekeeper → optional wait/overlay → FullscreenLock → SDK show → callbacks. Main thread.
 */
internal class FullscreenPresenter(private val e: AdKitEngine) {

    /** Public entry for the three placement-driven formats. [onDone] fires exactly once. */
    fun show(activity: Activity, placement: String, expected: AdFormat, onReward: (() -> Unit)?, onDone: () -> Unit) {
        val done = CompletionGuard("${expected.key}:$placement", onDone)
        val reward = onReward?.let { CompletionGuard("reward:$placement", it) }
        val p = e.config.placements[placement]

        fun finish(why: String, notShown: Boolean) {
            // CONFIG.md §3: a user who chose a rewarded ad is not punished when none can show.
            if (notShown && expected == AdFormat.REWARDED && reward != null && !reward.isCompleted &&
                (p?.rewardIfUnavailable ?: true)
            ) {
                if (reward.complete("reward_if_unavailable")) e.emit(AdKitEvent.Rewarded(placement, granted = true))
            }
            done.complete(why)
        }

        fun skip(reason: SkipReason, detail: String) {
            e.reportSkip(placement, GateResult(reason, detail, p?.format ?: expected))
            finish("SKIP($reason) $detail", notShown = true)
        }

        try {
            if (p?.format != null && p.format != expected) return skip(SkipReason.DISABLED, "placement is ${p.format.key}, not ${expected.key}")
            val unit = p?.unit
            // Lazy and eager units start (or keep) loading on every trigger.
            if (p != null && p.enabled && unit != null && p.preload != PreloadMode.OFF) e.cache.ensure(unit, expected, trigger = true)
            val ready = unit != null && e.cache.isReady(unit)
            val canWait = unit != null && (p?.loadTimeoutMs ?: 0) > 0
            val gate = e.gate(placement, activity, adReady = ready || canWait)
            if (!gate.show) return finish(gate.toString(), notShown = true) // Gatekeeper reported the skip
            checkNotNull(p); checkNotNull(unit)

            e.scope.launch {
                try {
                    if (!e.cache.isReady(unit)) {
                        // load_timeout_ms > 0: wait for one, behind the overlay.
                        e.cache.ensure(unit, expected, trigger = true)
                        e.overlay.show(activity)
                        val w = waitFor(activity, p.loadTimeoutMs, unit)
                        e.overlay.hide()
                        if (w != WaitResult.READY) {
                            return@launch skip(if (w == WaitResult.TIMEOUT) SkipReason.NOT_READY else SkipReason.BUSY, "waited ${p.loadTimeoutMs}ms: $w")
                        }
                    } else if (expected != AdFormat.REWARDED && e.config.fullscreen.loadingOverlayMs > 0) {
                        e.overlay.show(activity)
                        val w = waitFor(activity, e.config.fullscreen.loadingOverlayMs.toLong(), unit = null)
                        e.overlay.hide()
                        if (w != WaitResult.READY) return@launch skip(SkipReason.BUSY, "during loading overlay: $w")
                    }
                    present(activity, placement, unit, expected, reward) { outcome ->
                        when (outcome) {
                            PresentOutcome.Closed -> finish("closed", notShown = false)
                            is PresentOutcome.NotShown -> skip(outcome.reason, outcome.detail)
                            is PresentOutcome.ShowFailed -> finish("show failed: ${outcome.error}", notShown = true)
                        }
                    }
                } catch (t: Throwable) {
                    e.overlay.hide()
                    Logger.e("show ${expected.key} failed", t)
                    finish("error", notShown = true)
                }
            }
        } catch (t: Throwable) {
            Logger.e("show ${expected.key} failed", t)
            finish("error", notShown = true)
        }
    }

    /**
     * Takes the ready ad for [unit] and shows it on [activity] under the full-screen lock.
     * [onEnd] fires exactly once: closed, not shown (BUSY / NOT_READY) or show failed.
     */
    fun present(
        activity: Activity,
        label: String,
        unit: String,
        format: AdFormat,
        reward: CompletionGuard?,
        onEnd: (PresentOutcome) -> Unit,
    ) {
        if (!activity.isResumedAndUsable()) return onEnd(PresentOutcome.NotShown(SkipReason.BUSY, "activity not resumed"))
        if (!e.lock.tryAcquire(label)) return onEnd(PresentOutcome.NotShown(SkipReason.BUSY, "${e.lock.heldBy} is showing"))
        val ad = e.cache.take(unit)
        if (ad == null) {
            e.lock.release(label)
            return onEnd(PresentOutcome.NotShown(SkipReason.NOT_READY, "ad gone (expired?)"))
        }
        val fmt = FullscreenFormat.of(format)
        if (fmt == null) {
            e.lock.release(label)
            return onEnd(PresentOutcome.NotShown(SkipReason.DISABLED, "not a full-screen format"))
        }
        val ended = AtomicBoolean(false)
        var shown = false

        fun end(outcome: PresentOutcome) {
            if (!ended.compareAndSet(false, true)) return
            e.lock.release(label)
            if (shown) e.gatekeeper.recordClosed()
            guard("destroy shown ad") { ad.destroy() }
            e.cache.afterShow(unit) // reload when preload ≠ off
            onEnd(outcome)
        }

        val listener = object : FullscreenListener {
            override fun onShowed() = runOnMain {
                shown = true
                e.gatekeeper.recordShown(label, format, e.config)
                Logger.i("[$label] ${format.key} shown")
                e.emit(AdKitEvent.Shown(label, format, unit))
            }

            override fun onDismissed() = runOnMain {
                e.emit(AdKitEvent.Dismissed(label, format))
                end(PresentOutcome.Closed)
            }

            override fun onFailedToShow(error: FullScreenContentError) = runOnMain {
                val msg = "${error.code}: ${error.message}"
                Logger.w("[$label] failed to show: $msg")
                e.emit(AdKitEvent.ShowFailed(label, format, msg))
                end(PresentOutcome.ShowFailed(msg))
            }

            override fun onImpression() = runOnMain { e.emit(AdKitEvent.Impression(label, format)) }
            override fun onClicked() = runOnMain { e.emit(AdKitEvent.Clicked(label, format)) }
            override fun onPaid(value: AdValue) = runOnMain {
                Logger.d("[$label] paid ${value.valueMicros} ${value.currencyCode} (${value.precisionType})")
                e.emit(AdKitAnalytics.paidEvent(label, format, unit, ad, value))
            }

            override fun onReward(item: RewardItem) = runOnMain {
                if (reward?.complete("earned ${item.amount} ${item.type}") == true) e.emit(AdKitEvent.Rewarded(label))
            }
        }
        try {
            fmt.show(ad, activity, listener)
            // Watchdog (rule 2): if the SDK neither shows nor fails within SHOW_WATCHDOG_MS, end
            // here so onDone fires and the full-screen lock is freed.
            mainHandler.postDelayed({
                if (!shown && !ended.get()) {
                    Logger.w("[$label] no show callback after ${SHOW_WATCHDOG_MS}ms: giving up")
                    end(PresentOutcome.ShowFailed("no show callback"))
                }
            }, SHOW_WATCHDOG_MS)
        } catch (t: Throwable) {
            Logger.e("[$label] show threw", t)
            end(PresentOutcome.ShowFailed("show threw: ${t.message}"))
        }
    }

    /**
     * Waits up to [timeoutMs] for [unit] to be ready (or, with unit = null, just for the time to
     * pass), aborting when the Activity is destroyed or the app goes to the background.
     */
    suspend fun waitFor(activity: Activity, timeoutMs: Long, unit: String?): WaitResult = coroutineScope {
        val result = CompletableDeferred<WaitResult>()
        val owner = activity as? LifecycleOwner
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) result.complete(WaitResult.DESTROYED)
        }
        owner?.lifecycle?.addObserver(observer)
        if (!activity.isUsable()) result.complete(WaitResult.DESTROYED)
        val jobs = buildList {
            add(launch { delay(timeoutMs); result.complete(if (unit == null) WaitResult.READY else WaitResult.TIMEOUT) })
            if (unit != null) add(launch { e.cache.awaitReady(unit); result.complete(WaitResult.READY) })
            add(launch { e.foreground.first { !it }; result.complete(WaitResult.BACKGROUND) })
        }
        try {
            result.await()
        } finally {
            jobs.forEach { it.cancel() }
            owner?.lifecycle?.removeObserver(observer)
        }
    }

    private companion object {
        const val SHOW_WATCHDOG_MS = 15_000L
    }
}
