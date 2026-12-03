package com.roviora.adkit.formats.banner

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRefreshCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.roviora.adkit.AdFormat
import com.roviora.adkit.AdKitDebugApi
import com.roviora.adkit.AdKitEvent
import com.roviora.adkit.R
import com.roviora.adkit.UnitCacheInfo
import com.roviora.adkit.analytics.AdKitAnalytics
import com.roviora.adkit.config.BannerSize
import com.roviora.adkit.config.Collapsible
import com.roviora.adkit.config.PlacementConfig
import com.roviora.adkit.core.AdKitEngine
import com.roviora.adkit.core.InlineState
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.runOnMain
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * One banner placement bound into a host container for the lifetime of a [LifecycleOwner].
 *
 * - Size from the placement: anchored adaptive (current orientation, container width), 320×50 or
 *   300×250. Collapsible top/bottom adds Google's `collapsible` extra (Google demand only).
 * - reserve_space: while loading, the container keeps the banner's height; on no fill, ads off,
 *   premium or a disabled placement it collapses (GONE) — never an empty box.
 * - Reacts live to [AdKitEngine.inlineState] (config, premium, consent, SDK ready).
 * - The Next-Gen AdView has no pause/resume: the SDK refreshes only while the banner is visible.
 *   AdKit retries failed loads only while the owner is STARTED and destroys the AdView in onDestroy.
 *
 * Main thread only.
 */
