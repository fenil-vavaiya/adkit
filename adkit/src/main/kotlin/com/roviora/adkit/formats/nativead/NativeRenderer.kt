package com.roviora.adkit.formats.nativead

import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.RatingBar
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import com.roviora.adkit.R

/**
 * Inflates a native layout (AdKit template or the host's own, see README "Native view-ID
 * contract"), fills the assets, applies theme colours to AdKit templates and registers the ad.
 */
internal object NativeRenderer {

    /** Returns the registered [NativeAdView], or null if the layout breaks the contract. */
    fun render(parent: ViewGroup, layoutRes: Int, ad: NativeAd, isTemplate: Boolean): NativeAdView? {
        val root = LayoutInflater.from(parent.context).inflate(layoutRes, parent, false)
        val adView = root as? NativeAdView ?: root.findViewById(R.id.adkit_native_ad_view) ?: return null

        val headline = adView.findViewById<TextView>(R.id.adkit_native_headline) ?: return null
        val body = adView.findViewById<TextView?>(R.id.adkit_native_body)
        val cta = adView.findViewById<TextView?>(R.id.adkit_native_cta)
        val icon = adView.findViewById<ImageView?>(R.id.adkit_native_icon)
        val advertiser = adView.findViewById<TextView?>(R.id.adkit_native_advertiser)
        val rating = adView.findViewById<RatingBar?>(R.id.adkit_native_star_rating)
        val media = adView.findViewById<MediaView?>(R.id.adkit_native_media)

        headline.text = ad.headline
        adView.headlineView = headline
        body?.let { v -> v.setAsset(ad.body); adView.bodyView = v }
        cta?.let { v -> v.setAsset(ad.callToAction); adView.callToActionView = v }
        advertiser?.let { v -> v.setAsset(ad.advertiser ?: ad.store); adView.advertiserView = v }
        icon?.let { v ->
            val drawable = ad.icon?.drawable
            v.setImageDrawable(drawable)
            v.visibility = if (drawable == null) View.GONE else View.VISIBLE
            adView.iconView = v
        }
        rating?.let { v ->
            val stars = ad.starRating
            if (stars != null && stars > 0) { v.rating = stars.toFloat(); v.visibility = View.VISIBLE } else v.visibility = View.GONE
            adView.starRatingView = v
        }
        media?.imageScaleType = ImageView.ScaleType.CENTER_CROP

        if (isTemplate) applyTheme(adView)
        // Registration records impressions and clicks and adds the AdChoices overlay.
        adView.registerNativeAd(ad, media)
        return adView
    }

    private fun TextView.setAsset(value: String?) {
        text = value
        visibility = if (value.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun applyTheme(adView: NativeAdView) {
        val ctx = adView.context
        val bg = ctx.themeColor(R.attr.adkit_nativeBackground, com.google.android.material.R.attr.colorSurface, android.R.attr.colorBackground, R.color.adkit_native_background)
        val text = ctx.themeColor(R.attr.adkit_nativeTextPrimary, com.google.android.material.R.attr.colorOnSurface, android.R.attr.textColorPrimary, R.color.adkit_native_text_primary)
        val text2 = ctx.themeColor(R.attr.adkit_nativeTextSecondary, com.google.android.material.R.attr.colorOnSurfaceVariant, android.R.attr.textColorSecondary, R.color.adkit_native_text_secondary)
        val ctaBg = ctx.themeColor(R.attr.adkit_nativeCtaBackground, androidx.appcompat.R.attr.colorPrimary, android.R.attr.colorAccent, R.color.adkit_native_cta_background)
        val ctaText = ctx.themeColor(R.attr.adkit_nativeCtaText, com.google.android.material.R.attr.colorOnPrimary, 0, R.color.adkit_native_cta_text)
        val badgeBg = ctx.themeColor(R.attr.adkit_nativeBadgeBackground, 0, 0, R.color.adkit_native_badge_background)
        val badgeText = ctx.themeColor(R.attr.adkit_nativeBadgeText, 0, 0, R.color.adkit_native_badge_text)

        adView.findViewById<View?>(R.id.adkit_native_root)?.setBackgroundColor(bg)
        adView.findViewById<TextView?>(R.id.adkit_native_headline)?.setTextColor(text)
        adView.findViewById<TextView?>(R.id.adkit_native_body)?.setTextColor(text2)
        adView.findViewById<TextView?>(R.id.adkit_native_advertiser)?.setTextColor(text2)
        adView.findViewById<Button?>(R.id.adkit_native_cta)?.let {
            it.backgroundTintList = ColorStateList.valueOf(ctaBg)
            it.setTextColor(ctaText)
        }
        adView.findViewById<TextView?>(R.id.adkit_native_badge)?.let {
            it.backgroundTintList = ColorStateList.valueOf(badgeBg)
            it.setTextColor(badgeText)
        }
    }

    /** First attr the theme defines, in order, else the fallback colour resource. 0 = skip. */
    private fun Context.themeColor(@AttrRes own: Int, @AttrRes material: Int, @AttrRes platform: Int, @ColorRes fallback: Int): Int {
        val tv = TypedValue()
        for (attr in intArrayOf(own, material, platform)) {
            if (attr == 0) continue
            if (theme.resolveAttribute(attr, tv, true)) {
                if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) return tv.data
                if (tv.resourceId != 0) runCatching { return ContextCompat.getColorStateList(this, tv.resourceId)!!.defaultColor }
            }
        }
        return ContextCompat.getColor(this, fallback)
    }
}
