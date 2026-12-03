package com.roviora.adkit.core

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardItem
import com.roviora.adkit.AdFormat
import com.roviora.adkit.formats.appopen.AppOpenFormat
import com.roviora.adkit.formats.interstitial.InterstitialFormat
import com.roviora.adkit.formats.rewarded.RewardedFormat
import com.roviora.adkit.formats.rewardedinterstitial.RewardedInterstitialFormat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Outcome of one ad request. */
internal sealed class LoadOutcome {
    class Loaded(val ad: Ad) : LoadOutcome()
    class Failed(val error: String, val noFill: Boolean) : LoadOutcome()
}

/** Show-time callbacks, already marshalled to the main thread by the caller. */
internal interface FullscreenListener {
    fun onShowed()
    fun onDismissed()
    fun onFailedToShow(error: FullScreenContentError)
    fun onImpression()
    fun onClicked()
    fun onPaid(value: AdValue)
    fun onReward(item: RewardItem)
}

/**
 * Glue for one Next-Gen full-screen format: `X.load(AdRequest, AdLoadCallback<X>)`,
 * `x.adEventCallback = …`, `x.show(activity[, OnUserEarnedRewardListener])`.
 * Callbacks may arrive on any thread; callers re-dispatch to main.
 */
internal interface FullscreenFormat {
    val format: AdFormat
    fun startLoad(adUnitId: String, callback: AdLoadCallback<Ad>)
    fun show(ad: Ad, activity: Activity, listener: FullscreenListener)

    companion object {
        fun of(format: AdFormat): FullscreenFormat? = when (format) {
            AdFormat.INTERSTITIAL -> InterstitialFormat
            AdFormat.REWARDED -> RewardedFormat
            AdFormat.REWARDED_INTERSTITIAL -> RewardedInterstitialFormat
            AdFormat.APP_OPEN -> AppOpenFormat
            AdFormat.BANNER, AdFormat.NATIVE -> null
        }
    }
}

/** Requests one ad. Suspends until the SDK answers; never throws. */
internal suspend fun FullscreenFormat.load(adUnitId: String): LoadOutcome = suspendCancellableCoroutine { cont ->
    try {
        startLoad(adUnitId, object : AdLoadCallback<Ad> {
            override fun onAdLoaded(ad: Ad) {
                if (cont.isActive) cont.resume(LoadOutcome.Loaded(ad)) else runCatching { ad.destroy() }
            }

            override fun onAdFailedToLoad(adError: LoadAdError) {
                if (cont.isActive) {
                    cont.resume(LoadOutcome.Failed("${adError.code}: ${adError.message}", adError.code == LoadAdError.ErrorCode.NO_FILL))
                }
            }
        })
    } catch (t: Throwable) {
        if (cont.isActive) cont.resume(LoadOutcome.Failed("load threw: ${t.message ?: t.javaClass.simpleName}", false))
    }
}

/** Adapts a typed SDK load callback to the untyped one used by the cache. */
@Suppress("UNCHECKED_CAST")
internal fun <T : Ad> AdLoadCallback<Ad>.typed(): AdLoadCallback<T> = this as AdLoadCallback<T>