internal class BannerBinding(
    private val e: AdKitEngine,
    private val container: ViewGroup,
    val owner: LifecycleOwner,
    val placement: String,
) {
    private var adView: AdView? = null
    private var signature: String? = null
    private var loadJob: Job? = null
    private var stateJob: Job? = null
    private var state = "EMPTY"
    private var loadedAt = 0L
    private var waterfallIndex: Int? = null
    private var adUnitId: String? = null
    private var attempt = 0
    private var retryAt = 0L
    private var lastError: String? = null
    private var unit: String = placement
    private var destroyed = false

    private val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) destroy() }

    fun start() {
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            collapse()
            return
        }
        e.banners += this
        owner.lifecycle.addObserver(observer)
        stateJob = owner.lifecycleScope.launch { e.inlineState.collect { guard("banner $placement state") { onState(it) } } }
    }

    private fun onState(st: InlineState) {
        if (destroyed) return
        val p = st.config.placements[placement]
        val block = e.inlineBlock(placement, AdFormat.BANNER, st)
        when {
            block?.hide == true || p == null -> {
                if (adView != null || state != "BLOCKED") Logger.d("[$placement] banner hidden: ${block?.reason}")
                teardown()
                state = "BLOCKED"
                lastError = "blocked: ${block?.reason}"
                collapse()
            }
            block != null -> {
                // Consent / SDK pending: keep the space if asked to, but don't request yet.
                state = "WAITING"
                lastError = block.reason
                if (adView != null || loadJob != null) {
                    // Consent was withdrawn under a live banner: destroy it (its auto-refresh would
                    // keep requesting ads) and collapse rather than leave an empty box.
                    Logger.d("[$placement] banner removed: ${block.reason}")
                    teardown()
                    collapse()
                } else if (p.reserveSpace) reserve(sizeFor(p))
            }
            else -> {
                val sig = "${p.unit}|${p.size}|${p.collapsible}|${st.simulateNoFill}|${e.bannerWaterfall(p.unit!!, p.size != BannerSize.ADAPTIVE_ANCHORED)}"
                if (sig == signature && (adView != null || loadJob != null)) return
                teardown()
                signature = sig
                load(p)
            }
        }
    }

    private fun load(p: PlacementConfig) {
        unit = p.unit ?: placement
        val fixed = p.size != BannerSize.ADAPTIVE_ANCHORED
        attempt = 0
        loadJob = owner.lifecycleScope.launch {
            val size = sizeFor(p)
            if (p.reserveSpace) reserve(size) else collapse()
            val view = AdView(container.context).apply {
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                }
            }
            adView = view
            container.removeAllViews()
            container.addView(view)
            while (true) {
                owner.lifecycle.withStarted { } // retry only while the screen is visible
                val ids = e.bannerWaterfall(unit, fixed)
                if (ids.isEmpty()) {
                    lastError = "no ad unit IDs"
                    state = "FAILED"
                    collapse()
                    return@launch
                }
                state = "LOADING"
                e.emit(AdKitEvent.LoadStarted(unit, AdFormat.BANNER, attempt + 1))
                val started = SystemClock.elapsedRealtime()
                var error = "no fill"
                for ((index, id) in ids.withIndex()) {
                    val result = loadOne(view, id, size, p.collapsible)
                    if (result == null) {
                        state = "READY"
                        loadedAt = SystemClock.elapsedRealtime()
                        waterfallIndex = index
                        adUnitId = id
                        attempt = 0
                        lastError = null
                        retryAt = 0
                        show(size)
                        Logger.d("[$placement] banner loaded from waterfall[$index] (${size.width}x${size.height}, collapsible=${view.getBannerAd()?.isCollapsible()})")
                        e.emit(AdKitEvent.Loaded(unit, AdFormat.BANNER, index, loadedAt - started))
                        return@launch
                    }
                    error = "[$index] $result"
                    Logger.d("[$placement] banner waterfall[$index] failed: $result")
                }
                // Every ID failed: never leave an empty box.
                collapse()
                attempt++
                lastError = error
                val retry = e.config.retry
                val max = retry.maxAttempts.coerceAtLeast(1)
                if (attempt >= max) {
                    state = "FAILED"
                    Logger.w("[$placement] banner failed $max times: collapsed until the config or screen changes")
                    e.emit(AdKitEvent.LoadFailed(unit, AdFormat.BANNER, error, attempt, null))
                    return@launch
                }
                val wait = (retry.baseDelayMs shl (attempt - 1).coerceAtMost(20)).coerceAtMost(retry.maxDelayMs)
                state = "BACKOFF"
                retryAt = SystemClock.elapsedRealtime() + wait
                e.emit(AdKitEvent.LoadFailed(unit, AdFormat.BANNER, error, attempt, wait))
                delay(wait)
                retryAt = 0
                // Stay collapsed while retrying: re-opening the space for a likely no-fill would make the layout jump.
            }
        }
    }

    /**
     * Loads [id] into [view]. Null on success, else the error. The SDK may keep the callbacks
     * after the ad is destroyed (delayed refresh tasks), so none of them reference this binding
     * (and through it the Activity): the load callback lets go of the coroutine once it fires.
     */
    private suspend fun loadOne(view: AdView, id: String, size: AdSize, collapsible: Collapsible): String? {
        val label = placement
        val unitKey = unit
        val engine = e
        return suspendCancellableCoroutine { cont ->
            val slot = AtomicReference<CancellableContinuation<String?>?>(cont)
            cont.invokeOnCancellation { slot.set(null) }
            try {
                val builder = BannerAdRequest.Builder(id, size)
                if (collapsible != Collapsible.OFF) {
                    builder.setGoogleExtrasBundle(Bundle().apply { putString("collapsible", collapsible.key) })
                }
                view.loadAd(builder.build(), object : AdLoadCallback<BannerAd> {
                    override fun onAdLoaded(ad: BannerAd) {
                        // Google: set the callbacks in onAdLoaded, before the banner is shown.
                        ad.adEventCallback = bannerEventCallback(engine, label, unitKey, ad)
                        ad.bannerAdRefreshCallback = bannerRefreshCallback(label)
                        slot.getAndSet(null)?.let { if (it.isActive) it.resume(null) }
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        slot.getAndSet(null)?.let { if (it.isActive) it.resume("${adError.code}: ${adError.message}") }
                    }
                })
            } catch (t: Throwable) {
                slot.getAndSet(null)?.let { if (it.isActive) it.resume("load threw: ${t.message ?: t.javaClass.simpleName}") }
            }
        }
    }

    private fun sizeFor(p: PlacementConfig): AdSize = when (p.size) {
        BannerSize.BANNER_320X50 -> AdSize.BANNER
        BannerSize.MEDIUM_RECTANGLE -> AdSize.MEDIUM_RECTANGLE
        BannerSize.ADAPTIVE_ANCHORED -> {
            val metrics = container.resources.displayMetrics
            val px = container.width.takeIf { it > 0 }
                ?: (container.parent as? View)?.width?.takeIf { it > 0 }
                ?: metrics.widthPixels
            AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(container.context, (px / metrics.density).toInt())
        }
    }

    private fun reserve(size: AdSize) {
        container.minimumHeight = size.getHeightInPixels(container.context)
        container.visibility = View.VISIBLE
    }

    private fun show(size: AdSize) {
        container.minimumHeight = size.getHeightInPixels(container.context)
        container.visibility = View.VISIBLE
    }

    private fun collapse() {
        container.minimumHeight = 0
        container.visibility = View.GONE
    }

    private fun teardown() {
        loadJob?.cancel()
        loadJob = null
        signature = null
        adView?.let { v ->
            guard("banner destroy") {
                (v.parent as? ViewGroup)?.removeView(v)
                v.destroy()
            }
        }
        adView = null
        waterfallIndex = null
        adUnitId = null
        retryAt = 0
        state = "EMPTY"
    }

    /** Lifecycle end, or the container was re-bound to another placement. */
    fun destroy() {
        if (destroyed) return
        destroyed = true
        stateJob?.cancel()
        teardown()
        owner.lifecycle.removeObserver(observer)
        e.banners -= this
        if (container.getTag(R.id.adkit_tag_binding) === this) container.setTag(R.id.adkit_tag_binding, null)
    }

    @OptIn(AdKitDebugApi::class)
    fun info(): UnitCacheInfo = UnitCacheInfo(
        unit = "$unit · $placement",
        format = AdFormat.BANNER,
        state = state,
        ageMs = if (state == "READY") SystemClock.elapsedRealtime() - loadedAt else null,
        waterfallIndex = waterfallIndex,
        adUnitId = adUnitId,
        attempt = attempt,
        retryInMs = if (retryAt > 0) (retryAt - SystemClock.elapsedRealtime()).coerceAtLeast(0) else null,
        lastError = lastError,
    )
}

// Top-level on purpose: they must not capture a BannerBinding (the SDK can outlive it).

private fun bannerEventCallback(e: AdKitEngine, placement: String, unit: String, ad: BannerAd) = object : BannerAdEventCallback {
    override fun onAdImpression() = runOnMain { e.emit(AdKitEvent.Impression(placement, AdFormat.BANNER)) }
    override fun onAdClicked() = runOnMain { e.emit(AdKitEvent.Clicked(placement, AdFormat.BANNER)) }
    override fun onAdPaid(value: AdValue) = runOnMain { e.emit(AdKitAnalytics.paidEvent(placement, AdFormat.BANNER, unit, ad, value)) }
}

private fun bannerRefreshCallback(placement: String) = object : BannerAdRefreshCallback {
    override fun onAdRefreshed() = Logger.d("[$placement] banner refreshed")
    override fun onAdFailedToRefresh(adError: LoadAdError) =
        Logger.d("[$placement] banner refresh failed (previous ad stays): ${adError.code}")
}
