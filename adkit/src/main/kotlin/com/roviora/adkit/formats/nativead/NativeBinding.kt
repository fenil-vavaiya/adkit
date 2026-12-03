package com.roviora.adkit.formats.nativead

import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import com.roviora.adkit.AdFormat
import com.roviora.adkit.AdKitEvent
import com.roviora.adkit.NativeTemplate
import com.roviora.adkit.R
import com.roviora.adkit.analytics.AdKitAnalytics
import com.roviora.adkit.core.AdKitEngine
import com.roviora.adkit.core.InlineState
import com.roviora.adkit.util.Logger
import com.roviora.adkit.util.guard
import com.roviora.adkit.util.runOnMain
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One native placement bound into a host container for the lifetime of a [LifecycleOwner].
 * Takes an ad from the unit's pool (waiting for one if needed), renders it and keeps it until the
 * owner is destroyed, the container is re-bound to another placement, or ads turn off / premium —
 * then the ad is destroyed and the container collapses. The container is GONE whenever no ad shows.
 * Main thread only.
 */
internal class NativeBinding(
    private val e: AdKitEngine,
    private val container: ViewGroup,
    val owner: LifecycleOwner,
    val placement: String,
    private val template: NativeTemplate,
    private val customLayout: Int,
) {
    private var ad: NativeAd? = null
    private var adView: NativeAdView? = null
    private var waitJob: Job? = null
    private var stateJob: Job? = null
    private var shownUnit: String? = null
    private var destroyed = false

    private val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_DESTROY) destroy() }

    val isShowing: Boolean get() = ad != null

    fun start() {
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
            container.visibility = View.GONE
            return
        }
        owner.lifecycle.addObserver(observer)
        container.visibility = View.GONE
        stateJob = owner.lifecycleScope.launch { e.inlineState.collect { guard("native $placement state") { onState(it) } } }
    }

    private fun onState(st: InlineState) {
        if (destroyed) return
        val block = e.inlineBlock(placement, AdFormat.NATIVE, st)
        val unit = st.config.placements[placement]?.unit
        if (block != null || unit == null) {
            if (block?.hide == true && ad != null) Logger.d("[$placement] native hidden: ${block.reason}")
            release()
            return
        }
        if (ad != null && shownUnit == unit) return // keep the ad on screen
        if (waitJob != null) return
        release()
        waitJob = owner.lifecycleScope.launch {
            try {
                val entry = e.natives.awaitTake(unit)
                show(entry.ad, unit, st)
            } finally {
                waitJob = null
            }
        }
    }

    private fun show(nativeAd: NativeAd, unit: String, st: InlineState) {
        if (destroyed || e.inlineBlock(placement, AdFormat.NATIVE, e.inlineState.value) != null) {
            guard("destroy native") { nativeAd.destroy() }
            return
        }
        val (layout, isTemplate) = resolveLayout(st)
        // Set the event callback before registering, so no impression or paid event is missed.
        nativeAd.adEventCallback = nativeEventCallback(e, placement, unit, nativeAd)
        val view = try {
            NativeRenderer.render(container, layout, nativeAd, isTemplate)
        } catch (t: Throwable) {
            Logger.e("[$placement] native render failed", t)
            null
        }
        if (view == null) {
            Logger.e("[$placement] native layout must have a NativeAdView root (or @id/adkit_native_ad_view) and @id/adkit_native_headline")
            guard("destroy native") { nativeAd.destroy() }
            container.visibility = View.GONE
            return
        }
        container.removeAllViews()
        container.addView(view)
        container.visibility = View.VISIBLE
        ad = nativeAd
        adView = view
        shownUnit = unit
        Logger.d("[$placement] native shown (${if (isTemplate) "template" else "custom layout"})")
    }

    /** Custom layout argument > config `template` (small / medium / a name from AdKitOptions.nativeLayouts) > [template]. */
    private fun resolveLayout(st: InlineState): Pair<Int, Boolean> {
        if (customLayout != 0) return customLayout to false
        return when (val name = st.config.placements[placement]?.template) {
            "small" -> R.layout.adkit_native_small to true
            "medium" -> R.layout.adkit_native_medium to true
            null -> templateLayout(template) to true
            else -> e.options.nativeLayouts[name]?.let { it to false } ?: run {
                Logger.w("[$placement] template '$name' is not in AdKitOptions.nativeLayouts: using ${template.name.lowercase()}")
                templateLayout(template) to true
            }
        }
    }

    private fun templateLayout(t: NativeTemplate) = if (t == NativeTemplate.SMALL) R.layout.adkit_native_small else R.layout.adkit_native_medium

    private fun release() {
        waitJob?.cancel()
        waitJob = null
        adView?.let { v -> guard("native view destroy") { (v.parent as? ViewGroup)?.removeView(v); v.destroy() } }
        ad?.let { a -> guard("native destroy") { a.destroy() } }
        adView = null
        ad = null
        shownUnit = null
        container.visibility = View.GONE
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        stateJob?.cancel()
        release()
        owner.lifecycle.removeObserver(observer)
        if (container.getTag(R.id.adkit_tag_binding) === this) container.setTag(R.id.adkit_tag_binding, null)
    }
}

/** Top-level on purpose: the SDK may keep the callback after the ad is destroyed, so it must not capture a NativeBinding. */
private fun nativeEventCallback(e: AdKitEngine, placement: String, unit: String, ad: NativeAd) = object : NativeAdEventCallback {
    override fun onAdImpression() = runOnMain { e.emit(AdKitEvent.Impression(placement, AdFormat.NATIVE)) }
    override fun onAdClicked() = runOnMain { e.emit(AdKitEvent.Clicked(placement, AdFormat.NATIVE)) }
    override fun onAdPaid(value: AdValue) = runOnMain { e.emit(AdKitAnalytics.paidEvent(placement, AdFormat.NATIVE, unit, ad, value)) }
}
