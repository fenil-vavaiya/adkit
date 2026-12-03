package com.roviora.adkit.formats.interstitial

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import com.roviora.adkit.AdFormat
import com.roviora.adkit.core.FullscreenFormat
import com.roviora.adkit.core.FullscreenListener
import com.roviora.adkit.core.typed

/** Next-Gen InterstitialAd (developers.google.com/admob/android/next-gen). */
internal object InterstitialFormat : FullscreenFormat {
    override val format: AdFormat = AdFormat.INTERSTITIAL

    override fun startLoad(adUnitId: String, callback: AdLoadCallback<Ad>) {
        InterstitialAd.load(AdRequest.Builder(adUnitId).build(), callback.typed())
    }

    override fun show(ad: Ad, activity: Activity, listener: FullscreenListener) {
        ad as InterstitialAd
        ad.adEventCallback = object : InterstitialAdEventCallback {
            override fun onAdShowedFullScreenContent() = listener.onShowed()
            override fun onAdDismissedFullScreenContent() = listener.onDismissed()
            override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) =
                listener.onFailedToShow(fullScreenContentError)
            override fun onAdImpression() = listener.onImpression()
            override fun onAdClicked() = listener.onClicked()
            override fun onAdPaid(value: AdValue) = listener.onPaid(value)
        }
        ad.show(activity)
    }
}
